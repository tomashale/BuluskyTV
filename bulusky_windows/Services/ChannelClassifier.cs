using System.Text.RegularExpressions;
using BuluskyTV.Windows.Models;

namespace BuluskyTV.Windows.Services;

public static class ChannelClassifier
{
    private static readonly (ChannelCategory Category, Regex Pattern)[] Rules =
    {
        (ChannelCategory.Adult, new Regex(@"(adult|xxx|18\+|nsfw|porn|成人|情色|午夜|福利)", RegexOptions.IgnoreCase)),
        (ChannelCategory.HkMoTw, new Regex(@"(港澳台|香港|澳门|台湾|tvb|viu\s?tv|hoy\s?tv|rthk|凤凰|翡翠|明珠|台视|中视|华视|民视|公视|三立|东森|中天)", RegexOptions.IgnoreCase)),
        (ChannelCategory.Sports, new Regex(@"(sport|espn|fox\s?sports|sky\s?sports|bein|nba|nfl|ufc|体育|足球|篮球|英超|西甲|欧冠|cctv-?5)", RegexOptions.IgnoreCase)),
        (ChannelCategory.News, new Regex(@"(news|cnn|bbc\s?news|cnbc|bloomberg|nhk\s?world|新闻|资讯|财经|cctv-?13)", RegexOptions.IgnoreCase)),
        (ChannelCategory.Kids, new Regex(@"(kids|cartoon|disney|nick|少儿|儿童|动画|卡通|cctv-?14)", RegexOptions.IgnoreCase)),
        (ChannelCategory.Music, new Regex(@"(music|mtv|vh1|concert|音乐|歌曲|cctv-?15)", RegexOptions.IgnoreCase)),
        (ChannelCategory.Movies, new Regex(@"(movie|cinema|hbo|cinemax|showtime|starz|film|电影|影院|大片|cctv-?6)", RegexOptions.IgnoreCase)),
        (ChannelCategory.TvSeries, new Regex(@"(drama|series|电视剧|剧场|剧集|连续剧|cctv-?8)", RegexOptions.IgnoreCase)),
        (ChannelCategory.Domestic, new Regex(@"(cctv|cgtn|卫视|央视|北京台|上海台|广东|湖南|浙江|江苏|东方|深圳|国内|内地|中国)", RegexOptions.IgnoreCase)),
        (ChannelCategory.Overseas, new Regex(@"(usa|uk\b|japan|korea|france|germany|international|world|海外|国际|美国|英国|日本|韩国|kbs|sbs|mbc|nhk)", RegexOptions.IgnoreCase)),
    };

    public static ChannelCategory Classify(string name, string? rawGroup = null, ChannelCategory? manualOverride = null)
    {
        if (manualOverride.HasValue) return manualOverride.Value;
        var combined = $"{rawGroup ?? string.Empty} {name}".Trim();
        if (string.IsNullOrEmpty(combined)) return ChannelCategory.Other;
        foreach (var (category, pattern) in Rules)
        {
            if (pattern.IsMatch(combined)) return category;
        }
        return ChannelCategory.Other;
    }
}
