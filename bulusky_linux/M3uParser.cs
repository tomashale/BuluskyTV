namespace Bulusky.Linux;

public sealed record Channel(string Name, string Group, string Logo, string Url);

public static class M3uParser
{
    public static IReadOnlyList<Channel> Parse(string text)
    {
        var channels = new List<Channel>();
        string name = "", group = "", logo = "";
        foreach (var raw in text.Split('\n'))
        {
            var line = raw.Trim();
            if (line.StartsWith("#EXTINF", StringComparison.OrdinalIgnoreCase))
            {
                name = line[(line.LastIndexOf(',') + 1)..].Trim();
                group = Attr(line, "group-title");
                logo = Attr(line, "tvg-logo");
            }
            else if (line.Length > 0 && !line.StartsWith('#') && name.Length > 0)
            {
                channels.Add(new Channel(name, group, logo, line));
                name = group = logo = "";
            }
        }
        return channels;
    }

    private static string Attr(string line, string key)
    {
        var marker = key + "=\"";
        var start = line.IndexOf(marker, StringComparison.OrdinalIgnoreCase);
        if (start < 0) return "";
        start += marker.Length;
        var end = line.IndexOf('"', start);
        return end < 0 ? "" : line[start..end];
    }
}
