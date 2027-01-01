import Foundation
import BuluskyCore

// MARK: - Fixed live categories (final spec, shared by all Apple platforms)

public enum FixedLiveCategory: String, CaseIterable, Identifiable, Codable {
    case all
    case country
    case language
    case movies
    case sports
    case news
    case kids
    case fashionTravel = "fashion_travel"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .all: return "全部"
        case .country: return "国家"
        case .language: return "语言"
        case .movies: return "电影"
        case .sports: return "体育"
        case .news: return "新闻"
        case .kids: return "少儿"
        case .fashionTravel: return "时尚旅游"
        }
    }

    public var systemImage: String {
        switch self {
        case .all: return "square.grid.2x2"
        case .country: return "globe.asia.australia"
        case .language: return "character.bubble"
        case .movies: return "film"
        case .sports: return "sportscourt"
        case .news: return "newspaper"
        case .kids: return "sparkles"
        case .fashionTravel: return "airplane"
        }
    }
}

public enum FixedCategoryClassifier {
    private static let kidsWords = ["少儿", "儿童", "动画", "卡通", "kids", "cartoon", "disney", "nick", "boomerang", "cctv-14", "cctv14"]
    private static let sportsWords = ["体育", "足球", "篮球", "英超", "西甲", "欧冠", "sport", "espn", "bein", "nba", "nfl", "ufc", "cctv-5", "cctv5"]
    private static let newsWords = ["新闻", "资讯", "财经", "news", "cnn", "cnbc", "bloomberg", "al jazeera", "cctv-13", "cctv13"]
    private static let movieWords = ["电影", "影院", "大片", "电视剧", "剧场", "movie", "cinema", "hbo", "cinemax", "showtime", "starz", "film", "drama", "cctv-6", "cctv6", "cctv-8", "cctv8"]
    private static let fashionWords = ["时尚", "旅游", "旅行", "美食", "生活", "fashion", "travel", "food", "lifestyle", "discovery", "national geographic", "nat geo", "动物", "地理", "cctv-9", "cctv9", "cctv-10", "cctv10"]
    private static let languageWords = ["语言", "中文", "国语", "普通话", "粤语", "英语", "english", "arabic", "spanish", "french", "german", "japanese", "korean", "hindi", "urdu", "portuguese", "italian", "russian", "language"]
    private static let countryWords = ["国家", "国内", "内地", "海外", "国际", "港澳台", "香港", "澳门", "台湾", "中国", "美国", "英国", "日本", "韩国", "法国", "德国", "印度", "cctv", "cgtn", "卫视", "央视", "tvb", "凤凰", "usa", "uk ", "japan", "korea", "france", "germany", "india", "international", "world"]

    /// Returns .all when a channel only belongs in the "全部" bucket.
    public static func classify(_ channel: Channel) -> FixedLiveCategory {
        let text = "\(channel.rawGroup ?? "") \(channel.name)".lowercased()
        func hit(_ words: [String]) -> Bool { words.contains { text.contains($0) } }
        if channel.category == .kids || hit(kidsWords) { return .kids }
        if channel.category == .sports || hit(sportsWords) { return .sports }
        if channel.category == .news || hit(newsWords) { return .news }
        if channel.category == .movies || channel.category == .tvSeries || hit(movieWords) { return .movies }
        if hit(fashionWords) { return .fashionTravel }
        if hit(languageWords) { return .language }
        if channel.category == .domestic || channel.category == .overseas || channel.category == .hkMoTw || hit(countryWords) {
            return .country
        }
        return .all
    }
}

// MARK: - Same-name channel merging (one row, switchable lines)

public struct ChannelGroup: Identifiable, Equatable {
    public var id: String { key }
    public let key: String
    public let name: String
    public let logoUrl: String?
    public var lines: [Channel]

    public init(key: String, name: String, logoUrl: String?, lines: [Channel]) {
        self.key = key
        self.name = name
        self.logoUrl = logoUrl
        self.lines = lines
    }
}

