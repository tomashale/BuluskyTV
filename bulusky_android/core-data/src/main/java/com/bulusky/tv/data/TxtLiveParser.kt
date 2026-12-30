package com.bulusky.tv.data

import com.bulusky.tv.core.PlaybackUrlSafety

data class TxtLiveChannel(
    val name: String,
    val url: String,
    val group: String = "默认分组"
)

/** TXT 订阅原子解析结果：失败时调用方保留旧频道表。 */
data class TxtLiveParseOutcome(
    val success: Boolean,
    val channels: List<TxtLiveChannel>,
    val error: String = ""
)

object TxtLiveParser {
    private fun isPlayableUrl(url: String): Boolean =
        PlaybackUrlSafety.isPlayableStreamUrl(url)

    private val schemePrefixes = listOf(
        "http://", "https://", "rtsp://", "rtmp://", "udp://", "rtp://"
    )

    fun parse(rawText: String): List<TxtLiveChannel> {
        val cleaned = rawText.removePrefix("\uFEFF")
        var currentGroup = "默认分组"
        val channels = mutableListOf<TxtLiveChannel>()
        val seen = mutableSetOf<String>()

        for (rawLine in cleaned.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("//") ||
                (line.startsWith("#") && !line.lowercase().contains("#genre#"))
            ) {
                continue
            }
            val norm = line.replace("，", ",")
            // 分组行：名称,#genre#（名称本身可含逗号，取最后一个 ,#genre# 前缀）
            val genreIdx = norm.lowercase().lastIndexOf(",#genre#")
            if (genreIdx >= 0 &&
                norm.substring(genreIdx + 1).trim().equals("#genre#", ignoreCase = true)
            ) {
                currentGroup = norm.substring(0, genreIdx).trim().ifEmpty { "默认分组" }
                continue
            }
            // 频道行：名称,地址[#地址...]。名称可含逗号，因此以「,协议://」
            // 的位置切分，而不是第一个逗号。
            var splitIdx = -1
            for (scheme in schemePrefixes) {
                val idx = norm.lowercase().indexOf(",$scheme")
                if (idx >= 0 && (splitIdx < 0 || idx < splitIdx)) splitIdx = idx
            }
            if (splitIdx < 0) continue
            val name = norm.substring(0, splitIdx).trim()
            val value = norm.substring(splitIdx + 1).trim()
            // 多线路以 # 分隔，但地址本身的片段（# 后不是协议头）不能切断。
            for (part in splitMultiUrls(value)) {
                val url = part.trim()
                if (!isPlayableUrl(url)) continue
                if (seen.add("$name|$url")) {
                    channels.add(TxtLiveChannel(name.ifEmpty { url }, url, currentGroup))
                }
            }
        }
        return channels
    }

    private fun splitMultiUrls(value: String): List<String> {
        val parts = mutableListOf<String>()
        var start = 0
        var i = 0
        while (i < value.length) {
            if (value[i] == '#') {
                val rest = value.substring(i + 1).lowercase()
                if (schemePrefixes.any { rest.startsWith(it) }) {
                    parts.add(value.substring(start, i))
                    start = i + 1
                    i = start
                    continue
                }
            }
            i++
        }
        parts.add(value.substring(start))
        return parts
    }

    /** 原子解析：空内容或 0 频道整次判失败，调用方保留旧频道表。 */
    fun parseAtomic(rawText: String): TxtLiveParseOutcome {
        if (rawText.isBlank()) {
            return TxtLiveParseOutcome(false, emptyList(), "订阅内容为空，已保留原频道列表")
        }
        val channels = parse(rawText)
        return if (channels.isEmpty()) {
            TxtLiveParseOutcome(false, emptyList(), "未解析到可用频道，已保留原频道列表")
        } else {
            TxtLiveParseOutcome(true, channels)
        }
    }
}
