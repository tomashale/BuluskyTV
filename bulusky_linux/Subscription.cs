using System.Net;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Bulusky.Linux;

/// <summary>Same-name channels from one or more subscriptions merged into a
/// single row with switchable routes.</summary>
public sealed class MergedChannel
{
    public required string Name { get; init; }
    public string Group { get; set; } = "";
    public string Logo { get; set; } = "";
    public string TvgId { get; set; } = "";
    public List<Channel> Routes { get; } = new();
    public Channel First => Routes[0];
}

public static class SubscriptionLogic
{
    public static string NormalizeName(string name) =>
        Regex.Replace(name.Trim().ToLowerInvariant(), @"\s+", " ");

    /// <summary>Merge routes by normalized name, dedupe identical URLs,
    /// keep first-seen order/group/logo.</summary>
    public static List<MergedChannel> Merge(IEnumerable<Channel> channels)
    {
        var byName = new Dictionary<string, MergedChannel>();
        var order = new List<MergedChannel>();
        foreach (var ch in channels)
        {
            if (string.IsNullOrWhiteSpace(ch.Name) || string.IsNullOrWhiteSpace(ch.Url)) continue;
            var key = NormalizeName(ch.Name);
            if (!byName.TryGetValue(key, out var merged))
            {
                merged = new MergedChannel { Name = ch.Name.Trim(), Group = ch.Group, Logo = ch.Logo, TvgId = ch.TvgId };
                byName[key] = merged;
                order.Add(merged);
            }
            if (merged.Logo.Length == 0 && ch.Logo.Length > 0) merged.Logo = ch.Logo;
            if (merged.TvgId.Length == 0 && ch.TvgId.Length > 0) merged.TvgId = ch.TvgId;
            if (merged.Group.Length == 0 && ch.Group.Length > 0) merged.Group = ch.Group;
            if (!merged.Routes.Any(r => string.Equals(r.Url, ch.Url, StringComparison.OrdinalIgnoreCase)))
                merged.Routes.Add(ch);
        }
        return order;
    }

    /// <summary>Detect format by content and parse: M3U / TXT / JSON.</summary>
    public static IReadOnlyList<Channel> ParseAuto(string text)
    {
        var trimmed = text.TrimStart('\uFEFF', ' ', '\r', '\n', '\t');
        if (trimmed.StartsWith("#EXTM3U", StringComparison.OrdinalIgnoreCase) ||
            trimmed.Contains("#EXTINF", StringComparison.OrdinalIgnoreCase))
            return M3uParser.Parse(text);
        if (trimmed.StartsWith('{') || trimmed.StartsWith('['))
        {
            var json = ParseJson(text);
            if (json.Count > 0) return json;
        }
        return ParseTxt(text);
    }

    /// <summary>TXT subscription format:
    ///   分组名,#genre#
    ///   频道名,http://...   (extra comma-separated URLs = more routes)</summary>
    public static IReadOnlyList<Channel> ParseTxt(string text)
    {
        var channels = new List<Channel>();
        var group = "";
        foreach (var raw in text.Split('\n'))
        {
            var line = raw.Trim();
            if (line.Length == 0) continue;
            if (line.EndsWith(",#genre#", StringComparison.OrdinalIgnoreCase))
            {
                group = line[..^",#genre#".Length].Trim();
                continue;
            }
            var parts = line.Split(',');
            if (parts.Length < 2) continue;
            var name = parts[0].Trim();
            if (name.Length == 0) continue;
            for (var i = 1; i < parts.Length; i++)
            {
                var candidate = parts[i].Trim();
                if (!candidate.StartsWith("http", StringComparison.OrdinalIgnoreCase) &&
                    !candidate.StartsWith("rtmp", StringComparison.OrdinalIgnoreCase) &&
                    !candidate.StartsWith("rtsp", StringComparison.OrdinalIgnoreCase)) continue;
                var (url, ua, referer) = M3uParser.SplitUrlSuffix(candidate);
                channels.Add(new Channel(name, group, "", url, "", ua, referer));
            }
        }
        return channels;
    }