public enum ChannelMerger {
    public static func normalizedKey(_ name: String) -> String {
        var s = name.lowercased()
        for token in [" ", "\t", "-", "_", "·", "•", "|", "(", ")", "[", "]", "（", "）", "【", "】"] {
            s = s.replacingOccurrences(of: token, with: "")
        }
        for suffix in ["4k", "uhd", "fhd", "hd", "1080p", "720p", "高清", "超清", "蓝光"] {
            if s.hasSuffix(suffix) { s = String(s.dropLast(suffix.count)) }
        }
        return s.isEmpty ? name.lowercased() : s
    }

    public static func merge(_ channels: [Channel]) -> [ChannelGroup] {
        var order: [String] = []
        var map: [String: ChannelGroup] = [:]
        for ch in channels {
            let key = normalizedKey(ch.name)
            if var existing = map[key] {
                if !existing.lines.contains(where: { $0.streamUrl == ch.streamUrl }) {
                    existing.lines.append(ch)
                    map[key] = existing
                }
            } else {
                order.append(key)
                map[key] = ChannelGroup(key: key, name: ch.name, logoUrl: ch.logoUrl, lines: [ch])
            }
        }
        return order.compactMap { map[$0] }
    }
}

// MARK: - Dead-route removal (3 failures -> blocked 7 days)

public struct DeadRouteEntry: Codable, Equatable {
    public var failCount: Int
    public var blockedUntil: TimeInterval
    public init(failCount: Int = 0, blockedUntil: TimeInterval = 0) {
        self.failCount = failCount
        self.blockedUntil = blockedUntil
    }
}

public enum DeadRoutePolicy {
    public static let failureThreshold = 3
    public static let blockSeconds: TimeInterval = 7 * 24 * 3600

    public static func isBlocked(_ entry: DeadRouteEntry?, now: TimeInterval = Date().timeIntervalSince1970) -> Bool {
        guard let entry else { return false }
        return entry.blockedUntil > now
    }

    public static func recordingFailure(_ entry: DeadRouteEntry?, now: TimeInterval = Date().timeIntervalSince1970) -> DeadRouteEntry {
        var next = entry ?? DeadRouteEntry()
        if next.blockedUntil > 0 && next.blockedUntil <= now {
            next = DeadRouteEntry()
        }
        next.failCount += 1
        if next.failCount >= failureThreshold {
            next.blockedUntil = now + blockSeconds
        }
        return next
    }
}

// MARK: - Glass / appearance modes

public enum BuluskyGlassMode: String, CaseIterable, Identifiable, Codable {
    case liquidGlass = "liquid_glass"
    case solid = "solid"
    case followSystem = "follow_system"

    public var id: String { rawValue }
    public var displayName: String {
        switch self {
        case .liquidGlass: return "液态玻璃"
        case .solid: return "正常（实心）"
        case .followSystem: return "跟随系统"
        }
    }
}

// MARK: - Chinese-only user-facing errors (no codes, no URLs)

public enum BuluskyChineseError {
    public static func message(forRaw raw: String) -> String {
        let s = raw.lowercased()
        if s.contains("timeout") || s.contains("timed out") || s.contains("超时") {
            return "连接超时，请检查网络后重试。"
        }
        if s.contains("401") || s.contains("403") || s.contains("unauthorized") || s.contains("forbidden") || s.contains("auth") {
            return "没有访问权限，请检查账号或订阅是否有效。"
        }
        if s.contains("404") || s.contains("not found") {
            return "内容不存在或已被移除。"
        }
        if s.contains("unsupported") || s.contains("format") || s.contains("codec") || s.contains("decode") {
            return "当前格式暂不支持，已尝试切换播放方式。"
        }
        if s.contains("offline") || s.contains("network") || s.contains("connection") || s.contains("dns") || s.contains("host") {
            return "网络连接失败，请检查网络后重试。"
        }
        if s.contains("empty") || s.contains("为空") {
            return "内容为空，请确认来源是否正确。"
        }
        if s.contains("invalid") || s.contains("bad url") || s.contains("无效") {
            return "地址无效，请检查后重新输入。"
        }
        // Already-Chinese short messages pass through only if they carry no code/URL.
        let hasLatinCode = raw.range(of: "[A-Za-z]{3,}|https?://|\\b\\d{3}\\b", options: .regularExpression) != nil
        if !hasLatinCode && raw.count <= 40 && !raw.isEmpty {
            return raw
        }
        return "播放失败，请稍后重试或切换线路。"
    }

