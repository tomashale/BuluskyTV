package com.bulusky.tv.mobile

import com.bulusky.tv.data.EnhancedEpgEngine
import com.bulusky.tv.data.NativeEpgProgram
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * 手机端 EPG：复用 core-data EnhancedEpgEngine（XMLTV 拉取/gzip/磁盘缓存/模糊匹配），
 * 地址来自订阅 x-tvg-url / JSON epg 字段或设置里手动填写。
 * 拉取失败如实报错，绝不编造节目。
 */
class MobileEpg(cacheDir: File) {
    private val engine = EnhancedEpgEngine(File(cacheDir, "epg"))

    var programCount: Int = 0
        private set
    var lastError: String? = null
        private set

    /** 同步拉取解析（须在 IO 线程）；返回节目条数，失败抛异常由调用方提示。 */
    fun refresh(url: String, force: Boolean): Int {
        val count = engine.loadUrl(url.trim(), forceRefresh = force)
        programCount = count
        lastError = if (count == 0) "节目单为空，请检查 EPG 地址" else null
        return count
    }

    /** 频道当前 + 下一档（真实节目单数据；无数据返回 null，UI 不显示）。 */
    fun nowNext(tvgId: String, channelName: String, nowMs: Long = System.currentTimeMillis()): Pair<NativeEpgProgram?, NativeEpgProgram?> {
        if (programCount == 0) return null to null
        val programs = engine.lookup(tvgId.ifBlank { null }, channelName)
            .mapNotNull { prog -> parseXmltvTime(prog.start)?.let { start -> Triple(start, parseXmltvTime(prog.stop) ?: Long.MAX_VALUE, prog) } }
            .sortedBy { it.first }
        if (programs.isEmpty()) return null to null
        val current = programs.lastOrNull { it.first <= nowMs && nowMs < it.second }?.third
        val next = programs.firstOrNull { it.first > nowMs }?.third
        return current to next
    }

    /** 当前节目进度 0..1（真实 XMLTV 起止时间；无当前节目返回 null，UI 不画假进度）。 */
    fun nowProgress(tvgId: String, channelName: String, nowMs: Long = System.currentTimeMillis()): Float? {
        if (programCount == 0) return null
        val programs = engine.lookup(tvgId.ifBlank { null }, channelName)
        for (prog in programs) {
            val start = parseXmltvTime(prog.start) ?: continue
            val stop = parseXmltvTime(prog.stop) ?: continue
            if (nowMs in start until stop && stop > start) {
                return ((nowMs - start).toFloat() / (stop - start).toFloat()).coerceIn(0f, 1f)
            }
        }
        return null
    }

    fun nowNextText(tvgId: String, channelName: String): String {
        val (current, next) = nowNext(tvgId, channelName)
        val parts = mutableListOf<String>()
        current?.let { parts.add("正在播：${it.title}") }
        next?.let { parts.add("下一档 ${formatClock(it.start)} ${it.title}") }
        return parts.joinToString(" · ")
    }

    companion object {
        /** XMLTV 时间 "20261229120000 +0800" / 无时区两种形态。 */
        fun parseXmltvTime(raw: String): Long? {
            val text = raw.trim()
            if (text.length < 14) return null
            val patterns = listOf("yyyyMMddHHmmss Z", "yyyyMMddHHmmss")
            for (pattern in patterns) {
                val parsed = runCatching {
                    SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }.parse(text)?.time
                }.getOrNull()
                if (parsed != null) return parsed
            }
            return null
        }

        fun formatClock(raw: String): String {
            val ms = parseXmltvTime(raw) ?: return ""
            return SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date(ms))
        }
    }
}
