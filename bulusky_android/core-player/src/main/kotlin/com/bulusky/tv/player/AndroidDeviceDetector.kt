package com.bulusky.tv.player

import android.os.Build
import com.bulusky.tv.core.DeviceVersionInfo
import com.bulusky.tv.core.Platform

object AndroidDeviceDetector {
    fun detect(
        platform: Platform,
        appVersionName: String,
        appVersionCode: Int
    ): DeviceVersionInfo {
        val abi = Build.SUPPORTED_ABIS?.firstOrNull() ?: "unknown"
        return DeviceVersionInfo(
            platform = platform,
            manufacturer = Build.MANUFACTURER ?: "Unknown",
            model = Build.MODEL ?: "Unknown",
            osVersion = Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString(),
            sdkLevel = Build.VERSION.SDK_INT,
            abi = abi,
            appVersionName = appVersionName,
            appVersionCode = appVersionCode
        )
    }
}
