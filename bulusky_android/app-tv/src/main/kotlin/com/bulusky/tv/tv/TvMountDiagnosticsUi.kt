@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.bulusky.tv.tv

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 挂载 UI 共享辅助 + 诊断页面（B 批新增）。
 * 口径统一：状态文案/脱敏/海报配置/受保护判定/全局单扫描锁，
 * 影视库、主屏、设置三处共用，禁止各写一份漂移。
 */

/** 全局单扫描锁：影视库与主屏扫描互斥，代次令牌防取消后迟到批次上墙。 */
internal object TvMountScanGate {
    private var running = false
    private var generation = 0
    private var pending = false

    /** 锁忙时登记待扫请求：只登记一次，调用方轮询等锁后重发，
     * 请求不丢失（旧逻辑直接丢弃，影视库永远停在空墙）。 */
    @Synchronized
    fun markPending(): Boolean {
        if (pending) return false
        pending = true
        return true
    }

    @Synchronized
    fun clearPending() { pending = false }

    /** 抢锁成功返回代次令牌；已有扫描在跑返回 null。 */
    @Synchronized
    fun tryAcquire(): Int? {
        if (running) return null
        running = true
        pending = false
        return ++generation
    }

    @Synchronized
    fun isCurrent(token: Int): Boolean = running && token == generation

    /** 取消：推进代次，旧扫描的迟到回调全部失效，并释放锁。 */
    @Synchronized
    fun cancel() {
        generation++
        running = false
    }

    @Synchronized
    fun release(token: Int) {
        if (token == generation) running = false
    }

    @Synchronized
    fun isRunning(): Boolean = running
}

/** 条目所属挂载 id（id 形如 mount:{mountId}:...，无前缀返回空）。 */
internal fun tvMountIdOf(item: TvMediaItem): String =
    if (item.id.startsWith("mount:")) {
        item.id.removePrefix("mount:").substringBefore(':')
    } else ""

internal fun tvMountForItem(context: Context, item: TvMediaItem): TvMount? {
    val mountId = tvMountIdOf(item)
    if (mountId.isBlank()) return null
    return TvMountStore.load(context).firstOrNull { it.id == mountId }
}

/**
 * 条目海报回源配置：WebDAV 带真实凭据（Digest/Basic 由扫描器应答），
 * 其余类型带 origin + 证书开关（绿联自签海报贯通）。
 */
internal fun tvPosterConfigFor(context: Context, item: TvMediaItem): TvWebDavConfig {
    val mount = tvMountForItem(context, item) ?: return TvWebDavConfig()
    return if (mount.type == TvMountType.WEBDAV) {
        mount.toWebDavConfig()
    } else {
        TvWebDavConfig(serverUrl = mount.serverUrl, verifyCert = mount.verifyCert)
    }
}

/** 挂载地址全掩码：详情/列表只显示打码，绝不显示 scheme://host:port 明文。 */
internal fun tvMaskedMountAddress(mount: TvMount): String =
    if (mount.type == TvMountType.LOCAL) "本地目录" else "••••••"

/**
 * 挂载状态文案统一口径：SMB 固定「未接通：仅协议探测」；
 * 停用明示；有真实扫描状态显示脱敏状态；否则只说「已保存挂载」，
 * 禁止无真实连接证据时写「已连接」。
 */
internal fun tvMountStatusText(mount: TvMount): String = when {
    mount.type == TvMountType.SMB -> "未接通：仅协议探测"
    !mount.enabled -> "已停用"
    mount.lastScanStatus.isNotBlank() ->
        tvSanitizeStatus(mount, mount.lastScanStatus)
    else -> "已保存挂载"
}

/** 上次扫描/探测时间文案：SMB 只探测不扫描，文案如实区分。 */
internal fun tvMountLastScanText(mount: TvMount): String {
    val label = if (mount.type == TvMountType.SMB) "上次探测" else "上次扫描"
    return if (mount.lastScanMs > 0L) {
        label + " " + SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            .format(Date(mount.lastScanMs))
    } else if (mount.type == TvMountType.SMB) "尚未探测" else "尚未扫描"
}

