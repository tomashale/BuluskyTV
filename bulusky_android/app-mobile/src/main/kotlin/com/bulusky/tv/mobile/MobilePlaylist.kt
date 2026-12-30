package com.bulusky.tv.mobile

import com.bulusky.tv.core.M3uSubscriptionParser
import com.bulusky.tv.data.GithubMirrorFetcher
import com.bulusky.tv.data.JsonLiveParser
import com.bulusky.tv.data.TxtLiveParser
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/** 固定八分类（与 TV 定版一致），不随订阅源分组变化。 */
val FixedLiveCategories = listOf("全部", "国家", "语言", "电影", "体育", "新闻", "少儿", "时尚旅游")

fun fixedCategoriesOf(name: String, group: String): Set<String> {
    val t = (group + " " + name).lowercase()
    val out = mutableSetOf<String>()
    if (listOf("电影", "影院", "movie", "film", "cinema").any { t.contains(it) }) out.add("电影")
    if (listOf("体育", "sport", "足球", "篮球", "nba", "cba", "f1", "网球", "高尔夫").any { t.contains(it) }) out.add("体育")
    if (listOf("新闻", "news", "资讯", "财经").any { t.contains(it) }) out.add("新闻")
    if (listOf("少儿", "儿童", "动画", "kids", "cartoon", "卡通").any { t.contains(it) }) out.add("少儿")
    if (listOf("时尚", "旅游", "旅行", "fashion", "travel", "美食", "生活").any { t.contains(it) }) out.add("时尚旅游")
    if (listOf("央视", "卫视", "cctv", "中国", "china", "香港", "台湾", "澳门").any { t.contains(it) }) out.add("国家")
    if (listOf("english", "中文", "粤语", "闽南", "客家", "维语", "藏语", "蒙语", "language").any { t.contains(it) }) out.add("语言")
    return out
}

/**
 * 国家/语言二级钻取（v16 组D）：只从订阅真实频道名/分组里按关键词归类，
 * 选项只列实际命中的（无频道不出现），不打包/不编造 iptv-org 数据。
 * 未命中任何二级项的频道仍在「全部」与一级分类中，不丢失。
 */
private val countrySubKeywords: List<Pair<String, List<String>>> = listOf(
    "中国大陆" to listOf("央视", "卫视", "cctv", "中国", "china"),
    "香港" to listOf("香港", "hong kong", "hk "),
    "台湾" to listOf("台湾", "taiwan"),
    "澳门" to listOf("澳门", "macau", "macao"),
    "美国" to listOf("美国", "usa", "america"),
    "英国" to listOf("英国", "uk ", "britain", "bbc"),
    "日本" to listOf("日本", "japan", "nhk"),
    "韩国" to listOf("韩国", "korea", "kbs", "mbc", "sbs"),
    "法国" to listOf("法国", "france"),
    "德国" to listOf("德国", "germany", "deutsch"),
    "印度" to listOf("印度", "india"),
    "阿拉伯" to listOf("阿拉伯", "arabic", "阿语", "al jazeera")
)

private val languageSubKeywords: List<Pair<String, List<String>>> = listOf(
    "中文" to listOf("中文", "国语", "普通话", "华语"),
    "粤语" to listOf("粤语", "广东话", "cantonese"),
    "英语" to listOf("english", "英语", "英文"),
    "法语" to listOf("法语", "french", "français"),
    "阿拉伯语" to listOf("阿拉伯语", "阿语", "arabic"),
    "俄语" to listOf("俄语", "russian", "русский"),
    "日语" to listOf("日语", "japanese"),
    "韩语" to listOf("韩语", "korean"),
    "西班牙语" to listOf("西班牙语", "spanish", "español"),
    "维语" to listOf("维语", "uyghur"),
    "藏语" to listOf("藏语", "tibetan"),
    "蒙语" to listOf("蒙语", "mongolian"),
    "闽南语" to listOf("闽南", "minnan"),
    "客家话" to listOf("客家", "hakka")
)

private fun subKeywordsFor(category: String): List<Pair<String, List<String>>> = when (category) {
    "国家" -> countrySubKeywords
    "语言" -> languageSubKeywords
    else -> emptyList()
}

/** 该一级分类下实际有频道的二级选项（保持预设顺序）。 */
fun liveSubFilterOptions(category: String, channels: List<MergedChannel>): List<String> {
    val table = subKeywordsFor(category)
    if (table.isEmpty()) return emptyList()
    return table.filter { (_, keywords) ->
        channels.any { ch ->
            val text = (ch.group + " " + ch.name).lowercase()
            keywords.any { text.contains(it) }
        }
    }.map { it.first }
}

/** 频道是否命中某个二级选项（真实名/分组关键词匹配）。 */
fun matchesLiveSubFilter(category: String, sub: String, name: String, group: String): Boolean {
    val keywords = subKeywordsFor(category).firstOrNull { it.first == sub }?.second ?: return false
    val text = (group + " " + name).lowercase()
    return keywords.any { text.contains(it) }
}

