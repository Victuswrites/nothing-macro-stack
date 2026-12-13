package com.nothingmacrostack

import org.junit.Assert.*
import org.junit.Test

class CameraRegressionTest {
    @Test fun sampleHandlesOddDimensionsAndRotation() {
        assertEquals(1, PhotoDecoder.sampleFor(320, 240, 320))
        assertEquals(2, PhotoDecoder.sampleFor(640, 320, 320))
        assertEquals(4, PhotoDecoder.sampleFor(641, 320, 320))
        assertEquals(4, PhotoDecoder.sampleFor(320, 641, 320))
        assertEquals(4, PhotoDecoder.sampleFor(6144, 6144, 1800))
    }

    @Test fun focusClockMustBeMonotonic() {
        val gate = FocusGate(4f, .1f, null, 90)
        fun tick(ms: Long) = gate.settled(4f, false, ms * 1_000_000)
        assertFalse(tick(100))
        assertFalse(tick(170))
        assertFalse(tick(140))
        assertFalse(tick(195))
        assertTrue(tick(230))
    }

    @Test fun duplicateTimestampCannotConfirmFocus() {
        val gate = FocusGate(3f,.1f,null,0)
        assertFalse(gate.settled(3f,false,100L))
        assertFalse(gate.settled(3f,false,100L))
        assertTrue(gate.settled(3f,false,101L))
    }

    @Test fun allBracketCountsStayInOrderAndIncludeNearPlane() {
        for (count in 3..40) for (span in listOf(.01f, 1f, 5f, 10f)) {
            val steps = FocusStackPlan.generateRange(10f,count,10f-span,10f)
            assertEquals(count,steps.size)
            assertEquals(10f-span,steps.first(),0f)
            assertEquals(10f,steps.last(),0f)
            assertTrue(steps.zipWithNext().all { (far, near) -> far < near })
        }
    }
}
