using System;
using System.Globalization;
using System.IO;
using System.Net.Http;
using System.Text.Json;
using System.Threading.Tasks;

namespace BuluskyTV.Windows.I18n
{
    public sealed class BuluskyLanguageConfig
    {
        public string SelectedLanguage { get; set; } = "auto_ip";
        public string? ResolvedIpLanguage { get; set; }
    }

    public static class BuluskyLanguageManager
    {
        private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(5) };

        private static string ConfigPath => Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "BuluskyTV",
            "language.json"
        );

        public static BuluskyLanguageConfig Load()
        {
            try
            {
                if (!File.Exists(ConfigPath)) return new BuluskyLanguageConfig();
                var json = File.ReadAllText(ConfigPath);
                return JsonSerializer.Deserialize<BuluskyLanguageConfig>(json) ?? new BuluskyLanguageConfig();
            }
            catch
            {
                return new BuluskyLanguageConfig();
            }
        }

        public static void Save(BuluskyLanguageConfig cfg)
        {
            var dir = Path.GetDirectoryName(ConfigPath);
            if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
            File.WriteAllText(ConfigPath, JsonSerializer.Serialize(cfg));
        }

        public static string MapCountryCode(string countryCode) => countryCode.Trim().ToUpperInvariant() switch
        {
            "CN" => "zh-Hans",
            "TW" or "HK" or "MO" => "zh-Hant",
            "JP" => "ja",
            "KR" => "ko",
            "DE" or "AT" or "CH" or "LI" or "LU" => "de",
            "ES" or "MX" or "AR" or "CO" or "CL" or "PE" or "VE" or "EC" or "GT" or "CU" or "BO" or "DO" or "HN" or "PY" or "SV" or "NI" or "CR" or "PA" or "UY" => "es",
            "FR" or "BE" or "MC" => "fr",
            "PT" or "BR" or "AO" or "MZ" => "pt",
            "RU" or "BY" or "KZ" => "ru",
            "IT" or "SM" => "it",
            _ => "en"
        };

        public static string GetEffectiveLanguageTag()
        {
            var cfg = Load();
            return cfg.SelectedLanguage switch
            {
                "auto_ip" => cfg.ResolvedIpLanguage ?? CultureInfo.CurrentUICulture.Name,
                "system" => CultureInfo.CurrentUICulture.Name,
                _ => cfg.SelectedLanguage
            };
        }

        public static async Task<string> RefreshByIPIfNeededAsync()
        {
            var cfg = Load();
            if (cfg.SelectedLanguage != "auto_ip") return GetEffectiveLanguageTag();

            try
            {
                var code = (await Http.GetStringAsync("https://ipapi.co/country/")).Trim();
                if (code.Length == 2)
                {
                    cfg.ResolvedIpLanguage = MapCountryCode(code);
                    Save(cfg);
                    return cfg.ResolvedIpLanguage;
                }
            }
            catch
            {
                // 网络超时或离线时保持系统语言
            }

            return GetEffectiveLanguageTag();
        }
    }
}
