@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.bulusky.tv.tv

import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.bulusky.tv.core.BuluskyDesignTokens
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Bulusky 内置电视键盘 + 跨屏输入 UI 组件（v17，老板 2026-12-30 批准新增）。
 *
 * 接线约定（协调者与页面子代理按此使用，签名固定）：
 * - [TvTextInputField] 是表单输入框：外观为无框液态玻璃，OK/点击打开内置键盘，
 *   不调系统输入法。键盘内编辑的是草稿：点「完成」或跨屏填入成功时才回调
 *   onValueChange（完整文本，不自动 trim，智能粘贴拆分由表单侧做），随后回调
 *   onDone；点「取消」/返回键丢弃草稿，字段值不变。onValueChange 不逐键回调。
 * - [TvKeyboardOverlay] 供搜索框等已有输入框复用：调用方把它放在根层 Box
 *   （fillMaxSize 覆盖层，底部升起），onConfirm 拿到完整文本，onDismiss 为取消；
 *   关闭后焦点回哪个控件由调用方决定（组件只负责键盘内初始焦点与焦点陷阱）。
 * - 跨屏输入经 [LocalCrossScreenInputProvider] 注入：点左侧「跨屏输入」卡片才
 *   createSession；只有 ready=true 且 qrContent 非空才显示二维码（复用
 *   [generateRealQrBitmap]），未就绪/失败显示可见错误与重试，绝不显示假二维码。
 *   provider 为 null 时卡片显示「暂不可用」，点开是说明面板，不是死按钮。
 * - 手机提交文本经 onText 到达（组件内部切回主线程，过期/已取消会话的回调忽略，
 *   一次性消费）：普通框直接填入并关键盘、焦点回原输入框、触发 onDone；
 *   密码框先在电视上弹确认（只显示位数），确认才填入。
 * - 返回分层：跨屏二维码/密码确认打开时 Back 先关该层回键盘；键盘打开时 Back
 *   先关键盘不退页；Escape 同 Back。焦点在键盘内时由 onPreviewKeyEvent 在
 *   Activity.onKeyDown 之前消费；宿主若在 onKeyDown 里先行消费 BACK 且焦点不在
 *   键盘内，组件收不到——宿主返回链应把键盘层放最前或保证焦点不外逃。
 * - 中文输入诚实降级：现有代码无拼音引擎，本组件不假装有。中/EN 键切换到
 *   中文常用字/标点面板（影视搜索常用字 + 高频字），中文整句输入靠跨屏输入。
 * - 文本长度上限 [KB_MAX_LENGTH]=4096 字（键入与跨屏填入统一），超出部分截断；
 *   上限内完整不截断。输入文本与二维码内容不写任何日志，密码全程掩码。
 * - NUMBER/PIN 只显示数字键盘且不显示跨屏卡片；PIN 始终掩码显示。
 * - 初始焦点：URL 且跨屏可用时落在跨屏卡片（长地址优先扫码），否则落在字母区
 *   中央（g）；数字键盘落在 5。焦点记忆按 kind 分开保存（进程内），重开恢复
 *   上次键位，记忆优先于默认落点。
 */

enum class TvKeyboardKind { TEXT, URL, NUMBER, PIN }

data class CrossScreenSession(
    val qrContent: String,      // 二维码内容（URL），服务就绪后才非空
    val expiresAtMs: Long,
    val ready: Boolean,         // 服务监听+健康检查通过
    val errorText: String? = null
)

interface CrossScreenInputProvider {
    // 为当前输入框创建一次性限时会话；手机提交文本后回调 onText（主线程调用由实现方保证或组件内切回）
    fun createSession(fieldLabel: String, isPassword: Boolean, onText: (String) -> Unit): CrossScreenSession
    fun cancelSession()
}

val LocalCrossScreenInputProvider = compositionLocalOf<CrossScreenInputProvider?> { null }

/** 键入与跨屏填入的统一长度上限；上限内完整不截断。 */
private const val KB_MAX_LENGTH = 4096

private const val KB_CROSS_ID = "action:cross"

private val KbCyan = Color(BuluskyDesignTokens.BRAND_CYAN) // 0xFF38E1FF 品牌青/焦点色
private val KbTextPrimary = Color(BuluskyDesignTokens.TEXT_PRIMARY)
private val KbTextSecondary = Color(BuluskyDesignTokens.TEXT_SECONDARY)
private val KbTextMuted = Color(BuluskyDesignTokens.TEXT_MUTED)
private val KbElevated = Color(BuluskyDesignTokens.BG_SURFACE_ELEVATED)
private val KbSurface = Color(BuluskyDesignTokens.BG_SURFACE)
private val KbWarning = Color(0xFFF5C97B)
private val KbDanger = Color(0xFFF28B82)

/** 焦点记忆：按 kind 保存上次聚焦键位（进程内，重开键盘恢复）。 */
private val kbLastFocusedKeyByKind = mutableMapOf<TvKeyboardKind, String>()

// ---------------------------------------------------------------------------
// 键位模型与布局
// ---------------------------------------------------------------------------

private enum class KbAction { CHAR, DELETE, CLEAR, CAPS, LANG, SYMBOL, SPACE, CANCEL, DONE, CROSS }

private data class KbKey(
    val id: String,
    val label: String,
    val weight: Float = 1f,
    val action: KbAction = KbAction.CHAR,
    val insert: String = "",
    val emphasized: Boolean = false,
    val active: Boolean = false
)

private data class KbNeighbors(
    val left: String,
    val right: String,
    val up: String,
    val down: String,
    val next: String,
    val previous: String
)

private fun kbChar(c: String, weight: Float = 1f, emphasized: Boolean = false): KbKey =
    KbKey(id = "char:$c", label = c, weight = weight, insert = c, emphasized = emphasized)

private fun kbChars(s: String): List<KbKey> = s.map { kbChar(it.toString()) }

private fun kbLetters(s: String, caps: Boolean): List<KbKey> = s.map { ch ->
    val shown = if (caps) ch.uppercaseChar().toString() else ch.toString()
    KbKey(id = "char:$ch", label = shown, insert = shown)
}

private fun kbActionKey(
    action: KbAction,
    label: String,
    weight: Float = 1f,
    emphasized: Boolean = false,
    active: Boolean = false
): KbKey = KbKey(
    id = "action:${action.name.lowercase()}",
    label = label,
    weight = weight,
    action = action,
    emphasized = emphasized,
    active = active
)

