package com.bulusky.tv.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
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

/** 全局微光背景（纯代码渐变，不增加安装包体积） */
@Composable
fun BuluskyAmbientBackground(content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF0A0D14),
                        Color(0xFF101828),
                        Color(0xFF0D111C)
                    )
                )
            ),
        content = content
    )
}

/** 实心高光卡片（降级样式，非真实模糊；真模糊走 Haze hazeEffect，见顶栏） */
fun Modifier.buluskyGlassCard(
    cornerRadius: Dp = 16.dp,
    isFocused: Boolean = false
): Modifier = this
    .clip(RoundedCornerShape(cornerRadius))
    .background(
        Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = if (isFocused) 0.20f else 0.12f),
                Color.White.copy(alpha = if (isFocused) 0.10f else 0.05f)
            )
        )
    )
    .border(
        width = if (isFocused) 2.dp else 1.dp,
        brush = Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = if (isFocused) 0.65f else 0.30f),
                Color.White.copy(alpha = 0.06f)
            )
        ),
        shape = RoundedCornerShape(cornerRadius)
    )

/** 实心按钮（降级样式） */
@Composable
fun BuluskyGlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier.border(
            1.dp,
            Color.White.copy(alpha = 0.24f),
            RoundedCornerShape(14.dp)
        ),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.White.copy(alpha = 0.14f),
            contentColor = Color.White
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        content = content
    )
}
