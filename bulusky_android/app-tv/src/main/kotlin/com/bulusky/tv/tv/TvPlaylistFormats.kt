package com.bulusky.tv.tv

import com.bulusky.tv.core.PlaybackUrlSafety
import java.net.URI
import java.net.URLDecoder

/**
 * 主流与冷门订阅源格式补充解析（内容嗅探，不依赖扩展名）：
 * PLS、XSPF、ASX/WAX/WVX/WMX、WPL、OPML、通用 XML、CSV/TSV、简单 YAML。
 * M3U/M3U8、TXT（小视分组）、JSON 仍走原有原子解析器，不在此重复。
 *
 * 安全口径：纯文本正则解析，永不实例化 XML 解析器、不展开 DTD/外部实体
 * （天然 XXE 安全）；正文与条目数设上限；播放地址只允许
 * http/https/rtsp/rtmp，file://、javascript:、data: 等一律丢弃，
 * 全部条目被丢弃时返回空表由调用方整次判失败、保留旧频道表。
 */
internal object TvPlaylistFormats {
    data class Entry(
        val name: String,
        val group: String,
        val url: String,
        val logo: String = "",
        val headers: Map<String, String> = emptyMap()
    )

    private const val MAX_CONTENT_CHARS = 8 * 1024 * 1024
    private const val MAX_ENTRIES = 60_000
    private val allowedSchemes = setOf("http", "https", "rtsp", "rtmp")

    fun isAllowedStreamUrl(url: String): Boolean {
        val scheme = url.trim().substringBefore("://", "").lowercase()
        return scheme in allowedSchemes && url.trim().length > scheme.length + 3
    }

    /** 嗅探并解析；不属于本解析器负责的格式返回 null（交回原有解析链）。 */
    fun parse(content: String, baseUrl: String? = null): List<Entry>? {
        if (content.length > MAX_CONTENT_CHARS) return emptyList()
        // M3U/TXT 小视分组不归本解析器（文件头口径）：必须先于一切嗅探
        // 排除。EXTINF 行同时含逗号与 tvg-logo 的 https 地址，会被
        // looksLikeCsv 误判为 CSV，整表只剩裸 URL 行、台名/分组全丢
        // （上屏「频道 N」+分类为空的根因）。返回 null 交回原有解析链。
        if (content.contains("#EXTINF", ignoreCase = true) ||
            content.contains("#EXTM3U", ignoreCase = true) ||
            content.contains(",#genre#", ignoreCase = true)
        ) return null
        val head = content.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val lowerHead = head.take(4096).lowercase()
        return when {
            lowerHead.startsWith("[playlist]") ||
                Regex("""(?im)^\s*file\d+\s*=""").containsMatchIn(head.take(8192)) ->
                parsePls(head, baseUrl)
            head.startsWith("<") -> parseXmlFamily(head, baseUrl)
            looksLikeYaml(head) -> parseYaml(head, baseUrl)
            looksLikeCsv(head) -> parseCsv(head, baseUrl)
            else -> null
        }
    }

    // ---------- 通用收尾：相对地址解析、管道头、协议白名单、条目上限 ----------
    private fun finish(
        raw: List<Entry>, baseUrl: String?
    ): List<Entry> {
        val out = ArrayList<Entry>(minOf(raw.size, MAX_ENTRIES))
        for (e in raw) {
            if (out.size >= MAX_ENTRIES) break
            var url = e.url.trim().trim('"', '\'')
            var headers = e.headers
            val pipe = url.indexOf('|')
            if (pipe > 0) {
                headers = parsePipeHeaders(url.substring(pipe + 1)) + headers
                url = url.substring(0, pipe).trim()
            }
            url = resolveRelative(url, baseUrl)
            if (!isAllowedStreamUrl(url)) continue
            out.add(
                e.copy(
                    name = e.name.trim().take(200),
                    group = e.group.trim().take(120),
                    url = url,
                    logo = e.logo.trim().takeIf { isAllowedStreamUrl(it) }.orEmpty(),
                    headers = headers
                )
            )
        }
        return out
    }

    private fun resolveRelative(url: String, baseUrl: String?): String {
        if (url.contains("://") || baseUrl.isNullOrBlank()) return url
        if (url.startsWith("//")) {
            val scheme = baseUrl.substringBefore("://", "https")
            return "$scheme:$url"
        }
        return runCatching { URI(baseUrl).resolve(url).toString() }
            .getOrDefault(url)
    }

