package com.bulusky.tv.data

import java.net.URLEncoder

data class VodItem(
    val id: String,
    val title: String,
    val streamUrl: String,
    val isEpisode: Boolean,
    val seriesTitle: String? = null,
    val season: Int = 1,
    val episode: Int = 1
)

data class SeriesGroup(val title: String, val episodes: List<VodItem>)

object XtreamVodHelper {
    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
    fun apiUrl(server: String, user: String, pass: String, action: String, extra: String = ""): String {
        val tail = if (extra.isNotBlank()) "&$extra" else ""
        return "${server.trimEnd('/')}/player_api.php?username=${enc(user)}&password=${enc(pass)}&action=$action$tail"
    }
    fun movieUrl(server: String, user: String, pass: String, streamId: String, ext: String = "mp4") =
        "${server.trimEnd('/')}/movie/${enc(user)}/${enc(pass)}/$streamId.$ext"
    fun seriesUrl(server: String, user: String, pass: String, episodeId: String, ext: String = "mp4") =
        "${server.trimEnd('/')}/series/${enc(user)}/${enc(pass)}/$episodeId.$ext"
}

data class MediaServerConfig(val serverUrl: String, val accessToken: String, val userId: String) {
    fun streamUrl(itemId: String) = "${serverUrl.trimEnd('/')}/Videos/$itemId/stream?static=true&api_key=${URLEncoder.encode(accessToken, "UTF-8")}"
}

object M3uEpisodeAggregator {
    private val epRegex = Regex("""^(.*?)[ ._\-\[\(]*(?:[Ss](\d{1,2})\s*[Ee](\d{1,4})|[Ee][Pp]?\s*(\d{1,4})|第\s*(\d{1,4})\s*[集话期])""")
    fun group(entries: List<Pair<String, String>>): Pair<List<SeriesGroup>, List<VodItem>> {
        val series = linkedMapOf<String, MutableList<VodItem>>()
        val movies = mutableListOf<VodItem>()
        entries.forEachIndexed { idx, (title, url) ->
            val m = epRegex.find(title.trim())
            if (m != null) {
                val sTitle = m.groupValues[1].trim(' ', '-', '_', '.', '[', ']', '(', ')')
                val season = m.groupValues[2].toIntOrNull() ?: 1
                val ep = (m.groupValues[3].ifBlank { m.groupValues[4].ifBlank { m.groupValues[5] } }).toIntOrNull() ?: 1
                series.getOrPut(sTitle) { mutableListOf() }.add(VodItem("$idx", title, url, true, sTitle, season, ep))
            } else {
                movies.add(VodItem("$idx", title, url, false))
            }
        }
        val groups = series.map { (k, v) -> SeriesGroup(k, v.sortedWith(compareBy({ it.season }, { it.episode }))) }
        return groups to movies
    }
}

data class SmbConfig(val name: String = "我的 SMB", val host: String = "", val share: String = "", val path: String = "", val username: String = "", val password: String = "") {
    fun buildSmbUrl(): String {
        val auth = if (username.isNotBlank()) "$username:$password@" else ""
        val cleanShare = share.trim('/')
        val cleanPath = path.trim('/')
        return if (cleanPath.isEmpty()) "smb://$auth$host/$cleanShare" else "smb://$auth$host/$cleanShare/$cleanPath"
    }
}
