package com.nothingmacrostack

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class RemoteShutterTest {
    @Test fun filtersKeysAndSuppressesDuplicates() {
        val remote = RemoteShutter()
        assertTrue(remote.accepts(KeyEvent.KEYCODE_CAMERA))
        assertTrue(remote.accepts(KeyEvent.KEYCODE_VOLUME_UP))
        assertTrue(remote.accepts(KeyEvent.KEYCODE_VOLUME_DOWN))
        assertTrue(remote.accepts(KeyEvent.KEYCODE_ENTER))
        assertFalse(remote.accepts(KeyEvent.KEYCODE_BACK))
        assertTrue(remote.shouldTrigger(0, 100))
        assertFalse(remote.shouldTrigger(0, 130))
        assertFalse(remote.shouldTrigger(1, 700))
        assertTrue(remote.shouldTrigger(0, 1000))
    }
}