    private fun parsePipeHeaders(raw: String): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        raw.split("&").forEach { pair ->
            val k = pair.substringBefore("=").trim()
            val vRaw = pair.substringAfter("=", "").trim()
            if (k.isEmpty() || vRaw.isEmpty()) return@forEach
            val v = runCatching { URLDecoder.decode(vRaw, "UTF-8") }
                .getOrDefault(vRaw)
            val canonical = when (k.lowercase()) {
                "user-agent", "ua" -> "User-Agent"
                "referer", "referrer" -> "Referer"
                "cookie" -> "Cookie"
                "origin" -> "Origin"
                else -> k
            }
            if (PlaybackUrlSafety.isSafeHeaderName(canonical) &&
                PlaybackUrlSafety.isSafeHeaderValue(v)
            ) headers[canonical] = v
        }
        return headers
    }

    // ---------- PLS ----------
    private fun parsePls(content: String, baseUrl: String?): List<Entry> {
        val files = sortedMapOf<Int, String>()
        val titles = sortedMapOf<Int, String>()
        val kv = Regex("""(?im)^\s*(file|title)(\d+)\s*=\s*(.+?)\s*$""")
        kv.findAll(content).forEach { m ->
            val idx = m.groupValues[2].toIntOrNull() ?: return@forEach
            if (m.groupValues[1].equals("file", true)) {
                files[idx] = m.groupValues[3]
            } else titles[idx] = m.groupValues[3]
        }
        return finish(files.map { (idx, url) ->
            Entry(titles[idx].orEmpty(), "", url)
        }, baseUrl)
    }

    // ---------- XML 家族：XSPF / ASX / WPL / OPML / 通用 XML ----------
    private fun parseXmlFamily(content: String, baseUrl: String?): List<Entry>? {
        val lower = content.lowercase()
        // XMLTV 节目单不是频道源，诚实拒绝（返回空表判失败），不误解析。
        if (lower.contains("<tv") && lower.contains("<programme")) {
            return emptyList()
        }
        val isXmlFamily = listOf(
            "<playlist", "<asx", "<smil", "<opml", "<channels", "<channel",
            "<items", "<item", "<streams", "<stream", "<entries", "<entry",
            "<lives", "<live", "<rss", "<feed"
        ).any { lower.contains(it) }
        if (!isXmlFamily) return null
        // 剥离注释与 DOCTYPE（含内部实体定义），不展开任何实体引用，
        // 只解码五种预定义实体与数字字符引用，外部实体永不加载。
        var body = content
            .replace(Regex("""<!--[\s\S]*?-->"""), "")
            .replace(Regex("""(?is)<!DOCTYPE[^>\[]*(\[[\s\S]*?\])?\s*>"""), "")
        if (body.length > MAX_CONTENT_CHARS) return emptyList()

        val entries = mutableListOf<Entry>()
        // XSPF: <track><location>..</location><title>..</title><image>..</image>
        // ASX:  <entry><title>..</title><ref href=".."/></entry>
        // WPL:  <media src=".."/>（标题取同 seq 前的 <title>，缺失留空）
        // OPML: <outline text=".." xmlUrl=".."/>
        // 通用: <channel name=".." url=".." group=".." logo=".."/> 及子元素形状
        val blockRegex = Regex(
            """(?is)<(track|entry|channel|item|stream|live|outline|media|ref)\b([^>]*)>([\s\S]*?)</\1\s*>"""
        )
        val selfRegex = Regex(
            """(?is)<(channel|item|stream|live|outline|media|ref)\b([^>]*?)/>"""
        )
        fun addFrom(tag: String, attrs: String, inner: String) {
            if (entries.size >= MAX_ENTRIES) return
            val attr = parseAttrs(attrs)
            val url = firstNonBlank(
                attr["url"], attr["href"], attr["src"], attr["xmlurl"],
                attr["stream"], attr["link"], attr["location"],
                childText(inner, "location"), childText(inner, "url"),
                childText(inner, "stream"), childText(inner, "link"),
                childText(inner, "href"),
                // ASX entry 内嵌 <ref href=".."/>
                Regex("""(?is)<ref\b[^>]*\bhref\s*=\s*["']([^"']+)["']""")
                    .find(inner)?.groupValues?.getOrNull(1)
            )
            if (url.isBlank()) return
            // OPML/RSS 的 xmlUrl/link 可能指向订阅而非播放流；仍按频道收，
            // 协议白名单把关，播不了由线路测速淘汰，不在此造假。
            val name = firstNonBlank(
                attr["name"], attr["title"], attr["text"], attr["label"],
                childText(inner, "title"), childText(inner, "name")
            )
            val group = firstNonBlank(
                attr["group"], attr["category"], attr["grouptitle"],
                childText(inner, "group"), childText(inner, "category")
            )
            val logo = firstNonBlank(
                attr["logo"], attr["image"], attr["icon"], attr["tvg-logo"],
                childText(inner, "image"), childText(inner, "logo"),
                childText(inner, "icon")
            )
            entries.add(Entry(name, group, url, logo))
        }
        blockRegex.findAll(body).forEach { m ->
            addFrom(m.groupValues[1].lowercase(), m.groupValues[2], m.groupValues[3])
        }
        // 自闭合节点也扫（OPML 嵌套 outline、WPL media），与块结果按
        // 地址去重且保留带名称的一条，避免 ASX ref 与 entry 重复。
        selfRegex.findAll(body).forEach { m ->
            addFrom(m.groupValues[1].lowercase(), m.groupValues[2], "")
        }
        val deduped = entries
            .sortedByDescending { it.name.isNotBlank() }
            .distinctBy { it.url.trim().lowercase() }
        entries.clear(); entries.addAll(deduped)
        // 兜底：裸 <url>/<location> 文本节点（无块结构的老式 XML 源）
        if (entries.isEmpty()) {
            Regex("""(?is)<(url|location|stream)>([^<]+)</\1\s*>""")
                .findAll(body).forEach { m ->
                    if (entries.size < MAX_ENTRIES) {
                        entries.add(Entry("", "", decodeXml(m.groupValues[2].trim())))
                    }
                }
        }
        return finish(entries, baseUrl)
    }

    private fun parseAttrs(attrs: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        Regex("""([A-Za-z0-9_:\-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
            .findAll(attrs).forEach { m ->
                val v = m.groupValues[2].ifEmpty { m.groupValues[3] }
                out[m.groupValues[1].lowercase()] = decodeXml(v.trim())
            }
        return out
    }

    private fun childText(inner: String, tag: String): String =
        Regex("""(?is)<$tag\b[^>]*>([\s\S]*?)</$tag\s*>""")
            .find(inner)?.groupValues?.getOrNull(1)
            ?.replace(Regex("""(?is)<!\[CDATA\[([\s\S]*?)\]\]>"""), "$1")
            ?.replace(Regex("""<[^>]+>"""), "")
            ?.let { decodeXml(it.trim()) }
            .orEmpty()

    private fun decodeXml(raw: String): String {
        var s = raw
            .replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'")
        s = Regex("""&#(\d+);""").replace(s) { m ->
            m.groupValues[1].toIntOrNull()
                ?.takeIf { it in 32..0x10FFFF }
                ?.let { String(Character.toChars(it)) } ?: ""
        }
        s = Regex("""&#x([0-9a-fA-F]+);""").replace(s) { m ->
            m.groupValues[1].toIntOrNull(16)
                ?.takeIf { it in 32..0x10FFFF }
                ?.let { String(Character.toChars(it)) } ?: ""
        }
        // &amp; 最后解，避免二次展开；未知实体（如外部实体引用）原样保留，
        // 协议白名单会把含 &xxe; 的地址挡在门外。
        return s.replace("&amp;", "&")
    }

    // ---------- CSV / TSV / 分号 ----------
    private fun looksLikeCsv(content: String): Boolean {
        val lines = content.lineSequence().take(20).filter { it.isNotBlank() }
            .toList()
        if (lines.isEmpty()) return false
        // 首行表头含 url/name，或多数行含分隔符+协议地址
        val header = lines.first().lowercase()
        if ((header.contains("url") || header.contains("link")) &&
            (header.contains(",") || header.contains("\t") || header.contains(";"))
        ) return true
        val hits = lines.count { line ->
            !line.trimStart().startsWith("#") &&
                (line.contains(',') || line.contains('\t') || line.contains(';')) &&
                Regex("""(?i)(https?|rtsp|rtmp)://""").containsMatchIn(line) &&
                !line.contains("#genre#", ignoreCase = true)
        }
        return hits >= 2 || (hits == 1 && lines.size == 1)
    }

    private fun parseCsv(content: String, baseUrl: String?): List<Entry> {
        val lines = content.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return emptyList()
        val delim = when {
            lines.first().contains('\t') -> '\t'
            lines.first().count { it == ';' } > lines.first().count { it == ',' } -> ';'
            else -> ','
        }
        fun split(line: String): List<String> {
            // 简易引号感知切分（双引号包裹、"" 转义）
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            var inQuote = false
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    c == '"' && inQuote && i + 1 < line.length && line[i + 1] == '"' -> {
                        cur.append('"'); i++
                    }
                    c == '"' -> inQuote = !inQuote
                    c == delim && !inQuote -> {
                        out.add(cur.toString().trim()); cur.clear()
                    }
                    else -> cur.append(c)
                }
                i++
            }
            out.add(cur.toString().trim())
            return out
        }
        var nameIdx = -1; var urlIdx = -1; var groupIdx = -1; var logoIdx = -1
        var start = 0
        val header = split(lines.first()).map { it.lowercase().trim('"') }
        if (header.any { it in setOf("url", "link", "stream", "address") }) {
            urlIdx = header.indexOfFirst { it in setOf("url", "link", "stream", "address") }
            nameIdx = header.indexOfFirst { it in setOf("name", "title", "channel") }
            groupIdx = header.indexOfFirst { it in setOf("group", "category") }
            logoIdx = header.indexOfFirst { it in setOf("logo", "icon", "image") }
            start = 1
        }
        val entries = mutableListOf<Entry>()
        for (line in lines.drop(start)) {
            if (entries.size >= MAX_ENTRIES) break
            if (line.trimStart().startsWith("#")) continue
            val cells = split(line)
            val urlCell = when {
                urlIdx in cells.indices -> cells[urlIdx]
                else -> cells.firstOrNull {
                    Regex("""(?i)^(https?|rtsp|rtmp)://""").containsMatchIn(it.trim('"'))
                }.orEmpty()
            }.trim('"')
            if (urlCell.isBlank()) continue
            val name = when {
                nameIdx in cells.indices -> cells[nameIdx]
                else -> cells.firstOrNull { it != urlCell && it.isNotBlank() }.orEmpty()
            }.trim('"')
            entries.add(
                Entry(
                    name,
                    if (groupIdx in cells.indices) cells[groupIdx].trim('"') else "",
                    urlCell,
                    if (logoIdx in cells.indices) cells[logoIdx].trim('"') else ""
                )
            )
        }
        return finish(entries, baseUrl)
    }

    // ---------- 简单 YAML（- name: / url: / group: 列表形状） ----------
    private fun looksLikeYaml(content: String): Boolean {
        val head = content.take(4096)
        return Regex("""(?im)^\s*-\s*(name|title|url|link)\s*:""")
            .containsMatchIn(head) &&
            Regex("""(?im)^\s*(url|link|stream)\s*:\s*\S+://""")
                .containsMatchIn(head)
    }

    private fun parseYaml(content: String, baseUrl: String?): List<Entry> {
        val entries = mutableListOf<Entry>()
        var name = ""; var url = ""; var group = ""; var logo = ""
        fun flush() {
            if (url.isNotBlank() && entries.size < MAX_ENTRIES) {
                entries.add(Entry(name, group, url, logo))
            }
            name = ""; url = ""; group = ""; logo = ""
        }
        val kv = Regex("""^\s*-?\s*([A-Za-z_]+)\s*:\s*(.+?)\s*$""")
        for (line in content.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("- ") || trimmed == "-") {
                // 新条目起点：上一条有地址先落表
                if (url.isNotBlank()) flush()
            }
            val m = kv.find(line) ?: continue
            val key = m.groupValues[1].lowercase()
            val value = m.groupValues[2].trim().trim('"', '\'')
            when (key) {
                "name", "title", "channel" -> {
                    if (url.isNotBlank() && name.isNotBlank()) flush()
                    name = value
                }
                "url", "link", "stream", "address" -> {
                    if (url.isNotBlank()) flush()
                    url = value
                }
                "group", "category" -> group = value
                "logo", "icon", "image" -> logo = value
            }
        }
        flush()
        return finish(entries, baseUrl)
    }

    private fun firstNonBlank(vararg values: String?): String =
        values.firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()
}
