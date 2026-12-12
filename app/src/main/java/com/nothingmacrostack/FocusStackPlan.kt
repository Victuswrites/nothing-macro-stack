package com.nothingmacrostack

/**
 * Generates a near-to-far focus bracket in Camera2 diopters.
 * Zero diopters is infinity; larger values move toward the closest focus.
 */
object FocusStackPlan {
    fun generate(maxFocusDistance: Float, frameCount: Int): List<Float> {
        require(maxFocusDistance.isFinite() && maxFocusDistance > 0f) {
            "The camera did not report a usable manual-focus range."
        }
        require(frameCount in 3..40) { "Choose between 3 and 40 frames." }
        return List(frameCount) { index ->
            maxFocusDistance * index.toFloat() / (frameCount - 1).toFloat()
        }
    }

    /** User-selected far/near endpoints in diopters. Equal optical-power steps
     * allocate samples to macro distances instead of spending them at infinity. */
    fun generateRange(maxFocusDistance: Float, frameCount: Int,
        far: Float, near: Float): List<Float> {
        require(maxFocusDistance.isFinite() && maxFocusDistance > 0f)
        require(frameCount in 3..40)
        require(far.isFinite() && near.isFinite() && far >= 0f &&
            near <= maxFocusDistance && near > far) {
            "Select a far focus distance below the near focus distance."
        }
        return List(frameCount) { i ->
            if (i == frameCount - 1) near else far + (near - far) * i / (frameCount - 1)
        }
    }
    data class OpticalPlan(val frameCount: Int, val requiredFrames: Int?, val limited: Boolean)

    /**
     * Approximate focus overlap from a thin-lens defocus model.
     * Diopter spacing is estimated from focal length, f-number and a
     * two-pixel circle of confusion. Actual close-focus optics and lens
     * calibration can differ: this is a planning estimate, not a DOF guarantee.
     */
    fun opticalPlan(far: Float, near: Float, focalLengthMm: Float?,
        aperture: Float?, pixelPitchMm: Float?): OpticalPlan {
        require(far.isFinite() && near.isFinite() && far >= 0f && near > far)
        if (focalLengthMm == null || aperture == null || pixelPitchMm == null ||
            !focalLengthMm.isFinite() || !aperture.isFinite() || !pixelPitchMm.isFinite() ||
            focalLengthMm <= 0f || aperture <= 0f || pixelPitchMm <= 0f)
            return OpticalPlan(40, null, true)
        val f = focalLengthMm.toDouble()
        // One-sided defocus tolerance in diopters, with a conservative
        // 25% margin and a cap on spacing for short focal lengths.
        val step = (1000.0 * aperture * (2.0 * pixelPitchMm) / (f*f) * 0.75)
            .coerceIn(0.005, 0.5)
        val required = (kotlin.math.ceil((near-far)/step).toInt()+1).coerceAtLeast(3)
        return OpticalPlan(required.coerceIn(3,40), required, required>40)
    }

}