    public static func message(for error: Error) -> String {
        message(forRaw: error.localizedDescription)
    }
}

// MARK: - Hidden-section trigger (5 taps / presses within 3 seconds)

public final class HiddenTriggerTracker {
    private var stamps: [TimeInterval] = []
    public init() {}

    public func register(now: TimeInterval = Date().timeIntervalSince1970) -> Bool {
        stamps = stamps.filter { now - $0 <= 3.0 }
        stamps.append(now)
        if stamps.count >= 5 {
            stamps = []
            return true
        }
        return false
    }
}

// MARK: - Atomic config persistence (backup first, never overwrite on load failure)

public enum BuluskyConfigStore {
    public static var directory: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("Bulusky", isDirectory: true)
    }

    public static var fileURL: URL { directory.appendingPathComponent("bulusky-config.json") }
    public static var backupURL: URL { directory.appendingPathComponent("bulusky-config.json.bak") }

    public static func save<T: Encodable>(_ value: T) {
        let fm = FileManager.default
        do {
            try fm.createDirectory(at: directory, withIntermediateDirectories: true)
            let data = try JSONEncoder().encode(value)
            let tmp = directory.appendingPathComponent("bulusky-config.json.tmp")
            try data.write(to: tmp, options: [.atomic])
            if fm.fileExists(atPath: fileURL.path) {
                try? fm.removeItem(at: backupURL)
                try? fm.copyItem(at: fileURL, to: backupURL)
            }
            if fm.fileExists(atPath: fileURL.path) {
                _ = try fm.replaceItemAt(fileURL, withItemAt: tmp)
            } else {
                try fm.moveItem(at: tmp, to: fileURL)
            }
        } catch {
            // Keep the previous file untouched on any failure.
        }
    }

    public static func load<T: Decodable>(_ type: T.Type) -> T? {
        for url in [fileURL, backupURL] {
            if let data = try? Data(contentsOf: url),
               let value = try? JSONDecoder().decode(type, from: data) {
                return value
            }
        }
        return nil
    }
}

public struct BuluskyPersistedState: Codable {
    public var schemaVersion: Int = BuluskyConfigSchema.current
    public var channels: [Channel] = []
    public var favoriteKeys: [String] = []
    public var recentChannelKeys: [String] = []
    public var subscriptions: [SubscriptionRefreshState] = []
    public var protectedChannelKeys: [String] = []
    public var deadRoutes: [String: DeadRouteEntry] = [:]
    public var softDecodeChannelKeys: [String] = []
    public var glassMode: BuluskyGlassMode = .liquidGlass
    public var themeMode: BuluskyThemeMode = .followSystem
    public var webDavConfigs: [WebDavConfig] = []
    // v20: unified 8-kind mounts (credentials stripped, Keychain only),
    // library favourites and the eight-category settings. All optional on
    // decode so older config files keep loading untouched.
    public var mounts: [BuluskyMountConfig] = []
    public var favoriteLibraryIds: [String] = []
    public var qualityPresetRaw: String = ""
    public var decodeModeRaw: String = "smart"
    public var bufferModeRaw: String = "balanced"
    public var autoPlayNext: Bool = true
    public var defaultVolume: Double = 1.0
    public var subtitleEnabled: Bool = true
    public var audioLanguage: String = ""
    public var glassIntensity: Double = 0.5
    public var subscriptionRefreshHours: Int = 6
    public var posterCacheLimitMB: Int = 512
    public var autoCheckUpdate: Bool = true

    public init() {}

