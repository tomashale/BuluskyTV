using System;
using System.ComponentModel;
using System.Runtime.CompilerServices;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Xml.Linq;
using Microsoft.UI.Xaml;

namespace BuluskyTV.Windows.Services;

public sealed class MediaEpisodeItem
{
    public string Name { get; set; } = "";
    public string PlayUrl { get; set; } = "";
    public int Season { get; set; } = 1;
    public int Episode { get; set; } = 1;
    public long SizeBytes { get; set; }
}

public sealed class MediaCatalogItem : INotifyPropertyChanged
{
    // v74: cards must update in place when a poster/metadata lands in the
    // background. Without INotifyPropertyChanged the bound Image kept the
    // empty PosterDisplayPath from first bind forever ("posters never load").
    public event PropertyChangedEventHandler? PropertyChanged;
    private void Raise([CallerMemberName] string? name = null)
        => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
    private string _rating = "";
    private string _posterUrl = "";
    private string? _posterLocalPath;
    private string _overview = "";
    private string? _backdropLocalPath;

    public string Id { get; set; } = Guid.NewGuid().ToString("N");
    public string Title { get; set; } = "";
    // v20: cards never show information-free titles (e.g. "来自链接分享"
    // folder names from share imports); fall back to the real category.
    public string DisplayTitle
    {
        get
        {
            string t = (Title ?? "").Trim();
            if (t.Length > 0 && !IsInformationFreeTitle(t)) return t;
            string cat = (Category ?? "").Trim();
            if (cat.Length > 0 && cat != "未分类" && !IsInformationFreeTitle(cat)) return cat;
            string genre = (Genre ?? "").Trim();
            if (genre.Length > 0 && genre != "未分类") return genre;
            return "影片";
        }
    }
    private static bool IsInformationFreeTitle(string t) =>
        t is "来自链接分享" or "链接分享" or "分享" or "未命名" or "未知" or "影视资源"
            or "电影和电视剧" or "视频" or "影片" or "资源"
        || t.StartsWith("来自链接分享", StringComparison.Ordinal);
    public string Category { get; set; } = "未分类";      // 电视剧 / 电影 / 动漫 / 综艺 / 演唱会 / 纪录片
    public string Genre { get; set; } = "";         // 剧情 / 喜剧 / 动作 / 科幻 / 悬疑 / 动画...
    public string Region { get; set; } = "";     // 中国大陆 / 中国香港 / 欧美 / 日本 / 韩国...
    public string Year { get; set; } = "";
    public string Rating
    {
        get => _rating;
        set { if (_rating != value) { _rating = value ?? ""; Raise(); Raise(nameof(RatingDisplay)); Raise(nameof(RatingBadgeVisibility)); } }
    } // 无真实评分不显示
    public string RatingDisplay => string.IsNullOrWhiteSpace(Rating) ? "" : Rating;
    // v31: 无真实评分时评分徽章整段隐藏，绝不显示空徽章/假评分
    public Visibility RatingBadgeVisibility => string.IsNullOrWhiteSpace(Rating) ? Visibility.Collapsed : Visibility.Visible;
    // v32: 卡片海报显示源——本地缓存文件优先，其次远程 PosterUrl，都没有返回空露出诚实占位卡（不造假图）
    // v58: local cache file only. Binding the remote PosterUrl directly made
    // WinUI fetch it without mount credentials -> 401 posters and the Windows
    // credential dialog. Remote posters are downloaded with credentials into
    // PosterCache first (DownloadPosterToCacheAsync), then shown from disk.
    public string PosterDisplayPath =>
        !string.IsNullOrWhiteSpace(PosterLocalPath) && File.Exists(PosterLocalPath) ? PosterLocalPath!
        : !string.IsNullOrWhiteSpace(PosterUrl) && !PosterUrl.StartsWith("http", StringComparison.OrdinalIgnoreCase) && File.Exists(PosterUrl) ? PosterUrl
        : "";
    public bool HasPosterDisplay => !string.IsNullOrEmpty(PosterDisplayPath);
    public string SubtitleInfo { get; set; } = "";      // 例：共1季 / 2024 · 4K
    public string QualityTag { get; set; } = "";
    public string PosterUrl
    {
        get => _posterUrl;
        set { if (_posterUrl != value) { _posterUrl = value ?? ""; Raise(); Raise(nameof(PosterDisplayPath)); Raise(nameof(HasPosterDisplay)); } }
    }
    public string? PosterLocalPath
    {
        get => _posterLocalPath;
        set { if (_posterLocalPath != value) { _posterLocalPath = value; Raise(); Raise(nameof(PosterDisplayPath)); Raise(nameof(HasPosterDisplay)); } }
    }
    public string InitialBadge => DisplayTitle.Substring(0, Math.Min(2, DisplayTitle.Length));
    public string PlayUrl { get; set; } = "";
    public string FolderPath { get; set; } = "";
    public string SourceName { get; set; } = "";      // 来源挂载标签（海报墙合并展示标记）
    public string SourceType { get; set; } = "";      // 来源类型：WebDAV/Emby/阿里云盘...
    public string SourceMountKey { get; set; } = "";  // 已挂载列表中的键，用于取凭据解析直链
    public string RemoteFileId { get; set; } = "";    // 云盘文件标识，播放前换直链
    // v59: real metadata only (iTunes enrichment / future TMDB). Empty = hidden, never fabricated.
    public string Overview
    {
        get => _overview;
        set { if (_overview != value) { _overview = value ?? ""; Raise(); } }
    }
    public string ReleaseDate { get; set; } = "";
    public int DurationMinutes { get; set; }
    public List<string> CastNames { get; set; } = new();
    public List<string> CastThumbUrls { get; set; } = new(); // v60: from NFO actor thumbs
    public string BackdropUrl { get; set; } = ""; // v60: fanart/backdrop in mount folder
    public string? BackdropLocalPath
    {
        get => _backdropLocalPath;
        set { if (_backdropLocalPath != value) { _backdropLocalPath = value; Raise(); } }
    }
    public long TotalSizeBytes => Episodes?.Sum(e => e.SizeBytes) ?? 0;
    public string SourceDisplay => string.IsNullOrWhiteSpace(SourceType) ? "" : SourceType;
    public Visibility SourceBadgeVisibility => string.IsNullOrWhiteSpace(SourceType) ? Visibility.Collapsed : Visibility.Visible;
    public DateTimeOffset LastModified { get; set; } = DateTimeOffset.UtcNow;
    public List<MediaEpisodeItem> Episodes { get; set; } = new();
}

