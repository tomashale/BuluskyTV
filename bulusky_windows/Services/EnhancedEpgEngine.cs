using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Xml.Linq;

namespace BuluskyTV.Windows.Services;

public record WindowsEpgProgram(string ChannelId, string Title, string Start, string Stop, string Description = "");

/// <summary>
/// Item 3: Enhanced XMLTV EPG engine with GZip decompression, TTL disk cache, and fuzzy matching.
/// </summary>
public sealed class EnhancedEpgEngine
{
    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(25) };
    private static readonly Regex SuffixRegex = new(
        @"(超高清|高清|标清|综合|频道|台|uhd|fhd|hd|sd|4k|1080p|720p|\+)",
        RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly Regex StripRegex = new(@"[\s\-_.·()（）\[\]【】]+", RegexOptions.Compiled);

    private readonly string _cacheDir;
    private readonly TimeSpan _ttl;
    private readonly Dictionary<string, List<WindowsEpgProgram>> _exact = new();
    private readonly Dictionary<string, List<WindowsEpgProgram>> _fuzzy = new();

    public EnhancedEpgEngine(string cacheDir, TimeSpan? ttl = null)
    {
        _cacheDir = cacheDir;
        _ttl = ttl ?? TimeSpan.FromHours(6);
    }

    public static string NormalizeChannelKey(string value)
    {
        if (string.IsNullOrWhiteSpace(value)) return string.Empty;
        var s = SuffixRegex.Replace(value.Trim().ToLowerInvariant(), string.Empty);
        return StripRegex.Replace(s, string.Empty);
    }

    public async Task<int> LoadUrlAsync(string url, bool forceRefresh = false)
    {
        Directory.CreateDirectory(_cacheDir);
        var path = Path.Combine(_cacheDir, $"epg_{Sha256Short(url)}.xml");
        byte[] xmlBytes;
        if (!forceRefresh && File.Exists(path) && (DateTime.UtcNow - File.GetLastWriteTimeUtc(path) < _ttl))
        {
            xmlBytes = await File.ReadAllBytesAsync(path).ConfigureAwait(false);
        }
        else
        {
            var raw = await Http.GetByteArrayAsync(url).ConfigureAwait(false);
            xmlBytes = DecompressIfGzip(raw);
            await File.WriteAllBytesAsync(path, xmlBytes).ConfigureAwait(false);
        }
        return ParseBytes(xmlBytes);
    }

    public int ParseBytes(byte[] raw)
    {
        var xmlBytes = DecompressIfGzip(raw);
        using var ms = new MemoryStream(xmlBytes);
        var doc = XDocument.Load(ms);
        _exact.Clear();
        _fuzzy.Clear();

        var displayNames = new Dictionary<string, List<string>>();
        foreach (var ch in doc.Descendants("channel"))
        {
            var id = (string?)ch.Attribute("id") ?? string.Empty;
            if (string.IsNullOrWhiteSpace(id)) continue;
            var list = new List<string>();
            foreach (var dn in ch.Elements("display-name"))
            {
                if (!string.IsNullOrWhiteSpace(dn.Value)) list.Add(dn.Value.Trim());
            }
            displayNames[id] = list;
        }

        int count = 0;
        foreach (var p in doc.Descendants("programme"))
        {
            var cid = (string?)p.Attribute("channel") ?? string.Empty;
            var title = p.Element("title")?.Value?.Trim() ?? string.Empty;
            if (string.IsNullOrWhiteSpace(cid) || string.IsNullOrWhiteSpace(title)) continue;
            var item = new WindowsEpgProgram(
                cid,
                title,
                (string?)p.Attribute("start") ?? string.Empty,
                (string?)p.Attribute("stop") ?? string.Empty,
                p.Element("desc")?.Value?.Trim() ?? string.Empty);

            AddToMap(_exact, cid.ToLowerInvariant(), item);
            var nId = NormalizeChannelKey(cid);
            if (!string.IsNullOrEmpty(nId)) AddToMap(_fuzzy, nId, item);
            if (displayNames.TryGetValue(cid, out var names))
            {
                foreach (var n in names)
                {
                    var nn = NormalizeChannelKey(n);
                    if (!string.IsNullOrEmpty(nn)) AddToMap(_fuzzy, nn, item);
                }
            }
            count++;
        }
        return count;
    }

    public List<WindowsEpgProgram> Lookup(string? tvgId = null, string? channelName = null)
    {
        if (!string.IsNullOrWhiteSpace(tvgId))
        {
            if (_exact.TryGetValue(tvgId.Trim().ToLowerInvariant(), out var exact)) return exact;
            if (_fuzzy.TryGetValue(NormalizeChannelKey(tvgId), out var fuzzy)) return fuzzy;
        }
        if (!string.IsNullOrWhiteSpace(channelName))
        {
            if (_fuzzy.TryGetValue(NormalizeChannelKey(channelName), out var fuzzy)) return fuzzy;
        }
        return new List<WindowsEpgProgram>();
    }

    private static void AddToMap(Dictionary<string, List<WindowsEpgProgram>> map, string key, WindowsEpgProgram item)
    {
        if (!map.TryGetValue(key, out var list))
        {
            list = new List<WindowsEpgProgram>();
            map[key] = list;
        }
        list.Add(item);
    }

    private static byte[] DecompressIfGzip(byte[] raw)
    {
        if (raw.Length >= 2 && raw[0] == 0x1F && raw[1] == 0x8B)
        {
            using var input = new MemoryStream(raw);
            using var gz = new GZipStream(input, CompressionMode.Decompress);
            using var output = new MemoryStream();
            gz.CopyTo(output);
            return output.ToArray();
        }
        return raw;
    }

    private static string Sha256Short(string text)
    {
        var bytes = SHA256.HashData(Encoding.UTF8.GetBytes(text));
        return Convert.ToHexString(bytes)[..16].ToLowerInvariant();
    }
}
