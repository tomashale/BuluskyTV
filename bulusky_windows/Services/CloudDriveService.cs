using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Xml.Linq;

namespace BuluskyTV.Windows.Services;

// 网盘 / 媒体服务器挂载（v15）。分级真落地，禁止假入口：
//  A 级 Emby/Jellyfin：账号密码真登录官方 API，拉媒体库/条目/海报，static 直链播放。
//  B 级 阿里云盘/123云盘/百度网盘：用户自备 RefreshToken/AccessToken 粘贴，真调官方 API 列目录/取直链。
//  C 级 115/光鸭/天翼/移动/联通/绿联/极空间/飞牛：无公开第三方 API，不假装扫码登录；
//       Cookie/Token + 用户自备自定义 API 地址通用连接器（AList/OpenList API、通用 JSON REST、WebDAV 三协议自动探测），真请求列目录。
// Token/密码落盘前由 SecretProtector 用 Windows DPAPI（当前用户）加密，见 MainWindow.SaveSettingsToDisk。
public sealed class CloudMountOptions
{
    public string Type { get; set; } = "";
    public string Url { get; set; } = "";        // 服务器地址 / 自定义 API 地址（官方网盘可空）
    public string Username { get; set; } = "";
    public string Password { get; set; } = "";
    public string Token { get; set; } = "";      // RefreshToken / AccessToken / Cookie（内存中为明文，落盘加密）
    public string RootPath { get; set; } = "";   // 根目录路径（通用连接器/百度）或根文件夹标识
    public string Extra { get; set; } = "";      // driveId / userId / 已探测协议等非敏感标识
    public bool VerifyCert { get; set; } = true; // v20: 绿联自签证书可关；默认校验，旧存档无字段按 true
    public string AccountName { get; set; } = ""; // v16 登录后回填账号名，供本地档案昵称（显示脱敏）
    public string AvatarUrl { get; set; } = "";   // v16 网盘头像地址，无则档案用首字母
}

public sealed class CloudEntry
{
    public string Name { get; set; } = "";
    public string Id { get; set; } = "";         // 文件夹/文件标识：id 或完整路径（按服务商）
    public bool IsDirectory { get; set; }
    public long SizeBytes { get; set; }
    public DateTimeOffset Modified { get; set; } = DateTimeOffset.MinValue;
    public string PosterUrl { get; set; } = "";
    public string DirectPlayUrl { get; set; } = "";
}

public sealed class CloudTestResult
{
    public int EntryCount { get; set; }
    public int VideoCount { get; set; }
    public string Message { get; set; } = "";
    public string AccountName { get; set; } = "";
    public string AvatarUrl { get; set; } = "";
}

public static class SecretProtector
{
    private const string Prefix = "dpapi:";
    private static readonly byte[] Entropy = Encoding.UTF8.GetBytes("BuluskyTV-mount-secret-v1");

    [StructLayout(LayoutKind.Sequential)]
    private struct DataBlob
    {
        public int cbData;
        public IntPtr pbData;
    }

