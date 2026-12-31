package com.bulusky.tv.mobile

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 手机端 TMDB 内置密钥槽位与海报刮削。
 * 注入方式与 TV 相同：CI 构建时从 GitHub Secrets 读 TMDB_API_KEY，
 * 混淆成分段写入 [BuiltInTmdbKey.parts]；仓库内永远为空、无明文。
 * 用户自填密钥（加密存本机）优先，覆盖内置。
 */
object MobileTmdb {

    private object BuiltInTmdbKey {
        // 混淆分段：每段为 Base64(明文分段 XOR 掩码)；为空表示未注入。
        private val parts: List<String> = emptyList()
        private const val MASK = "Bulusky"

        fun resolve(): String {
            if (parts.isEmpty()) return ""
            return runCatching {
                val mask = MASK.toByteArray(Charsets.UTF_8)
                parts.joinToString("") { part ->
                    val raw = Base64.decode(part, Base64.NO_WRAP)
                    String(
                        ByteArray(raw.size) { i ->
                            (raw[i].toInt() xor mask[i % mask.size].toInt()).toByte()
                        },
                        Charsets.UTF_8
                    )
                }
            }.getOrDefault("")
        }

        fun isInjected(): Boolean = parts.isNotEmpty()
    }

    private const val PREF = "bulusky_mobile_tmdb"
    private const val KEY_USER_KEY_ENC = "tmdb_user_key_enc"

    fun builtInKeyInjected(): Boolean = BuiltInTmdbKey.isInjected()

    fun saveUserKey(context: Context, key: String) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY_USER_KEY_ENC, MobileCrypto.encryptField(key.trim()))
            .apply()
    }

    private fun effectiveKey(context: Context): String {
        val user = runCatching {
            val enc = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .getString(KEY_USER_KEY_ENC, "") ?: ""
            if (enc.isBlank()) "" else MobileCrypto.decryptField(enc)
        }.getOrDefault("")
        return user.ifBlank { BuiltInTmdbKey.resolve() }
    }

    /**
     * 按片名+年份查 TMDB 海报，只填空缺、不覆盖挂载海报。
     * 结果本地缓存；无密钥/无匹配返回空，不造假海报。
     */
    suspend fun posterUrlFor(context: Context, title: String, year: String): String {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) return ""
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val cacheKey = "poster_" + (cleanTitle + "|" + year).hashCode()
        prefs.getString(cacheKey, null)?.let { return it }
        val key = effectiveKey(context)
        if (key.isBlank()) return ""
        val found = withContext(Dispatchers.IO) {
            runCatching {
                val query = URLEncoder.encode(cleanTitle, "UTF-8")
                val yearPart = year.take(4).takeIf { it.all { c -> c.isDigit() } }
                    ?.let { "&year=$it&first_air_date_year=$it" } ?: ""
                val url = "https://api.themoviedb.org/3/search/multi" +
                    "?api_key=$key&language=zh-CN&query=$query$yearPart"
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Accept", "application/json")
                }
                try {
                    if (conn.responseCode != 200) return@runCatching ""
                    val body = conn.inputStream.bufferedReader().readText()
                    val results = JSONObject(body).optJSONArray("results")
                        ?: return@runCatching ""
                    var poster = ""
                    for (i in 0 until results.length()) {
                        val item = results.optJSONObject(i) ?: continue
                        val type = item.optString("media_type")
                        if (type != "movie" && type != "tv") continue
                        val path = item.optString("poster_path")
                        if (path.isNotBlank()) {
                            poster = "https://image.tmdb.org/t/p/w500$path"
                            break
                        }
                    }
                    poster
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault("")
        }
        if (found.isNotBlank()) {
            prefs.edit().putString(cacheKey, found).apply()
        }
        return found
    }
}
