using System;
using System.Collections.Generic;
using System.IO;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Threading.Tasks;

namespace BuluskyTV.Windows.AI
{
    /// <summary>
    /// 2. 高级 AI 引擎配置（自带 Key / 自定义 Base URL，兼容 OpenAI / Gemini / DeepSeek / Ollama）
    /// </summary>
    public sealed class BuluskyAIConfig
    {
        public bool Enabled { get; set; } = false;
        public string BaseUrl { get; set; } = "https://api.openai.com/v1";
        public string ApiKey { get; set; } = string.Empty;
        public string Model { get; set; } = "gpt-4o-mini";

        private static string ConfigPath => Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "BuluskyTV",
            "ai_config.json"
        );

        public static BuluskyAIConfig Load()
        {
            try
            {
                if (!File.Exists(ConfigPath)) return new BuluskyAIConfig();
                var json = File.ReadAllText(ConfigPath);
                return JsonSerializer.Deserialize<BuluskyAIConfig>(json) ?? new BuluskyAIConfig();
            }
            catch
            {
                return new BuluskyAIConfig();
            }
        }

        public void Save()
        {
            var dir = Path.GetDirectoryName(ConfigPath);
            if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
            File.WriteAllText(ConfigPath, JsonSerializer.Serialize(this));
        }
    }

    public static class BuluskyAdvancedAIClient
    {
        private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(20) };

        public static async Task<string?> ChatAsync(string prompt, string system = "你是 Bulusky TV 影音助手，请简短精准回答。")
        {
            var cfg = BuluskyAIConfig.Load();
            if (!cfg.Enabled || string.IsNullOrWhiteSpace(cfg.ApiKey)) return null;

            try
            {
                var endpoint = cfg.BaseUrl.TrimEnd('/') + "/chat/completions";
                using var req = new HttpRequestMessage(HttpMethod.Post, endpoint);
                req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", cfg.ApiKey);

                var payload = new
                {
                    model = cfg.Model,
                    temperature = 0.2,
                    messages = new[]
                    {
                        new { role = "system", content = system },
                        new { role = "user", content = prompt }
                    }
                };
                req.Content = new StringContent(JsonSerializer.Serialize(payload), Encoding.UTF8, "application/json");

                using var resp = await Http.SendAsync(req);
                if (!resp.IsSuccessStatusCode) return null;

                var body = await resp.Content.ReadAsStringAsync();
                using var doc = JsonDocument.Parse(body);
                return doc.RootElement
                    .GetProperty("choices")[0]
                    .GetProperty("message")
                    .GetProperty("content")
                    .GetString();
            }
            catch
            {
                return null;
            }
        }
    }

    /// <summary>
    /// 3. 按需下载离线模型包管理器（不影响基础安装包体积）
    /// </summary>
    public sealed record BuluskyOfflineModelItem(
        string Id,
        string Name,
        string Description,
        string SizeLabel,
        string DownloadUrl,
        string FileName
    );

    public static class BuluskyOfflineModelManager
    {
        public static readonly IReadOnlyList<BuluskyOfflineModelItem> Catalog = new[]
        {
            new BuluskyOfflineModelItem(
                "whisper-tiny-q5",
                "离线字幕包（轻量版）",
                "Whisper Tiny 量化模型，适合快速实时字幕",
                "~31 MB",
                "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin",
                "ggml-tiny-q5_1.bin"
            ),
            new BuluskyOfflineModelItem(
                "whisper-base-q5",
                "离线字幕包（均衡版）",
                "Whisper Base 量化模型，识别准确率更高",
                "~57 MB",
                "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin",
                "ggml-base-q5_1.bin"
            )
        };

        public static string ModelsDir
        {
            get
            {
                var dir = Path.Combine(
                    Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                    "BuluskyTV",
                    "AIModels"
                );
                Directory.CreateDirectory(dir);
                return dir;
            }
        }

        public static string LocalPath(BuluskyOfflineModelItem item) => Path.Combine(ModelsDir, item.FileName);
        public static bool IsDownloaded(BuluskyOfflineModelItem item) => File.Exists(LocalPath(item));
        public static void Delete(BuluskyOfflineModelItem item)
        {
            var path = LocalPath(item);
            if (File.Exists(path)) File.Delete(path);
        }

        public static async Task<string?> DownloadAsync(BuluskyOfflineModelItem item)
        {
            var dest = LocalPath(item);
            var tmp = dest + ".part";
            try
            {
                using var http = new HttpClient { Timeout = TimeSpan.FromMinutes(10) };
                using var stream = await http.GetStreamAsync(item.DownloadUrl);
                using (var fs = File.Create(tmp))
                {
                    await stream.CopyToAsync(fs);
                }
                if (File.Exists(dest)) File.Delete(dest);
                File.Move(tmp, dest);
                return dest;
            }
            catch
            {
                if (File.Exists(tmp)) File.Delete(tmp);
                return null;
            }
        }
    }
}