public static class WebDavLibraryService
{
    private static readonly Regex VideoExtRegex = new(@"\.(mp4|mkv|avi|mov|ts|m2ts|flv|wmv|webm|rmvb|iso|strm|m4v|mpg|mpeg|3gp|f4v|vob)$", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex ImageExtRegex = new(@"\.(jpg|jpeg|png|webp)$", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex YearRegex = new(@"\b(19\d{2}|20[0-2]\d)\b", RegexOptions.Compiled);
    private static readonly Regex SeasonEpRegex = new(@"(?:S(?<s>\d{1,2})E(?<e>\d{1,3})|第(?<e2>\d{1,3})[集话期]|EP?(?<e3>\d{1,3})\b)", RegexOptions.IgnoreCase | RegexOptions.Compiled);

    public static async Task<List<MediaCatalogItem>> ScanRecursiveAsync(
        HttpClient http,
        string rootUrl,
        string? username,
        string? password,
        int maxDepth = 12,
        int maxVideos = int.MaxValue,
        CancellationToken ct = default,
        Action<int, int, List<MediaCatalogItem>>? onProgress = null)
    {
        var queue = new Queue<(string Url, int Depth, string FolderName)>();
        var visited = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var normalizedRoot = rootUrl.EndsWith("/") ? rootUrl : rootUrl + "/";
        queue.Enqueue((normalizedRoot, 0, ""));
        visited.Add(normalizedRoot);

        var folderVideos = new Dictionary<string, List<(string Name, string Url, DateTimeOffset Modified, long Size)>>(StringComparer.OrdinalIgnoreCase);
        var folderPosters = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        var folderBackdrops = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase); // v60
        var folderNfos = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase); // v60
        // v74: flat folders (many movies in one folder, Popcorn-style) carry
        // per-file artwork/NFO named after each video; keep every image/NFO
        // so BuildCatalogItems can match by file name instead of one generic
        // folder poster for everything (or nothing).
        var folderImages = new Dictionary<string, List<(string Name, string Url)>>(StringComparer.OrdinalIgnoreCase);
        var folderNfoFiles = new Dictionary<string, List<(string Name, string Url)>>(StringComparer.OrdinalIgnoreCase);
        var totalVideos = 0;

        int dirsScanned = 0;
        bool rootChecked = false;
        while (queue.Count > 0 && totalVideos < maxVideos && !ct.IsCancellationRequested)
        {
            // v25: 每轮并行取最多 6 个目录，避免大库逐目录串行等待导致长时间空白
            var batch = new List<(string Url, int Depth, string FolderName)>();
            while (batch.Count < 6 && queue.Count > 0) batch.Add(queue.Dequeue());
            var results = await Task.WhenAll(batch.Select(b =>
                PropfindSingleLevelAsync(http, b.Url, username, password, ct)));
            for (int bi = 0; bi < batch.Count; bi++)
            {
            var (currentUrl, depth, _) = batch[bi];
            var (entries, ok, error) = results[bi];
            dirsScanned++;
            if (!rootChecked && depth == 0)
            {
                rootChecked = true;
                if (!ok)
                    throw new InvalidOperationException("WebDAV 根目录读取失败：" + error + "，请检查地址、账号密码与网络后重试");
            }
            foreach (var entry in entries)
            {
                if (entry.IsDir)
                {
                    if (depth < maxDepth)
                    {
                        var nextUrl = entry.FullUrl.EndsWith("/") ? entry.FullUrl : entry.FullUrl + "/";
                        if (visited.Add(nextUrl))
                        {
                            queue.Enqueue((nextUrl, depth + 1, entry.Name));
                        }
                    }
                    continue;
                }

                // v60: mounted resources carry their own metadata (NFO) and artwork.
                if (entry.Name.EndsWith(".nfo", StringComparison.OrdinalIgnoreCase))
                {
                    if (!folderNfoFiles.TryGetValue(currentUrl, out var nfoList)) { nfoList = new(); folderNfoFiles[currentUrl] = nfoList; }
                    nfoList.Add((entry.Name, entry.FullUrl));
                    var nfoLower = entry.Name.ToLowerInvariant();
                    if (!folderNfos.ContainsKey(currentUrl) || nfoLower is "movie.nfo" or "tvshow.nfo")
                        folderNfos[currentUrl] = entry.FullUrl;
                    continue;
                }
                if (ImageExtRegex.IsMatch(entry.Name))
                {
                    if (!folderImages.TryGetValue(currentUrl, out var imgList)) { imgList = new(); folderImages[currentUrl] = imgList; }
                    imgList.Add((entry.Name, entry.FullUrl));
                    var lower = entry.Name.ToLowerInvariant();
                    if (lower.Contains("fanart") || lower.Contains("backdrop"))
                    {
                        if (!folderBackdrops.ContainsKey(currentUrl)) folderBackdrops[currentUrl] = entry.FullUrl;
                    }
                    else if (!lower.Contains("actor") && !lower.Contains("thumb"))
                    {
                        // poster priority: poster > cover > folder > any image
                        int score = lower.Contains("poster") ? 3 : lower.Contains("cover") ? 2 : lower.Contains("folder") ? 1 : 0;
                        if (!folderPosters.TryGetValue(currentUrl, out var existing) || score > PosterScore(existing))
                            folderPosters[currentUrl] = entry.FullUrl;
                    }
                    continue;
                }

                if (VideoExtRegex.IsMatch(entry.Name))
                {
                    if (!folderVideos.TryGetValue(currentUrl, out var list))
                    {
                        list = new List<(string, string, DateTimeOffset, long)>();
                        folderVideos[currentUrl] = list;
                    }
                    list.Add((entry.Name, entry.FullUrl, entry.Modified, entry.Size));
                    totalVideos++;
                    if (totalVideos >= maxVideos) break;
                }
            }
            }
            // v25: 增量上墙——每批目录扫完就把当前快照回调给 UI，不等全库扫完
            try { onProgress?.Invoke(dirsScanned, totalVideos, BuildCatalogItems(folderVideos, folderPosters, folderBackdrops, null, folderImages)); } catch { }
        }
        ct.ThrowIfCancellationRequested();
        // v60: fetch + parse folder NFOs with mount credentials, then build final items.
        // v74: also fetch per-file NFOs, keyed folder|basename for exact matching.
        var nfoFetch = new Dictionary<string, string>(folderNfos, StringComparer.OrdinalIgnoreCase);
        foreach (var kv in folderNfoFiles)
            foreach (var nfo in kv.Value)
            {
                string baseKey = Path.GetFileNameWithoutExtension(nfo.Name).ToLowerInvariant();
                if (baseKey is not ("movie" or "tvshow"))
                    nfoFetch[kv.Key + "|" + baseKey] = nfo.Url;
            }
        var folderMeta = await FetchFolderNfoMetadataAsync(http, nfoFetch, username, password, ct);
        return BuildCatalogItems(folderVideos, folderPosters, folderBackdrops, folderMeta, folderImages);
    }

