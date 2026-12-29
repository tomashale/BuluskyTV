package com.bulusky.tv.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLSocketFactory
import javax.xml.parsers.DocumentBuilderFactory

data class TvWebDavConfig(
    val serverUrl: String = "",
    val path: String = "/dav",
    val username: String = "",
    val password: String = ""
) {
    fun buildRootUrl(): String {
        var addr = serverUrl.trim()
        if (addr.isEmpty()) return ""
        if (!addr.startsWith("http://", true) && !addr.startsWith("https://", true)) {
            addr = "http://$addr"
        }
        val uri = runCatching { URI(addr) }.getOrNull()
        val p = path.trim().ifEmpty { "/dav" }.let { if (it.startsWith("/")) it else "/$it" }
        val finalUrl = if (uri != null && (uri.path.isNullOrEmpty() || uri.path == "/")) {
            addr.trimEnd('/') + p
        } else {
            addr
        }
        return if (finalUrl.endsWith("/")) finalUrl else "$finalUrl/"
    }

    /** 鉴权头：凭据只走 Authorization 头，绝不拼进播放/海报 URL 的 userinfo。 */
    fun authHeaders(): Map<String, String> {
        if (username.isBlank()) return emptyMap()
        val token = Base64.encodeToString(
            "$username:$password".toByteArray(Charsets.UTF_8), Base64.NO_WRAP
        )
        return mapOf("Authorization" to "Basic $token")
    }

    /** 播放 URL 只做 userinfo 剥离，不再把账号密码拼进 URL。 */
    fun buildPlayableUrl(rawUrl: String): String {
        return try {
            val uri = URI(rawUrl)
            if (uri.userInfo.isNullOrBlank()) rawUrl
            else URI(uri.scheme, null, uri.host, uri.port, uri.path, uri.query, uri.fragment)
                .toASCIIString()
        } catch (_: Exception) {
            rawUrl
        }
    }
}

object TvWebDavScanner {
    private const val PREF_NAME = "bulusky_tv_webdav_prefs"
    private val videoExtRegex = Regex("\\.(mp4|mkv|avi|mov|ts|m2ts|flv|wmv|webm|rmvb|iso)$", RegexOption.IGNORE_CASE)
    private val imageExtRegex = Regex("\\.(jpg|jpeg|png|webp)$", RegexOption.IGNORE_CASE)
    private val yearRegex = Regex("\\b(19\\d{2}|20[0-2]\\d)\\b")
    private val seasonEpRegex = Regex("(?:S(\\d{1,2})E(\\d{1,3})|第(\\d{1,3})[集话期]|EP?(\\d{1,3})\\b)", RegexOption.IGNORE_CASE)

    private val memoryCache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private val legacyKeys = listOf(
        "server_url", "path", "username", "password",
        "server_url_backup", "path_backup", "username_backup", "password_backup"
    )

    /** 清除旧版单 WebDAV 配置的全部键（地址/账号/密码及备份、加密副本）。 */
    fun clearLegacyConfig(context: Context) {
        val editor = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
        legacyKeys.forEach { editor.remove(it) }
        editor.remove("config_enc").apply()
    }

    fun loadConfig(context: Context): TvWebDavConfig {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val enc = sp.getString("config_enc", null)
        if (!enc.isNullOrBlank()) {
            val plain = TvCrypto.decrypt(enc)
            if (plain.isNotBlank()) {
                return runCatching {
                    val o = org.json.JSONObject(plain)
                    TvWebDavConfig(
                        serverUrl = o.optString("serverUrl", ""),
                        path = o.optString("path", "/dav").ifBlank { "/dav" },
                        username = o.optString("username", ""),
                        password = o.optString("password", "")
                    )
                }.getOrDefault(TvWebDavConfig("", "/dav", "", ""))
            }
        }
        val legacy = runCatching { TvWebDavConfig(
            serverUrl = sp.getString("server_url", "") ?: "",
            path = sp.getString("path", "/dav") ?: "/dav",
            username = sp.getString("username", "") ?: "",
            password = sp.getString("password", "") ?: ""
        ) }.getOrDefault(TvWebDavConfig("", "/dav", "", ""))
        // 旧明文读到后迁移为加密存储并删除全部明文键（含备份）。
        if (legacy.serverUrl.isNotBlank() || legacy.username.isNotBlank() ||
            legacy.password.isNotBlank()
        ) {
            saveConfig(context, legacy)
        }
        return legacy
    }

