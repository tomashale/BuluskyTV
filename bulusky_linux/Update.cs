using System.Net;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text.Json;

namespace Bulusky.Linux;

/// <summary>Online update, really wired (Android v20口径, desktop form):
/// checks GitHub Releases for a formal (non-prerelease, non-draft) release,
/// matches a Linux package for this machine's architecture (x64/arm64 kept
/// separate), downloads it and verifies SHA-256 when GitHub provides a
/// digest. No formal release / no matching package is shown honestly.
/// Installation is NOT silent: the downloaded package is handed to the user
/// (deb/AppImage install needs their confirmation), never fake-installed.</summary>
public static class UpdateLogic
{
    public const string Repo = "tomashale/BuluskyTV";

    public sealed record ReleaseAsset(string Name, string DownloadUrl,
        long Size, string Sha256Digest);

    public sealed record ReleaseInfo(string Tag, string Version,
        string HtmlUrl, List<ReleaseAsset> Assets);

    public enum CheckOutcome
    {
        UpToDate,
        UpdateAvailable,
        NoFormalRelease,
        NoMatchingPackage,
        Failed,
    }

    public sealed record CheckResult(CheckOutcome Outcome, string Message,
        ReleaseInfo? Release, ReleaseAsset? Asset);

    /// <summary>Current version from the assembly informational version
    /// (csproj BuluskyVersion), so About/update never show a stale literal.</summary>
    public static string CurrentVersion()
    {
        var info = Assembly.GetExecutingAssembly()
            .GetCustomAttribute<AssemblyInformationalVersionAttribute>()
            ?.InformationalVersion;
        if (!string.IsNullOrWhiteSpace(info))
            return info.Split('+')[0];
        return Assembly.GetExecutingAssembly().GetName().Version?.ToString() ?? "0.0.0";
    }

    /// <summary>Architecture token for asset matching. x64 and arm64 are
    /// never substituted for each other.</summary>
    public static string ArchToken() => RuntimeInformation.OSArchitecture switch
    {
        Architecture.Arm64 => "arm64",
        Architecture.X64 => "x64",
        _ => RuntimeInformation.OSArchitecture.ToString().ToLowerInvariant(),
    };

    private static bool AssetMatchesArch(string name, string arch)
    {
        var n = name.ToLowerInvariant();
        var isArm = n.Contains("arm64") || n.Contains("aarch64");
        var isX64 = n.Contains("x64") || n.Contains("x86_64") || n.Contains("amd64");
        return arch switch
        {
            "arm64" => isArm,
            "x64" => isX64 && !isArm,
            _ => n.Contains(arch),
        };
    }

    /// <summary>Pick the Linux package for this arch: .deb first, then
    /// AppImage, then tar.gz. Checksum/signature sidecars are not packages.</summary>
    public static ReleaseAsset? PickLinuxAsset(
        IEnumerable<ReleaseAsset> assets, string arch)
    {
        var candidates = assets.Where(a =>
        {
            var n = a.Name.ToLowerInvariant();
            // .deb/.AppImage are Linux packages even when the file name
            // has no "linux" token (packaging scripts emit
            // bulusky_<ver>_amd64.deb / Bulusky-x86_64.AppImage).
            return (n.Contains("linux") || n.EndsWith(".deb") ||
                    n.EndsWith(".appimage")) &&
                   AssetMatchesArch(n, arch) &&
                   !n.EndsWith(".sha256") && !n.EndsWith(".sig") &&
                   !n.EndsWith(".asc") && !n.EndsWith(".txt");
        }).ToList();
        return candidates.FirstOrDefault(a => a.Name.EndsWith(".deb", StringComparison.OrdinalIgnoreCase))
            ?? candidates.FirstOrDefault(a => a.Name.EndsWith(".AppImage", StringComparison.OrdinalIgnoreCase))
            ?? candidates.FirstOrDefault(a => a.Name.EndsWith(".tar.gz", StringComparison.OrdinalIgnoreCase))
            ?? candidates.FirstOrDefault();
    }

