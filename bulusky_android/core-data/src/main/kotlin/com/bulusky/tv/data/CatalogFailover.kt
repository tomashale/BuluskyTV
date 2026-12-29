package com.bulusky.tv.data

import java.net.HttpURLConnection
import java.net.URL

/**
 * Item 1: Configurable GitHub mirror fallback fetcher & multi-source failover by tvgId.
 */
object GithubMirrorFetcher {
    fun buildCandidateUrls(url: String, mirrorPrefixes: List<String>): List<String> {
        val result = mutableListOf(url)
        val isGithub = url.startsWith("https://raw.githubusercontent.com/") ||
            url.startsWith("https://github.com/")
        if (isGithub) {
            for (rawPrefix in mirrorPrefixes) {
                val p = rawPrefix.trim().let { if (it.isNotEmpty() && !it.endsWith("/")) "$it/" else it }
                if (p.isNotEmpty()) {
                    val candidate = p + url
                    if (candidate !in result) result.add(candidate)
                }
            }
        }
        return result
    }

    fun fetchTextWithMirrors(
        url: String,
        mirrorPrefixes: List<String> = emptyList(),
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 15_000
    ): Pair<String, String> {
        val errors = mutableListOf<String>()
        for (candidate in buildCandidateUrls(url, mirrorPrefixes)) {
            runCatching {
                val conn = (URL(candidate).openConnection() as HttpURLConnection).apply {
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                    setRequestProperty("User-Agent", "BuluskyTV/1.0 (Android)")
                }
                val code = conn.responseCode
                if (code !in 200..299) error("HTTP $code")
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.onSuccess { body ->
                return body to candidate
            }.onFailure { err ->
                errors.add("$candidate: ${err.message}")
            }
        }
        throw IllegalStateException("All subscription URLs failed: ${errors.joinToString("; ")}")
    }
}

data class FailoverSource(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val priority: Int = 100,
    var latencyMs: Long = Long.MAX_VALUE,
    var failedRecently: Boolean = false
)

class MultiSourceChannelAggregator {
    private val sourcesByKey = linkedMapOf<String, MutableList<FailoverSource>>()

    private fun keyFor(tvgId: String?, name: String): String {
        val id = tvgId?.trim()?.lowercase().orEmpty()
        return if (id.isNotEmpty()) id else EnhancedEpgEngine.normalizeChannelKey(name)
    }

    fun register(tvgId: String?, name: String, source: FailoverSource) {
        val list = sourcesByKey.getOrPut(keyFor(tvgId, name)) { mutableListOf() }
        if (list.none { it.url == source.url }) {
            list.add(source)
        }
    }

    fun markFailed(tvgId: String?, name: String, url: String) {
        sourcesByKey[keyFor(tvgId, name)]
            ?.firstOrNull { it.url == url }
            ?.failedRecently = true
    }

    /** 播放成功复位失败标记：同一线路恢复后可再次作为备用（v16 B6）。 */
    fun markSuccess(tvgId: String?, name: String, url: String) {
        sourcesByKey[keyFor(tvgId, name)]
            ?.firstOrNull { it.url == url }
            ?.failedRecently = false
    }

    /** 订阅刷新时重建：清空旧线路与失败标记，随后重新 register。 */
    fun reset() {
        sourcesByKey.clear()
    }

    fun nextBackup(tvgId: String?, name: String, currentUrl: String): FailoverSource? {
        return sourcesByKey[keyFor(tvgId, name)]
            ?.filter { it.url != currentUrl && !it.failedRecently }
            ?.minWithOrNull(compareBy({ it.priority }, { it.latencyMs }))
    }
}
