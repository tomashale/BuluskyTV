package com.bulusky.tv.core

/**
 * Bulusky 商业级统一设计规范（参考网易爆米花深色影院级视觉体系）
 * 统一全局色彩、圆角、间距、字号与轻量动效时长。
 */
object BuluskyDesignTokens {
    // 背景与表面层级（避免纯死黑与廉价高对比灰）
    const val BG_PRIMARY: Long = 0xFF0B0E14
    const val BG_SURFACE: Long = 0xFF141923
    const val BG_SURFACE_ELEVATED: Long = 0xFF1C2331
    const val BORDER_SUBTLE: Long = 0x1FFFFFFF
    const val BRAND_CYAN: Long = 0xFF38E1FF
    const val FOCUS_RING_COLOR: Long = BRAND_CYAN

    // 文本层级
    const val TEXT_PRIMARY: Long = 0xFFF2F5FA
    const val TEXT_SECONDARY: Long = 0xFFA3B0C2
    const val TEXT_MUTED: Long = 0xFF6B778C

    // 统一圆角（dp）
    const val RADIUS_CARD_DP = 12
    const val RADIUS_DIALOG_DP = 16
    const val RADIUS_BUTTON_DP = 10

    // 轻量过渡动效（ms，保证丝滑且不拖慢响应）
    const val ANIM_FOCUS_MS = 90
    const val ANIM_DIALOG_MS = 180
    const val ANIM_IMAGE_FADE_MS = 200
}