/**
 * 受保护判定统一口径：标题/分类/类型/副标题/来源名 + 所属挂载名/id
 * 任一命中即受保护（挂载改名含敏感词时其条目一并隔离）。
 */
internal fun tvIsProtectedItem(context: Context, item: TvMediaItem): Boolean {
    if (TvPinLockManager.isTitleProtected(
            context, item.title, item.category, item.genre,
            item.subText, item.sourceName
        )
    ) return true
    val mount = tvMountForItem(context, item) ?: return false
    return TvPinLockManager.isTitleProtected(
        context, mount.displayName(), mount.id, mount.type.label
    )
}

/**
 * 扫描状态落盘合并：只把 lastScanMs/lastScanStatus 合并到最新落盘列表，
 * 禁止用扫描开始时的旧快照整表覆盖（并发编辑/删除/停用不被冲掉）。
 * 返回合并后的最新列表；保存失败返回 null。
 */
internal fun tvRecordMountScan(
    context: Context,
    mountId: String,
    message: String,
    mountForSanitize: TvMount?
): List<TvMount>? {
    val latest = TvMountStore.load(context)
    if (latest.none { it.id == mountId }) return latest
    val clean = tvSanitizeStatus(mountForSanitize, message)
    val next = latest.map {
        if (it.id == mountId) {
            it.copy(
                lastScanMs = System.currentTimeMillis(),
                lastScanStatus = clean
            )
        } else it
    }
    return if (TvMountStore.save(context, next)) next else null
}

/**
 * 令牌刷新落盘：把 updatedMount 的 token/userId（及登录回填名）合并到
 * 最新落盘列表同 id 条目，禁止旧快照整表覆盖并发改动。
 */
internal fun tvPersistUpdatedMount(
    context: Context,
    updated: TvMount
): List<TvMount>? {
    val latest = TvMountStore.load(context)
    if (latest.none { it.id == updated.id }) return latest
    val next = latest.map {
        if (it.id == updated.id) {
            it.copy(
                token = updated.token,
                userId = updated.userId,
                name = it.name.ifBlank { updated.name }
            )
        } else it
    }
    return if (TvMountStore.save(context, next)) next else null
}

/**
 * 预览播放数据源：真实支持 verifyCert=false（自签）与 WebDAV Digest
 * 挑战应答（MD5/SHA-256，qop=auth），与正式播放 playChannel 同口径；
 * 重定向手动跟随，跨 origin 剥离敏感头，Range 真透传。
 */
