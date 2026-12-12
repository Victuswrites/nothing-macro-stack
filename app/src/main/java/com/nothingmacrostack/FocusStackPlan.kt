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
}
