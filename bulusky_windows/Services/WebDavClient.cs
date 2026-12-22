using System.Net.Http.Headers;
using System.Text;
using System.Xml.Linq;

namespace BuluskyTV.Windows.Services;

public sealed record WebDavConfig(
    string Name = "我的 WebDAV",
    string Scheme = "http",
    string Host = "",
    int Port = 50005,
    string Username = "",
    string Password = "",
    string Path = "/dav")
{
    public string BuildBaseUrl()
    {
        var cleanPath = Path.StartsWith('/') ? Path : "/" + Path;
        var portPart = Port > 0 ? $":{Port}" : "";
        return $"{Scheme.ToLowerInvariant()}://{Host.Trim()}{portPart}{cleanPath}";
    }

    public static WebDavConfig ParseSmartPaste(string raw)
    {
        var text = raw.Contains("://") ? raw.Trim() : "http://" + raw.Trim();
        var uri = new Uri(text);
        var scheme = uri.Scheme.ToLowerInvariant();
        var parts = string.IsNullOrEmpty(uri.UserInfo) ? [] : uri.UserInfo.Split(':', 2);
        return new WebDavConfig(
            Scheme: scheme,
            Host: uri.Host,
            Port: uri.Port > 0 ? uri.Port : (scheme == "https" ? 443 : 80),
            Username: parts.Length > 0 ? Uri.UnescapeDataString(parts[0]) : "",
            Password: parts.Length > 1 ? Uri.UnescapeDataString(parts[1]) : "",
            Path: string.IsNullOrEmpty(uri.AbsolutePath) ? "/dav" : uri.AbsolutePath);
    }
}

public sealed record WebDavEntry(string Name, string Url, bool IsDirectory, bool IsVideo, long SizeBytes = 0);

public static class WebDavClient
{
    private static readonly string[] VideoExts = [".mp4", ".mkv", ".ts", ".m3u8", ".mov", ".avi", ".flv", ".wmv", ".webm"];

    public static async Task<List<WebDavEntry>> ListDirectoryAsync(WebDavConfig config, string? targetUrl = null)
    {
        using var http = new HttpClient();
        if (!string.IsNullOrEmpty(config.Username))
        {
            var token = Convert.ToBase64String(Encoding.UTF8.GetBytes($"{config.Username}:{config.Password}"));
            http.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Basic", token);
        }
        var url = targetUrl ?? config.BuildBaseUrl();
        using var req = new HttpRequestMessage(new HttpMethod("PROPFIND"), url);
        req.Headers.Add("Depth", "1");
        using var resp = await http.SendAsync(req);
        resp.EnsureSuccessStatusCode();
        var xml = await resp.Content.ReadAsStringAsync();
        var doc = XDocument.Parse(xml);
        var origin = new Uri(url);
        var baseOrigin = $"{origin.Scheme}://{origin.Authority}";
        var list = new List<WebDavEntry>();
        foreach (var r in doc.Descendants().Where(x => x.Name.LocalName.Equals("response", StringComparison.OrdinalIgnoreCase)))
        {
            var href = r.Descendants().FirstOrDefault(x => x.Name.LocalName.Equals("href", StringComparison.OrdinalIgnoreCase))?.Value?.Trim();
            if (string.IsNullOrEmpty(href)) continue;
            var isDir = r.Descendants().Any(x => x.Name.LocalName.Equals("collection", StringComparison.OrdinalIgnoreCase));
            var lenStr = r.Descendants().FirstOrDefault(x => x.Name.LocalName.Equals("getcontentlength", StringComparison.OrdinalIgnoreCase))?.Value;
            long.TryParse(lenStr, out var len);
            var full = href.StartsWith("http", StringComparison.OrdinalIgnoreCase) ? href : baseOrigin + href;
            var name = Uri.UnescapeDataString(href.TrimEnd('/')).Split('/').LastOrDefault() ?? "/";
            var isVideo = !isDir && VideoExts.Any(ext => name.EndsWith(ext, StringComparison.OrdinalIgnoreCase));
            list.Add(new WebDavEntry(name, full, isDir, isVideo, len));
        }
        return list;
    }
}
