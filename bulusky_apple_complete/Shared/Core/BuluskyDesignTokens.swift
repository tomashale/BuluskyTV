import SwiftUI

/// Bulusky TV 商业级统一设计规范（Apple 端：iOS / iPadOS / macOS / tvOS）
/// 与 Android 端 BuluskyDesignTokens.kt 保持 1:1 视觉一致
public enum BuluskyDesignTokens {
    public static let bgPrimary = Color(red: 0x0B / 255.0, green: 0x0E / 255.0, blue: 0x14 / 255.0)
    public static let bgSurface = Color(red: 0x14 / 255.0, green: 0x19 / 255.0, blue: 0x23 / 255.0)
    public static let bgSurfaceElevated = Color(red: 0x1C / 255.0, green: 0x23 / 255.0, blue: 0x31 / 255.0)
    public static let borderSubtle = Color.white.opacity(0.12)
    public static let focusRingColor = Color(red: 0x4D / 255.0, green: 0xA3 / 255.0, blue: 0xFF / 255.0)

    public static let textPrimary = Color(red: 0xF2 / 255.0, green: 0xF5 / 255.0, blue: 0xFA / 255.0)
    public static let textSecondary = Color(red: 0xA3 / 255.0, green: 0xB0 / 255.0, blue: 0xC2 / 255.0)
    public static let textMuted = Color(red: 0x6B / 255.0, green: 0x77 / 255.0, blue: 0x8C / 255.0)

    public static let radiusCard: CGFloat = 12
    public static let radiusDialog: CGFloat = 16
    public static let radiusButton: CGFloat = 10

    public static let animFocus: Double = 0.09
    public static let animDialog: Double = 0.18
    public static let animImageFade: Double = 0.20
}
