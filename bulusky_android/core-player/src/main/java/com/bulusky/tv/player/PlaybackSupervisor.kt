package com.bulusky.tv.player

class PlaybackSupervisor(
    val failover: AutoFailoverCoordinator = AutoFailoverCoordinator()
) {
    var subtitleConfig: AiSubtitleConfig = AiSubtitleConfig()
        private set
    var activeCue: SubtitleCue? = null
        private set

    fun toggleAiSubtitles(enabled: Boolean, endpointUrl: String = subtitleConfig.endpointUrl) {
        subtitleConfig = subtitleConfig.copy(enabled = enabled, endpointUrl = endpointUrl)
        if (!enabled) activeCue = null
    }

    fun updateSubtitleCue(cue: SubtitleCue) {
        if (subtitleConfig.enabled) activeCue = cue
    }

    fun reportFailure(decoderUnsupported: Boolean = false): FailoverDecision {
        return failover.onFailure(decoderUnsupported = decoderUnsupported)
    }
}
