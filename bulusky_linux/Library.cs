using System.Net;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Xml.Linq;

namespace Bulusky.Linux;

/// <summary>One item from a mounted library. Poster/overview only ever come
/// from the user's own source (NFO, sibling poster, Emby/Jellyfin metadata);
/// nothing is fabricated. Url/PosterUrl never carry an access token: media
/// server tokens live in memory only and are appended at play/poster time,
/// so the on-disk cache holds no credential (audit P0: token plaintext).</summary>
public sealed class MediaItem
{
    public string Title { get; set; } = "";
    public string Url { get; set; } = "";
    public string PosterUrl { get; set; } = "";
    public string Overview { get; set; } = "";
    public int Year { get; set; }
    public string SourceName { get; set; } = "";
    /// <summary>WebDAV | Emby | Jellyfin | FnOS | UGREEN | ZSpace | Local</summary>
    public string Kind { get; set; } = "";
}

/// <summary>Result of one mount scan. Complete=false means a cap was hit or
/// the walk was cut short: callers must merge (never delete) on incomplete
/// results; deletions only apply after a complete success (Android v20).</summary>
public sealed record ScanResult(List<MediaItem> Items, bool Complete);

/// <summary>The 8 mount types, same set/order as Android v20. FnOS/UGREEN/
/// ZSpace go through the media-server (Emby-family) login; real NAS model
/// compatibility is unverified and the UI says so. SMB is not wired up and
/// cannot be saved as usable.</summary>
public static class MountKinds
{
    public sealed record Spec(string Kind, string Label, string Short,
        string DefaultScheme, int DefaultPort, bool PasswordOptional, string Hint);

    public static readonly Spec[] All =
    {
        new("WebDAV", "WebDAV", "DAV", "https", 0, false,
            "填服务器地址即可，路径选填：留空先探测根目录，再探测 /dav；填了路径按你填的识别，不会被改写。"),
        new("Emby", "Emby", "Emby", "http", 8096, false,
            "Emby 默认端口 8096，只填主机地址会自动补齐。"),
        new("Jellyfin", "Jellyfin", "Jelly", "http", 8096, false,
            "Jellyfin 默认端口 8096，只填主机地址会自动补齐。"),
        new("FnOS", "飞牛影视", "飞牛", "http", 8005, true,
            "飞牛影视默认 HTTP 8005，密码可不填。走媒体服务登录，未经真机验证的机型可能不兼容。"),
        new("UGREEN", "绿联云", "绿联", "https", 9443, true,
            "绿联云默认 HTTPS 9443，密码可不填。自签证书登录失败时可关闭证书校验（只对这一挂载生效）。"),
        new("ZSpace", "极空间影视", "极空", "http", 8021, false,
            "极空间影视默认 HTTP 8021。走媒体服务登录，未经真机验证的机型可能不兼容。"),
        new("SMB", "SMB", "SMB", "", 0, false,
            "SMB 尚未接通（待引入 SMB 客户端依赖后实现），当前不能保存。请在 NAS/电脑上开启 WebDAV 后用 WebDAV 挂载。"),
        new("Local", "本地目录", "本地", "", 0, true,
            "选择本机文件夹，递归扫描里面的影片。"),
    };

    public static Spec Of(string kind) =>
        All.FirstOrDefault(s => s.Kind == kind) ?? All[0];

    public static bool IsMediaServer(string kind) =>
        kind is "Emby" or "Jellyfin" or "FnOS" or "UGREEN" or "ZSpace";
}

