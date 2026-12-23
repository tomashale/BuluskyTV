package com.bulusky.tv.mobile.ai

import android.content.Context

/**
 * 设备端 AI 统一桥接层（预留 Gemini Nano / AICore / 厂商端侧能力）
 * 无端侧 AI 的老设备或电视盒子自动降级为本地关键词过滤。
 */
object OnDeviceAIBridge {
    fun isDeviceAISupported(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo("com.google.android.aicore", 0) != null
        } catch (_: Throwable) {
            false
        }
    }

    fun smartFilterChannels(query: String, channels: List<String>): List<String> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return channels
        return channels.filter { it.lowercase().contains(q) }
    }
}
