package com.bulusky.tv.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bulusky.tv.core.BuluskyDesignTokens
import com.bulusky.tv.mobile.GlassMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource

/**
 * 液态玻璃：Haze 真实背景采样模糊（与 TV 定版同一实现），无框无线、近无色清透。
 * 外观三档：液态玻璃 / 正常（实心）/ 跟随系统（系统深色用玻璃、浅色用实心浅色）。
 * 半透明色块不冒充玻璃：SOLID 档明确是实心。
 */
class GlassState(
    val mode: GlassMode,
    val systemDark: Boolean,
    val hazeState: HazeState,
    /** 玻璃强度 0..1：真驱动模糊半径与染色浓度（滑杆持久化在 MobileStore）。 */
    val strength: Float = 0.5f
) {
    val useGlass: Boolean = when (mode) {
        GlassMode.GLASS -> true
        GlassMode.SOLID -> false
        GlassMode.SYSTEM -> systemDark
    }
    val dark: Boolean = when (mode) {
        GlassMode.SYSTEM -> systemDark
        else -> true
    }
    val textPrimary: Color = if (dark) Color(0xFFF2F5FA) else Color(0xFF141923)
    val textSecondary: Color = if (dark) Color(0xFFA3B0C2) else Color(0xFF5A6577)
    val solidSurface: Color = if (dark) Color(0xFF1C2331) else Color(0xFFFFFFFF)
    val accent: Color = Color(BuluskyDesignTokens.BRAND_CYAN)
}

@Composable
fun rememberGlassState(mode: GlassMode, hazeState: HazeState, strength: Float = 0.5f): GlassState =
    GlassState(mode, isSystemInDarkTheme(), hazeState, strength.coerceIn(0f, 1f))

/**
 * 整屏连续背景（v16 组C）：单一渐变 + aurora 环境光晕铺满全屏，
 * 直播/影视库/收藏/搜索/设置共用同一背景源，不做板块分割。
 * 注意：背景本身不再挂 hazeSource——玻璃采样源改挂内容层
 * （见 Modifier.buluskyHazeSource），否则玻璃只能采样近纯色渐变，
 * 模糊不可见，等于半透明实色冒充玻璃。
 */
@Composable
fun BuluskyAmbientBackground(glass: GlassState, content: @Composable BoxScope.() -> Unit) {
    val colors = if (glass.dark) {
        listOf(Color(0xFF0B0E14), Color(0xFF101828), Color(0xFF0D111C))
    } else {
        listOf(Color(0xFFF4F6FA), Color(0xFFE8EDF5), Color(0xFFF4F6FA))
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(colors))
    ) {
        // aurora 环境光：品牌青 + 深蓝两团径向光晕，低透明度融入整屏
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = 120.dp, y = (-160).dp)
                .size(420.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(
                            glass.accent.copy(alpha = if (glass.dark) 0.16f else 0.10f),
                            Color.Transparent
                        )
                    )
                )
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .offset(x = (-140).dp, y = 180.dp)
                .size(460.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(
                            Color(0xFF2563EB).copy(alpha = if (glass.dark) 0.14f else 0.08f),
                            Color.Transparent
                        )
                    )
                )
        )
        content()
    }
}

/**
 * 内容层 Haze 采样源（v16 组C）：挂在真正滚动/展示内容的层上
 * （频道列表、海报墙、设置滚动列），浮动玻璃控件（顶栏/底栏/
 * 分类胶囊/通知条）采样到的才是列表与海报的真实画面。
 * 视频 SurfaceView 不在 Compose 采样范围内，播放控件玻璃采样的是
 * 其下 Compose 内容，不宣称视频采样模糊。
 */
fun Modifier.buluskyHazeSource(glass: GlassState): Modifier =
    if (glass.useGlass) this.hazeSource(glass.hazeState) else this

/**
 * 玻璃胶囊（v16 组C）：替代描边 FilterChip——无框无线，
 * 未选中为玻璃面（采样内容层），选中为品牌青实心。
 * 分类/筛选/设置选项统一走这里，不再出现 Material 描边框。
 */
@Composable
fun BuluskyGlassCapsule(
    glass: GlassState,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .then(
                if (selected) Modifier.clip(RoundedCornerShape(999.dp))
                    .background(glass.accent)
                else Modifier.buluskyGlassSurface(glass, 999.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (selected) Color(0xFF04222B) else glass.textPrimary,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            // 胶囊文字不换行不切半字，横滑行靠 contentPadding 露全首尾
            maxLines = 1,
            softWrap = false
        )
    }
}

/** 全局字阶（v16 组C）：MaterialTheme 真引用，标题/正文/标签统一层级。 */
fun buluskyTypography(): Typography = Typography(
    headlineMedium = TextStyle(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
)

/** 兼容旧调用：无玻璃状态时只画连续背景。 */
@Composable
fun BuluskyAmbientBackground(content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF0B0E14), Color(0xFF101828), Color(0xFF0D111C)))),
        content = content
    )
}

/** 玻璃/实心表面：玻璃档走 hazeEffect 真模糊，实心档走纯色，均无边框线。 */
@Composable
fun Modifier.buluskyGlassSurface(glass: GlassState, cornerRadius: Dp = 18.dp): Modifier {
    val clipped = this.clip(RoundedCornerShape(cornerRadius))
    return if (glass.useGlass) {
        clipped.hazeEffect(glass.hazeState) {
            // 强度真生效：0 -> 模糊 8dp/染色淡，1 -> 模糊 40dp/染色浓
            val s = glass.strength.coerceIn(0f, 1f)
            style = HazeStyle(
                backgroundColor = if (glass.dark) Color(0xFF101828) else Color(0xFFF4F6FA),
                tints = listOf(HazeTint(
                    if (glass.dark) Color.White.copy(alpha = 0.08f + 0.14f * s)
                    else Color.White.copy(alpha = 0.18f + 0.34f * s)
                )),
                blurRadius = (8f + 32f * s).dp,
                noiseFactor = 0f
            )
        }.background(
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (glass.dark) 0.10f else 0.22f),
                    Color.Transparent
                )
            )
        )
    } else {
        clipped.background(glass.solidSurface)
    }
}

/** 旧签名保留兼容：实心表面（非真模糊），新代码用 buluskyGlassSurface。 */
fun Modifier.buluskyGlassCard(cornerRadius: Dp = 18.dp, isFocused: Boolean = false): Modifier = this
    .clip(RoundedCornerShape(cornerRadius))
    .background(Color(0xFF1C2331))

@Composable
fun BuluskyGlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(BuluskyDesignTokens.BRAND_CYAN),
            contentColor = Color(0xFF04222B)
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        content = content
    )
}
