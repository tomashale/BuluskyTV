using System.Security.Cryptography;
using System.Text;

namespace Bulusky.Linux;

/// <summary>
/// Hidden security &amp; privacy gate.
/// - The section is invisible until F9 is pressed 5 times within 3 seconds
///   on the settings page.
/// - Password is optional (user decides); only a salted hash is stored.
/// - While locked, protected-group channels never appear in live list,
///   search, favorites or history.
/// - Switching from a protected channel to a normal channel auto-locks.
/// </summary>
public sealed class PrivacyGate
{
    private readonly List<DateTime> _presses = new();
    public bool SectionRevealed { get; private set; }
    public bool Unlocked { get; private set; }

    /// <summary>Register one F9 press on the settings page. Returns true when
    /// this press completes the 5-in-3-seconds trigger.</summary>
    public bool RegisterTriggerPress(DateTime utcNow)
    {
        _presses.RemoveAll(t => utcNow - t > TimeSpan.FromSeconds(3));
        _presses.Add(utcNow);
        if (_presses.Count >= 5)
        {
            _presses.Clear();
            SectionRevealed = true;
            return true;
        }
        return false;
    }

    /// <summary>Hide the section again. Unlock state is kept so protected
    /// channels stay visible in Live until auto-lock (protected -> normal
    /// switch) or manual lock.</summary>
    public void HideSection() => SectionRevealed = false;

    public bool TryUnlock(AppSettings settings, string? password)
    {
        if (settings.PrivacyPasswordHash.Length == 0)
        {
            Unlocked = true; // no password set: trigger alone unlocks
            return true;
        }
        if (password is null) return false;
        Unlocked = VerifyPassword(settings, password);
        return Unlocked;
    }

    public void Lock() => Unlocked = false;

    /// <summary>Call when playback switches channels. Returns true if this
    /// switch auto-locked (protected -> normal).</summary>
    public bool OnChannelSwitch(AppSettings settings, MergedChannel? from, MergedChannel? to)
    {
        if (!Unlocked) return false;
        if (from is not null && to is not null &&
            IsProtected(settings, from) && !IsProtected(settings, to))
        {
            Lock();
            return true;
        }
        return false;
    }

    public static bool IsProtected(AppSettings settings, MergedChannel channel) =>
        settings.ProtectedGroups.Any(g =>
            string.Equals(g.Trim(), channel.Group.Trim(), StringComparison.OrdinalIgnoreCase));

    public static bool IsProtectedName(AppSettings settings, IEnumerable<MergedChannel> all, string name)
    {
        var match = all.FirstOrDefault(c =>
            string.Equals(c.Name, name, StringComparison.OrdinalIgnoreCase));
        return match is not null && IsProtected(settings, match);
    }

    /// <summary>Filter a name list (favorites/history) while locked.</summary>
    public List<string> VisibleNames(AppSettings settings, IEnumerable<MergedChannel> all, IEnumerable<string> names)
    {
        if (Unlocked) return names.ToList();
        var allList = all.ToList();
        return names.Where(n => !IsProtectedName(settings, allList, n)).ToList();
    }

    public bool ChannelVisible(AppSettings settings, MergedChannel channel) =>
        Unlocked || !IsProtected(settings, channel);

    // ---- password hashing (PBKDF2-HMAC-SHA256, salted) ----
    public static void SetPassword(AppSettings settings, string? password)
    {
        if (string.IsNullOrEmpty(password))
        {
            settings.PrivacyPasswordHash = "";
            settings.PrivacyPasswordSalt = "";
            return;
        }
        var salt = RandomNumberGenerator.GetBytes(16);
        settings.PrivacyPasswordSalt = Convert.ToBase64String(salt);
        settings.PrivacyPasswordHash = Convert.ToBase64String(Hash(password, salt));
    }

    public static bool VerifyPassword(AppSettings settings, string password)
    {
        try
        {
            var salt = Convert.FromBase64String(settings.PrivacyPasswordSalt);
            var expected = Convert.FromBase64String(settings.PrivacyPasswordHash);
            var actual = Hash(password, salt);
            return CryptographicOperations.FixedTimeEquals(actual, expected);
        }
        catch { return false; }
    }

    private static byte[] Hash(string password, byte[] salt) =>
        Rfc2898DeriveBytes.Pbkdf2(Encoding.UTF8.GetBytes(password), salt,
            210_000, HashAlgorithmName.SHA256, 32);
}
