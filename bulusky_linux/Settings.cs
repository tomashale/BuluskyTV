using System.Text.Json;

namespace Bulusky.Linux;

public sealed class AppSettings
{
    public List<string> Subscriptions { get; set; } = new();
    public string EpgUrl { get; set; } = "";
    public bool SubscriptionAutoUpdate { get; set; } = true;
    public int SubscriptionUpdateIntervalHours { get; set; } = 6;
    public DateTime LastRefreshUtc { get; set; } = DateTime.MinValue;
    public bool AutoPruneDeadRoutes { get; set; } = true;
    public Dictionary<string, int> RouteFailCounts { get; set; } = new();
    public Dictionary<string, DateTime> PrunedRoutes { get; set; } = new();
    public List<string> FavoriteChannels { get; set; } = new();
    public List<string> WatchHistory { get; set; } = new();
    public int Volume { get; set; } = 80;
}

public static class SettingsStore
{
    private static readonly string Dir = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "Bulusky");
    private static readonly string FilePath = Path.Combine(Dir, "settings.json");

    public static AppSettings Load()
    {
        try
        {
            if (!File.Exists(FilePath)) return new AppSettings();
            return JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(FilePath)) ?? new AppSettings();
        }
        catch { return new AppSettings(); }
    }

    public static void Save(AppSettings settings)
    {
        Directory.CreateDirectory(Dir);
        var tmp = FilePath + ".tmp";
        if (File.Exists(FilePath)) File.Copy(FilePath, FilePath + ".bak", true);
        File.WriteAllText(tmp, JsonSerializer.Serialize(settings, new JsonSerializerOptions { WriteIndented = true }));
        File.Move(tmp, FilePath, true);
    }
}
