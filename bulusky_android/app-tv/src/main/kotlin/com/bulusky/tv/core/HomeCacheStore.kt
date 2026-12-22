package com.bulusky.tv.core

import android.content.Context

/**
 * 首页本地极速缓存层：
 * - 断网 / 冷启动时直接读取本地缓存上屏
 * - 支持缓存过期检测（默认 30 分钟），后台增量更新
 */
class HomeCacheStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("bulusky_home_cache", Context.MODE_PRIVATE)

    fun saveLastChannel(id: String, name: String, url: String) {
        prefs.edit()
            .putString("last_ch_id", id)
            .putString("last_ch_name", name)
            .putString("last_ch_url", url)
            .putLong("last_ch_ts", System.currentTimeMillis())
            .apply()
    }

    fun getLastChannel(): Triple<String, String, String>? {
        val url = prefs.getString("last_ch_url", null) ?: return null
        val id = prefs.getString("last_ch_id", "").orEmpty()
        val name = prefs.getString("last_ch_name", "上次观看").orEmpty()
        return Triple(id, name, url)
    }

    fun saveHomeMenuSnapshot(jsonOrCsv: String) {
        prefs.edit()
            .putString("home_menu_snapshot", jsonOrCsv)
            .putLong("home_menu_ts", System.currentTimeMillis())
            .apply()
    }

    fun getHomeMenuSnapshot(): String? = prefs.getString("home_menu_snapshot", null)

    fun isHomeCacheExpired(ttlMs: Long = 30 * 60 * 1000L): Boolean {
        val ts = prefs.getLong("home_menu_ts", 0L)
        return (System.currentTimeMillis() - ts) > ttlMs
    }
}
