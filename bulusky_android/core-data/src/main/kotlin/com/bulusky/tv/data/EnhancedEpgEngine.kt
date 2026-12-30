package com.bulusky.tv.data

import android.util.Xml
import com.bulusky.tv.core.PlaybackUrlSafety
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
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
 * XMLTV EPG 引擎：gzip 解压、TTL 磁盘缓存、模糊匹配。
 *
 * 第十四节第 5 项（CDATA 边界）：节目名/简介的文本按事件累积——单个 CDATA
 * 按字面保留；混合文本、相邻 CDATA、实体（&amp; 等）拆成的多个 TEXT/CDSECT
 * 事件全部拼接，不再只取第一段。旧实现用「字段为空才赋值」只保留第一段，
 * `<title><![CDATA[新闻]]>联播</title>` 会被截成「新闻」。
 *
 * 原子性：解析先落临时表，全部成功才替换内存表；拉取/解析失败保留旧 EPG
 * 与旧缓存文件。缓存写入走临时文件+备份+原子重命名，加载失败不覆盖。
 * 拉取只允许 http/https，重定向手动跟随且逐跳校验（第十四节第 6 项）。
 */
class EnhancedEpgEngine(
    private val cacheDir: File,
    private val ttlMillis: Long = 6L * 60L * 60L * 1000L
) {
    @Volatile
    private var exactMap: Map<String, List<NativeEpgProgram>> = emptyMap()

    @Volatile
    private var fuzzyMap: Map<String, List<NativeEpgProgram>> = emptyMap()

    /**
     * 拉取并解析 EPG，返回节目数。失败（网络/重定向不合法/解析错误）时
     * 保留旧内存表与旧缓存：有可用缓存则解析缓存，否则返回 -1。
     */
    fun loadUrl(url: String, forceRefresh: Boolean = false): Int {
        if (!PlaybackUrlSafety.isHttpUrl(url)) return -1
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val cacheFile = File(cacheDir, "epg_${sha256Short(url)}.xml")
        val backupFile = File(cacheDir, cacheFile.name + ".bak")
        val cacheFresh = cacheFile.exists() &&
            (System.currentTimeMillis() - cacheFile.lastModified() < ttlMillis)
        if (!forceRefresh && cacheFresh) {
            val cached = runCatching { cacheFile.readBytes() }.getOrNull()
            if (cached != null) {
                val count = parseBytes(cached)
                if (count >= 0) return count
            }
            // 缓存损坏：继续走网络拉取，不把坏缓存当结果。
        }
        val fetched = runCatching { fetchFollowingRedirects(url) }.getOrNull()
        if (fetched != null) {
            val count = parseBytes(fetched)
            if (count >= 0) {
                writeCacheAtomically(cacheFile, backupFile, decompressIfGzip(fetched))
                return count
            }
        }
        // 拉取或新内容解析失败：回退旧缓存（主缓存优先，备份次之），旧表保留。
        for (candidate in listOf(cacheFile, backupFile)) {
            if (candidate.exists()) {
                val bytes = runCatching { candidate.readBytes() }.getOrNull() ?: continue
                val count = parseBytes(bytes)
                if (count >= 0) return count
            }
        }
        return -1
    }

    private fun fetchFollowingRedirects(startUrl: String): ByteArray {
        var current = startUrl
        var redirects = 0
        while (true) {
            if (!PlaybackUrlSafety.isHttpUrl(current)) {
                throw IllegalStateException("EPG 重定向目标不合法")
            }
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 25_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "BuluskyTV/1.0 (Android)")
                setRequestProperty("Accept-Encoding", "gzip")
            }
            try {
                val code = conn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (location.isEmpty() || redirects >= MAX_REDIRECTS) {
                        throw IllegalStateException("EPG 重定向过多")
                    }
                    current = URL(URL(current), location).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) throw IllegalStateException("EPG HTTP $code")
                val isGzip = conn.contentEncoding?.contains("gzip", true) == true
                val stream = if (isGzip) GZIPInputStream(conn.inputStream) else conn.inputStream
                return stream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        if (out.size() > MAX_EPG_BYTES) {
                            throw IllegalStateException("EPG 内容过大")
                        }
                    }
                    out.toByteArray()
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    /** 保存前备份旧缓存、临时文件写完再原子重命名；失败保留旧缓存不动。 */
    private fun writeCacheAtomically(cacheFile: File, backupFile: File, bytes: ByteArray) {
        runCatching {
            val tmp = File(cacheDir, cacheFile.name + ".tmp")
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (cacheFile.exists()) {
                runCatching { cacheFile.copyTo(backupFile, overwrite = true) }
            }
            if (!tmp.renameTo(cacheFile)) {
                // 重命名失败：不直接覆盖写主缓存（半截文件风险），保留旧缓存。
                tmp.delete()
            }
        }
    }

    /**
     * 解析 XMLTV 字节。成功返回节目数并原子替换内存表；解析失败返回 -1
     * 且旧表原样保留（不清空、不半替换）。解析出 0 条节目（空表/只有
     * channel 没有 programme/截断到无节目）同样判失败：不替换旧表，
     * [loadUrl] 也不会把空表写进缓存覆盖旧缓存。
     */
    fun parseBytes(raw: ByteArray): Int {
        val xmlBytes = runCatching { decompressIfGzip(raw) }.getOrNull() ?: return -1
        if (xmlBytes.size > MAX_EPG_BYTES) return -1

        val displayNames = mutableMapOf<String, MutableList<String>>()
        val programs = mutableListOf<NativeEpgProgram>()

        val parser = Xml.newPullParser()
        // 不处理文档声明/外部实体，防止 XXE 与实体扩展拖死解析。
        runCatching {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        }
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")

        var currentChannelId = ""
        var currentProgChannel = ""
        var currentStart = ""
        var currentStop = ""
        // 字段文本累积器：CDATA、混合文本、实体拆分的多段事件全部拼接。
        val titleBuf = StringBuilder()
        val descBuf = StringBuilder()
        val displayNameBuf = StringBuilder()
        val tagStack = mutableListOf<String>()
        // 多语言多个 title/desc 只取第一个非空，后续同名字段不再拼接。
        var titleDone = false
        var descDone = false

        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name.orEmpty()
                        tagStack.add(tag)
                        when (tag) {
                            "channel" -> currentChannelId =
                                parser.getAttributeValue(null, "id").orEmpty().trim()
                            "programme" -> {
                                currentProgChannel =
                                    parser.getAttributeValue(null, "channel").orEmpty().trim()
                                currentStart =
                                    parser.getAttributeValue(null, "start").orEmpty().trim()
                                currentStop =
                                    parser.getAttributeValue(null, "stop").orEmpty().trim()
                                titleBuf.setLength(0)
                                descBuf.setLength(0)
                                titleDone = false
                                descDone = false
                            }
                            "display-name" -> displayNameBuf.setLength(0)
                            "title" -> if (!titleDone) titleBuf.setLength(0)
                            "desc" -> if (!descDone) descBuf.setLength(0)
                        }
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        // 单 CDATA 按字面保留；混合/相邻 CDATA/实体多段拼接。
                        val text = parser.text.orEmpty()
                        if (text.isNotEmpty()) {
                            when {
                                "title" in tagStack && currentProgChannel.isNotEmpty() &&
                                    !titleDone -> titleBuf.append(text)
                                "desc" in tagStack && currentProgChannel.isNotEmpty() &&
                                    !descDone -> descBuf.append(text)
                                "display-name" in tagStack && currentChannelId.isNotEmpty() ->
                                    displayNameBuf.append(text)
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name.orEmpty()
                        when (tag) {
                            "programme" -> {
                                val title = titleBuf.toString().trim()
                                if (currentProgChannel.isNotEmpty() && title.isNotEmpty()) {
                                    programs.add(
                                        NativeEpgProgram(
                                            currentProgChannel, title,
                                            currentStart, currentStop,
                                            descBuf.toString().trim()
                                        )
                                    )
                                }
                                currentProgChannel = ""
                                titleBuf.setLength(0)
                                descBuf.setLength(0)
                            }
                            "channel" -> currentChannelId = ""
                            "title" -> if (titleBuf.isNotEmpty()) titleDone = true
                            "desc" -> if (descBuf.isNotEmpty()) descDone = true
                            "display-name" -> {
                                val name = displayNameBuf.toString().trim()
                                if (currentChannelId.isNotEmpty() && name.isNotEmpty()) {
                                    displayNames.getOrPut(currentChannelId) { mutableListOf() }
                                        .add(name)
                                }
                                displayNameBuf.setLength(0)
                            }
                        }
                        if (tagStack.isNotEmpty() && tagStack.last() == tag) {
                            tagStack.removeAt(tagStack.lastIndex)
                        } else {
                            tagStack.remove(tag)
                        }
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
            // 解析失败：旧内存表保留，不半替换。
            return -1
        }

        // 空表判失败：保留旧内存表；loadUrl 据此回退旧缓存且不写新缓存。
        if (programs.isEmpty()) return -1

        val newExact = mutableMapOf<String, MutableList<NativeEpgProgram>>()
        val newFuzzy = mutableMapOf<String, MutableList<NativeEpgProgram>>()
        for (prog in programs) {
            newExact.getOrPut(prog.channelId.lowercase()) { mutableListOf() }.add(prog)
            val nId = normalizeChannelKey(prog.channelId)
            if (nId.isNotEmpty()) newFuzzy.getOrPut(nId) { mutableListOf() }.add(prog)
            displayNames[prog.channelId]?.forEach { dn ->
                val nDn = normalizeChannelKey(dn)
                if (nDn.isNotEmpty()) newFuzzy.getOrPut(nDn) { mutableListOf() }.add(prog)
            }
        }
        exactMap = newExact
        fuzzyMap = newFuzzy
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
        if (raw.size < 2 || raw[0] != 0x1F.toByte() || raw[1] != 0x8B.toByte()) return raw
        return GZIPInputStream(ByteArrayInputStream(raw)).use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > MAX_EPG_BYTES) throw IllegalStateException("EPG 解压后过大")
            }
            out.toByteArray()
        }
    }

    private fun sha256Short(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    companion object {
        private const val MAX_REDIRECTS = 5
        private const val MAX_EPG_BYTES = 128 * 1024 * 1024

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

        /**
         * XML 字段内层文本提取（单 CDATA 字面保留、混合/相邻 CDATA/实体完整
         * 解析），供 NFO 等非流式场景与边界自测使用，与流式解析同一口径：
         * CDATA 内容不做实体解码，CDATA 外文本做实体解码，标签剥离。
         */
        fun decodeMixedXmlText(innerXml: String): String {
            val out = StringBuilder()
            var i = 0
            while (i < innerXml.length) {
                when {
                    innerXml.startsWith("<![CDATA[", i) -> {
                        val end = innerXml.indexOf("]]>", i + 9)
                        if (end < 0) {
                            out.append(innerXml.substring(i + 9))
                            i = innerXml.length
                        } else {
                            out.append(innerXml.substring(i + 9, end))
                            i = end + 3
                        }
                    }
                    innerXml[i] == '<' -> {
                        val end = innerXml.indexOf('>', i)
                        i = if (end < 0) innerXml.length else end + 1
                    }
                    innerXml[i] == '&' -> {
                        val semi = innerXml.indexOf(';', i)
                        if (semi in (i + 1)..(i + 10)) {
                            val entity = innerXml.substring(i + 1, semi)
                            val decoded = when (entity) {
                                "amp" -> "&"
                                "lt" -> "<"
                                "gt" -> ">"
                                "quot" -> "\""
                                "apos" -> "'"
                                else -> when {
                                    entity.startsWith("#x", true) ->
                                        entity.substring(2).toIntOrNull(16)
                                            ?.let { String(Character.toChars(it)) }
                                    entity.startsWith("#") ->
                                        entity.substring(1).toIntOrNull()
                                            ?.let { String(Character.toChars(it)) }
                                    else -> null
                                }
                            }
                            if (decoded != null) {
                                out.append(decoded)
                                i = semi + 1
                            } else {
                                out.append(innerXml[i])
                                i++
                            }
                        } else {
                            out.append(innerXml[i])
                            i++
                        }
                    }
                    else -> {
                        out.append(innerXml[i])
                        i++
                    }
                }
            }
            return out.toString()
        }
    }
}
