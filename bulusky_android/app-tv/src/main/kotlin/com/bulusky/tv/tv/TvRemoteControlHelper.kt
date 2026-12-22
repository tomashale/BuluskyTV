package com.bulusky.tv.tv

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

class TvRemoteControlHelper(
    private val exitIntervalMs: Long = 2000L,
    private val digitCommitDelayMs: Long = 1200L
) {
    private var lastBackPressTime: Long = 0L
    private val digitBuffer = StringBuilder()
    private val handler = Handler(Looper.getMainLooper())
    private var pendingCommit: Runnable? = null

    fun shouldExitOnBack(): Boolean {
        val now = System.currentTimeMillis()
        return if (now - lastBackPressTime <= exitIntervalMs) {
            lastBackPressTime = 0L
            true
        } else {
            lastBackPressTime = now
            false
        }
    }

    fun handleDigitKey(
        keyCode: Int,
        onPreviewChanged: (String) -> Unit,
        onCommitChannelNumber: (Int) -> Unit
    ): Boolean {
        val digit = when (keyCode) {
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> 0
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> 1
            KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> 2
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> 3
            KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> 4
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> 5
            KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> 6
            KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> 7
            KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> 8
            KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> 9
            else -> return false
        }
        if (digitBuffer.length >= 3) digitBuffer.clear()
        digitBuffer.append(digit)
        onPreviewChanged(digitBuffer.toString())

        pendingCommit?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            val number = digitBuffer.toString().toIntOrNull()
            digitBuffer.clear()
            onPreviewChanged("")
            if (number != null && number > 0) onCommitChannelNumber(number)
        }
        pendingCommit = runnable
        handler.postDelayed(runnable, digitCommitDelayMs)
        return true
    }

    fun clearPendingDigits() {
        pendingCommit?.let { handler.removeCallbacks(it) }
        pendingCommit = null
        digitBuffer.clear()
    }
}
