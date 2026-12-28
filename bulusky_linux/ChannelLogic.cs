using System.Security.Cryptography;
using System.Text;

namespace Bulusky.Linux;

/// <summary>
/// Pure channel logic extracted from MainWindow so it can be unit-tested
/// headlessly (see bulusky_linux.Tests). Behaviour is unchanged.
/// </summary>
public static class ChannelLogic
{
    /// <summary>Fixed live categories (final spec, same on every platform).</summary>
    public static readonly string[] FixedCategories =
        { "全部", "国家", "语言", "电影", "体育", "新闻", "少儿", "时尚旅游" };

    public static bool CategoryMatches(Channel ch, string category, IReadOnlyCollection<string> favorites)
    {
        if (category == "全部") return true;
        if (category == "喜欢") return favorites.Contains(ch.Name);
        var text = (ch.Name + " " + ch.Group).ToLowerInvariant();
        return category switch
        {
            "电影" => ContainsAny(text, "movie", "电影", "影院", "cinema", "film"),
            "体育" => ContainsAny(text, "sport", "体育", "足球", "篮球", "cctv5"),
            "新闻" => ContainsAny(text, "news", "新闻", "cgtn", "cctv13"),
            "少儿" => ContainsAny(text, "kids", "少儿", "儿童", "卡通", "cctv14"),
            "时尚旅游" => ContainsAny(text, "fashion", "travel", "时尚", "旅游", "生活"),
            "国家" => ContainsAny(text, "cctv", "cgtn", "中国", "china"),
            "语言" => ContainsAny(text, "english", "中文", "français", "español", "العربية"),
            _ => true
        };
    }

    private static bool ContainsAny(string text, params string[] keys) => keys.Any(text.Contains);

    /// <summary>Stable short hash of a route URL; raw URLs are never stored.</summary>
    public static string RouteKey(string url) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(url)))[..16];

    public static bool IsPruned(AppSettings settings, string url, DateTime utcNow) =>
        settings.AutoPruneDeadRoutes &&
        settings.PrunedRoutes.TryGetValue(RouteKey(url), out var until) && until > utcNow;

    /// <summary>
    /// Records one playback failure. Returns the consecutive-failure count;
    /// at 3 the route is pruned for 7 days. Returns 0 when pruning is off.
    /// </summary>
    public static int RegisterFailure(AppSettings settings, string url, DateTime utcNow)
    {
        if (!settings.AutoPruneDeadRoutes) return 0;
        var key = RouteKey(url);
        var count = settings.RouteFailCounts.GetValueOrDefault(key) + 1;
        settings.RouteFailCounts[key] = count;
        if (count >= 3) settings.PrunedRoutes[key] = utcNow.AddDays(7);
        return count;
    }

    /// <summary>Real picture arrived: clear the failure count for this route.</summary>
    public static void MarkSuccess(AppSettings settings, string url) =>
        settings.RouteFailCounts.Remove(RouteKey(url));
}
