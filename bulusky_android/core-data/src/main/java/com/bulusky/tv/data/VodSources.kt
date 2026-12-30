package com.bulusky.tv.data

import com.bulusky.tv.core.PlaybackUrlSafety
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

    // 服务器地址只接受 http/https 且无控制字符；不合法返回空串，调用方判失败，
    // 不把 file:// 等注入地址拼进请求。账号密码按 Xtream 协议进查询/路径，
    // 调用方禁止把拼好的 URL 写日志（内含凭据）。
    private fun safeServer(server: String): String {
        val clean = server.trim().trimEnd('/')
        return if (PlaybackUrlSafety.isHttpUrl(clean)) clean else ""
    }

    private fun safeId(id: String): String =
        id.trim().takeIf { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }
            .orEmpty()

    private fun safeExt(ext: String): String =
        ext.trim().lowercase().takeIf { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() } }
            ?: "mp4"

    fun apiUrl(server: String, user: String, pass: String, action: String, extra: String = ""): String {
        val base = safeServer(server)
        if (base.isEmpty()) return ""
        val safeAction = action.trim().takeIf {
            it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c == '_' }
        } ?: return ""
        // extra 只允许 key=value&... 形态且无控制字符/空格/#，防参数注入。
        val tail = if (extra.isNotBlank() &&
            !PlaybackUrlSafety.hasControlCharacters(extra) &&
            extra.none { it == ' ' || it == '#' || it == '\r' || it == '\n' }
        ) "&$extra" else ""
        return "$base/player_api.php?username=${enc(user)}&password=${enc(pass)}&action=$safeAction$tail"
    }

    fun movieUrl(server: String, user: String, pass: String, streamId: String, ext: String = "mp4"): String {
        val base = safeServer(server)
        val id = safeId(streamId)
        if (base.isEmpty() || id.isEmpty()) return ""
        return "$base/movie/${enc(user)}/${enc(pass)}/$id.${safeExt(ext)}"
    }

    fun seriesUrl(server: String, user: String, pass: String, episodeId: String, ext: String = "mp4"): String {
        val base = safeServer(server)
        val id = safeId(episodeId)
        if (base.isEmpty() || id.isEmpty()) return ""
        return "$base/series/${enc(user)}/${enc(pass)}/$id.${safeExt(ext)}"
    }
}

data class MediaServerConfig(val serverUrl: String, val accessToken: String, val userId: String) {
    // api_key 按 Emby/Jellyfin 协议进查询参数，调用方禁止把该 URL 写日志。
    fun streamUrl(itemId: String): String {
        val base = serverUrl.trim().trimEnd('/')
        val id = itemId.trim()
        if (!PlaybackUrlSafety.isHttpUrl(base) || id.isEmpty() ||
            PlaybackUrlSafety.hasControlCharacters(id)
        ) {
            return ""
        }
        return "$base/Videos/${URLEncoder.encode(id, "UTF-8")}/stream?static=true&api_key=${URLEncoder.encode(accessToken, "UTF-8")}"
    }

    // data class 默认 toString 会带出 accessToken，覆盖为脱敏版本防日志泄漏。
    override fun toString(): String =
        "MediaServerConfig(serverUrl=$serverUrl, accessToken=***, userId=$userId)"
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
    /**
     * SMB URL（凭据百分号编码后进 userinfo；该 URL 内含密码，
     * 禁止写日志、禁止以明文文字展示）。主机含控制字符/斜杠时返回空串。
     */
    fun buildSmbUrl(): String {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty() || PlaybackUrlSafety.hasControlCharacters(cleanHost) ||
            cleanHost.contains('/') || cleanHost.contains('@')
        ) {
            return ""
        }
        fun encSeg(v: String) = URLEncoder.encode(v, "UTF-8").replace("+", "%20")
        val auth = if (username.isNotBlank()) "${encSeg(username)}:${encSeg(password)}@" else ""
        val cleanShare = share.trim('/').split('/').filter { it.isNotEmpty() }
            .joinToString("/") { encSeg(it) }
        val cleanPath = path.trim('/').split('/').filter { it.isNotEmpty() && it != ".." }
            .joinToString("/") { encSeg(it) }
        return if (cleanPath.isEmpty()) "smb://$auth$cleanHost/$cleanShare"
        else "smb://$auth$cleanHost/$cleanShare/$cleanPath"
    }

    override fun toString(): String =
        "SmbConfig(name=$name, host=$host, share=$share, path=$path, username=$username, password=***)"
}
