@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.bulusky.tv.tv

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.bulusky.tv.core.BuluskyDesignTokens
import com.bulusky.tv.data.UpdateCheckResult
import com.bulusky.tv.data.UpdateChecker
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

/**
 * Bulusky Android TV 设置页（v17 重建）。
 *
 * 定版口径（2026-12-29/30 老板确认）：
 * - 整屏连续背景、无框无线；分类横排：播放与画质 / 订阅与节目单 / 影视库与网盘 /
 *   声音与字幕 / 主题 / 网络与缓存 / 更新与关于 / 支持与打赏。
 * - 全屏只有一个品牌青焦点框（BuluskyDesignTokens.BRAND_CYAN）；hover 只有弱高亮，
 *   不产生第二个青框。共享控件同时支持方向键、鼠标点击/hover、触摸。
 * - 内部功能不展示设置行（清单见统一提示词第九节；回调参数保留，
 *   行为由主屏维持，本页不展示）。
 * - 所有文本输入统一走内置键盘组件 TvTextInputField / TvKeyboardOverlay
 *   （TvKeyboard.kt），禁止系统输入框直接编辑；键盘打开时
 *   Back 由键盘组件内部先处理，本页页面级 Back 不与之冲突。
 * - 本文件不直接写存储、不打日志：只回调主屏；订阅/EPG 地址一律脱敏上屏，
 *   完整地址、账号、令牌禁止出现在界面文字与 Toast 全文中。
 */

private val SetCyan = Color(BuluskyDesignTokens.BRAND_CYAN)
private val SetTextMain = Color(BuluskyDesignTokens.TEXT_PRIMARY)
private val SetTextSub = Color(BuluskyDesignTokens.TEXT_SECONDARY)
private val SetTextMuted = Color(BuluskyDesignTokens.TEXT_MUTED)
private val SetDanger = Color(0xFFF28B82)
private val SetSurfaceSolid = Color(BuluskyDesignTokens.BG_SURFACE_ELEVATED).copy(alpha = 0.72f)

/** 设置分类（横排定版顺序）。 */
private enum class SettingsCategory(val label: String) {
    PLAYBACK("播放与画质"),
    SUBSCRIPTION("订阅与节目单"),
    MOUNTS("影视库与网盘"),
    AUDIO_SUBTITLE("声音与字幕"),
    TVBUS("TVBUS"),
    THEME("主题"),
    NETWORK("网络与缓存"),
    ABOUT("更新与关于"),
    DONATION("支持与打赏")
}

/**
 * 订阅源条目。原有字段不删不改名；v17 追加字段均带默认值，
 * 协调者需在主屏从订阅存储填充 epgUrl/autoUpdate/intervalHours/lastUpdateText，
 * 否则订阅页自动更新开关与小时数只能显示默认值（半落地）。
 */
data class PandaSourceEntry(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean,
    val isVod: Boolean = false,
    // v17 追加（带默认值）
    val epgUrl: String = "",
    val autoUpdate: Boolean = true,
    val intervalHours: Int = 6,
    val lastUpdateText: String = ""
)

/**
 * 已保存挂载的展示条目（只承载名称/类型/状态/上次扫描，禁止地址与账号）。
 * typeKey 取值：webdav/emby/fnos/local/jellyfin/ugreen/zspace/smb。
 */
data class PandaMountEntry(
    val id: String,
    val name: String,
    val typeKey: String,
    val typeLabel: String,
    val statusText: String = "",
    val lastScanText: String = "",
    val enabled: Boolean = true,
    // 详情页地址全掩码（••••••/本地目录），完整地址禁止进本条目。
    val maskedAddress: String = ""
)

/**
 * 频道管理条目。lines 只放线路标签（如“线路 1 · 1080P”），禁止放播放地址；
 * lockedLineIndex 为 -1 表示未锁定。用户覆盖（隐藏/改名/分组/置顶/合并拆分/
 * 锁定线路）由协调者在主屏持久化，发布者自动更新不得冲掉。
 */
data class PandaChannelEntry(
    val id: String,
    val name: String,
    val group: String = "",
    val hidden: Boolean = false,
    val pinned: Boolean = false,
    val lines: List<String> = emptyList(),
    val lockedLineIndex: Int = -1,
    val sourceName: String = ""
)

data class PandaSettingsState(
    val appVersion: String,
    val fontScaleIndex: Int,
    val startupSound: Boolean,
    val autoPlayNext: Boolean,
    val autoSkipIntroOutro: Boolean,
    val defaultResolution: String,
    val defaultPlaybackSpeed: Float,
    val hdrPassthrough: Boolean,
    val autoFailover: Boolean,
    val pinLockEnabled: Boolean,
    val useUpdateMirror: Boolean,
    val epgSummary: String,
    val watchHistoryCount: Int,
    val searchHistoryCount: Int,
    val cacheSizeBytes: Long,
    val availableGroups: List<String> = emptyList(),
    val customLockedGroups: Set<String> = emptySet(),
    val subscriptionCount: Int,
    val channelCount: Int,
    val hasPassword: Boolean = false,
    // Windows 基线同步参数
    val subAutoUpdate: Boolean = true,
    val subUpdateIntervalHours: Int = 6,
    val subLastUpdateText: String = "尚未更新",
    val mergeChannels: Boolean = true,
    val deadRoutePrune: Boolean = true,
    val deadRouteCount: Int = 0,
    val decodeMode: String = "智能解码",
    val glassMode: String = "液态玻璃",
    val glassStrength: Int = 60,
    val hoverPreview: Boolean = true,
    val remoteNumberJump: Boolean = true,
    val remoteWrapChannel: Boolean = true,
    val epgUrl: String = "",
    val aiEnabled: Boolean = false,
    val aiPreset: String = "ChatGPT",
    val aiModel: String = "",
    val aiHasKey: Boolean = false,
    val mountCount: Int = 0,
    // v17 追加（带默认值）：播放缓冲档位（低延迟/均衡/流畅）、已保存挂载、
    // 当前订阅源的频道管理数据。协调者未填充时对应区域显示空状态，不造假数据。
    val playbackBufferMode: String = "均衡",
    val mountEntries: List<PandaMountEntry> = emptyList(),
    val channelEntries: List<PandaChannelEntry> = emptyList(),
    // 在线刮削（只承载开关/是否有自填密钥/状态文案，密钥本身禁止进状态）。
    val scrapeEnabled: Boolean = true,
    val tmdbHasUserKey: Boolean = false,
    val tmdbBuiltInKey: Boolean = false,
    val scrapeStatusText: String = "",
    // Logo 风格："经典版"（默认，无光晕素材）/ "星空版"（素材自带辉光，可选）。
    val logoStyle: String = "经典版",
    // 高级兼容：硬解解码器（空=自动）/可选列表、GitHub 代理、DNS、RTSP。
    val hwDecoderName: String = "",
    val hwDecoderOptions: List<String> = emptyList(),
    val githubProxyMode: String = "direct",
    val githubProxyCustom: String = "",
    val dnsMode: String = "system",
    val rtspTcp: Boolean = true,
    // TVBUS 阶段0：只承载状态文案/开关，地址与令牌禁止进状态。
    val tvBusComponentText: String = "未安装",
    val tvBusStateText: String = "已禁用",
    val tvBusRiskAccepted: Boolean = false,
    val tvBusTrafficText: String = "--",
    val tvBusErrorText: String = "",
    // 手机推送安装开关（默认关，只能在电视上打开）。
    val apkPushEnabled: Boolean = false
)

enum class PandaSubPage {
    MAIN,
    SOURCES_SPLIT,
    PROTECTED_GROUPS,
    OPEN_SOURCE_LICENSE,
    THIRD_PARTY_NOTICE,
    DATA_CREDITS,
    // v17 追加：查看内容进入的频道管理子页（原有枚举值不变）。
    CHANNEL_MANAGER
}

private enum class PandaUpdatePhase {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    FOUND,
    DOWNLOADING,
    NO_RELEASE,
    ERROR
}

// ---------------------------------------------------------------------------
// 地址脱敏与校验（完整地址禁止上屏；校验拒绝空/非法 scheme/换行控制字符）
// ---------------------------------------------------------------------------

/** 脱敏：只保留 scheme://host[:port]，路径、查询、账号信息全部遮蔽。 */
internal fun maskUrlForDisplay(raw: String): String {
    val value = raw.trim()
    if (value.isBlank()) return ""
    val schemeEnd = value.indexOf("://")
    if (schemeEnd <= 0) return "••••••"
    val scheme = value.substring(0, schemeEnd).lowercase(Locale.US)
    val rest = value.substring(schemeEnd + 3)
    val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
    val hostPort = authority.substringAfterLast('@')
    if (hostPort.isBlank()) return "••••••"
    return "$scheme://$hostPort/••••"
}

/** 返回错误文案；null 表示通过。订阅与 EPG 地址共用。 */
private fun validateHttpUrl(raw: String, fieldLabel: String): String? {
    val value = raw.trim()
    if (value.isEmpty()) return "${fieldLabel}不能为空"
    if (value.any { it.isWhitespace() || it.isISOControl() }) {
        return "${fieldLabel}含有空格或换行，请检查后重新输入"
    }
    val schemeEnd = value.indexOf("://")
    if (schemeEnd <= 0) return "${fieldLabel}格式不正确，需要以 http:// 或 https:// 开头"
    val scheme = value.substring(0, schemeEnd).lowercase(Locale.US)
    if (scheme != "http" && scheme != "https") {
        return "${fieldLabel}只支持 http / https 地址"
    }
    val authority = value.substring(schemeEnd + 3)
        .substringBefore('/').substringBefore('?').substringBefore('#')
    val hostPort = authority.substringAfterLast('@')
    val host = hostPort.substringBefore(':')
    if (host.isBlank() || (!host.contains('.') && host != "localhost")) {
        return "${fieldLabel}缺少有效的主机地址"
    }
    return null
}

/** 去重比较键：忽略 scheme/host 大小写、尾部斜杠与首尾空白。 */
private fun normalizeUrlForDuplicate(raw: String): String {
    val value = raw.trim().trimEnd('/')
    val schemeEnd = value.indexOf("://")
    if (schemeEnd <= 0) return value.lowercase(Locale.US)
    val scheme = value.substring(0, schemeEnd).lowercase(Locale.US)
    val rest = value.substring(schemeEnd + 3)
    val authority = rest.substringBefore('/').substringBefore('?')
    val tail = rest.removePrefix(authority)
    return "$scheme://${authority.lowercase(Locale.US)}$tail"
}

// ---------------------------------------------------------------------------
// 共享控件：唯一青色焦点框 + hover 弱高亮 + 点击/长按（方向键/鼠标/触摸通用）
// ---------------------------------------------------------------------------

@Composable
private fun Modifier.setSurface(focused: Boolean, hovered: Boolean, radiusDp: Int = 14): Modifier {
    val spec = LocalTvGlassSpec.current
    val shape = RoundedCornerShape(radiusDp.dp)
    return when {
        focused -> this.clip(shape)
            .background(SetCyan.copy(alpha = 0.26f))
            .border(1.5.dp, SetCyan, shape)
        hovered -> this.tvGlassSurface(spec, radiusDp, SetSurfaceSolid)
            .border(1.dp, Color.White.copy(alpha = 0.30f), shape)
        else -> this.tvGlassSurface(spec, radiusDp, SetSurfaceSolid)
    }
}

/** 弹窗/覆盖层初始焦点：requestFocus 返回 false 不抛错，旧写法 runCatching
 *  吞掉失败且多为单发/无条件连发，焦点根本没落进弹窗时取消/删除看起来
 *  都没焦点（或连发把焦点从删除拽回取消）。这里验返回值重试、成功即停，
 *  不与用户后续方向键抢焦点。须在 Dialog 内容/覆盖层内调用。
 *  [isFocused] 非空时以控件真实焦点状态为准（删除确认等危险弹窗）：
 *  requestFocus 返回 true 但焦点被下层恢复逻辑抢走/未真正落入时
 *  继续重试，直到控件报告已聚焦或超时——只验返回值曾出现
 *  「取消/删除都看不见焦点」的复发。用户一旦把焦点移到弹窗内
 *  其他控件，[isFocused] 目标失焦但本效应已结束，不会拽回。 */
@Composable
internal fun TvDialogInitialFocus(
    requester: FocusRequester,
    key: Any? = Unit,
    isFocused: (() -> Boolean)? = null
) {
    LaunchedEffect(key, requester) {
        // 先等一帧让 Dialog 窗口/覆盖层完成组合与附着。
        delay(50L)
        repeat(40) {
            if (isFocused?.invoke() == true) return@LaunchedEffect
            val requested = runCatching { requester.requestFocus() }
                .getOrDefault(false)
            if (requested && isFocused == null) return@LaunchedEffect
            delay(50L)
            if (isFocused?.invoke() == true) return@LaunchedEffect
        }
    }
}

/** 弹窗焦点陷阱：方向键不逃出弹窗落到下层不可见控件。 */
internal fun Modifier.tvDialogFocusTrap(): Modifier =
    this.focusProperties { exit = { FocusRequester.Cancel } }.focusGroup()

/**
 * Verified focus request: success is the target's real focus state
 * ([isFocused], fed by onFocusChanged), never the requestFocus()
 * return value alone and never runCatching.isSuccess (that only
 * proves no exception was thrown; requestFocus returns false for a
 * detached/not-yet-composed node without throwing, so the old
 * isSuccess checks always "succeeded" and fallbacks never ran).
 * Retries cover lazy-list items that compose after a scroll.
 * Without [isFocused] this degrades to retrying on the return value.
 * Must be called from a coroutine; stops as soon as real focus lands
 * so it never fights later D-pad moves beyond the retry window.
 */
internal suspend fun tvRequestFocusVerified(
    requester: FocusRequester,
    attempts: Int = 24,
    intervalMs: Long = 50L,
    isFocused: (() -> Boolean)? = null
): Boolean {
    repeat(attempts) {
        if (isFocused?.invoke() == true) return true
        val requested = runCatching { requester.requestFocus() }
            .getOrDefault(false)
        if (isFocused == null && requested) return true
        delay(intervalMs)
        if (isFocused?.invoke() == true) return true
    }
    return isFocused?.invoke() == true
}

/**
 * QR bitmap cache: category content is disposed on every category
 * switch, so remember{} regenerated the 512px QR on the main thread
 * on every left/right pass through subscription/donation. Cache by
 * content (bounded, no credential content beyond the QR payload the
 * user already displays) and generate off the main thread.
 */
private object TvQrBitmapCache {
    private val cache = LinkedHashMap<String, Bitmap?>()
    @Synchronized fun peek(content: String): Bitmap? =
        if (cache.containsKey(content)) cache[content] else null
    @Synchronized fun has(content: String): Boolean = cache.containsKey(content)
    @Synchronized fun put(content: String, bmp: Bitmap?) {
        cache[content] = bmp
        while (cache.size > 4) cache.remove(cache.keys.first())
    }
}

internal suspend fun tvQrBitmapCached(content: String): Bitmap? {
    if (content.isBlank()) return null
    if (TvQrBitmapCache.has(content)) return TvQrBitmapCache.peek(content)
    val bmp = withContext(Dispatchers.Default) {
        runCatching { generateRealQrBitmap(content, 512) }.getOrNull()
    }
    TvQrBitmapCache.put(content, bmp)
    return bmp
}

internal fun tvQrBitmapPeek(content: String): Bitmap? =
    if (content.isBlank()) null else TvQrBitmapCache.peek(content)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PandaPillButton(
    label: String,
    highlighted: Boolean,
    isDanger: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    // v17 追加（带默认值）：长按回调，订阅胶囊长按菜单等场景使用。
    onLongClick: (() -> Unit)? = null,
    // v18 追加（带默认值）：分类行/返回等紧凑胶囊尺寸，默认保持原尺寸。
    fontSizeSp: Int = 14,
    horizontalPaddingDp: Int = 16,
    verticalPaddingDp: Int = 10
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .graphicsLayer {
                val sc = if (focused) 1.05f else 1f; scaleX = sc; scaleY = sc
            }
            .clip(shape)
            .background(
                when {
                    // 真焦点实心高亮（与 TvActionCapsule 同口径）：旧版非
                    // highlighted 焦点只有白 16%+细框，电视上看不出落点，
                    // 删除确认的取消/删除即因此无可见焦点。
                    focused && isDanger -> SetDanger
                    focused -> SetCyan.copy(alpha = 0.95f)
                    highlighted -> SetCyan.copy(alpha = 0.12f)
                    hovered -> Color.White.copy(alpha = 0.12f)
                    else -> Color.White.copy(alpha = 0.07f)
                }
            )
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = when {
                    focused && isDanger -> SetDanger
                    focused -> SetCyan
                    highlighted -> SetCyan.copy(alpha = 0.40f)
                    hovered -> Color.White.copy(alpha = 0.35f)
                    else -> Color.White.copy(alpha = 0.16f)
                },
                shape = shape
            )
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(
                horizontal = horizontalPaddingDp.dp,
                vertical = verticalPaddingDp.dp
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = when {
                focused && isDanger -> Color(0xFF2B0606)
                focused -> Color(0xFF06222B)
                isDanger -> SetDanger
                else -> SetTextMain
            },
            fontSize = fontSizeSp.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 选项胶囊（画质/解码/缓冲/主题等单选行共用）。 */
@Composable
private fun SetSelectChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .widthIn(min = 68.dp)
            .graphicsLayer {
                val sc = if (focused) 1.06f else 1f; scaleX = sc; scaleY = sc
            }
            .clip(shape)
            .background(
                when {
                    selected -> SetCyan.copy(alpha = if (focused) 0.92f else 0.14f)
                    focused -> SetCyan.copy(alpha = 0.38f)
                    hovered -> Color.White.copy(alpha = 0.12f)
                    else -> Color.White.copy(alpha = 0.06f)
                }
            )
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = when {
                    focused -> SetCyan
                    selected -> SetCyan.copy(alpha = 0.40f)
                    hovered -> Color.White.copy(alpha = 0.35f)
                    else -> Color.White.copy(alpha = 0.14f)
                },
                shape = shape
            )
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected && focused) Color(0xFF06222B) else SetTextMain,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SetToggleSwitch(checked: Boolean) {
    Box(
        modifier = Modifier
            .width(46.dp)
            .height(26.dp)
            .clip(RoundedCornerShape(50))
            .background(if (checked) SetCyan else Color.White.copy(alpha = 0.22f))
            .padding(3.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(if (checked) Color(0xFF06222B) else Color(0xFFE5EAF2))
        )
    }
}

/** 整行可聚焦开关行（无框行面，焦点青框）。 */
@Composable
private fun SetToggleRow(
    title: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .setSurface(focused, hovered)
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onToggle)
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = SetTextMain,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(16.dp))
        SetToggleSwitch(checked = checked)
    }
}

/** 整行可聚焦动作行：左标题、右值/动作文字；左右键可调值（onLeft/onRight）。 */
@Composable
private fun SetActionRow(
    title: String,
    rightText: String,
    modifier: Modifier = Modifier,
    isDanger: Boolean = false,
    rightHighlight: Boolean = false,
    onClick: () -> Unit,
    onLeft: (() -> Unit)? = null,
    onRight: (() -> Unit)? = null
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    // Left/right value cycling (glass strength, AI preset, ...):
    // key repeat fires ~every 50ms and each step recomposes the root
    // and re-blurs every glass surface. Coalesce repeats to ~11/s;
    // the first press is never delayed.
    var lastAdjustAt by remember { mutableStateOf(0L) }
    fun adjust(action: (() -> Unit)?): Boolean {
        if (action == null) return false
        val now = System.currentTimeMillis()
        if (now - lastAdjustAt < 90L) return true
        lastAdjustAt = now
        action()
        return true
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .setSurface(focused, hovered)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    when (ev.key) {
                        Key.DirectionLeft -> adjust(onLeft)
                        Key.DirectionRight -> adjust(onRight)
                        else -> false
                    }
                } else false
            }
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = SetTextMain,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = rightText,
            color = when {
                isDanger -> SetDanger
                rightHighlight -> SetCyan
                else -> SetTextSub
            },
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 左标签 + 右单选胶囊组行（标签不聚焦，胶囊逐个聚焦，左右直行）。
 * 胶囊按内容自然宽（SetSelectChip 最小 68dp）：旧 fillChips 等宽填满
 * 760dp 列，画质每颗约 130dp、RTSP 两颗各约 270dp，远超文字所需。
 */
