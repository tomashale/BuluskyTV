package com.bulusky.tv.mobile

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import com.bulusky.tv.core.LibraryNameRules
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
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 海报加载：内存 + 磁盘缓存，离线可看已缓存海报；只加载真实海报地址，不造假图。
 * v21 回源修复（379 部全占位排查）：verifyCert=false 挂载的自签 https
 * 此前海报请求不带该开关全被拒；Digest-only 服务器此前只有 Basic 头
 * 全 401，现 401 带 Digest 挑战时真应答；重定向此前丢 Authorization，
 * 现手动逐跳、同 origin 才带鉴权头；Emby/Jellyfin 补 X-Emby-Token。
 * 失败只记分类日志（不含地址/凭据），供真机定位是哪一类。
 */
object MobilePosterLoader {
    private val memoryCache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    // verifyCert=false 时的 trust-all（只对该海报连接，不改全局默认）。
    private val trustAllSocketFactory: SSLSocketFactory by lazy {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(
                chain: Array<java.security.cert.X509Certificate>?, authType: String?
            ) = Unit
            override fun checkServerTrusted(
                chain: Array<java.security.cert.X509Certificate>?, authType: String?
            ) = Unit
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> =
                emptyArray()
        }
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustAll), java.security.SecureRandom())
        }.socketFactory
    }

    suspend fun load(
        context: Context, url: String,
        headers: Map<String, String> = emptyMap(),
        verifyCert: Boolean = true
    ): Bitmap? =
        withContext(Dispatchers.IO) {
            if (url.isBlank()) return@withContext null
            // 缓存键含鉴权头哈希：换账号/换挂载不串旧图，键不含明文凭据（v16 B2）。
            val authKey = headers.entries.sortedBy { it.key.lowercase() }
                .joinToString("|") { "${it.key.lowercase()}=${it.value}" }
            val cacheKey = url + "|" + sha256Short(authKey) +
                if (verifyCert) "" else "|nocert"
            memoryCache.get(cacheKey)?.let { return@withContext it }
            val cacheDir = File(context.cacheDir, "bulusky_posters").apply { mkdirs() }
            val file = File(cacheDir, sha256Short(cacheKey) + ".img")

            fun decode(bytes: ByteArray): Bitmap? {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                var sample = 1
                while (bounds.outWidth / sample > 420 || bounds.outHeight / sample > 630) sample *= 2
                return BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            }

            // 磁盘缓存先验图：坏图（HTML 错误页等）删除并回源重试一次，不永久缓存坏图。
            var bmp: Bitmap? = null
            if (file.exists() && file.length() > 0) {
                val cached = runCatching { file.readBytes() }.getOrNull()
                bmp = cached?.takeIf { it.isNotEmpty() }?.let { decode(it) }
                if (bmp == null) runCatching { file.delete() }
            }
            if (bmp == null) {
                val fresh = fetchNetwork(context, url, headers, verifyCert)
                if (fresh != null && fresh.isNotEmpty()) {
                    bmp = decode(fresh)
                    if (bmp == null) {
                        Log.w("BuluskyPoster", "poster decode failed bytes=${fresh.size}")
                    } else {
                        runCatching { file.writeBytes(fresh) }
                    }
                }
            }
            if (bmp != null) memoryCache.put(cacheKey, bmp)
            bmp
        }

    /** 有效请求头：原样 + Emby/Jellyfin 令牌头补齐（图片端点认 X-Emby-Token）。 */
    private fun effectiveHeaders(headers: Map<String, String>): Map<String, String> {
        val auth = headers.entries.firstOrNull {
            it.key.equals("Authorization", true)
        }?.value.orEmpty()
        val token = Regex("Token=\"([^\"]+)\"").find(auth)
            ?.groupValues?.getOrNull(1)
        if (token.isNullOrBlank()) return headers
        return headers + mapOf(
            "X-Emby-Token" to token,
            "X-MediaBrowser-Token" to token
        )
    }

    private fun fetchNetwork(
        context: Context, url: String,
        headers: Map<String, String>, verifyCert: Boolean
    ): ByteArray? {
        if (url.startsWith("content://") || url.startsWith("file://")) {
            return runCatching {
                context.contentResolver.openInputStream(Uri.parse(url))
                    ?.use { it.readBytes() }
            }.getOrNull()
        }
        val origin = runCatching { URI(url) }.getOrNull() ?: return null
        var current = url
        var digestHeader: String? = null
        // 手动重定向（最多 3 跳）：鉴权头只发同 origin，跨 origin 剥离。
        for (hop in 0..3) {
            val result = runCatching {
                val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    if (!verifyCert && this is HttpsURLConnection) {
                        sslSocketFactory = trustAllSocketFactory
                        hostnameVerifier =
                            javax.net.ssl.HostnameVerifier { _, _ -> true }
                    }
                    connectTimeout = 6000
                    readTimeout = 8000
                    instanceFollowRedirects = false
                    val sameOrigin = runCatching {
                        val u = URI(current)
                        u.scheme.equals(origin.scheme, true) &&
                            u.host.equals(origin.host, true) &&
                            effectivePort(u) == effectivePort(origin)
                    }.getOrDefault(false)
                    if (sameOrigin) {
                        effectiveHeaders(headers).forEach { (k, v) ->
                            setRequestProperty(k, v)
                        }
                        if (digestHeader != null) {
                            setRequestProperty("Authorization", digestHeader)
                        }
                    }
                }
                try {
                    val code = conn.responseCode
                    when {
                        code in 200..299 -> FetchResult.Bytes(
                            conn.inputStream.readBytes()
                        )
                        code in listOf(301, 302, 307, 308) -> {
                            val loc = conn.getHeaderField("Location")
                            if (loc.isNullOrBlank()) FetchResult.Failed(code)
                            else FetchResult.Redirect(
                                URI(current).resolve(loc).toASCIIString()
                            )
                        }
                        code == 401 && digestHeader == null -> {
                            // Digest-only 服务器：用 Basic 头里的凭据应答挑战。
                            val challenge =
                                conn.getHeaderField("WWW-Authenticate").orEmpty()
                            val digest = buildDigestFromBasic(
                                headers, challenge,
                                runCatching { URI(current).rawPath }
                                    .getOrDefault("/")
                            )
                            if (digest != null) {
                                digestHeader = digest
                                FetchResult.Redirect(current)
                            } else {
                                FetchResult.Failed(code)
                            }
                        }
                        else -> FetchResult.Failed(code)
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrElse { e ->
                Log.w(
                    "BuluskyPoster",
                    "poster fetch failed kind=${e.javaClass.simpleName}"
                )
                return null
            }
            when (result) {
                is FetchResult.Bytes -> return result.bytes
                is FetchResult.Redirect -> current = result.url
                is FetchResult.Failed -> {
                    Log.w("BuluskyPoster", "poster http ${result.code}")
                    return null
                }
            }
        }
        Log.w("BuluskyPoster", "poster too many redirects")
        return null
    }

    private sealed class FetchResult {
        class Bytes(val bytes: ByteArray) : FetchResult()
        class Redirect(val url: String) : FetchResult()
        class Failed(val code: Int) : FetchResult()
    }

    private fun effectivePort(uri: URI): Int =
        if (uri.port > 0) uri.port
        else if (uri.scheme.equals("https", true)) 443 else 80

    /** 从已有 Basic 头还原凭据应答 Digest 挑战（凭据不出本机、不落日志）。 */
    private fun buildDigestFromBasic(
        headers: Map<String, String>, challenge: String, uriPath: String
    ): String? {
        if (!challenge.contains("Digest", true)) return null
        val basic = headers.entries.firstOrNull {
            it.key.equals("Authorization", true) &&
                it.value.startsWith("Basic ", true)
        }?.value?.substringAfter(' ')?.trim() ?: return null
        val decoded = runCatching {
            String(Base64.decode(basic, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull() ?: return null
        val user = decoded.substringBefore(':')
        val pass = decoded.substringAfter(':', "")
        if (user.isBlank()) return null
        fun field(name: String): String =
            Regex(name + "\\s*=\\s*(?:\"([^\"]*)\"|([^,\\s]+))", RegexOption.IGNORE_CASE)
                .find(challenge)?.let {
                    it.groupValues[1].ifBlank { it.groupValues[2] }
                }.orEmpty()
        val realm = field("realm")
        val nonce = field("nonce")
        if (nonce.isBlank()) return null
        val qop = field("qop").split(",").map { it.trim() }
            .firstOrNull { it == "auth" }.orEmpty()
        val opaque = field("opaque")
        fun md5(text: String): String = MessageDigest.getInstance("MD5")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val ha1 = md5("$user:$realm:$pass")
        val ha2 = md5("GET:$uriPath")
        val cnonce = md5(System.nanoTime().toString() + user).take(16)
        val response = if (qop.isNotBlank()) {
            md5("$ha1:$nonce:00000001:$cnonce:$qop:$ha2")
        } else {
            md5("$ha1:$nonce:$ha2")
        }
        return buildString {
            append("Digest username=\"").append(user)
            append("\", realm=\"").append(realm)
            append("\", nonce=\"").append(nonce)
            append("\", uri=\"").append(uriPath)
            append("\", response=\"").append(response).append("\"")
            if (qop.isNotBlank()) {
                append(", qop=").append(qop)
                append(", nc=00000001, cnonce=\"").append(cnonce).append("\"")
            }
            if (opaque.isNotBlank()) {
                append(", opaque=\"").append(opaque).append("\"")
            }
        }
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
 * PROPFIND 递归、安全上限 100000 部 / 深度 10（触顶诚实回报）、同名图与文件夹海报、
 * NFO 优先刮削（标题/年份/评分/简介/海报地址取 NFO，缺失才用文件名推断，不造假评分）。
 */
object MobileWebDavScanner {
    internal val videoExtRegex = Regex("\\.(mp4|mkv|avi|mov|ts|m2ts|flv|wmv|webm|rmvb|rm|iso|mpg|mpeg|m4v|3gp|f4v|vob)$", RegexOption.IGNORE_CASE)
    internal val imageExtRegex = Regex("\\.(jpg|jpeg|png|webp|bmp|gif)$", RegexOption.IGNORE_CASE)
    internal val subtitleExtRegex = Regex("\\.(srt|ass|ssa|vtt)$", RegexOption.IGNORE_CASE)
    private val yearRegex = Regex("\\b(19\\d{2}|20[0-2]\\d)\\b")
    internal val seasonEpRegex = Regex("(?:S(\\d{1,2})E(\\d{1,3})|第(\\d{1,3})[集话期]|EP?(\\d{1,3})\\b)", RegexOption.IGNORE_CASE)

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
                else -> {
                    // 路径自动识别：配置路径不通时探测常见 WebDAV 根，通了明示实际路径
                    val probed = probeRoot(mount)
                    if (probed != null) true to "连接成功（已自动识别路径 " +
                        runCatching { URI(probed).path }.getOrDefault("") + "）"
                    else false to "服务器响应异常，请检查地址与路径"
                }
            }
        } catch (_: Exception) {
            false to "连接失败，请检查网络与地址"
        }
    }

    /** 配置路径失败时探测常见 WebDAV 根（/、/dav/、/webdav/），返回可通根 URL。 */
    private fun probeRoot(mount: WebDavMount): String? {
        val root = rootUrl(mount)
        val uri = runCatching { URI(root) }.getOrNull() ?: return null
        val origin = uri.scheme + "://" + uri.authority
        for (candidate in listOf("$origin/", "$origin/dav/", "$origin/webdav/")) {
            if (candidate.equals(root, true)) continue
            val code = runCatching {
                sendPropfind(candidate, mount.username, mount.password, "0").first
            }.getOrDefault(0)
            if (code in 200..299) return candidate
        }
        return null
    }

    private data class RawFile(val name: String, val fullUrl: String, val isDir: Boolean, val modifiedMs: Long = 0L)
    internal data class NfoInfo(
        val title: String = "", val year: String = "", val rating: String = "",
        val plot: String = "", val thumb: String = "",
        val genres: List<String> = emptyList(), val region: String = "",
        val mediaType: String = ""
    )

    /** 从路径分段真实派生媒体类型（动漫/综艺/演唱会/纪录片等目录名），派生不出返回空。 */
    internal fun mediaTypeFromPath(segments: List<String>, fallback: String): String {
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

    internal fun regionFromPath(segments: List<String>): String {
        val keywords = listOf("国产", "内地", "港台", "香港", "台湾", "欧美", "美国", "英国", "日韩", "日本", "韩国", "泰国", "印度")
        return segments.firstNotNullOfOrNull { seg -> keywords.firstOrNull { seg.contains(it) } }.orEmpty()
    }

    /** 季数：选集名 Sxx 的最大季号；剧集无季号标记时为 1 季（真实集数另在 subText）。 */
    internal fun seasonCountOf(names: List<String>): Int {
        val seasons = names.mapNotNull {
            Regex("S(\\d{1,2})E\\d{1,3}", RegexOption.IGNORE_CASE).find(it)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()
        }
        return seasons.maxOrNull() ?: 1
    }

    /**
     * WebDAV 扫描。v21：推广垃圾过滤、同名外挂字幕收集、父目录
     * 海报/NFO 回退（剧名/poster.jpg + Season 1/01.mkv 结构此前
     * 海报全空、标题全是季目录名）、季目录补真实剧名、集数自然
     * 排序；[onPartial] 节流回调已扫部分条目供增量上墙+落盘。
     */
    suspend fun scan(
        mount: WebDavMount,
        maxDepth: Int = 10,
        maxVideos: Int = 100_000,
        onProgress: (foundVideos: Int) -> Unit = {},
        isCancelled: () -> Boolean = { false },
        onPartial: ((List<LibraryEntry>) -> Unit)? = null
    ): Pair<List<LibraryEntry>, String?> =
        withContext(Dispatchers.IO) {
            var root = rootUrl(mount)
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
            val folderSubtitles = HashMap<String, MutableList<Pair<String, String>>>()
            var total = 0
            var firstError: String? = null
            var cancelled = false

            val auth = basicAuthHeader(mount.username, mount.password)
            val nfoCache = HashMap<String, NfoInfo>()
            fun nfoFor(url: String?): NfoInfo {
                if (url.isNullOrBlank()) return NfoInfo()
                return nfoCache.getOrPut(url) { fetchNfo(url, mount) }
            }

            // 父目录回退：本目录无海报/NFO 时逐级向上找（季目录场景）。
            fun ancestorLookup(
                map: Map<String, String>, dirUrl: String
            ): String? {
                var cur = dirUrl.trimEnd('/')
                while (true) {
                    map["$cur/"]?.let { return it }
                    map[cur]?.let { return it }
                    val idx = cur.lastIndexOf('/')
                    if (idx <= "https://".length) return null
                    cur = cur.substring(0, idx)
                }
            }

            fun subtitleFor(dirUrl: String, baseName: String): String {
                val list = folderSubtitles[dirUrl].orEmpty()
                if (list.isEmpty()) return ""
                val base = baseName.lowercase()
                val exact = list.firstOrNull { it.first == base }
                if (exact != null) return exact.second
                // 变体：片名.chs.srt / 片名.zh.srt / 片名_简体.ass，简中优先。
                val variants = list.filter { (name, _) ->
                    name.startsWith(base) &&
                        name.getOrNull(base.length) in listOf('.', '_', '-', ' ')
                }
                return variants.firstOrNull { (name, _) ->
                    listOf("chs", "zh", "简", "sc").any { name.contains(it) }
                }?.second ?: variants.firstOrNull()?.second.orEmpty()
            }

            fun buildEntries(): List<LibraryEntry> {
                val result = mutableListOf<LibraryEntry>()
                for ((dirUrl, rawList) in folderVideos) {
                    val videos = rawList.sortedWith(
                        compareBy(LibraryNameRules.naturalComparator) { it.name }
                    )
                    val segs = runCatching { URI(dirUrl).rawPath }
                        .getOrDefault("")
                        .trim('/').split('/').filter { it.isNotBlank() }
                        .map {
                            runCatching { URLDecoder.decode(it, "UTF-8") }
                                .getOrDefault(it)
                        }
                    val folderTitle = segs.lastOrNull() ?: "影视资源"
                    // 真实剧名：跳季目录/通用目录（Season 1 不是片名）。
                    val seriesTitle =
                        LibraryNameRules.seriesTitleFromSegments(segs)
                            .ifBlank { folderTitle }
                    val episodeLike = videos.count {
                        isEpisodeLikeName(it.name.substringBeforeLast('.'))
                    }
                    val looksLikeSeries = videos.size >= 2 &&
                        (videos.any { seasonEpRegex.containsMatchIn(it.name) } ||
                            episodeLike * 2 >= videos.size)
                    if (looksLikeSeries) {
                        val nfo = nfoFor(
                            folderNfos[dirUrl]
                                ?: ancestorLookup(folderNfos, dirUrl)
                        )
                        val poster = ancestorLookup(folderPosters, dirUrl)
                            ?: resolveThumb(nfo.thumb, dirUrl)
                        result.add(
                            LibraryEntry(
                                id = "${mount.mountKey()}:webdav:$dirUrl",
                                title = nfo.title.ifBlank {
                                    cleanTitle(seriesTitle)
                                },
                                playUrl = videos.first().fullUrl,
                                posterUrl = poster,
                                posterHeaders = auth,
                                year = nfo.year.ifBlank {
                                    extractYear(seriesTitle) ?: ""
                                },
                                ratingText = nfo.rating,
                                overview = nfo.plot,
                                subText = "共 ${videos.size} 集",
                                sourceLabel = "WebDAV",
                                headers = auth,
                                episodes = videos.map {
                                    LibraryEpisode(
                                        episodeLabel(
                                            it.name.substringBeforeLast('.')
                                        ),
                                        it.fullUrl, auth,
                                        subtitleFor(
                                            dirUrl,
                                            it.name.substringBeforeLast('.')
                                        )
                                    )
                                },
                                updatedAt = videos.maxOfOrNull { it.modifiedMs }
                                    ?.takeIf { it > 0L }
                                    ?: System.currentTimeMillis(),
                                mediaType = nfo.mediaType.ifBlank {
                                    mediaTypeFromPath(segs, "电视剧")
                                },
                                genres = nfo.genres,
                                region = nfo.region.ifBlank {
                                    regionFromPath(segs)
                                },
                                seasonCount = seasonCountOf(
                                    videos.map { it.name }
                                )
                            )
                        )
                    } else {
                        for (v in videos) {
                            val baseName = v.name.substringBeforeLast('.')
                            val nfo = nfoFor(
                                sameNameNfos[dirUrl + "|" + baseName.lowercase()]
                                    ?: folderNfos[dirUrl]
                            )
                            val poster = sameNamePosters[
                                dirUrl + "|" + baseName.lowercase()
                            ] ?: folderPosters[dirUrl]
                                ?: resolveThumb(nfo.thumb, dirUrl)
                            result.add(
                                LibraryEntry(
                                    id = "${mount.mountKey()}:webdav:${v.fullUrl}",
                                    title = nfo.title.ifBlank {
                                        titleOrFolder(
                                            baseName, seriesTitle, segs
                                        )
                                    },
                                    playUrl = v.fullUrl,
                                    posterUrl = poster,
                                    posterHeaders = auth,
                                    subtitleUrl = subtitleFor(dirUrl, baseName),
                                    year = nfo.year.ifBlank {
                                        extractYear(baseName)
                                            ?: extractYear(seriesTitle) ?: ""
                                    },
                                    ratingText = nfo.rating,
                                    overview = nfo.plot,
                                    subText = listOf(
                                        nfo.year.ifBlank {
                                            extractYear(baseName) ?: ""
                                        },
                                        inferQuality(baseName)
                                    ).filter { it.isNotBlank() }
                                        .joinToString(" · "),
                                    sourceLabel = "WebDAV",
                                    headers = auth,
                                    updatedAt = v.modifiedMs
                                        .takeIf { it > 0L }
                                        ?: System.currentTimeMillis(),
                                    mediaType = nfo.mediaType.ifBlank {
                                        mediaTypeFromPath(segs + baseName, "电影")
                                    },
                                    genres = nfo.genres,
                                    region = nfo.region.ifBlank {
                                        regionFromPath(segs)
                                    }
                                )
                            )
                        }
                    }
                }
                return result
            }

            var lastPartialMs = 0L
            while (queue.isNotEmpty() && total < maxVideos) {
                if (isCancelled()) { cancelled = true; break }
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
                    if (depth == 0) {
                        // 配置路径不通：自动探测常见根，通了换根重扫（路径自动识别）
                        val probed = probeRoot(mount)
                        if (probed != null && !probed.equals(root, true)) {
                            root = probed
                            visited.clear(); visited.add(root.lowercase())
                            queue.clear(); queue.add(root to 0)
                            continue
                        }
                        firstError = "读取目录失败，请检查地址与路径"
                    }
                    continue
                }
                onProgress(total)
                for (entry in parseDavXml(currentUrl, body)) {
                    when {
                        entry.isDir -> if (depth < maxDepth) {
                            val next = if (entry.fullUrl.endsWith("/")) entry.fullUrl else "${entry.fullUrl}/"
                            if (visited.add(next.lowercase())) queue.add(next to depth + 1)
                        }
                        imageExtRegex.containsMatchIn(entry.name) -> {
                            val lower = entry.name.lowercase()
                            sameNamePosters[currentUrl + "|" + entry.name.substringBeforeLast('.').lowercase()] = entry.fullUrl
                            if (!folderPosters.containsKey(currentUrl) ||
                                lower.contains("poster") || lower.contains("cover") || lower.contains("folder")
                            ) folderPosters[currentUrl] = entry.fullUrl
                        }
                        entry.name.endsWith(".nfo", true) -> {
                            val base = entry.name.substringBeforeLast('.').lowercase()
                            sameNameNfos[currentUrl + "|" + base] = entry.fullUrl
                            if (base in listOf("movie", "tvshow", "folder", "index") || !folderNfos.containsKey(currentUrl)) {
                                folderNfos[currentUrl] = entry.fullUrl
                            }
                        }
                        subtitleExtRegex.containsMatchIn(entry.name) -> {
                            folderSubtitles.getOrPut(currentUrl) { mutableListOf() }
                                .add(
                                    entry.name.substringBeforeLast('.')
                                        .lowercase() to entry.fullUrl
                                )
                        }
                        videoExtRegex.containsMatchIn(entry.name) -> {
                            // 推广垃圾过滤（保守规则见 LibraryNameRules）。
                            if (LibraryNameRules.isPromoJunkName(
                                    entry.name.substringBeforeLast('.')
                                )
                            ) {
                                continue
                            }
                            folderVideos.getOrPut(currentUrl) { mutableListOf() }.add(entry)
                            total++
                            if (total >= maxVideos) break
                        }
                    }
                }
                // partial 节流回调（8 秒）：已扫部分增量上墙+落盘，
                // 崩溃/退出后下次显示已扫部分，不从零开始。
                if (onPartial != null && folderVideos.isNotEmpty()) {
                    val now = System.currentTimeMillis()
                    if (now - lastPartialMs >= 8_000L) {
                        lastPartialMs = now
                        runCatching { onPartial(buildEntries()) }
                    }
                }
            }

            val result = buildEntries()
            val note = when {
                cancelled -> "扫描已取消，已显示已发现的 ${result.size} 部"
                total >= maxVideos -> "影片数量超过安全上限 $maxVideos 部，已显示前 ${result.size} 部"
                else -> firstError
            }
            result.sortedBy { it.title.lowercase() } to note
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
        return parseNfoText(text)
    }

    /** NFO 文本解析（WebDAV 拉取与本地 SAF 共用，真实元数据优先）。 */
    internal fun parseNfoText(text: String): NfoInfo {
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
        val thumb = tag("thumb")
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

    private fun sendPropfind(
        targetUrl: String, user: String, pass: String, depth: String,
        redirectsLeft: Int = 3, digestAuthHeader: String? = null
    ): Pair<Int, String> {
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
            if (digestAuthHeader != null) {
                req.append("Authorization: ").append(digestAuthHeader).append("\r\n")
            } else if (user.isNotBlank()) {
                val token = Base64.encodeToString("$user:$pass".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                req.append("Authorization: Basic ").append(token).append("\r\n")
            }
            // 显式请求 getlastmodified：updatedAt 用文件真实修改时间，不再全写扫描时刻（v16 B5）
            val propBody = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<propfind xmlns=\"DAV:\"><prop><displayname/><resourcetype/>" +
                "<getlastmodified/><getcontentlength/></prop></propfind>"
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
                if (idx > 0) headers[lines[i].substring(0, idx).trim().lowercase()] = lines[i].substring(idx + 1).trim()
            }
            // Digest 鉴权：401 带挑战时按 RFC 7616 应答一次（部分 NAS 只支持 Digest）
            if (statusCode == 401 && digestAuthHeader == null && user.isNotBlank()) {
                val challenge = headers["www-authenticate"].orEmpty()
                if (challenge.contains("Digest", true)) {
                    val digest = buildDigestHeader(challenge, user, pass, "PROPFIND", rawPath)
                    if (digest != null) {
                        return sendPropfind(targetUrl, user, pass, depth, redirectsLeft, digest)
                    }
                }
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

    private fun buildDigestHeader(
        challenge: String, user: String, pass: String, method: String, uriPath: String
    ): String? {
        fun field(name: String): String =
            Regex(name + "\\s*=\\s*(?:\"([^\"]*)\"|([^,\\s]+))", RegexOption.IGNORE_CASE)
                .find(challenge)?.let { it.groupValues[1].ifBlank { it.groupValues[2] } }.orEmpty()
        val realm = field("realm")
        val nonce = field("nonce")
        if (nonce.isBlank()) return null
        val qop = field("qop").split(",").map { it.trim() }.firstOrNull { it == "auth" }.orEmpty()
        val opaque = field("opaque")
        fun md5(text: String): String = MessageDigest.getInstance("MD5")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val ha1 = md5("$user:$realm:$pass")
        val ha2 = md5("$method:$uriPath")
        val cnonce = md5(System.nanoTime().toString() + user).take(16)
        val response = if (qop.isNotBlank()) {
            md5("$ha1:$nonce:00000001:$cnonce:$qop:$ha2")
        } else {
            md5("$ha1:$nonce:$ha2")
        }
        return buildString {
            append("Digest username=\"").append(user).append("\", realm=\"").append(realm)
            append("\", nonce=\"").append(nonce).append("\", uri=\"").append(uriPath)
            append("\", response=\"").append(response).append("\"")
            if (qop.isNotBlank()) {
                append(", qop=").append(qop).append(", nc=00000001, cnonce=\"")
                    .append(cnonce).append("\"")
            }
            if (opaque.isNotBlank()) append(", opaque=\"").append(opaque).append("\"")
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
                val modifiedText = el.getElementsByTagNameNS("*", "getlastmodified")
                    .item(0)?.textContent?.trim().orEmpty()
                list.add(RawFile(name, fullUri.toASCIIString(), isDir, parseDavDate(modifiedText)))
            }
        } catch (_: Exception) {
        }
        return list
    }

    /** getlastmodified 解析：RFC 1123（HTTP 日期）为主，兼容 ISO 8601；解析不出返回 0。 */
    internal fun parseDavDate(text: String): Long {
        val t = text.trim()
        if (t.isBlank()) return 0L
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, dd MMM yyyy HH:mm:ss 'GMT'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss"
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                    isLenient = false
                }.parse(t)?.time ?: 0L
            }.getOrDefault(0L)
            if (parsed > 0L) return parsed
        }
        return 0L
    }

    /** 集名形态：SxxExx/第X集/EPx/纯数字/分隔符+数字结尾（如 Show-01、Show 02）。 */
    internal fun isEpisodeLikeName(base: String): Boolean {
        val b = base.trim()
        return seasonEpRegex.containsMatchIn(b) ||
            b.matches(Regex("^\\d{1,3}$")) ||
            b.matches(Regex("^.+[\\s._\\-\\[\\(]\\d{1,3}$"))
    }

    /** 集标题：数字集名显示「第 N 集」，其余清洗文件名。 */
    internal fun episodeLabel(base: String): String {
        val b = base.trim()
        val m = seasonEpRegex.find(b)
        if (m != null) {
            val season = m.groupValues.getOrNull(1)?.toIntOrNull()
            val ep = m.groupValues.getOrNull(2)?.toIntOrNull()
                ?: m.groupValues.getOrNull(3)?.toIntOrNull()
                ?: m.groupValues.getOrNull(4)?.toIntOrNull()
            if (ep != null) return if (season != null) "第${season}季 第${ep}集" else "第${ep}集"
        }
        if (b.matches(Regex("^\\d{1,3}$"))) return "第${b.toInt()}集"
        val tail = Regex("[\\s._\\-](\\d{1,3})$").find(b)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (tail != null && cleanTitle(b).let { it.isBlank() || it.all { c -> c.isDigit() } }) {
            return "第${tail}集"
        }
        return cleanTitle(b).ifBlank { b }
    }

    /** 标题回退：文件名是纯数字/集号时用文件夹名（再不行用上级目录），绝不拿 "01" 当片名。 */
    internal fun titleOrFolder(baseName: String, folderTitle: String, segs: List<String>): String {
        val cleaned = cleanTitle(baseName)
        val numericOnly = cleaned.isBlank() || cleaned.all { it.isDigit() } ||
            cleaned.matches(Regex("^(EP?|第)?\\s*\\d{1,3}[集话期]?$", RegexOption.IGNORE_CASE))
        if (!numericOnly) return cleaned
        val folderClean = cleanTitle(folderTitle)
        if (folderClean.isNotBlank() &&
            !LibraryNameRules.isNumericEpisodeTitle(folderClean) &&
            !LibraryNameRules.isGenericDirName(folderClean)
        ) return folderClean
        // 季目录/通用目录不是片名：逐级向上取真实剧名。
        val derived = LibraryNameRules.seriesTitleFromSegments(segs)
        return derived.ifBlank { cleaned.ifBlank { baseName } }
    }

    /** NFO thumb 相对路径按挂载目录解析（带同一组鉴权头加载），绝对地址原样。 */
    private fun resolveThumb(thumb: String, dirUrl: String): String {
        val t = thumb.trim()
        if (t.isBlank()) return ""
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) return t
        return runCatching {
            URI(if (dirUrl.endsWith("/")) dirUrl else "$dirUrl/").resolve(t).toASCIIString()
        }.getOrDefault("")
    }

    internal fun cleanTitle(raw: String): String {
        var s = raw.replace(Regex("\\.(mp4|mkv|avi|mov|ts|m2ts|flv|wmv)$", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("(2160p|1080p|720p|4K|HDR|HEVC|x265|x264|REMUX|WEB-DL|BluRay|国语|中字|双语).*$", RegexOption.IGNORE_CASE), "")
        s = s.replace('.', ' ').replace('_', ' ').trim(' ', '-', '[', ']')
        return s.ifBlank { raw }
    }

    internal fun extractYear(t: String): String? = yearRegex.find(t)?.groupValues?.getOrNull(1)

    internal fun inferQuality(name: String): String = when {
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

    // 绿联云等自签证书：verifyCert=false 时只对这一连接放宽校验，不改全局默认。
    private val trustAllSocketFactory: SSLSocketFactory by lazy {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(
                chain: Array<java.security.cert.X509Certificate>?, authType: String?
            ) = Unit
            override fun checkServerTrusted(
                chain: Array<java.security.cert.X509Certificate>?, authType: String?
            ) = Unit
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> =
                emptyArray()
        }
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustAll), java.security.SecureRandom())
        }.socketFactory
    }

    private fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        jsonBody: JSONObject? = null,
        verifyCert: Boolean = true
    ): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            if (!verifyCert && this is HttpsURLConnection) {
                sslSocketFactory = trustAllSocketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            }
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
                JSONObject().put("Username", mount.username).put("Pw", mount.password),
                verifyCert = mount.verifyCert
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
            // 分页拉取（v16 E5）：StartIndex/Limit 循环到 TotalRecordCount 或短页，
            // 不再 Limit=1000 静默截断；安全上限 500000 部，触顶如实回报不假装全量。
            val pageSize = 500
            val maxItems = 500_000
            val rawItems = mutableListOf<JSONObject>()
            var fetched = 0
            var totalCount = -1
            var truncated = false
            while (true) {
                val query = "Recursive=true&IncludeItemTypes=Movie,Series" +
                    "&Fields=Overview,ProductionYear,CommunityRating,Genres,ProductionLocations,ChildCount,PremiereDate,DateCreated" +
                    "&StartIndex=$fetched&Limit=$pageSize"
                val (code, body) = request("$root/Users/${mount.userId}/Items?$query", headers = headers, verifyCert = mount.verifyCert)
                if (code !in 200..299) {
                    if (rawItems.isEmpty()) {
                        return@withContext emptyList<LibraryEntry>() to
                            if (code == 401 || code == 403) "登录已失效，请重新登录" else "读取影视库失败，请稍后重试"
                    }
                    Log.w("BuluskyLibrary", "media server paging stopped at ${rawItems.size}, code=$code")
                    truncated = true
                    break
                }
                val pageObj = JSONObject(body)
                if (totalCount < 0) totalCount = pageObj.optInt("TotalRecordCount", -1)
                val page = pageObj.optJSONArray("Items")
                val pageCount = page?.length() ?: 0
                fetched += pageCount
                if (page != null) {
                    for (i in 0 until page.length()) page.optJSONObject(i)?.let { rawItems.add(it) }
                }
                if (pageCount < pageSize) break
                if (totalCount >= 0 && fetched >= totalCount) break
                if (rawItems.size >= maxItems) {
                    truncated = totalCount < 0 || totalCount > rawItems.size
                    Log.w("BuluskyLibrary", "media server library capped at $maxItems of $totalCount")
                    break
                }
            }
            if (rawItems.isEmpty()) {
                return@withContext emptyList<LibraryEntry>() to "影视库为空"
            }
            val playHeaders = mapOf("Authorization" to "MediaBrowser Token=\"${mount.token}\"")
            val result = mutableListOf<LibraryEntry>()
            for (item in rawItems) {
                val id = item.optString("Id")
                val name = item.optString("Name", "未命名")
                // 推广垃圾过滤与 WebDAV 同口径（保守强规则）。
                if (LibraryNameRules.isPromoJunkName(name)) continue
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
                // 真实更新时间：DateCreated（入库时间）优先，PremiereDate 次之，都没有才扫描时刻
                val updatedAt = parseServerDate(item.optString("DateCreated"))
                    .takeIf { it > 0L }
                    ?: parseServerDate(item.optString("PremiereDate")).takeIf { it > 0L }
                    ?: System.currentTimeMillis()
                if (type.equals("Series", true)) {
                    val episodes = fetchEpisodes(root, mount, id, playHeaders)
                    result.add(
                        LibraryEntry(
                            id = "${mount.mountKey()}:mediaserver:$id", title = name,
                            playUrl = episodes.firstOrNull()?.url.orEmpty(),
                            posterUrl = poster, posterHeaders = playHeaders,
                            posterVerifyCert = mount.verifyCert,
                            year = year, ratingText = rating,
                            overview = item.optString("Overview"),
                            subText = if (episodes.isNotEmpty()) "共 ${episodes.size} 集" else "剧集",
                            sourceLabel = mount.type, headers = playHeaders,
                            episodes = episodes, updatedAt = updatedAt,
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
                            posterVerifyCert = mount.verifyCert,
                            year = year, ratingText = rating,
                            overview = item.optString("Overview"),
                            subText = year, sourceLabel = mount.type,
                            headers = playHeaders, updatedAt = updatedAt,
                            mediaType = mediaType, genres = genres, region = region
                        )
                    )
                }
            }
            result to if (truncated) {
                if (totalCount > result.size) "影视库共 $totalCount 部，仅显示前 ${result.size} 部"
                else "影视库未全部读取，仅显示已读取的 ${result.size} 部"
            } else null
        } catch (_: Exception) {
            emptyList<LibraryEntry>() to "读取影视库失败，请检查网络后重试"
        }
    }

    /** Emby/Jellyfin ISO 8601 时间（带毫秒/时区）解析为 epoch 毫秒；解析不出返回 0。 */
    private fun parseServerDate(text: String): Long {
        val t = text.trim()
        if (t.isBlank()) return 0L
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSSSSSXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss"
        )
        // SimpleDateFormat 最多认 3 位小数：先把 4-7 位小数截到毫秒
        val normalized = Regex("(\\.\\d{3})\\d+").replace(t) { it.groupValues[1] }
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                    isLenient = false
                }.parse(normalized)?.time ?: 0L
            }.getOrDefault(0L)
            if (parsed > 0L) return parsed
        }
        return 0L
    }

    private fun fetchEpisodes(
        root: String,
        mount: MediaServerMount,
        seriesId: String,
        playHeaders: Map<String, String>
    ): List<LibraryEpisode> {
        return runCatching {
            val user = URLEncoder.encode(mount.userId, "UTF-8")
            // 选集同样分页（长剧集不被服务器默认页大小截断），上限 2000 集触顶记日志
            val pageSize = 500
            val episodes = mutableListOf<LibraryEpisode>()
            var fetched = 0
            var totalCount = -1
            while (true) {
                val (code, body) = request(
                    "$root/Shows/$seriesId/Episodes?UserId=$user&Fields=Overview" +
                        "&StartIndex=$fetched&Limit=$pageSize",
                    headers = authHeader(mount.token), verifyCert = mount.verifyCert
                )
                if (code !in 200..299) break
                val pageObj = JSONObject(body)
                if (totalCount < 0) totalCount = pageObj.optInt("TotalRecordCount", -1)
                val items = pageObj.optJSONArray("Items") ?: break
                fetched += items.length()
                for (i in 0 until items.length()) {
                    val ep = items.optJSONObject(i) ?: continue
                    val epId = ep.optString("Id")
                    if (epId.isNotBlank()) {
                        episodes.add(
                            LibraryEpisode(
                                ep.optString("Name", "第 ${episodes.size + 1} 集"),
                                "$root/Videos/$epId/stream?static=true", playHeaders
                            )
                        )
                    }
                }
                if (items.length() < pageSize) break
                if (totalCount >= 0 && fetched >= totalCount) break
                if (episodes.size >= 2000) {
                    Log.w("BuluskyLibrary", "episodes capped at 2000 of $totalCount")
                    break
                }
            }
            episodes
        }.getOrDefault(emptyList())
    }
}

