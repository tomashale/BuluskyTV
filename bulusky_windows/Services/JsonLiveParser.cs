using System.Text.Json;

namespace BuluskyTV.Windows.Services;

public sealed record JsonLiveChannel(
    string Name,
    string Url,
    string Group = "默认分组",
    string Logo = "",
    string EpgUrl = "",
    string UserAgent = "");

public sealed record JsonLivePlaylistRef(
    string Name,
    string Url,
    string EpgUrl = "",
    string UserAgent = "");

public sealed record JsonLiveParseResult(
    List<JsonLiveChannel> Channels,
    List<JsonLivePlaylistRef> Playlists,
    bool IgnoredSpider);

public static class JsonLiveParser
{
    private static bool IsPlayableUrl(string? url)
    {
        if (string.IsNullOrWhiteSpace(url)) return false;
        var lower = url.Trim().ToLowerInvariant();
        return lower.StartsWith("http://") || lower.StartsWith("https://")
            || lower.StartsWith("rtsp://") || lower.StartsWith("rtmp://")
            || lower.StartsWith("udp://") || lower.StartsWith("rtp://");
    }

    private static string Pick(JsonElement obj, params string[] keys)
    {
        foreach (var k in keys)
        {
            if (obj.TryGetProperty(k, out var el) && el.ValueKind == JsonValueKind.String)
            {
                var s = el.GetString()?.Trim();
                if (!string.IsNullOrEmpty(s)) return s;
            }
        }
        return "";
    }

    public static JsonLiveParseResult Parse(string rawJson)
    {
        var channels = new List<JsonLiveChannel>();
        var playlists = new List<JsonLivePlaylistRef>();
        var seenChannels = new HashSet<string>(StringComparer.Ordinal);
        var seenPlaylists = new HashSet<string>(StringComparer.Ordinal);
        var ignoredSpider = false;

        void AddChannel(string name, string url, string group, string logo, string epg, string ua)
        {
            if (!IsPlayableUrl(url)) return;
            var u = url.Trim();
            var n = string.IsNullOrWhiteSpace(name) ? u : name.Trim();
            if (seenChannels.Add($"{n}|{u}"))
                channels.Add(new JsonLiveChannel(n, u, string.IsNullOrWhiteSpace(group) ? "默认分组" : group, logo, epg, ua));
        }

        void AddPlaylist(string name, string url, string epg, string ua)
        {
            if (!IsPlayableUrl(url)) return;
            var u = url.Trim();
            if (seenPlaylists.Add(u))
                playlists.Add(new JsonLivePlaylistRef(string.IsNullOrWhiteSpace(name) ? "JSON 直播列表" : name.Trim(), u, epg, ua));
        }

        void HandleList(JsonElement arr, string defaultGroup = "默认分组")
        {
            foreach (var entry in arr.EnumerateArray())
            {
                if (entry.ValueKind != JsonValueKind.Object) continue;
                var name = Pick(entry, "name", "title", "channel_name");
                var group = Pick(entry, "group", "category", "group_title", "group-title");
                if (string.IsNullOrEmpty(group)) group = defaultGroup;
                var logo = Pick(entry, "logo", "icon", "tvg_logo", "tvg-logo");
                var epg = Pick(entry, "epg", "epg_url");
                var ua = Pick(entry, "ua", "user_agent", "userAgent");
                var url = Pick(entry, "url", "stream_url", "streamUrl", "link");
                if (!string.IsNullOrEmpty(url)) AddChannel(name, url, group, logo, epg, ua);
                if (entry.TryGetProperty("urls", out var urls) && urls.ValueKind == JsonValueKind.Array)
                {
                    foreach (var uEl in urls.EnumerateArray())
                    {
                        if (uEl.ValueKind == JsonValueKind.String)
                            AddChannel(name, uEl.GetString() ?? "", group, logo, epg, ua);
                    }
                }
            }
        }

        using var doc = JsonDocument.Parse(rawJson);
        var root = doc.RootElement;
        if (root.ValueKind == JsonValueKind.Array)
        {
            HandleList(root);
        }
        else if (root.ValueKind == JsonValueKind.Object)
        {
            if (root.TryGetProperty("spider", out _)) ignoredSpider = true;
            if (root.TryGetProperty("lives", out var lives) && lives.ValueKind == JsonValueKind.Array)
            {
                foreach (var live in lives.EnumerateArray())
                {
                    if (live.ValueKind != JsonValueKind.Object) continue;
                    var lname = Pick(live, "name", "title");
                    var lepg = Pick(live, "epg", "epg_url");
                    var lua = Pick(live, "ua", "user_agent", "userAgent");
                    var lurl = Pick(live, "url");
                    if (!string.IsNullOrEmpty(lurl)) AddPlaylist(lname, lurl, lepg, lua);
                    if (live.TryGetProperty("channels", out var inner) && inner.ValueKind == JsonValueKind.Array)
                        HandleList(inner, string.IsNullOrEmpty(lname) ? "默认分组" : lname);
                }
            }
            foreach (var k in new[] { "channels", "streams", "data" })
            {
                if (root.TryGetProperty(k, out var arr) && arr.ValueKind == JsonValueKind.Array)
                    HandleList(arr);
            }
        }
        return new JsonLiveParseResult(channels, playlists, ignoredSpider);
    }
}
