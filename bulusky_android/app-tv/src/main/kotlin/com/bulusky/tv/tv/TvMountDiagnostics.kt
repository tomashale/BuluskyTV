package com.bulusky.tv.tv

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.bulusky.tv.core.PlaybackUrlSafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.FileInputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.net.ssl.SSLException

/**
 * 挂载诊断状态（统一枚举）：未检测不得显示通过，不支持不得显示故障。
 */
enum class TvDiagnosticStatus(val label: String) {
    PASSED("通过"),
    FAILED("失败"),
    UNSUPPORTED("不支持"),
    NOT_CHECKED("未检测"),
    PERMISSION_DENIED("权限不足"),
    PARTIAL("部分可用"),
    NETWORK_ERROR("网络异常"),
    TIMEOUT("超时")
}

/** 诊断逐项（每种挂载逐项真实探测，只读不做写入测试）。 */
enum class TvDiagnosticItemKind(val label: String) {
    CONNECTIVITY("连通性"),
    AUTHENTICATION("身份认证"),
    FILE_LISTING("文件列表"),
    METADATA("元数据"),
    DATA_READ("实际数据读取"),
    RANGE("Range 能力"),
    WRITE("写入")
}

/**
 * 单项诊断结果：状态、耗时、HTTP 状态码、可读原因、建议修复操作。
 * 原因/建议已脱敏（无密码/Token/Cookie/主机全址）。
 */
data class TvDiagnosticItem(
    val kind: TvDiagnosticItemKind,
    val status: TvDiagnosticStatus,
    val elapsedMs: Long? = null,
    val httpCode: Int? = null,
    val reason: String = "",
    val suggestion: String = ""
)

/**
 * 一次挂载诊断报告。[updatedMount] 为诊断中真登录刷新出的挂载
 * （新令牌），UI 批须落盘；为空表示未刷新。报告文本脱敏，
 * 不含服务器地址/账号/密码/Token/Cookie。
 */
data class TvMountDiagnosticReport(
    val mountId: String,
    val mountName: String,
    val mountTypeLabel: String,
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val items: List<TvDiagnosticItem>,
    val overall: TvDiagnosticStatus,
    val updatedMount: TvMount? = null
) {
    /** 脱敏 TXT 报告（UI 批负责页面展示与导出路径）。 */
    fun toTxt(): String {
        val format = java.text.SimpleDateFormat(
            "yyyy-MM-dd HH:mm:ss", java.util.Locale.US
        )
        return buildString {
            appendLine("Bulusky 挂载诊断报告")
            appendLine("挂载：$mountName（$mountTypeLabel）")
            appendLine("开始：${format.format(java.util.Date(startedAtMs))}")
            appendLine("结束：${format.format(java.util.Date(finishedAtMs))}")
            appendLine("总体：${overall.label}")
            appendLine("----------------------------------------")
            for (item in items) {
                append(item.kind.label).append("：").append(item.status.label)
                item.elapsedMs?.let { append("（${it}ms") }
                item.httpCode?.let {
                    append(if (item.elapsedMs != null) "，HTTP $it" else "（HTTP $it")
                }
                if (item.elapsedMs != null || item.httpCode != null) append("）")
                appendLine()
                if (item.reason.isNotBlank()) {
                    appendLine("  原因：${item.reason}")
                }
                if (item.suggestion.isNotBlank()) {
                    appendLine("  建议：${item.suggestion}")
                }
            }
            appendLine("----------------------------------------")
            appendLine("说明：本诊断为只读探测，不做写入测试；")
            appendLine("未覆盖长时间稳定性监测、写入闭环、视频首帧/长播（需真机）。")
        }
    }
}

/**
 * 挂载诊断引擎（协议适配与 UI 分离）：每种挂载逐项真实探测——
 * 连通性（DNS/TLS/状态码/响应时间）、身份认证（401 与 403 区分）、
 * 文件列表（根目录真实枚举，区分真空目录与接口错误）、元数据、
 * 实际数据读取（选真实文件/视频读少量字节校验）、Range 能力
 * （206 判定，只回 200 标部分可用/拖动受限）。写入只读口径标
 * 不支持/不适用。异步可取消；HTTP 探针有限重试退避（瞬时错误
 * 退避重试一次，认证不重试防账号锁定）。禁止模拟结果/固定成功：
 * 前置项失败时后续项标未检测，绝不冒充通过。
 */
object TvMountDiagnostics {

    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val ITEM_TIMEOUT_MS = 30_000L
    private const val RETRY_DELAY_MS = 800L
    private const val RANGE_PROBE_BYTES = 1024

    suspend fun diagnose(
        context: Context,
        mount: TvMount,
        onItem: ((TvDiagnosticItem) -> Unit)? = null
    ): TvMountDiagnosticReport = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val items = mutableListOf<TvDiagnosticItem>()
        var updatedMount: TvMount? = null

        suspend fun emit(item: TvDiagnosticItem) {
            currentCoroutineContext().ensureActive()
            val sanitized = item.copy(
                reason = tvSanitizeStatus(mount, item.reason),
                suggestion = tvSanitizeStatus(mount, item.suggestion)
            )
            items.add(sanitized)
            onItem?.invoke(sanitized)
        }

