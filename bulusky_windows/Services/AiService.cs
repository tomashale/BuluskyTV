using System;
using System.Collections.Generic;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;

namespace BuluskyTV.Windows.Services;

// v19 AI 接口层（v18 基础上补齐豆包/Gemini/Muse 等预设）：OpenAI 兼容协议（POST {BaseUrl}/chat/completions）。
// 换服务商只改配置（接口地址 / API Key / 模型名），调用方不感知服务商差异。
// API Key 只放 Authorization 头，绝不写入日志/异常信息。
public sealed class AiConfig
{
    public bool Enabled { get; set; }
    public int ProviderIndex { get; set; }
    public string BaseUrl { get; set; } = "";
    public string ApiKey { get; set; } = ""; // 内存明文，落盘 DPAPI 加密（见 MainWindow.SaveSettingsToDisk）
    public string Model { get; set; } = "";
}

public sealed class AiPreset
{
    public string Name { get; init; } = "";
    public string BaseUrl { get; init; } = "";
    public string Model { get; init; } = "";
    public bool KeyOptional { get; init; }
    public string Hint { get; init; } = "";
    public string ModelPlaceholder { get; init; } = ""; // 模型框占位提示（如豆包 ep-xxxx）
}

public sealed class AiResult
{
    public bool Ok { get; init; }
    public string Text { get; init; } = "";    // 成功时模型返回文本
    public string Message { get; init; } = ""; // 中文成功/失败说明（不含 Key）
    public static AiResult Success(string text, string message) => new() { Ok = true, Text = text, Message = message };
    public static AiResult Fail(string message) => new() { Ok = false, Message = message };
}

