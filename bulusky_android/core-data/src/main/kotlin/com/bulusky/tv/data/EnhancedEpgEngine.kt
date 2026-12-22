package com.bulusky.tv.data

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

data class NativeEpgProgram(
    val channelId: String,
    val title: String,
    val start: String,
    val stop: String,
    val description: String = ""
)

/**
 * Item 3: Enhanced XMLTV EPG engine with gzip decompression, TTL disk cache, and fuzzy matching.
 */
class EnhancedEpgEngine(
    private val cacheDir: File,
    private val ttlMillis: Long = 6L * 60L * 60L * 1000L
) {
    private val exactMap = mutableMapOf<String, MutableList<NativeEpgProgram>>()
    private val fuzzyMap = mutableMapOf<String, MutableList<NativeEpgProgram>>()

    fun loadUrl(url: String, forceRefresh: Boolean = false): Int {
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val cacheFile = File(cacheDir, "epg_${sha256Short(url)}.xml")
        val bytes = if (!forceRefresh && cacheFile.exists() &&
            (System.currentTimeMillis() - cacheFile.lastModified() < ttlMillis)
        ) {
            cacheFile.readBytes()
        } else {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 25_000
                setRequestProperty("User-Agent", "BuluskyTV/1.0 (Android)")
            }
            val raw = conn.inputStream.use { it.readBytes() }
            val xmlBytes = decompressIfGzip(raw)
            cacheFile.writeBytes(xmlBytes)
            xmlBytes
        }
        return parseBytes(bytes)
    }

    fun parseBytes(raw: ByteArray): Int {
        val xmlBytes = decompressIfGzip(raw)
        exactMap.clear()
        fuzzyMap.clear()

        val displayNames = mutableMapOf<String, MutableList<String>>()
        val programs = mutableListOf<NativeEpgProgram>()

        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")

        var event = parser.eventType
        var currentChannelId = ""
        var currentProgChannel = ""
        var currentStart = ""
        var currentStop = ""
        var currentTitle = ""
        var currentDesc = ""
        var insideTag = ""

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    insideTag = parser.name
                    when (parser.name) {
                        "channel" -> currentChannelId = parser.getAttributeValue(null, "id").orEmpty().trim()
                        "programme" -> {
                            currentProgChannel = parser.getAttributeValue(null, "channel").orEmpty().trim()
                            currentStart = parser.getAttributeValue(null, "start").orEmpty().trim()
                            currentStop = parser.getAttributeValue(null, "stop").orEmpty().trim()
                            currentTitle = ""
                            currentDesc = ""
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    val t = parser.text?.trim().orEmpty()
                    if (t.isNotEmpty()) {
                        when (insideTag) {
                            "display-name" -> if (currentChannelId.isNotEmpty()) {
                                displayNames.getOrPut(currentChannelId) { mutableListOf() }.add(t)
                            }
                            "title" -> if (currentProgChannel.isNotEmpty() && currentTitle.isEmpty()) currentTitle = t
                            "desc" -> if (currentProgChannel.isNotEmpty() && currentDesc.isEmpty()) currentDesc = t
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "programme" && currentProgChannel.isNotEmpty() && currentTitle.isNotEmpty()) {
                        programs.add(NativeEpgProgram(currentProgChannel, currentTitle, currentStart, currentStop, currentDesc))
                        currentProgChannel = ""
                    } else if (parser.name == "channel") {
                        currentChannelId = ""
                    }
                    insideTag = ""
                }
            }
            event = parser.next()
        }

        for (prog in programs) {
            exactMap.getOrPut(prog.channelId.lowercase()) { mutableListOf() }.add(prog)
            val nId = normalizeChannelKey(prog.channelId)
            if (nId.isNotEmpty()) fuzzyMap.getOrPut(nId) { mutableListOf() }.add(prog)
            displayNames[prog.channelId]?.forEach { dn ->
                val nDn = normalizeChannelKey(dn)
                if (nDn.isNotEmpty()) fuzzyMap.getOrPut(nDn) { mutableListOf() }.add(prog)
            }
        }
        return programs.size
    }

    fun lookup(tvgId: String? = null, channelName: String? = null): List<NativeEpgProgram> {
        if (!tvgId.isNullOrBlank()) {
            exactMap[tvgId.trim().lowercase()]?.let { return it }
            fuzzyMap[normalizeChannelKey(tvgId)]?.let { return it }
        }
        if (!channelName.isNullOrBlank()) {
            fuzzyMap[normalizeChannelKey(channelName)]?.let { return it }
        }
        return emptyList()
    }

    private fun decompressIfGzip(raw: ByteArray): ByteArray {
        return if (raw.size >= 2 && raw[0] == 0x1F.toByte() && raw[1] == 0x8B.toByte()) {
            GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
        } else {
            raw
        }
    }

    private fun sha256Short(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    companion object {
        private val SUFFIX_REGEX = Regex(
            """(超高清|高清|标清|综合|频道|台|\buhd\b|\bfhd\b|\bhd\b|\bsd\b|\b4k\b|\b1080p\b|\b720p\b|\+)""",
            RegexOption.IGNORE_CASE
        )
    private val STRIP_REGEX = Regex("""[\s\-_·•()（）\[\]【】]+""")

        fun normalizeChannelKey(value: String): String {
            return value.trim().lowercase()
                .replace(SUFFIX_REGEX, "")
                .replace(STRIP_REGEX, "")
        }
    }
}
