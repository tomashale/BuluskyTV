import BuluskyCore
import SwiftUI
#if canImport(UIKit)
import UIKit
#elseif canImport(AppKit)
import AppKit
#endif

public enum BuluskyThemeMode: String, CaseIterable, Identifiable {
    case followSystem = "follow_system"
    case dark = "dark"
    case light = "light"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .followSystem: return "跟随系统"
        case .dark: return "深色影院"
        case .light: return "浅色"
        }
    }

    public var preferredColorScheme: ColorScheme? {
        switch self {
        case .followSystem: return nil
        case .dark: return .dark
        case .light: return .light
        }
    }
}

/// 统一并入 BuluskyAppleShared 编译范围的设计 Token（动态浅/深色自适应）
public enum BuluskyDesignTokens {
    fileprivate static func adaptive(
        dark: (Double, Double, Double),
        light: (Double, Double, Double)
    ) -> Color {
        #if canImport(UIKit)
        return Color(UIColor { traits in
            let c = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(red: c.0, green: c.1, blue: c.2, alpha: 1.0)
        })
        #elseif canImport(AppKit)
        return Color(NSColor(name: nil) { appearance in
            let isDark = appearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua
            let c = isDark ? dark : light
            return NSColor(red: c.0, green: c.1, blue: c.2, alpha: 1.0)
        })
        #else
        return Color(red: dark.0, green: dark.1, blue: dark.2)
        #endif
    }

    public static let bgPrimary = adaptive(dark: (0.043, 0.055, 0.078), light: (0.957, 0.965, 0.980))
    public static let bgSurface = adaptive(dark: (0.078, 0.098, 0.137), light: (1.000, 1.000, 1.000))
    public static let bgSurfaceElevated = adaptive(dark: (0.110, 0.137, 0.192), light: (0.910, 0.933, 0.969))
    public static let borderSubtle = adaptive(dark: (0.180, 0.220, 0.290), light: (0.796, 0.835, 0.882))
    public static let focusRingColor = adaptive(dark: (0.220, 0.741, 0.973), light: (0.008, 0.518, 0.780))
    public static let dangerRed = adaptive(dark: (0.984, 0.443, 0.522), light: (0.882, 0.114, 0.282))
    public static let textPrimary = adaptive(dark: (0.953, 0.965, 0.980), light: (0.059, 0.090, 0.165))
    public static let textSecondary = adaptive(dark: (0.580, 0.639, 0.722), light: (0.278, 0.333, 0.412))

    public static let radiusCard: CGFloat = 14
    public static let radiusDialog: CGFloat = 18
    public static let radiusButton: CGFloat = 10
}

public enum BuluskyTheme {
    public static let surface = BuluskyDesignTokens.bgPrimary
    public static let card = BuluskyDesignTokens.bgSurface
    public static let elevated = BuluskyDesignTokens.bgSurfaceElevated
    public static let accent = BuluskyDesignTokens.focusRingColor
    public static let danger = BuluskyDesignTokens.dangerRed
    public static let dolbyGold = Color(red: 0.95, green: 0.72, blue: 0.22)
    public static let hdrGreen = Color(red: 0.20, green: 0.78, blue: 0.52)
    public static let warningOrange = Color(red: 0.96, green: 0.55, blue: 0.18)
}

/// 分级液态玻璃卡片容器（尊重系统「降低透明度」，全版本 Xcode 编译安全）
public struct BuluskyGlassCardModifier: ViewModifier {
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorScheme) private var colorScheme
    let cornerRadius: CGFloat

    public func body(content: Content) -> some View {
        content
            .background {
                if reduceTransparency {
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .fill(BuluskyTheme.card)
                } else {
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .fill(.ultraThinMaterial)
                        .overlay(
                            RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                                .strokeBorder(
                                    LinearGradient(
                                        colors: [
                                            Color.white.opacity(colorScheme == .dark ? 0.22 : 0.65),
                                            BuluskyDesignTokens.borderSubtle.opacity(0.35)
                                        ],
                                        startPoint: .topLeading,
                                        endPoint: .bottomTrailing
                                    ),
                                    lineWidth: 1
                                )
                        )
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
    }
}

public extension View {
    func buluskyGlassCard(cornerRadius: CGFloat = BuluskyDesignTokens.radiusCard) -> some View {
        modifier(BuluskyGlassCardModifier(cornerRadius: cornerRadius))
    }
}

public extension ChannelCategory {
    var displayName: String {
        switch self {
        case .domestic: return "国内频道"
        case .overseas: return "海外频道"
        case .hkMoTw: return "港澳台"
        case .sports: return "体育"
        case .news: return "新闻"
        case .movies: return "电影"
        case .tvSeries: return "电视剧"
        case .kids: return "儿童"
        case .music: return "音乐"
        case .adult: return "成人频道"
        case .other: return "其他"
        }
    }

    var systemImage: String {
        switch self {
        case .domestic: return "globe.asia.australia"
        case .overseas: return "lock.shield"
        case .hkMoTw: return "building.2"
        case .sports: return "sportscourt"
        case .news: return "newspaper"
        case .movies: return "film"
        case .tvSeries: return "tv.and.mediabox"
        case .kids: return "sparkles"
        case .music: return "music.note"
        case .adult: return "lock.shield.fill"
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
            .background(isDolbyVision ? BuluskyTheme.dolbyGold : BuluskyTheme.hdrGreen)
            .foregroundStyle(Color.black)
            .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
    }
}
