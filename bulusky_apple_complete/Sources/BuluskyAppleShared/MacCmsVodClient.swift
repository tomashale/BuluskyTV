import Combine
import Foundation

public enum VodClientError: LocalizedError {
    case invalidUrl
    case unsafeScheme
    case httpError(Int)
    case emptyResponse
    case invalidJson
    case detailNotFound

    public var errorDescription: String? {
        switch self {
        case .invalidUrl: return "点播接口地址无效"
        case .unsafeScheme: return "仅支持不含内嵌账号密码的 HTTP/HTTPS 地址"
        case .httpError(let code): return "点播接口请求失败（HTTP \(code)）"
        case .emptyResponse: return "点播接口返回空内容"
        case .invalidJson: return "点播接口返回的 JSON 无法解析"
        case .detailNotFound: return "未找到该影片的详情与选集"
        }
    }
}

public enum MacCmsVodClient {
    private static let defaultUserAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15"

    public static func validateEndpoint(_ raw: String) throws -> URL {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https" else {
            throw VodClientError.unsafeScheme
        }
        guard url.user == nil && url.password == nil else {
            throw VodClientError.unsafeScheme
        }
        return url
    }

    public static func fetchPage(
        source: VodSourceConfig,
        categoryId: String? = nil,
        keyword: String? = nil,
        page: Int = 1
    ) async throws -> VodPageResult {
        let safePage = max(1, page)
        let query = keyword?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""

        if !query.isEmpty {
            let url = try buildUrl(
                endpoint: source.endpoint,
                params: [("ac", "detail"), ("wd", query), ("pg", "\(safePage)")]
            )
            let obj = try await requestJson(url: url, headers: source.headers)
            return parsePage(obj, source: source, fallbackPage: safePage)
        }

        var params: [(String, String)] = [("ac", "detail"), ("pg", "\(safePage)")]
        if let cat = categoryId, !cat.isEmpty {
            params.append(("t", cat))
        }
        let detailUrl = try buildUrl(endpoint: source.endpoint, params: params)
        let detailObj = try await requestJson(url: detailUrl, headers: source.headers)
        var result = parsePage(detailObj, source: source, fallbackPage: safePage)

        if result.categories.isEmpty && categoryId == nil && safePage == 1 {
            if let listUrl = try? buildUrl(endpoint: source.endpoint, params: [("ac", "list")]),
               let listObj = try? await requestJson(url: listUrl, headers: source.headers) {
                let listParsed = parsePage(listObj, source: source, fallbackPage: 1)
                result.categories = listParsed.categories
                if result.items.isEmpty {
                    result.items = listParsed.items
                    result.pageCount = listParsed.pageCount
                    result.total = listParsed.total
                }
            }
        }
        return result
    }

    public static func fetchDetail(
        source: VodSourceConfig,
        remoteId: String
    ) async throws -> VodDetail {
        let url = try buildUrl(
            endpoint: source.endpoint,
            params: [("ac", "detail"), ("ids", remoteId)]
        )
        let obj = try await requestJson(url: url, headers: source.headers)
        guard let list = obj["list"] as? [[String: Any]],
              let row = list.first else {
            throw VodClientError.detailNotFound
        }
        let summary = parseSummary(row, source: source)
        let rawDesc = flexString(row["vod_content"]) ?? flexString(row["vod_blurb"]) ?? ""
        let director = cleanedOptional(flexString(row["vod_director"]))
        let actors = cleanedOptional(flexString(row["vod_actor"]))
        let playFrom = flexString(row["vod_play_from"]) ?? ""
        let playUrl = flexString(row["vod_play_url"]) ?? ""
        let lines = parsePlayLines(playFrom: playFrom, playUrl: playUrl, sourceId: source.id, remoteId: summary.remoteId)
        return VodDetail(
            summary: summary,
            description: stripHtmlTags(rawDesc),
            director: director,
            actors: actors,
            lines: lines
        )
    }

    public static func resolveStream(for episode: VodEpisode, source: VodSourceConfig) -> ResolvedMediaStream {
        let url = normalizeMediaUrl(episode.payload)
        let pathOnly = url.components(separatedBy: "?").first?.lowercased() ?? url.lowercased()
        let format: String?
        if pathOnly.hasSuffix(".m3u8") {
            format = "hls"
        } else if pathOnly.hasSuffix(".mp4") || pathOnly.hasSuffix(".m4v") || pathOnly.hasSuffix(".mov") {
            format = "mp4"
        } else {
            format = nil
        }
        return ResolvedMediaStream(
            url: url,
            format: format,
            headers: source.headers,
            needsWebSniff: episode.requiresLazyResolve
        )
    }

    public static func fetchRemoteManifest(urlString: String) async throws -> VodSourceManifest {
        let url = try validateEndpoint(urlString)
        let data = try await requestData(url: url, headers: [:])
        return try parseManifest(data: data)
    }

    /// 解析 PandaTv play-sources.json 或 BuluskyTV 原生清单
    public static func parseManifest(data: Data) throws -> VodSourceManifest {
        guard !data.isEmpty else { throw VodClientError.emptyResponse }
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw VodClientError.invalidJson
        }
        let version = flexInt(root["version"]) ?? 1
        let verifiedAt = flexString(root["verifiedAt"])
        let globalMaxDrop = flexDouble(root["maxDropRatio"]) ?? 0.15
        let rows = root["sources"] as? [[String: Any]] ?? []

        var parsedSources: [VodSourceConfig] = []
        for row in rows {
            let endpoint = (flexString(row["endpoint"]) ?? flexString(row["api"]) ?? "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            guard !endpoint.isEmpty, (try? validateEndpoint(endpoint)) != nil else { continue }
            let id = flexString(row["id"]) ?? flexString(row["key"]) ?? UUID().uuidString
            let name = flexString(row["name"]) ?? id
            let enabled = (row["enabled"] as? Bool) ?? true
            let priority = flexInt(row["priority"]) ?? 50
            let kind = VodSourceKind(rawValue: flexString(row["kind"]) ?? "") ?? .macCmsJson
            let headers = row["headers"] as? [String: String] ?? [:]

            let adPaths = (row["adPaths"] as? [Any])?.compactMap { flexString($0) } ?? []
            let rawFps = (row["fingerprints"] as? [[Any]]) ?? (row["durationFingerprints"] as? [[Any]]) ?? []
            let fingerprints = rawFps.map { $0.compactMap { flexDouble($0) } }.filter { !$0.isEmpty }
            let excluded = Set((row["excludedRecordIds"] as? [Any])?.compactMap { flexString($0) } ?? [])
            let rowMaxDrop = flexDouble(row["maxDropRatio"]) ?? globalMaxDrop

            parsedSources.append(
                VodSourceConfig(
                    id: id,
                    name: name,
                    kind: kind,
                    endpoint: endpoint,
                    enabled: enabled,
                    priority: priority,
                    headers: headers,
                    adFilter: VodAdFilterConfig(
                        adPaths: adPaths,
                        durationFingerprints: fingerprints,
                        excludedRecordIds: excluded,
                        maxDropRatio: rowMaxDrop
                    )
                )
            )
        }
        return VodSourceManifest(
            version: version,
            verifiedAt: verifiedAt,
            maxDropRatio: globalMaxDrop,
            sources: parsedSources
        )
    }

    public static func parsePlayLines(
        playFrom: String,
        playUrl: String,
        sourceId: String,
        remoteId: String
    ) -> [VodPlayLine] {
        let trimmedUrl = playUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedUrl.isEmpty else { return [] }

        let fromList = playFrom.components(separatedBy: "$$$")
        let urlGroups = trimmedUrl.components(separatedBy: "$$$")
        var lines: [VodPlayLine] = []

        for (lineIdx, group) in urlGroups.enumerated() {
            let lineNameRaw = lineIdx < fromList.count ? fromList[lineIdx].trimmingCharacters(in: .whitespacesAndNewlines) : ""
            let lineName = lineNameRaw.isEmpty ? "线路 \(lineIdx + 1)" : lineNameRaw
            let entries = group.components(separatedBy: "#")
            var episodes: [VodEpisode] = []

            for (epIdx, rawEntry) in entries.enumerated() {
                let entry = rawEntry.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !entry.isEmpty else { continue }
                let parts = entry.components(separatedBy: "$")
                let epName: String
                let rawAddr: String
                if parts.count >= 2 {
                    let n = parts[0].trimmingCharacters(in: .whitespacesAndNewlines)
                    epName = n.isEmpty ? "第\(epIdx + 1)集" : n
                    rawAddr = parts[1].trimmingCharacters(in: .whitespacesAndNewlines)
                } else {
                    epName = "正片"
                    rawAddr = parts[0].trimmingCharacters(in: .whitespacesAndNewlines)
                }
                let normalized = normalizeMediaUrl(rawAddr)
                guard !normalized.isEmpty else { continue }
                let lower = normalized.lowercased()
                let isDirect = lower.hasPrefix("http://") || lower.hasPrefix("https://")
                episodes.append(
                    VodEpisode(
                        id: "\(sourceId):\(remoteId):\(lineIdx):\(epIdx)",
                        name: epName,
                        payload: normalized,
                        requiresLazyResolve: !isDirect
                    )
                )
            }

            if !episodes.isEmpty {
                lines.append(
                    VodPlayLine(
                        id: "\(sourceId):\(remoteId):line-\(lineIdx)",
                        name: lineName,
                        episodes: episodes
                    )
                )
            }
        }
        return lines
    }

    private static func buildUrl(endpoint: String, params: [(String, String)]) throws -> URL {
        let base = try validateEndpoint(endpoint)
        guard var comps = URLComponents(url: base, resolvingAgainstBaseURL: false) else {
            throw VodClientError.invalidUrl
        }
        var items = comps.queryItems ?? []
        for (key, value) in params {
            items.removeAll { $0.name == key }
            items.append(URLQueryItem(name: key, value: value))
        }
        comps.queryItems = items
        guard let finalUrl = comps.url else { throw VodClientError.invalidUrl }
        return finalUrl
    }

    private static func requestJson(url: URL, headers: [String: String]) async throws -> [String: Any] {
        let data = try await requestData(url: url, headers: headers)
        guard let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw VodClientError.invalidJson
        }
        return obj
    }

    private static func requestData(url: URL, headers: [String: String]) async throws -> Data {
        var req = URLRequest(url: url, timeoutInterval: 15)
        req.setValue(defaultUserAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        for (key, val) in headers {
            req.setValue(val, forHTTPHeaderField: key)
        }
        let (data, response) = try await URLSession.shared.data(for: req)
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw VodClientError.httpError(http.statusCode)
        }
        guard !data.isEmpty else { throw VodClientError.emptyResponse }
        return data
    }

    private static func parsePage(_ obj: [String: Any], source: VodSourceConfig, fallbackPage: Int) -> VodPageResult {
        let page = flexInt(obj["page"]) ?? fallbackPage
        let pageCount = flexInt(obj["pagecount"]) ?? page
        let total = flexInt(obj["total"]) ?? 0

        let rawClasses = obj["class"] as? [[String: Any]] ?? []
        let categories: [VodCategory] = rawClasses.compactMap { row in
            guard let id = flexString(row["type_id"]), !id.isEmpty,
                  let name = flexString(row["type_name"]), !name.isEmpty else {
                return nil
            }
            return VodCategory(id: id, name: name)
        }

        let rawList = obj["list"] as? [[String: Any]] ?? []
        let items: [VodSummary] = rawList.compactMap { row in
            let summary = parseSummary(row, source: source)
            guard !summary.remoteId.isEmpty, !summary.title.isEmpty else { return nil }
            if source.adFilter.excludedRecordIds.contains(summary.remoteId) {
                return nil
            }
            return summary
        }
        return VodPageResult(page: page, pageCount: max(page, pageCount), total: total, categories: categories, items: items)
    }

    private static func parseSummary(_ row: [String: Any], source: VodSourceConfig) -> VodSummary {
        let remoteId = flexString(row["vod_id"]) ?? ""
        let title = (flexString(row["vod_name"]) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let posterRaw = flexString(row["vod_pic"])
        let poster = posterRaw.flatMap { normalizeMediaUrl($0).isEmpty ? nil : normalizeMediaUrl($0) }
        let yearStr = flexString(row["vod_year"]) ?? ""
        let year = Int(yearStr.prefix(4))
        let rating = flexDouble(row["vod_douban_score"]) ?? flexDouble(row["vod_score"])
        let validRating = (rating ?? 0) > 0 ? rating : nil
        return VodSummary(
            id: "\(source.id):\(remoteId)",
            sourceId: source.id,
            remoteId: remoteId,
            title: title,
            posterUrl: poster,
            backdropUrl: nil,
            category: flexString(row["type_name"]) ?? "",
            year: year,
            area: cleanedOptional(flexString(row["vod_area"])),
            genre: cleanedOptional(flexString(row["vod_class"])),
            rating: validRating,
            remarks: cleanedOptional(flexString(row["vod_remarks"]))
        )
    }

    private static func normalizeMediaUrl(_ raw: String) -> String {
        var s = decodeHtmlEntities(raw.trimmingCharacters(in: .whitespacesAndNewlines))
        if s.hasPrefix("//") {
            s = "https:" + s
        }
        return s
    }

    private static func decodeHtmlEntities(_ s: String) -> String {
        s.replacingOccurrences(of: "&amp;", with: "&")
            .replacingOccurrences(of: "&#038;", with: "&")
            .replacingOccurrences(of: "&#38;", with: "&")
            .replacingOccurrences(of: "&nbsp;", with: " ")
            .replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">")
            .replacingOccurrences(of: "&quot;", with: "\"")
            .replacingOccurrences(of: "&#39;", with: "'")
    }

    private static func stripHtmlTags(_ s: String) -> String {
        let noTags = s.replacingOccurrences(of: "<[^>]+>", with: "", options: .regularExpression)
        return decodeHtmlEntities(noTags).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func cleanedOptional(_ raw: String?) -> String? {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        return trimmed
    }

    private static func flexString(_ value: Any?) -> String? {
        if let s = value as? String { return s }
        if let n = value as? NSNumber { return n.stringValue }
        return nil
    }

    private static func flexInt(_ value: Any?) -> Int? {
        if let i = value as? Int { return i }
        if let n = value as? NSNumber { return n.intValue }
        if let s = value as? String { return Int(s.trimmingCharacters(in: .whitespacesAndNewlines)) }
        return nil
    }

    private static func flexDouble(_ value: Any?) -> Double? {
        if let d = value as? Double { return d }
        if let n = value as? NSNumber { return n.doubleValue }
        if let s = value as? String { return Double(s.trimmingCharacters(in: .whitespacesAndNewlines)) }
        return nil
    }
}

