import Foundation

public struct BuluskyOnDeviceAI {
    /// 检测当前设备是否支持系统级端侧 AI（Apple Intelligence / Foundation Models）
    public static var isAvailable: Bool {
        #if canImport(FoundationModels)
        if #available(iOS 26.0, macOS 26.0, *) {
            return true
        }
        #endif
        return false
    }

    /// 统一智能搜索/推荐入口：优先调用端侧 AI，不可用时自动降级为本地关键词过滤
    public static func smartFilterChannels(query: String, channels: [String]) -> [String] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !q.isEmpty else { return channels }
        // 后续可在此接入 FoundationModels LanguageModelSession 做自然语言意图解析
        return channels.filter { $0.lowercased().contains(q) }
    }
}