    private static async Task<(List<(string Name, string FullUrl, bool IsDir, DateTimeOffset Modified, long Size)> Entries, bool Ok, string Error)> PropfindSingleLevelAsync(
        HttpClient http,
        string dirUrl,
        string? username,
        string? password,
        CancellationToken ct)
    {
        var result = new List<(string, string, bool, DateTimeOffset, long)>();
        try
        {
            using var req = new HttpRequestMessage(new HttpMethod("PROPFIND"), dirUrl);
            req.Headers.Add("Depth", "1");
            if (!string.IsNullOrEmpty(username))
            {
                var token = Convert.ToBase64String(Encoding.UTF8.GetBytes($"{username}:{password ?? ""}"));
                req.Headers.Authorization = new AuthenticationHeaderValue("Basic", token);
            }

            using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeoutCts.CancelAfter(TimeSpan.FromSeconds(20));
            using var resp = await http.SendAsync(req, timeoutCts.Token);
            if (!resp.IsSuccessStatusCode)
                return (result, false, (int)resp.StatusCode is 401 or 403 ? "账号密码不正确或无权访问" : (int)resp.StatusCode == 404 ? "地址不存在" : "服务器暂时不可用");

            var xml = await resp.Content.ReadAsStringAsync(timeoutCts.Token);
            var doc = XDocument.Parse(xml);
            XNamespace dav = "DAV:";
            var baseUri = new Uri(dirUrl);

            foreach (var r in doc.Descendants(dav + "response"))
            {
                var href = r.Element(dav + "href")?.Value;
                if (string.IsNullOrWhiteSpace(href)) continue;

                var fullUri = new Uri(baseUri, href);
                if (string.Equals(fullUri.AbsolutePath.TrimEnd('/'), baseUri.AbsolutePath.TrimEnd('/'), StringComparison.OrdinalIgnoreCase))
                    continue;

                bool isDir = r.Descendants(dav + "collection").Any() || href.EndsWith("/");
                string name = Uri.UnescapeDataString(fullUri.AbsolutePath.TrimEnd('/').Split('/').LastOrDefault() ?? href);
                if (string.IsNullOrWhiteSpace(name) || name.StartsWith(".")) continue;

                DateTimeOffset modified = DateTimeOffset.MinValue;
                var modText = r.Descendants(dav + "getlastmodified").FirstOrDefault()?.Value;
                if (!string.IsNullOrWhiteSpace(modText)) DateTimeOffset.TryParse(modText, out modified);

                long size = 0;
                var lenText = r.Descendants(dav + "getcontentlength").FirstOrDefault()?.Value;
                if (!string.IsNullOrWhiteSpace(lenText)) long.TryParse(lenText, out size);

                result.Add((name, fullUri.AbsoluteUri, isDir, modified, size));
            }
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        {
            return (result, false, "请求超时（20 秒无响应）");
        }
        catch (Exception ex)
        {
            // 单个子目录异常不阻断整体扫描；根目录失败由调用方上报
            return (result, false, ex.Message);
        }
        return (result, true, "");
    }

    // v74: match artwork named after the video file itself
    // (<movie>.jpg, <movie>-poster.jpg, <movie>-fanart.jpg, Kodi style).
    private static string? MatchArtwork(
        List<(string Name, string Url)>? images, string videoBaseName, bool backdrop)
    {
        if (images == null || images.Count == 0) return null;
        string b = videoBaseName.ToLowerInvariant();
        string[] wanted = backdrop
            ? new[] { b + "-fanart", b + "_fanart", b + "-backdrop", b + "_backdrop", b + "-landscape", b + ".fanart" }
            : new[] { b, b + "-poster", b + "_poster", b + ".poster", b + "-cover", b + "_cover", b + "-thumb", b + "_thumb" };
        foreach (string w in wanted)
            foreach (var img in images)
                if (Path.GetFileNameWithoutExtension(img.Name).ToLowerInvariant() == w)
                    return img.Url;
        return null;
    }

    private static List<MediaCatalogItem> BuildCatalogItems(
        Dictionary<string, List<(string Name, string Url, DateTimeOffset Modified, long Size)>> folderVideos,
        Dictionary<string, string> folderPosters,
        Dictionary<string, string>? folderBackdrops = null,
        Dictionary<string, NfoMetadata>? folderMeta = null,
        Dictionary<string, List<(string Name, string Url)>>? folderImages = null)
    {
        var items = new List<MediaCatalogItem>();

        foreach (var kv in folderVideos)
        {
            var dirUrl = kv.Key;
            var videos = kv.Value
                .Where(v => !IsPromoName(v.Name))
                .OrderBy(v => v.Name, NaturalNameComparer.Instance).ToList();
            if (videos.Count == 0) continue;
            folderPosters.TryGetValue(dirUrl, out var posterUrl);
            string? backdropUrl = null;
            folderBackdrops?.TryGetValue(dirUrl, out backdropUrl);
            NfoMetadata? meta = null;
            folderMeta?.TryGetValue(dirUrl, out meta);
            List<(string Name, string Url)>? images = null;
            folderImages?.TryGetValue(dirUrl, out images);
            // v74: a generic folder poster/backdrop/NFO only belongs to the
            // whole folder when it holds one title (or one series). In a flat
            // folder with many movies it would stamp the same (wrong) poster
            // on every card, so per-file matching below takes over there.
            bool folderIsSingleTitle = videos.Count == 1
                || (videos.Count >= 2 && videos.Any(v => SeasonEpRegex.IsMatch(v.Name)));
            if (!folderIsSingleTitle) { posterUrl = null; backdropUrl = null; meta = null; }
            if (string.IsNullOrWhiteSpace(posterUrl) && !string.IsNullOrWhiteSpace(meta?.PosterUrl)) posterUrl = meta!.PosterUrl;
            if (string.IsNullOrWhiteSpace(backdropUrl) && !string.IsNullOrWhiteSpace(meta?.BackdropUrl)) backdropUrl = meta!.BackdropUrl;

            var segments = new Uri(dirUrl).AbsolutePath.Trim('/').Split('/', StringSplitOptions.RemoveEmptyEntries)
                .Select(Uri.UnescapeDataString).ToArray();
            var folderTitle = segments.Length > 0 ? segments[^1] : "影视资源";
            var fullPathText = string.Join("/", segments);

            // 若同目录下有多个剧集文件（包含 S01E01 / 第X集），聚合为单部剧集卡片
            bool looksLikeSeries = videos.Count >= 2 && videos.Any(v => SeasonEpRegex.IsMatch(v.Name));
            if (looksLikeSeries)
            {
                var episodes = new List<MediaEpisodeItem>();
                int idx = 1;
                foreach (var v in videos)
                {
                    var m = SeasonEpRegex.Match(v.Name);
                    int s = m.Success && int.TryParse(m.Groups["s"].Value, out var sv) ? sv : 1;
                    int e = idx;
                    if (m.Success)
                    {
                        var eStr = !string.IsNullOrEmpty(m.Groups["e"].Value) ? m.Groups["e"].Value
                                 : !string.IsNullOrEmpty(m.Groups["e2"].Value) ? m.Groups["e2"].Value
                                 : m.Groups["e3"].Value;
                        if (int.TryParse(eStr, out var ev)) e = ev;
                    }
                    episodes.Add(new MediaEpisodeItem
                    {
                        Name = Path.GetFileNameWithoutExtension(v.Name),
                        PlayUrl = v.Url,
                        Season = s,
                        Episode = e,
                        SizeBytes = v.Size
                    });
                    idx++;
                }

                episodes = episodes
                    .OrderBy(x => x.Season).ThenBy(x => x.Episode)
                    .ThenBy(x => x.Name, NaturalNameComparer.Instance).ToList();
                var seasons = episodes.Select(x => x.Season).Distinct().Count();
                var year = ExtractYear(folderTitle) ?? ExtractYear(videos[0].Name) ?? "";
                var cat = InferCategory(fullPathText, true);

                items.Add(new MediaCatalogItem
                {
                    Title = CleanTitle(folderTitle),
                    Category = cat,
                    Genre = InferGenre(fullPathText),
                    Region = InferRegion(fullPathText),
                    Year = year,
                    Rating = "",
                    SubtitleInfo = $"共 {seasons} 季 · {episodes.Count} 集",
                    QualityTag = InferQuality(videos[0].Name),
                    PosterUrl = posterUrl ?? "",
                    BackdropUrl = backdropUrl ?? "",
                    PlayUrl = episodes[0].PlayUrl,
                    FolderPath = fullPathText,
                    LastModified = videos.Max(v => v.Modified),
                    Episodes = episodes
                });
            }
            else
            {
                foreach (var v in videos)
                {
                    var baseName = Path.GetFileNameWithoutExtension(v.Name);
                    var year = ExtractYear(baseName) ?? ExtractYear(folderTitle) ?? "";
                    var quality = InferQuality(baseName);
                    var cat = InferCategory(fullPathText + "/" + baseName, SeasonEpRegex.IsMatch(baseName));
                    // v74: this file's own poster/fanart/NFO win over generic.
                    string? ownPoster = MatchArtwork(images, baseName, backdrop: false) ?? posterUrl;
                    string? ownBackdrop = MatchArtwork(images, baseName, backdrop: true) ?? backdropUrl;
                    NfoMetadata? ownMeta = null;
                    folderMeta?.TryGetValue(dirUrl + "|" + baseName.ToLowerInvariant(), out ownMeta);
                    ownMeta ??= meta;
                    if (string.IsNullOrWhiteSpace(ownPoster) && !string.IsNullOrWhiteSpace(ownMeta?.PosterUrl)) ownPoster = ownMeta!.PosterUrl;
                    if (string.IsNullOrWhiteSpace(ownBackdrop) && !string.IsNullOrWhiteSpace(ownMeta?.BackdropUrl)) ownBackdrop = ownMeta!.BackdropUrl;

                    var newItem = new MediaCatalogItem
                    {
                        Title = TitleOrFolder(CleanTitle(baseName), folderTitle),
                        Category = cat,
                        Genre = InferGenre(fullPathText + "/" + baseName),
                        Region = InferRegion(fullPathText + "/" + baseName),
                        Year = year,
                        Rating = "",
                        SubtitleInfo = string.IsNullOrWhiteSpace(year) ? quality : $"{year} · {quality}",
                        QualityTag = quality,
                        PosterUrl = ownPoster ?? "",
                        BackdropUrl = ownBackdrop ?? "",
                        PlayUrl = v.Url,
                        FolderPath = fullPathText,
                        LastModified = v.Modified,
                        Episodes = new List<MediaEpisodeItem>
                        {
                            new() { Name = CleanTitle(baseName), PlayUrl = v.Url, Season = 1, Episode = 1, SizeBytes = v.Size }
                        }
                    };
                    if (ownMeta != null) ApplyNfoMetadata(newItem, ownMeta); // v74
                    items.Add(newItem);
                }
            }
        }

        // v74: generic folder NFO applies only to series/single-title items
        // (per-file NFO was already applied above); never stamp one movie's
        // metadata onto every card in a flat folder.
        if (folderMeta != null)
        {
            foreach (var item in items.Where(i => i.Episodes != null && i.Episodes.Count > 1))
            {
                var kv = folderMeta.FirstOrDefault(m => !m.Key.Contains('|') &&
                    string.Join("/", new Uri(m.Key).AbsolutePath.Trim('/').Split('/', StringSplitOptions.RemoveEmptyEntries).Select(Uri.UnescapeDataString)) == item.FolderPath);
                if (kv.Value != null) ApplyNfoMetadata(item, kv.Value);
            }
        }
        return items.OrderByDescending(i => i.LastModified).ToList();
    }

    private static int PosterScore(string url)
    {
        var lower = url.ToLowerInvariant();
        return lower.Contains("poster") ? 3 : lower.Contains("cover") ? 2 : lower.Contains("folder") ? 1 : 0;
    }

    // ---------- v60: NFO metadata from mounted resources ----------
    public sealed class NfoMetadata
    {
        public string Title = "";
        public string Overview = "";
        public string Rating = "";
        public string ReleaseDate = "";
        public string Year = "";
        public int DurationMinutes;
        public List<string> Genres = new();
        public string Country = "";
        public List<string> CastNames = new();
        public List<string> CastThumbUrls = new();
        public string PosterUrl = "";
        public string BackdropUrl = "";
    }

    private static void ApplyNfoMetadata(MediaCatalogItem item, NfoMetadata meta)
    {
        if (!string.IsNullOrWhiteSpace(meta.Title)) item.Title = meta.Title.Trim();
        if (!string.IsNullOrWhiteSpace(meta.Overview)) item.Overview = meta.Overview.Trim();
        if (!string.IsNullOrWhiteSpace(meta.Rating)) item.Rating = meta.Rating.Trim();
        if (!string.IsNullOrWhiteSpace(meta.ReleaseDate)) item.ReleaseDate = meta.ReleaseDate.Trim();
        if (!string.IsNullOrWhiteSpace(meta.Year)) item.Year = meta.Year.Trim();
        if (meta.DurationMinutes > 0) item.DurationMinutes = meta.DurationMinutes;
        if (meta.Genres.Count > 0) item.Genre = string.Join(" ", meta.Genres.Take(3));
        if (!string.IsNullOrWhiteSpace(meta.Country)) item.Region = meta.Country.Trim();
        if (meta.CastNames.Count > 0) { item.CastNames = meta.CastNames; item.CastThumbUrls = meta.CastThumbUrls; }
        if (string.IsNullOrWhiteSpace(item.PosterUrl) && !string.IsNullOrWhiteSpace(meta.PosterUrl)) item.PosterUrl = meta.PosterUrl;
        if (string.IsNullOrWhiteSpace(item.BackdropUrl) && !string.IsNullOrWhiteSpace(meta.BackdropUrl)) item.BackdropUrl = meta.BackdropUrl;
    }

    private static async Task<Dictionary<string, NfoMetadata>> FetchFolderNfoMetadataAsync(
        HttpClient http, Dictionary<string, string> folderNfos,
        string? username, string? password, CancellationToken ct)
    {
        var result = new Dictionary<string, NfoMetadata>(StringComparer.OrdinalIgnoreCase);
        if (folderNfos.Count == 0) return result;
        using var gate = new SemaphoreSlim(8);
        await Task.WhenAll(folderNfos.Select(async kv =>
        {
            await gate.WaitAsync(ct);
            try
            {
                using var req = new HttpRequestMessage(HttpMethod.Get, kv.Value);
                if (!string.IsNullOrEmpty(username))
                {
                    var token = Convert.ToBase64String(Encoding.UTF8.GetBytes($"{username}:{password ?? ""}"));
                    req.Headers.Authorization = new AuthenticationHeaderValue("Basic", token);
                }
                using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                timeoutCts.CancelAfter(TimeSpan.FromSeconds(15));
                using var resp = await http.SendAsync(req, timeoutCts.Token);
                if (!resp.IsSuccessStatusCode) return;
                var xml = await resp.Content.ReadAsStringAsync(timeoutCts.Token);
                var meta = ParseNfo(xml, kv.Key.Split('|')[0]); // v74: per-file keys are folder|basename
                if (meta != null) lock (result) result[kv.Key] = meta;
            }
            catch { /* one bad NFO never blocks the library */ }
            finally { gate.Release(); }
        }));
        return result;
    }

    public static NfoMetadata? ParseNfo(string xml, string folderBase)
    {
        try
        {
            var doc = XDocument.Parse(xml);
            var root = doc.Root;
            if (root == null) return null;
            string Val(string name) => root.Descendants().FirstOrDefault(e => e.Name.LocalName == name)?.Value?.Trim() ?? "";
            var meta = new NfoMetadata
            {
                Title = Val("title"),
                Overview = Val("plot") is { Length: > 0 } plot ? plot : Val("outline"),
                ReleaseDate = Val("premiered") is { Length: > 0 } p ? p : Val("releasedate"),
                Year = Val("year"),
                Country = Val("country"),
            };
            if (meta.ReleaseDate.Length > 10) meta.ReleaseDate = meta.ReleaseDate.Substring(0, 10);
            if (string.IsNullOrWhiteSpace(meta.Year) && meta.ReleaseDate.Length >= 4) meta.Year = meta.ReleaseDate.Substring(0, 4);
            // rating: <ratings><rating><value>8.1</value> or plain <rating>8.1</rating>
            var ratingEl = root.Descendants().FirstOrDefault(e => e.Name.LocalName == "rating");
            if (ratingEl != null)
            {
                var valueEl = ratingEl.Elements().FirstOrDefault(e => e.Name.LocalName == "value");
                var raw = (valueEl?.Value ?? ratingEl.Value ?? "").Trim();
                if (double.TryParse(raw, System.Globalization.NumberStyles.Any,
                        System.Globalization.CultureInfo.InvariantCulture, out var rv) && rv > 0)
                    meta.Rating = rv.ToString("0.0", System.Globalization.CultureInfo.InvariantCulture);
            }
            if (int.TryParse(Val("runtime"), out var runtime) && runtime > 0) meta.DurationMinutes = runtime;
            meta.Genres = root.Descendants().Where(e => e.Name.LocalName == "genre")
                .Select(e => e.Value.Trim()).Where(g => g.Length > 0).Distinct().ToList();
            foreach (var actor in root.Descendants().Where(e => e.Name.LocalName == "actor").Take(12))
            {
                var name = actor.Elements().FirstOrDefault(e => e.Name.LocalName == "name")?.Value?.Trim() ?? "";
                if (name.Length == 0) continue;
                var thumb = actor.Elements().FirstOrDefault(e => e.Name.LocalName == "thumb")?.Value?.Trim() ?? "";
                meta.CastNames.Add(name);
                meta.CastThumbUrls.Add(ResolveNfoUrl(thumb, folderBase));
            }
            foreach (var thumb in root.Descendants().Where(e => e.Name.LocalName == "thumb"))
            {
                var aspect = thumb.Attribute("aspect")?.Value ?? "";
                var url = ResolveNfoUrl(thumb.Value.Trim(), folderBase);
                if (url.Length == 0) continue;
                if (aspect.Equals("poster", StringComparison.OrdinalIgnoreCase) && meta.PosterUrl.Length == 0) meta.PosterUrl = url;
                else if (aspect.Equals("fanart", StringComparison.OrdinalIgnoreCase) && meta.BackdropUrl.Length == 0) meta.BackdropUrl = url;
            }
            var fanart = root.Descendants().FirstOrDefault(e => e.Name.LocalName == "fanart");
            if (fanart != null && meta.BackdropUrl.Length == 0)
            {
                var t = fanart.Descendants().FirstOrDefault(e => e.Name.LocalName == "thumb")?.Value?.Trim() ?? "";
                meta.BackdropUrl = ResolveNfoUrl(t, folderBase);
            }
            return meta;
        }
        catch { return null; }
    }

    private static string ResolveNfoUrl(string url, string folderBase)
    {
        if (string.IsNullOrWhiteSpace(url)) return "";
        url = url.Trim();
        if (url.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ||
            url.StartsWith("https://", StringComparison.OrdinalIgnoreCase)) return url;
        try
        {
            if (folderBase.StartsWith("http", StringComparison.OrdinalIgnoreCase))
                return new Uri(new Uri(folderBase.EndsWith("/") ? folderBase : folderBase + "/"), url).AbsoluteUri;
            return Path.GetFullPath(Path.Combine(folderBase, url));
        }
        catch { return url; }
    }

    private static string CleanTitle(string raw)
    {
        var s = Regex.Replace(raw, @"\.(mp4|mkv|avi|mov|ts|m2ts|flv|wmv)$", "", RegexOptions.IgnoreCase);
        s = Regex.Replace(s, @"(2160p|1080p|720p|4K|HDR|HEVC|x265|x264|REMUX|WEB-DL|BluRay|国语|中字|双语).*$", "", RegexOptions.IgnoreCase);
        s = s.Replace('.', ' ').Replace('_', ' ').Trim(' ', '-', '[', ']');
        return string.IsNullOrWhiteSpace(s) ? raw : s;
    }

    // v21: conservative promo markers + junk/01 title fallback + natural
    // episode order, same口径 as Linux LibraryLogic. Markers are phrases
    // that are never a real work title; longer real names are untouched.
    private static readonly string[] PromoMarkers =
    {
        "最新地址", "发布页", "防迷路", "永久地址", "备用地址", "回家地址",
        "推广链接", "广告推广", "免费观看地址", "官网地址",
    };

    private static bool IsPromoName(string name) =>
        PromoMarkers.Any(m => (name ?? "").Contains(m, StringComparison.Ordinal));

    private static bool IsJunkTitle(string title)
    {
        var s = (title ?? "").Trim();
        if (s.Length == 0 || IsPromoName(s)) return true;
        if (s.All(c => char.IsDigit(c) || char.IsPunctuation(c) || char.IsWhiteSpace(c)))
            return true;
        return s is "来自链接分享" or "链接分享" or "电影和电视剧" or "未命名"
            or "无标题" or "unknown" or "untitled" or "video" or "movie";
    }

    /// <summary>01/promo/junk file title falls back to the real parent
    /// folder title; never fabricated metadata.</summary>
    private static string TitleOrFolder(string cleaned, string folderTitle)
    {
        if (!IsJunkTitle(cleaned)) return cleaned;
        var folder = CleanTitle(folderTitle ?? "");
        return IsJunkTitle(folder) ? cleaned : folder;
    }

    /// <summary>Natural (numeric-aware) name comparer: 第2集 before 第10集,
    /// S01E2 before S01E10. Digit runs compare by value.</summary>
    private sealed class NaturalNameComparer : IComparer<string>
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

    private static string? ExtractYear(string text)
    {
        var m = YearRegex.Match(text);
        return m.Success ? m.Groups[1].Value : null;
    }

    private static string InferQuality(string name)
    {
        if (Regex.IsMatch(name, @"2160p|4K|UHD", RegexOptions.IgnoreCase)) return "4K";
        if (Regex.IsMatch(name, @"1080p|REMUX|BluRay", RegexOptions.IgnoreCase)) return "1080P";
        return "";
    }

    private static string InferCategory(string text, bool isSeries)
    {
        if (Regex.IsMatch(text, @"动漫|动画|番剧|Anime", RegexOptions.IgnoreCase)) return "动漫";
        if (Regex.IsMatch(text, @"综艺|真人秀", RegexOptions.IgnoreCase)) return "综艺";
        if (Regex.IsMatch(text, @"纪录片|BBC|探索", RegexOptions.IgnoreCase)) return "纪录片";
        if (Regex.IsMatch(text, @"演唱会|音乐会|Live", RegexOptions.IgnoreCase)) return "演唱会";
        if (isSeries || Regex.IsMatch(text, @"剧集|电视剧|连续剧|国剧|美剧|韩剧|日剧", RegexOptions.IgnoreCase)) return "电视剧";
        return "电影";
    }

    private static string InferGenre(string text)
    {
        if (Regex.IsMatch(text, @"科幻|Sci-Fi", RegexOptions.IgnoreCase)) return "科幻";
        if (Regex.IsMatch(text, @"喜剧|搞笑|哈哈", RegexOptions.IgnoreCase)) return "喜剧";
        if (Regex.IsMatch(text, @"动作|武侠|功夫", RegexOptions.IgnoreCase)) return "动作";
        if (Regex.IsMatch(text, @"悬疑|犯罪|推理", RegexOptions.IgnoreCase)) return "悬疑";
        if (Regex.IsMatch(text, @"爱情|浪漫", RegexOptions.IgnoreCase)) return "爱情";
        if (Regex.IsMatch(text, @"动画|动漫|番剧", RegexOptions.IgnoreCase)) return "动画";
        if (Regex.IsMatch(text, @"战争", RegexOptions.IgnoreCase)) return "战争";
        return "未分类";
    }

    private static string InferRegion(string text)
    {
        if (Regex.IsMatch(text, @"香港|港剧|TVB", RegexOptions.IgnoreCase)) return "中国香港";
        if (Regex.IsMatch(text, @"台湾|台剧", RegexOptions.IgnoreCase)) return "中国台湾";
        if (Regex.IsMatch(text, @"日本|日剧|日漫", RegexOptions.IgnoreCase)) return "日本";
        if (Regex.IsMatch(text, @"韩国|韩剧", RegexOptions.IgnoreCase)) return "韩国";
        if (Regex.IsMatch(text, @"美国|欧美|美剧|好莱坞", RegexOptions.IgnoreCase)) return "欧美";
        return "未分类";
    }

    public static List<MediaCatalogItem> ScanLocalDirectory(string rootDir, int maxVideos = int.MaxValue, Action<int, int, List<MediaCatalogItem>>? onProgress = null, CancellationToken ct = default)
    {
        var folderVideos = new Dictionary<string, List<(string Name, string Url, DateTimeOffset Modified, long Size)>>(StringComparer.OrdinalIgnoreCase);
        var folderPosters = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        var folderBackdrops = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase); // v60
        var folderMeta = new Dictionary<string, NfoMetadata>(StringComparer.OrdinalIgnoreCase); // v60
        var folderImages = new Dictionary<string, List<(string Name, string Url)>>(StringComparer.OrdinalIgnoreCase); // v74
        if (!Directory.Exists(rootDir))
            throw new InvalidOperationException("目录不存在或无权访问，请检查挂载路径（SMB 请确认共享已连接）");

        int count = 0;
        int dirsScanned = 0;
        var dirs = new Queue<(string Path, int Depth)>();
        dirs.Enqueue((rootDir, 0));

        while (dirs.Count > 0 && count < maxVideos && !ct.IsCancellationRequested)
        {
            var (cur, depth) = dirs.Dequeue();
            dirsScanned++;
            try
            {
                foreach (var file in Directory.GetFiles(cur))
                {
                    var name = Path.GetFileName(file);
                    if (name.EndsWith(".nfo", StringComparison.OrdinalIgnoreCase))
                    {
                        var nfoLower = name.ToLowerInvariant();
                        try
                        {
                            var meta = ParseNfo(File.ReadAllText(file), cur);
                            if (meta != null)
                            {
                                // v74: per-file NFO keyed folder|basename
                                folderMeta[cur + "|" + Path.GetFileNameWithoutExtension(name).ToLowerInvariant()] = meta;
                                if (!folderMeta.ContainsKey(cur) || nfoLower is "movie.nfo" or "tvshow.nfo")
                                    folderMeta[cur] = meta;
                            }
                        }
                        catch { }
                    }
                    else if (ImageExtRegex.IsMatch(name))
                    {
                        if (!folderImages.TryGetValue(cur, out var imgList)) { imgList = new(); folderImages[cur] = imgList; }
                        imgList.Add((name, file)); // v74
                        var lower = name.ToLowerInvariant();
                        if (lower.Contains("fanart") || lower.Contains("backdrop"))
                        {
                            if (!folderBackdrops.ContainsKey(cur)) folderBackdrops[cur] = file;
                        }
                        else if (!lower.Contains("actor") && !lower.Contains("thumb"))
                        {
                            int score = lower.Contains("poster") ? 3 : lower.Contains("cover") ? 2 : lower.Contains("folder") ? 1 : 0;
                            if (!folderPosters.TryGetValue(cur, out var existing) || score > PosterScore(existing))
                                folderPosters[cur] = file;
                        }
                    }
                    else if (VideoExtRegex.IsMatch(name))
                    {
                        if (!folderVideos.TryGetValue(cur, out var list))
                        {
                            list = new List<(string, string, DateTimeOffset, long)>();
                            folderVideos[cur] = list;
                        }
                        var fi = new FileInfo(file);
                        list.Add((name, file, fi.LastWriteTimeUtc, fi.Length));
                        count++;
                        if (count >= maxVideos) break;
                    }
                }
                if (depth < 12)
                {
                    foreach (var sub in Directory.GetDirectories(cur))
                        dirs.Enqueue((sub, depth + 1));
                }
            }
            catch { }
            if (onProgress != null && (dirsScanned % 20 == 0 || dirs.Count == 0))
            {
                try { onProgress(dirsScanned, count, BuildLocalItems(folderVideos, folderPosters, folderBackdrops, folderMeta, folderImages)); } catch { }
            }
        }
        ct.ThrowIfCancellationRequested();
        return BuildLocalItems(folderVideos, folderPosters, folderBackdrops, folderMeta, folderImages);
    }

