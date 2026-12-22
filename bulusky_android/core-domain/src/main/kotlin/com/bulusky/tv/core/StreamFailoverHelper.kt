package com.bulusky.tv.core

data class FailoverAction(
    val nextUrl: String?,
    val retryDelayMs: Long,
    val statusMessage: String,
    val exhausted: Boolean
)

class StreamFailoverHelper(
    private val maxRetriesPerSource: Int = 2
) {
    private var sources: List<String> = emptyList()
    private var currentIndex: Int = 0
    private var retriesOnCurrent: Int = 0

    fun setSources(urls: List<String>) {
        sources = urls.filter { it.isNotBlank() }.distinct()
        currentIndex = 0
        retriesOnCurrent = 0
    }

    fun currentUrl(): String? = sources.getOrNull(currentIndex)

    fun onPlaybackSuccess() {
        retriesOnCurrent = 0
    }

    fun onPlaybackError(): FailoverAction {
        if (sources.isEmpty()) {
            return FailoverAction(null, 0L, "暂无可用播放源", true)
        }
        if (retriesOnCurrent < maxRetriesPerSource) {
            retriesOnCurrent++
            val delayMs = 1000L * (1L shl (retriesOnCurrent - 1)) // 1s, 2s
            return FailoverAction(
                nextUrl = sources[currentIndex],
                retryDelayMs = delayMs,
                statusMessage = "网络波动，正在重连 (${retriesOnCurrent}/$maxRetriesPerSource)...",
                exhausted = false
            )
        }
        if (currentIndex + 1 < sources.size) {
            currentIndex++
            retriesOnCurrent = 0
            return FailoverAction(
                nextUrl = sources[currentIndex],
                retryDelayMs = 500L,
                statusMessage = "当前线路失效，已切换至备用线路 ${currentIndex + 1}/${sources.size}",
                exhausted = false
            )
        }
        return FailoverAction(
            nextUrl = null,
            retryDelayMs = 0L,
            statusMessage = "所有备用线路均暂时无法播放，请稍后重试",
            exhausted = true
        )
    }
}
