package com.bulusky.tv.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import com.bulusky.tv.core.LibraryNameRules
import com.bulusky.tv.core.PlaybackUrlSafety
import com.bulusky.tv.data.EnhancedEpgEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import android.util.Xml
import org.xmlpull.v1.XmlPullParser

/**
 * WebDAV 配置。地址规范化规则（扫描器侧防御性处理，与挂载表单约定一致）：
 * - 路径可选、默认留空：留空时探测先试根目录 /、再试 /dav（见 probeRoot），
 *   成功路径由上层回写保存；用户填写/粘贴的显式路径优先试；
 * - 粘贴完整 URL（如带 /movies 路径）时拆服务器+路径，显式路径为准、
 *   不重复拼 /dav；webdav:// 按 http、davs:// 按 https 解析；
 * - 地址内嵌 userinfo 拆到账号密码字段，根 URL 不带凭据；
 * - 显式路径做规范化：补前导斜杠、折叠 // 与 ./..、中文/空格百分号编码。
 */
data class TvWebDavConfig(
    val serverUrl: String = "",
    /** 可选路径，默认留空待探测（先 / 后 /dav）；填写则优先试填写值。 */
    val path: String = "",
    val username: String = "",
    val password: String = "",
    /** HTTPS 证书校验开关：false 时扫描/海报真跳过证书链与主机名校验（有中间人风险）。 */
    val verifyCert: Boolean = true
) {
    /** 规范化后的目标：origin（scheme://host[:port]）+ 路径 + 凭据。 */
    data class Target(
        val origin: String,
        val path: String,
        val username: String,
        val password: String,
        val verifyCert: Boolean = true
    ) {
        val rootUrl: String get() = origin + path
        // 含密码，禁止日志回显。
        override fun toString(): String =
            "Target(origin=$origin, path=$path, username=$username, password=***)"
    }

    fun normalizedTarget(): Target? {
        var server = serverUrl.trim()
        var explicitPath = path.trim()
        // 路径栏误填完整 URL 时拆开：服务器为空则以它为服务器，否则取其路径。
        if (explicitPath.contains("://")) {
            if (server.isEmpty()) {
                server = explicitPath
                explicitPath = ""
            } else {
                explicitPath = runCatching { URI(explicitPath).rawPath.orEmpty() }
                    .getOrDefault("")
            }
        }
        if (server.isEmpty() || PlaybackUrlSafety.hasControlCharacters(server)) return null
        val scheme = when {
            server.startsWith("webdav://", true) -> {
                server = "http://" + server.substring("webdav://".length); "http"
            }
            server.startsWith("davs://", true) -> {
                server = "https://" + server.substring("davs://".length); "https"
            }
            server.startsWith("http://", true) -> "http"
            server.startsWith("https://", true) -> "https"
            server.contains("://") -> return null
            else -> {
                server = "http://$server"; "http"
            }
        }
        val uri = runCatching { URI(encodeUrlUnsafe(server)) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        val hostForUrl = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val isDefaultPort = (scheme == "http" && uri.port == 80) ||
            (scheme == "https" && uri.port == 443)
        val origin = buildString {
            append(scheme).append("://").append(hostForUrl)
            if (uri.port > 0 && !isDefaultPort) append(':').append(uri.port)
        }
        // userinfo 拆凭据：配置字段已填的优先，地址内嵌的只作兜底。
        var user = username.trim()
        var pass = password
        val userInfo = uri.userInfo
        if (!userInfo.isNullOrBlank()) {
            val decoded = percentDecode(userInfo)
            if (user.isBlank()) user = decoded.substringBefore(':')
            if (pass.isEmpty()) pass = decoded.substringAfter(':', "")
        }
        val serverPath = normalizeDavPath(uri.rawPath.orEmpty())
        val explicit = if (explicitPath.isBlank()) "" else normalizeDavPath(explicitPath)
        val rootPath = when {
            // 地址内嵌显式路径（智能粘贴完整 URL）优先：路径栏留空或
            // 仍是旧默认 /dav 时以粘贴路径为准，不重复拼、不被 /dav 覆盖。
            serverPath != "/" && (explicit.isEmpty() || explicit == "/dav/") -> serverPath
            serverPath != "/" && explicit.isNotEmpty() &&
                (serverPath == explicit || serverPath.endsWith(explicit)) -> serverPath
            // 服务器带基础路径 + 显式子路径：拼接（表单 address 基础路径约定）。
            serverPath != "/" && explicit.isNotEmpty() ->
                normalizeDavPath(serverPath.trimEnd('/') + explicit)
            explicit.isNotEmpty() -> explicit
            // 路径留空：先试根目录 /，路径类失败再由 probeRoot 试 /dav。
            else -> "/"
        }
        return Target(origin, rootPath, user, pass, verifyCert)
    }

    fun buildRootUrl(): String = normalizedTarget()?.rootUrl.orEmpty()

    /** 规范化后的首试路径（填写值/粘贴路径，留空为 /），地址不合法时为空。 */
    fun effectivePath(): String = normalizedTarget()?.path.orEmpty()

    /** 用探测到的成功路径生成新配置（供上层自动填回表单并保存）。 */
    fun withResolvedPath(resolvedPath: String): TvWebDavConfig {
        val target = normalizedTarget() ?: return copy(path = resolvedPath)
        return copy(
            serverUrl = target.origin,
            path = normalizeDavPath(resolvedPath).trimEnd('/').ifEmpty { "/" },
            username = target.username,
            password = target.password
        )
    }

    /**
     * 鉴权头：凭据只走 Authorization 头，绝不拼进播放/海报 URL 的 userinfo。
     * 注意：这是 Basic 静态头；Digest-only 服务器的播放请求无法用静态头
     * 完成挑战应答，扫描/海报/NFO 已在扫描器内真支持 Digest，播放层需
     * 另行接 OkHttp Authenticator（见汇报未验证/半落地项）。
     */
    fun authHeaders(): Map<String, String> {
        val target = normalizedTarget()
        val user = target?.username ?: username.trim()
        val pass = target?.password ?: password
        if (user.isBlank()) return emptyMap()
        val token = Base64.encodeToString(
            "$user:$pass".toByteArray(Charsets.UTF_8), Base64.NO_WRAP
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

    // data class 默认 toString 会带出密码，覆盖为脱敏版本防日志泄漏。
    override fun toString(): String =
        "TvWebDavConfig(serverUrl=$serverUrl, path=$path, username=$username, password=***)"

    companion object {
        /** 路径规范化：前导斜杠、折叠 // 与 ./..、逐段百分号编码、尾斜杠。 */
        fun normalizeDavPath(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return "/"
            val segments = mutableListOf<String>()
            for (segment in trimmed.split('/')) {
                when (segment) {
                    "", "." -> Unit
                    ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                    else -> segments.add(encodePathSegment(segment))
                }
            }
            return if (segments.isEmpty()) "/" else "/" + segments.joinToString("/") + "/"
        }

        private fun encodePathSegment(segment: String): String {
            val out = StringBuilder()
            var i = 0
            while (i < segment.length) {
                val c = segment[i]
                when {
                    // 已有合法百分号编码原样保留，避免二次编码。
                    c == '%' && i + 2 < segment.length &&
                        segment.substring(i + 1, i + 3).toIntOrNull(16) != null -> {
                        out.append(segment.substring(i, i + 3))
                        i += 3
                    }
                    c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' ||
                        c in "-._~!$&'()*+,;=:@" -> {
                        out.append(c)
                        i++
                    }
                    else -> {
                        for (b in c.toString().toByteArray(Charsets.UTF_8)) {
                            out.append('%').append("%02X".format(b.toInt() and 0xFF))
                        }
                        i++
                    }
                }
            }
            return out.toString()
        }

        private fun encodeUrlUnsafe(url: String): String =
            url.map { c ->
                if (c.code > 127 || c == ' ') {
                    c.toString().toByteArray(Charsets.UTF_8)
                        .joinToString("") { "%02X".format(it.toInt() and 0xFF).let { h -> "%$h" } }
                } else {
                    c.toString()
                }
            }.joinToString("")

        fun percentDecode(value: String): String {
            if (!value.contains('%')) return value
            val bytes = ByteArrayOutputStream()
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '%' && i + 2 < value.length) {
                    val hex = value.substring(i + 1, i + 3).toIntOrNull(16)
                    if (hex != null) {
                        bytes.write(hex)
                        i += 3
                        continue
                    }
                }
                bytes.write(c.toString().toByteArray(Charsets.UTF_8))
                i++
            }
            return String(bytes.toByteArray(), Charsets.UTF_8)
        }
    }
}

/** WebDAV 诊断分类：文案禁止含主机地址/账号/密码。 */
enum class TvWebDavErrorKind {
    NONE,
    INVALID_ADDRESS,
    PATH_NOT_FOUND,
    AUTH,
    CERTIFICATE,
    TIMEOUT,
    NETWORK,
    XML_PARSE,
    SERVER,
    REDIRECT,
    TOO_LARGE,
    CANCELLED,
    /** 返回网页（登录页/门户页）而非 WebDAV 目录数据。 */
    NOT_WEBDAV,
    /** 2xx 但响应体为空。 */
    EMPTY_RESPONSE,
    /** SMB 探测失败（与 WebDAV 路径/认证失败区分）。 */
    SMB
}

data class TvWebDavDiagnostic(
    val kind: TvWebDavErrorKind = TvWebDavErrorKind.NONE,
    val message: String = "",
    val httpCode: Int? = null
) {
    val isError: Boolean get() = kind != TvWebDavErrorKind.NONE
}

/** 增量扫描进度（只报计数，不含地址）。 */
data class TvWebDavProgress(
    val scannedDirs: Int,
    val queuedDirs: Int,
    val foundVideos: Int,
    val foundItems: Int
)

/** 扫描结构化状态：成功（含真空库）/部分/失败，调用方据此保留或清墙。 */
enum class TvWebDavScanStatus { SUCCESS, PARTIAL, FAILED }

data class TvWebDavScanResult(
    val items: List<TvMediaItem>,
    val diagnostic: TvWebDavDiagnostic = TvWebDavDiagnostic(),
    /** 实际成功的根路径（首试失败探测到其他根时为探测结果，上层回写保存）。 */
    val resolvedPath: String = "",
    val scannedDirs: Int = 0,
    val failedDirs: Int = 0,
    val xmlErrorCount: Int = 0,
    val truncatedByLimit: Boolean = false,
    /** 部分目录失败时的首个失败分类（整体成功但不完整时供上层明示）。 */
    val firstFailure: TvWebDavDiagnostic? = null,
    /** retainItems=false 时 items 为空，本字段为真实发现条目数。 */
    val foundItems: Int = 0
) {
    /**
     * FAILED=无结果且整体失败（不得拿旧缓存冒充本次成功）；
     * PARTIAL=有结果但部分目录失败/截断；SUCCESS=完整（含真空库）。
     */
    val status: TvWebDavScanStatus
        get() = when {
            items.isEmpty() && foundItems == 0 && diagnostic.isError ->
                TvWebDavScanStatus.FAILED
            firstFailure != null || failedDirs > 0 || truncatedByLimit ->
                TvWebDavScanStatus.PARTIAL
            else -> TvWebDavScanStatus.SUCCESS
        }
}

data class TvWebDavTestResult(
    val ok: Boolean,
    val diagnostic: TvWebDavDiagnostic,
    val resolvedPath: String = "",
    /** 探测成功时可直接保存的配置（路径已自动填好）；含密码，禁止日志。 */
    val resolvedConfig: TvWebDavConfig? = null
) {
    override fun toString(): String =
        "TvWebDavTestResult(ok=$ok, diagnostic=$diagnostic, resolvedPath=$resolvedPath)"
}

/** 已扫目录缓存条目：目录 ETag/修改时间 + 子目录 + 该目录产出的条目。 */
data class TvWebDavDirCacheEntry(
    val etag: String? = null,
    val lastModifiedMs: Long = 0L,
    val childDirUrls: List<String> = emptyList(),
    val items: List<TvMediaItem> = emptyList(),
    val foundVideos: Int = 0
)

/**
 * 已扫目录缓存接口（上层可落盘实现）：键为不透明哈希（不含地址/账号明文），
 * 扫描器以目录 ETag/Last-Modified 校验复用，命中时跳过 Depth:1 全量拉取。
 */
interface TvWebDavScanCache {
    fun get(key: String): TvWebDavDirCacheEntry?
    fun put(key: String, entry: TvWebDavDirCacheEntry)
}

/** 内存版目录缓存（LRU 上限）；[onPut] 供上层节流落盘持久化。 */
class TvWebDavMemoryCache(
    private val maxEntries: Int = 6_000,
    private val onPut: (() -> Unit)? = null
) : TvWebDavScanCache {
    private val map = object : LinkedHashMap<String, TvWebDavDirCacheEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, TvWebDavDirCacheEntry>?
        ): Boolean = size > maxEntries
    }

    @Synchronized
    override fun get(key: String): TvWebDavDirCacheEntry? = map[key]

    override fun put(key: String, entry: TvWebDavDirCacheEntry) {
        synchronized(this) { map[key] = entry }
        onPut?.invoke()
    }

    /** 落盘缓存载入时只补空位，不覆盖本进程已扫的新结果。 */
    @Synchronized
    fun putIfAbsent(key: String, entry: TvWebDavDirCacheEntry) {
        if (!map.containsKey(key)) map[key] = entry
    }

    @Synchronized
    fun snapshot(): List<Pair<String, TvWebDavDirCacheEntry>> =
        map.entries.map { it.key to it.value }
}

object TvWebDavScanner {
    private const val PREF_NAME = "bulusky_tv_webdav_prefs"
    // 与 Windows 对齐的视频扩展名（含 strm/m4v/mpg/mpeg/3gp/f4v/vob）。
    private val videoExtRegex = Regex(
        "\\.(mp4|mkv|avi|mov|ts|m2ts|mts|flv|wmv|webm|rmvb|rm|iso|strm|m4v|mpg|mpeg|3gp|f4v|vob|asf|ogv|divx)$",
        RegexOption.IGNORE_CASE
    )
    private val imageExtRegex = Regex("\\.(jpg|jpeg|png|webp|bmp)$", RegexOption.IGNORE_CASE)
    private val yearRegex = Regex("\\b(19\\d{2}|20[0-2]\\d)\\b")
    private val seasonEpRegex = Regex("(?:S(\\d{1,2})E(\\d{1,3})|第(\\d{1,3})[集话期]|EP?(\\d{1,3})\\b)", RegexOption.IGNORE_CASE)