private val sensitiveGroupRegex = Regex("(?i)(成人|18\\+|福利|午夜|情色|伦理|adult|nsfw|xxx)")

fun isSensitiveGroup(group: String): Boolean = sensitiveGroupRegex.containsMatchIn(group.trim())

object MobilePlaylist {

    /** Xtream：带账号密码但不是 get.php 的地址自动补全为 m3u_plus 列表。 */
    fun normalizeXtreamUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.contains("username=", ignoreCase = true) &&
            trimmed.contains("password=", ignoreCase = true) &&
            !trimmed.contains("get.php", ignoreCase = true)
        ) {
            val basePart = trimmed.substringBefore("?").trimEnd('/')
            val queryPart = trimmed.substringAfter("?", "")
            return "$basePart/get.php?$queryPart&type=m3u_plus&output=ts"
        }
        return trimmed
    }

    fun fetchText(url: String, userAgent: String = "", mirrorEnabled: Boolean = true): String {
        val mirrors = listOf("https://ghfast.top/", "https://gh-proxy.com/")
        val isGithub = url.contains("github", ignoreCase = true) &&
            !url.contains("password=", ignoreCase = true) && !url.contains("username=", ignoreCase = true)
        if (mirrorEnabled && isGithub && userAgent.isBlank()) {
            return GithubMirrorFetcher.fetchTextWithMirrors(url, mirrors).first
        }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", userAgent.ifBlank { "Bulusky/1.0 (Android)" })
            setRequestProperty("Accept-Encoding", "gzip")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("源站暂时无法访问")
            val stream = if (conn.contentEncoding?.contains("gzip", true) == true) {
                GZIPInputStream(conn.inputStream)
            } else conn.inputStream
            return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 解析一份订阅内容：M3U（复用 core 解析器，含 UA/Referer/Cookie 透传与 tvg-logo）、
     * TXT（#genre# 分组、多线路 # 分隔）、JSON（频道 + lives 引用再拉一层）。
     * 返回频道与需要跟进拉取的 JSON 引用列表 (名称, 地址, UA)。
     */
    /** 一份订阅解析结果：频道 + JSON 引用 + 订阅声明的 EPG 地址（不再丢弃）。 */
    data class ParsedContent(
        val channels: List<MobileChannel>,
        val refs: List<Triple<String, String, String>>,
        val epgUrls: List<String> = emptyList()
    )

    fun parseContent(raw: String, sourceId: String): ParsedContent {
        val text = raw.trimStart('\uFEFF')
        val head = text.take(512).trimStart()
        return when {
            head.startsWith("{") || head.startsWith("[") -> {
                val result = runCatching { JsonLiveParser.parse(text) }.getOrNull()
                    ?: return ParsedContent(emptyList(), emptyList())
                val channels = result.channels.mapIndexed { idx, ch ->
                    MobileChannel(
                        id = "${sourceId}_json_$idx",
                        name = ch.name,
                        group = ch.group,
                        url = ch.url,
                        logoUrl = ch.logo,
                        headers = if (ch.userAgent.isNotBlank()) mapOf("User-Agent" to ch.userAgent) else emptyMap(),
                        sourceId = sourceId
                    )
                }
                val refs = result.playlists.map { Triple(it.name, it.url, it.userAgent) }
                // JSON 频道/引用自带的 epg/epg_url 保留，供 EPG 拉取
                val epgUrls = (result.channels.map { it.epgUrl } + result.playlists.map { it.epgUrl })
                    .map { it.trim() }.filter { it.startsWith("http", true) }.distinct()
                ParsedContent(channels, refs, epgUrls)
            }
            text.contains("#EXTINF", ignoreCase = true) || head.startsWith("#EXTM3U", ignoreCase = true) -> {
                val (parsed, report) = M3uSubscriptionParser.parse(text, sourceId)
                // core 解析器不处理 #EXTHTTP，补一遍：按出现顺序把请求头挂到下一条频道
                val extHttp = extractExtHttpHeaders(text)
                val channels = parsed.mapIndexed { idx, ch ->
                    val extra = extHttp.getOrNull(idx).orEmpty()
                    MobileChannel(
                        id = ch.id,
                        name = ch.name,
                        group = ch.rawGroup?.ifBlank { null } ?: "默认分组",
                        url = ch.streamUrl,
                        tvgId = ch.tvgId.orEmpty(),
                        logoUrl = ch.logoUrl.orEmpty(),
                        headers = extra + ch.httpHeaders,
                        sourceId = sourceId
                    )
                }
                // #EXTM3U x-tvg-url/url-tvg 声明的 EPG 地址保留（此前丢弃）
                ParsedContent(channels, emptyList(),
                    listOfNotNull(report.epgUrl?.trim()?.takeIf { it.startsWith("http", true) }))
            }
            else -> {
                val channels = TxtLiveParser.parse(text).mapIndexed { idx, ch ->
                    MobileChannel(
                        id = "${sourceId}_txt_$idx",
                        name = ch.name,
                        group = ch.group,
                        url = ch.url,
                        sourceId = sourceId
                    )
                }
                ParsedContent(channels, emptyList())
            }
        }
    }

    private fun extractExtHttpHeaders(text: String): List<Map<String, String>> {
        val out = mutableListOf<Map<String, String>>()
        var pending: Map<String, String> = emptyMap()
        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            when {
                line.startsWith("#EXTHTTP:", ignoreCase = true) -> {
                    pending = runCatching {
                        val obj = org.json.JSONObject(line.substringAfter(":").trim())
                        val map = mutableMapOf<String, String>()
                        obj.keys().forEach { k ->
                            val v = obj.optString(k, "")
                            if (v.isNotBlank()) map[k] = v
                        }
                        map
                    }.getOrDefault(emptyMap())
                }
                line.isNotEmpty() && !line.startsWith("#") -> {
                    out.add(pending)
                    pending = emptyMap()
                }
            }
        }
        return out
    }

    data class SubscriptionLoad(val channels: List<MobileChannel>, val epgUrls: List<String>)

    /** 拉取一个订阅（含 JSON 引用一层跟进），失败抛异常由调用方保留旧列表。 */
    fun loadSubscription(sub: MobileSubscription, mirrorEnabled: Boolean = true): SubscriptionLoad {
        val url = normalizeXtreamUrl(sub.url)
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            // 直接粘贴的列表文本
            val parsed = parseContent(url, sub.id)
            return SubscriptionLoad(parsed.channels, parsed.epgUrls)
        }
        val body = fetchText(url, mirrorEnabled = mirrorEnabled)
        val parsed = parseContent(body, sub.id)
        val all = parsed.channels.toMutableList()
        val epgUrls = parsed.epgUrls.toMutableList()
        for ((_, refUrl, refUa) in parsed.refs) {
            runCatching {
                val refBody = fetchText(normalizeXtreamUrl(refUrl), refUa, mirrorEnabled)
                val refParsed = parseContent(refBody, sub.id)
                all.addAll(refParsed.channels)
                epgUrls.addAll(refParsed.epgUrls)
            }
        }
        return SubscriptionLoad(all, epgUrls.distinct())
    }

    private fun normalizeName(name: String): String =
        name.lowercase().replace(Regex("[\\s\\-_/·]+"), "")
            .replace(Regex("(高清|超清|蓝光|hd|fhd|uhd|4k)$"), "")

    /** 多源合并：同 tvg-id 或同名合并为一行多线路，死线路在有活线路时剔除。 */
    fun merge(channels: List<MobileChannel>, isPruned: (String) -> Boolean): List<MergedChannel> {
        val groups = LinkedHashMap<String, MutableList<MobileChannel>>()
        for (ch in channels) {
            val key = ch.tvgId.trim().lowercase().ifBlank { normalizeName(ch.name) }
            if (key.isBlank()) continue
            val list = groups.getOrPut(key) { mutableListOf() }
            if (list.none { it.url == ch.url }) list.add(ch)
        }
        return groups.map { (key, routes) ->
            val alive = routes.filter { !isPruned(it.url) }
            val usable = if (alive.isNotEmpty()) alive else routes
            val first = usable.first()
            MergedChannel(
                key = key,
                name = first.name,
                tvgId = usable.firstOrNull { it.tvgId.isNotBlank() }?.tvgId.orEmpty(),
                group = first.group,
                logoUrl = usable.firstOrNull { it.logoUrl.isNotBlank() }?.logoUrl.orEmpty(),
                routes = usable
            )
        }
    }
}

/** 错误全中文、去错误码去地址：任何异常/英文信息都收敛成中文提示。 */
fun chineseError(raw: String?): String {
    val text = raw.orEmpty()
    return when {
        text.contains("软解") -> "硬解失败，正在切换软解重试"
        text.contains("拒绝") || text.contains("鉴权") -> "源站拒绝访问，线路暂时不可用"
        text.contains("失效") || text.contains("不存在") -> "线路地址已失效，请切换线路或稍后重试"
        text.contains("超时") || text.contains("timeout", true) -> "网络请求超时，请检查网络后重试"
        text.contains("证书") || text.contains("ssl", true) || text.contains("tls", true) -> "安全连接校验失败，请检查网络后重试"
        text.contains("解析") || text.contains("dns", true) -> "网络地址解析失败，请检查网络后重试"
        text.contains("繁忙") -> "源站繁忙，稍后重试"
        text.isNotBlank() && text.all { it.code < 128 } -> "播放失败，线路暂时不可用"
        text.isNotBlank() -> text.replace(Regex("https?://\\S+"), "").replace(Regex("\\b\\d{3}\\b"), "").trim()
            .ifBlank { "播放失败，线路暂时不可用" }
        else -> "播放失败，线路暂时不可用"
    }
}
