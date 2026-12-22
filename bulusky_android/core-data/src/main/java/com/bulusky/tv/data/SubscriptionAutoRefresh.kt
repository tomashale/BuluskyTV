package com.bulusky.tv.data

data class SubscriptionRefreshState(
    val id: String,
    val name: String,
    val url: String,
    val refreshIntervalHours: Int = 12,
    val lastUpdatedTs: Long = 0L,
    val etag: String? = null,
    val lastModified: String? = null,
    val mirrorPrefix: String = ""
) {
    fun effectiveUrl(): String = SubscriptionAutoRefresh.normalizeGithubRawUrl(url, mirrorPrefix)

    fun needsRefresh(nowTs: Long = System.currentTimeMillis() / 1000L): Boolean {
        if (refreshIntervalHours <= 0) return false
        return (nowTs - lastUpdatedTs) >= refreshIntervalHours * 3600L
    }
}

object SubscriptionAutoRefresh {
    private val githubBlobRegex = Regex("""^https?://github\.com/([^/]+)/([^/]+)/blob/([^/]+)/(.*)$""")

    fun normalizeGithubRawUrl(raw: String, mirrorPrefix: String = ""): String {
        var clean = raw.trim()
        val m = githubBlobRegex.matchEntire(clean)
        if (m != null) {
            val (owner, repo, branch, path) = m.destructured
            clean = "https://raw.githubusercontent.com/$owner/$repo/$branch/$path"
        }
        val mp = mirrorPrefix.trim().trimEnd('/')
        return if (mp.isEmpty()) clean else "$mp/$clean"
    }
}
