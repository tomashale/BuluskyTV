package com.bulusky.tv.data

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class UpdateCheckResult(
    val hasUpdate: Boolean,
    val currentVersion: String,
    val latestVersion: String,
    val releaseNotes: String,
    val downloadUrl: String,
    val errorMessage: String? = null
)

object UpdateChecker {
    fun checkLatestRelease(
        owner: String = "tomashale",
        repo: String = "BuluskyTV",
        currentVersion: String
    ): UpdateCheckResult {
        return try {
            val apiUrl = "https://api.github.com/repos///releases/latest"
            val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "BuluskyTV-UpdateChecker")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return UpdateCheckResult(
                    hasUpdate = false,
                    currentVersion = currentVersion,
                    latestVersion = currentVersion,
                    releaseNotes = "",
                    downloadUrl = "",
                    errorMessage = "检查更新失败（HTTP ）"
                )
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            conn.disconnect()

            val json = JSONObject(body)
            val latestTag = json.optString("tag_name", "").trim()
            val htmlUrl = json.optString("html_url", "").trim()
            val releaseNotes = json.optString("body", "").trim()

            var assetUrl = htmlUrl
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val item = assets.optJSONObject(i) ?: continue
                    val name = item.optString("name", "").lowercase()
                    val dl = item.optString("browser_download_url", "").trim()
                    if (dl.isNotEmpty() && (name.endsWith(".apk") || name.endsWith(".ipa"))) {
                        assetUrl = dl
                        break
                    }
                }
            }

            val cleanCurrent = normalizeVersion(currentVersion)
            val cleanLatest = normalizeVersion(latestTag)
            val newer = cleanLatest.isNotEmpty() && compareVersion(cleanLatest, cleanCurrent) > 0

            UpdateCheckResult(
                hasUpdate = newer,
                currentVersion = currentVersion,
                latestVersion = if (latestTag.isNotEmpty()) latestTag else currentVersion,
                releaseNotes = releaseNotes,
                downloadUrl = assetUrl
            )
        } catch (e: Exception) {
            UpdateCheckResult(
                hasUpdate = false,
                currentVersion = currentVersion,
                latestVersion = currentVersion,
                releaseNotes = "",
                downloadUrl = "",
                errorMessage = e.message ?: "网络异常"
            )
        }
    }

    private fun normalizeVersion(raw: String): String =
        raw.removePrefix("v").removePrefix("V").substringBefore("-").trim()

    private fun compareVersion(a: String, b: String): Int {
        val pa = a.split(".").map { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
        val pb = b.split(".").map { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}
