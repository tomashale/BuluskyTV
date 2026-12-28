using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net.Http;
using System.Threading.Tasks;
using System.Xml.Linq;

namespace BuluskyTV.Windows.Services;

public sealed class XmltvProgram
{
    public string ChannelId { get; init; } = "";
    public string Title { get; init; } = "";
    public string Description { get; init; } = "";
    public DateTimeOffset Start { get; init; }
    public DateTimeOffset Stop { get; init; }

    public bool IsAiring(DateTimeOffset now) => now >= Start && now < Stop;

    public double GetProgressPercent(DateTimeOffset now)
    {
        var total = (Stop - Start).TotalSeconds;
        if (total <= 0) return 0;
        var elapsed = (now - Start).TotalSeconds;
        return Math.Clamp((elapsed / total) * 100.0, 0, 100);
    }
}

public sealed class XmltvEpgService
{
    private static readonly HttpClient SharedHttp = new() { Timeout = TimeSpan.FromSeconds(25) };
    private readonly Dictionary<string, List<XmltvProgram>> _byChannelId = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, string> _displayNameToId = new(StringComparer.OrdinalIgnoreCase);

    public bool HasData => _byChannelId.Count > 0;
    public int ProgramCount { get; private set; }
    public string SourceSummary { get; private set; } = "未加载 EPG 节目单";

    public async Task<int> LoadFromUrlAsync(string url)
    {
        if (!Uri.TryCreate(url.Trim(), UriKind.Absolute, out var uri))
            throw new ArgumentException("无效的 XMLTV 链接");

        using var resp = await SharedHttp.GetAsync(uri);
        resp.EnsureSuccessStatusCode();
        await using var rawStream = await resp.Content.ReadAsStreamAsync();
        return await ParseStreamAsync(rawStream, uri.AbsolutePath.EndsWith(".gz", StringComparison.OrdinalIgnoreCase), uri.Host);
    }

    public async Task<int> LoadFromFileAsync(string filePath)
    {
        await using var fs = File.OpenRead(filePath);
        return await ParseStreamAsync(fs, filePath.EndsWith(".gz", StringComparison.OrdinalIgnoreCase), Path.GetFileName(filePath));
    }

    private async Task<int> ParseStreamAsync(Stream input, bool isGzip, string label)
    {
        Stream streamToRead = input;
        GZipStream? gz = null;
        if (isGzip)
        {
            gz = new GZipStream(input, CompressionMode.Decompress, leaveOpen: true);
            streamToRead = gz;
        }

        try
        {
            var doc = await XDocument.LoadAsync(streamToRead, LoadOptions.None, default);
            var root = doc.Root;
            if (root == null) return 0;

            _byChannelId.Clear();
            _displayNameToId.Clear();
            ProgramCount = 0;

            foreach (var ch in root.Elements("channel"))
            {
                var id = ch.Attribute("id")?.Value?.Trim();
                if (string.IsNullOrEmpty(id)) continue;
                foreach (var dn in ch.Elements("display-name"))
                {
                    var name = dn.Value.Trim();
                    if (!string.IsNullOrEmpty(name) && !_displayNameToId.ContainsKey(name))
                        _displayNameToId[name] = id;
                }
            }

            foreach (var prog in root.Elements("programme"))
            {
                var chId = prog.Attribute("channel")?.Value?.Trim();
                var startStr = prog.Attribute("start")?.Value?.Trim();
                var stopStr = prog.Attribute("stop")?.Value?.Trim();
                if (string.IsNullOrEmpty(chId) || !TryParseXmltvTime(startStr, out var start) || !TryParseXmltvTime(stopStr, out var stop))
                    continue;

                var title = prog.Element("title")?.Value?.Trim() ?? "";
                if (string.IsNullOrEmpty(title)) continue;
                var desc = prog.Element("desc")?.Value?.Trim() ?? "";

                if (!_byChannelId.TryGetValue(chId, out var list))
                {
                    list = new List<XmltvProgram>();
                    _byChannelId[chId] = list;
                }
                list.Add(new XmltvProgram { ChannelId = chId, Title = title, Description = desc, Start = start, Stop = stop });
                ProgramCount++;
            }

            foreach (var list in _byChannelId.Values)
                list.Sort((a, b) => a.Start.CompareTo(b.Start));

            SourceSummary = $"已加载 {label}（{_byChannelId.Count} 个频道 / {ProgramCount} 条节目）";
            return ProgramCount;
        }
        finally
        {
            if (gz != null) await gz.DisposeAsync();
        }
    }

