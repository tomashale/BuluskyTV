package com.bulusky.tv.player

enum class PlaybackKernel { MEDIA3, LIBVLC }

data class FailoverDecision(
    val action: String,
    val kernel: PlaybackKernel,
    val targetUrl: String,
    val reason: String
)

class AutoFailoverCoordinator(private val maxMedia3Retries: Int = 2) {
    private var urls: List<String> = emptyList()
    private var index = 0
    private var retries = 0
    var activeKernel: PlaybackKernel = PlaybackKernel.MEDIA3
        private set

    fun configure(primary: String, backups: List<String> = emptyList()) {
        urls = (listOf(primary) + backups).filter { it.isNotBlank() }
        index = 0; retries = 0; activeKernel = PlaybackKernel.MEDIA3
    }

    fun onFailure(decoderUnsupported: Boolean = false): FailoverDecision {
        if (urls.isEmpty()) return FailoverDecision("give_up", activeKernel, "", "没有可用的播放源。")
        val current = urls[index]
        if (decoderUnsupported && activeKernel == PlaybackKernel.MEDIA3) {
            activeKernel = PlaybackKernel.LIBVLC
            return FailoverDecision("switch_libvlc", activeKernel, current, "Media3 解码不支持，已自动切至 libVLC/FFmpeg。")
        }
        if (activeKernel == PlaybackKernel.MEDIA3 && retries < maxMedia3Retries) {
            retries++
            return FailoverDecision("retry_media3", activeKernel, current, "Media3 重试（$retries/$maxMedia3Retries）。")
        }
        if (activeKernel == PlaybackKernel.MEDIA3) {
            activeKernel = PlaybackKernel.LIBVLC
            return FailoverDecision("switch_libvlc", activeKernel, current, "Media3 重试失败，已自动切至 libVLC/FFmpeg。")
        }
        if (index + 1 < urls.size) {
            index++; retries = 0; activeKernel = PlaybackKernel.MEDIA3
            return FailoverDecision("switch_backup", activeKernel, urls[index], "已自动切换至备用源 #${index + 1}。")
        }
        return FailoverDecision("give_up", activeKernel, current, "所有内核与备用源均失败。")
    }
}

data class AiSubtitleConfig(val enabled: Boolean = false, val endpointUrl: String = "", val targetLanguage: String = "zh-CN")
data class SubtitleCue(val text: String, val translatedText: String? = null)
