using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;

namespace BuluskyTV.Windows;

/// <summary>
/// Bulusky TV Windows 端自动清理缓存工具
/// 仅操作独立 Cache 目录，不触碰用户配置、订阅源、数据库或 PIN 密码锁。
/// </summary>
public static class CacheCleaner
{
    public const long MaxBytesDesktop = 300L * 1024 * 1024; // 300 MB
    public static readonly TimeSpan DefaultTtl = TimeSpan.FromHours(48);

    public record CleanResult(int RemovedFiles, long FreedBytes, long RemainingBytes);

    public static string DefaultCacheDir => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "BuluskyTV",
        "Cache"
    );

    public static long GetCacheSizeBytes(string? cacheDir = null)
    {
        var dir = cacheDir ?? DefaultCacheDir;
        if (!Directory.Exists(dir)) return 0;
        return Directory.EnumerateFiles(dir, "*", SearchOption.AllDirectories)
            .Select(f => new FileInfo(f).Length)
            .Sum();
    }

    public static CleanResult AutoClean(
        string? cacheDir = null,
        long maxBytes = MaxBytesDesktop,
        TimeSpan? ttl = null)
    {
        var dir = cacheDir ?? DefaultCacheDir;
        if (!Directory.Exists(dir)) return new CleanResult(0, 0, 0);

        var effectiveTtl = ttl ?? DefaultTtl;
        var now = DateTime.UtcNow;
        var removed = 0;
        var freed = 0L;
        var remaining = new List<FileInfo>();

        foreach (var path in Directory.EnumerateFiles(dir, "*", SearchOption.AllDirectories))
        {
            var info = new FileInfo(path);
            if (effectiveTtl > TimeSpan.Zero && (now - info.LastWriteTimeUtc) > effectiveTtl)
            {
                try
                {
                    var len = info.Length;
                    info.Delete();
                    removed++;
                    freed += len;
                    continue;
                }
                catch { }
            }
            remaining.Add(info);
        }

        var total = remaining.Sum(f => f.Length);
        var target = (long)(maxBytes * 0.85);
        if (total > maxBytes)
        {
            foreach (var info in remaining.OrderBy(f => f.LastWriteTimeUtc))
            {
                if (total <= target) break;
                try
                {
                    var len = info.Length;
                    info.Delete();
                    total -= len;
                    removed++;
                    freed += len;
                }
                catch { }
            }
        }

        return new CleanResult(removed, freed, Math.Max(0, total));
    }

    public static CleanResult ClearAll(string? cacheDir = null) =>
        AutoClean(cacheDir, maxBytes: 0, ttl: TimeSpan.Zero);
}
