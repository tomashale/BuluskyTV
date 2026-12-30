using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Bulusky.Linux;

/// <summary>One mounted library source. Password is stored AES-GCM encrypted
/// (see <see cref="CredentialVault"/>), never in plain text.</summary>
public sealed class MountConfig
{
    public string Name { get; set; } = "";
    /// <summary>WebDAV | Emby | Jellyfin | FnOS | UGREEN | ZSpace | Local
    /// (SMB is listed in the form but not wired up and never saved).</summary>
    public string Kind { get; set; } = "WebDAV";
    public string Url { get; set; } = "";
    public string Username { get; set; } = "";
    public string PasswordEncrypted { get; set; } = "";
    /// <summary>Disabled mounts are kept but not scanned and their wall
    /// items are withdrawn. Old configs without the field default to true.</summary>
    public bool Enabled { get; set; } = true;
    /// <summary>TLS certificate verification for this mount only. UGREEN
    /// self-signed setups may turn it off; default stays on and old
    /// configs without the field are treated as on (never downgraded).</summary>
    public bool VerifyCert { get; set; } = true;
}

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
    public List<string> LikedMedia { get; set; } = new();
    public List<string> MediaHistory { get; set; } = new();
    public int Volume { get; set; } = 80;

    // Appearance: Glass (real acrylic where Avalonia supports it) / Normal
    // (solid) / System (follow OS theme variant).
    public string AppearanceMode { get; set; } = "Glass";
    public int GlassStrengthPercent { get; set; } = 85;

    // Smart decode: hard decode first, soft retry; per-channel memory of the
    // mode that last produced a picture (channel name -> "soft"/"hard").
    public bool HardwareDecodePreferred { get; set; } = true;

    // Playback & quality (settings category 1): quality only ever picks a
    // real existing route whose name carries that marker, never upscales;
    // buffer maps to the LibVLC network-caching option.
    public string PreferredQuality { get; set; } = "Auto"; // Auto|720|1080|2K|4K
    public string BufferMode { get; set; } = "Balanced"; // LowLatency|Balanced|Smooth
    public Dictionary<string, string> ChannelDecodeMode { get; set; } = new();

    public List<MountConfig> Mounts { get; set; } = new();

    // Hidden security & privacy: protected groups are invisible while locked.
    // Password is optional; only a salted hash is stored.
    public List<string> ProtectedGroups { get; set; } = new();
    public string PrivacyPasswordHash { get; set; } = "";
    public string PrivacyPasswordSalt { get; set; } = "";

    /// <summary>Action -> Avalonia Key name. User-customizable in settings.</summary>
    public Dictionary<string, string> Shortcuts { get; set; } = new();

    public string DeviceId { get; set; } = "";

    public static Dictionary<string, string> DefaultShortcuts() => new()
    {
        ["Fullscreen"] = "F11",
        ["PlayPause"] = "Space",
        ["Mute"] = "M",
        ["Favorite"] = "F",
        ["NextRoute"] = "L",
        ["PrevChannel"] = "Up",
        ["NextChannel"] = "Down",
        ["Stop"] = "S",
    };

    /// <summary>Fill defaults for fields added by newer versions; clamp ranges.</summary>
    public void Normalize()
    {
        Subscriptions ??= new(); FavoriteChannels ??= new(); WatchHistory ??= new();
        LikedMedia ??= new(); MediaHistory ??= new(); Mounts ??= new();
        ProtectedGroups ??= new(); RouteFailCounts ??= new(); PrunedRoutes ??= new();
        ChannelDecodeMode ??= new(); Shortcuts ??= new();
        foreach (var kv in DefaultShortcuts())
            if (!Shortcuts.ContainsKey(kv.Key)) Shortcuts[kv.Key] = kv.Value;
        if (AppearanceMode is not ("Glass" or "Normal" or "System")) AppearanceMode = "Glass";
        if (PreferredQuality is not ("Auto" or "720" or "1080" or "2K" or "4K"))
            PreferredQuality = "Auto";
        if (BufferMode is not ("LowLatency" or "Balanced" or "Smooth"))
            BufferMode = "Balanced";
        foreach (var mount in Mounts)
        {
            if (mount.Name is null) mount.Name = "";
            if (mount.Kind is null) mount.Kind = "WebDAV";
            if (mount.Url is null) mount.Url = "";
            if (mount.Username is null) mount.Username = "";
            if (mount.PasswordEncrypted is null) mount.PasswordEncrypted = "";
        }
        GlassStrengthPercent = Math.Clamp(GlassStrengthPercent, 0, 100);
        SubscriptionUpdateIntervalHours = Math.Clamp(SubscriptionUpdateIntervalHours, 1, 168);
        Volume = Math.Clamp(Volume, 0, 100);
        if (string.IsNullOrWhiteSpace(DeviceId)) DeviceId = Guid.NewGuid().ToString("N");
    }
}

/// <summary>
/// Encrypts mount passwords at rest with AES-256-GCM. The key lives in a
/// separate file next to settings.json with owner-only permissions (0600 on
/// Unix). This protects against casual disclosure of settings.json alone;
/// it is not a substitute for full-disk encryption.
/// </summary>
public static class CredentialVault
{
    public static string Encrypt(string plain, string keyFilePath)
    {
        if (string.IsNullOrEmpty(plain)) return "";
        var key = LoadOrCreateKey(keyFilePath);
        var nonce = RandomNumberGenerator.GetBytes(12);
        var plainBytes = Encoding.UTF8.GetBytes(plain);
        var cipher = new byte[plainBytes.Length];
        var tag = new byte[16];
        using var aes = new AesGcm(key, 16);
        aes.Encrypt(nonce, plainBytes, cipher, tag);
        return Convert.ToBase64String(nonce.Concat(tag).Concat(cipher).ToArray());
    }

