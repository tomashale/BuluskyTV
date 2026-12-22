namespace BuluskyTV.Windows.Services;

public sealed record TxtLiveChannel(string Name, string Url, string Group = "默认分组");

public static class TxtLiveParser
{
    private static bool IsPlayableUrl(string url)
    {
        var lower = (url ?? "").Trim().ToLowerInvariant();
        return lower.StartsWith("http://") || lower.StartsWith("https://")
            || lower.StartsWith("rtsp://") || lower.StartsWith("rtmp://")
            || lower.StartsWith("udp://") || lower.StartsWith("rtp://");
    }

    public static List<TxtLiveChannel> Parse(string rawText)
    {
        var cleaned = (rawText ?? "").TrimStart('\uFEFF');
        var currentGroup = "默认分组";
        var channels = new List<TxtLiveChannel>();
        var seen = new HashSet<string>(StringComparer.Ordinal);

        foreach (var rawLine in cleaned.Split(new[] { "\r\n", "\n", "\r" }, StringSplitOptions.None))
        {
            var line = rawLine.Trim();
            if (string.IsNullOrEmpty(line) || line.StartsWith("//") || (line.StartsWith("#") && !line.Contains("#genre#", StringComparison.OrdinalIgnoreCase)))
                continue;

            var norm = line.Replace('，', ',');
            var idx = norm.IndexOf(',');
            if (idx < 0) continue;

            var name = norm[..idx].Trim();
            var value = norm[(idx + 1)..].Trim();
            if (value.Equals("#genre#", StringComparison.OrdinalIgnoreCase))
            {
                currentGroup = string.IsNullOrEmpty(name) ? "默认分组" : name;
                continue;
            }
            foreach (var part in value.Split('#'))
            {
                var url = part.Trim();
                if (!IsPlayableUrl(url)) continue;
                if (seen.Add($"{name}|{url}"))
                    channels.Add(new TxtLiveChannel(string.IsNullOrEmpty(name) ? url : name, url, currentGroup));
            }
        }
        return channels;
    }
}
