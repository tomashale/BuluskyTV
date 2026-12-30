package com.bulusky.tv.data

import com.bulusky.tv.core.PlaybackUrlSafety
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

data class JsonLiveChannel(
    val name: String,
    val url: String,
    val group: String = "默认分组",
    val logo: String = "",
    val epgUrl: String = "",
    val userAgent: String = "",
    // 追加字段（带默认值，保持既有构造兼容）：Referer 与完整请求头透传。
    val referer: String = "",
    val headers: Map<String, String> = emptyMap()
)

data class JsonLivePlaylistRef(
    val name: String,
    val url: String,
    val epgUrl: String = "",
    val userAgent: String = ""
)

data class JsonLiveParseResult(
    val channels: List<JsonLiveChannel> = emptyList(),
    val playlists: List<JsonLivePlaylistRef> = emptyList(),
    val ignoredSpider: Boolean = false
)

/**
 * JSON 订阅原子解析结果：[success] 为 false（截断/格式错误/空结果）时
 * 调用方整次判失败并保留旧频道表，禁止写入残缺结果。
 */
data class JsonLiveParseOutcome(
    val success: Boolean,
    val result: JsonLiveParseResult,
    val error: String = ""
)

object JsonLiveParser {
    private fun isPlayableUrl(url: String): Boolean =
        PlaybackUrlSafety.isPlayableStreamUrl(url)

    private fun pick(obj: JSONObject, vararg keys: String): String {
        for (k in keys) {
            val v = obj.optString(k, "").trim()
            if (v.isNotEmpty() && v != "null") return v
        }
        return ""
    }

