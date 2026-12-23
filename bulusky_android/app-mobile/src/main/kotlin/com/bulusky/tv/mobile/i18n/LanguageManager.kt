package com.bulusky.tv.mobile.i18n

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

enum class BuluskyAppLanguage(val code: String, val displayName: String) {
    AUTO_IP("auto_ip", "自动（根据 IP）"),
    SYSTEM("system", "跟随系统"),
    ZH_HANS("zh-Hans", "简体中文"),
    ZH_HANT("zh-Hant", "繁體中文"),
    EN("en", "English"),
    JA("ja", "日本語"),
    KO("ko", "한국어"),
    DE("de", "Deutsch"),
    ES("es", "Español"),
    FR("fr", "Français"),
    PT("pt", "Português"),
    RU("ru", "Русский"),
    IT("it", "Italiano");

    companion object {
        fun fromCode(code: String?): BuluskyAppLanguage =
            entries.firstOrNull { it.code == code } ?: AUTO_IP
    }
}

object BuluskyLanguageManager {
    private const val PREFS = "bulusky_i18n"
    private const val KEY_SELECTED = "selected_language"
    private const val KEY_RESOLVED_IP = "resolved_ip_language"

    fun getSelected(context: Context): BuluskyAppLanguage {
        val code = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SELECTED, BuluskyAppLanguage.AUTO_IP.code)
        return BuluskyAppLanguage.fromCode(code)
    }

    fun setSelected(context: Context, language: BuluskyAppLanguage) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SELECTED, language.code)
            .apply()
    }

    fun getEffectiveLanguageTag(context: Context): String {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val selected = getSelected(context)
        return when (selected) {
            BuluskyAppLanguage.AUTO_IP -> sp.getString(KEY_RESOLVED_IP, null) ?: Locale.getDefault().toLanguageTag()
            BuluskyAppLanguage.SYSTEM -> Locale.getDefault().toLanguageTag()
            else -> selected.code
        }
    }

    fun mapCountryCode(countryCode: String): String = when (countryCode.trim().uppercase(Locale.US)) {
        "CN" -> "zh-Hans"
        "TW", "HK", "MO" -> "zh-Hant"
        "JP" -> "ja"
        "KR" -> "ko"
        "DE", "AT", "CH", "LI", "LU" -> "de"
        "ES", "MX", "AR", "CO", "CL", "PE", "VE", "EC", "GT", "CU", "BO", "DO", "HN", "PY", "SV", "NI", "CR", "PA", "UY" -> "es"
        "FR", "BE", "MC" -> "fr"
        "PT", "BR", "AO", "MZ" -> "pt"
        "RU", "BY", "KZ" -> "ru"
        "IT", "SM" -> "it"
        else -> "en"
    }

    /** 在后台线程调用：根据 IP 自动识别国家并映射语言（超时或失败自动回退系统语言） */
    fun refreshByIPIfNeeded(context: Context): String {
        if (getSelected(context) != BuluskyAppLanguage.AUTO_IP) {
            return getEffectiveLanguageTag(context)
        }
        val conn = try {
            (URL("https://ipapi.co/country/").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 5_000
            }
        } catch (_: Throwable) {
            return getEffectiveLanguageTag(context)
        }

        return try {
            if (conn.responseCode in 200..299) {
                val code = conn.inputStream.bufferedReader().use { it.readText() }.trim()
                if (code.length == 2) {
                    val mapped = mapCountryCode(code)
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString(KEY_RESOLVED_IP, mapped)
                        .apply()
                    return mapped
                }
            }
            getEffectiveLanguageTag(context)
        } catch (_: Throwable) {
            getEffectiveLanguageTag(context)
        } finally {
            conn.disconnect()
        }
    }
}
