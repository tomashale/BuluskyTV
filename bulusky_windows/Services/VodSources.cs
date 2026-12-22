using System.Text.RegularExpressions;

namespace BuluskyTV.Windows.Services;

public sealed record VodItem(string Id, string Title, string StreamUrl, bool IsEpisode, string? SeriesTitle = null, int Season = 1, int Episode = 1);
public sealed record SeriesGroup(string Title, List<VodItem> Episodes);

public static class XtreamVodHelper
{
    public static string ApiUrl(string server, string user, string pass, string action, string extra = "")
    {
        var tail = string.IsNullOrWhiteSpace(extra) ? "" : $"&{extra}";
        return $"{server.TrimEnd('/')}/player_api.php?username={Uri.EscapeDataString(user)}&password={Uri.EscapeDataString(pass)}&action={action}{tail}";
    }
    public static string MovieUrl(string server, string user, string pass, string streamId, string ext = "mp4") =>
        $"{server.TrimEnd('/')}/movie/{Uri.EscapeDataString(user)}/{Uri.EscapeDataString(pass)}/{streamId}.{ext}";
    public static string SeriesUrl(string server, string user, string pass, string episodeId, string ext = "mp4") =>
        $"{server.TrimEnd('/')}/series/{Uri.EscapeDataString(user)}/{Uri.EscapeDataString(pass)}/{episodeId}.{ext}";
}

public sealed record MediaServerConfig(string ServerUrl, string AccessToken, string UserId)
{
    public string StreamUrl(string itemId) => $"{ServerUrl.TrimEnd('/')}/Videos/{itemId}/stream?static=true&api_key={Uri.EscapeDataString(AccessToken)}";
}

public static class M3uEpisodeAggregator
{
    private static readonly Regex EpRegex = new(@"^(.*?)[ ._\-\[\(]*(?:[Ss](\d{1,2})\s*[Ee](\d{1,4})|[Ee][Pp]?\s*(\d{1,4})|第\s*(\d{1,4})\s*[集话期])", RegexOptions.Compiled);

    public static (List<SeriesGroup> Series, List<VodItem> Movies) Group(IEnumerable<(string Title, string Url)> entries)
    {
        var series = new Dictionary<string, List<VodItem>>();
        var movies = new List<VodItem>();
        var idx = 0;
        foreach (var (title, url) in entries)
        {
            var m = EpRegex.Match(title.Trim());
            if (m.Success)
            {
                var sTitle = m.Groups[1].Value.Trim(' ', '-', '_', '.', '[', ']', '(', ')');
                var season = int.TryParse(m.Groups[2].Value, out var s) ? s : 1;
                var epStr = !string.IsNullOrEmpty(m.Groups[3].Value) ? m.Groups[3].Value : (!string.IsNullOrEmpty(m.Groups[4].Value) ? m.Groups[4].Value : m.Groups[5].Value);
                var ep = int.TryParse(epStr, out var e) ? e : 1;
                if (!series.TryGetValue(sTitle, out var list)) series[sTitle] = list = [];
                list.Add(new VodItem($"{idx}", title, url, true, sTitle, season, ep));
            }
            else
            {
                movies.Add(new VodItem($"{idx}", title, url, false));
            }
            idx++;
        }
        return (series.Select(kv => new SeriesGroup(kv.Key, kv.Value.OrderBy(x => x.Season).ThenBy(x => x.Episode).ToList())).ToList(), movies);
    }
}

public sealed record SmbConfig(string Name = "我的 SMB", string Host = "", string Share = "", string Path = "", string Username = "", string Password = "")
{
    public string BuildSmbUrl()
    {
        var auth = string.IsNullOrEmpty(Username) ? "" : $"{Uri.EscapeDataString(Username)}:{Uri.EscapeDataString(Password)}@";
        var cleanShare = Share.Trim('/');
        var cleanPath = Path.Trim('/');
        return string.IsNullOrEmpty(cleanPath) ? $"smb://{auth}{Host}/{cleanShare}" : $"smb://{auth}{Host}/{cleanShare}/{cleanPath}";
    }
}