@MainActor
public final class VodSourceStore: ObservableObject {
    @Published public var sources: [VodSourceConfig] = []
    @Published public var manifestVersion: Int = 0
    @Published public var lastStatusMessage: String?

    private let sourcesStorageKey = "bulusky.vod.sources.v1"
    private let versionStorageKey = "bulusky.vod.manifest_version.v1"

    public var enabledSourcesSorted: [VodSourceConfig] {
        sources.filter(\.enabled).sorted { $0.priority > $1.priority }
    }

    public init() {
        load()
    }

    public func addSource(name: String, endpoint: String, kind: VodSourceKind = .macCmsJson, priority: Int = 60) -> (Bool, String) {
        let trimmedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedUrl = endpoint.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedName.isEmpty else { return (false, "请填写点播源名称") }
        do {
            _ = try MacCmsVodClient.validateEndpoint(trimmedUrl)
        } catch {
            return (false, error.localizedDescription)
        }
        let item = VodSourceConfig(
            id: "custom-\(UUID().uuidString.prefix(8))",
            name: trimmedName,
            kind: kind,
            endpoint: trimmedUrl,
            enabled: true,
            priority: priority
        )
        sources.append(item)
        save()
        lastStatusMessage = "已添加点播源：\(trimmedName)"
        return (true, lastStatusMessage!)
    }

