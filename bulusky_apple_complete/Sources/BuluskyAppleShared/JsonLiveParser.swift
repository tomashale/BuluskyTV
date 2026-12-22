import Foundation

public struct JsonLiveChannel: Equatable, Hashable, Sendable {
    public let name: String
    public let url: String
    public let group: String
    public let logo: String
    public let epgURL: String
    public let userAgent: String

    public init(name: String, url: String, group: String = "默认分组", logo: String = "", epgURL: String = "", userAgent: String = "") {
        self.name = name
        self.url = url
        self.group = group
        self.logo = logo
        self.epgURL = epgURL
        self.userAgent = userAgent
    }
}

public struct JsonLivePlaylistRef: Equatable, Hashable, Sendable {
    public let name: String
    public let url: String
    public let epgURL: String
    public let userAgent: String
}

public struct JsonLiveParseResult: Sendable {
    public var channels: [JsonLiveChannel] = []
    public var playlists: [JsonLivePlaylistRef] = []
    public var ignoredSpider: Bool = false
}

public enum JsonLiveParser {
    private static func isPlayableURL(_ s: String) -> Bool {
        let lower = s.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return ["http://", "https://", "rtsp://", "rtmp://", "udp://", "rtp://"].contains { lower.hasPrefix($0) }
    }

    private static func pick(_ dict: [String: Any], _ keys: [String]) -> String {
        for k in keys {
            if let v = dict[k] as? String {
                let t = v.trimmingCharacters(in: .whitespacesAndNewlines)
                if !t.isEmpty { return t }
            }
        }
        return ""
    }

    public static func parse(_ rawJSON: String) throws -> JsonLiveParseResult {
        guard let data = rawJSON.data(using: .utf8) else { return JsonLiveParseResult() }
        let root = try JSONSerialization.jsonObject(with: data, options: [])
        var result = JsonLiveParseResult()
        var seenChannels = Set<String>()
        var seenPlaylists = Set<String>()

        func addChannel(_ name: String, _ url: String, _ group: String, _ logo: String, _ epg: String, _ ua: String) {
            guard isPlayableURL(url) else { return }
            let u = url.trimmingCharacters(in: .whitespacesAndNewlines)
            let n = name.trimmingCharacters(in: .whitespacesAndNewlines)
            let key = "\(n)|\(u)"
            guard !seenChannels.contains(key) else { return }
            seenChannels.insert(key)
            result.channels.append(JsonLiveChannel(name: n.isEmpty ? u : n, url: u, group: group.isEmpty ? "默认分组" : group, logo: logo, epgURL: epg, userAgent: ua))
        }

        func addPlaylist(_ name: String, _ url: String, _ epg: String, _ ua: String) {
            guard isPlayableURL(url) else { return }
            let u = url.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !seenPlaylists.contains(u) else { return }
            seenPlaylists.insert(u)
            result.playlists.append(JsonLivePlaylistRef(name: name.isEmpty ? "JSON 直播列表" : name, url: u, epgURL: epg, userAgent: ua))
        }

        func handleList(_ arr: [Any], defaultGroup: String = "默认分组") {
            for case let entry as [String: Any] in arr {
                let name = pick(entry, ["name", "title", "channel_name"])
                let group = pick(entry, ["group", "category", "group_title", "group-title"])
                let effectiveGroup = group.isEmpty ? defaultGroup : group
                let logo = pick(entry, ["logo", "icon", "tvg_logo", "tvg-logo"])
                let epg = pick(entry, ["epg", "epg_url"])
                let ua = pick(entry, ["ua", "user_agent", "userAgent"])
                let url = pick(entry, ["url", "stream_url", "streamUrl", "link"])
                if !url.isEmpty { addChannel(name, url, effectiveGroup, logo, epg, ua) }
                if let urls = entry["urls"] as? [String] {
                    for u in urls { addChannel(name, u, effectiveGroup, logo, epg, ua) }
                }
            }
        }

        if let arr = root as? [Any] {
            handleList(arr)
            return result
        }
        if let dict = root as? [String: Any] {
            if dict["spider"] != nil { result.ignoredSpider = true }
            if let lives = dict["lives"] as? [Any] {
                for case let live as [String: Any] in lives {
                    let lname = pick(live, ["name", "title"])
                    let lepg = pick(live, ["epg", "epg_url"])
                    let lua = pick(live, ["ua", "user_agent", "userAgent"])
                    let lurl = pick(live, ["url"])
                    if !lurl.isEmpty { addPlaylist(lname, lurl, lepg, lua) }
                    if let inner = live["channels"] as? [Any] {
                        handleList(inner, defaultGroup: lname.isEmpty ? "默认分组" : lname)
                    }
                }
            }
            for key in ["channels", "streams", "data"] {
                if let list = dict[key] as? [Any] { handleList(list) }
            }
        }
        return result
    }
}
