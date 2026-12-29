package com.bulusky.tv.tv

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.bulusky.tv.core.SecurityUtils

object TvPinLockManager {
    private const val PREFS_SEC = "bulusky_sec"
    private const val KEY_HASH = "adult_pwd_hash"
    private const val KEY_ENABLED = "pin_lock_enabled"
    private const val KEY_CUSTOM_GROUPS = "pin_locked_groups"

    private val defaultSensitiveRegex = Regex(
        "(?i)(成人|18\\+|福利|午夜|情色|伦理|adult|nsfw|xxx)"
    )

    /**
     * 受保护隔离默认开启：从未设置过开关时默认隔离敏感内容；
     * 用户在隐藏安全段明确关闭后存 false 并被尊重（升级不覆盖其选择）。
     */
    fun isEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_SEC, Context.MODE_PRIVATE)
        return if (prefs.contains(KEY_ENABLED)) prefs.getBoolean(KEY_ENABLED, true) else true
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_SEC, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    fun clearPassword(context: Context) {
        context.getSharedPreferences(PREFS_SEC, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_HASH)
            .apply()
    }

    fun setPasswordDirect(context: Context, newPin: String): Boolean {
        if (newPin.length < 4) return false
        context.getSharedPreferences(PREFS_SEC, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HASH, SecurityUtils.hashPassword(newPin))
            .apply()
        return true
    }

    fun isGroupProtected(context: Context, groupName: String): Boolean {
        if (!isEnabled(context)) return false
        val trimmed = groupName.trim()
        if (trimmed.isEmpty() || trimmed == "全部频道") return false
        val custom = getCustomLockedGroups(context)
        return custom.contains(trimmed) || defaultSensitiveRegex.containsMatchIn(trimmed)
    }

    /** 频道级隔离：分组名或频道名任一命中敏感词/自定义分组即受保护（不只看分组名）。 */
    fun isChannelProtected(context: Context, channelName: String, groupName: String): Boolean {
        if (!isEnabled(context)) return false
        if (isGroupProtected(context, groupName)) return true
        val name = channelName.trim()
        return name.isNotEmpty() && defaultSensitiveRegex.containsMatchIn(name)
    }

    /** 影视库条目隔离：标题/分类/类型/副标题任一命中敏感词即受保护。 */
    fun isTitleProtected(context: Context, vararg fields: String): Boolean {
        if (!isEnabled(context)) return false
        return fields.any { it.isNotBlank() && defaultSensitiveRegex.containsMatchIn(it) }
    }

    fun getCustomLockedGroups(context: Context): Set<String> {
        val prefs = context.getSharedPreferences(PREFS_SEC, Context.MODE_PRIVATE)
        return prefs.getStringSet(KEY_CUSTOM_GROUPS, emptySet())?.toSet().orEmpty()
    }

    fun toggleCustomLockedGroup(context: Context, groupName: String) {
        val current = getCustomLockedGroups(context).toMutableSet()
        if (!current.add(groupName)) current.remove(groupName)
        context.getSharedPreferences(PREFS_SEC, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_CUSTOM_GROUPS, current)
            .apply()
    }
}

enum class TvPinDialogMode {
    VERIFY,
    SET_NEW
}

@Composable
fun TvPinLockDialog(
    title: String,
    subtitle: String,
    mode: TvPinDialogMode,
    onVerifyOrSet: (String) -> Pair<Boolean, String>,
    onSuccess: () -> Unit,
    onDismiss: () -> Unit
) {
    var digits by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun submitCurrent() {
        if (digits.length < 4) {
            errorMsg = "请输入完整的 4 位数字密码"
            return
        }
        val (ok, msg) = onVerifyOrSet(digits)
        if (ok) {
            onSuccess()
        } else {
            errorMsg = msg.ifBlank { "密码校验失败，请重试" }
            digits = ""
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xFF232834),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
            modifier = Modifier.width(420.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = subtitle,
                    color = Color(0xFFB4BCCB),
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(18.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    repeat(4) { idx ->
                        val filled = idx < digits.length
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(if (filled) Color(0xFF6EE7B7) else Color(0xFF3E4554))
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = errorMsg ?: if (mode == TvPinDialogMode.SET_NEW) "使用遥控器方向键输入 4 位数字" else "输入 4 位数字密码解锁",
                    color = if (errorMsg != null) Color(0xFFF28B82) else Color(0xFF8C95A6),
                    fontSize = 13.sp
                )
                Spacer(modifier = Modifier.height(16.dp))

                val rows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9"),
                    listOf("清空", "0", "退格")
                )
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    rows.forEach { rowKeys ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowKeys.forEach { keyLabel ->
                                var focused by remember { mutableStateOf(false) }
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (focused) Color(0xFF3A4354) else Color(0xFF2E3442),
                                    border = BorderStroke(
                                        width = if (focused) 2.dp else 1.dp,
                                        color = if (focused) Color(0xFF7CF5C7) else Color.White.copy(alpha = 0.08f)
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .onFocusChanged { focused = it.isFocused }
                                        .clickable {
                                            errorMsg = null
                                            when (keyLabel) {
                                                "清空" -> digits = ""
                                                "退格" -> if (digits.isNotEmpty()) digits = digits.dropLast(1)
                                                else -> {
                                                    if (digits.length < 4) {
                                                        digits += keyLabel
                                                        if (digits.length == 4) submitCurrent()
                                                    }
                                                }
                                            }
                                        }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = keyLabel,
                                            color = Color.White,
                                            fontSize = if (keyLabel.length > 1) 14.sp else 19.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    PandaPillButton(
                        label = "取消",
                        highlighted = false,
                        onClick = onDismiss
                    )
                }
            }
        }
    }
}
