using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Xml.Linq;

namespace Bulusky.Linux;

/// <summary>One item from a mounted library. Poster/overview only ever come
/// from the user's own source (NFO, sibling poster, Emby/Jellyfin metadata);
/// nothing is fabricated.</summary>
public sealed class MediaItem
{
    public string Title { get; set; } = "";
    public string Url { get; set; } = "";
    public string PosterUrl { get; set; } = "";
    public string Overview { get; set; } = "";
    public int Year { get; set; }
    public string SourceName { get; set; } = "";
    public string Kind { get; set; } = ""; // WebDAV | Emby | Jellyfin | Local
}

public static class LibraryLogic
{
    public static readonly string[] VideoExtensions =
        { ".mp4", ".mkv", ".avi", ".mov", ".wmv", ".flv", ".webm", ".ts", ".m4v", ".mpg", ".mpeg", ".rmvb" };
    public static readonly string[] ImageExtensions = { ".jpg", ".jpeg", ".png", ".webp" };

    public static bool IsVideo(string name) =>
        VideoExtensions.Any(e => name.EndsWith(e, StringComparison.OrdinalIgnoreCase));
    public static bool IsImage(string name) =>
        ImageExtensions.Any(e => name.EndsWith(e, StringComparison.OrdinalIgnoreCase));

    /// <summary>Clean a file name into a display title + year (no invented data).</summary>
    public static (string Title, int Year) CleanTitle(string fileName)
    {
        var name = Path.GetFileNameWithoutExtension(Uri.UnescapeDataString(fileName));
        var year = 0;
        var yearMatch = Regex.Match(name, @"[\(\[\. ]((?:19|20)\d{2})[\)\]\. ]");
        if (yearMatch.Success) int.TryParse(yearMatch.Groups[1].Value, out year);
        name = Regex.Replace(name, @"[\._]+", " ");
        name = Regex.Replace(name,
            @"\b(2160p|1080p|720p|480p|4k|uhd|hdr10?|dv|bluray|blu-ray|web-?dl|webrip|hdrip|dvdrip|x264|x265|h264|h265|hevc|avc|aac|dts|atmos|remux|proper|repack)\b.*$",
            "", RegexOptions.IgnoreCase);
        name = Regex.Replace(name, @"[\(\[]\s*(19|20)\d{2}\s*[\)\]]", "");
        name = Regex.Replace(name, @"\s+", " ").Trim(' ', '-', '.');
        return (name.Length > 0 ? name : fileName, year);
    }

    /// <summary>Poster candidates for a video file, best first.</summary>
    public static List<string> PosterCandidates(string videoFileName)
    {
        var stem = Path.GetFileNameWithoutExtension(videoFileName);
        var list = new List<string>();
        foreach (var suffix in new[] { "-poster", ".poster", "-thumb", "" })
            foreach (var ext in ImageExtensions)
                list.Add(stem + suffix + ext);
        list.Add("poster.jpg"); list.Add("poster.png");
        list.Add("folder.jpg"); list.Add("cover.jpg");
        return list;
    }

    public static string NfoCandidate(string videoFileName) =>
        Path.GetFileNameWithoutExtension(videoFileName) + ".nfo";
}

public static class NfoParser
{
    /// <summary>Parse Kodi-style NFO (movie/episodedetails). NFO wins over
    /// filename guessing.</summary>
    public static (string Title, string Overview, int Year, string Poster) Parse(string xml)
    {
        try
        {
            var doc = XDocument.Parse(xml);
            var root = doc.Root;
            if (root is null) return ("", "", 0, "");
            string Val(string name) => root.Element(name)?.Value.Trim() ?? "";
            var title = Val("title");
            if (title.Length == 0) title = Val("originaltitle");
            int.TryParse(Val("year"), out var year);
            if (year == 0 && DateTime.TryParse(Val("premiered"), out var premiered)) year = premiered.Year;
            var poster = root.Elements("thumb")
                .FirstOrDefault(e => (string?)e.Attribute("aspect") == "poster")?.Value.Trim()
                ?? Val("thumb");
            return (title, Val("plot"), year, poster);
        }
        catch { return ("", "", 0, ""); }
    }
}

