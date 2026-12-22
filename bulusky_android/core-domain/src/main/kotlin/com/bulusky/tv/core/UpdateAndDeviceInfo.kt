package com.bulusky.tv.core

data class DeviceVersionInfo(
    val platform: Platform,
    val manufacturer: String,
    val model: String,
    val osVersion: String,
    val sdkLevel: Int?,
    val abi: String,
    val appVersionName: String,
    val appVersionCode: Int
)

data class OtaManifest(
    val platform: Platform,
    val versionName: String,
    val versionCode: Int,
    val downloadUrl: String,
    val sha256: String,
    val packageName: String,
    val minOsVersion: String,
    val releaseNotes: String,
    val mandatory: Boolean,
    val publishedAt: String
)

data class UpdateCheckResult(
    val hasUpdate: Boolean,
    val isCompatible: Boolean,
    val message: String,
    val manifest: OtaManifest? = null
)

object UpdateEvaluator {
    fun evaluate(
        manifest: OtaManifest,
        device: DeviceVersionInfo
    ): UpdateCheckResult {
        if (manifest.platform != device.platform) {
            return UpdateCheckResult(false, false, "更新包平台不匹配（当前：${device.platform.wireName}）。")
        }
        if (!manifest.downloadUrl.startsWith("https://", ignoreCase = true)) {
            return UpdateCheckResult(false, false, "更新地址必须使用 HTTPS。")
        }
        if (manifest.sha256.trim().length != 64) {
            return UpdateCheckResult(false, false, "更新包 SHA-256 校验摘要格式无效。")
        }
        if (compareVersion(device.osVersion, manifest.minOsVersion) < 0) {
            return UpdateCheckResult(
                hasUpdate = manifest.versionCode > device.appVersionCode,
                isCompatible = false,
                message = "发现新版本 ${manifest.versionName}，但需要系统 >= ${manifest.minOsVersion}（当前 ${device.osVersion}）。",
                manifest = manifest
            )
        }
        if (manifest.versionCode <= device.appVersionCode) {
            return UpdateCheckResult(false, true, "当前已是最新版本 ${device.appVersionName}。", manifest)
        }
        return UpdateCheckResult(
            hasUpdate = true,
            isCompatible = true,
            message = "发现可升级新版本 ${manifest.versionName}${if (manifest.mandatory) "（强制更新）" else ""}。",
            manifest = manifest
        )
    }

    private fun compareVersion(a: String, b: String): Int {
        val pa = a.split(".").map { it.toIntOrNull() ?: 0 }
        val pb = b.split(".").map { it.toIntOrNull() ?: 0 }
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}
