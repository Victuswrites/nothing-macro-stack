package com.nothingmacrostack

import android.view.KeyEvent

/** Paired Bluetooth HID shutters commonly emit both Enter and volume in one press. */
internal class RemoteShutter {
    private var lastPress: Long? = null

    fun accepts(code: Int) = when (code) {
        KeyEvent.KEYCODE_CAMERA, KeyEvent.KEYCODE_VOLUME_UP,
        KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_ENTER -> true
        else -> false
    }

    fun shouldTrigger(repeatCount: Int, timeMs: Long): Boolean {
        if (repeatCount != 0) return false
        val previous = lastPress
        if (previous != null && timeMs - previous < 450L) return false
        lastPress = timeMs
        return true
    }
}
