package com.bulusky.tv.tv

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 挂载诊断脱敏导出（模块化，可整文件移除）：
 * 导出 TXT 只含白名单字段——挂载类型、逐项结果、耗时、
 * 错误码、缓存扫描计数。构造上不接收 TvMount 本体，
 * 地址/账号/密码/令牌/挂载名无从进入导出内容；
 * 另对每个文本字段做 URL/IP/邮箱形态兜底剥离。
 * 导出/分享失败只回报失败，绝不动挂载记录与扫描缓存。
 */

/** 一行诊断导出：只有检查名/结果/耗时/错误码，无地址账号。 */
internal data class TvMountDiagnosticExportRow(
    val checkLabel: String,
    val resultLabel: String,
    val elapsedMs: Long? = null,
    val errorCode: String? = null
)

/** 兜底剥离：URL、IPv4、邮箱形态一律去掉，限长防异常文本灌入。 */
internal fun tvSanitizeDiagnosticExportField(raw: String): String {
    val cleaned = raw
        .replace(Regex("""(?i)\b(?:https?|smb|content|file|webdav|davs)://\S+"""), "")
        .replace(Regex("""\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b"""), "")
        .replace(Regex("""\S+@\S+"""), "")
        .replace(Regex("""[\r\n\t]+"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim(' ', '：', ':', '·', '-')
        .take(80)
    return cleaned.ifBlank { "-" }
}

/**
 * 组装脱敏 TXT。[scanCount] 为该挂载缓存条目数（真实计数，
 * 读不到传 null 显示 unknown，绝不拿 0 冒充）。
 */
internal fun tvBuildDesensitizedDiagnosticTxt(
    mountTypeLabel: String,
    overallLabel: String,
    rows: List<TvMountDiagnosticExportRow>,
    scanCount: Int?,
    generatedAtMs: Long = System.currentTimeMillis()
): String {
    val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        .format(Date(generatedAtMs))
    val totalElapsedMs = rows.mapNotNull { it.elapsedMs }.sum()
    return buildString {
        appendLine("Bulusky mount diagnostic (desensitized)")
        appendLine("generated_at: $stamp")
        appendLine(
            "mount_type: " +
                tvSanitizeDiagnosticExportField(mountTypeLabel)
        )
        appendLine(
            "overall_result: " +
                tvSanitizeDiagnosticExportField(overallLabel)
        )
        appendLine("scan_count_cached: ${scanCount?.toString() ?: "unknown"}")
        appendLine("total_elapsed_ms: $totalElapsedMs")
        appendLine("note: no address, account, password or token included")
        appendLine("---")
        rows.forEach { row ->
            appendLine(
                "check=" + tvSanitizeDiagnosticExportField(row.checkLabel) +
                    " result=" +
                    tvSanitizeDiagnosticExportField(row.resultLabel) +
                    " elapsed_ms=" + (row.elapsedMs?.toString() ?: "-") +
                    " error_code=" +
                    tvSanitizeDiagnosticExportField(row.errorCode.orEmpty())
            )
        }
    }
}

/** 写出脱敏 TXT 到应用目录 diagnostics/（与既有导出同目录）。 */
internal fun tvWriteDesensitizedDiagnosticTxt(
    context: Context,
    txt: String
): File {
    val dir = File(context.filesDir, "diagnostics").apply { mkdirs() }
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
        .format(Date())
    val file = File(dir, "mount-diagnostic-$stamp.txt")
    file.writeText(txt, Charsets.UTF_8)
    return file
}

/**
 * 拉起系统分享（text/plain + FileProvider 只读授权）。
 * authority 沿用手机端约定 packageName + ".fileprovider"；
 * TV 端 Manifest/file_paths 未在本批文件内，配置缺失或无分享
 * 目标时返回失败原因文案，调用方保留已导出文件路径展示，
 * 不假装分享成功。
 */
internal fun tvShareDiagnosticTxt(context: Context, file: File): String? {
    return runCatching {
        val uri = FileProvider.getUriForFile(
            context, context.packageName + ".fileprovider", file
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "分享诊断 TXT").apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_TASK
            )
        }
        context.startActivity(chooser)
        null
    }.getOrElse {
        "分享未拉起（FileProvider 未配置或无可用分享目标），文件已导出到应用目录"
    }
}