    public (XmltvProgram? prev, XmltvProgram? current, XmltvProgram? next) MatchChannel(string? tvgId, string channelName, DateTimeOffset now)
    {
        List<XmltvProgram>? list = null;
        if (!string.IsNullOrWhiteSpace(tvgId) && _byChannelId.TryGetValue(tvgId.Trim(), out var byId))
            list = byId;
        else if (_byChannelId.TryGetValue(channelName.Trim(), out var byDirect))
            list = byDirect;
        else if (_displayNameToId.TryGetValue(channelName.Trim(), out var mappedId) && _byChannelId.TryGetValue(mappedId, out var byName))
            list = byName;

        if (list == null || list.Count == 0) return (null, null, null);

        XmltvProgram? prev = null, current = null, next = null;
        for (int i = 0; i < list.Count; i++)
        {
            var p = list[i];
            if (p.IsAiring(now))
            {
                current = p;
                if (i > 0) prev = list[i - 1];
                if (i + 1 < list.Count) next = list[i + 1];
                break;
            }
            if (p.Start > now)
            {
                next = p;
                if (i > 0) prev = list[i - 1];
                break;
            }
        }
        return (prev, current, next);
    }

    // v20 节目单问答：按时间窗查询全部节目（重叠即算），按开始时间排序。
    public List<XmltvProgram> QueryPrograms(DateTimeOffset from, DateTimeOffset to)
    {
        var result = new List<XmltvProgram>();
        foreach (var list in _byChannelId.Values)
        {
            foreach (var p in list)
            {
                if (p.Stop > from && p.Start < to) result.Add(p);
            }
        }
        result.Sort((a, b) => a.Start.CompareTo(b.Start));
        return result;
    }

    // v20：EPG 频道 id 对应的显示名（无则空串），供与本地频道名匹配。
    public string ChannelDisplayName(string channelId)
    {
        foreach (var kv in _displayNameToId)
        {
            if (string.Equals(kv.Value, channelId, StringComparison.OrdinalIgnoreCase))
                return kv.Key;
        }
        return "";
    }

    private static bool TryParseXmltvTime(string? raw, out DateTimeOffset dto)
    {
        dto = default;
        if (string.IsNullOrWhiteSpace(raw)) return false;
        var parts = raw.Split(' ', StringSplitOptions.RemoveEmptyEntries);
        var dtPart = parts[0];
        if (dtPart.Length < 12) return false;
        if (dtPart.Length == 12) dtPart += "00";
        if (dtPart.Length > 14) dtPart = dtPart[..14];

        if (!DateTime.TryParseExact(dtPart, "yyyyMMddHHmmss", CultureInfo.InvariantCulture, DateTimeStyles.None, out var dt))
            return false;

        TimeSpan offset = TimeZoneInfo.Local.GetUtcOffset(dt);
        if (parts.Length >= 2 && parts[1].Length == 5 && (parts[1][0] == '+' || parts[1][0] == '-'))
        {
            if (int.TryParse(parts[1].Substring(1, 2), out var hh) && int.TryParse(parts[1].Substring(3, 2), out var mm))
            {
                offset = new TimeSpan(hh, mm, 0);
                if (parts[1][0] == '-') offset = -offset;
            }
        }
        dto = new DateTimeOffset(dt, offset);
        return true;
    }
}
