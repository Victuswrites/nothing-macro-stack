package com.nothingmacrostack

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView.SurfaceTextureListener
import android.view.TextureView
import androidx.core.content.ContextCompat

/**
 * Simple Camera2 preview used to validate manual lens focus on the rear camera.
 * The view intentionally does not capture or save images yet.
 */
class FocusCameraView(context: Context) : TextureView(context), SurfaceTextureListener {
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewRequest: CaptureRequest.Builder? = null
    private var worker: HandlerThread? = null
    private var handler: Handler? = null
    private var selectedCameraId: String? = null
    private var focusDistance = 0f

    init {
        surfaceTextureListener = this
    }

    fun setFocusDistance(value: Float) {
        focusDistance = value.coerceAtLeast(0f)
        handler?.post { updatePreview() }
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
        val surface = Surface(texture)

        try {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(surface)
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            previewRequest = builder

            device.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (camera !== device) {
                        configured.close()
                        surface.release()
                        return
                    }
                    session = configured
                    updatePreview()
                }

                override fun onConfigureFailed(failed: CameraCaptureSession) {
                    surface.release()
                }
            }, handler)
        } catch (_: Exception) {
            surface.release()
        }
    }

    private fun updatePreview() {
        val activeSession = session ?: return
        val builder = previewRequest ?: return
        try {
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDistance)
            activeSession.setRepeatingRequest(builder.build(), null, handler)
        } catch (_: Exception) {
            // The UI remains available; device-specific focus behavior is tested on-device.
        }
    }

    private fun closeCamera() {
        try { session?.stopRepeating() } catch (_: Exception) { }
        session?.close()
        session = null
        camera?.close()
        camera = null
        previewRequest = null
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
