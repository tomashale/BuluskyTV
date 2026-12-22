using System.Net;
using System.Text.RegularExpressions;

namespace BuluskyTV.Windows.Services;

public sealed record SubscriptionRefreshState(
    string Id,
    string Name,
    string Url,
    int RefreshIntervalHours = 12,
    long LastUpdatedTs = 0L,
    string? Etag = null,
    string? LastModified = null,
    string MirrorPrefix = "")
{
    public string EffectiveUrl() => SubscriptionAutoRefreshService.NormalizeGithubRawUrl(Url, MirrorPrefix);

    public bool NeedsRefresh(long? nowTs = null)
    {
        if (RefreshIntervalHours <= 0) return false;
        var now = nowTs ?? DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        return (now - LastUpdatedTs) >= RefreshIntervalHours * 3600L;
    }
}

public sealed record SubscriptionRefreshResult(string Status, string? Content, SubscriptionRefreshState State, string Note);

public static class SubscriptionAutoRefreshService
{
    private static readonly Regex GithubBlobRegex = new(@"^https?://github\.com/([^/]+)/([^/]+)/blob/([^/]+)/(.*)$", RegexOptions.Compiled);

    public static string NormalizeGithubRawUrl(string raw, string mirrorPrefix = "")
    {
        var clean = (raw ?? "").Trim();
        var m = GithubBlobRegex.Match(clean);
        if (m.Success)
        {
            clean = $"https://raw.githubusercontent.com/{m.Groups[1].Value}/{m.Groups[2].Value}/{m.Groups[3].Value}/{m.Groups[4].Value}";
        }
        var mp = (mirrorPrefix ?? "").Trim().TrimEnd('/');
        return string.IsNullOrEmpty(mp) ? clean : $"{mp}/{clean}";
    }

    public static async Task<SubscriptionRefreshResult> FetchIfChangedAsync(SubscriptionRefreshState state)
    {
        using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(15) };
        using var req = new HttpRequestMessage(HttpMethod.Get, state.EffectiveUrl());
        if (!string.IsNullOrEmpty(state.Etag)) req.Headers.TryAddWithoutValidation("If-None-Match", state.Etag);
        if (!string.IsNullOrEmpty(state.LastModified)) req.Headers.TryAddWithoutValidation("If-Modified-Since", state.LastModified);
        try
        {
            using var resp = await http.SendAsync(req);
            var now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            if (resp.StatusCode == HttpStatusCode.NotModified)
            {
                return new("unchanged", null, state with { LastUpdatedTs = now }, "远端未变化，继续使用当前列表。");
            }
            if (!resp.IsSuccessStatusCode)
            {
                return new("failed_keep_existing", null, state, $"HTTP {(int)resp.StatusCode}，已保留旧列表。");
            }
            var content = await resp.Content.ReadAsStringAsync();
            var next = state with
            {
                LastUpdatedTs = now,
                Etag = resp.Headers.ETag?.Tag ?? state.Etag,
                LastModified = resp.Content.Headers.LastModified?.ToString("R") ?? state.LastModified
            };
            return new("updated", content, next, "订阅源已自动更新。");
        }
        catch
        {
            return new("failed_keep_existing", null, state, "网络异常，已保留旧列表。");
        }
    }
}
