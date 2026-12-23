import BuluskyCore
import SwiftUI

public enum BuluskyTheme {
    public static let surface = Color(red: 0.07, green: 0.08, blue: 0.11)
    public static let card = Color(red: 0.12, green: 0.14, blue: 0.19)
    public static let accent = Color(red: 0.23, green: 0.56, blue: 0.98)
    public static let dolbyGold = Color(red: 0.95, green: 0.72, blue: 0.22)
    public static let hdrGreen = Color(red: 0.20, green: 0.78, blue: 0.52)
    public static let warningOrange = Color(red: 0.96, green: 0.55, blue: 0.18)
}

public extension ChannelCategory {
    var displayName: String {
        switch self {
        case .domestic: return "国内频道"
        case .overseas: return "海外频道"
        case .hkMoTw: return "港澳台"
        case .sports: return "体育"
        case .news: return "新闻"
        case .movies: return BuluskyL10n.t("movies")
        case .tvSeries: return "电视剧"
        case .kids: return "儿童"
        case .music: return "音乐"
        case .adult: return "成人"
        case .other: return "其他"
        }
    }

    var systemImage: String {
        switch self {
        case .domestic: return "globe.asia.australia"
        case .overseas: return "globe"
        case .hkMoTw: return "building.2"
        case .sports: return "sportscourt"
        case .news: return "newspaper"
        case .movies: return "film"
        case .tvSeries: return "tv.and.mediabox"
        case .kids: return "sparkles"
        case .music: return "music.note"
        case .adult: return "lock.shield"
        case .other: return "square.grid.2x2"
        }
    }
}

public struct HdrBadgeView: View {
    public let label: String
    public let isDolbyVision: Bool

    public init(label: String, isDolbyVision: Bool = false) {
        self.label = label
        self.isDolbyVision = isDolbyVision
    }

    public var body: some View {
        Text(label)
            .font(.caption2.weight(.semibold))
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(isDolbyVision ? BuluskyTheme.dolbyGold.opacity(0.22) : BuluskyTheme.hdrGreen.opacity(0.2))
            .foregroundStyle(isDolbyVision ? BuluskyTheme.dolbyGold : BuluskyTheme.hdrGreen)
            .clipShape(Capsule())
    }
}
