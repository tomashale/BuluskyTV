using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Bulusky.Linux;

/// <summary>
/// LAN QR sync, protocol bulusky-sync/1 (see SYNC-PROTOCOL.txt in repo root).
/// No cloud: receiver shows a QR + 6-digit pair code, sender pushes an
/// AES-256-GCM encrypted payload (PBKDF2-HMAC-SHA256, 210000 iterations)
/// over plain HTTP on the LAN. Pair code is one-time, expires in 5 minutes.
/// Privacy password hash is never synced.
/// </summary>
public sealed class SyncPayload
{
    public int Version { get; set; } = 1;
    public string DeviceName { get; set; } = "";
    public long SentAtUnix { get; set; }
    public List<string> SubscriptionSources { get; set; } = new();
    public List<SyncMount> Mounts { get; set; } = new();
    public List<string> WatchHistory { get; set; } = new();
    public List<string> SearchHistory { get; set; } = new();
    public SyncAppearance? Appearance { get; set; }
}

public sealed class SyncMount
{
    public string Type { get; set; } = "";
    public string Url { get; set; } = "";
    public string Username { get; set; } = "";
    public string Password { get; set; } = "";
    public string Label { get; set; } = "";
}

public sealed class SyncAppearance
{
    public int AppearanceModeIndex { get; set; }
    public int GlassStrengthPercent { get; set; } = 85;
    public bool HardwareDecode { get; set; } = true;
}

public sealed record SyncMergeResult(int AddedSubscriptions, int AddedMounts,
    int UpdatedMounts, int SkippedMounts);

public static class SyncLogic
{
    public const string Endpoint = "/bulusky-sync/v1/push";
    public const int PreferredPort = 9979;
    private static readonly byte[] Aad = Encoding.ASCII.GetBytes("bulusky-sync/1");
    private static readonly JsonSerializerOptions JsonOpts = new() { PropertyNameCaseInsensitive = true };

    public static string NewPairCode() =>
        RandomNumberGenerator.GetInt32(0, 1_000_000).ToString("D6");

    public static string QrContent(string host, int port, string pairCode, long expiresAtUnix) =>
        JsonSerializer.Serialize(new
        {
            app = "bulusky",
            kind = "sync-receive",
            version = 1,
            protocol = "bulusky-sync/1",
            host,
            port,
            pairCode,
            expiresAtUnix,
            endpoint = Endpoint,
        });

    public static string LocalLanIPv4()
    {
        try
        {
            foreach (var addr in Dns.GetHostAddresses(Dns.GetHostName()))
                if (addr.AddressFamily == AddressFamily.InterNetwork &&
                    !IPAddress.IsLoopback(addr))
                    return addr.ToString();
        }
        catch { /* fall through */ }
        return "127.0.0.1";
    }

    public static SyncPayload BuildPayload(AppSettings settings, string deviceName)
    {
        var payload = new SyncPayload
        {
            DeviceName = deviceName,
            SentAtUnix = DateTimeOffset.UtcNow.ToUnixTimeSeconds(),
            SubscriptionSources = settings.Subscriptions.ToList(),
            WatchHistory = settings.WatchHistory.Take(100).ToList(),
            Appearance = new SyncAppearance
            {
                AppearanceModeIndex = settings.AppearanceMode switch
                { "Normal" => 1, "System" => 2, _ => 0 },
                GlassStrengthPercent = settings.GlassStrengthPercent,
                HardwareDecode = settings.HardwareDecodePreferred,
            },
        };
        foreach (var mount in settings.Mounts)
        {
            // Protocol mount types: WebDAV / 本地目录 / SMB. Emby/Jellyfin
            // mounts are not in bulusky-sync/1 and are not sent.
            var type = mount.Kind switch
            {
                "WebDAV" => "WebDAV",
                "Local" => "本地目录",
                _ => "",
            };
            if (type.Length == 0) continue;
            payload.Mounts.Add(new SyncMount
            {
                Type = type,
                Url = mount.Url,
                Username = mount.Username,
                Password = CredentialVault.Decrypt(mount.PasswordEncrypted, SettingsStore.KeyFilePath),
                Label = mount.Name,
            });
        }
        return payload;
    }