    private enum CodingKeys: String, CodingKey {
        case schemaVersion
        case channels, favoriteKeys, recentChannelKeys, subscriptions, protectedChannelKeys
        case deadRoutes, softDecodeChannelKeys, glassMode, themeMode, webDavConfigs
        case mounts, favoriteLibraryIds, qualityPresetRaw, decodeModeRaw, bufferModeRaw
        case autoPlayNext, defaultVolume, subtitleEnabled, audioLanguage, glassIntensity
        case subscriptionRefreshHours, posterCacheLimitMB, autoCheckUpdate
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        channels = try c.decodeIfPresent([Channel].self, forKey: .channels) ?? []
        favoriteKeys = try c.decodeIfPresent([String].self, forKey: .favoriteKeys) ?? []
        recentChannelKeys = try c.decodeIfPresent([String].self, forKey: .recentChannelKeys) ?? []
        subscriptions = try c.decodeIfPresent([SubscriptionRefreshState].self, forKey: .subscriptions) ?? []
        protectedChannelKeys = try c.decodeIfPresent([String].self, forKey: .protectedChannelKeys) ?? []
        deadRoutes = try c.decodeIfPresent([String: DeadRouteEntry].self, forKey: .deadRoutes) ?? [:]
        softDecodeChannelKeys = try c.decodeIfPresent([String].self, forKey: .softDecodeChannelKeys) ?? []
        glassMode = try c.decodeIfPresent(BuluskyGlassMode.self, forKey: .glassMode) ?? .liquidGlass
        themeMode = try c.decodeIfPresent(BuluskyThemeMode.self, forKey: .themeMode) ?? .followSystem
        webDavConfigs = try c.decodeIfPresent([WebDavConfig].self, forKey: .webDavConfigs) ?? []
        mounts = try c.decodeIfPresent([BuluskyMountConfig].self, forKey: .mounts) ?? []
        favoriteLibraryIds = try c.decodeIfPresent([String].self, forKey: .favoriteLibraryIds) ?? []
        qualityPresetRaw = try c.decodeIfPresent(String.self, forKey: .qualityPresetRaw) ?? ""
        decodeModeRaw = try c.decodeIfPresent(String.self, forKey: .decodeModeRaw) ?? "smart"
        bufferModeRaw = try c.decodeIfPresent(String.self, forKey: .bufferModeRaw) ?? "balanced"
        autoPlayNext = try c.decodeIfPresent(Bool.self, forKey: .autoPlayNext) ?? true
        defaultVolume = try c.decodeIfPresent(Double.self, forKey: .defaultVolume) ?? 1.0
        subtitleEnabled = try c.decodeIfPresent(Bool.self, forKey: .subtitleEnabled) ?? true
        audioLanguage = try c.decodeIfPresent(String.self, forKey: .audioLanguage) ?? ""
        glassIntensity = try c.decodeIfPresent(Double.self, forKey: .glassIntensity) ?? 0.5
        subscriptionRefreshHours = try c.decodeIfPresent(Int.self, forKey: .subscriptionRefreshHours) ?? 6
        posterCacheLimitMB = try c.decodeIfPresent(Int.self, forKey: .posterCacheLimitMB) ?? 512
        autoCheckUpdate = try c.decodeIfPresent(Bool.self, forKey: .autoCheckUpdate) ?? true
        schemaVersion = try c.decodeIfPresent(Int.self, forKey: .schemaVersion) ?? 0
    }
}

// MARK: - Subscription format dispatch (M3U / TXT / JSON / Xtream live)

public enum SubscriptionKind: String {
    case m3u
    case txt
    case json
    case xtream
}

public enum SubscriptionParser {
    public static func detect(content: String, sourceUrl: String = "") -> SubscriptionKind {
        let url = sourceUrl.lowercased()
        if url.contains("player_api.php") || (url.contains("username=") && url.contains("password=")) {
            return .xtream
        }
        let trimmed = content.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.hasPrefix("{") || trimmed.hasPrefix("[") { return .json }
        if trimmed.lowercased().contains("#extm3u") || trimmed.lowercased().contains("#extinf") { return .m3u }
        if trimmed.contains("#genre#") { return .txt }
        if url.hasSuffix(".txt") { return .txt }
        if url.hasSuffix(".json") { return .json }
        // TXT heuristic: name,url lines without EXTINF.
        let firstLines = trimmed.components(separatedBy: .newlines).prefix(5)
        if firstLines.contains(where: { $0.contains(",http") }) { return .txt }
        return .m3u
    }