    public func toggleSource(id: String) {
        guard let idx = sources.firstIndex(where: { $0.id == id }) else { return }
        sources[idx].enabled.toggle()
        save()
    }

    public func removeSource(id: String) {
        sources.removeAll { $0.id == id }
        save()
    }

    public func importManifestInput(_ raw: String) async -> (Bool, String) {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return (false, "请输入清单 JSON 文本或 HTTPS 链接") }

        do {
            let manifest: VodSourceManifest
            if !trimmed.contains("\n"),
               (trimmed.lowercased().hasPrefix("http://") || trimmed.lowercased().hasPrefix("https://")) {
                manifest = try await MacCmsVodClient.fetchRemoteManifest(urlString: trimmed)
            } else {
                guard let data = trimmed.data(using: .utf8) else {
                    return (false, "清单编码无效")
                }
                manifest = try MacCmsVodClient.parseManifest(data: data)
            }

            guard !manifest.sources.isEmpty else {
                return (false, "清单里未包含有效的点播源")
            }

            var added = 0
            var updated = 0
            for incoming in manifest.sources {
                if let idx = sources.firstIndex(where: { $0.id == incoming.id }) {
                    sources[idx] = incoming
                    updated += 1
                } else {
                    sources.append(incoming)
                    added += 1
                }
            }
            if manifest.version > manifestVersion {
                manifestVersion = manifest.version
            }
            save()
            let msg = "清单导入完成（v\(manifest.version)）：新增 \(added) 条，更新 \(updated) 条"
            lastStatusMessage = msg
            return (true, msg)
        } catch {
            let msg = "清单导入失败：\(error.localizedDescription)"
            lastStatusMessage = msg
            return (false, msg)
        }
    }

    private func save() {
        if let data = try? JSONEncoder().encode(sources) {
            UserDefaults.standard.set(data, forKey: sourcesStorageKey)
        }
        UserDefaults.standard.set(manifestVersion, forKey: versionStorageKey)
    }

    private func load() {
        manifestVersion = UserDefaults.standard.integer(forKey: versionStorageKey)
        guard let data = UserDefaults.standard.data(forKey: sourcesStorageKey),
              let decoded = try? JSONDecoder().decode([VodSourceConfig].self, from: data) else {
            sources = []
            return
        }
        sources = decoded
    }
}