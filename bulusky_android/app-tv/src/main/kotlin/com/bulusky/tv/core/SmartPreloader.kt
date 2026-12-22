package com.bulusky.tv.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * 首帧后的智能预加载器：
 * - 立即读取本地 HomeCacheStore 快照与上次播放频道
 * - 仅在网络可用且缓存过期时触发后台增量更新回调
 */
object SmartPreloader {
    fun warmUpAfterFirstFrame(
        context: Context,
        onCacheReady: (lastChannel: Triple<String, String, String>?, menuSnapshot: String?) -> Unit,
        onNetworkRefreshNeeded: () -> Unit = {}
    ) {
        val appCtx = context.applicationContext
        val cache = HomeCacheStore(appCtx)

        StartupOptimizer.runOffMainAfterFirstFrame(delayMs = 0L, taskName = "LoadLocalHomeCache") {
            val lastCh = cache.getLastChannel()
            val snapshot = cache.getHomeMenuSnapshot()
            onCacheReady(lastCh, snapshot)
        }

        StartupOptimizer.runOffMainAfterFirstFrame(delayMs = 1200L, taskName = "CheckCacheAndRefresh") {
            if (isNetworkAvailable(appCtx) && cache.isHomeCacheExpired()) {
                onNetworkRefreshNeeded()
            }
        }
    }

    private fun isNetworkAvailable(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Throwable) {
            false
        }
    }
}
