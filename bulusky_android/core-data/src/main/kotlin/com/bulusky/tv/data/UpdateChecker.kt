package com.bulusky.tv.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLException

data class UpdateCheckResult(
    val hasUpdate: Boolean,
    val currentVersion: String,
    val latestVersion: String,
    val releaseNotes: String,
    val downloadUrl: String,
    val errorMessage: String? = null,
    val expectedSha256: String? = null,
    // v18 应用内更新追加（带默认值，旧调用点兼容）：
    val assetName: String = "",
    val assetSizeBytes: Long = 0L,
    /** 仓库尚无正式 Release（latest 404 且列表为空），不是「已最新」。 */
    val noRelease: Boolean = false,
    /** 有新版但 Release 里没有匹配本机形态+ABI 的 APK，禁止乱装其它包。 */
    val assetMissing: Boolean = false
)

/**
 * 应用内更新：只查 GitHub Releases（tomashale/BuluskyTV），不用云端服务器。
 * 安全口径：检查与下载全程只接受 https 且 host 属于 GitHub 资产域，
 * 重定向逐跳校验；第三方镜像一律不用（旧 useMirror 参数保留兼容但忽略）。
 */
object UpdateChecker {
    private val allowedHosts = setOf(
        "github.com",
        "api.github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )

    fun checkLatestRelease(
        owner: String = "tomashale",
        repo: String = "BuluskyTV",
        currentVersion: String,
        preferredAbi: String = "",
        preferTvApk: Boolean = true,
        // 本机 ABI 顺序（Build.SUPPORTED_ABIS）；空则退回 preferredAbi 单值。
        supportedAbis: List<String> = emptyList()
    ): UpdateCheckResult {
        fun failure(message: String, noRelease: Boolean = false) = UpdateCheckResult(
            hasUpdate = false,
            currentVersion = currentVersion,
            latestVersion = currentVersion,
            releaseNotes = "",
            downloadUrl = "",
            errorMessage = message,
            noRelease = noRelease
        )
        return try {
            val latestUrl = "https://api.github.com/repos/$owner/$repo/releases/latest"
            val (code, body) = fetchJson(latestUrl)
            val json: JSONObject? = when {
                code in 200..299 && !body.isNullOrBlank() -> JSONObject(body)
                code == 404 -> {
                    // 无正式版时 latest 返回 404；再查列表确认是真没有，
                    // 还是 latest 接口异常。列表为空 = 暂无正式版。
                    val listUrl = "https://api.github.com/repos/$owner/$repo/releases?per_page=1"
                    val (listCode, listBody) = fetchJson(listUrl)
                    when {
                        listCode in 200..299 && !listBody.isNullOrBlank() ->
                            JSONArray(listBody).optJSONObject(0)
                        listCode == 404 ->
                            return failure("暂无正式版发布，正式版发布后可在此更新", noRelease = true)
                        else ->
                            return failure("检查更新失败（HTTP $listCode），请稍后重试")
                    }
                }
                code == 403 || code == 429 ->
                    return failure("检查更新失败（GitHub 接口限流 HTTP $code），请稍后重试")
                else -> return failure("检查更新失败（HTTP $code），请稍后重试")
            }

            if (json == null) {
                return failure("暂无正式版发布，正式版发布后可在此更新", noRelease = true)
            }

            val latestTag = json.optString("tag_name", "").trim()
            val releaseNotes = json.optString("body", "").trim()
            val notesSha = Regex("(?i)sha256[:\\s]+([0-9a-f]{64})")
                .find(releaseNotes)?.groupValues?.getOrNull(1)?.lowercase()

            data class Asset(
                val name: String,
                val url: String,
                val sizeBytes: Long,
                val digestSha256: String?
            )

            val apkCandidates = mutableListOf<Asset>()
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val item = assets.optJSONObject(i) ?: continue
                    val name = item.optString("name", "").lowercase()
                    val dl = item.optString("browser_download_url", "").trim()
                    if (dl.isNotEmpty() && name.endsWith(".apk")) {
                        // GitHub API 资产 digest 形如 "sha256:<hex>"（新版接口提供）。
                        val digest = item.optString("digest", "").trim()
                            .removePrefix("sha256:").lowercase()
                            .takeIf { it.matches(Regex("[0-9a-f]{64}")) }
                        apkCandidates.add(
                            Asset(name, dl, item.optLong("size", 0L), digest)
                        )
                    }
                }
            }

            // 产物命名依据 CI workflow：BuluskyTV-app-tv-<abi>-release-<run>-signed.apk
            // （手机端 app-mobile-…）。TV 判定含 app-tv/androidtv/-tv-；ABI 用
            // 分隔符精确匹配，避免 x86 误命中 x86_64。按本机 ABI 顺序选，
            // 匹配不到绝不退回其它 ABI/手机包/网页地址。
            fun isTvApk(n: String) =
                n.contains("app-tv") || n.contains("androidtv") ||
                    n.contains("-tv-") || n.contains("_tv")
            fun abiMatches(n: String, abi: String) = abi.isNotEmpty() &&
                (n.contains("-$abi-") || n.contains("-$abi.") ||
                    n.contains("_$abi-") || n.contains("_$abi."))
            // 手机端必须精确命中 app-mobile 资产，绝不拿其它非 TV 包兜底。
            fun isMobileApk(n: String) = n.contains("app-mobile")
            val formMatches: (String) -> Boolean =
                if (preferTvApk) { n -> isTvApk(n) } else { n -> isMobileApk(n) }
            val abiOrder = (supportedAbis + preferredAbi)
                .map { it.lowercase().trim() }.filter { it.isNotEmpty() }.distinct()
            var picked: Asset? = null
            for (abi in abiOrder) {
                picked = apkCandidates.firstOrNull { formMatches(it.name) && abiMatches(it.name, abi) }
                if (picked != null) break
            }

            val cleanCurrent = normalizeVersion(currentVersion)
            val cleanLatest = normalizeVersion(latestTag)
            val newer = cleanLatest.isNotEmpty() && compareVersion(cleanLatest, cleanCurrent) > 0

            UpdateCheckResult(
                hasUpdate = newer,
                currentVersion = currentVersion,
                latestVersion = if (latestTag.isNotEmpty()) latestTag else currentVersion,
                releaseNotes = releaseNotes,
                downloadUrl = picked?.url.orEmpty(),
                expectedSha256 = picked?.digestSha256 ?: notesSha,
                assetName = picked?.name.orEmpty(),
                assetSizeBytes = picked?.sizeBytes ?: 0L,
                assetMissing = newer && picked == null
            )
        } catch (e: UnknownHostException) {
            failure("检查更新失败（无法解析 GitHub 地址，请检查电视网络）")
        } catch (e: SocketTimeoutException) {
            failure("检查更新失败（连接 GitHub 超时，请稍后重试）")
        } catch (e: SSLException) {
            failure("检查更新失败（安全连接异常，请检查电视时间与网络）")
        } catch (e: Exception) {
            failure("检查更新失败（${e.message ?: "网络异常"}），请稍后重试")
        }
    }

    fun downloadApk(
        downloadUrl: String,
        targetFile: File,
        // 旧参数保留兼容：镜像已按安全口径停用，传入值忽略，只走 GitHub 直链。
        @Suppress("UNUSED_PARAMETER") useMirror: Boolean = false,
        expectedSha256: String? = null,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _, _ -> },
        // v18 追加：资产大小校验与取消（带默认值，旧调用点兼容）。
        expectedSizeBytes: Long = 0L,
        isCancelled: () -> Boolean = { false }
    ): Result<File> {
        if (downloadUrl.isBlank()) return Result.failure(IllegalArgumentException("下载地址为空"))
        if (!isAllowedGithubUrl(downloadUrl)) {
            return Result.failure(IllegalArgumentException("下载地址不是 GitHub 官方资产地址，已拒绝"))
        }
        return try {
            targetFile.parentFile?.mkdirs()
            val tmpFile = File(targetFile.parentFile, targetFile.name + ".part")
            if (tmpFile.exists()) tmpFile.delete()

            val conn = openWithRedirects(downloadUrl, connectMs = 12_000, readMs = 30_000)
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException(
                        if (code == 403 || code == 429) "下载失败（GitHub 限流 HTTP $code），请稍后重试"
                        else "下载失败（HTTP $code），请稍后重试"
                    )
                }
                val total = when {
                    expectedSizeBytes > 0L -> expectedSizeBytes
                    conn.contentLengthLong > 0L -> conn.contentLengthLong
                    else -> 0L
                }
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastReportedBytes = -1L

                conn.inputStream.use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (isCancelled()) throw CancellationException("已取消下载")
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            downloaded += n
                            val pct = if (total > 0L) {
                                ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            } else 0
                            if (downloaded - lastReportedBytes >= 256 * 1024L ||
                                downloaded == total
                            ) {
                                lastReportedBytes = downloaded
                                onProgress(pct, downloaded, total)
                            }
                        }
                    }
                }

                if (downloaded < 100 * 1024L) {
                    tmpFile.delete()
                    throw IllegalStateException("下载的安装包不完整，已删除，请重试")
                }
                if (expectedSizeBytes > 0L && downloaded != expectedSizeBytes) {
                    tmpFile.delete()
                    throw IllegalStateException("安装包大小校验失败，已删除，请重试")
                }
                if (!expectedSha256.isNullOrBlank()) {
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) {
                        tmpFile.delete()
                        throw IllegalStateException("SHA-256 校验失败，已删除，请重试")
                    }
                }

                if (targetFile.exists()) targetFile.delete()
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
                onProgress(100, downloaded, if (total > 0L) total else downloaded)
                Result.success(targetFile)
            } finally {
                conn.disconnect()
            }
        } catch (e: CancellationException) {
            File(targetFile.parentFile, targetFile.name + ".part").delete()
            Result.failure(e)
        } catch (e: UnknownHostException) {
            Result.failure(IllegalStateException("下载失败（无法解析 GitHub 地址，请检查电视网络）"))
        } catch (e: SocketTimeoutException) {
            Result.failure(IllegalStateException("下载失败（连接超时），请重试"))
        } catch (e: Exception) {
            File(targetFile.parentFile, targetFile.name + ".part").delete()
            Result.failure(
                if (e is IllegalStateException) e
                else IllegalStateException("下载失败（${e.message ?: "网络异常"}），请重试")
            )
        }
    }

    private fun isAllowedGithubUrl(raw: String): Boolean = runCatching {
        val url = URL(raw)
        url.protocol.equals("https", ignoreCase = true) &&
            url.host.lowercase() in allowedHosts
    }.getOrDefault(false)

    private fun fetchJson(apiUrl: String): Pair<Int, String?> {
        val conn = openWithRedirects(apiUrl, connectMs = 10_000, readMs = 12_000)
        try {
            val code = conn.responseCode
            val body = if (code in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else null
            return code to body
        } finally {
            conn.disconnect()
        }
    }

    private fun openWithRedirects(url: String, connectMs: Int, readMs: Int): HttpURLConnection {
        var current = url
        repeat(6) {
            if (!isAllowedGithubUrl(current)) {
                throw IllegalStateException("更新地址不是 GitHub 官方资产地址，已拒绝")
            }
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