    /// <summary>Compare versions including the -fixNN segment
    /// (2.12.39-fix84 &gt; 2.12.39-fix9 &gt; 2.12.39). Returns &lt;0/0/&gt;0.</summary>
    public static int CompareVersions(string a, string b)
    {
        var (coreA, fixA) = SplitVersion(a);
        var (coreB, fixB) = SplitVersion(b);
        for (var i = 0; i < Math.Max(coreA.Length, coreB.Length); i++)
        {
            var x = i < coreA.Length ? coreA[i] : 0;
            var y = i < coreB.Length ? coreB[i] : 0;
            if (x != y) return x.CompareTo(y);
        }
        return fixA.CompareTo(fixB);
    }

    private static (int[] Core, int Fix) SplitVersion(string version)
    {
        var v = (version ?? "").Trim().TrimStart('v', 'V');
        var fix = 0;
        var dash = v.IndexOf('-');
        var coreText = dash >= 0 ? v[..dash] : v;
        if (dash >= 0)
        {
            var suffix = v[(dash + 1)..];
            var digits = new string(suffix.Where(char.IsDigit).ToArray());
            int.TryParse(digits, out fix);
        }
        var core = coreText.Split('.', StringSplitOptions.RemoveEmptyEntries)
            .Select(p => int.TryParse(new string(p.Where(char.IsDigit).ToArray()), out var n) ? n : 0)
            .ToArray();
        return (core, fix);
    }

    public static ReleaseInfo? ParseRelease(string json)
    {
        try
        {
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (root.ValueKind != JsonValueKind.Object) return null;
            if (root.TryGetProperty("draft", out var draft) && draft.ValueKind == JsonValueKind.True)
                return null;
            if (root.TryGetProperty("prerelease", out var pre) && pre.ValueKind == JsonValueKind.True)
                return null;
            var tag = SubscriptionLogic.GetString(root, "tag_name");
            if (tag.Length == 0) return null;
            var assets = new List<ReleaseAsset>();
            if (root.TryGetProperty("assets", out var arr) && arr.ValueKind == JsonValueKind.Array)
            {
                foreach (var el in arr.EnumerateArray())
                {
                    var name = SubscriptionLogic.GetString(el, "name");
                    var url = SubscriptionLogic.GetString(el, "browser_download_url");
                    if (name.Length == 0 || url.Length == 0) continue;
                    long size = 0;
                    if (el.TryGetProperty("size", out var s) && s.ValueKind == JsonValueKind.Number)
                        size = s.GetInt64();
                    var digest = SubscriptionLogic.GetString(el, "digest");
                    if (digest.StartsWith("sha256:", StringComparison.OrdinalIgnoreCase))
                        digest = digest["sha256:".Length..];
                    else digest = "";
                    assets.Add(new ReleaseAsset(name, url, size, digest.ToLowerInvariant()));
                }
            }
            return new ReleaseInfo(tag, tag.TrimStart('v', 'V'),
                SubscriptionLogic.GetString(root, "html_url"), assets);
        }
        catch { return null; }
    }

    public static async Task<CheckResult> CheckAsync(
        HttpClient http, CancellationToken ct = default)
    {
        try
        {
            using var req = new HttpRequestMessage(HttpMethod.Get,
                $"https://api.github.com/repos/{Repo}/releases/latest");
            req.Headers.Add("Accept", "application/vnd.github+json");
            req.Headers.Add("User-Agent", "Bulusky-Linux/" + CurrentVersion());
            using var resp = await http.SendAsync(req, ct);
            if (resp.StatusCode == HttpStatusCode.NotFound)
                return new CheckResult(CheckOutcome.NoFormalRelease,
                    "还没有正式发布版本（GitHub Releases 里暂无正式版），当前版本继续使用即可。",
                    null, null);
            resp.EnsureSuccessStatusCode();
            var release = ParseRelease(await resp.Content.ReadAsStringAsync(ct));
            if (release is null)
                return new CheckResult(CheckOutcome.NoFormalRelease,
                    "还没有正式发布版本（最新发布是草稿或预发布），当前版本继续使用即可。",
                    null, null);
            var current = CurrentVersion();
            if (CompareVersions(release.Version, current) <= 0)
                return new CheckResult(CheckOutcome.UpToDate,
                    $"已经是最新正式版（当前 {current}，正式版 {release.Version}）。",
                    release, null);
            var asset = PickLinuxAsset(release.Assets, ArchToken());
            if (asset is null)
                return new CheckResult(CheckOutcome.NoMatchingPackage,
                    $"有新正式版 {release.Version}，但没有适合本机（Linux {ArchToken()}）的安装包，已如实显示，未下载其他架构的包。",
                    release, null);
            return new CheckResult(CheckOutcome.UpdateAvailable,
                $"发现新正式版 {release.Version}（当前 {current}），本机包：{asset.Name}。",
                release, asset);
        }
        catch (OperationCanceledException) { throw; }
        catch (Exception ex)
        {
            CrashLog.Append("update-check", ex);
            return new CheckResult(CheckOutcome.Failed,
                "检查更新失败：" + PlaybackLogic.FriendlyError(ex), null, null);
        }
    }