    // 连接 8s：远程/云盘 WebDAV 首次建连（含 TLS）常超旧 5s。
    private const val CONNECT_TIMEOUT_MS = 8_000
    // 读超时是「相邻字节间隔」而非总时长：大目录 PROPFIND 服务器
    // 生成 multistatus 首字节常 >8s（几万部/NAS/云盘），旧 8s 把
    // 慢目录整批判超时且无重试。PROPFIND 给 25s，普通 GET 15s。
    private const val READ_TIMEOUT_MS = 15_000
    private const val PROPFIND_READ_TIMEOUT_MS = 25_000
    private const val MAX_PROPFIND_BYTES = 8 * 1024 * 1024
    private const val MAX_NFO_BYTES = 512 * 1024
    private const val MAX_POSTER_BYTES = 8 * 1024 * 1024
    private const val MAX_STRM_BYTES = 64 * 1024
    private const val MAX_REDIRECTS = 5

    // 海报内存缓存 8MB（原 24MB 在 128MB 堆盒子上占近两成）。
    private val memoryCache = object : LruCache<String, Bitmap>(8 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    /** 扫描开始释放海报位图缓存，把堆让给扫描。 */
    fun clearPosterMemoryCache() { memoryCache.evictAll() }

    // 负缓存存「到期时刻」：瞬时失败（超时/网络）60s、坏图 10 分钟。
    // 旧逻辑 bytes==null 直接返回不记失败，超时海报每进屏/滚动
    // 回来都重新回源，与可见卡无并发门叠加成回源风暴、全墙占位。
    private val posterFailures = java.util.concurrent.ConcurrentHashMap<String, Long>()

    // 海报回源全局并发门：可见卡（十几张）+ 预加载 + 背景图此前
    // 全部无门并发打同一 NAS，连接被限流/超时后整墙占位。
    // 与扫描并发同量级，扫描期卡片本就不加载海报。
    private val posterSemaphore = Semaphore(3)

    // 在途去重：同一海报（文件夹海报被几十张卡共用、重复条目）
    // 只发一次请求，其余等同一结果；leader 跑在独立作用域，
    // 单张卡离开组合取消不拖死其他卡的同一张图。
    private val posterInFlight =
        ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()
    private val posterScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 海报缓存规范键：scheme/host 小写、默认端口剥离、路径
     * 百分号解码折叠、查询参数排序。同一海报的编码/端口/参数序
     * 变体此前各占一份缓存、各发一次请求（重复条目放大回源）。
     * 鉴权头哈希并入键，不同账号不串图；键不含明文凭据。
     */
    private fun posterCacheKey(
        posterUrl: String,
        effectiveHeaders: Map<String, String>,
        widthBucket: Int
    ): String {
        val canonical = if (
            posterUrl.startsWith("http://", true) ||
            posterUrl.startsWith("https://", true)
        ) {
            val uri = runCatching { URI(posterUrl) }.getOrNull()
            if (uri?.host == null) {
                posterUrl
            } else {
                val scheme = uri.scheme.orEmpty().lowercase()
                val host = uri.host.orEmpty().lowercase()
                val hostForUrl =
                    if (host.contains(':') && !host.startsWith("[")) {
                        "[$host]"
                    } else {
                        host
                    }
                val isDefaultPort = (scheme == "http" && uri.port == 80) ||
                    (scheme == "https" && uri.port == 443)
                val query = uri.rawQuery.orEmpty()
                    .split('&').filter { it.isNotEmpty() }.sorted()
                    .joinToString("&")
                buildString {
                    append(scheme).append("://").append(hostForUrl)
                    if (uri.port > 0 && !isDefaultPort) {
                        append(':').append(uri.port)
                    }
                    append(canonicalPath(uri.rawPath.orEmpty()))
                    if (query.isNotEmpty()) append('?').append(query)
                }
            }
        } else {
            posterUrl
        }
        return canonical + "|" +
            sha256Short(effectiveHeaders["Authorization"].orEmpty()) +
            "|w" + widthBucket
    }

    /**
     * 海报鉴权头合并：当前挂载配置凭据优先于条目落库时的旧
     * Authorization（改密码后旧头此前一直毒化海报/播放直到重扫）；
     * 配置无凭据时保留 caller 头（Emby token 等）。
     */
    private fun posterEffectiveHeaders(
        cfg: TvWebDavConfig,
        headers: Map<String, String>
    ): Map<String, String> {
        val cfgAuth = cfg.authHeaders()
        if (cfgAuth.isEmpty()) return headers
        return headers.filterKeys {
            !it.equals("Authorization", ignoreCase = true)
        } + cfgAuth
    }

    /** 同步查内存海报缓存（零闪烁首帧）；与 loadPosterBitmap 同键。 */
    fun peekPosterMemoryCache(
        posterUrl: String,
        cfg: TvWebDavConfig,
        headers: Map<String, String> = emptyMap(),
        maxWidth: Int = 420
    ): Bitmap? {
        if (posterUrl.isBlank()) return null
        val effectiveHeaders = posterEffectiveHeaders(cfg, headers)
        val cacheKey = posterCacheKey(
            posterUrl, effectiveHeaders, maxWidth.coerceIn(64, 1920)
        )
        return memoryCache.get(cacheKey)
    }

    /** 最近一次 WebDAV 失败（内存）：kind/状态码/分类文案/时刻，不含主机与凭据。 */
    @Volatile
    var lastFailure: TvWebDavDiagnostic? = null
        private set

    @Volatile
    var lastFailureAtMs: Long = 0L
        private set

    /** 记录最近失败并持久化（诊断页读取）；成功不清除，靠时刻判断新旧。 */
    fun recordFailure(context: Context?, diagnostic: TvWebDavDiagnostic) {
        if (!diagnostic.isError) return
        lastFailure = diagnostic
        lastFailureAtMs = System.currentTimeMillis()
        if (context != null) {
            runCatching {
                context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
                    .putString("last_failure_kind", diagnostic.kind.name)
                    .putString("last_failure_message", diagnostic.message)
                    .putInt("last_failure_code", diagnostic.httpCode ?: 0)
                    .putLong("last_failure_ts", lastFailureAtMs)
                    .apply()
            }
        }
    }

    /** 读取持久化的最近失败（进程重启后诊断页仍可展示）；无记录返回 null。 */
    fun loadLastFailure(context: Context): Pair<TvWebDavDiagnostic, Long>? {
        lastFailure?.let { return it to lastFailureAtMs }
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val kindName = sp.getString("last_failure_kind", null) ?: return null
        val kind = runCatching { TvWebDavErrorKind.valueOf(kindName) }.getOrNull()
            ?: return null
        val diagnostic = TvWebDavDiagnostic(
            kind,
            sp.getString("last_failure_message", "") ?: "",
            sp.getInt("last_failure_code", 0).takeIf { it > 0 }
        )
        val ts = sp.getLong("last_failure_ts", 0L)
        lastFailure = diagnostic
        lastFailureAtMs = ts
        return diagnostic to ts
    }

    private val legacyKeys = listOf(
        "server_url", "path", "username", "password",
        "server_url_backup", "path_backup", "username_backup", "password_backup"
    )

    /**
     * 清除旧版单 WebDAV 配置的全部键（地址/账号/密码及备份、加密副本）。
     * 调用方只能在新记录 save 成功且回读校验通过后调用，禁止无条件清。
     */
    fun clearLegacyConfig(context: Context): Boolean {
        val editor = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
        legacyKeys.forEach { editor.remove(it) }
        return editor.remove("config_enc").remove("config_enc_backup").commit()
    }

    fun loadConfig(context: Context): TvWebDavConfig {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        // 主加密副本解密/解析失败时回退备份；两者都坏保留原数据不覆盖。
        for (key in listOf("config_enc", "config_enc_backup")) {
            val enc = sp.getString(key, null)
            if (!enc.isNullOrBlank()) {
                val plain = TvCrypto.decrypt(enc)
                if (plain.isNotBlank()) {
                    val parsed = runCatching {
                        val o = org.json.JSONObject(plain)
                        TvWebDavConfig(
                            serverUrl = o.optString("serverUrl", ""),
                            path = o.optString("path", ""),
                            username = o.optString("username", ""),
                            password = o.optString("password", ""),
                            verifyCert = o.optBoolean("verifyCert", true)
                        )
                    }.getOrNull()
                    if (parsed != null) return parsed
                }
            }
        }
        val legacy = runCatching { TvWebDavConfig(
            serverUrl = sp.getString("server_url", "") ?: "",
            path = sp.getString("path", "") ?: "",
            username = sp.getString("username", "") ?: "",
            password = sp.getString("password", "") ?: ""
        ) }.getOrDefault(TvWebDavConfig("", "", "", ""))
        // 旧明文读到后迁移为加密存储并删除全部明文键（含备份）。
        if (legacy.serverUrl.isNotBlank() || legacy.username.isNotBlank() ||
            legacy.password.isNotBlank()
        ) {
            saveConfig(context, legacy)
        }
        return legacy
    }

    /**
     * 配置整体加密落盘（TvCrypto/KeyStore AES-GCM），不再明文存地址/账号/密码。
     * 保存前把上一版加密副本备份到 config_enc_backup；加密失败保留旧副本不动。
     * commit 后解密回读与入参一致，才删除旧明文键；任一步失败返回 false。
     */
    fun saveConfig(context: Context, cfg: TvWebDavConfig): Boolean {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val json = org.json.JSONObject()
            .put("serverUrl", cfg.serverUrl.trim())
            .put("path", cfg.path.trim())
            .put("username", cfg.username.trim())
            .put("password", cfg.password)
            .put("verifyCert", cfg.verifyCert)
            .toString()
        val enc = TvCrypto.encrypt(json)
        if (enc.isEmpty()) return false
        val editor = sp.edit()
        sp.getString("config_enc", null)?.takeIf { it.isNotBlank() }?.let { previous ->
            editor.putString("config_enc_backup", previous)
        }
        editor.putString("config_enc", enc)
        if (!editor.commit()) return false
        // 回读校验：解密后字段与入参一致才清旧明文键。
        val readBack = sp.getString("config_enc", null)
            ?.let { TvCrypto.decryptOrNull(it) }
            ?.let { plain -> runCatching { org.json.JSONObject(plain) }.getOrNull() }
        val verified = readBack != null &&
            readBack.optString("serverUrl", "") == cfg.serverUrl.trim() &&
            readBack.optString("username", "") == cfg.username.trim() &&
            readBack.optString("password", "") == cfg.password
        if (!verified) return false
        val cleanup = sp.edit()
        legacyKeys.forEach { cleanup.remove(it) }
        return cleanup.commit()
    }

    /** 旧接口保留：内部走详细测试，文案不含主机地址。 */
    suspend fun testConnection(cfg: TvWebDavConfig): Pair<Boolean, String> {
        val result = testConnectionDetailed(cfg)
        return result.ok to result.diagnostic.message
    }

    /**
     * 连通性测试（保存验证同走此路）：先试用户填写/粘贴的显式路径，
     * 路径留空先试根目录 /；路径类失败（404/405 等）再依次试 /dav
     * 与常见 WebDAV 根（/webdav、/remote.php/dav/files/<用户>、
     * /remote.php/webdav）。成功时回报最终路径
     * [TvWebDavTestResult.resolvedPath] 与可直接保存的
     * [TvWebDavTestResult.resolvedConfig]，上层须回写表单并落盘展示。
     */
    suspend fun testConnectionDetailed(
        cfg: TvWebDavConfig,
        context: Context? = null
    ): TvWebDavTestResult =
        withContext(Dispatchers.IO) {
            val target = cfg.normalizedTarget()
                ?: return@withContext TvWebDavTestResult(
                    false,
                    TvWebDavDiagnostic(
                        TvWebDavErrorKind.INVALID_ADDRESS,
                        "服务器地址不合法，请检查地址与端口"
                    )
                )
            val session = DavSession(target)
            try {
                val probe = probeRoot(session, target)
                if (probe.diagnostic.isError) {
                    recordFailure(context, probe.diagnostic)
                    TvWebDavTestResult(false, probe.diagnostic, target.path)
                } else {
                    val resolvedPath = probe.resolvedPath
                    // 最终路径始终明示（根目录写作 /），供表单回填核对。
                    val message = if (resolvedPath == target.path) {
                        "WebDAV 连通成功，路径 $resolvedPath"
                    } else {
                        "WebDAV 连通成功，已自动识别路径 $resolvedPath"
                    }
                    TvWebDavTestResult(
                        true,
                        TvWebDavDiagnostic(TvWebDavErrorKind.NONE, message),
                        resolvedPath,
                        cfg.withResolvedPath(resolvedPath)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val diagnostic = diagnosticFor(e)
                recordFailure(context, diagnostic)
                TvWebDavTestResult(false, diagnostic, target.path)
            } finally {
                session.closeActiveSockets()
            }
        }

    private data class RootProbe(
        val resolvedPath: String,
        val diagnostic: TvWebDavDiagnostic,
        /** 根目录 Depth:1 响应（扫描时复用，避免重复请求）；探测路径时为空。 */
        val rootResponse: DavResponse? = null,
        /** 重定向后的最终根地址（扫描以它为根，避免每层重复跳转/自引用误判）。 */
        val resolvedUrl: String? = null
    )

    /**
     * 根路径确认：先试配置路径（用户填写/智能粘贴显式路径优先；
     * 留空时 normalizedTarget 已落到根目录 /）。路径类失败时依次
     * 探测 / 与 /dav，再试其他常见 WebDAV 根，哪个通就用哪个，
     * 成功路径经 RootProbe.resolvedPath 回报上层回写。
     * 证书/超时/网络失败不探测（换路径解决不了）；401/403 也继续
     * 探测其他根——根目录可能要网页登录返回 401，/dav 用同一凭据
     * 却能通；候选 401/403 只记录不截断，全部不通才报认证问题。
     */
    private fun probeRoot(
        session: DavSession,
        target: TvWebDavConfig.Target,
        fetchListing: Boolean = false
    ): RootProbe {
        val first = try {
            propfind(session, target.rootUrl, if (fetchListing) "1" else "0")
        } catch (e: DavException) {
            return RootProbe(target.path, e.diagnostic)
        }
        if (isDavSuccess(first)) {
            return RootProbe(
                pathOfUrl(first.finalUrl) ?: target.path,
                TvWebDavDiagnostic(),
                if (fetchListing) first else null,
                first.finalUrl
            )
        }
        val firstDiagnostic = diagnosticForResponse(first)
        // 可换路径重试的失败才探测：404/405/501、401/403（该路径要
        // 网页登录/无权限不代表其他根不通）、返回网页/空响应（地址
        // 指到了门户页而非 DAV 根）、2xx 非目录数据。
        val pathLikeFailure = first.code in listOf(401, 403, 404, 405, 501) ||
            firstDiagnostic.kind == TvWebDavErrorKind.NOT_WEBDAV ||
            firstDiagnostic.kind == TvWebDavErrorKind.EMPTY_RESPONSE ||
            (first.code in 200..299 && !isDavSuccess(first))
        if (!pathLikeFailure) {
            return RootProbe(target.path, firstDiagnostic)
        }
        // 探测顺序：根目录 / -> /dav -> 其他常见根（去重、跳过首试路径）。
        // 留空即 / 首试、/dav 次试；填了路径则填写值首试、/ 与 /dav 兜底。
        val candidates = (listOf("/", "/dav/") +
            candidateRootPaths(target.username)).distinct()
        var authDiagnostic: TvWebDavDiagnostic? = null
        var authCandidate: String? = null
        for (candidate in candidates) {
            if (candidate == target.path) continue
            val response = try {
                propfind(session, target.origin + candidate, "0")
            } catch (_: DavException) {
                continue
            }
            if (isDavSuccess(response)) {
                return RootProbe(
                    pathOfUrl(response.finalUrl) ?: candidate,
                    TvWebDavDiagnostic(),
                    null,
                    response.finalUrl
                )
            }
            if ((response.code == 401 || response.code == 403) &&
                authDiagnostic == null
            ) {
                authDiagnostic = diagnosticForResponse(response)
                authCandidate = candidate
            }
        }
        // 全部候选不通：有认证类响应优先报认证问题（更可操作），
        // 否则报路径未找到并说明已试范围。
        if (authDiagnostic != null && authCandidate != null) {
            return RootProbe(authCandidate, authDiagnostic)
        }
        return RootProbe(target.path, TvWebDavDiagnostic(
            TvWebDavErrorKind.PATH_NOT_FOUND,
            "未找到 WebDAV 目录（已试填写路径、根目录与 /dav），请检查路径；" +
                "原地址返回：${firstDiagnostic.message}",
            first.code
        ))
    }

    /** 最终地址的路径（保留百分号编码，补尾斜杠）；解析失败返回 null。 */
    private fun pathOfUrl(url: String): String? = runCatching {
        val raw = URI(url).rawPath.orEmpty().ifEmpty { "/" }
        if (raw.endsWith("/")) raw else "$raw/"
    }.getOrNull()

    private fun candidateRootPaths(username: String): List<String> {
        val candidates = mutableListOf("/", "/webdav/")
        if (username.isNotBlank()) {
            val encodedUser = TvWebDavConfig.normalizeDavPath("/$username/")
                .trim('/')
            candidates.add("/remote.php/dav/files/$encodedUser/")
        }
        candidates.add("/remote.php/webdav/")
        return candidates
    }

    /**
     * 目录响应判定：状态码 207/2xx 且正文真是 multistatus 才算成功。
     * 旧逻辑 207 无条件成功、2xx 带 DAV 头即成功，服务器返回网页登录页/
     * gzip 乱码/空体时测试报成功、扫描才报「无法解析」，与真机现象一致。
     */
    private fun isDavSuccess(response: DavResponse): Boolean {
        if (response.code !in 200..299) return false
        // 须真有 multistatus 标签（正文偶然含该词的网页不算目录数据）；
        // 根元素校验在 parseDavXml 再严查一遍。
        return Regex(
            "<(?:[A-Za-z0-9_-]+:)?multistatus(?:\\s[^>]*)?>",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(response.bodyText())
    }

    /** 正文分类：网页 / 空 / 目录数据 / 其他。只看类型，不回显正文。 */
    private enum class DavBodyKind { MULTISTATUS, HTML, EMPTY, OTHER }

    private fun classifyBody(response: DavResponse): DavBodyKind {
        val text = response.bodyText()
        val head = text.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return when {
            head.isEmpty() -> DavBodyKind.EMPTY
            head.contains("multistatus", ignoreCase = true) -> DavBodyKind.MULTISTATUS
            response.contentType().contains("text/html", true) ||
                head.startsWith("<!doctype html", true) ||
                head.startsWith("<html", true) -> DavBodyKind.HTML
            else -> DavBodyKind.OTHER
        }
    }

    /** 响应 -> 可诊断分类文案：带状态码与响应类型，不含主机/账号/正文。 */
    private fun diagnosticForResponse(response: DavResponse): TvWebDavDiagnostic {
        val code = response.code
        val bodyKind = classifyBody(response)
        return when {
            code == 401 && bodyKind == DavBodyKind.HTML -> TvWebDavDiagnostic(
                TvWebDavErrorKind.AUTH,
                "服务器返回网页登录页（HTTP 401），该地址可能不是 WebDAV 服务，" +
                    "或需要先在网页登录", code
            )
            code == 401 -> TvWebDavDiagnostic(
                TvWebDavErrorKind.AUTH, "鉴权失败（HTTP 401），请检查账号密码", code
            )
            code == 403 -> TvWebDavDiagnostic(
                TvWebDavErrorKind.AUTH,
                "服务器拒绝了目录请求（HTTP 403），请检查账号权限与路径", code
            )
            bodyKind == DavBodyKind.HTML -> TvWebDavDiagnostic(
                TvWebDavErrorKind.NOT_WEBDAV,
                "服务器返回的是网页（HTTP $code，可能是登录页），" +
                    "不是 WebDAV 目录数据，请确认地址与路径", code
            )
            bodyKind == DavBodyKind.EMPTY && code in 200..299 -> TvWebDavDiagnostic(
                TvWebDavErrorKind.EMPTY_RESPONSE,
                "服务器返回空响应（HTTP $code），未给出目录数据，请确认该地址是 WebDAV 服务",
                code
            )
            code in listOf(404) -> TvWebDavDiagnostic(
                TvWebDavErrorKind.PATH_NOT_FOUND,
                "未找到 WebDAV 目录（HTTP 404），请检查路径", code
            )
            code in listOf(405, 501) -> TvWebDavDiagnostic(
                TvWebDavErrorKind.PATH_NOT_FOUND,
                "该地址不支持 WebDAV 目录请求（HTTP $code），请确认地址与路径", code
            )
            code == 400 || code == 415 || code == 422 -> TvWebDavDiagnostic(
                TvWebDavErrorKind.SERVER,
                "服务器拒绝了目录请求（HTTP $code），请确认路径支持 WebDAV", code
            )
            code in 300..399 -> TvWebDavDiagnostic(
                TvWebDavErrorKind.REDIRECT,
                "服务器返回跳转（HTTP $code）但未给出可用目录，请检查地址", code
            )
            code in 500..599 -> TvWebDavDiagnostic(
                TvWebDavErrorKind.SERVER, "服务器内部错误（HTTP $code），请稍后重试", code
            )
            code in 200..299 -> TvWebDavDiagnostic(
                TvWebDavErrorKind.XML_PARSE,
                "服务器返回的数据不是目录列表（HTTP $code，" +
                    "响应类型 ${response.contentTypeLabel()}），请确认该地址是 WebDAV 服务",
                code
            )
            else -> TvWebDavDiagnostic(
                TvWebDavErrorKind.SERVER,
                "服务器响应异常（HTTP $code），请检查地址与路径", code
            )
        }
    }

    /**
     * 旧整轮接口保留（内部用增量扫描实现）：扫完才返回，错误文案不含地址。
     * 新调用方应改用 [scanIncremental] 拿增量批次与进度。
     */
    suspend fun scanRecursive(
        cfg: TvWebDavConfig,
        maxDepth: Int = 10,
        maxVideos: Int = Int.MAX_VALUE
    ): Pair<List<TvMediaItem>, String?> {
        val result = scanIncremental(cfg, maxDepth, maxVideos)
        val error = result.diagnostic.takeIf { it.isError }?.message
        return result.items to error
    }

    /**
     * 增量扫描：目录有限并发（默认 6），扫完一个目录回调一批条目+进度，
     * 不等整轮结束。回调在 IO 工作线程触发，调用方自行切主线程且须线程安全。
     * 协程取消真生效：取消时关闭在途 socket 并抛 CancellationException。
     * [cache] 非空时以目录 ETag/Last-Modified 复用已扫目录。
     */
    suspend fun scanIncremental(
        cfg: TvWebDavConfig,
        maxDepth: Int = 10,
        // 几万部规模：视频数量不设硬上限；maxDirs 仅作防死循环安全上限。
        maxVideos: Int = Int.MAX_VALUE,
        concurrency: Int = 4,
        maxDirs: Int = 100_000,
        cache: TvWebDavScanCache? = null,
        context: Context? = null,
        // 手动全量刷新：不读目录缓存（仍写回更新），真重扫每个目录。
        forceRefresh: Boolean = false,
        // false=流式模式：不累积 allItems、不排序，条目只经 onBatch
        // 交调用方落库，result.items 为空、foundItems 为真实计数。
        retainItems: Boolean = true,
        onBatch: ((List<TvMediaItem>, TvWebDavProgress) -> Unit)? = null
    ): TvWebDavScanResult {
        val target = cfg.normalizedTarget()
            ?: return TvWebDavScanResult(
                emptyList(),
                TvWebDavDiagnostic(
                    TvWebDavErrorKind.INVALID_ADDRESS,
                    "服务器地址不合法，请检查地址与端口"
                )
            )
        val session = DavSession(target)
        val job = currentCoroutineContext()[kotlinx.coroutines.Job]
        val cancelHandle = job?.invokeOnCompletion { cause -> if (cause is CancellationException) session.cancel() }
        try {
            val result = withContext(Dispatchers.IO) {
                scanIncrementalBlocking(
                    cfg, target, session, maxDepth, maxVideos,
                    concurrency.coerceIn(1, 8), maxDirs, cache,
                    forceRefresh, retainItems, onBatch
                )
            }
            // 整体失败或部分目录失败都留最近失败分类（诊断页/挂载状态可查）。
            val failure = result.diagnostic.takeIf { it.isError }
                ?: result.firstFailure
            if (failure != null) recordFailure(context, failure)
            return result
        } finally {
            cancelHandle?.dispose()
            session.closeActiveSockets()
        }
    }

    private suspend fun scanIncrementalBlocking(
        cfg: TvWebDavConfig,
        target: TvWebDavConfig.Target,
        session: DavSession,
        maxDepth: Int,
        maxVideos: Int,
        concurrency: Int,
        maxDirs: Int,
        cache: TvWebDavScanCache?,
        forceRefresh: Boolean,
        retainItems: Boolean,
        onBatch: ((List<TvMediaItem>, TvWebDavProgress) -> Unit)?
    ): TvWebDavScanResult = coroutineScope {
        val probe = probeRoot(session, target, fetchListing = true)
        if (probe.diagnostic.isError) {
            return@coroutineScope TvWebDavScanResult(
                emptyList(), probe.diagnostic, probe.resolvedPath
            )
        }
        val resolvedTarget = target.copy(path = probe.resolvedPath)
        // 重定向后的最终地址为根（补斜杠/https 升级/路径迁移都已落定）。
        val rootUrl = probe.resolvedUrl ?: resolvedTarget.rootUrl

        val visited = ConcurrentHashMap.newKeySet<String>()
        val scannedDirs = AtomicInteger(0)
        val failedDirs = AtomicInteger(0)
        val xmlErrors = AtomicInteger(0)
        val foundVideos = AtomicInteger(0)
        val foundItems = AtomicInteger(0)
        val truncated = java.util.concurrent.atomic.AtomicBoolean(false)
        val firstFailure = java.util.concurrent.atomic.AtomicReference<TvWebDavDiagnostic?>(null)
        val allItems = java.util.Collections.synchronizedList(mutableListOf<TvMediaItem>())
        // 父目录海报回退（v21）：季目录无海报时用剧名目录的 poster。
        // BFS 按层扫描，父层先于子层落入此表；目录缓存命中的父层
        // 不在此表（其条目已带海报），子层回退不到时保持原样。
        val folderPosterByDir = ConcurrentHashMap<String, String>()
        // 目录 PROPFIND 与 NFO/strm 拉取共用同一并发门，总并发不叠加。
        val semaphore = Semaphore(concurrency)

        fun progress(queued: Int) = TvWebDavProgress(
            scannedDirs.get(), queued, foundVideos.get(), foundItems.get()
        )

        var frontier = listOf(rootUrl to 0)
        visited.add(dedupKey(rootUrl))
        var queuedDirs = 1
        var rootResponse = probe.rootResponse

        while (frontier.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            if (foundVideos.get() >= maxVideos || scannedDirs.get() >= maxDirs) {
                truncated.set(true)
                break
            }
            val level = frontier
            frontier = emptyList()
            val nextFrontier = java.util.Collections.synchronizedList(
                mutableListOf<Pair<String, Int>>()
            )
            // 同层目录可能上万：分块创建协程，界定在途对象数（网络并发仍由 semaphore 限）。
            for (chunk in level.chunked(64)) {
            val jobs = chunk.map { (dirUrl, depth) ->
                async(Dispatchers.IO) {
                    currentCoroutineContext().ensureActive()
                    if (foundVideos.get() >= maxVideos) {
                        truncated.set(true)
                        return@async
                    }
                    val cacheKey = cache?.let {
                        cacheKeyFor(rootUrl, dirUrl, target.username, target.password)
                    }
                    val cached = if (forceRefresh) null
                        else cacheKey?.let { cache.get(it) }
                    var listingResponse: DavResponse? = null
                    var selfEtag: String? = null
                    var selfModified = 0L

                    if (depth == 0 && rootResponse != null) {
                        listingResponse = rootResponse
                        rootResponse = null
                    } else if (cached != null && (cached.etag != null || cached.lastModifiedMs > 0)) {
                        // 缓存校验：Depth:0 比对 ETag/修改时间，命中跳过全量拉取。
                        val head = semaphore.withPermit {
                            try {
                                propfind(session, dirUrl, "0")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        }
                        currentCoroutineContext().ensureActive()
                        if (head != null && isDavSuccess(head)) {
                            val parsedHead = parseDavXml(dirUrl, head.bodyText())
                            val etagMatches = cached.etag != null &&
                                parsedHead.selfEtag == cached.etag
                            val modifiedMatches = cached.etag == null &&
                                cached.lastModifiedMs > 0 &&
                                parsedHead.selfLastModifiedMs == cached.lastModifiedMs
                            if (etagMatches || modifiedMatches) {
                                scannedDirs.incrementAndGet()
                                foundVideos.addAndGet(cached.foundVideos)
                                if (cached.items.isNotEmpty()) {
                                    if (retainItems) allItems.addAll(cached.items)
                                    foundItems.addAndGet(cached.items.size)
                                    emitBatch(onBatch, cached.items, progress(queuedDirs))
                                }
                                if (depth < maxDepth) {
                                    for (child in cached.childDirUrls) {
                                        if (visited.add(dedupKey(child))) {
                                            nextFrontier.add(child to depth + 1)
                                        }
                                    }
                                }
                                return@async
                            }
                        }
                    }

                    if (listingResponse == null) {
                        val response = try {
                            semaphore.withPermit { propfind(session, dirUrl, "1") }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failedDirs.incrementAndGet()
                            firstFailure.compareAndSet(null, diagnosticFor(e))
                            return@async
                        }
                        if (!isDavSuccess(response)) {
                            failedDirs.incrementAndGet()
                            firstFailure.compareAndSet(
                                null, diagnosticForResponse(response)
                            )
                            return@async
                        }
                        listingResponse = response
                    }

                    val listing = listingResponse!!
                    // 解析以重定向后的最终目录地址为基准（相对 href/自引用判定）。
                    val parsed = parseDavXml(listing.finalUrl, listing.bodyText())
                    selfEtag = parsed.selfEtag
                    selfModified = parsed.selfLastModifiedMs
                    if (parsed.error) {
                        xmlErrors.incrementAndGet()
                        failedDirs.incrementAndGet()
                        // 明确分类呈现，绝不吞成空库假成功；旧缓存由调用方保留。
                        // 根 response 非 2xx 时用其状态分类（207 内嵌错误）。
                        firstFailure.compareAndSet(
                            null, parsed.rootError ?: diagnosticForResponse(listing)
                        )
                        return@async
                    }
                    if (parsed.failedEntryCount > 0) {
                        // 部分条目 response 非 2xx 被跳过：结果不完整，明示。
                        firstFailure.compareAndSet(
                            null,
                            TvWebDavDiagnostic(
                                TvWebDavErrorKind.SERVER,
                                "部分目录条目被服务器拒绝" +
                                    "（HTTP ${parsed.firstFailedEntryCode ?: 0}），" +
                                    "结果可能不完整",
                                parsed.firstFailedEntryCode
                            )
                        )
                    }
                    scannedDirs.incrementAndGet()

                    val folderVideos = mutableListOf<RawDavFile>()
                    var folderPoster = ""
                    var folderPosterScore = -1
                    val sameNamePosters = HashMap<String, String>()
                    var folderNfo = ""
                    val sameNameNfos = HashMap<String, String>()
                    val childDirs = mutableListOf<String>()

                    for (entry in parsed.entries) {
                        when {
                            entry.isDir -> {
                                // NAS 噪音目录剪枝：回收站/缩略图缓存
                                // 不入队，省 PROPFIND 往返（BDMV 不剪，
                                // 蓝光原盘结构可能含正片）。
                                val dirName = entry.name.trim()
                                    .trimEnd('/').lowercase()
                                if (dirName in setOf(
                                        "@eadir", "#recycle",
                                        "\$recycle.bin",
                                        "system volume information",
                                        ".trashes", "@tmp"
                                    )
                                ) {
                                    continue
                                }
                                val nextUrl = if (entry.fullUrl.endsWith("/")) {
                                    entry.fullUrl
                                } else {
                                    "${entry.fullUrl}/"
                                }
                                childDirs.add(nextUrl)
                                if (depth < maxDepth && visited.add(dedupKey(nextUrl))) {
                                    if (scannedDirs.get() + nextFrontier.size < maxDirs) {
                                        nextFrontier.add(nextUrl to depth + 1)
                                    } else {
                                        truncated.set(true)
                                    }
                                }
                            }
                            imageExtRegex.containsMatchIn(entry.name) -> {
                                val lower = entry.name.lowercase()
                                sameNamePosters[entry.name.substringBeforeLast('.').lowercase()] =
                                    entry.fullUrl
                                // 文件夹海报按名优先级选，不再「首图/
                                // 后到 poster 图」last-wins：fanart/
                                // backdrop 横图此前可盖掉真海报，
                                // 整目录共用一张错图/占位感。
                                val base = lower.substringBeforeLast('.')
                                val score = when {
                                    base in setOf(
                                        "poster", "cover", "folder",
                                        "movie-poster", "show-poster"
                                    ) -> 100
                                    base.endsWith("-poster") ||
                                        base.endsWith("_poster") -> 90
                                    lower.contains("poster") -> 80
                                    lower.contains("cover") ||
                                        lower.contains("folder") -> 70
                                    lower.contains("fanart") ||
                                        lower.contains("backdrop") ||
                                        lower.contains("thumb") ||
                                        lower.contains("banner") ||
                                        lower.contains("logo") -> 10
                                    else -> 40
                                }
                                if (score > folderPosterScore) {
                                    folderPosterScore = score
                                    folderPoster = entry.fullUrl
                                }
                            }
                            entry.name.endsWith(".nfo", true) -> {
                                val base = entry.name.substringBeforeLast('.').lowercase()
                                sameNameNfos[base] = entry.fullUrl
                                if (base in listOf("movie", "tvshow", "folder", "index") ||
                                    folderNfo.isEmpty()
                                ) {
                                    folderNfo = entry.fullUrl
                                }
                            }
                            videoExtRegex.containsMatchIn(entry.name) -> {
                                // 推广垃圾过滤（保守规则同手机端）。
                                if (!LibraryNameRules.isPromoJunkName(
                                        entry.name.substringBeforeLast('.')
                                    )
                                ) {
                                    folderVideos.add(entry)
                                }
                            }
                        }
                    }

                    if (folderPoster.isNotBlank()) {
                        folderPosterByDir[dirUrl.trimEnd('/')] = folderPoster
                    }
                    foundVideos.addAndGet(folderVideos.size)
                    val items = if (folderVideos.isEmpty()) {
                        emptyList()
                    } else {
                        // 父目录海报：逐级向上查（季目录场景）。
                        var parentPoster = ""
                        var cur = dirUrl.trimEnd('/')
                        while (parentPoster.isBlank()) {
                            val idx = cur.lastIndexOf('/')
                            if (idx <= "https://".length) break
                            cur = cur.substring(0, idx)
                            parentPoster = folderPosterByDir[cur].orEmpty()
                        }
                        buildFolderItems(
                            cfg, session, dirUrl, folderVideos,
                            folderPoster.ifBlank { parentPoster },
                            sameNamePosters, folderNfo, sameNameNfos,
                            semaphore
                        )
                    }
                    if (items.isNotEmpty()) {
                        if (retainItems) allItems.addAll(items)
                        foundItems.addAndGet(items.size)
                        emitBatch(onBatch, items, progress(queuedDirs))
                    } else {
                        emitBatch(onBatch, emptyList(), progress(queuedDirs))
                    }
                    if (cache != null && cacheKey != null) {
                        cache.put(cacheKey, TvWebDavDirCacheEntry(
                            etag = selfEtag,
                            lastModifiedMs = selfModified,
                            childDirUrls = childDirs,
                            items = items,
                            foundVideos = folderVideos.size
                        ))
                    }
                }
            }
            jobs.awaitAll()
            }
            frontier = nextFrontier.toList()
            queuedDirs = frontier.size
        }

        val sorted = if (!retainItems) emptyList() else synchronized(allItems) {
            allItems.toList().sortedByDescending { it.updatedAt }
        }
        val diagnostic = when {
            sorted.isNotEmpty() || foundItems.get() > 0 -> TvWebDavDiagnostic()
            firstFailure.get() != null -> firstFailure.get()!!
            else -> TvWebDavDiagnostic()
        }
        TvWebDavScanResult(
            items = sorted,
            diagnostic = diagnostic,
            resolvedPath = probe.resolvedPath,
            scannedDirs = scannedDirs.get(),
            failedDirs = failedDirs.get(),
            xmlErrorCount = xmlErrors.get(),
            truncatedByLimit = truncated.get(),
            firstFailure = firstFailure.get(),
            foundItems = foundItems.get()
        )
    }

    /** 增量回调保护：UI 回调异常不拖死扫描（取消异常除外）。 */
    private fun emitBatch(
        onBatch: ((List<TvMediaItem>, TvWebDavProgress) -> Unit)?,
        items: List<TvMediaItem>,
        progress: TvWebDavProgress
    ) {
        try {
            onBatch?.invoke(items, progress)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 回调方异常（含 OOM Error）与扫描本身无关，继续其余目录；
            // 已落库批次不丢，调用方靠进度/计数感知。
        }
    }

    /**
     * 目录缓存键：含凭据指纹哈希（用户名+密码），换账号/改密码后
     * 旧缓存自动失效，不串用他人目录结果；键本身不含明文凭据。
     */
    private fun cacheKeyFor(
        rootUrl: String,
        dirUrl: String,
        username: String,
        password: String
    ): String = sha256Hex(
        rootUrl + "|" + dedupKey(dirUrl) + "|" + sha256Hex(username + "\u0000" + password)
    )

    /**
     * 去重键：仅 scheme/host 小写，路径/查询保留大小写
     * （大小写敏感的服务器上 /Movies 与 /movies 是两个目录）。
     */
    /**
     * 规范路径：百分号解码、折叠 // 与 ./..、去尾斜杠。
     * 自引用判定与目录去重共用，防 /dav/./Movies、/dav//Movies、
     * /dav/%2e%2e/dav/Movies 等形态重复扫描或自引用误判。
     * 路径大小写保留（大小写敏感服务器上是不同目录）。
     */
    private fun canonicalPath(rawPath: String): String {
        val decoded = TvWebDavConfig.percentDecode(rawPath)
        val segments = mutableListOf<String>()
        for (seg in decoded.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty()) {
                    segments.removeAt(segments.lastIndex)
                }
                else -> segments.add(seg)
            }
        }
        return "/" + segments.joinToString("/")
    }

    private fun dedupKey(url: String): String {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return url
        val rest = url.substring(schemeEnd + 3)
        val authority = rest.substringBefore("/")
        val pathPart = rest.substring(authority.length)
            .substringBefore('?').substringBefore('#')
        return url.substring(0, schemeEnd).lowercase() + "://" +
            authority.lowercase() + canonicalPath(pathPart)
    }

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    // ---------- 原始 HTTP 请求（Basic + Digest、重定向、证书校验） ----------

    private class DavException(val diagnostic: TvWebDavDiagnostic) :
        Exception(diagnostic.message)

    private class DavResponse(
        val code: Int,
        val headers: Map<String, List<String>>,
        val body: ByteArray,
        val finalUrl: String,
        private val maxBodyBytes: Int = MAX_PROPFIND_BYTES
    ) {
        fun header(name: String): String? = headers[name.lowercase()]?.firstOrNull()

        fun contentType(): String = header("content-type").orEmpty()

        /** 响应类型标签（白名单形态，防服务器把任意文本塞进文案）。 */
        fun contentTypeLabel(): String {
            val raw = contentType().substringBefore(';').trim().lowercase()
            return if (raw.matches(Regex("[a-z0-9.+-]+/[a-z0-9.+-]+"))) raw else "未知"
        }

        /**
         * 解压后正文：服务器无视 Accept-Encoding 仍回 gzip/deflate 时真解压
         * （旧逻辑直接按 UTF-8 读压缩字节，XML 必解析失败）。解压设上限防膨胀。
         */
        val decodedBody: ByteArray by lazy {
            val encoding = header("content-encoding").orEmpty().lowercase()
            val stream = when {
                encoding.contains("gzip") -> runCatching {
                    GZIPInputStream(ByteArrayInputStream(body))
                }.getOrNull()
                encoding.contains("deflate") ->
                    InflaterInputStream(ByteArrayInputStream(body))
                else -> null
            } ?: return@lazy body
            runCatching {
                stream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        if (out.size() > maxBodyBytes) {
                            throw DavException(TvWebDavDiagnostic(
                                TvWebDavErrorKind.TOO_LARGE,
                                "服务器返回数据过大，已中止"
                            ))
                        }
                    }
                    out.toByteArray()
                }
            }.getOrElse { e ->
                if (e is DavException) throw e
                body
            }
        }

        /**
         * 正文文本：charset 按 Content-Type > XML 声明 > BOM > UTF-8，
         * GBK 等非 UTF-8 目录数据不再整表乱码/解析失败。
         */
        fun bodyText(): String {
            val bytes = decodedBody
            if (bytes.size >= 2 &&
                ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
                    (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))
            ) {
                return String(bytes, Charsets.UTF_16).trimStart('\uFEFF')
            }
            val declared = contentType()
                .substringAfter("charset=", "")
                .substringBefore(';').trim().trim('"')
                .takeIf { it.isNotEmpty() }
                ?.let { runCatching { charset(it) }.getOrNull() }
            if (declared != null) {
                return String(bytes, declared).trimStart('\uFEFF')
            }
            val head = String(
                bytes.copyOf(minOf(bytes.size, 256)), Charsets.ISO_8859_1
            )
            val xmlCharset = Regex(
                "encoding\\s*=\\s*[\"']([A-Za-z0-9._-]+)[\"']",
                RegexOption.IGNORE_CASE
            ).find(head)?.groupValues?.get(1)
                ?.let { runCatching { charset(it) }.getOrNull() }
            return String(bytes, xmlCharset ?: Charsets.UTF_8).trimStart('\uFEFF')
        }
    }

