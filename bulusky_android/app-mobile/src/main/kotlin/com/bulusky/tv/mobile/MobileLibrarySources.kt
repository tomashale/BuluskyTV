package com.bulusky.tv.mobile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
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
import java.net.URLEncoder
import java.security.MessageDigest
import javax.net.ssl.SSLSocketFactory
import javax.xml.parsers.DocumentBuilderFactory

/** 海报加载：内存 + 磁盘缓存，离线可看已缓存海报；只加载真实海报地址，不造假图。 */
object MobilePosterLoader {
    private val memoryCache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    suspend fun load(context: Context, url: String, headers: Map<String, String> = emptyMap()): Bitmap? =
        withContext(Dispatchers.IO) {
            if (url.isBlank()) return@withContext null
            memoryCache.get(url)?.let { return@withContext it }
            val cacheDir = File(context.cacheDir, "bulusky_posters").apply { mkdirs() }
            val file = File(cacheDir, sha256Short(url) + ".img")
            val bytes: ByteArray? = if (file.exists() && file.length() > 0) {
                runCatching { file.readBytes() }.getOrNull()
            } else {
                runCatching {
                    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 6000
                        readTimeout = 8000
                        instanceFollowRedirects = true
                        headers.forEach { (k, v) -> setRequestProperty(k, v) }
                    }
                    try {
                        if (conn.responseCode in 200..299) {
                            conn.inputStream.readBytes().also { data ->
                                if (data.isNotEmpty()) runCatching { file.writeBytes(data) }
                            }
                        } else null
                    } finally {
                        conn.disconnect()
                    }
                }.getOrNull()
            }
            if (bytes == null || bytes.isEmpty()) return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 420 || bounds.outHeight / sample > 630) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            if (bmp != null) memoryCache.put(url, bmp)
            bmp
        }

    private fun sha256Short(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }
}

private fun basicAuthHeader(user: String, pass: String): Map<String, String> =
    if (user.isBlank()) emptyMap()
    else mapOf("Authorization" to "Basic " + Base64.encodeToString("$user:$pass".toByteArray(Charsets.UTF_8), Base64.NO_WRAP))

/**
 * WebDAV 挂载扫描（逻辑对齐 TV 版 TvWebDavScanner，触控端复用）：
 * PROPFIND 递归、无条数硬上限（安全上限 5000 部 / 深度 6）、同名图与文件夹海报、
 * NFO 优先刮削（标题/年份/评分/简介/海报地址取 NFO，缺失才用文件名推断，不造假评分）。
 */
object MobileWebDavScanner {
    private val videoExtRegex = Regex("\\.(mp4|mkv|avi|mov|ts|m2ts|flv|wmv|webm|rmvb|iso)$", RegexOption.IGNORE_CASE)
    private val imageExtRegex = Regex("\\.(jpg|jpeg|png|webp)$", RegexOption.IGNORE_CASE)
    private val yearRegex = Regex("\\b(19\\d{2}|20[0-2]\\d)\\b")
    private val seasonEpRegex = Regex("(?:S(\\d{1,2})E(\\d{1,3})|第(\\d{1,3})[集话期]|EP?(\\d{1,3})\\b)", RegexOption.IGNORE_CASE)

    fun rootUrl(mount: WebDavMount): String {
        var addr = mount.serverUrl.trim()
        if (addr.isEmpty()) return ""
        if (!addr.startsWith("http://", true) && !addr.startsWith("https://", true)) addr = "http://$addr"
        val uri = runCatching { URI(addr) }.getOrNull()
        val p = mount.path.trim().ifEmpty { "/dav" }.let { if (it.startsWith("/")) it else "/$it" }
        val finalUrl = if (uri != null && (uri.path.isNullOrEmpty() || uri.path == "/")) addr.trimEnd('/') + p else addr
        return if (finalUrl.endsWith("/")) finalUrl else "$finalUrl/"
    }

