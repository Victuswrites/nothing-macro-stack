package com.nothingmacrostack

import kotlin.math.abs

internal object MacroPolicy {
    // Camera2 has no universal "dedicated macro lens" identifier. Do not infer
    // a lens type from resolution, camera ID, or an uncalibrated focus scale.
    fun rank(alternative: Boolean, macroAf: Boolean, manual: Boolean, limit: Float?,
        primary: Float?, calibration: String, primaryCalibration: String?): Int {
        if (!alternative) return 0
        val known = listOf("Calibrated", "Approximate")
        val closer = manual && calibration in known && primaryCalibration in known &&
            limit != null && primary != null && primary > 0f && limit >= primary * 1.15f
        return when {
            closer && macroAf -> 4
            closer -> 3
            macroAf && manual -> 2
            macroAf -> 1
            else -> 0
        }
    }
}

internal fun <T> fullBracket(frames: List<T>, limit: Int = 64): List<T> {
    require(limit >= 2)
    if (frames.size <= limit) return frames
    return List(limit) { i -> frames[(i.toLong() * frames.lastIndex / (limit - 1)).toInt()] }
}

// Some sensors report a matching focus request a few frames before the lens
// stops moving. Require independent stable results and elapsed sensor time.
internal class FocusGate(private val target: Float, private val tolerance: Float,
    private val previous: Float?, private val delayMs: Long) {
    private var start = 0L
    private var lastTime = Long.MIN_VALUE
    private var samples = 0
    private var anchor = 0f
    fun settled(actual: Float?, moving: Boolean, timeNs: Long): Boolean {
        if (timeNs <= lastTime) samples = 0
        lastTime = timeNs
        if (moving || actual == null || !actual.isFinite() || abs(actual - target) > tolerance ||
            (previous != null && actual <= previous)) {
            samples = 0
            return false
        }
        if (samples == 0 || abs(actual - anchor) > tolerance * .5f) {
            start = timeNs
            anchor = actual
            samples = 0
        }
        samples++
        return samples >= 2 && timeNs - start >= delayMs * 1_000_000L
    }
}

internal data class LiveSensor(
    val iso: Int? = null, val exposureNs: Long? = null, val focal: Float? = null,
    val aperture: Float? = null, val focus: Float? = null, val id: String = "—",
    val moving: Boolean = false, val lamp: String = "Not reported"
)
