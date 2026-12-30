package com.bulusky.tv.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import com.bulusky.tv.core.PlaybackUrlSafety
import com.bulusky.tv.data.EnhancedEpgEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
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
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import javax.xml.parsers.DocumentBuilderFactory

/**
 * WebDAV 配置。地址规范化规则（扫描器侧防御性处理，与挂载表单约定一致）：
 * - 默认路径 /dav 保留；粘贴完整 URL（如带 /movies 路径）时拆服务器+路径，
 *   不重复拼 /dav；webdav:// 按 http、davs:// 按 https 解析；
 * - 地址内嵌 userinfo 拆到账号密码字段，根 URL 不带凭据；
 * - 显式路径做规范化：补前导斜杠、折叠 // 与 ./..、中文/空格百分号编码。
 */
data class TvWebDavConfig(
    val serverUrl: String = "",
    val path: String = "/dav",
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
            // 粘贴完整 URL 且路径栏是默认值 /dav：以粘贴路径为准，不重复拼。
            serverPath != "/" && (explicit.isEmpty() || explicit == "/dav/") -> serverPath
            serverPath != "/" && explicit.isNotEmpty() &&
                (serverPath == explicit || serverPath.endsWith(explicit)) -> serverPath
            // 服务器带基础路径 + 显式子路径：拼接（表单 address 基础路径约定）。
            serverPath != "/" && explicit.isNotEmpty() ->
                normalizeDavPath(serverPath.trimEnd('/') + explicit)
            explicit.isNotEmpty() -> explicit
            else -> "/dav/"
        }
        return Target(origin, rootPath, user, pass, verifyCert)
    }

    fun buildRootUrl(): String = normalizedTarget()?.rootUrl.orEmpty()

    /** 规范化后的实际路径（如 /dav/），地址不合法时为空。 */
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
    CANCELLED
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

data class TvWebDavScanResult(
    val items: List<TvMediaItem>,
    val diagnostic: TvWebDavDiagnostic = TvWebDavDiagnostic(),
    /** 实际成功的根路径（默认 /dav 失败探测到其他根时为探测结果）。 */
    val resolvedPath: String = "",
    val scannedDirs: Int = 0,
    val failedDirs: Int = 0,
    val xmlErrorCount: Int = 0,
    val truncatedByLimit: Boolean = false
)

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

