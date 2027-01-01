import Foundation
import BuluskyCore
import SwiftUI

// MARK: - Mount model (8 kinds, Android v20 behaviour parity)
//
// Credentials never live in this struct's persisted form: passwords and media
// server tokens are stored only in the Keychain (see BuluskyAppState.saveMount).
// The library cache likewise stores no tokens: media-server items keep only
// the server item id, WebDAV items keep credential-free URLs, local items keep
// paths relative to the security-scoped bookmark root.

public enum BuluskyMountKind: String, Codable, CaseIterable, Identifiable {
    case webdav
    case emby
    case jellyfin
    case fnos
    case ugreen
    case zspace
    case smb
    case local

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .webdav: return "WebDAV"
        case .emby: return "Emby"
        case .jellyfin: return "Jellyfin"
        case .fnos: return "飞牛影视"
        case .ugreen: return "绿联云"
        case .zspace: return "极空间影视"
        case .smb: return "SMB"
        case .local: return "本地"
        }
    }

    public var monogram: String {
        switch self {
        case .webdav: return "WD"
        case .emby: return "Em"
        case .jellyfin: return "Jf"
        case .fnos: return "飞牛"
        case .ugreen: return "绿联"
        case .zspace: return "极空"
        case .smb: return "SMB"
        case .local: return "本地"
        }
    }

    public var systemImage: String {
        switch self {
        case .webdav: return "externaldrive.connected.to.line.below"
        case .emby, .jellyfin: return "play.rectangle.on.rectangle"
        case .fnos, .ugreen, .zspace: return "server.rack"
        case .smb: return "network"
        case .local: return "folder"
        }
    }

    public var defaultScheme: String { self == .ugreen ? "https" : "http" }

    public var defaultPort: Int? {
        switch self {
        case .emby, .jellyfin: return 8096
        case .fnos: return 8005
        case .ugreen: return 9443
        case .zspace: return 8021
        case .webdav, .smb, .local: return nil
        }
    }

    public var passwordOptional: Bool { self == .fnos || self == .ugreen }

    public var isMediaServer: Bool {
        switch self {
        case .emby, .jellyfin, .fnos, .ugreen, .zspace: return true
        case .webdav, .smb, .local: return false
        }
    }

    public var hint: String {
        switch self {
        case .webdav:
            return "路径可选，留空自动探测根路径与 /dav；填了明确路径以填写为准。账号密码只存本机钥匙串。"
        case .emby:
            return "Emby 媒体服务器，登录后同步影视库。只填主机时自动补 http 与 8096 端口。"
        case .jellyfin:
            return "Jellyfin 媒体服务器，登录后同步影视库。只填主机时自动补 http 与 8096 端口。"
        case .fnos:
            return "飞牛影视默认 HTTP 8005，密码可不填。走媒体服务登录，未经真机验证的机型可能不兼容。"
        case .ugreen:
            return "绿联云默认 HTTPS 9443，密码可不填。自签证书登录失败时可关闭证书校验（只对这一挂载生效）。"
        case .zspace:
            return "极空间影视默认 HTTP 8021。走媒体服务登录，未经真机验证的机型可能不兼容。"
        case .smb:
            return "SMB 尚未接通（待引入 SMB 客户端依赖后实现），当前不能保存。请在 NAS/电脑上开启 WebDAV 后用 WebDAV 挂载。"
        case .local:
            #if os(tvOS)
            return "Apple TV 无法选择本地文件夹，请改用 WebDAV 或其他网络挂载。"
            #else
            return "通过系统授权选择本地文件夹，重启/升级后仍可读。"
            #endif
        }
    }

    /// Fill in default scheme/port only where the user left them out; anything
    /// the user typed (scheme, port, path) is preserved verbatim.
    public func normalizedAddress(_ raw: String) -> String {
        var addr = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        while addr.hasSuffix("/") { addr.removeLast() }
        guard !addr.isEmpty, self != .local, self != .smb else { return addr }
        if !addr.contains("://") { addr = "\(defaultScheme)://\(addr)" }
        guard var comps = URLComponents(string: addr), comps.host != nil else { return addr }
        if comps.port == nil, let port = defaultPort,
           comps.path.isEmpty || comps.path == "/" {
            comps.port = port
        }
        // WebDAV path is optional: never force /dav into the saved address.
        // scanWebDav probes the configured path first, then root and /dav.
        // Credentials typed into the address are extracted by the form into
        // the password field; never persist them inside the address.
        comps.user = nil
        comps.password = nil
        var result = comps.string ?? addr
        while result.hasSuffix("/") { result.removeLast() }
        return result
    }

    public var addressPlaceholder: String {
        if let port = defaultPort {
            return "\(defaultScheme)://主机:\(port)（只填主机自动补齐）"
        }
        return self == .webdav ? "主机:端口（路径可选，留空自动探测）" : "主机地址"
    }
}

public struct BuluskyMountConfig: Identifiable, Codable, Equatable {
    public var id: UUID
    public var name: String
    public var kind: BuluskyMountKind
    /// Normalized base address without credentials (WebDAV includes its path).
    public var address: String
    public var username: String
    /// Only meaningful for https mounts with self-signed certificates
    /// (绿联云). Default true; turning it off affects this mount only.
    public var verifyCert: Bool
    public var enabled: Bool
    /// Media-server user id returned at login (not a secret).
    public var userId: String
    /// Security-scoped bookmark for a local folder (local kind only).
    public var localBookmark: Data?
    /// Display path for a local folder.
    public var localPath: String

    public init(
        id: UUID = UUID(),
        name: String = "",
        kind: BuluskyMountKind = .webdav,
        address: String = "",
        username: String = "",
        verifyCert: Bool = true,
        enabled: Bool = true,
        userId: String = "",
        localBookmark: Data? = nil,
        localPath: String = ""
    ) {
        self.id = id
        self.name = name
        self.kind = kind
        self.address = address
        self.username = username
        self.verifyCert = verifyCert
        self.enabled = enabled
        self.userId = userId
        self.localBookmark = localBookmark
        self.localPath = localPath
    }