    /**
     * 一次扫描/测试的会话状态：凭据只发给原始主机（重定向跨主机不带），
     * Digest 挑战缓存复用，在途 socket 登记以便取消时立即关闭。
     */
    private class DavSession(val target: TvWebDavConfig.Target) {
        private val credentialUri: URI? = runCatching { URI(target.origin) }.getOrNull()
        val credentialHost: String =
            credentialUri?.host.orEmpty().removeSurrounding("[", "]")
        private val credentialScheme: String =
            credentialUri?.scheme.orEmpty().lowercase()
        private val credentialPort: Int = credentialUri?.let {
            if (it.port > 0) it.port else if (credentialScheme == "https") 443 else 80
        } ?: -1
        val activeSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
        @Volatile var digestChallenge: DigestChallenge? = null
        /** 已验证可用的 PROPFIND 请求体形态（降级重试后记住，后续目录直用）。 */
        @Volatile var propVariant: Int = 0
        /** 全形态降级仍失败过：本会话不再逐目录重复降级扫射。 */
        @Volatile var propSweepFailed: Boolean = false
        @Volatile var cancelled: Boolean = false
            private set
        // nc 按 nonce 分别计数（RFC 7616）：换 nonce 从 1 重新计，
        // 全局计数会让新 nonce 的首请求 nc 不为 1，部分服务器拒绝。
        private val ncByNonce = ConcurrentHashMap<String, AtomicInteger>()

