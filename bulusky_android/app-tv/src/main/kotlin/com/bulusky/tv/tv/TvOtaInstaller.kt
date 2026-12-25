package com.bulusky.tv.tv

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

object TvOtaInstaller {
    fun getAppVersionName(context: Context): String {
        return runCatching {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, 0)
            }
            info.versionName?.trim().takeUnless { it.isNullOrEmpty() } ?: "1.0.0"
        }.getOrDefault("1.0.0")
    }

    fun getPreferredAbi(): String = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()

    fun getOtaTargetFile(context: Context, versionTag: String): File {
        val safeTag = versionTag.replace(Regex("[^0-9A-Za-z._-]"), "_").ifBlank { "latest" }
        val dir = File(context.cacheDir, "ota")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "bulusky-tv-$safeTag.apk")
    }

    fun canInstallPackages(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()
    }

    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }
    }

    fun installApk(context: Context, apkFile: File): Result<Unit> {
        return runCatching {
            require(apkFile.exists() && apkFile.length() > 100 * 1024L) { "安装包不存在或不完整" }
            if (!canInstallPackages(context)) {
                openInstallPermissionSettings(context)
                throw IllegalStateException("请先在系统设置中允许 Bulusky TV 安装未知来源应用，授权后再点击安装")
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        }
    }
}
