package com.bulusky.tv.core

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object LocalCrashReporter {
    fun install(logDir: File) {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                if (!logDir.exists()) logDir.mkdirs()
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val content = "[$ts] Thread: ${thread.name}\n$sw\n---\n"
                File(logDir, "bulusky_crash.log").appendText(content)
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }
}