/** 内存版目录缓存（进程内复用，LRU 上限）。 */
class TvWebDavMemoryCache(private val maxEntries: Int = 20_000) : TvWebDavScanCache {
    private val map = object : LinkedHashMap<String, TvWebDavDirCacheEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, TvWebDavDirCacheEntry>?
        ): Boolean = size > maxEntries
    }

    @Synchronized
    override fun get(key: String): TvWebDavDirCacheEntry? = map[key]

    @Synchronized
    override fun put(key: String, entry: TvWebDavDirCacheEntry) {
        map[key] = entry
    }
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

    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 8_000
    private const val MAX_PROPFIND_BYTES = 8 * 1024 * 1024
    private const val MAX_NFO_BYTES = 512 * 1024
    private const val MAX_POSTER_BYTES = 8 * 1024 * 1024
    private const val MAX_STRM_BYTES = 64 * 1024
    private const val MAX_REDIRECTS = 5

    private val memoryCache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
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
                            path = o.optString("path", "/dav").ifBlank { "/dav" },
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

    /**
     * 配置整体加密落盘（TvCrypto/KeyStore AES-GCM），不再明文存地址/账号/密码。
     * 保存前把上一版加密副本备份到 config_enc_backup；加密失败保留旧副本不动。
     * commit 后解密回读与入参一致，才删除旧明文键；任一步失败返回 false。
     */
    fun saveConfig(context: Context, cfg: TvWebDavConfig): Boolean {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val json = org.json.JSONObject()
            .put("serverUrl", cfg.serverUrl.trim())
            .put("path", cfg.path.trim().ifEmpty { "/dav" })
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
     * 连通性测试：默认 /dav 失败（404/405 等路径问题）时克制探测常见
     * WebDAV 根（/、/webdav、/remote.php/dav/files/<用户>、/remote.php/webdav），
     * 成功时回报 [TvWebDavTestResult.resolvedPath] 与可直接保存的
     * [TvWebDavTestResult.resolvedConfig] 供上层自动填路径。
     */
    suspend fun testConnectionDetailed(cfg: TvWebDavConfig): TvWebDavTestResult =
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
                    TvWebDavTestResult(false, probe.diagnostic, target.path)
                } else {
                    val resolvedPath = probe.resolvedPath
                    val message = if (resolvedPath == target.path) {
                        "WebDAV 连通成功"
                    } else {
                        "WebDAV 连通成功，已自动识别路径 $resolvedPath，请保存"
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
                TvWebDavTestResult(false, diagnosticFor(e), target.path)
            } finally {
                session.closeActiveSockets()
            }
        }

    private data class RootProbe(
        val resolvedPath: String,
        val diagnostic: TvWebDavDiagnostic,
        /** 根目录 Depth:1 响应体（扫描时复用，避免重复请求）；探测路径时为空。 */
        val rootListingBody: String? = null
    )

    /**
     * 根路径确认：先试配置路径；路径类失败且当前是默认 /dav 时探测常见根。
     * 认证/证书/超时失败不探测（换路径解决不了，只会拖慢并误导）。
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
                target.path,
                TvWebDavDiagnostic(),
                if (fetchListing) first.bodyText() else null
            )
        }
        val firstDiagnostic = diagnosticForCode(first.code)
        val pathLikeFailure = first.code in listOf(404, 405, 501) ||
            (first.code in 200..299 && !isDavSuccess(first))
        if (!pathLikeFailure || target.path != "/dav/") {
            return RootProbe(target.path, firstDiagnostic)
        }
        for (candidate in candidateRootPaths(target.username)) {
            if (candidate == target.path) continue
            val response = try {
                propfind(session, target.origin + candidate, "0")
            } catch (_: DavException) {
                continue
            }
            if (isDavSuccess(response)) {
                return RootProbe(candidate, TvWebDavDiagnostic())
            }
            if (response.code == 401 || response.code == 403) {
                return RootProbe(candidate, diagnosticForCode(response.code))
            }
        }
        return RootProbe(target.path, TvWebDavDiagnostic(
            TvWebDavErrorKind.PATH_NOT_FOUND,
            "未找到 WebDAV 目录，请检查路径（常见为 /dav）",
            first.code
        ))
    }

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

    private fun isDavSuccess(response: DavResponse): Boolean {
        if (response.code == 207) return true
        if (response.code !in 200..299) return false
        val davHeader = response.header("dav")
        if (!davHeader.isNullOrBlank()) return true
        return response.bodyText().contains("multistatus", ignoreCase = true)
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
        concurrency: Int = 6,
        maxDirs: Int = 100_000,
        cache: TvWebDavScanCache? = null,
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
            return withContext(Dispatchers.IO) {
                scanIncrementalBlocking(
                    cfg, target, session, maxDepth, maxVideos,
                    concurrency.coerceIn(1, 8), maxDirs, cache, onBatch
                )
            }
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
        onBatch: ((List<TvMediaItem>, TvWebDavProgress) -> Unit)?
    ): TvWebDavScanResult = coroutineScope {
        val probe = probeRoot(session, target, fetchListing = true)
        if (probe.diagnostic.isError) {
            return@coroutineScope TvWebDavScanResult(
                emptyList(), probe.diagnostic, probe.resolvedPath
            )
        }
        val resolvedTarget = target.copy(path = probe.resolvedPath)
        val rootUrl = resolvedTarget.rootUrl

        val visited = ConcurrentHashMap.newKeySet<String>()
        val scannedDirs = AtomicInteger(0)
        val failedDirs = AtomicInteger(0)
        val xmlErrors = AtomicInteger(0)
        val foundVideos = AtomicInteger(0)
        val foundItems = AtomicInteger(0)
        val truncated = java.util.concurrent.atomic.AtomicBoolean(false)
        val firstFailure = java.util.concurrent.atomic.AtomicReference<TvWebDavDiagnostic?>(null)
        val allItems = java.util.Collections.synchronizedList(mutableListOf<TvMediaItem>())
        // 目录 PROPFIND 与 NFO/strm 拉取共用同一并发门，总并发不叠加。
        val semaphore = Semaphore(concurrency)

        fun progress(queued: Int) = TvWebDavProgress(
            scannedDirs.get(), queued, foundVideos.get(), foundItems.get()
        )

        var frontier = listOf(rootUrl to 0)
        visited.add(rootUrl.lowercase())
        var queuedDirs = 1
        var rootListingBody = probe.rootListingBody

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
            for (chunk in level.chunked(256)) {
            val jobs = chunk.map { (dirUrl, depth) ->
                async(Dispatchers.IO) {
                    currentCoroutineContext().ensureActive()
                    if (foundVideos.get() >= maxVideos) {
                        truncated.set(true)
                        return@async
                    }
                    val cacheKey = cache?.let { cacheKeyFor(rootUrl, dirUrl, target.username) }
                    val cached = cacheKey?.let { cache.get(it) }
                    var listingBody: String? = null
                    var selfEtag: String? = null
                    var selfModified = 0L

                    if (depth == 0 && rootListingBody != null) {
                        listingBody = rootListingBody
                        rootListingBody = null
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
                                    allItems.addAll(cached.items)
                                    foundItems.addAndGet(cached.items.size)
                                    emitBatch(onBatch, cached.items, progress(queuedDirs))
                                }
                                if (depth < maxDepth) {
                                    for (child in cached.childDirUrls) {
                                        if (visited.add(child.lowercase())) {
                                            nextFrontier.add(child to depth + 1)
                                        }
                                    }
                                }
                                return@async
                            }
                        }
                    }

                    if (listingBody == null) {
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
                                null, diagnosticForCode(response.code)
                            )
                            return@async
                        }
                        listingBody = response.bodyText()
                    }

                    val parsed = parseDavXml(dirUrl, listingBody)
                    selfEtag = parsed.selfEtag
                    selfModified = parsed.selfLastModifiedMs
                    if (parsed.error) {
                        xmlErrors.incrementAndGet()
                        failedDirs.incrementAndGet()
                        firstFailure.compareAndSet(null, TvWebDavDiagnostic(
                            TvWebDavErrorKind.XML_PARSE,
                            "服务器返回的目录数据无法解析，请确认该地址是 WebDAV 服务"
                        ))
                        return@async
                    }
                    scannedDirs.incrementAndGet()

                    val folderVideos = mutableListOf<RawDavFile>()
                    var folderPoster = ""
                    val sameNamePosters = HashMap<String, String>()
                    var folderNfo = ""
                    val sameNameNfos = HashMap<String, String>()
                    val childDirs = mutableListOf<String>()

                    for (entry in parsed.entries) {
                        when {
                            entry.isDir -> {
                                val nextUrl = if (entry.fullUrl.endsWith("/")) {
                                    entry.fullUrl
                                } else {
                                    "${entry.fullUrl}/"
                                }
                                childDirs.add(nextUrl)
                                if (depth < maxDepth && visited.add(nextUrl.lowercase())) {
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
                                if (folderPoster.isEmpty() || lower.contains("poster") ||
                                    lower.contains("cover") || lower.contains("folder")
                                ) {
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
                                folderVideos.add(entry)
                            }
                        }
                    }

                    foundVideos.addAndGet(folderVideos.size)
                    val items = if (folderVideos.isEmpty()) {
                        emptyList()
                    } else {
                        buildFolderItems(
                            cfg, session, dirUrl, folderVideos,
                            folderPoster, sameNamePosters, folderNfo, sameNameNfos,
                            semaphore
                        )
                    }
                    if (items.isNotEmpty()) {
                        allItems.addAll(items)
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

        val sorted = synchronized(allItems) {
            allItems.toList().sortedByDescending { it.updatedAt }
        }
        val diagnostic = when {
            sorted.isNotEmpty() -> TvWebDavDiagnostic()
            xmlErrors.get() > 0 && scannedDirs.get() == 0 -> TvWebDavDiagnostic(
                TvWebDavErrorKind.XML_PARSE,
                "服务器返回的目录数据无法解析，请确认该地址是 WebDAV 服务"
            )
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
            truncatedByLimit = truncated.get()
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
        } catch (_: Exception) {
            // 回调方异常与扫描本身无关，继续扫描其余目录。
        }
    }

    private fun cacheKeyFor(rootUrl: String, dirUrl: String, username: String): String =
        sha256Hex(rootUrl + "|" + dirUrl + "|" + sha256Hex(username))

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
        val finalUrl: String
    ) {
        fun header(name: String): String? = headers[name.lowercase()]?.firstOrNull()
        fun bodyText(): String = String(body, Charsets.UTF_8)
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
        @Volatile var cancelled: Boolean = false
            private set
        private val ncCounter = AtomicInteger(0)

        fun nextNc(): Int = ncCounter.incrementAndGet()

        /**
         * 凭据放行校验：scheme+host+有效端口全一致才带凭据；
         * https→http 降级、跨主机、跨端口一律剥离（重定向逐跳复检）。
         */
        fun isCredentialOrigin(uri: URI): Boolean {
            val scheme = uri.scheme.orEmpty().lowercase()
            if (credentialScheme == "https" && scheme == "http") return false
            if (scheme != credentialScheme) return false
            val host = uri.host.orEmpty().removeSurrounding("[", "]")
            if (!host.equals(credentialHost, true) || credentialHost.isEmpty()) {
                return false
            }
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
        val opaque: String?
    )

    private fun diagnosticForCode(code: Int): TvWebDavDiagnostic = when (code) {
        401 -> TvWebDavDiagnostic(
            TvWebDavErrorKind.AUTH, "鉴权失败，请检查账号密码", code
        )
        403 -> TvWebDavDiagnostic(
            TvWebDavErrorKind.AUTH, "账号无权访问该目录，请检查账号权限与路径", code
        )
        404, 405, 501 -> TvWebDavDiagnostic(
            TvWebDavErrorKind.PATH_NOT_FOUND,
            "未找到 WebDAV 目录，请检查路径（常见为 /dav）", code
        )
        in 500..599 -> TvWebDavDiagnostic(
            TvWebDavErrorKind.SERVER, "服务器内部错误，请稍后重试", code
        )
        else -> TvWebDavDiagnostic(
            TvWebDavErrorKind.SERVER, "服务器响应异常，请检查地址与路径", code
        )
    }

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

    private fun propfind(session: DavSession, url: String, depth: String): DavResponse {
        val propBody = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<propfind xmlns=\"DAV:\"><prop><displayname/><resourcetype/>" +
            "<getlastmodified/><getetag/><getcontentlength/></prop></propfind>"
        return rawRequest(
            session, "PROPFIND", url,
            extraHeaders = mapOf(
                "Depth" to depth,
                "Content-Type" to "application/xml; charset=utf-8"
            ),
            body = propBody.toByteArray(Charsets.UTF_8),
            maxBodyBytes = MAX_PROPFIND_BYTES
        )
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
        return if (response.code in 200..299) response.body else null
    }

    /**
     * 原始请求：手动重定向（逐跳校验 scheme、跨主机剥离凭据）、401 Digest
     * 挑战应答（MD5/SHA-256、qop=auth）、HTTPS 主机名校验、响应体上限、
     * 单请求连接/读超时。异常统一转安全诊断（不含地址/账号）。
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
        var digestRetried = false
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
                throw DavException(diagnosticFor(e))
            }
            if (response.code in listOf(301, 302, 307, 308) ||
                (response.code == 303 && method == "GET")
            ) {
                val location = response.header("location")?.trim().orEmpty()
                if (location.isEmpty() || redirects >= MAX_REDIRECTS) {
                    throw DavException(TvWebDavDiagnostic(
                        TvWebDavErrorKind.REDIRECT, "服务器重定向次数过多，已中止",
                        response.code
                    ))
                }
                url = resolveRedirect(url, location)
                redirects++
                continue
            }
            if (response.code == 401 && !digestRetried &&
                session.target.username.isNotBlank()
            ) {
                val challenge = parseDigestChallenge(
                    response.headers["www-authenticate"].orEmpty()
                )
                if (challenge != null) {
                    session.digestChallenge = challenge
                    digestRetried = true
                    continue
                }
            }
            return response
        }
    }

    private fun resolveRedirect(currentUrl: String, location: String): String {
        val encoded = location.replace(" ", "%20")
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
            socket.soTimeout = READ_TIMEOUT_MS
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
                digestPreferred -> authorizationHeader(session, method, rawPath)
                callerAuth != null -> callerAuth
                else -> authorizationHeader(session, method, rawPath)
            }
            if (!authHeader.isNullOrBlank() &&
                PlaybackUrlSafety.isSafeHeaderValue(authHeader)
            ) {
                req.append("Authorization: ").append(authHeader).append("\r\n")
            }
            for ((name, value) in extraHeaders) {
                if (name.equals("Authorization", true)) continue
                // 其他凭据型头同样受 origin 校验，跨源剥离。
                if (!credentialOrigin && (name.equals("X-Emby-Authorization", true) ||
                        name.equals("Cookie", true))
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
            val statusLine = readAsciiLine(input)
                ?: throw DavException(TvWebDavDiagnostic(
                    TvWebDavErrorKind.NETWORK, "服务器未返回响应，请检查地址与端口"
                ))
            val code = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: 0
            val headers = mutableMapOf<String, MutableList<String>>()
            var headerBytes = 0
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                headerBytes += line.length
                if (headerBytes > 64 * 1024) {
                    throw DavException(TvWebDavDiagnostic(
                        TvWebDavErrorKind.TOO_LARGE, "服务器响应头过大，已中止"
                    ))
                }
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers.getOrPut(line.substring(0, idx).trim().lowercase()) {
                        mutableListOf()
                    }.add(line.substring(idx + 1).trim())
                }
            }
            val responseBody = readResponseBody(input, code, headers, maxBodyBytes)
            return DavResponse(code, headers, responseBody, url)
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
        rawPath: String
    ): String? {
        val user = session.target.username
        if (user.isBlank()) return null
        val challenge = session.digestChallenge
        if (challenge != null) {
            return digestAuthorization(session, challenge, method, rawPath)
        }
        val token = Base64.encodeToString(
            "$user:${session.target.password}".toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP
        )
        return "Basic $token"
    }

    private fun parseDigestChallenge(headerValues: List<String>): DigestChallenge? {
        for (value in headerValues) {
            val trimmed = value.trim()
            if (!trimmed.startsWith("Digest", ignoreCase = true)) continue
            val params = mutableMapOf<String, String>()
            val regex = Regex("""(\w+)\s*=\s*(?:"([^"]*)"|([^,]+))""")
            for (match in regex.findAll(trimmed.substring(6))) {
                params[match.groupValues[1].lowercase()] =
                    (match.groupValues[2].ifEmpty { match.groupValues[3] }).trim()
            }
            val realm = params["realm"].orEmpty()
            val nonce = params["nonce"].orEmpty()
            if (nonce.isEmpty()) continue
            val qopRaw = params["qop"]?.lowercase()
            val qop = when {
                qopRaw == null -> null
                qopRaw.split(',').map { it.trim() }.contains("auth") -> "auth"
                else -> continue // 只支持 qop=auth，其他形态不猜测
            }
            val algorithm = params["algorithm"]?.trim().orEmpty().ifEmpty { "MD5" }
            if (algorithm.lowercase() !in listOf("md5", "md5-sess", "sha-256", "sha-256-sess")) {
                continue
            }
            return DigestChallenge(realm, nonce, qop, algorithm, params["opaque"])
        }
        return null
    }

    private fun digestAuthorization(
        session: DavSession,
        challenge: DigestChallenge,
        method: String,
        rawPath: String
    ): String {
        val user = session.target.username
        val password = session.target.password
        val algorithm = challenge.algorithm
        val isSess = algorithm.lowercase().endsWith("-sess")
        val hashName = if (algorithm.lowercase().startsWith("sha-256")) "SHA-256" else "MD5"
        fun hash(value: String): String =
            MessageDigest.getInstance(hashName)
                .digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        val cnonce = sha256Hex(
            System.nanoTime().toString() + "|" + user + "|" + challenge.nonce
        ).take(16)
        var ha1 = hash("$user:${challenge.realm}:$password")
        if (isSess) ha1 = hash("$ha1:${challenge.nonce}:$cnonce")
        val ha2 = hash("$method:$rawPath")
        val nc = "%08x".format(session.nextNc())
        val response = if (challenge.qop != null) {
            hash("$ha1:${challenge.nonce}:$nc:$cnonce:${challenge.qop}:$ha2")
        } else {
            hash("$ha1:${challenge.nonce}:$ha2")
        }
        return buildString {
            append("Digest username=\"").append(escapeDigestValue(user)).append('"')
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
        val error: Boolean
    )

    /**
     * 解析 multistatus。解析失败明确标记 error 计入诊断，不再静默变空目录。
     * 工厂关闭 DOCTYPE/外部实体防 XXE。
     */
    private fun parseDavXml(dirUrl: String, xml: String): DavParseResult {
        val list = mutableListOf<RawDavFile>()
        var selfEtag: String? = null
        var selfModified = 0L
        try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isXIncludeAware = false
                isExpandEntityReferences = false
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            }
            val doc = factory.newDocumentBuilder()
                .parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
            val baseUri = URI(if (dirUrl.endsWith("/")) dirUrl else "$dirUrl/")
            var responses = doc.getElementsByTagNameNS("*", "response")
            if (responses.length == 0) {
                responses = doc.getElementsByTagName("response")
            }
            if (responses.length == 0) {
                return DavParseResult(emptyList(), null, 0L, error = true)
            }

            for (i in 0 until responses.length) {
                val el = responses.item(i) as? Element ?: continue
                val href = el.getElementsByTagNameNS("*", "href").item(0)
                    ?.textContent?.trim()
                    ?: el.getElementsByTagName("href").item(0)?.textContent?.trim()
                    ?: continue
                if (href.isBlank()) continue
                val fullUri = runCatching {
                    baseUri.resolve(href.replace(" ", "%20"))
                }.getOrNull() ?: continue
                val etag = el.getElementsByTagNameNS("*", "getetag").item(0)
                    ?.textContent?.trim()?.takeIf { it.isNotEmpty() }
                val modifiedText = el.getElementsByTagNameNS("*", "getlastmodified")
                    .item(0)?.textContent?.trim().orEmpty()
                val modifiedMs = parseDavModified(modifiedText) ?: 0L

                if (fullUri.path.trimEnd('/') == baseUri.path.trimEnd('/')) {
                    selfEtag = etag
                    selfModified = modifiedMs
                    continue
                }

                val isDir = el.getElementsByTagNameNS("*", "collection").length > 0 ||
                    href.endsWith("/")
                val rawName = fullUri.rawPath.trimEnd('/').substringAfterLast('/')
                val name = TvWebDavConfig.percentDecode(rawName)
                if (name.isBlank() || name.startsWith(".")) continue

                list.add(RawDavFile(
                    name, fullUri.toASCIIString(), isDir,
                    if (modifiedMs > 0) modifiedMs else System.currentTimeMillis(),
                    etag
                ))
            }
        } catch (_: Exception) {
            return DavParseResult(emptyList(), null, 0L, error = true)
        }
        return DavParseResult(list, selfEtag, selfModified, error = false)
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
     * 内存缓存 LruCache 24MB、磁盘缓存 64MB 上限（超限删最旧）。
     */
    suspend fun loadPosterBitmap(
        context: Context,
        posterUrl: String,
        cfg: TvWebDavConfig,
        headers: Map<String, String> = emptyMap(),
        maxWidth: Int = 420
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (posterUrl.isBlank()) return@withContext null
        val widthBucket = maxWidth.coerceIn(64, 1920)
        // 缓存键含鉴权头哈希与解码宽度：不同挂载/尺寸不串图，键不含明文凭据。
        val effectiveHeaders = headers.ifEmpty { cfg.authHeaders() }
        val cacheKey = posterUrl + "|" +
            sha256Short(effectiveHeaders["Authorization"].orEmpty()) + "|w" + widthBucket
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
            fetchPosterBytes()
        }
        currentCoroutineContext().ensureActive()
        if (bytes == null || bytes.isEmpty()) return@withContext null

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
            val fresh = fetchPosterBytes()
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
        if (bmp != null) memoryCache.put(cacheKey, bmp)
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
        val thumb: String = "", val mediaType: String = ""
    )

    private fun fetchNfo(session: DavSession, url: String): TvNfoInfo {
        val bytes = fetchBytes(session, url, MAX_NFO_BYTES) ?: return TvNfoInfo()
        val text = String(bytes, Charsets.UTF_8)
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
            mediaType = when {
                text.contains("<tvshow", true) -> "电视剧"
                text.contains("<movie", true) -> "电影"
                else -> ""
            }
        )
    }

    /** .strm 内容解析：取第一条非注释播放地址（校验后），失败回退文件本身。 */
    private fun resolveStrmUrl(session: DavSession, strmUrl: String): String {
        val bytes = fetchBytes(session, strmUrl, MAX_STRM_BYTES) ?: return strmUrl
        val text = String(bytes, Charsets.UTF_8)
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
        if (folderClean.isNotBlank() && !folderClean.all { it.isDigit() }) return folderClean
        val parent = segs.getOrNull(segs.size - 2)?.let { cleanTitle(it) }.orEmpty()
        return parent.ifBlank { cleaned.ifBlank { baseName } }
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
        val videos = folderVideos.sortedBy { it.name.lowercase() }
        val segs = runCatching { URI(dirUrl).rawPath }.getOrDefault("")
            .trim('/').split('/').filter { it.isNotBlank() }
            .map { TvWebDavConfig.percentDecode(it) }
        val folderTitle = segs.lastOrNull() ?: "影视资源"
        val pathText = segs.joinToString("/")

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
                extractYear(folderTitle) ?: extractYear(videos.first().name) ?: ""
            }
            val episodePairs = mutableListOf<Pair<String, Pair<String, Map<String, String>>>>()
            for (v in videos) {
                currentCoroutineContext().ensureActive()
                episodePairs.add(episodeTitle(v.name) to playableUrl(v))
            }
            return listOf(
                TvMediaItem(
                    id = dirUrl,
                    title = nfo.title.ifBlank { cleanTitle(folderTitle) },
                    category = nfo.mediaType.ifBlank { inferCategory(pathText, true) },
                    genre = inferGenre(pathText),
                    region = inferRegion(pathText),
                    year = year,
                    rating = nfo.rating,
                    subText = "共 ${videos.size} 集",
                    posterUrl = folderPoster.ifBlank { resolveThumb(nfo.thumb, dirUrl) },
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
                extractYear(baseName) ?: extractYear(folderTitle) ?: ""
            }
            val quality = inferQuality(baseName)
            val (playUrl, headers) = playableUrl(v)
            resultItems.add(TvMediaItem(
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
        // 点"电影"漏掉绝大多数 WebDAV 影片。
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
