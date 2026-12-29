package com.bulusky.tv.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateCheckResult(
    val hasUpdate: Boolean,
    val currentVersion: String,
    val latestVersion: String,
    val releaseNotes: String,
    val downloadUrl: String,
    val errorMessage: String? = null,
    val expectedSha256: String? = null
)

object UpdateChecker {
    private val mirrorPrefixes = listOf(
        "https://ghfast.top/",
        "https://gh-proxy.com/"
    )

    fun checkLatestRelease(
        owner: String = "tomashale",
        repo: String = "BuluskyTV",
        currentVersion: String,
        preferredAbi: String = "",
        preferTvApk: Boolean = true
    ): UpdateCheckResult {
        return try {
            val latestUrl = "https://api.github.com/repos/$owner/$repo/releases/latest"
            val (code, body) = fetchJson(latestUrl)
            val json: JSONObject? = when {
                code in 200..299 && !body.isNullOrBlank() -> JSONObject(body)
                else -> {
                    val listUrl = "https://api.github.com/repos/$owner/$repo/releases?per_page=1"
                    val (listCode, listBody) = fetchJson(listUrl)
                    if (listCode in 200..299 && !listBody.isNullOrBlank()) {
                        JSONArray(listBody).optJSONObject(0)
                    } else {
                        return UpdateCheckResult(
                            hasUpdate = false,
                            currentVersion = currentVersion,
                            latestVersion = currentVersion,
                            releaseNotes = "",
                            downloadUrl = "",
                            errorMessage = "检查更新失败（HTTP $code）"
                        )
                    }
                }
            }

            if (json == null) {
                return UpdateCheckResult(
                    hasUpdate = false,
                    currentVersion = currentVersion,
                    latestVersion = currentVersion,
                    releaseNotes = "",
                    downloadUrl = "",
                    errorMessage = "未找到已发布的版本"
                )
            }

            val latestTag = json.optString("tag_name", "").trim()
            val htmlUrl = json.optString("html_url", "").trim()
            val releaseNotes = json.optString("body", "").trim()
            val shaMatch = Regex("(?i)sha256[:\\s]+([0-9a-f]{64})").find(releaseNotes)
            val expectedSha = shaMatch?.groupValues?.getOrNull(1)?.lowercase()

            val apkCandidates = mutableListOf<Pair<String, String>>()
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val item = assets.optJSONObject(i) ?: continue
                    val name = item.optString("name", "").lowercase()
                    val dl = item.optString("browser_download_url", "").trim()
                    if (dl.isNotEmpty() && name.endsWith(".apk")) {
                        apkCandidates.add(name to dl)
                    }
                }
            }

            val abiLower = preferredAbi.lowercase()
            // TV 包名含 androidtv/-tv-；手机端必须排除 TV 包，不能只靠 prefer 排序。
            // ABI 用分隔符精确匹配，避免 x86 误命中 x86_64。
            fun isTvApk(n: String) = n.contains("androidtv") || n.contains("-tv-") || n.contains("_tv")
            fun abiMatches(n: String) = abiLower.isNotEmpty() &&
                (n.contains("-$abiLower-") || n.contains("-$abiLower.") || n.contains("_$abiLower"))
            val formMatches: (String) -> Boolean =
                if (preferTvApk) { n -> isTvApk(n) } else { n -> !isTvApk(n) }
            val pickedUrl = apkCandidates.firstOrNull { (n, _) -> formMatches(n) && abiMatches(n) }?.second
                ?: apkCandidates.firstOrNull { (n, _) -> formMatches(n) }?.second
                ?: htmlUrl

            val cleanCurrent = normalizeVersion(currentVersion)
            val cleanLatest = normalizeVersion(latestTag)
            val newer = cleanLatest.isNotEmpty() && compareVersion(cleanLatest, cleanCurrent) > 0