internal class TvPreviewHttpDataSource(
    private val verifyCert: Boolean = true,
    private val digestUsername: String = "",
    private val digestPassword: String = "",
    private val defaultHeaders: Map<String, String> = emptyMap()
) : BaseDataSource(true) {

    private var connection: HttpURLConnection? = null
    private var input: InputStream? = null
    private var currentUri: Uri? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var opened = false
    private var lastDigestNonce: String? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        // 初始地址同样编码路径非法字符（空格/中文/方括号），
        // 与重定向 Location 同口径。
        var url = encodeRedirectLocation(dataSpec.uri.toString())
        var headers = defaultHeaders + dataSpec.httpRequestHeaders
        var digestHeader: String? = null
        var digestAttempts = 0
        var redirects = 0
        while (true) {
            val conn = openConnection(url, dataSpec, headers, digestHeader)
            val code = conn.responseCode
            when {
                code in 301..308 && code != 304 && code != 305 -> {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrBlank() || ++redirects > 5) {
                        throw IOException("重定向失败")
                    }
                    val next = URL(URL(url), encodeRedirectLocation(location))
                        .toString()
                    if (!credentialOrigin(url, next)) {
                        headers = headers.filterKeys { key ->
                            key.lowercase(Locale.US) !in SENSITIVE
                        }
                    }
                    // Digest 应答绑定原 uri 路径，跳转后必须在
                    // 新地址重新挑战，不能复用旧应答。
                    digestHeader = null
                    digestAttempts = 0
                    lastDigestNonce = null
                    url = next
                }
                code == 401 && digestAttempts < 2 &&
                    digestUsername.isNotBlank() -> {
                    val challenge = conn.getHeaderField("WWW-Authenticate")
                    conn.disconnect()
                    // 首次挑战应答；再次 401 只在 stale/换 nonce 时
                    // 重试，凭据真错不无限重试触发账号锁定。
                    val nonce = challenge?.let {
                        Regex("nonce=\"([^\"]+)\"").find(it)
                            ?.groupValues?.getOrNull(1)
                    }
                    val stale = challenge?.contains(
                        "stale=true", ignoreCase = true
                    ) == true
                    if (digestAttempts > 0 && !stale &&
                        (nonce == null || nonce == lastDigestNonce)
                    ) {
                        throw IOException("HTTP 401")
                    }
                    lastDigestNonce = nonce
                    digestAttempts++
                    digestHeader = challenge?.let {
                        buildDigestHeader(it, url)
                    } ?: throw IOException("HTTP 401")
                }
                code in 200..299 -> {
                    connection = conn
                    val stream = conn.inputStream
                    input = stream
                    currentUri = Uri.parse(url)
                    val contentLength = conn.contentLengthLong
                    // Range 校验：请求了偏移却回 200 全量时服务器
                    // 忽略了 Range，旧逻辑把文件头当偏移处数据喂
                    // 解码器，seek/续播必坏。真跳过偏移字节；
                    // 206 则校验 Content-Range 起点与请求一致。
                    if (dataSpec.position > 0L && code == 200) {
                        skipFully(stream, dataSpec.position)
                    } else if (code == 206) {
                        val rangeStart = conn.getHeaderField("Content-Range")
                            ?.let {
                                Regex("bytes\\s+(\\d+)-").find(it)
                                    ?.groupValues?.getOrNull(1)?.toLongOrNull()
                            }
                        if (rangeStart != null &&
                            rangeStart != dataSpec.position
                        ) {
                            conn.disconnect()
                            throw IOException("Range 起点不一致")
                        }
                    }
                    bytesRemaining = when {
                        dataSpec.length != C.LENGTH_UNSET.toLong() ->
                            dataSpec.length
                        contentLength >= 0L && code == 200 &&
                            dataSpec.position > 0L ->
                            (contentLength - dataSpec.position)
                                .coerceAtLeast(0L)
                        contentLength >= 0L -> contentLength
                        else -> C.LENGTH_UNSET.toLong()
                    }
                    opened = true
                    transferStarted(dataSpec)
                    return bytesRemaining
                }
                else -> {
                    conn.disconnect()
                    throw IOException("HTTP $code")
                }
            }
        }
    }

    private fun openConnection(
        url: String,
        dataSpec: DataSpec,
        headers: Map<String, String>,
        digestHeader: String?
    ): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 8_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("User-Agent", "BuluskyTV-AndroidTV/1.0")
        headers.forEach { (key, value) -> conn.setRequestProperty(key, value) }
        if (digestHeader != null) {
            conn.setRequestProperty("Authorization", digestHeader)
        }
        val start = dataSpec.position
        val length = dataSpec.length
        if (start > 0L || length != C.LENGTH_UNSET.toLong()) {
            val end = if (length == C.LENGTH_UNSET.toLong()) {
                ""
            } else (start + length - 1L).toString()
            conn.setRequestProperty("Range", "bytes=$start-$end")
        }
        if (!verifyCert && conn is HttpsURLConnection) {
            conn.sslSocketFactory = trustAllSocketFactory()
            conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
        }
        conn.connect()
        return conn
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int
    ): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else minOf(length.toLong(), bytesRemaining).toInt()
        val read = input?.read(buffer, offset, toRead) ?: -1
        if (read > 0) {
            if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                bytesRemaining -= read
            }
            bytesTransferred(read)
        }
        return read
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        runCatching { input?.close() }
        input = null
        connection?.disconnect()
        connection = null
        currentUri = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    /**
     * 凭据放行口径与扫描器一致：同主机 http->https 升级保留
     * 鉴权（NAS 强制 HTTPS 跳转，旧全等判定剥头后 401）；
     * https->http 降级、跨主机一律剥离。
     */
    private fun credentialOrigin(a: String, b: String): Boolean {
        val ua = runCatching { URI(a) }.getOrNull() ?: return false
        val ub = runCatching { URI(b) }.getOrNull() ?: return false
        fun port(u: URI): Int =
            if (u.port > 0) u.port else if (u.scheme == "https") 443 else 80
        if (!ua.host.equals(ub.host, true) || ua.host.isNullOrBlank()) {
            return false
        }
        if (ua.scheme.equals("http", true) &&
            ub.scheme.equals("https", true)
        ) return true
        return ua.scheme.equals(ub.scheme, true) && port(ua) == port(ub)
    }

    /** 跳过服务器忽略 Range 时多回的文件头字节，跳不够即失败。 */
    private fun skipFully(stream: InputStream, count: Long) {
        var remaining = count
        val buffer = ByteArray(16 * 1024)
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
                continue
            }
            val read = stream.read(
                buffer, 0, minOf(buffer.size.toLong(), remaining).toInt()
            )
            if (read < 0) throw IOException("Range 偏移超出文件长度")
            remaining -= read
        }
    }

    /** 重定向 Location 未编码字符（中文/空格/方括号）百分号编码。 */
    private fun encodeRedirectLocation(location: String): String {
        val noFragment = location.substringBefore('#')
        val schemeIdx = noFragment.indexOf("://")
        val pathStart = if (schemeIdx >= 0) {
            noFragment.indexOf('/', schemeIdx + 3)
                .takeIf { it >= 0 } ?: noFragment.length
        } else {
            0
        }
        val out = StringBuilder(noFragment.length)
        out.append(noFragment.substring(0, pathStart))
        var i = pathStart
        while (i < noFragment.length) {
            val c = noFragment[i]
            when {
                c == '%' && i + 2 < noFragment.length &&
                    noFragment.substring(i + 1, i + 3)
                        .toIntOrNull(16) != null -> {
                    out.append(noFragment.substring(i, i + 3))
                    i += 3
                }
                c.code > 0x7F || c == ' ' || c in "<>\"{ }|^`\\[]" -> {
                    for (b in c.toString().toByteArray(Charsets.UTF_8)) {
                        out.append('%')
                            .append("%02X".format(b.toInt() and 0xFF))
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

    /** 最小 Digest 应答：MD5/SHA-256，qop=auth（auth-int 不假装支持）。 */
    private fun buildDigestHeader(rawChallenge: String, url: String): String? {
        // Basic 与 Digest 合并进同一头时定位 Digest 段再解析。
        val digestIdx = Regex("(?i)(^|,)\\s*Digest\\s+")
            .find(rawChallenge)?.range?.last ?: return null
        val challenge = rawChallenge.substring(digestIdx)
        fun param(name: String): String? =
            Regex("""$name="?([^",]+)"?""").find(challenge)
                ?.groupValues?.getOrNull(1)
        val realm = param("realm") ?: return null
        val nonce = param("nonce") ?: return null
        val algorithm = (param("algorithm") ?: "MD5").uppercase(Locale.US)
        val qop = param("qop")?.split(',')?.map { it.trim() }
            ?.firstOrNull { it == "auth" }
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val path = (uri.rawPath.ifBlank { "/" }) +
            (uri.rawQuery?.let { "?$it" } ?: "")
        val hashName = when (algorithm) {
            "MD5", "MD5-SESS" -> "MD5"
            "SHA-256", "SHA-256-SESS" -> "SHA-256"
            else -> return null
        }
        fun hash(text: String): String =
            MessageDigest.getInstance(hashName)
                .digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        var ha1 = hash("$digestUsername:$realm:$digestPassword")
        val cnonce = ByteArray(8).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        if (algorithm.endsWith("-SESS")) {
            ha1 = hash("$ha1:$nonce:$cnonce")
        }
        val ha2 = hash("GET:$path")
        val nc = "00000001"
        val response = if (qop != null) {
            hash("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
        } else {
            hash("$ha1:$nonce:$ha2")
        }
        return buildString {
            append("Digest username=\"").append(digestUsername).append('"')
            append(", realm=\"").append(realm).append('"')
            append(", nonce=\"").append(nonce).append('"')
            append(", uri=\"").append(path).append('"')
            append(", response=\"").append(response).append('"')
            append(", algorithm=").append(algorithm)
            param("opaque")?.let { append(", opaque=\"").append(it).append('"') }
            if (qop != null) {
                append(", qop=").append(qop)
                append(", nc=").append(nc)
                append(", cnonce=\"").append(cnonce).append('"')
            }
        }
    }

    private fun trustAllSocketFactory(): javax.net.ssl.SSLSocketFactory {
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(
                chain: Array<X509Certificate>, authType: String
            ) = Unit

            override fun checkServerTrusted(
                chain: Array<X509Certificate>, authType: String
            ) = Unit

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                emptyArray()
        })
        return SSLContext.getInstance("TLS").apply {
            init(null, trustAll, SecureRandom())
        }.socketFactory
    }

    private companion object {
        val SENSITIVE = setOf(
            "authorization", "cookie", "x-emby-authorization",
            "x-emby-token", "x-mediabrowser-token"
        )
    }
}

/**
 * 挂载诊断页面：接 TvMountDiagnostics 真实引擎逐项增量展示；
 * 整屏连续背景、遥控器可达、运行中可取消、结果可脱敏导出/分享 TXT
 * （只含类型/结果/耗时/错误码/扫描计数，无地址账号密码）。
 * 未检测不渲染通过样式，不支持不渲染故障样式。
 */
@Composable
internal fun TvMountDiagnosticsOverlay(
    mount: TvMount,
    onDismiss: () -> Unit,
    onMountUpdated: (TvMount) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember(mount.id) {
        mutableStateOf<List<TvDiagnosticItem>>(emptyList())
    }
    var report by remember(mount.id) {
        mutableStateOf<TvMountDiagnosticReport?>(null)
    }
    var running by remember(mount.id) { mutableStateOf(false) }
    var cancelled by remember(mount.id) { mutableStateOf(false) }
    var exportPath by remember(mount.id) { mutableStateOf("") }
    var exportError by remember(mount.id) { mutableStateOf("") }
    var job by remember(mount.id) { mutableStateOf<Job?>(null) }
    val runFocus = remember { FocusRequester() }
    var runFocused by remember { mutableStateOf(false) }
    var diagLastFocus by remember { mutableStateOf<String?>(null) }
    val backFocus = remember { FocusRequester() }

    fun startDiagnosis() {
        if (running) return
        items = emptyList()
        report = null
        cancelled = false
        exportPath = ""
        exportError = ""
        running = true
        job = scope.launch {
            try {
                val result = TvMountDiagnostics.diagnose(context, mount) { item ->
                    // 引擎回调在 IO 线程：切主线程增量上屏。
                    scope.launch {
                        items = items.filter { it.kind != item.kind } + item
                    }
                }
                report = result
                items = result.items
                result.updatedMount?.let { onMountUpdated(it) }
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } finally {
                running = false
            }
        }
    }

    LaunchedEffect(mount.id) { startDiagnosis() }
    // 初始焦点落顶部运行/取消按钮（可见区），不落滚动区底部
    // 的返回按钮（焦点在屏外等于看不见焦点）。
    TvDialogInitialFocus(runFocus, mount.id, isFocused = { runFocused })
    // 取消诊断按钮在 running 结束时被重新诊断按钮替换（不同节点）：
    // 焦点原在取消按钮上会随节点移除消失，恢复到新按钮。
    var wasRunning by remember { mutableStateOf(false) }
    LaunchedEffect(running) {
        if (running) {
            wasRunning = true
        } else if (wasRunning) {
            wasRunning = false
            if (diagLastFocus == "run") {
                delay(60L)
                tvRequestFocusVerified(runFocus) { runFocused }
            }
        }
    }
    DisposableEffect(mount.id) {
        onDispose { job?.cancel() }
    }
    BackHandler {
        if (running) {
            job?.cancel()
        } else {
            onDismiss()
        }
    }

    Box(
        modifier = Modifier.fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0B0E14), Color(0xFF101828), Color(0xFF0D111C))
                )
            )
            .tvDialogFocusTrap()
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = 44.dp, vertical = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.widthIn(max = 640.dp)) {
                    Text(
                        "挂载诊断 · ${mount.displayName()}",
                        color = Color.White, fontSize = 23.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        when {
                            running -> "正在逐项真实探测（只读），可取消"
                            cancelled -> "诊断已取消，以下为已完成项"
                            report != null ->
                                "总体：${report!!.overall.label}" +
                                    "（${mount.type.label}，只读诊断）"
                            else -> "只读诊断，不做写入测试"
                        },
                        color = Color(0xB3FFFFFF), fontSize = 13.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (running) {
                        TvActionCapsule(
                            "取消诊断",
                            Modifier.focusRequester(runFocus)
                                .onFocusChanged {
                                    runFocused = it.isFocused
                                    if (it.isFocused) diagLastFocus = "run"
                                },
                            accent = true
                        ) { job?.cancel() }
                    } else {
                        TvActionCapsule(
                            if (report == null && !cancelled) {
                                "运行诊断"
                            } else "重新诊断",
                            Modifier.focusRequester(runFocus)
                                .onFocusChanged {
                                    runFocused = it.isFocused
                                    if (it.isFocused) diagLastFocus = "run"
                                },
                            accent = true
                        ) { startDiagnosis() }
                        if (report != null) {
                            TvActionCapsule("导出 TXT") {
                                val current = report ?: return@TvActionCapsule
                                scope.launch {
                                    val written = withContext(Dispatchers.IO) {
                                        runCatching {
                                            // 脱敏导出：只含类型/结果/耗时/
                                            // 错误码/缓存扫描计数，不含地址
                                            // 账号密码（见 TvMountDiagnosticsExport）。
                                            val rows = current.items.map { item ->
                                                TvMountDiagnosticExportRow(
                                                    checkLabel = item.kind.label,
                                                    resultLabel = item.status.label,
                                                    elapsedMs = item.elapsedMs
                                                        ?.toLong(),
                                                    errorCode = item.httpCode
                                                        ?.let { "HTTP $it" }
                                                        ?: item.status.name
                                                            .takeIf {
                                                                item.status !=
                                                                    TvDiagnosticStatus.PASSED &&
                                                                    item.status !=
                                                                    TvDiagnosticStatus.NOT_CHECKED &&
                                                                    item.status !=
                                                                    TvDiagnosticStatus.UNSUPPORTED
                                                            }
                                                )
                                            }
                                            val scanCount = runCatching {
                                                TvLibraryDb.get(context)
                                                    .countByMounts(
                                                        listOf(mount.id)
                                                    )
                                            }.getOrNull()
                                            val txt =
                                                tvBuildDesensitizedDiagnosticTxt(
                                                    mountTypeLabel =
                                                        mount.type.label,
                                                    overallLabel =
                                                        current.overall.label,
                                                    rows = rows,
                                                    scanCount = scanCount
                                                )
                                            tvWriteDesensitizedDiagnosticTxt(
                                                context, txt
                                            ).absolutePath
                                        }
                                    }
                                    written.onSuccess {
                                        exportPath = it
                                        exportError = ""
                                    }.onFailure {
                                        exportError =
                                            "导出失败：无法写入应用目录"
                                        exportPath = ""
                                    }
                                }
                            }
                            if (exportPath.isNotBlank()) {
                                TvActionCapsule("分享 TXT") {
                                    val shareError = tvShareDiagnosticTxt(
                                        context, File(exportPath)
                                    )
                                    exportError = shareError.orEmpty()
                                }
                            }
                        }
                    }
                    TvActionCapsule(
                        "返回", Modifier.focusRequester(backFocus)
                    ) {
                        if (running) job?.cancel() else onDismiss()
                    }
                }
            }
            if (exportPath.isNotBlank()) {
                Text(
                    "已导出：$exportPath",
                    color = Color(0xFF7DD3FC), fontSize = 13.sp
                )
            }
            if (exportError.isNotBlank()) {
                Text(exportError, color = Color(0xFFFCA5A5), fontSize = 13.sp)
            }
            // 全部逐项恒列出：未到达的项标未检测，绝不冒充通过。
            TvDiagnosticItemKind.values().forEach { kind ->
                val item = items.firstOrNull { it.kind == kind }
                TvDiagnosticItemRow(kind = kind, item = item, running = running)
            }
            Text(
                "说明：只读探测，不做写入测试；未覆盖长时间稳定性与视频首帧/长播（需真机）。",
                color = Color(0x80FFFFFF), fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun TvDiagnosticItemRow(
    kind: TvDiagnosticItemKind,
    item: TvDiagnosticItem?,
    running: Boolean
) {
    val status = item?.status ?: TvDiagnosticStatus.NOT_CHECKED
    // 颜色口径：通过绿、失败/网络/超时红、权限/部分可用橙、
    // 不支持灰（非故障）、未检测暗灰（非通过）。
    val statusColor = when (status) {
        TvDiagnosticStatus.PASSED -> Color(0xFF4ADE80)
        TvDiagnosticStatus.FAILED, TvDiagnosticStatus.NETWORK_ERROR,
        TvDiagnosticStatus.TIMEOUT -> Color(0xFFF87171)
        TvDiagnosticStatus.PERMISSION_DENIED,
        TvDiagnosticStatus.PARTIAL -> Color(0xFFFBBF24)
        TvDiagnosticStatus.UNSUPPORTED -> Color(0xFF94A3B8)
        TvDiagnosticStatus.NOT_CHECKED -> Color(0xFF64748B)
    }
    var focused by remember(kind) { mutableStateOf(false) }
    val interaction = remember(kind) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Column(
        modifier = Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                when {
                    focused -> Color(0xFF38E1FF).copy(alpha = 0.14f)
                    hovered -> Color.White.copy(alpha = 0.07f)
                    else -> Color.White.copy(alpha = 0.04f)
                }
            )
            .border(
                if (focused) 2.dp else 0.dp,
                if (focused) Color(0xFF38E1FF) else Color.Transparent,
                RoundedCornerShape(14.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null) { }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                kind.label, color = Color.White, fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.width(150.dp)
            )
            Text(
                if (item == null && running) "检测中…" else status.label,
                color = statusColor, fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            val meta = listOfNotNull(
                item?.elapsedMs?.let { "${it}ms" },
                item?.httpCode?.let { "HTTP $it" }
            ).joinToString(" · ")
            if (meta.isNotBlank()) {
                Spacer(modifier = Modifier.width(12.dp))
                Text(meta, color = Color(0x99FFFFFF), fontSize = 12.sp)
            }
        }
        if (item != null && item.reason.isNotBlank()) {
            Text(
                "原因：${item.reason}",
                color = Color(0xCCFFFFFF), fontSize = 13.sp
            )
        }
        if (item != null && item.suggestion.isNotBlank()) {
            Text(
                "建议：${item.suggestion}",
                color = Color(0x99FFFFFF), fontSize = 13.sp
            )
        }
    }
}