        fun nextNc(nonce: String): Int {
            val fresh = AtomicInteger(0)
            val counter = ncByNonce.putIfAbsent(nonce, fresh) ?: fresh
            return counter.incrementAndGet()
        }

        /**
         * 凭据放行校验：scheme+host+有效端口全一致才带凭据；
         * https→http 降级、跨主机、跨端口一律剥离（重定向逐跳复检）。
         */
        fun isCredentialOrigin(uri: URI): Boolean {
            val scheme = uri.scheme.orEmpty().lowercase()
            val host = uri.host.orEmpty().removeSurrounding("[", "]")
            if (!host.equals(credentialHost, true) || credentialHost.isEmpty()) {
                return false
            }
            // http->https 同主机升级（NAS 强制 HTTPS 跳转）保留凭据：
            // 旧逻辑 scheme 必须全等，升级跳转后凭据被剥离 -> 401/登录页。
            // https->http 降级、跨主机一律剥离，防凭据泄漏。
            if (credentialScheme == "http" && scheme == "https") return true
            if (scheme != credentialScheme) return false
            val port = if (uri.port > 0) uri.port
            else if (scheme == "https") 443 else 80
            return port == credentialPort
        }

        /** verifyCert=false 时的 trust-all 工厂（跳过链校验，主机名校验在调用处关闭）。 */
        val trustAllSocketFactory: SSLSocketFactory by lazy {
            val trustAll = arrayOf<TrustManager>(
                object : X509TrustManager {
                    override fun checkClientTrusted(
                        chain: Array<out X509Certificate>?, authType: String?
                    ) = Unit
                    override fun checkServerTrusted(
                        chain: Array<out X509Certificate>?, authType: String?
                    ) = Unit
                    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
                }
            )
            SSLContext.getInstance("TLS").apply {
                init(null, trustAll, SecureRandom())
            }.socketFactory
        }

