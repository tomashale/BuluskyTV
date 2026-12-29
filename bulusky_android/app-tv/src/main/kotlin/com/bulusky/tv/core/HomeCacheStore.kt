package com.bulusky.tv.core

import android.content.Context
import com.bulusky.tv.tv.TvCrypto

/**
 * 首页本地极速缓存层：
 * - 断网 / 冷启动时直接读取本地缓存上屏
 * - 支持缓存过期检测（默认 30 分钟），后台增量更新
 * - 频道快照（含 headers）与上次频道 URL 经 TvCrypto（KeyStore AES-GCM）加密落盘，
 *   不明文存储；旧明文读到后迁移为密文并删除明文键，加密失败时不写明文兜底。
 */
class HomeCacheStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("bulusky_home_cache", Context.MODE_PRIVATE)

    fun saveLastChannel(id: String, name: String, url: String) {
        val enc = TvCrypto.encrypt(url)
        val editor = prefs.edit()
            .putString("last_ch_id", id)
            .putString("last_ch_name", name)
            .putLong("last_ch_ts", System.currentTimeMillis())
            .remove("last_ch_url")
        // 加密失败绝不明文落盘：宁可不记上次频道，也不存明文 URL。
        if (enc.isNotEmpty()) editor.putString("last_ch_url_enc", enc)
        else editor.remove("last_ch_url_enc")
        editor.apply()
    }

    fun getLastChannel(): Triple<String, String, String>? {
        val enc = prefs.getString("last_ch_url_enc", null)
        val url = when {
            !enc.isNullOrBlank() -> TvCrypto.decrypt(enc).takeIf { it.isNotBlank() }
            else -> {
                // 旧明文迁移：读到后立即加密回写并删除明文键。
                val legacy = prefs.getString("last_ch_url", null)
                if (!legacy.isNullOrBlank()) {
                    val migrated = TvCrypto.encrypt(legacy)
                    if (migrated.isNotEmpty()) {
                        prefs.edit().putString("last_ch_url_enc", migrated)
                            .remove("last_ch_url").apply()
                    }
                }
                legacy
            }
        } ?: return null
        if (url.isBlank()) return null
        val id = prefs.getString("last_ch_id", "").orEmpty()
        val name = prefs.getString("last_ch_name", "上次观看").orEmpty()
        return Triple(id, name, url)
    }

    fun saveHomeMenuSnapshot(jsonOrCsv: String) {
        val enc = TvCrypto.encrypt(jsonOrCsv)
        val editor = prefs.edit()
            .putLong("home_menu_ts", System.currentTimeMillis())
            .remove("home_menu_snapshot")
        if (enc.isNotEmpty()) editor.putString("home_menu_snapshot_enc", enc)
        else editor.remove("home_menu_snapshot_enc")
        editor.apply()
    }

    fun getHomeMenuSnapshot(): String? {
        val enc = prefs.getString("home_menu_snapshot_enc", null)
        if (!enc.isNullOrBlank()) {
            return TvCrypto.decrypt(enc).takeIf { it.isNotBlank() }
        }
        val legacy = prefs.getString("home_menu_snapshot", null) ?: return null
        if (legacy.isNotBlank()) {
            val migrated = TvCrypto.encrypt(legacy)
            if (migrated.isNotEmpty()) {
                prefs.edit().putString("home_menu_snapshot_enc", migrated)
                    .remove("home_menu_snapshot").apply()
            }
        }
        return legacy
    }

    fun isHomeCacheExpired(ttlMs: Long = 30 * 60 * 1000L): Boolean {
        val ts = prefs.getLong("home_menu_ts", 0L)
        return (System.currentTimeMillis() - ts) > ttlMs
    }
}
