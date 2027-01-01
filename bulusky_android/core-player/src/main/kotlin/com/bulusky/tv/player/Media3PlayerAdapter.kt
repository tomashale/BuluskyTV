package com.bulusky.tv.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.bulusky.tv.core.Channel
import com.bulusky.tv.core.DiagnosticsEngine
import com.bulusky.tv.core.DolbyVisionMode
import com.bulusky.tv.core.HdrType
import com.bulusky.tv.core.LocalCrashReporter
import com.bulusky.tv.core.Platform
import com.bulusky.tv.core.PlaybackErrorInfo
import com.bulusky.tv.core.PlaybackErrorKind
import com.bulusky.tv.core.PlaybackUrlSafety
import com.bulusky.tv.core.VideoCapability
import okhttp3.Authenticator
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * 流探测结果：只含状态与分类，不含地址/请求头。
 * 探测请求与播放请求共用同一套 UA/Referer/Cookie/敏感头规则。
 */
data class StreamProbeResult(
    val reachable: Boolean,
    val httpStatus: Int? = null,
    val kind: PlaybackErrorKind = PlaybackErrorKind.UNKNOWN,
    val message: String = ""
)

private class InMemoryCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val existing = store.getOrPut(url.host) { mutableListOf() }
        synchronized(existing) {
            for (cookie in cookies) {
                existing.removeAll { it.name == cookie.name && it.path == cookie.path }
                if (cookie.expiresAt > System.currentTimeMillis()) {
                    existing.add(cookie)
                }
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val list = store[url.host] ?: return emptyList()
        val now = System.currentTimeMillis()
        synchronized(list) {
            list.removeAll { it.expiresAt <= now }
            return list.filter { it.matches(url) }
        }
    }
}

/**
 * 凭据放行口径（与 WebDAV 扫描器一致）：同主机 http->https
 * 升级保留鉴权（NAS 强制 HTTPS 跳转，旧 scheme+端口全等判定
 * 在升级跳转时剥掉 Authorization/Digest，整库 401 播不了）；
 * https->http 降级、跨主机一律不放行。
 */
private fun isCredentialOrigin(
    originScheme: String,
    originHost: String,
    originPort: Int,
    scheme: String,
    host: String,
    port: Int
): Boolean {
    if (!host.equals(originHost, ignoreCase = true) ||
        originHost.isBlank()
    ) return false
    if (originScheme.equals("http", true) &&
        scheme.equals("https", true)
    ) return true
    return scheme.equals(originScheme, true) && port == originPort
}

/**
 * Digest 挑战应答（RFC 7616，MD5/SHA-256/SHA-512-256，qop=auth）：
 * 静态 Basic 头过不了 Digest-only 服务器（WebDAV 播放），由 OkHttp
 * Authenticator 在 401 时真应答。凭据只发原始 origin
 * （scheme+host+有效端口全等），nc 按 nonce 分别计数，重试有上限。
 * qop=auth-int 需请求体哈希（流式 GET 无体可算）时放弃不假装。
 */
