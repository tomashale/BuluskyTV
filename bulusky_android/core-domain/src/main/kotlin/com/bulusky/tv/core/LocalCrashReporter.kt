package com.bulusky.tv.core

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 本地崩溃/异常日志（v21 轮转+脱敏）：
 * 单文件上限 512KB、保留 3 份（bulusky_crash.log/.1/.2），
 * 超限轮转不无限增长；写入前脱敏——URL、IP、凭据/token
 * 一律不落盘，只留异常类与堆栈帧定位问题。
 */
object LocalCrashReporter {
    const val LOG_FILE_NAME = "bulusky_crash.log"
    private const val MAX_FILE_BYTES = 512L * 1024
    private const val MAX_ROTATIONS = 2 // .1/.2，加上当前文件共 3 份
    private const val MAX_ENTRY_CHARS = 8_000
    private const val MAX_FRAMES = 40

    fun install(logDir: File) {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                append(logDir, "Crash thread=${thread.name}", throwable)
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    /** 追加一条异常日志（轮转+脱敏）；供扫描/刮削等非崩溃异常共用同一文件。 */
    @Synchronized
    fun append(logDir: File, tag: String, throwable: Throwable) {
        runCatching {
            if (!logDir.exists()) logDir.mkdirs()
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(Date())
            val frames = throwable.stackTrace.take(MAX_FRAMES)
                .joinToString("\n") {
                    "  at ${it.className}.${it.methodName}" +
                        "(${it.fileName}:${it.lineNumber})"
                }
            // 只写异常类名与脱敏后的消息摘要；cause 链同口径。
            val causes = generateSequence(throwable) { it.cause }
                .take(4)
                .joinToString(" <- ") { t ->
                    t.javaClass.name + ": " +
                        redact(t.message.orEmpty()).take(200)
                }
            val entry = ("[$ts] ${redact(tag)}\n$causes\n$frames\n---\n")
                .take(MAX_ENTRY_CHARS)
            val file = File(logDir, LOG_FILE_NAME)
            rotateIfNeeded(logDir, file, entry.toByteArray(Charsets.UTF_8).size)
            file.appendText(entry, Charsets.UTF_8)
        }
    }

    private fun rotateIfNeeded(logDir: File, file: File, incomingBytes: Int) {
        if (!file.exists() ||
            file.length() + incomingBytes <= MAX_FILE_BYTES
        ) return
        // .1 -> .2（覆盖最旧），当前 -> .1；改名失败则截断当前文件兜底。
        for (i in MAX_ROTATIONS downTo 1) {
            val src = if (i == 1) file else File(logDir, "$LOG_FILE_NAME.${i - 1}")
            val dst = File(logDir, "$LOG_FILE_NAME.$i")
            runCatching {
                if (dst.exists()) dst.delete()
                if (src.exists() && !src.renameTo(dst) && i == 1) {
                    src.writeText("", Charsets.UTF_8)
                }
            }
        }
    }

    /**
     * 脱敏：URL（含 userinfo/query）、IPv4、Authorization/Bearer/Basic、
     * password/token/api_key 等键值、长十六进制/Base64 串一律抹除。
     * 读旧日志时也应过一遍（CrashLogManager 已接）。
     */
    fun redact(text: String): String {
        var s = text
        s = s.replace(Regex("(?i)https?://\\S+"), "[url]")
        s = s.replace(Regex("(?i)(content|file)://\\S+"), "[url]")
        s = s.replace(
            Regex("(?i)(authorization|proxy-authorization|cookie)\\s*[:=]\\s*\\S+"),
            "$1=[redacted]"
        )
        s = s.replace(Regex("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9+/=._-]+"), "$1 [redacted]")
        s = s.replace(
            Regex("(?i)(password|passwd|pwd|token|api[_-]?key|secret|access[_-]?token)\\s*[:=]\\s*[^\\s&,;]+"),
            "$1=[redacted]"
        )
        s = s.replace(Regex("\\b\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?\\b"), "[ip]")
        // 长令牌样串（32+ 位十六进制或 Base64）抹除，短哈希/行号不受影响。
        s = s.replace(Regex("\\b[0-9a-fA-F]{32,}\\b"), "[token]")
        s = s.replace(Regex("\\b[A-Za-z0-9+/]{40,}={0,2}\\b"), "[token]")
        return s
    }
}