/// <summary>Fill protocol/default port when the user typed only a host
/// (Android v20). Anything the user wrote explicitly — scheme, port,
/// path — is kept as-is and never overwritten.</summary>
public static class MountUrlDefaults
{
    public static string Normalize(string kind, string input)
    {
        var text = (input ?? "").Trim();
        if (text.Length == 0 || kind is "Local" or "SMB") return text;
        var spec = MountKinds.Of(kind);
        var hadScheme = Regex.IsMatch(text, @"^[a-zA-Z][a-zA-Z0-9+.-]*://");
        if (!hadScheme) text = spec.DefaultScheme + "://" + text;
        if (!Uri.TryCreate(text, UriKind.Absolute, out var uri)) return text;
        var hasExplicitPort = Regex.IsMatch(uri.Authority, @":\d+$");
        var builder = new UriBuilder(uri);
        if (!hasExplicitPort && spec.DefaultPort > 0 &&
            (!hadScheme || uri.Scheme.Equals(spec.DefaultScheme, StringComparison.OrdinalIgnoreCase)))
            builder.Port = spec.DefaultPort;
        // WebDAV path optional (2027-01-01): never default /dav.
        // Empty stays empty; ResolveBaseAsync probes root then /dav;
        // an explicit path always wins.
        return builder.Uri.ToString().TrimEnd('/');
    }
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
        // Year may sit at the very end of the stem (Movie.2024.mkv) too.
        // Take the LAST qualifying year: a year inside the real title
        // (2001 A Space Odyssey, released 1968) must not win over the
        // release year. A bare year as the whole name (1917.mkv) is the
        // title itself, not a release year.
        foreach (Match m in Regex.Matches(name,
                     @"(?:^|[\(\[\. ])((?:19|20)\d{2})(?:[\)\]\. ]|$)"))
        {
            if (name.Remove(m.Groups[1].Index, m.Groups[1].Length)
                    .Any(c => char.IsLetter(c)))
                int.TryParse(m.Groups[1].Value, out year);
        }
        name = Regex.Replace(name, @"[\._]+", " ");
        name = Regex.Replace(name,
            @"\b(2160p|1080p|720p|480p|4k|uhd|hdr10?|dv|bluray|blu-ray|web-?dl|webrip|hdrip|dvdrip|x264|x265|h264|h265|hevc|avc|aac|dts|atmos|remux|proper|repack)\b.*$",
            "", RegexOptions.IgnoreCase);
        name = Regex.Replace(name, @"[\(\[]\s*(19|20)\d{2}\s*[\)\]]", "");
        if (year > 0)
        {
            // The extracted year lives in the Year field; do not also leave
            // it in the title (CI #165: "The Movie 2024" != "The Movie").
            // Remove only the last standalone occurrence of that exact year
            // so titles like "2001 A Space Odyssey" (1968) keep their 2001.
            var yearTokens = Regex.Matches(name, @"\b" + year + @"\b");
            if (yearTokens.Count > 0)
            {
                var last = yearTokens[^1];
                name = name.Remove(last.Index, last.Length);
            }
        }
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

    // ---- display title: never show information-free titles (v20) ----
    private static readonly string[] JunkTitles =
    {
        "来自链接分享", "链接分享", "电影和电视剧", "电影", "电视剧", "视频",
        "未命名", "无标题", "unknown", "untitled", "video", "movie", "media",
        "index", "default", "分享", "我的分享",
    };

    // Conservative promo markers (v21): only phrases that are never a real
    // work title on their own. A title merely containing 广告/推广 inside a
    // longer real name is NOT filtered unless a marker below matches.
    private static readonly string[] PromoMarkers =
    {
        "最新地址", "发布页", "防迷路", "永久地址", "备用地址", "回家地址",
        "推广链接", "广告推广", "免费观看地址", "官网地址",
    };

    public static bool IsJunkTitle(string title)
    {
        var t = (title ?? "").Trim();
        if (t.Length == 0) return true;
        if (PromoMarkers.Any(m => t.Contains(m, StringComparison.Ordinal)))
            return true;
        if (JunkTitles.Any(j => t.Equals(j, StringComparison.OrdinalIgnoreCase))) return true;
        if (t.StartsWith("来自", StringComparison.Ordinal) &&
            t.EndsWith("分享", StringComparison.Ordinal)) return true;
        if (t.All(c => char.IsDigit(c) || char.IsPunctuation(c) || char.IsWhiteSpace(c)))
            return true;
        return false;
    }

    /// <summary>Promo-clip file/folder name (v21): scan entries whose own
    /// name carries a promo marker are skipped, never shown as a work.
    /// Conservative markers only; real titles are untouched.</summary>
    public static bool IsPromoName(string name) =>
        PromoMarkers.Any(m => (name ?? "").Contains(m, StringComparison.Ordinal));

