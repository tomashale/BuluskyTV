package com.bulusky.tv.core

import android.os.SystemClock

/**
 * 全局交互防连点与节流守卫：
 * 保证所有按钮点击立即响应的同时，拦截误触导致的重复请求或页面连跳。
 */
object UiInteractionGuard {
    private var lastClickTimeMs: Long = 0L
    private var lastKey: String = ""

    fun canTrigger(key: String = "global", intervalMs: Long = 350L): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (key == lastKey && (now - lastClickTimeMs) < intervalMs) {
            return false
        }
        lastKey = key
        lastClickTimeMs = now
        return true
    }
}
