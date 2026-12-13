package com.nothingmacrostack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewFitTest {
    @Test fun fillsWithoutStretchOrEmptyBars() {
        for (rotation in listOf(0, 90, 180, 270)) for (sensor in listOf(90, 270)) {
            for ((w,h) in listOf(1080 to 1080, 1080 to 640, 800 to 1600)) {
                val (sx,sy) = previewFit(1440,1080,w,h,sensor,rotation)
                val turned = rotation % 180 != 0
                val width = sx * (if (turned) h else w)
                val height = sy * (if (turned) w else h)
                assertEquals(if (turned) 4f/3 else 3f/4, width / height, 0.0001f)
                assertTrue(width >= w - 0.01f && height >= h - 0.01f)
                assertEquals(1f, minOf(width/w,height/h),0.0001f)
            }
        }
    }

    @Test fun centersOnNativePixels() {
        assertEquals(SquareRegion(1024, 0, 6144), centerSquare(8192, 6144))
        assertEquals(SquareRegion(0, 1024, 6144), centerSquare(6144, 8192))
        assertEquals(SquareRegion(0, 0, 3072), centerSquare(3072, 3072))
        assertEquals(SquareRegion(1, 0, 3000), centerSquare(3003, 3000))
    }
}