    /// <summary>Card/hero/detail title: junk titles fall back to the real
    /// parent folder name from the item's own path, then the source name,
    /// then 影片. Never fabricated metadata.</summary>
    public static string DisplayTitle(MediaItem item)
    {
        if (!IsJunkTitle(item.Title)) return item.Title.Trim();
        var path = item.Url;
        try
        {
            if (Uri.TryCreate(path, UriKind.Absolute, out var uri) &&
                uri.Scheme is "http" or "https")
                path = Uri.UnescapeDataString(uri.AbsolutePath);
        }
        catch { /* keep raw path */ }
        var segments = path.Replace('\\', '/').Split('/', StringSplitOptions.RemoveEmptyEntries);
        for (var i = segments.Length - 2; i >= 0; i--)
        {
            var (cleaned, _) = CleanTitle(segments[i]);
            if (!IsJunkTitle(cleaned) && cleaned.Length > 1) return cleaned;
        }
        if (item.SourceName.Length > 0 && !IsJunkTitle(item.SourceName))
            return item.SourceName;
        return "影片";
    }

    /// <summary>Remove credential-bearing query params (api_key etc.) so a
    /// URL can be cached/logged/compared without leaking a token.</summary>
    public static string StripTokenParams(string url)
    {
        if (string.IsNullOrEmpty(url)) return url ?? "";
        var q = url.IndexOf('?');
        if (q < 0) return url;
        var head = url[..q];
        var kept = url[(q + 1)..].Split('&', StringSplitOptions.RemoveEmptyEntries)
            .Where(p =>
            {
                var key = p.Split('=')[0];
                return !key.Equals("api_key", StringComparison.OrdinalIgnoreCase) &&
                       !key.Equals("access_token", StringComparison.OrdinalIgnoreCase) &&
                       !key.Equals("token", StringComparison.OrdinalIgnoreCase);
            }).ToList();
        return kept.Count == 0 ? head : head + "?" + string.Join("&", kept);
    }

    /// <summary>Escape a playback URL for LibVLC: Chinese/spaces/
    /// brackets percent-encoded, existing %XX preserved, query kept.</summary>
    public static string EscapeUrlForPlayback(string url)
    {
        if (string.IsNullOrEmpty(url) ||
            !Uri.TryCreate(url, UriKind.Absolute, out var uri) ||
            uri.Scheme is not ("http" or "https"))
            return url ?? "";
        var segments = uri.AbsolutePath.Split('/');
        for (var i = 0; i < segments.Length; i++)
            segments[i] = Uri.EscapeDataString(Uri.UnescapeDataString(segments[i]));
        return new UriBuilder(uri) { Path = string.Join("/", segments) }.Uri.AbsoluteUri;
    }

    /// <summary>Identity of an item inside its mount: same address = same
    /// item. Same title at different addresses is NOT merged (v20).</summary>
    public static string ItemKey(MediaItem item) =>
        item.SourceName + "|" + StripTokenParams(item.Url).TrimEnd('/').ToLowerInvariant();

    /// <summary>Drop true duplicates (same mount + same address), keep order.</summary>
    public static List<MediaItem> Dedupe(IEnumerable<MediaItem> items)
    {
        var seen = new HashSet<string>();
        var result = new List<MediaItem>();
        foreach (var item in items)
            if (seen.Add(ItemKey(item))) result.Add(item);
        return result;
    }

    /// <summary>Incremental merge: new batch overwrites same-address items,
    /// existing items stay (wall count never rolls back). Deletions are the
    /// caller's job and only after a complete scan.</summary>
    public static List<MediaItem> MergeItems(
        IReadOnlyList<MediaItem> existing, IReadOnlyList<MediaItem> incoming)
    {
        var byKey = new Dictionary<string, MediaItem>();
        var order = new List<string>();
        foreach (var item in existing.Concat(incoming))
        {
            var key = ItemKey(item);
            if (!byKey.ContainsKey(key)) order.Add(key);
            byKey[key] = item;
        }
        return order.Select(k => byKey[k]).ToList();
    }

    /// <summary>Natural (numeric-aware) name order so 第2集 sorts before
    /// 第10集 and S01E2 before S01E10 (v21). Digit runs compare by value,
    /// everything else case-insensitively; equal values fall back to the
    /// raw string so ordering stays deterministic.</summary>
    public sealed class NaturalNameComparer : IComparer<string>
    {
        public static readonly NaturalNameComparer Instance = new();
        public int Compare(string? x, string? y)
        {
            x ??= ""; y ??= "";
            int i = 0, j = 0;
            while (i < x.Length && j < y.Length)
            {
                if (char.IsDigit(x[i]) && char.IsDigit(y[j]))
                {
                    int si = i, sj = j;
                    while (i < x.Length && char.IsDigit(x[i])) i++;
                    while (j < y.Length && char.IsDigit(y[j])) j++;
                    var nx = x[si..i].TrimStart('0');
                    var ny = y[sj..j].TrimStart('0');
                    if (nx.Length != ny.Length) return nx.Length.CompareTo(ny.Length);
                    var byDigits = string.CompareOrdinal(nx, ny);
                    if (byDigits != 0) return byDigits;
                    continue;
                }
                var c = char.ToLowerInvariant(x[i]).CompareTo(char.ToLowerInvariant(y[j]));
                if (c != 0) return c;
                i++; j++;
            }
            var byLen = (x.Length - i).CompareTo(y.Length - j);
            return byLen != 0 ? byLen : string.CompareOrdinal(x, y);
        }
    }
}

