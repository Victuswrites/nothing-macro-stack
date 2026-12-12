package com.nothingmacrostack

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.view.Surface
import android.view.TextureView
import android.view.TextureView.SurfaceTextureListener
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.ArrayDeque

/**
 * Camera2 rear preview, manual focus, and a basic JPEG focus-bracket capture.
 * Frames are saved individually; focus fusion is a later milestone.
 */
class FocusCameraView(context: Context) : TextureView(context), SurfaceTextureListener {
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewRequest: CaptureRequest.Builder? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var worker: HandlerThread? = null
    private var handler: Handler? = null
    private var selectedCameraId: String? = null
    private var focusDistance = 0f
    private var captureInProgress = false
    private val pendingImageNames = ArrayDeque<Pair<String, Int>>()

    init {
        surfaceTextureListener = this
    }

    fun setFocusDistance(value: Float) {
        focusDistance = value.coerceAtLeast(0f)
        handler?.post { updatePreview() }
    }

    fun captureFocusBracket(maxFocusDistance: Float, frameCount: Int = 5, onStatus: (String) -> Unit) {
        val safeMax = maxFocusDistance.coerceAtLeast(0f)
        if (safeMax <= 0f) {
            post { onStatus("Manual focus is unavailable on this camera.") }
            return
        }
        if (frameCount < 2 || frameCount > 12) {
            post { onStatus("Choose between 2 and 12 frames.") }
            return
        }
        handler?.post {
            val activeSession = session
            val device = camera
            val reader = imageReader
            if (activeSession == null || device == null || reader == null) {
                post { onStatus("Camera is not ready yet. Wait for the preview.") }
                return@post
            }
            if (captureInProgress) {
                post { onStatus("A focus bracket is already running.") }
                return@post
            }
            captureInProgress = true
            val stackId = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            synchronized(pendingImageNames) { pendingImageNames.clear() }
            post { onStatus("Starting $frameCount-frame focus bracket…") }
            captureNextFrame(activeSession, device, reader, safeMax, frameCount, 0, stackId, onStatus)
        }
    }

    private fun captureNextFrame(
        activeSession: CameraCaptureSession,
        device: CameraDevice,
        reader: ImageReader,
        maxFocus: Float,
        total: Int,
        index: Int,
        stackId: String,
        onStatus: (String) -> Unit
    ) {
        if (index >= total) {
            captureInProgress = false
            post { onStatus("Capture sequence finished. Check Pictures/NothingMacroStack for the JPEG frames.") }
            return
        }

        val distance = maxFocus * index.toFloat() / (total - 1).toFloat()
        try {
            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                set(CaptureRequest.LENS_FOCUS_DISTANCE, distance)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.JPEG_ORIENTATION, 0)
            }.build()

            synchronized(pendingImageNames) { pendingImageNames.addLast(stackId to (index + 1)) }
            activeSession.capture(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: android.hardware.camera2.TotalCaptureResult
                ) {
                    post { onStatus("Captured focus frame ${index + 1} of $total…") }
                    handler?.postDelayed({
                        captureNextFrame(activeSession, device, reader, maxFocus, total, index + 1, stackId, onStatus)
                    }, 300L)
                }

                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure
                ) {
                    captureInProgress = false
                    synchronized(pendingImageNames) { pendingImageNames.removeLastOccurrence(stackId to (index + 1)) }
                    post { onStatus("Capture failed at frame ${index + 1}. Try again.") }
                }
            }, handler)
        } catch (_: Exception) {
            captureInProgress = false
            synchronized(pendingImageNames) { pendingImageNames.removeLastOccurrence(stackId to (index + 1)) }
            post { onStatus("Could not start focus capture. Reopen the camera and try again.") }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openRearCamera() {
        if (camera != null || !isAvailable) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED) return

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = selectedCameraId ?: manager.cameraIdList.firstOrNull { cameraId ->
            manager.getCameraCharacteristics(cameraId)
                .get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) ==
                android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK
        } ?: return
        selectedCameraId = id

        if (worker == null) {
            worker = HandlerThread("MacroCameraPreview").also { it.start() }
            handler = Handler(worker!!.looper)
        }

        manager.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                camera = device
                createPreviewSession()
            }

            override fun onDisconnected(device: CameraDevice) {
                device.close()
                if (camera === device) camera = null
            }

            override fun onError(device: CameraDevice, error: Int) {
                device.close()
                if (camera === device) camera = null
            }
        }, handler)
    }

    private fun createPreviewSession() {
        val device = camera ?: return
        val texture = surfaceTexture ?: return
        val targetWidth = if (width > 0) width else 1080
        val targetHeight = if (height > 0) height else 1440
        texture.setDefaultBufferSize(targetWidth, targetHeight)
        val preview = Surface(texture)
        previewSurface = preview

        val reader = ImageReader.newInstance(4080, 3072, android.graphics.ImageFormat.JPEG, 3)
        imageReader = reader
        reader.setOnImageAvailableListener({ source ->
            val image = source.acquireNextImage() ?: return@setOnImageAvailableListener
            try {
                val buffer = image.planes[0].buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                val imageName = synchronized(pendingImageNames) { if (pendingImageNames.isEmpty()) null else pendingImageNames.removeFirst() }
                if (imageName != null) saveJpeg(bytes, imageName.first, imageName.second)
            } finally {
                image.close()
            }
        }, handler)

        try {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(preview)
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            previewRequest = builder

            device.createCaptureSession(listOf(preview, reader.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (camera !== device) {
                        configured.close()
                        return
                    }
                    session = configured
                    updatePreview()
                }

                override fun onConfigureFailed(failed: CameraCaptureSession) {
                    reader.close()
                    preview.release()
                }
            }, handler)
        } catch (_: Exception) {
            reader.close()
            preview.release()
        }
    }

    private fun saveJpeg(bytes: ByteArray, stackId: String, frameNumber: Int) {
        try {
            val resolver = context.contentResolver
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "NMS_${stackId}_F${frameNumber.toString().padStart(2, '0')}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/NothingMacroStack/" + stackId)
                }
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
        } catch (_: Exception) {
            // Capture callback still reports the camera result; storage errors are device-dependent.
        }
    }

    private fun updatePreview() {
        val activeSession = session ?: return
        val builder = previewRequest ?: return
        try {
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDistance)
            activeSession.setRepeatingRequest(builder.build(), null, handler)
        } catch (_: Exception) { }
    }

    private fun closeCamera() {
        captureInProgress = false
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

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) {
        openRearCamera()
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) = Unit

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        closeCamera()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
}