    /// <summary>Download the package into the config updates folder and
    /// verify SHA-256 when GitHub provided a digest. Returns the file path
    /// and whether the hash was actually verified (never faked).</summary>
    public static async Task<(string Path, bool HashVerified)> DownloadAsync(
        HttpClient http, ReleaseAsset asset, CancellationToken ct = default)
    {
        var dir = Path.Combine(SettingsStore.ConfigDir, "updates");
        Directory.CreateDirectory(dir);
        var path = Path.Combine(dir, Path.GetFileName(asset.Name));
        var tmp = path + ".part";
        using (var req = new HttpRequestMessage(HttpMethod.Get, asset.DownloadUrl))
        {
            req.Headers.Add("User-Agent", "Bulusky-Linux/" + CurrentVersion());
            using var resp = await http.SendAsync(
                req, HttpCompletionOption.ResponseHeadersRead, ct);
            resp.EnsureSuccessStatusCode();
            await using var src = await resp.Content.ReadAsStreamAsync(ct);
            await using var dst = File.Create(tmp);
            await src.CopyToAsync(dst, ct);
        }
        var verified = false;
        if (asset.Sha256Digest.Length == 64)
        {
            await using var fs = File.OpenRead(tmp);
            var hash = Convert.ToHexString(
                await SHA256.HashDataAsync(fs, ct)).ToLowerInvariant();
            if (!hash.Equals(asset.Sha256Digest, StringComparison.OrdinalIgnoreCase))
            {
                try { File.Delete(tmp); } catch { /* keep going */ }
                throw new InvalidDataException("downloaded package hash mismatch");
            }
            verified = true;
        }
        File.Move(tmp, path, true);
        return (path, verified);
    }
}

/// <summary>Crash/error log on disk (Android v20): exception type + stack
/// frames only — never the message, which can carry URLs or credentials.
/// Rotated at ~1 MB so it cannot grow without bound.</summary>
public static class CrashLog
{
    private static readonly object Gate = new();

    public static string LogPath =>
        Path.Combine(SettingsStore.ConfigDir, "bulusky_crash.log");

    public static void Append(string context, Exception ex)
    {
        try
        {
            lock (Gate)
            {
                Directory.CreateDirectory(SettingsStore.ConfigDir);
                var path = LogPath;
                if (File.Exists(path) && new FileInfo(path).Length > 1_000_000)
                    File.Move(path, path + ".1", true);
                var lines = new List<string>
                {
                    $"{DateTime.UtcNow:yyyy-MM-ddTHH:mm:ssZ} [{context}] {ex.GetType().FullName}",
                };
                var trace = ex.StackTrace ?? "";
                foreach (var frame in trace.Split('\n').Take(30))
                {
                    var trimmed = frame.Trim();
                    // Frames only (method + location); drop anything that
                    // looks like a URL to keep credentials out of the log.
                    if (trimmed.Contains("://")) continue;
                    lines.Add("  " + trimmed);
                }
                if (ex.InnerException is not null)
                    lines.Add($"  inner: {ex.InnerException.GetType().FullName}");
                File.AppendAllLines(path, lines);
            }
        }
        catch { /* logging must never crash the app */ }
    }

    public static void InstallGlobalHandlers()
    {
        AppDomain.CurrentDomain.UnhandledException += (_, e) =>
        {
            if (e.ExceptionObject is Exception ex) Append("unhandled", ex);
        };
        TaskScheduler.UnobservedTaskException += (_, e) =>
        {
            Append("unobserved-task", e.Exception);
            e.SetObserved();
        };
    }
}