    /// <summary>JSON subscription: array of {name,url,group,logo,...} or
    /// {channels:[...]} / {data:[...]}. Field names matched loosely.</summary>
    public static IReadOnlyList<Channel> ParseJson(string text)
    {
        var channels = new List<Channel>();
        try
        {
            using var doc = JsonDocument.Parse(text);
            var root = doc.RootElement;
            JsonElement items = default;
            if (root.ValueKind == JsonValueKind.Array) items = root;
            else if (root.ValueKind == JsonValueKind.Object)
            {
                foreach (var key in new[] { "channels", "data", "list", "items" })
                    if (root.TryGetProperty(key, out var v) && v.ValueKind == JsonValueKind.Array)
                    { items = v; break; }
            }
            if (items.ValueKind != JsonValueKind.Array) return channels;
            foreach (var item in items.EnumerateArray())
            {
                if (item.ValueKind != JsonValueKind.Object) continue;
                var name = GetString(item, "name", "title", "channel", "tvg-name");
                var url = GetString(item, "url", "link", "stream", "stream_url", "playUrl");
                if (name.Length == 0 || url.Length == 0) continue;
                var (cleanUrl, suffixUa, suffixReferer) = M3uParser.SplitUrlSuffix(url);
                var ua = GetString(item, "userAgent", "user_agent", "ua");
                var referer = GetString(item, "referer", "referrer", "Referer");
                channels.Add(new Channel(name,
                    GetString(item, "group", "group-title", "category", "groupTitle"),
                    GetString(item, "logo", "tvg-logo", "icon", "poster"),
                    cleanUrl,
                    GetString(item, "tvg-id", "tvgId", "id"),
                    ua.Length > 0 ? ua : suffixUa,
                    referer.Length > 0 ? referer : suffixReferer));
            }
        }
        catch { return new List<Channel>(); }
        return channels;
    }

    internal static string GetString(JsonElement obj, params string[] keys)
    {
        foreach (var key in keys)
        {
            if (obj.TryGetProperty(key, out var v))
            {
                if (v.ValueKind == JsonValueKind.String) return v.GetString() ?? "";
                if (v.ValueKind == JsonValueKind.Number) return v.GetRawText();
            }
            // case-insensitive fallback
            foreach (var prop in obj.EnumerateObject())
                if (prop.Name.Equals(key, StringComparison.OrdinalIgnoreCase) &&
                    prop.Value.ValueKind == JsonValueKind.String)
                    return prop.Value.GetString() ?? "";
        }
        return "";
    }
}

/// <summary>Xtream Codes subscription support (player_api.php).</summary>
public sealed record XtreamAccount(string BaseUrl, string Username, string Password);

public static class XtreamLogic
{
    /// <summary>Recognize get.php / player_api.php URLs carrying credentials,
    /// or a bare host URL with username/password query parameters.</summary>
    public static XtreamAccount? TryParse(string subscriptionUrl)
    {
        if (!Uri.TryCreate(subscriptionUrl.Trim(), UriKind.Absolute, out var uri)) return null;
        var query = ParseQuery(uri.Query);
        if (!query.TryGetValue("username", out var user) || user.Length == 0) return null;
        if (!query.TryGetValue("password", out var pass) || pass.Length == 0) return null;
        var path = uri.AbsolutePath;
        var isXtream = path.EndsWith("get.php", StringComparison.OrdinalIgnoreCase) ||
                       path.EndsWith("player_api.php", StringComparison.OrdinalIgnoreCase) ||
                       path is "/" or "";
        if (!isXtream) return null;
        var baseUrl = $"{uri.Scheme}://{uri.Authority}";
        return new XtreamAccount(baseUrl, user, pass);
    }

    public static string ApiUrl(XtreamAccount account, string action) =>
        $"{account.BaseUrl}/player_api.php?username={Uri.EscapeDataString(account.Username)}" +
        $"&password={Uri.EscapeDataString(account.Password)}&action={action}";

    public static Dictionary<string, string> ParseCategories(string json)
    {
        var map = new Dictionary<string, string>();
        try
        {
            using var doc = JsonDocument.Parse(json);
            if (doc.RootElement.ValueKind != JsonValueKind.Array) return map;
            foreach (var item in doc.RootElement.EnumerateArray())
            {
                var id = SubscriptionLogic.GetString(item, "category_id");
                var name = SubscriptionLogic.GetString(item, "category_name");
                if (id.Length > 0 && name.Length > 0) map[id] = name;
            }
        }
        catch { /* empty map */ }
        return map;
    }

    public static IReadOnlyList<Channel> ParseLiveStreams(
        string json, XtreamAccount account, IReadOnlyDictionary<string, string> categories)
    {
        var channels = new List<Channel>();
        try
        {
            using var doc = JsonDocument.Parse(json);
            if (doc.RootElement.ValueKind != JsonValueKind.Array) return channels;
            foreach (var item in doc.RootElement.EnumerateArray())
            {
                var name = SubscriptionLogic.GetString(item, "name");
                var streamId = SubscriptionLogic.GetString(item, "stream_id");
                if (name.Length == 0 || streamId.Length == 0) continue;
                var categoryId = SubscriptionLogic.GetString(item, "category_id");
                var group = categories.TryGetValue(categoryId, out var g) ? g : "";
                var ext = SubscriptionLogic.GetString(item, "container_extension");
                if (ext.Length == 0) ext = "ts";
                var url = $"{account.BaseUrl}/live/{Uri.EscapeDataString(account.Username)}/" +
                          $"{Uri.EscapeDataString(account.Password)}/{streamId}.{ext}";
                channels.Add(new Channel(name, group,
                    SubscriptionLogic.GetString(item, "stream_icon"), url,
                    SubscriptionLogic.GetString(item, "epg_channel_id")));
            }
        }
        catch { return new List<Channel>(); }
        return channels;
    }

