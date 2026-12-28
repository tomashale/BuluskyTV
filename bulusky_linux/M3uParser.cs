using System.Text.Json;

namespace Bulusky.Linux;

/// <summary>One playable route. A channel name may have several routes
/// (see <see cref="MergedChannel"/>). UserAgent/Referer are passed through
/// to LibVLC as media options when present.</summary>
public sealed record Channel(
    string Name, string Group, string Logo, string Url,
    string TvgId = "", string UserAgent = "", string Referer = "");

public static class M3uParser
{
    public static IReadOnlyList<Channel> Parse(string text)
    {
        var channels = new List<Channel>();
        string name = "", group = "", logo = "", tvgId = "", ua = "", referer = "";
        foreach (var raw in text.Split('\n'))
        {
            var line = raw.Trim();
            if (line.StartsWith("#EXTINF", StringComparison.OrdinalIgnoreCase))
            {
                name = line[(line.LastIndexOf(',') + 1)..].Trim();
                group = Attr(line, "group-title");
                logo = Attr(line, "tvg-logo");
                tvgId = Attr(line, "tvg-id");
                ua = ""; referer = "";
            }
            else if (line.StartsWith("#EXTVLCOPT:", StringComparison.OrdinalIgnoreCase))
            {
                var opt = line["#EXTVLCOPT:".Length..];
                if (opt.StartsWith("http-user-agent=", StringComparison.OrdinalIgnoreCase))
                    ua = opt["http-user-agent=".Length..].Trim();
                else if (opt.StartsWith("http-referrer=", StringComparison.OrdinalIgnoreCase))
                    referer = opt["http-referrer=".Length..].Trim();
                else if (opt.StartsWith("http-referer=", StringComparison.OrdinalIgnoreCase))
                    referer = opt["http-referer=".Length..].Trim();
            }
            else if (line.StartsWith("#EXTHTTP:", StringComparison.OrdinalIgnoreCase))
            {
                try
                {
                    using var doc = JsonDocument.Parse(line["#EXTHTTP:".Length..].Trim());
                    foreach (var prop in doc.RootElement.EnumerateObject())
                    {
                        if (prop.Value.ValueKind != JsonValueKind.String) continue;
                        if (prop.Name.Equals("User-Agent", StringComparison.OrdinalIgnoreCase))
                            ua = prop.Value.GetString() ?? "";
                        else if (prop.Name.Equals("Referer", StringComparison.OrdinalIgnoreCase) ||
                                 prop.Name.Equals("Referrer", StringComparison.OrdinalIgnoreCase))
                            referer = prop.Value.GetString() ?? "";
                    }
                }
                catch { /* malformed EXTHTTP: ignore headers, keep channel */ }
            }
            else if (line.Length > 0 && !line.StartsWith('#') && name.Length > 0)
            {
                var (url, suffixUa, suffixReferer) = SplitUrlSuffix(line);
                channels.Add(new Channel(name, group, logo, url, tvgId,
                    ua.Length > 0 ? ua : suffixUa,
                    referer.Length > 0 ? referer : suffixReferer));
                name = group = logo = tvgId = ua = referer = "";
            }
        }
        return channels;
    }

    /// <summary>Common IPTV suffix: http://host/stream|User-Agent=X&amp;Referer=Y</summary>
    public static (string Url, string UserAgent, string Referer) SplitUrlSuffix(string line)
    {
        var bar = line.IndexOf('|');
        if (bar < 0) return (line, "", "");
        var url = line[..bar].Trim();
        string ua = "", referer = "";
        foreach (var pair in line[(bar + 1)..].Split('&'))
        {
            var eq = pair.IndexOf('=');
            if (eq < 0) continue;
            var key = pair[..eq].Trim();
            var value = Uri.UnescapeDataString(pair[(eq + 1)..].Trim());
            if (key.Equals("User-Agent", StringComparison.OrdinalIgnoreCase)) ua = value;
            else if (key.Equals("Referer", StringComparison.OrdinalIgnoreCase) ||
                     key.Equals("Referrer", StringComparison.OrdinalIgnoreCase)) referer = value;
        }
        return (url, ua, referer);
    }

    private static string Attr(string line, string key)
    {
        var marker = key + "=\"";
        var start = line.IndexOf(marker, StringComparison.OrdinalIgnoreCase);
        if (start < 0) return "";
        start += marker.Length;
        var end = line.IndexOf('"', start);
        return end < 0 ? "" : line[start..end];
    }
}