/// <summary>Per-mount HTTP client. verifyCert=false (UGREEN self-signed)
/// relaxes TLS for this mount's connections only, never globally.</summary>
public static class MountHttp
{
    public static HttpClient Create(MountConfig mount)
    {
        if (mount.VerifyCert)
            return new HttpClient { Timeout = TimeSpan.FromSeconds(30) };
        var handler = new HttpClientHandler
        {
            ServerCertificateCustomValidationCallback =
                HttpClientHandler.DangerousAcceptAnyServerCertificateValidator,
        };
        return new HttpClient(handler) { Timeout = TimeSpan.FromSeconds(30) };
    }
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
/// sibling poster/NFO scraping, Basic + Digest auth (Digest challenge is
/// answered properly instead of failing 401 — audit residual). Playback
/// credentials go to LibVLC as http-user/http-pwd options (see MainWindow),
/// never embedded in the stored URL.</summary>
public static class WebDavClient
{
    public sealed record Entry(string Href, bool IsDirectory, string DisplayName);

    // No item/dir caps: tens-of-thousands libraries must not truncate.
    // Batches incremental; Complete=false only on real failures.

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

    /// <summary>Scan with incremental batches (cumulative snapshot per
    /// directory). One sub-directory failing does not abort the whole
    /// mount; the result is then marked incomplete. Root failure throws
    /// so the caller keeps the old wall and reports honestly.</summary>
    public static async Task<ScanResult> ScanAsync(
        HttpClient http, MountConfig mount, string password,
        CancellationToken ct = default, Action<List<MediaItem>>? onBatch = null)
    {
        var items = new List<MediaItem>();
        var baseUrl = await ResolveBaseAsync(http, mount, password, ct);
        var queue = new Queue<(string Url, int Depth)>();
        var seenDirs = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        queue.Enqueue((baseUrl, 0));
        seenDirs.Add(baseUrl.TrimEnd('/'));
        var complete = true;
        var lastBatchCount = 0;
        while (queue.Count > 0)
        {
            ct.ThrowIfCancellationRequested();
            var (url, depth) = queue.Dequeue();
            List<Entry> entries;
            try
            {
                entries = await PropfindAsync(http, url, mount.Username, password, ct);
            }
            catch (OperationCanceledException) { throw; }
            catch
            {
                if (depth == 0) throw;
                complete = false;
                continue;
            }
            // Natural order per directory: 第2集 before 第10集 (v21).
            entries.Sort((a, b) => LibraryLogic.NaturalNameComparer.Instance
                .Compare(a.DisplayName, b.DisplayName));
            var files = entries.Where(e => !e.IsDirectory).ToList();
            var added = false;
            foreach (var entry in entries)
            {
                var absolute = Resolve(baseUrl, entry.Href);
                if (entry.IsDirectory)
                {
                    var dirUrl = absolute.TrimEnd('/') + "/";
                    if (seenDirs.Add(dirUrl.TrimEnd('/'))) // no depth cap; seenDirs stops cycles
                        queue.Enqueue((dirUrl, depth + 1));
                    continue;
                }
                if (!LibraryLogic.IsVideo(entry.DisplayName)) continue;
                if (LibraryLogic.IsPromoName(entry.DisplayName)) continue;
                var (title, year) = LibraryLogic.CleanTitle(entry.DisplayName);
                var item = new MediaItem
                {
                    Title = title, Year = year, Url = absolute,
                    SourceName = mount.Name, Kind = mount.Kind,
                };
                foreach (var candidate in LibraryLogic.PosterCandidates(entry.DisplayName))
                {
                    var poster = files.FirstOrDefault(f =>
                        string.Equals(f.DisplayName, candidate, StringComparison.OrdinalIgnoreCase));
                    if (poster is not null) { item.PosterUrl = Resolve(baseUrl, poster.Href); break; }
                }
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
                            item.PosterUrl = LibraryLogic.StripTokenParams(parsed.Poster);
                    }
                    catch (OperationCanceledException) { throw; }
                    catch { /* keep filename-derived info */ }
                }
                items.Add(item);
                added = true;
            }
            if (added && items.Count - lastBatchCount >= 500)
            {
                lastBatchCount = items.Count;
                onBatch?.Invoke(new List<MediaItem>(items));
            }
        }
        if (queue.Count > 0) complete = false;
        onBatch?.Invoke(new List<MediaItem>(items));
        return new ScanResult(LibraryLogic.Dedupe(items), complete);
    }

    /// <summary>Path auto-recognition: if the entered root 404/405s, probe
    /// the common DAV roots once. Auth failures (401/403) are NOT probed
    /// around — they surface as-is.</summary>
    private static async Task<string> ResolveBaseAsync(
        HttpClient http, MountConfig mount, string password, CancellationToken ct)
    {
        var entered = mount.Url.TrimEnd('/') + "/";
        try
        {
            await PropfindAsync(http, entered, mount.Username, password, ct);
            return entered;
        }
        catch (HttpRequestException ex) when (
            ex.StatusCode is HttpStatusCode.NotFound or HttpStatusCode.MethodNotAllowed)
        {
            if (!Uri.TryCreate(entered, UriKind.Absolute, out var uri)) throw;
            if (uri.AbsolutePath.Trim('/').Length > 0) throw; // explicit path wins, no probing around it
            var candidates = new List<string>
            {
                $"{uri.Scheme}://{uri.Authority}/dav/",
                $"{uri.Scheme}://{uri.Authority}/remote.php/dav/files/{Uri.EscapeDataString(mount.Username)}/",
            };
            foreach (var candidate in candidates)
            {
                if (candidate.Equals(entered, StringComparison.OrdinalIgnoreCase)) continue;
                try
                {
                    await PropfindAsync(http, candidate, mount.Username, password, ct);
                    return candidate;
                }
                catch (OperationCanceledException) { throw; }
                catch { /* try next candidate */ }
            }
            throw;
        }
    }

    /// <summary>Connection test for the mount form: root PROPFIND only.</summary>
    public static async Task TestAsync(
        HttpClient http, MountConfig mount, string password, CancellationToken ct = default) =>
        await ResolveBaseAsync(http, mount, password, ct);

    private static string Resolve(string baseUrl, string href)
    {
        if (href.StartsWith("http", StringComparison.OrdinalIgnoreCase))
            return LibraryLogic.EscapeUrlForPlayback(href);
        return LibraryLogic.EscapeUrlForPlayback(
            new Uri(new Uri(baseUrl), href).AbsoluteUri);
    }

    private static HttpRequestMessage Request(
        HttpMethod method, string url, string user, string password, string? digestHeader)
    {
        var req = new HttpRequestMessage(method, url);
        if (digestHeader is not null)
            req.Headers.TryAddWithoutValidation("Authorization", digestHeader);
        else if (user.Length > 0)
            req.Headers.Authorization = new AuthenticationHeaderValue("Basic",
                Convert.ToBase64String(Encoding.UTF8.GetBytes($"{user}:{password}")));
        return req;
    }

    /// <summary>Send with Basic first; on a Digest 401 challenge, answer it
    /// (MD5 / MD5-sess, qop=auth or legacy) and retry once. The request
    /// factory is used because HttpRequestMessage cannot be resent.</summary>
    private static async Task<HttpResponseMessage> SendWithAuthAsync(
        HttpClient http, Func<string?, HttpRequestMessage> makeRequest,
        string url, string user, string password, CancellationToken ct)
    {
        var resp = await http.SendAsync(makeRequest(null), ct);
        if (resp.StatusCode != HttpStatusCode.Unauthorized || user.Length == 0)
            return resp;
        var challenge = resp.Headers.WwwAuthenticate
            .FirstOrDefault(h => h.Scheme.Equals("Digest", StringComparison.OrdinalIgnoreCase));
        if (challenge?.Parameter is null) return resp;
        var digest = BuildDigestHeader(challenge.Parameter, user, password, url);
        if (digest is null) return resp;
        resp.Dispose();
        return await http.SendAsync(makeRequest(digest), ct);
    }

    internal static string? BuildDigestHeader(
        string challenge, string user, string password, string url, string method = "PROPFIND")
    {
        string? Param(string name)
        {
            var m = Regex.Match(challenge, name + @"\s*=\s*(?:""([^""]*)""|([^,\s]+))",
                RegexOptions.IgnoreCase);
            return m.Success ? (m.Groups[1].Success ? m.Groups[1].Value : m.Groups[2].Value) : null;
        }
        var realm = Param("realm") ?? "";
        var nonce = Param("nonce");
        if (nonce is null) return null;
        var qop = Param("qop");
        var opaque = Param("opaque");
        var algorithm = Param("algorithm") ?? "MD5";
        if (!Uri.TryCreate(url, UriKind.Absolute, out var uri)) return null;
        var uriPath = uri.PathAndQuery;
        string Md5(string s) => Convert.ToHexString(
            MD5.HashData(Encoding.UTF8.GetBytes(s))).ToLowerInvariant();
        var ha1 = Md5($"{user}:{realm}:{password}");
        if (algorithm.Equals("MD5-sess", StringComparison.OrdinalIgnoreCase))
        {
            var cnonce0 = Guid.NewGuid().ToString("N")[..16];
            ha1 = Md5($"{ha1}:{nonce}:{cnonce0}");
        }
        var ha2 = Md5($"{method}:{uriPath}");
        string response;
        var header = new StringBuilder();
        header.Append($"Digest username=\"{user}\", realm=\"{realm}\", nonce=\"{nonce}\", uri=\"{uriPath}\"");
        if (qop is not null && qop.Split(',').Select(q => q.Trim()).Contains("auth"))
        {
            var cnonce = Guid.NewGuid().ToString("N")[..16];
            const string nc = "00000001";
            response = Md5($"{ha1}:{nonce}:{nc}:{cnonce}:auth:{ha2}");
            header.Append($", qop=auth, nc={nc}, cnonce=\"{cnonce}\"");
        }
        else
        {
            response = Md5($"{ha1}:{nonce}:{ha2}");
        }
        header.Append($", response=\"{response}\"");
        if (opaque is not null) header.Append($", opaque=\"{opaque}\"");
        header.Append($", algorithm={algorithm}");
        return header.ToString();
    }

    private static async Task<List<Entry>> PropfindAsync(
        HttpClient http, string url, string user, string password, CancellationToken ct)
    {
        HttpRequestMessage Make(string? digest)
        {
            var req = Request(new HttpMethod("PROPFIND"), url, user, password, digest);
            req.Headers.Add("Depth", "1");
            req.Content = new StringContent(
                "<?xml version=\"1.0\" encoding=\"utf-8\"?><propfind xmlns=\"DAV:\"><prop><displayname/><resourcetype/></prop></propfind>",
                Encoding.UTF8, "application/xml");
            return req;
        }
        using var resp = await SendWithAuthAsync(http, Make, url, user, password, ct);
        resp.EnsureSuccessStatusCode();
        var xml = await resp.Content.ReadAsStringAsync(ct);
        return ParsePropfind(xml).ToList();
    }

    /// <summary>Authenticated GET bytes (poster download, Basic+Digest).</summary>
    public static async Task<byte[]> GetBytesAsync(
        HttpClient http, string url, string user, string password,
        CancellationToken ct = default)
    {
        using var resp = await SendWithAuthAsync(http,
            digest => Request(HttpMethod.Get, url, user, password, digest),
            url, user, password, ct);
        resp.EnsureSuccessStatusCode();
        return await resp.Content.ReadAsByteArrayAsync(ct);
    }

    internal static async Task<string> GetStringAsync(
        HttpClient http, string url, string user, string password, CancellationToken ct)
    {
        using var resp = await SendWithAuthAsync(http,
            digest => Request(HttpMethod.Get, url, user, password, digest),
            url, user, password, ct);
        resp.EnsureSuccessStatusCode();
        return await resp.Content.ReadAsStringAsync(ct);
    }
}