    [DllImport("crypt32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern bool CryptProtectData(ref DataBlob pDataIn, string? szDataDescr, ref DataBlob pOptionalEntropy,
        IntPtr pvReserved, IntPtr pPromptStruct, int dwFlags, ref DataBlob pDataOut);

    [DllImport("crypt32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern bool CryptUnprotectData(ref DataBlob pDataIn, IntPtr ppszDataDescr, ref DataBlob pOptionalEntropy,
        IntPtr pvReserved, IntPtr pPromptStruct, int dwFlags, ref DataBlob pDataOut);

    [DllImport("kernel32.dll")]
    private static extern IntPtr LocalFree(IntPtr hMem);

    private static DataBlob ToBlob(byte[] bytes)
    {
        var blob = new DataBlob { cbData = bytes.Length, pbData = Marshal.AllocHGlobal(Math.Max(1, bytes.Length)) };
        if (bytes.Length > 0) Marshal.Copy(bytes, 0, blob.pbData, bytes.Length);
        return blob;
    }

    private static byte[] FromBlob(DataBlob blob)
    {
        if (blob.cbData <= 0 || blob.pbData == IntPtr.Zero) return Array.Empty<byte>();
        var bytes = new byte[blob.cbData];
        Marshal.Copy(blob.pbData, bytes, 0, blob.cbData);
        return bytes;
    }

    // 当前 Windows 用户 DPAPI 加密；已加密/空值原样返回。失败时抛错，绝不静默明文落盘。
    public static string Protect(string? plain)
    {
        if (string.IsNullOrEmpty(plain) || plain.StartsWith(Prefix, StringComparison.Ordinal)) return plain ?? "";
        var input = ToBlob(Encoding.UTF8.GetBytes(plain));
        var entropy = ToBlob(Entropy);
        var output = new DataBlob();
        try
        {
            if (!CryptProtectData(ref input, "BuluskyTV", ref entropy, IntPtr.Zero, IntPtr.Zero, 0, ref output))
                throw new InvalidOperationException("本地加密失败，未保存凭据");
            return Prefix + Convert.ToBase64String(FromBlob(output));
        }
        finally
        {
            if (input.pbData != IntPtr.Zero) Marshal.FreeHGlobal(input.pbData);
            if (entropy.pbData != IntPtr.Zero) Marshal.FreeHGlobal(entropy.pbData);
            if (output.pbData != IntPtr.Zero) LocalFree(output.pbData);
        }
    }

    public static string Unprotect(string? stored)
    {
        if (string.IsNullOrEmpty(stored) || !stored.StartsWith(Prefix, StringComparison.Ordinal)) return stored ?? "";
        byte[] cipher;
        try { cipher = Convert.FromBase64String(stored.Substring(Prefix.Length)); }
        catch { return ""; }
        var input = ToBlob(cipher);
        var entropy = ToBlob(Entropy);
        var output = new DataBlob();
        try
        {
            if (!CryptUnprotectData(ref input, IntPtr.Zero, ref entropy, IntPtr.Zero, IntPtr.Zero, 0, ref output))
                return ""; // 换了 Windows 用户/机器时解不开，明确返回空让用户重填，不假装还在
            return Encoding.UTF8.GetString(FromBlob(output));
        }
        finally
        {
            if (input.pbData != IntPtr.Zero) Marshal.FreeHGlobal(input.pbData);
            if (entropy.pbData != IntPtr.Zero) Marshal.FreeHGlobal(entropy.pbData);
            if (output.pbData != IntPtr.Zero) LocalFree(output.pbData);
        }
    }
}

public static class CloudDriveService
{
    public static readonly string[] MediaServerTypes = { "Emby", "Jellyfin" };
    public static readonly string[] OfficialTokenTypes = { "阿里云盘", "123云盘", "百度网盘" };
    public static readonly string[] GenericTypes =
        { "115网盘", "光鸭云盘", "天翼云盘", "中国移动云盘", "联通云盘", "绿联云", "极空间影视", "飞牛影视" };
    public static readonly string[] AllCloudTypes =
        MediaServerTypes.Concat(OfficialTokenTypes).Concat(GenericTypes).ToArray();

    public static bool IsCloudType(string? type) =>
        !string.IsNullOrEmpty(type) && AllCloudTypes.Contains(type, StringComparer.OrdinalIgnoreCase);

    public static bool IsGenericType(string? type) =>
        !string.IsNullOrEmpty(type) && GenericTypes.Contains(type, StringComparer.OrdinalIgnoreCase);

    private static readonly Regex VideoExtRegex = new(
        @"\.(mp4|mkv|avi|mov|ts|m2ts|flv|wmv|webm|rmvb|iso|strm|m4v|mpg|mpeg|3gp|f4v|vob)$",
        RegexOptions.IgnoreCase | RegexOptions.Compiled);

    public static bool IsVideoName(string name) => VideoExtRegex.IsMatch(name ?? "");

    // 短期 AccessToken 缓存（内存，不落盘）：key=服务商+凭据指纹
    private static readonly ConcurrentDictionary<string, (string Token, DateTimeOffset Expires, string Extra)> TokenCache = new();

    private static string Fingerprint(string s)
    {
        var hash = System.Security.Cryptography.SHA256.HashData(Encoding.UTF8.GetBytes(s ?? ""));
        return Convert.ToHexString(hash).Substring(0, 16);
    }

    // v20: only a mount whose user explicitly disabled certificate
    // verification (e.g. UGREEN self-signed) uses this client; the shared
    // default client and every other mount keep full TLS validation.
    private static readonly Lazy<HttpClient> InsecureHttp = new(() => new HttpClient(
        new HttpClientHandler
        {
            ServerCertificateCustomValidationCallback = (_, _, _, _) => true
        })
    { Timeout = TimeSpan.FromSeconds(60) });

    private static HttpClient HttpFor(HttpClient http, CloudMountOptions opt) =>
        opt.VerifyCert ? http : InsecureHttp.Value;

    // ---------- 对外入口 ----------

    public static async Task<CloudTestResult> TestAsync(HttpClient http, CloudMountOptions opt, CancellationToken ct = default)
    {
        http = HttpFor(http, opt); // v20 per-mount cert policy
        var entries = await ListAsync(http, opt, "", ct);
        int videos = entries.Count(e => !e.IsDirectory && IsVideoName(e.Name));
        return new CloudTestResult
        {
            EntryCount = entries.Count,
            VideoCount = videos,
            AccountName = opt.AccountName,
            AvatarUrl = opt.AvatarUrl,
            Message = entries.Count == 0
                ? "连接成功，但根目录为空；请确认资源所在目录或在路径框填写子目录后重新挂载"
                : $"连接成功，根目录 {entries.Count} 项（其中视频 {videos} 个）"
        };
    }

    // 递归扫描为海报墙条目；Emby/Jellyfin 直接用条目接口，其余 BFS 列目录。
    public static async Task<List<MediaCatalogItem>> ScanAsync(
        HttpClient http, CloudMountOptions opt, string sourceLabel, CancellationToken ct = default,
        Action<int, int, List<MediaCatalogItem>>? onProgress = null)
    {
        http = HttpFor(http, opt); // v20 per-mount cert policy
        if (MediaServerTypes.Contains(opt.Type, StringComparer.OrdinalIgnoreCase))
        {
            var serverItems = await ScanMediaServerAsync(http, opt, sourceLabel, ct);
            try { onProgress?.Invoke(1, serverItems.Count, serverItems); } catch { }
            return serverItems;
        }

        var items = new List<MediaCatalogItem>();
        var visited = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var queue = new Queue<(string ParentId, string FolderPath, int Depth)>();
        queue.Enqueue(("", "", 0));
        visited.Add("");
        string? folderPoster = null;
        int dirsScanned = 0;

        while (queue.Count > 0 && !ct.IsCancellationRequested)
        {
            var (parentId, folderPath, depth) = queue.Dequeue();
            List<CloudEntry> entries;
            try { entries = await ListAsync(http, opt, parentId, ct); }
            catch
            {
                if (depth == 0) throw; // 根目录失败必须上报，不假装空库
                continue;              // 子目录失败不阻断整体
            }
            folderPoster = entries.FirstOrDefault(e => !e.IsDirectory &&
                Regex.IsMatch(e.Name, @"^(poster|cover|folder)\.(jpg|jpeg|png|webp)$", RegexOptions.IgnoreCase) &&
                (e.DirectPlayUrl.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ||
                 e.DirectPlayUrl.StartsWith("https://", StringComparison.OrdinalIgnoreCase)))?.DirectPlayUrl;

            foreach (var e in entries)
            {
                if (e.IsDirectory)
                {
                    if (depth < 8 && visited.Add(e.Id))
                        queue.Enqueue((e.Id, string.IsNullOrEmpty(folderPath) ? e.Name : folderPath + "/" + e.Name, depth + 1));
                    continue;
                }
                if (!IsVideoName(e.Name)) continue;
                var baseName = Path.GetFileNameWithoutExtension(e.Name);
                var yearMatch = Regex.Match(baseName, @"\b(19\d{2}|20[0-2]\d)\b");
                var year = yearMatch.Success ? yearMatch.Groups[1].Value : "";
                var quality = Regex.IsMatch(baseName, @"2160p|4K|UHD", RegexOptions.IgnoreCase) ? "4K"
                    : Regex.IsMatch(baseName, @"1080p|REMUX|BluRay", RegexOptions.IgnoreCase) ? "1080P" : "";
                items.Add(new MediaCatalogItem
                {
                    Title = CleanTitle(baseName),
                    Category = InferCategory(folderPath + "/" + baseName),
                    Genre = "未分类",
                    Region = "未分类",
                    Year = year,
                    Rating = "",
                    SubtitleInfo = string.IsNullOrEmpty(year) ? quality : $"{year} · {quality}",
                    QualityTag = quality,
                    PosterUrl = !string.IsNullOrEmpty(e.PosterUrl) ? e.PosterUrl : (folderPoster ?? ""),
                    PlayUrl = (e.DirectPlayUrl ?? "").StartsWith("http", StringComparison.OrdinalIgnoreCase) ? e.DirectPlayUrl : "",
                    FolderPath = folderPath,
                    LastModified = e.Modified == DateTimeOffset.MinValue ? DateTimeOffset.UtcNow : e.Modified,
                    SourceName = sourceLabel,
                    SourceType = opt.Type,
                    RemoteFileId = opt.Type == "115网盘" && !string.IsNullOrEmpty(e.DirectPlayUrl) ? e.DirectPlayUrl : e.Id,
                    Episodes = new List<MediaEpisodeItem>
                    {
                        new() { Name = CleanTitle(baseName), PlayUrl = (e.DirectPlayUrl ?? "").StartsWith("http", StringComparison.OrdinalIgnoreCase) ? e.DirectPlayUrl : "", Season = 1, Episode = 1, SizeBytes = e.SizeBytes }
                    }
                });
            }
            dirsScanned++;
            // v25: 增量上墙——每扫完一个目录就回调当前快照
            try { onProgress?.Invoke(dirsScanned, items.Count, items.ToList()); } catch { }
        }
        ct.ThrowIfCancellationRequested();
        return items.OrderByDescending(i => i.LastModified).ToList();
    }

    public static async Task<List<CloudEntry>> ListAsync(
        HttpClient http, CloudMountOptions opt, string parentId, CancellationToken ct = default)
    {
        http = HttpFor(http, opt); // v20 per-mount cert policy
        return opt.Type switch
        {
            "Emby" or "Jellyfin" => await ListMediaServerAsync(http, opt, parentId, ct),
            "阿里云盘" => await ListAliyunAsync(http, opt, parentId, ct),
            "123云盘" => await List123Async(http, opt, parentId, ct),
            "百度网盘" => await ListBaiduAsync(http, opt, parentId, ct),
            "115网盘" when string.IsNullOrWhiteSpace(opt.Url) => await List115CookieAsync(http, opt, parentId, ct),
            _ when IsGenericType(opt.Type) => await ListGenericAsync(http, opt, parentId, ct),
            _ => throw new InvalidOperationException($"不支持的挂载类型：{opt.Type}")
        };
    }

    // 播放前取直链（直链多为短时有效，不能在扫描时写死）
    public static async Task<string> ResolvePlayUrlAsync(
        HttpClient http, CloudMountOptions opt, string fileId, string existingDirectUrl, CancellationToken ct = default)
    {
        http = HttpFor(http, opt); // v20 per-mount cert policy
        if (!string.IsNullOrWhiteSpace(existingDirectUrl) &&
            (existingDirectUrl.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ||
             existingDirectUrl.StartsWith("https://", StringComparison.OrdinalIgnoreCase)))
        {
            // Emby/Jellyfin static 直链与通用 WebDAV/JSON 直链可直接播；官方网盘直链会过期，需重新取
            if (MediaServerTypes.Contains(opt.Type, StringComparer.OrdinalIgnoreCase) || IsGenericType(opt.Type))
                return existingDirectUrl;
        }
        return opt.Type switch
        {
            "Emby" or "Jellyfin" => await MediaServerStreamUrlAsync(http, opt, fileId, ct),
            "阿里云盘" => await AliyunDownloadUrlAsync(http, opt, fileId, ct),
            "123云盘" => await Download123UrlAsync(http, opt, fileId, ct),
            "百度网盘" => await BaiduDownloadUrlAsync(http, opt, fileId, ct),
            "115网盘" when string.IsNullOrWhiteSpace(opt.Url) => await Download115UrlAsync(http, opt,
                string.IsNullOrWhiteSpace(existingDirectUrl) ? fileId : existingDirectUrl, ct),
            _ when IsGenericType(opt.Type) => await GenericDownloadUrlAsync(http, opt, fileId, ct),
            _ => existingDirectUrl ?? ""
        };
    }

    // ---------- Emby / Jellyfin ----------

    private static string NormalizeServerUrl(string raw, string typeName)
    {
        var s = (raw ?? "").Trim().TrimEnd('/');
        if (string.IsNullOrEmpty(s)) throw new InvalidOperationException($"请填写 {typeName} 服务器地址，如 http://192.168.1.10:8096");
        if (!s.StartsWith("http://", StringComparison.OrdinalIgnoreCase) &&
            !s.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
            s = "http://" + s;
        if (!Uri.TryCreate(s, UriKind.Absolute, out var uri) || string.IsNullOrEmpty(uri.Host))
            throw new InvalidOperationException($"{typeName} 服务器地址格式不正确，请检查协议、域名/IP 与端口");
        return s;
    }

    private static void AddMediaServerAuth(HttpRequestMessage req, string? token)
    {
        var auth = "MediaBrowser Client=\"Bulusky\", Device=\"Windows\", DeviceId=\"bulusky-windows\", Version=\"2.6.0\"";
        if (!string.IsNullOrEmpty(token)) auth += $", Token=\"{token}\"";
        req.Headers.TryAddWithoutValidation("X-Emby-Authorization", auth);
        req.Headers.TryAddWithoutValidation("Authorization", auth);
        if (!string.IsNullOrEmpty(token))
        {
            req.Headers.TryAddWithoutValidation("X-Emby-Token", token);
            req.Headers.TryAddWithoutValidation("X-MediaBrowser-Token", token);
        }
    }

    private static async Task<(string Server, string Token, string UserId)> EnsureMediaServerSessionAsync(
        HttpClient http, CloudMountOptions opt, CancellationToken ct)
    {
        var server = NormalizeServerUrl(opt.Url, opt.Type);
        var cacheKey = opt.Type + ":" + Fingerprint(server + "|" + opt.Username);
        if (TokenCache.TryGetValue(cacheKey, out var cached) && cached.Expires > DateTimeOffset.UtcNow)
            return (server, cached.Token, cached.Extra);
        if (!string.IsNullOrWhiteSpace(opt.Token) && !string.IsNullOrWhiteSpace(opt.Extra))
        {
            TokenCache[cacheKey] = (opt.Token, DateTimeOffset.UtcNow.AddHours(6), opt.Extra);
            if (string.IsNullOrWhiteSpace(opt.AccountName)) opt.AccountName = opt.Username;
            return (server, opt.Token, opt.Extra);
        }
        if (string.IsNullOrWhiteSpace(opt.Username))
            throw new InvalidOperationException($"请填写 {opt.Type} 账号与密码（真登录服务器，不使用假入口）");

        using var req = new HttpRequestMessage(HttpMethod.Post, server + "/Users/AuthenticateByName");
        AddMediaServerAuth(req, null);
        req.Content = JsonContent(new Dictionary<string, string>
        {
            ["Username"] = opt.Username,
            ["Pw"] = opt.Password ?? ""
        });
        using var resp = await SendCheckedAsync(http, req, $"{opt.Type} 登录", ct);
        using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
        var root = doc.RootElement;
        var token = GetStr(root, "AccessToken");
        var userId = root.TryGetProperty("User", out var user) ? GetStr(user, "Id") : "";
        if (string.IsNullOrEmpty(token) || string.IsNullOrEmpty(userId))
            throw new InvalidOperationException($"{opt.Type} 登录返回缺少令牌，请确认服务器版本与账号密码");
        opt.Token = token;   // 回写给调用方加密落盘，下次免登录
        opt.Extra = userId;
        if (root.TryGetProperty("User", out var userInfo))
        {
            string userName = GetStr(userInfo, "Name");
            if (!string.IsNullOrEmpty(userName)) opt.AccountName = userName;
            string imageTag = GetStr(userInfo, "PrimaryImageTag");
            if (!string.IsNullOrEmpty(imageTag))
                opt.AvatarUrl = $"{server}/Users/{userId}/Images/Primary?tag={Uri.EscapeDataString(imageTag)}&quality=90";
        }
        if (string.IsNullOrWhiteSpace(opt.AccountName)) opt.AccountName = opt.Username;
        TokenCache[cacheKey] = (token, DateTimeOffset.UtcNow.AddHours(6), userId);
        return (server, token, userId);
    }

    private static async Task<List<CloudEntry>> ListMediaServerAsync(
        HttpClient http, CloudMountOptions opt, string parentId, CancellationToken ct)
    {
        var (server, token, userId) = await EnsureMediaServerSessionAsync(http, opt, ct);
        var result = new List<CloudEntry>();
        if (string.IsNullOrEmpty(parentId))
        {
            using var req = new HttpRequestMessage(HttpMethod.Get, $"{server}/Users/{userId}/Views");
            AddMediaServerAuth(req, token);
            using var resp = await SendCheckedAsync(http, req, $"{opt.Type} 读取媒体库", ct);
            using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
            foreach (var item in GetArray(doc.RootElement, "Items"))
            {
                result.Add(new CloudEntry
                {
                    Name = GetStr(item, "Name"),
                    Id = GetStr(item, "Id"),
                    IsDirectory = true,
                    PosterUrl = MediaServerPosterUrl(server, GetStr(item, "Id"), token)
                });
            }
            return result;
        }
        var items = await MediaServerItemsAsync(http, opt, parentId, ct);
        foreach (var item in items)
        {
            var isFolder = GetBool(item, "IsFolder") ||
                           string.Equals(GetStr(item, "Type"), "Folder", StringComparison.OrdinalIgnoreCase) ||
                           string.Equals(GetStr(item, "Type"), "CollectionFolder", StringComparison.OrdinalIgnoreCase) ||
                           string.Equals(GetStr(item, "Type"), "Series", StringComparison.OrdinalIgnoreCase) ||
                           string.Equals(GetStr(item, "Type"), "Season", StringComparison.OrdinalIgnoreCase);
            var name = GetStr(item, "Name");
            result.Add(new CloudEntry
            {
                Name = isFolder ? name : name + GuessVideoExtension(item),
                Id = GetStr(item, "Id"),
                IsDirectory = isFolder,
                PosterUrl = MediaServerPosterUrl(server, GetStr(item, "Id"), token),
                DirectPlayUrl = isFolder ? "" : MediaServerStreamUrl(server, GetStr(item, "Id"), token)
            });
        }
        return result;
    }

    private static string GuessVideoExtension(JsonElement item)
    {
        var path = GetStr(item, "Path");
        var ext = Path.GetExtension(path ?? "");
        return IsVideoName("x" + ext) ? ext : ".mkv";
    }

    private static string MediaServerPosterUrl(string server, string itemId, string token) =>
        string.IsNullOrEmpty(itemId) ? "" : $"{server}/Items/{itemId}/Images/Primary?maxWidth=420&quality=90&api_key={Uri.EscapeDataString(token)}";

    private static string MediaServerStreamUrl(string server, string itemId, string token) =>
        $"{server}/Videos/{itemId}/stream?static=true&api_key={Uri.EscapeDataString(token)}";

    private static async Task<string> MediaServerStreamUrlAsync(
        HttpClient http, CloudMountOptions opt, string itemId, CancellationToken ct)
    {
        var (server, token, _) = await EnsureMediaServerSessionAsync(http, opt, ct);
        return MediaServerStreamUrl(server, itemId, token);
    }

    private static async Task<List<JsonElement>> MediaServerItemsAsync(
        HttpClient http, CloudMountOptions opt, string? parentId, CancellationToken ct)
    {
        var (server, token, userId) = await EnsureMediaServerSessionAsync(http, opt, ct);
        var all = new List<JsonElement>();
        const int pageSize = 200;
        for (int start = 0; ; start += pageSize)
        {
            var url = $"{server}/Users/{userId}/Items?Recursive=true" +
                      "&IncludeItemTypes=Movie,Episode,Video" +
                      "&Fields=Overview,ProductionYear,Genres,CommunityRating,Path,SeriesName,ParentIndexNumber,IndexNumber" +
                      $"&StartIndex={start}&Limit={pageSize}";
            if (!string.IsNullOrEmpty(parentId)) url += "&ParentId=" + Uri.EscapeDataString(parentId);
            using var req = new HttpRequestMessage(HttpMethod.Get, url);
            AddMediaServerAuth(req, token);
            using var resp = await SendCheckedAsync(http, req, $"{opt.Type} 读取条目", ct);
            using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
            var page = GetArray(doc.RootElement, "Items").Select(e => e.Clone()).ToList();
            all.AddRange(page);
            int total = (int)GetLong(doc.RootElement, "TotalRecordCount");
            if (page.Count < pageSize || (total > 0 && all.Count >= total)) break;
        }
        return all;
    }

    private static async Task<List<MediaCatalogItem>> ScanMediaServerAsync(
        HttpClient http, CloudMountOptions opt, string sourceLabel, CancellationToken ct)
    {
        var (server, token, _) = await EnsureMediaServerSessionAsync(http, opt, ct);
        var rawItems = await MediaServerItemsAsync(http, opt, null, ct);
        var items = new List<MediaCatalogItem>();
        foreach (var item in rawItems)
        {
            var id = GetStr(item, "Id");
            var name = GetStr(item, "Name");
            if (string.IsNullOrEmpty(id) || string.IsNullOrEmpty(name)) continue;
            var type = GetStr(item, "Type");
            var series = GetStr(item, "SeriesName");
            var year = GetLong(item, "ProductionYear");
            var rating = GetDouble(item, "CommunityRating");
            var genres = GetArray(item, "Genres").Select(g => g.ValueKind == JsonValueKind.String ? g.GetString() ?? "" : "").Where(s => s.Length > 0).ToList();
            var title = type.Equals("Episode", StringComparison.OrdinalIgnoreCase) && !string.IsNullOrEmpty(series)
                ? $"{series} {name}" : name;
            var season = GetLong(item, "ParentIndexNumber");
            var episode = GetLong(item, "IndexNumber");
            var subtitle = type.Equals("Episode", StringComparison.OrdinalIgnoreCase)
                ? $"S{season:00}E{episode:00}" + (year > 0 ? $" · {year}" : "")
                : (year > 0 ? year.ToString() : "");
            items.Add(new MediaCatalogItem
            {
                Title = title,
                Category = type.Equals("Episode", StringComparison.OrdinalIgnoreCase) ? "电视剧" : "电影",
                Genre = genres.FirstOrDefault() ?? "未分类",
                Region = "未分类",
                Year = year > 0 ? year.ToString() : "",
                Rating = rating > 0 ? rating.ToString("0.0") : "", // 服务器真实评分，无则不显示
                SubtitleInfo = subtitle,
                QualityTag = "",
                PosterUrl = MediaServerPosterUrl(server, id, token),
                PlayUrl = MediaServerStreamUrl(server, id, token),
                FolderPath = series ?? "",
                LastModified = DateTimeOffset.UtcNow,
                SourceName = sourceLabel,
                SourceType = opt.Type,
                RemoteFileId = id,
                Episodes = new List<MediaEpisodeItem>
                {
                    new() { Name = title, PlayUrl = MediaServerStreamUrl(server, id, token),
                            Season = season > 0 ? (int)season : 1, Episode = episode > 0 ? (int)episode : 1 }
                }
            });
        }
        return items;
    }

    // ---------- 阿里云盘 ----------

    private static async Task<(string AccessToken, string DriveId)> EnsureAliyunAsync(
        HttpClient http, CloudMountOptions opt, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(opt.Token))
            throw new InvalidOperationException("请粘贴阿里云盘 RefreshToken（获取方式见 CLOUD-DRIVES.txt），本软件不提供假扫码登录");
        var cacheKey = "aliyun:" + Fingerprint(opt.Token);
        if (TokenCache.TryGetValue(cacheKey, out var cached) && cached.Expires > DateTimeOffset.UtcNow)
            return (cached.Token, cached.Extra);

        using var req = new HttpRequestMessage(HttpMethod.Post, "https://auth.aliyundrive.com/v2/account/token");
        req.Content = JsonContent(new Dictionary<string, string>
        {
            ["grant_type"] = "refresh_token",
            ["refresh_token"] = opt.Token.Trim()
        });
        using var resp = await SendCheckedAsync(http, req, "阿里云盘 RefreshToken 换取 AccessToken", ct);
        using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
        var root = doc.RootElement;
        var access = GetStr(root, "access_token");
        var driveId = GetStr(root, "default_drive_id");
        if (string.IsNullOrEmpty(driveId)) driveId = GetStr(root, "resource_drive_id");
        if (string.IsNullOrEmpty(access))
            throw new InvalidOperationException("阿里云盘授权失败：RefreshToken 可能已过期或被重置，请重新获取后粘贴");
        var newRefresh = GetStr(root, "refresh_token");
        if (!string.IsNullOrEmpty(newRefresh)) opt.Token = newRefresh; // 轮换回写，加密落盘
        string nick = GetStr(root, "nick_name");
        if (string.IsNullOrEmpty(nick)) nick = GetStr(root, "user_name");
        if (!string.IsNullOrEmpty(nick)) opt.AccountName = nick;
        string avatar = GetStr(root, "avatar");
        if (!string.IsNullOrEmpty(avatar)) opt.AvatarUrl = avatar;
        if (!string.IsNullOrEmpty(driveId)) opt.Extra = driveId;
        int expiresIn = (int)GetLong(root, "expires_in");
        TokenCache[cacheKey] = (access, DateTimeOffset.UtcNow.AddSeconds(expiresIn > 120 ? expiresIn - 60 : 1500), driveId);
        return (access, driveId);
    }

    private static async Task<List<CloudEntry>> ListAliyunAsync(
        HttpClient http, CloudMountOptions opt, string parentId, CancellationToken ct)
    {
        var (access, driveId) = await EnsureAliyunAsync(http, opt, ct);
        var result = new List<CloudEntry>();
        string marker = "";
        do
        {
            using var req = new HttpRequestMessage(HttpMethod.Post, "https://api.aliyundrive.com/adrive/v3/file/list");
            req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", access);
            req.Content = JsonContent(new Dictionary<string, object>
            {
                ["drive_id"] = driveId,
                ["parent_file_id"] = string.IsNullOrEmpty(parentId) ? "root" : parentId,
                ["limit"] = 100,
                ["order_by"] = "name",
                ["order_direction"] = "ASC",
                ["marker"] = marker
            });
            using var resp = await SendCheckedAsync(http, req, "阿里云盘列目录", ct);
            using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
            foreach (var item in GetArray(doc.RootElement, "items"))
            {
                result.Add(new CloudEntry
                {
                    Name = GetStr(item, "name"),
                    Id = GetStr(item, "file_id"),
                    IsDirectory = string.Equals(GetStr(item, "type"), "folder", StringComparison.OrdinalIgnoreCase),
                    SizeBytes = GetLong(item, "size"),
                    Modified = ParseTime(GetStr(item, "updated_at")),
                    PosterUrl = GetStr(item, "thumbnail")
                });
            }
            marker = GetStr(doc.RootElement, "next_marker");
        } while (!string.IsNullOrEmpty(marker));
        return result;
    }

    private static async Task<string> AliyunDownloadUrlAsync(
        HttpClient http, CloudMountOptions opt, string fileId, CancellationToken ct)
    {
        var (access, driveId) = await EnsureAliyunAsync(http, opt, ct);
        foreach (var endpoint in new[]
                 {
                     "https://api.aliyundrive.com/v2/file/get_download_url",
                     "https://api.aliyundrive.com/adrive/v3/file/get_download_url"
                 })
        {
            try
            {
                using var req = new HttpRequestMessage(HttpMethod.Post, endpoint);
                req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", access);
                req.Content = JsonContent(new Dictionary<string, string>
                {
                    ["drive_id"] = driveId,
                    ["file_id"] = fileId
                });
                using var resp = await http.SendAsync(req, ct);
                if (!resp.IsSuccessStatusCode) continue;
                using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
                var url = GetStr(doc.RootElement, "url");
                if (!string.IsNullOrEmpty(url)) return url;
            }
            catch (OperationCanceledException) { throw; }
            catch { /* 试下一个端点 */ }
        }
        throw new InvalidOperationException("阿里云盘取下载直链失败：文件可能被限速/违规或令牌已失效，请重新挂载后再试");
    }

    // ---------- 123云盘 ----------

    private static async Task<string> Ensure123TokenAsync(HttpClient http, CloudMountOptions opt, CancellationToken ct)
    {
        if (!string.IsNullOrWhiteSpace(opt.Token)) return opt.Token.Trim();
        if (string.IsNullOrWhiteSpace(opt.Username) || string.IsNullOrWhiteSpace(opt.Password))
            throw new InvalidOperationException("请粘贴 123云盘 AccessToken，或填写开放平台 ClientID（账号框）与 ClientSecret（密码框）自动换取");
        var cacheKey = "123:" + Fingerprint(opt.Username);
        if (TokenCache.TryGetValue(cacheKey, out var cached) && cached.Expires > DateTimeOffset.UtcNow)
            return cached.Token;
        using var req = new HttpRequestMessage(HttpMethod.Post, "https://open-api.123pan.com/api/v1/access_token");
        req.Headers.TryAddWithoutValidation("Platform", "open_platform");
        req.Content = JsonContent(new Dictionary<string, string>
        {
            ["clientID"] = opt.Username.Trim(),
            ["clientSecret"] = opt.Password
        });
        using var resp = await SendCheckedAsync(http, req, "123云盘换取 AccessToken", ct);
        using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
        var data = doc.RootElement.TryGetProperty("data", out var d) ? d : doc.RootElement;
        var token = GetStr(data, "accessToken");
        if (string.IsNullOrEmpty(token))
            throw new InvalidOperationException("123云盘授权失败：" + ApiErrorText(doc.RootElement, "请检查 ClientID/ClientSecret"));
        TokenCache[cacheKey] = (token, DateTimeOffset.UtcNow.AddHours(2), "");
        return token;
    }

    private static HttpRequestMessage New123Request(HttpMethod method, string url, string token)
    {
        var req = new HttpRequestMessage(method, url);
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        req.Headers.TryAddWithoutValidation("Platform", "open_platform");
        return req;
    }

    private static async Task<List<CloudEntry>> List123Async(
        HttpClient http, CloudMountOptions opt, string parentId, CancellationToken ct)
    {
        var token = await Ensure123TokenAsync(http, opt, ct);
        var result = new List<CloudEntry>();
        var parent = string.IsNullOrEmpty(parentId) ? "0" : parentId;
        for (int page = 1; ; page++)
        {
            var url = $"https://open-api.123pan.com/api/v1/file/list?parentFileId={Uri.EscapeDataString(parent)}&page={page}&limit=100";
            using var req = New123Request(HttpMethod.Get, url, token);
            using var resp = await SendCheckedAsync(http, req, "123云盘列目录", ct);
            using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
            if (GetLong(doc.RootElement, "code") != 0)
                throw new InvalidOperationException("123云盘列目录失败：" + ApiErrorText(doc.RootElement, "令牌可能已过期"));
            var data = doc.RootElement.TryGetProperty("data", out var d) ? d : doc.RootElement;
            var list = GetArray(data, "fileList");
            foreach (var item in list)
            {
                var name = GetStr(item, "filename");
                if (string.IsNullOrEmpty(name)) name = GetStr(item, "fileName");
                var typeVal = GetLong(item, "type");
                result.Add(new CloudEntry
                {
                    Name = name,
                    Id = GetStr(item, "fileId"),
                    // 开放平台 type: 1=文件夹 0=文件；带视频扩展名一律按文件处理防误判
                    IsDirectory = typeVal == 1 && !IsVideoName(name),
                    SizeBytes = GetLong(item, "size"),
                    Modified = ParseTime(GetStr(item, "updateAt"))
                });
            }
            if (list.Count < 100) break;
        }
        return result;
    }

    private static async Task<string> Download123UrlAsync(
        HttpClient http, CloudMountOptions opt, string fileId, CancellationToken ct)
    {
        var token = await Ensure123TokenAsync(http, opt, ct);
        var url = $"https://open-api.123pan.com/api/v1/file/download_info?fileId={Uri.EscapeDataString(fileId)}";
        using var req = New123Request(HttpMethod.Get, url, token);
        using var resp = await SendCheckedAsync(http, req, "123云盘取下载直链", ct);
        using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
        var data = doc.RootElement.TryGetProperty("data", out var d) ? d : doc.RootElement;
        var download = GetStr(data, "downloadUrl");
        if (string.IsNullOrEmpty(download))
            throw new InvalidOperationException("123云盘取下载直链失败：" + ApiErrorText(doc.RootElement, "文件可能不存在或令牌已过期"));
        return download;
    }

    // ---------- 百度网盘 ----------

    private static async Task<string> EnsureBaiduTokenAsync(HttpClient http, CloudMountOptions opt, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(opt.Token))
            throw new InvalidOperationException("请粘贴百度网盘 AccessToken（或 RefreshToken 并在账号/密码框填 AppKey/SecretKey 自动刷新），获取方式见 CLOUD-DRIVES.txt");
        // 填了 AppKey/SecretKey 时 Token 视为 RefreshToken，自动换 AccessToken 并缓存
        if (string.IsNullOrWhiteSpace(opt.Username) || string.IsNullOrWhiteSpace(opt.Password))
            return opt.Token.Trim();
        var cacheKey = "baidu:" + Fingerprint(opt.Username + "|" + opt.Token);
        if (TokenCache.TryGetValue(cacheKey, out var cached) && cached.Expires > DateTimeOffset.UtcNow)
            return cached.Token;
        var url = "https://openapi.baidu.com/oauth/2.0/token?grant_type=refresh_token" +
                  $"&refresh_token={Uri.EscapeDataString(opt.Token.Trim())}" +
                  $"&client_id={Uri.EscapeDataString(opt.Username.Trim())}" +
                  $"&client_secret={Uri.EscapeDataString(opt.Password)}";
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        using var resp = await SendCheckedAsync(http, req, "百度网盘刷新 AccessToken", ct);
        using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
        var access = GetStr(doc.RootElement, "access_token");
        if (string.IsNullOrEmpty(access))
            throw new InvalidOperationException("百度网盘授权失败：RefreshToken/AppKey/SecretKey 不匹配或已过期");
        var newRefresh = GetStr(doc.RootElement, "refresh_token");
        if (!string.IsNullOrEmpty(newRefresh)) opt.Token = newRefresh;
        int expiresIn = (int)GetLong(doc.RootElement, "expires_in");
        TokenCache[cacheKey] = (access, DateTimeOffset.UtcNow.AddSeconds(expiresIn > 3600 ? expiresIn - 300 : 7200), "");
        return access;
    }

    private static async Task<List<CloudEntry>> ListBaiduAsync(
        HttpClient http, CloudMountOptions opt, string parentId, CancellationToken ct)
    {
        var token = await EnsureBaiduTokenAsync(http, opt, ct);
        var dir = string.IsNullOrEmpty(parentId)
            ? (string.IsNullOrWhiteSpace(opt.RootPath) || opt.RootPath == "/dav" ? "/" : opt.RootPath)
            : parentId;
        if (!dir.StartsWith("/")) dir = "/" + dir;
        var result = new List<CloudEntry>();
        for (int start = 0; ; start += 1000)
        {
            var url = "https://pan.baidu.com/rest/2.0/xpan/file?method=list" +
                      $"&dir={Uri.EscapeDataString(dir)}&order=name&desc=0&start={start}&limit=1000" +
                      $"&access_token={Uri.EscapeDataString(token)}";
            using var req = new HttpRequestMessage(HttpMethod.Get, url);
            using var resp = await SendCheckedAsync(http, req, "百度网盘列目录", ct);
            using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
            var errno = GetLong(doc.RootElement, "errno");
            if (errno != 0)
                throw new InvalidOperationException(errno == -6 || errno == 111
                    ? "百度网盘 AccessToken 已失效，请重新获取后粘贴"
                    : $"百度网盘列目录失败（errno {errno}），请确认目录路径存在");
            var list = GetArray(doc.RootElement, "list");
            foreach (var item in list)
            {
                var thumbs = item.TryGetProperty("thumbs", out var th) ? th : default;
                result.Add(new CloudEntry
                {
                    Name = GetStr(item, "server_filename"),
                    Id = GetStr(item, "path"), // 百度以完整路径作标识，下载时再换 fs_id
                    IsDirectory = GetLong(item, "isdir") == 1,
                    SizeBytes = GetLong(item, "size"),
                    Modified = GetLong(item, "server_mtime") > 0
                        ? DateTimeOffset.FromUnixTimeSeconds(GetLong(item, "server_mtime"))
                        : DateTimeOffset.MinValue,
                    PosterUrl = thumbs.ValueKind == JsonValueKind.Object ? GetStr(thumbs, "url3") : "",
                    DirectPlayUrl = GetStr(item, "fs_id") // 暂存 fs_id，Resolve 时取 dlink
                });
            }
            if (list.Count < 1000) break;
        }
        return result;
    }

    private static async Task<string> BaiduDownloadUrlAsync(
        HttpClient http, CloudMountOptions opt, string filePath, CancellationToken ct)
    {
        var token = await EnsureBaiduTokenAsync(http, opt, ct);
        // 先由路径查 fs_id（扫描时 RemoteFileId 存路径）
        var metaUrl = "https://pan.baidu.com/rest/2.0/xpan/multimedia?method=filemetas" +
                      $"&path={Uri.EscapeDataString(filePath)}&access_token={Uri.EscapeDataString(token)}";
        string fsId = "";
        try
        {
            using var req = new HttpRequestMessage(HttpMethod.Get, metaUrl);
            using var resp = await http.SendAsync(req, ct);
            if (resp.IsSuccessStatusCode)
            {
                using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
                var list = GetArray(doc.RootElement, "list");
                if (list.Count > 0) fsId = GetStr(list[0], "fs_id");
            }
        }
        catch (OperationCanceledException) { throw; }
        catch { /* 下面统一报错 */ }
        if (string.IsNullOrEmpty(fsId))
            throw new InvalidOperationException("百度网盘取直链失败：无法定位文件，请刷新影视库后重试");
        var url = "https://pan.baidu.com/rest/2.0/xpan/multimedia?method=filemetas&dlink=1" +
                  $"&fsids={Uri.EscapeDataString("[" + fsId + "]")}&access_token={Uri.EscapeDataString(token)}";
        using var req2 = new HttpRequestMessage(HttpMethod.Get, url);
        using var resp2 = await SendCheckedAsync(http, req2, "百度网盘取下载直链", ct);
        using var doc2 = JsonDocument.Parse(await resp2.Content.ReadAsStringAsync(ct));
        var list2 = GetArray(doc2.RootElement, "list");
        var dlink = list2.Count > 0 ? GetStr(list2[0], "dlink") : "";
        if (string.IsNullOrEmpty(dlink))
            throw new InvalidOperationException("百度网盘取下载直链失败：令牌可能已失效或文件受限");
        // dlink 需带 access_token 且播放器 UA 可能被限，失败时用户可见报错，不假装能播
        return dlink + (dlink.Contains("?") ? "&" : "?") + "access_token=" + Uri.EscapeDataString(token);
    }

    // ---------- 115 Cookie 直连（无自定义 API 时） ----------

    private static HttpRequestMessage New115Request(string url, CloudMountOptions opt)
    {
        var req = new HttpRequestMessage(HttpMethod.Get, url);
        if (!string.IsNullOrWhiteSpace(opt.Token))
            req.Headers.TryAddWithoutValidation("Cookie", opt.Token.Trim());
        req.Headers.TryAddWithoutValidation("User-Agent",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36");
        return req;
    }

    private static async Task<List<CloudEntry>> List115CookieAsync(
        HttpClient http, CloudMountOptions opt, string parentId, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(opt.Token))
            throw new InvalidOperationException("请粘贴 115 网盘 Cookie（网页版登录后从浏览器复制），或填写自定义 API 地址走通用连接器；本软件不提供假扫码登录");
        var cid = string.IsNullOrEmpty(parentId) ? "0" : parentId;
        var result = new List<CloudEntry>();
        for (int offset = 0; ; offset += 200)
        {
            var url = $"https://webapi.115.com/files?aid=1&cid={Uri.EscapeDataString(cid)}&o=user_ptime&asc=0&offset={offset}&show_dir=1&limit=200&format=json";
            using var req = New115Request(url, opt);
            using var resp = await SendCheckedAsync(http, req, "115网盘列目录", ct);
            using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
            if (!GetBool(doc.RootElement, "state") && GetArray(doc.RootElement, "data").Count == 0)
                throw new InvalidOperationException("115网盘列目录失败：Cookie 可能已失效，请重新登录网页版复制 Cookie");
            var list = GetArray(doc.RootElement, "data");
            foreach (var item in list)
            {
                var fid = GetStr(item, "fid");
                var name = GetStr(item, "n");
                bool isDir = string.IsNullOrEmpty(fid);
                result.Add(new CloudEntry
                {
                    Name = name,
                    Id = isDir ? GetStr(item, "cid") : fid,
                    IsDirectory = isDir && !IsVideoName(name),
                    SizeBytes = GetLong(item, "s"),
                    DirectPlayUrl = GetStr(item, "pc") // pickcode，Resolve 时换直链
                });
            }
            if (list.Count < 200) break;
        }
        return result;
    }

    private static async Task<string> Download115UrlAsync(
        HttpClient http, CloudMountOptions opt, string fileId, CancellationToken ct)
    {
        // fileId 为 fid，需先在根/父目录找 pickcode 不可靠；扫描时 pickcode 存在 DirectPlayUrl，
        // Resolve 入口若 existingDirectUrl 是 pickcode 会走到这里并以 fileId 兜底尝试。
        var pick = fileId;
        var url = $"https://webapi.115.com/files/download?pickcode={Uri.EscapeDataString(pick)}";
        using var req = New115Request(url, opt);
        using var resp = await SendCheckedAsync(http, req, "115网盘取下载直链", ct);
        using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
        var direct = GetStr(doc.RootElement, "file_url");
        if (string.IsNullOrEmpty(direct))
            throw new InvalidOperationException("115网盘取直链失败：Cookie 可能已失效或文件受限，请刷新后重试");
        return direct;
    }

    // ---------- 通用连接器（C 级） ----------
    // 自定义 API 地址可为：AList/OpenList 服务地址、通用 JSON REST 基址、NAS/网关 WebDAV 地址。
    // 协议自动探测并记入 Extra，后续扫描直接用已探测协议。

    private static string GenericBase(CloudMountOptions opt)
    {
        var s = (opt.Url ?? "").Trim().TrimEnd('/');
        if (string.IsNullOrEmpty(s))
            throw new InvalidOperationException(
                $"{opt.Type} 无公开第三方 API，需用户自备：请填写自定义 API 地址（AList/OpenList 服务、通用 JSON 接口或 NAS 的 WebDAV 地址）并粘贴 Cookie/Token；本软件不假装扫码登录");
        if (!s.StartsWith("http://", StringComparison.OrdinalIgnoreCase) &&
            !s.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
            s = "http://" + s;
        return s;
    }

    private static string GenericRootPath(CloudMountOptions opt) =>
        string.IsNullOrWhiteSpace(opt.RootPath) || opt.RootPath == "/dav" ? "/" : opt.RootPath;

    private static void AddGenericAuth(HttpRequestMessage req, CloudMountOptions opt)
    {
        var token = (opt.Token ?? "").Trim();
        if (!string.IsNullOrEmpty(token))
        {
            if (token.Contains("="))
                req.Headers.TryAddWithoutValidation("Cookie", token);
            else if (token.Count(c => c == '.') == 2)
                req.Headers.TryAddWithoutValidation("Authorization", token); // AList JWT 原样
            else
                req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        }
        if (!string.IsNullOrEmpty(opt.Username))
        {
            var basic = Convert.ToBase64String(Encoding.UTF8.GetBytes($"{opt.Username}:{opt.Password ?? ""}"));
            req.Headers.TryAddWithoutValidation("X-Bulusky-Basic", basic);
            if (string.IsNullOrEmpty(token))
                req.Headers.Authorization = new AuthenticationHeaderValue("Basic", basic);
        }
        req.Headers.TryAddWithoutValidation("User-Agent", "BuluskyTV/2.6.0");
    }

    private static async Task<List<CloudEntry>> ListGenericAsync(
        HttpClient http, CloudMountOptions opt, string parentId, CancellationToken ct)
    {
        var baseUrl = GenericBase(opt);
        var path = string.IsNullOrEmpty(parentId) ? GenericRootPath(opt) : parentId;
        if (!path.StartsWith("/")) path = "/" + path;

        var protocols = new List<string>();
        if (!string.IsNullOrEmpty(opt.Extra)) protocols.Add(opt.Extra);
        foreach (var p in new[] { "alist", "json", "webdav" })
            if (!protocols.Contains(p)) protocols.Add(p);

        var errors = new List<string>();
        foreach (var protocol in protocols)
        {
            try
            {
                var entries = protocol switch
                {
                    "alist" => await ListAListAsync(http, opt, baseUrl, path, ct),
                    "json" => await ListGenericJsonAsync(http, opt, baseUrl, path, ct),
                    _ => await ListGenericWebDavAsync(http, opt, baseUrl, path, ct)
                };
                opt.Extra = protocol; // 回写已探测协议
                return entries;
            }
            catch (OperationCanceledException) { throw; }
            catch (Exception ex)
            {
                errors.Add(protocol + "：" + ex.Message);
                if (!string.IsNullOrEmpty(opt.Extra) && opt.Extra == protocol && protocols.Count > 1)
                    opt.Extra = ""; // 已探测协议失效则重新探测
            }
        }
        throw new InvalidOperationException(
            $"{opt.Type} 通用连接器列目录失败（已真请求 AList/JSON/WebDAV 三种协议）。" +
            "请检查自定义 API 地址、Cookie/Token 是否过期、根目录路径。" +
            "详情：" + string.Join("；", errors.Take(3)));
    }

    private static async Task<List<CloudEntry>> ListAListAsync(
        HttpClient http, CloudMountOptions opt, string baseUrl, string path, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Post, baseUrl + "/api/fs/list");
        AddGenericAuth(req, opt);
        req.Content = JsonContent(new Dictionary<string, object>
        {
            ["path"] = path,
            ["password"] = opt.Password ?? "",
            ["page"] = 1,
            ["per_page"] = 0,
            ["refresh"] = false
        });
        using var resp = await SendCheckedAsync(http, req, "AList 列目录", ct);
        using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
        if (GetLong(doc.RootElement, "code") != 200)
            throw new InvalidOperationException("AList 返回：" + ApiErrorText(doc.RootElement, "令牌或路径不正确"));
        var data = doc.RootElement.TryGetProperty("data", out var d) ? d : doc.RootElement;
        var result = new List<CloudEntry>();
        foreach (var item in GetArray(data, "content"))
        {
            var name = GetStr(item, "name");
            var isDir = GetBool(item, "is_dir");
            result.Add(new CloudEntry
            {
                Name = name,
                Id = CombinePath(path, name),
                IsDirectory = isDir,
                SizeBytes = GetLong(item, "size"),
                Modified = ParseTime(GetStr(item, "modified")),
                PosterUrl = GetStr(item, "thumb")
            });
        }
        return result;
    }

    private static async Task<List<CloudEntry>> ListGenericJsonAsync(
        HttpClient http, CloudMountOptions opt, string baseUrl, string path, CancellationToken ct)
    {
        string url;
        if (baseUrl.Contains("{path}"))
            url = baseUrl.Replace("{path}", Uri.EscapeDataString(path));
        else if (baseUrl.EndsWith("/list", StringComparison.OrdinalIgnoreCase))
            url = baseUrl + "?path=" + Uri.EscapeDataString(path);
        else
            url = baseUrl + "/list?path=" + Uri.EscapeDataString(path);
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        AddGenericAuth(req, opt);
        using var resp = await SendCheckedAsync(http, req, "通用 JSON 列目录", ct);
        var text = await resp.Content.ReadAsStringAsync(ct);
        using var doc = JsonDocument.Parse(text);
        var array = FindEntryArray(doc.RootElement)
            ?? throw new InvalidOperationException("通用 JSON 接口返回格式无法识别（需要 data/items/files/list 数组）");
        var result = new List<CloudEntry>();
        foreach (var item in array)
        {
            var name = FirstStr(item, "name", "filename", "fileName", "title");
            if (string.IsNullOrEmpty(name)) continue;
            var id = FirstStr(item, "path", "id", "fileId", "file_id");
            var typeText = FirstStr(item, "type", "kind");
            var isDir = GetBool(item, "is_dir") || GetBool(item, "isDir") || GetBool(item, "isDirectory") ||
                        typeText.Equals("folder", StringComparison.OrdinalIgnoreCase) ||
                        typeText.Equals("dir", StringComparison.OrdinalIgnoreCase) ||
                        typeText.Equals("directory", StringComparison.OrdinalIgnoreCase);
            result.Add(new CloudEntry
            {
                Name = name,
                Id = string.IsNullOrEmpty(id) ? CombinePath(path, name) : (id.StartsWith("/") ? id : CombinePath(path, id)),
                IsDirectory = isDir && !IsVideoName(name),
                SizeBytes = GetLong(item, "size"),
                Modified = ParseTime(FirstStr(item, "modified", "updateAt", "updated_at", "mtime")),
                PosterUrl = FirstStr(item, "thumb", "thumbnail", "poster", "cover"),
                DirectPlayUrl = FirstStr(item, "downloadUrl", "download_url", "raw_url", "url", "playUrl")
            });
        }
        return result;
    }

    private static async Task<List<CloudEntry>> ListGenericWebDavAsync(
        HttpClient http, CloudMountOptions opt, string baseUrl, string path, CancellationToken ct)
    {
        var url = baseUrl + (path == "/" ? "/" : path.TrimEnd('/') + "/");
        using var req = new HttpRequestMessage(new HttpMethod("PROPFIND"), url);
        req.Headers.Add("Depth", "1");
        AddGenericAuth(req, opt);
        using var resp = await SendCheckedAsync(http, req, "WebDAV 列目录", ct);
        var xml = await resp.Content.ReadAsStringAsync(ct);
        XDocument doc;
        try { doc = XDocument.Parse(xml); }
        catch { throw new InvalidOperationException("WebDAV 返回不是有效 XML，地址可能不是 WebDAV 服务"); }
        XNamespace dav = "DAV:";
        var baseUri = new Uri(url);
        var result = new List<CloudEntry>();
        foreach (var r in doc.Descendants(dav + "response"))
        {
            var href = r.Element(dav + "href")?.Value;
            if (string.IsNullOrWhiteSpace(href)) continue;
            var fullUri = new Uri(baseUri, href);
            if (string.Equals(fullUri.AbsolutePath.TrimEnd('/'), baseUri.AbsolutePath.TrimEnd('/'),
                    StringComparison.OrdinalIgnoreCase))
                continue;
            bool isDir = r.Descendants(dav + "collection").Any() || href.EndsWith("/");
            var name = Uri.UnescapeDataString(fullUri.AbsolutePath.TrimEnd('/').Split('/').LastOrDefault() ?? href);
            if (string.IsNullOrWhiteSpace(name) || name.StartsWith(".")) continue;
            long.TryParse(r.Descendants(dav + "getcontentlength").FirstOrDefault()?.Value, out var size);
            var entryPath = Uri.UnescapeDataString(fullUri.AbsolutePath);
            var basePath = Uri.UnescapeDataString(new Uri(baseUrl).AbsolutePath).TrimEnd('/');
            if (basePath.Length > 0 && entryPath.StartsWith(basePath + "/", StringComparison.OrdinalIgnoreCase))
                entryPath = entryPath.Substring(basePath.Length);
            result.Add(new CloudEntry
            {
                Name = name,
                Id = entryPath,
                IsDirectory = isDir,
                SizeBytes = size,
                Modified = ParseTime(r.Descendants(dav + "getlastmodified").FirstOrDefault()?.Value ?? ""),
                DirectPlayUrl = isDir ? "" : fullUri.AbsoluteUri
            });
        }
        return result;
    }

    private static async Task<string> GenericDownloadUrlAsync(
        HttpClient http, CloudMountOptions opt, string filePath, CancellationToken ct)
    {
        var baseUrl = GenericBase(opt);
        var path = string.IsNullOrEmpty(filePath) ? GenericRootPath(opt) : filePath;
        if (!path.StartsWith("/")) path = "/" + path;

        if (opt.Extra == "webdav")
            return baseUrl + string.Join("/", path.Split('/').Select(s => s.Length == 0 ? s : Uri.EscapeDataString(s)));

        // AList: /api/fs/get 取 raw_url
        try
        {
            using var req = new HttpRequestMessage(HttpMethod.Post, baseUrl + "/api/fs/get");
            AddGenericAuth(req, opt);
            req.Content = JsonContent(new Dictionary<string, string>
            {
                ["path"] = path,
                ["password"] = opt.Password ?? ""
            });
            using var resp = await http.SendAsync(req, ct);
            if (resp.IsSuccessStatusCode)
            {
                using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
                var data = doc.RootElement.TryGetProperty("data", out var d) ? d : doc.RootElement;
                var raw = GetStr(data, "raw_url");
                if (!string.IsNullOrEmpty(raw)) return raw;
            }
        }
        catch (OperationCanceledException) { throw; }
        catch { /* 继续试通用下载端点 */ }

        // 通用 JSON: GET {base}/download?path= 返回 {url} 或 302
        try
        {
            var url = baseUrl.Contains("{path}")
                ? baseUrl.Replace("{path}", Uri.EscapeDataString(path))
                : baseUrl + "/download?path=" + Uri.EscapeDataString(path);
            using var req = new HttpRequestMessage(HttpMethod.Get, url);
            AddGenericAuth(req, opt);
            using var resp = await http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
            if (resp.StatusCode is HttpStatusCode.Redirect or HttpStatusCode.MovedPermanently or HttpStatusCode.Found)
            {
                var loc = resp.Headers.Location?.ToString();
                if (!string.IsNullOrEmpty(loc)) return loc;
            }
            if (resp.IsSuccessStatusCode &&
                (resp.Content.Headers.ContentType?.MediaType?.Contains("json") ?? false))
            {
                using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync(ct));
                var direct = FirstStr(doc.RootElement, "url", "downloadUrl", "raw_url");
                if (!string.IsNullOrEmpty(direct)) return direct;
                if (doc.RootElement.TryGetProperty("data", out var data))
                {
                    direct = FirstStr(data, "url", "downloadUrl", "raw_url");
                    if (!string.IsNullOrEmpty(direct)) return direct;
                }
            }
            if (resp.IsSuccessStatusCode) return url; // 接口直接吐文件流
        }
        catch (OperationCanceledException) { throw; }
        catch { /* 下面统一报错 */ }

        // AList 兜底直链 /d{path}
        if (opt.Extra == "alist")
            return baseUrl + "/d" + string.Join("/", path.Split('/').Select(s => s.Length == 0 ? s : Uri.EscapeDataString(s)));

        throw new InvalidOperationException($"{opt.Type} 取播放直链失败：通用接口未返回可用地址，请确认 API 服务支持下载/直链且 Cookie/Token 未过期");
    }