public static class AiService
{
    // 顺序与 MainWindow.xaml 的 AiProviderCombo 必须一一对应。
    // 老版本（v18）保存的 ProviderIndex 顺序不同，加载时由 InferProviderIndex 按已存 接口地址 纠正。
    public static readonly AiPreset[] Presets =
    {
        new() { Name = "豆包（火山方舟）", BaseUrl = "https://ark.cn-beijing.volces.com/api/v3", Model = "ep-xxxx", ModelPlaceholder = "推理接入点 ID，如 ep-2024xxxxxx-xxxxx", Hint = "豆包走火山方舟：到火山引擎控制台「火山方舟」创建 API Key，并创建推理接入点（选豆包模型），把接入点 ID（ep-xxxx）填到下方模型名处替换占位 ep-xxxx，Key 粘贴到 API Key 框。只填模型名（如 doubao-...）通常不能直接调用。" },
        new() { Name = "DeepSeek", BaseUrl = "https://api.deepseek.com/v1", Model = "deepseek-chat", ModelPlaceholder = "如 deepseek-chat", Hint = "在 platform.deepseek.com 创建 API Key 后粘贴到下方，模型默认 deepseek-chat。" },
        new() { Name = "ChatGPT (OpenAI)", BaseUrl = "https://api.openai.com/v1", Model = "gpt-4o-mini", ModelPlaceholder = "如 gpt-4o-mini", Hint = "ChatGPT 的 API 与网页版账号分开计费：在 platform.openai.com 创建 API Key 后粘贴到下方，模型默认 gpt-4o-mini。" },
        new() { Name = "Gemini (Google)", BaseUrl = "https://generativelanguage.googleapis.com/v1beta/openai", Model = "gemini-2.0-flash", ModelPlaceholder = "如 gemini-2.0-flash", Hint = "在 Google AI Studio（aistudio.google.com）创建 API Key 后粘贴到下方；走 Google 官方 OpenAI 兼容层，接口地址 已含 /v1beta/openai，不要再加 /v1，模型默认 gemini-2.0-flash。" },
        new() { Name = "Muse (Anthropic)", BaseUrl = "https://api.anthropic.com/v1", Model = "claude-sonnet-4-5", ModelPlaceholder = "如 claude-sonnet-4-5", Hint = "在 Anthropic 控制台（console.anthropic.com）创建 API Key 后粘贴到下方；走 Anthropic OpenAI 兼容层，模型默认 claude-sonnet-4-5，请求会自动带 anthropic-version 头。" },
        new() { Name = "通义千问", BaseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1", Model = "qwen-plus", ModelPlaceholder = "如 qwen-plus", Hint = "在阿里云百炼控制台创建 API Key 后粘贴到下方。" },
        new() { Name = "智谱 GLM", BaseUrl = "https://open.bigmodel.cn/api/paas/v4", Model = "glm-4-flash", ModelPlaceholder = "如 glm-4-flash", Hint = "在 open.bigmodel.cn 创建 API Key 后粘贴到下方。" },
        new() { Name = "本地 Ollama（免 Key）", BaseUrl = "http://localhost:11434/v1", Model = "llama3.1", ModelPlaceholder = "如 llama3.1", KeyOptional = true, Hint = "先在本机安装 Ollama 并拉取模型（如 ollama pull llama3.1），无需 API Key，数据不出本机。" },
        new() { Name = "自定义", BaseUrl = "", Model = "", ModelPlaceholder = "任意 OpenAI 兼容服务的模型名", Hint = "填写任意 OpenAI 兼容服务的 接口地址 与模型名。" },
    };

    // 按已保存的 接口地址 反推预设下标：纠正 v18 旧下标顺序、以及手动改过地址的情况。
    // 匹配不到返回 -1（保持原下标，如自定义服务）。
    public static int InferProviderIndex(string? baseUrl)
    {
        string? b = NormalizeBaseUrl(baseUrl);
        if (b == null) return -1;
        for (int i = 0; i < Presets.Length; i++)
        {
            string presetBase = Presets[i].BaseUrl;
            if (presetBase.Length > 0 && string.Equals(b, presetBase, StringComparison.OrdinalIgnoreCase))
                return i;
        }
        // 同域名但路径略有出入（如用户多写了尾段）时按域名兜底匹配已知服务商
        if (Uri.TryCreate(b, UriKind.Absolute, out Uri? uri) && uri != null)
        {
            string host = uri.Host.ToLowerInvariant();
            for (int i = 0; i < Presets.Length; i++)
            {
                if (Presets[i].BaseUrl.Length == 0) continue;
                if (Uri.TryCreate(Presets[i].BaseUrl, UriKind.Absolute, out Uri? pu) && pu != null
                    && string.Equals(host, pu.Host, StringComparison.OrdinalIgnoreCase)
                    && !IsLocalEndpoint(b))
                    return i;
            }
        }
        return -1;
    }

    public static bool IsLocalEndpoint(string? baseUrl)
    {
        string b = (baseUrl ?? "").Trim().ToLowerInvariant();
        return b.Contains("localhost") || b.Contains("127.0.0.1") || b.Contains("[::1]");
    }

    // 配置完整性校验（中文原因）。requireEnabled=false 时供「测试连接」在未启用状态下使用。
    public static string? Validate(AiConfig cfg, bool requireEnabled)
    {
        if (requireEnabled && !cfg.Enabled) return "AI 接口未启用：请到 设置 → 网络与缓存 → AI接口 打开启用开关。";
        if (string.IsNullOrWhiteSpace(cfg.BaseUrl)) return "AI 接口未配置 接口地址：请到 设置 → 网络与缓存 → AI接口 填写。";
        if (string.IsNullOrWhiteSpace(cfg.Model)) return "AI 接口未配置模型名：请到 设置 → 网络与缓存 → AI接口 填写。";
        if (string.Equals(cfg.Model.Trim(), "ep-xxxx", StringComparison.OrdinalIgnoreCase))
            return "豆包模型名还是占位 ep-xxxx：请到火山方舟控制台创建推理接入点，把真实接入点 ID（ep-开头）填到模型名处。";
        bool keyOptional = IsLocalEndpoint(cfg.BaseUrl)
            || (cfg.ProviderIndex >= 0 && cfg.ProviderIndex < Presets.Length && Presets[cfg.ProviderIndex].KeyOptional);
        if (!keyOptional && string.IsNullOrWhiteSpace(cfg.ApiKey))
            return "AI 接口未配置 API Key：请到 设置 → 网络与缓存 → AI接口 粘贴你自己的 Key。";
        if (NormalizeBaseUrl(cfg.BaseUrl) == null)
            return "接口地址 格式不对：应为服务商给出的 OpenAI 兼容地址（如 https://api.deepseek.com/v1、Gemini 的 .../v1beta/openai、本地 Ollama 的 http://localhost:11434/v1）。";
        return null;
    }

    // 规范化 接口地址：补协议、去掉误填的 /chat/completions 后缀与尾部斜杠。非法返回 null。
    public static string? NormalizeBaseUrl(string? raw)
    {
        string b = (raw ?? "").Trim().TrimEnd('/');
        if (b.Length == 0) return null;
        if (!b.Contains("://"))
            b = (IsLocalEndpoint(b) ? "http://" : "https://") + b;
        if (b.EndsWith("/chat/completions", StringComparison.OrdinalIgnoreCase))
            b = b[..^"/chat/completions".Length].TrimEnd('/');
        if (!Uri.TryCreate(b, UriKind.Absolute, out Uri? uri) || uri == null) return null;
        if (uri.Scheme != "http" && uri.Scheme != "https") return null;
        if (string.IsNullOrWhiteSpace(uri.Host)) return null;
        return b;
    }

    // 测试连接：真发最小 chat/completions 请求，成功/失败都如实中文返回，不假成功。
    public static async Task<AiResult> TestConnectionAsync(AiConfig cfg, CancellationToken ct = default)
    {
        string? err = Validate(cfg, requireEnabled: false);
        if (err != null) return AiResult.Fail(err);
        AiResult r = await ChatAsync(cfg, "你是连接测试助手，只回复两个字：正常", "ping", maxTokens: 16, timeoutSeconds: 20, ct);
        return r.Ok
            ? AiResult.Success(r.Text, $"连接成功：服务商已响应，模型 {cfg.Model} 可用。")
            : r;
    }

    public static async Task<AiResult> ChatAsync(AiConfig cfg, string systemPrompt, string userPrompt,
        int maxTokens = 800, int timeoutSeconds = 60, CancellationToken ct = default)
    {
        string? err = Validate(cfg, requireEnabled: false);
        if (err != null) return AiResult.Fail(err);
        string baseUrl = NormalizeBaseUrl(cfg.BaseUrl)!;
        using var timeoutCts = new CancellationTokenSource(TimeSpan.FromSeconds(timeoutSeconds));
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(ct, timeoutCts.Token);
        try
        {
            using var http = new HttpClient { Timeout = Timeout.InfiniteTimeSpan };
            using var req = new HttpRequestMessage(HttpMethod.Post, baseUrl + "/chat/completions");
            if (!string.IsNullOrWhiteSpace(cfg.ApiKey))
                req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", cfg.ApiKey.Trim());
            // Anthropic OpenAI 兼容层：除 Bearer 外带上 anthropic-version 头（按域名判断，自定义填同一地址也生效）。
            // Gemini 兼容层无需特殊头，路径为 {BaseUrl}/chat/completions，Base 已含 /v1beta/openai，不再拼 /v1。
            if (Uri.TryCreate(baseUrl, UriKind.Absolute, out Uri? baseUri) && baseUri != null
                && string.Equals(baseUri.Host, "api.anthropic.com", StringComparison.OrdinalIgnoreCase))
                req.Headers.TryAddWithoutValidation("anthropic-version", "2023-06-01");
            var payload = new
            {
                model = cfg.Model.Trim(),
                messages = new[]
                {
                    new { role = "system", content = systemPrompt },
                    new { role = "user", content = userPrompt },
                },
                temperature = 0.2,
                max_tokens = maxTokens,
                stream = false,
            };
            req.Content = new StringContent(JsonSerializer.Serialize(payload), Encoding.UTF8, "application/json");
            using HttpResponseMessage resp = await http.SendAsync(req, linked.Token);
            string body = await resp.Content.ReadAsStringAsync(linked.Token);
            if (!resp.IsSuccessStatusCode)
                return AiResult.Fail(DescribeHttpError(resp.StatusCode, body));
            string? text = ExtractContent(body);
            if (string.IsNullOrWhiteSpace(text))
                return AiResult.Fail("服务商已响应，但返回内容为空或格式不是 OpenAI 兼容格式，请确认 接口地址 与模型名。");
            return AiResult.Success(text.Trim(), "AI 已响应。");
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            return AiResult.Fail("已取消本次 AI 请求。");
        }
        catch (OperationCanceledException)
        {
            return AiResult.Fail($"AI 请求超时（{timeoutSeconds} 秒无响应）：请检查网络、接口地址，或本地 Ollama 是否已启动。");
        }
        catch (HttpRequestException ex)
        {
            return AiResult.Fail("连不上 AI 服务：" + DescribeNetworkError(ex));
        }
        catch (Exception ex) when (ex is UriFormatException or InvalidOperationException)
        {
            return AiResult.Fail("接口地址 无法使用，请检查地址格式（服务商给出的 OpenAI 兼容地址）。");
        }
    }

    private static string? ExtractContent(string body)
    {
        try
        {
            using JsonDocument doc = JsonDocument.Parse(body);
            JsonElement root = doc.RootElement;
            if (root.TryGetProperty("choices", out JsonElement choices)
                && choices.ValueKind == JsonValueKind.Array && choices.GetArrayLength() > 0)
            {
                JsonElement first = choices[0];
                if (first.TryGetProperty("message", out JsonElement msg)
                    && msg.TryGetProperty("content", out JsonElement content)
                    && content.ValueKind == JsonValueKind.String)
                    return content.GetString();
                if (first.TryGetProperty("text", out JsonElement textEl)
                    && textEl.ValueKind == JsonValueKind.String)
                    return textEl.GetString();
            }
        }
        catch { }
        return null;
    }

    private static string DescribeHttpError(HttpStatusCode code, string body)
    {
        string serverMsg = ExtractServerError(body);
        string suffix = ""; // v45: provider raw text not shown to user
        return code switch
        {
            HttpStatusCode.Unauthorized => "API Key 无效或未授权：请确认 Key 填对、未过期，且与所选服务商对应。" + suffix,
            HttpStatusCode.Forbidden => "被服务商拒绝：可能是 Key 权限不足、余额/额度问题或地区限制。" + suffix,
            HttpStatusCode.NotFound => "地址或模型不存在：请确认 接口地址 与模型名（Gemini 的 Base 应以 /v1beta/openai 结尾、不要再加 /v1；豆包模型名应填推理接入点 ID ep-xxxx）。" + suffix,
            HttpStatusCode.TooManyRequests => "请求太频繁或额度不足：稍后再试，或检查账户余额。" + suffix,
            HttpStatusCode.BadRequest => "请求被拒绝：多为模型名不对或参数不被该服务商支持。" + suffix,
            _ => (int)code >= 500
                ? $"AI 服务商内部错误：稍后再试。" + suffix
                : "AI 请求失败，请检查接口地址与 Key 后重试。" ,
        };
    }

    private static string ExtractServerError(string body)
    {
        try
        {
            using JsonDocument doc = JsonDocument.Parse(body);
            if (doc.RootElement.TryGetProperty("error", out JsonElement e))
            {
                if (e.ValueKind == JsonValueKind.Object
                    && e.TryGetProperty("message", out JsonElement m)
                    && m.ValueKind == JsonValueKind.String)
                {
                    string s = (m.GetString() ?? "").Trim();
                    return s.Length > 120 ? s[..120] : s;
                }
                if (e.ValueKind == JsonValueKind.String)
                {
                    string s = (e.GetString() ?? "").Trim();
                    return s.Length > 120 ? s[..120] : s;
                }
            }
        }
        catch { }
        return "";
    }

    private static string DescribeNetworkError(HttpRequestException ex)
    {
        string m = ex.Message ?? "";
        if (m.Contains("Name or service not known", StringComparison.OrdinalIgnoreCase)
            || m.Contains("No such host", StringComparison.OrdinalIgnoreCase)
            || m.Contains("nodename", StringComparison.OrdinalIgnoreCase))
            return "域名解析失败，接口地址 可能写错或当前无网络。";
        if (m.Contains("Connection refused", StringComparison.OrdinalIgnoreCase)
            || m.Contains("actively refused", StringComparison.OrdinalIgnoreCase))
            return "连接被拒绝：本地服务（如 Ollama）可能未启动，或端口不对。";
        if (m.Contains("SSL", StringComparison.OrdinalIgnoreCase)
            || m.Contains("certificate", StringComparison.OrdinalIgnoreCase))
            return "HTTPS 证书校验失败，请确认 接口地址 是服务商官方地址。";
        return "网络请求失败，请检查网络与 接口地址 后重试。";
    }

    // 解析 AI 返回的标题清单：每行一个标题，兼容编号/项目符号/JSON 数组，本地再与真实库匹配。
    public static List<string> ParseTitleLines(string text)
    {
        var list = new List<string>();
        if (string.IsNullOrWhiteSpace(text)) return list;
        string t = text.Trim();
        if (t.StartsWith("["))
        {
            try
            {
                using JsonDocument doc = JsonDocument.Parse(t);
                if (doc.RootElement.ValueKind == JsonValueKind.Array)
                {
                    foreach (JsonElement el in doc.RootElement.EnumerateArray())
                    {
                        if (el.ValueKind == JsonValueKind.String)
                        {
                            string s = (el.GetString() ?? "").Trim();
                            if (s.Length > 0) list.Add(s);
                        }
                        else if (el.ValueKind == JsonValueKind.Object
                                 && el.TryGetProperty("title", out JsonElement titleEl)
                                 && titleEl.ValueKind == JsonValueKind.String)
                        {
                            string s = (titleEl.GetString() ?? "").Trim();
                            if (s.Length > 0) list.Add(s);
                        }
                    }
                    if (list.Count > 0) return list;
                }
            }
            catch { }
        }
        foreach (string rawLine in t.Split('\n'))
        {
            string line = rawLine.Trim().Trim('`', '"', '\'', '《', '》');
            // 去掉 "1. " "1、" "- " "• " 等前缀
            int i = 0;
            while (i < line.Length && (char.IsDigit(line[i]) || line[i] == '.' || line[i] == '、'
                   || line[i] == '-' || line[i] == '•' || line[i] == '*' || line[i] == ' ')) i++;
            if (i > 0 && i < line.Length) line = line[i..].Trim().Trim('"', '\'', '《', '》');
            if (line.Length == 0 || line.Length > 120) continue;
            if (line.StartsWith("```")) continue;
            list.Add(line);
        }
        return list;
    }
}