    private static List<MediaCatalogItem> BuildLocalItems(
        Dictionary<string, List<(string Name, string Url, DateTimeOffset Modified, long Size)>> folderVideos,
        Dictionary<string, string> folderPosters,
        Dictionary<string, string>? folderBackdrops = null,
        Dictionary<string, NfoMetadata>? folderMeta = null,
        Dictionary<string, List<(string Name, string Url)>>? folderImages = null)
    {
        var items = new List<MediaCatalogItem>();
        foreach (var kv in folderVideos)
        {
            folderPosters.TryGetValue(kv.Key, out var posterPath);
            string? backdropPath = null;
            folderBackdrops?.TryGetValue(kv.Key, out backdropPath);
            NfoMetadata? meta = null;
            folderMeta?.TryGetValue(kv.Key, out meta);
            if (string.IsNullOrWhiteSpace(posterPath) && !string.IsNullOrWhiteSpace(meta?.PosterUrl)) posterPath = meta!.PosterUrl;
            if (string.IsNullOrWhiteSpace(backdropPath) && !string.IsNullOrWhiteSpace(meta?.BackdropUrl)) backdropPath = meta!.BackdropUrl;
            // v74: generic artwork only for single-title folders (see WebDAV)
            if (kv.Value.Count > 1) { posterPath = null; backdropPath = null; meta = null; }
            List<(string Name, string Url)>? images = null;
            folderImages?.TryGetValue(kv.Key, out images);
            var folderName = Path.GetFileName(kv.Key.TrimEnd('\\', '/'));
            foreach (var v in kv.Value
                .Where(v => !IsPromoName(v.Name))
                .OrderBy(v => v.Name, NaturalNameComparer.Instance))
            {
                var baseName = Path.GetFileNameWithoutExtension(v.Name);
                var year = ExtractYear(baseName) ?? ExtractYear(folderName) ?? "";
                var quality = InferQuality(baseName);
                string? ownPoster = MatchArtwork(images, baseName, backdrop: false) ?? posterPath; // v74
                string? ownBackdrop = MatchArtwork(images, baseName, backdrop: true) ?? backdropPath;
                NfoMetadata? ownMeta = null;
                folderMeta?.TryGetValue(kv.Key + "|" + baseName.ToLowerInvariant(), out ownMeta);
                ownMeta ??= meta;
                if (string.IsNullOrWhiteSpace(ownPoster) && !string.IsNullOrWhiteSpace(ownMeta?.PosterUrl)) ownPoster = ownMeta!.PosterUrl;
                if (string.IsNullOrWhiteSpace(ownBackdrop) && !string.IsNullOrWhiteSpace(ownMeta?.BackdropUrl)) ownBackdrop = ownMeta!.BackdropUrl;
                var newItem = new MediaCatalogItem
                {
                    Title = TitleOrFolder(CleanTitle(baseName), folderName),
                    Category = InferCategory(kv.Key + "/" + baseName, SeasonEpRegex.IsMatch(baseName)),
                    Genre = InferGenre(kv.Key + "/" + baseName),
                    Region = InferRegion(kv.Key + "/" + baseName),
                    Year = year,
                    Rating = "",
                    SubtitleInfo = string.IsNullOrWhiteSpace(year) ? quality : $"{year} · {quality}",
                    QualityTag = quality,
                    PosterUrl = ownPoster ?? "",
                    PosterLocalPath = ownPoster != null && File.Exists(ownPoster) ? ownPoster : null,
                    BackdropUrl = ownBackdrop ?? "",
                    BackdropLocalPath = ownBackdrop != null && File.Exists(ownBackdrop) ? ownBackdrop : null,
                    PlayUrl = v.Url,
                    FolderPath = kv.Key,
                    LastModified = v.Modified
                };
                if (ownMeta != null) ApplyNfoMetadata(newItem, ownMeta); // v74
                items.Add(newItem);
            }
        }
        return items.OrderByDescending(i => i.LastModified).ToList();
    }

