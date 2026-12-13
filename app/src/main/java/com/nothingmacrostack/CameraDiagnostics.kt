package com.nothingmacrostack

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.util.Size

data class CameraReport(
    val id: String,
    val facing: String,
    val hardwareLevel: String,
    val pixelArray: String,
    val physicalSize: String,
    val activeArray: String,
    val minimumFocusDistance: Float?,
    val focusCalibration: String,
    val manualSensor: Boolean,
    val rawCapability: Boolean,
    val logicalMultiCamera: Boolean,
    val physicalCameraIds: List<String>,
    val afModes: List<Int>,
    val exposureTimeRange: String,
    val sensitivityRange: String,
    val jpegSizes: List<Size>,
    val highResolutionJpegSizes: List<Size>,
    val rawSizes: List<Size>,
    val focalLengths: List<Float>,
    val maximumModeJpeg: List<Size> = emptyList(),
    val maximumModeYuv: List<Size> = emptyList(),
    val maximumModeRaw: List<Size> = emptyList(),
    val normalYuv: List<Size> = emptyList(),
    val maximumPixelArray: String = "Not exposed",
    val physicalModes: List<String> = emptyList(),
    val parentId: String? = null,
    val flash: Boolean = false,
    val apertures: List<Float> = emptyList(),
    val manualFocus: Boolean = false,
    val macroAf: Boolean = false,
    val locks: String = "",
    val orientation: Int? = null,
    val maxZoom: Float? = null,
    val stabilization: Boolean = false,
    val colorFilter: String = ""
) {
    val route get() = parentId?.let { "$it → $id" } ?: id
    val canStack get() = manualFocus && (minimumFocusDistance ?: 0f) > 0f
    val megapixels get() = jpegSizes.firstOrNull()?.let { it.width.toLong() * it.height / 1e6 } ?: 0.0
    fun macroRank(primary: CameraReport?): Int = MacroPolicy.rank(
        primary != null && primary.id != id, macroAf, canStack, minimumFocusDistance,
        primary?.minimumFocusDistance, focusCalibration, primary?.focusCalibration)
}

object CameraDiagnostics {
    fun inspect(context: Context): List<CameraReport> {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val publicIds = manager.cameraIdList.toList()
        val routes = linkedMapOf<String, String?>()
        publicIds.forEach { routes[it] = null }
        // Some lenses are only addressable through physical output configurations.
        if (Build.VERSION.SDK_INT >= 29) publicIds.forEach { parent ->
            runCatching { manager.getCameraCharacteristics(parent).physicalCameraIds }.getOrNull()?.forEach {
                if (it !in routes) routes[it] = parent
            }
        }
        return routes.mapNotNull { (id, parent) ->
            runCatching {
                val c = manager.getCameraCharacteristics(id)
                val host = parent?.let { manager.getCameraCharacteristics(it) } ?: c
                val modes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
                val keys = host.availableCaptureRequestKeys
                val facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_BACK -> "Back"
                    CameraCharacteristics.LENS_FACING_FRONT -> "Front"
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "External"
                    else -> "Unknown"
                }
                val level = when (c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "Legacy"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "Limited"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "Full"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "Level 3"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "External"
                    else -> "Unknown"
                }
                val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
                val raw = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
                val logical = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
                val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val normalJpeg = map?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
                val highResJpeg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    map?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
                } else emptyList()
                val maxMap = if (Build.VERSION.SDK_INT >= 31) c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION) else null
                val maxJpeg = maxMap?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
                val maxYuv = maxMap?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
                val maxRaw = maxMap?.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty()
                val normalYuv = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
                val physicalModes = if (Build.VERSION.SDK_INT >= 28) c.physicalCameraIds.map { physicalId ->
                    runCatching {
                        val pc = manager.getCameraCharacteristics(physicalId)
                        val pm = pc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                        val mm = if (Build.VERSION.SDK_INT >= 31) pc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION) else null
                        val sizes = (pm?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty() +
                            mm?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty())
                        val largest = sizes.maxByOrNull { it.width.toLong() * it.height }
                        val focus = pc.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
                        "$physicalId: " + (largest?.let { "${it.width}×${it.height}" } ?: "no JPEG") +
                            " / focus " + (focus?.toString() ?: "unknown")
                    }.getOrElse { "$physicalId: characteristics unavailable" }
                } else emptyList()
                val normalRaw = if (raw) map?.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty() else emptyList()
                val highResRaw = if (raw && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    map?.getHighResolutionOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty()
                } else emptyList()
                val calibration = when (c.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)) {
                    CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED -> "Calibrated"
                    CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE -> "Approximate"
                    CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED -> "Uncalibrated"
                    else -> "Not reported"
                }
                CameraReport(
                    id = id,
                    facing = facing,
                    hardwareLevel = level,
                    pixelArray = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                        ?.let { "${it.width} × ${it.height}" } ?: "Not reported",
                    physicalSize = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                        ?.let { String.format(java.util.Locale.US, "%.2f × %.2f mm", it.width, it.height) } ?: "Not reported",
                    activeArray = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.toString() ?: "Not reported",
                    minimumFocusDistance = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE),
                    focusCalibration = calibration,
                    manualSensor = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR),
                    rawCapability = raw,
                    logicalMultiCamera = logical,
                    physicalCameraIds = if (Build.VERSION.SDK_INT >= 28) c.physicalCameraIds.toList() else emptyList(),
                    afModes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toList().orEmpty(),
                    exposureTimeRange = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.toString() ?: "Not reported",
                    sensitivityRange = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.toString() ?: "Not reported",
                    jpegSizes = (normalJpeg + highResJpeg + maxJpeg).distinctBy { "${it.width}x${it.height}" }
                        .sortedByDescending { it.width.toLong() * it.height },
                    highResolutionJpegSizes = (highResJpeg + maxJpeg).distinctBy { "${it.width}x${it.height}" }
                        .sortedByDescending { it.width.toLong() * it.height },
                    rawSizes = (normalRaw + highResRaw + maxRaw).distinctBy { "${it.width}x${it.height}" }
                        .sortedByDescending { it.width.toLong() * it.height },
                    focalLengths = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty(),
                    maximumModeJpeg = maxJpeg,
                    maximumModeYuv = maxYuv,
                    maximumModeRaw = maxRaw,
                    normalYuv = normalYuv,
                    maximumPixelArray = if (Build.VERSION.SDK_INT >= 31)
                        c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION)
                            ?.let { "${it.width} × ${it.height}" } ?: "Not exposed" else "Not exposed",
                    physicalModes = physicalModes,
                    parentId = parent,
                    flash = host.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                        CaptureRequest.FLASH_MODE in keys,
                    apertures = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.toList().orEmpty(),
                    manualFocus = CaptureRequest.LENS_FOCUS_DISTANCE in keys &&
                        CameraCharacteristics.CONTROL_AF_MODE_OFF in modes,
                    macroAf = CameraCharacteristics.CONTROL_AF_MODE_MACRO in modes,
                    locks = listOfNotNull(
                        "AE".takeIf { host.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true },
                        "AWB".takeIf { host.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true }
                    ).joinToString(" + ").ifEmpty { "None" },
                    orientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION),
                    maxZoom = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM),
                    stabilization = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                        ?.contains(CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON) == true,
                    colorFilter = when (c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)) {
                        0 -> "RGGB"; 1 -> "GRBG"; 2 -> "GBRG"; 3 -> "BGGR"
                        4 -> "RGB"; 5 -> "Monochrome"; 6 -> "NIR"; else -> "Not reported"
                    }
                )
            }.getOrNull()
        }
    }
}
