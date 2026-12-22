using System;
using System.Collections.Generic;
using System.Linq;
using System.Net.Http;
using System.Threading.Tasks;

namespace BuluskyTV.Windows.Services;

/// <summary>
/// Item 1: Configurable GitHub mirror fallback fetcher & tvgId multi-source failover.
/// </summary>
public static class GithubMirrorFetcher
{
    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(15) };

    public static List<string> BuildCandidateUrls(string url, IEnumerable<string>? mirrorPrefixes)
    {
        var result = new List<string> { url };
        bool isGithub = url.StartsWith("https://raw.githubusercontent.com/", StringComparison.OrdinalIgnoreCase)
            || url.StartsWith("https://github.com/", StringComparison.OrdinalIgnoreCase);
        if (isGithub && mirrorPrefixes != null)
        {
            foreach (var raw in mirrorPrefixes)
            {
                var p = raw?.Trim() ?? string.Empty;
                if (string.IsNullOrEmpty(p)) continue;
                if (!p.EndsWith("/")) p += "/";
                var candidate = p + url;
                if (!result.Contains(candidate)) result.Add(candidate);
            }
        }
        return result;
    }

    public static async Task<(string Content, string UsedUrl)> FetchTextWithMirrorsAsync(
        string url,
        IEnumerable<string>? mirrorPrefixes = null)
    {
        var errors = new List<string>();
        foreach (var candidate in BuildCandidateUrls(url, mirrorPrefixes))
        {
            try
            {
                var text = await Http.GetStringAsync(candidate).ConfigureAwait(false);
                return (text, candidate);
            }
            catch (Exception ex)
            {
                errors.Add($"{candidate}: {ex.Message}");
            }
        }
        throw new InvalidOperationException("All subscription URLs failed: " + string.Join("; ", errors));
    }
}
