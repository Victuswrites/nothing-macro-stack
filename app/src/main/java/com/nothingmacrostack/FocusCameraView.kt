package com.nothingmacrostack

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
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

    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewRequest: CaptureRequest.Builder? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var worker: HandlerThread? = null
    private var handler: Handler? = null
    private var focusDistance = 0f
    private var captureInProgress = false
    private var activeCapture: ((String) -> Unit)? = null
    private var activeStackId: String? = null
    private var activeTotal = 0
    private var activeMaxFocus = 0f
    private var activeFocusSteps: List<Float> = emptyList()
    private var activeFocusSteps: List<Float> = emptyList()
    private var lastReportedFocus: Float? = null
    private var jpegOrientation = 0
    private var aeLockAvailable = false
    private var awbLockAvailable = false
    private val pendingFrames = ArrayDeque<PendingFrame>()

    init { surfaceTextureListener = this }

    fun setFocusDistance(value: Float) {
        focusDistance = value.coerceAtLeast(0f)
        handler?.post { updatePreview() }
    }

    fun captureFocusBracket(maxFocusDistance: Float, frameCount: Int = 5, onStatus: (String) -> Unit) {
        if (maxFocusDistance <= 0f) {
            post { onStatus("Manual focus is unavailable on this camera.") }
            return
        }
        if (frameCount !in 3..40) {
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
            activeTotal = frameCount
            activeMaxFocus = maxFocusDistance
            activeFocusSteps = try { FocusStackPlan.generate(maxFocusDistance, frameCount) } catch (e: IllegalArgumentException) {
                captureInProgress = false
                activeCapture = null
                post { onStatus(e.message ?: "Invalid focus sequence.") }
                return@post
            }
            lastReportedFocus = null
            activeStackId = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            pendingFrames.clear()
            setCaptureLocks(true)
            post { onStatus("Starting " + frameCount + "-frame bracket. Keep the phone still.") }
            captureNextFrame(activeSession, device, reader, 0)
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
            callback?.let { post { it("Complete: " + activeTotal + " JPEG frames saved in Pictures/NothingMacroStack.") } }
            return
        }

        val stackId = activeStackId ?: return abortCapture("Capture project was lost.")
        val requestedDistance = activeFocusSteps.getOrNull(index)
            ?: return abortCapture("Focus sequence is incomplete. Earlier frames are preserved.")
        try {
            val builder = previewRequest ?: return abortCapture("Preview request is unavailable.")
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, requestedDistance)
            var triggered = false
            val token = "focus-step-" + index
            activeSession.setRepeatingRequest(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: android.hardware.camera2.TotalCaptureResult
                ) {
                    if (triggered || !captureInProgress) return
                    val reported = result.get(android.hardware.camera2.CaptureResult.LENS_FOCUS_DISTANCE) ?: return
                    val tolerance = maxOf(0.15f, activeMaxFocus * 0.04f)
                    if (abs(reported - requestedDistance) <= tolerance) {
                        val previous = lastReportedFocus
                        val minStep = maxOf(0.02f, activeMaxFocus * 0.005f)
                        if (previous != null && reported <= previous + minStep) {
                            triggered = true
                            handler?.removeCallbacksAndMessages(token)
                            abortCapture("Focus did not advance at frame " + (index + 1) + ". This camera cannot produce a verified bracket.")
                            return
                        }
                        triggered = true
                        lastReportedFocus = reported
                        handler?.removeCallbacksAndMessages(token)
                        captureStill(activeSession, device, reader, stackId, index, requestedDistance, reported)
                    }
                }
            }, handler)
            handler?.postAtTime({
                if (captureInProgress && !triggered) {
                    triggered = true
                    abortCapture("Lens did not reach focus step " + (index + 1) + ". Bracket stopped; earlier frames are preserved.")
                }
            }, token, SystemClock.uptimeMillis() + 2_000L)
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
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                set(CaptureRequest.LENS_FOCUS_DISTANCE, requestedDistance)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                if (aeLockAvailable) set(CaptureRequest.CONTROL_AE_LOCK, true)
                if (awbLockAvailable) set(CaptureRequest.CONTROL_AWB_LOCK, true)
                set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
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
                    pendingFrames.removeLastOccurrence(PendingFrame(stackId, index + 1))
                    abortCapture("Camera rejected frame " + (index + 1) + ". Earlier frames are preserved.")
                }
            }, handler)
            handler?.postDelayed({
                if (captureInProgress && pendingFrames.any { it.number == index + 1 }) {
                    pendingFrames.removeLastOccurrence(PendingFrame(stackId, index + 1))
                    abortCapture("Timed out waiting for frame " + (index + 1) + ". Earlier frames are preserved.")
                }
            }, 10_000L)
        } catch (e: Exception) {
            abortCapture("Could not capture frame " + (index + 1) + ": " + (e.message ?: "camera error"))
        }
    }

    private fun onJpegAvailable(reader: ImageReader) {
        val image = try { reader.acquireNextImage() } catch (_: Exception) { null } ?: return
        try {
            val frame = pendingFrames.pollFirst() ?: return
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            saveJpeg(bytes, frame.stackId, frame.number)
            val callback = activeCapture
            callback?.let { post { it("Saved frame " + frame.number + "/" + activeTotal + ".") } }
            handler?.post {
                val active = session
                val device = camera
                val currentReader = imageReader
                if (active != null && device != null && currentReader != null) {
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
        val candidates = (highResolutionSizes + normalSizes)
            .distinctBy { "${it.width}x${it.height}" }
            .sortedByDescending { it.width.toLong() * it.height }
            .ifEmpty { listOf(Size(1920, 1080)) }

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

        texture.setDefaultBufferSize(if (width > 0) width else 1080, if (height > 0) height else 1440)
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
        candidates: List<Size>,
        index: Int
    ) {
        if (camera !== device) return
        val size = candidates.getOrNull(index) ?: run {
            preview.release()
            previewSurface = null
            abortCapture("No advertised JPEG size could be configured with the live preview.")
            return
        }
        val reader = try {
            ImageReader.newInstance(size.width, size.height, android.graphics.ImageFormat.JPEG, 2)
        } catch (e: Exception) {
            configureSessionForSize(device, preview, candidates, index + 1)
            return
        }
        reader.setOnImageAvailableListener({ source -> onJpegAvailable(source) }, handler)
        try {
            device.createCaptureSession(listOf(preview, reader.surface), object : CameraCaptureSession.StateCallback() {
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
            }, handler)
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

    private fun saveJpeg(bytes: ByteArray, stackId: String, frameNumber: Int) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "NMS_" + stackId + "_F" + frameNumber.toString().padStart(2, '0') + ".jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/NothingMacroStack/" + stackId)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore could not create a frame file.")
        try {
            context.contentResolver.openOutputStream(uri)?.use { output ->
                output.write(bytes)
                output.flush()
            } ?: error("MediaStore could not open the frame file.")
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
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDistance)
            active.setRepeatingRequest(builder.build(), null, handler)
        } catch (_: Exception) { }
    }

    private fun abortCapture(message: String) {
        captureInProgress = false
        setCaptureLocks(false)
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
        previewSurface?.release()
        previewSurface = null
        worker?.quitSafely()
        try { worker?.join() } catch (_: InterruptedException) { }
        worker = null
        handler = null
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) { openRearCamera() }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) = Unit
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean { closeCamera(); return true }
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
}
