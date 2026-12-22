package com.bulusky.tv.data

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

data class JsonLiveChannel(
    val name: String,
    val url: String,
    val group: String = "默认分组",
    val logo: String = "",
    val epgUrl: String = "",
    val userAgent: String = ""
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

object JsonLiveParser {
    private fun isPlayableUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("rtsp://") || lower.startsWith("rtmp://") ||
            lower.startsWith("udp://") || lower.startsWith("rtp://")
    }

    private fun pick(obj: JSONObject, vararg keys: String): String {
        for (k in keys) {
            val v = obj.optString(k, "").trim()
            if (v.isNotEmpty() && v != "null") return v
        }
        return ""
    }

    fun parse(rawJson: String): JsonLiveParseResult {
        val channels = mutableListOf<JsonLiveChannel>()
        val playlists = mutableListOf<JsonLivePlaylistRef>()
        val seenChannels = mutableSetOf<String>()
        val seenPlaylists = mutableSetOf<String>()
        var ignoredSpider = false

        fun addChannel(name: String, url: String, group: String, logo: String, epg: String, ua: String) {
            if (!isPlayableUrl(url)) return
            val u = url.trim()
            val n = name.trim().ifEmpty { u }
            if (seenChannels.add("$n|$u")) {
                channels.add(JsonLiveChannel(n, u, group.ifEmpty { "默认分组" }, logo, epg, ua))
            }
        }

        fun addPlaylist(name: String, url: String, epg: String, ua: String) {
            if (!isPlayableUrl(url)) return
            val u = url.trim()
            if (seenPlaylists.add(u)) {
                playlists.add(JsonLivePlaylistRef(name.trim().ifEmpty { "JSON 直播列表" }, u, epg, ua))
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
                val url = pick(entry, "url", "stream_url", "streamUrl", "link")
                if (url.isNotEmpty()) addChannel(name, url, group, logo, epg, ua)
                val urls = entry.optJSONArray("urls")
                if (urls != null) {
                    for (j in 0 until urls.length()) {
                        val u = urls.optString(j, "")
                        if (u.isNotEmpty()) addChannel(name, u, group, logo, epg, ua)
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
                        val live = lives.optJSONObject(i) ?: continue
                        val lname = pick(live, "name", "title")
                        val lepg = pick(live, "epg", "epg_url")
                        val lua = pick(live, "ua", "user_agent", "userAgent")
                        val lurl = pick(live, "url")
                        if (lurl.isNotEmpty()) addPlaylist(lname, lurl, lepg, lua)
                        val inner = live.optJSONArray("channels")
                        if (inner != null) handleList(inner, lname.ifEmpty { "默认分组" })
                    }
                }
                for (k in listOf("channels", "streams", "data")) {
                    val arr = root.optJSONArray(k)
                    if (arr != null) handleList(arr)
                }
            }
        }
        return JsonLiveParseResult(channels, playlists, ignoredSpider)
    }
}