    private enum CodingKeys: String, CodingKey {
        case id, name, kind, address, username, verifyCert, enabled, userId, localBookmark, localPath
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(UUID.self, forKey: .id) ?? UUID()
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        kind = try c.decodeIfPresent(BuluskyMountKind.self, forKey: .kind) ?? .webdav
        address = try c.decodeIfPresent(String.self, forKey: .address) ?? ""
        username = try c.decodeIfPresent(String.self, forKey: .username) ?? ""
        verifyCert = try c.decodeIfPresent(Bool.self, forKey: .verifyCert) ?? true
        enabled = try c.decodeIfPresent(Bool.self, forKey: .enabled) ?? true
        userId = try c.decodeIfPresent(String.self, forKey: .userId) ?? ""
        localBookmark = try c.decodeIfPresent(Data.self, forKey: .localBookmark)
        localPath = try c.decodeIfPresent(String.self, forKey: .localPath) ?? ""
    }

    public var displayName: String {
        name.trimmingCharacters(in: .whitespaces).isEmpty ? kind.displayName : name
    }

    public var redactedAddress: String {
        kind == .local ? localPath : SecurityStore.redactUrl(address)
    }

    /// Same kind + same normalized address + same account = same mount.
    public func isSameMount(as other: BuluskyMountConfig) -> Bool {
        kind == other.kind
            && kind.normalizedAddress(address) == other.kind.normalizedAddress(other.address)
            && username == other.username
            && localPath == other.localPath
    }
}

// MARK: - Library items

public struct AppleLibraryEpisode: Identifiable, Codable, Equatable {
    public var id: String
    public var title: String
    /// Credential-free play reference (URL / server item id / relative path).
    public var playRef: String
    public init(id: String, title: String, playRef: String) {
        self.id = id
        self.title = title
        self.playRef = playRef
    }
}

public struct AppleLibraryItem: Identifiable, Codable, Equatable {
    public var id: String
    public var mountId: UUID
    public var mountKind: BuluskyMountKind
    public var mountName: String
    public var title: String
    /// Real category from the mount (folder name / server genre type).
    public var category: String
    public var genre: String
    public var region: String
    /// Credential-free play reference. For a series this is the series id and
    /// episodes are loaded on the detail page.
    public var playRef: String
    public var posterRef: String?
    public var year: Int?
    /// Only from real metadata (server / NFO); nil hides the rating entirely.
    public var rating: Double?
    public var overview: String?
    public var subText: String
    public var isSeries: Bool
    public var seasonCount: Int
    public var updatedAt: Double
    public var episodes: [AppleLibraryEpisode]

    public init(
        id: String, mountId: UUID, mountKind: BuluskyMountKind, mountName: String,
        title: String, category: String = "", genre: String = "", region: String = "",
        playRef: String, posterRef: String? = nil, year: Int? = nil,
        rating: Double? = nil, overview: String? = nil, subText: String = "",
        isSeries: Bool = false, seasonCount: Int = 0,
        updatedAt: Double = Date().timeIntervalSince1970,
        episodes: [AppleLibraryEpisode] = []
    ) {
        self.id = id
        self.mountId = mountId
        self.mountKind = mountKind
        self.mountName = mountName
        self.title = title
        self.category = category
        self.genre = genre
        self.region = region
        self.playRef = playRef
        self.posterRef = posterRef
        self.year = year
        self.rating = rating
        self.overview = overview
        self.subText = subText
        self.isSeries = isSeries
        self.seasonCount = seasonCount
        self.updatedAt = updatedAt
        self.episodes = episodes
    }

    public var displayTitle: String {
        BuluskyTitleFilter.displayTitle(title, category: category)
    }
}

// MARK: - Title filtering + true-duplicate removal (Android v20 parity)

public enum BuluskyTitleFilter {
    private static let meaningless: Set<String> = [
        "来自链接分享", "链接分享", "分享", "未命名", "未知", "unknown",
        "untitled", "video", "movie", "film", "index", "default", "文件", "视频"
    ]

    // Conservative promo markers (v21, same口径 as Windows/Linux): phrases
    // that are never a real work title on their own.
    private static let promoMarkers = [
        "最新地址", "发布页", "防迷路", "永久地址", "备用地址", "回家地址",
        "推广链接", "广告推广", "免费观看地址", "官网地址",
    ]

    public static func isPromoName(_ raw: String) -> Bool {
        promoMarkers.contains { raw.contains($0) }
    }

    public static func isMeaningless(_ raw: String) -> Bool {
        let cleaned = cleanedTitle(raw)
        if cleaned.isEmpty { return true }
        if isPromoName(cleaned) { return true }
        // 01 / pure-number titles carry no information (v21 01补名):
        // displayTitle falls back to the real category, then 影片.
        if cleaned.allSatisfy({ $0.isNumber || $0.isPunctuation || $0.isWhitespace }) {
            return true
        }
        return meaningless.contains(cleaned.lowercased())
    }

    public static func cleanedTitle(_ raw: String) -> String {
        var text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let exts = ["mp4", "mkv", "ts", "m3u8", "mov", "avi", "flv", "wmv", "webm", "m4v", "rmvb"]
        if let dot = text.lastIndex(of: "."),
           exts.contains(String(text[text.index(after: dot)...]).lowercased()) {
            text = String(text[..<dot])
        }
        return text.trimmingCharacters(in: CharacterSet(charactersIn: " -_."))
    }

    /// Card titles never show information-free names such as 「来自链接分享」;
    /// fall back to the real category, then to 「影片」.
    public static func displayTitle(_ raw: String, category: String = "") -> String {
        let cleaned = cleanedTitle(raw)
        if !isMeaningless(cleaned) { return cleaned }
        let cat = cleanedTitle(category)
        if !isMeaningless(cat) { return cat }
        return "影片"
    }

    /// Only true duplicates (identical play address) collapse into one card;
    /// same-name items at different addresses are kept.
    public static func dedupe(_ items: [AppleLibraryItem]) -> [AppleLibraryItem] {
        var seen = Set<String>()
        var result: [AppleLibraryItem] = []
        for item in items {
            let key: String
            if item.playRef.contains("://") {
                key = "url:\(item.playRef)"
            } else {
                let episodeRefs = item.episodes.map(\.playRef).joined(separator: "|")
                key = "mount:\(item.mountId.uuidString):\(item.playRef):\(episodeRefs)"
            }
            if seen.insert(key).inserted {
                result.append(item)
            }
        }
        return result
    }
}