/** 底部功能行：中英切换 / 符号 / 空格 / 清空 / 取消 / 完成（URL 模式挤入 & = % #）。 */
private fun kbBottomRow(kind: TvKeyboardKind, chinese: Boolean, symbol: Boolean): List<KbKey> {
    val lang = kbActionKey(KbAction.LANG, "中/EN", active = chinese)
    val sym = kbActionKey(KbAction.SYMBOL, if (symbol) "ABC" else "符号", active = symbol)
    val space = kbActionKey(KbAction.SPACE, "空格")
    val clear = kbActionKey(KbAction.CLEAR, "清空")
    val cancel = kbActionKey(KbAction.CANCEL, "取消")
    val done = kbActionKey(KbAction.DONE, "完成", weight = 2f, emphasized = true)
    return if (kind == TvKeyboardKind.URL) {
        listOf(
            lang.copy(weight = 1f),
            sym.copy(weight = 1f),
            kbChar("&", emphasized = true),
            kbChar("=", emphasized = true),
            kbChar("%", emphasized = true),
            kbChar("#", emphasized = true),
            space.copy(weight = 2f),
            clear,
            cancel,
            done
        )
    } else {
        listOf(
            lang.copy(weight = 2f),
            sym.copy(weight = 2f),
            space.copy(weight = 3f),
            clear,
            cancel.copy(weight = 2f),
            done
        )
    }
}

/**
 * 键盘布局（每行权重合计 12，数字键盘每行合计 3）。
 * 中文面板为常用字面板（无拼音引擎，诚实降级）；符号面板含中英文标点。
 */
private fun kbLayout(
    kind: TvKeyboardKind,
    chinese: Boolean,
    symbol: Boolean,
    caps: Boolean
): List<List<KbKey>> {
    if (kind == TvKeyboardKind.NUMBER || kind == TvKeyboardKind.PIN) {
        return listOf(
            kbChars("123"),
            kbChars("456"),
            kbChars("789"),
            listOf(
                kbActionKey(KbAction.CLEAR, "清空"),
                kbChar("0"),
                kbActionKey(KbAction.DELETE, "⌫")
            ),
            listOf(
                kbActionKey(KbAction.CANCEL, "取消", weight = 1.5f),
                kbActionKey(KbAction.DONE, "完成", weight = 1.5f, emphasized = true)
            )
        )
    }
    // 符号面板已含 & = % #，底部行改用 TEXT 版避免键位 id 重复。
    val bottom = kbBottomRow(if (symbol) TvKeyboardKind.TEXT else kind, chinese, symbol)
    if (symbol) {
        return listOf(
            kbChars("!@#\$%^&*()-_"),
            listOf("+", "=", "[", "]", "{", "}", "\\", "|", ";", ":", "'", "\"").map { kbChar(it) },
            kbChars("<>,./?`~…—¥€"),
            kbChars("。，；：？！“”‘’《》"),
            bottom
        )
    }
    if (chinese) {
        // 常用字面板：影视搜索常用字 + 高频字（全表字不重复，id 唯一）；整句中文请用跨屏输入。
        return listOf(
            kbChars("影视剧综艺动漫纪录片直播"),
            kbChars("音乐演唱会频道新闻体育少"),
            kbChars("的一是了不在有个人这上中"),
            kbChars("大为来我到出要以时和地们"),
            bottom
        )
    }
    val url = kind == TvKeyboardKind.URL
    return listOf(
        kbChars("1234567890") + kbActionKey(KbAction.DELETE, "⌫ 删除", weight = 2f),
        kbLetters("qwertyuiop", caps) +
            if (url) listOf(kbChar("-", emphasized = true), kbChar("_", emphasized = true))
            else listOf(kbChar("-"), kbChar("=")),
        kbLetters("asdfghjkl", caps) +
            if (url) listOf(
                kbChar(".", emphasized = true),
                kbChar(",", emphasized = true),
                kbChar("/", emphasized = true)
            ) else listOf(kbChar(","), kbChar("."), kbChar("/")),
        listOf(
            kbActionKey(
                KbAction.CAPS,
                if (caps) "⇧ 大写" else "⇧ 小写",
                weight = 2f,
                active = caps
            )
        ) + kbLetters("zxcvbnm", caps) +
            listOf(
                kbChar(":", emphasized = url),
                kbChar("@", emphasized = url),
                kbChar("?", emphasized = url)
            ),
        bottom
    )
}

/**
 * 按视觉布局计算每个键的方向邻居：左右同行相邻（左边缘去跨屏卡片或原地停留，
 * 右边缘原地停留），上下取相邻行中横向中心最近的键，边缘不乱跳、不斜跳到远处。
 */
private fun kbNeighbors(
    rows: List<List<KbKey>>,
    crossVisible: Boolean
): Map<String, KbNeighbors> {
    data class Cell(val id: String, val row: Int, val col: Int, val center: Float)

    val cellsByRow: List<List<Cell>> = rows.mapIndexed { rowIndex, row ->
        val total = row.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1f)
        var acc = 0f
        row.mapIndexed { colIndex, kbKey ->
            val center = (acc + kbKey.weight / 2f) / total
            acc += kbKey.weight
            Cell(kbKey.id, rowIndex, colIndex, center)
        }
    }
    val flatIds = (if (crossVisible) listOf(KB_CROSS_ID) else emptyList()) +
        rows.flatMap { row -> row.map { it.id } }
    fun nextOf(id: String): String {
        val i = flatIds.indexOf(id)
        return if (i < 0) id else flatIds[(i + 1) % flatIds.size]
    }
    fun previousOf(id: String): String {
        val i = flatIds.indexOf(id)
        return if (i < 0) id else flatIds[(i - 1 + flatIds.size) % flatIds.size]
    }
    fun nearestInRow(rowIndex: Int, center: Float, self: String): String {
        val rowCells = cellsByRow.getOrNull(rowIndex) ?: return self
        return rowCells.minByOrNull { abs(it.center - center) }?.id ?: self
    }

    val result = mutableMapOf<String, KbNeighbors>()
    cellsByRow.forEach { rowCells ->
        rowCells.forEach { cell ->
            val left = when {
                cell.col > 0 -> rowCells[cell.col - 1].id
                crossVisible -> KB_CROSS_ID
                else -> cell.id
            }
            val right = if (cell.col < rowCells.lastIndex) rowCells[cell.col + 1].id else cell.id
            result[cell.id] = KbNeighbors(
                left = left,
                right = right,
                up = nearestInRow(cell.row - 1, cell.center, cell.id),
                down = nearestInRow(cell.row + 1, cell.center, cell.id),
                next = nextOf(cell.id),
                previous = previousOf(cell.id)
            )
        }
    }
    if (crossVisible) {
        val middleRowFirst = rows.getOrNull(rows.size / 2)?.firstOrNull()?.id
            ?: rows.firstOrNull()?.firstOrNull()?.id ?: KB_CROSS_ID
        result[KB_CROSS_ID] = KbNeighbors(
            left = KB_CROSS_ID,
            right = middleRowFirst,
            up = KB_CROSS_ID,
            down = KB_CROSS_ID,
            next = nextOf(KB_CROSS_ID),
            previous = previousOf(KB_CROSS_ID)
        )
    }
    return result
}