    suspend fun testConnection(mount: WebDavMount): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val root = rootUrl(mount)
        if (root.isBlank()) return@withContext false to "请输入服务器地址"
        try {
            val (code, _) = sendPropfind(root, mount.username, mount.password, "0")
            when {
                code in 200..299 -> true to "连接成功"
                code == 401 || code == 403 -> false to "账号或密码不正确"
                else -> false to "服务器响应异常，请检查地址与路径"
            }
        } catch (_: Exception) {
            false to "连接失败，请检查网络与地址"
        }
    }

    private data class RawFile(val name: String, val fullUrl: String, val isDir: Boolean)
    private data class NfoInfo(
        val title: String = "", val year: String = "", val rating: String = "",
        val plot: String = "", val thumb: String = "",
        val genres: List<String> = emptyList(), val region: String = "",
        val mediaType: String = ""
    )

    /** 从路径分段真实派生媒体类型（动漫/综艺/演唱会/纪录片等目录名），派生不出返回空。 */
    private fun mediaTypeFromPath(segments: List<String>, fallback: String): String {
        val joined = segments.joinToString("/").lowercase()
        return when {
            listOf("动漫", "动画", "anime", "番剧").any { joined.contains(it) } -> "动漫"
            listOf("综艺", "variety").any { joined.contains(it) } -> "综艺"
            listOf("演唱会", "concert", "live演出").any { joined.contains(it) } -> "演唱会"
            listOf("纪录片", "纪录", "documentary").any { joined.contains(it) } -> "纪录片"
            listOf("电视剧", "剧集", "连续剧").any { joined.contains(it) } -> "电视剧"
            listOf("电影", "movie", "film").any { joined.contains(it) } -> "电影"
            else -> fallback
        }
    }

    private fun regionFromPath(segments: List<String>): String {
        val keywords = listOf("国产", "内地", "港台", "香港", "台湾", "欧美", "美国", "英国", "日韩", "日本", "韩国", "泰国", "印度")
        return segments.firstNotNullOfOrNull { seg -> keywords.firstOrNull { seg.contains(it) } }.orEmpty()
    }

    /** 季数：选集名 Sxx 的最大季号；剧集无季号标记时为 1 季（真实集数另在 subText）。 */
    private fun seasonCountOf(names: List<String>): Int {
        val seasons = names.mapNotNull {
            Regex("S(\\d{1,2})E\\d{1,3}", RegexOption.IGNORE_CASE).find(it)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()
        }
        return seasons.maxOrNull() ?: 1
    }

    suspend fun scan(mount: WebDavMount, maxDepth: Int = 6, maxVideos: Int = 5000): Pair<List<LibraryEntry>, String?> =
        withContext(Dispatchers.IO) {
            val root = rootUrl(mount)
            if (root.isBlank()) return@withContext emptyList<LibraryEntry>() to "尚未配置挂载地址"
            val queue = ArrayDeque<Pair<String, Int>>()
            val visited = HashSet<String>()
            queue.add(root to 0)
            visited.add(root.lowercase())
            val folderVideos = LinkedHashMap<String, MutableList<RawFile>>()
            val folderPosters = HashMap<String, String>()
            val sameNamePosters = HashMap<String, String>()
            val folderNfos = HashMap<String, String>()
            val sameNameNfos = HashMap<String, String>()
            var total = 0
            var firstError: String? = null

            while (queue.isNotEmpty() && total < maxVideos) {
                val (currentUrl, depth) = queue.removeFirst()
                val (code, body) = try {
                    sendPropfind(currentUrl, mount.username, mount.password, "1")
                } catch (_: Exception) {
                    if (depth == 0) firstError = "连接失败，请检查网络与地址"
                    continue
                }
                if (code == 401 || code == 403) {
                    if (depth == 0) return@withContext emptyList<LibraryEntry>() to "账号或密码不正确"
                    continue
                }
                if (code !in 200..299 || body.isBlank()) {
                    if (depth == 0) firstError = "读取目录失败，请检查地址与路径"
                    continue
                }
                for (entry in parseDavXml(currentUrl, body)) {
                    when {
                        entry.isDir -> if (depth < maxDepth) {
                            val next = if (entry.fullUrl.endsWith("/")) entry.fullUrl else "${entry.fullUrl}/"
                            if (visited.add(next.lowercase())) queue.add(next to depth + 1)
                        }
                        imageExtRegex.containsMatchIn(entry.name) -> {
                            val lower = entry.name.lowercase()
                            sameNamePosters[entry.name.substringBeforeLast('.').lowercase()] = entry.fullUrl
                            if (!folderPosters.containsKey(currentUrl) ||
                                lower.contains("poster") || lower.contains("cover") || lower.contains("folder")
                            ) folderPosters[currentUrl] = entry.fullUrl
                        }
                        entry.name.endsWith(".nfo", true) -> {
                            val base = entry.name.substringBeforeLast('.').lowercase()
                            sameNameNfos[base] = entry.fullUrl
                            if (base in listOf("movie", "tvshow", "folder", "index") || !folderNfos.containsKey(currentUrl)) {
                                folderNfos[currentUrl] = entry.fullUrl
                            }
                        }
                        videoExtRegex.containsMatchIn(entry.name) -> {
                            folderVideos.getOrPut(currentUrl) { mutableListOf() }.add(entry)
                            total++
                            if (total >= maxVideos) break
                        }
                    }
                }
            }

            val auth = basicAuthHeader(mount.username, mount.password)
            val nfoCache = HashMap<String, NfoInfo>()
            fun nfoFor(url: String?): NfoInfo {
                if (url.isNullOrBlank()) return NfoInfo()
                return nfoCache.getOrPut(url) { fetchNfo(url, mount) }
            }

            val result = mutableListOf<LibraryEntry>()
            for ((dirUrl, rawList) in folderVideos) {
                val videos = rawList.sortedBy { it.name.lowercase() }
                val segs = runCatching { URI(dirUrl).rawPath }.getOrDefault("")
                    .trim('/').split('/').filter { it.isNotBlank() }
                    .map { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                val folderTitle = segs.lastOrNull() ?: "影视资源"
                val looksLikeSeries = videos.size >= 2 && videos.any { seasonEpRegex.containsMatchIn(it.name) }
                if (looksLikeSeries) {
                    val nfo = nfoFor(folderNfos[dirUrl])
                    val poster = folderPosters[dirUrl] ?: nfo.thumb
                    result.add(
                        LibraryEntry(
                            id = "${mount.mountKey()}:webdav:$dirUrl",
                            title = nfo.title.ifBlank { cleanTitle(folderTitle) },
                            playUrl = videos.first().fullUrl,
                            posterUrl = poster,
                            posterHeaders = auth,
                            year = nfo.year.ifBlank { extractYear(folderTitle) ?: "" },
                            ratingText = nfo.rating,
                            overview = nfo.plot,
                            subText = "共 ${videos.size} 集",
                            sourceLabel = "WebDAV",
                            headers = auth,
                            episodes = videos.map { LibraryEpisode(cleanTitle(it.name.substringBeforeLast('.')), it.fullUrl, auth) },
                            updatedAt = System.currentTimeMillis(),
                            mediaType = nfo.mediaType.ifBlank {
                                mediaTypeFromPath(segs, "电视剧")
                            },
                            genres = nfo.genres,
                            region = nfo.region.ifBlank { regionFromPath(segs) },
                            seasonCount = seasonCountOf(videos.map { it.name })
                        )
                    )
                } else {
                    for (v in videos) {
                        val baseName = v.name.substringBeforeLast('.')
                        val nfo = nfoFor(sameNameNfos[baseName.lowercase()] ?: folderNfos[dirUrl])
                        val poster = sameNamePosters[baseName.lowercase()] ?: folderPosters[dirUrl] ?: nfo.thumb
                        result.add(
                            LibraryEntry(
                                id = "${mount.mountKey()}:webdav:${v.fullUrl}",
                                title = nfo.title.ifBlank { cleanTitle(baseName) },
                                playUrl = v.fullUrl,
                                posterUrl = poster,
                                posterHeaders = auth,
                                year = nfo.year.ifBlank { extractYear(baseName) ?: extractYear(folderTitle) ?: "" },
                                ratingText = nfo.rating,
                                overview = nfo.plot,
                                subText = listOf(nfo.year.ifBlank { extractYear(baseName) ?: "" }, inferQuality(baseName))
                                    .filter { it.isNotBlank() }.joinToString(" · "),
                                sourceLabel = "WebDAV",
                                headers = auth,
                                updatedAt = System.currentTimeMillis(),
                                mediaType = nfo.mediaType.ifBlank {
                                    mediaTypeFromPath(segs + baseName, "电影")
                                },
                                genres = nfo.genres,
                                region = nfo.region.ifBlank { regionFromPath(segs) }
                            )
                        )
                    }
                }
            }
            result.sortedBy { it.title.lowercase() } to firstError
        }

    private fun fetchNfo(url: String, mount: WebDavMount): NfoInfo {
        val text = runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 8000
                basicAuthHeader(mount.username, mount.password).forEach { (k, v) -> setRequestProperty(k, v) }
            }
            try {
                if (conn.responseCode in 200..299) conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() } else ""
            } finally {
                conn.disconnect()
            }
        }.getOrDefault("")
        if (text.isBlank()) return NfoInfo()
        val rootType = when {
            text.contains("<tvshow", true) -> "电视剧"
            text.contains("<movie", true) -> "电影"
            else -> ""
        }
        fun tag(name: String): String =
            Regex("<$name[^>]*>(.*?)</$name>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(text)?.groupValues?.getOrNull(1)
                ?.replace(Regex("<[^>]+>"), "")?.trim().orEmpty()
        val ratingRaw = tag("rating").ifBlank { tag("value") }
        val rating = ratingRaw.toDoubleOrNull()?.takeIf { it > 0 }?.let { String.format("%.1f", it) } ?: ""
        val thumb = tag("thumb").takeIf { it.startsWith("http", true) } ?: ""
        val genres = Regex("<genre[^>]*>(.*?)</genre>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(text).map { it.groupValues[1].replace(Regex("<[^>]+>"), "").trim() }
            .filter { it.isNotBlank() }.distinct().toList()
        return NfoInfo(
            title = tag("title").ifBlank { tag("originaltitle") },
            year = tag("year").ifBlank { tag("premiered").take(4) },
            rating = rating,
            plot = tag("plot").ifBlank { tag("outline") },
            thumb = thumb,
            genres = genres,
            region = tag("country"),
            mediaType = when {
                genres.any { it.contains("动画") || it.equals("Animation", true) } &&
                    rootType == "电视剧" -> "动漫"
                genres.any { it.contains("纪录") || it.equals("Documentary", true) } -> "纪录片"
                else -> rootType
            }
        )
    }

    private fun sendPropfind(targetUrl: String, user: String, pass: String, depth: String, redirectsLeft: Int = 3): Pair<Int, String> {
        val uri = URI(targetUrl)
        val isHttps = uri.scheme.equals("https", true)
        val host = uri.host ?: throw IllegalArgumentException("地址无效")
        val port = if (uri.port > 0) uri.port else if (isHttps) 443 else 80
        val rawPath = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
        val socket: Socket = if (isHttps) SSLSocketFactory.getDefault().createSocket() else Socket()
        socket.connect(InetSocketAddress(host, port), 8000)
        socket.soTimeout = 12000
        socket.use { sock ->
            val hostHeader = if ((isHttps && port == 443) || (!isHttps && port == 80)) host else "$host:$port"
            val req = StringBuilder()
                .append("PROPFIND ").append(rawPath).append(" HTTP/1.1\r\n")
                .append("Host: ").append(hostHeader).append("\r\n")
                .append("User-Agent: Bulusky/1.0 (Android)\r\n")
                .append("Depth: ").append(depth).append("\r\n")
                .append("Connection: close\r\n")
            if (user.isNotBlank()) {
                val token = Base64.encodeToString("$user:$pass".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                req.append("Authorization: Basic ").append(token).append("\r\n")
            }
            req.append("Content-Length: 0\r\n\r\n")
            val out = sock.getOutputStream()
            out.write(req.toString().toByteArray(Charsets.UTF_8))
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
                if (idx > 0) headers[lines[i].substring(0, idx).trim().lowercase()] = lines[i].substring(idx + 1).trim()
            }
            if (statusCode in listOf(301, 302, 307, 308) && redirectsLeft > 0) {
                val loc = headers["location"]
                if (!loc.isNullOrBlank()) return sendPropfind(uri.resolve(loc).toASCIIString(), user, pass, depth, redirectsLeft - 1)
            }
            val bodyStart = sep + 4
            val bodyBytes = if (bodyStart < raw.size) raw.copyOfRange(bodyStart, raw.size) else ByteArray(0)
            val decoded = if (headers["transfer-encoding"]?.contains("chunked", true) == true) decodeChunked(bodyBytes) else bodyBytes
            return statusCode to String(decoded, Charsets.UTF_8)
        }
    }

    private fun findHeaderEnd(bytes: ByteArray): Int {
        for (i in 0 until bytes.size - 3) {
            if (bytes[i] == 13.toByte() && bytes[i + 1] == 10.toByte() && bytes[i + 2] == 13.toByte() && bytes[i + 3] == 10.toByte()) return i
        }
        return -1
    }

    private fun decodeChunked(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var pos = 0
        while (pos < input.size) {
            var lineEnd = pos
            while (lineEnd < input.size - 1 && !(input[lineEnd] == 13.toByte() && input[lineEnd + 1] == 10.toByte())) lineEnd++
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

    private fun parseDavXml(dirUrl: String, xml: String): List<RawFile> {
        val list = mutableListOf<RawFile>()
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
                list.add(RawFile(name, fullUri.toASCIIString(), isDir))
            }
        } catch (_: Exception) {
        }
        return list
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
        Regex("720p", RegexOption.IGNORE_CASE).containsMatchIn(name) -> "720P"
        else -> ""
    }
}