// MARK: - Crash / error log (no credentials, no URLs, no message bodies)

public enum BuluskyCrashLog {
    private static var installed = false

    public static var fileURL: URL {
        BuluskyConfigStore.directory.appendingPathComponent("bulusky_crash.log")
    }

    public static func install() {
        guard !installed else { return }
        installed = true
        NSSetUncaughtExceptionHandler { exception in
            BuluskyCrashLog.write(
                category: "uncaught",
                detail: exception.name.rawValue,
                frames: exception.callStackSymbols
            )
        }
    }

    /// Records only the error type and stack frames — never the localized
    /// message, which can embed addresses or credentials.
    public static func record(category: String, error: Error) {
        write(
            category: category,
            detail: String(describing: type(of: error)),
            frames: Thread.callStackSymbols
        )
    }

    public static func write(category: String, detail: String, frames: [String]) {
        let stamp = ISO8601DateFormatter().string(from: Date())
        var lines = ["[\(stamp)] \(category) \(detail)"]
        // Frames only; drop anything URL-like so addresses/credentials
        // can never ride into the log (same口径 as Windows/Linux).
        lines.append(contentsOf: frames.prefix(20)
            .filter { !$0.contains("://") }
            .map { "  \($0)" })
        let text = lines.joined(separator: "\n") + "\n"
        let fm = FileManager.default
        try? fm.createDirectory(at: BuluskyConfigStore.directory, withIntermediateDirectories: true)
        // Rotate at ~1 MB to bulusky_crash.log.1 (v21; was unbounded).
        if let size = (try? fm.attributesOfItem(atPath: fileURL.path))?[.size] as? NSNumber,
           size.intValue > 1_000_000 {
            let rotated = fileURL.appendingPathExtension("1")
            try? fm.removeItem(at: rotated)
            try? fm.moveItem(at: fileURL, to: rotated)
        }
        if let handle = try? FileHandle(forWritingTo: fileURL) {
            defer { try? handle.close() }
            _ = try? handle.seekToEnd()
            try? handle.write(contentsOf: Data(text.utf8))
        } else {
            try? Data(text.utf8).write(to: fileURL, options: [.atomic])
        }
    }

    public static var hasLog: Bool {
        FileManager.default.fileExists(atPath: fileURL.path)
    }

    public static func clear() {
        try? FileManager.default.removeItem(at: fileURL)
        try? FileManager.default.removeItem(at: fileURL.appendingPathExtension("1"))
    }
}

// MARK: - HTTP session with per-mount TLS + Basic/Digest auth

private final class BuluskyMountSessionDelegate: NSObject, URLSessionDelegate {
    let verifyCert: Bool
    let username: String
    let password: String

    init(verifyCert: Bool, username: String, password: String) {
        self.verifyCert = verifyCert
        self.username = username
        self.password = password
    }

    func urlSession(
        _ session: URLSession,
        didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        let method = challenge.protectionSpace.authenticationMethod
        if method == NSURLAuthenticationMethodServerTrust {
            if !verifyCert, let trust = challenge.protectionSpace.serverTrust {
                completionHandler(.useCredential, URLCredential(trust: trust))
            } else {
                completionHandler(.performDefaultHandling, nil)
            }
            return
        }
        if (method == NSURLAuthenticationMethodHTTPBasic
            || method == NSURLAuthenticationMethodHTTPDigest),
           challenge.previousFailureCount == 0, !username.isEmpty {
            completionHandler(
                .useCredential,
                URLCredential(user: username, password: password, persistence: .none)
            )
            return
        }
        completionHandler(.performDefaultHandling, nil)
    }
}

public enum BuluskyMountHTTP {
    /// One request through a session scoped to this mount: TLS verification
    /// is relaxed only when the mount opted out, and Basic/Digest challenges
    /// are answered with the mount credentials. The session is invalidated
    /// after the request so no credential lingers.
    public static func data(
        for request: URLRequest,
        verifyCert: Bool = true,
        username: String = "",
        password: String = ""
    ) async throws -> (Data, URLResponse) {
        if verifyCert && username.isEmpty {
            return try await URLSession.shared.data(for: request)
        }
        let delegate = BuluskyMountSessionDelegate(
            verifyCert: verifyCert, username: username, password: password
        )
        let session = URLSession(configuration: .default, delegate: delegate, delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }
        return try await session.data(for: request)
    }
}

public enum BuluskyMountError: LocalizedError {
    case message(String)
    case http(Int)

    public var errorDescription: String? {
        switch self {
        case .message(let text): return text
        case .http(let code):
            if code == 401 || code == 403 { return "账号或密码不正确，或没有访问权限。" }
            if code == 404 { return "地址或路径不存在，请检查后重试。" }
            return "服务器响应异常，请检查地址后重试。"
        }
    }
}

// MARK: - Media server client (Emby / Jellyfin / 飞牛 / 绿联 / 极空间)

public enum BuluskyMediaServerClient {
    private static func authHeader(token: String = "") -> String {
        var value = "MediaBrowser Client=\"Bulusky\", Device=\"Apple\", DeviceId=\"bulusky-apple\", Version=\"1.0\""
        if !token.isEmpty { value += ", Token=\(token)" }
        return value
    }

