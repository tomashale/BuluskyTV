package com.bulusky.tv.tv

import android.content.Context
import java.util.Locale
import java.util.TimeZone

/**
 * 页面语言判定链（老板定版 2027-01-01）：
 * 手动设置 > 设备系统语言 > 首次打开的地区信号 > 简体中文兜底。
 *
 * 隐私口径：不把用户 IP 发给任何第三方统计/广告/查询服务。
 * 地区信号只用本机时区做本地规则（Asia/Shanghai 等 -> 简体中文），
 * 因此路由器代理（Passwall 等）出口在境外也不会把页面语言带偏；
 * 代价是无法用公网 IP 精确判国，时区与真实所在地不一致时以
 * 系统语言/手动设置为准，手动改过一次后永久记住、地区变化不再覆盖。
 */
object TvLanguage {
    const val PREF_KEY = "pref_ui_language" // auto | zh | en
    private const val PREFS = "bulusky_tv_state"

    /** 用户手动选择（auto=未手动指定）。 */
    fun manualChoice(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(PREF_KEY, "auto") ?: "auto"

    fun setManualChoice(context: Context, choice: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(PREF_KEY, choice).apply()
    }

    /** 生效语言：zh 或 en。 */
    fun resolved(context: Context): String = resolve(
        manual = manualChoice(context),
        systemLanguage = Locale.getDefault().language,
        timeZoneId = TimeZone.getDefault().id
    )

    fun isChinese(context: Context): Boolean = resolved(context) == "zh"

    /** 纯函数判定，便于单测与审查。 */
    fun resolve(manual: String, systemLanguage: String, timeZoneId: String): String {
        when (manual) {
            "zh" -> return "zh"
            "en" -> return "en"
        }
        // 系统语言优先于地区信号：zh* -> 中文，en* -> 英文。
        val sys = systemLanguage.lowercase(Locale.US)
        if (sys.startsWith("zh")) return "zh"
        if (sys.startsWith("en")) return "en"
        // 系统语言非中英时才用本机时区本地规则判地区（不发 IP）。
        val tz = timeZoneId.lowercase(Locale.US)
        val chineseZones = listOf(
            "asia/shanghai", "asia/chongqing", "asia/harbin", "asia/urumqi",
            "asia/hong_kong", "asia/macau", "asia/taipei", "prc", "roc"
        )
        if (chineseZones.any { tz == it }) return "zh"
        return "en"
    }

    /**
     * 分类显示名本地化：只改显示，数据层原始 group-title 不动；
     * 映射不到的用户自定义分组保留原名。内部占位值（Undefined 等）
     * 任何语言都不露，归空（上层显示未分类/Uncategorized）。
     */
    fun localizeCategory(raw: String, language: String): String {
        val key = raw.lowercase(Locale.US).trim().trim('.', '_', '-')
        if (key in setOf(
                "undefined", "null", "none", "unknown", "n/a", "na",
                "default", "uncategorized", "unclassified", "默认分组", "全部频道"
            )
        ) return ""
        return if (language == "zh") EN_TO_ZH[key] ?: raw
        else ZH_TO_EN[raw.trim()] ?: raw
    }

    private val EN_TO_ZH = mapOf(
        "general" to "综合", "news" to "新闻", "entertainment" to "娱乐",
        "movie" to "电影", "movies" to "电影", "film" to "电影",
        "cinema" to "电影", "sport" to "体育", "sports" to "体育",
        "kids" to "少儿", "children" to "少儿", "animation" to "少儿",
        "cartoon" to "少儿", "music" to "音乐",
        "documentary" to "纪录片", "documentaries" to "纪录片",
        "series" to "电视剧", "drama" to "电视剧", "comedy" to "喜剧",
        "family" to "家庭", "lifestyle" to "生活", "travel" to "旅游",
        "business" to "财经", "finance" to "财经", "weather" to "天气",
        "science" to "科学", "education" to "教育",
        "religious" to "宗教", "religion" to "宗教", "shopping" to "购物",
        "legislative" to "政务", "outdoor" to "户外", "outdoors" to "户外",
        "classic" to "经典", "classics" to "经典", "cooking" to "美食",
        "food" to "美食", "auto" to "汽车", "automotive" to "汽车",
        "gaming" to "游戏", "games" to "游戏", "culture" to "文化",
        "cultural" to "文化", "health" to "健康", "history" to "历史",
        "nature" to "自然", "variety" to "综艺"
    )

    private val ZH_TO_EN = mapOf(
        "综合" to "General", "新闻" to "News", "娱乐" to "Entertainment",
        "电影" to "Movies", "体育" to "Sports", "少儿" to "Kids",
        "音乐" to "Music", "纪录片" to "Documentary",
        "电视剧" to "Series", "喜剧" to "Comedy", "家庭" to "Family",
        "生活" to "Lifestyle", "旅游" to "Travel", "财经" to "Business",
        "天气" to "Weather", "科学" to "Science", "教育" to "Education",
        "宗教" to "Religious", "购物" to "Shopping", "政务" to "Legislative",
        "户外" to "Outdoor", "经典" to "Classic", "美食" to "Food",
        "汽车" to "Auto", "游戏" to "Gaming", "文化" to "Culture",
        "健康" to "Health", "历史" to "History", "自然" to "Nature",
        "综艺" to "Variety", "全部" to "All", "未分类" to "Uncategorized"
    )
}
