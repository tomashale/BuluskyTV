import Foundation

public enum VodSourceKind: String, Codable, CaseIterable, Identifiable {
    case macCmsJson
    case xtream
    case jellyfin
    case emby
    case webdav
    case drpyJs

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .macCmsJson: return "MacCMS JSON"
        case .xtream: return "Xtream 点播"
        case .jellyfin: return "Jellyfin"
        case .emby: return "Emby"
        case .webdav: return "WebDAV"
        case .drpyJs: return "DRPY 脚本"
        }
    }
}

public struct VodAdFilterConfig: Codable, Equatable {
    public var adPaths: [String]
    public var durationFingerprints: [[Double]]
    public var excludedRecordIds: Set<String>
    public var maxDropRatio: Double

    public init(
        adPaths: [String] = [],
        durationFingerprints: [[Double]] = [],
        excludedRecordIds: Set<String> = [],
        maxDropRatio: Double = 0.15
    ) {
        self.adPaths = adPaths
        self.durationFingerprints = durationFingerprints
        self.excludedRecordIds = excludedRecordIds
        self.maxDropRatio = maxDropRatio
    }
}

public struct VodSourceConfig: Identifiable, Codable, Equatable {
    public let id: String
    public var name: String
    public var kind: VodSourceKind
    public var endpoint: String
    public var enabled: Bool
    public var priority: Int
    public var headers: [String: String]
    public var adFilter: VodAdFilterConfig

    public init(
        id: String = UUID().uuidString,
        name: String,
        kind: VodSourceKind = .macCmsJson,
        endpoint: String,
        enabled: Bool = true,
        priority: Int = 50,
        headers: [String: String] = [:],
        adFilter: VodAdFilterConfig = .init()
    ) {
        self.id = id
        self.name = name
        self.kind = kind
        self.endpoint = endpoint
        self.enabled = enabled
        self.priority = priority
        self.headers = headers
        self.adFilter = adFilter
    }
}

public struct VodSourceManifest: Codable, Equatable {
    public var version: Int
    public var verifiedAt: String?
    public var maxDropRatio: Double
    public var sources: [VodSourceConfig]

    public init(
        version: Int = 1,
        verifiedAt: String? = nil,
        maxDropRatio: Double = 0.15,
        sources: [VodSourceConfig] = []
    ) {
        self.version = version
        self.verifiedAt = verifiedAt
        self.maxDropRatio = maxDropRatio
        self.sources = sources
    }
}

public struct VodCategory: Identifiable, Codable, Equatable, Hashable {
    public let id: String
    public var name: String

    public init(id: String, name: String) {
        self.id = id
        self.name = name
    }
}

public struct VodSummary: Identifiable, Codable, Equatable {
    public let id: String
    public let sourceId: String
    public let remoteId: String
    public var title: String
    public var posterUrl: String?
    public var backdropUrl: String?
    public var category: String
    public var year: Int?
    public var area: String?
    public var genre: String?
    public var rating: Double?
    public var remarks: String?

    public init(
        id: String,
        sourceId: String,
        remoteId: String,
        title: String,
        posterUrl: String? = nil,
        backdropUrl: String? = nil,
        category: String = "",
        year: Int? = nil,
        area: String? = nil,
        genre: String? = nil,
        rating: Double? = nil,
        remarks: String? = nil
    ) {
        self.id = id
        self.sourceId = sourceId
        self.remoteId = remoteId
        self.title = title
        self.posterUrl = posterUrl
        self.backdropUrl = backdropUrl
        self.category = category
        self.year = year
        self.area = area
        self.genre = genre
        self.rating = rating
        self.remarks = remarks
    }
}

public struct VodPageResult: Codable, Equatable {
    public var page: Int
    public var pageCount: Int
    public var total: Int
    public var categories: [VodCategory]
    public var items: [VodSummary]

    public init(
        page: Int = 1,
        pageCount: Int = 1,
        total: Int = 0,
        categories: [VodCategory] = [],
        items: [VodSummary] = []
    ) {
        self.page = page
        self.pageCount = pageCount
        self.total = total
        self.categories = categories
        self.items = items
    }
}

public struct VodEpisode: Identifiable, Codable, Equatable {
    public let id: String
    public var name: String
    public var payload: String
    public var requiresLazyResolve: Bool

    public init(
        id: String,
        name: String,
        payload: String,
        requiresLazyResolve: Bool = false
    ) {
        self.id = id
        self.name = name
        self.payload = payload
        self.requiresLazyResolve = requiresLazyResolve
    }
}

public struct VodPlayLine: Identifiable, Codable, Equatable {
    public let id: String
    public var name: String
    public var episodes: [VodEpisode]

    public init(id: String, name: String, episodes: [VodEpisode]) {
        self.id = id
        self.name = name
        self.episodes = episodes
    }
}

public struct VodDetail: Identifiable, Codable, Equatable {
    public var summary: VodSummary
    public var description: String
    public var director: String?
    public var actors: String?
    public var lines: [VodPlayLine]