        /** 取消：置标记（后续请求立即抛取消）并关闭在途 socket。 */
        fun cancel() {
            cancelled = true
            closeActiveSockets()
        }

        fun closeActiveSockets() {
            for (socket in activeSockets) runCatching { socket.close() }
            activeSockets.clear()
        }
    }

    private data class DigestChallenge(
        val realm: String,
        val nonce: String,
        val qop: String?,
        val algorithm: String,
        val opaque: String?,
        val stale: Boolean = false,
        val userHash: Boolean = false
    )

    private fun diagnosticFor(e: Exception): TvWebDavDiagnostic = when (e) {
        is DavException -> e.diagnostic
        is SSLHandshakeException -> TvWebDavDiagnostic(
            TvWebDavErrorKind.CERTIFICATE,
            "证书校验失败，请检查服务器证书或改用 http 地址"
        )
        is SocketTimeoutException -> TvWebDavDiagnostic(
            TvWebDavErrorKind.TIMEOUT, "连接超时，请检查网络与服务器状态"
        )
        is UnknownHostException -> TvWebDavDiagnostic(
            TvWebDavErrorKind.NETWORK, "无法解析服务器地址，请检查地址与网络"
        )
        is ConnectException -> TvWebDavDiagnostic(
            TvWebDavErrorKind.NETWORK, "无法连接服务器，请检查地址、端口与网络"
        )
        else -> TvWebDavDiagnostic(
            TvWebDavErrorKind.NETWORK, "连接失败，请检查网络与地址"
        )
    }

    /**
     * PROPFIND 请求体形态降级：完整 prop -> 简化 prop -> allprop -> 空体 ->
     * text/xml 完整 prop。部分 NAS/AList/绿联/飞牛实现拒绝不认识的 prop
     * 或 application/xml（400/403/415/422），旧逻辑单形态失败即整库为空。
     * 成功形态记入会话，后续目录直用；全形态失败只扫射一次。
     */
    private fun propfind(session: DavSession, url: String, depth: String): DavResponse {
        val variants: List<Pair<String?, String?>> = listOf(
            // (请求体, Content-Type)；null 体 = 不带请求体
            ("<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<propfind xmlns=\"DAV:\"><prop><displayname/><resourcetype/>" +
                "<getlastmodified/><getetag/><getcontentlength/></prop></propfind>") to
                "application/xml; charset=utf-8",
            ("<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<propfind xmlns=\"DAV:\"><prop><displayname/>" +
                "<resourcetype/></prop></propfind>") to
                "application/xml; charset=utf-8",
            ("<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<propfind xmlns=\"DAV:\"><allprop/></propfind>") to
                "application/xml; charset=utf-8",
            null to null,
            ("<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<propfind xmlns=\"DAV:\"><prop><displayname/><resourcetype/>" +
                "<getlastmodified/><getetag/><getcontentlength/></prop></propfind>") to
                "text/xml; charset=utf-8"
        )
        fun attempt(variant: Int): DavResponse {
            val (bodyText, contentType) = variants[variant]
            val headers = mutableMapOf("Depth" to depth)
            if (contentType != null) headers["Content-Type"] = contentType
            return rawRequest(
                session, "PROPFIND", url,
                extraHeaders = headers,
                body = bodyText?.toByteArray(Charsets.UTF_8),
                maxBodyBytes = MAX_PROPFIND_BYTES
            )
        }
        val startVariant = session.propVariant.coerceIn(0, variants.lastIndex)
        val first = attempt(startVariant)
        if (isDavSuccess(first) || session.propSweepFailed) return first
        val retryable = first.code in listOf(400, 403, 415, 422, 501) ||
            (first.code == 405) ||
            (first.code in 200..299 && classifyBody(first) == DavBodyKind.HTML)
        if (!retryable) return first
        // 405 多为路径不支持 DAV，只试空体形态；其余依次降级。
        val order = if (first.code == 405) {
            listOf(3)
        } else {
            (0..variants.lastIndex).filter { it != startVariant }
        }
        var last = first
        for (variant in order) {
            if (session.cancelled) throw CancellationException("cancelled")
            val response = attempt(variant)
            if (isDavSuccess(response)) {
                session.propVariant = variant
                return response
            }
            last = response
            // 鉴权失败换形态无意义，立即停（避免触发账号锁定计数）。
            if (response.code == 401) break
        }
        session.propSweepFailed = true
        // 返回首个响应（分类以原始形态为准，不被降级形态的怪响应误导）。
        return if (last.code == 401) last else first
    }

    private fun fetchBytes(
        session: DavSession,
        url: String,
        maxBodyBytes: Int,
        extraHeaders: Map<String, String> = emptyMap()
    ): ByteArray? {
        if (session.cancelled) throw CancellationException("cancelled")
        val response = try {
            rawRequest(session, "GET", url, extraHeaders, null, maxBodyBytes)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 取消关 socket 引发的 IO 异常不得吞成 null 后继续发新请求。
            if (session.cancelled) throw CancellationException("cancelled")
            return null
        }
        if (session.cancelled) throw CancellationException("cancelled")
        return if (response.code in 200..299) response.decodedBody else null
    }

    /** 文本拉取（NFO/strm）：按响应 charset 解码，不再写死 UTF-8。 */
    private fun fetchText(
        session: DavSession,
        url: String,
        maxBodyBytes: Int
    ): String? {
        if (session.cancelled) throw CancellationException("cancelled")
        val response = try {
            rawRequest(session, "GET", url, emptyMap(), null, maxBodyBytes)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (session.cancelled) throw CancellationException("cancelled")
            return null
        }
        return if (response.code in 200..299) response.bodyText() else null
    }

    /** 取消可中断的退避睡眠（100ms 切片查取消标记）。 */
    private fun sleepCancellable(session: DavSession, ms: Long) {
        var remainingMs = ms
        while (remainingMs > 0) {
            if (session.cancelled) throw CancellationException("cancelled")
            val slice = minOf(remainingMs, 100L)
            Thread.sleep(slice)
            remainingMs -= slice
        }
    }