/**
 * 本地文件夹挂载扫描（SAF，v16 E4）：DocumentFile 递归本地树，
 * 与 WebDAV 同口径聚合（同文件夹集名形态聚合成剧集、同名/文件夹海报），
 * updatedAt 用文件真实 lastModified；播放地址为 content:// 文档地址，
 * core-player DefaultDataSource 走 ContentDataSource 真播。
 * 授权失效（权限被撤销/文件夹删除）如实报错，不假装空库。
 */
object MobileLocalScanner {

    private data class LocalFile(
        val name: String,
        val uri: String,
        val modifiedMs: Long
    )

    suspend fun scan(
        context: Context,
        mount: LocalMount,
        maxDepth: Int = 10,
        maxVideos: Int = 100_000
    ): Pair<List<LibraryEntry>, String?> = withContext(Dispatchers.IO) {
        val treeUri = runCatching { Uri.parse(mount.treeUri) }.getOrNull()
            ?: return@withContext emptyList<LibraryEntry>() to "本地挂载地址无效，请重新添加"
        val root = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull()
        if (root == null || !root.exists() || !root.canRead()) {
            return@withContext emptyList<LibraryEntry>() to
                "本地文件夹授权已失效，请在设置中重新添加挂载"
        }
        // BFS：(目录, 深度, 路径分段)；分段供标题/类型/地区真实派生
        val queue = ArrayDeque<Triple<DocumentFile, Int, List<String>>>()
        queue.add(Triple(root, 0, listOf(root.name.orEmpty())))
        val folderVideos = LinkedHashMap<String, MutableList<LocalFile>>()
        val folderSegs = HashMap<String, List<String>>()
        val folderPosters = HashMap<String, String>()
        val sameNamePosters = HashMap<String, String>()
        val folderNfos = HashMap<String, String>()
        val sameNameNfos = HashMap<String, String>()
        val folderSubtitles = HashMap<String, MutableList<Pair<String, String>>>()
        // 按路径分段键的海报/NFO：季目录向父目录回退（content uri 无父子关系可算）。
        val postersBySegPath = HashMap<String, String>()
        val nfosBySegPath = HashMap<String, String>()
        var total = 0
        var firstError: String? = null

        while (queue.isNotEmpty() && total < maxVideos) {
            val (dir, depth, segs) = queue.removeFirst()
            val dirKey = dir.uri.toString()
            val children = try {
                dir.listFiles()
            } catch (_: SecurityException) {
                if (depth == 0) firstError = "本地文件夹授权已失效，请在设置中重新添加挂载"
                continue
            } catch (_: Exception) {
                continue
            }
            for (child in children) {
                val name = child.name?.takeIf { it.isNotBlank() && !it.startsWith(".") } ?: continue
                when {
                    child.isDirectory -> if (depth < maxDepth) {
                        queue.add(Triple(child, depth + 1, segs + name))
                    }
                    MobileWebDavScanner.imageExtRegex.containsMatchIn(name) -> {
                        val lower = name.lowercase()
                        sameNamePosters[dirKey + "|" + name.substringBeforeLast('.').lowercase()] =
                            child.uri.toString()
                        if (!folderPosters.containsKey(dirKey) ||
                            lower.contains("poster") || lower.contains("cover") || lower.contains("folder")
                        ) {
                            folderPosters[dirKey] = child.uri.toString()
                            postersBySegPath[segs.joinToString("/")] =
                                child.uri.toString()
                        }
                    }
                    name.endsWith(".nfo", true) -> {
                        val base = name.substringBeforeLast('.').lowercase()
                        sameNameNfos[dirKey + "|" + base] = child.uri.toString()
                        if (base in listOf("movie", "tvshow", "folder", "index") ||
                            !folderNfos.containsKey(dirKey)
                        ) {
                            folderNfos[dirKey] = child.uri.toString()
                            nfosBySegPath[segs.joinToString("/")] =
                                child.uri.toString()
                        }
                    }
                    MobileWebDavScanner.subtitleExtRegex.containsMatchIn(name) -> {
                        folderSubtitles.getOrPut(dirKey) { mutableListOf() }
                            .add(
                                name.substringBeforeLast('.').lowercase() to
                                    child.uri.toString()
                            )
                    }
                    MobileWebDavScanner.videoExtRegex.containsMatchIn(name) -> {
                        if (LibraryNameRules.isPromoJunkName(
                                name.substringBeforeLast('.')
                            )
                        ) {
                            continue
                        }
                        folderVideos.getOrPut(dirKey) { mutableListOf() }
                            .add(LocalFile(name, child.uri.toString(), child.lastModified()))
                        folderSegs[dirKey] = segs
                        total++
                        if (total >= maxVideos) break
                    }
                }
            }
        }
        if (total >= maxVideos) {
            Log.w("BuluskyLibrary", "local scan capped at $maxVideos videos")
            firstError = "本地影片超过安全上限 $maxVideos 部，已显示已发现部分"
        }
        // 本地 NFO 真解析（contentResolver 读文档），评分/简介/类型/地区不再缺失
        val nfoCache = HashMap<String, MobileWebDavScanner.NfoInfo>()
        fun nfoFor(uriText: String?): MobileWebDavScanner.NfoInfo {
            if (uriText.isNullOrBlank()) return MobileWebDavScanner.NfoInfo()
            return nfoCache.getOrPut(uriText) {
                val text = runCatching {
                    context.contentResolver.openInputStream(Uri.parse(uriText))
                        ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull().orEmpty()
                MobileWebDavScanner.parseNfoText(text)
            }
        }

        fun ancestorBySegs(
            map: Map<String, String>, segs: List<String>
        ): String? {
            var cur = segs
            while (cur.isNotEmpty()) {
                map[cur.joinToString("/")]?.let { return it }
                cur = cur.dropLast(1)
            }
            return null
        }
        fun localSubtitleFor(dirKey: String, baseName: String): String {
            val list = folderSubtitles[dirKey].orEmpty()
            val base = baseName.lowercase()
            list.firstOrNull { it.first == base }?.let { return it.second }
            val variants = list.filter { (name, _) ->
                name.startsWith(base) &&
                    name.getOrNull(base.length) in listOf('.', '_', '-', ' ')
            }
            return variants.firstOrNull { (name, _) ->
                listOf("chs", "zh", "简", "sc").any { name.contains(it) }
            }?.second ?: variants.firstOrNull()?.second.orEmpty()
        }

        val result = mutableListOf<LibraryEntry>()
        for ((dirKey, rawList) in folderVideos) {
            val videos = rawList.sortedWith(
                compareBy(LibraryNameRules.naturalComparator) { it.name }
            )
            val segs = folderSegs[dirKey].orEmpty()
            val folderTitle = segs.lastOrNull { it.isNotBlank() } ?: "本地影视"
            val seriesTitle = LibraryNameRules
                .seriesTitleFromSegments(segs).ifBlank { folderTitle }
            val episodeLike = videos.count {
                MobileWebDavScanner.isEpisodeLikeName(it.name.substringBeforeLast('.'))
            }
            val looksLikeSeries = videos.size >= 2 &&
                (videos.any { MobileWebDavScanner.seasonEpRegex.containsMatchIn(it.name) } ||
                    episodeLike * 2 >= videos.size)
            if (looksLikeSeries) {
                val nfo = nfoFor(
                    folderNfos[dirKey] ?: ancestorBySegs(nfosBySegPath, segs)
                )
                result.add(
                    LibraryEntry(
                        id = "${mount.mountKey()}:local:$dirKey",
                        title = nfo.title.ifBlank { MobileWebDavScanner.cleanTitle(seriesTitle) },
                        playUrl = videos.first().uri,
                        posterUrl = folderPosters[dirKey]
                            ?: ancestorBySegs(postersBySegPath, segs).orEmpty(),
                        year = nfo.year.ifBlank { MobileWebDavScanner.extractYear(seriesTitle) ?: "" },
                        ratingText = nfo.rating,
                        overview = nfo.plot,
                        subText = "共 ${videos.size} 集",
                        sourceLabel = "本地",
                        episodes = videos.map {
                            LibraryEpisode(
                                MobileWebDavScanner.episodeLabel(it.name.substringBeforeLast('.')),
                                it.uri, emptyMap(),
                                localSubtitleFor(
                                    dirKey, it.name.substringBeforeLast('.')
                                )
                            )
                        },
                        updatedAt = videos.maxOfOrNull { it.modifiedMs }?.takeIf { it > 0L }
                            ?: System.currentTimeMillis(),
                        mediaType = nfo.mediaType.ifBlank {
                            MobileWebDavScanner.mediaTypeFromPath(segs, "电视剧")
                        },
                        genres = nfo.genres,
                        region = nfo.region.ifBlank { MobileWebDavScanner.regionFromPath(segs) },
                        seasonCount = MobileWebDavScanner.seasonCountOf(videos.map { it.name })
                    )
                )
            } else {
                for (v in videos) {
                    val baseName = v.name.substringBeforeLast('.')
                    val nfo = nfoFor(
                        sameNameNfos[dirKey + "|" + baseName.lowercase()] ?: folderNfos[dirKey]
                    )
                    result.add(
                        LibraryEntry(
                            id = "${mount.mountKey()}:local:${v.uri}",
                            title = nfo.title.ifBlank {
                                MobileWebDavScanner.titleOrFolder(baseName, seriesTitle, segs)
                            },
                            playUrl = v.uri,
                            posterUrl = sameNamePosters[dirKey + "|" + baseName.lowercase()]
                                ?: folderPosters[dirKey].orEmpty(),
                            subtitleUrl = localSubtitleFor(dirKey, baseName),
                            year = nfo.year.ifBlank {
                                MobileWebDavScanner.extractYear(baseName)
                                    ?: MobileWebDavScanner.extractYear(folderTitle) ?: ""
                            },
                            ratingText = nfo.rating,
                            overview = nfo.plot,
                            subText = listOf(
                                MobileWebDavScanner.extractYear(baseName) ?: "",
                                MobileWebDavScanner.inferQuality(baseName)
                            ).filter { it.isNotBlank() }.joinToString(" · "),
                            sourceLabel = "本地",
                            updatedAt = v.modifiedMs.takeIf { it > 0L }
                                ?: System.currentTimeMillis(),
                            mediaType = nfo.mediaType.ifBlank {
                                MobileWebDavScanner.mediaTypeFromPath(segs + baseName, "电影")
                            },
                            genres = nfo.genres,
                            region = nfo.region.ifBlank { MobileWebDavScanner.regionFromPath(segs) }
                        )
                    )
                }
            }
        }
        result.sortedBy { it.title.lowercase() } to firstError
    }
}
