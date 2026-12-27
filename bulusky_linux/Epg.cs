using System.Globalization;
using System.Xml.Linq;

namespace Bulusky.Linux;

public sealed record Programme(string ChannelId, string Title, DateTimeOffset Start, DateTimeOffset Stop);

public static class EpgParser
{
    public static IReadOnlyList<Programme> Parse(string xml)
    {
        var doc = XDocument.Parse(xml);
        var list = new List<Programme>();
        foreach (var p in doc.Descendants("programme"))
        {
            var channel = (string?)p.Attribute("channel") ?? "";
            var title = p.Element("title")?.Value.Trim() ?? "";
            if (channel.Length == 0 || title.Length == 0) continue;
            if (TryTime((string?)p.Attribute("start"), out var start) &&
                TryTime((string?)p.Attribute("stop"), out var stop))
                list.Add(new Programme(channel, title, start, stop));
        }
        return list;
    }

    private static bool TryTime(string? value, out DateTimeOffset result)
    {
        result = default;
        if (string.IsNullOrWhiteSpace(value)) return false;
        var parts = value.Trim().Split(' ', StringSplitOptions.RemoveEmptyEntries);
        if (!DateTime.TryParseExact(parts[0], "yyyyMMddHHmmss", CultureInfo.InvariantCulture,
                DateTimeStyles.None, out var local)) return false;
        var offset = TimeSpan.Zero;
        if (parts.Length > 1 && parts[1].Length == 5 &&
            int.TryParse(parts[1][1..3], out var h) && int.TryParse(parts[1][3..5], out var m))
        {
            offset = new TimeSpan(h, m, 0);
            if (parts[1][0] == '-') offset = -offset;
        }
        result = new DateTimeOffset(local, offset);
        return true;
    }
}
