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
}