    public static func makeChannel(
        name: String,
        url: String,
        group: String?,
        logo: String?,
        headers: [String: String],
        subscriptionId: String,
        index: Int
    ) -> Channel {
        let cleanName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let key = String(SecurityStore.sha256Hex(cleanName.lowercased()).prefix(16))
        let id = String(SecurityStore.sha256Hex("\(subscriptionId):\(index):\(url)").prefix(16))
        return Channel(
            id: id,
            channelKey: key,
            subscriptionId: subscriptionId,
            name: cleanName.isEmpty ? "未命名频道" : cleanName,
            streamUrl: url,
            tvgId: nil,
            tvgName: nil,
            logoUrl: (logo?.isEmpty == false) ? logo : nil,
            rawGroup: group,
            category: ChannelClassifier.classify(name: cleanName, rawGroup: group),
            categoryManualOverride: false,
            status: .unchecked,
            statusMessage: nil,
            httpHeaders: headers,
            detectedFormat: nil
        )
    }

    /// Parses any supported subscription body into channels. Empty result means
    /// "keep the old list" for refresh callers.
    public static func parse(content: String, subscriptionId: String, sourceUrl: String = "") -> [Channel] {
        let primary = parsePrimary(content: content, subscriptionId: subscriptionId, sourceUrl: sourceUrl)
        if !primary.isEmpty { return primary }
        // Android-baseline extended formats: PLS/XSPF/ASX/WPL/OPML/XML/RSS/CSV/YAML.
        return BuluskyPlaylistFormats.parse(content).enumerated().map { idx, item in
            makeChannel(name: item.name, url: item.url, group: item.group, logo: nil,
                        headers: [:], subscriptionId: subscriptionId, index: idx)
        }
    }

    static func parsePrimary(content: String, subscriptionId: String, sourceUrl: String = "") -> [Channel] {
        switch detect(content: content, sourceUrl: sourceUrl) {
        case .m3u:
            return M3uParser.parse(content: content, subscriptionId: subscriptionId).0
        case .txt:
            return TxtLiveParser.parse(content).enumerated().map { idx, item in
                makeChannel(name: item.name, url: item.url, group: item.group, logo: nil,
                            headers: [:], subscriptionId: subscriptionId, index: idx)
            }
        case .json:
            guard let result = try? JsonLiveParser.parse(content) else { return [] }
            return result.channels.enumerated().map { idx, item in
                var headers: [String: String] = [:]
                if !item.userAgent.isEmpty { headers["User-Agent"] = item.userAgent }
                return makeChannel(name: item.name, url: item.url, group: item.group,
                                   logo: item.logo, headers: headers,
                                   subscriptionId: subscriptionId, index: idx)
            }
        case .xtream:
            return parseXtreamLive(content: content, subscriptionId: subscriptionId, sourceUrl: sourceUrl)
        }
    }

    /// Xtream get_live_streams JSON array -> /live/<user>/<pass>/<id>.ts lines.
    public static func parseXtreamLive(content: String, subscriptionId: String, sourceUrl: String) -> [Channel] {
        guard let comps = URLComponents(string: sourceUrl),
              let scheme = comps.scheme, let host = comps.host else { return [] }
        let query = Dictionary((comps.queryItems ?? []).map { ($0.name, $0.value ?? "") },
                               uniquingKeysWith: { first, _ in first })
        guard let user = query["username"], let pass = query["password"], !user.isEmpty else { return [] }
        let portPart = comps.port.map { ":\($0)" } ?? ""
        let base = "\(scheme)://\(host)\(portPart)"
        guard let data = content.data(using: .utf8),
              let rows = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]] else { return [] }
        var channels: [Channel] = []
        for (idx, row) in rows.enumerated() {
            let name = (row["name"] as? String) ?? ""
            let streamId: String
            if let n = row["stream_id"] as? NSNumber { streamId = n.stringValue }
            else if let s = row["stream_id"] as? String { streamId = s }
            else { continue }
            let ext = (row["container_extension"] as? String) ?? "ts"
            let url = "\(base)/live/\(user)/\(pass)/\(streamId).\(ext)"
            channels.append(makeChannel(
                name: name, url: url,
                group: row["category_name"] as? String,
                logo: row["stream_icon"] as? String,
                headers: [:], subscriptionId: subscriptionId, index: idx
            ))
        }
        return channels
    }

    /// Builds the Xtream live-streams API URL from a server + credentials input
    /// such as "http://host:port username password" handled by callers; here we
    /// only normalize an already-formed player_api URL to get_live_streams.
    public static func xtreamLiveApiUrl(from raw: String) -> String? {
        guard var comps = URLComponents(string: raw.trimmingCharacters(in: .whitespacesAndNewlines)),
              comps.path.contains("player_api.php") else { return nil }
        var items = comps.queryItems ?? []
        items.removeAll { $0.name == "action" }
        items.append(URLQueryItem(name: "action", value: "get_live_streams"))
        comps.queryItems = items
        return comps.string
    }
}