@Composable
private fun SetChipRow(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    chipModifier: (Int) -> Modifier = { Modifier },
    onSelect: (Int) -> Unit
) {
    Row(
        modifier = modifier.fillMaxWidth().height(48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = SetTextMain,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.width(118.dp)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEachIndexed { index, label ->
                SetSelectChip(
                    label = label,
                    selected = index == selectedIndex,
                    modifier = chipModifier(index),
                    onClick = { onSelect(index) }
                )
            }
        }
    }
}

@Composable
private fun SetSectionLabel(title: String) {
    Text(
        text = title,
        color = SetCyan,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 10.dp, bottom = 3.dp, start = 4.dp)
    )
}

/** 通用确认弹窗（删除等危险操作二次确认；初始焦点在取消，防误触）。 */
@Composable
private fun SetConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    isDanger: Boolean = true,
    onCancel: () -> Unit,
    onConfirm: () -> Unit
) {
    val cancelFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }
    var cancelFocused by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onCancel) {
        // 默认焦点取消且以真实焦点状态验证落入，不只验返回值。
        TvDialogInitialFocus(cancelFocus, isFocused = { cancelFocused })
        Surface(
            shape = RoundedCornerShape(20.dp),
            // 实心卡片：旧 alpha=0.78 让底层页面文字/按钮透出，
            // 与弹窗内容重叠且焦点落点难辨。
            color = Color(0xFF1A2130),
            modifier = Modifier.width(440.dp).tvDialogFocusTrap()
        ) {
            Column(modifier = Modifier.padding(22.dp)) {
                Text(text = title, color = SetTextMain, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(10.dp))
                Text(text = message, color = SetTextSub, fontSize = 15.sp, lineHeight = 22.sp)
                Spacer(modifier = Modifier.height(24.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    PandaPillButton(
                        label = "取消",
                        highlighted = false,
                        modifier = Modifier.focusRequester(cancelFocus)
                            .onFocusChanged { cancelFocused = it.isFocused }
                            .focusProperties {
                                right = confirmFocus; next = confirmFocus
                            },
                        onClick = onCancel
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    PandaPillButton(
                        label = confirmLabel,
                        highlighted = !isDanger,
                        isDanger = isDanger,
                        modifier = Modifier.focusRequester(confirmFocus)
                            .focusProperties {
                                left = cancelFocus; previous = cancelFocus
                            },
                        onClick = onConfirm
                    )
                }
            }
        }
    }
}

/** 内容顶行控件上键直达当前分类芯片，避免空间焦点斜跳到相邻分类。 */
private fun Modifier.upToCategoryChip(requester: FocusRequester?): Modifier =
    if (requester == null) this else this.focusProperties { up = requester }

// ---------------------------------------------------------------------------
// 订阅与节目单（定版布局，设置分类与扫码分屏共用同一实现）
// 左：扫码添加（二维码下配对码）+ 手动输入订阅源；
// 右：订阅名小标签 + M3U 脱敏框 + 自动更新开关/小时数，EPG 标签 + EPG 框
// 紧贴下方对齐，订阅名胶囊行（＋添加订阅源最后），下方立即更新/查看内容/编辑/停用。
// ---------------------------------------------------------------------------

private data class PendingSourceAdd(
    val name: String,
    val url: String,
    val epgUrl: String,
    val autoUpdate: Boolean,
    val intervalHours: Int
)

private data class KeyboardRequest(
    val label: String,
    val initialValue: String,
    val placeholder: String,
    val kind: TvKeyboardKind,
    val isPassword: Boolean = false,
    val crossScreenEnabled: Boolean = true,
    val onConfirm: (String) -> Unit
)

@Composable
private fun SubscriptionContent(
    qrAccessUrl: String,
    qrServerReady: Boolean,
    qrServerError: String?,
    pairingCodeProvider: () -> Pair<String, Long>,
    sources: List<PandaSourceEntry>,
    selectedSourceId: String,
    onSelectSource: (String) -> Unit,
    globalEpgUrl: String,
    globalAutoUpdate: Boolean,
    globalIntervalHours: Int,
    onRestartLanServer: () -> Unit,
    onToggleSource: (String) -> Unit,
    onDeleteSource: (String) -> Unit,
    onAddSource: (name: String, url: String, epgUrl: String, autoUpdate: Boolean, intervalHours: Int) -> Unit,
    onSaveSource: (entry: PandaSourceEntry, testAfterSave: Boolean) -> Unit,
    onMoveSource: (id: String, delta: Int) -> Unit,
    onRefreshSource: (id: String) -> Unit,
    onViewChannels: (sourceId: String) -> Unit,
    onSaveGlobalEpg: (String) -> Unit,
    onToggleGlobalAutoUpdate: () -> Unit,
    onSetGlobalInterval: (Int) -> Unit,
    trustedDevices: List<TrustedSyncDevice>,
    onRevokeTrustedDevice: (String) -> Boolean,
    showTrustedDevices: Boolean,
    initialFocusRequester: FocusRequester,
    backTick: Int,
    onDialogOpenChanged: (Boolean) -> Unit,
    onRecordFocus: (FocusRequester) -> Unit = {},
    categoryChipRequester: FocusRequester? = null
) {
    val context = LocalContext.current
    val selected = sources.firstOrNull { it.id == selectedSourceId } ?: sources.firstOrNull()

    var showManualAdd by remember { mutableStateOf(false) }
    var editSource by remember { mutableStateOf<PandaSourceEntry?>(null) }
    var capsuleMenuSource by remember { mutableStateOf<PandaSourceEntry?>(null) }
    var deleteConfirmSource by remember { mutableStateOf<PandaSourceEntry?>(null) }
    var duplicatePending by remember { mutableStateOf<Pair<PendingSourceAdd, PandaSourceEntry>?>(null) }
    var qrEnlarged by remember { mutableStateOf(false) }
    var keyboardRequest by remember { mutableStateOf<KeyboardRequest?>(null) }
    var inlineError by remember { mutableStateOf<String?>(null) }

    val dialogOpen = showManualAdd || editSource != null || capsuleMenuSource != null ||
        deleteConfirmSource != null || duplicatePending != null || qrEnlarged ||
        keyboardRequest != null
    LaunchedEffect(dialogOpen) { onDialogOpenChanged(dialogOpen) }

    // 焦点恢复：弹窗全关后把焦点还给打开它的控件。
    val manualButtonFocus = remember { FocusRequester() }
    val editButtonFocus = remember { FocusRequester() }
    val nameLabelFocus = remember { FocusRequester() }
    val m3uBoxFocus = remember { FocusRequester() }
    val epgBoxFocus = remember { FocusRequester() }
    val sourcePillFocus = remember { mutableMapOf<String, FocusRequester>() }
    var restoreTarget by remember { mutableStateOf<FocusRequester?>(null) }
    var wasDialogOpen by remember { mutableStateOf(false) }
    LaunchedEffect(dialogOpen) {
        if (!dialogOpen && wasDialogOpen) {
            val target = restoreTarget
            if (target != null) {
                delay(60L)
                // Opener may be gone (deleted source pill): fall back
                // to manual-add instead of leaving no visible focus.
                if (!tvRequestFocusVerified(target)) {
                    tvRequestFocusVerified(manualButtonFocus)
                }
                restoreTarget = null
            }
        }
        wasDialogOpen = dialogOpen
    }

    // 主屏返回信号：逐级关闭本页弹窗（键盘打开时由键盘组件自己先处理，不在此关闭）。
    val initialBackTick = remember { backTick }
    LaunchedEffect(backTick) {
        if (backTick > initialBackTick && keyboardRequest == null) {
            when {
                duplicatePending != null -> duplicatePending = null
                deleteConfirmSource != null -> deleteConfirmSource = null
                capsuleMenuSource != null -> capsuleMenuSource = null
                editSource != null -> editSource = null
                showManualAdd -> showManualAdd = false
                qrEnlarged -> qrEnlarged = false
            }
        }
    }

    // 配对码只在服务就绪后轮询展示；未就绪绝不显示二维码与配对码。
    var pairingState by remember { mutableStateOf("" to 0L) }
    LaunchedEffect(qrServerReady) {
        if (qrServerReady) {
            while (true) {
                pairingState = pairingCodeProvider()
                delay(1000L)
            }
        } else {
            pairingState = "" to 0L
        }
    }
    var qrBitmap by remember(qrAccessUrl, qrServerReady) {
        mutableStateOf(
            if (qrServerReady) tvQrBitmapPeek(qrAccessUrl) else null
        )
    }
    LaunchedEffect(qrAccessUrl, qrServerReady) {
        if (qrServerReady && qrAccessUrl.isNotBlank() && qrBitmap == null) {
            qrBitmap = tvQrBitmapCached(qrAccessUrl)
        }
    }

    fun handleAdd(pending: PendingSourceAdd) {
        val existing = sources.firstOrNull {
            normalizeUrlForDuplicate(it.url) == normalizeUrlForDuplicate(pending.url)
        }
        if (existing != null) {
            duplicatePending = pending to existing
        } else {
            onAddSource(pending.name, pending.url, pending.epgUrl, pending.autoUpdate, pending.intervalHours)
        }
    }

    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(28.dp)
    ) {
        // ---- 左：扫码添加 + 配对码 + 手动输入 ----
        Column(
            modifier = Modifier.width(264.dp).fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "扫码添加",
                color = SetTextMain,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(10.dp))
            var qrFocused by remember { mutableStateOf(false) }
            val qrInteraction = remember { MutableInteractionSource() }
            val qrHovered by qrInteraction.collectIsHoveredAsState()
            Box(
                modifier = Modifier
                    .size(216.dp)
                    .then(
                        if (qrBitmap != null) {
                            Modifier.clip(RoundedCornerShape(16.dp)).background(Color.White)
                                .border(
                                    if (qrFocused) 1.5.dp else 1.dp,
                                    if (qrFocused) SetCyan else Color.White.copy(alpha = 0.25f),
                                    RoundedCornerShape(16.dp)
                                )
                        } else {
                            Modifier.setSurface(qrFocused, qrHovered, 16)
                        }
                    )
                    .focusRequester(initialFocusRequester)
                    .upToCategoryChip(categoryChipRequester)
                    .onFocusChanged {
                        qrFocused = it.isFocused
                        if (it.isFocused) onRecordFocus(initialFocusRequester)
                    }
                    .hoverable(qrInteraction)
                    .clickable(interactionSource = qrInteraction, indication = null) {
                        if (qrBitmap != null) {
                            restoreTarget = initialFocusRequester
                            qrEnlarged = true
                        } else {
                            onRestartLanServer()
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                val qrBmp = qrBitmap
                if (qrBmp != null) {
                    Image(
                        bitmap = qrBmp.asImageBitmap(),
                        contentDescription = "扫码添加订阅二维码，确认键放大",
                        modifier = Modifier.fillMaxSize().padding(12.dp)
                    )
                } else {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = if (qrServerError.isNullOrBlank()) "正在启动扫码服务…" else "扫码服务未就绪",
                            color = SetTextMain,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center
                        )
                        if (!qrServerError.isNullOrBlank()) {
                            Text(
                                text = qrServerError,
                                color = SetDanger,
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = "确认键重试",
                            color = SetCyan,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            if (qrBitmap != null && pairingState.first.isNotBlank()) {
                val formatted = pairingState.first.chunked(3).joinToString(" ")
                Text(
                    text = "配对码 $formatted",
                    color = SetCyan,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                if (pairingState.second > 0L) {
                    Text(
                        text = "${pairingState.second} 秒后刷新",
                        color = SetTextMuted,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                Text(
                    text = if (qrBitmap != null) "配对码生成中…" else "服务就绪后显示二维码与配对码",
                    color = SetTextMuted,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            PandaPillButton(
                label = "手动输入订阅源",
                highlighted = true,
                modifier = Modifier.fillMaxWidth().focusRequester(manualButtonFocus)
                    .onFocusChanged { if (it.isFocused) onRecordFocus(manualButtonFocus) },
                onClick = {
                    restoreTarget = manualButtonFocus
                    inlineError = null
                    showManualAdd = true
                }
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "手机填写，电视自动接收；扫码与手动输入都新增订阅源，不覆盖已有源。",
                color = SetTextMuted,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center
            )
        }

        // ---- 右：订阅资料（标签在框前，EPG 框紧贴 M3U 框下方对齐） ----
        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
            val labelWidth = 104.dp
            val trailingWidth = 238.dp
            // M3U 行：订阅名标签 + 脱敏地址框 + 自动更新开关与可填小时数
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                var nameFocused by remember { mutableStateOf(false) }
                val nameInteraction = remember { MutableInteractionSource() }
                val nameHovered by nameInteraction.collectIsHoveredAsState()
                Box(
                    modifier = Modifier
                        .width(labelWidth)
                        .height(46.dp)
                        .setSurface(nameFocused, nameHovered, 12)
                        .focusRequester(nameLabelFocus)
                        .upToCategoryChip(categoryChipRequester)
                        .onFocusChanged {
                            nameFocused = it.isFocused
                            if (it.isFocused) onRecordFocus(nameLabelFocus)
                        }
                        .hoverable(nameInteraction)
                        .clickable(interactionSource = nameInteraction, indication = null) {
                            val cur = selected
                            if (cur == null) {
                                restoreTarget = manualButtonFocus
                                showManualAdd = true
                            } else {
                                restoreTarget = nameLabelFocus
                                keyboardRequest = KeyboardRequest(
                                    label = "订阅名称",
                                    initialValue = cur.name,
                                    placeholder = "如：我的直播源",
                                    kind = TvKeyboardKind.TEXT
                                ) { value ->
                                    val newName = value.trim()
                                    if (newName.isBlank()) {
                                        inlineError = "订阅名称不能为空"
                                    } else {
                                        inlineError = null
                                        onSaveSource(cur.copy(name = newName), false)
                                    }
                                }
                            }
                        }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = selected?.name?.ifBlank { "未命名订阅" } ?: "订阅名称",
                        color = SetTextMain,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                MaskedUrlBox(
                    maskedText = selected?.let { maskUrlForDisplay(it.url) } ?: "",
                    placeholder = "尚未添加订阅源",
                    modifier = Modifier.weight(1f).focusRequester(m3uBoxFocus)
                        .upToCategoryChip(categoryChipRequester)
                        .onFocusChanged { if (it.isFocused) onRecordFocus(m3uBoxFocus) },
                    onClick = {
                        val cur = selected
                        if (cur == null) {
                            restoreTarget = manualButtonFocus
                            showManualAdd = true
                        } else {
                            restoreTarget = m3uBoxFocus
                            keyboardRequest = KeyboardRequest(
                                label = "订阅地址（留空保持不变）",
                                initialValue = "",
                                placeholder = maskUrlForDisplay(cur.url),
                                kind = TvKeyboardKind.URL
                            ) { value ->
                                val newUrl = value.trim()
                                if (newUrl.isNotEmpty()) {
                                    val error = validateHttpUrl(newUrl, "订阅地址")
                                    val duplicate = sources.firstOrNull {
                                        it.id != cur.id &&
                                            normalizeUrlForDuplicate(it.url) ==
                                            normalizeUrlForDuplicate(newUrl)
                                    }
                                    when {
                                        error != null -> inlineError = error
                                        duplicate != null ->
                                            inlineError = "该地址与已有订阅「${duplicate.name}」重复"
                                        else -> {
                                            inlineError = null
                                            onSaveSource(cur.copy(url = newUrl), true)
                                        }
                                    }
                                }
                            }
                        }
                    }
                )
                // 自动更新开关 + 可填小时数（紧跟 M3U 框后）
                Row(
                    modifier = Modifier.width(trailingWidth),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val autoChecked = selected?.autoUpdate ?: globalAutoUpdate
                    var switchFocused by remember { mutableStateOf(false) }
                    val switchInteraction = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .border(
                                if (switchFocused) 1.5.dp else 1.dp,
                                if (switchFocused) SetCyan else Color.Transparent,
                                RoundedCornerShape(12.dp)
                            )
                            .upToCategoryChip(categoryChipRequester)
                            .onFocusChanged { switchFocused = it.isFocused }
                            .hoverable(switchInteraction)
                            .clickable(interactionSource = switchInteraction, indication = null) {
                                val cur = selected
                                if (cur != null) {
                                    onSaveSource(cur.copy(autoUpdate = !cur.autoUpdate), false)
                                } else {
                                    onToggleGlobalAutoUpdate()
                                }
                            }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(text = "自动更新", color = SetTextSub, fontSize = 14.sp, maxLines = 1)
                        SetToggleSwitch(checked = autoChecked)
                    }
                    val hoursValue = selected?.intervalHours ?: globalIntervalHours
                    var hoursText by remember(selected?.id, hoursValue) {
                        mutableStateOf(hoursValue.toString())
                    }
                    Text(text = "每", color = SetTextSub, fontSize = 14.sp, maxLines = 1)
                    TvTextInputField(
                        value = hoursText,
                        onValueChange = { input ->
                            hoursText = input.filter { it.isDigit() }.take(3)
                        },
                        label = "间隔",
                        modifier = Modifier.width(60.dp)
                            .upToCategoryChip(categoryChipRequester),
                        placeholder = "6",
                        kind = TvKeyboardKind.NUMBER,
                        crossScreenEnabled = false,
                        onDone = {
                            val parsed = hoursText.toIntOrNull()
                            if (parsed == null || parsed !in 1..720) {
                                inlineError = "自动更新间隔需填写 1–720 小时"
                                hoursText = hoursValue.toString()
                            } else {
                                inlineError = null
                                val cur = selected
                                if (cur != null) {
                                    if (parsed != cur.intervalHours) {
                                        onSaveSource(cur.copy(intervalHours = parsed), false)
                                    }
                                } else if (parsed != globalIntervalHours) {
                                    onSetGlobalInterval(parsed)
                                }
                            }
                        }
                    )
                    Text(text = "小时", color = SetTextSub, fontSize = 14.sp, maxLines = 1)
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            // EPG 行：标签在框前，框与 M3U 框左边缘对齐、宽度一致
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier.width(labelWidth).height(46.dp).padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = "节目单 EPG",
                        color = SetTextSub,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
                val epgRaw = selected?.epgUrl?.ifBlank { globalEpgUrl } ?: globalEpgUrl
                MaskedUrlBox(
                    maskedText = maskUrlForDisplay(epgRaw),
                    placeholder = "未设置（可选）",
                    modifier = Modifier.weight(1f).focusRequester(epgBoxFocus)
                        .onFocusChanged { if (it.isFocused) onRecordFocus(epgBoxFocus) },
                    onClick = {
                        restoreTarget = epgBoxFocus
                        val cur = selected
                        keyboardRequest = KeyboardRequest(
                            label = if (cur != null) "节目单 EPG 地址（留空保持不变）" else "节目单 EPG 地址",
                            initialValue = "",
                            placeholder = maskUrlForDisplay(epgRaw).ifBlank { "https://…" },
                            kind = TvKeyboardKind.URL
                        ) { value ->
                            val newEpg = value.trim()
                            if (newEpg.isNotEmpty()) {
                                val error = validateHttpUrl(newEpg, "EPG 地址")
                                if (error != null) {
                                    inlineError = error
                                } else {
                                    inlineError = null
                                    if (cur != null) {
                                        onSaveSource(cur.copy(epgUrl = newEpg), true)
                                    } else {
                                        onSaveGlobalEpg(newEpg)
                                    }
                                }
                            }
                        }
                    }
                )
                Spacer(modifier = Modifier.width(trailingWidth))
            }
            if (!inlineError.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = inlineError.orEmpty(),
                    color = SetDanger,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(start = labelWidth + 12.dp)
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
            // 订阅名胶囊行：最后固定“＋ 添加订阅源”，源多时横向滚动
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(end = 8.dp)
            ) {
                items(sources, key = { it.id }) { entry ->
                    val pillFocus = sourcePillFocus.getOrPut(entry.id) {
                        FocusRequester()
                    }
                    PandaPillButton(
                        label = entry.name.ifBlank { "未命名订阅" },
                        highlighted = entry.id == selected?.id,
                        modifier = (if (entry.enabled) Modifier
                        else Modifier.graphicsLayer(alpha = 0.45f))
                            .focusRequester(pillFocus),
                        onClick = {
                            inlineError = null
                            onSelectSource(entry.id)
                        },
                        onLongClick = {
                            restoreTarget = pillFocus
                            onSelectSource(entry.id)
                            capsuleMenuSource = entry
                        }
                    )
                }
                item {
                    PandaPillButton(
                        label = "＋ 添加订阅源",
                        highlighted = false,
                        onClick = {
                            restoreTarget = manualButtonFocus
                            inlineError = null
                            showManualAdd = true
                        }
                    )
                }
            }
            if (sources.any { !it.enabled }) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "已停用的订阅源只撤下其线路，配置、收藏与历史保留。",
                    color = SetTextMuted,
                    fontSize = 13.sp
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            // 动作行：立即更新 / 查看内容 / 编辑 / 停用
            if (selected != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PandaPillButton(
                        label = "立即更新",
                        highlighted = true,
                        onClick = { onRefreshSource(selected.id) }
                    )
                    PandaPillButton(
                        label = "查看内容",
                        highlighted = false,
                        onClick = { onViewChannels(selected.id) }
                    )
                    PandaPillButton(
                        label = "编辑",
                        highlighted = false,
                        modifier = Modifier.focusRequester(editButtonFocus)
                            .onFocusChanged { if (it.isFocused) onRecordFocus(editButtonFocus) },
                        onClick = {
                            restoreTarget = editButtonFocus
                            editSource = selected
                        }
                    )
                    PandaPillButton(
                        label = if (selected.enabled) "停用" else "启用",
                        highlighted = false,
                        onClick = { onToggleSource(selected.id) }
                    )
                }
            } else {
                Text(
                    text = "还没有订阅源：左侧扫码，或点“手动输入订阅源”在电视上直接填写。",
                    color = SetTextSub,
                    fontSize = 15.sp
                )
            }
            if (showTrustedDevices) {
                Spacer(modifier = Modifier.height(8.dp))
                SetSectionLabel("可信同步设备")
                if (trustedDevices.isEmpty()) {
                    Text(
                        text = "暂无可信设备。手机首次扫码同步需在电视上确认，确认后记为可信；" +
                            "局域网同步只应在可信家庭网络使用，不要端口转发到公网。",
                        color = SetTextMuted,
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        trustedDevices.forEach { device ->
                            val lastText = if (device.lastSeen > 0L) {
                                java.text.SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                                    .format(java.util.Date(device.lastSeen))
                            } else "未知"
                            SetActionRow(
                                title = device.deviceName.ifBlank { "手机" },
                                rightText = "上次同步 $lastText · 点击撤销信任",
                                isDanger = true,
                                onClick = {
                                    if (onRevokeTrustedDevice(device.deviceId)) {
                                        Toast.makeText(
                                            context,
                                            "已撤销该设备信任",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    // ---- 弹窗层（Back 由 Dialog/键盘组件逐级处理） ----
    if (showManualAdd) {
        SourceFormDialog(
            title = "手动输入订阅源",
            isEdit = false,
            initialName = "",
            maskedUrl = "",
            maskedEpg = "",
            initialAutoUpdate = true,
            initialIntervalHours = 6,
            initialEnabled = true,
            lastUpdateText = "",
            onDismiss = { showManualAdd = false },
            onDelete = null,
            onSave = { name, url, epg, autoUpdate, hours, _, _ ->
                showManualAdd = false
                handleAdd(
                    PendingSourceAdd(
                        name = name,
                        url = url.orEmpty(),
                        epgUrl = epg.orEmpty(),
                        autoUpdate = autoUpdate,
                        intervalHours = hours
                    )
                )
                null
            }
        )
    }
    editSource?.let { editing ->
        SourceFormDialog(
            title = "编辑订阅源",
            isEdit = true,
            initialName = editing.name,
            maskedUrl = maskUrlForDisplay(editing.url),
            maskedEpg = maskUrlForDisplay(editing.epgUrl),
            initialAutoUpdate = editing.autoUpdate,
            initialIntervalHours = editing.intervalHours,
            initialEnabled = editing.enabled,
            lastUpdateText = editing.lastUpdateText,
            onDismiss = { editSource = null },
            onDelete = {
                editSource = null
                deleteConfirmSource = editing
            },
            onSave = { name, url, epg, autoUpdate, hours, enabled, test ->
                val duplicate = if (url != null) {
                    sources.firstOrNull {
                        it.id != editing.id &&
                            normalizeUrlForDuplicate(it.url) == normalizeUrlForDuplicate(url)
                    }
                } else null
                if (duplicate != null) {
                    "该地址与已有订阅「${duplicate.name}」重复"
                } else {
                    editSource = null
                    onSaveSource(
                        editing.copy(
                            name = name.ifBlank { editing.name },
                            url = url ?: editing.url,
                            epgUrl = epg ?: editing.epgUrl,
                            autoUpdate = autoUpdate,
                            intervalHours = hours,
                            enabled = enabled
                        ),
                        test
                    )
                    null
                }
            }
        )
    }
    capsuleMenuSource?.let { entry ->
        CapsuleMenuDialog(
            entry = entry,
            onDismiss = { capsuleMenuSource = null },
            onEdit = {
                capsuleMenuSource = null
                restoreTarget = editButtonFocus
                editSource = entry
            },
            onToggleEnabled = {
                capsuleMenuSource = null
                onToggleSource(entry.id)
            },
            onMove = { delta ->
                capsuleMenuSource = null
                onMoveSource(entry.id, delta)
            },
            onDelete = {
                capsuleMenuSource = null
                deleteConfirmSource = entry
            }
        )
    }
    deleteConfirmSource?.let { entry ->
        SetConfirmDialog(
            title = "删除订阅源",
            message = "确定删除「${entry.name.ifBlank { "未命名订阅" }}」？" +
                "删除后该源提供的线路将撤下，收藏与历史保留。",
            confirmLabel = "删除",
            onCancel = { deleteConfirmSource = null },
            onConfirm = {
                deleteConfirmSource = null
                onDeleteSource(entry.id)
            }
        )
    }
    duplicatePending?.let { (pending, existing) ->
        DuplicateSourceDialog(
            existingName = existing.name.ifBlank { "未命名订阅" },
            onCancel = { duplicatePending = null },
            onUpdateExisting = {
                duplicatePending = null
                onSaveSource(
                    existing.copy(
                        name = pending.name.ifBlank { existing.name },
                        epgUrl = pending.epgUrl.ifBlank { existing.epgUrl },
                        autoUpdate = pending.autoUpdate,
                        intervalHours = pending.intervalHours
                    ),
                    true
                )
            },
            onAddAnyway = {
                duplicatePending = null
                onAddSource(
                    pending.name, pending.url, pending.epgUrl,
                    pending.autoUpdate, pending.intervalHours
                )
            }
        )
    }
    val qrEnlargedBmp = qrBitmap
    if (qrEnlarged && qrEnlargedBmp != null) {
        val closeFocus = remember { FocusRequester() }
        Dialog(onDismissRequest = { qrEnlarged = false }) {
            TvDialogInitialFocus(closeFocus)
            Column(
                modifier = Modifier
                    .tvDialogFocusTrap()
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFF1A2130))
                    .padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier.size(420.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White)
                ) {
                    Image(
                        bitmap = qrEnlargedBmp.asImageBitmap(),
                        contentDescription = "扫码添加订阅二维码（放大）",
                        modifier = Modifier.fillMaxSize().padding(18.dp)
                    )
                }
                if (pairingState.first.isNotBlank()) {
                    Text(
                        text = "配对码 ${pairingState.first.chunked(3).joinToString(" ")}",
                        color = SetCyan,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                PandaPillButton(
                    label = "关闭",
                    highlighted = true,
                    modifier = Modifier.focusRequester(closeFocus),
                    onClick = { qrEnlarged = false }
                )
            }
        }
    }
    keyboardRequest?.let { request ->
        TvKeyboardOverlay(
            initialValue = request.initialValue,
            label = request.label,
            isPassword = request.isPassword,
            kind = request.kind,
            crossScreenEnabled = request.crossScreenEnabled,
            onConfirm = { value ->
                keyboardRequest = null
                request.onConfirm(value)
            },
            onDismiss = { keyboardRequest = null }
        )
    }
}

/** 脱敏地址框：只显示脱敏形式，确认键打开内置键盘改地址（留空保持不变）。 */
@Composable
private fun MaskedUrlBox(
    maskedText: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = modifier
            .height(46.dp)
            .setSurface(focused, hovered, 12)
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            text = maskedText.ifBlank { placeholder },
            color = if (maskedText.isBlank()) SetTextMuted else SetTextMain,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 订阅源表单（手动新增 / 编辑共用）。全部字段走内置键盘 TvTextInputField；
 * 编辑时地址/EPG 只以脱敏形式作占位，留空保持不变，完整地址永不上屏。
 * onSave 返回错误文案时表单保持打开并可见报错；返回 null 表示已接受并关闭。
 */
@Composable
private fun SourceFormDialog(
    title: String,
    isEdit: Boolean,
    initialName: String,
    maskedUrl: String,
    maskedEpg: String,
    initialAutoUpdate: Boolean,
    initialIntervalHours: Int,
    initialEnabled: Boolean,
    lastUpdateText: String,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (
        name: String,
        url: String?,
        epgUrl: String?,
        autoUpdate: Boolean,
        intervalHours: Int,
        enabled: Boolean,
        testAfterSave: Boolean
    ) -> String?
) {
    var name by remember { mutableStateOf(initialName) }
    var urlInput by remember { mutableStateOf("") }
    var epgInput by remember { mutableStateOf("") }
    var epgCleared by remember { mutableStateOf(false) }
    var autoUpdate by remember { mutableStateOf(initialAutoUpdate) }
    var hoursText by remember { mutableStateOf(initialIntervalHours.toString()) }
    var enabled by remember { mutableStateOf(initialEnabled) }
    var error by remember { mutableStateOf<String?>(null) }
    val firstFieldFocus = remember { FocusRequester() }

    fun submit(testAfterSave: Boolean) {
        val urlValue = urlInput.trim()
        val epgValue = epgInput.trim()
        val hours = hoursText.toIntOrNull()
        error = when {
            !isEdit && urlValue.isEmpty() -> "订阅地址不能为空"
            urlValue.isNotEmpty() -> validateHttpUrl(urlValue, "订阅地址")
            epgValue.isNotEmpty() -> validateHttpUrl(epgValue, "EPG 地址")
            hours == null || hours !in 1..720 -> "自动更新间隔需填写 1–720 小时"
            else -> null
        }
        if (error != null) return
        val saveError = onSave(
            name.trim(),
            if (urlValue.isEmpty()) null else urlValue,
            when {
                epgCleared && epgValue.isEmpty() -> ""
                epgValue.isEmpty() -> null
                else -> epgValue
            },
            autoUpdate,
            hours ?: 6,
            enabled,
            testAfterSave
        )
        if (saveError != null) error = saveError
    }

    Dialog(onDismissRequest = onDismiss) {
        TvDialogInitialFocus(firstFieldFocus)
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xFF1A2130),
            modifier = Modifier.width(620.dp).tvDialogFocusTrap()
        ) {
            Column(
                modifier = Modifier.padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(text = title, color = SetTextMain, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                if (isEdit && lastUpdateText.isNotBlank()) {
                    Text(
                        text = "上次更新 $lastUpdateText",
                        color = SetTextMuted,
                        fontSize = 13.sp
                    )
                }
                TvTextInputField(
                    value = name,
                    onValueChange = { name = it },
                    label = "订阅名称",
                    modifier = Modifier.fillMaxWidth().focusRequester(firstFieldFocus),
                    placeholder = "可选，如：我的直播源",
                    kind = TvKeyboardKind.TEXT
                )
                TvTextInputField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = "订阅地址",
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = if (isEdit) "$maskedUrl（留空保持不变）" else "https://…",
                    kind = TvKeyboardKind.URL
                )
                if (urlInput.isNotBlank()) {
                    val parsed = tvParseSmartPaste(urlInput.trim())
                    Text(
                        text = if (parsed != null) {
                            "粘贴预览：" + tvSmartPastePreview(parsed)
                        } else {
                            "粘贴预览：未能解析为完整链接，请检查格式"
                        },
                        color = SetTextMuted, fontSize = 13.sp
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TvTextInputField(
                        value = epgInput,
                        onValueChange = {
                            epgInput = it
                            if (it.isNotBlank()) epgCleared = false
                        },
                        label = "节目单 EPG",
                        modifier = Modifier.weight(1f),
                        placeholder = when {
                            epgCleared -> "已清除，保存后生效"
                            isEdit && maskedEpg.isNotBlank() -> "$maskedEpg（留空保持不变）"
                            else -> "可选 https://…"
                        },
                        kind = TvKeyboardKind.URL
                    )
                    if (isEdit && maskedEpg.isNotBlank() && !epgCleared) {
                        PandaPillButton(
                            label = "清除 EPG",
                            highlighted = false,
                            onClick = {
                                epgCleared = true
                                epgInput = ""
                            }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    var switchFocused by remember { mutableStateOf(false) }
                    val switchInteraction = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .border(
                                if (switchFocused) 1.5.dp else 1.dp,
                                if (switchFocused) SetCyan else Color.Transparent,
                                RoundedCornerShape(12.dp)
                            )
                            .onFocusChanged { switchFocused = it.isFocused }
                            .hoverable(switchInteraction)
                            .clickable(interactionSource = switchInteraction, indication = null) {
                                autoUpdate = !autoUpdate
                            }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(text = "自动更新", color = SetTextSub, fontSize = 15.sp)
                        SetToggleSwitch(checked = autoUpdate)
                    }
                    TvTextInputField(
                        value = hoursText,
                        onValueChange = { input -> hoursText = input.filter { it.isDigit() }.take(3) },
                        label = "间隔",
                        modifier = Modifier.width(92.dp),
                        placeholder = "6",
                        kind = TvKeyboardKind.NUMBER,
                        crossScreenEnabled = false
                    )
                    Text(text = "小时", color = SetTextSub, fontSize = 15.sp)
                    if (isEdit) {
                        Spacer(modifier = Modifier.weight(1f))
                        var enabledFocused by remember { mutableStateOf(false) }
                        val enabledInteraction = remember { MutableInteractionSource() }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .border(
                                    if (enabledFocused) 1.5.dp else 1.dp,
                                    if (enabledFocused) SetCyan else Color.Transparent,
                                    RoundedCornerShape(12.dp)
                                )
                                .onFocusChanged { enabledFocused = it.isFocused }
                                .hoverable(enabledInteraction)
                                .clickable(interactionSource = enabledInteraction, indication = null) {
                                    enabled = !enabled
                                }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = if (enabled) "已启用" else "已停用",
                                color = SetTextSub,
                                fontSize = 15.sp
                            )
                            SetToggleSwitch(checked = enabled)
                        }
                    }
                }
                if (!error.isNullOrBlank()) {
                    Text(text = error.orEmpty(), color = SetDanger, fontSize = 14.sp)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onDelete != null) {
                        PandaPillButton(
                            label = "删除",
                            highlighted = false,
                            isDanger = true,
                            onClick = onDelete
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    PandaPillButton(label = "取消", highlighted = false, onClick = onDismiss)
                    Spacer(modifier = Modifier.width(12.dp))
                    PandaPillButton(
                        label = "保存",
                        highlighted = false,
                        onClick = { submit(testAfterSave = false) }
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    PandaPillButton(
                        label = "保存并测试",
                        highlighted = true,
                        onClick = { submit(testAfterSave = true) }
                    )
                }
            }
        }
    }
}

/** 长按订阅胶囊菜单：编辑 / 启用停用 / 调序 / 删除。 */
@Composable
private fun CapsuleMenuDialog(
    entry: PandaSourceEntry,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onToggleEnabled: () -> Unit,
    onMove: (Int) -> Unit,
    onDelete: () -> Unit
) {
    val firstFocus = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss) {
        TvDialogInitialFocus(firstFocus)
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xFF1A2130),
            modifier = Modifier.width(420.dp).tvDialogFocusTrap()
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = entry.name.ifBlank { "未命名订阅" },
                    color = SetTextMain,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                PandaPillButton(
                    label = "编辑",
                    highlighted = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(firstFocus),
                    onClick = onEdit
                )
                PandaPillButton(
                    label = if (entry.enabled) "停用" else "启用",
                    highlighted = false,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onToggleEnabled
                )
                PandaPillButton(
                    label = "上移（线路更优先）",
                    highlighted = false,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onMove(-1) }
                )
                PandaPillButton(
                    label = "下移",
                    highlighted = false,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onMove(1) }
                )
                PandaPillButton(
                    label = "删除",
                    highlighted = false,
                    isDanger = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onDelete
                )
                PandaPillButton(
                    label = "取消",
                    highlighted = false,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onDismiss
                )
            }
        }
    }
}

/** 重复地址弹窗：更新已有 / 仍然新增，禁止悄悄覆盖。 */
@Composable
private fun DuplicateSourceDialog(
    existingName: String,
    onCancel: () -> Unit,
    onUpdateExisting: () -> Unit,
    onAddAnyway: () -> Unit
) {
    val cancelFocus = remember { FocusRequester() }
    Dialog(onDismissRequest = onCancel) {
        TvDialogInitialFocus(cancelFocus)
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xFF1A2130),
            modifier = Modifier.width(520.dp).tvDialogFocusTrap()
        ) {
            Column(modifier = Modifier.padding(28.dp)) {
                Text(
                    text = "订阅地址已存在",
                    color = SetTextMain,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "该地址与已有订阅「$existingName」相同。" +
                        "更新已有订阅会保留其收藏与历史；仍然新增会创建第二个订阅源。",
                    color = SetTextSub,
                    fontSize = 15.sp,
                    lineHeight = 22.sp
                )
                Spacer(modifier = Modifier.height(24.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    PandaPillButton(
                        label = "取消",
                        highlighted = false,
                        modifier = Modifier.focusRequester(cancelFocus),
                        onClick = onCancel
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    PandaPillButton(
                        label = "仍然新增",
                        highlighted = false,
                        onClick = onAddAnyway
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    PandaPillButton(
                        label = "更新已有",
                        highlighted = true,
                        onClick = onUpdateExisting
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 影视库与网盘（挂载管理，v18 修正信息架构）
// 先列已有挂载（状态/上次扫描在行内，焦点行操作对齐其正下方，OK 进详情：
// 状态/上次扫描/打码地址 + 重新扫描/编辑/停用，删除单独危险操作+确认）；
// 「新增挂载」才进类型选择网格（扫码居中突出 + 八类型四列对齐定版布局）。
// 类型卡片上的已保存计数只是辅助信息，绝不是已有挂载的唯一入口。
// 无已有挂载时直接显示新增网格（扫码默认焦点）。
// ---------------------------------------------------------------------------

private data class MountTypeTile(val key: String, val label: String, val glyph: String)

private val MountTypeRows: List<List<MountTypeTile>> = listOf(
    listOf(
        MountTypeTile("webdav", "WebDAV", "W"),
        MountTypeTile("emby", "Emby", "E"),
        MountTypeTile("fnos", "飞牛影视", "飞"),
        MountTypeTile("local", "本地影片", "本")
    ),
    listOf(
        MountTypeTile("jellyfin", "Jellyfin", "J"),
        MountTypeTile("ugreen", "绿联云", "绿"),
        MountTypeTile("zspace", "极空间影视", "极"),
        MountTypeTile("smb", "SMB", "S")
    )
)

@Composable
private fun MountsContent(
    mountEntries: List<PandaMountEntry>,
    onOpenMountType: (String) -> Unit,
    onOpenMountScan: () -> Unit,
    onOpenMountManagerFallback: () -> Unit,
    onRescanMount: (String) -> Unit,
    onEditMount: (String) -> Unit,
    onToggleMount: (String) -> Unit,
    onDeleteMount: (String) -> Unit,
    onMountsChanged: () -> Unit = {},
    onDiagnoseMount: (String) -> Unit = {},
    initialFocusRequester: FocusRequester,
    backTick: Int,
    onDialogOpenChanged: (Boolean) -> Unit,
    onRecordFocus: (FocusRequester) -> Unit = {},
    categoryChipRequester: FocusRequester? = null
) {
    var selectedMountId by remember { mutableStateOf<String?>(null) }
    var detailMountId by remember { mutableStateOf<String?>(null) }
    var showAddGrid by remember { mutableStateOf(mountEntries.isEmpty()) }
    var deleteConfirmMount by remember { mutableStateOf<PandaMountEntry?>(null) }
    val mountsContext = androidx.compose.ui.platform.LocalContext.current
    var localReselectId by remember { mutableStateOf<String?>(null) }
    var localRenameEntry by remember { mutableStateOf<PandaMountEntry?>(null) }
    var localActionError by remember { mutableStateOf("") }
    var rescanNotice by remember { mutableStateOf("") }
    // 本地挂载重新选择目录（设置页硬拦截表单编辑，防毁 SAF URI）。
    val localDirLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        val targetId = localReselectId
        localReselectId = null
        if (uri != null && targetId != null) {
            val granted = runCatching {
                mountsContext.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                mountsContext.contentResolver.persistedUriPermissions.any {
                    it.uri == uri && it.isReadPermission
                }
            }.getOrDefault(false)
            val latest = TvMountStore.load(mountsContext)
            val duplicate = latest.firstOrNull {
                it.type == TvMountType.LOCAL &&
                    it.serverUrl == uri.toString() && it.id != targetId
            }
            when {
                !granted ->
                    localActionError = "目录授权未生效，未保存；请重新选择目录"
                duplicate != null ->
                    localActionError = "该本地目录已挂载，未重复添加"
                else -> {
                    val next = latest.map {
                        if (it.id == targetId) {
                            it.copy(serverUrl = uri.toString(), path = "")
                        } else it
                    }
                    if (TvMountStore.save(mountsContext, next)) {
                        localActionError = ""
                        onMountsChanged()
                        onRescanMount(targetId)
                    } else {
                        localActionError = TvMountStore.lastSaveError
                            ?: "挂载保存失败，旧记录已保留"
                    }
                }
            }
        }
    }
    fun openDiagnostics(entry: PandaMountEntry) {
        // 诊断页由主屏整屏展示（独立内容块），本页只发挂载 id。
        onDiagnoseMount(entry.id)
    }
    val scanFocus = remember { FocusRequester() }
    val addButtonFocus = remember { FocusRequester() }
    val detailBackFocus = remember { FocusRequester() }
    val detailEntry = mountEntries.firstOrNull { it.id == detailMountId }
    var hadMounts by remember { mutableStateOf(mountEntries.isNotEmpty()) }
    LaunchedEffect(mountEntries.isEmpty()) {
        if (mountEntries.isNotEmpty()) {
            hadMounts = true
        } else if (hadMounts) {
            detailMountId = null
            showAddGrid = true
        }
    }

    // 子层打开时主屏 Back 先关子层（删除确认 > 详情 > 新增网格），不退页。
    val subLayerOpen = deleteConfirmMount != null || detailEntry != null ||
        localRenameEntry != null ||
        (showAddGrid && mountEntries.isNotEmpty())
    LaunchedEffect(subLayerOpen) { onDialogOpenChanged(subLayerOpen) }
    val initialBackTick = remember { backTick }
    LaunchedEffect(backTick) {
        if (backTick > initialBackTick) {
            when {
                localRenameEntry != null -> localRenameEntry = null
                deleteConfirmMount != null -> deleteConfirmMount = null
                detailMountId != null -> detailMountId = null
                showAddGrid && mountEntries.isNotEmpty() -> showAddGrid = false
            }
        }
    }
    // 进详情/新增网格时焦点落该层首控件；回列表落「新增挂载」。
    var wasAddGrid by remember { mutableStateOf(showAddGrid) }
    LaunchedEffect(showAddGrid, detailMountId) {
        when {
            detailMountId != null -> {
                delay(60L)
                tvRequestFocusVerified(detailBackFocus)
            }
            showAddGrid && mountEntries.isNotEmpty() -> {
                delay(60L)
                tvRequestFocusVerified(scanFocus)
            }
            !showAddGrid && wasAddGrid && mountEntries.isNotEmpty() -> {
                delay(60L)
                tvRequestFocusVerified(addButtonFocus)
            }
        }
        wasAddGrid = showAddGrid
    }

    when {
        detailEntry != null -> {
            // ---- 已有挂载详情 ----
            Column(modifier = Modifier.widthIn(max = 840.dp).fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PandaPillButton(
                        label = "← 返回",
                        highlighted = false,
                        modifier = Modifier.focusRequester(detailBackFocus)
                            .upToCategoryChip(categoryChipRequester),
                        onClick = { detailMountId = null }
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Text(
                        text = detailEntry.name.ifBlank { detailEntry.typeLabel },
                        color = SetTextMain,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                val detailRows = listOf(
                    "类型" to detailEntry.typeLabel,
                    "连接状态" to when {
                        detailEntry.typeKey == "smb" -> "未接通：仅协议探测"
                        detailEntry.enabled ->
                            detailEntry.statusText.ifBlank { "已保存挂载" }
                        else -> "已停用"
                    },
                    (if (detailEntry.typeKey == "smb") {
                        "上次探测"
                    } else "上次扫描") to detailEntry.lastScanText
                        .ifBlank {
                            if (detailEntry.typeKey == "smb") {
                                "尚未探测"
                            } else "尚未扫描"
                        },
                    "地址" to detailEntry.maskedAddress
                        .ifBlank { "••••••" }
                )
                detailRows.forEach { (label, value) ->
                    Row(
                        modifier = Modifier.fillMaxWidth().height(42.dp)
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = label,
                            color = SetTextMuted,
                            fontSize = 14.sp,
                            modifier = Modifier.width(110.dp)
                        )
                        Text(
                            text = value,
                            color = SetTextMain,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                if (rescanNotice.isNotBlank()) {
                    Text(
                        text = rescanNotice,
                        color = Color(0xFF67E8F9), fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
                if (localActionError.isNotBlank()) {
                    Text(
                        text = localActionError,
                        color = Color(0xFFFCA5A5), fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PandaPillButton(
                        label = if (detailEntry.typeKey == "smb") {
                            "重新探测"
                        } else "重新扫描",
                        highlighted = true,
                        onClick = { rescanNotice = "正在扫描，完成后此处状态会更新"; onRescanMount(detailEntry.id) }
                    )
                    if (detailEntry.typeKey == "local") {
                        PandaPillButton(
                            label = "重新选择目录",
                            highlighted = false,
                            onClick = {
                                localReselectId = detailEntry.id
                                localDirLauncher.launch(null)
                            }
                        )
                        PandaPillButton(
                            label = "改名",
                            highlighted = false,
                            onClick = { localRenameEntry = detailEntry }
                        )
                    } else {
                        PandaPillButton(
                            label = "编辑",
                            highlighted = false,
                            onClick = { onEditMount(detailEntry.id) }
                        )
                    }
                    PandaPillButton(
                        label = "运行诊断",
                        highlighted = false,
                        onClick = { openDiagnostics(detailEntry) }
                    )
                    PandaPillButton(
                        label = if (detailEntry.enabled) "停用" else "启用",
                        highlighted = false,
                        onClick = { onToggleMount(detailEntry.id) }
                    )
                }
                if (detailEntry.typeKey == "smb") {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "SMB 文件读取未接通：当前仅协议探测，不会扫描出影片。",
                        color = Color(0xFFFBBF24), fontSize = 13.sp
                    )
                }
                Spacer(modifier = Modifier.height(22.dp))
                PandaPillButton(
                    label = "删除挂载",
                    highlighted = false,
                    isDanger = true,
                    onClick = { deleteConfirmMount = detailEntry }
                )
            }
        }
        showAddGrid -> {
            // ---- 新增挂载：扫码居中 + 八类型四列对齐 ----
            Column(modifier = Modifier.fillMaxSize()) {
                if (mountEntries.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PandaPillButton(
                            label = "← 返回",
                            highlighted = false,
                            modifier = Modifier.upToCategoryChip(categoryChipRequester),
                            onClick = { showAddGrid = false }
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Text(
                            text = "新增挂载",
                            color = SetTextMain,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                }
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier.widthIn(max = 840.dp).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            var scanFocused by remember { mutableStateOf(false) }
                            val scanInteraction = remember { MutableInteractionSource() }
                            val scanHovered by scanInteraction.collectIsHoveredAsState()
                            val scanShape = RoundedCornerShape(16.dp)
                            Column(
                                modifier = Modifier
                                    .width(380.dp)
                                    .height(76.dp)
                                    .clip(scanShape)
                                    .background(
                                        when {
                                            scanFocused -> SetCyan.copy(alpha = 0.92f)
                                            scanHovered -> Color.White.copy(alpha = 0.08f)
                                            else -> SetCyan.copy(alpha = 0.10f)
                                        }
                                    )
                                    .border(
                                        width = if (scanFocused) 1.5.dp else 1.dp,
                                        color = if (scanFocused) SetCyan
                                        else SetCyan.copy(alpha = 0.45f),
                                        shape = scanShape
                                    )
                                    .focusRequester(
                                        if (mountEntries.isEmpty()) {
                                            initialFocusRequester
                                        } else scanFocus
                                    )
                                    .upToCategoryChip(categoryChipRequester)
                                    .onFocusChanged {
                                        scanFocused = it.isFocused
                                        if (it.isFocused) {
                                            onRecordFocus(initialFocusRequester)
                                        }
                                    }
                                    .hoverable(scanInteraction)
                                    .clickable(
                                        interactionSource = scanInteraction,
                                        indication = null
                                    ) {
                                        onOpenMountScan()
                                        onOpenMountManagerFallback()
                                    },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = "扫码添加",
                                    color = if (scanFocused) Color(0xFF06222B)
                                    else SetTextMain,
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "手机填写，电视自动接收",
                                    color = if (scanFocused) Color(0xFF06222B)
                                    else SetTextSub,
                                    fontSize = 13.sp
                                )
                            }
                        }
                        MountTypeRows.forEachIndexed { rowIndex, rowTiles ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                rowTiles.forEach { tile ->
                                    val sameType = mountEntries.filter {
                                        it.typeKey == tile.key
                                    }
                                    var tileFocused by remember(tile.key) {
                                        mutableStateOf(false)
                                    }
                                    val tileInteraction = remember(tile.key) {
                                        MutableInteractionSource()
                                    }
                                    val tileHovered by tileInteraction
                                        .collectIsHoveredAsState()
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(92.dp)
                                            .setSurface(tileFocused, tileHovered, 16)
                                            .then(
                                                if (rowIndex == 0) {
                                                    Modifier.upToCategoryChip(
                                                        categoryChipRequester
                                                    )
                                                } else Modifier
                                            )
                                            .onFocusChanged {
                                                tileFocused = it.isFocused
                                            }
                                            .hoverable(tileInteraction)
                                            .clickable(
                                                interactionSource = tileInteraction,
                                                indication = null
                                            ) {
                                                onOpenMountType(tile.key)
                                                onOpenMountManagerFallback()
                                            },
                                        horizontalAlignment =
                                            Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (tileFocused) {
                                                        SetCyan.copy(alpha = 0.92f)
                                                    } else {
                                                        Color.White.copy(alpha = 0.08f)
                                                    }
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = tile.glyph,
                                                color = if (tileFocused) {
                                                    Color(0xFF06222B)
                                                } else SetCyan,
                                                fontSize = 18.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(5.dp))
                                        Text(
                                            text = tile.label,
                                            color = SetTextMain,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1
                                        )
                                        if (tile.key == "smb") {
                                            Text(
                                                text = "未接通：仅探测",
                                                color = Color(0xFFFBBF24),
                                                fontSize = 11.sp,
                                                maxLines = 1
                                            )
                                        } else if (sameType.isNotEmpty()) {
                                            Text(
                                                text = "已保存 ${sameType.size} 个",
                                                color = SetTextMuted,
                                                fontSize = 11.sp,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (mountEntries.isEmpty()) {
                            Text(
                                text = "还没有挂载：扫码添加，或点上方类型在电视上填写。" +
                                    "同一类型可以添加多个。SMB 当前未接通，仅协议探测。",
                                color = SetTextMuted,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }
        }
        else -> {
            // ---- 已有挂载列表（默认页） ----
            Column(modifier = Modifier.fillMaxSize()) {
                SetSectionLabel("已保存挂载（${mountEntries.size}）")
                if (rescanNotice.isNotBlank()) {
                    Text(
                        text = rescanNotice,
                        color = Color(0xFF67E8F9), fontSize = 13.sp
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 12.dp)
                ) {
                    items(mountEntries, key = { it.id }) { entry ->
                        val isSelected = entry.id == selectedMountId
                        Column {
                            var rowFocused by remember(entry.id) {
                                mutableStateOf(false)
                            }
                            val rowInteraction = remember(entry.id) {
                                MutableInteractionSource()
                            }
                            val rowHovered by rowInteraction
                                .collectIsHoveredAsState()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .setSurface(rowFocused, rowHovered, 14)
                                    .then(
                                        if (entry.id == mountEntries.first().id) {
                                            Modifier
                                                .focusRequester(initialFocusRequester)
                                                .upToCategoryChip(
                                                    categoryChipRequester
                                                )
                                        } else Modifier
                                    )
                                    .onFocusChanged {
                                        rowFocused = it.isFocused
                                        if (it.isFocused) {
                                            selectedMountId = entry.id
                                            onRecordFocus(initialFocusRequester)
                                        }
                                    }
                                    .hoverable(rowInteraction)
                                    .clickable(
                                        interactionSource = rowInteraction,
                                        indication = null
                                    ) {
                                        selectedMountId = entry.id
                                        detailMountId = entry.id
                                    }
                                    .padding(horizontal = 18.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = entry.name.ifBlank { entry.typeLabel },
                                    color = if (entry.enabled) SetTextMain
                                    else SetTextMuted,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = listOf(
                                        entry.typeLabel,
                                        if (entry.enabled) {
                                            entry.statusText
                                        } else "已停用",
                                        entry.lastScanText
                                    ).filter { it.isNotBlank() }
                                        .joinToString(" · "),
                                    color = SetTextSub,
                                    fontSize = 13.sp,
                                    maxLines = 1
                                )
                            }
                            if (isSelected) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.padding(start = 18.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    PandaPillButton(
                                        label = if (entry.typeKey == "smb") {
                                            "重新探测"
                                        } else "重新扫描",
                                        highlighted = true,
                                        onClick = { rescanNotice = "正在扫描，完成后此处状态会更新"; onRescanMount(entry.id) }
                                    )
                                    if (entry.typeKey == "local") {
                                        PandaPillButton(
                                            label = "重新选择目录",
                                            highlighted = false,
                                            onClick = {
                                                localReselectId = entry.id
                                                localDirLauncher.launch(null)
                                            }
                                        )
                                        PandaPillButton(
                                            label = "改名",
                                            highlighted = false,
                                            onClick = {
                                                localRenameEntry = entry
                                            }
                                        )
                                    } else {
                                        PandaPillButton(
                                            label = "编辑",
                                            highlighted = false,
                                            onClick = { onEditMount(entry.id) }
                                        )
                                    }
                                    PandaPillButton(
                                        label = "运行诊断",
                                        highlighted = false,
                                        onClick = { openDiagnostics(entry) }
                                    )
                                    PandaPillButton(
                                        label = if (entry.enabled) "停用" else "启用",
                                        highlighted = false,
                                        onClick = { onToggleMount(entry.id) }
                                    )
                                    PandaPillButton(
                                        label = "删除",
                                        highlighted = false,
                                        isDanger = true,
                                        onClick = { deleteConfirmMount = entry }
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                PandaPillButton(
                    label = "＋ 新增挂载",
                    highlighted = true,
                    modifier = Modifier.focusRequester(addButtonFocus),
                    onClick = { showAddGrid = true }
                )
            }
        }
    }

    localRenameEntry?.let { entry ->
        var renameText by remember(entry.id) { mutableStateOf(entry.name) }
        val renameFocus = remember { FocusRequester() }
        TvDialogInitialFocus(renameFocus, entry.id)
        Box(
            modifier = Modifier.fillMaxSize()
                .background(Color(0xE6000000))
                .tvDialogFocusTrap(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF1A2130))
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "本地挂载改名",
                    color = SetTextMain, fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                TvTextInputField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = "名称",
                    placeholder = "本地影片",
                    kind = TvKeyboardKind.TEXT,
                    modifier = Modifier.fillMaxWidth()
                        .focusRequester(renameFocus)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PandaPillButton(
                        label = "取消", highlighted = false,
                        onClick = { localRenameEntry = null }
                    )
                    PandaPillButton(
                        label = "保存名称", highlighted = true,
                        onClick = {
                            val latest = TvMountStore.load(mountsContext)
                            val next = latest.map {
                                if (it.id == entry.id) {
                                    it.copy(name = renameText.trim())
                                } else it
                            }
                            if (TvMountStore.save(mountsContext, next)) {
                                onMountsChanged()
                            } else {
                                localActionError = TvMountStore.lastSaveError
                                    ?: "改名保存失败，旧记录已保留"
                            }
                            localRenameEntry = null
                        }
                    )
                }
            }
        }
    }

    deleteConfirmMount?.let { entry ->
        SetConfirmDialog(
            title = "删除挂载",
            message = "确定删除「${entry.name.ifBlank { entry.typeLabel }}」？" +
                "该挂载的影片将从影视库撤下，观看历史保留。",
            confirmLabel = "删除",
            onCancel = { deleteConfirmMount = null },
            onConfirm = {
                deleteConfirmMount = null
                if (detailMountId == entry.id) detailMountId = null
                onDeleteMount(entry.id)
            }
        )
    }
}

// ---------------------------------------------------------------------------
// 频道管理（查看内容）：搜索 / 隐藏恢复 / 改名 / 分组 / 置顶 / 合并拆分 / 锁定线路
// 本地副本即时反映操作并回调主屏持久化用户覆盖；数据由协调者经
// PandaSettingsState.channelEntries 填充、onRequestChannelData 触发加载。
// ---------------------------------------------------------------------------

@Composable
private fun ChannelManagerScreen(
    entries: List<PandaChannelEntry>,
    onBack: () -> Unit,
    backTick: Int,
    onChannelRename: (channelId: String, newName: String) -> Unit,
    onChannelSetGroup: (channelId: String, group: String) -> Unit,
    onChannelSetHidden: (channelId: String, hidden: Boolean) -> Unit,
    onChannelSetPinned: (channelId: String, pinned: Boolean) -> Unit,
    onChannelMerge: (channelId: String, targetChannelId: String) -> Unit,
    onChannelSplit: (channelId: String) -> Unit,
    onChannelLockLine: (channelId: String, lineIndex: Int) -> Unit
) {
    var channels by remember(System.identityHashCode(entries), entries.size) {
        mutableStateOf(entries)
    }
    var searchText by remember { mutableStateOf("") }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var mergeSourceId by remember { mutableStateOf<String?>(null) }
    var lockLineTarget by remember { mutableStateOf<PandaChannelEntry?>(null) }
    var keyboardRequest by remember { mutableStateOf<KeyboardRequest?>(null) }
    val backFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60L); tvRequestFocusVerified(backFocus) }

    val initialBackTick = remember { backTick }
    LaunchedEffect(backTick) {
        if (backTick > initialBackTick && keyboardRequest == null) {
            when {
                lockLineTarget != null -> lockLineTarget = null
                mergeSourceId != null -> mergeSourceId = null
                else -> onBack()
            }
        }
    }

    fun updateLocal(id: String, transform: (PandaChannelEntry) -> PandaChannelEntry) {
        channels = channels.map { if (it.id == id) transform(it) else it }
    }

    val visible = channels
        .filter {
            searchText.isBlank() ||
                TvPinyin.matches(it.name, searchText) ||
                TvPinyin.matches(it.group, searchText)
        }
        .sortedWith(compareByDescending<PandaChannelEntry> { it.pinned })

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            PandaPillButton(
                label = "← 返回",
                highlighted = false,
                modifier = Modifier.focusRequester(backFocus),
                onClick = onBack,
                fontSizeSp = 13,
                horizontalPaddingDp = 12,
                verticalPaddingDp = 6
            )
            Text(
                text = "频道管理",
                color = SetTextMain,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
            TvTextInputField(
                value = searchText,
                onValueChange = { searchText = it },
                label = "搜索频道",
                modifier = Modifier.weight(1f),
                placeholder = "频道名或分组",
                kind = TvKeyboardKind.TEXT
            )
        }
        if (mergeSourceId != null) {
            Spacer(modifier = Modifier.height(10.dp))
            val sourceName = channels.firstOrNull { it.id == mergeSourceId }?.name.orEmpty()
            Text(
                text = "把「$sourceName」合并到：点选目标频道（返回取消）",
                color = SetCyan,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        if (visible.isEmpty()) {
            Text(
                text = if (channels.isEmpty()) {
                    "暂无频道数据。订阅更新完成后，点“查看内容”即可在此管理频道；" +
                        "改名、隐藏、分组、置顶等修改只存本机，发布者更新不会冲掉。"
                } else {
                    "没有匹配「$searchText」的频道"
                },
                color = SetTextSub,
                fontSize = 15.sp,
                lineHeight = 23.sp
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 20.dp)
            ) {
                items(visible, key = { it.id }) { entry ->
                    val isSelected = entry.id == selectedId
                    Column {
                        var rowFocused by remember(entry.id) { mutableStateOf(false) }
                        val rowInteraction = remember(entry.id) { MutableInteractionSource() }
                        val rowHovered by rowInteraction.collectIsHoveredAsState()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .setSurface(rowFocused, rowHovered, 14)
                                .onFocusChanged {
                                    rowFocused = it.isFocused
                                    if (it.isFocused) selectedId = entry.id
                                }
                                .hoverable(rowInteraction)
                                .clickable(interactionSource = rowInteraction, indication = null) {
                                    val merging = mergeSourceId
                                    if (merging != null && merging != entry.id) {
                                        val source = channels.firstOrNull { it.id == merging }
                                        if (source != null) {
                                            channels = channels
                                                .filter { it.id != merging }
                                                .map {
                                                    if (it.id == entry.id) {
                                                        it.copy(lines = it.lines + source.lines)
                                                    } else it
                                                }
                                            onChannelMerge(merging, entry.id)
                                        }
                                        mergeSourceId = null
                                        selectedId = entry.id
                                    } else {
                                        selectedId = entry.id
                                    }
                                }
                                .padding(horizontal = 22.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = entry.name,
                                color = if (entry.hidden) SetTextMuted else SetTextMain,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            val badges = buildList {
                                if (entry.pinned) add("置顶")
                                if (entry.hidden) add("已隐藏")
                                if (entry.group.isNotBlank()) add(entry.group)
                                if (entry.lines.size > 1) add("${entry.lines.size} 条线路")
                                if (entry.lockedLineIndex in entry.lines.indices) {
                                    add("锁定 ${entry.lines[entry.lockedLineIndex]}")
                                }
                            }
                            if (badges.isNotEmpty()) {
                                Text(
                                    text = badges.joinToString(" · "),
                                    color = SetTextSub,
                                    fontSize = 14.sp,
                                    maxLines = 1
                                )
                            }
                        }
                        if (isSelected && mergeSourceId == null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            LazyRow(
                                modifier = Modifier.padding(start = 22.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(end = 8.dp)
                            ) {
                                item {
                                    PandaPillButton(
                                        label = if (entry.hidden) "恢复显示" else "隐藏",
                                        highlighted = false,
                                        onClick = {
                                            updateLocal(entry.id) { it.copy(hidden = !it.hidden) }
                                            onChannelSetHidden(entry.id, !entry.hidden)
                                        }
                                    )
                                }
                                item {
                                    PandaPillButton(
                                        label = "改名",
                                        highlighted = false,
                                        onClick = {
                                            keyboardRequest = KeyboardRequest(
                                                label = "频道名称",
                                                initialValue = entry.name,
                                                placeholder = "显示名称",
                                                kind = TvKeyboardKind.TEXT
                                            ) { value ->
                                                val newName = value.trim()
                                                if (newName.isNotBlank()) {
                                                    updateLocal(entry.id) { it.copy(name = newName) }
                                                    onChannelRename(entry.id, newName)
                                                }
                                            }
                                        }
                                    )
                                }
                                item {
                                    PandaPillButton(
                                        label = "分组",
                                        highlighted = false,
                                        onClick = {
                                            keyboardRequest = KeyboardRequest(
                                                label = "频道分组",
                                                initialValue = entry.group,
                                                placeholder = "分组名称，留空为未分组",
                                                kind = TvKeyboardKind.TEXT
                                            ) { value ->
                                                val newGroup = value.trim()
                                                updateLocal(entry.id) { it.copy(group = newGroup) }
                                                onChannelSetGroup(entry.id, newGroup)
                                            }
                                        }
                                    )
                                }
                                item {
                                    PandaPillButton(
                                        label = if (entry.pinned) "取消置顶" else "置顶",
                                        highlighted = entry.pinned,
                                        onClick = {
                                            updateLocal(entry.id) { it.copy(pinned = !it.pinned) }
                                            onChannelSetPinned(entry.id, !entry.pinned)
                                        }
                                    )
                                }
                                item {
                                    PandaPillButton(
                                        label = "合并到…",
                                        highlighted = false,
                                        onClick = { mergeSourceId = entry.id }
                                    )
                                }
                                if (entry.lines.size > 1) {
                                    item {
                                        PandaPillButton(
                                            label = "拆分线路",
                                            highlighted = false,
                                            onClick = {
                                                val splitEntries = entry.lines.mapIndexed { index, line ->
                                                    entry.copy(
                                                        id = "${entry.id}#split$index",
                                                        lines = listOf(line),
                                                        lockedLineIndex = -1
                                                    )
                                                }
                                                channels = channels.flatMap {
                                                    if (it.id == entry.id) splitEntries else listOf(it)
                                                }
                                                selectedId = splitEntries.firstOrNull()?.id
                                                onChannelSplit(entry.id)
                                            }
                                        )
                                    }
                                }
                                if (entry.lines.isNotEmpty()) {
                                    item {
                                        PandaPillButton(
                                            label = "锁定线路",
                                            highlighted = entry.lockedLineIndex >= 0,
                                            onClick = { lockLineTarget = entry }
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

    lockLineTarget?.let { entry ->
        val firstFocus = remember { FocusRequester() }
        Dialog(onDismissRequest = { lockLineTarget = null }) {
            TvDialogInitialFocus(firstFocus)
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xFF1A2130),
                modifier = Modifier.width(440.dp).tvDialogFocusTrap()
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "锁定线路 · ${entry.name}",
                        color = SetTextMain,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    entry.lines.forEachIndexed { index, line ->
                        PandaPillButton(
                            label = line,
                            highlighted = entry.lockedLineIndex == index,
                            modifier = Modifier.fillMaxWidth()
                                .then(if (index == 0) Modifier.focusRequester(firstFocus) else Modifier),
                            onClick = {
                                updateLocal(entry.id) { it.copy(lockedLineIndex = index) }
                                onChannelLockLine(entry.id, index)
                                lockLineTarget = null
                            }
                        )
                    }
                    if (entry.lockedLineIndex >= 0) {
                        PandaPillButton(
                            label = "解除锁定（自动选线）",
                            highlighted = false,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                updateLocal(entry.id) { it.copy(lockedLineIndex = -1) }
                                onChannelLockLine(entry.id, -1)
                                lockLineTarget = null
                            }
                        )
                    }
                    PandaPillButton(
                        label = "取消",
                        highlighted = false,
                        modifier = Modifier.fillMaxWidth()
                            .then(
                                if (entry.lines.isEmpty()) {
                                    Modifier.focusRequester(firstFocus)
                                } else Modifier
                            ),
                        onClick = { lockLineTarget = null }
                    )
                }
            }
        }
    }
    keyboardRequest?.let { request ->
        TvKeyboardOverlay(
            initialValue = request.initialValue,
            label = request.label,
            isPassword = request.isPassword,
            kind = request.kind,
            crossScreenEnabled = request.crossScreenEnabled,
            onConfirm = { value ->
                keyboardRequest = null
                request.onConfirm(value)
            },
            onDismiss = { keyboardRequest = null }
        )
    }
}

// ---------------------------------------------------------------------------
// 保留子页：开源许可 / 第三方声明 / 受保护分组 / 更新确认
// ---------------------------------------------------------------------------

@Composable
private fun TvPandaLongTextScreen(
    title: String,
    content: String,
    onBack: () -> Unit
) {
    val scrollState = rememberScrollState()
    val backFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60L); tvRequestFocusVerified(backFocus) }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PandaPillButton(
                label = "← 返回",
                highlighted = false,
                modifier = Modifier.focusRequester(backFocus),
                onClick = onBack,
                fontSizeSp = 13,
                horizontalPaddingDp = 12,
                verticalPaddingDp = 6
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = title,
                color = SetTextMain,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(18.dp))
        Box(
            modifier = Modifier.fillMaxSize()
                .tvGlassSurface(LocalTvGlassSpec.current, 18, SetSurfaceSolid)
        ) {
            val scrollScope = rememberCoroutineScope()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .focusable()
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown &&
                            (ev.key == Key.DirectionDown || ev.key == Key.DirectionUp)
                        ) {
                            val delta = if (ev.key == Key.DirectionDown) 320 else -320
                            scrollScope.launch {
                                scrollState.animateScrollTo(
                                    (scrollState.value + delta).coerceIn(0, scrollState.maxValue)
                                )
                            }
                            true
                        } else false
                    }
                    .verticalScroll(scrollState)
                    .padding(28.dp)
            ) {
                Text(
                    text = content,
                    color = SetTextMain.copy(alpha = 0.92f),
                    fontSize = 16.sp,
                    lineHeight = 26.sp
                )
            }
        }
    }
}

@Composable
private fun TvProtectedGroupsScreen(
    groups: List<String>,
    selectedGroups: Set<String>,
    onToggleGroup: (String) -> Unit,
    onBack: () -> Unit
) {
    val backFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60L); tvRequestFocusVerified(backFocus) }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PandaPillButton(
                label = "← 返回",
                highlighted = false,
                modifier = Modifier.focusRequester(backFocus),
                onClick = onBack,
                fontSizeSp = 13,
                horizontalPaddingDp = 12,
                verticalPaddingDp = 6
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = "自定义受保护分组",
                color = SetTextMain,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (groups.isEmpty()) {
                item {
                    Text(
                        text = "当前暂无频道分组，导入订阅后可在此勾选需要密码保护的分组",
                        color = SetTextSub,
                        fontSize = 16.sp
                    )
                }
            } else {
                items(groups, key = { it }) { grp ->
                    SetToggleRow(
                        title = grp,
                        checked = selectedGroups.contains(grp),
                        onToggle = { onToggleGroup(grp) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PandaUpdateConfirmDialog(
    latestVersion: String,
    releaseNotes: String,
    assetSizeBytes: Long = 0L,
    assetMissing: Boolean = false,
    onCancel: () -> Unit,
    onDownload: () -> Unit
) {
    val cancelFocus = remember { FocusRequester() }
    Dialog(onDismissRequest = onCancel) {
        TvDialogInitialFocus(cancelFocus)
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xFF1A2130),
            modifier = Modifier.width(480.dp).tvDialogFocusTrap()
        ) {
            Column(modifier = Modifier.padding(28.dp)) {
                Text(
                    text = "发现新版本 $latestVersion",
                    color = SetTextMain,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = when {
                        assetMissing -> "该版本未附带适用于本机的安装包，无法在此更新"
                        assetSizeBytes > 0L -> String.format(
                            Locale.US, "安装包大小 %.1f MB · 覆盖安装保留订阅、挂载与记录",
                            assetSizeBytes / (1024.0 * 1024.0)
                        )
                        else -> "覆盖安装保留订阅、挂载与记录"
                    },
                    color = SetTextSub,
                    fontSize = 14.sp
                )
                if (releaseNotes.isNotBlank()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = releaseNotes.take(260),
                        color = SetTextSub,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(26.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    PandaPillButton(
                        label = "取消",
                        highlighted = false,
                        modifier = Modifier.focusRequester(cancelFocus),
                        onClick = onCancel
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    if (!assetMissing) {
                        PandaPillButton(
                            label = "下载更新",
                            highlighted = true,
                            onClick = onDownload
                        )
                    }
                }
            }
        }
    }
}

private const val OPEN_SOURCE_LICENSE_TEXT = """
Bulusky 开源软件许可与第三方组件声明

本应用基于开源生态构建，包含并遵循以下开源组件及其对应许可证：

1. AndroidX Media3 (ExoPlayer)
   Copyright (C) The Android Open Source Project
   Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0)

2. Jetpack Compose & Material 3
   Copyright (C) The Android Open Source Project
   Licensed under the Apache License, Version 2.0

3. ZXing Core (Zebra Crossing QR Code Generator)
   Copyright (C) ZXing authors
   Licensed under the Apache License, Version 2.0

4. Kotlin Standard Library & Coroutines
   Copyright (C) JetBrains s.r.o.
   Licensed under the Apache License, Version 2.0

5. OkHttp
   Copyright (C) Square, Inc.
   Licensed under the Apache License, Version 2.0

除非适用法律要求或书面同意，按 Apache 2.0 许可证分发的软件均按“原样”提供，不附带任何明示或暗示的担保。
"""

private const val THIRD_PARTY_NOTICE_TEXT = """
Bulusky 是一款跨平台本地与网络媒体播放器，本身不内置、不托管、不分发任何受版权保护的影视内容或直播流。

所有频道列表、EPG 电子节目单及播放链接均由用户通过局域网扫码推送、本地文件或自行配置的第三方订阅地址导入，仅用于测试播放器框架的兼容性与播放能力。

相关内容均由对应第三方服务方提供与运营，与本软件及其开发者无任何合作、维护或利益关联。开发者无法保证第三方片源的可用性、稳定性、清晰度或无广告。在适用法律允许的范围内，本软件及开发者不对第三方片源的内容、广告、外部跳转或由此产生的任何问题与损失承担责任。

请勿轻信任何第三方片源中插播的广告信息，切勿随意点击广告链接、扫码、付款或填写个人敏感信息。
"""

private const val DATA_CREDITS_TEXT = """
数据来源与鸣谢

海报、简介、评分等影视元数据可能来自以下来源（本地 NFO 与挂载服务端数据优先，在线刮削仅补缺）：

1. TMDB（The Movie Database）
   This product uses the TMDB API but is not endorsed or certified by TMDB.
   本产品使用 TMDB API，但未经 TMDB 背书或认证。TMDB 数据与图片归其各自权利方所有，详情见 https://www.themoviedb.org

2. TVmaze
   剧集海报与简介由 TVmaze 提供（https://www.tvmaze.com），数据遵循 CC BY-SA 许可。

3. Kitsu
   动漫海报与简介由 Kitsu 提供（https://kitsu.io）。

在线刮削只发送片名与年份用于匹配，不发送账号、挂载地址或观看记录；受保护内容不参与刮削。刮削结果缓存在本机，可在设置中关闭。
"""

// ---------------------------------------------------------------------------
// 设置主屏：分类横排 + 整屏连续背景。返回分层：弹窗 > 子页 > 分类内容 > 退出。
// onSubPageOpenChanged 语义（v17 扩展）：为 true 表示下一次 Back 由本页逐级
// 消费（关弹窗/退子页/焦点回分类栏），主屏应递增 backRequestTick 而非退回直播；
// 为 false 时 Back 直接退出设置。菜单键隐藏安全触发仍由主屏计数 securityRevealTick。
// ---------------------------------------------------------------------------

@Composable
fun TvPandaSettingsScreen(
    state: PandaSettingsState,
    qrAccessUrl: String,
    sources: List<PandaSourceEntry>,
    onBack: () -> Unit,
    onToggleSource: (String) -> Unit,
    onDeleteSource: (String) -> Unit,
    onRestartLanServer: () -> Unit,
    onChangeFontScale: (Int) -> Unit,
    onToggleStartupSound: () -> Unit,
    onToggleAutoPlayNext: () -> Unit,
    onToggleAutoSkipIntroOutro: () -> Unit,
    onCycleResolution: (Int) -> Unit,
    onCyclePlaybackSpeed: (Int) -> Unit,
    onToggleHdrPassthrough: () -> Unit,
    onToggleAutoFailover: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onRequestTogglePinLock: () -> Unit,
    onRequestChangePin: () -> Unit,
    onToggleCustomGroup: (String) -> Unit,
    pairingCodeProvider: () -> Pair<String, Long> = { "" to 0L },
    securityRevealTick: Int = 0,
    onClearPassword: () -> Unit = {},
    onRefreshEpg: () -> Unit,
    onClearWatchHistory: () -> Unit,
    onClearSearchHistory: () -> Unit,
    onClearCache: () -> Unit,
    onToggleUpdateMirror: () -> Unit,
    onToggleApkPush: () -> Unit = {},
    onToggleSubAutoUpdate: () -> Unit = {},
    onCycleSubInterval: (Int) -> Unit = {},
    onToggleMergeChannels: () -> Unit = {},
    onToggleDeadRoutePrune: () -> Unit = {},
    onClearDeadRoutes: () -> Unit = {},
    onCycleDecodeMode: (Int) -> Unit = {},
    onCycleGlassMode: (Int) -> Unit = {},
    onCycleGlassStrength: (Int) -> Unit = {},
    onToggleHoverPreview: () -> Unit = {},
    onToggleRemoteNumberJump: () -> Unit = {},
    onToggleRemoteWrap: () -> Unit = {},
    onSaveEpgUrl: (String) -> Unit = {},
    onToggleAiEnabled: () -> Unit = {},
    onCycleAiPreset: (Int) -> Unit = {},
    onSaveAiKey: (String) -> Unit = {},
    onOpenMountManager: () -> Unit = {},
    trustedDevicesProvider: () -> List<TrustedSyncDevice> = { emptyList() },
    onRevokeTrustedDevice: (String) -> Boolean = { false },
    securitySessionUnlocked: Boolean = false,
    onToggleSecuritySessionUnlock: () -> Unit = {},
    // 主屏返回键分层信号：子页/弹窗打开时主屏递增此值，本页逐级关闭而非退回直播。
    backRequestTick: Int = 0,
    onSubPageOpenChanged: (Boolean) -> Unit = {},
    // ---- v17 追加回调（全部带默认值，协调者在 TvMainActivity 接线） ----
    // 画质直选："720P"/"1080P"/"2K"/"4K HDR"。接线前本页同时用 onCycleResolution
    // 向旧档位（自动/480P/720P/1080P/4K）靠拢兜底；接线后以直选值为准落盘并
    // applyPlaybackPreferences，2K/4K HDR 只选真实线路/版本，不假升。
    onSelectResolution: (String) -> Unit = {},
    // 播放缓冲直选："低延迟"/"均衡"/"流畅"，协调者落盘并下发播放器缓冲策略。
    onSelectBufferMode: (String) -> Unit = {},
    // 手动/＋新增订阅源（永不覆盖已有源；重复地址已在本页弹窗确认）。
    // name 可为空，协调者自动命名；保存后应刷新 sources 并触发首次更新。
    onAddSource: (
        name: String, url: String, epgUrl: String,
        autoUpdate: Boolean, intervalHours: Int
    ) -> Unit = { _, _, _, _, _ -> },
    // 保存已有订阅源的完整资料（编辑表单/名称/地址/EPG/自动更新/小时数/启停
    // 共用此入口）；testAfterSave=true 时保存后立即测试拉取并反馈结果。
    onSaveSource: (entry: PandaSourceEntry, testAfterSave: Boolean) -> Unit = { _, _ -> },
    // 订阅源调序：delta=-1 上移（线路更优先）、+1 下移，协调者落盘新顺序。
    onMoveSource: (id: String, delta: Int) -> Unit = { _, _ -> },
    // 立即更新单个订阅源（原子刷新：失败保留旧频道与用户覆盖）。
    onRefreshSource: (id: String) -> Unit = {},
    // 无订阅源时全局自动更新间隔直选（小时）；有源时走 onSaveSource。
    onSetSubIntervalHours: (Int) -> Unit = {},
    // 进入频道管理前请求加载该源频道到 PandaSettingsState.channelEntries。
    onRequestChannelData: (sourceId: String) -> Unit = {},
    // 频道用户覆盖（只存本机，发布者更新不得冲掉）。
    onChannelRename: (channelId: String, newName: String) -> Unit = { _, _ -> },
    onChannelSetGroup: (channelId: String, group: String) -> Unit = { _, _ -> },
    onChannelSetHidden: (channelId: String, hidden: Boolean) -> Unit = { _, _ -> },
    onChannelSetPinned: (channelId: String, pinned: Boolean) -> Unit = { _, _ -> },
    onChannelMerge: (channelId: String, targetChannelId: String) -> Unit = { _, _ -> },
    onChannelSplit: (channelId: String) -> Unit = {},
    // lineIndex=-1 表示解除锁定恢复自动选线。
    onChannelLockLine: (channelId: String, lineIndex: Int) -> Unit = { _, _ -> },
    // 挂载类型入口：typeKey=webdav/emby/fnos/local/jellyfin/ugreen/zspace/smb，
    // 协调者打开影视库挂载管理并直达该类型的新增表单。本页同时调用既有
    // onOpenMountManager 兜底打开挂载管理，接线需保证两者幂等不重复打开。
    onOpenMountType: (typeKey: String) -> Unit = {},
    // 挂载扫码添加入口；同样伴随 onOpenMountManager 兜底，要求幂等。
    onOpenMountScan: () -> Unit = {},
    onRescanMount: (mountId: String) -> Unit = {},
    onEditMount: (mountId: String) -> Unit = {},
    onToggleMount: (mountId: String) -> Unit = {},
    onDeleteMount: (mountId: String) -> Unit = {},
    onMountsChanged: () -> Unit = {},
    onDiagnoseMount: (mountId: String) -> Unit = {},
    // 扫码服务就绪标志：只有为 true 且 qrAccessUrl 非空才显示二维码与配对码；
    // 协调者须在本地服务真正监听并健康检查通过后置 true，失败时给 qrServerError。
    qrServerReady: Boolean = false,
    qrServerError: String? = null,
    // 支持与打赏二维码内容（真实收款链接/内容，协调者配置）；为空显示待配置占位，
    // 本页禁止编造收款信息。打赏自愿、不解锁任何功能。
    donationQrContent: String = "",
    // 在线刮削：开关/自填 TMDB 密钥（加密存本机，空串清除）/整库重刮。
    onToggleScrape: () -> Unit = {},
    onSaveTmdbKey: (String) -> Unit = {},
    onRescrapeAll: () -> Unit = {},
    // Logo 风格直选："星空版"/"经典版"，协调者落盘并即时刷新顶栏/启动页/关于页。
    onSelectLogoStyle: (String) -> Unit = {},
    // 主屏定位分类：枚举名（可带 #tick 后缀重复定位同一分类），null 不定位。
    initialCategory: String? = null,
    onCycleHwDecoder: () -> Unit = {},
    onSelectGithubProxy: (String) -> Unit = {},
    onSaveGithubProxyCustom: (String) -> Unit = {},
    onSelectDns: (String) -> Unit = {},
    onSelectRtspTcp: (Boolean) -> Unit = {},
    onTvBusAcceptRisk: (Boolean) -> Unit = {},
    onTvBusStop: () -> Unit = {},
    onTvBusRetry: () -> Unit = {},
    onTvBusUninstall: () -> Unit = {}
) {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var category by remember {
        mutableStateOf(
            SettingsCategory.entries.firstOrNull {
                it.name == initialCategory?.substringBefore('#')
            } ?: SettingsCategory.PLAYBACK
        )
    }
    var subPage by remember {
        mutableStateOf(
            if (initialCategory?.contains("CHANNEL_MANAGER") == true) {
                PandaSubPage.CHANNEL_MANAGER
            } else PandaSubPage.MAIN
        )
    }
    LaunchedEffect(initialCategory) {
        val target = SettingsCategory.entries.firstOrNull {
            it.name == initialCategory?.substringBefore('#')
        }
        if (target != null) {
            category = target
            // 扫码分屏查看内容直达频道管理子页，其余定位回分类主页。
            subPage = if (initialCategory?.contains("CHANNEL_MANAGER") == true) {
                PandaSubPage.CHANNEL_MANAGER
            } else PandaSubPage.MAIN
        }
    }
    var updatePhase by remember { mutableStateOf(PandaUpdatePhase.IDLE) }
    var updateResult by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var downloadProgress by remember { mutableIntStateOf(0) }
    var downloadBytes by remember { mutableStateOf(0L) }
    var downloadTotalBytes by remember { mutableStateOf(0L) }
    val downloadCancelFlag = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var securityUnlocked by remember { mutableStateOf(false) }
    var clearConfirm by remember { mutableStateOf<String?>(null) }
    var selectedSourceId by remember { mutableStateOf("") }
    var subscriptionDialogOpen by remember { mutableStateOf(false) }
    var mountsDialogOpen by remember { mutableStateOf(false) }
    var focusInContent by remember { mutableStateOf(false) }
    var subBackTick by remember { mutableIntStateOf(0) }
    var mountsBackTick by remember { mutableIntStateOf(0) }
    var channelBackTick by remember { mutableIntStateOf(0) }
    var aiKeyInput by remember { mutableStateOf("") }
    var tmdbKeyInput by remember { mutableStateOf("") }
    var trustedDevices by remember { mutableStateOf(trustedDevicesProvider()) }
    LaunchedEffect(Unit) { trustedDevices = trustedDevicesProvider() }

    // 菜单键/F9 五连按隐藏触发（主屏计数）：揭示安全段并跳到更新与关于分类。
    val initialSecurityTick = remember { securityRevealTick }
    LaunchedEffect(securityRevealTick) {
        // 只认进入设置后新增的触发；旧 tick 不得在重进设置时复活揭示段。
        if (securityRevealTick > initialSecurityTick) {
            securityUnlocked = true
            category = SettingsCategory.ABOUT
            subPage = PandaSubPage.MAIN
        }
    }
    DisposableEffect(Unit) {
        onDispose { securityUnlocked = false }
    }

    // 焦点记忆：分类芯片、各分类初始控件、每分类最后聚焦控件。
    val categoryChipRequesters = remember {
        SettingsCategory.entries.associateWith { FocusRequester() }
    }
    val contentInitialRequesters = remember {
        SettingsCategory.entries.associateWith { FocusRequester() }
    }
    // Plain map, NOT snapshot state: this is written on every content
    // focus move and was read by downTarget() during chip composition,
    // so each left/right step invalidated and recomposed the whole
    // settings page. downTarget is re-read whenever focus returns to
    // the category row (focusInContent/category change recomposes),
    // which is the only time the down target is used.
    val lastFocusByCategory = remember {
        mutableMapOf<SettingsCategory, FocusRequester>()
    }
    val resolutionChipRequesters = remember { List(4) { FocusRequester() } }
    val decodeChipRequesters = remember { List(3) { FocusRequester() } }
    val bufferChipRequesters = remember { List(3) { FocusRequester() } }
    val glassChipRequesters = remember { List(3) { FocusRequester() } }
    val fontChipRequesters = remember { List(3) { FocusRequester() } }
    val logoChipRequesters = remember { List(2) { FocusRequester() } }

    fun Modifier.recordFocus(cat: SettingsCategory, requester: FocusRequester): Modifier =
        this.focusRequester(requester).onFocusChanged {
            if (it.isFocused) lastFocusByCategory[cat] = requester
        }

    val resolutionValues = listOf("720P", "1080P", "2K", "4K HDR")
    val resolutionSelectedIndex = when (state.defaultResolution) {
        "720P" -> 0
        "1080P" -> 1
        "2K" -> 2
        "4K", "4K HDR" -> 3
        // 无明确档位（自动/旧值）不冒充 1080 高亮。
        else -> -1
    }
    val glassSelectedIndex = when (state.glassMode) {
        "正常（实心）" -> 1
        "跟随系统" -> 2
        else -> 0
    }

    fun downTarget(cat: SettingsCategory): FocusRequester =
        lastFocusByCategory[cat] ?: when (cat) {
            SettingsCategory.PLAYBACK ->
                resolutionChipRequesters[resolutionSelectedIndex.coerceIn(0, 3)]
            SettingsCategory.THEME -> glassChipRequesters[glassSelectedIndex]
            else -> contentInitialRequesters.getValue(cat)
        }

    var focusedCategoryChip by remember {
        mutableStateOf<SettingsCategory?>(null)
    }
    LaunchedEffect(Unit) {
        // Focus the deep-linked category chip, not always PLAYBACK:
        // chip focus switches category, so requesting PLAYBACK here
        // silently undid initialCategory. Verify real chip focus.
        tvRequestFocusVerified(
            categoryChipRequesters.getValue(category),
            isFocused = { focusedCategoryChip == category }
        )
    }
    // 子页返回主分类页后恢复焦点（该分类最后控件或分类芯片）。
    var previousSubPage by remember { mutableStateOf(PandaSubPage.MAIN) }
    LaunchedEffect(subPage) {
        if (previousSubPage != PandaSubPage.MAIN && subPage == PandaSubPage.MAIN) {
            delay(60L)
            val target = lastFocusByCategory[category]
                ?: categoryChipRequesters.getValue(category)
            tvRequestFocusVerified(target)
        }
        previousSubPage = subPage
    }

    // Category content debounce: holding left/right across the chip
    // row used to dispose+compose every intermediate category
    // (subscription QR, mount list, ...) per repeat step. Chip
    // highlight follows focus immediately; heavy content only
    // switches once focus settles (~90ms).
    var displayedCategory by remember { mutableStateOf(category) }
    val settingsScope = rememberCoroutineScope()
    LaunchedEffect(category) {
        if (displayedCategory != category) {
            delay(90L)
            displayedCategory = category
        }
    }

    val backConsumable = subPage != PandaSubPage.MAIN || showUpdateDialog ||
        subscriptionDialogOpen || mountsDialogOpen || focusInContent
    LaunchedEffect(backConsumable) { onSubPageOpenChanged(backConsumable) }

    fun handleLayeredBack() {
        when {
            showUpdateDialog -> showUpdateDialog = false
            subPage == PandaSubPage.CHANNEL_MANAGER -> channelBackTick++
            subPage != PandaSubPage.MAIN -> subPage = PandaSubPage.MAIN
            subscriptionDialogOpen -> subBackTick++
            mountsDialogOpen -> mountsBackTick++
            focusInContent -> {
                val target = categoryChipRequesters.getValue(category)
                val cat = category
                settingsScope.launch {
                    tvRequestFocusVerified(target) {
                        focusedCategoryChip == cat
                    }
                }
            }
            else -> onBack()
        }
    }
    val initialBackTick = remember { backRequestTick }
    LaunchedEffect(backRequestTick) {
        if (backRequestTick > initialBackTick) handleLayeredBack()
    }

    fun triggerCheckUpdate() {
        if (updatePhase == PandaUpdatePhase.CHECKING ||
            updatePhase == PandaUpdatePhase.DOWNLOADING
        ) return
        updatePhase = PandaUpdatePhase.CHECKING
        Thread({
            val res = UpdateChecker.checkLatestRelease(
                owner = "tomashale",
                repo = "BuluskyTV",
                currentVersion = state.appVersion,
                preferredAbi = TvOtaInstaller.getPreferredAbi(),
                preferTvApk = true,
                supportedAbis = android.os.Build.SUPPORTED_ABIS.toList()
            )
            mainHandler.post {
                updateResult = res
                when {
                    res.noRelease -> {
                        updatePhase = PandaUpdatePhase.NO_RELEASE
                        Toast.makeText(
                            context,
                            res.errorMessage ?: "暂无正式版发布",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    !res.errorMessage.isNullOrBlank() -> {
                        updatePhase = PandaUpdatePhase.ERROR
                        Toast.makeText(
                            context,
                            res.errorMessage ?: "检查更新失败，请检查网络后重试",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    res.hasUpdate -> {
                        updatePhase = PandaUpdatePhase.FOUND
                        showUpdateDialog = true
                    }
                    else -> {
                        updatePhase = PandaUpdatePhase.UP_TO_DATE
                        Toast.makeText(
                            context, "当前已是最新版本 (${state.appVersion})", Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }, "BuluskyCheckUpdate").start()
    }

    fun triggerDownloadAndInstall(res: UpdateCheckResult) {
        showUpdateDialog = false
        if (res.assetMissing || res.downloadUrl.isBlank()) {
            Toast.makeText(
                context,
                "新版本未附带适用于本机（电视 ${TvOtaInstaller.getPreferredAbi()}）的安装包，已停止更新",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (!TvOtaInstaller.canInstallPackages(context)) {
            // 先引导授权再下载，避免下完才发现装不了；授权回来再点一次即可继续。
            TvOtaInstaller.openInstallPermissionSettings(context)
            Toast.makeText(
                context,
                "请先在系统设置中允许 Bulusky 安装未知来源应用，授权后回来再点下载更新",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        updatePhase = PandaUpdatePhase.DOWNLOADING
        downloadProgress = 0
        downloadBytes = 0L
        downloadTotalBytes = res.assetSizeBytes
        downloadCancelFlag.set(false)
        Thread({
            val target = TvOtaInstaller.getOtaTargetFile(context, res.latestVersion)
            val result = UpdateChecker.downloadApk(
                downloadUrl = res.downloadUrl,
                targetFile = target,
                expectedSha256 = res.expectedSha256,
                expectedSizeBytes = res.assetSizeBytes,
                context = context,
                isCancelled = { downloadCancelFlag.get() },
                onProgress = { pct, downloaded, total ->
                    mainHandler.post {
                        downloadProgress = pct
                        downloadBytes = downloaded
                        if (total > 0L) downloadTotalBytes = total
                    }
                }
            )
            mainHandler.post {
                result.onSuccess { file ->
                    updatePhase = PandaUpdatePhase.FOUND
                    val installRes = TvOtaInstaller.installApk(context, file)
                    installRes.onFailure { err ->
                        Toast.makeText(
                            context,
                            err.message ?: "无法拉起系统安装器",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }.onFailure { err ->
                    if (err is java.util.concurrent.CancellationException) {
                        updatePhase = PandaUpdatePhase.FOUND
                        Toast.makeText(context, "已取消下载", Toast.LENGTH_SHORT).show()
                    } else {
                        updatePhase = PandaUpdatePhase.ERROR
                        Toast.makeText(
                            context,
                            (err.message ?: "下载失败") + "，可点击重试",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }, "BuluskyDownloadApk").start()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            // 整屏整体：不自带渐变底，极光连续背景贯穿导航与
            // 设置内容，无色带无分割；均匀轻压暗保可读。
            .background(Color(0xFF0B0E14).copy(alpha = 0.45f))
            .onPreviewKeyEvent { ev ->
                // 弹窗/内置键盘打开时 Back/Escape 由其内部先处理（结束编辑回原
                // 控件），页面级处理不拦截，避免双重退页。
                if (ev.type == KeyEventType.KeyDown &&
                    (ev.key == Key.Back || ev.key == Key.Escape) &&
                    !subscriptionDialogOpen && !mountsDialogOpen && !showUpdateDialog
                ) {
                    handleLayeredBack()
                    true
                } else {
                    false
                }
            }
    ) {
        when (subPage) {
            PandaSubPage.SOURCES_SPLIT -> {
                TvPandaSourcesSplitScreen(
                    qrAccessUrl = qrAccessUrl,
                    pairingCodeProvider = pairingCodeProvider,
                    sources = sources,
                    onToggleSource = onToggleSource,
                    onDeleteSource = onDeleteSource,
                    onRestartLanServer = onRestartLanServer,
                    onBack = { subPage = PandaSubPage.MAIN },
                    onAddSource = onAddSource,
                    onSaveSource = onSaveSource,
                    onMoveSource = onMoveSource,
                    onRefreshSource = onRefreshSource,
                    onViewChannels = { sourceId ->
                        onRequestChannelData(sourceId)
                        subPage = PandaSubPage.CHANNEL_MANAGER
                    },
                    onSaveGlobalEpg = onSaveEpgUrl,
                    onToggleGlobalAutoUpdate = onToggleSubAutoUpdate,
                    onSetGlobalInterval = onSetSubIntervalHours,
                    qrServerReady = qrServerReady,
                    qrServerError = qrServerError,
                    globalEpgUrl = state.epgUrl,
                    globalAutoUpdate = state.subAutoUpdate,
                    globalIntervalHours = state.subUpdateIntervalHours
                )
            }
            PandaSubPage.CHANNEL_MANAGER -> {
                Box(
                    modifier = Modifier.fillMaxSize()
                        .padding(horizontal = 48.dp, vertical = 28.dp)
                ) {
                    ChannelManagerScreen(
                        entries = state.channelEntries,
                        onBack = { subPage = PandaSubPage.MAIN },
                        backTick = channelBackTick,
                        onChannelRename = onChannelRename,
                        onChannelSetGroup = onChannelSetGroup,
                        onChannelSetHidden = onChannelSetHidden,
                        onChannelSetPinned = onChannelSetPinned,
                        onChannelMerge = onChannelMerge,
                        onChannelSplit = onChannelSplit,
                        onChannelLockLine = onChannelLockLine
                    )
                }
            }
            PandaSubPage.PROTECTED_GROUPS -> {
                Box(
                    modifier = Modifier.fillMaxSize()
                        .padding(horizontal = 48.dp, vertical = 28.dp)
                ) {
                    TvProtectedGroupsScreen(
                        groups = state.availableGroups,
                        selectedGroups = state.customLockedGroups,
                        onToggleGroup = onToggleCustomGroup,
                        onBack = { subPage = PandaSubPage.MAIN }
                    )
                }
            }
            PandaSubPage.OPEN_SOURCE_LICENSE -> {
                Box(
                    modifier = Modifier.fillMaxSize()
                        .padding(horizontal = 48.dp, vertical = 28.dp)
                ) {
                    TvPandaLongTextScreen(
                        title = "开源许可证",
                        content = OPEN_SOURCE_LICENSE_TEXT,
                        onBack = { subPage = PandaSubPage.MAIN }
                    )
                }
            }
            PandaSubPage.THIRD_PARTY_NOTICE -> {
                Box(
                    modifier = Modifier.fillMaxSize()
                        .padding(horizontal = 48.dp, vertical = 28.dp)
                ) {
                    TvPandaLongTextScreen(
                        title = "第三方片源说明",
                        content = THIRD_PARTY_NOTICE_TEXT,
                        onBack = { subPage = PandaSubPage.MAIN }
                    )
                }
            }
            PandaSubPage.DATA_CREDITS -> {
                Box(
                    modifier = Modifier.fillMaxSize()
                        .padding(horizontal = 48.dp, vertical = 28.dp)
                ) {
                    TvPandaLongTextScreen(
                        title = "数据来源与鸣谢",
                        content = DATA_CREDITS_TEXT,
                        onBack = { subPage = PandaSubPage.MAIN }
                    )
                }
            }
            PandaSubPage.MAIN -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp, vertical = 14.dp)
                ) {
                    // 页眉成组：返回 + 标题同在左边缘，与分类行/内容区左对齐，
                    // 返回不再孤悬右端（与挂载详情/新增页同一形态）。
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PandaPillButton(
                            label = "← 返回",
                            highlighted = false,
                            onClick = onBack,
                            fontSizeSp = 13,
                            horizontalPaddingDp = 12,
                            verticalPaddingDp = 6
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Text(
                            text = "设置",
                            color = SetTextMain,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    // 分类横排：焦点落到分类即切换内容，下键进该分类记忆控件。
                    // v18 防残边：不用 LazyRow 横滚（旧版自然宽 874dp 对可用
                    // 880dp 只余 6dp，字号放大即溢出、右侧露半个胶囊）。
                    // 改非滚动 Row 按标签字数加权填满整行：960dp 逻辑屏
                    // 可用 896dp，间距 6×7=42，权重和 51，单位 16.7dp；
                    // 6 字胶囊 125.6dp（13sp 文字 78+内边距 16=94），
                    // 5 字 108.8dp（65+16=81），主题 58.6dp（26+16=42），
                    // 字体放大 1.3 倍仍全部容纳，且物理上不可能露残边。
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsCategory.entries.forEach { cat ->
                            PandaPillButton(
                                label = cat.label,
                                highlighted = cat == category,
                                modifier = Modifier
                                    .weight(cat.label.length + 1.5f)
                                    .focusRequester(categoryChipRequesters.getValue(cat))
                                    .focusProperties { down = downTarget(cat) }
                                    .onPreviewKeyEvent { ev ->
                                        // Down during the 90ms content
                                        // debounce: flush the pending
                                        // category now and move focus
                                        // once it composes, instead of
                                        // a dead Down press.
                                        if (ev.type == KeyEventType.KeyDown &&
                                            ev.key == Key.DirectionDown &&
                                            displayedCategory != cat
                                        ) {
                                            displayedCategory = cat
                                            settingsScope.launch {
                                                delay(60L)
                                                tvRequestFocusVerified(
                                                    downTarget(cat)
                                                )
                                            }
                                            true
                                        } else false
                                    }
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            focusedCategoryChip = cat
                                            category = cat
                                        } else if (focusedCategoryChip == cat) {
                                            focusedCategoryChip = null
                                        }
                                    },
                                onClick = { category = cat },
                                fontSizeSp = 13,
                                horizontalPaddingDp = 8,
                                verticalPaddingDp = 6
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .onFocusChanged { focusInContent = it.hasFocus }
                    ) {
                        when (displayedCategory) {
                            SettingsCategory.PLAYBACK -> {
                                // 定版：左侧单列四行，其余播放项不在本页出现。
                                // 左边缘与页眉/分类行同为页边距 32dp；选项
                                // 胶囊自然宽左排成组，不等宽填满整列。
                                Column(
                                    modifier = Modifier
                                        .widthIn(max = 760.dp)
                                        .fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    SetChipRow(
                                        title = "画质",
                                        options = listOf("720", "1080", "2K", "4K HDR"),
                                        selectedIndex = resolutionSelectedIndex,
                                        chipModifier = { index ->
                                            Modifier.recordFocus(
                                                SettingsCategory.PLAYBACK,
                                                resolutionChipRequesters[index]
                                            ).upToCategoryChip(
                                                categoryChipRequesters.getValue(
                                                    SettingsCategory.PLAYBACK
                                                )
                                            )
                                        },
                                        onSelect = { index ->
                                            val targetOldIndex = listOf(2, 3, 3, 4)[index]
                                            val currentOldIndex = when (state.defaultResolution) {
                                                "自动" -> 0
                                                "480P" -> 1
                                                "720P" -> 2
                                                "1080P", "2K" -> 3
                                                "4K", "4K HDR" -> 4
                                                else -> 0
                                            }
                                            val delta = targetOldIndex - currentOldIndex
                                            if (delta != 0) onCycleResolution(delta)
                                            onSelectResolution(resolutionValues[index])
                                        }
                                    )
                                    val decodeSelectedIndex = when {
                                        state.decodeMode.contains("硬") -> 1
                                        state.decodeMode.contains("软") -> 2
                                        else -> 0
                                    }
                                    SetChipRow(
                                        title = "解码方式",
                                        options = listOf("智能", "硬解", "软解"),
                                        selectedIndex = decodeSelectedIndex,
                                        chipModifier = { index ->
                                            Modifier.recordFocus(
                                                SettingsCategory.PLAYBACK,
                                                decodeChipRequesters[index]
                                            )
                                        },
                                        onSelect = { index ->
                                            val delta = index - decodeSelectedIndex
                                            if (delta != 0) onCycleDecodeMode(delta)
                                        }
                                    )
                                    val bufferOptions = listOf("低延迟", "均衡", "流畅")
                                    val bufferSelectedIndex =
                                        bufferOptions.indexOf(state.playbackBufferMode)
                                            .let { if (it >= 0) it else 1 }
                                    SetChipRow(
                                        title = "播放缓冲",
                                        options = bufferOptions,
                                        selectedIndex = bufferSelectedIndex,
                                        chipModifier = { index ->
                                            Modifier.recordFocus(
                                                SettingsCategory.PLAYBACK,
                                                bufferChipRequesters[index]
                                            )
                                        },
                                        onSelect = { index ->
                                            onSelectBufferMode(bufferOptions[index])
                                        }
                                    )
                                    SetToggleRow(
                                        title = "自动播放下一集",
                                        checked = state.autoPlayNext,
                                        onToggle = onToggleAutoPlayNext
                                    )
                                    SetActionRow(
                                        title = "硬解解码器",
                                        rightText = state.hwDecoderName
                                            .ifBlank { "自动" },
                                        onClick = onCycleHwDecoder
                                    )
                                    SetChipRow(
                                        title = "RTSP 传输",
                                        options = listOf("TCP", "UDP"),
                                        selectedIndex =
                                            if (state.rtspTcp) 0 else 1,
                                        onSelect = { index ->
                                            onSelectRtspTcp(index == 0)
                                        }
                                    )
                                }
                            }
                            SettingsCategory.SUBSCRIPTION -> {
                                SubscriptionContent(
                                    qrAccessUrl = qrAccessUrl,
                                    qrServerReady = qrServerReady,
                                    qrServerError = qrServerError,
                                    pairingCodeProvider = pairingCodeProvider,
                                    sources = sources,
                                    selectedSourceId = selectedSourceId,
                                    onSelectSource = { selectedSourceId = it },
                                    globalEpgUrl = state.epgUrl,
                                    globalAutoUpdate = state.subAutoUpdate,
                                    globalIntervalHours = state.subUpdateIntervalHours,
                                    onRestartLanServer = onRestartLanServer,
                                    onToggleSource = onToggleSource,
                                    onDeleteSource = onDeleteSource,
                                    onAddSource = onAddSource,
                                    onSaveSource = onSaveSource,
                                    onMoveSource = onMoveSource,
                                    onRefreshSource = onRefreshSource,
                                    onViewChannels = { sourceId ->
                                        onRequestChannelData(sourceId)
                                        subPage = PandaSubPage.CHANNEL_MANAGER
                                    },
                                    onSaveGlobalEpg = onSaveEpgUrl,
                                    onToggleGlobalAutoUpdate = onToggleSubAutoUpdate,
                                    onSetGlobalInterval = onSetSubIntervalHours,
                                    trustedDevices = trustedDevices,
                                    onRevokeTrustedDevice = { deviceId ->
                                        val revoked = onRevokeTrustedDevice(deviceId)
                                        if (revoked) {
                                            trustedDevices = trustedDevicesProvider()
                                        }
                                        revoked
                                    },
                                    showTrustedDevices = true,
                                    initialFocusRequester =
                                        contentInitialRequesters.getValue(
                                            SettingsCategory.SUBSCRIPTION
                                        ),
                                    backTick = subBackTick,
                                    onDialogOpenChanged = { subscriptionDialogOpen = it },
                                    onRecordFocus = { requester ->
                                        lastFocusByCategory[SettingsCategory.SUBSCRIPTION] =
                                            requester
                                    },
                                    categoryChipRequester =
                                        categoryChipRequesters.getValue(
                                            SettingsCategory.SUBSCRIPTION
                                        )
                                )
                            }
                            SettingsCategory.MOUNTS -> {
                                MountsContent(
                                    mountEntries = state.mountEntries,
                                    onOpenMountType = onOpenMountType,
                                    onOpenMountScan = onOpenMountScan,
                                    onOpenMountManagerFallback = onOpenMountManager,
                                    onRescanMount = onRescanMount,
                                    onEditMount = onEditMount,
                                    onToggleMount = onToggleMount,
                                    onDeleteMount = onDeleteMount,
                                    onMountsChanged = onMountsChanged,
                                    onDiagnoseMount = onDiagnoseMount,
                                    initialFocusRequester =
                                        contentInitialRequesters.getValue(
                                            SettingsCategory.MOUNTS
                                        ),
                                    backTick = mountsBackTick,
                                    onDialogOpenChanged = { mountsDialogOpen = it },
                                    onRecordFocus = { requester ->
                                        lastFocusByCategory[SettingsCategory.MOUNTS] = requester
                                    },
                                    categoryChipRequester =
                                        categoryChipRequesters.getValue(
                                            SettingsCategory.MOUNTS
                                        )
                                )
                            }
                            SettingsCategory.AUDIO_SUBTITLE -> {
                                Column(
                                    modifier = Modifier.width(760.dp)
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    SetToggleRow(
                                        title = "启动音效",
                                        checked = state.startupSound,
                                        modifier = Modifier.recordFocus(
                                            SettingsCategory.AUDIO_SUBTITLE,
                                            contentInitialRequesters.getValue(
                                                SettingsCategory.AUDIO_SUBTITLE
                                            )
                                        ).upToCategoryChip(
                                            categoryChipRequesters.getValue(
                                                SettingsCategory.AUDIO_SUBTITLE
                                            )
                                        ),
                                        onToggle = onToggleStartupSound
                                    )
                                    SetSectionLabel("AI 接口（自带 Key，字幕翻译等）")
                                    SetToggleRow(
                                        title = "启用 AI 接口",
                                        checked = state.aiEnabled,
                                        onToggle = onToggleAiEnabled
                                    )
                                    SetActionRow(
                                        title = "AI 服务预设",
                                        rightText = listOf(state.aiPreset, state.aiModel)
                                            .filter { it.isNotBlank() }
                                            .joinToString(" · "),
                                        onClick = { onCycleAiPreset(1) },
                                        onLeft = { onCycleAiPreset(-1) },
                                        onRight = { onCycleAiPreset(1) }
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        TvTextInputField(
                                            value = aiKeyInput,
                                            onValueChange = { aiKeyInput = it },
                                            label = "AI API Key",
                                            modifier = Modifier.weight(1f),
                                            placeholder = if (state.aiHasKey) {
                                                "已设置，输入新 Key 更换（加密存本机）"
                                            } else {
                                                "输入 Key，加密存本机不上传"
                                            },
                                            isPassword = true,
                                            kind = TvKeyboardKind.TEXT,
                                            crossScreenEnabled = false,
                                            onDone = {
                                                onSaveAiKey(aiKeyInput.trim())
                                                aiKeyInput = ""
                                            }
                                        )
                                        PandaPillButton(
                                            label = "保存 Key",
                                            highlighted = true,
                                            onClick = {
                                                onSaveAiKey(aiKeyInput.trim())
                                                aiKeyInput = ""
                                            }
                                        )
                                    }
                                }
                            }
                            SettingsCategory.TVBUS -> {
                                Column(
                                    modifier = Modifier.width(760.dp)
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    SetActionRow(
                                        title = "组件状态",
                                        rightText = state.tvBusComponentText,
                                        modifier = Modifier.recordFocus(
                                            SettingsCategory.TVBUS,
                                            contentInitialRequesters.getValue(
                                                SettingsCategory.TVBUS)
                                        ).upToCategoryChip(
                                            categoryChipRequesters.getValue(
                                                SettingsCategory.TVBUS)),
                                        onClick = onTvBusRetry
                                    )
                                    // 焦点默认落在状态行，不落在启用开关，防误按。
                                    SetToggleRow(
                                        title = "启用 TVBUS",
                                        checked = state.tvBusRiskAccepted,
                                        onToggle = {
                                            onTvBusAcceptRisk(!state.tvBusRiskAccepted)
                                        }
                                    )
                                    // 风险说明在启用按钮正下方（老板明确要求，
                                    // 例外于设置页不放小字说明）。
                                    Text(
                                        text = TvBusContract.RISK_TEXT,
                                        color = SetTextSub,
                                        fontSize = 13.sp,
                                        lineHeight = 19.sp,
                                        modifier = Modifier.padding(horizontal = 18.dp)
                                    )
                                    SetActionRow(
                                        title = "连接状态",
                                        rightText = state.tvBusStateText,
                                        onClick = onTvBusRetry
                                    )
                                    SetActionRow(
                                        title = "上行 / 下行流量",
                                        rightText = state.tvBusTrafficText,
                                        onClick = onTvBusRetry
                                    )
                                    if (state.tvBusErrorText.isNotBlank()) {
                                        Text(
                                            text = state.tvBusErrorText,
                                            color = SetDanger,
                                            fontSize = 13.sp,
                                            modifier = Modifier.padding(horizontal = 18.dp)
                                        )
                                    }
                                    SetActionRow(
                                        title = "停止 TVBUS",
                                        rightText = "一键停止",
                                        onClick = onTvBusStop
                                    )
                                    SetActionRow(
                                        title = "卸载组件",
                                        rightText = "卸载",
                                        isDanger = true,
                                        onClick = onTvBusUninstall
                                    )
                                }
                            }
                            SettingsCategory.THEME -> {
                                Column(
                                    modifier = Modifier.width(760.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    SetChipRow(
                                        title = "液态玻璃",
                                        options = listOf("液态玻璃", "正常（实心）", "跟随系统"),
                                        selectedIndex = glassSelectedIndex,
                                        chipModifier = { index ->
                                            Modifier.recordFocus(
                                                SettingsCategory.THEME,
                                                glassChipRequesters[index]
                                            ).upToCategoryChip(
                                                categoryChipRequesters.getValue(
                                                    SettingsCategory.THEME
                                                )
                                            )
                                        },
                                        onSelect = { index ->
                                            val delta = index - glassSelectedIndex
                                            if (delta != 0) onCycleGlassMode(delta)
                                        }
                                    )
                                    SetActionRow(
                                        title = "液态玻璃强度",
                                        rightText = "${state.glassStrength}%（左右键调节）",
                                        onClick = { onCycleGlassStrength(1) },
                                        onLeft = { onCycleGlassStrength(-1) },
                                        onRight = { onCycleGlassStrength(1) }
                                    )
                                    SetChipRow(
                                        title = "字体大小",
                                        options = listOf("标准", "大号", "超大"),
                                        selectedIndex = state.fontScaleIndex.coerceIn(0, 2),
                                        chipModifier = { index ->
                                            Modifier.recordFocus(
                                                SettingsCategory.THEME,
                                                fontChipRequesters[index]
                                            )
                                        },
                                        onSelect = { index -> onChangeFontScale(index) }
                                    )
                                    SetChipRow(
                                        title = "Logo 风格",
                                        options = listOf("星空版", "经典版"),
                                        selectedIndex = if (state.logoStyle == "经典版") 1 else 0,
                                        chipModifier = { index ->
                                            Modifier.recordFocus(
                                                SettingsCategory.THEME,
                                                logoChipRequesters[index]
                                            )
                                        },
                                        onSelect = { index ->
                                            onSelectLogoStyle(
                                                if (index == 1) "经典版" else "星空版"
                                            )
                                        }
                                    )
                                    var languageChoice by remember {
                                        mutableStateOf(TvLanguage.manualChoice(context))
                                    }
                                    SetChipRow(
                                        title = "页面语言",
                                        options = listOf(
                                            "跟随系统", "简体中文", "English"
                                        ),
                                        selectedIndex = when (languageChoice) {
                                            "zh" -> 1
                                            "en" -> 2
                                            else -> 0
                                        },
                                        onSelect = { index ->
                                            val choice = when (index) {
                                                1 -> "zh"
                                                2 -> "en"
                                                else -> "auto"
                                            }
                                            languageChoice = choice
                                            TvLanguage.setManualChoice(context, choice)
                                        }
                                    )
                                    Text(
                                        text = "手动选择后永久记住，不随网络出口变化；" +
                                            "跟随系统时按设备系统语言，分类名随页面语言显示",
                                        color = SetTextSub,
                                        fontSize = 13.sp
                                    )
                                    Text(
                                        text = "桌面图标固定星空版（系统限制，应用内切换不改变桌面图标）",
                                        color = SetTextSub,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                            SettingsCategory.NETWORK -> {
                                Column(
                                    modifier = Modifier.width(760.dp)
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    SetActionRow(
                                        title = "EPG 电子节目单",
                                        rightText = state.epgSummary,
                                        modifier = Modifier.recordFocus(
                                            SettingsCategory.NETWORK,
                                            contentInitialRequesters.getValue(
                                                SettingsCategory.NETWORK
                                            )
                                        ).upToCategoryChip(
                                            categoryChipRequesters.getValue(
                                                SettingsCategory.NETWORK
                                            )
                                        ),
                                        onClick = onRefreshEpg
                                    )
                                    SetChipRow(
                                        title = "GitHub 代理",
                                        options = listOf(
                                            "直连", "ghfast",
                                            "gh-proxy", "自定义"),
                                        selectedIndex = listOf(
                                            "direct", "ghfast",
                                            "ghproxy", "custom")
                                            .indexOf(state.githubProxyMode)
                                            .let { if (it >= 0) it else 0 },
                                        onSelect = { index ->
                                            onSelectGithubProxy(listOf(
                                                "direct", "ghfast",
                                                "ghproxy", "custom")[index])
                                        }
                                    )
                                    if (state.githubProxyMode == "custom") {
                                        var proxyInput by remember {
                                            mutableStateOf(
                                                state.githubProxyCustom)
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment =
                                                Alignment.CenterVertically,
                                            horizontalArrangement =
                                                Arrangement.spacedBy(12.dp)
                                        ) {
                                            TvTextInputField(
                                                value = proxyInput,
                                                onValueChange = {
                                                    proxyInput = it
                                                },
                                                label = "自定义代理前缀",
                                                modifier = Modifier.weight(1f),
                                                placeholder =
                                                    "https://proxy.example.com/",
                                                kind = TvKeyboardKind.TEXT,
                                                crossScreenEnabled = true,
                                                onDone = {
                                                    onSaveGithubProxyCustom(
                                                        proxyInput.trim())
                                                }
                                            )
                                            PandaPillButton(
                                                label = "保存代理",
                                                highlighted = true,
                                                onClick = {
                                                    onSaveGithubProxyCustom(
                                                        proxyInput.trim())
                                                }
                                            )
                                        }
                                    }
                                    SetChipRow(
                                        title = "DNS 服务",
                                        options = listOf(
                                            "系统", "阿里",
                                            "Google", "Cloudflare"),
                                        selectedIndex = listOf(
                                            "system", "aliyun",
                                            "google", "cloudflare")
                                            .indexOf(state.dnsMode)
                                            .let { if (it >= 0) it else 0 },
                                        onSelect = { index ->
                                            onSelectDns(listOf(
                                                "system", "aliyun",
                                                "google", "cloudflare")[index])
                                        }
                                    )
                                    val cacheMb = String.format(
                                        Locale.US, "%.1f MB",
                                        state.cacheSizeBytes / (1024.0 * 1024.0)
                                    )
                                    SetActionRow(
                                        title = "清理应用缓存",
                                        rightText = "$cacheMb · 清空",
                                        isDanger = true,
                                        onClick = { clearConfirm = "cache" }
                                    )
                                    SetActionRow(
                                        title = "清空观看历史",
                                        rightText = if (state.watchHistoryCount > 0) {
                                            "清空（${state.watchHistoryCount}）"
                                        } else "清空",
                                        isDanger = true,
                                        onClick = { clearConfirm = "history" }
                                    )
                                    SetActionRow(
                                        title = "清空搜索记录",
                                        rightText = if (state.searchHistoryCount > 0) {
                                            "清空（${state.searchHistoryCount}）"
                                        } else "清空",
                                        isDanger = true,
                                        onClick = { clearConfirm = "search" }
                                    )
                                }
                            }
                            SettingsCategory.ABOUT -> {
                                LazyColumn(
                                    modifier = Modifier.width(760.dp).fillMaxHeight(),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    contentPadding = PaddingValues(bottom = 20.dp)
                                ) {
                                    item {
                                        Image(
                                            painter = painterResource(
                                                id = if (state.logoStyle == "经典版") {
                                                    com.bulusky.tv.tv.R.drawable.bulusky_logo_3d
                                                } else {
                                                    com.bulusky.tv.tv.R.drawable.bulusky_logo_galaxy
                                                }
                                            ),
                                            contentDescription = "Bulusky",
                                            modifier = Modifier.height(48.dp)
                                        )
                                    }
                                    item {
                                        val updateRight = when (updatePhase) {
                                            PandaUpdatePhase.IDLE -> "检查更新"
                                            PandaUpdatePhase.CHECKING -> "正在检查更新…"
                                            PandaUpdatePhase.UP_TO_DATE -> "已是最新版本"
                                            PandaUpdatePhase.FOUND ->
                                                "发现新版本 ${updateResult?.latestVersion.orEmpty()}"
                                            PandaUpdatePhase.DOWNLOADING -> {
                                                val doneMb = downloadBytes / (1024.0 * 1024.0)
                                                val totalMb =
                                                    downloadTotalBytes / (1024.0 * 1024.0)
                                                if (downloadTotalBytes > 0L) {
                                                    String.format(
                                                        Locale.US,
                                                        "正在下载… %d%%（%.1f/%.1f MB）",
                                                        downloadProgress, doneMb, totalMb
                                                    )
                                                } else if (downloadBytes > 0L) {
                                                    String.format(
                                                        Locale.US,
                                                        "正在下载… %.1f MB", doneMb
                                                    )
                                                } else "正在下载更新…"
                                            }
                                            PandaUpdatePhase.NO_RELEASE ->
                                                "暂无正式版，点击重新检查"
                                            PandaUpdatePhase.ERROR -> "检查失败，点击重试"
                                        }
                                        SetActionRow(
                                            title = "版本 ${state.appVersion}",
                                            rightText = updateRight,
                                            rightHighlight =
                                                updatePhase == PandaUpdatePhase.FOUND ||
                                                    updatePhase == PandaUpdatePhase.DOWNLOADING,
                                            modifier = Modifier.recordFocus(
                                                SettingsCategory.ABOUT,
                                                contentInitialRequesters.getValue(
                                                    SettingsCategory.ABOUT
                                                )
                                            ).upToCategoryChip(
                                                categoryChipRequesters.getValue(
                                                    SettingsCategory.ABOUT
                                                )
                                            ),
                                            onClick = {
                                                if (updatePhase == PandaUpdatePhase.FOUND &&
                                                    updateResult != null
                                                ) {
                                                    showUpdateDialog = true
                                                } else {
                                                    triggerCheckUpdate()
                                                }
                                            }
                                        )
                                    }
                                    if (updatePhase == PandaUpdatePhase.DOWNLOADING) {
                                        item {
                                            SetActionRow(
                                                title = "取消下载",
                                                rightText = "停止",
                                                isDanger = true,
                                                onClick = { downloadCancelFlag.set(true) }
                                            )
                                        }
                                    }
                                    item {
                                        // 该开关只控制 GitHub 订阅源拉取镜像；
                                        // 应用更新下载按安全口径只走 GitHub 官方资产域。
                                        SetToggleRow(
                                            title = "订阅拉取镜像加速（GitHub 源）",
                                            checked = state.useUpdateMirror,
                                            onToggle = onToggleUpdateMirror
                                        )
                                    }
                                    item {
                                        SetToggleRow(
                                            title = "允许手机推送安装（仅 Bulusky 更新包）",
                                            checked = state.apkPushEnabled,
                                            onToggle = onToggleApkPush
                                        )
                                    }
                                    item {
                                        Text(
                                            text = "更新来源：GitHub Releases 官方资产；" +
                                                "覆盖安装保留订阅、挂载与记录",
                                            color = SetTextSub,
                                            fontSize = 13.sp
                                        )
                                    }
                                    item {
                                        SetActionRow(
                                            title = "AI 播放与解码诊断",
                                            rightText = "查看",
                                            onClick = onOpenDiagnostics
                                        )
                                    }
                                    item {
                                        SetActionRow(
                                            title = "开源许可证",
                                            rightText = "查看",
                                            onClick = {
                                                subPage = PandaSubPage.OPEN_SOURCE_LICENSE
                                            }
                                        )
                                    }
                                    item {
                                        SetActionRow(
                                            title = "第三方片源说明",
                                            rightText = "查看",
                                            onClick = {
                                                subPage = PandaSubPage.THIRD_PARTY_NOTICE
                                            }
                                        )
                                    }
                                    item {
                                        SetActionRow(
                                            title = "数据来源与鸣谢",
                                            rightText = "查看",
                                            onClick = {
                                                subPage = PandaSubPage.DATA_CREDITS
                                            }
                                        )
                                    }
                                    item { SetSectionLabel("海报刮削（在线补海报与简介）") }
                                    item {
                                        SetToggleRow(
                                            title = "在线刮削补海报",
                                            checked = state.scrapeEnabled,
                                            onToggle = onToggleScrape
                                        )
                                    }
                                    item {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement =
                                                Arrangement.spacedBy(12.dp)
                                        ) {
                                            TvTextInputField(
                                                value = tmdbKeyInput,
                                                onValueChange = { tmdbKeyInput = it },
                                                label = "TMDB 密钥（自己填）",
                                                modifier = Modifier.weight(1f),
                                                placeholder = when {
                                                    state.tmdbHasUserKey ->
                                                        "已设置自填密钥，输入新密钥更换（加密存本机）"
                                                    state.tmdbBuiltInKey ->
                                                        "内置密钥生效中，可填自己的覆盖"
                                                    else ->
                                                        "未填密钥走免费源（剧集/动漫），电影需密钥"
                                                },
                                                isPassword = true,
                                                kind = TvKeyboardKind.TEXT,
                                                crossScreenEnabled = true,
                                                onDone = {
                                                    onSaveTmdbKey(tmdbKeyInput.trim())
                                                    tmdbKeyInput = ""
                                                }
                                            )
                                            PandaPillButton(
                                                label = "保存密钥",
                                                highlighted = true,
                                                onClick = {
                                                    onSaveTmdbKey(tmdbKeyInput.trim())
                                                    tmdbKeyInput = ""
                                                }
                                            )
                                        }
                                    }
                                    item {
                                        SetActionRow(
                                            title = "刮削状态",
                                            rightText = state.scrapeStatusText
                                                .ifBlank { "暂无刮削任务" },
                                            onClick = onRescrapeAll
                                        )
                                    }
                                    item {
                                        SetActionRow(
                                            title = "整库重新刮削",
                                            rightText = "清除失败记录并重刮缺海报影片",
                                            onClick = onRescrapeAll
                                        )
                                    }
                                    if (securityUnlocked) {
                                        item { SetSectionLabel("安全与隐私") }
                                        item {
                                            SetToggleRow(
                                                title = "分类密码锁（受保护频道）",
                                                checked = state.pinLockEnabled,
                                                onToggle = onRequestTogglePinLock
                                            )
                                        }
                                        item {
                                            SetActionRow(
                                                title = if (securitySessionUnlocked) {
                                                    "受保护内容已解锁（点击重新锁定）"
                                                } else "解锁受保护内容（本次会话）",
                                                rightText = if (securitySessionUnlocked) {
                                                    "重新锁定"
                                                } else "解锁",
                                                onClick = onToggleSecuritySessionUnlock
                                            )
                                        }
                                        item {
                                            SetActionRow(
                                                title = "设置 / 修改访问密码",
                                                rightText = if (state.hasPassword) {
                                                    "已设密码"
                                                } else "未设置（可选）",
                                                onClick = onRequestChangePin
                                            )
                                        }
                                        if (state.hasPassword) {
                                            item {
                                                SetActionRow(
                                                    title = "清除访问密码",
                                                    rightText = "清除",
                                                    isDanger = true,
                                                    onClick = onClearPassword
                                                )
                                            }
                                        }
                                        item {
                                            SetActionRow(
                                                title = "自定义受保护分组",
                                                rightText = "已选 ${state.customLockedGroups.size} 个",
                                                onClick = {
                                                    subPage = PandaSubPage.PROTECTED_GROUPS
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                            SettingsCategory.DONATION -> {
                                val isChinese = TvLanguage.isChinese(context)
                                var donationFocused by remember {
                                    mutableStateOf(false)
                                }
                                var donationBitmap by remember(donationQrContent) {
                                    mutableStateOf(tvQrBitmapPeek(donationQrContent))
                                }
                                LaunchedEffect(donationQrContent) {
                                    if (donationQrContent.isNotBlank() &&
                                        donationBitmap == null
                                    ) {
                                        donationBitmap =
                                            tvQrBitmapCached(donationQrContent)
                                    }
                                }
                                Column(
                                    modifier = Modifier.fillMaxSize(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(
                                        text = if (isChinese) {
                                            "感谢你的支持"
                                        } else "Thank you for your support",
                                        color = SetTextMain,
                                        fontSize = 23.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text(
                                        text = if (isChinese) {
                                            "Bulusky 是免费的纯播放器。如果它帮到了你，" +
                                                "可以自愿打赏支持开发；打赏不解锁任何功能。"
                                        } else {
                                            "Bulusky is a free player. If it helps you, " +
                                                "a voluntary tip supports development; " +
                                                "it unlocks nothing."
                                        },
                                        color = SetTextSub,
                                        fontSize = 16.sp,
                                        lineHeight = 24.sp,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.width(640.dp)
                                    )
                                    Spacer(modifier = Modifier.height(26.dp))
                                    val donationBmp = donationBitmap
                                    if (donationBmp != null) {
                                        Box(
                                            modifier = Modifier.size(240.dp)
                                                .recordFocus(
                                                    SettingsCategory.DONATION,
                                                    contentInitialRequesters.getValue(
                                                        SettingsCategory.DONATION
                                                    )
                                                )
                                                .upToCategoryChip(
                                                    categoryChipRequesters.getValue(
                                                        SettingsCategory.DONATION
                                                    )
                                                )
                                                .onFocusChanged {
                                                    donationFocused = it.isFocused
                                                }
                                                .focusable()
                                                .border(
                                                    if (donationFocused) 1.5.dp else 0.dp,
                                                    if (donationFocused) SetCyan
                                                    else Color.Transparent,
                                                    RoundedCornerShape(16.dp)
                                                )
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(Color.White)
                                        ) {
                                            Image(
                                                bitmap = donationBmp.asImageBitmap(),
                                                contentDescription = if (isChinese) {
                                                    "打赏二维码"
                                                } else "Donation QR code",
                                                modifier = Modifier.fillMaxSize().padding(16.dp)
                                            )
                                        }
                                    } else {
                                        Box(
                                            modifier = Modifier.size(240.dp)
                                                .recordFocus(
                                                    SettingsCategory.DONATION,
                                                    contentInitialRequesters.getValue(
                                                        SettingsCategory.DONATION
                                                    )
                                                )
                                                .upToCategoryChip(
                                                    categoryChipRequesters.getValue(
                                                        SettingsCategory.DONATION
                                                    )
                                                )
                                                .onFocusChanged {
                                                    donationFocused = it.isFocused
                                                }
                                                .focusable()
                                                .border(
                                                    if (donationFocused) 1.5.dp else 0.dp,
                                                    if (donationFocused) SetCyan
                                                    else Color.Transparent,
                                                    RoundedCornerShape(16.dp)
                                                )
                                                .tvGlassSurface(
                                                    LocalTvGlassSpec.current, 16, SetSurfaceSolid
                                                )
                                                .border(
                                                    1.dp,
                                                    Color.White.copy(alpha = 0.20f),
                                                    RoundedCornerShape(16.dp)
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = if (isChinese) {
                                                    "打赏二维码待配置"
                                                } else "Donation QR not configured yet",
                                                color = SetTextMuted,
                                                fontSize = 16.sp,
                                                textAlign = TextAlign.Center,
                                                modifier = Modifier.padding(24.dp)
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

    clearConfirm?.let { kind ->
        SetConfirmDialog(
            title = when (kind) {
                "cache" -> "清理应用缓存？"
                "history" -> "清空观看历史？"
                else -> "清空搜索记录？"
            },
            message = "此操作不可恢复，确认继续？",
            confirmLabel = "确认清空",
            onCancel = { clearConfirm = null },
            onConfirm = {
                clearConfirm = null
                when (kind) {
                    "cache" -> onClearCache()
                    "history" -> onClearWatchHistory()
                    else -> onClearSearchHistory()
                }
            }
        )
    }
    if (showUpdateDialog && updateResult != null) {
        val res = updateResult!!
        PandaUpdateConfirmDialog(
            latestVersion = res.latestVersion,
            releaseNotes = res.releaseNotes,
            assetSizeBytes = res.assetSizeBytes,
            assetMissing = res.assetMissing,
            onCancel = { showUpdateDialog = false },
            onDownload = { triggerDownloadAndInstall(res) }
        )
    }
}

/**
 * 扫码分屏（主屏全屏入口与设置子页共用）：与设置“订阅与节目单”分类同一
 * 定版布局与同一套多源管理，参数向后兼容，v17 回调全部带默认值追加。
 */
@Composable
fun TvPandaSourcesSplitScreen(
    qrAccessUrl: String,
    pairingCodeProvider: () -> Pair<String, Long> = { "" to 0L },
    sources: List<PandaSourceEntry>,
    onToggleSource: (String) -> Unit,
    onDeleteSource: (String) -> Unit,
    onRestartLanServer: () -> Unit,
    onBack: () -> Unit,
    // ---- v17 追加（带默认值，协调者接线；语义同 TvPandaSettingsScreen） ----
    onAddSource: (
        name: String, url: String, epgUrl: String,
        autoUpdate: Boolean, intervalHours: Int
    ) -> Unit = { _, _, _, _, _ -> },
    onSaveSource: (entry: PandaSourceEntry, testAfterSave: Boolean) -> Unit = { _, _ -> },
    onMoveSource: (id: String, delta: Int) -> Unit = { _, _ -> },
    onRefreshSource: (id: String) -> Unit = {},
    onViewChannels: (sourceId: String) -> Unit = {},
    onSaveGlobalEpg: (String) -> Unit = {},
    onToggleGlobalAutoUpdate: () -> Unit = {},
    onSetGlobalInterval: (Int) -> Unit = {},
    qrServerReady: Boolean = false,
    qrServerError: String? = null,
    globalEpgUrl: String = "",
    globalAutoUpdate: Boolean = true,
    globalIntervalHours: Int = 6
) {
    var selectedSourceId by remember { mutableStateOf("") }
    var dialogOpen by remember { mutableStateOf(false) }
    var contentBackTick by remember { mutableIntStateOf(0) }
    val initialFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80L)
        tvRequestFocusVerified(initialFocus)
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown &&
                    (ev.key == Key.Back || ev.key == Key.Escape) && !dialogOpen
                ) {
                    onBack()
                    true
                } else {
                    false
                }
            }
            .padding(horizontal = 32.dp, vertical = 20.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PandaPillButton(
                label = "← 返回",
                highlighted = false,
                onClick = onBack,
                fontSizeSp = 13,
                horizontalPaddingDp = 12,
                verticalPaddingDp = 6
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = "订阅与节目单",
                color = SetTextMain,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            SubscriptionContent(
                qrAccessUrl = qrAccessUrl,
                qrServerReady = qrServerReady,
                qrServerError = qrServerError,
                pairingCodeProvider = pairingCodeProvider,
                sources = sources,
                selectedSourceId = selectedSourceId,
                onSelectSource = { selectedSourceId = it },
                globalEpgUrl = globalEpgUrl,
                globalAutoUpdate = globalAutoUpdate,
                globalIntervalHours = globalIntervalHours,
                onRestartLanServer = onRestartLanServer,
                onToggleSource = onToggleSource,
                onDeleteSource = onDeleteSource,
                onAddSource = onAddSource,
                onSaveSource = onSaveSource,
                onMoveSource = onMoveSource,
                onRefreshSource = onRefreshSource,
                onViewChannels = onViewChannels,
                onSaveGlobalEpg = onSaveGlobalEpg,
                onToggleGlobalAutoUpdate = onToggleGlobalAutoUpdate,
                onSetGlobalInterval = onSetGlobalInterval,
                trustedDevices = emptyList(),
                onRevokeTrustedDevice = { false },
                showTrustedDevices = false,
                initialFocusRequester = initialFocus,
                backTick = contentBackTick,
                onDialogOpenChanged = { dialogOpen = it }
            )
        }
    }
}
