package com.bulusky.tv.core

object ChannelClassifier {
    private val rules: List<Pair<ChannelCategory, Regex>> = listOf(
        ChannelCategory.ADULT to Regex("(adult|xxx|18\\+|nsfw|porn|成人|情色|午夜|福利|av频道)", RegexOption.IGNORE_CASE),
        ChannelCategory.HK_MO_TW to Regex("(港澳台|香港|澳门|台湾|tvb|viu\\s?tv|hoy\\s?tv|rthk|now\\s?tv|phoenix|凤凰|翡翠|明珠|台视|中视|华视|民视|公视|三立|东森|中天)", RegexOption.IGNORE_CASE),
        ChannelCategory.SPORTS to Regex("(sport|espn|fox\\s?sports|sky\\s?sports|bein|nba|nfl|ufc|体育|足球|篮球|英超|西甲|欧冠|cctv-?5)", RegexOption.IGNORE_CASE),
        ChannelCategory.NEWS to Regex("(news|cnn|bbc\\s?news|cnbc|bloomberg|nhk\\s?world|al\\s?jazeera|新闻|资讯|财经|cctv-?13)", RegexOption.IGNORE_CASE),
        ChannelCategory.KIDS to Regex("(kids|cartoon|disney|nick|boomerang|少儿|儿童|动画|卡通|cctv-?14)", RegexOption.IGNORE_CASE),
        ChannelCategory.MUSIC to Regex("(music|mtv|vh1|concert|音乐|歌曲|cctv-?15)", RegexOption.IGNORE_CASE),
        ChannelCategory.MOVIES to Regex("(movie|cinema|hbo|cinemax|showtime|starz|film|电影|影院|大片|cctv-?6)", RegexOption.IGNORE_CASE),
        ChannelCategory.TV_SERIES to Regex("(drama|series|电视剧|剧场|剧集|连续剧|cctv-?8)", RegexOption.IGNORE_CASE),
        ChannelCategory.DOMESTIC to Regex("(cctv|cgtn|卫视|央视|北京台|上海台|广东|湖南|浙江|江苏|东方|深圳|国内|内地|中国)", RegexOption.IGNORE_CASE),
        ChannelCategory.OVERSEAS to Regex("(usa|uk\\b|japan|korea|france|germany|international|world|海外|国际|美国|英国|日本|韩国|kbs|sbs|mbc|nhk)", RegexOption.IGNORE_CASE)
    )

    fun classify(
        name: String,
        rawGroup: String? = null,
        manualCategory: ChannelCategory? = null
    ): ChannelCategory {
        if (manualCategory != null) return manualCategory
        val combined = "${rawGroup.orEmpty()} $name".trim()
        if (combined.isEmpty()) return ChannelCategory.OTHER
        return rules.firstOrNull { (_, pattern) -> pattern.containsMatchIn(combined) }?.first
            ?: ChannelCategory.OTHER
    }

    fun isProtected(
        category: ChannelCategory,
        overseasProtectionEnabled: Boolean,
        adultProtectionEnabled: Boolean = true
    ): Boolean = when (category) {
        ChannelCategory.ADULT -> adultProtectionEnabled
        ChannelCategory.OVERSEAS -> overseasProtectionEnabled
        else -> false
    }
}