/// <summary>WebDAV library: PROPFIND listing, recursive scan with bounds,
/// sibling poster/NFO scraping. Credentials via HTTP Basic over the user's
/// own server; playback URL embeds no password (LibVLC gets it via options
/// is not supported, so authenticated playback uses userinfo in URL only
/// when the server requires it — see MainWindow note).</summary>
public static class WebDavClient
{
    public sealed record Entry(string Href, bool IsDirectory, string DisplayName);

    public static IReadOnlyList<Entry> ParsePropfind(string xml)
    {
        var entries = new List<Entry>();
        try
        {
            var doc = XDocument.Parse(xml);
            foreach (var response in doc.Descendants().Where(e => e.Name.LocalName == "response"))
            {
                var href = response.Elements().FirstOrDefault(e => e.Name.LocalName == "href")?.Value.Trim() ?? "";
                if (href.Length == 0) continue;
                var isDir = response.Descendants().Any(e => e.Name.LocalName == "collection");
                var display = response.Descendants()
                    .FirstOrDefault(e => e.Name.LocalName == "displayname")?.Value.Trim() ?? "";
                if (display.Length == 0)
                    display = Uri.UnescapeDataString(href.TrimEnd('/').Split('/').LastOrDefault() ?? "");
                entries.Add(new Entry(href, isDir, display));
            }
        }
        catch { /* empty */ }
        return entries;
    }

    public static async Task<List<MediaItem>> ScanAsync(
        HttpClient http, MountConfig mount, string password, CancellationToken ct = default)
    {
        var items = new List<MediaItem>();
        var baseUrl = mount.Url.TrimEnd('/') + "/";
        var queue = new Queue<(string Url, int Depth)>();
        queue.Enqueue((baseUrl, 0));
        var visited = 0;
        while (queue.Count > 0 && items.Count < 2000 && visited < 400)
        {
            var (url, depth) = queue.Dequeue();
            visited++;
            var entries = await PropfindAsync(http, url, mount.Username, password, ct);
            // Files in this directory, for poster/NFO matching.
            var files = entries.Where(e => !e.IsDirectory).ToList();
            foreach (var entry in entries)
            {
                var absolute = Resolve(baseUrl, entry.Href);
                if (entry.IsDirectory)
                {
                    if (depth < 4 && !string.Equals(absolute.TrimEnd('/'), url.TrimEnd('/'),
                            StringComparison.OrdinalIgnoreCase))
                        queue.Enqueue((absolute.TrimEnd('/') + "/", depth + 1));
                    continue;
                }
                if (!LibraryLogic.IsVideo(entry.DisplayName)) continue;
                var (title, year) = LibraryLogic.CleanTitle(entry.DisplayName);
                var item = new MediaItem
                {
                    Title = title, Year = year, Url = absolute,
                    SourceName = mount.Name, Kind = "WebDAV",
                };
                // Sibling poster (real file on the user's server only).
                foreach (var candidate in LibraryLogic.PosterCandidates(entry.DisplayName))
                {
                    var poster = files.FirstOrDefault(f =>
                        string.Equals(f.DisplayName, candidate, StringComparison.OrdinalIgnoreCase));
                    if (poster is not null) { item.PosterUrl = Resolve(baseUrl, poster.Href); break; }
                }
                // NFO has priority for title/overview/year/poster.
                var nfoName = LibraryLogic.NfoCandidate(entry.DisplayName);
                var nfo = files.FirstOrDefault(f =>
                    string.Equals(f.DisplayName, nfoName, StringComparison.OrdinalIgnoreCase));
                if (nfo is not null)
                {
                    try
                    {
                        var nfoText = await GetStringAsync(http, Resolve(baseUrl, nfo.Href),
                            mount.Username, password, ct);
                        var parsed = NfoParser.Parse(nfoText);
                        if (parsed.Title.Length > 0) item.Title = parsed.Title;
                        if (parsed.Overview.Length > 0) item.Overview = parsed.Overview;
                        if (parsed.Year > 0) item.Year = parsed.Year;
                        if (parsed.Poster.Length > 0 && item.PosterUrl.Length == 0 &&
                            parsed.Poster.StartsWith("http", StringComparison.OrdinalIgnoreCase))
                            item.PosterUrl = parsed.Poster;
                    }
                    catch { /* keep filename-derived info */ }
                }
                items.Add(item);
            }
        }
        return items;
    }

