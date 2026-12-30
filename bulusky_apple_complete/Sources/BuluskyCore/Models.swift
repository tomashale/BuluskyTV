import Foundation

public enum BuluskyPlatform: String, Codable, CaseIterable {
    case androidMobile = "android_mobile"
    case androidTV = "android_tv"
    case ios = "ios"
    case ipados = "ipados"
    case macos = "macos"
    case tvos = "tvos"
    case windows = "windows"
}

public enum ChannelStatus: String, Codable {
    case unchecked
    case available
    case checkFailed = "check_failed"
    case networkError = "network_error"
    case authFailed = "auth_failed"
    case temporarilyUnreachable = "temporarily_unreachable"
    case unsupportedFormat = "unsupported_format"
}

public enum ChannelCategory: String, Codable, CaseIterable {
    case domestic
    case overseas
    case hkMoTw = "hk_mo_tw"
    case sports
    case news
    case movies
    case tvSeries = "tv_series"
    case kids
    case music
    case adult
    case other
}

public enum HdrType: String, Codable {
    case sdr
    case hlg
    case hdr10
    case hdr10Plus = "hdr10_plus"
    case dolbyVisionP5 = "dolby_vision_p5"
    case dolbyVisionP7 = "dolby_vision_p7"
    case dolbyVisionP8 = "dolby_vision_p8"
}

public enum DolbyVisionMode: String, Codable, CaseIterable {
    case auto
    case on
    case off
}

public struct Channel: Identifiable, Codable, Hashable {
    public let id: String
    public let channelKey: String
    public let subscriptionId: String
    public let name: String
    public let streamUrl: String
    public let tvgId: String?
    public let tvgName: String?
    public let logoUrl: String?
    public let rawGroup: String?
    public var category: ChannelCategory
    public var categoryManualOverride: Bool
    public var status: ChannelStatus
    public var statusMessage: String?
    public var httpHeaders: [String: String]
    public var detectedFormat: String?

    public init(
        id: String,
        channelKey: String,
        subscriptionId: String,
        name: String,
        streamUrl: String,
        tvgId: String?,
        tvgName: String?,
        logoUrl: String?,
        rawGroup: String?,
        category: ChannelCategory,
        categoryManualOverride: Bool,
        status: ChannelStatus,
        statusMessage: String?,
        httpHeaders: [String: String],
        detectedFormat: String?
    ) {
        self.id = id
        self.channelKey = channelKey
        self.subscriptionId = subscriptionId
        self.name = name
        self.streamUrl = streamUrl
        self.tvgId = tvgId
        self.tvgName = tvgName
        self.logoUrl = logoUrl
        self.rawGroup = rawGroup
        self.category = category
        self.categoryManualOverride = categoryManualOverride
        self.status = status
        self.statusMessage = statusMessage
        self.httpHeaders = httpHeaders
        self.detectedFormat = detectedFormat
    }
}

public struct ImportIssue: Codable {
    public let lineNumber: Int
    public let reason: String
    public let rawSnippet: String
}

public struct ImportReport: Codable {
    public let subscriptionId: String
    public let detectedFormat: String
    public let totalEntries: Int
    public let parsedChannels: Int
    public let skippedInvalid: Int
    public let duplicateCount: Int
    public let epgUrl: String?
    public let issues: [ImportIssue]
}

public struct AppleMediaCapabilityReport {
    public let platform: BuluskyPlatform
    public let eligibleForHDRPlayback: Bool
    public let note: String
}
