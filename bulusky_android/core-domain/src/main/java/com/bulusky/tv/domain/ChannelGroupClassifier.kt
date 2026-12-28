package com.bulusky.tv.domain

object ChannelGroupClassifier {
    private val sportsRegex = Regex("(CCTV[\\-\\s]*5|CCTV[\\-\\s]*16|体育|五星体育|劲爆体育|高尔夫|足球|篮球|NBA|英超|欧冠)", RegexOption.IGNORE_CASE)
    private val cctvRegex   = Regex("(CCTV|CGTN)", RegexOption.IGNORE_CASE)
    private val satelliteRegex = Regex("卫视")
    private val movieRegex  = Regex("(CHC|电影|影院|剧场|影视|影迷|大片|动作电影|家庭影院)", RegexOption.IGNORE_CASE)
    private val kidsRegex   = Regex("(少儿|卡通|动漫|动画|卡酷|炫动|嘉佳|金鹰卡通|哈哈)", RegexOption.IGNORE_CASE)
    private val docRegex    = Regex("(纪录|纪实|探索|地理|Discovery|NatGeo)", RegexOption.IGNORE_CASE)
    private val newsRegex   = Regex("(新闻|资讯|财经|第一财经)", RegexOption.IGNORE_CASE)
    private val showRegex   = Regex("(音乐|戏曲|综艺|曲艺|相声)", RegexOption.IGNORE_CASE)

    fun resolveGroup(explicitGroup: String?, channelName: String): String {
        val raw = explicitGroup?.trim().orEmpty()
        if (raw.isNotEmpty() && raw != "默认" && raw != "未分组") {
            return raw
        }
        val n = channelName.trim()
        return when {
            n.isEmpty() -> "其他"
            sportsRegex.containsMatchIn(n) -> "体育"
            cctvRegex.containsMatchIn(n) -> "央视"
            satelliteRegex.containsMatchIn(n) -> "卫视"
            movieRegex.containsMatchIn(n) -> "影视"
            kidsRegex.containsMatchIn(n) -> "少儿"
            docRegex.containsMatchIn(n) -> "纪录"
            newsRegex.containsMatchIn(n) -> "新闻"
            showRegex.containsMatchIn(n) -> "综艺"
            else -> "其他"
        }
    }
}