/// <summary>Emby / Jellyfin / NAS media-server client (same REST API
/// family). Tokens are session-only: item URLs are stored without api_key
/// and the token is appended in memory at play/poster time. Not yet
/// verified against real FnOS/UGREEN/ZSpace hardware — UI says so.</summary>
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
            Guid.NewGuid().ToString("N") + "\", Version=\"" + UpdateLogic.CurrentVersion() + "\"");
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
            throw new UnauthorizedAccessException("media server auth failed");
        return new Session(server, userId, token);
    }

    /// <summary>Paginated fetch with incremental batches; complete only when
    /// the server's TotalRecordCount has been reached.</summary>
    public static async Task<ScanResult> FetchItemsAsync(
        HttpClient http, MountConfig mount, Session session,
        CancellationToken ct = default, Action<List<MediaItem>>? onBatch = null)
    {
        var items = new List<MediaItem>();
        const int pageSize = 500;
        var total = int.MaxValue;
        while (items.Count < total)
        {
            ct.ThrowIfCancellationRequested();
            var url = $"{session.ServerUrl}/Users/{session.UserId}/Items?Recursive=true" +
                      "&IncludeItemTypes=Movie,Episode&Fields=Overview,ProductionYear" +
                      $"&StartIndex={items.Count}&Limit={pageSize}";
            using var req = new HttpRequestMessage(HttpMethod.Get, url);
            req.Headers.Add("X-Emby-Token", session.AccessToken);
            using var resp = await http.SendAsync(req, ct);
            resp.EnsureSuccessStatusCode();
            var json = await resp.Content.ReadAsStringAsync(ct);
            var (page, reportedTotal) = ParseItemsPage(json, session, mount);
            if (reportedTotal >= 0) total = reportedTotal;
            if (page.Count == 0) break;
            items.AddRange(page);
            onBatch?.Invoke(new List<MediaItem>(items));
            if (page.Count < pageSize && total == int.MaxValue) break;
        }
        var complete = items.Count >= total || total == int.MaxValue;
        return new ScanResult(LibraryLogic.Dedupe(items), complete);
    }

    public static (List<MediaItem> Items, int Total) ParseItemsPage(
        string json, Session session, MountConfig mount)
    {
        var items = ParseItems(json, session, mount);
        var total = -1;
        try
        {
            using var doc = JsonDocument.Parse(json);
            if (doc.RootElement.TryGetProperty("TotalRecordCount", out var t) &&
                t.ValueKind == JsonValueKind.Number)
                total = t.GetInt32();
        }
        catch { /* total unknown */ }
        return (items, total);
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
                    // No api_key in stored URLs (token plaintext audit fix).
                    Url = $"{session.ServerUrl}/Videos/{id}/stream?static=true",
                    PosterUrl = hasPoster
                        ? $"{session.ServerUrl}/Items/{id}/Images/Primary"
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
    /// <summary>Recursive local scan off the UI thread, filtered before the
    /// cap (audit: Take(2000) before filtering dropped real videos).</summary>
    public static async Task<ScanResult> ScanAsync(
        MountConfig mount, CancellationToken ct = default,
        Action<List<MediaItem>>? onBatch = null)
    {
        return await Task.Run(() =>
        {
            var items = new List<MediaItem>();
            if (!Directory.Exists(mount.Url))
                throw new DirectoryNotFoundException(mount.Url);
            var complete = true;
            var options = new EnumerationOptions
            {
                RecurseSubdirectories = true,
                IgnoreInaccessible = true,
            };
            foreach (var file in Directory.EnumerateFiles(mount.Url, "*", options))
            {
                ct.ThrowIfCancellationRequested();
                var name = Path.GetFileName(file);
                if (!LibraryLogic.IsVideo(name)) continue;
                if (LibraryLogic.IsPromoName(name)) continue;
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
                if (items.Count % 1000 == 0)
                    onBatch?.Invoke(new List<MediaItem>(items));
            }
            onBatch?.Invoke(new List<MediaItem>(items));
            return new ScanResult(LibraryLogic.Dedupe(items), complete);
        }, ct);
    }

    /// <summary>Synchronous wrapper kept for existing callers/tests.</summary>
    public static List<MediaItem> Scan(MountConfig mount) =>
        Directory.Exists(mount.Url)
            ? ScanAsync(mount).GetAwaiter().GetResult().Items
            : new List<MediaItem>();
}