    private static string Resolve(string baseUrl, string href)
    {
        if (href.StartsWith("http", StringComparison.OrdinalIgnoreCase)) return href;
        var origin = new Uri(baseUrl);
        return new Uri(origin, href).ToString();
    }

    private static HttpRequestMessage Request(HttpMethod method, string url, string user, string password)
    {
        var req = new HttpRequestMessage(method, url);
        if (user.Length > 0)
            req.Headers.Authorization = new AuthenticationHeaderValue("Basic",
                Convert.ToBase64String(Encoding.UTF8.GetBytes($"{user}:{password}")));
        return req;
    }

    private static async Task<List<Entry>> PropfindAsync(
        HttpClient http, string url, string user, string password, CancellationToken ct)
    {
        using var req = Request(new HttpMethod("PROPFIND"), url, user, password);
        req.Headers.Add("Depth", "1");
        req.Content = new StringContent(
            "<?xml version=\"1.0\" encoding=\"utf-8\"?><propfind xmlns=\"DAV:\"><prop><displayname/><resourcetype/></prop></propfind>",
            Encoding.UTF8, "application/xml");
        using var resp = await http.SendAsync(req, ct);
        resp.EnsureSuccessStatusCode();
        var xml = await resp.Content.ReadAsStringAsync(ct);
        return ParsePropfind(xml).ToList();
    }

    internal static async Task<string> GetStringAsync(
        HttpClient http, string url, string user, string password, CancellationToken ct)
    {
        using var req = Request(HttpMethod.Get, url, user, password);
        using var resp = await http.SendAsync(req, ct);
        resp.EnsureSuccessStatusCode();
        return await resp.Content.ReadAsStringAsync(ct);
    }
}

/// <summary>Emby / Jellyfin library client (same REST API family).
/// Implemented against the documented API; not yet verified against a real
/// server from this build — see README.</summary>
public static class EmbyClient
{
    public sealed record Session(string ServerUrl, string UserId, string AccessToken);

    public static async Task<Session> AuthenticateAsync(
        HttpClient http, MountConfig mount, string password, CancellationToken ct = default)
    {
        var server = mount.Url.TrimEnd('/');
        using var req = new HttpRequestMessage(HttpMethod.Post, server + "/Users/AuthenticateByName");
        req.Headers.Add("X-Emby-Authorization",
            "MediaBrowser Client=\"Bulusky\", Device=\"Linux\", DeviceId=\"" +
            Guid.NewGuid().ToString("N") + "\", Version=\"0.2.0\"");
        req.Content = new StringContent(
            JsonSerializer.Serialize(new { Username = mount.Username, Pw = password }),
            Encoding.UTF8, "application/json");
        using var resp = await http.SendAsync(req, ct);
        resp.EnsureSuccessStatusCode();
        var json = await resp.Content.ReadAsStringAsync(ct);
        using var doc = JsonDocument.Parse(json);
        var token = SubscriptionLogic.GetString(doc.RootElement, "AccessToken");
        var userId = "";
        if (doc.RootElement.TryGetProperty("User", out var user))
            userId = SubscriptionLogic.GetString(user, "Id");
        if (token.Length == 0 || userId.Length == 0)
            throw new UnauthorizedAccessException("emby auth failed");
        return new Session(server, userId, token);
    }

    public static async Task<List<MediaItem>> FetchItemsAsync(
        HttpClient http, MountConfig mount, Session session, CancellationToken ct = default)
    {
        var url = $"{session.ServerUrl}/Users/{session.UserId}/Items?Recursive=true" +
                  "&IncludeItemTypes=Movie,Episode&Fields=Overview,ProductionYear&Limit=2000";
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        req.Headers.Add("X-Emby-Token", session.AccessToken);
        using var resp = await http.SendAsync(req, ct);
        resp.EnsureSuccessStatusCode();
        var json = await resp.Content.ReadAsStringAsync(ct);
        return ParseItems(json, session, mount);
    }