    public var id: String { summary.id }

    public init(
        summary: VodSummary,
        description: String = "",
        director: String? = nil,
        actors: String? = nil,
        lines: [VodPlayLine] = []
    ) {
        self.summary = summary
        self.description = description
        self.director = director
        self.actors = actors
        self.lines = lines
    }
}

public struct ResolvedMediaStream: Codable, Equatable {
    public var url: String
    public var format: String?
    public var headers: [String: String]
    public var needsWebSniff: Bool

    public init(
        url: String,
        format: String? = nil,
        headers: [String: String] = [:],
        needsWebSniff: Bool = false
    ) {
        self.url = url
        self.format = format
        self.headers = headers
        self.needsWebSniff = needsWebSniff
    }
}

/// 切线预算与健康度参数（对齐 rule-calibration.json 的默认基线）
public struct VodSwitchBudget: Codable, Equatable {
    public var maxSwitchesPerEpisode: Int
    public var minIntervalSec: Int
    public var failedSourceCooldownSec: Int
    public var halfLifeDays: Int

    public static let `default` = VodSwitchBudget(
        maxSwitchesPerEpisode: 3,
        minIntervalSec: 30,
        failedSourceCooldownSec: 300,
        halfLifeDays: 30
    )

    public init(
        maxSwitchesPerEpisode: Int = 3,
        minIntervalSec: Int = 30,
        failedSourceCooldownSec: Int = 300,
        halfLifeDays: Int = 30
    ) {
        self.maxSwitchesPerEpisode = maxSwitchesPerEpisode
        self.minIntervalSec = minIntervalSec
        self.failedSourceCooldownSec = failedSourceCooldownSec
        self.halfLifeDays = halfLifeDays
    }
}

/// HLS 播放列表去广告工具（按路径关键字与 #EXTINF 连续时长指纹过滤）
public enum VodHlsAdFilter {
    private struct Segment {
        var tags: [String]
        var duration: Double
        var uri: String
    }

    public static func filterPlaylist(content: String, config: VodAdFilterConfig) -> String {
        guard !config.adPaths.isEmpty || !config.durationFingerprints.isEmpty else {
            return content
        }
        let lines = content
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .components(separatedBy: "\n")

        var headerLines: [String] = []
        var segments: [Segment] = []
        var pendingTags: [String] = []
        var pendingDuration: Double?
        var footerLines: [String] = []
        var seenSegment = false

        for line in lines {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if trimmed.hasPrefix("#EXTINF:") {
                seenSegment = true
                let durPart = trimmed
                    .dropFirst("#EXTINF:".count)
                    .split(separator: ",", maxSplits: 1)
                    .first ?? ""
                pendingDuration = Double(durPart.trimmingCharacters(in: .whitespaces)) ?? -1
                pendingTags.append(line)
            } else if trimmed == "#EXT-X-ENDLIST" {
                footerLines.append(line)
            } else if !seenSegment && trimmed != "#EXT-X-DISCONTINUITY" {
                headerLines.append(line)
            } else if trimmed.isEmpty {
                continue
            } else if trimmed.hasPrefix("#") {
                pendingTags.append(line)
            } else {
                if let dur = pendingDuration {
                    segments.append(Segment(tags: pendingTags, duration: dur, uri: trimmed))
                    pendingTags = []
                    pendingDuration = nil
                } else {
                    if seenSegment {
                        footerLines.append(line)
                    } else {
                        headerLines.append(line)
                    }
                }
            }
        }

        guard !segments.isEmpty else { return content }
        var dropped = Set<Int>()

        if !config.adPaths.isEmpty {
            let loweredPaths = config.adPaths.map { $0.lowercased() }.filter { !$0.isEmpty }
            for (idx, seg) in segments.enumerated() {
                let uriLower = seg.uri.lowercased()
                if loweredPaths.contains(where: { uriLower.contains($0) }) {
                    dropped.insert(idx)
                }
            }
        }

        for fp in config.durationFingerprints where !fp.isEmpty && segments.count >= fp.count {
            for start in 0...(segments.count - fp.count) {
                var matched = true
                for offset in 0..<fp.count {
                    let dur = segments[start + offset].duration
                    if dur < 0 || abs(dur - fp[offset]) > 0.08 {
                        matched = false
                        break
                    }
                }
                if matched {
                    for offset in 0..<fp.count {
                        dropped.insert(start + offset)
                    }
                }
            }
        }

        if dropped.isEmpty { return content }
        let ratio = Double(dropped.count) / Double(segments.count)
        guard ratio <= config.maxDropRatio else { return content }

        var output = headerLines
        for (idx, seg) in segments.enumerated() where !dropped.contains(idx) {
            output.append(contentsOf: seg.tags)
            output.append(seg.uri)
        }
        output.append(contentsOf: pendingTags)
        output.append(contentsOf: footerLines)
        return output.joined(separator: "\n")
    }
}