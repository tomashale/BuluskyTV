package com.bulusky.tv.core

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bulusky TV 极致秒开调度器：
 * - Stage 0 (onCreate): 仅保留首帧 UI 框架，禁止 IO / 网络 / ServerSocket
 * - Stage 1 (First Frame Rendered): 异步加载本地缓存并恢复上次页面
 * - Stage 2 (Idle + 800ms~1500ms): 后台线程预加载播放器核心、局域网服务与网络增量更新
 */
object StartupOptimizer {
    private const val TAG = "BuluskyStartup"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "Bulusky-Startup-IO").apply {
            priority = Thread.NORM_PRIORITY - 1
            isDaemon = true
        }
    }
    private val firstFrameReported = AtomicBoolean(false)
    private var appStartTimeMs: Long = SystemClock.elapsedRealtime()

    fun markAppStart() {
        appStartTimeMs = SystemClock.elapsedRealtime()
        firstFrameReported.set(false)
    }

    fun markFirstFrameDrawn(screenName: String) {
        if (firstFrameReported.compareAndSet(false, true)) {
            val cost = SystemClock.elapsedRealtime() - appStartTimeMs
            Log.i(TAG, "TTID [$screenName] 首帧显示耗时: ${cost}ms")
        }
    }

    /**
     * 在首帧绘制完成后于后台低优先级线程池执行任务，不阻塞 UI 交互
     */
    fun runOffMainAfterFirstFrame(delayMs: Long = 0L, taskName: String, block: () -> Unit) {
        mainHandler.postDelayed({
            ioExecutor.execute {
                val t0 = SystemClock.elapsedRealtime()
                try {
                    block()
                    Log.d(TAG, "后台任务完成 [$taskName]: ${SystemClock.elapsedRealtime() - t0}ms")
                } catch (e: Throwable) {
                    Log.w(TAG, "后台任务异常 [$taskName]: ${e.message}")
                }
            }
        }, delayMs)
    }
}
