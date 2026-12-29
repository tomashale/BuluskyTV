package com.bulusky.tv.player

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import android.view.WindowManager
import androidx.annotation.OptIn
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
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.bulusky.tv.core.Channel
import com.bulusky.tv.core.DiagnosticsEngine
import com.bulusky.tv.core.DolbyVisionMode
import com.bulusky.tv.core.HdrType
import com.bulusky.tv.core.Platform
import com.bulusky.tv.core.VideoCapability
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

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

@OptIn(UnstableApi::class)
class Media3PlayerAdapter(
    private val context: Context,
    private val platform: Platform,
    private val onPlaybackError: (categoryMessage: String) -> Unit
) {
    companion object {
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

        const val DEFAULT_USER_AGENT = "BuluskyTV/1.0 (Android)"
        val SENSITIVE_HEADERS = setOf(
            "authorization",
            "proxy-authorization",
            "cookie",
            "x-auth",
            "x-token"
        )
    }

    private val cookieJar = InMemoryCookieJar()

    private val baseOkHttpClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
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
    private var softRetryDoneForUrl: String? = null
    // 待确认的软解记忆：软解真正起播成功（STATE_READY）后才落盘（v16 B7）。
    private var pendingSoftMemoryKey: String? = null
    // 起播代次：软解重试的延迟重建只对仍为当前代次的频道生效，
    // 用户已切台/切线时旧重试不得覆盖新流。
    private var playGeneration: Long = 0L
    private val decodePrefs by lazy { context.getSharedPreferences("bulusky_decode", Context.MODE_PRIVATE) }
    private fun channelKey(ch: Channel): String = ch.tvgId?.ifBlank { null } ?: ch.name
    private fun renderersFactory(softPreferred: Boolean): DefaultRenderersFactory {
        val factory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(
                if (softPreferred) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            )
        if (softPreferred) {
            factory.setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                val all = MediaCodecUtil.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
                val soft = all.filter {
                    val n = it.name.lowercase()
                    n.startsWith("c2.android.") || n.startsWith("omx.google.") || n.contains("ffmpeg")
                }
                if (soft.isNotEmpty()) soft + all.filter { it !in soft } else all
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
    private var autoSkipIntroOutroEnabled: Boolean = false
    private var hdrPassthroughEnabled: Boolean = true
    private var onAutoSkipNextCallback: (() -> Unit)? = null
    private var preferredMaxResolution: String = "自动"
    private var preferredPlaybackSpeed: Float = 1.0f
    var dolbyVisionMode: DolbyVisionMode = DolbyVisionMode.AUTO

    fun getOrCreatePlayer(): ExoPlayer {
        return exoPlayer ?: ExoPlayer.Builder(context, renderersFactory(softwareMode))
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15_000, 60_000, 2_500, 5_000)
                    .build()
            )
            .build()
            .also { player ->
                player.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        // 成功起播后清掉该 URL 的软解重试标记，后续再失败可再次重试。
                        if (playbackState == Player.STATE_READY) {
                            if (softRetryDoneForUrl == currentChannel?.streamUrl) {
                                softRetryDoneForUrl = null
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
                        val decoderError = isDecoderError(error)
                        val ch = currentChannel
                        if (decoderError && ch != null && !softwareMode && decodeMode() == "smart" && softRetryDoneForUrl != ch.streamUrl) {
                            softRetryDoneForUrl = ch.streamUrl
                            pendingSoftMemoryKey = channelKey(ch)
                            onPlaybackError("硬解失败，正在切换软解重试")
                            val generationAtError = playGeneration
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                // 已切到别的频道/线路则放弃旧重试，不覆盖新流。
                                if (playGeneration == generationAtError &&
                                    currentChannel?.streamUrl == ch.streamUrl
                                ) {
                                    rebuildPlayer(softPreferred = true)
                                    playChannel(ch)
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
                            onPlaybackError("解码失败，可在设置中切换解码模式后重试")
                            return
                        }
                        val httpStatus = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                        val (_, message) = DiagnosticsEngine.classifyHttpFailure(
                            httpStatus = httpStatus,
                            errorMessage = error.errorCodeName + " " + (error.message ?: "")
                        )
                        onPlaybackError(message)
                    }
                })
                externalListeners.forEach { player.addListener(it) }
                exoPlayer = player
                applyStoredPreferencesTo(player)
            }
    }

    /** 把已保存的播放约束应用到（可能刚重建的）播放器实例。 */
    private fun applyStoredPreferencesTo(player: ExoPlayer) {
        player.setPlaybackSpeed(preferredPlaybackSpeed)
        val builder = player.trackSelectionParameters.buildUpon()
        when (preferredMaxResolution) {
            "480P" -> builder.setMaxVideoSize(854, 480)
            "720P" -> builder.setMaxVideoSize(1280, 720)
            "1080P" -> builder.setMaxVideoSize(1920, 1080)
            "4K" -> builder.setMaxVideoSize(3840, 2160)
            else -> builder.clearVideoSizeConstraints()
        }
        if (!hdrPassthroughEnabled) {
            builder.setPreferredVideoMimeTypes("video/avc", "video/hevc")
        } else {
            builder.setPreferredVideoMimeTypes()
        }
        builder.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, audioTrackDisabled)
        player.trackSelectionParameters = builder.build()
    }

    private fun buildChannelHttpClient(streamUrl: String, headers: Map<String, String>): OkHttpClient {
        val originHost = streamUrl.toHttpUrlOrNull()?.host?.lowercase()
        val sensitive = headers.filterKeys { it.lowercase() in SENSITIVE_HEADERS }
        if (sensitive.isEmpty() || originHost == null) {
            return baseOkHttpClient
        }
        return baseOkHttpClient.newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                if (request.url.host.lowercase() == originHost) {
                    val builder = request.newBuilder()
                    for ((k, v) in sensitive) {
                        if (request.header(k) == null) {
                            builder.header(k, v)
                        }
                    }
                    chain.proceed(builder.build())
                } else {
                    // Do not forward Authorization/Cookie/Token across different redirect hosts.
                    chain.proceed(request)
                }
            }
            .build()
    }

    /** 解码模式：smart=硬解优先失败自动软解并记忆；hardware=只硬解；software=只软解。设置页写入同一 prefs。 */
    fun decodeMode(): String =
        decodePrefs.getString("pref_decode_mode", "smart") ?: "smart"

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

    fun playChannel(rawChannel: Channel) {
        val channel = stripUserInfo(rawChannel)
        playGeneration++
        currentChannel = channel
        val wantSoft = when (decodeMode()) {
            "software" -> true
            "hardware" -> false
            else -> decodePrefs.getBoolean("soft_" + channelKey(channel), false)
        }
        if (wantSoft != softwareMode) rebuildPlayer(softPreferred = wantSoft)
        val player = getOrCreatePlayer()
        val nonSensitiveHeaders = channel.httpHeaders.filterKeys { it.lowercase() !in SENSITIVE_HEADERS }
        val userAgent = nonSensitiveHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_USER_AGENT
        val remainingHeaders = nonSensitiveHeaders.filterKeys { !it.equals("User-Agent", ignoreCase = true) }

        val client = buildChannelHttpClient(channel.streamUrl, channel.httpHeaders)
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

        val mediaSource = DefaultMediaSourceFactory(dataSourceFactory)
            .createMediaSource(MediaItem.fromUri(channel.streamUrl))

        player.stop()
        player.clearMediaItems()
        player.setMediaSource(mediaSource)
        player.prepare()
        player.playWhenReady = true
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
        if (player.isCurrentMediaItemLive) return
        val durationMs = player.duration
        val posMs = player.currentPosition
        if (durationMs <= 180_000L || posMs < 0L) return

        val introMs = introSkipSec * 1000L
        if (posMs < introMs && durationMs > introMs + 30_000L) {
            player.seekTo(introMs)
            return
        }

        val remainingMs = durationMs - posMs
        if (remainingMs in 1L..(outroLeadSec * 1000L)) {
            onAutoSkipNextCallback?.invoke()
        }
    }

    fun release() {
        exoPlayer?.stop()
        exoPlayer?.release()
        exoPlayer = null
    }

    fun applyPlaybackPreferences(playbackSpeed: Float, maxResolution: String, autoSkipIntroOutro: Boolean, hdrPassthrough: Boolean = true) {
        preferredPlaybackSpeed = playbackSpeed.coerceIn(0.5f, 2.5f)
        preferredMaxResolution = maxResolution.ifBlank { "自动" }
        autoSkipIntroOutroEnabled = autoSkipIntroOutro
        hdrPassthroughEnabled = hdrPassthrough
        exoPlayer?.let { applyStoredPreferencesTo(it) }
    }
}
