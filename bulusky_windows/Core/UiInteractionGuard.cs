using System;

namespace BuluskyTV.Core;

/// <summary>
/// 全局交互防连点与节流守卫（默认 350ms）
/// </summary>
public static class UiInteractionGuard
{
    private static long _lastClickMs = 0;
    private static string _lastKey = string.Empty;

    public static bool CanTrigger(string key = "global", long intervalMs = 350)
    {
        var now = Environment.TickCount64;
        if (key == _lastKey && (now - _lastClickMs) < intervalMs)
        {
            return false;
        }
        _lastKey = key;
        _lastClickMs = now;
        return true;
    }
}