// MARK: - NFO metadata (preferred over scraping) + poster disk cache

public struct NfoMetadata: Equatable {
    public var title: String?
    public var plot: String?
    public var year: String?
    public init(title: String? = nil, plot: String? = nil, year: String? = nil) {
        self.title = title
        self.plot = plot
        self.year = year
    }
}

public enum NfoParser {
    public static func parse(_ xml: String) -> NfoMetadata {
        func tag(_ name: String) -> String? {
            guard let start = xml.range(of: "<\(name)>"),
                  let end = xml.range(of: "</\(name)>", range: start.upperBound..<xml.endIndex) else { return nil }
            let value = String(xml[start.upperBound..<end.lowerBound])
                .trimmingCharacters(in: .whitespacesAndNewlines)
            return value.isEmpty ? nil : value
        }
        return NfoMetadata(title: tag("title"), plot: tag("plot") ?? tag("outline"), year: tag("year"))
    }
}

public enum PosterCache {
    private static var directory: URL {
        let base = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("bulusky-posters", isDirectory: true)
    }

    public static func cachedData(for urlString: String) -> Data? {
        let file = directory.appendingPathComponent(SecurityStore.sha256Hex(urlString))
        return try? Data(contentsOf: file)
    }

    public static func fetchData(
        for urlString: String, headers: [String: String] = [:], verifyCert: Bool = true
    ) async -> Data? {
        if let cached = cachedData(for: urlString) { return cached }
        guard let url = URL(string: urlString) else { return nil }
        var req = URLRequest(url: url, timeoutInterval: 15)
        for (key, value) in headers { req.setValue(value, forHTTPHeaderField: key) }
        guard let (data, resp) = try? await BuluskyMountHTTP.data(
                  for: req, verifyCert: verifyCert
              ),
              let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode),
              !data.isEmpty else { return nil }
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let file = directory.appendingPathComponent(SecurityStore.sha256Hex(urlString))
        try? data.write(to: file, options: [.atomic])
        return data
    }
}

public extension PosterCache {
    static var totalBytes: Int64 {
        let fm = FileManager.default
        guard let files = try? fm.contentsOfDirectory(
            at: directory, includingPropertiesForKeys: [.fileSizeKey]
        ) else { return 0 }
        return files.reduce(Int64(0)) { sum, url in
            sum + Int64((try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0)
        }
    }

    static func clear() {
        try? FileManager.default.removeItem(at: directory)
    }

    /// Delete oldest posters until the cache fits the user's limit.
    static func trim(limitMB: Int) {
        let limit = Int64(max(limitMB, 16)) * 1024 * 1024
        let fm = FileManager.default
        guard var files = try? fm.contentsOfDirectory(
            at: directory,
            includingPropertiesForKeys: [.fileSizeKey, .contentModificationDateKey]
        ) else { return }
        func size(_ url: URL) -> Int64 {
            Int64((try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0)
        }
        var total = files.reduce(Int64(0)) { $0 + size($1) }
        guard total > limit else { return }
        files.sort {
            let a = (try? $0.resourceValues(forKeys: [.contentModificationDateKey]))?
                .contentModificationDate ?? .distantPast
            let b = (try? $1.resourceValues(forKeys: [.contentModificationDateKey]))?
                .contentModificationDate ?? .distantPast
            return a < b
        }
        for url in files {
            if total <= limit { break }
            total -= size(url)
            try? fm.removeItem(at: url)
        }
    }
}
