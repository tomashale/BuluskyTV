package com.bulusky.tv.core

data class FailoverAction(
    val nextUrl: String?,
    val retryDelayMs: Long,
    val statusMessage: String,
    val exhausted: Boolean
)

/**
 * 单频道多线路容错（第十四节第 19 项合并频道线路记忆）：
 * - 记住上次播放成功的线路，再次打开优先使用它；
 * - 用户手动锁线优先于自动记忆；
 * - 优先线路失败后，从第一条线路开始依次尝试其余线路（不重复试已失败的）；
 * - 记忆/锁定指向的线路被订阅更新删除时自动失效，回退到首条。
 *
 * 持久化由调用方负责：起播成功后读 [lastSuccessfulUrl] 落盘，下次
 * [setSources] 时把记忆与手动锁定传回。
 */
class StreamFailoverHelper(
    private val maxRetriesPerSource: Int = 2
) {
    private var sources: List<String> = emptyList()
    private var currentIndex: Int = 0
    private var retriesOnCurrent: Int = 0
    private val triedUrls = mutableSetOf<String>()

    /** 上次成功线路（起播成功时更新；调用方落盘）。 */
    var lastSuccessfulUrl: String? = null
        private set

    /** 用户手动锁定线路，优先于自动记忆；null 表示未锁定。 */
    var manualLockUrl: String? = null
        private set

    fun setSources(urls: List<String>) {
        setSources(urls, lastSuccessfulUrl = null, manualLockUrl = null)
    }

    fun setSources(
        urls: List<String>,
        lastSuccessfulUrl: String?,
        manualLockUrl: String?
    ) {
        sources = urls.filter { it.isNotBlank() }.distinct()
        // 线路被订阅更新删除时记忆/锁定自动失效，不指向不存在的线路。
        this.lastSuccessfulUrl = lastSuccessfulUrl?.takeIf { it in sources }
        this.manualLockUrl = manualLockUrl?.takeIf { it in sources }
        val preferred = this.manualLockUrl ?: this.lastSuccessfulUrl
        currentIndex = preferred?.let { sources.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        retriesOnCurrent = 0
        triedUrls.clear()
        currentUrl()?.let { triedUrls.add(it) }
    }

    /** 手动锁线/解锁；锁定不存在的线路视为解锁。立即切到锁定线路。 */
    fun setManualLock(url: String?) {
        manualLockUrl = url?.takeIf { it in sources }
        manualLockUrl?.let {
            currentIndex = sources.indexOf(it)
            retriesOnCurrent = 0
            triedUrls.add(it)
        }
    }

    /**
     * 完整试线顺序：优先线路（手动锁 > 上次成功）第一，其余按订阅原始
     * 顺序从第一条开始依次排列（跳过优先线路本身）。
     */
    fun failoverSequence(): List<String> {
        if (sources.isEmpty()) return emptyList()
        val preferred = manualLockUrl ?: lastSuccessfulUrl
        if (preferred == null || preferred !in sources) return sources
        return listOf(preferred) + sources.filter { it != preferred }
    }

    fun currentUrl(): String? = sources.getOrNull(currentIndex)

    fun onPlaybackSuccess() {
        retriesOnCurrent = 0
        currentUrl()?.let { lastSuccessfulUrl = it }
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
        // 优先线路失败后从第一条开始依次试其余线路；手动锁线时不自动换线，
        // 只报告失败，由用户决定解锁（锁线优先于自动容错）。
        if (manualLockUrl != null && currentUrl() == manualLockUrl) {
            return FailoverAction(
                nextUrl = null,
                retryDelayMs = 0L,
                statusMessage = "已锁定线路暂时无法播放，可在选线中解锁后自动切换",
                exhausted = true
            )
        }
        val next = failoverSequence().firstOrNull { it !in triedUrls }
        if (next != null) {
            currentIndex = sources.indexOf(next)
            retriesOnCurrent = 0
            triedUrls.add(next)
            return FailoverAction(
                nextUrl = next,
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
