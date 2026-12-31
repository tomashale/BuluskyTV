package com.bulusky.tv.data

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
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

/** [UpdateChecker.verifyApkForInstall] 通过后的安装包身份（真实解析值）。 */
data class VerifiedApk(
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    /** 签名证书 SHA-256 指纹（小写 hex），与已安装应用签名一致才通过。 */
    val signerCertSha256: List<String>
)

/**
 * 应用内更新：只查 GitHub Releases（tomashale/BuluskyTV），不用云端服务器。
 * 安全口径：检查与下载全程只接受 https 且 host 属于 GitHub 资产域，
 * 重定向逐跳校验；第三方镜像一律不用（旧 useMirror 参数保留兼容但忽略）。
 * 下载 fail-closed：无可信 SHA-256 或资产大小一律拒绝下载；拉起安装
 * intent 前必须经 [verifyApkForInstall] 核对包名、签名证书与版本，
 * 任一不符删除安装包并拒绝（系统安装器自身的签名校验是最后一道，
 * 不是唯一一道——错包/降级包不应先弹到用户面前）。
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
            // 发布说明里的 sha256 无法归属到具体资产（多 ABI 包并存时
            // 第一处命中可能属于别的包）：仅当说明中只有一个不同的
            // sha256 值时才作兜底，多值视为不可信、置空后由下载
            // fail-closed 拒绝，绝不拿错包的哈希去校验。
            val notesShas = Regex("(?i)sha256[:\\s]+([0-9a-f]{64})")
                .findAll(releaseNotes)
                .map { it.groupValues[1].lowercase() }
                .distinct().toList()
            val notesSha = notesShas.singleOrNull()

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
        isCancelled: () -> Boolean = { false },
        // 传入 Context 时，下载完成（大小+SHA-256 已核）后、返回成功前
        // 再做包名/签名证书/版本校验，任一不符删包并失败，调用方拿到
        // 成功结果才可拉起安装 intent。旧调用点未传时仅做大小+哈希
        // fail-closed，包名/签名须由调用方在安装前调 verifyApkForInstall。
        context: Context? = null
    ): Result<File> {
        if (downloadUrl.isBlank()) return Result.failure(IllegalArgumentException("下载地址为空"))
        if (!isAllowedGithubUrl(downloadUrl)) {
            return Result.failure(IllegalArgumentException("下载地址不是 GitHub 官方资产地址，已拒绝"))
        }
        // fail-closed：没有可信 SHA-256 / 资产大小就不下载。旧口径
        // 「有才校验」在 GitHub 未给 digest 时等于裸装，禁止。
        val normalizedSha = expectedSha256?.trim()?.lowercase()
        if (normalizedSha.isNullOrBlank() ||
            !normalizedSha.matches(Regex("[0-9a-f]{64}"))
        ) {
            return Result.failure(
                IllegalStateException("更新包缺少可信 SHA-256 校验值，已拒绝下载")
            )
        }
        if (expectedSizeBytes <= 0L) {
            return Result.failure(
                IllegalStateException("更新包缺少资产大小校验值，已拒绝下载")
            )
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
                if (downloaded != expectedSizeBytes) {
                    tmpFile.delete()
                    throw IllegalStateException("安装包大小校验失败，已删除，请重试")
                }
                val actualSha = digest.digest()
                if (!MessageDigest.isEqual(
                        actualSha, hexToBytes(normalizedSha)
                    )
                ) {
                    tmpFile.delete()
                    throw IllegalStateException("SHA-256 校验失败，已删除，请重试")
                }

                if (targetFile.exists()) targetFile.delete()
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
                // 包名/签名/版本校验在返回成功之前：失败删包，
                // 调用方绝无机会把未核验的包交给安装 intent。
                if (context != null) {
                    verifyApkForInstall(
                        context, targetFile, normalizedSha, expectedSizeBytes
                    ).getOrElse { throw IllegalStateException(it.message) }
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

    /**
     * 拉起安装 intent 前的最后一道核验（fail-closed，任一不符删包）：
     * 1. 文件存在、大小与资产大小一致、SHA-256 重算一致；
     * 2. APK 可被系统解析（损坏/伪造包在此拒绝）；
     * 3. 包名与当前应用一致（防装错形态/错应用）；
     * 4. 签名证书与已安装应用一致（含 v3 证书轮换谱系：新包历史证书
     *    含当前签名亦可，口径与系统升级校验一致）；
     * 5. versionCode 高于已安装版本（防降级覆盖）。
     * 调用方必须只在返回 success 时才拉起安装 intent。
     */
    fun verifyApkForInstall(
        context: Context,
        apkFile: File,
        expectedSha256: String?,
        expectedSizeBytes: Long
    ): Result<VerifiedApk> {
        fun reject(message: String): Result<VerifiedApk> {
            runCatching { apkFile.delete() }
            return Result.failure(IllegalStateException(message))
        }
        val normalizedSha = expectedSha256?.trim()?.lowercase()
        if (normalizedSha.isNullOrBlank() ||
            !normalizedSha.matches(Regex("[0-9a-f]{64}")) ||
            expectedSizeBytes <= 0L
        ) {
            return reject("更新包缺少可信校验值，已拒绝安装")
        }
        if (!apkFile.isFile || apkFile.length() != expectedSizeBytes) {
            return reject("安装包大小校验失败，已删除，请重试")
        }
        val fileSha = runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            apkFile.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            digest.digest()
        }.getOrNull() ?: return reject("安装包读取失败，已删除，请重试")
        if (!MessageDigest.isEqual(fileSha, hexToBytes(normalizedSha))) {
            return reject("SHA-256 校验失败，已删除，请重试")
        }

        val pm = context.packageManager
        val archive = archivePackageInfo(pm, apkFile)
            ?: return reject("安装包无法解析，已删除，请重试")
        if (archive.packageName != context.packageName) {
            return reject("安装包与当前应用不匹配，已删除，请重试")
        }
        val installed = installedPackageInfo(pm, context.packageName)
            ?: return reject("无法读取当前应用签名，已拒绝安装")
        val archiveSigners = signerCertSha256(archive, includeHistory = false)
        val archiveLineage = signerCertSha256(archive, includeHistory = true)
        val installedSigners = signerCertSha256(installed, includeHistory = false)
        if (archiveSigners.isEmpty() || installedSigners.isEmpty()) {
            return reject("安装包签名无法核验，已删除，请重试")
        }
        // 同签名升级：当前签名集合一致；证书轮换：新包谱系（含历史
        // 证书）覆盖当前签名。两者皆否即异签包，拒绝。
        val sameSigner = archiveSigners == installedSigners ||
            archiveLineage.containsAll(installedSigners)
        if (!sameSigner) {
            return reject("安装包签名与当前应用不一致，已删除，请重试")
        }
        val archiveVersion = versionCodeOf(archive)
        val installedVersion = versionCodeOf(installed)
        if (archiveVersion <= installedVersion) {
            return reject("安装包版本不高于当前版本，已拒绝降级安装")
        }
        return Result.success(
            VerifiedApk(
                packageName = archive.packageName,
                versionCode = archiveVersion,
                versionName = archive.versionName.orEmpty(),
                signerCertSha256 = archiveSigners.sorted()
            )
        )
    }

    @Suppress("DEPRECATION")
    private fun archivePackageInfo(pm: PackageManager, apkFile: File): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return runCatching {
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun installedPackageInfo(pm: PackageManager, packageName: String): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return runCatching { pm.getPackageInfo(packageName, flags) }.getOrNull()
    }

    /** 签名证书 SHA-256 指纹集合；includeHistory 时含轮换谱系历史证书。 */
    @Suppress("DEPRECATION")
    private fun signerCertSha256(
        info: PackageInfo,
        includeHistory: Boolean
    ): Set<String> {
        val certBytes: List<ByteArray> = if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        ) {
            val signing = info.signingInfo ?: return emptySet()
            val signatures = if (includeHistory) {
                // signingCertificateHistory 含当前证书与全部历史证书。
                signing.signingCertificateHistory?.toList().orEmpty()
            } else {
                signing.apkContentsSigners?.toList().orEmpty()
            }
            signatures.map { it.toByteArray() }
        } else {
            info.signatures?.map { it.toByteArray() }.orEmpty()
        }
        return certBytes.map { bytes ->
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    @Suppress("DEPRECATION")
    private fun versionCodeOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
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
