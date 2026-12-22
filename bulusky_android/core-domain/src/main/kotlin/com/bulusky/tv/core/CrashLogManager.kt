package com.bulusky.tv.core

import java.io.File

object CrashLogManager {
    private const val LOG_FILE_NAME = "bulusky_crash.log"

    fun readLatestSummary(logDir: File, maxLines: Int = 40): String {
        val file = File(logDir, LOG_FILE_NAME)
        if (!file.exists()) return "暂无崩溃记录"
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        if (lines.isEmpty()) return "暂无崩溃记录"
        return lines.takeLast(maxLines).joinToString("\n")
    }

    fun clearLogs(logDir: File): Boolean {
        val file = File(logDir, LOG_FILE_NAME)
        return if (file.exists()) file.delete() else true
    }
}