    public static async Task<string?> DownloadPosterToCacheAsync(HttpClient http, string posterUrl, string? username, string? password, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(posterUrl)) return null;
        if (!posterUrl.StartsWith("http://", StringComparison.OrdinalIgnoreCase) && !posterUrl.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
            return File.Exists(posterUrl) ? posterUrl : null;

        try
        {
            // v35: poster cache lives in LocalAppData (same root as settings),
            // Temp can be wiped by the OS and forced a full re-download.
            var cacheDir = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "BuluskyTV", "PosterCache");
            Directory.CreateDirectory(cacheDir);
            var hash = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(Encoding.UTF8.GetBytes(posterUrl))).Substring(0, 16);
            var ext = Path.GetExtension(new Uri(posterUrl).AbsolutePath);
            if (string.IsNullOrWhiteSpace(ext) || ext.Length > 5) ext = ".jpg";
            var localFile = Path.Combine(cacheDir, hash + ext);
            if (File.Exists(localFile) && new FileInfo(localFile).Length >= 1024) return localFile;
            if (File.Exists(localFile)) { try { File.Delete(localFile); } catch { } } // v58: drop corrupt cache
            // v35: old Temp cache is still readable, no forced migration.
            var oldTempFile = Path.Combine(Path.GetTempPath(), "BuluskyTV_Posters", hash + ext);
            if (File.Exists(oldTempFile) && new FileInfo(oldTempFile).Length > 0) return oldTempFile;