            UpdateCheckResult(
                hasUpdate = newer,
                currentVersion = currentVersion,
                latestVersion = if (latestTag.isNotEmpty()) latestTag else currentVersion,
                releaseNotes = releaseNotes,
                downloadUrl = pickedUrl,
                expectedSha256 = expectedSha
            )
        } catch (e: Exception) {
            UpdateCheckResult(
                hasUpdate = false,
                currentVersion = currentVersion,
                latestVersion = currentVersion,
                releaseNotes = "",
                downloadUrl = "",
                errorMessage = e.message ?: "网络异常，请检查网络连接"
            )
        }
    }

    fun downloadApk(
        downloadUrl: String,
        targetFile: File,
        useMirror: Boolean = true,
        expectedSha256: String? = null,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _, _ -> }
    ): Result<File> {
        if (downloadUrl.isBlank()) return Result.failure(IllegalArgumentException("下载地址为空"))
        val urlsToTry = mutableListOf<String>()
        if (useMirror && downloadUrl.startsWith("https://github.com/")) {
            mirrorPrefixes.forEach { prefix -> urlsToTry.add(prefix + downloadUrl) }
        }
        urlsToTry.add(downloadUrl)

        var lastError: Exception? = null
        for (candidate in urlsToTry) {
            try {
                targetFile.parentFile?.mkdirs()
                val tmpFile = File(targetFile.parentFile, targetFile.name + ".part")
                if (tmpFile.exists()) tmpFile.delete()

                val conn = openWithRedirects(candidate, connectMs = 12_000, readMs = 30_000)
                val code = conn.responseCode
                if (code !in 200..299) {
                    conn.disconnect()
                    lastError = IllegalStateException("HTTP $code")
                    continue
                }
                val total = conn.contentLengthLong
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastReportedPct = -1

                conn.inputStream.use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            downloaded += n
                            val pct = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
                            if (pct != lastReportedPct) {
                                lastReportedPct = pct
                                onProgress(pct, downloaded, total)
                            }
                        }
                    }
                }
                conn.disconnect()

                if (downloaded < 100 * 1024L) {
                    tmpFile.delete()
                    lastError = IllegalStateException("下载的安装包不完整")
                    continue
                }

                if (!expectedSha256.isNullOrBlank()) {
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) {
                        tmpFile.delete()
                        lastError = IllegalStateException("SHA-256 校验失败")
                        continue
                    }
                }

                if (targetFile.exists()) targetFile.delete()
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
                onProgress(100, downloaded, if (total > 0L) total else downloaded)
                return Result.success(targetFile)
            } catch (e: Exception) {
                lastError = e
            }
        }
        return Result.failure(lastError ?: IllegalStateException("下载更新失败"))
    }

    private fun fetchJson(apiUrl: String): Pair<Int, String?> {
        val conn = openWithRedirects(apiUrl, connectMs = 10_000, readMs = 12_000)
        val code = conn.responseCode
        val body = if (code in 200..299) {
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } else null
        conn.disconnect()
        return code to body
    }

    private fun openWithRedirects(url: String, connectMs: Int, readMs: Int): HttpURLConnection {
        var current = url
        repeat(5) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = connectMs
                readTimeout = readMs
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "BuluskyTV-UpdateChecker")
            }
            val code = conn.responseCode
            if (code in 301..308) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("重定向地址为空")
                current = URL(URL(current), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("重定向次数过多")
    }

    // 版本口径与 Windows/Apple 一致：基础版本相同再比较 -fixNN 后缀，
    // 如 2.12.39-fix84 < 2.12.39-fix85（判定有更新）；无 fix 后缀按 fix0 计，
    // 基础版本更高（如 2.12.40）仍大于任何低基础版本的 fix 包。
    private fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").trim()

    private fun fixNumber(version: String): Int =
        Regex("(?i)fix(\\d+)").find(version)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0

    private fun compareVersion(a: String, b: String): Int {
        val pa = a.substringBefore("-").split(".")
            .map { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
        val pb = b.substringBefore("-").split(".")
            .map { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return fixNumber(a).compareTo(fixNumber(b))
    }
}
