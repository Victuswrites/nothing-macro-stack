package com.nothingmacrostack

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.media.ExifInterface
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Camera2 preview and sequential JPEG focus bracketing.
 * A new focus step starts only after the previous JPEG is received and saved.
 */
class FocusCameraView(context: Context, private val requestedCameraId: String) :
    TextureView(context), TextureView.SurfaceTextureListener {

    private data class PendingFrame(val stackId: String, val number: Int)
    private data class JpegMode(val size: Size, val maximumResolution: Boolean = false)

    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewRequest: CaptureRequest.Builder? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var worker: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var focusDistance = 0f
    @Volatile var configuredResolution: String = "Not configured"
        private set
    private var actualResolution = ""
    @Volatile private var captureInProgress = false
    private var activeCapture: ((String) -> Unit)? = null
    private var activeStackId: String? = null
    private var activeTotal = 0
    private var activeMaxFocus = 0f
    private var activeFocusSteps: List<Float> = emptyList()
    private var lastReportedFocus: Float? = null
    private var jpegOrientation = 0
    private var aeLockAvailable = false
    private var awbLockAvailable = false
    private var jpegMode: JpegMode? = null
    private var activeFocusTolerance = 0.02f
    private val pendingFrames = ArrayDeque<PendingFrame>()

    var zoomLabel by androidx.compose.runtime.mutableStateOf("1.0×")
        private set
    private var bufferSize: Size? = null
    private var sensorDegrees = 0
    private var ratioZoom = false
    private var normalArea: android.graphics.Rect? = null
    private var maximumArea: android.graphics.Rect? = null
    private var zoomLimit = 1f
    private var zoom = 1f

    private val pinch = android.view.ScaleGestureDetector(context,
        object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                handler?.post {
                    if (!captureInProgress && session != null && factor.isFinite()) {
                        zoom = (zoom * factor).coerceIn(1f, zoomLimit)
                        updatePreview()
                        showZoom()
                    }
                }
                return true
            }
        })

    private fun showZoom() {
        val label = if (zoomLimit > 1f) String.format(Locale.US, "PINCH  %.2f×", zoom) else "1× FIXED"
        post { zoomLabel = label }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.pointerCount > 1) parent?.requestDisallowInterceptTouchEvent(true)
        pinch.onTouchEvent(event)
        return true
    }

    private fun applyZoom(builder: CaptureRequest.Builder, maximum: Boolean) {
        if (Build.VERSION.SDK_INT >= 30 && ratioZoom) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        } else {
            val area = (if (maximum) maximumArea else normalArea) ?: return
            val dx = (area.width() * (1f - 1f / zoom) / 2).toInt()
            val dy = (area.height() * (1f - 1f / zoom) / 2).toInt()
            builder.set(CaptureRequest.SCALER_CROP_REGION, android.graphics.Rect(area).apply { inset(dx, dy) })
        }
    }

    private fun fitPreview() {
        val size = bufferSize ?: return
        if (width == 0 || height == 0) return
        val rotation = (display?.rotation ?: 0) * 90
        val fit = previewFit(size.width, size.height, width, height, sensorDegrees, rotation)
        val cx = width / 2f
        val cy = height / 2f
        setTransform(android.graphics.Matrix().apply {
            setRotate(-rotation.toFloat(), cx, cy)
            postScale(fit.first, fit.second, cx, cy)
        })
    }

    init { surfaceTextureListener = this }

    fun setFocusDistance(value: Float) {
        focusDistance = value.coerceAtLeast(0f)
        handler?.post { if (!captureInProgress) updatePreview() }
    }

    fun captureFocusBracket(maxFocusDistance: Float, frameCount: Int = 5, farFocusDistance: Float = 0f, nearFocusDistance: Float = maxFocusDistance, onStatus: (String) -> Unit) {
        if (maxFocusDistance <= 0f) {
            post { onStatus("Manual focus is unavailable on this camera.") }
            return
        }
        if (frameCount != 0 && frameCount !in 3..40) {
            post { onStatus("Choose between 3 and 40 frames.") }
            return
        }
        handler?.post {
            val activeSession = session
            val device = camera
            val reader = imageReader
            if (activeSession == null || device == null || reader == null) {
                post { onStatus("Camera is not ready. Wait for the preview.") }
                return@post
            }
            if (captureInProgress) {
                post { onStatus("A focus bracket is already running.") }
                return@post
            }
            captureInProgress = true
            activeCapture = onStatus
            val optical = try {
                if (frameCount == 0) {
                    val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                    val chars = manager.getCameraCharacteristics(requestedCameraId)
                    val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.maxOrNull()
                    val aperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.minOrNull()
                    val physicalWidth = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width
                    val imageWidth = jpegMode?.size?.let { maxOf(it.width, it.height) }
                    val pitch = if (physicalWidth != null && imageWidth != null) physicalWidth / imageWidth else null
                    FocusStackPlan.opticalPlan(farFocusDistance, nearFocusDistance, focal, aperture, pitch)
                } else null
            } catch (e: Exception) {
                abortCapture(e.message ?: "Could not calculate focus spacing.")
                return@post
            }
            activeTotal = optical?.frameCount ?: frameCount
            activeMaxFocus = maxFocusDistance
            activeFocusSteps = try { FocusStackPlan.generateRange(maxFocusDistance, activeTotal, farFocusDistance, nearFocusDistance) } catch (e: IllegalArgumentException) {
                captureInProgress = false
                activeCapture = null
                post { onStatus(e.message ?: "Invalid focus sequence.") }
                return@post
            }
            activeFocusTolerance = ((nearFocusDistance - farFocusDistance) / (activeTotal - 1) * 0.42f).coerceIn(0.005f, 0.12f)
            lastReportedFocus = null
            actualResolution = ""
            activeStackId = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            pendingFrames.clear()
            val mode = jpegMode
            val resolution = mode?.size?.let { String.format(Locale.US, "%.1f MP", it.width.toLong() * it.height / 1e6) } ?: "unknown resolution"
            val warning = when {
                optical?.requiredFrames == null && optical != null -> " · optics unavailable; dense fallback"
                optical?.limited == true -> " · spacing limited; narrow focus range for more overlap"
                else -> ""
            }
            post { onStatus("Metering and locking · " + resolution + " · " + activeTotal + " frames" + warning) }
            meterAndLock(activeSession, device, reader)
        }
    }

    /** Wait for metering, then confirm supported locks from capture results. */
    private fun meterAndLock(activeSession: CameraCaptureSession, device: CameraDevice, reader: ImageReader) {
        val builder = previewRequest ?: return abortCapture("Preview unavailable.")
        val stack = activeStackId ?: return abortCapture("Missing capture identifier.")
        val token = Any()
        var locking = false
        var done = false
        var stable = 0
        try {
            if (aeLockAvailable) builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            if (awbLockAvailable) builder.set(CaptureRequest.CONTROL_AWB_LOCK, false)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, activeFocusSteps.first())
            val cb = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest,
                    result: android.hardware.camera2.TotalCaptureResult) {
                    if (done || !captureInProgress || activeStackId != stack) return
                    val ae = result.get(CaptureResult.CONTROL_AE_STATE)
                    val awb = result.get(CaptureResult.CONTROL_AWB_STATE)
                    if (!locking) {
                        val aeReady = !aeLockAvailable || ae == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                            ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED || ae == CaptureResult.CONTROL_AE_STATE_LOCKED
                        val awbReady = !awbLockAvailable || awb == CaptureResult.CONTROL_AWB_STATE_CONVERGED ||
                            awb == CaptureResult.CONTROL_AWB_STATE_LOCKED
                        stable = if (aeReady && awbReady) stable + 1 else 0
                        if (stable < 2) return
                        locking = true
                        if (aeLockAvailable) builder.set(CaptureRequest.CONTROL_AE_LOCK, true)
                        if (awbLockAvailable) builder.set(CaptureRequest.CONTROL_AWB_LOCK, true)
                        try { activeSession.setRepeatingRequest(builder.build(), this, handler) }
                        catch (e: Exception) { done = true; abortCapture("Unable to lock metering: " + e.message) }
                    } else {
                        val aeLocked = !aeLockAvailable || result.get(CaptureResult.CONTROL_AE_LOCK) == true &&
                            ae == CaptureResult.CONTROL_AE_STATE_LOCKED
                        val awbLocked = !awbLockAvailable || result.get(CaptureResult.CONTROL_AWB_LOCK) == true &&
                            awb == CaptureResult.CONTROL_AWB_STATE_LOCKED
                        if (!aeLocked || !awbLocked) return
                        done = true
                        handler?.removeCallbacksAndMessages(token)
                        captureNextFrame(activeSession, device, reader, 0)
                    }
                }
            }
            activeSession.setRepeatingRequest(builder.build(), cb, handler)
            handler?.postAtTime({
                if (!done && captureInProgress && activeStackId == stack) {
                    done = true
                    abortCapture("Metering or exposure/white-balance lock could not be verified. Try steadier lighting.")
                }
            }, token, SystemClock.uptimeMillis() + 5_000L)
        } catch (e: Exception) {
            abortCapture("Could not prepare exposure: " + e.message)
        }
    }

    private fun captureNextFrame(activeSession: CameraCaptureSession, device: CameraDevice, reader: ImageReader, index: Int) {
        if (!captureInProgress) return
        if (index >= activeTotal) {
            captureInProgress = false
            val callback = activeCapture
            activeCapture = null
            activeFocusSteps = emptyList()
            setCaptureLocks(false)
            updatePreview()
            val completed = activeTotal
            val resolution = actualResolution
            callback?.let { post { it("Complete: $completed JPEG frames · $resolution · Pictures/NothingMacroStack.") } }
            return
        }

        val stackId = activeStackId ?: return abortCapture("Capture project was lost.")
        val requestedDistance = activeFocusSteps.getOrNull(index)
            ?: return abortCapture("Focus sequence is incomplete. Earlier frames are preserved.")
        try {
            val builder = previewRequest ?: return abortCapture("Preview request is unavailable.")
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, requestedDistance)
            var triggered = false
            val token = Any()
            var settled = 0
            activeSession.setRepeatingRequest(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: android.hardware.camera2.TotalCaptureResult
                ) {
                    if (triggered || !captureInProgress || activeStackId != stackId) return
                    val reported = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: return
                    val state = result.get(CaptureResult.LENS_STATE)
                    val previous = lastReportedFocus
                    val advanced = previous == null || reported > previous + 0.0001f
                    if (abs(reported - requestedDistance) <= activeFocusTolerance &&
                        state != CaptureResult.LENS_STATE_MOVING && advanced) {
                        settled++
                        if (settled < 2) return
                        triggered = true
                        lastReportedFocus = reported
                        handler?.removeCallbacksAndMessages(token)
                        captureStill(activeSession, device, reader, stackId, index, requestedDistance, reported)
                    } else settled = 0
                }
            }, handler)
            handler?.postAtTime({
                if (captureInProgress && !triggered && activeStackId == stackId) {
                    triggered = true
                    abortCapture("Lens did not reach focus step " + (index + 1) + ". Bracket stopped; earlier frames are preserved.")
                }
            }, token, SystemClock.uptimeMillis() + 4_000L)
        } catch (e: Exception) {
            abortCapture("Could not set focus for frame " + (index + 1) + ": " + (e.message ?: "camera error"))
        }
    }

    private fun captureStill(
        activeSession: CameraCaptureSession,
        device: CameraDevice,
        reader: ImageReader,
        stackId: String,
        index: Int,
        requestedDistance: Float,
        reportedDistance: Float
    ) {
        if (!captureInProgress || pendingFrames.any { it.number == index + 1 }) return
        try {
            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                applyZoom(this, jpegMode?.maximumResolution == true)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                set(CaptureRequest.LENS_FOCUS_DISTANCE, requestedDistance)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
                if (aeLockAvailable) set(CaptureRequest.CONTROL_AE_LOCK, true)
                if (awbLockAvailable) set(CaptureRequest.CONTROL_AWB_LOCK, true)
                set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
                set(CaptureRequest.JPEG_QUALITY, 100.toByte())
                if (Build.VERSION.SDK_INT >= 31 && jpegMode?.maximumResolution == true) {
                    set(CaptureRequest.SENSOR_PIXEL_MODE, CaptureRequest.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                }
            }.build()
            pendingFrames.addLast(PendingFrame(stackId, index + 1))
            val callback = activeCapture
            callback?.let {
                post {
                    it("Capturing " + (index + 1) + "/" + activeTotal +
                        " · requested " + String.format(Locale.US, "%.2f", requestedDistance) +
                        " D / reported " + String.format(Locale.US, "%.2f", reportedDistance) + " D")
                }
            }
            activeSession.capture(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                    if (activeStackId != stackId || !captureInProgress) return
                    pendingFrames.removeLastOccurrence(PendingFrame(stackId, index + 1))
                    abortCapture("Camera rejected frame " + (index + 1) + ". Earlier frames are preserved.")
                }
            }, handler)
            handler?.postDelayed({
                if (captureInProgress && activeStackId == stackId && pendingFrames.any { it.stackId == stackId && it.number == index + 1 }) {
                    pendingFrames.removeLastOccurrence(PendingFrame(stackId, index + 1))
                    abortCapture("Timed out waiting for frame " + (index + 1) + ". Earlier frames are preserved.")
                }
            }, if (jpegMode?.size?.let { it.width.toLong() * it.height >= 40_000_000 } == true) 30_000L else 12_000L)
        } catch (e: Exception) {
            abortCapture("Could not capture frame " + (index + 1) + ": " + (e.message ?: "camera error"))
        }
    }

    private fun onJpegAvailable(reader: ImageReader) {
        val image = try { reader.acquireNextImage() } catch (_: Exception) { null } ?: return
        try {
            if (reader !== imageReader || !captureInProgress) return
            val frame = pendingFrames.pollFirst() ?: return
            if (frame.stackId != activeStackId) return
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            check(bounds.outWidth > 0 && bounds.outHeight > 0) { "Invalid JPEG returned by camera." }
            val square = centerSquare(bounds.outWidth, bounds.outHeight)
            val measured = String.format(Locale.US, "%d×%d source · %d×%d / %.1f MP saved",
                bounds.outWidth, bounds.outHeight, square.side, square.side, square.side.toLong() * square.side / 1e6)
            if (actualResolution.isNotEmpty() && measured != actualResolution)
                error("Camera changed JPEG dimensions during the bracket.")
            actualResolution = measured
            saveJpeg(bytes, frame.stackId, frame.number, square, bounds.outWidth == bounds.outHeight)
            val callback = activeCapture
            callback?.let { post { it("Saved frame " + frame.number + "/" + activeTotal + " · " + measured) } }
            handler?.post {
                val active = session
                val device = camera
                val currentReader = imageReader
                if (captureInProgress && activeStackId == frame.stackId && active != null && device != null && currentReader === reader) {
                    captureNextFrame(active, device, currentReader, frame.number)
                }
            }
        } catch (e: Exception) {
            abortCapture("Could not save captured frame: " + (e.message ?: "storage error"))
        } finally {
            image.close()
        }
    }

    @SuppressLint("MissingPermission")
    private fun openRearCamera() {
        if (camera != null || !isAvailable) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        if (!manager.cameraIdList.contains(requestedCameraId)) {
            post { abortCapture("Selected camera is no longer available.") }
            return
        }
        if (worker == null) {
            worker = HandlerThread("MacroCameraPreview").also { it.start() }
            handler = Handler(worker!!.looper)
        }
        manager.openCamera(requestedCameraId, object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                camera = device
                createPreviewSession()
            }
            override fun onDisconnected(device: CameraDevice) {
                device.close()
                if (camera === device) camera = null
                abortCapture("Camera disconnected.")
            }
            override fun onError(device: CameraDevice, error: Int) {
                device.close()
                if (camera === device) camera = null
                abortCapture("Camera error (" + error + ").")
            }
        }, handler)
    }

    private fun createPreviewSession() {
        val device = camera ?: return
        val texture = surfaceTexture ?: return
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val characteristics = manager.getCameraCharacteristics(requestedCameraId)
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        aeLockAvailable = characteristics.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true
        awbLockAvailable = characteristics.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true
        val normalSizes = map?.getOutputSizes(android.graphics.ImageFormat.JPEG)?.toList().orEmpty()
        val highResolutionSizes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            map?.getHighResolutionOutputSizes(android.graphics.ImageFormat.JPEG)?.toList().orEmpty()
        } else emptyList()
        val maximumSizes = if (Build.VERSION.SDK_INT >= 31) {
            characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                ?.getOutputSizes(android.graphics.ImageFormat.JPEG)?.toList().orEmpty()
        } else emptyList()
        val candidates = (maximumSizes.map { JpegMode(it, true) } +
            (highResolutionSizes + normalSizes).map { JpegMode(it) })
            .distinctBy { Triple(it.size.width, it.size.height, it.maximumResolution) }
            .sortedWith(compareByDescending<JpegMode> { it.size.width.toLong() * it.size.height }
                .thenBy { it.maximumResolution })
        if (candidates.isEmpty()) return abortCapture("Camera reports no JPEG output sizes.")

        val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val rotation = display?.rotation ?: Surface.ROTATION_0
        val deviceDegrees = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val facing = characteristics.get(CameraCharacteristics.LENS_FACING)
        jpegOrientation = if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
            (sensorOrientation - deviceDegrees + 360) % 360
        } else {
            (sensorOrientation + deviceDegrees) % 360
        }

        sensorDegrees = sensorOrientation
        normalArea = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        maximumArea = if (Build.VERSION.SDK_INT >= 31)
            characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION) else null
        val ratios = if (Build.VERSION.SDK_INT >= 30)
            characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) else null
        ratioZoom = ratios != null && ratios.upper > 1f
        zoomLimit = (if (ratioZoom) ratios!!.upper else
            characteristics.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f).coerceAtLeast(1f)
        val target = candidates.first().size
        val aspect = target.width.toDouble() / target.height
        val previewSize = map?.getOutputSizes(SurfaceTexture::class.java)?.filter {
            it.width <= 1920 && it.height <= 1080
        }?.minWithOrNull(compareBy<Size> { kotlin.math.abs(it.width.toDouble() / it.height - aspect) }
            .thenByDescending { it.width.toLong() * it.height })
            ?: map?.getOutputSizes(SurfaceTexture::class.java)?.minByOrNull { it.width.toLong() * it.height }
            ?: Size(1280, 720)
        post { bufferSize = previewSize; fitPreview() }
        texture.setDefaultBufferSize(previewSize.width, previewSize.height)
        val preview = Surface(texture)
        previewSurface = preview
        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        builder.addTarget(preview)
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        previewRequest = builder
        configureSessionForSize(device, preview, candidates, 0)
    }

    /**
     * Some camera HALs advertise high-resolution JPEG modes but cannot
     * configure them alongside a live preview. Try the largest mode first,
     * then fall back through the advertised sizes instead of losing preview.
     */
    private fun configureSessionForSize(
        device: CameraDevice,
        preview: Surface,
        candidates: List<JpegMode>,
        index: Int
    ) {
        if (camera !== device) return
        val mode = candidates.getOrNull(index) ?: run {
            preview.release()
            previewSurface = null
            abortCapture("No advertised JPEG size could be configured with the live preview.")
            return
        }
        val size = mode.size
        val reader = try {
            ImageReader.newInstance(size.width, size.height, android.graphics.ImageFormat.JPEG, 2)
        } catch (e: Exception) {
            configureSessionForSize(device, preview, candidates, index + 1)
            return
        }
        reader.setOnImageAvailableListener({ source -> onJpegAvailable(source) }, handler)
        try {
            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (camera !== device) {
                        configured.close()
                        reader.close()
                        return
                    }
                    session?.close()
                    imageReader?.close()
                    session = configured
                    imageReader = reader
                    jpegMode = mode
                    if (!ratioZoom && (normalArea == null || (mode.maximumResolution && maximumArea == null))) zoomLimit = 1f
                    zoom = zoom.coerceIn(1f, zoomLimit)
                    showZoom()
                    configuredResolution = String.format(Locale.US, "%d×%d / %.1f MP", size.width, size.height, size.width.toLong() * size.height / 1e6)
                    updatePreview()
                }

                override fun onConfigureFailed(failed: CameraCaptureSession) {
                    failed.close()
                    reader.close()
                    if (index + 1 < candidates.size) {
                        configureSessionForSize(device, preview, candidates, index + 1)
                    } else {
                        preview.release()
                        previewSurface = null
                        abortCapture("Camera could not configure any advertised JPEG output size.")
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 31 && mode.maximumResolution) {
                val previewOutput = OutputConfiguration(preview).apply {
                    addSensorPixelModeUsed(CaptureRequest.SENSOR_PIXEL_MODE_DEFAULT)
                }
                val jpegOutput = OutputConfiguration(reader.surface).apply {
                    addSensorPixelModeUsed(CaptureRequest.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                }
                val workerHandler = handler ?: error("Camera worker unavailable.")
                device.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                    listOf(previewOutput, jpegOutput), java.util.concurrent.Executor { task -> workerHandler.post(task) }, callback))
            } else {
                device.createCaptureSession(listOf(preview, reader.surface), callback, handler)
            }
        } catch (_: Exception) {
            reader.close()
            if (index + 1 < candidates.size) {
                configureSessionForSize(device, preview, candidates, index + 1)
            } else {
                preview.release()
                previewSurface = null
                abortCapture("Camera could not configure any advertised JPEG output size.")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun writeSquare(bytes: ByteArray, region: SquareRegion, output: java.io.OutputStream) {
        // Decode only the center region, never a full 50 MP bitmap plus a second crop.
        val decoder = BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
            ?: error("Cannot read camera JPEG.")
        val rect = android.graphics.Rect(region.left, region.top,
            region.left + region.side, region.top + region.side)
        val bitmap = try {
            decoder.decodeRegion(rect, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
                ?: error("Cannot decode square region.")
        } finally {
            decoder.recycle()
        }
        try {
            check(bitmap.width == region.side && bitmap.height == region.side)
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, output)) { "Square JPEG encoding failed." }
        } finally {
            bitmap.recycle()
        }
    }

    private fun saveJpeg(bytes: ByteArray, stackId: String, frameNumber: Int, square: SquareRegion, isSquareSource: Boolean) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "NMS_" + stackId + "_F" + frameNumber.toString().padStart(2, '0') + ".jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/NothingMacroStack/" + stackId)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore could not create a frame file.")
        try {
            context.contentResolver.openOutputStream(uri)?.use { output ->
                if (isSquareSource) {
                    output.write(bytes)
                } else {
                    writeSquare(bytes, square, output)
                }
                output.flush()
            } ?: error("MediaStore could not open the frame file.")
            if (!isSquareSource) {
                // Camera2 may encode rotation as an EXIF tag instead of rotating the pixels.
                val source = ExifInterface(bytes.inputStream())
                context.contentResolver.openFileDescriptor(uri, "rw")?.use { file ->
                    val target = ExifInterface(file.fileDescriptor)
                    for (tag in listOf(ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_DATETIME,
                        ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_FOCAL_LENGTH,
                        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_EXPOSURE_TIME,
                        ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_ISO_SPEED_RATINGS)) {
                        source.getAttribute(tag)?.let { target.setAttribute(tag, it) }
                    }
                    target.saveAttributes()
                } ?: error("Could not preserve frame orientation.")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val ready = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                check(context.contentResolver.update(uri, ready, null, null) > 0) { "Could not publish JPEG." }
            }
        } catch (e: OutOfMemoryError) {
            context.contentResolver.delete(uri, null, null)
            error("Insufficient memory for a native square crop.")
        } catch (e: Exception) {
            context.contentResolver.delete(uri, null, null)
            throw e
        }
    }

    private fun setCaptureLocks(locked: Boolean) {
        val builder = previewRequest ?: return
        val active = session ?: return
        try {
            if (aeLockAvailable) builder.set(CaptureRequest.CONTROL_AE_LOCK, locked)
            if (awbLockAvailable) builder.set(CaptureRequest.CONTROL_AWB_LOCK, locked)
            active.setRepeatingRequest(builder.build(), null, handler)
        } catch (_: Exception) { }
    }

    private fun updatePreview() {
        val active = session ?: return
        val builder = previewRequest ?: return
        try {
            applyZoom(builder, false)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDistance)
            active.setRepeatingRequest(builder.build(), null, handler)
        } catch (_: Exception) { }
    }

    private fun abortCapture(message: String) {
        captureInProgress = false
        activeStackId = null
        setCaptureLocks(false)
        updatePreview()
        pendingFrames.clear()
        activeFocusSteps = emptyList()
        val callback = activeCapture
        activeCapture = null
        callback?.let { post { it(message) } }
    }

    private fun closeCamera() {
        abortCapture("Camera preview closed.")
        try { session?.stopRepeating() } catch (_: Exception) { }
        session?.close()
        session = null
        camera?.close()
        camera = null
        previewRequest = null
        imageReader?.close()
        imageReader = null
        jpegMode = null
        configuredResolution = "Not configured"
        previewSurface?.release()
        previewSurface = null
        worker?.quitSafely()
        try { worker?.join() } catch (_: InterruptedException) { }
        worker = null
        handler = null
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) { openRearCamera() }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) = fitPreview()
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean { closeCamera(); return true }
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
}