    public static string Decrypt(string stored, string keyFilePath)
    {
        if (string.IsNullOrEmpty(stored)) return "";
        try
        {
            var raw = Convert.FromBase64String(stored);
            if (raw.Length < 28) return "";
            var key = LoadOrCreateKey(keyFilePath);
            var plain = new byte[raw.Length - 28];
            using var aes = new AesGcm(key, 16);
            aes.Decrypt(raw[..12], raw[28..], raw[12..28], plain);
            return Encoding.UTF8.GetString(plain);
        }
        catch { return ""; }
    }

    private static byte[] LoadOrCreateKey(string path)
    {
        try
        {
            if (File.Exists(path))
            {
                var existing = Convert.FromBase64String(File.ReadAllText(path).Trim());
                if (existing.Length == 32) return existing;
            }
        }
        catch { /* fall through and regenerate */ }
        if (File.Exists(path))
        {
            // Existing key is unreadable/wrong length: keep it aside for
            // manual recovery instead of silently destroying the only key
            // that could decrypt stored passwords.
            try
            {
                File.Move(path, path + ".corrupt-" +
                    DateTime.UtcNow.ToString("yyyyMMddHHmmss"));
            }
            catch { /* keep going */ }
        }
        var key = RandomNumberGenerator.GetBytes(32);
        var dir = Path.GetDirectoryName(path);
        if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
        File.WriteAllText(path, Convert.ToBase64String(key));
        try
        {
            if (OperatingSystem.IsLinux() || OperatingSystem.IsMacOS())
                File.SetUnixFileMode(path, UnixFileMode.UserRead | UnixFileMode.UserWrite);
        }
        catch { /* permissions are best-effort */ }
        return key;
    }
}

public static class SettingsStore
{
    private static readonly string Dir = Path.Combine(ConfigRoot(), "Bulusky");

    private static string ConfigRoot()
    {
        var xdg = Environment.GetEnvironmentVariable("XDG_CONFIG_HOME");
        if (!string.IsNullOrWhiteSpace(xdg)) return xdg;
        var appData = Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData);
        if (!string.IsNullOrWhiteSpace(appData)) return appData;
        // GetFolderPath can return "" when ~/.config does not exist yet.
        var home = Environment.GetEnvironmentVariable("HOME");
        return string.IsNullOrWhiteSpace(home)
            ? AppContext.BaseDirectory
            : Path.Combine(home, ".config");
    }
    private static readonly string FilePath = Path.Combine(Dir, "settings.json");
    public static string ConfigDir => Dir;
    public static string KeyFilePath => Path.Combine(Dir, "vault.key");

    /// <summary>True when the on-disk file existed but could not be parsed
    /// (and no usable backup). Save() then preserves the corrupt file aside
    /// instead of silently overwriting the user's only copy.</summary>
    public static bool LoadFailed { get; private set; }

    /// <summary>True when settings were recovered from settings.json.bak
    /// because the main file was corrupt. The next Save must not copy the
    /// corrupt main file over the good backup (audit P0: backup clobber).</summary>
    public static bool RecoveredFromBackup { get; private set; }

    public static AppSettings Load()
    {
        LoadFailed = false;
        RecoveredFromBackup = false;
        var main = TryLoad(FilePath);
        if (main is not null) { main.Normalize(); return main; }
        if (File.Exists(FilePath))
        {
            var backup = TryLoad(FilePath + ".bak");
            if (backup is not null)
            {
                RecoveredFromBackup = true;
                backup.Normalize();
                return backup;
            }
            LoadFailed = true;
        }
        var fresh = new AppSettings();
        fresh.Normalize();
        return fresh;
    }

    private static AppSettings? TryLoad(string path)
    {
        try
        {
            if (!File.Exists(path)) return null;
            return JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(path));
        }
        catch { return null; }
    }

    public static void Save(AppSettings settings)
    {
        settings.Normalize();
        Directory.CreateDirectory(Dir);
        if (LoadFailed && File.Exists(FilePath))
        {
            // Never destroy an unparseable config: keep it for manual recovery.
            var aside = FilePath + ".corrupt-" + DateTime.UtcNow.ToString("yyyyMMddHHmmss");
            try { File.Move(FilePath, aside); } catch { /* keep going */ }
            LoadFailed = false;
        }
        var tmp = FilePath + ".tmp";
        // Only a parseable main file may become the backup. A corrupt main
        // (or one we just recovered around) never overwrites a good .bak.
        if (File.Exists(FilePath) && TryLoad(FilePath) is not null)
            File.Copy(FilePath, FilePath + ".bak", true);
        else if (RecoveredFromBackup && File.Exists(FilePath))
        {
            var aside = FilePath + ".corrupt-" + DateTime.UtcNow.ToString("yyyyMMddHHmmss");
            try { File.Move(FilePath, aside); } catch { /* keep going */ }
        }
        RecoveredFromBackup = false;
        var json = JsonSerializer.Serialize(settings,
            new JsonSerializerOptions { WriteIndented = true });
        using (var fs = new FileStream(tmp, FileMode.Create, FileAccess.Write))
        {
            var bytes = Encoding.UTF8.GetBytes(json);
            fs.Write(bytes, 0, bytes.Length);
            fs.Flush(flushToDisk: true);
        }
        File.Move(tmp, FilePath, true);
    }
}