    public static func login(
        mount: BuluskyMountConfig, password: String
    ) async throws -> (token: String, userId: String) {
        let base = mount.kind.normalizedAddress(mount.address)
        guard let url = URL(string: "\(base)/Users/AuthenticateByName") else {
            throw BuluskyMountError.message("请输入有效的服务器地址。")
        }
        var req = URLRequest(url: url, timeoutInterval: 20)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(authHeader(), forHTTPHeaderField: "X-Emby-Authorization")
        req.setValue(authHeader(), forHTTPHeaderField: "Authorization")
        req.httpBody = try JSONSerialization.data(
            withJSONObject: ["Username": mount.username, "Pw": password]
        )
        let (data, resp) = try await BuluskyMountHTTP.data(
            for: req, verifyCert: mount.verifyCert
        )
        if let http = resp as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw BuluskyMountError.http(http.statusCode)
        }
        let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any]
        let token = obj?["AccessToken"] as? String ?? ""
        let userId = (obj?["User"] as? [String: Any])?["Id"] as? String ?? ""
        guard !token.isEmpty, !userId.isEmpty else {
            throw BuluskyMountError.message("登录响应异常，请检查服务器类型与地址。")
        }
        return (token, userId)
    }

    /// Paged library fetch; each page is published as a batch so the wall
    /// fills incrementally. Throws on failure — partial pages already
    /// delivered stay merged (the store marks the mount incomplete).
    public static func fetchLibrary(
        mount: BuluskyMountConfig,
        token: String,
        onBatch: @MainActor ([AppleLibraryItem]) -> Void
    ) async throws -> [AppleLibraryItem] {
        let base = mount.kind.normalizedAddress(mount.address)
        guard !token.isEmpty, !mount.userId.isEmpty else {
            throw BuluskyMountError.message("尚未登录媒体服务器。")
        }
        let pageSize = 500
        let maxItems = 500_000
        var fetched = 0
        var total = -1
        var delivered: [AppleLibraryItem] = []
        while true {
            try Task.checkCancellation()
            let query = "Recursive=true&IncludeItemTypes=Movie,Series"
                + "&Fields=Overview,ProductionYear,CommunityRating,Genres,ProductionLocations,ChildCount,PremiereDate,DateCreated"
                + "&StartIndex=\(fetched)&Limit=\(pageSize)"
            guard let url = URL(string: "\(base)/Users/\(mount.userId)/Items?\(query)") else {
                throw BuluskyMountError.message("服务器地址无效。")
            }
            var req = URLRequest(url: url, timeoutInterval: 30)
            req.setValue(authHeader(token: token), forHTTPHeaderField: "X-Emby-Authorization")
            req.setValue(authHeader(token: token), forHTTPHeaderField: "Authorization")
            let (data, resp) = try await BuluskyMountHTTP.data(
                for: req, verifyCert: mount.verifyCert
            )
            if let http = resp as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
                throw BuluskyMountError.http(http.statusCode)
            }
            let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any]
            if total < 0 { total = (obj?["TotalRecordCount"] as? NSNumber)?.intValue ?? -1 }
            let rows = obj?["Items"] as? [[String: Any]] ?? []
            fetched += rows.count
            let items = rows.compactMap { mapItem($0, mount: mount, base: base) }
            delivered.append(contentsOf: items)
            if !items.isEmpty {
                await onBatch(items)
            }
            if rows.count < pageSize { break }
            if total >= 0 && fetched >= total { break }
            if delivered.count >= maxItems { break }
        }
        return delivered
    }

    private static func mapItem(
        _ row: [String: Any], mount: BuluskyMountConfig, base: String
    ) -> AppleLibraryItem? {
        guard let id = row["Id"] as? String, !id.isEmpty else { return nil }
        let name = row["Name"] as? String ?? "未命名"
        let type = row["Type"] as? String ?? ""
        let isSeries = type.caseInsensitiveCompare("Series") == .orderedSame
        let genres = row["Genres"] as? [String] ?? []
        let region = (row["ProductionLocations"] as? [String])?.first ?? ""
        let year = (row["ProductionYear"] as? NSNumber)?.intValue
        let ratingRaw = (row["CommunityRating"] as? NSNumber)?.doubleValue
        let rating = (ratingRaw ?? 0) > 0 ? ratingRaw : nil
        let childCount = (row["ChildCount"] as? NSNumber)?.intValue ?? 0
        let updated = parseServerDate(row["DateCreated"] as? String)
            ?? parseServerDate(row["PremiereDate"] as? String)
            ?? Date().timeIntervalSince1970
        let category: String
        if genres.contains(where: { $0.contains("纪录") || $0.caseInsensitiveCompare("Documentary") == .orderedSame }) {
            category = "纪录片"
        } else if genres.contains(where: { $0.contains("演唱会") || $0.caseInsensitiveCompare("Concert") == .orderedSame }) {
            category = "演唱会"
        } else if isSeries && genres.contains(where: { $0.contains("动画") || $0.caseInsensitiveCompare("Animation") == .orderedSame }) {
            category = "动漫"
        } else {
            category = isSeries ? "电视剧" : "电影"
        }
        return AppleLibraryItem(
            id: "\(mount.id.uuidString):mediaserver:\(id)",
            mountId: mount.id,
            mountKind: mount.kind,
            mountName: mount.displayName,
            title: name,
            category: category,
            genre: genres.first ?? "",
            region: region,
            playRef: id,
            posterRef: "\(base)/Items/\(id)/Images/Primary",
            year: (year ?? 0) > 0 ? year : nil,
            rating: rating,
            overview: row["Overview"] as? String,
            subText: isSeries
                ? (childCount > 0 ? "共 \(childCount) 季" : "剧集")
                : (year.map { "\($0)" } ?? ""),
            isSeries: isSeries,
            seasonCount: isSeries ? max(childCount, 1) : 0,
            updatedAt: updated
        )
    }

    public static func fetchEpisodes(
        mount: BuluskyMountConfig, token: String, seriesId: String
    ) async throws -> [AppleLibraryEpisode] {
        let base = mount.kind.normalizedAddress(mount.address)
        let pageSize = 500
        var fetched = 0
        var total = -1
        var keyed: [(season: Int, index: Int, episode: AppleLibraryEpisode)] = []
        while true {
            let query = "UserId=\(mount.userId)&Fields=Overview&StartIndex=\(fetched)&Limit=\(pageSize)"
            guard let url = URL(string: "\(base)/Shows/\(seriesId)/Episodes?\(query)") else {
                throw BuluskyMountError.message("服务器地址无效。")
            }
            var req = URLRequest(url: url, timeoutInterval: 30)
            req.setValue(authHeader(token: token), forHTTPHeaderField: "X-Emby-Authorization")
            req.setValue(authHeader(token: token), forHTTPHeaderField: "Authorization")
            let (data, resp) = try await BuluskyMountHTTP.data(
                for: req, verifyCert: mount.verifyCert
            )
            if let http = resp as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
                throw BuluskyMountError.http(http.statusCode)
            }
            let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any]
            if total < 0 { total = (obj?["TotalRecordCount"] as? NSNumber)?.intValue ?? -1 }
            let rows = obj?["Items"] as? [[String: Any]] ?? []
            fetched += rows.count
            for row in rows {
                guard let id = row["Id"] as? String, !id.isEmpty else { continue }
                let season = (row["ParentIndexNumber"] as? NSNumber)?.intValue
                let index = (row["IndexNumber"] as? NSNumber)?.intValue
                let name = row["Name"] as? String ?? ""
                let label: String
                if let season, let index {
                    label = "S\(season)E\(index) \(name)".trimmingCharacters(in: .whitespaces)
                } else {
                    label = name.isEmpty ? "第 \(keyed.count + 1) 集" : name
                }
                keyed.append((season ?? Int.max, index ?? Int.max,
                              AppleLibraryEpisode(id: id, title: label, playRef: id)))
            }
            if rows.count < pageSize { break }
            if total >= 0 && fetched >= total { break }
            if keyed.count >= 2000 { break }
        }
        // Numeric season/episode order (v21): E2 before E10 regardless of
        // server paging order; unnumbered entries keep server order last.
        return keyed.enumerated()
            .sorted { ($0.element.season, $0.element.index, $0.offset)
                    < ($1.element.season, $1.element.index, $1.offset) }
            .map { $0.element.episode }
    }

    private static func parseServerDate(_ raw: String?) -> Double? {
        guard let raw, !raw.isEmpty else { return nil }
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let date = formatter.date(from: raw) { return date.timeIntervalSince1970 }
        formatter.formatOptions = [.withInternetDateTime]
        return formatter.date(from: raw)?.timeIntervalSince1970
    }
}