/**
 * 键盘面（v18）：一律不透明深色实心渐变。原 Haze 玻璃白雾 tint 叠亮底
 * 导致键盘发白发淡、底层文字透出鬼影；键盘是输入覆盖层，可读性优先于
 * 玻璃效果，不冒充真实模糊。spec/useHaze 参数保留兼容调用点，不再改变面色。
 */
private fun Modifier.kbSurface(
    spec: TvGlassSpec?,
    useHaze: Boolean,
    radiusDp: Int,
    solid: Color
): Modifier = clip(RoundedCornerShape(radiusDp.dp))
    .background(
        Brush.verticalGradient(
            listOf(solid, solid)
        )
    )

/**
 * 遥控 OK/Enter/空格激活：在 preview 阶段消费，避免宿主 Activity 的长按菜单
 * 计时与 clickable 重复触发；删除键 repeatOnHold 时按住连删（系统按键重复）。
 * 鼠标/触摸走 clickable/combinedClickable，hover 只高亮不输入。
 */
private fun Modifier.kbActivationKeys(
    repeatOnHold: Boolean = false,
    onActivate: () -> Unit
): Modifier = onPreviewKeyEvent { ev ->
    val isActivateKey = ev.key == Key.DirectionCenter || ev.key == Key.Enter ||
        ev.key == Key.NumPadEnter || ev.key == Key.Spacebar
    if (!isActivateKey) {
        false
    } else {
        when (ev.type) {
            KeyEventType.KeyDown -> {
                if (repeatOnHold || ev.nativeKeyEvent.repeatCount == 0) onActivate()
                true
            }
            else -> true
        }
    }
}

/** 跨屏会话的代次/一次性消费守卫（回调可能来自任意线程，统一切回主线程后校验）。 */
private class KbSessionHolder {
    var generation: Int = 0
    var active: Boolean = false
    var consumed: Boolean = false
    var provider: CrossScreenInputProvider? = null
}

// ---------------------------------------------------------------------------
// 公开组件：表单输入框
// ---------------------------------------------------------------------------

/**
 * 表单文本输入框：无框液态玻璃外观，方向键可聚焦、鼠标/触摸可点、hover 高亮；
 * OK/点击打开内置键盘（不调系统输入法）。caller 的 modifier（含 weight、
 * focusRequester、focusProperties 焦点锁定）作用于字段根节点。
 * 完成/跨屏填入后先 onValueChange 再 onDone，焦点回本字段（onDone 里再移焦优先）。
 */
@Composable
fun TvTextInputField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    isPassword: Boolean = false,
    kind: TvKeyboardKind = TvKeyboardKind.TEXT,
    crossScreenEnabled: Boolean = true,
    onDone: () -> Unit = {}
) {
    var keyboardOpen by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val fieldFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val glassSpec = LocalTvGlassSpec.current
    val masked = isPassword || kind == TvKeyboardKind.PIN
    val display = when {
        value.isEmpty() -> placeholder.ifBlank { "未填写" }
        masked -> "•".repeat(value.length.coerceAtMost(24)) +
            if (value.length > 24) "…" else ""
        else -> value
    }
    fun refocusField() {
        scope.launch {
            delay(70)
            tvRequestFocusVerified(fieldFocus) { focused }
        }
    }
    Box(
        modifier = modifier
            .heightIn(min = 50.dp)
            .kbSurface(glassSpec, useHaze = true, radiusDp = 14, solid = Color(0xFF161D2A))
            .background(
                when {
                    focused -> KbCyan.copy(alpha = 0.16f)
                    hovered -> Color.White.copy(alpha = 0.06f)
                    else -> Color.Transparent
                },
                RoundedCornerShape(14.dp)
            )
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) KbCyan else Color.White.copy(alpha = 0.12f),
                shape = RoundedCornerShape(14.dp)
            )
            .focusRequester(fieldFocus)
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null) {
                keyboardOpen = true
            }
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fieldMaxWidth = maxWidth
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = label,
                        color = if (focused) KbCyan else KbTextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = display,
                        color = if (value.isEmpty()) KbTextMuted else KbTextPrimary,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (fieldMaxWidth > 230.dp) {
                    Spacer(Modifier.width(10.dp))
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (focused) KbCyan.copy(alpha = 0.22f)
                                else Color.White.copy(alpha = 0.08f)
                            )
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (crossScreenEnabled &&
                                kind != TvKeyboardKind.NUMBER &&
                                kind != TvKeyboardKind.PIN
                            ) "键盘 · 跨屏" else "键盘",
                            color = if (focused) KbCyan else KbTextMuted,
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
    if (keyboardOpen) {
        // Dialog 窗口承载：字段可能在滚动表单/弹窗内，树内覆盖层会被父布局裁剪。
        // 窗口内玻璃退化为同色系渐变实心面（见 kbSurface 说明，不冒充真模糊）；
        // CompositionLocal（玻璃规格/跨屏 provider）随 Dialog 正常下发。
        Dialog(
            onDismissRequest = {
                keyboardOpen = false
                refocusField()
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnClickOutside = false,
                decorFitsSystemWindows = false
            )
        ) {
            // Dialog 窗口默认 wrap 高度会让遮罩只盖键盘区、底层透出；
            // 强制全屏窗口 + 透明窗底，遮罩与焦点陷阱覆盖整屏。
            val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)
                ?.window
            SideEffect {
                dialogWindow?.setLayout(
                    android.view.WindowManager.LayoutParams.MATCH_PARENT,
                    android.view.WindowManager.LayoutParams.MATCH_PARENT
                )
                dialogWindow?.setBackgroundDrawable(
                    android.graphics.drawable.ColorDrawable(
                        android.graphics.Color.TRANSPARENT
                    )
                )
                dialogWindow?.setDimAmount(0f)
            }
            TvKeyboardSheet(
                initialValue = value,
                label = label,
                placeholder = placeholder,
                isPassword = isPassword,
                kind = kind,
                crossScreenEnabled = crossScreenEnabled,
                useHazeGlass = false,
                onConfirm = { text ->
                    keyboardOpen = false
                    onValueChange(text)
                    scope.launch {
                        delay(70)
                        tvRequestFocusVerified(fieldFocus) { focused }
                        onDone()
                    }
                },
                onDismiss = {
                    keyboardOpen = false
                    refocusField()
                }
            )
        }
    }
}