/// <summary>Offline library cache with completeness metadata (Android v20):
/// partial saves never masquerade as complete and never refresh
/// LastCompleteUtc, so a crash/exit mid-scan shows the scanned part marked
/// incomplete next launch instead of starting from zero. Tokens are
/// stripped before anything touches disk.</summary>
public static class LibraryCache
{
    private static string IndexPath => Path.Combine(SettingsStore.ConfigDir, "library-cache.json");
    public static string PosterDir => Path.Combine(SettingsStore.ConfigDir, "posters");
    private static readonly object SaveLock = new();

    public sealed record Snapshot(List<MediaItem> Items, bool Complete,
        DateTime SavedAtUtc, DateTime LastCompleteUtc, bool HasMetadata);

    // Internal + explicit public ctor (v21 hardening): keeps
    // System.Text.Json (de)serialization unambiguous across runtimes.
    // NOTE: this was NOT the CI #165 failure (cache checks passed there);
    // that was CleanTitle leaving the year in the title, fixed above.
    internal sealed class SnapshotFile
    {
        public SnapshotFile() { }
        public List<MediaItem> Items { get; set; } = new();
        public bool Complete { get; set; }
        public DateTime SavedAtUtc { get; set; }
        public DateTime LastCompleteUtc { get; set; }
    }

