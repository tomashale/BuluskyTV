import Foundation

public enum ChannelClassifier {
    private static let rules: [(ChannelCategory, String)] = [
        (.adult, "(adult|xxx|18\\+|nsfw|porn|成人|情色|午夜|福利|av频道)"),
        (.hkMoTw, "(港澳台|香港|澳门|台湾|tvb|viu\\s?tv|hoy\\s?tv|rthk|now\\s?tv|phoenix|凤凰|翡翠|明珠|台视|中视|华视|民视|公视|三立|东森|中天)"),
        (.sports, "(sport|espn|fox\\s?sports|sky\\s?sports|bein|nba|nfl|ufc|体育|足球|篮球|英超|西甲|欧冠|cctv-?5)"),
        (.news, "(news|cnn|bbc\\s?news|cnbc|bloomberg|nhk\\s?world|al\\s?jazeera|新闻|资讯|财经|cctv-?13)"),
        (.kids, "(kids|cartoon|disney|nick|boomerang|少儿|儿童|动画|卡通|cctv-?14)"),
        (.music, "(music|mtv|vh1|concert|音乐|歌曲|cctv-?15)"),
        (.movies, "(movie|cinema|hbo|cinemax|showtime|starz|film|电影|影院|大片|cctv-?6)"),
        (.tvSeries, "(drama|series|电视剧|剧场|剧集|连续剧|cctv-?8)"),
        (.domestic, "(cctv|cgtn|卫视|央视|北京台|上海台|广东|湖南|浙江|江苏|东方|深圳|国内|内地|中国)"),
        (.overseas, "(usa|uk\\b|japan|korea|france|germany|international|world|海外|国际|美国|英国|日本|韩国|kbs|sbs|mbc|nhk)")
    ]

    public static func classify(
        name: String,
        rawGroup: String? = nil,
        manualCategory: ChannelCategory? = nil
    ) -> ChannelCategory {
        if let manualCategory { return manualCategory }
        let combined = "\(rawGroup ?? "") \(name)".trimmingCharacters(in: .whitespacesAndNewlines)
        guard !combined.isEmpty else { return .other }

        for (category, pattern) in rules {
            if let regex = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) {
                let range = NSRange(combined.startIndex..<combined.endIndex, in: combined)
                if regex.firstMatch(in: combined, range: range) != nil {
                    return category
                }
            }
        }
        return .other
    }
}
