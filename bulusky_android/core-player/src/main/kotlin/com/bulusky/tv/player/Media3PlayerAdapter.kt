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
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.bulusky.tv.core.Channel
import com.bulusky.tv.core.DiagnosticsEngine
import com.bulusky.tv.core.DolbyVisionMode
import com.bulusky.tv.core.HdrType
import com.bulusky.tv.core.Platform
import com.bulusky.tv.core.VideoCapability
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class Media3PlayerAdapter(
    private val context: Context,
    private val platform: Platform,
    private val onPlaybackError: (categoryMessage: String) -> Unit
) {
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private var exoPlayer: ExoPlayer? = null
    var dolbyVisionMode: DolbyVisionMode = DolbyVisionMode.AUTO

    fun getOrCreatePlayer(): ExoPlayer {
        return exoPlayer ?: ExoPlayer.Builder(context)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15_000, 60_000, 2_500, 5_000)
                    .build()
            )
            .build()
            .also { player ->
                player.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        val (_, message) = DiagnosticsEngine.classifyHttpFailure(
                            httpStatus = null,
                            errorMessage = error.errorCodeName + " " + (error.message ?: "")
                        )
                        onPlaybackError(message)
                    }
                })
                exoPlayer = player
            }
    }

    fun playChannel(channel: Channel) {
        val player = getOrCreatePlayer()
        val dataSourceFactory = OkHttpDataSource.Factory(okHttpClient).apply {
            if (channel.httpHeaders.isNotEmpty()) {
                setDefaultRequestProperties(channel.httpHeaders)
            }
        }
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
        exoPlayer?.let { player ->
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, disabled)
                .build()
        }
    }

    fun release() {
        exoPlayer?.stop()
        exoPlayer?.release()
        exoPlayer = null
    }
}