    public static string EncryptEnvelope(SyncPayload payload, string pairCode)
    {
        var salt = RandomNumberGenerator.GetBytes(16);
        var nonce = RandomNumberGenerator.GetBytes(12);
        var key = DeriveKey(pairCode, salt, 210_000);
        var plain = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(payload));
        var cipher = new byte[plain.Length];
        var tag = new byte[16];
        using var aes = new AesGcm(key, 16);
        aes.Encrypt(nonce, plain, cipher, tag, Aad);
        return JsonSerializer.Serialize(new
        {
            version = 1,
            algorithm = "PBKDF2-HMAC-SHA256+A256GCM",
            iterations = 210_000,
            salt = Convert.ToBase64String(salt),
            nonce = Convert.ToBase64String(nonce),
            tag = Convert.ToBase64String(tag),
            ciphertext = Convert.ToBase64String(cipher),
        });
    }

    /// <summary>Decrypt with the receiver's own pair code. GCM tag success
    /// proves the sender held the code. Throws on any mismatch.</summary>
    public static SyncPayload DecryptEnvelope(string envelopeJson, string pairCode)
    {
        using var doc = JsonDocument.Parse(envelopeJson);
        var root = doc.RootElement;
        var iterations = root.GetProperty("iterations").GetInt32();
        if (iterations is < 10_000 or > 1_000_000)
            throw new CryptographicException("iterations out of range");
        var salt = Convert.FromBase64String(root.GetProperty("salt").GetString() ?? "");
        var nonce = Convert.FromBase64String(root.GetProperty("nonce").GetString() ?? "");
        var tag = Convert.FromBase64String(root.GetProperty("tag").GetString() ?? "");
        var cipher = Convert.FromBase64String(root.GetProperty("ciphertext").GetString() ?? "");
        var key = DeriveKey(pairCode, salt, iterations);
        var plain = new byte[cipher.Length];
        using var aes = new AesGcm(key, 16);
        aes.Decrypt(nonce, cipher, tag, plain, Aad);
        return JsonSerializer.Deserialize<SyncPayload>(Encoding.UTF8.GetString(plain), JsonOpts)
               ?? throw new CryptographicException("empty payload");
    }

    private static byte[] DeriveKey(string pairCode, byte[] salt, int iterations) =>
        Rfc2898DeriveBytes.Pbkdf2(Encoding.UTF8.GetBytes(pairCode), salt,
            iterations, HashAlgorithmName.SHA256, 32);

    /// <summary>Merge a received payload into local settings (protocol §6).
    /// Caller persists with SettingsStore.Save afterwards.</summary>
    public static SyncMergeResult Merge(AppSettings settings, SyncPayload payload)
    {
        var addedSubs = 0;
        foreach (var raw in payload.SubscriptionSources ?? new List<string>())
        {
            var url = raw.Trim();
            if (url.Length == 0 || url.Length > 2048) continue;
            if (!settings.Subscriptions.Contains(url))
            {
                settings.Subscriptions.Add(url);
                addedSubs++;
            }
        }

        int addedMounts = 0, updatedMounts = 0, skippedMounts = 0;
        foreach (var incoming in payload.Mounts ?? new List<SyncMount>())
        {
            var kind = incoming.Type switch
            {
                "WebDAV" => "WebDAV",
                "本地目录" => "Local",
                _ => "",
            };
            if (kind.Length == 0 || incoming.Url.Trim().Length == 0) { skippedMounts++; continue; }
            var existing = settings.Mounts.FirstOrDefault(m =>
                string.Equals(m.Kind, kind, StringComparison.OrdinalIgnoreCase) &&
                string.Equals(m.Url, incoming.Url, StringComparison.OrdinalIgnoreCase) &&
                string.Equals(m.Username, incoming.Username, StringComparison.Ordinal));
            if (existing is not null)
            {
                existing.PasswordEncrypted = CredentialVault.Encrypt(
                    incoming.Password, SettingsStore.KeyFilePath);
                updatedMounts++;
            }
            else
            {
                var label = incoming.Label.Trim().Length > 0
                    ? incoming.Label.Trim()
                    : $"[{incoming.Type}] {MaskUrl(incoming.Url)}（同步）";
                var baseLabel = label;
                var n = 2;
                while (settings.Mounts.Any(m => m.Name == label)) label = $"{baseLabel} {n++}";
                settings.Mounts.Add(new MountConfig
                {
                    Name = label,
                    Kind = kind,
                    Url = incoming.Url,
                    Username = incoming.Username,
                    PasswordEncrypted = CredentialVault.Encrypt(
                        incoming.Password, SettingsStore.KeyFilePath),
                });
                addedMounts++;
            }
        }

        settings.WatchHistory = MergeNames(payload.WatchHistory, settings.WatchHistory);

        if (payload.Appearance is { } appearance)
        {
            settings.AppearanceMode = appearance.AppearanceModeIndex switch
            { 1 => "Normal", 2 => "System", _ => "Glass" };
            settings.GlassStrengthPercent = Math.Clamp(appearance.GlassStrengthPercent, 0, 100);
            settings.HardwareDecodePreferred = appearance.HardwareDecode;
        }
        return new SyncMergeResult(addedSubs, addedMounts, updatedMounts, skippedMounts);
    }

    private static List<string> MergeNames(List<string>? incoming, List<string> local)
    {
        var merged = new List<string>();
        foreach (var name in (incoming ?? new List<string>()).Concat(local))
        {
            var trimmed = name.Trim();
            if (trimmed.Length > 0 && !merged.Contains(trimmed)) merged.Add(trimmed);
            if (merged.Count >= 100) break;
        }
        return merged;
    }

    private static string MaskUrl(string url)
    {
        if (!Uri.TryCreate(url, UriKind.Absolute, out var uri)) return "已同步来源";
        return uri.Host.Length > 0 ? uri.Host : "已同步来源";
    }

    /// <summary>Sender side: POST the encrypted envelope to the receiver.</summary>
    public static async Task SendAsync(HttpClient http, string host, int port,
        SyncPayload payload, string pairCode, CancellationToken ct = default)
    {
        var envelope = EncryptEnvelope(payload, pairCode);
        using var content = new StringContent(envelope, Encoding.UTF8, "application/json");
        using var resp = await http.PostAsync($"http://{host}:{port}{Endpoint}", content, ct);
        if (!resp.IsSuccessStatusCode)
            throw new HttpRequestException("sync rejected", null, resp.StatusCode);
    }

    /// <summary>Parse a manually entered receiver address:
    /// "192.168.1.20", "192.168.1.20:9979" or a full http URL.</summary>
    public static (string Host, int Port) ParseReceiverAddress(string text)
    {
        var trimmed = text.Trim();
        if (Uri.TryCreate(trimmed, UriKind.Absolute, out var uri) &&
            (uri.Scheme == "http" || uri.Scheme == "https"))
            return (uri.Host, uri.IsDefaultPort ? PreferredPort : uri.Port);
        var colon = trimmed.LastIndexOf(':');
        if (colon > 0 && int.TryParse(trimmed[(colon + 1)..], out var port))
            return (trimmed[..colon], port);
        return (trimmed, PreferredPort);
    }
}

