using System;
using System.Diagnostics;
using System.Threading.Tasks;

namespace BuluskyTV.Core;

/// <summary>
/// Bulusky TV 极致秒开调度器（Windows WinUI 3）
/// </summary>
public static class StartupOptimizer
{
    private static long _appStartTicks = Stopwatch.GetTimestamp();
    private static bool _firstFrameReported = false;

    public static void MarkAppStart()
    {
        _appStartTicks = Stopwatch.GetTimestamp();
        _firstFrameReported = false;
    }

    public static void MarkFirstFrameDrawn(string screenName)
    {
        if (_firstFrameReported) return;
        _firstFrameReported = true;
        var costMs = (long)Stopwatch.GetElapsedTime(_appStartTicks).TotalMilliseconds;
        Debug.WriteLine($"[BuluskyStartup] TTID [{screenName}] 首帧显示耗时: {costMs}ms");
    }

    public static void RunOffMainAfterFirstFrame(int delayMs, string taskName, Action action)
    {
        _ = Task.Run(async () =>
        {
            if (delayMs > 0) await Task.Delay(delayMs).ConfigureAwait(false);
            var t0 = Stopwatch.GetTimestamp();
            try
            {
                action();
                var costMs = (long)Stopwatch.GetElapsedTime(t0).TotalMilliseconds;
                Debug.WriteLine($"[BuluskyStartup] 后台任务完成 [{taskName}]: {costMs}ms");
            }
            catch (Exception ex)
            {
                Debug.WriteLine($"[BuluskyStartup] 后台任务异常 [{taskName}]: {ex.Message}");
            }
        });
    }
}