// MARK: - Library cache snapshot (partial results survive a crash/quit)

public struct BuluskyLibraryCacheSnapshot: Codable {
    public var items: [AppleLibraryItem] = []
    public var completeMountIds: [String] = []
    public var lastCompleteAt: [String: Double] = [:]
    public var savedAt: Double = 0
    /// True when the saved wall is known to be a partial scan.
    public var incomplete: Bool = false
    public init() {}
}

public enum BuluskyLibraryCache {
    public static var fileURL: URL {
        BuluskyConfigStore.directory.appendingPathComponent("bulusky-library-cache.json")
    }
    private static var backupURL: URL {
        BuluskyConfigStore.directory.appendingPathComponent("bulusky-library-cache.json.bak")
    }

    public static func load() -> BuluskyLibraryCacheSnapshot? {
        for url in [fileURL, backupURL] {
            if let data = try? Data(contentsOf: url),
               let value = try? JSONDecoder().decode(BuluskyLibraryCacheSnapshot.self, from: data) {
                return value
            }
        }
        return nil
    }

    /// Atomic write with backup; a failed save never clobbers the old cache.
    public static func save(_ snapshot: BuluskyLibraryCacheSnapshot) {
        let fm = FileManager.default
        do {
            try fm.createDirectory(at: BuluskyConfigStore.directory, withIntermediateDirectories: true)
            let data = try JSONEncoder().encode(snapshot)
            let tmp = BuluskyConfigStore.directory
                .appendingPathComponent("bulusky-library-cache.json.tmp")
            try data.write(to: tmp, options: [.atomic])
            if fm.fileExists(atPath: fileURL.path) {
                try? fm.removeItem(at: backupURL)
                try? fm.copyItem(at: fileURL, to: backupURL)
                _ = try fm.replaceItemAt(fileURL, withItemAt: tmp)
            } else {
                try fm.moveItem(at: tmp, to: fileURL)
            }
        } catch {
            BuluskyCrashLog.record(category: "library-cache-save", error: error)
        }
    }
}

// MARK: - Library store: cache-first wall, incremental scan, stable order

@MainActor
public final class BuluskyLibraryStore: ObservableObject {
    @Published public private(set) var items: [AppleLibraryItem] = []
    @Published public private(set) var isScanning = false
    @Published public private(set) var statusText = ""
    @Published public private(set) var cacheLoaded = false
    /// Mount ids whose last scan did not complete; their wall is partial.
    @Published public private(set) var incompleteMountIds: Set<String> = []

    private var completeMountIds: Set<String> = []
    private var lastCompleteAt: [String: Double] = [:]
    private var scanTask: Task<Void, Never>?
    private var pendingMerge: [AppleLibraryItem] = []
    private var lastPublish = Date.distantPast
    private var lastPartialSave = Date.distantPast
    private var saveTask: Task<Void, Never>?
    private var scopedLocalRoot: URL?

    public init() {}

    public var hasIncompleteWall: Bool { !incompleteMountIds.isEmpty }

    public func visibleItems(enabledMountIds: Set<UUID>) -> [AppleLibraryItem] {
        BuluskyTitleFilter.dedupe(items.filter { enabledMountIds.contains($0.mountId) })
    }

    /// Show the last saved wall first. A background incremental scan runs
    /// only when the cache is empty for a mount, its last scan was
    /// incomplete, or the last complete scan is older than 12 hours.
    public func ensureLoadedAndMaybeScan(state: BuluskyAppState) {
        if !cacheLoaded {
            cacheLoaded = true
            let snapshot = BuluskyLibraryCache.load()
            if let snapshot {
                items = BuluskyTitleFilter.dedupe(snapshot.items)
                completeMountIds = Set(snapshot.completeMountIds)
                lastCompleteAt = snapshot.lastCompleteAt
                let known = Set(state.mounts.map { $0.id.uuidString })
                incompleteMountIds = known.subtracting(completeMountIds)
                    .filter { id in items.contains { $0.mountId.uuidString == id } }
                if snapshot.incomplete && incompleteMountIds.isEmpty {
                    incompleteMountIds = known.subtracting(completeMountIds)
                }
            }
        }
        guard !isScanning else { return }
        let now = Date().timeIntervalSince1970
        let due = state.mounts.filter { mount in
            guard mount.enabled, mount.kind != .smb else { return false }
            let key = mount.id.uuidString
            if !completeMountIds.contains(key) { return true }
            let last = lastCompleteAt[key] ?? 0
            return now - last > 12 * 3600
        }
        guard !due.isEmpty else {
            if statusText.isEmpty, !items.isEmpty {
                statusText = "已显示上次扫描的 \(items.count) 部"
            }
            return
        }
        let partial = due.contains { incompleteMountIds.contains($0.id.uuidString) }
        statusText = partial
            ? "上次扫描未完成，已显示 \(items.count) 部，正在后台增量续扫"
            : "正在后台增量检查"
        startScan(state: state, mounts: due, manual: false)
    }

