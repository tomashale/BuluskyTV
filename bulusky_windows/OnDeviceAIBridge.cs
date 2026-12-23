using System;
using System.Collections.Generic;
using System.Linq;

namespace BuluskyTV.Windows.AI
{
    /// <summary>
    /// Windows 端侧 AI 统一桥接层（预留 Copilot Runtime / Phi Silica 接口）
    /// </summary>
    public static class OnDeviceAIBridge
    {
        public static bool IsDeviceAISupported()
        {
            // 后续接入 Microsoft.Windows.AI.Generative 检测
            return false;
        }

        public static List<string> SmartFilterChannels(string query, IEnumerable<string> channels)
        {
            var q = (query ?? string.Empty).Trim();
            if (string.IsNullOrEmpty(q)) return channels.ToList();
            return channels.Where(c => c.Contains(q, StringComparison.OrdinalIgnoreCase)).ToList();
        }
    }
}
