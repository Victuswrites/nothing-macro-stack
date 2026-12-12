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

    @Test fun rangeIncludesEndpoints() {
        val steps = FocusStackPlan.generateRange(12f, 24, 5f, 11f)
        assertEquals(24, steps.size)
        assertEquals(5f, steps.first(), 0f)
        assertEquals(11f, steps.last(), 0f)
        assertTrue(steps.zipWithNext().all { (a,b) -> b > a })
    }
    @Test(expected = IllegalArgumentException::class)
    fun invalidRangeRejected() { FocusStackPlan.generateRange(10f, 12, 8f, 5f) }
    @Test fun autoSpacingGrowsWithRange() {
        val narrow = FocusStackPlan.opticalPlan(2f, 3f, 6f, 1.8f, 0.002f)
        val wide = FocusStackPlan.opticalPlan(2f, 10f, 6f, 1.8f, 0.002f)
        assertTrue(wide.frameCount >= narrow.frameCount)
        assertTrue(wide.limited)
        assertEquals(40, wide.frameCount)
    }
    @Test fun missingOpticsUsesDenseFallback() {
        val plan = FocusStackPlan.opticalPlan(2f, 3f, null, null, null)
        assertEquals(40, plan.frameCount)
        assertTrue(plan.limited)
    }
}
