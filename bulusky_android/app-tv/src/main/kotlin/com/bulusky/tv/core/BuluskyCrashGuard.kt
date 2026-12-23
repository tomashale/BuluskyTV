package com.bulusky.tv.core

import android.util.Log

/**
 * 关键操作异常隔离守卫：
 * 用于包裹播放器切换、订阅解析、图片解码等高风险路径，确保异常只记录日志并降级恢复。
 */
object BuluskyCrashGuard {
    private const val TAG = "BuluskyGuard"

    inline fun <T> runSafe(
        scope: String,
        fallback: T,
        block: () -> T
    ): T {
        return try {
            block()
        } catch (t: Throwable) {
            Log.e(TAG, "[$scope] 异常已拦截并安全降级: ${t.message}", t)
            fallback
        }
    }
}