/// <summary>Receiver side: one-shot TCP HTTP listener. The pair code is
/// consumed by the first POST to the sync endpoint, success or failure.</summary>
public sealed class SyncReceiver : IDisposable
{
    private TcpListener? _listener;
    private CancellationTokenSource? _cts;
    public int Port { get; private set; }
    public string PairCode { get; private set; } = "";
    public DateTime ExpiresUtc { get; private set; }

    /// <summary>Start listening; returns the QR JSON content to display.
    /// onPayload runs on a background thread after a successful decrypt;
    /// return false from it to report merge failure (500).</summary>
    public string Start(Func<SyncPayload, bool> onPayload)
    {
        PairCode = SyncLogic.NewPairCode();
        ExpiresUtc = DateTime.UtcNow.AddMinutes(5);
        try
        {
            _listener = new TcpListener(IPAddress.Any, SyncLogic.PreferredPort);
            _listener.Start();
        }
        catch
        {
            _listener = new TcpListener(IPAddress.Any, 0);
            _listener.Start();
        }
        Port = ((IPEndPoint)_listener.LocalEndpoint).Port;
        _cts = new CancellationTokenSource();
        _ = Task.Run(() => ServeAsync(onPayload, _cts.Token));
        return SyncLogic.QrContent(SyncLogic.LocalLanIPv4(), Port, PairCode,
            new DateTimeOffset(ExpiresUtc).ToUnixTimeSeconds());
    }

