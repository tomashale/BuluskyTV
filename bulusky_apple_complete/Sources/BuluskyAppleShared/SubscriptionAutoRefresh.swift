import Foundation

public struct SubscriptionRefreshState: Codable, Equatable, Identifiable {
    public var id: String
    public var name: String
    public var url: String
    public var refreshIntervalHours: Int // 0 = 仅手动
    public var lastUpdatedTs: TimeInterval
    public var etag: String?
    public var lastModified: String?
    public var mirrorPrefix: String

    public init(
        id: String = UUID().uuidString,
        name: String,
        url: String,
        refreshIntervalHours: Int = 12,
        lastUpdatedTs: TimeInterval = 0,
        etag: String? = nil,
        lastModified: String? = nil,
        mirrorPrefix: String = ""
    ) {
        self.id = id
        self.name = name
        self.url = url
        self.refreshIntervalHours = refreshIntervalHours
        self.lastUpdatedTs = lastUpdatedTs
        self.etag = etag
        self.lastModified = lastModified
        self.mirrorPrefix = mirrorPrefix
    }

    public func effectiveUrl() -> String {
        SubscriptionAutoRefresh.normalizeGithubRawUrl(url, mirrorPrefix: mirrorPrefix)
    }

    public func needsRefresh(now: TimeInterval = Date().timeIntervalSince1970) -> Bool {
        guard refreshIntervalHours > 0 else { return false }
        return (now - lastUpdatedTs) >= Double(refreshIntervalHours * 3600)
    }
}

public enum SubscriptionRefreshOutcome {
    case updated(content: String, state: SubscriptionRefreshState)
    case unchanged(state: SubscriptionRefreshState)
    case failedKeepExisting(reason: String, state: SubscriptionRefreshState)
}

public enum SubscriptionAutoRefresh {
    public static func normalizeGithubRawUrl(_ raw: String, mirrorPrefix: String = "") -> String {
        var clean = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if let regex = try? NSRegularExpression(pattern: #"^https?://github\.com/([^/]+)/([^/]+)/blob/([^/]+)/(.*)$"#),
           let m = regex.firstMatch(in: clean, range: NSRange(clean.startIndex..., in: clean)),
           m.numberOfRanges == 5 {
            let ns = clean as NSString
            let owner = ns.substring(with: m.range(at: 1))
            let repo = ns.substring(with: m.range(at: 2))
            let branch = ns.substring(with: m.range(at: 3))
            let path = ns.substring(with: m.range(at: 4))
            clean = "https://raw.githubusercontent.com/\(owner)/\(repo)/\(branch)/\(path)"
        }
        let mp = mirrorPrefix.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        return mp.isEmpty ? clean : "\(mp)/\(clean)"
    }

    public static func fetchIfChanged(state: SubscriptionRefreshState) async -> SubscriptionRefreshOutcome {
        var next = state
        guard let url = URL(string: state.effectiveUrl()) else {
            return .failedKeepExisting(reason: "无效订阅地址，已保留旧列表。", state: state)
        }
        var req = URLRequest(url: url, timeoutInterval: 15)
        if let etag = state.etag, !etag.isEmpty {
            req.setValue(etag, forHTTPHeaderField: "If-None-Match")
        }
        if let lm = state.lastModified, !lm.isEmpty {
            req.setValue(lm, forHTTPHeaderField: "If-Modified-Since")
        }
        do {
            let (data, resp) = try await URLSession.shared.data(for: req)
            guard let http = resp as? HTTPURLResponse else {
                return .failedKeepExisting(reason: "响应异常，已保留旧列表。", state: state)
            }
            if http.statusCode == 304 {
                next.lastUpdatedTs = Date().timeIntervalSince1970
                return .unchanged(state: next)
            }
            guard (200...299).contains(http.statusCode),
                  let content = String(data: data, encoding: .utf8), !content.isEmpty else {
                return .failedKeepExisting(reason: "HTTP \(http.statusCode)，已保留旧列表。", state: state)
            }
            next.lastUpdatedTs = Date().timeIntervalSince1970
            next.etag = http.value(forHTTPHeaderField: "ETag") ?? next.etag
            next.lastModified = http.value(forHTTPHeaderField: "Last-Modified") ?? next.lastModified
            return .updated(content: content, state: next)
        } catch {
            return .failedKeepExisting(reason: "网络异常，已保留旧列表。", state: state)
        }
    }
}