    /** 配置整体加密落盘（TvCrypto/KeyStore AES-GCM），不再明文存地址/账号/密码。 */
    fun saveConfig(context: Context, cfg: TvWebDavConfig) {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val json = org.json.JSONObject()
            .put("serverUrl", cfg.serverUrl.trim())
            .put("path", cfg.path.trim().ifEmpty { "/dav" })
            .put("username", cfg.username.trim())
            .put("password", cfg.password)
            .toString()
        val enc = TvCrypto.encrypt(json)
        val editor = sp.edit()
        legacyKeys.forEach { editor.remove(it) }
        // 加密失败绝不回退明文：保留旧加密副本不动，避免凭据明文落盘。
        if (enc.isNotEmpty()) editor.putString("config_enc", enc)
        editor.commit()
    }

    suspend fun testConnection(cfg: TvWebDavConfig): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val root = cfg.buildRootUrl()
        if (root.isBlank()) return@withContext false to "请输入服务器地址"
        try {
            val (code, _) = sendPropfind(root, cfg.username, cfg.password, depth = "0")
            when {
                code in 200..299 -> true to "WebDAV 连通成功"
                code == 401 -> false to "鉴权失败，请检查账号密码"
                else -> false to "服务器响应异常，请检查地址与路径"
            }
        } catch (e: Exception) {
            false to "连接失败，请检查网络与地址"
        }
    }

    suspend fun scanRecursive(
        cfg: TvWebDavConfig,
        maxDepth: Int = 3,
        maxVideos: Int = 300
    ): Pair<List<TvMediaItem>, String?> = withContext(Dispatchers.IO) {
        val rootUrl = cfg.buildRootUrl()
        if (rootUrl.isBlank()) return@withContext emptyList<TvMediaItem>() to "尚未配置 WebDAV 地址"

        val queue = ArrayDeque<Pair<String, Int>>()
        val visited = HashSet<String>()
        queue.add(rootUrl to 0)
        visited.add(rootUrl.lowercase())

        val folderVideos = LinkedHashMap<String, MutableList<RawDavFile>>()
        val folderPosters = HashMap<String, String>()
        val sameNamePosters = HashMap<String, String>()
        val folderNfos = HashMap<String, String>()
        val sameNameNfos = HashMap<String, String>()
        var totalVideos = 0
        var firstError: String? = null

        while (queue.isNotEmpty() && totalVideos < maxVideos) {
            val (currentUrl, depth) = queue.removeFirst()
            val (code, body) = try {
                sendPropfind(currentUrl, cfg.username, cfg.password, depth = "1")
            } catch (e: Exception) {
                if (depth == 0) firstError = "连接失败，请检查网络与地址"
                continue
            }

            if (code == 401) {
                if (depth == 0) return@withContext emptyList<TvMediaItem>() to "读取目录失败，鉴权未通过，请检查账号密码"
                continue
            }
            if (code !in 200..299 || body.isBlank()) {
                if (depth == 0) firstError = "读取目录失败，请检查地址与路径"
                continue
            }

            val entries = parseDavXml(currentUrl, body)
            for (entry in entries) {
                if (entry.isDir) {
                    if (depth < maxDepth) {
                        val nextUrl = if (entry.fullUrl.endsWith("/")) entry.fullUrl else "${entry.fullUrl}/"
                        if (visited.add(nextUrl.lowercase())) {
                            queue.add(nextUrl to (depth + 1))
                        }
                    }
                } else if (imageExtRegex.containsMatchIn(entry.name)) {
                    val lower = entry.name.lowercase()
                    sameNamePosters[currentUrl + "|" + entry.name.substringBeforeLast('.').lowercase()] = entry.fullUrl
                    if (!folderPosters.containsKey(currentUrl) ||
                        lower.contains("poster") || lower.contains("cover") || lower.contains("folder")
                    ) {
                        folderPosters[currentUrl] = entry.fullUrl
                    }
                } else if (entry.name.endsWith(".nfo", true)) {
                    // v16 B3：TV 补 NFO 解析（与手机同一口径），同名/文件夹两级。
                    val base = entry.name.substringBeforeLast('.').lowercase()
                    sameNameNfos[currentUrl + "|" + base] = entry.fullUrl
                    if (base in listOf("movie", "tvshow", "folder", "index") || !folderNfos.containsKey(currentUrl)) {
                        folderNfos[currentUrl] = entry.fullUrl
                    }
                } else if (videoExtRegex.containsMatchIn(entry.name)) {
                    folderVideos.getOrPut(currentUrl) { mutableListOf() }.add(entry)
                    totalVideos++
                    if (totalVideos >= maxVideos) break
                }
            }
        }

        val items = buildCatalog(cfg, folderVideos, folderPosters, sameNamePosters, folderNfos, sameNameNfos)
        items to firstError
    }

    suspend fun loadPosterBitmap(context: Context, posterUrl: String, cfg: TvWebDavConfig, headers: Map<String, String> = emptyMap()): Bitmap? = withContext(Dispatchers.IO) {
        if (posterUrl.isBlank()) return@withContext null
        // 缓存键含鉴权头哈希：不同挂载同 URL 不同凭据不串海报，键本身不含明文凭据。
        val effectiveHeaders = headers.ifEmpty { cfg.authHeaders() }
        val cacheKey = posterUrl + "|" + sha256Short(effectiveHeaders["Authorization"].orEmpty())
        memoryCache.get(cacheKey)?.let { return@withContext it }

        val cacheDir = File(context.cacheDir, "bulusky_posters").apply { mkdirs() }
        val file = File(cacheDir, sha256Short(cacheKey) + ".img")

        val bytes: ByteArray? = if (posterUrl.startsWith("content://")) {
            runCatching {
                context.contentResolver.openInputStream(android.net.Uri.parse(posterUrl))?.use { it.readBytes() }
            }.getOrNull()
        } else if (file.exists() && file.length() > 0) {
            runCatching { file.readBytes() }.getOrNull()
        } else {
            runCatching {
                val conn = (URL(posterUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 8000
                    instanceFollowRedirects = true
                    effectiveHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                try {
                    if (conn.responseCode in 200..299) conn.inputStream.readBytes() else null
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        }

        if (bytes == null || bytes.isEmpty()) return@withContext null

        fun decode(data: ByteArray): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > 420 || bounds.outHeight / sample > 630) sample *= 2
            return BitmapFactory.decodeByteArray(
                data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample }
            )
        }
        var bmp = decode(bytes)
        if (bmp == null && !posterUrl.startsWith("content://")) {
            // 坏图缓存失效：删缓存回源重试一次，只缓存能解码的真图片（v16 B2）。
            runCatching { file.delete() }
            val fresh = runCatching {
                val conn = (URL(posterUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 8000
                    instanceFollowRedirects = true
                    effectiveHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                try {
                    if (conn.responseCode in 200..299) conn.inputStream.readBytes() else null
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (fresh != null && fresh.isNotEmpty()) {
                bmp = decode(fresh)
                if (bmp != null) runCatching { file.writeBytes(fresh) }
            }
        }
        if (bmp != null) memoryCache.put(cacheKey, bmp)
        bmp
    }

    private data class RawDavFile(
        val name: String,
        val fullUrl: String,
        val isDir: Boolean,
        val updatedAt: Long
    )

    private fun sendPropfind(targetUrl: String, user: String, pass: String, depth: String, redirectsLeft: Int = 3): Pair<Int, String> {
        val uri = URI(targetUrl)
        val isHttps = uri.scheme.equals("https", true)
        val host = uri.host ?: throw IllegalArgumentException("无效地址")
        val port = if (uri.port > 0) uri.port else if (isHttps) 443 else 80
        val rawPath = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")

        val socket: Socket = if (isHttps) {
            SSLSocketFactory.getDefault().createSocket()
        } else {
            Socket()
        }
        socket.connect(InetSocketAddress(host, port), 8000)
        socket.soTimeout = 10000

        socket.use { sock ->
            val hostHeader = if ((isHttps && port == 443) || (!isHttps && port == 80)) host else "$host:$port"
            val req = StringBuilder()
                .append("PROPFIND ").append(rawPath).append(" HTTP/1.1\r\n")
                .append("Host: ").append(hostHeader).append("\r\n")
                .append("User-Agent: BuluskyTV-AndroidTV/1.0\r\n")
                .append("Depth: ").append(depth).append("\r\n")
                .append("Connection: close\r\n")
            if (user.isNotBlank()) {
                val token = Base64.encodeToString("$user:$pass".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                req.append("Authorization: Basic ").append(token).append("\r\n")
            }
            // B5：显式请求 getlastmodified，updatedAt 用文件真实修改时间排序，
            // 不再拿扫描时刻冒充（无此属性时才回退扫描时刻，见 parseDavXml）。
            val propBody = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<propfind xmlns=\"DAV:\"><prop><displayname/><resourcetype/>" +
                "<getlastmodified/></prop></propfind>"
            val propBytes = propBody.toByteArray(Charsets.UTF_8)
            req.append("Content-Type: application/xml; charset=utf-8\r\n")
            req.append("Content-Length: ").append(propBytes.size).append("\r\n\r\n")

            val out = sock.getOutputStream()
            out.write(req.toString().toByteArray(Charsets.UTF_8))
            out.write(propBytes)
            out.flush()

            val raw = sock.getInputStream().readBytes()
            val sep = findHeaderEnd(raw)
            if (sep < 0) return 0 to ""

            val headerText = String(raw, 0, sep, Charsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            val statusCode = lines.firstOrNull()?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
            val headers = HashMap<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    headers[lines[i].substring(0, idx).trim().lowercase()] = lines[i].substring(idx + 1).trim()
                }
            }

            if (statusCode in listOf(301, 302, 307, 308) && redirectsLeft > 0) {
                val loc = headers["location"]
                if (!loc.isNullOrBlank()) {
                    val next = uri.resolve(loc).toASCIIString()
                    return sendPropfind(next, user, pass, depth, redirectsLeft - 1)
                }
            }

            val bodyStart = sep + 4
            val bodyBytes = if (bodyStart < raw.size) raw.copyOfRange(bodyStart, raw.size) else ByteArray(0)
            val decoded = if (headers["transfer-encoding"]?.contains("chunked", true) == true) {
                decodeChunked(bodyBytes)
            } else {
                bodyBytes
            }
            return statusCode to String(decoded, Charsets.UTF_8)
        }
    }

    private fun findHeaderEnd(bytes: ByteArray): Int {
        for (i in 0 until bytes.size - 3) {
            if (bytes[i] == 13.toByte() && bytes[i + 1] == 10.toByte() &&
                bytes[i + 2] == 13.toByte() && bytes[i + 3] == 10.toByte()
            ) return i
        }
        return -1
    }

    private fun decodeChunked(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var pos = 0
        while (pos < input.size) {
            var lineEnd = pos
            while (lineEnd < input.size - 1 && !(input[lineEnd] == 13.toByte() && input[lineEnd + 1] == 10.toByte())) {
                lineEnd++
            }
            if (lineEnd >= input.size - 1) break
            val sizeHex = String(input, pos, lineEnd - pos, Charsets.US_ASCII).trim().substringBefore(';')
            val chunkSize = sizeHex.toIntOrNull(16) ?: break
            pos = lineEnd + 2
            if (chunkSize <= 0 || pos + chunkSize > input.size) break
            out.write(input, pos, chunkSize)
            pos += chunkSize + 2
        }
        return out.toByteArray()
    }

    private fun parseDavXml(dirUrl: String, xml: String): List<RawDavFile> {
        val list = mutableListOf<RawDavFile>()
        try {
            val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
            val baseUri = URI(if (dirUrl.endsWith("/")) dirUrl else "$dirUrl/")
            val responses = doc.getElementsByTagNameNS("*", "response")

            for (i in 0 until responses.length) {
                val el = responses.item(i) as? Element ?: continue
                val href = el.getElementsByTagNameNS("*", "href").item(0)?.textContent?.trim() ?: continue
                if (href.isBlank()) continue

                val fullUri = runCatching { baseUri.resolve(href) }.getOrNull() ?: continue
                if (fullUri.path.trimEnd('/').equals(baseUri.path.trimEnd('/'), true)) continue

                val isDir = el.getElementsByTagNameNS("*", "collection").length > 0 || href.endsWith("/")
                val rawName = fullUri.rawPath.trimEnd('/').substringAfterLast('/')
                val name = runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrDefault(rawName)
                if (name.isBlank() || name.startsWith(".")) continue

                val modifiedText = el.getElementsByTagNameNS("*", "getlastmodified")
                    .item(0)?.textContent?.trim().orEmpty()
                val updatedAt = parseDavModified(modifiedText) ?: System.currentTimeMillis()
                list.add(RawDavFile(name, fullUri.toASCIIString(), isDir, updatedAt))
            }
        } catch (_: Exception) {
        }
        return list
    }

    /** getlastmodified 解析：RFC 1123（WebDAV 标准）优先，兼容 ISO-8601 变体；解析失败返回 null。 */
    private fun parseDavModified(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, dd MMM yyyy HH:mm:ss 'GMT'",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd HH:mm:ss"
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                val fmt = SimpleDateFormat(pattern, Locale.US)
                if (pattern.endsWith("'Z'") || pattern.endsWith("'GMT'")) {
                    fmt.timeZone = TimeZone.getTimeZone("GMT")
                }
                fmt.isLenient = false
                fmt.parse(text)?.time
            }.getOrNull()
            if (parsed != null && parsed > 0L) return parsed
        }
        return null
    }

    private data class TvNfoInfo(
        val title: String = "", val year: String = "", val rating: String = "",
        val thumb: String = "", val mediaType: String = ""
    )

    private fun fetchNfo(url: String, cfg: TvWebDavConfig): TvNfoInfo {
        val text = runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 8000
                cfg.authHeaders().forEach { (k, v) -> setRequestProperty(k, v) }
            }
            try {
                if (conn.responseCode in 200..299) {
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } else ""
            } finally {
                conn.disconnect()
            }
        }.getOrDefault("")
        if (text.isBlank()) return TvNfoInfo()
        fun tag(name: String): String =
            Regex("<$name[^>]*>(.*?)</$name>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(text)?.groupValues?.getOrNull(1)
                ?.replace(Regex("<[^>]+>"), "")?.trim().orEmpty()
        val rating = (tag("rating").ifBlank { tag("value") }).toDoubleOrNull()
            ?.takeIf { it > 0 }?.let { String.format("%.1f", it) } ?: ""
        return TvNfoInfo(
            title = tag("title").ifBlank { tag("originaltitle") },
            year = tag("year").ifBlank { tag("premiered").take(4) },
            rating = rating,
            thumb = tag("thumb"),
            mediaType = when {
                text.contains("<tvshow", true) -> "电视剧"
                text.contains("<movie", true) -> "电影"
                else -> ""
            }
        )
    }

    private fun resolveThumb(thumb: String, dirUrl: String): String {
        val t = thumb.trim()
        if (t.isBlank()) return ""
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) return t
        return runCatching {
            URI(if (dirUrl.endsWith("/")) dirUrl else "$dirUrl/").resolve(t).toASCIIString()
        }.getOrDefault("")
    }

    private fun isEpisodeLikeName(base: String): Boolean {
        val b = base.trim()
        return seasonEpRegex.containsMatchIn(b) ||
            b.matches(Regex("^\\d{1,3}$")) ||
            b.matches(Regex("^.+[\\s._\\-\\[\\(]\\d{1,3}$"))
    }

    private fun titleOrFolder(baseName: String, folderTitle: String, segs: List<String>): String {
        val cleaned = cleanTitle(baseName)
        val numericOnly = cleaned.isBlank() || cleaned.all { it.isDigit() } ||
            cleaned.matches(Regex("^(EP?|第)?\\s*\\d{1,3}[集话期]?$", RegexOption.IGNORE_CASE))
        if (!numericOnly) return cleaned
        val folderClean = cleanTitle(folderTitle)
        if (folderClean.isNotBlank() && !folderClean.all { it.isDigit() }) return folderClean
        val parent = segs.getOrNull(segs.size - 2)?.let { cleanTitle(it) }.orEmpty()
        return parent.ifBlank { cleaned.ifBlank { baseName } }
    }

    private fun buildCatalog(
        cfg: TvWebDavConfig,
        folderVideos: Map<String, List<RawDavFile>>,
        folderPosters: Map<String, String>,
        sameNamePosters: Map<String, String> = emptyMap(),
        folderNfos: Map<String, String> = emptyMap(),
        sameNameNfos: Map<String, String> = emptyMap()
    ): List<TvMediaItem> {
        val nfoCache = HashMap<String, TvNfoInfo>()
        fun nfoFor(url: String?): TvNfoInfo {
            if (url.isNullOrBlank()) return TvNfoInfo()
            return nfoCache.getOrPut(url) { fetchNfo(url, cfg) }
        }
        val result = mutableListOf<TvMediaItem>()
        for ((dirUrl, rawList) in folderVideos) {
            val videos = rawList.sortedBy { it.name.lowercase() }
            val poster = folderPosters[dirUrl] ?: ""
            val segs = runCatching { URI(dirUrl).rawPath }.getOrDefault("")
                .trim('/').split('/').filter { it.isNotBlank() }
                .map { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            val folderTitle = segs.lastOrNull() ?: "影视资源"
            val pathText = segs.joinToString("/")

            val episodeLike = videos.count { isEpisodeLikeName(it.name.substringBeforeLast('.')) }
            val looksLikeSeries = videos.size >= 2 &&
                (videos.any { seasonEpRegex.containsMatchIn(it.name) } ||
                    episodeLike * 2 >= videos.size)
            if (looksLikeSeries) {
                val nfo = nfoFor(folderNfos[dirUrl])
                val year = nfo.year.ifBlank { extractYear(folderTitle) ?: extractYear(videos.first().name) ?: "" }
                // 选集真填充：每集标题（SxxExx/第x集优先，否则文件名）+ 无 userinfo 的
                // 播放 URL，鉴权走 item.headers，海报与播放共用同一组真实 headers。
                val episodes = videos.map { v ->
                    episodeTitle(v.name) to cfg.buildPlayableUrl(v.fullUrl)
                }
                result.add(
                    TvMediaItem(
                        id = dirUrl,
                        title = nfo.title.ifBlank { cleanTitle(folderTitle) },
                        category = nfo.mediaType.ifBlank { inferCategory(pathText, true) },
                        genre = inferGenre(pathText),
                        region = inferRegion(pathText),
                        year = year,
                        rating = nfo.rating,
                        subText = "共 ${videos.size} 集",
                        posterUrl = poster.ifBlank { resolveThumb(nfo.thumb, dirUrl) },
                        playUrl = episodes.first().second,
                        updatedAt = videos.maxOf { it.updatedAt },
                        headers = cfg.authHeaders(),
                        episodes = episodes
                    )
                )
            } else {
                for (v in videos) {
                    val baseName = v.name.substringBeforeLast('.')
                    val nfo = nfoFor(sameNameNfos[dirUrl + "|" + baseName.lowercase()] ?: folderNfos[dirUrl])
                    val year = nfo.year.ifBlank { extractYear(baseName) ?: extractYear(folderTitle) ?: "" }
                    val quality = inferQuality(baseName)
                    result.add(
                        TvMediaItem(
                            id = v.fullUrl,
                            title = nfo.title.ifBlank { titleOrFolder(baseName, folderTitle, segs) },
                            category = nfo.mediaType.ifBlank {
                                inferCategory("$pathText/$baseName", seasonEpRegex.containsMatchIn(baseName))
                            },
                            genre = inferGenre("$pathText/$baseName"),
                            region = inferRegion("$pathText/$baseName"),
                            year = year,
                            rating = nfo.rating,
                            subText = listOf(year, quality).filter { it.isNotBlank() }.joinToString(" · "),
                            posterUrl = sameNamePosters[dirUrl + "|" + baseName.lowercase()]
                                ?: poster.ifBlank { resolveThumb(nfo.thumb, dirUrl) },
                            playUrl = cfg.buildPlayableUrl(v.fullUrl),
                            updatedAt = v.updatedAt,
                            headers = cfg.authHeaders()
                        )
                    )
                }
            }
        }
        return result.sortedByDescending { it.updatedAt }
    }

    private fun episodeTitle(fileName: String): String {
        val base = fileName.substringBeforeLast('.')
        val m = seasonEpRegex.find(base)
        if (m != null) {
            val season = m.groupValues.getOrNull(1)?.toIntOrNull()
            val ep = m.groupValues.getOrNull(2)?.toIntOrNull()
                ?: m.groupValues.getOrNull(3)?.toIntOrNull()
                ?: m.groupValues.getOrNull(4)?.toIntOrNull()
            if (ep != null) {
                return if (season != null) "第${season}季 第${ep}集" else "第${ep}集"
            }
        }
        if (base.trim().matches(Regex("^\\d{1,3}$"))) return "第${base.trim().toInt()}集"
        return cleanTitle(base).ifBlank { base }
    }

    private fun cleanTitle(raw: String): String {
        var s = raw.replace(Regex("\\.(mp4|mkv|avi|mov|ts|m2ts|flv|wmv)$", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("(2160p|1080p|720p|4K|HDR|HEVC|x265|x264|REMUX|WEB-DL|BluRay|国语|中字|双语).*$", RegexOption.IGNORE_CASE), "")
        s = s.replace('.', ' ').replace('_', ' ').trim(' ', '-', '[', ']')
        return s.ifBlank { raw }
    }

    private fun extractYear(t: String): String? = yearRegex.find(t)?.groupValues?.getOrNull(1)

    private fun inferQuality(name: String): String = when {
        Regex("2160p|4K|UHD", RegexOption.IGNORE_CASE).containsMatchIn(name) -> "4K"
        Regex("1080p|REMUX|BluRay", RegexOption.IGNORE_CASE).containsMatchIn(name) -> "1080P"
        else -> "未知"
    }

    private fun inferCategory(t: String, isSeries: Boolean): String = when {
        Regex("动漫|动画|番剧|Anime", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "动漫"
        Regex("综艺|真人秀", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "综艺"
        Regex("纪录片|BBC|探索", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "纪录片"
        Regex("演唱会|音乐会|Live", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "演唱会"
        isSeries || Regex("剧集|电视剧|连续剧|国剧|美剧|韩剧|日剧", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "电视剧"
        // 单文件非剧集默认电影（与手机 fallback 一致）；旧逻辑落"未知"而筛选行无此项，
        // 点"电影"漏掉绝大多数 WebDAV 影片（v16 B4）。
        else -> "电影"
    }

    private fun inferGenre(t: String): String = when {
        Regex("科幻|Sci-Fi", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "科幻"
        Regex("喜剧|搞笑|哈哈", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "喜剧"
        Regex("动作|武侠|功夫", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "动作"
        Regex("悬疑|犯罪|推理", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "悬疑"
        Regex("爱情|浪漫", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "爱情"
        Regex("动画|动漫|番剧", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "动画"
        Regex("战争", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "战争"
        else -> "未知"
    }

    private fun inferRegion(t: String): String = when {
        Regex("香港|港剧|TVB", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "中国香港"
        Regex("台湾|台剧", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "中国台湾"
        Regex("日本|日剧|日漫", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "日本"
        Regex("韩国|韩剧", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "韩国"
        Regex("美国|欧美|美剧|好莱坞", RegexOption.IGNORE_CASE).containsMatchIn(t) -> "欧美"
        else -> "未知"
    }

    private fun sha256Short(s: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        return bytes.take(8).joinToString("") { "%02x".format(it) }
    }
}
