import Foundation

public struct VodItem: Identifiable, Equatable {
    public let id: String
    public let title: String
    public let streamUrl: String
    public let isEpisode: Bool
    public let seriesTitle: String?
    public let season: Int
    public let episode: Int
    public let posterUrl: String?
}

public struct SeriesGroup: Identifiable, Equatable {
    public var id: String { title }
    public let title: String
    public let episodes: [VodItem]
}

public enum XtreamVodClient {
    public static func apiUrl(server: String, username: String, password: String, action: String, extra: String = "") -> URL? {
        let base = server.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let u = username.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? username
        let p = password.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? password
        let tail = extra.isEmpty ? "" : "&\(extra)"
        return URL(string: "\(base)/player_api.php?username=\(u)&password=\(p)&action=\(action)\(tail)")
    }

    public static func movieStreamUrl(server: String, username: String, password: String, streamId: String, ext: String = "mp4") -> String {
        let base = server.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        return "\(base)/movie/\(username)/\(password)/\(streamId).\(ext)"
    }

    public static func seriesStreamUrl(server: String, username: String, password: String, episodeId: String, ext: String = "mp4") -> String {
        let base = server.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        return "\(base)/series/\(username)/\(password)/\(episodeId).\(ext)"
    }
}

public struct MediaServerConfig: Codable, Equatable {
    public var serverUrl: String
    public var username: String
    public var accessToken: String
    public var userId: String

    public init(serverUrl: String = "", username: String = "", accessToken: String = "", userId: String = "") {
        self.serverUrl = serverUrl
        self.username = username
        self.accessToken = accessToken
        self.userId = userId
    }

    public func streamUrl(itemId: String) -> String {
        let base = serverUrl.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        return "\(base)/Videos/\(itemId)/stream?static=true&api_key=\(accessToken)"
    }
}

public enum JellyfinEmbyClient {
    public static func authenticate(serverUrl: String, username: String, password: String) async throws -> MediaServerConfig {
        let base = serverUrl.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = URL(string: "\(base)/Users/AuthenticateByName") else { throw URLError(.badURL) }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("MediaBrowser Client=\"bulusky TV\", Device=\"Apple\", DeviceId=\"bulusky-tv\", Version=\"1.2.0\"", forHTTPHeaderField: "X-Emby-Authorization")
        req.httpBody = try JSONSerialization.data(withJSONObject: ["Username": username, "Pw": password])
        let (data, _) = try await URLSession.shared.data(for: req)
        let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any]
        let token = obj?["AccessToken"] as? String ?? ""
        let user = obj?["User"] as? [String: Any]
        let userId = user?["Id"] as? String ?? ""
        return MediaServerConfig(serverUrl: base, username: username, accessToken: token, userId: userId)
    }
}

public enum M3uEpisodeAggregator {
    private static let pattern = #"^(.*?)[ ._\-\[\(]*(?:[Ss](\d{1,2})\s*[Ee](\d{1,4})|[Ee][Pp]?\s*(\d{1,4})|第\s*(\d{1,4})\s*[集话期])"#

    public static func group(entries: [(title: String, url: String)]) -> (series: [SeriesGroup], movies: [VodItem]) {
        let regex = try? NSRegularExpression(pattern: pattern)
        var seriesMap: [String: [VodItem]] = [:]
        var movies: [VodItem] = []

        for (idx, e) in entries.enumerated() {
            let ns = e.title as NSString
            let range = NSRange(location: 0, length: ns.length)
            if let m = regex?.firstMatch(in: e.title, range: range), m.range(at: 1).location != NSNotFound {
                let rawTitle = ns.substring(with: m.range(at: 1)).trimmingCharacters(in: CharacterSet(charactersIn: " -_.[]()"))
                let season = m.range(at: 2).location != NSNotFound ? (Int(ns.substring(with: m.range(at: 2))) ?? 1) : 1
                let epStr = [3, 4, 5].compactMap { m.range(at: $0).location != NSNotFound ? ns.substring(with: m.range(at: $0)) : nil }.first ?? "1"
                let ep = Int(epStr) ?? 1
                let item = VodItem(id: "\(idx)", title: e.title, streamUrl: e.url, isEpisode: true, seriesTitle: rawTitle, season: season, episode: ep, posterUrl: nil)
                seriesMap[rawTitle, default: []].append(item)
            } else {
                movies.append(VodItem(id: "\(idx)", title: e.title, streamUrl: e.url, isEpisode: false, seriesTitle: nil, season: 1, episode: 1, posterUrl: nil))
            }
        }
        let groups = seriesMap.map { k, v in
            SeriesGroup(title: k, episodes: v.sorted { ($0.season, $0.episode) < ($1.season, $1.episode) })
        }
        return (groups, movies)
    }
}

public struct SmbConfig: Codable, Equatable {
    public var name: String = "我的 SMB"
    public var host: String = ""
    public var share: String = ""
    public var path: String = ""
    public var username: String = ""
    public var password: String = ""
    public init() {}

    public func buildSmbUrl() -> String {
        let auth = username.isEmpty ? "" : "\(username):\(password)@"
        let cleanShare = share.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let cleanPath = path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        return cleanPath.isEmpty ? "smb://\(auth)\(host)/\(cleanShare)" : "smb://\(auth)\(host)/\(cleanShare)/\(cleanPath)"
    }
}