    /// Manual refresh is the only full rescan; deletions apply only after a
    /// mount completes successfully.
    public func manualRefresh(state: BuluskyAppState, mountId: UUID? = nil) {
        guard !isScanning else { return }
        let targets = state.mounts.filter {
            $0.enabled && $0.kind != .smb && (mountId == nil || $0.id == mountId)
        }
        guard !targets.isEmpty else {
            statusText = "暂无已启用的挂载，请先在设置中添加。"
            return
        }
        statusText = "正在全量刷新扫描"
        startScan(state: state, mounts: targets, manual: true)
    }

    public func cancelScan() {
        scanTask?.cancel()
    }

    public func removeMountItems(mountId: UUID) {
        items.removeAll { $0.mountId == mountId }
        completeMountIds.remove(mountId.uuidString)
        incompleteMountIds.remove(mountId.uuidString)
        lastCompleteAt[mountId.uuidString] = nil
        persistSnapshot(incomplete: hasIncompleteWall)
    }

    private func startScan(state: BuluskyAppState, mounts: [BuluskyMountConfig], manual: Bool) {
        isScanning = true
        scanTask = Task { [weak self] in
            guard let self else { return }
            var failures: [String] = []
            for mount in mounts {
                if Task.isCancelled { break }
                do {
                    let scanned = try await self.scanMount(state: state, mount: mount)
                    self.flushPending()
                    // Complete success: replace this mount's slice so deleted
                    // entries disappear; other mounts keep their wall.
                    self.items.removeAll { $0.mountId == mount.id }
                    self.items.append(contentsOf: BuluskyTitleFilter.dedupe(scanned))
                    self.completeMountIds.insert(mount.id.uuidString)
                    self.incompleteMountIds.remove(mount.id.uuidString)
                    self.lastCompleteAt[mount.id.uuidString] = Date().timeIntervalSince1970
                    self.persistSnapshot(incomplete: self.hasIncompleteWall)
                } catch is CancellationError {
                    self.flushPending()
                    self.incompleteMountIds.insert(mount.id.uuidString)
                    self.persistSnapshot(incomplete: true)
                    break
                } catch {
                    // One mount failing never crashes the page or drops its
                    // previously merged wall.
                    self.flushPending()
                    self.incompleteMountIds.insert(mount.id.uuidString)
                    BuluskyCrashLog.record(category: "library-scan", error: error)
                    failures.append(mount.displayName)
                    self.persistSnapshot(incomplete: true)
                }
            }
            self.flushPending()
            // One stable re-sort at the very end; during the scan existing
            // cards never move (remote focus / scroll position stay put).
            self.items = BuluskyTitleFilter.dedupe(
                self.items.sorted { $0.updatedAt > $1.updatedAt }
            )
            self.isScanning = false
            if Task.isCancelled {
                self.statusText = "扫描已取消，已保留已扫到的 \(self.items.count) 部（未完成）"
            } else if !failures.isEmpty {
                self.statusText = "\(failures.joined(separator: "、")) 扫描异常，已保留上次结果（日志已落盘）"
            } else if manual {
                self.statusText = "刷新完成，共 \(self.items.count) 部"
            } else {
                self.statusText = "已显示 \(self.items.count) 部"
            }
            self.persistSnapshot(incomplete: self.hasIncompleteWall)
        }
    }

    /// Merge a batch without moving existing cards; publish at most about
    /// once a second and persist partial progress at most every 8 seconds.
    private func mergeBatch(_ batch: [AppleLibraryItem]) {
        pendingMerge.append(contentsOf: batch)
        let now = Date()
        if now.timeIntervalSince(lastPublish) >= 1.2 {
            flushPending()
        }
        if now.timeIntervalSince(lastPartialSave) >= 8 {
            lastPartialSave = now
            flushPending()
            persistSnapshot(incomplete: true)
        }
    }

    private func flushPending() {
        guard !pendingMerge.isEmpty else { return }
        lastPublish = Date()
        var indexById: [String: Int] = [:]
        for (index, item) in items.enumerated() { indexById[item.id] = index }
        for item in pendingMerge {
            if let index = indexById[item.id] {
                items[index] = item
            } else {
                indexById[item.id] = items.count
                items.append(item)
            }
        }
        pendingMerge = []
    }

    private func persistSnapshot(incomplete: Bool) {
        var snapshot = BuluskyLibraryCacheSnapshot()
        snapshot.items = items
        snapshot.completeMountIds = Array(completeMountIds)
        snapshot.lastCompleteAt = lastCompleteAt
        snapshot.savedAt = Date().timeIntervalSince1970
        snapshot.incomplete = incomplete
        let previous = saveTask
        saveTask = Task.detached(priority: .utility) {
            await previous?.value
            BuluskyLibraryCache.save(snapshot)
        }
    }

    // MARK: Per-kind scanning (each isolated; errors keep the old wall)

    private func scanMount(
        state: BuluskyAppState, mount: BuluskyMountConfig
    ) async throws -> [AppleLibraryItem] {
        switch mount.kind {
        case .webdav:
            return try await scanWebDav(state: state, mount: mount)
        case .emby, .jellyfin, .fnos, .ugreen, .zspace:
            return try await scanMediaServer(state: state, mount: mount)
        case .local:
            return try await scanLocal(mount: mount)
        case .smb:
            throw BuluskyMountError.message("SMB 尚未接通。")
        }
    }

