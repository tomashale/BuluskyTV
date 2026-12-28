package com.bulusky.tv.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
    val accent: Color = Color(0xFF4DA3FF)
}

@Composable
fun rememberGlassState(mode: GlassMode, hazeState: HazeState, strength: Float = 0.5f): GlassState =
    GlassState(mode, isSystemInDarkTheme(), hazeState, strength.coerceIn(0f, 1f))

/** 整屏连续背景：单一渐变铺满全屏并作为 Haze 采样源，不做板块分割。 */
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
            .hazeSource(glass.hazeState),
        content = content
    )
}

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
                    if (glass.dark) Color.White.copy(alpha = 0.03f + 0.10f * s)
                    else Color.White.copy(alpha = 0.18f + 0.34f * s)
                )),
                blurRadius = (8f + 32f * s).dp,
                noiseFactor = 0f
            )
        }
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
            containerColor = Color(0xFF4DA3FF),
            contentColor = Color.White
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        content = content
    )
}
