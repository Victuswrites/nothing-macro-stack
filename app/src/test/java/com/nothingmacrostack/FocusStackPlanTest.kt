package com.nothingmacrostack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusStackPlanTest {
    @Test
    fun generatesMonotonicSequenceIncludingBothEndpoints() {
        val steps = FocusStackPlan.generate(10f, 5)
        assertEquals(5, steps.size)
        assertEquals(0f, steps.first(), 0f)
        assertEquals(10f, steps.last(), 0.0001f)
        assertTrue(steps.zipWithNext().all { (a, b) -> b > a })
    }

    @Test
    fun supportsMaximumFrameCount() {
        val steps = FocusStackPlan.generate(10f, 40)
        assertEquals(40, steps.size)
        assertEquals(40, steps.distinct().size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnsupportedFrameCount() {
        FocusStackPlan.generate(10f, 2)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMissingManualFocusRange() {
        FocusStackPlan.generate(0f, 5)
    }
}