    private func scanMediaServer(
        state: BuluskyAppState, mount: BuluskyMountConfig
    ) async throws -> [AppleLibraryItem] {
        var effective = mount
        var token = state.mountToken(for: mount)
        if token.isEmpty || effective.userId.isEmpty {
            let password = state.mountPassword(for: mount)
            let login = try await BuluskyMediaServerClient.login(mount: mount, password: password)
            token = login.token
            effective.userId = login.userId
            state.updateMountUserId(id: mount.id, userId: login.userId)
            state.saveMountToken(id: mount.id, token: token)
        }
        do {
            return try await BuluskyMediaServerClient.fetchLibrary(
                mount: effective, token: token
            ) { [weak self] batch in
                self?.mergeBatch(batch)
            }
        } catch let error as BuluskyMountError {
            // Expired token: re-login once with the Keychain password.
            if case .http(let code) = error, code == 401 || code == 403 {
                let password = state.mountPassword(for: mount)
                let login = try await BuluskyMediaServerClient.login(mount: mount, password: password)
                effective.userId = login.userId
                state.updateMountUserId(id: mount.id, userId: login.userId)
                state.saveMountToken(id: mount.id, token: login.token)
                return try await BuluskyMediaServerClient.fetchLibrary(
                    mount: effective, token: login.token
                ) { [weak self] batch in
                    self?.mergeBatch(batch)
                }
            } else {
                throw error
            }
        }
    }

    private func scanWebDav(
        state: BuluskyAppState, mount: BuluskyMountConfig
    ) async throws -> [AppleLibraryItem] {
        let password = state.mountPassword(for: mount)
        let root = mount.kind.normalizedAddress(mount.address)
        guard let rootUrl = URL(string: root) else {
            throw BuluskyMountError.message("WebDAV 地址无效。")
        }
        // Path auto-recognition: configured/explicit path first; when the
        // user left it empty probe root first, then /dav. A legacy saved
        // /dav also falls back to root. 401/403 on one candidate does not
        // stop probing the others (wrong path can 403 while root works).
        var candidates = [rootUrl]
        if rootUrl.path.isEmpty || rootUrl.path == "/" {
            if let dav = URL(string: root + "/dav") { candidates.append(dav) }
        } else if var comps = URLComponents(url: rootUrl, resolvingAgainstBaseURL: false) {
            comps.path = ""
            if let bare = comps.url, !candidates.contains(bare) {
                candidates.append(bare)
            }
            if rootUrl.path != "/dav", let dav = URL(string: root + "/dav"),
               !candidates.contains(dav) {
                candidates.append(dav)
            }
        }
        var startUrl: URL?
        var firstEntries: [WebDavEntry] = []
        var lastError: Error?
        for candidate in candidates {
            do {
                firstEntries = try await WebDavClient.listDirectory(
                    url: candidate, username: mount.username,
                    password: password, verifyCert: mount.verifyCert
                )
                startUrl = candidate
                break
            } catch let error as BuluskyMountError {
                // Keep probing remaining path candidates even on 401/403;
                // if every candidate fails the last error is thrown below.
                lastError = error
            } catch {
                lastError = error
            }
        }
        guard let start = startUrl else {
            throw lastError ?? BuluskyMountError.message("连接 WebDAV 失败。")
        }

        var collected: [AppleLibraryItem] = []
        var visited = Set<String>([start.absoluteString])
        var queue: [(url: URL, category: String, depth: Int)] = []
        func absorb(_ entries: [WebDavEntry], category: String, depth: Int) {
            var batch: [AppleLibraryItem] = []
            for entry in entries {
                if entry.isDirectory {
                    if depth < 12, visited.insert(entry.url).inserted,
                       let next = URL(string: entry.url) {
                        queue.append((next, entry.name, depth + 1))
                    }
                } else if entry.isVideo {
                    batch.append(AppleLibraryItem(
                        id: "\(mount.id.uuidString):webdav:\(SecurityStore.sha256Hex(entry.url))",
                        mountId: mount.id,
                        mountKind: mount.kind,
                        mountName: mount.displayName,
                        title: BuluskyTitleFilter.cleanedTitle(entry.name),
                        category: category,
                        playRef: entry.url,
                        posterRef: WebDavSibling.posterUrl(for: entry.url),
                        subText: category,
                        updatedAt: entry.modifiedAt > 0
                            ? entry.modifiedAt : Date().timeIntervalSince1970
                    ))
                }
            }
            if !batch.isEmpty {
                collected.append(contentsOf: batch)
                mergeBatch(batch)
            }
        }
        absorb(firstEntries, category: "", depth: 0)
        var directories = 1
        while !queue.isEmpty {
            try Task.checkCancellation()
            let chunk = Array(queue.prefix(4))
            queue.removeFirst(chunk.count)
            directories += chunk.count
            if directories > 20_000 { break }
            // Bounded concurrency, results absorbed in queue order so card
            // positions stay deterministic while scanning.
            let results = await withTaskGroup(
                of: (Int, [WebDavEntry]?).self
            ) { group in
                for (offset, node) in chunk.enumerated() {
                    group.addTask {
                        let entries = try? await WebDavClient.listDirectory(
                            url: node.url, username: mount.username,
                            password: password, verifyCert: mount.verifyCert
                        )
                        return (offset, entries)
                    }
                }
                var byOffset: [Int: [WebDavEntry]?] = [:]
                for await (offset, entries) in group {
                    byOffset[offset] = entries
                }
                return byOffset
            }
            for (offset, node) in chunk.enumerated() {
                if let entries = results[offset] ?? nil {
                    absorb(entries, category: node.category, depth: node.depth)
                }
                // A single unreadable subfolder is skipped, not fatal; the
                // root listing above is the one that must succeed.
            }
            if collected.count >= 500_000 { break }
        }
        return collected
    }

