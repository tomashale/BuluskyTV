import Foundation

public enum BuluskyGithubMirrorFetcher {
    public static func buildCandidateUrls(url: String, mirrorPrefixes: [String]) -> [String] {
        var result: [String] = [url]
        let isGithub = url.hasPrefix("https://raw.githubusercontent.com/") ||
            url.hasPrefix("https://github.com/")
        guard isGithub else { return result }
        for raw in mirrorPrefixes {
            var p = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !p.isEmpty else { continue }
            if !p.hasSuffix("/") { p += "/" }
            let candidate = p + url
            if !result.contains(candidate) { result.append(candidate) }
        }
        return result
    }

    public static func fetchText(
        url: String,
        mirrorPrefixes: [String] = [],
        timeout: TimeInterval = 15
    ) async throws -> (content: String, usedURL: String) {
        var lastError: Error = URLError(.badURL)
        for candidate in buildCandidateUrls(url: url, mirrorPrefixes: mirrorPrefixes) {
            guard let target = URL(string: candidate) else { continue }
            var req = URLRequest(url: target, timeoutInterval: timeout)
            req.setValue("BuluskyTV/1.0 (Apple)", forHTTPHeaderField: "User-Agent")
            do {
                let (data, response) = try await URLSession.shared.data(for: req)
                if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
                    lastError = URLError(.badServerResponse)
                    continue
                }
                if let text = String(data: data, encoding: .utf8) {
                    return (text, candidate)
                }
            } catch {
                lastError = error
            }
        }
        throw lastError
    }
}

public struct BuluskyFailoverSource: Equatable {
    public let url: String
    public let headers: [String: String]
    public let priority: Int
    public var failedRecently: Bool

    public init(url: String, headers: [String: String] = [:], priority: Int = 100, failedRecently: Bool = false) {
        self.url = url
        self.headers = headers
        self.priority = priority
        self.failedRecently = failedRecently
    }
}

public final class BuluskyMultiSourceAggregator {
    private var map: [String: [BuluskyFailoverSource]] = [:]

    public init() {}

    private func key(tvgId: String?, name: String) -> String {
        let id = (tvgId ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return id.isEmpty ? BuluskyEnhancedEpgEngine.normalizeChannelKey(name) : id
    }

    public func register(tvgId: String?, name: String, source: BuluskyFailoverSource) {
        let k = key(tvgId: tvgId, name: name)
        var list = map[k] ?? []
        if !list.contains(where: { $0.url == source.url }) {
            list.append(source)
            map[k] = list
        }
    }

    public func markFailed(tvgId: String?, name: String, url: String) {
        let k = key(tvgId: tvgId, name: name)
        guard var list = map[k], let idx = list.firstIndex(where: { $0.url == url }) else { return }
        list[idx].failedRecently = true
        map[k] = list
    }

    public func nextBackup(tvgId: String?, name: String, currentUrl: String) -> BuluskyFailoverSource? {
        let k = key(tvgId: tvgId, name: name)
        return map[k]?
            .filter { $0.url != currentUrl && !$0.failedRecently }
            .sorted { $0.priority < $1.priority }
            .first
    }
}
