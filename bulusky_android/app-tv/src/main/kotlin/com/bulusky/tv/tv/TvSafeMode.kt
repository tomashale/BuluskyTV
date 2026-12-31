package com.bulusky.tv.tv

import android.content.Context

/**
 * TV 崩溃安全模式（模块化、零 UI 依赖）：
 *
 * - 每次未捕获异常在交回既有处理器（LocalCrashReporter 写崩溃日志）之前，
 *   先把崩溃时刻同步落盘（commit，进程随即被系统杀掉也不能丢）；
 * - 下一次启动 [beginLaunch] 统计最近 [WINDOW_MS]（10 分钟）内的崩溃次数，
 *   达到 [CRASH_THRESHOLD]（2 次）即本次进程进入安全模式：调用方据此关闭
 *   液态玻璃（Haze 模糊）、在线刮削、自动起播/自动下一集等高风险路径，
 *   只保留最基础的浏览与手动播放，让用户能进设置排查而不是崩溃循环；
 * - 本次运行稳定达到调用方定义的干净运行时长后调用 [markCleanRun]，
 *   清空崩溃计数，下一次启动恢复正常模式；
 * - 安全模式只影响本次进程的生效值，绝不改写用户自己的玻璃/刮削/自动
 *   播放偏好（刮削开关被临时挂起时用 [scrapingSuspended] 记账，干净运行
 *   后由调用方恢复，见 TvMainActivity 接线）。
 *
 * 诚实边界：只能统计经默认未捕获异常处理器走的 Java/Kotlin 崩溃；
 * native 崩溃、ANR 被系统杀进程、用户强停不计入（无可靠落盘时机）。
 * 时钟用墙钟，系统时间被大幅回拨时窗口统计可能偏宽松，不误触发。
 */
object TvSafeMode {
    private const val PREF = "bulusky_tv_safe_mode"
    private const val KEY_CRASH_TIMES = "crash_times_ms"
    private const val KEY_SCRAPING_SUSPENDED = "scraping_suspended_by_safe_mode"

    /** 崩溃统计窗口：10 分钟。 */
    const val WINDOW_MS: Long = 10L * 60L * 1000L

    /** 窗口内达到该崩溃次数，下一次启动进入安全模式。 */
    const val CRASH_THRESHOLD: Int = 2

    /** 稳定运行多久算一次干净运行（调用方计时后调 [markCleanRun]）。 */
    const val CLEAN_RUN_MS: Long = 60_000L

    @Volatile
    var isSafeMode: Boolean = false
        private set

    @Volatile
    private var launchEvaluated = false

    @Volatile
    private var handlerInstalled = false

    /**
     * 进程启动时调用一次（Activity.onCreate 尽早，且在 LocalCrashReporter
     * 安装之后，以便链式交回它写日志）。同一进程内重复调用（Activity
     * 重建）返回同一结论，不重复计数、不重复装处理器。
     *
     * @return 本次进程是否处于安全模式。
     */
    @Synchronized
    fun beginLaunch(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!launchEvaluated) {
            launchEvaluated = true
            val now = System.currentTimeMillis()
            val recent = readCrashTimes(appContext).filter { now - it in 0..WINDOW_MS }
            // 顺手修剪过期记录，避免无限累积。
            writeCrashTimes(appContext, recent)
            isSafeMode = recent.size >= CRASH_THRESHOLD
        }
        installCrashCounter(appContext)
        return isSafeMode
    }

    /** 最近窗口内的崩溃次数（诊断展示用；不改变状态）。 */
    fun recentCrashCount(context: Context): Int {
        val now = System.currentTimeMillis()
        return readCrashTimes(context.applicationContext)
            .count { now - it in 0..WINDOW_MS }
    }

    /**
     * 本次运行已稳定达到干净运行标准：清空崩溃计数，下一次启动恢复
     * 正常模式。本次进程的 [isSafeMode] 保持不变（玻璃/自动播放等到
     * 下次启动再恢复，避免运行中途界面形态跳变）；刮削挂起记账由
     * 调用方在恢复开关后用 [setScrapingSuspended] 清除。
     */
    fun markCleanRun(context: Context) {
        writeCrashTimes(context.applicationContext, emptyList())
    }

    /** 安全模式是否临时挂起了用户原本开启的在线刮削（待恢复记账）。 */
    fun scrapingSuspended(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_SCRAPING_SUSPENDED, false)

    fun setScrapingSuspended(context: Context, suspended: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SCRAPING_SUSPENDED, suspended)
            .commit()
    }

    @Synchronized
    private fun installCrashCounter(appContext: Context) {
        if (handlerInstalled) return
        handlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // 先同步落盘计数，再交回既有处理器（LocalCrashReporter 写日志
            // 并交回系统）；计数失败绝不能吞掉崩溃本身。
            runCatching { recordCrash(appContext) }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                // 无既有处理器时保持系统默认行为：杀进程，避免僵尸进程。
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    private fun recordCrash(appContext: Context) {
        val now = System.currentTimeMillis()
        val recent = readCrashTimes(appContext)
            .filter { now - it in 0..WINDOW_MS } + now
        writeCrashTimes(appContext, recent)
    }

    private fun readCrashTimes(appContext: Context): List<Long> {
        val raw = appContext
            .getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_CRASH_TIMES, "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.split(',').mapNotNull { it.trim().toLongOrNull() }
    }

    private fun writeCrashTimes(appContext: Context, times: List<Long>) {
        // commit 同步写：崩溃路径上进程马上被杀，apply 异步写会丢计数。
        appContext
            .getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CRASH_TIMES, times.joinToString(","))
            .commit()
    }
}