    private func scanLocal(mount: BuluskyMountConfig) async throws -> [AppleLibraryItem] {
        guard let root = Self.resolveLocalRoot(mount: mount) else {
            throw BuluskyMountError.message("本地文件夹授权已失效，请重新选择文件夹。")
        }
        let accessing = root.startAccessingSecurityScopedResource()
        defer { if accessing { root.stopAccessingSecurityScopedResource() } }
        let videoExts: Set<String> = [
            "mp4", "mkv", "ts", "m3u8", "mov", "avi", "flv", "wmv", "webm", "m4v", "rmvb"
        ]
        let fm = FileManager.default
        guard let enumerator = fm.enumerator(
            at: root,
            includingPropertiesForKeys: [.isDirectoryKey, .contentModificationDateKey],
            options: [.skipsHiddenFiles]
        ) else {
            throw BuluskyMountError.message("无法读取本地文件夹。")
        }
        var collected: [AppleLibraryItem] = []
        var batch: [AppleLibraryItem] = []
        for case let fileUrl as URL in enumerator {
            try Task.checkCancellation()
            let values = try? fileUrl.resourceValues(
                forKeys: [.isDirectoryKey, .contentModificationDateKey]
            )
            if values?.isDirectory == true { continue }
            guard videoExts.contains(fileUrl.pathExtension.lowercased()) else { continue }
            let relative = String(fileUrl.path.dropFirst(root.path.count))
                .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            let category = fileUrl.deletingLastPathComponent().lastPathComponent
            let poster = ["jpg", "png"].first { ext in
                fm.fileExists(
                    atPath: fileUrl.deletingPathExtension()
                        .appendingPathExtension(ext).path
                )
            }.map { ext in
                String(
                    fileUrl.deletingPathExtension().appendingPathExtension(ext).path
                        .dropFirst(root.path.count)
                ).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            }
            batch.append(AppleLibraryItem(
                id: "\(mount.id.uuidString):local:\(SecurityStore.sha256Hex(relative))",
                mountId: mount.id,
                mountKind: mount.kind,
                mountName: mount.displayName,
                title: BuluskyTitleFilter.cleanedTitle(fileUrl.lastPathComponent),
                category: category == root.lastPathComponent ? "" : category,
                playRef: relative,
                posterRef: poster,
                subText: category == root.lastPathComponent ? "" : category,
                updatedAt: values?.contentModificationDate?.timeIntervalSince1970
                    ?? Date().timeIntervalSince1970
            ))
            if batch.count >= 200 {
                collected.append(contentsOf: batch)
                mergeBatch(batch)
                batch = []
            }
            if collected.count + batch.count >= 500_000 { break }
        }
        if !batch.isEmpty {
            collected.append(contentsOf: batch)
            mergeBatch(batch)
        }
        return collected
    }

    public static func resolveLocalRoot(mount: BuluskyMountConfig) -> URL? {
        if let bookmark = mount.localBookmark {
            var stale = false
            #if os(macOS)
            let options: URL.BookmarkResolutionOptions = [.withSecurityScope]
            #else
            let options: URL.BookmarkResolutionOptions = []
            #endif
            if let url = try? URL(
                resolvingBookmarkData: bookmark,
                options: options,
                relativeTo: nil,
                bookmarkDataIsStale: &stale
            ) {
                return url
            }
        }
        if !mount.localPath.isEmpty {
            return URL(fileURLWithPath: mount.localPath)
        }
        return nil
    }

    // MARK: Playback / poster resolution (credentials attached at play time)

    public func play(
        item: AppleLibraryItem,
        episode: AppleLibraryEpisode? = nil,
        queue: [AppleLibraryEpisode] = [],
        queueIndex: Int = 0,
        state: BuluskyAppState
    ) {
        guard let mount = state.mounts.first(where: { $0.id == item.mountId }) else {
            state.statusMessage = "该挂载已被删除，无法播放。"
            return
        }
        let ref = episode?.playRef ?? item.playRef
        let title = episode.map { "\(item.displayTitle) · \($0.title)" } ?? item.displayTitle
        switch mount.kind {
        case .webdav:
            var headers: [String: String] = [:]
            if !mount.username.isEmpty {
                let token = Data(
                    "\(mount.username):\(state.mountPassword(for: mount))".utf8
                ).base64EncodedString()
                headers["Authorization"] = "Basic \(token)"
            }
            state.playExternal(name: title, url: ref, headers: headers)
        case .emby, .jellyfin, .fnos, .ugreen, .zspace:
            let base = mount.kind.normalizedAddress(mount.address)
            let token = state.mountToken(for: mount)
            let headers = token.isEmpty
                ? [:]
                : ["Authorization": "MediaBrowser Token=\(token)"]
            state.playExternal(
                name: title,
                url: token.isEmpty ? "\(base)/Videos/\(ref)/stream?static=true" : "\(base)/Videos/\(ref)/stream?static=true&api_key=\(token)",
                headers: headers
            )
        case .local:
            guard let root = Self.resolveLocalRoot(mount: mount) else {
                state.statusMessage = "本地文件夹授权已失效，请重新选择文件夹。"
                return
            }
            if let previous = scopedLocalRoot, previous != root {
                previous.stopAccessingSecurityScopedResource()
            }
            _ = root.startAccessingSecurityScopedResource()
            scopedLocalRoot = root
            let fileUrl = root.appendingPathComponent(ref)
            state.playExternal(name: title, url: fileUrl.absoluteString, headers: [:])
        case .smb:
            state.statusMessage = "SMB 尚未接通。"
            return
        }
        state.libraryQueue = queue
        state.libraryQueueItem = item
        state.libraryQueueIndex = queueIndex
    }

    public func posterURLString(item: AppleLibraryItem, state: BuluskyAppState) -> String? {
        guard let poster = item.posterRef, !poster.isEmpty else { return nil }
        if poster.contains("://") { return poster }
        if item.mountKind == .local,
           let mount = state.mounts.first(where: { $0.id == item.mountId }),
           let root = Self.resolveLocalRoot(mount: mount) {
            return root.appendingPathComponent(poster).absoluteString
        }
        return poster
    }

    public func posterHeaders(item: AppleLibraryItem, state: BuluskyAppState) -> [String: String] {
        guard let mount = state.mounts.first(where: { $0.id == item.mountId }) else {
            return [:]
        }
        switch mount.kind {
        case .webdav:
            guard !mount.username.isEmpty else { return [:] }
            let token = Data(
                "\(mount.username):\(state.mountPassword(for: mount))".utf8
            ).base64EncodedString()
            return ["Authorization": "Basic \(token)"]
        case .emby, .jellyfin, .fnos, .ugreen, .zspace:
            let token = state.mountToken(for: mount)
            return token.isEmpty ? [:] : ["Authorization": "MediaBrowser Token=\(token)"]
        case .smb, .local:
            return [:]
        }
    }
}