/**
 * 可单独调用的键盘覆盖层（供搜索框等已有输入框复用）。
 * 调用方放在根层 Box 中条件组合；确认回调完整文本，取消回调 onDismiss，
 * 关闭后焦点回哪个控件由调用方决定。
 */
@Composable
fun TvKeyboardOverlay(
    initialValue: String,
    label: String,
    isPassword: Boolean = false,
    kind: TvKeyboardKind = TvKeyboardKind.TEXT,
    crossScreenEnabled: Boolean = true,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    TvKeyboardSheet(
        initialValue = initialValue,
        label = label,
        placeholder = "",
        isPassword = isPassword,
        kind = kind,
        crossScreenEnabled = crossScreenEnabled,
        useHazeGlass = true,
        onConfirm = onConfirm,
        onDismiss = onDismiss
    )
}

// ---------------------------------------------------------------------------
// 键盘主体（底部升起覆盖层）
// ---------------------------------------------------------------------------

@Composable
private fun TvKeyboardSheet(
    initialValue: String,
    label: String,
    placeholder: String,
    isPassword: Boolean,
    kind: TvKeyboardKind,
    crossScreenEnabled: Boolean,
    useHazeGlass: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val provider = LocalCrossScreenInputProvider.current
    val glassSpec = LocalTvGlassSpec.current
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val configuration = LocalConfiguration.current

    var draft by remember { mutableStateOf(initialValue.take(KB_MAX_LENGTH)) }
    var caps by remember { mutableStateOf(false) }
    var chinese by remember { mutableStateOf(false) }
    var symbol by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }

    var qrOpen by remember { mutableStateOf(false) }
    var session by remember { mutableStateOf<CrossScreenSession?>(null) }
    var sessionError by remember { mutableStateOf<String?>(null) }
    var pendingPassword by remember { mutableStateOf<String?>(null) }
    var autoRefreshCount by remember { mutableIntStateOf(0) }
    var notReadyRetries by remember { mutableIntStateOf(0) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val holder = remember { KbSessionHolder() }
    holder.provider = provider

    val isNumberKind = kind == TvKeyboardKind.NUMBER || kind == TvKeyboardKind.PIN
    val crossVisible = crossScreenEnabled && !isNumberKind
    val masked = isPassword || kind == TvKeyboardKind.PIN
    val layout = kbLayout(kind, chinese, symbol, caps)
    val neighbors = kbNeighbors(layout, crossVisible)
    val focusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    fun req(id: String): FocusRequester = focusRequesters.getOrPut(id) { FocusRequester() }
    // 预建全部键位请求器，focusProperties 查邻居时不缺失。
    layout.forEach { row -> row.forEach { req(it.id) } }
    if (crossVisible) req(KB_CROSS_ID)
    var realFocusedKeyId by remember { mutableStateOf<String?>(null) }
    var qrLayerRealFocus by remember { mutableStateOf<String?>(null) }
    val qrRetryFocus = remember { FocusRequester() }
    val qrBackFocus = remember { FocusRequester() }
    val pwCancelFocus = remember { FocusRequester() }
    val pwConfirmFocus = remember { FocusRequester() }

    // v19：整张键盘（含标题行与内边距）压到屏高约 40% 以内：
    // 按屏高预算反推键高，跨屏卡与二维码同步缩小，字符完整不裁切。
    // 每行权重合计 12（数字行 3），键宽由权重均分，10 列完整不溢出。
    val keyGap = 4.dp
    val rows = layout.size.coerceAtLeast(1)
    val sheetBudgetDp = configuration.screenHeightDp * 0.40f
    val headerAndPaddingDp = 74f
    val keyHeightDp = ((sheetBudgetDp - headerAndPaddingDp -
        keyGap.value * (rows - 1)) / rows).coerceIn(25f, 38f)
    val keyHeight = keyHeightDp.dp
    val keysAreaHeight = keyHeight * rows + keyGap * (rows - 1)
    val crossWidth = if (configuration.screenWidthDp < 900) 122.dp else 138.dp
    val sheetWidth = minOf(configuration.screenWidthDp - 48, 880).dp
    val qrSize = (keysAreaHeight - 8.dp).coerceIn(104.dp, 168.dp)

    val cursorTransition = rememberInfiniteTransition(label = "kbCursor")
    val cursorAlpha by cursorTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(530),
            repeatMode = RepeatMode.Reverse
        ),
        label = "kbCursorAlpha"
    )

    fun cancelActiveSession() {
        holder.generation++
        if (holder.active) {
            holder.active = false
            runCatching { provider?.cancelSession() }
        }
    }

    fun closeWith(action: () -> Unit) {
        if (closing) return
        closing = true
        shown = false
        cancelActiveSession()
        scope.launch {
            delay(200)
            action()
        }
    }

    fun confirmAndClose(text: String) = closeWith { onConfirm(text.take(KB_MAX_LENGTH)) }
    fun dismissAndClose() = closeWith { onDismiss() }

    fun focusCrossSoon() {
        scope.launch {
            delay(50)
            tvRequestFocusVerified(req(KB_CROSS_ID)) {
                realFocusedKeyId == KB_CROSS_ID
            }
        }
    }

    /** 关二维码/密码确认层回键盘（返回分层第一级），会话一并取消。 */
    fun closeQrToKeyboard() {
        pendingPassword = null
        qrOpen = false
        session = null
        sessionError = null
        cancelActiveSession()
        focusCrossSoon()
    }

    fun handleBack() {
        when {
            closing -> Unit
            pendingPassword != null || qrOpen -> closeQrToKeyboard()
            else -> dismissAndClose()
        }
    }

    fun appendText(text: String) {
        if (closing) return
        val filtered = if (isNumberKind) text.filter { it.isDigit() } else text
        if (filtered.isEmpty()) return
        val room = KB_MAX_LENGTH - draft.length
        if (room <= 0) return
        draft += filtered.take(room)
    }

    fun deleteChar() {
        if (!closing && draft.isNotEmpty()) draft = draft.dropLast(1)
    }

    fun startCrossSession() {
        val p = provider ?: return
        if (holder.active) {
            holder.active = false
            runCatching { p.cancelSession() }
        }
        val gen = ++holder.generation
        holder.consumed = false
        val result = runCatching {
            p.createSession(label, isPassword) { text ->
                // 回调线程不确定：切回主线程，校验代次与一次性消费后再处理。
                mainHandler.post {
                    if (holder.generation != gen || holder.consumed || closing) return@post
                    holder.consumed = true
                    val capped = text.take(KB_MAX_LENGTH)
                    if (isPassword) {
                        pendingPassword = capped
                    } else {
                        draft = capped
                        confirmAndClose(capped)
                    }
                }
            }
        }
        result.onSuccess { s ->
            session = s
            holder.active = true
            sessionError = s.errorText
            qrOpen = true
        }.onFailure {
            session = null
            holder.active = false
            sessionError = "跨屏服务启动失败，请重试"
            qrOpen = true
        }
    }

    fun openCross() {
        if (closing) return
        autoRefreshCount = 0
        notReadyRetries = 0
        if (provider == null) {
            session = null
            sessionError = "跨屏输入暂不可用：服务尚未接入，请先用内置键盘输入"
            qrOpen = true
        } else {
            startCrossSession()
        }
    }

    fun onKeyActivate(kbKey: KbKey) {
        if (closing) return
        when (kbKey.action) {
            KbAction.CHAR -> appendText(kbKey.insert)
            KbAction.SPACE -> appendText(" ")
            KbAction.DELETE -> deleteChar()
            KbAction.CLEAR -> draft = ""
            KbAction.CAPS -> caps = !caps
            KbAction.LANG -> {
                chinese = !chinese
                symbol = false
            }
            KbAction.SYMBOL -> symbol = !symbol
            KbAction.CANCEL -> dismissAndClose()
            KbAction.DONE -> confirmAndClose(draft)
            KbAction.CROSS -> openCross()
        }
    }

    LaunchedEffect(Unit) { shown = true }

    DisposableEffect(Unit) {
        onDispose {
            holder.generation++
            if (holder.active) {
                holder.active = false
                runCatching { holder.provider?.cancelSession() }
            }
        }
    }

    // 初始焦点：焦点记忆优先；URL 且跨屏可用落跨屏卡片；数字落 5；其余落字母区中央 g。
    LaunchedEffect(Unit) {
        val layoutIds = layout.flatMap { row -> row.map { it.id } }
        val remembered = kbLastFocusedKeyByKind[kind]
        val target = when {
            remembered != null &&
                (remembered in layoutIds || (remembered == KB_CROSS_ID && crossVisible)) ->
                remembered
            kind == TvKeyboardKind.URL && crossVisible && provider != null -> KB_CROSS_ID
            isNumberKind -> "char:5"
            else -> "char:g"
        }
        delay(50L)
        // Verify by real focus state, not requestFocus() return:
        // a detached/not-yet-composed key can return false (or
        // throw) while runCatching still reports success.
        val focusedOk = tvRequestFocusVerified(req(target)) {
            realFocusedKeyId == target
        }
        if (!focusedOk) {
            val fallback = if (crossVisible) KB_CROSS_ID
                else layoutIds.firstOrNull()
            if (fallback != null) {
                tvRequestFocusVerified(req(fallback)) {
                    realFocusedKeyId == fallback
                }
            }
        }
    }

    // 二维码/密码确认层打开时焦点进该层（只在层切换时请求，不抢后续手动移动）。
    LaunchedEffect(qrOpen, pendingPassword != null) {
        if (pendingPassword != null) {
            // 密码确认初始焦点落在「取消」：防误按 OK 直接填入手机提交的密码，
            // 与同步确认弹窗初始焦点拒绝同一口径。
            delay(50)
            tvRequestFocusVerified(pwCancelFocus) {
                qrLayerRealFocus == "pwCancel"
            }
        } else if (qrOpen) {
            delay(50)
            val retry = sessionError != null && provider != null
            val target = if (retry) qrRetryFocus else qrBackFocus
            tvRequestFocusVerified(target) {
                qrLayerRealFocus == if (retry) "qrRetry" else "qrBack"
            }
        }
    }

    // 跨屏会话生命周期：未就绪自动重试（有限次）、过期自动刷新（有限次），
    // 超限后显示可见错误与手动重试；密码待确认期间不计时过期。
    LaunchedEffect(qrOpen, session, pendingPassword != null) {
        val s = session
        if (!qrOpen || s == null || pendingPassword != null) return@LaunchedEffect
        if (!s.ready) {
            if (s.errorText.isNullOrBlank()) {
                if (notReadyRetries < 5) {
                    delay(1000)
                    notReadyRetries++
                    startCrossSession()
                } else {
                    sessionError = "跨屏服务未就绪，请检查电视与手机在同一网络后重试"
                }
            }
            return@LaunchedEffect
        }
        while (true) {
            nowMs = System.currentTimeMillis()
            if (s.expiresAtMs > 0 && nowMs >= s.expiresAtMs) {
                if (autoRefreshCount < 5) {
                    autoRefreshCount++
                    startCrossSession()
                } else {
                    sessionError = "二维码已过期，请重新生成"
                }
                break
            }
            delay(500)
        }
    }

    val currentSession = session
    // 只有 ready 且内容非空才生成二维码；generateRealQrBitmap 对空串有兜底地址，
    // 这里先行拦截，绝不显示假二维码。生成失败（内容过长等）走错误态。
    // Async + cached: 512px QR generation ran in remember on the
    // main thread on every session refresh.
    var qrBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(currentSession?.qrContent, currentSession?.ready) {
        val s = currentSession
        qrBitmap = if (s != null && s.ready && s.qrContent.isNotBlank()) {
            tvQrBitmapPeek(s.qrContent) ?: tvQrBitmapCached(s.qrContent)
        } else {
            null
        }
    }
    val qrErrorText: String? = when {
        sessionError != null -> sessionError
        currentSession != null && currentSession.ready && currentSession.qrContent.isBlank() ->
            "跨屏服务未返回二维码，请重试"
        currentSession != null && currentSession.ready && qrBitmap == null ->
            "二维码生成失败，请重试"
        else -> null
    }
    val qrPreparing = currentSession != null && !currentSession.ready && qrErrorText == null
    val remainingSec = if (currentSession != null && currentSession.expiresAtMs > 0) {
        ((currentSession.expiresAtMs - nowMs) / 1000).coerceAtLeast(0L)
    } else {
        0L
    }
    val remainingText = "${remainingSec / 60}:${(remainingSec % 60).toString().padStart(2, '0')}"
    val pending = pendingPassword
    val displayText = when {
        draft.isEmpty() -> placeholder.ifBlank { "请输入" }
        masked -> "•".repeat(draft.length.coerceAtMost(48))
        else -> draft
    }
    val statusText = when {
        pending != null -> "等待电视确认"
        qrOpen -> "跨屏输入"
        chinese && !symbol -> "中文常用字 · 整句请跨屏输入"
        symbol -> "符号"
        caps -> "大写"
        draft.length > 200 -> "${draft.length} / $KB_MAX_LENGTH"
        else -> "返回键关闭"
    }

    BackHandler(enabled = !closing) { handleBack() }
    val scrimAlpha by animateFloatAsState(
        targetValue = if (shown) 0.80f else 0f,
        animationSpec = tween(200),
        label = "kbScrim"
    )

    Box(
        Modifier
            .fillMaxSize()
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .onPreviewKeyEvent { ev ->
                when {
                    ev.key == Key.Back || ev.key == Key.Escape -> {
                        if (ev.type == KeyEventType.KeyDown &&
                            ev.nativeKeyEvent.repeatCount == 0
                        ) {
                            handleBack()
                        }
                        true
                    }
                    qrOpen || pending != null || closing -> false
                    ev.type != KeyEventType.KeyDown -> false
                    ev.key == Key.Backspace || ev.key == Key.Delete -> {
                        deleteChar()
                        true
                    }
                    ev.isCtrlPressed || ev.isMetaPressed -> false
                    ev.key == Key.Spacebar -> false
                    else -> {
                        // 物理键盘直输（USB/模拟器）；空格留给聚焦键激活，空格用空格键输入。
                        val cp = ev.utf16CodePoint
                        if (cp > 32 && cp != 127) {
                            appendText(cp.toChar().toString())
                            true
                        } else {
                            false
                        }
                    }
                }
            }
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = scrimAlpha))
                .pointerInput(Unit) {
                    detectTapGestures { handleBack() }
                }
        )
        AnimatedVisibility(
            visible = shown,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            enter = slideInVertically(animationSpec = tween(220)) { it } +
                fadeIn(animationSpec = tween(180)),
            exit = slideOutVertically(animationSpec = tween(180)) { it } +
                fadeOut(animationSpec = tween(150))
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                Column(
                    Modifier
                        .width(sheetWidth)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .kbSurface(glassSpec, useHazeGlass, 20, Color(0xFF10151F))
                        .pointerInput(Unit) {
                            // 吞掉面板空白处指针，防穿透到下层 UI / 误触遮罩关闭。
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    // 顶部：标签 + 当前输入内容（密码掩码，长文本自动滚到尾部）+ 状态
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = label,
                                color = KbCyan,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val valueScroll = rememberScrollState()
                                LaunchedEffect(draft) {
                                    delay(30)
                                    runCatching { valueScroll.scrollTo(valueScroll.maxValue) }
                                }
                                Box(
                                    Modifier
                                        .weight(1f, fill = false)
                                        .horizontalScroll(valueScroll)
                                ) {
                                    Text(
                                        text = displayText,
                                        color = if (draft.isEmpty()) KbTextMuted else KbTextPrimary,
                                        fontSize = 17.sp,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    Modifier
                                        .size(width = 2.dp, height = 20.dp)
                                        .background(KbCyan.copy(alpha = cursorAlpha))
                                )
                                if (masked && draft.isNotEmpty()) {
                                    Text(
                                        text = "  ${draft.length} 位",
                                        color = KbTextMuted,
                                        fontSize = 13.sp,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(16.dp))
                        Text(
                            text = statusText,
                            color = KbTextMuted,
                            fontSize = 13.sp,
                            textAlign = TextAlign.End,
                            maxLines = 1
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    when {
                        pending != null -> {
                            Column(
                                Modifier.fillMaxWidth().height(keysAreaHeight),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = "确认填入密码？",
                                    color = KbTextPrimary,
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "手机已提交 ${pending.length} 位密码，确认后填入「$label」",
                                    color = KbTextSecondary,
                                    fontSize = 16.sp,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(Modifier.height(20.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                    KbPillButton(
                                        label = "取消",
                                        primary = false,
                                        focusRequester = pwCancelFocus,
                                        onFocusChanged = { has ->
                                            if (has) qrLayerRealFocus = "pwCancel"
                                            else if (qrLayerRealFocus == "pwCancel") {
                                                qrLayerRealFocus = null
                                            }
                                        },
                                        leftFocus = pwCancelFocus,
                                        rightFocus = pwConfirmFocus,
                                        glassSpec = glassSpec,
                                        useHazeGlass = useHazeGlass,
                                        onClick = { closeQrToKeyboard() }
                                    )
                                    KbPillButton(
                                        label = "确认填入",
                                        primary = true,
                                        focusRequester = pwConfirmFocus,
                                        onFocusChanged = { has ->
                                            if (has) qrLayerRealFocus = "pwConfirm"
                                            else if (qrLayerRealFocus == "pwConfirm") {
                                                qrLayerRealFocus = null
                                            }
                                        },
                                        leftFocus = pwCancelFocus,
                                        rightFocus = pwConfirmFocus,
                                        glassSpec = glassSpec,
                                        useHazeGlass = useHazeGlass,
                                        onClick = {
                                            pendingPassword = null
                                            draft = pending
                                            confirmAndClose(pending)
                                        }
                                    )
                                }
                            }
                        }
                        qrOpen -> {
                            Row(
                                Modifier.fillMaxWidth().height(keysAreaHeight),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                val qrBmp = qrBitmap
                                Box(
                                    Modifier
                                        .size(qrSize)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(
                                            if (qrBmp != null) Color.White
                                            else KbSurface.copy(alpha = 0.7f)
                                        )
                                        .padding(10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    when {
                                        qrBmp != null -> Image(
                                            bitmap = qrBmp.asImageBitmap(),
                                            contentDescription = "跨屏输入二维码",
                                            modifier = Modifier.fillMaxSize()
                                        )
                                        qrPreparing -> CircularProgressIndicator(
                                            color = KbCyan,
                                            modifier = Modifier.size(40.dp)
                                        )
                                        else -> Text(
                                            text = "二维码不可用",
                                            color = KbTextMuted,
                                            fontSize = 15.sp,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                                Spacer(Modifier.width(22.dp))
                                Column(Modifier.widthIn(max = 380.dp)) {
                                    Text(
                                        text = "跨屏输入",
                                        color = KbTextPrimary,
                                        fontSize = 21.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = if (isPassword) {
                                            "手机扫码输入「$label」，提交后需在电视上确认才会填入"
                                        } else {
                                            "手机扫码输入「$label」，提交后自动填入"
                                        },
                                        color = KbTextSecondary,
                                        fontSize = 15.sp
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    when {
                                        qrErrorText != null -> Text(
                                            text = qrErrorText,
                                            color = KbDanger,
                                            fontSize = 15.sp
                                        )
                                        qrPreparing -> Text(
                                            text = "正在准备跨屏服务…",
                                            color = KbTextSecondary,
                                            fontSize = 15.sp
                                        )
                                        currentSession != null &&
                                            currentSession.expiresAtMs > 0 -> Text(
                                            text = "二维码有效期 $remainingText · 最长 $KB_MAX_LENGTH 字",
                                            color = KbTextMuted,
                                            fontSize = 14.sp
                                        )
                                        else -> Text(
                                            text = "最长 $KB_MAX_LENGTH 字",
                                            color = KbTextMuted,
                                            fontSize = 14.sp
                                        )
                                    }
                                    Spacer(Modifier.height(16.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        if (provider != null) {
                                            KbPillButton(
                                                label = if (qrErrorText != null) "重新生成" else "刷新二维码",
                                                primary = qrErrorText != null,
                                                focusRequester = qrRetryFocus,
                                                onFocusChanged = { has ->
                                                    if (has) qrLayerRealFocus = "qrRetry"
                                                    else if (qrLayerRealFocus == "qrRetry") {
                                                        qrLayerRealFocus = null
                                                    }
                                                },
                                                leftFocus = qrRetryFocus,
                                                rightFocus = qrBackFocus,
                                                glassSpec = glassSpec,
                                                useHazeGlass = useHazeGlass,
                                                onClick = {
                                                    autoRefreshCount = 0
                                                    notReadyRetries = 0
                                                    sessionError = null
                                                    startCrossSession()
                                                }
                                            )
                                        }
                                        KbPillButton(
                                            label = "返回键盘",
                                            primary = qrErrorText == null,
                                            focusRequester = qrBackFocus,
                                            onFocusChanged = { has ->
                                                if (has) qrLayerRealFocus = "qrBack"
                                                else if (qrLayerRealFocus == "qrBack") {
                                                    qrLayerRealFocus = null
                                                }
                                            },
                                            leftFocus = if (provider != null) {
                                                qrRetryFocus
                                            } else {
                                                qrBackFocus
                                            },
                                            rightFocus = qrBackFocus,
                                            glassSpec = glassSpec,
                                            useHazeGlass = useHazeGlass,
                                            onClick = { closeQrToKeyboard() }
                                        )
                                    }
                                }
                            }
                        }
                        else -> {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = if (isNumberKind) {
                                    Arrangement.Center
                                } else {
                                    Arrangement.spacedBy(12.dp)
                                },
                                verticalAlignment = Alignment.Top
                            ) {
                                if (crossVisible) {
                                    KbCrossCard(
                                        modifier = Modifier
                                            .width(crossWidth)
                                            .height(keysAreaHeight),
                                        providerAvailable = provider != null,
                                        focusRequester = req(KB_CROSS_ID),
                                        neighbors = neighbors[KB_CROSS_ID]
                                            ?: KbNeighbors(
                                                KB_CROSS_ID, KB_CROSS_ID, KB_CROSS_ID,
                                                KB_CROSS_ID, KB_CROSS_ID, KB_CROSS_ID
                                            ),
                                        focusRequesters = focusRequesters,
                                        glassSpec = glassSpec,
                                        useHazeGlass = useHazeGlass,
                                        onFocused = {
                                            kbLastFocusedKeyByKind[kind] = KB_CROSS_ID
                                            realFocusedKeyId = KB_CROSS_ID
                                        },
                                        onActivate = { openCross() }
                                    )
                                }
                                Column(
                                    modifier = if (isNumberKind) {
                                        Modifier.widthIn(max = 360.dp).fillMaxWidth()
                                    } else {
                                        Modifier.weight(1f)
                                    },
                                    verticalArrangement = Arrangement.spacedBy(keyGap)
                                ) {
                                    layout.forEach { row ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(keyGap)
                                        ) {
                                            row.forEach { kbKey ->
                                                val keyModifier = Modifier.weight(kbKey.weight)
                                                key(kbKey.id) {
                                                    KbKeyButton(
                                                        kbKey = kbKey,
                                                        modifier = keyModifier,
                                                        height = keyHeight,
                                                        focusRequester = req(kbKey.id),
                                                        neighbors = neighbors[kbKey.id]
                                                            ?: KbNeighbors(
                                                                kbKey.id, kbKey.id, kbKey.id,
                                                                kbKey.id, kbKey.id, kbKey.id
                                                            ),
                                                        focusRequesters = focusRequesters,
                                                        glassSpec = glassSpec,
                                                        useHazeGlass = useHazeGlass,
                                                        onFocused = {
                                                            kbLastFocusedKeyByKind[kind] = kbKey.id
                                                            realFocusedKeyId = kbKey.id
                                                        },
                                                        onActivate = { onKeyActivate(kbKey) }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 键位 / 跨屏卡片 / 面板按钮
// ---------------------------------------------------------------------------

/**
 * 单个键位：液态玻璃面 + 单青色焦点框，hover 只高亮不输入，鼠标/触摸可点。
 * 删除键支持遥控长按连删（按键重复）与指针长按连删（按住 500ms 后连删）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KbKeyButton(
    kbKey: KbKey,
    modifier: Modifier,
    height: Dp,
    focusRequester: FocusRequester,
    neighbors: KbNeighbors,
    focusRequesters: Map<String, FocusRequester>,
    glassSpec: TvGlassSpec?,
    useHazeGlass: Boolean,
    onFocused: () -> Unit,
    onActivate: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    LaunchedEffect(pressed, kbKey.action) {
        if (pressed && kbKey.action == KbAction.DELETE) {
            delay(500)
            while (true) {
                onActivate()
                delay(65)
            }
        }
    }
    fun req(id: String): FocusRequester = focusRequesters[id] ?: focusRequester
    Box(
        modifier = modifier
            .height(height)
            .graphicsLayer {
                val sc = if (focused) 1.05f else 1f
                scaleX = sc
                scaleY = sc
            }
            .kbSurface(glassSpec, useHazeGlass, 10, Color(0xFF1D2636))
            .background(
                when {
                    focused -> KbCyan.copy(alpha = 0.20f)
                    kbKey.active -> KbCyan.copy(alpha = 0.28f)
                    hovered -> Color.White.copy(alpha = 0.12f)
                    kbKey.emphasized -> KbCyan.copy(alpha = 0.12f)
                    else -> Color.Transparent
                },
                RoundedCornerShape(10.dp)
            )
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = when {
                    focused -> KbCyan
                    kbKey.active -> KbCyan.copy(alpha = 0.55f)
                    else -> Color.White.copy(alpha = 0.12f)
                },
                shape = RoundedCornerShape(10.dp)
            )
            .focusRequester(focusRequester)
            .focusProperties {
                left = req(neighbors.left)
                right = req(neighbors.right)
                up = req(neighbors.up)
                down = req(neighbors.down)
                next = req(neighbors.next)
                previous = req(neighbors.previous)
            }
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .hoverable(interaction)
            .kbActivationKeys(
                repeatOnHold = kbKey.action == KbAction.DELETE,
                onActivate = onActivate
            )
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onLongClick = if (kbKey.action == KbAction.DELETE) ({}) else null,
                onClick = onActivate
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = kbKey.label,
            color = when {
                focused -> Color(0xFF06222B)
                kbKey.action == KbAction.DONE -> KbCyan
                kbKey.active -> KbCyan
                else -> Color.White
            },
            fontSize = when {
                kbKey.label.length <= 1 -> 18.sp
                kbKey.label.length == 2 -> 15.sp
                kbKey.label.length <= 4 -> 13.sp
                else -> 12.sp
            },
            fontWeight = if (focused || kbKey.emphasized || kbKey.action != KbAction.CHAR) {
                FontWeight.SemiBold
            } else {
                FontWeight.Normal
            },
            maxLines = 1
        )
    }
}

/** 左侧跨屏输入卡片：液态玻璃青色面；provider 未接入时显示不可用状态。 */
@Composable
private fun KbCrossCard(
    modifier: Modifier,
    providerAvailable: Boolean,
    focusRequester: FocusRequester,
    neighbors: KbNeighbors,
    focusRequesters: Map<String, FocusRequester>,
    glassSpec: TvGlassSpec?,
    useHazeGlass: Boolean,
    onFocused: () -> Unit,
    onActivate: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    fun req(id: String): FocusRequester = focusRequesters[id] ?: focusRequester
    Box(
        modifier = modifier
            .graphicsLayer {
                val sc = if (focused) 1.03f else 1f
                scaleX = sc
                scaleY = sc
            }
            .kbSurface(glassSpec, useHazeGlass, 16, Color(0xFF141C2A))
            .background(
                Brush.verticalGradient(
                    listOf(
                        KbCyan.copy(
                            alpha = when {
                                focused -> 0.24f
                                hovered -> 0.16f
                                else -> 0.09f
                            }
                        ),
                        KbCyan.copy(alpha = 0.03f)
                    )
                ),
                RoundedCornerShape(16.dp)
            )
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) KbCyan else KbCyan.copy(alpha = 0.35f),
                shape = RoundedCornerShape(16.dp)
            )
            .focusRequester(focusRequester)
            .focusProperties {
                left = req(neighbors.left)
                right = req(neighbors.right)
                up = req(neighbors.up)
                down = req(neighbors.down)
                next = req(neighbors.next)
                previous = req(neighbors.previous)
            }
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .hoverable(interaction)
            .kbActivationKeys(onActivate = onActivate)
            .clickable(interactionSource = interaction, indication = null, onClick = onActivate)
            .padding(8.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            KbQrGlyph(
                modifier = Modifier.size(28.dp),
                tint = if (providerAvailable) KbCyan else KbTextMuted
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "跨屏输入",
                color = KbTextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "手机扫码输入更方便",
                color = KbTextSecondary,
                fontSize = 13.sp,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (providerAvailable) KbCyan.copy(alpha = 0.20f)
                        else Color.White.copy(alpha = 0.08f)
                    )
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            ) {
                Text(
                    text = if (providerAvailable) "点击扫码输入" else "暂不可用",
                    color = if (providerAvailable) KbCyan else KbWarning,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
            if (!providerAvailable) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "服务接入后可用",
                    color = KbTextMuted,
                    fontSize = 12.sp,
                    maxLines = 1
                )
            }
        }
    }
}

/** 二维码/密码确认面板按钮：焦点在面板内左右移动，上下原地停留不逃逸。 */
@Composable
private fun KbPillButton(
    label: String,
    primary: Boolean,
    focusRequester: FocusRequester,
    leftFocus: FocusRequester,
    rightFocus: FocusRequester,
    glassSpec: TvGlassSpec?,
    useHazeGlass: Boolean,
    onFocusChanged: (Boolean) -> Unit = {},
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = Modifier
            .kbSurface(glassSpec, useHazeGlass, 24, Color(0xFF1D2636))
            .background(
                when {
                    focused -> KbCyan.copy(alpha = 0.20f)
                    primary -> KbCyan.copy(alpha = 0.18f)
                    hovered -> Color.White.copy(alpha = 0.12f)
                    else -> Color.Transparent
                },
                RoundedCornerShape(50)
            )
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = when {
                    focused -> KbCyan
                    primary -> KbCyan.copy(alpha = 0.45f)
                    else -> Color.White.copy(alpha = 0.18f)
                },
                shape = RoundedCornerShape(50)
            )
            .focusRequester(focusRequester)
            .focusProperties {
                left = leftFocus
                right = rightFocus
                up = focusRequester
                down = focusRequester
                next = rightFocus
                previous = leftFocus
            }
            .onFocusChanged {
                focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
            .hoverable(interaction)
            .kbActivationKeys(onActivate = onClick)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = when {
                focused -> Color(0xFF06222B)
                primary -> KbCyan
                else -> KbTextPrimary
            },
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

/** 跨屏卡片的二维码图形（Canvas 绘制，非假二维码内容，仅图标）。 */
@Composable
private fun KbQrGlyph(modifier: Modifier, tint: Color) {
    Canvas(modifier) {
        val u = size.minDimension / 7f
        fun finder(x: Float, y: Float) {
            drawRect(
                color = tint,
                topLeft = Offset(x * u + u * 0.35f, y * u + u * 0.35f),
                size = Size(2.3f * u, 2.3f * u),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = u * 0.7f)
            )
            drawRect(
                color = tint,
                topLeft = Offset(x * u + u, y * u + u),
                size = Size(u, u)
            )
        }
        finder(0f, 0f)
        finder(4f, 0f)
        finder(0f, 4f)
        listOf(
            4f to 4f, 6f to 4f, 5f to 5f,
            4f to 6f, 6f to 6f, 3f to 3f
        ).forEach { (x, y) ->
            drawRect(color = tint, topLeft = Offset(x * u, y * u), size = Size(u, u))
        }
    }
}