    private static Dictionary<string, string> ParseQuery(string query)
    {
        var map = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (var pair in query.TrimStart('?').Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var eq = pair.IndexOf('=');
            if (eq < 0) continue;
            map[Uri.UnescapeDataString(pair[..eq])] = Uri.UnescapeDataString(pair[(eq + 1)..]);
        }
        return map;
    }
}

public static class PlaybackLogic
{
    /// <summary>LibVLC media options: UA/Referer pass-through and decode mode.
    /// Hard decode first by default; soft when remembered or requested.</summary>
    public static List<string> MediaOptions(Channel channel, bool softDecode) =>
        MediaOptions(channel, softDecode, bufferMs: 3000, httpUser: "", httpPassword: "");

    /// <summary>Full form: buffer preference and WebDAV credentials.
    /// Credentials go through LibVLC http-user/http-pwd options so an
    /// authenticated WebDAV mount can actually play (audit P0: scan worked,
    /// playback 401) without embedding the password in any stored URL.</summary>
    public static List<string> MediaOptions(
        Channel channel, bool softDecode, int bufferMs,
        string httpUser, string httpPassword)
    {
        var options = new List<string> { ":network-caching=" + Math.Clamp(bufferMs, 300, 15000) };
        if (channel.UserAgent.Length > 0) options.Add(":http-user-agent=" + channel.UserAgent);
        if (channel.Referer.Length > 0) options.Add(":http-referrer=" + channel.Referer);
        if (httpUser.Length > 0)
        {
            options.Add(":http-user=" + httpUser);
            options.Add(":http-pwd=" + httpPassword);
        }
        options.Add(softDecode ? ":avcodec-hw=none" : ":avcodec-hw=any");
        return options;
    }

    public static int BufferMs(AppSettings settings) => settings.BufferMode switch
    {
        "LowLatency" => 800,
        "Smooth" => 8000,
        _ => 3000,
    };

    /// <summary>Preferred-quality route pick: only a real existing route
    /// whose name/URL carries the quality marker is chosen; otherwise the
    /// first route. Never fake-upscales (Android v20).</summary>
    public static int PreferredRouteIndex(AppSettings settings, MergedChannel channel)
    {
        var markers = settings.PreferredQuality switch
        {
            "720" => new[] { "720" },
            "1080" => new[] { "1080", "fhd" },
            "2K" => new[] { "2k", "1440", "qhd" },
            "4K" => new[] { "4k", "2160", "uhd", "hdr" },
            _ => Array.Empty<string>(),
        };
        if (markers.Length == 0) return 0;
        for (var i = 0; i < channel.Routes.Count; i++)
        {
            var text = (channel.Routes[i].Name + " " + channel.Routes[i].Url)
                .ToLowerInvariant();
            if (markers.Any(m => text.Contains(m))) return i;
        }
        return 0;
    }

    /// <summary>Decide initial decode mode for a channel from settings memory.</summary>
    public static bool StartSoft(AppSettings settings, string channelName)
    {
        if (settings.ChannelDecodeMode.TryGetValue(channelName, out var mode))
            return mode == "soft";
        return !settings.HardwareDecodePreferred;
    }

    /// <summary>All user-facing errors are plain Chinese: no error codes,
    /// no URLs, no raw exception text.</summary>
    public static string FriendlyError(Exception ex) => ex switch
    {
        TaskCanceledException => "连接超时，请检查网络后重试",
        OperationCanceledException => "操作已取消",
        HttpRequestException hre when hre.StatusCode == HttpStatusCode.Unauthorized
            || hre.StatusCode == HttpStatusCode.Forbidden => "账号或密码不正确，或没有访问权限",
        HttpRequestException hre when hre.StatusCode == HttpStatusCode.NotFound => "找不到这个地址，请确认链接是否正确",
        HttpRequestException => "网络连接失败，请检查网络后重试",
        UnauthorizedAccessException => "没有访问权限，请检查账号设置",
        DirectoryNotFoundException => "找不到这个文件夹，请确认路径",
        FileNotFoundException => "找不到这个文件",
        UriFormatException => "链接格式不正确，请重新输入",
        _ => "出了点问题，请稍后重试",
    };
}