private class DigestAuthenticator(
    private val originScheme: String,
    private val originHost: String,
    private val originPort: Int,
    private val username: String,
    private val password: String
) : Authenticator {
    private val ncByNonce = ConcurrentHashMap<String, AtomicInteger>()

    override fun authenticate(route: Route?, response: Response): Request? {
        if (username.isBlank()) return null
        // 只数 401 先行响应：重定向（http->https 升级等）不占
        // 鉴权重试额度，旧逻辑跳转+挑战叠加即放弃应答。
        var priorAuthCount = 0
        var prior = response.priorResponse
        while (prior != null) {
            if (prior.code == 401) priorAuthCount++
            prior = prior.priorResponse
        }
        if (priorAuthCount >= 2) return null
        val url = response.request.url
        if (!isCredentialOrigin(
                originScheme, originHost, originPort,
                url.scheme, url.host, url.port
            )
        ) {
            return null
        }
        val challenges = response.challenges()
        val digest = challenges.firstOrNull { it.scheme.equals("Digest", true) }
        if (digest == null) {
            // Basic 挑战：无头时应答；带的是旧凭据头（条目落库
            // 时的 Authorization，改密码后过期）时用当前凭据替换
            // 一次，旧逻辑见头即放弃，整库 401 直到重扫。
            val basic = challenges.any { it.scheme.equals("Basic", true) }
            val freshBasic = Credentials.basic(username, password)
            if (basic &&
                response.request.header("Authorization") != freshBasic
            ) {
                return response.request.newBuilder()
                    .header("Authorization", freshBasic)
                    .build()
            }
            return null
        }
        val params = digest.authParams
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
            algorithm.lowercase().startsWith("sha-512-256") -> "SHA-512/256"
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
        val uri = url.encodedPath +
            (url.encodedQuery?.let { "?$it" } ?: "")
        val ha2 = hash("${response.request.method}:$uri")
        val freshCounter = AtomicInteger(0)
        val ncCounter = ncByNonce.putIfAbsent(nonce, freshCounter) ?: freshCounter
        val nc = "%08x".format(ncCounter.incrementAndGet())
        val digestResponse = if (qop != null) {
            hash("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
        } else {
            hash("$ha1:$nonce:$ha2")
        }
        val userHash = params["userhash"]?.equals("true", true) == true
        val usernameValue = if (userHash) hash("$username:$realm") else username
        fun esc(value: String): String =
            value.replace("\\", "\\\\").replace("\"", "\\\"")
        val headerValue = buildString {
            append("Digest username=\"").append(esc(usernameValue)).append('"')
            if (userHash) append(", userhash=true")
            append(", realm=\"").append(esc(realm)).append('"')
            append(", nonce=\"").append(esc(nonce)).append('"')
            append(", uri=\"").append(esc(uri)).append('"')
            append(", algorithm=").append(algorithm)
            append(", response=\"").append(digestResponse).append('"')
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
        return response.request.newBuilder()
            .header("Authorization", headerValue)
            .build()
    }
}

@OptIn(UnstableApi::class)
class Media3PlayerAdapter(
    private val context: Context,
    private val platform: Platform,
    private val onPlaybackError: (categoryMessage: String) -> Unit
) {
    companion object {
        /** 播放缓冲档位（低延迟/均衡/流畅）：新适配器创建时继承，设置页落盘后同步。 */
        @Volatile
        var preferredBufferMode: String = "均衡"

        /**
         * 解码类错误判定（单一事实源）：外部容错链据此分流——解码错误只走本适配器
         * 软解重试，绝不记死线路、不触发换线；同一次错误只处理一次。
         */
        fun isDecoderError(error: PlaybackException): Boolean =
            error.errorCode in listOf(
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
            )

        /**
         * 播放错误分类（第十四节第 3 项）：区分 SPS/PPS 参数集缺失、请求被拒
         * （403/428）、解码失败、格式不支持、网络错误，供 UI 分别提示。
         * 参数集缺失不建议换 UA；只有请求被拒才建议换浏览器式 UA 重试一次。
         */
        fun classifyPlaybackError(error: PlaybackException): PlaybackErrorInfo {
            val httpStatus = (error.cause as? HttpDataSource.InvalidResponseCodeException)
                ?.responseCode
                ?: generateSequence(error.cause) { it.cause }
                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                    .firstOrNull()?.responseCode
            val detail = buildString {
                append(error.errorCodeName).append(' ')
                var cause: Throwable? = error
                while (cause != null) {
                    append(cause.message.orEmpty()).append(' ')
                    cause = cause.cause
                }
            }.lowercase()
            val parameterSetMissing = listOf(
                "sps", "pps", "parameter set", "csd-0", "csd-1",
                "missing parameter", "no valid sps", "invalid sps"
            ).any { it in detail }
            return when {
                parameterSetMissing -> PlaybackErrorInfo(
                    PlaybackErrorKind.PARAMETER_SET_MISSING, httpStatus,
                    "该线路视频参数不完整（黑屏），请切换线路或解码模式"
                )
                httpStatus == 403 || httpStatus == 428 -> PlaybackErrorInfo(
                    PlaybackErrorKind.REQUEST_REJECTED, httpStatus,
                    "源站拒绝了播放请求，正在换浏览器标识重试",
                    retryWithBrowserUa = true
                )
                isDecoderError(error) -> PlaybackErrorInfo(
                    PlaybackErrorKind.DECODER_FAILURE, httpStatus,
                    "解码失败，可在设置中切换解码模式后重试"
                )
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
                    PlaybackErrorInfo(
                        PlaybackErrorKind.FORMAT_UNSUPPORTED, httpStatus,
                        "该线路格式不受支持，请切换线路"
                    )
                httpStatus != null -> PlaybackErrorInfo(
                    PlaybackErrorKind.HTTP_ERROR, httpStatus,
                    DiagnosticsEngine.classifyHttpFailure(httpStatus, detail).second
                )
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                    "timeout" in detail || "unknownhost" in detail ||
                    "unable to resolve host" in detail -> PlaybackErrorInfo(
                    PlaybackErrorKind.NETWORK_ERROR, httpStatus,
                    DiagnosticsEngine.classifyHttpFailure(httpStatus, detail).second
                )
                else -> PlaybackErrorInfo(
                    PlaybackErrorKind.UNKNOWN, httpStatus,
                    DiagnosticsEngine.classifyHttpFailure(httpStatus, detail).second
                )
            }
        }

        /** 本机硬件视频解码器名（MediaCodecList 真枚举，供设置选择）。 */
        fun listHardwareVideoDecoders(): List<String> = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { info ->
                    !info.isEncoder && info.supportedTypes.any {
                        it.startsWith("video/")
                    } && if (Build.VERSION.SDK_INT >= 29) {
                        info.isHardwareAccelerated
                    } else {
                        val n = info.name.lowercase()
                        !n.startsWith("c2.android.") &&
                            !n.startsWith("omx.google.")
                    }
                }
                .map { it.name }.distinct().sorted()
        }.getOrDefault(emptyList())

        const val DEFAULT_USER_AGENT = "BuluskyTV/1.0 (Android)"

        /** 403/428 被拒时重试用的浏览器式 UA（只换 UA，其余请求头规则不变）。 */
        const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        val SENSITIVE_HEADERS = setOf(
            "authorization",
            "proxy-authorization",
            "cookie",
            "x-emby-authorization",
            "x-emby-token",
            "x-mediabrowser-token",
            "x-auth",
            "x-token"
        )
    }

    private val cookieJar = InMemoryCookieJar()

    private val baseOkHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dns(CompatDns(context))
        // 自带 CA + 系统信任合并（老电视根证书过期救 https，绝不全信任）；
        // 同时装为 HttpsURLConnection 默认，订阅/挂载拉取一并覆盖。
        .apply {
            BundledTrust.installAsDefault(context)
            val factory = BundledTrust.socketFactory(context)
            val manager = BundledTrust.trustManager(context)
            if (factory != null && manager != null) {
                sslSocketFactory(factory, manager)
            }
        }
        .cookieJar(cookieJar)
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(12, TimeUnit.SECONDS)
        // NAS/WebDAV 高码率分片间隔可超 20s，旧读超时会掐断流
        // 造成反复重连卡顿；放宽到 60s，连接池复用保活。
        .readTimeout(60, TimeUnit.SECONDS)
        .connectionPool(okhttp3.ConnectionPool(8, 5, TimeUnit.MINUTES))
        .build()

    private var exoPlayer: ExoPlayer? = null
    // 外部监听注册表：软/硬解重建播放器时自动把监听挂到新实例，旧实例随 release 失效，
    // 避免重建后容错链（自动换线/死线路记录）静默丢失。
    private val externalListeners = LinkedHashSet<Player.Listener>()
    private var audioTrackDisabled: Boolean = false

    fun addListener(listener: Player.Listener) {
        if (externalListeners.add(listener)) exoPlayer?.addListener(listener)
    }

    fun removeListener(listener: Player.Listener) {
        externalListeners.remove(listener)
        exoPlayer?.removeListener(listener)
    }
    private var currentChannel: Channel? = null
    private var softwareMode: Boolean = false

    /** 结构化错误分类回调（UI 区分参数集缺失/被拒/解码/网络提示）。 */
    @Volatile
    var onPlaybackErrorInfo: ((PlaybackErrorInfo) -> Unit)? = null

    /**
     * 播放相关异常脱敏落盘（与 TV/影视库同口径）：只记异常类与
     * 堆栈帧，Error 只记类型名，防流地址/请求头/凭据入日志；
     * 落盘失败绝不二次崩溃。未捕获 Error 仍上抛，由应用已装的
     * LocalCrashReporter 全局处理器落盘后交回系统。
     */
    private fun logPlaybackFailure(where: String, err: Throwable) {
        val logged = if (err is Exception) err
            else RuntimeException(err.javaClass.simpleName)
        runCatching {
            LocalCrashReporter.append(context.filesDir, where, logged)
        }
    }

    /** 起播同步失败：落盘 + 通用提示（不含地址），应用不自动退出。 */
    private fun reportPlaybackStartFailure(
        err: Exception,
        message: String = "播放启动失败，请稍后重试",
        // 重建类失败不是线路故障：只走结构化分类回调提示，
        // 不走字符串错误回调（手机端该回调会记死线路/自动换线）。
        notifyErrorCallback: Boolean = true
    ) {
        logPlaybackFailure("Playback start", err)
        val info = PlaybackErrorInfo(
            PlaybackErrorKind.UNKNOWN, null, message
        )
        runCatching { onPlaybackErrorInfo?.invoke(info) }
        if (notifyErrorCallback) {
            runCatching { onPlaybackError(info.message) }
        }
    }

    // 403/428 换 UA 只重试一次（按 URL 记录，成功起播后清除）。
    private var uaRetryDoneForUrl: String? = null
    private var softRetryDoneForUrl: String? = null
    // 待确认的软解记忆：软解真正起播成功（STATE_READY）后才落盘（v16 B7）。
    private var pendingSoftMemoryKey: String? = null
    // 起播代次：软解重试的延迟重建只对仍为当前代次的频道生效，
    // 用户已切台/切线时旧重试不得覆盖新流。
    private var playGeneration: Long = 0L
    // 当前播放实际使用的 UA 覆盖（403 换 UA 重试后为浏览器 UA），缓冲改档
    // 重建播放器恢复播放时原样带回，不退回默认 UA 再次被拒。
    private var lastUaOverride: String? = null
    // 当前播放的证书校验开关与 Digest 凭据（挂载贯通）：缓冲改档/软解/
    // 换 UA 重建恢复播放时原样带回，不退回默认校验/无凭据。
    private var lastVerifyCert: Boolean = true
    private var lastDigestUsername: String = ""
    private var lastDigestPassword: String = ""
    private var lastSubtitleUrl: String = ""
    // 黑屏有声分类去重键（代次+地址）：HLS onTracksChanged 高频触发，
    // 同一次播放只上报一次；视频轨恢复选中或切台后复位。
    private var lastVideoUnsupportedKey: String? = null
    // 已应用的帧率匹配目标（fps），相同帧率不重复切显示模式。
    private var lastAppliedFrameRate: Float = 0f
    private val decodePrefs by lazy { context.getSharedPreferences("bulusky_decode", Context.MODE_PRIVATE) }
    private fun channelKey(ch: Channel): String = ch.tvgId?.ifBlank { null } ?: ch.name
    private fun renderersFactory(softPreferred: Boolean): DefaultRenderersFactory {
        // 渲染器偏好管线（FFmpeg 兜底预备）：默认 AUTO 与旧口径一致；
        // FFmpeg 扩展未打包时偏好回落 AUTO，不假装有该解码器。
        // 见 core-player/FFMPEG_FALLBACK.md。
        val rendererPreference = RendererPreferenceStore.get(context)
        val factory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(
                RendererPreferenceStore.extensionRendererMode(
                    rendererPreference, softPreferred
                )
            )
        factory.setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val all = MediaCodecUtil.getDecoderInfos(
                mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
            if (RendererPreferenceStore.preferPlatformSoftwareCodecs(
                    rendererPreference, softPreferred
                )
            ) {
                val soft = all.filter {
                    val n = it.name.lowercase()
                    n.startsWith("c2.android.") || n.startsWith("omx.google.") ||
                        n.contains("ffmpeg")
                }
                if (soft.isNotEmpty()) soft + all.filter { it !in soft } else all
            } else {
                // 用户选定硬解解码器优先（不在本机列表则忽略，保底原顺序）。
                val preferred = context.getSharedPreferences(
                    "bulusky_compat", Context.MODE_PRIVATE)
                    .getString("pref_hw_decoder", "") ?: ""
                val hit = all.firstOrNull { it.name == preferred }
                if (hit != null) listOf(hit) + all.filter { it != hit } else all
            }
        }
        return factory
    }
    private fun rebuildPlayer(softPreferred: Boolean) {
        exoPlayer?.let { old -> externalListeners.forEach { old.removeListener(it) } }
        exoPlayer?.release()
        exoPlayer = null
        softwareMode = softPreferred
        // getOrCreatePlayer 内恢复外部监听与播放约束（倍速/清晰度/HDR/音轨开关）
        getOrCreatePlayer()
    }
    /** 高级兼容设置（解码器等）变更后重建播放器使选择器生效。 */
    fun applyCompatSettings() {
        if (exoPlayer != null) rebuildPlayer(softwareMode)
    }

    /** 当前渲染器偏好（默认 AUTO，旧安装无此键即 AUTO）。 */
    fun rendererPreference(): RendererPreference =
        RendererPreferenceStore.get(context)

    /**
     * 设置渲染器偏好并重建播放器使其生效；返回该偏好当前是否
     * 真可用（FFmpeg 扩展未打包时返回 false，偏好仍落盘待
     * 扩展接入后生效，期间回落 AUTO 口径，不假装已启用）。
     */
    fun setRendererPreference(preference: RendererPreference): Boolean {
        RendererPreferenceStore.set(context, preference)
        if (exoPlayer != null) rebuildPlayer(softwareMode)
        return RendererPreferenceStore.isAvailable(preference)
    }

    private var autoSkipIntroOutroEnabled: Boolean = false
    private var introAutoSkipConsumed: Boolean = false
    private var outroAutoSkipConsumed: Boolean = false
    private var internalAutoSkipSeekInFlight: Boolean = false
    // 码率统计真实数据：BandwidthMeter 实时带宽 + AnalyticsListener 丢帧计数
    private val bandwidthMeter: DefaultBandwidthMeter =
        DefaultBandwidthMeter.getSingletonInstance(context)
    @Volatile var droppedFramesTotal: Long = 0L
        private set
    fun networkBitrateBps(): Long = bandwidthMeter.bitrateEstimate
    private val analyticsListener = object : AnalyticsListener {
        override fun onDroppedVideoFrames(
            eventTime: AnalyticsListener.EventTime,
            droppedFrames: Int,
            elapsedMs: Long
        ) {
            droppedFramesTotal += droppedFrames.toLong()
        }

        override fun onMediaItemTransition(
            eventTime: AnalyticsListener.EventTime,
            mediaItem: androidx.media3.common.MediaItem?,
            reason: Int
        ) {
            // 切集/切台丢帧清零，统计口径只算当前条目。
            droppedFramesTotal = 0L
        }
    }
    private var hdrPassthroughEnabled: Boolean = true
    private var onAutoSkipNextCallback: (() -> Unit)? = null
    private var preferredMaxResolution: String = "自动"
    private var subtitleEnabledPref: Boolean = true
    // 会话级字幕覆写：用户在播放中手动关/开字幕后，偏好重下发
    // 不得把手动选择重置；新播放会话由 resetTransientPlaybackSession 清除。
    private var sessionSubtitleDisabledOverride: Boolean? = null
    fun setSessionSubtitleDisabled(disabled: Boolean) {
        sessionSubtitleDisabledOverride = disabled
        // 播放器重建/释放瞬间下发轨道参数可能抛 IllegalState：
        // 落盘留痕不崩，覆写状态已保存、重建时由偏好下发恢复。
        runCatching {
            exoPlayer?.let { player ->
                val b = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, disabled)
                if (disabled) b.clearOverridesOfType(C.TRACK_TYPE_TEXT)
                player.trackSelectionParameters = b.build()
            }
        }.onFailure { err ->
            if (err is Error) throw err
            logPlaybackFailure("Playback subtitle toggle", err)
        }
    }
    fun clearSessionSubtitleOverride() {
        sessionSubtitleDisabledOverride = null
    }
    fun resetPlaybackStats() { droppedFramesTotal = 0L }
    fun resetTransientPlaybackSession(stopPlayer: Boolean) {
        exoPlayer?.let { player ->
            player.repeatMode = Player.REPEAT_MODE_OFF
            if (stopPlayer) {
                player.playWhenReady = false
                player.stop()
                player.clearMediaItems()
            }
        }
        introAutoSkipConsumed = false
        outroAutoSkipConsumed = false
        internalAutoSkipSeekInFlight = false
        clearSessionSubtitleOverride()
        resetPlaybackStats()
    }
    private var preferredAudioLanguagePref: String = ""
    private var preferredTextLanguagePref: String = ""

    /** 声音与字幕设置真消费：立即应用到现有播放器，后续重建也保留。 */
    fun setAudioSubtitlePreferences(
        subtitleEnabled: Boolean,
        audioLanguage: String,
        textLanguage: String
    ) {
        subtitleEnabledPref = subtitleEnabled
        preferredAudioLanguagePref = audioLanguage.trim()
        preferredTextLanguagePref = textLanguage.trim()
        exoPlayer?.let { applyStoredPreferencesTo(it) }
    }
    private var preferredPlaybackSpeed: Float = 1.0f
    /**
     * 杜比视界策略（v21 真接线，此前变量从未被消费）：OFF 或 HDR
     * 直通关闭时轨道选择优先 HEVC/AVC（避开 DV 轨黑屏），
     * AUTO/ON 时优先 DV 轨；只是轨道偏好排序，不造假输出。
     */
    var dolbyVisionMode: DolbyVisionMode = DolbyVisionMode.AUTO
        set(value) {
            field = value
            exoPlayer?.let { applyStoredPreferencesTo(it) }
        }
    private var bufferMode: String = preferredBufferMode

    /**
     * 设置页缓冲档位真消费：更新档位，已有播放器立即按新 LoadControl 重建
     * （保留软解模式，外部监听由 getOrCreatePlayer 恢复）。
     * 重建前保存当前频道/位置/播放状态，重建后按原请求头与 UA 恢复播放：
     * 点播 seek 回原位置，直播不 seek（回直播边缘），暂停状态保持暂停。
     * 仅当正在播的正是本适配器经 playChannel 下发的频道时才恢复；外部
     * 直接往播放器塞的媒体（如影视库预览）不冒充当前频道重播。
     */
    fun setBufferMode(mode: String) {
        // 重建播放器失败此前未捕获（设置页回调直达）会自动退出；
        // 落盘 + 提示，Error 上抛全局崩溃处理器。
        try {
            setBufferModeImpl(mode)
        } catch (e: Exception) {
            reportPlaybackStartFailure(
                e, "播放器重建失败，请重新选择频道",
                notifyErrorCallback = false
            )
        }
    }

    private fun setBufferModeImpl(mode: String) {
        if (mode !in listOf("低延迟", "均衡", "流畅")) return
        if (mode == bufferMode) { preferredBufferMode = mode; return }
        bufferMode = mode
        preferredBufferMode = mode
        val old = exoPlayer ?: return
        val resumeChannel = currentChannel
        val playingUri = old.currentMediaItem?.localConfiguration?.uri?.toString()
        val wasAdapterPlayback = resumeChannel != null &&
            playingUri == android.net.Uri.parse(resumeChannel.streamUrl).toString() &&
            old.mediaItemCount > 0 &&
            old.playbackState != Player.STATE_IDLE &&
            old.playbackState != Player.STATE_ENDED
        val resumePositionMs = old.currentPosition
        val resumePlayWhenReady = old.playWhenReady
        val resumeIsLive = old.isCurrentMediaItemLive ||
            old.duration == C.TIME_UNSET
        rebuildPlayer(softwareMode)
        if (wasAdapterPlayback && resumeChannel != null) {
            playChannelInternal(
                resumeChannel, lastUaOverride,
                lastVerifyCert, lastDigestUsername, lastDigestPassword,
                lastSubtitleUrl
            )
            exoPlayer?.let { player ->
                if (!resumeIsLive && resumePositionMs > 0L) {
                    player.seekTo(resumePositionMs)
                }
                player.playWhenReady = resumePlayWhenReady
            }
        }
    }

    fun getOrCreatePlayer(): ExoPlayer {
        // 缓冲档位真下发 LoadControl：低延迟快起播、流畅大缓冲抗抖动。
        val baseDurations = when (bufferMode) {
            "低延迟" -> intArrayOf(3_000, 15_000, 1_000, 2_000)
            "流畅" -> intArrayOf(30_000, 120_000, 5_000, 10_000)
            else -> intArrayOf(15_000, 60_000, 2_500, 5_000)
        }
        // 按堆上限分档封顶（未开 largeHeap，按 memoryClass）：
        // prioritizeTime=true 只在 minBuffer 内无视字节上限，
        // 峰值约等于码率乘 minBuffer；低配盒子压短 minBuffer
        // 并收紧 targetBytes，防 4K 原盘把堆撑爆 OOM。
        val am = context.getSystemService(
            android.app.ActivityManager::class.java
        )
        val heapMb = am?.memoryClass ?: 128
        val lowRam = am?.isLowRamDevice == true
        val minCapMs: Int
        val targetBytes: Int
        when {
            lowRam || heapMb <= 192 -> {
                minCapMs = 5_000; targetBytes = 48 * 1024 * 1024
            }
            heapMb <= 256 -> {
                minCapMs = 6_000; targetBytes = 64 * 1024 * 1024
            }
            heapMb <= 384 -> {
                minCapMs = 10_000; targetBytes = 96 * 1024 * 1024
            }
            else -> {
                minCapMs = 12_000; targetBytes = 96 * 1024 * 1024
            }
        }
        val durations = intArrayOf(
            minOf(baseDurations[0], minCapMs),
            baseDurations[1],
            minOf(baseDurations[2], minCapMs - 1_000),
            minOf(baseDurations[3], minCapMs - 1_000)
        )
        return exoPlayer ?: ExoPlayer.Builder(context, renderersFactory(softwareMode))
            .setBandwidthMeter(bandwidthMeter)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(durations[0], durations[1], durations[2], durations[3])
                    // 裁定口径（2026-12-31）：prioritizeTime 关闭、
                    // 字节上限 48/96MB 分档。true 时无视字节上限
                    // 一路加载到 maxBuffer 时长，高码率直播堆内存
                    // 与 GC 抖动、带宽突发抢占，是流畅度回归嫌疑；
                    // minBuffer 内仍保时长下限，不牺牲抗抖动。
                    .setTargetBufferBytes(targetBytes)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .build()
            )
            .build()
            .also { player ->
                player.addAnalyticsListener(analyticsListener)
                // 音频焦点（v21）：来电/其他应用抢焦点时 Media3 按
                // 策略暂停（transient）或降音（can-duck），焦点恢复
                // 且此前在播时自动续播；用户手动暂停不被误恢复。
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    true
                )
                player.addListener(object : Player.Listener {
                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int
                    ) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                            if (internalAutoSkipSeekInFlight) {
                                internalAutoSkipSeekInFlight = false
                            } else {
                                // 手动拖动后本集不再自动拽走。
                                introAutoSkipConsumed = true
                                if (newPosition.positionMs < oldPosition.positionMs) {
                                    outroAutoSkipConsumed = true
                                }
                            }
                        }
                    }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        // 成功起播后清掉该 URL 的软解重试标记，后续再失败可再次重试。
                        if (playbackState == Player.STATE_READY) {
                            if (softRetryDoneForUrl == currentChannel?.streamUrl) {
                                softRetryDoneForUrl = null
                            }
                            if (uaRetryDoneForUrl == currentChannel?.streamUrl) {
                                uaRetryDoneForUrl = null
                            }
                            val pending = pendingSoftMemoryKey
                            val ch = currentChannel
                            if (pending != null && softwareMode && ch != null &&
                                pending == channelKey(ch)
                            ) {
                                decodePrefs.edit().putBoolean("soft_" + pending, true).apply()
                                pendingSoftMemoryKey = null
                            }
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val info = classifyPlaybackError(error)
                        val decoderError = isDecoderError(error)
                        val ch = currentChannel
                        // 参数集缺失（SPS/PPS）：换 UA 无用，不糊弄、不记死线路，
                        // 只上报分类让 UI 提示换线路/解码模式。
                        if (info.kind == PlaybackErrorKind.PARAMETER_SET_MISSING) {
                            onPlaybackErrorInfo?.invoke(info)
                            onPlaybackError(info.message)
                            return
                        }
                        // 403/428 请求被拒：保留原请求头规则（Referer/Cookie/
                        // 敏感头同主机规则不变），只换浏览器式 UA 重试一次。
                        if (info.kind == PlaybackErrorKind.REQUEST_REJECTED &&
                            ch != null && uaRetryDoneForUrl != ch.streamUrl
                        ) {
                            uaRetryDoneForUrl = ch.streamUrl
                            onPlaybackErrorInfo?.invoke(info)
                            onPlaybackError(info.message)
                            val generationAtError = playGeneration
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                if (playGeneration == generationAtError &&
                                    currentChannel?.streamUrl == ch.streamUrl
                                ) {
                                    playChannelInternal(
                                        ch, BROWSER_USER_AGENT,
                                        lastVerifyCert, lastDigestUsername,
                                        lastDigestPassword, lastSubtitleUrl
                                    )
                                }
                            }
                            return
                        }
                        if (decoderError && ch != null && !softwareMode && decodeMode() == "smart" && softRetryDoneForUrl != ch.streamUrl) {
                            softRetryDoneForUrl = ch.streamUrl
                            pendingSoftMemoryKey = channelKey(ch)
                            onPlaybackErrorInfo?.invoke(info)
                            onPlaybackError("硬解失败，正在切换软解重试")
                            val generationAtError = playGeneration
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                // 已切到别的频道/线路则放弃旧重试，不覆盖新流。
                                if (playGeneration == generationAtError &&
                                    currentChannel?.streamUrl == ch.streamUrl
                                ) {
                                    // 重建失败落盘+提示，不在主线程
                                    // Handler 回调里未捕获自动退出。
                                    runCatching {
                                        rebuildPlayer(softPreferred = true)
                                    }.onFailure { err ->
                                        if (err is Error) throw err
                                        if (err is Exception) {
                                            reportPlaybackStartFailure(
                                                err,
                                                "播放器重建失败，请重新选择频道",
                                                notifyErrorCallback = false
                                            )
                                        }
                                        return@post
                                    }
                                    playChannelInternal(
                                        ch, lastUaOverride,
                                        lastVerifyCert, lastDigestUsername,
                                        lastDigestPassword, lastSubtitleUrl
                                    )
                                }
                            }
                            return
                        }
                        if (decoderError) {
                            // 软解也失败：不落盘记忆，并清掉旧记忆避免永久软解。
                            val pending = pendingSoftMemoryKey
                            if (pending != null) {
                                decodePrefs.edit().remove("soft_" + pending).apply()
                                pendingSoftMemoryKey = null
                            }
                            // 解码问题不是线路问题：只提示，不让外部记死线路/换线。
                            onPlaybackErrorInfo?.invoke(info)
                            onPlaybackError(info.message)
                            return
                        }
                        onPlaybackErrorInfo?.invoke(info)
                        onPlaybackError(info.message)
                    }

                    override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                        // 黑屏有声分类：有视频轨但无一被选中/支持、音频正常选中时
                        // 上报 VIDEO_TRACK_UNSUPPORTED（不打断播放、不记死线路）。
                        // HLS 切片/变体切换会高频触发本回调，同一代次同一地址
                        // 只上报一次；视频轨恢复选中后复位，再次黑屏可再报。
                        val videoGroups = tracks.groups.filter {
                            it.type == C.TRACK_TYPE_VIDEO
                        }
                        val audioSelected = tracks.groups.any {
                            it.type == C.TRACK_TYPE_AUDIO && it.isSelected
                        }
                        val videoSelected = videoGroups.any { it.isSelected }
                        val unsupported = videoGroups.isNotEmpty() && !videoSelected &&
                            audioSelected && !audioTrackDisabled
                        if (unsupported) {
                            val key = "$playGeneration|${currentChannel?.streamUrl.orEmpty()}"
                            if (lastVideoUnsupportedKey != key) {
                                lastVideoUnsupportedKey = key
                                onPlaybackErrorInfo?.invoke(
                                    PlaybackErrorInfo(
                                        PlaybackErrorKind.VIDEO_TRACK_UNSUPPORTED, null,
                                        "该线路只有声音、视频轨不受支持，请切换线路或解码模式"
                                    )
                                )
                            }
                        } else if (videoSelected) {
                            lastVideoUnsupportedKey = null
                        }
                        // 帧率匹配（系统默认开启，无开关）：取选中视频轨的真实
                        // 帧率切显示模式；拿不到帧率静默跳过。
                        if (videoSelected) {
                            val frameRate = videoGroups.firstNotNullOfOrNull { group ->
                                (0 until group.length).firstNotNullOfOrNull { index ->
                                    if (group.isTrackSelected(index)) {
                                        group.getTrackFormat(index).frameRate
                                            .takeIf { it > 0f && it.isFinite() }
                                    } else {
                                        null
                                    }
                                }
                            }
                            if (frameRate != null) applyFrameRateMatch(frameRate)
                        }
                    }
                })
                externalListeners.forEach { player.addListener(it) }
                exoPlayer = player
                applyStoredPreferencesTo(player)
            }
    }

    private fun unwrapActivity(ctx: Context): Activity? {
        var current: Context? = ctx
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }

    /**
     * 帧率匹配（系统默认开启、不展示开关，仅 Android TV 外接显示有意义）：
     * 按选中视频轨真实帧率选同分辨率、刷新率最接近帧率整数倍的显示模式，
     * 经 Window preferredDisplayModeId 下发（API 23+；compileSdk 35）。
     * 适配器不持有 PlayerView 的 SurfaceView 表面（PlayerView 自行把表面
     * 交给播放器），拿不到 Surface 对象，故不用 Surface.setFrameRate
     * （API 30+），走窗口级显示模式这条真能接通的路径。
     * 拿不到 Activity/Display/帧率、或无同分辨率模式时静默跳过，绝不崩、
     * 绝不改分辨率（避免 UI 缩放与黑屏闪烁）。相同帧率不重复下发。
     */
    @Suppress("DEPRECATION") // API <30 回退 WindowManager.defaultDisplay
    private fun applyFrameRateMatch(frameRate: Float) {
        if (platform != Platform.ANDROID_TV) return
        if (!frameRate.isFinite() || frameRate < 1f || frameRate > 240f) return
        if (kotlin.math.abs(frameRate - lastAppliedFrameRate) < 0.01f) return
        lastAppliedFrameRate = frameRate
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching {
                val activity = unwrapActivity(context) ?: return@runCatching
                val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    activity.display
                } else {
                    (activity.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
                        ?.defaultDisplay
                } ?: return@runCatching
                val currentMode = display.mode ?: return@runCatching
                val candidates = display.supportedModes.orEmpty().filter { mode ->
                    mode.physicalWidth == currentMode.physicalWidth &&
                        mode.physicalHeight == currentMode.physicalHeight &&
                        mode.refreshRate >= maxOf(frameRate - 0.5f, 50f)
                }
                if (candidates.isEmpty()) return@runCatching
                // 抖动最小优先（刷新率/帧率最接近整数倍），其次刷新率低者。
                val best = candidates.minWithOrNull(
                    compareBy<Display.Mode>(
                        { mode ->
                            val ratio = mode.refreshRate / frameRate
                            kotlin.math.abs(ratio - kotlin.math.round(ratio))
                        },
                        { it.refreshRate }
                    )
                ) ?: return@runCatching
                val window = activity.window ?: return@runCatching
                val attrs = window.attributes
                if (attrs.preferredDisplayModeId != best.modeId) {
                    attrs.preferredDisplayModeId = best.modeId
                    window.attributes = attrs
                }
            }
        }
    }

    /** 释放播放器时恢复系统默认显示模式，不把帧率模式留在 UI 上。 */
    private fun resetFrameRateMatch() {
        lastAppliedFrameRate = 0f
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching {
                val activity = unwrapActivity(context) ?: return@runCatching
                val window = activity.window ?: return@runCatching
                val attrs = window.attributes
                if (attrs.preferredDisplayModeId != 0) {
                    attrs.preferredDisplayModeId = 0
                    window.attributes = attrs
                }
            }
        }
    }

    /** 把已保存的播放约束应用到（可能刚重建的）播放器实例。 */
    private fun applyStoredPreferencesTo(player: ExoPlayer) {
        // 已释放实例下发参数抛 IllegalState 时落盘不崩；
        // 约束已存字段，下次重建重新下发。
        runCatching { applyStoredPreferencesToImpl(player) }
            .onFailure { err ->
                if (err is Error) throw err
                logPlaybackFailure("Playback preferences", err)
            }
    }

    private fun applyStoredPreferencesToImpl(player: ExoPlayer) {
        player.setPlaybackSpeed(preferredPlaybackSpeed)
        val builder = player.trackSelectionParameters.buildUpon()
        // 画质档位只约束真实轨道上限（选最接近的真实线路/版本），绝不假升分辨率。
        when (preferredMaxResolution) {
            "480P", "480" -> builder.setMaxVideoSize(854, 480)
            "720P", "720" -> builder.setMaxVideoSize(1280, 720)
            "1080P", "1080" -> builder.setMaxVideoSize(1920, 1080)
            "2K" -> builder.setMaxVideoSize(2560, 1440)
            "4K", "4K HDR" -> builder.setMaxVideoSize(3840, 2160)
            else -> builder.clearVideoSizeConstraints()
        }
        // 声音与字幕偏好真下发：默认字幕开关 + 偏好语言（空=不强制）。
        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, sessionSubtitleDisabledOverride ?: !subtitleEnabledPref)
        builder.setPreferredAudioLanguage(
            preferredAudioLanguagePref.ifBlank { null }
        )
        builder.setPreferredTextLanguage(
            preferredTextLanguagePref.ifBlank { null }
        )
        if (!hdrPassthroughEnabled ||
            dolbyVisionMode == DolbyVisionMode.OFF
        ) {
            // 关闭 DV/HDR 直通：优先 HEVC 基础层/AVC，避开 DV 轨。
            builder.setPreferredVideoMimeTypes(
                MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H264
            )
        } else {
            // AUTO/ON：DV 轨优先，其后 HEVC/AVC 兜底。
            builder.setPreferredVideoMimeTypes(
                MimeTypes.VIDEO_DOLBY_VISION,
                MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H264
            )
        }
        builder.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, audioTrackDisabled)
        player.trackSelectionParameters = builder.build()
    }

    /**
     * 频道级 HTTP 客户端：敏感头只发原始 origin（scheme+host+有效
     * 端口全等，跨 origin 重定向逐跳剥离，Range 等非敏感头保留）；
     * [verifyCert]=false 时仅本客户端装 trust-all + 主机名放行
     * （挂载自签证书场景，不影响其他播放）；Digest 凭据非空时装
     * [DigestAuthenticator] 真应答 401 挑战。
     */
    private fun buildChannelHttpClient(
        streamUrl: String,
        headers: Map<String, String>,
        verifyCert: Boolean = true,
        digestUsername: String = "",
        digestPassword: String = ""
    ): OkHttpClient {
        val origin = streamUrl.toHttpUrlOrNull()
        val sensitive = headers.filterKeys { it.lowercase() in SENSITIVE_HEADERS }
        if (origin == null ||
            (sensitive.isEmpty() && verifyCert && digestUsername.isBlank())
        ) {
            return baseOkHttpClient
        }
        val builder = baseOkHttpClient.newBuilder()
        if (!verifyCert) {
            val trustManager = object : X509TrustManager {
                override fun checkClientTrusted(
                    chain: Array<out X509Certificate>?, authType: String?
                ) = Unit

                override fun checkServerTrusted(
                    chain: Array<out X509Certificate>?, authType: String?
                ) = Unit

                override fun getAcceptedIssuers() =
                    emptyArray<X509Certificate>()
            }
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(trustManager), SecureRandom())
            builder.sslSocketFactory(sslContext.socketFactory, trustManager)
            builder.hostnameVerifier { _, _ -> true }
        }
        if (digestUsername.isNotBlank()) {
            builder.authenticator(
                DigestAuthenticator(
                    origin.scheme, origin.host, origin.port,
                    digestUsername, digestPassword
                )
            )
        }
        if (sensitive.isNotEmpty()) {
            // 网络拦截器对每一跳（含重定向）都执行：应用拦截器看不到
            // 重定向请求，敏感头会在跨 origin 跳转时被原样带走。
            // 每一跳校验 scheme 只允许 http/https，敏感头只发给与
            // 原始地址 scheme+host+有效端口全等的 origin，其余剥离；
            // Range/User-Agent/Referer 不动（断点续播保留）。
            builder.addNetworkInterceptor { chain ->
                val request = chain.request()
                val scheme = request.url.scheme.lowercase()
                if (scheme != "http" && scheme != "https") {
                    throw java.io.IOException("redirect to non-http scheme blocked")
                }
                val requestBuilder = request.newBuilder()
                val sameOrigin = isCredentialOrigin(
                    origin.scheme, origin.host, origin.port,
                    scheme, request.url.host, request.url.port
                )
                if (sameOrigin) {
                    for ((k, v) in sensitive) {
                        if (request.header(k) == null &&
                            PlaybackUrlSafety.isSafeHeaderValue(v)
                        ) {
                            requestBuilder.header(k, v)
                        }
                    }
                } else {
                    for (name in SENSITIVE_HEADERS) {
                        requestBuilder.removeHeader(name)
                    }
                }
                chain.proceed(requestBuilder.build())
            }
        }
        return builder.build()
    }

    /** 解码模式：smart=硬解优先失败自动软解并记忆；hardware=只硬解；software=只软解。设置页写入同一 prefs。 */
    fun decodeMode(): String =
        decodePrefs.getString("pref_decode_mode", "smart") ?: "smart"

    /**
     * 播放 URL 路径规范化：文件名含空格/中文/[ ]/# 时旧地址
     * OkHttp toHttpUrlOrNull 解析为 null，鉴权/Digest/证书客户端
     * 被整体跳过（整库播不了）；此处百分号编码路径段非法字符，
     * 已有 %XX 与查询串原样保留，authority 段不动。
     */
    private fun normalizeStreamUrl(rawUrl: String): String {
        val schemeIdx = rawUrl.indexOf("://")
        if (schemeIdx < 0) return rawUrl
        val pathStart = rawUrl.indexOf('/', schemeIdx + 3)
        if (pathStart < 0) return rawUrl
        val queryStart = rawUrl.indexOf('?', pathStart)
            .takeIf { it >= 0 } ?: rawUrl.length
        val out = StringBuilder(rawUrl.length)
        out.append(rawUrl.substring(0, pathStart))
        var i = pathStart
        while (i < queryStart) {
            val c = rawUrl[i]
            when {
                c == '%' && i + 2 < queryStart &&
                    rawUrl.substring(i + 1, i + 3)
                        .toIntOrNull(16) != null -> {
                    out.append(rawUrl.substring(i, i + 3))
                    i += 3
                }
                c.code > 0x7F || c == ' ' || c in "<>\"{ }|^`\\#[]" -> {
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
        out.append(rawUrl.substring(queryStart))
        return out.toString()
    }

    /**
     * 剥离 URL 内嵌 userinfo 凭据并转 Authorization 头：播放 URL 不带明文账号密码。
     * 已有 Authorization 头时以已有头为准；解析失败原样返回。
     */
    private fun stripUserInfo(channel: Channel): Channel {
        val uri = runCatching { java.net.URI(channel.streamUrl) }.getOrNull()
            ?: return channel
        val userInfo = uri.userInfo ?: return channel
        if (userInfo.isBlank()) return channel
        val cleanUrl = runCatching {
            java.net.URI(uri.scheme, null, uri.host, uri.port, uri.path, uri.query, uri.fragment)
                .toASCIIString()
        }.getOrNull() ?: return channel
        val hasAuth = channel.httpHeaders.keys.any { it.equals("Authorization", true) }
        val headers = if (hasAuth) channel.httpHeaders else channel.httpHeaders + (
            "Authorization" to "Basic " + android.util.Base64.encodeToString(
                userInfo.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP
            )
            )
        return channel.copy(streamUrl = cleanUrl, httpHeaders = headers)
    }

    /**
     * 播放频道。[verifyCert]=false 时仅本次播放跳过证书校验（挂载
     * 自签场景，UI 批按挂载设置传入）；[digestUsername]/[digestPassword]
     * 非空时装 Digest 应答（WebDAV Digest-only 服务器）。
     * 默认值保持旧调用兼容。
     */
    fun playChannel(
        rawChannel: Channel,
        verifyCert: Boolean = true,
        digestUsername: String = "",
        digestPassword: String = "",
        // 外挂字幕地址（扫描同名真发现才传，空=无）；与视频共用
        // 同一数据源工厂，鉴权头/证书/Digest 口径一致。
        subtitleUrl: String = ""
    ) {
        playChannelInternal(
            rawChannel, uaOverride = null,
            verifyCert, digestUsername, digestPassword, subtitleUrl
        )
    }

    private fun playChannelInternal(
        rawChannel: Channel,
        uaOverride: String?,
        verifyCert: Boolean = true,
        digestUsername: String = "",
        digestPassword: String = "",
        subtitleUrl: String = ""
    ) {
        // 起播全路径（公开入口/换 UA 重试/软解重试/缓冲重建恢复）
        // 同步异常统一在此捕获：脱敏落盘 + 提示，不自动退出；
        // Error（如 OOM）上抛全局崩溃处理器落盘。
        try {
            playChannelInternalImpl(
                rawChannel, uaOverride, verifyCert,
                digestUsername, digestPassword, subtitleUrl
            )
        } catch (e: Exception) {
            reportPlaybackStartFailure(e)
        }
    }

    private fun playChannelInternalImpl(
        rawChannel: Channel,
        uaOverride: String?,
        verifyCert: Boolean = true,
        digestUsername: String = "",
        digestPassword: String = "",
        subtitleUrl: String = ""
    ) {
        // URL 注入拒绝（第十四节第 6 项）：file:// 等非播放 scheme、控制字符
        // 一律不交给播放引擎；content:// 本地 SAF 挂载放行。
        val safety = PlaybackUrlSafety.validateStreamUrl(
            rawChannel.streamUrl, allowLocalContent = true
        )
        if (!safety.ok) {
            val info = PlaybackErrorInfo(
                PlaybackErrorKind.FORMAT_UNSUPPORTED, null,
                "播放地址不合法，已拒绝播放"
            )
            onPlaybackErrorInfo?.invoke(info)
            onPlaybackError(info.message)
            return
        }
        // 未显式传 Digest 凭据时，URL 内嵌 userinfo 拆作凭据兜底
        // （stripUserInfo 同时把它转 Basic 头，Digest 挑战时应答器接管）。
        val userInfoCreds = if (digestUsername.isBlank()) {
            runCatching { java.net.URI(rawChannel.streamUrl).userInfo }
                .getOrNull()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val effectiveDigestUser = digestUsername.ifBlank {
            userInfoCreds?.substringBefore(':').orEmpty()
        }
        val effectiveDigestPass = if (digestUsername.isNotBlank()) {
            digestPassword
        } else {
            userInfoCreds?.substringAfter(':', "").orEmpty()
        }
        val stripped = stripUserInfo(rawChannel)
        val channel = stripped.copy(
            streamUrl = normalizeStreamUrl(stripped.streamUrl)
        )
        playGeneration++
        currentChannel = channel
        lastUaOverride = uaOverride
        lastVerifyCert = verifyCert
        lastDigestUsername = effectiveDigestUser
        lastDigestPassword = effectiveDigestPass
        // 重建恢复（缓冲改档/换 UA/软解）不丢外挂字幕：内部重试
        // 传空时沿用上次字幕，新播放显式传空才清除由调用方决定——
        // playChannel 公开入口恒传参，故此处直接赋值。
        lastSubtitleUrl = subtitleUrl
        introAutoSkipConsumed = false
        outroAutoSkipConsumed = false
        internalAutoSkipSeekInFlight = false
        resetPlaybackStats()
        lastVideoUnsupportedKey = null
        val wantSoft = when (decodeMode()) {
            "software" -> true
            "hardware" -> false
            else -> decodePrefs.getBoolean("soft_" + channelKey(channel), false)
        }
        if (wantSoft != softwareMode) rebuildPlayer(softPreferred = wantSoft)
        val player = getOrCreatePlayer()
        val nonSensitiveHeaders = channel.httpHeaders.filterKeys { it.lowercase() !in SENSITIVE_HEADERS }
        val userAgent = uaOverride
            ?: nonSensitiveHeaders.entries
                .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                ?.value
                ?.takeIf { it.isNotBlank() && PlaybackUrlSafety.isSafeHeaderValue(it) }
            ?: DEFAULT_USER_AGENT
        val remainingHeaders = nonSensitiveHeaders.filterKeys {
            !it.equals("User-Agent", ignoreCase = true)
        }.filter { (name, value) ->
            PlaybackUrlSafety.isSafeHeaderName(name) &&
                PlaybackUrlSafety.isSafeHeaderValue(value)
        }

        val client = buildChannelHttpClient(
            channel.streamUrl, channel.httpHeaders,
            verifyCert, effectiveDigestUser, effectiveDigestPass
        )
        val httpFactory = OkHttpDataSource.Factory(client)
            .setUserAgent(userAgent)
            .apply {
                if (remainingHeaders.isNotEmpty()) {
                    setDefaultRequestProperties(remainingHeaders)
                }
            }
        // DefaultDataSource 按 scheme 分流：http/https 走上面的 OkHttp（带 headers），
        // content://（本地 SAF）走 ContentDataSource、file:// 走 FileDataSource，
        // 本地挂载条目因此能真播，不再把 content:// 塞给只支持 http 的 OkHttp。
        val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)

        val mediaItemBuilder = MediaItem.Builder()
            .setUri(channel.streamUrl)
        val subMime = subtitleMimeType(subtitleUrl)
        if (subtitleUrl.isNotBlank() && subMime != null &&
            PlaybackUrlSafety.validateStreamUrl(
                subtitleUrl, allowLocalContent = true
            ).ok
        ) {
            mediaItemBuilder.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(
                        android.net.Uri.parse(subtitleUrl)
                    )
                        .setMimeType(subMime)
                        .setLanguage("zh")
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build()
                )
            )
        }
        val mediaItem = mediaItemBuilder.build()
        val mediaSource = if (channel.streamUrl.startsWith(
                "rtsp://", ignoreCase = true)) {
            // RTSP 真接 media3-rtsp：TCP/UDP 由高级兼容设置控制。
            val useTcp = context.getSharedPreferences(
                "bulusky_compat", Context.MODE_PRIVATE)
                .getBoolean("pref_rtsp_tcp", true)
            RtspMediaSource.Factory().setForceUseRtpTcp(useTcp)
                .createMediaSource(mediaItem)
        } else {
            DefaultMediaSourceFactory(dataSourceFactory)
                .createMediaSource(mediaItem)
        }

        player.stop()
        player.clearMediaItems()
        player.setMediaSource(mediaSource)
        player.prepare()
        player.playWhenReady = true
    }

    /** 外挂字幕 MIME（按扩展名，忽略查询串）；不支持返回 null 不挂载。 */
    private fun subtitleMimeType(url: String): String? {
        val path = url.substringBefore('?').lowercase()
        return when {
            path.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
            path.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            path.endsWith(".ass") || path.endsWith(".ssa") ->
                MimeTypes.TEXT_SSA
            else -> null
        }
    }

    /**
     * 流探测（阻塞，须在 IO 线程调用）：与播放共用同一套请求头规则——
     * 自定义 User-Agent/Referer 真带进探测请求，敏感头只发原始主机，
     * 重定向逐跳校验。先 HEAD，服务器不支持时 GET Range 0-0 兜底。
     */
    fun probeStreamBlocking(
        rawChannel: Channel,
        verifyCert: Boolean = true,
        digestUsername: String = "",
        digestPassword: String = ""
    ): StreamProbeResult {
        val channel = stripUserInfo(rawChannel)
        if (!PlaybackUrlSafety.isHttpUrl(channel.streamUrl)) {
            return StreamProbeResult(
                false, null, PlaybackErrorKind.FORMAT_UNSUPPORTED,
                "播放地址不合法，已拒绝探测"
            )
        }
        val client = buildChannelHttpClient(
            channel.streamUrl, channel.httpHeaders,
            verifyCert, digestUsername, digestPassword
        )
        val userAgent = channel.httpHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() && PlaybackUrlSafety.isSafeHeaderValue(it) }
            ?: DEFAULT_USER_AGENT
        fun buildRequest(method: String): okhttp3.Request {
            val builder = okhttp3.Request.Builder()
                .url(channel.streamUrl)
                .header("User-Agent", userAgent)
            for ((name, value) in channel.httpHeaders) {
                if (name.equals("User-Agent", ignoreCase = true)) continue
                if (name.lowercase() in SENSITIVE_HEADERS) continue
                if (PlaybackUrlSafety.isSafeHeaderName(name) &&
                    PlaybackUrlSafety.isSafeHeaderValue(value)
                ) {
                    builder.header(name, value)
                }
            }
            if (method == "HEAD") {
                builder.head()
            } else {
                builder.get().header("Range", "bytes=0-0")
            }
            return builder.build()
        }
        return try {
            var status: Int
            client.newCall(buildRequest("HEAD")).execute().use { response ->
                status = response.code
            }
            if (status == 405 || status == 501) {
                client.newCall(buildRequest("GET")).execute().use { response ->
                    status = response.code
                }
            }
            when {
                status in 200..399 -> StreamProbeResult(
                    true, status, PlaybackErrorKind.UNKNOWN, "线路可达"
                )
                status == 403 || status == 428 -> StreamProbeResult(
                    false, status, PlaybackErrorKind.REQUEST_REJECTED,
                    "源站拒绝了探测请求"
                )
                else -> StreamProbeResult(
                    false, status, PlaybackErrorKind.HTTP_ERROR,
                    DiagnosticsEngine.classifyHttpFailure(status).second
                )
            }
        } catch (e: Exception) {
            StreamProbeResult(
                false, null, PlaybackErrorKind.NETWORK_ERROR,
                DiagnosticsEngine.classifyHttpFailure(
                    null, e.javaClass.simpleName + " " + (e.message ?: "")
                ).second
            )
        }
    }

    /**
     * Probes real hardware codec and display HDR capabilities without fabricating 4K/DV support.
     */
    fun probeVideoCapability(): VideoCapability {
        val videoCodecs = mutableSetOf<String>()
        val audioCodecs = mutableSetOf<String>()
        var maxWidth = 1920
        var maxHeight = 1080
        val hdrTypes = mutableSetOf(HdrType.SDR)

        val codecInfos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        for (info in codecInfos) {
            if (info.isEncoder) continue
            for (mime in info.supportedTypes) {
                when (mime.lowercase()) {
                    MimeTypes.VIDEO_H264 -> videoCodecs.add("h264")
                    MimeTypes.VIDEO_H265 -> {
                        videoCodecs.add("hevc")
                        val vCaps = runCatching { info.getCapabilitiesForType(mime).videoCapabilities }.getOrNull()
                        if (vCaps != null && vCaps.isSizeSupported(3840, 2160)) {
                            maxWidth = maxOf(maxWidth, 3840)
                            maxHeight = maxOf(maxHeight, 2160)
                        }
                    }
                    MimeTypes.VIDEO_VP9 -> videoCodecs.add("vp9")
                    MimeTypes.VIDEO_AV1 -> videoCodecs.add("av1")
                    MimeTypes.VIDEO_DOLBY_VISION -> {
                        videoCodecs.add("dolby-vision")
                        val profileLevels = runCatching { info.getCapabilitiesForType(mime).profileLevels }.getOrNull().orEmpty()
                        for (pl in profileLevels) {
                            when (pl.profile) {
                                MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheStn -> hdrTypes.add(HdrType.DOLBY_VISION_P5)
                                MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheDtr -> hdrTypes.add(HdrType.DOLBY_VISION_P7)
                                MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheSt -> hdrTypes.add(HdrType.DOLBY_VISION_P8)
                            }
                        }
                    }
                    MimeTypes.AUDIO_AAC -> audioCodecs.add("aac")
                    MimeTypes.AUDIO_MPEG -> audioCodecs.add("mp3")
                    MimeTypes.AUDIO_AC3 -> audioCodecs.add("ac3")
                    MimeTypes.AUDIO_E_AC3 -> audioCodecs.add("eac3")
                    MimeTypes.AUDIO_DTS -> audioCodecs.add("dts")
                }
            }
        }

        val displaySupportsHdr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            @Suppress("DEPRECATION")
            val caps = wm?.defaultDisplay?.hdrCapabilities?.supportedHdrTypes ?: IntArray(0)
            if (Display.HdrCapabilities.HDR_TYPE_HDR10 in caps) hdrTypes.add(HdrType.HDR10)
            if (Display.HdrCapabilities.HDR_TYPE_HLG in caps) hdrTypes.add(HdrType.HLG)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS in caps
            ) {
                hdrTypes.add(HdrType.HDR10_PLUS)
            }
            caps.isNotEmpty()
        } else {
            false
        }

        return VideoCapability(
            platform = platform,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            osVersion = Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString(),
            maxWidth = maxWidth,
            maxHeight = maxHeight,
            hardwareDecodeSupported = videoCodecs.isNotEmpty(),
            supportedVideoCodecs = videoCodecs,
            supportedAudioCodecs = audioCodecs,
            supportedHdrTypes = hdrTypes,
            displaySupportsHdr = displaySupportsHdr,
            hdmiOutputCapable = (platform == Platform.ANDROID_TV)
        )
    }

    fun selectAudioTrackDisabled(disabled: Boolean) {
        audioTrackDisabled = disabled
        exoPlayer?.let { applyStoredPreferencesTo(it) }
    }

    fun setOnAutoSkipNext(callback: (() -> Unit)?) {
        onAutoSkipNextCallback = callback
    }

    fun evaluateAutoSkipIntroOutro(introSkipSec: Long = 90L, outroLeadSec: Long = 90L) {
        if (!autoSkipIntroOutroEnabled) return
        val player = exoPlayer ?: return
        if (player.playbackState == Player.STATE_IDLE) return
        if (player.isCurrentMediaItemLive) return
        val durationMs = player.duration
        val posMs = player.currentPosition
        if (durationMs < 600_000L || posMs < 0L) return
        // 无章节标记兜底：仅从头起播（pos<=5s）触发一次；
        // 续播/回拖进片头区不再被拽走（手动 seek 亦锁定，见监听）。
        if (!introAutoSkipConsumed && introSkipSec > 0L) {
            val introMs = introSkipSec * 1000L
            if (posMs in 0L..5_000L && durationMs > introMs + 120_000L) {
                introAutoSkipConsumed = true
                internalAutoSkipSeekInFlight = true
                runCatching { player.seekTo(introMs) }
                    .onFailure { err ->
                        internalAutoSkipSeekInFlight = false
                        if (err is Error) throw err
                        logPlaybackFailure("Playback auto-skip", err)
                    }
                return
            } else if (posMs > 5_000L) {
                introAutoSkipConsumed = true
            }
        }
        if (!outroAutoSkipConsumed && outroLeadSec > 0L) {
            val remainingMs = durationMs - posMs
            if (remainingMs in 1L..(outroLeadSec * 1000L)) {
                outroAutoSkipConsumed = true
                runCatching { onAutoSkipNextCallback?.invoke() }
                    .onFailure { err ->
                        if (err is Error) throw err
                        logPlaybackFailure("Playback auto-skip", err)
                    }
            }
        }
    }

    fun release() {
        // 销毁路径异常不二次崩溃，落盘留痕后继续释放引用。
        runCatching { exoPlayer?.stop() }
            .onFailure { logPlaybackFailure("Playback release", it) }
        runCatching { exoPlayer?.release() }
            .onFailure { logPlaybackFailure("Playback release", it) }
        exoPlayer = null
        resetFrameRateMatch()
    }

    fun applyPlaybackPreferences(playbackSpeed: Float, maxResolution: String, autoSkipIntroOutro: Boolean, hdrPassthrough: Boolean = true, bufferMode: String = preferredBufferMode) {
        setBufferMode(bufferMode)
        preferredPlaybackSpeed = playbackSpeed.coerceIn(0.5f, 2.5f)
        preferredMaxResolution = maxResolution.ifBlank { "自动" }
        autoSkipIntroOutroEnabled = autoSkipIntroOutro
        hdrPassthroughEnabled = hdrPassthrough
        exoPlayer?.let { applyStoredPreferencesTo(it) }
    }
}