    private async Task ServeAsync(Func<SyncPayload, bool> onPayload, CancellationToken ct)
    {
        try
        {
            while (!ct.IsCancellationRequested)
            {
                if (DateTime.UtcNow > ExpiresUtc) break;
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
                timeout.CancelAfter(TimeSpan.FromSeconds(5));
                TcpClient client;
                try { client = await _listener!.AcceptTcpClientAsync(timeout.Token); }
                catch (OperationCanceledException) { continue; }
                var consumed = await HandleClientAsync(client, onPayload);
                client.Dispose();
                if (consumed) break; // one-time code spent
            }
        }
        catch { /* listener stopped */ }
        finally { Stop(); }
    }

    /// <summary>Returns true when the pair code was consumed.</summary>
    private async Task<bool> HandleClientAsync(TcpClient client, Func<SyncPayload, bool> onPayload)
    {
        try
        {
            using var stream = client.GetStream();
            var buffer = new byte[8192];
            var received = new MemoryStream();
            var headerEnd = -1;
            var contentLength = 0;
            string requestLine = "";
            while (received.Length < 2 * 1024 * 1024 + 8192)
            {
                var read = await stream.ReadAsync(buffer, 0, buffer.Length);
                if (read == 0) break;
                received.Write(buffer, 0, read);
                if (headerEnd < 0)
                {
                    var text = Encoding.ASCII.GetString(received.ToArray());
                    headerEnd = text.IndexOf("\r\n\r\n", StringComparison.Ordinal);
                    if (headerEnd >= 0)
                    {
                        var lines = text[..headerEnd].Split("\r\n");
                        requestLine = lines.FirstOrDefault() ?? "";
                        foreach (var line in lines)
                            if (line.StartsWith("Content-Length:", StringComparison.OrdinalIgnoreCase))
                                int.TryParse(line["Content-Length:".Length..].Trim(), out contentLength);
                    }
                }
                if (headerEnd >= 0 && received.Length >= headerEnd + 4 + contentLength) break;
            }

            var parts = requestLine.Split(' ');
            var method = parts.Length > 0 ? parts[0] : "";
            var path = parts.Length > 1 ? parts[1] : "";
            if (method != "POST" || path != SyncLogic.Endpoint)
            {
                await RespondAsync(stream, 404, "{\"ok\":false,\"error\":\"not found\"}");
                return false; // does not consume the pair code
            }
            if (DateTime.UtcNow > ExpiresUtc)
            {
                await RespondAsync(stream, 410, "{\"ok\":false,\"error\":\"pair code expired\"}");
                return true;
            }
            var bodyStart = headerEnd + 4;
            var body = Encoding.UTF8.GetString(received.ToArray(), bodyStart,
                (int)Math.Min(contentLength, received.Length - bodyStart));
            SyncPayload payload;
            try { payload = SyncLogic.DecryptEnvelope(body, PairCode); }
            catch
            {
                await RespondAsync(stream, 401,
                    "{\"ok\":false,\"error\":\"pair code mismatch or data corrupted\"}");
                return true;
            }
            bool merged;
            try { merged = onPayload(payload); }
            catch { merged = false; }
            if (!merged)
            {
                await RespondAsync(stream, 500, "{\"ok\":false,\"error\":\"merge failed\"}");
                return true;
            }
            await RespondAsync(stream, 200, "{\"ok\":true,\"message\":\"synced\"}");
            return true;
        }
        catch { return true; }
    }

    private static async Task RespondAsync(NetworkStream stream, int status, string json)
    {
        var body = Encoding.UTF8.GetBytes(json);
        var header = Encoding.ASCII.GetBytes(
            $"HTTP/1.1 {status} X\r\nContent-Type: application/json\r\n" +
            $"Content-Length: {body.Length}\r\nConnection: close\r\n\r\n");
        await stream.WriteAsync(header, 0, header.Length);
        await stream.WriteAsync(body, 0, body.Length);
    }

    public void Stop()
    {
        try { _cts?.Cancel(); } catch { /* ignore */ }
        try { _listener?.Stop(); } catch { /* ignore */ }
    }

    public void Dispose() => Stop();
}
