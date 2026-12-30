package com.bulusky.tv.core

import java.io.File

object CrashLogManager {
    private const val LOG_FILE_NAME = LocalCrashReporter.LOG_FILE_NAME

    /** 最新摘要：读当前文件尾部并脱敏（旧版未脱敏日志读出时也不暴露凭据/地址）。 */
    fun readLatestSummary(logDir: File, maxLines: Int = 40): String {
        val file = File(logDir, LOG_FILE_NAME)
        if (!file.exists()) return "暂无崩溃记录"
        val lines = runCatching { file.readLines(Charsets.UTF_8) }
            .getOrDefault(emptyList())
        if (lines.isEmpty()) return "暂无崩溃记录"
        return LocalCrashReporter.redact(
            lines.takeLast(maxLines).joinToString("\n")
        )
    }

    /** 清除全部轮转日志（当前 + .1/.2）。 */
    fun clearLogs(logDir: File): Boolean {
        var ok = true
        for (name in listOf(LOG_FILE_NAME, "$LOG_FILE_NAME.1", "$LOG_FILE_NAME.2")) {
            val file = File(logDir, name)
            if (file.exists() && !file.delete()) ok = false
        }
        return ok
    }
}
