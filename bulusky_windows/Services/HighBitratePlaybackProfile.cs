namespace BuluskyTV.Windows.Services;

public enum WindowsEngineRoute
{
    HardwareDirect,
    LibVlcCompat
}

public sealed record HighBitratePlaybackProfile(
    int VlcNetworkCachingMs = 8000,
    int VlcFileCachingMs = 5000,
    int LiveCachingMs = 3000,
    bool PreferHardwareDecoding = true,
    bool EnableSpdifOrHdmiPassthrough = false)
{
    public WindowsEngineRoute ChooseEngine(string url, string preferredMode = "AUTO")
    {
        var mode = (preferredMode ?? "AUTO").ToLowerInvariant();
        if (mode.Contains("vlc") || mode.Contains("compat")) return WindowsEngineRoute.LibVlcCompat;
        if (mode.Contains("hw") || mode.Contains("native")) return WindowsEngineRoute.HardwareDirect;

        var lower = (url ?? "").ToLowerInvariant();
        return lower.EndsWith(".mkv") || lower.EndsWith(".avi") || lower.EndsWith(".flv") || lower.StartsWith("rtsp://")
            ? WindowsEngineRoute.LibVlcCompat
            : WindowsEngineRoute.HardwareDirect;
    }

    public string[] BuildLibVlcOptions()
    {
        var opts = new List<string>
        {
            $"--network-caching={VlcNetworkCachingMs}",
            $"--file-caching={VlcFileCachingMs}",
            $"--live-caching={LiveCachingMs}"
        };
        if (PreferHardwareDecoding) opts.Add("--avcodec-hw=any");
        if (EnableSpdifOrHdmiPassthrough) opts.Add("--spdif");
        return opts.ToArray();
    }
}