    /**
     * 原始请求：手动重定向（逐跳校验 scheme、跨主机剥离凭据）、401 Digest
     * 挑战应答（MD5/SHA-256、qop=auth）、HTTPS 主机名校验、响应体上限、
     * 单请求连接/读超时、瞬时 IO 错误有限重试。异常统一转安全诊断
     * （不含地址/账号）。
     */
    private fun rawRequest(
        session: DavSession,
        method: String,
        startUrl: String,
        extraHeaders: Map<String, String>,
        body: ByteArray?,
        maxBodyBytes: Int
    ): DavResponse {
        var url = startUrl
        var redirects = 0
        var digestAttempts = 0
        var rateLimitRetried = false
        var transientRetries = 0
        var ioRetries = 0
        val visitedUrls = mutableSetOf<String>()
        while (true) {
            if (session.cancelled) throw CancellationException("cancelled")
            if (!PlaybackUrlSafety.isHttpUrl(url)) {
                throw DavException(TvWebDavDiagnostic(
                    TvWebDavErrorKind.REDIRECT, "服务器重定向到不合法地址，已中止"
                ))
            }
            val response = try {
                rawRequestOnce(session, method, url, extraHeaders, body, maxBodyBytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: DavException) {
                if (session.cancelled) throw CancellationException("cancelled")
                throw e
            } catch (e: Exception) {
                if (session.cancelled) throw CancellationException("cancelled")
                // 瞬时 IO 错误重试（PROPFIND/GET 均幂等）：旧逻辑只
                // 重试 HTTP 408/5xx/429，SocketTimeout/连接重置一次
                // 即判目录失败——慢 NAS/云盘整轮扫描超时主因。
                // 超时重试 1 次（已等满读超时，防慢目录拖死整轮），
                // 连接类重试 2 次指数退避；证书/地址错误不重试。
                val diagnostic = diagnosticFor(e)
                val maxIoRetries = when (diagnostic.kind) {
                    TvWebDavErrorKind.TIMEOUT -> 1
                    TvWebDavErrorKind.NETWORK -> 2
                    else -> 0
                }
                if (ioRetries >= maxIoRetries) {
                    throw DavException(diagnostic)
                }
                ioRetries++
                sleepCancellable(session, 500L shl (ioRetries - 1))
                continue
            }
            // 301/302/307/308 及 303（DAV 规范化跳转保持原方法）手动跟随，
            // 逐跳在 rawRequestOnce 内复检凭据放行（跨主机/降级剥离）。
            if (response.code in listOf(301, 302, 303, 307, 308)) {
                val location = response.header("location")?.trim().orEmpty()
                if (location.isEmpty()) {
                    throw DavException(TvWebDavDiagnostic(
                        TvWebDavErrorKind.REDIRECT,
                        "服务器返回跳转（HTTP ${response.code}）但未给出目标地址，已中止",
                        response.code
                    ))
                }
                if (redirects >= MAX_REDIRECTS) {
                    throw DavException(TvWebDavDiagnostic(
                        TvWebDavErrorKind.REDIRECT,
                        "服务器重定向次数过多（HTTP ${response.code}），已中止",
                        response.code
                    ))
                }
                val next = resolveRedirect(url, location)
                if (!visitedUrls.add(dedupKey(next))) {
                    throw DavException(TvWebDavDiagnostic(
                        TvWebDavErrorKind.REDIRECT,
                        "服务器重定向形成循环，已中止", response.code
                    ))
                }
                url = next
                redirects++
                continue
            }
            // 429 退避重试一次（Retry-After 封顶 5 秒，取消可中断）。
            if (response.code == 429 && !rateLimitRetried) {
                rateLimitRetried = true
                val retryAfterSec = response.header("retry-after")
                    ?.trim()?.toLongOrNull()
                sleepCancellable(
                    session,
                    if (retryAfterSec != null && retryAfterSec > 0) {
                        minOf(retryAfterSec, 5L) * 1000L
                    } else {
                        1000L
                    }
                )
                continue
            }
            // 408/5xx 瞬时错误重试最多 2 次指数退避（取消可中断）；
            // 4xx 其余不重试，避免放大鉴权/路径错误。
            if ((response.code == 408 || response.code in 500..599) &&
                transientRetries < 2
            ) {
                transientRetries++
                sleepCancellable(session, 500L shl (transientRetries - 1))
                continue
            }
            if (response.code == 401 && digestAttempts < 2 &&
                session.target.username.isNotBlank()
            ) {
                val challenge = parseDigestChallenge(
                    response.headers["www-authenticate"].orEmpty()
                )
                // 首次挑战直接应答；再次 401 仅当 stale=true 或 nonce 已更换
                // 才重试（旧逻辑只重试一次，nonce 过期即误报鉴权失败）。
                val previous = session.digestChallenge
                val retryable = challenge != null &&
                    (digestAttempts == 0 || challenge.stale ||
                        challenge.nonce != previous?.nonce)
                if (retryable) {
                    session.digestChallenge = challenge
                    digestAttempts++
                    continue
                }
            }
            return response
        }
    }

    private fun resolveRedirect(currentUrl: String, location: String): String {
        // Location 可含中文/空格未编码字符；片段不发给服务器。
        val encoded = encodeHrefUnsafe(location.substringBefore('#'))
        val resolved = runCatching {
            URI(currentUrl).resolve(encoded).toASCIIString()
        }.getOrNull() ?: throw DavException(TvWebDavDiagnostic(
            TvWebDavErrorKind.REDIRECT, "服务器重定向地址不合法，已中止"
        ))
        if (!PlaybackUrlSafety.isHttpUrl(resolved)) {
            throw DavException(TvWebDavDiagnostic(
                TvWebDavErrorKind.REDIRECT, "服务器重定向到不合法地址，已中止"
            ))
        }
        return resolved
    }

    private fun rawRequestOnce(
        session: DavSession,
        method: String,
        url: String,
        extraHeaders: Map<String, String>,
        body: ByteArray?,
        maxBodyBytes: Int
    ): DavResponse {
        val uri = URI(url)
        val isHttps = uri.scheme.equals("https", true)
        val host = uri.host?.removeSurrounding("[", "]")
            ?: throw DavException(TvWebDavDiagnostic(
                TvWebDavErrorKind.INVALID_ADDRESS, "服务器地址不合法，请检查地址与端口"
            ))
        val port = if (uri.port > 0) uri.port else if (isHttps) 443 else 80
        val rawPath = (uri.rawPath?.ifEmpty { "/" } ?: "/") +
            (uri.rawQuery?.let { "?$it" } ?: "")

        val socket: Socket = if (isHttps) {
            // verifyCert=false（用户显式关闭）：trust-all 跳过证书链校验。
            if (session.target.verifyCert) {
                SSLSocketFactory.getDefault().createSocket()
            } else {
                session.trustAllSocketFactory.createSocket()
            }
        } else {
            Socket()
        }
        session.activeSockets.add(socket)
        try {
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = if (method == "PROPFIND") {
                PROPFIND_READ_TIMEOUT_MS
            } else {
                READ_TIMEOUT_MS
            }
            if (socket is SSLSocket) {
                // 主机名校验 + SNI：裸 SSLSocket 默认不校验主机名，必须显式开启；
                // verifyCert=false 时同时跳过主机名校验（文案已提示中间人风险）。
                val params = SSLParameters().apply {
                    if (session.target.verifyCert) {
                        endpointIdentificationAlgorithm = "HTTPS"
                    }
                    if (!host.contains(':')) {
                        runCatching { serverNames = listOf(SNIHostName(host)) }
                    }
                }
                socket.sslParameters = params
                socket.startHandshake()
            }
            val hostForHeader = if (host.contains(':')) "[$host]" else host
            val hostHeader = if ((isHttps && port == 443) || (!isHttps && port == 80)) {
                hostForHeader
            } else {
                "$hostForHeader:$port"
            }
            val req = StringBuilder()
                .append(method).append(' ').append(rawPath).append(" HTTP/1.1\r\n")
                .append("Host: ").append(hostHeader).append("\r\n")
                .append("User-Agent: BuluskyTV-AndroidTV/1.0\r\n")
                // 明确声明要 XML 目录数据与可解压编码，避免服务器内容协商
                // 回网页版目录页；gzip/deflate 在 DavResponse 真解压。
                .append(
                    if (method == "PROPFIND") {
                        "Accept: application/xml, text/xml;q=0.9, */*;q=0.1\r\n"
                    } else {
                        "Accept: */*\r\n"
                    }
                )
                .append("Accept-Encoding: gzip, deflate\r\n")
                .append("Connection: close\r\n")
            // 凭据放行：scheme/host/端口全一致才带；跨主机/跨端口/https→http
            // 降级重定向逐跳剥离 caller Authorization 与会话凭据。
            val credentialOrigin = session.isCredentialOrigin(uri)
            val callerAuth = extraHeaders.entries
                .firstOrNull { it.key.equals("Authorization", true) }?.value
                ?.takeIf { credentialOrigin }
            // 401 Digest 挑战后让位 digestAuthorization，不再重发 caller Basic。
            val digestPreferred = session.digestChallenge != null &&
                session.target.username.isNotBlank() &&
                (callerAuth == null ||
                    callerAuth.startsWith("Basic ", true) ||
                    callerAuth.startsWith("Digest ", true))
            val authHeader = when {
                !credentialOrigin -> null
                digestPreferred -> authorizationHeader(session, method, rawPath, body)
                callerAuth != null -> callerAuth
                else -> authorizationHeader(session, method, rawPath, body)
            }
            if (!authHeader.isNullOrBlank() &&
                PlaybackUrlSafety.isSafeHeaderValue(authHeader)
            ) {
                req.append("Authorization: ").append(authHeader).append("\r\n")
            }
            for ((name, value) in extraHeaders) {
                if (name.equals("Authorization", true)) continue
                // 其他凭据型头同样受 origin 校验，跨源剥离
                // （Authorization/X-Emby-Token/Cookie 等共享敏感头集合）。
                if (!credentialOrigin &&
                    PlaybackUrlSafety.isSensitiveHeader(name)
                ) continue
                if (!PlaybackUrlSafety.isSafeHeaderName(name) ||
                    !PlaybackUrlSafety.isSafeHeaderValue(value)
                ) continue
                req.append(name).append(": ").append(value).append("\r\n")
            }
            if (body != null) {
                req.append("Content-Length: ").append(body.size).append("\r\n")
            }
            req.append("\r\n")

            val out = socket.getOutputStream()
            out.write(req.toString().toByteArray(Charsets.UTF_8))
            if (body != null) out.write(body)
            out.flush()

            val input = BufferedInputStream(socket.getInputStream())
            var code: Int
            var headers: MutableMap<String, MutableList<String>>
            // 跳过 100-199 中间响应（如 100 Continue/103 Early Hints），
            // 旧逻辑把中间响应当最终响应，正文为空误报无法解析。
            while (true) {
                val statusLine = readAsciiLine(input)
                    ?: throw DavException(TvWebDavDiagnostic(
                        TvWebDavErrorKind.NETWORK, "服务器未返回响应，请检查地址与端口"
                    ))
                code = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: 0
                headers = mutableMapOf()
                var headerBytes = 0
                var lastHeaderName: String? = null
                while (true) {
                    val line = readAsciiLine(input) ?: break
                    if (line.isEmpty()) break
                    headerBytes += line.length
                    if (headerBytes > 64 * 1024) {
                        throw DavException(TvWebDavDiagnostic(
                            TvWebDavErrorKind.TOO_LARGE, "服务器响应头过大，已中止"
                        ))
                    }
                    // 折行（以空白开头的续行）并入上一头值。
                    if ((line[0] == ' ' || line[0] == '\t') && lastHeaderName != null) {
                        val values = headers[lastHeaderName]
                        if (!values.isNullOrEmpty()) {
                            values[values.lastIndex] =
                                values[values.lastIndex] + " " + line.trim()
                        }
                        continue
                    }
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        val name = line.substring(0, idx).trim().lowercase()
                        headers.getOrPut(name) { mutableListOf() }
                            .add(line.substring(idx + 1).trim())
                        lastHeaderName = name
                    }
                }
                if (code !in 100..199 || code == 101) break
            }
            val responseBody = readResponseBody(input, code, headers, maxBodyBytes)
            return DavResponse(code, headers, responseBody, url, maxBodyBytes)
        } finally {
            session.activeSockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun readResponseBody(
        input: BufferedInputStream,
        code: Int,
        headers: Map<String, List<String>>,
        maxBodyBytes: Int
    ): ByteArray {
        if (code == 204 || code == 304 || code in 100..199) return ByteArray(0)
        val transferEncoding = headers["transfer-encoding"]?.joinToString(",").orEmpty()
        if (transferEncoding.contains("chunked", true)) {
            val out = ByteArrayOutputStream()
            while (true) {
                val sizeLine = readAsciiLine(input) ?: break
                val size = sizeLine.substringBefore(";").trim().toIntOrNull(16)
                    ?: throw DavException(TvWebDavDiagnostic(
                        TvWebDavErrorKind.XML_PARSE, "服务器响应数据不完整"
                    ))
                if (size == 0) {
                    // 消费 trailer 直到空行。
                    while (true) {
                        val trailer = readAsciiLine(input) ?: break
                        if (trailer.isEmpty()) break
                    }
                    break
                }
                if (out.size() + size > maxBodyBytes) {
                    throw DavException(TvWebDavDiagnostic(
                        TvWebDavErrorKind.TOO_LARGE, "服务器返回数据过大，已中止"
                    ))
                }
                out.write(readExact(input, size))
                // chunk 后 CRLF
                val first = input.read()
                if (first == '\r'.code) input.read()
            }
            return out.toByteArray()
        }
        val contentLength = headers["content-length"]?.firstOrNull()?.toLongOrNull()
        if (contentLength != null) {
            if (contentLength > maxBodyBytes) {
                throw DavException(TvWebDavDiagnostic(
                    TvWebDavErrorKind.TOO_LARGE, "服务器返回数据过大，已中止"
                ))
            }
            return readExact(input, contentLength.toInt())
        }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
            if (out.size() > maxBodyBytes) {
                throw DavException(TvWebDavDiagnostic(
                    TvWebDavErrorKind.TOO_LARGE, "服务器返回数据过大，已中止"
                ))
            }
        }
        return out.toByteArray()
    }

    private fun readExact(input: BufferedInputStream, count: Int): ByteArray {
        val bytes = ByteArray(count)
        var total = 0
        while (total < count) {
            val read = input.read(bytes, total, count - total)
            if (read < 0) {
                throw DavException(TvWebDavDiagnostic(
                    TvWebDavErrorKind.NETWORK, "服务器响应中断，请重试"
                ))
            }
            total += read
        }
        return bytes
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buffer.size() == 0) null
                else String(buffer.toByteArray(), Charsets.ISO_8859_1).trimEnd('\r')
            }
            if (b == '\n'.code) break
            buffer.write(b)
            if (buffer.size() > 16 * 1024) {
                throw DavException(TvWebDavDiagnostic(
                    TvWebDavErrorKind.TOO_LARGE, "服务器响应头过大，已中止"
                ))
            }
        }
        return String(buffer.toByteArray(), Charsets.ISO_8859_1).trimEnd('\r')
    }

    // ---------- Digest 认证（RFC 7616，MD5/SHA-256，qop=auth） ----------

    private fun authorizationHeader(
        session: DavSession,
        method: String,
        rawPath: String,
        body: ByteArray? = null
    ): String? {
        val user = session.target.username
        if (user.isBlank()) return null
        val challenge = session.digestChallenge
        if (challenge != null) {
            return digestAuthorization(session, challenge, method, rawPath, body)
        }
        val token = Base64.encodeToString(
            "$user:${session.target.password}".toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP
        )
        return "Basic $token"
    }

    private fun parseDigestChallenge(headerValues: List<String>): DigestChallenge? {
        for (value in headerValues) {
            // 代理可能把 Basic 与 Digest 合并进同一头值：定位 Digest 段再解析，
            // 旧逻辑要求整值以 Digest 开头，合并形态直接放弃鉴权。
            val digestIdx = Regex("(?i)(^|,)\\s*Digest\\s+").find(value)
                ?.range?.last ?: continue
            val params = mutableMapOf<String, String>()
            val regex = Regex("""(\w+)\s*=\s*(?:"([^"]*)"|([^,]+))""")
            for (match in regex.findAll(value.substring(digestIdx))) {
                params[match.groupValues[1].lowercase()] =
                    (match.groupValues[2].ifEmpty { match.groupValues[3] }).trim()
            }
            val realm = params["realm"].orEmpty()
            val nonce = params["nonce"].orEmpty()
            if (nonce.isEmpty()) continue
            val qopRaw = params["qop"]?.lowercase()
            val qopOptions = qopRaw?.split(',')?.map { it.trim() }.orEmpty()
            val qop = when {
                qopRaw == null -> null
                qopOptions.contains("auth") -> "auth"
                qopOptions.contains("auth-int") -> "auth-int"
                else -> continue
            }
            val algorithm = params["algorithm"]?.trim()?.trim('"')
                .orEmpty().ifEmpty { "MD5" }
            if (algorithm.lowercase() !in listOf(
                    "md5", "md5-sess", "sha-256", "sha-256-sess",
                    "sha-512-256", "sha-512-256-sess"
                )
            ) {
                continue
            }
            return DigestChallenge(
                realm, nonce, qop, algorithm, params["opaque"],
                stale = params["stale"]?.equals("true", true) == true,
                userHash = params["userhash"]?.equals("true", true) == true
            )
        }
        return null
    }

    private fun digestAuthorization(
        session: DavSession,
        challenge: DigestChallenge,
        method: String,
        rawPath: String,
        body: ByteArray? = null
    ): String {
        val user = session.target.username
        val password = session.target.password
        val algorithm = challenge.algorithm
        val isSess = algorithm.lowercase().endsWith("-sess")
        val hashName = when {
            algorithm.lowercase().startsWith("sha-512-256") -> "SHA-512/256"
            algorithm.lowercase().startsWith("sha-256") -> "SHA-256"
            else -> "MD5"
        }
        fun hash(value: String): String =
            MessageDigest.getInstance(hashName)
                .digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        fun hashBytes(bytes: ByteArray): String =
            MessageDigest.getInstance(hashName).digest(bytes)
                .joinToString("") { "%02x".format(it) }
        val cnonceBytes = ByteArray(8)
        SecureRandom().nextBytes(cnonceBytes)
        val cnonce = cnonceBytes.joinToString("") { "%02x".format(it) }
        var ha1 = hash("$user:${challenge.realm}:$password")
        if (isSess) ha1 = hash("$ha1:${challenge.nonce}:$cnonce")
        val ha2 = if (challenge.qop == "auth-int") {
            hash("$method:$rawPath:${hashBytes(body ?: ByteArray(0))}")
        } else {
            hash("$method:$rawPath")
        }
        val nc = "%08x".format(session.nextNc(challenge.nonce))
        val response = if (challenge.qop != null) {
            hash("$ha1:${challenge.nonce}:$nc:$cnonce:${challenge.qop}:$ha2")
        } else {
            hash("$ha1:${challenge.nonce}:$ha2")
        }
        val usernameValue = if (challenge.userHash) {
            hash("$user:${challenge.realm}")
        } else {
            user
        }
        return buildString {
            append("Digest username=\"").append(escapeDigestValue(usernameValue)).append('"')
            if (challenge.userHash) append(", userhash=true")
            append(", realm=\"").append(escapeDigestValue(challenge.realm)).append('"')
            append(", nonce=\"").append(escapeDigestValue(challenge.nonce)).append('"')
            append(", uri=\"").append(escapeDigestValue(rawPath)).append('"')
            append(", algorithm=").append(algorithm)
            append(", response=\"").append(response).append('"')
            if (challenge.qop != null) {
                append(", qop=").append(challenge.qop)
                append(", nc=").append(nc)
                append(", cnonce=\"").append(cnonce).append('"')
            }
            if (!challenge.opaque.isNullOrEmpty()) {
                append(", opaque=\"").append(escapeDigestValue(challenge.opaque)).append('"')
            }
        }
    }

    private fun escapeDigestValue(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    // ---------- 目录 XML 解析 ----------

    private data class RawDavFile(
        val name: String,
        val fullUrl: String,
        val isDir: Boolean,
        val updatedAt: Long,
        val etag: String? = null
    )

    private data class DavParseResult(
        val entries: List<RawDavFile>,
        val selfEtag: String?,
        val selfLastModifiedMs: Long,
        val error: Boolean,
        /** 根 response 内嵌非 2xx 状态的分类（207 里藏错误时）。 */
        val rootError: TvWebDavDiagnostic? = null,
        /** 被跳过的非 2xx 条目数与首个状态码（结果不完整明示）。 */
        val failedEntryCount: Int = 0,
        val firstFailedEntryCode: Int? = null
    )

    /**
     * 解析 multistatus：按 local-name 大小写不敏感匹配（无前缀/任意前缀/
     * 大写标签/CDATA 均可），忽略未知元素。DOM 解析失败（DOCTYPE、裸 &、
     * 前置警告文本等服务器怪形态）时走容错文本兜底提取，仍无条目才判
     * error 计入诊断，绝不静默变空目录。外部实体保持关闭防 XXE。
     */
    private fun parseDavXml(dirUrl: String, xml: String): DavParseResult {
        // 流式 XmlPullParser（Android 内置，非 StAX/DOM）：大目录不建
        // 整棵 DOM 树，内存随单条 response 而非整包。怪 XML 失败走容错兜底。
        val pullResult = runCatching { parseDavXmlPull(dirUrl, xml) }.getOrNull()
        if (pullResult != null && !pullResult.error) return pullResult
        val fallback = parseDavXmlTolerant(dirUrl, xml)
        if (!fallback.error) return fallback
        return pullResult ?: fallback
    }

    private data class DavEntryRaw(
        val href: String,
        val displayName: String,
        val isCollection: Boolean,
        val etag: String?,
        val modifiedMs: Long,
        val statusCode: Int? = null
    )

    private fun statusCodeOf(statusText: String): Int? =
        Regex("HTTP/\\d+(?:\\.\\d+)?\\s+(\\d{3})")
            .find(statusText)?.groupValues?.get(1)?.toIntOrNull()

    private fun diagnosticForEmbeddedStatus(code: Int): TvWebDavDiagnostic =
        when {
            code == 401 || code == 403 -> TvWebDavDiagnostic(
                TvWebDavErrorKind.AUTH,
                "鉴权失败（HTTP $code），请检查账号密码与权限", code)
            code == 404 -> TvWebDavDiagnostic(
                TvWebDavErrorKind.PATH_NOT_FOUND,
                "未找到 WebDAV 目录（HTTP 404），请检查路径", code)
            code == 429 -> TvWebDavDiagnostic(
                TvWebDavErrorKind.SERVER,
                "请求过于频繁（HTTP 429），请稍后重试", code)
            code in 500..599 -> TvWebDavDiagnostic(
                TvWebDavErrorKind.SERVER,
                "服务器内部错误（HTTP $code），请稍后重试", code)
            else -> TvWebDavDiagnostic(
                TvWebDavErrorKind.SERVER,
                "服务器拒绝了目录请求（HTTP $code），请检查路径与权限", code)
        }

    private fun parseDavXmlPull(dirUrl: String, xml: String): DavParseResult {
        val startIdx = xml.indexOf('<')
        if (startIdx < 0) return DavParseResult(emptyList(), null, 0L, error = true)
        // DOCTYPE 外部实体风险：含 ENTITY 声明直接判失败走容错文本提取，
        // XmlPullParser 本身不加载外部实体，双保险。
        val cleaned = xml.substring(startIdx)
        if (cleaned.contains("<!ENTITY", ignoreCase = true)) {
            return DavParseResult(emptyList(), null, 0L, error = true)
        }
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(cleaned.reader())
        fun local(name: String?) =
            name.orEmpty().substringAfter(':').lowercase()
        var sawRoot = false
        val raws = mutableListOf<DavEntryRaw>()
        var inResponse = false
        var depth = 0
        var responseDepth = -1
        var href = ""; var display = ""; var etag: String? = null
        var modified = 0L; var collection = false; var contentType = ""
        var directStatus: Int? = null
        val propstatCodes = mutableListOf<Int>()
        var capture: String? = null
        var captureDepth = -1
        val text = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    depth++
                    val tag = local(parser.name)
                    if (!sawRoot) {
                        if (tag != "multistatus") {
                            return DavParseResult(emptyList(), null, 0L, error = true)
                        }
                        sawRoot = true
                    }
                    when {
                        tag == "response" && !inResponse -> {
                            inResponse = true; responseDepth = depth
                            href = ""; display = ""; etag = null; modified = 0L
                            collection = false; contentType = ""
                            directStatus = null; propstatCodes.clear()
                        }
                        inResponse && tag == "collection" -> collection = true
                        inResponse && tag in setOf(
                            "href", "displayname", "getetag",
                            "getlastmodified", "getcontenttype", "status"
                        ) -> {
                            capture = tag; captureDepth = depth
                            text.setLength(0)
                        }
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    if (capture != null) text.append(parser.text.orEmpty())
                }
                XmlPullParser.END_TAG -> {
                    val tag = local(parser.name)
                    if (capture != null && tag == capture && depth == captureDepth) {
                        val value = text.toString().trim()
                        when (capture) {
                            "href" -> if (href.isEmpty()) href = value
                            "displayname" -> if (display.isEmpty()) display = value
                            "getetag" -> if (etag == null) etag = value.ifEmpty { null }
                            "getlastmodified" ->
                                if (modified == 0L) modified =
                                    parseDavModified(value) ?: 0L
                            "getcontenttype" -> contentType = value
                            "status" -> statusCodeOf(value)?.let { code ->
                                // response 直接子 status 优先于 propstat 内。
                                if (depth == responseDepth + 1) {
                                    if (directStatus == null) directStatus = code
                                } else propstatCodes.add(code)
                            }
                        }
                        capture = null
                    }
                    if (inResponse && tag == "response" && depth == responseDepth) {
                        val statusCode = directStatus ?: when {
                            propstatCodes.isEmpty() -> null
                            propstatCodes.any { it in 200..299 } -> null
                            else -> propstatCodes.first()
                        }
                        raws.add(DavEntryRaw(
                            href, display,
                            collection || contentType.contains(
                                "httpd/unix-directory", true),
                            etag, modified, statusCode))
                        inResponse = false
                    }
                    depth--
                }
            }
            event = parser.next()
        }
        if (!sawRoot || raws.isEmpty()) {
            return DavParseResult(emptyList(), null, 0L, error = true)
        }
        return buildDavParseResult(dirUrl, raws)
    }

    /**
     * 容错兜底：DOM 拒绝的怪 XML（裸 &、未闭合实体、前置文本）按
     * response 块正则提取 href/displayname/resourcetype/etag/时间，
     * CDATA 与实体真解码。提取不到任何 response 才判 error。
     */
    private fun parseDavXmlTolerant(dirUrl: String, xml: String): DavParseResult {
        // 容错兜底同样要求 multistatus 根标签存在，不认网页冒充。
        if (!Regex(
                "<(?:[A-Za-z0-9_-]+:)?multistatus(?:\\s[^>]*)?>",
                RegexOption.IGNORE_CASE
            ).containsMatchIn(xml)
        ) {
            return DavParseResult(emptyList(), null, 0L, error = true)
        }
        val responseRegex = Regex(
            "<(?:[A-Za-z0-9_-]+:)?response(?:\\s[^>]*)?>(.*?)</(?:[A-Za-z0-9_-]+:)?response\\s*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        fun tagText(block: String, name: String): String {
            val match = Regex(
                "<(?:[A-Za-z0-9_-]+:)?$name(?:\\s[^>]*)?>(.*?)</(?:[A-Za-z0-9_-]+:)?$name\\s*>",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            ).find(block) ?: return ""
            return decodeXmlText(match.groupValues[1]).trim()
        }
        val raws = responseRegex.findAll(xml).map { match ->
            val block = match.groupValues[1]
            val statusCodes = Regex(
                "<(?:[A-Za-z0-9_-]+:)?status(?:\\s[^>]*)?>(.*?)</(?:[A-Za-z0-9_-]+:)?status\\s*>",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            ).findAll(block)
                .mapNotNull { statusCodeOf(decodeXmlText(it.groupValues[1])) }
                .toList()
            DavEntryRaw(
                href = tagText(block, "href"),
                displayName = tagText(block, "displayname"),
                isCollection = Regex(
                    "<(?:[A-Za-z0-9_-]+:)?collection(?:\\s[^>]*)?/?>",
                    RegexOption.IGNORE_CASE
                ).containsMatchIn(block),
                etag = tagText(block, "getetag").takeIf { it.isNotEmpty() },
                modifiedMs = parseDavModified(tagText(block, "getlastmodified")) ?: 0L,
                statusCode = when {
                    statusCodes.isEmpty() -> null
                    statusCodes.any { it in 200..299 } -> null
                    else -> statusCodes.first()
                }
            )
        }.toList()
        if (raws.isEmpty()) return DavParseResult(emptyList(), null, 0L, error = true)
        return buildDavParseResult(dirUrl, raws)
    }

    private fun decodeXmlText(raw: String): String {
        var text = raw.trim()
        if (text.startsWith("<![CDATA[") && text.endsWith("]]>")) {
            return text.substring(9, text.length - 3)
        }
        text = text.replace(Regex("&#x([0-9A-Fa-f]+);")) { m ->
            m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: m.value
        }
        text = text.replace(Regex("&#(\\d+);")) { m ->
            m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
        }
        return text
            .replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'")
            .replace("&amp;", "&")
    }

    /** href 列表 -> 条目：编码一致性、反代 origin 重写、自引用与去重。 */
    private fun buildDavParseResult(
        dirUrl: String,
        raws: List<DavEntryRaw>
    ): DavParseResult {
        val list = mutableListOf<RawDavFile>()
        var selfEtag: String? = null
        var selfModified = 0L
        val baseUri = runCatching {
            URI(if (dirUrl.endsWith("/")) dirUrl else "$dirUrl/")
        }.getOrNull() ?: return DavParseResult(emptyList(), null, 0L, error = true)
        val seenUrls = mutableSetOf<String>()
        var sawAnyHref = false
        var failedEntryCount = 0
        var firstFailedEntryCode: Int? = null
        for (raw in raws) {
            val href = raw.href.trim()
            if (href.isBlank()) continue
            sawAnyHref = true
            val resolved = runCatching {
                baseUri.resolve(encodeHrefUnsafe(href))
            }.getOrNull() ?: continue
            val fullUri = rewriteHrefOrigin(baseUri, resolved)
            val decodedPath = canonicalPath(fullUri.rawPath.orEmpty())
            val basePath = canonicalPath(baseUri.rawPath.orEmpty())
            if (decodedPath == basePath) {
                // 根 response 内嵌非 2xx（207 里藏 401/404）：整目录失败
                // 分类报错，绝不报空目录成功。
                val rootCode = raw.statusCode
                if (rootCode != null && rootCode !in 200..299) {
                    return DavParseResult(
                        emptyList(), null, 0L, error = true,
                        rootError = diagnosticForEmbeddedStatus(rootCode)
                    )
                }
                selfEtag = raw.etag
                selfModified = raw.modifiedMs
                continue
            }
            // 条目 response 非 2xx：跳过并计数，结果不完整由上层明示。
            val entryCode = raw.statusCode
            if (entryCode != null && entryCode !in 200..299) {
                failedEntryCount++
                if (firstFailedEntryCode == null) firstFailedEntryCode = entryCode
                continue
            }
            val isDir = raw.isCollection || href.endsWith("/")
            val rawName = fullUri.rawPath.orEmpty().trimEnd('/')
                .substringAfterLast('/')
            val name = TvWebDavConfig.percentDecode(rawName)
                .ifBlank { raw.displayName.trim() }
            if (name.isBlank() || name.startsWith(".")) continue
            val fullUrl = fullUri.toASCIIString()
            if (!seenUrls.add(dedupKey(fullUrl))) continue
            list.add(RawDavFile(
                name, fullUrl, isDir,
                if (raw.modifiedMs > 0) raw.modifiedMs
                else System.currentTimeMillis(),
                raw.etag
            ))
        }
        // 有 response 但 href 全不可用属解析失败；只有自引用（空目录）是真成功。
        if (!sawAnyHref) return DavParseResult(emptyList(), null, 0L, error = true)
        return DavParseResult(
            list, selfEtag, selfModified, error = false,
            failedEntryCount = failedEntryCount,
            firstFailedEntryCode = firstFailedEntryCode
        )
    }

    /**
     * 反向代理后服务器 href 常带内网主机/端口：路径落在请求目录之下时
     * 把 origin 重写为请求 origin（凭据随之可达），路径无关的跨主机
     * href 原样保留（凭据由 origin 校验剥离）。
     */
    private fun rewriteHrefOrigin(baseUri: URI, resolved: URI): URI {
        val scheme = resolved.scheme.orEmpty().lowercase()
        if (scheme != "http" && scheme != "https") return resolved
        val sameOrigin = scheme == baseUri.scheme.orEmpty().lowercase() &&
            resolved.host.orEmpty().equals(baseUri.host.orEmpty(), true) &&
            effectivePort(resolved) == effectivePort(baseUri)
        if (sameOrigin) return resolved
        val basePath = baseUri.rawPath.orEmpty()
        val path = resolved.rawPath.orEmpty()
        if (!path.startsWith(basePath) && path.trimEnd('/') != basePath.trimEnd('/')) {
            return resolved
        }
        return runCatching {
            URI(
                baseUri.scheme, null, baseUri.host, baseUri.port,
                resolved.path, resolved.query, null
            )
        }.getOrDefault(resolved)
    }

    private fun effectivePort(uri: URI): Int =
        if (uri.port > 0) uri.port
        else if (uri.scheme.equals("https", true)) 443 else 80

    /**
     * href/Location 未编码字符（中文/空格/括号等）百分号编码，已有 %XX
     * 保留；绝对地址的 authority 段不动（IPv6 方括号不编码）。
     */
    private fun encodeHrefUnsafe(href: String): String {
        val schemeIdx = href.indexOf("://")
        val pathStart = if (schemeIdx >= 0) {
            href.indexOf('/', schemeIdx + 3).takeIf { it >= 0 } ?: href.length
        } else {
            0
        }
        val out = StringBuilder(href.length)
        out.append(href.substring(0, pathStart))
        var i = pathStart
        while (i < href.length) {
            val c = href[i]
            when {
                c == '%' && i + 2 < href.length &&
                    href.substring(i + 1, i + 3).toIntOrNull(16) != null -> {
                    out.append(href.substring(i, i + 3))
                    i += 3
                }
                // # 是片段分隔符：文件名含 # 时未编码会把播放/海报
                // URL 截断在 # 处；[ ] 在路径中非法，OkHttp 解析
                // 为 null 后鉴权/Digest 客户端被整体跳过。
                c.code > 0x7F || c == ' ' || c in "<>\"{ }|^`\\#[]" -> {
                    for (b in c.toString().toByteArray(Charsets.UTF_8)) {
                        out.append('%').append("%02X".format(b.toInt() and 0xFF))
                    }
                    i++
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    /** getlastmodified 解析：RFC 1123（WebDAV 标准）优先，兼容 ISO-8601 变体。 */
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

    // ---------- 海报 / NFO / STRM ----------

    /**
     * 海报回源：优先用真实挂载配置（凭据/verifyCert）；配置为空时以
     * posterUrl 的 origin 建 session，caller headers 只发给该 origin，
     * 跨主机/降级重定向剥离，401 Digest 挑战让位 digest 应答。
     * [maxWidth] 卡片默认 420，整屏背景传 1280 单独解码，避免小图铺满糊。
     * 内存缓存 LruCache 8MB、磁盘缓存 64MB 上限（超限删最旧）。
     */
    suspend fun loadPosterBitmap(
        context: Context,
        posterUrl: String,
        cfg: TvWebDavConfig,
        headers: Map<String, String> = emptyMap(),
        maxWidth: Int = 420
    ): Bitmap? {
        if (posterUrl.isBlank()) return null
        val widthBucket = maxWidth.coerceIn(64, 1920)
        val effectiveHeaders = posterEffectiveHeaders(cfg, headers)
        val cacheKey = posterCacheKey(posterUrl, effectiveHeaders, widthBucket)
        memoryCache.get(cacheKey)?.let { return it }
        // 负缓存未到期不回源（瞬时 60s / 坏图 10 分钟，见内部实现）。
        val failureUntil = posterFailures[cacheKey]
        if (failureUntil != null &&
            System.currentTimeMillis() < failureUntil
        ) return null
        // 在途去重：同键只跑一个 leader，其余等同一结果。
        // leader 在独立作用域执行，单卡取消不拖死共用同一海报的卡；
        // 调用方取消只放弃等待，leader 受并发门+超时约束且结果入缓存。
        val deferred = CompletableDeferred<Bitmap?>()
        val existing = posterInFlight.putIfAbsent(cacheKey, deferred)
        if (existing != null) return existing.await()
        posterScope.launch {
            try {
                deferred.complete(
                    loadPosterBitmapInternal(
                        context.applicationContext, posterUrl, cfg,
                        effectiveHeaders,
                        cacheKey, widthBucket
                    )
                )
            } catch (e: CancellationException) {
                deferred.complete(null)
            } catch (e: Exception) {
                posterFailures[cacheKey] =
                    System.currentTimeMillis() + 60_000L
                deferred.complete(null)
            } finally {
                posterInFlight.remove(cacheKey, deferred)
            }
        }
        return deferred.await()
    }

    private suspend fun loadPosterBitmapInternal(
        context: Context,
        posterUrl: String,
        cfg: TvWebDavConfig,
        effectiveHeaders: Map<String, String>,
        cacheKey: String,
        widthBucket: Int
    ): Bitmap? = withContext(Dispatchers.IO) {
        memoryCache.get(cacheKey)?.let { return@withContext it }

        val cacheDir = File(context.cacheDir, "bulusky_posters").apply { mkdirs() }
        val file = File(cacheDir, sha256Short(cacheKey.substringBefore("|w")) + ".img")
        val job = currentCoroutineContext()[Job]

        fun fetchPosterBytes(): ByteArray? {
            if (posterUrl.startsWith("content://")) {
                return runCatching {
                    context.contentResolver.openInputStream(android.net.Uri.parse(posterUrl))
                        ?.use { input ->
                            val out = ByteArrayOutputStream()
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                out.write(buffer, 0, read)
                                if (out.size() > MAX_POSTER_BYTES) return@use null
                            }
                            out.toByteArray()
                        }
                }.getOrNull()
            }
            // 真实挂载配置优先；空配置以 posterUrl origin 建 session 回源。
            val target = cfg.normalizedTarget() ?: run {
                val uri = runCatching { URI(posterUrl) }.getOrNull()
                    ?: return null
                val scheme = uri.scheme.orEmpty().lowercase()
                if (scheme != "http" && scheme != "https") return null
                val host = uri.host ?: return null
                val hostForUrl =
                    if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
                val isDefaultPort = (scheme == "http" && uri.port == 80) ||
                    (scheme == "https" && uri.port == 443)
                val origin = buildString {
                    append(scheme).append("://").append(hostForUrl)
                    if (uri.port > 0 && !isDefaultPort) append(':').append(uri.port)
                }
                TvWebDavConfig.Target(origin, "/", "", "", cfg.verifyCert)
            }
            val session = DavSession(target)
            val cancelHandle = job?.invokeOnCompletion { cause -> if (cause is CancellationException) session.cancel() }
            try {
                // 走统一原始请求：Digest 真支持、跨源剥凭据、响应有上限。
                return fetchBytes(session, posterUrl, MAX_POSTER_BYTES, effectiveHeaders)
            } finally {
                cancelHandle?.dispose()
                session.closeActiveSockets()
            }
        }

        var bytes: ByteArray? = if (!posterUrl.startsWith("content://") &&
            file.exists() && file.length() > 0
        ) {
            runCatching { file.readBytes() }.getOrNull()
        } else {
            // 全局并发门只约束回源，磁盘命中/解码不占门。
            posterSemaphore.withPermit { fetchPosterBytes() }
        }
        currentCoroutineContext().ensureActive()
        if (bytes == null || bytes.isEmpty()) {
            // 瞬时失败负缓存 60s：旧逻辑不记失败，超时海报
            // 每进屏都重试，风暴下整墙占位且越重试越超时。
            posterFailures[cacheKey] =
                System.currentTimeMillis() + 60_000L
            return@withContext null
        }

        fun decode(data: ByteArray): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > widthBucket ||
                bounds.outHeight / sample > widthBucket * 3 / 2
            ) sample *= 2
            return BitmapFactory.decodeByteArray(
                data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample }
            )
        }
        var bmp = decode(bytes)
        if (bmp == null && !posterUrl.startsWith("content://")) {
            // 坏图缓存失效：删缓存回源重试一次，只缓存能解码的真图片。
            runCatching { file.delete() }
            val fresh = posterSemaphore.withPermit { fetchPosterBytes() }
            currentCoroutineContext().ensureActive()
            if (fresh != null && fresh.isNotEmpty()) {
                bmp = decode(fresh)
                if (bmp != null) {
                    runCatching { file.writeBytes(fresh) }
                    prunePosterDiskCache(cacheDir)
                }
            }
        } else if (bmp != null && !posterUrl.startsWith("content://") && !file.exists()) {
            runCatching { file.writeBytes(bytes) }
            prunePosterDiskCache(cacheDir)
        }
        if (bmp != null) {
            memoryCache.put(cacheKey, bmp)
            posterFailures.remove(cacheKey)
        } else {
            // 有字节但解码失败（坏图/登录页 HTML）：负缓存 10 分钟。
            posterFailures[cacheKey] =
                System.currentTimeMillis() + 600_000L
        }
        bmp
    }

    /** 海报磁盘缓存上限 64MB：超限按修改时间删最旧，防无限增长。 */
    private fun prunePosterDiskCache(cacheDir: File) {
        runCatching {
            val files = cacheDir.listFiles()?.filter { it.isFile } ?: return
            var total = files.sumOf { it.length() }
            if (total <= 64L * 1024 * 1024) return
            for (old in files.sortedBy { it.lastModified() }) {
                if (total <= 64L * 1024 * 1024) break
                total -= old.length()
                old.delete()
            }
        }
    }

    private data class TvNfoInfo(
        val title: String = "", val year: String = "", val rating: String = "",
        val thumb: String = "", val mediaType: String = "",
        val genre: String = "", val region: String = ""
    )

    private fun fetchNfo(session: DavSession, url: String): TvNfoInfo {
        val text = fetchText(session, url, MAX_NFO_BYTES) ?: return TvNfoInfo()
        if (text.isBlank()) return TvNfoInfo()
        fun tag(name: String): String {
            val inner = Regex(
                "<$name[^>]*>(.*?)</$name>",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            ).find(text)?.groupValues?.getOrNull(1) ?: return ""
            // CDATA 字面保留、实体解码，与 EPG 同一口径。
            return EnhancedEpgEngine.decodeMixedXmlText(inner).trim()
        }
        val rating = (tag("rating").ifBlank { tag("value") }).toDoubleOrNull()
            ?.takeIf { it > 0 }?.let { String.format("%.1f", it) } ?: ""
        return TvNfoInfo(
            title = tag("title").ifBlank { tag("originaltitle") },
            year = tag("year").ifBlank { tag("premiered").take(4) },
            rating = rating,
            thumb = tag("thumb"),
            genre = tag("genre"),
            region = tag("country"),
            mediaType = when {
                text.contains("<tvshow", true) -> "电视剧"
                text.contains("<movie", true) -> "电影"
                else -> ""
            }
        )
    }

    /** .strm 内容解析：取第一条非注释播放地址（校验后），失败回退文件本身。 */
    private fun resolveStrmUrl(session: DavSession, strmUrl: String): String {
        val text = fetchText(session, strmUrl, MAX_STRM_BYTES) ?: return strmUrl
        for (line in text.lineSequence()) {
            val candidate = line.trim()
            if (candidate.isEmpty() || candidate.startsWith("#")) continue
            return if (PlaybackUrlSafety.isPlayableStreamUrl(candidate)) {
                candidate
            } else {
                strmUrl
            }
        }
        return strmUrl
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
        if (folderClean.isNotBlank() &&
            !LibraryNameRules.isNumericEpisodeTitle(folderClean) &&
            !LibraryNameRules.isGenericDirName(folderClean)
        ) return folderClean
        val derived = LibraryNameRules.seriesTitleFromSegments(segs)
        return derived.ifBlank { cleaned.ifBlank { baseName } }
    }

    /**
     * 单目录条目构建（增量批次单位）：NFO 并行限流拉取（单目录内最多 4 并发），
     * 不再整轮扫描后串行拉全部 NFO。海报与播放共用同一组真实 headers。
     */
    private suspend fun buildFolderItems(
        cfg: TvWebDavConfig,
        session: DavSession,
        dirUrl: String,
        folderVideos: List<RawDavFile>,
        folderPoster: String,
        sameNamePosters: Map<String, String>,
        folderNfo: String,
        sameNameNfos: Map<String, String>,
        fetchSemaphore: Semaphore
    ): List<TvMediaItem> {
        val videos = folderVideos.sortedWith(
            compareBy(LibraryNameRules.naturalComparator) { it.name }
        )
        val segs = runCatching { URI(dirUrl).rawPath }.getOrDefault("")
            .trim('/').split('/').filter { it.isNotBlank() }
            .map { TvWebDavConfig.percentDecode(it) }
        val folderTitle = segs.lastOrNull() ?: "影视资源"
        // 真实剧名：跳季目录/通用目录（Season 1 不是片名，01 补名）。
        val seriesTitle = LibraryNameRules.seriesTitleFromSegments(segs)
            .ifBlank { folderTitle }

        // 本目录需要的 NFO 并行拉取，但纳入全扫描共享并发门（与 PROPFIND
        // 同一信号量），多目录叠加也不超限；取消周期检查，不吞取消。
        val nfoUrls = (listOf(folderNfo) + sameNameNfos.values)
            .filter { it.isNotBlank() }.distinct()
        val nfoByUrl = HashMap<String, TvNfoInfo>()
        if (nfoUrls.isNotEmpty()) {
            coroutineScope {
                val deferred = nfoUrls.map { url ->
                    async(Dispatchers.IO) {
                        currentCoroutineContext().ensureActive()
                        url to fetchSemaphore.withPermit {
                            currentCoroutineContext().ensureActive()
                            fetchNfo(session, url)
                        }
                    }
                }
                for ((url, info) in deferred.awaitAll()) {
                    currentCoroutineContext().ensureActive()
                    nfoByUrl[url] = info
                }
            }
        }
        fun nfoFor(url: String?): TvNfoInfo =
            if (url.isNullOrBlank()) TvNfoInfo() else nfoByUrl[url] ?: TvNfoInfo()

        suspend fun playableUrl(file: RawDavFile): Pair<String, Map<String, String>> {
            currentCoroutineContext().ensureActive()
            val headers = cfg.authHeaders()
            if (!file.name.endsWith(".strm", true)) {
                return cfg.buildPlayableUrl(file.fullUrl) to headers
            }
            // strm 拉取同样纳入共享并发门，取消后不再发新请求。
            val resolved = fetchSemaphore.withPermit {
                currentCoroutineContext().ensureActive()
                resolveStrmUrl(session, file.fullUrl)
            }
            currentCoroutineContext().ensureActive()
            if (resolved == file.fullUrl) {
                return cfg.buildPlayableUrl(file.fullUrl) to headers
            }
            // strm 指向不同 origin（主机/scheme/端口任一不同，含 https 降级）
            // 时不带 WebDAV 凭据头。
            val sameOrigin = runCatching {
                session.isCredentialOrigin(URI(resolved))
            }.getOrDefault(false)
            return resolved to if (sameOrigin) headers else emptyMap()
        }

        val episodeLike = videos.count { isEpisodeLikeName(it.name.substringBeforeLast('.')) }
        val looksLikeSeries = videos.size >= 2 &&
            (videos.any { seasonEpRegex.containsMatchIn(it.name) } ||
                episodeLike * 2 >= videos.size)
        if (looksLikeSeries) {
            val nfo = nfoFor(folderNfo)
            val year = nfo.year.ifBlank {
                extractYear(seriesTitle) ?: extractYear(videos.first().name) ?: ""
            }
            val episodePairs = mutableListOf<Pair<String, Pair<String, Map<String, String>>>>()
            for (v in videos) {
                currentCoroutineContext().ensureActive()
                episodePairs.add(episodeTitle(v.name) to playableUrl(v))
            }
            return listOf(
                TvMediaItem(
                    id = dirUrl,
                    title = nfo.title.ifBlank { cleanTitle(seriesTitle) },
                    // 分类/类型/地区只填 NFO 真实字段；按路径名推断的
                    // 动漫/综艺/地区不进筛选维度，无 NFO 留空。
                    category = nfo.mediaType,
                    genre = nfo.genre,
                    region = nfo.region,
                    year = year,
                    rating = nfo.rating,
                    subText = "共 ${videos.size} 集",
                    posterUrl = folderPoster.ifBlank {
                        sameNamePosters[seriesTitle.lowercase()]
                            ?: sameNamePosters[folderTitle.lowercase()]
                            ?: resolveThumb(nfo.thumb, dirUrl)
                    },
                    playUrl = episodePairs.first().second.first,
                    updatedAt = videos.maxOf { it.updatedAt },
                    headers = episodePairs.first().second.second,
                    episodes = episodePairs.map { it.first to it.second.first }
                )
            )
        }
        val resultItems = mutableListOf<TvMediaItem>()
        for (v in videos) {
            currentCoroutineContext().ensureActive()
            val baseName = v.name.substringBeforeLast('.')
            val nfo = nfoFor(sameNameNfos[baseName.lowercase()] ?: folderNfo)
            val year = nfo.year.ifBlank {
                extractYear(baseName) ?: extractYear(seriesTitle) ?: ""
            }
            val quality = inferQuality(baseName)
            val (playUrl, headers) = playableUrl(v)
            resultItems.add(TvMediaItem(
                id = v.fullUrl,
                title = nfo.title.ifBlank { titleOrFolder(baseName, seriesTitle, segs) },
                category = nfo.mediaType,
                genre = nfo.genre,
                region = nfo.region,
                year = year,
                rating = nfo.rating,
                subText = listOf(year, quality).filter { it.isNotBlank() }.joinToString(" · "),
                posterUrl = sameNamePosters[baseName.lowercase()]
                    ?: folderPoster.ifBlank { resolveThumb(nfo.thumb, dirUrl) },
                playUrl = playUrl,
                updatedAt = v.updatedAt,
                headers = headers
            ))
        }
        return resultItems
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
        var s = raw.replace(videoExtRegex, "")
        s = s.replace(Regex("(2160p|1080p|720p|4K|HDR|HEVC|x265|x264|REMUX|WEB-DL|BluRay|国语|中字|双语).*$", RegexOption.IGNORE_CASE), "")
        s = s.replace('.', ' ').replace('_', ' ').trim(' ', '-', '[', ']')
        return s.ifBlank { raw }
    }

    private fun extractYear(t: String): String? = yearRegex.find(t)?.groupValues?.getOrNull(1)

    /** 画质只认文件名真实标记，无标记留空（不填"未知"冒充元数据）。 */
    private fun inferQuality(name: String): String = when {
        Regex("2160p|4K|UHD", RegexOption.IGNORE_CASE).containsMatchIn(name) -> "4K"
        Regex("1080p|REMUX|BluRay", RegexOption.IGNORE_CASE).containsMatchIn(name) -> "1080P"
        Regex("720p", RegexOption.IGNORE_CASE).containsMatchIn(name) -> "720P"
        else -> ""
    }

    private fun sha256Short(s: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        return bytes.take(8).joinToString("") { "%02x".format(it) }
    }
}