    // ---------- 工具 ----------

    private static string CombinePath(string parent, string name)
    {
        var p = string.IsNullOrEmpty(parent) ? "/" : parent;
        return p.TrimEnd('/') + "/" + name.TrimStart('/');
    }

    private static StringContent JsonContent(object value) =>
        new(JsonSerializer.Serialize(value), Encoding.UTF8, "application/json");

    private static async Task<HttpResponseMessage> SendCheckedAsync(
        HttpClient http, HttpRequestMessage req, string action, CancellationToken ct)
    {
        HttpResponseMessage resp;
        try { resp = await http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct); }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        {
            throw new InvalidOperationException($"{action}超时，请检查网络与服务器地址");
        }
        catch (HttpRequestException)
        {
            throw new InvalidOperationException($"{action}无法连接服务器，请检查地址、端口、协议与网络");
        }
        if (resp.IsSuccessStatusCode) return resp;
        var status = (int)resp.StatusCode;
        resp.Dispose();
        throw new InvalidOperationException(status switch
        {
            401 or 403 => $"{action}鉴权失败：账号密码或授权已过期，请重新登录",
            404 => $"{action}失败（HTTP 404）：地址或路径不存在，请检查服务器地址与根目录路径",
            429 => $"{action}被限流（HTTP 429）：请稍后再试",
            _ => $"{action}失败，请检查地址与凭据后重试"
        });
    }

    private static string ApiErrorText(JsonElement root, string fallback)
    {
        var msg = FirstStr(root, "message", "msg", "error_description", "error");
        return string.IsNullOrEmpty(msg) ? fallback : msg;
    }

    private static List<JsonElement> GetArray(JsonElement el, string prop)
    {
        if (el.ValueKind == JsonValueKind.Object && el.TryGetProperty(prop, out var arr) &&
            arr.ValueKind == JsonValueKind.Array)
            return arr.EnumerateArray().Select(e => e.Clone()).ToList();
        return new List<JsonElement>();
    }

    private static List<JsonElement>? FindEntryArray(JsonElement root)
    {
        if (root.ValueKind == JsonValueKind.Array)
            return root.EnumerateArray().Select(e => e.Clone()).ToList();
        foreach (var prop in new[] { "data", "items", "files", "list", "content", "results" })
        {
            if (root.ValueKind != JsonValueKind.Object || !root.TryGetProperty(prop, out var child)) continue;
            if (child.ValueKind == JsonValueKind.Array)
                return child.EnumerateArray().Select(e => e.Clone()).ToList();
            if (child.ValueKind == JsonValueKind.Object)
            {
                var nested = FindEntryArray(child);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static string GetStr(JsonElement el, string prop)
    {
        if (el.ValueKind != JsonValueKind.Object || !el.TryGetProperty(prop, out var v)) return "";
        return v.ValueKind switch
        {
            JsonValueKind.String => v.GetString() ?? "",
            JsonValueKind.Number => v.GetRawText(),
            _ => ""
        };
    }

    private static string FirstStr(JsonElement el, params string[] props)
    {
        foreach (var p in props)
        {
            var s = GetStr(el, p);
            if (!string.IsNullOrEmpty(s)) return s;
        }
        return "";
    }

    private static long GetLong(JsonElement el, string prop)
    {
        if (el.ValueKind != JsonValueKind.Object || !el.TryGetProperty(prop, out var v)) return 0;
        if (v.ValueKind == JsonValueKind.Number && v.TryGetInt64(out var n)) return n;
        if (v.ValueKind == JsonValueKind.String && long.TryParse(v.GetString(), out var s)) return s;
        return 0;
    }

    private static double GetDouble(JsonElement el, string prop)
    {
        if (el.ValueKind != JsonValueKind.Object || !el.TryGetProperty(prop, out var v)) return 0;
        if (v.ValueKind == JsonValueKind.Number && v.TryGetDouble(out var n)) return n;
        if (v.ValueKind == JsonValueKind.String && double.TryParse(v.GetString(), out var s)) return s;
        return 0;
    }

    private static bool GetBool(JsonElement el, string prop)
    {
        if (el.ValueKind != JsonValueKind.Object || !el.TryGetProperty(prop, out var v)) return false;
        return v.ValueKind == JsonValueKind.True ||
               (v.ValueKind == JsonValueKind.Number && v.TryGetInt64(out var n) && n != 0) ||
               (v.ValueKind == JsonValueKind.String &&
                (v.GetString() == "true" || v.GetString() == "1"));
    }

    private static DateTimeOffset ParseTime(string text)
    {
        if (string.IsNullOrWhiteSpace(text)) return DateTimeOffset.MinValue;
        if (DateTimeOffset.TryParse(text, out var dto)) return dto;
        if (long.TryParse(text, out var unix) && unix > 0)
            return DateTimeOffset.FromUnixTimeSeconds(unix > 9999999999 ? unix / 1000 : unix);
        return DateTimeOffset.MinValue;
    }

    private static string CleanTitle(string raw)
    {
        var s = Regex.Replace(raw ?? "", @"(2160p|1080p|720p|4K|HDR|HEVC|x265|x264|REMUX|WEB-DL|BluRay|国语|中字|双语).*$",
            "", RegexOptions.IgnoreCase);
        s = s.Replace('.', ' ').Replace('_', ' ').Trim(' ', '-', '[', ']');
        return string.IsNullOrWhiteSpace(s) ? raw ?? "" : s;
    }

    private static string InferCategory(string text)
    {
        if (Regex.IsMatch(text, @"动漫|动画|番剧|Anime", RegexOptions.IgnoreCase)) return "动漫";
        if (Regex.IsMatch(text, @"综艺|真人秀", RegexOptions.IgnoreCase)) return "综艺";
        if (Regex.IsMatch(text, @"纪录片|BBC|探索", RegexOptions.IgnoreCase)) return "纪录片";
        if (Regex.IsMatch(text, @"演唱会|音乐会", RegexOptions.IgnoreCase)) return "演唱会";
        if (Regex.IsMatch(text, @"S\d{1,2}E\d{1,3}|第\d{1,3}[集话]|剧集|电视剧|连续剧", RegexOptions.IgnoreCase)) return "电视剧";
        return "电影";
    }
}
