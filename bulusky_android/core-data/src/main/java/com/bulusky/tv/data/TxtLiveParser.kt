package com.bulusky.tv.data

data class TxtLiveChannel(
    val name: String,
    val url: String,
    val group: String = "默认分组"
)

object TxtLiveParser {
    private fun isPlayableUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("rtsp://") || lower.startsWith("rtmp://") ||
            lower.startsWith("udp://") || lower.startsWith("rtp://")
    }

    fun parse(rawText: String): List<TxtLiveChannel> {
        val cleaned = rawText.removePrefix("\uFEFF")
        var currentGroup = "默认分组"
        val channels = mutableListOf<TxtLiveChannel>()
        val seen = mutableSetOf<String>()

        for (rawLine in cleaned.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("//") || (line.startsWith("#") && !line.lowercase().contains("#genre#"))) {
                continue
            }
            val norm = line.replace("，", ",")
            val idx = norm.indexOf(',')
            if (idx < 0) continue

            val name = norm.substring(0, idx).trim()
            val value = norm.substring(idx + 1).trim()
            if (value.equals("#genre#", ignoreCase = true)) {
                currentGroup = name.ifEmpty { "默认分组" }
                continue
            }
            for (part in value.split("#")) {
                val url = part.trim()
                if (!isPlayableUrl(url)) continue
                if (seen.add("$name|$url")) {
                    channels.add(TxtLiveChannel(name.ifEmpty { url }, url, currentGroup))
                }
            }
        }
        return channels
    }
}