    public static List<MediaItem> ParseItems(string json, Session session, MountConfig mount)
    {
        var items = new List<MediaItem>();
        try
        {
            using var doc = JsonDocument.Parse(json);
            if (!doc.RootElement.TryGetProperty("Items", out var array) ||
                array.ValueKind != JsonValueKind.Array) return items;
            foreach (var el in array.EnumerateArray())
            {
                var id = SubscriptionLogic.GetString(el, "Id");
                var name = SubscriptionLogic.GetString(el, "Name");
                if (id.Length == 0 || name.Length == 0) continue;
                var series = SubscriptionLogic.GetString(el, "SeriesName");
                var title = series.Length > 0 ? $"{series} · {name}" : name;
                int.TryParse(SubscriptionLogic.GetString(el, "ProductionYear"), out var year);
                var hasPoster = el.TryGetProperty("ImageTags", out var tags) &&
                                tags.ValueKind == JsonValueKind.Object &&
                                tags.TryGetProperty("Primary", out _);
                items.Add(new MediaItem
                {
                    Title = title,
                    Year = year,
                    Overview = SubscriptionLogic.GetString(el, "Overview"),
                    Url = $"{session.ServerUrl}/Videos/{id}/stream?static=true&api_key={session.AccessToken}",
                    PosterUrl = hasPoster
                        ? $"{session.ServerUrl}/Items/{id}/Images/Primary?api_key={session.AccessToken}"
                        : "",
                    SourceName = mount.Name,
                    Kind = mount.Kind,
                });
            }
        }
        catch { /* empty */ }
        return items;
    }
}

public static class LocalLibrary
{
    public static List<MediaItem> Scan(MountConfig mount)
    {
        var items = new List<MediaItem>();
        if (!Directory.Exists(mount.Url)) return items;
        foreach (var file in Directory.EnumerateFiles(mount.Url, "*", SearchOption.AllDirectories).Take(2000))
        {
            var name = Path.GetFileName(file);
            if (!LibraryLogic.IsVideo(name)) continue;
            var (title, year) = LibraryLogic.CleanTitle(name);
            var item = new MediaItem
            {
                Title = title, Year = year, Url = file,
                SourceName = mount.Name, Kind = "Local",
            };
            var dir = Path.GetDirectoryName(file) ?? "";
            foreach (var candidate in LibraryLogic.PosterCandidates(name))
            {
                var posterPath = Path.Combine(dir, candidate);
                if (File.Exists(posterPath)) { item.PosterUrl = posterPath; break; }
            }
            var nfoPath = Path.Combine(dir, LibraryLogic.NfoCandidate(name));
            if (File.Exists(nfoPath))
            {
                try
                {
                    var parsed = NfoParser.Parse(File.ReadAllText(nfoPath));
                    if (parsed.Title.Length > 0) item.Title = parsed.Title;
                    if (parsed.Overview.Length > 0) item.Overview = parsed.Overview;
                    if (parsed.Year > 0) item.Year = parsed.Year;
                }
                catch { /* keep filename info */ }
            }
            items.Add(item);
        }
        return items;
    }
}

/// <summary>Offline cache: library index JSON + poster files under the config
/// dir, so the poster wall still shows when a mount is unreachable.</summary>
public static class LibraryCache
{
    private static string IndexPath => Path.Combine(SettingsStore.ConfigDir, "library-cache.json");
    public static string PosterDir => Path.Combine(SettingsStore.ConfigDir, "posters");

    public static void SaveIndex(List<MediaItem> items)
    {
        try
        {
            Directory.CreateDirectory(SettingsStore.ConfigDir);
            var tmp = IndexPath + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(items));
            File.Move(tmp, IndexPath, true);
        }
        catch { /* cache is best-effort */ }
    }

    public static List<MediaItem> LoadIndex()
    {
        try
        {
            if (!File.Exists(IndexPath)) return new List<MediaItem>();
            return JsonSerializer.Deserialize<List<MediaItem>>(File.ReadAllText(IndexPath))
                   ?? new List<MediaItem>();
        }
        catch { return new List<MediaItem>(); }
    }

    public static string PosterCachePath(string posterUrl) =>
        Path.Combine(PosterDir, ChannelLogic.RouteKey(posterUrl) + ".img");
}