    /** 请求头清洗：只接受合法头名与无 CRLF 的头值，UA/Referer 规范化命名。 */
    private fun sanitizeHeaders(
        userAgent: String,
        referer: String,
        raw: JSONObject?
    ): Map<String, String> {
        val out = mutableMapOf<String, String>()
        fun put(name: String, value: String) {
            val v = value.trim()
            if (PlaybackUrlSafety.isSafeHeaderName(name) &&
                PlaybackUrlSafety.isSafeHeaderValue(v)
            ) {
                out[name] = v
            }
        }
        if (raw != null) {
            val keys = raw.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val canonical = when (k.trim().lowercase()) {
                    "user-agent", "ua" -> "User-Agent"
                    "referer", "referrer" -> "Referer"
                    "cookie" -> "Cookie"
                    "origin" -> "Origin"
                    else -> k.trim()
                }
                put(canonical, raw.optString(k, ""))
            }
        }
        if (userAgent.isNotBlank()) put("User-Agent", userAgent)
        if (referer.isNotBlank()) put("Referer", referer)
        return out
    }

    fun parse(rawJson: String): JsonLiveParseResult {
        val channels = mutableListOf<JsonLiveChannel>()
        val playlists = mutableListOf<JsonLivePlaylistRef>()
        val seenChannels = mutableSetOf<String>()
        val seenPlaylists = mutableSetOf<String>()
        var ignoredSpider = false

        fun addChannel(
            name: String, url: String, group: String, logo: String,
            epg: String, ua: String, referer: String, headers: Map<String, String>
        ) {
            if (!isPlayableUrl(url)) return
            val u = url.trim()
            val n = name.trim().ifEmpty { u }
            if (seenChannels.add("$n|$u")) {
                channels.add(
                    JsonLiveChannel(
                        n, u, group.ifEmpty { "默认分组" },
                        logo.takeIf { PlaybackUrlSafety.isHttpUrl(it) }.orEmpty(),
                        epg.takeIf { PlaybackUrlSafety.isHttpUrl(it) }.orEmpty(),
                        ua, referer, headers
                    )
                )
            }
        }

        // 嵌套引用原子性：引用地址不合法不静默丢弃，整次解析抛错判失败，
        // 调用方保留旧频道表（parseAtomic 捕获后 success=false）。
        fun addPlaylist(name: String, url: String, epg: String, ua: String) {
            if (!PlaybackUrlSafety.isHttpUrl(url)) {
                throw IllegalArgumentException("JSON 嵌套引用地址不合法，整次订阅判失败")
            }
            val u = url.trim()
            if (seenPlaylists.add(u)) {
                playlists.add(
                    JsonLivePlaylistRef(
                        name.trim().ifEmpty { "JSON 直播列表" }, u,
                        epg.takeIf { PlaybackUrlSafety.isHttpUrl(it) }.orEmpty(),
                        ua.takeIf { PlaybackUrlSafety.isSafeHeaderValue(it) }.orEmpty()
                    )
                )
            }
        }

        fun handleList(arr: JSONArray, defaultGroup: String = "默认分组") {
            for (i in 0 until arr.length()) {
                val entry = arr.optJSONObject(i) ?: continue
                val name = pick(entry, "name", "title", "channel_name")
                val group = pick(entry, "group", "category", "group_title", "group-title").ifEmpty { defaultGroup }
                val logo = pick(entry, "logo", "icon", "tvg_logo", "tvg-logo")
                val epg = pick(entry, "epg", "epg_url")
                val ua = pick(entry, "ua", "user_agent", "userAgent")
                val referer = pick(entry, "referer", "referrer", "http_referer")
                val headers = sanitizeHeaders(ua, referer, entry.optJSONObject("headers"))
                val url = pick(entry, "url", "stream_url", "streamUrl", "link")
                if (url.isNotEmpty()) addChannel(name, url, group, logo, epg, ua, referer, headers)
                val urls = entry.optJSONArray("urls")
                if (urls != null) {
                    for (j in 0 until urls.length()) {
                        val u = urls.optString(j, "")
                        if (u.isNotEmpty()) addChannel(name, u, group, logo, epg, ua, referer, headers)
                    }
                }
            }
        }

        when (val root = JSONTokener(rawJson).nextValue()) {
            is JSONArray -> handleList(root)
            is JSONObject -> {
                if (root.has("spider")) ignoredSpider = true
                val lives = root.optJSONArray("lives")
                if (lives != null) {
                    for (i in 0 until lives.length()) {
                        // lives 条目不是对象、或既无引用地址又无内嵌频道：
                        // 视为嵌套引用损坏，整次失败，不产出残缺结果。
                        val live = lives.optJSONObject(i)
                            ?: throw IllegalArgumentException(
                                "JSON lives 条目格式不正确，整次订阅判失败"
                            )
                        val lname = pick(live, "name", "title")
                        val lepg = pick(live, "epg", "epg_url")
                        val lua = pick(live, "ua", "user_agent", "userAgent")
                        val lurl = pick(live, "url")
                        val inner = live.optJSONArray("channels")
                        if (lurl.isEmpty() && (inner == null || inner.length() == 0)) {
                            throw IllegalArgumentException(
                                "JSON lives 条目缺少引用地址，整次订阅判失败"
                            )
                        }
                        if (lurl.isNotEmpty()) addPlaylist(lname, lurl, lepg, lua)
                        if (inner != null) handleList(inner, lname.ifEmpty { "默认分组" })
                    }
                }
                for (k in listOf("channels", "streams", "data")) {
                    val arr = root.optJSONArray(k)
                    if (arr != null) handleList(arr)
                }
            }
            else -> throw IllegalArgumentException("JSON 订阅根节点不是对象或数组")
        }
        return JsonLiveParseResult(channels, playlists, ignoredSpider)
    }

    /**
     * 原子解析：JSON 截断/格式错误、任一 lives 嵌套引用不合法（地址非
     * http/https、条目非对象、既无地址又无内嵌频道）都整次失败；解析出
     * 0 频道且 0 引用也判失败。失败时 [JsonLiveParseOutcome.result] 为空
     * 结果，调用方保留旧表。注意：引用本身合法但拉取/递归解析失败不在
     * 本层可见，调用方递归合并时任一引用失败也必须整次判失败。
     */
    fun parseAtomic(rawJson: String): JsonLiveParseOutcome {
        if (rawJson.isBlank()) {
            return JsonLiveParseOutcome(false, JsonLiveParseResult(), "订阅内容为空，已保留原频道列表")
        }
        val result = runCatching { parse(rawJson) }.getOrElse {
            return JsonLiveParseOutcome(
                false, JsonLiveParseResult(),
                "订阅内容不完整或格式不正确，已保留原频道列表"
            )
        }
        return if (result.channels.isEmpty() && result.playlists.isEmpty()) {
            JsonLiveParseOutcome(false, JsonLiveParseResult(), "未解析到可用频道，已保留原频道列表")
        } else {
            JsonLiveParseOutcome(true, result)
        }
    }
}