/**
 * Emby / Jellyfin 客户端（此前 core 只有 streamUrl 拼装、无登录与列表客户端）：
 * 账号登录换令牌、拉电影/剧集/单集、海报与直连播放地址，令牌只加密存本机。
 */
object MobileMediaServerClient {

    private fun base(mount: MediaServerMount): String {
        var addr = mount.serverUrl.trim().trimEnd('/')
        if (addr.isNotEmpty() && !addr.startsWith("http://", true) && !addr.startsWith("https://", true)) {
            addr = "http://$addr"
        }
        return addr
    }

    private fun authHeader(token: String = ""): Map<String, String> {
        val value = buildString {
            append("MediaBrowser Client=\"Bulusky\", Device=\"Android\", DeviceId=\"bulusky-mobile\", Version=\"1.0\"")
            if (token.isNotBlank()) append(", Token=\"$token\"")
        }
        return mapOf("Authorization" to value, "X-Emby-Authorization" to value)
    }

    private fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        jsonBody: JSONObject? = null
    ): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 15000
            requestMethod = method
            instanceFollowRedirects = true
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (jsonBody != null) {
                conn.outputStream.use { it.write(jsonBody.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return code to body
        } finally {
            conn.disconnect()
        }
    }

    /** 登录并返回更新后的挂载（含令牌与用户标识），失败返回中文原因。 */
    suspend fun login(mount: MediaServerMount): Pair<MediaServerMount?, String> = withContext(Dispatchers.IO) {
        val root = base(mount)
        if (root.isBlank()) return@withContext null to "请输入服务器地址"
        try {
            val (code, body) = request(
                "$root/Users/AuthenticateByName", "POST", authHeader(),
                JSONObject().put("Username", mount.username).put("Pw", mount.password)
            )
            when {
                code in 200..299 -> {
                    val obj = JSONObject(body)
                    val token = obj.optString("AccessToken")
                    val userId = obj.optJSONObject("User")?.optString("Id").orEmpty()
                    if (token.isBlank() || userId.isBlank()) null to "登录响应异常，请检查服务器"
                    else mount.copy(serverUrl = root, token = token, userId = userId) to "登录成功"
                }
                code == 401 || code == 403 -> null to "账号或密码不正确"
                else -> null to "服务器响应异常，请检查地址"
            }
        } catch (_: Exception) {
            null to "连接失败，请检查网络与地址"
        }
    }

    suspend fun fetchLibrary(mount: MediaServerMount): Pair<List<LibraryEntry>, String?> = withContext(Dispatchers.IO) {
        val root = base(mount)
        if (root.isBlank() || mount.token.isBlank() || mount.userId.isBlank()) {
            return@withContext emptyList<LibraryEntry>() to "尚未登录媒体服务器"
        }
        try {
            val headers = authHeader(mount.token)
            val query = "Recursive=true&IncludeItemTypes=Movie,Series" +
                "&Fields=Overview,ProductionYear,CommunityRating,Genres,ProductionLocations,ChildCount,PremiereDate&Limit=1000"
            val (code, body) = request("$root/Users/${mount.userId}/Items?$query", headers = headers)
            if (code !in 200..299) {
                return@withContext emptyList<LibraryEntry>() to
                    if (code == 401 || code == 403) "登录已失效，请重新登录" else "读取影视库失败，请稍后重试"
            }
            val items = JSONObject(body).optJSONArray("Items")
                ?: return@withContext emptyList<LibraryEntry>() to "影视库为空"
            val playHeaders = mapOf("Authorization" to "MediaBrowser Token=\"${mount.token}\"")
            val result = mutableListOf<LibraryEntry>()
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val id = item.optString("Id")
                val name = item.optString("Name", "未命名")
                val type = item.optString("Type")
                if (id.isBlank()) continue
                val poster = "$root/Items/$id/Images/Primary"
                val year = item.optInt("ProductionYear", 0).takeIf { it > 0 }?.toString().orEmpty()
                val rating = item.optDouble("CommunityRating", 0.0).takeIf { it > 0 }
                    ?.let { String.format("%.1f", it) }.orEmpty()
                val genres = item.optJSONArray("Genres")?.let { ga ->
                    (0 until ga.length()).mapNotNull { ga.optString(it).takeIf { g -> g.isNotBlank() } }
                } ?: emptyList()
                val region = item.optJSONArray("ProductionLocations")?.optString(0).orEmpty()
                val isSeries = type.equals("Series", true)
                val mediaType = when {
                    genres.any { it.contains("纪录") || it.equals("Documentary", true) } -> "纪录片"
                    genres.any { it.contains("演唱会") || it.equals("Concert", true) } -> "演唱会"
                    isSeries && genres.any { it.contains("动画") || it.equals("Animation", true) } -> "动漫"
                    isSeries -> "电视剧"
                    else -> "电影"
                }
                if (type.equals("Series", true)) {
                    val episodes = fetchEpisodes(root, mount, id, playHeaders)
                    result.add(
                        LibraryEntry(
                            id = "${mount.mountKey()}:mediaserver:$id", title = name,
                            playUrl = episodes.firstOrNull()?.url.orEmpty(),
                            posterUrl = poster, posterHeaders = playHeaders,
                            year = year, ratingText = rating,
                            overview = item.optString("Overview"),
                            subText = if (episodes.isNotEmpty()) "共 ${episodes.size} 集" else "剧集",
                            sourceLabel = mount.type, headers = playHeaders,
                            episodes = episodes, updatedAt = System.currentTimeMillis(),
                            mediaType = mediaType, genres = genres, region = region,
                            seasonCount = item.optInt("ChildCount", 0).takeIf { it > 0 } ?: 1
                        )
                    )
                } else {
                    result.add(
                        LibraryEntry(
                            id = "${mount.mountKey()}:mediaserver:$id", title = name,
                            playUrl = "$root/Videos/$id/stream?static=true",
                            posterUrl = poster, posterHeaders = playHeaders,
                            year = year, ratingText = rating,
                            overview = item.optString("Overview"),
                            subText = year, sourceLabel = mount.type,
                            headers = playHeaders, updatedAt = System.currentTimeMillis(),
                            mediaType = mediaType, genres = genres, region = region
                        )
                    )
                }
            }
            result to null
        } catch (_: Exception) {
            emptyList<LibraryEntry>() to "读取影视库失败，请检查网络后重试"
        }
    }

    private fun fetchEpisodes(
        root: String,
        mount: MediaServerMount,
        seriesId: String,
        playHeaders: Map<String, String>
    ): List<LibraryEpisode> {
        return runCatching {
            val user = URLEncoder.encode(mount.userId, "UTF-8")
            val (code, body) = request(
                "$root/Shows/$seriesId/Episodes?UserId=$user&Fields=Overview",
                headers = authHeader(mount.token)
            )
            if (code !in 200..299) return emptyList()
            val items = JSONObject(body).optJSONArray("Items") ?: return emptyList()
            (0 until items.length()).mapNotNull { i ->
                val ep = items.optJSONObject(i) ?: return@mapNotNull null
                val epId = ep.optString("Id")
                if (epId.isBlank()) null
                else LibraryEpisode(ep.optString("Name", "第 ${i + 1} 集"), "$root/Videos/$epId/stream?static=true", playHeaders)
            }
        }.getOrDefault(emptyList())
    }
}
