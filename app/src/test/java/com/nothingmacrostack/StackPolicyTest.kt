package com.nothingmacrostack

import org.junit.Assert.*
import org.junit.Test

class StackPolicyTest {
    @Test fun wholeSequenceIncludesBothEndpoints() {
        for (count in listOf(3, 12, 20, 21, 40, 64, 88)) {
            val frames = (1..count).toList()
            val kept = fullBracket(frames)
            assertEquals(1, kept.first())
            assertEquals(count, kept.last())
            assertEquals(minOf(64, count), kept.distinct().size)
            if (count <= 64) assertEquals(frames, kept)
        }
    }

    @Test fun movingMissingAndDuplicateResultsRestartSettling() {
        val g = FocusGate(5f, .1f, 4.99f, 90)
        assertFalse(g.settled(5f,false,0))
        assertFalse(g.settled(5f,true,100_000_000))
        assertFalse(g.settled(4.99f,false,200_000_000))
        assertFalse(g.settled(5f,false,220_000_000))
        assertFalse(g.settled(null,false,320_000_000))
        assertFalse(g.settled(5f,false,400_000_000))
        assertFalse(g.settled(5f,false,489_000_000))
        assertTrue(g.settled(5f,false,490_000_000))
    }

    @Test fun aDriftingLensMustStabilize() {
        val g = FocusGate(6f,.1f,null,90)
        assertFalse(g.settled(6.08f,false,0))
        assertFalse(g.settled(5.98f,false,100_000_000))
        assertTrue(g.settled(6f,false,200_000_000))
    }

    @Test fun avoidUnsupportedMacroClaims() {
        fun rank(manual: Boolean, cal: String, af: Boolean = false, other: Boolean = true) =
            MacroPolicy.rank(other, af, manual, 16f, 10f, cal, "Calibrated")
        assertEquals(0,rank(false,"Calibrated"))
        assertEquals(0,rank(true,"Uncalibrated"))
        assertEquals(0,rank(true,"Calibrated",true,false))
        assertTrue(rank(true,"Calibrated") > rank(false,"Approximate",true))
        assertTrue(rank(true,"Approximate",true)>0)
    }

    @Test fun fineStripesSurviveAndOutscoreBlurAndHotPixels() {
        val w = 63
        val sharp = FloatArray(w*w) { if (it % 3 == 0) 200f else 50f }
        val soft = FocusMetrics.boxBlur(sharp,w,w,1)
        val hot = FloatArray(w*w) { 100f }.apply { this[size/2] = 255f }
        fun score(image: FloatArray) = FocusMetrics.focusEnergy(image,w,w)[image.size/2]
        assertTrue(score(sharp) > 10f)
        assertTrue(score(sharp) > 5 * score(hot))
        assertEquals(0f,score(soft),.0001f)
    }

    @Test fun sharpEdgeBeatsDefocusedEdge() {
        val w = 81
        val edge = FloatArray(w*w) { if ((it % w) < w/2) 140f else 65f }
        val blur = FocusMetrics.boxBlur(edge,w,w,5)
        val center = edge.size/2
        assertTrue(FocusMetrics.focusEnergy(edge,w,w)[center] > FocusMetrics.focusEnergy(blur,w,w)[center])
    }
}
