package com.bulusky.tv.data

enum class AndroidEngineRoute(val label: String) {
    MEDIA3_HW("Media3 · 硬件HDR/直通"),
    LIBVLC_COMPAT("LibVLC · 兼容软解")
}

data class HighBitratePlaybackProfile(
    val minBufferMs: Int = 15_000,
    val maxBufferMs: Int = 60_000,
    val bufferForPlaybackMs: Int = 5_000,
    val vlcNetworkCachingMs: Int = 8_000,
    val vlcFileCachingMs: Int = 5_000,
    val enableHdmiAudioPassthroughOnTv: Boolean = true,
    val preferHardwareDecoding: Boolean = true
) {
    fun chooseEngine(url: String, preferredMode: String = "AUTO"): AndroidEngineRoute {
        val mode = preferredMode.lowercase()
        if (mode.contains("vlc") || mode.contains("compat")) return AndroidEngineRoute.LIBVLC_COMPAT
        if (mode.contains("media3") || mode.contains("exo") || mode.contains("hw")) return AndroidEngineRoute.MEDIA3_HW

        val lower = url.lowercase()
        val compatOnly = lower.endsWith(".avi") || lower.endsWith(".wmv") ||
            lower.endsWith(".rmvb") || lower.endsWith(".flv") || lower.startsWith("rtmp://")
        return if (compatOnly) AndroidEngineRoute.LIBVLC_COMPAT else AndroidEngineRoute.MEDIA3_HW
    }

    fun buildVlcOptions(): List<String> = buildList {
        add("--network-caching=$vlcNetworkCachingMs")
        add("--file-caching=$vlcFileCachingMs")
        add("--live-caching=3000")
        if (preferHardwareDecoding) add("--avcodec-hw=any")
    }
}