    private static MediaItem Sanitized(MediaItem item) => new()
    {
        Title = item.Title,
        Url = LibraryLogic.StripTokenParams(item.Url),
        PosterUrl = LibraryLogic.StripTokenParams(item.PosterUrl),
        Overview = item.Overview,
        Year = item.Year,
        SourceName = item.SourceName,
        Kind = item.Kind,
    };

    public static void SaveSnapshot(
        IReadOnlyList<MediaItem> items, bool complete, DateTime lastCompleteUtc)
    {
        lock (SaveLock)
        {
            try
            {
                Directory.CreateDirectory(SettingsStore.ConfigDir);
                var file = new SnapshotFile
                {
                    Items = items.Select(Sanitized).ToList(),
                    Complete = complete,
                    SavedAtUtc = DateTime.UtcNow,
                    LastCompleteUtc = complete ? DateTime.UtcNow : lastCompleteUtc,
                };
                var tmp = IndexPath + ".tmp";
                File.WriteAllText(tmp, JsonSerializer.Serialize(file));
                File.Move(tmp, IndexPath, true);
            }
            catch { /* cache is best-effort; never crash the page */ }
        }
    }

    public static Snapshot LoadSnapshot()
    {
        try
        {
            if (!File.Exists(IndexPath))
                return new Snapshot(new List<MediaItem>(), false,
                    DateTime.MinValue, DateTime.MinValue, false);
            var text = File.ReadAllText(IndexPath);
            var trimmed = text.TrimStart();
            List<MediaItem> items;
            bool complete;
            var savedAt = DateTime.MinValue;
            var lastComplete = DateTime.MinValue;
            var hasMetadata = true;
            if (trimmed.StartsWith('['))
            {
                // Legacy cache without metadata: treat as a complete wall of
                // unknown age, so one incremental check runs, then metadata
                // exists. Legacy api_key tokens are stripped on load.
                items = JsonSerializer.Deserialize<List<MediaItem>>(text) ?? new();
                complete = items.Count > 0;
                hasMetadata = false;
            }
            else
            {
                var file = JsonSerializer.Deserialize<SnapshotFile>(text);
                if (file is null)
                    return new Snapshot(new List<MediaItem>(), false,
                        DateTime.MinValue, DateTime.MinValue, false);
                items = file.Items ?? new List<MediaItem>();
                complete = file.Complete;
                savedAt = file.SavedAtUtc;
                lastComplete = file.LastCompleteUtc;
            }
            items = LibraryLogic.Dedupe(items.Select(Sanitized));
            return new Snapshot(items, complete, savedAt, lastComplete, hasMetadata);
        }
        catch
        {
            return new Snapshot(new List<MediaItem>(), false,
                DateTime.MinValue, DateTime.MinValue, false);
        }
    }

    /// <summary>Legacy wrappers (kept so old callers compile); new code uses
    /// the snapshot API so completeness is never faked.</summary>
    public static void SaveIndex(List<MediaItem> items) =>
        SaveSnapshot(items, complete: false, DateTime.MinValue);

    public static List<MediaItem> LoadIndex() => LoadSnapshot().Items;

    public static string PosterCachePath(string posterUrl) =>
        Path.Combine(PosterDir,
            ChannelLogic.RouteKey(LibraryLogic.StripTokenParams(posterUrl)) + ".img");
}