        when (mount.type) {
            TvMountType.WEBDAV -> diagnoseWebDav(context, mount, ::emit)
            TvMountType.EMBY, TvMountType.JELLYFIN, TvMountType.FEINIU,
            TvMountType.ZSPACE, TvMountType.UGREEN ->
                updatedMount = diagnoseMediaServer(context, mount, ::emit)
            TvMountType.SMB -> diagnoseSmb(mount, ::emit)
            TvMountType.LOCAL -> diagnoseLocal(context, mount, ::emit)
        }
        emit(
            TvDiagnosticItem(
                TvDiagnosticItemKind.WRITE,
                TvDiagnosticStatus.UNSUPPORTED,
                reason = "只读诊断，不做写入测试",
                suggestion = "不适用"
            )
        )
        TvMountDiagnosticReport(
            mountId = mount.id,
            mountName = mount.displayName(),
            mountTypeLabel = mount.type.label,
            startedAtMs = startedAt,
            finishedAtMs = System.currentTimeMillis(),
            items = items.toList(),
            overall = computeOverall(items),
            updatedMount = updatedMount
        )
    }

    /**
     * 总体状态：写入项不计；失败 > 网络异常 > 超时 > 权限不足 >
     * 部分可用；核心项不支持（如 SMB 读取未接通）但连通时标
     * 部分可用，不标故障；全未检测标未检测，不标通过。
     */
    internal fun computeOverall(items: List<TvDiagnosticItem>): TvDiagnosticStatus {
        val core = items.filter { it.kind != TvDiagnosticItemKind.WRITE }
        if (core.isEmpty()) return TvDiagnosticStatus.NOT_CHECKED
        val statuses = core.map { it.status }
        return when {
            TvDiagnosticStatus.FAILED in statuses -> TvDiagnosticStatus.FAILED
            TvDiagnosticStatus.NETWORK_ERROR in statuses ->
                TvDiagnosticStatus.NETWORK_ERROR
            TvDiagnosticStatus.TIMEOUT in statuses -> TvDiagnosticStatus.TIMEOUT
            TvDiagnosticStatus.PERMISSION_DENIED in statuses ->
                TvDiagnosticStatus.PERMISSION_DENIED
            TvDiagnosticStatus.PARTIAL in statuses -> TvDiagnosticStatus.PARTIAL
            statuses.all { it == TvDiagnosticStatus.NOT_CHECKED } ->
                TvDiagnosticStatus.NOT_CHECKED
            TvDiagnosticStatus.UNSUPPORTED in statuses ->
                if (TvDiagnosticStatus.PASSED in statuses) {
                    TvDiagnosticStatus.PARTIAL
                } else {
                    TvDiagnosticStatus.UNSUPPORTED
                }
            else -> TvDiagnosticStatus.PASSED
        }
    }

    // ---------- HTTP 探针（手动重定向剥敏感头、Digest 应答、限读） ----------

    private data class ProbeResult(
        val code: Int?,
        val headers: Map<String, String>,
        val body: ByteArray,
        val elapsedMs: Long,
        val error: Throwable?
    )

    private suspend fun httpProbeWithRetry(
        mount: TvMount,
        url: String,
        headers: Map<String, String> = emptyMap(),
        range: String? = null,
        maxBytes: Int = 64 * 1024,
        digestUsername: String = "",
        digestPassword: String = ""
    ): ProbeResult {
        val first = httpProbe(
            mount, url, headers, range, maxBytes, digestUsername, digestPassword
        )
        val transient = first.error is SocketTimeoutException ||
            first.error is ConnectException ||
            first.error is UnknownHostException ||
            first.code == 429 ||
            (first.code != null && first.code in 500..599)
        if (!transient) return first
        currentCoroutineContext().ensureActive()
        delay(RETRY_DELAY_MS)
        currentCoroutineContext().ensureActive()
        return httpProbe(
            mount, url, headers, range, maxBytes, digestUsername, digestPassword
        )
    }

    private fun httpProbe(
        mount: TvMount,
        url: String,
        headers: Map<String, String>,
        range: String?,
        maxBytes: Int,
        digestUsername: String,
        digestPassword: String
    ): ProbeResult {
        val started = System.currentTimeMillis()
        var currentUrl = url
        var redirects = 0
        var digestRetried = false
        var extraAuth: String? = null
        while (true) {
            try {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    val keepSensitive = redirects == 0 ||
                        PlaybackUrlSafety.isSameOrigin(url, currentUrl) ||
                        isHttpToHttpsUpgrade(url, currentUrl)
                    headers.forEach { (k, v) ->
                        if (keepSensitive ||
                            !PlaybackUrlSafety.isSensitiveHeader(k)
                        ) {
                            setRequestProperty(k, v)
                        }
                    }
                    if (extraAuth != null && keepSensitive) {
                        setRequestProperty("Authorization", extraAuth)
                    }
                    if (range != null) setRequestProperty("Range", range)
                    if (!mount.verifyCert &&
                        this is javax.net.ssl.HttpsURLConnection
                    ) {
                        val trustAll = arrayOf<javax.net.ssl.TrustManager>(
                            object : javax.net.ssl.X509TrustManager {
                                override fun checkClientTrusted(
                                    chain: Array<out java.security.cert.X509Certificate>?,
                                    authType: String?
                                ) = Unit

                                override fun checkServerTrusted(
                                    chain: Array<out java.security.cert.X509Certificate>?,
                                    authType: String?
                                ) = Unit

                                override fun getAcceptedIssuers() =
                                    emptyArray<java.security.cert.X509Certificate>()
                            }
                        )
                        val ctx = javax.net.ssl.SSLContext.getInstance("TLS")
                        ctx.init(null, trustAll, SecureRandom())
                        sslSocketFactory = ctx.socketFactory
                        hostnameVerifier =
                            javax.net.ssl.HostnameVerifier { _, _ -> true }
                    }
                }
                try {
                    val code = conn.responseCode
                    val responseHeaders = mutableMapOf<String, String>()
                    conn.headerFields.forEach { (name, values) ->
                        if (name != null && values.isNotEmpty()) {
                            responseHeaders[name.lowercase()] =
                                values.joinToString(",")
                        }
                    }
                    if (code in listOf(301, 302, 303, 307, 308)) {
                        val location = conn.getHeaderField("Location")
                            ?.trim().orEmpty()
                        if (location.isNotEmpty() && redirects < 3) {
                            val next = URI(currentUrl).resolve(
                                encodeLocation(location)
                            ).toASCIIString()
                            if (!PlaybackUrlSafety.isHttpUrl(next)) {
                                return ProbeResult(
                                    code, responseHeaders, ByteArray(0),
                                    System.currentTimeMillis() - started, null
                                )
                            }
                            currentUrl = next
                            redirects++
                            continue
                        }
                    }
                    // Digest 挑战真应答一次（WebDAV Digest-only 服务器）。
                    if (code == 401 && !digestRetried &&
                        digestUsername.isNotBlank()
                    ) {
                        val challenge = responseHeaders["www-authenticate"]
                        val digestAuth = challenge?.let {
                            digestAuthorization(
                                it, digestUsername, digestPassword, currentUrl
                            )
                        }
                        if (digestAuth != null) {
                            digestRetried = true
                            extraAuth = digestAuth
                            continue
                        }
                    }
                    val stream = if (code in 200..299) {
                        conn.inputStream
                    } else {
                        conn.errorStream
                    }
                    val body = readLimited(stream, maxBytes)
                    return ProbeResult(
                        code, responseHeaders, body,
                        System.currentTimeMillis() - started, null
                    )
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                return ProbeResult(
                    null, emptyMap(), ByteArray(0),
                    System.currentTimeMillis() - started, e
                )
            }
        }
    }

    private fun readLimited(stream: java.io.InputStream?, maxBytes: Int): ByteArray {
        if (stream == null) return ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        stream.use { input ->
            while (out.size() <= maxBytes) {
                val read = input.read(
                    buffer, 0, minOf(buffer.size, maxBytes + 1 - out.size())
                )
                if (read < 0) break
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    private fun isHttpToHttpsUpgrade(from: String, to: String): Boolean {
        val a = runCatching { URI(from) }.getOrNull() ?: return false
        val b = runCatching { URI(to) }.getOrNull() ?: return false
        return a.scheme.equals("http", true) &&
            b.scheme.equals("https", true) &&
            !a.host.isNullOrBlank() && a.host.equals(b.host, true)
    }

    private fun encodeLocation(location: String): String =
        buildString(location.length) {
            for (ch in location.substringBefore('#')) {
                if (ch.code > 0x7F || ch == ' ') {
                    for (b in ch.toString().toByteArray(Charsets.UTF_8)) {
                        append('%').append("%02X".format(b.toInt() and 0xFF))
                    }
                } else {
                    append(ch)
                }
            }
        }

    /** 最小 Digest 应答（MD5/SHA-256，qop=auth）；解析失败返回 null。 */
    private fun digestAuthorization(
        challengeHeader: String,
        username: String,
        password: String,
        url: String
    ): String? {
        val digestIdx = Regex("(?i)(^|,)\\s*Digest\\s+")
            .find(challengeHeader)?.range?.last ?: return null
        val params = mutableMapOf<String, String>()
        for (match in Regex("""(\w+)\s*=\s*(?:"([^"]*)"|([^,]+))""")
            .findAll(challengeHeader.substring(digestIdx))) {
            params[match.groupValues[1].lowercase()] =
                match.groupValues[2].ifEmpty { match.groupValues[3] }.trim()
        }
        val realm = params["realm"].orEmpty()
        val nonce = params["nonce"].orEmpty()
        if (nonce.isEmpty()) return null
        val qopOptions = params["qop"]?.lowercase()
            ?.split(',')?.map { it.trim() }.orEmpty()
        val qop = when {
            params["qop"] == null -> null
            qopOptions.contains("auth") -> "auth"
            else -> return null
        }
        val algorithm = params["algorithm"]?.trim().orEmpty().ifEmpty { "MD5" }
        val hashName = when {
            algorithm.lowercase().startsWith("sha-256") -> "SHA-256"
            algorithm.lowercase().startsWith("md5") -> "MD5"
            else -> return null
        }
        fun hash(value: String): String =
            MessageDigest.getInstance(hashName)
                .digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        val cnonceBytes = ByteArray(8)
        SecureRandom().nextBytes(cnonceBytes)
        val cnonce = cnonceBytes.joinToString("") { "%02x".format(it) }
        var ha1 = hash("$username:$realm:$password")
        if (algorithm.lowercase().endsWith("-sess")) {
            ha1 = hash("$ha1:$nonce:$cnonce")
        }
        val uri = runCatching {
            val parsed = URI(url)
            parsed.rawPath.orEmpty().ifEmpty { "/" } +
                (parsed.rawQuery?.let { "?$it" } ?: "")
        }.getOrDefault("/")
        val ha2 = hash("GET:$uri")
        val nc = "00000001"
        val response = if (qop != null) {
            hash("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
        } else {
            hash("$ha1:$nonce:$ha2")
        }
        fun esc(value: String): String =
            value.replace("\\", "\\\\").replace("\"", "\\\"")
        return buildString {
            append("Digest username=\"").append(esc(username)).append('"')
            append(", realm=\"").append(esc(realm)).append('"')
            append(", nonce=\"").append(esc(nonce)).append('"')
            append(", uri=\"").append(esc(uri)).append('"')
            append(", algorithm=").append(algorithm)
            append(", response=\"").append(response).append('"')
            if (qop != null) {
                append(", qop=").append(qop)
                append(", nc=").append(nc)
                append(", cnonce=\"").append(cnonce).append('"')
            }
            val opaque = params["opaque"]
            if (!opaque.isNullOrEmpty()) {
                append(", opaque=\"").append(esc(opaque)).append('"')
            }
        }
    }

    /** 探针异常/状态码 -> 诊断项（401 失败与 403 权限不足区分）。 */
    private fun itemForProbeFailure(
        kind: TvDiagnosticItemKind,
        probe: ProbeResult,
        action: String
    ): TvDiagnosticItem {
        val error = probe.error
        if (error != null) {
            return when (error) {
                is SocketTimeoutException -> TvDiagnosticItem(
                    kind, TvDiagnosticStatus.TIMEOUT, probe.elapsedMs,
                    reason = "$action 超时",
                    suggestion = "检查网络与服务器负载，稍后重试"
                )
                is UnknownHostException -> TvDiagnosticItem(
                    kind, TvDiagnosticStatus.NETWORK_ERROR, probe.elapsedMs,
                    reason = "地址无法解析（DNS 失败）",
                    suggestion = "检查填写的地址与网络 DNS"
                )
                is ConnectException -> TvDiagnosticItem(
                    kind, TvDiagnosticStatus.NETWORK_ERROR, probe.elapsedMs,
                    reason = "连接被拒绝",
                    suggestion = "检查服务是否开启、端口是否正确、防火墙是否放行"
                )
                is SSLException -> TvDiagnosticItem(
                    kind, TvDiagnosticStatus.FAILED, probe.elapsedMs,
                    reason = "TLS 证书校验失败",
                    suggestion = "检查服务器证书，或在挂载设置中关闭证书校验后重试"
                )
                else -> TvDiagnosticItem(
                    kind, TvDiagnosticStatus.NETWORK_ERROR, probe.elapsedMs,
                    reason = "$action 连接失败",
                    suggestion = "检查网络与填写内容后重试"
                )
            }
        }
        val code = probe.code ?: 0
        return when {
            code == 401 -> TvDiagnosticItem(
                kind, TvDiagnosticStatus.FAILED, probe.elapsedMs, code,
                reason = "$action 认证失败（账号或密码不正确或登录已失效）",
                suggestion = "重新填写账号密码并重新登录"
            )
            code == 403 -> TvDiagnosticItem(
                kind, TvDiagnosticStatus.PERMISSION_DENIED, probe.elapsedMs, code,
                reason = "$action 权限不足（服务器拒绝访问）",
                suggestion = "检查账号权限与共享/媒体库授权范围"
            )
            code == 404 -> TvDiagnosticItem(
                kind, TvDiagnosticStatus.FAILED, probe.elapsedMs, code,
                reason = "$action 路径不存在",
                suggestion = "确认服务已开启且地址路径正确"
            )
            code == 429 -> TvDiagnosticItem(
                kind, TvDiagnosticStatus.PARTIAL, probe.elapsedMs, code,
                reason = "$action 请求过于频繁",
                suggestion = "稍后重试，避免短时间反复扫描"
            )
            code in 500..599 -> TvDiagnosticItem(
                kind, TvDiagnosticStatus.FAILED, probe.elapsedMs, code,
                reason = "服务器内部错误",
                suggestion = "查看服务器日志，稍后重试"
            )
            else -> TvDiagnosticItem(
                kind, TvDiagnosticStatus.FAILED, probe.elapsedMs, code,
                reason = "$action 失败，服务器响应异常",
                suggestion = "检查地址、端口与服务状态"
            )
        }
    }

    private fun notChecked(
        kind: TvDiagnosticItemKind,
        reason: String
    ): TvDiagnosticItem = TvDiagnosticItem(
        kind, TvDiagnosticStatus.NOT_CHECKED,
        reason = reason,
        suggestion = "先修复前置项后重新诊断"
    )

    // ---------- 媒体服务器（Emby/Jellyfin/飞牛/极空间/绿联） ----------

    private suspend fun diagnoseMediaServer(
        context: Context,
        mount: TvMount,
        emit: suspend (TvDiagnosticItem) -> Unit
    ): TvMount? {
        val root = TvMediaServerClient.apiRoot(mount)
        if (root.isBlank()) {
            emit(
                TvDiagnosticItem(
                    TvDiagnosticItemKind.CONNECTIVITY,
                    TvDiagnosticStatus.FAILED,
                    reason = "未填写服务器地址",
                    suggestion = "填写服务器地址后重新诊断"
                )
            )
            for (kind in listOf(
                TvDiagnosticItemKind.AUTHENTICATION,
                TvDiagnosticItemKind.FILE_LISTING,
                TvDiagnosticItemKind.METADATA,
                TvDiagnosticItemKind.DATA_READ,
                TvDiagnosticItemKind.RANGE
            )) {
                emit(notChecked(kind, "地址未填写，未检测"))
            }
            return null
        }
        // 连通性：公开信息接口（无需认证），记状态码与响应时间。
        val connProbe = httpProbeWithRetry(mount, "$root/System/Info/Public")
        val connCode = connProbe.code
        val reachable = connProbe.error == null && connCode != null &&
            connCode !in 500..599
        emit(
            when {
                connProbe.error != null -> itemForProbeFailure(
                    TvDiagnosticItemKind.CONNECTIVITY, connProbe, "连通性检测"
                )
                connCode in 200..299 -> TvDiagnosticItem(
                    TvDiagnosticItemKind.CONNECTIVITY,
                    TvDiagnosticStatus.PASSED,
                    connProbe.elapsedMs, connCode,
                    reason = "服务器可达，公开信息接口响应正常"
                )
                connCode == 401 || connCode == 403 -> TvDiagnosticItem(
                    TvDiagnosticItemKind.CONNECTIVITY,
                    TvDiagnosticStatus.PASSED,
                    connProbe.elapsedMs, connCode,
                    reason = "服务器可达（接口需要认证）"
                )
                connCode == 404 -> TvDiagnosticItem(
                    TvDiagnosticItemKind.CONNECTIVITY,
                    TvDiagnosticStatus.FAILED,
                    connProbe.elapsedMs, connCode,
                    reason = "服务器可达但媒体库接口路径不存在",
                    suggestion = if (mount.type == TvMountType.FEINIU) {
                        "确认飞牛影视已开启且端口为 8005（Emby 兼容接口）"
                    } else {
                        "确认已开启媒体库服务且地址路径正确"
                    }
                )
                else -> itemForProbeFailure(
                    TvDiagnosticItemKind.CONNECTIVITY, connProbe, "连通性检测"
                )
            }
        )
        if (!reachable) {
            for (kind in listOf(
                TvDiagnosticItemKind.AUTHENTICATION,
                TvDiagnosticItemKind.FILE_LISTING,
                TvDiagnosticItemKind.METADATA,
                TvDiagnosticItemKind.DATA_READ,
                TvDiagnosticItemKind.RANGE
            )) {
                emit(notChecked(kind, "连通性未通过，未检测"))
            }
            return null
        }
        // 身份认证：真登录（不重试防锁定），401 与 403 区分。
        val authStarted = System.currentTimeMillis()
        val loginResult = withTimeoutOrNull(ITEM_TIMEOUT_MS) {
            TvMediaServerClient.login(mount, context)
        }
        if (loginResult == null) {
            emit(
                TvDiagnosticItem(
                    TvDiagnosticItemKind.AUTHENTICATION,
                    TvDiagnosticStatus.TIMEOUT,
                    System.currentTimeMillis() - authStarted,
                    reason = "登录超时",
                    suggestion = "检查网络与服务器负载，稍后重试"
                )
            )
            for (kind in listOf(
                TvDiagnosticItemKind.FILE_LISTING,
                TvDiagnosticItemKind.METADATA,
                TvDiagnosticItemKind.DATA_READ,
                TvDiagnosticItemKind.RANGE
            )) {
                emit(notChecked(kind, "认证未通过，未检测"))
            }
            return null
        }
        val (loggedIn, loginMsg) = loginResult
        if (loggedIn == null) {
            val code = Regex("HTTP (\\d{3})").find(loginMsg)
                ?.groupValues?.get(1)?.toIntOrNull()
            emit(
                TvDiagnosticItem(
                    TvDiagnosticItemKind.AUTHENTICATION,
                    when (code) {
                        403 -> TvDiagnosticStatus.PERMISSION_DENIED
                        429 -> TvDiagnosticStatus.PARTIAL
                        else -> TvDiagnosticStatus.FAILED
                    },
                    System.currentTimeMillis() - authStarted, code,
                    reason = loginMsg,
                    suggestion = when (code) {
                        401 -> "重新填写账号密码"
                        403 -> "检查账号权限与媒体库授权范围"
                        404 -> "确认媒体库服务已开启且地址路径正确"
                        429 -> "稍后重试"
                        else -> "检查账号、地址与服务状态"
                    }
                )
            )
            for (kind in listOf(
                TvDiagnosticItemKind.FILE_LISTING,
                TvDiagnosticItemKind.METADATA,
                TvDiagnosticItemKind.DATA_READ,
                TvDiagnosticItemKind.RANGE
            )) {
                emit(notChecked(kind, "认证未通过，未检测"))
            }
            return null
        }
        emit(
            TvDiagnosticItem(
                TvDiagnosticItemKind.AUTHENTICATION,
                TvDiagnosticStatus.PASSED,
                System.currentTimeMillis() - authStarted,
                reason = "登录成功，令牌有效"
            )
        )
        val active = loggedIn
        val activeRoot = TvMediaServerClient.apiRoot(active)
        // 文件列表：小样本真实枚举，区分真空库与接口错误。
        val listProbe = httpProbeWithRetry(
            active,
            TvMediaServerClient.itemsPageUrl(active, activeRoot, 0, 5),
            headers = TvMediaServerClient.authHeader(active),
            maxBytes = 512 * 1024
        )
        var firstItem: JSONObject? = null
        var playableId: String? = null
        var seriesId: String? = null
        val listCode = listProbe.code
        if (listProbe.error == null && listCode != null &&
            listCode in 200..299
        ) {
            val page = runCatching {
                JSONObject(String(listProbe.body, Charsets.UTF_8))
            }.getOrNull()
            val items = page?.optJSONArray("Items")
            if (page == null || items == null) {
                emit(
                    TvDiagnosticItem(
                        TvDiagnosticItemKind.FILE_LISTING,
                        TvDiagnosticStatus.FAILED,
                        listProbe.elapsedMs, listCode,
                        reason = "列表接口返回内容无法解析",
                        suggestion = "确认服务器版本与接口兼容性"
                    )
                )
            } else {
                val total = page.optInt("TotalRecordCount", items.length())
                emit(
                    TvDiagnosticItem(
                        TvDiagnosticItemKind.FILE_LISTING,
                        TvDiagnosticStatus.PASSED,
                        listProbe.elapsedMs, listCode,
                        reason = if (total == 0) {
                            "列表接口正常，影视库为真空（0 条）"
                        } else {
                            "列表接口正常，共 $total 条"
                        }
                    )
                )
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    if (firstItem == null) firstItem = item
                    when {
                        item.optString("Type").equals("Movie", true) &&
                            playableId == null ->
                            playableId = item.optString("Id")
                                .takeIf { it.isNotBlank() }
                        item.optString("Type").equals("Series", true) &&
                            seriesId == null ->
                            seriesId = item.optString("Id")
                                .takeIf { it.isNotBlank() }
                    }
                }
            }
        } else {
            emit(
                itemForProbeFailure(
                    TvDiagnosticItemKind.FILE_LISTING, listProbe, "文件列表"
                )
            )
        }
        // 元数据：首条真实字段完整度；无条目未检测，不标通过。
        val sample = firstItem
        if (sample == null) {
            emit(notChecked(TvDiagnosticItemKind.METADATA, "无条目可查，未检测"))
        } else {
            val present = mutableListOf<String>()
            if (sample.optString("Overview").isNotBlank()) present.add("简介")
            if ((sample.optJSONArray("Genres")?.length() ?: 0) > 0) {
                present.add("类型")
            }
            if (sample.optJSONObject("ImageTags")
                    ?.optString("Primary")?.isNotBlank() == true ||
                sample.optString("PrimaryImageTag").isNotBlank()
            ) {
                present.add("海报")
            }
            if (sample.optInt("ProductionYear", 0) > 0) present.add("年份")
            emit(
                if (present.isNotEmpty()) {
                    TvDiagnosticItem(
                        TvDiagnosticItemKind.METADATA,
                        TvDiagnosticStatus.PASSED,
                        reason = "元数据字段真实存在：${present.joinToString("、")}"
                    )
                } else {
                    TvDiagnosticItem(
                        TvDiagnosticItemKind.METADATA,
                        TvDiagnosticStatus.PARTIAL,
                        reason = "条目缺少简介/类型/海报/年份等元数据",
                        suggestion = "在服务器端刮削元数据后重新诊断"
                    )
                }
            )
        }
        // 实际数据读取 + Range：选真实影片/剧集读 1KB。
        if (playableId == null && seriesId != null) {
            val epUrl = if (active.type == TvMountType.JELLYFIN) {
                "$activeRoot/Shows/$seriesId/Episodes" +
                    "?userId=${active.userId}&isMissing=false&startIndex=0&limit=1"
            } else {
                "$activeRoot/Shows/$seriesId/Episodes" +
                    "?UserId=${active.userId}&IsMissing=false&StartIndex=0&Limit=1"
            }
            val epProbe = httpProbeWithRetry(
                active, epUrl,
                headers = TvMediaServerClient.authHeader(active),
                maxBytes = 256 * 1024
            )
            if (epProbe.error == null && epProbe.code in 200..299) {
                playableId = runCatching {
                    JSONObject(String(epProbe.body, Charsets.UTF_8))
                        .optJSONArray("Items")?.optJSONObject(0)
                        ?.optString("Id")?.takeIf { it.isNotBlank() }
                }.getOrNull()
            }
        }
        if (playableId == null) {
            emit(notChecked(TvDiagnosticItemKind.DATA_READ, "无可播条目，未检测"))
            emit(notChecked(TvDiagnosticItemKind.RANGE, "无可播条目，未检测"))
            return active
        }
        emitRangeProbe(
            active,
            "$activeRoot/Videos/$playableId/stream?static=true",
            TvMediaServerClient.authHeader(active),
            digestUsername = "",
            digestPassword = "",
            emit = emit
        )
        return active
    }

    /** 数据读取 + Range 两项共用一次 Range 探针（206/200 区分）。 */
    private suspend fun emitRangeProbe(
        mount: TvMount,
        url: String,
        headers: Map<String, String>,
        digestUsername: String,
        digestPassword: String,
        emit: suspend (TvDiagnosticItem) -> Unit
    ) {
        val probe = httpProbeWithRetry(
            mount, url, headers = headers,
            range = "bytes=0-${RANGE_PROBE_BYTES - 1}",
            maxBytes = RANGE_PROBE_BYTES * 2,
            digestUsername = digestUsername,
            digestPassword = digestPassword
        )
        val code = probe.code
        when {
            probe.error != null -> {
                emit(itemForProbeFailure(
                    TvDiagnosticItemKind.DATA_READ, probe, "数据读取"
                ))
                emit(notChecked(TvDiagnosticItemKind.RANGE, "数据读取失败，未检测"))
            }
            code == 206 -> {
                emit(
                    if (probe.body.isNotEmpty()) {
                        TvDiagnosticItem(
                            TvDiagnosticItemKind.DATA_READ,
                            TvDiagnosticStatus.PASSED,
                            probe.elapsedMs, code,
                            reason = "真实读取 ${probe.body.size} 字节成功"
                        )
                    } else {
                        TvDiagnosticItem(
                            TvDiagnosticItemKind.DATA_READ,
                            TvDiagnosticStatus.FAILED,
                            probe.elapsedMs, code,
                            reason = "服务器返回空数据",
                            suggestion = "检查文件是否完整、存储是否在线"
                        )
                    }
                )
                emit(
                    TvDiagnosticItem(
                        TvDiagnosticItemKind.RANGE,
                        TvDiagnosticStatus.PASSED,
                        probe.elapsedMs, code,
                        reason = "支持 Range（206 Partial Content），拖动可用"
                    )
                )
            }
            code != null && code in 200..299 -> {
                emit(
                    if (probe.body.isNotEmpty()) {
                        TvDiagnosticItem(
                            TvDiagnosticItemKind.DATA_READ,
                            TvDiagnosticStatus.PASSED,
                            probe.elapsedMs, code,
                            reason = "真实读取 ${probe.body.size} 字节成功"
                        )
                    } else {
                        TvDiagnosticItem(
                            TvDiagnosticItemKind.DATA_READ,
                            TvDiagnosticStatus.FAILED,
                            probe.elapsedMs, code,
                            reason = "服务器返回空数据",
                            suggestion = "检查文件是否完整、存储是否在线"
                        )
                    }
                )
                emit(
                    TvDiagnosticItem(
                        TvDiagnosticItemKind.RANGE,
                        TvDiagnosticStatus.PARTIAL,
                        probe.elapsedMs, code,
                        reason = "Range 请求只回 200，拖动/断点续播受限",
                        suggestion = "检查服务器/反代是否支持 Range 请求"
                    )
                )
            }
            else -> {
                emit(itemForProbeFailure(
                    TvDiagnosticItemKind.DATA_READ, probe, "数据读取"
                ))
                emit(notChecked(TvDiagnosticItemKind.RANGE, "数据读取失败，未检测"))
            }
        }
    }

    // ---------- WebDAV ----------

    private suspend fun diagnoseWebDav(
        context: Context,
        mount: TvMount,
        emit: suspend (TvDiagnosticItem) -> Unit
    ) {
        val cfg = mount.toWebDavConfig()
        val target = cfg.normalizedTarget()
        if (target == null) {
            emit(
                TvDiagnosticItem(
                    TvDiagnosticItemKind.CONNECTIVITY,
                    TvDiagnosticStatus.FAILED,
                    reason = "服务器地址不合法",
                    suggestion = "检查地址与端口填写"
                )
            )
            for (kind in listOf(
                TvDiagnosticItemKind.AUTHENTICATION,
                TvDiagnosticItemKind.FILE_LISTING,
                TvDiagnosticItemKind.METADATA,
                TvDiagnosticItemKind.DATA_READ,
                TvDiagnosticItemKind.RANGE
            )) {
                emit(notChecked(kind, "地址不合法，未检测"))
            }
            return
        }
        // 连通性 + 认证：扫描器连通测试（真 PROPFIND，Digest 真支持）。
        val testStarted = System.currentTimeMillis()
        val test = withTimeoutOrNull(ITEM_TIMEOUT_MS) {
            TvWebDavScanner.testConnectionDetailed(cfg, context)
        }
        val testElapsed = System.currentTimeMillis() - testStarted
        if (test == null) {
            emit(
                TvDiagnosticItem(
                    TvDiagnosticItemKind.CONNECTIVITY,
                    TvDiagnosticStatus.TIMEOUT, testElapsed,
                    reason = "连通性检测超时",
                    suggestion = "检查网络与服务器负载，稍后重试"
                )
            )
            for (kind in listOf(
                TvDiagnosticItemKind.AUTHENTICATION,
                TvDiagnosticItemKind.FILE_LISTING,
                TvDiagnosticItemKind.METADATA,
                TvDiagnosticItemKind.DATA_READ,
                TvDiagnosticItemKind.RANGE
            )) {
                emit(notChecked(kind, "连通性超时，未检测"))
            }
            return
        }
        if (!test.ok) {
            val diag = test.diagnostic
            when (diag.kind) {
                TvWebDavErrorKind.AUTH -> {
                    emit(
                        TvDiagnosticItem(
                            TvDiagnosticItemKind.CONNECTIVITY,
                            TvDiagnosticStatus.PASSED, testElapsed, diag.httpCode,
                            reason = "服务器可达（需要认证）"
                        )
                    )
                    emit(
                        TvDiagnosticItem(
                            TvDiagnosticItemKind.AUTHENTICATION,
                            if (diag.httpCode == 403) {
                                TvDiagnosticStatus.PERMISSION_DENIED
                            } else {
                                TvDiagnosticStatus.FAILED
                            },
                            testElapsed, diag.httpCode,
                            reason = diag.message,
                            suggestion = if (diag.httpCode == 403) {
                                "检查账号权限与共享授权范围"
                            } else {
                                "重新填写账号密码"
                            }
                        )
                    )
                }
                TvWebDavErrorKind.TIMEOUT -> {
                    emit(
                        TvDiagnosticItem(
                            TvDiagnosticItemKind.CONNECTIVITY,
                            TvDiagnosticStatus.TIMEOUT, testElapsed, diag.httpCode,
                            reason = diag.message,
                            suggestion = "检查网络与服务器负载，稍后重试"
                        )
                    )
                    emit(notChecked(
                        TvDiagnosticItemKind.AUTHENTICATION, "连通性超时，未检测"
                    ))
                }
                TvWebDavErrorKind.NETWORK,
                TvWebDavErrorKind.INVALID_ADDRESS -> {
                    emit(
                        TvDiagnosticItem(
                            TvDiagnosticItemKind.CONNECTIVITY,
                            TvDiagnosticStatus.NETWORK_ERROR,
                            testElapsed, diag.httpCode,
                            reason = diag.message,
                            suggestion = "检查地址、端口、服务是否开启与防火墙"
                        )
                    )
                    emit(notChecked(
                        TvDiagnosticItemKind.AUTHENTICATION, "连通性未通过，未检测"
                    ))
                }
                TvWebDavErrorKind.CERTIFICATE -> {
                    emit(
                        TvDiagnosticItem(
                            TvDiagnosticItemKind.CONNECTIVITY,
                            TvDiagnosticStatus.FAILED, testElapsed, diag.httpCode,
                            reason = diag.message,
                            suggestion = "检查服务器证书，或关闭证书校验后重试"
                        )
                    )
                    emit(notChecked(
                        TvDiagnosticItemKind.AUTHENTICATION, "证书校验失败，未检测"
                    ))
                }
                else -> {
                    emit(
                        TvDiagnosticItem(
                            TvDiagnosticItemKind.CONNECTIVITY,
                            TvDiagnosticStatus.FAILED, testElapsed, diag.httpCode,
                            reason = diag.message,
                            suggestion = "检查路径（常见为 /dav）与 WebDAV 服务是否开启"
                        )
                    )
                    emit(notChecked(
                        TvDiagnosticItemKind.AUTHENTICATION, "连通性未通过，未检测"
                    ))
                }
            }
            for (kind in listOf(
                TvDiagnosticItemKind.FILE_LISTING,
                TvDiagnosticItemKind.METADATA,
                TvDiagnosticItemKind.DATA_READ,
                TvDiagnosticItemKind.RANGE
            )) {
                emit(notChecked(kind, "前置项未通过，未检测"))
            }
            return
        }
        emit(
            TvDiagnosticItem(
                TvDiagnosticItemKind.CONNECTIVITY,
                TvDiagnosticStatus.PASSED, testElapsed,
                reason = "WebDAV 服务可达，目录接口响应正常"
            )
        )
        emit(
            TvDiagnosticItem(
                TvDiagnosticItemKind.AUTHENTICATION,
                TvDiagnosticStatus.PASSED, testElapsed,
                reason = if (target.username.isBlank()) {
                    "服务器未要求认证或匿名可访问"
                } else {
                    "凭据有效，目录请求鉴权通过"
                }
            )
        )
        // 文件列表：根目录真实枚举（深度 0），区分真空与接口错误。
        val effectiveCfg = test.resolvedConfig ?: cfg
        val scanStarted = System.currentTimeMillis()
        val scan = withTimeoutOrNull(ITEM_TIMEOUT_MS) {
            TvWebDavScanner.scanIncremental(
                effectiveCfg, maxDepth = 0, concurrency = 2, context = context
            )
        }
        val scanElapsed = System.currentTimeMillis() - scanStarted
        if (scan == null) {
            emit(
                TvDiagnosticItem(
                    TvDiagnosticItemKind.FILE_LISTING,
                    TvDiagnosticStatus.TIMEOUT, scanElapsed,
                    reason = "根目录枚举超时",
                    suggestion = "根目录文件过多或服务器响应慢，稍后重试"
                )
            )
            for (kind in listOf(
                TvDiagnosticItemKind.METADATA,
                TvDiagnosticItemKind.DATA_READ,
                TvDiagnosticItemKind.RANGE
            )) {
                emit(notChecked(kind, "列表未完成，未检测"))
            }
            return
        }
        when (scan.status) {
            TvWebDavScanStatus.FAILED -> emit(
                TvDiagnosticItem(
                    TvDiagnosticItemKind.FILE_LISTING,
                    TvDiagnosticStatus.FAILED, scanElapsed,
                    scan.diagnostic.httpCode,
                    reason = scan.diagnostic.message,
                    suggestion = "检查路径与账号权限"
                )
            )
            TvWebDavScanStatus.PARTIAL -> emit(
                TvDiagnosticItem(
                    TvDiagnosticItemKind.FILE_LISTING,
                    TvDiagnosticStatus.PARTIAL, scanElapsed,
                    scan.firstFailure?.httpCode,
                    reason = "根目录枚举部分失败，已发现 ${scan.items.size} 条",
                    suggestion = "检查部分目录权限后重新诊断"
                )
            )
            TvWebDavScanStatus.SUCCESS -> emit(
                TvDiagnosticItem(
                    TvDiagnosticItemKind.FILE_LISTING,
                    TvDiagnosticStatus.PASSED, scanElapsed,
                    reason = if (scan.items.isEmpty()) {
                        "根目录枚举正常，为真空目录（无视频文件）"
                    } else {
                        "根目录枚举正常，发现 ${scan.items.size} 条"
                    }
                )
            )
        }
        val sample = scan.items.firstOrNull()
        if (sample == null) {
            emit(notChecked(TvDiagnosticItemKind.METADATA, "无条目可查，未检测"))
            emit(notChecked(TvDiagnosticItemKind.DATA_READ, "无文件可读，未检测"))
            emit(notChecked(TvDiagnosticItemKind.RANGE, "无文件可读，未检测"))
            return
        }
        val present = mutableListOf<String>()
        if (sample.posterUrl.isNotBlank()) present.add("海报")
        if (sample.year.isNotBlank()) present.add("年份")
        if (sample.overview.isNotBlank()) present.add("简介")
        if (sample.rating.isNotBlank()) present.add("评分")
        emit(
            if (present.isNotEmpty()) {
                TvDiagnosticItem(
                    TvDiagnosticItemKind.METADATA,
                    TvDiagnosticStatus.PASSED,
                    reason = "元数据字段真实存在：${present.joinToString("、")}"
                )
            } else {
                TvDiagnosticItem(
                    TvDiagnosticItemKind.METADATA,
                    TvDiagnosticStatus.PARTIAL,
                    reason = "未发现海报/NFO 元数据",
                    suggestion = "在影片同目录放 poster 海报与 .nfo 文件"
                )
            }
        )
        val playUrl = sample.playUrl
        if (!PlaybackUrlSafety.isHttpUrl(playUrl) ||
            !PlaybackUrlSafety.isSameOrigin(playUrl, target.origin)
        ) {
            emit(notChecked(
                TvDiagnosticItemKind.DATA_READ, "样本文件不在挂载服务器上，未检测"
            ))
            emit(notChecked(
                TvDiagnosticItemKind.RANGE, "样本文件不在挂载服务器上，未检测"
            ))
            return
        }
        emitRangeProbe(
            mount, playUrl,
            headers = sample.headers.ifEmpty { effectiveCfg.authHeaders() },
            digestUsername = target.username,
            digestPassword = target.password,
            emit = emit
        )
    }

    // ---------- SMB（未接通如实标不支持，只探测连通性） ----------

    private suspend fun diagnoseSmb(
        mount: TvMount,
        emit: suspend (TvDiagnosticItem) -> Unit
    ) {
        val started = System.currentTimeMillis()
        val diagnostic = TvSmbProbe.probeDiagnostic(mount)
        val elapsed = System.currentTimeMillis() - started
        val reachable = diagnostic.kind == TvWebDavErrorKind.NONE
        emit(
            TvDiagnosticItem(
                TvDiagnosticItemKind.CONNECTIVITY,
                when {
                    reachable -> TvDiagnosticStatus.PASSED
                    diagnostic.message.contains("超时") ->
                        TvDiagnosticStatus.TIMEOUT
                    else -> TvDiagnosticStatus.NETWORK_ERROR
                },
                elapsed,
                reason = diagnostic.message,
                suggestion = if (reachable) {
                    ""
                } else {
                    "检查地址、445 端口与 SMB 服务是否开启"
                }
            )
        )
        for (kind in listOf(
            TvDiagnosticItemKind.AUTHENTICATION,
            TvDiagnosticItemKind.FILE_LISTING,
            TvDiagnosticItemKind.METADATA,
            TvDiagnosticItemKind.DATA_READ,
            TvDiagnosticItemKind.RANGE
        )) {
            emit(
                TvDiagnosticItem(
                    kind, TvDiagnosticStatus.UNSUPPORTED,
                    reason = "SMB 文件读取未接通，本项不支持检测",
                    suggestion = "改用 WebDAV 挂载，或等待后续版本接通 SMB"
                )
            )
        }
    }

    // ---------- 本地 SAF ----------

    private suspend fun diagnoseLocal(
        context: Context,
        mount: TvMount,
        emit: suspend (TvDiagnosticItem) -> Unit
    ) {
        val treeUri = runCatching { Uri.parse(mount.serverUrl) }.getOrNull()
        val rootDocId = treeUri?.let {
            runCatching { DocumentsContract.getTreeDocumentId(it) }.getOrNull()
        }
        if (treeUri == null || rootDocId == null ||
            treeUri.scheme != "content"
        ) {
            emit(
                TvDiagnosticItem(
                    TvDiagnosticItemKind.CONNECTIVITY,
                    TvDiagnosticStatus.FAILED,
                    reason = "本地目录授权地址无效",
                    suggestion = "重新选择本地目录授权"
                )
            )
            for (kind in listOf(
                TvDiagnosticItemKind.AUTHENTICATION,
                TvDiagnosticItemKind.FILE_LISTING,
                TvDiagnosticItemKind.METADATA,
                TvDiagnosticItemKind.DATA_READ,
                TvDiagnosticItemKind.RANGE
            )) {
                emit(notChecked(kind, "授权地址无效，未检测"))
            }
            return
        }
        // 认证：持久授权有效性。
        val hasPersisted = runCatching {
            context.contentResolver.persistedUriPermissions.any {
                it.uri == treeUri && it.isReadPermission
            }
        }.getOrDefault(false)
        // 连通性：根目录文档可达性。
        val connStarted = System.currentTimeMillis()
        var connError: Throwable? = null
        val rootReachable = try {
            val rootUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri, rootDocId
            )
            context.contentResolver.query(
                rootUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                null, null, null
            )?.use { it.moveToFirst() } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            connError = e
            false
        }
        val connElapsed = System.currentTimeMillis() - connStarted
        emit(
            when {
                rootReachable -> TvDiagnosticItem(
                    TvDiagnosticItemKind.CONNECTIVITY,
                    TvDiagnosticStatus.PASSED, connElapsed,
                    reason = "本地目录可达"
                )
                connError is SecurityException -> TvDiagnosticItem(
                    TvDiagnosticItemKind.CONNECTIVITY,
                    TvDiagnosticStatus.PERMISSION_DENIED, connElapsed,
                    reason = "本地目录授权已失效",
                    suggestion = "重新选择本地目录授权"
                )
                else -> TvDiagnosticItem(
                    TvDiagnosticItemKind.CONNECTIVITY,
                    TvDiagnosticStatus.FAILED, connElapsed,
                    reason = "本地目录不可达（可能已被移动或删除）",
                    suggestion = "确认目录存在，或重新选择本地目录"
                )
            }
        )
        emit(
            if (hasPersisted && rootReachable) {
                TvDiagnosticItem(
                    TvDiagnosticItemKind.AUTHENTICATION,
                    TvDiagnosticStatus.PASSED,
                    reason = "持久读取授权有效"
                )
            } else {
                TvDiagnosticItem(
                    TvDiagnosticItemKind.AUTHENTICATION,
                    TvDiagnosticStatus.PERMISSION_DENIED,
                    reason = "无持久读取授权或授权已失效",
                    suggestion = "重新选择本地目录并授予读取权限"
                )
            }
        )
        if (!rootReachable) {
            for (kind in listOf(
                TvDiagnosticItemKind.FILE_LISTING,
                TvDiagnosticItemKind.METADATA,
                TvDiagnosticItemKind.DATA_READ,
                TvDiagnosticItemKind.RANGE
            )) {
                emit(notChecked(kind, "目录不可达，未检测"))
            }
            return
        }
        // 文件列表：根目录真实枚举。
        data class LocalChild(
            val docId: String, val name: String,
            val mime: String, val sizeBytes: Long, val modifiedMs: Long
        )
        val listStarted = System.currentTimeMillis()
        var listError: Throwable? = null
        val children = try {
            val rows = mutableListOf<LocalChild>()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri, rootDocId
            )
            context.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                ),
                null, null, null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    rows.add(
                        LocalChild(
                            docId = cursor.getString(0).orEmpty(),
                            name = cursor.getString(1).orEmpty(),
                            mime = cursor.getString(2).orEmpty(),
                            sizeBytes = runCatching { cursor.getLong(3) }
                                .getOrDefault(0L),
                            modifiedMs = runCatching { cursor.getLong(4) }
                                .getOrDefault(0L)
                        )
                    )
                }
            }
            rows
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            listError = e
            emptyList()
        }
        val listElapsed = System.currentTimeMillis() - listStarted
        emit(
            when {
                listError is SecurityException -> TvDiagnosticItem(
                    TvDiagnosticItemKind.FILE_LISTING,
                    TvDiagnosticStatus.PERMISSION_DENIED, listElapsed,
                    reason = "目录枚举被拒绝（授权失效）",
                    suggestion = "重新选择本地目录授权"
                )
                listError != null -> TvDiagnosticItem(
                    TvDiagnosticItemKind.FILE_LISTING,
                    TvDiagnosticStatus.FAILED, listElapsed,
                    reason = "目录枚举失败",
                    suggestion = "确认存储设备在线后重试"
                )
                children.isEmpty() -> TvDiagnosticItem(
                    TvDiagnosticItemKind.FILE_LISTING,
                    TvDiagnosticStatus.PASSED, listElapsed,
                    reason = "根目录枚举正常，为真空目录"
                )
                else -> TvDiagnosticItem(
                    TvDiagnosticItemKind.FILE_LISTING,
                    TvDiagnosticStatus.PASSED, listElapsed,
                    reason = "根目录枚举正常，共 ${children.size} 项"
                )
            }
        )
        val videoExt = setOf(
            "mp4", "mkv", "avi", "mov", "ts", "m2ts", "mts", "flv", "wmv",
            "webm", "rmvb", "rm", "iso", "m4v", "mpg", "mpeg", "3gp",
            "f4v", "vob", "asf", "ogv", "divx"
        )
        val sample = children.firstOrNull {
            it.mime != DocumentsContract.Document.MIME_TYPE_DIR &&
                it.name.substringAfterLast('.', "").lowercase() in videoExt
        }
        if (sample == null) {
            emit(notChecked(TvDiagnosticItemKind.METADATA, "根目录无视频文件，未检测"))
            emit(notChecked(TvDiagnosticItemKind.DATA_READ, "根目录无视频文件，未检测"))
            emit(notChecked(TvDiagnosticItemKind.RANGE, "根目录无视频文件，未检测"))
            return
        }
        emit(
            if (sample.sizeBytes > 0 || sample.modifiedMs > 0) {
                TvDiagnosticItem(
                    TvDiagnosticItemKind.METADATA,
                    TvDiagnosticStatus.PASSED,
                    reason = "文件大小/修改时间元数据可读"
                )
            } else {
                TvDiagnosticItem(
                    TvDiagnosticItemKind.METADATA,
                    TvDiagnosticStatus.PARTIAL,
                    reason = "文件大小/修改时间元数据缺失",
                    suggestion = "检查存储提供方是否返回文件属性"
                )
            }
        )
        val sampleUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri, sample.docId
        )
        // 实际数据读取：打开真实文件读 1KB。
        val readStarted = System.currentTimeMillis()
        var readError: Throwable? = null
        val bytesRead = try {
            context.contentResolver.openInputStream(sampleUri)?.use { input ->
                input.read(ByteArray(RANGE_PROBE_BYTES))
            } ?: -1
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            readError = e
            -1
        }
        emit(
            when {
                bytesRead > 0 -> TvDiagnosticItem(
                    TvDiagnosticItemKind.DATA_READ,
                    TvDiagnosticStatus.PASSED,
                    System.currentTimeMillis() - readStarted,
                    reason = "真实读取 $bytesRead 字节成功"
                )
                readError is SecurityException -> TvDiagnosticItem(
                    TvDiagnosticItemKind.DATA_READ,
                    TvDiagnosticStatus.PERMISSION_DENIED,
                    System.currentTimeMillis() - readStarted,
                    reason = "文件读取被拒绝（授权失效）",
                    suggestion = "重新选择本地目录授权"
                )
                else -> TvDiagnosticItem(
                    TvDiagnosticItemKind.DATA_READ,
                    TvDiagnosticStatus.FAILED,
                    System.currentTimeMillis() - readStarted,
                    reason = "文件读取失败或为空",
                    suggestion = "确认文件完整且存储在线"
                )
            }
        )
        // Range 能力：本地文件真 seek 后读取。
        val seekStarted = System.currentTimeMillis()
        var seekError: Throwable? = null
        val seekOk = try {
            context.contentResolver.openFileDescriptor(sampleUri, "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { input ->
                    val channel = input.channel
                    val target = minOf(
                        RANGE_PROBE_BYTES.toLong(),
                        maxOf(0L, channel.size() - 1)
                    )
                    channel.position(target)
                    input.read() >= 0
                }
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            seekError = e
            false
        }
        emit(
            when {
                seekOk -> TvDiagnosticItem(
                    TvDiagnosticItemKind.RANGE,
                    TvDiagnosticStatus.PASSED,
                    System.currentTimeMillis() - seekStarted,
                    reason = "本地文件支持 seek 定位读取，拖动可用"
                )
                seekError is SecurityException -> TvDiagnosticItem(
                    TvDiagnosticItemKind.RANGE,
                    TvDiagnosticStatus.PERMISSION_DENIED,
                    System.currentTimeMillis() - seekStarted,
                    reason = "定位读取被拒绝（授权失效）",
                    suggestion = "重新选择本地目录授权"
                )
                else -> TvDiagnosticItem(
                    TvDiagnosticItemKind.RANGE,
                    TvDiagnosticStatus.PARTIAL,
                    System.currentTimeMillis() - seekStarted,
                    reason = "本地文件不支持 seek，拖动受限",
                    suggestion = "将文件移到支持随机读取的存储"
                )
            }
        )
    }
}