            // v58: never send credentials in the URL; use the Authorization
            // header with mount credentials (or URL userinfo as fallback).
            var posterUri = new Uri(posterUrl);
            string? user = username, pass = password;
            if (string.IsNullOrEmpty(user) && !string.IsNullOrEmpty(posterUri.UserInfo))
            {
                var ui = posterUri.UserInfo.Split(new[] { ':' }, 2);
                user = Uri.UnescapeDataString(ui[0]);
                pass = ui.Length > 1 ? Uri.UnescapeDataString(ui[1]) : "";
            }
            var cleanUrl = new UriBuilder(posterUri) { UserName = "", Password = "" }.Uri;
            using var req = new HttpRequestMessage(HttpMethod.Get, cleanUrl);
            if (!string.IsNullOrEmpty(user))
            {
                var token = Convert.ToBase64String(Encoding.UTF8.GetBytes($"{user}:{pass ?? ""}"));
                req.Headers.Authorization = new AuthenticationHeaderValue("Basic", token);
            }
            using var resp = await http.SendAsync(req, ct);
            if (!resp.IsSuccessStatusCode) return null;
            var bytes = await resp.Content.ReadAsByteArrayAsync(ct);
            if (bytes.Length < 1024) return null; // error page / placeholder, not a poster
            var tmpFile = localFile + ".tmp";
            await File.WriteAllBytesAsync(tmpFile, bytes, ct);
            File.Move(tmpFile, localFile, true);
            return localFile;
        }
        catch
        {
            return null;
        }
    }
}


