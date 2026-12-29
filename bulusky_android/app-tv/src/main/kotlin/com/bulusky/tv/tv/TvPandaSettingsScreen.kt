package com.bulusky.tv.tv

import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.bulusky.tv.data.UpdateCheckResult
import com.bulusky.tv.data.UpdateChecker

private val PandaBgTop = Color(0xFF151922)
private val PandaBgBottom = Color(0xFF1E2430)
private val PandaRowBg = Color(0xFF2B313D)
private val PandaRowBgFocused = Color(0xFF363E4D)
private val PandaMint = Color(0xFF6EE7B7)
private val PandaMintBorder = Color(0xFF7CF5C7)
private val PandaDanger = Color(0xFFF28B82)
private val PandaTextMain = Color(0xFFF3F6FA)
private val PandaTextSub = Color(0xFFAEB7C6)
// 整屏连续背景：设置/资源库页不画实心分割线，行面走 tvGlassSurface
// （液态玻璃真模糊/正常实心/跟随系统 + 强度由主屏 TvGlassSpec 下发），
// 聚焦行保留高亮底+描边以保证遥控焦点可见。
@Composable
private fun Modifier.pandaRowSurface(focused: Boolean, danger: Boolean = false): Modifier {
    val spec = LocalTvGlassSpec.current
    return if (focused) {
        this.clip(RoundedCornerShape(16.dp))
            .background(PandaRowBgFocused)
            .border(2.5.dp, if (danger) PandaDanger else PandaMintBorder, RoundedCornerShape(16.dp))
    } else {
        this.tvGlassSurface(spec, 16, PandaRowBg.copy(alpha = 0.86f))
    }
}

data class PandaSourceEntry(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean,
    val isVod: Boolean = false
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
    val mountCount: Int = 0
)

enum class PandaSubPage {
    MAIN,
    SOURCES_SPLIT,
    PROTECTED_GROUPS,
    OPEN_SOURCE_LICENSE,
    THIRD_PARTY_NOTICE
}

private enum class PandaUpdatePhase {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    FOUND,
    DOWNLOADING,
    ERROR
}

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
    onSubPageOpenChanged: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var subPage by remember { mutableStateOf(PandaSubPage.MAIN) }
    var updatePhase by remember { mutableStateOf(PandaUpdatePhase.IDLE) }
    var updateResult by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var downloadProgress by remember { mutableIntStateOf(0) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var securityUnlocked by remember { mutableStateOf(false) }
    LaunchedEffect(securityRevealTick) {
        if (securityRevealTick > 0) securityUnlocked = true
    }
    var showEpgUrlDialog by remember { mutableStateOf(false) }
    var showAiKeyDialog by remember { mutableStateOf(false) }
    var trustedDevices by remember { mutableStateOf(trustedDevicesProvider()) }
    LaunchedEffect(Unit) { trustedDevices = trustedDevicesProvider() }
    val subPageOpen = subPage != PandaSubPage.MAIN || showUpdateDialog ||
        showEpgUrlDialog || showAiKeyDialog
    LaunchedEffect(subPageOpen) { onSubPageOpenChanged(subPageOpen) }
    val initialBackTick = remember { backRequestTick }
    LaunchedEffect(backRequestTick) {
        if (backRequestTick > initialBackTick) {
            when {
                showUpdateDialog -> showUpdateDialog = false
                showEpgUrlDialog -> showEpgUrlDialog = false
                showAiKeyDialog -> showAiKeyDialog = false
                subPage != PandaSubPage.MAIN -> subPage = PandaSubPage.MAIN
            }
        }
    }
    // 焦点记忆（v16 组F）：设置主页初始焦点落在首行；进子页/弹窗前记住打开它的行，
    // 返回/关闭后把焦点还给该行，遥控首按方向键即有反应、焦点不消失。
    val sourcesRowFocus = remember { FocusRequester() }
    val epgUrlRowFocus = remember { FocusRequester() }
    val aiKeyRowFocus = remember { FocusRequester() }
    val protectedRowFocus = remember { FocusRequester() }
    val licenseRowFocus = remember { FocusRequester() }
    val noticeRowFocus = remember { FocusRequester() }
    var restoreFocusTarget by remember { mutableStateOf<FocusRequester?>(null) }
    // 列表状态在子页切换间保留，返回时原行仍在组合内可还原焦点。
    val settingsListState = rememberLazyListState()
    LaunchedEffect(Unit) {
        delay(80L)
        runCatching { sourcesRowFocus.requestFocus() }
    }
    LaunchedEffect(subPage, showEpgUrlDialog, showAiKeyDialog, showUpdateDialog) {
        val backOnMain = subPage == PandaSubPage.MAIN && !showEpgUrlDialog &&
            !showAiKeyDialog && !showUpdateDialog
        val target = restoreFocusTarget
        if (backOnMain && target != null) {
            delay(60L)
            val restored = runCatching { target.requestFocus() }.isSuccess
            if (!restored) runCatching { sourcesRowFocus.requestFocus() }
            restoreFocusTarget = null
        }
    }
    var versionTapCount by remember { mutableStateOf(0) }
    var lastVersionTapAt by remember { mutableStateOf(0L) }

    fun triggerCheckUpdate() {
        if (updatePhase == PandaUpdatePhase.CHECKING || updatePhase == PandaUpdatePhase.DOWNLOADING) return
        updatePhase = PandaUpdatePhase.CHECKING
        Thread({
            val res = UpdateChecker.checkLatestRelease(
                owner = "tomashale",
                repo = "BuluskyTV",
                currentVersion = state.appVersion,
                preferredAbi = TvOtaInstaller.getPreferredAbi(),
                preferTvApk = true
            )
            mainHandler.post {
                updateResult = res
                when {
                    !res.errorMessage.isNullOrBlank() -> {
                        updatePhase = PandaUpdatePhase.ERROR
                        Toast.makeText(context, "检查更新失败，请检查网络后重试", Toast.LENGTH_LONG).show()
                    }
                    res.hasUpdate -> {
                        updatePhase = PandaUpdatePhase.FOUND
                        showUpdateDialog = true
                    }
                    else -> {
                        updatePhase = PandaUpdatePhase.UP_TO_DATE
                        Toast.makeText(context, "当前已是最新版本 (${state.appVersion})", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }, "BuluskyCheckUpdate").start()
    }

    fun triggerDownloadAndInstall(res: UpdateCheckResult) {
        showUpdateDialog = false
        if (res.downloadUrl.isBlank()) {
            Toast.makeText(context, "当前版本未附带可下载的 APK 文件", Toast.LENGTH_LONG).show()
            return
        }
        updatePhase = PandaUpdatePhase.DOWNLOADING
        downloadProgress = 0
        Thread({
            val target = TvOtaInstaller.getOtaTargetFile(context, res.latestVersion)
            val result = UpdateChecker.downloadApk(
                downloadUrl = res.downloadUrl,
                targetFile = target,
                useMirror = state.useUpdateMirror,
                expectedSha256 = res.expectedSha256,
                onProgress = { pct, _, _ ->
                    mainHandler.post { downloadProgress = pct }
                }
            )
            mainHandler.post {
                result.onSuccess { file ->
                    updatePhase = PandaUpdatePhase.FOUND
                    val installRes = TvOtaInstaller.installApk(context, file)
                    installRes.onFailure { err ->
                        Toast.makeText(context, "无法拉起系统安装器", Toast.LENGTH_LONG).show()
                    }
                }.onFailure { err ->
                    updatePhase = PandaUpdatePhase.ERROR
                    Toast.makeText(context, "下载失败，请检查网络后重试", Toast.LENGTH_LONG).show()
                }
            }
        }, "BuluskyDownloadApk").start()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            // 半透明连续渐变叠在主屏整屏背景上，行面玻璃采样同一背景，无分块分割。
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0B0E14).copy(alpha = 0.55f), Color(0xFF0D111C).copy(alpha = 0.72f))
                )
            )
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.Back) {
                    if (showUpdateDialog) {
                        showUpdateDialog = false
                        true
                    } else if (subPage != PandaSubPage.MAIN) {
                        subPage = PandaSubPage.MAIN
                        true
                    } else {
                        onBack()
                        true
                    }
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
                    onBack = { subPage = PandaSubPage.MAIN }
                )
            }
            PandaSubPage.PROTECTED_GROUPS -> {
                TvProtectedGroupsScreen(
                    groups = state.availableGroups,
                    selectedGroups = state.customLockedGroups,
                    onToggleGroup = onToggleCustomGroup,
                    onBack = { subPage = PandaSubPage.MAIN }
                )
            }
            PandaSubPage.OPEN_SOURCE_LICENSE -> {
                TvPandaLongTextScreen(
                    title = "开源许可证",
                    content = OPEN_SOURCE_LICENSE_TEXT,
                    onBack = { subPage = PandaSubPage.MAIN }
                )
            }
            PandaSubPage.THIRD_PARTY_NOTICE -> {
                TvPandaLongTextScreen(
                    title = "第三方片源说明",
                    content = THIRD_PARTY_NOTICE_TEXT,
                    onBack = { subPage = PandaSubPage.MAIN }
                )
            }
            PandaSubPage.MAIN -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 48.dp, vertical = 28.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "⚙ 设置",
                            color = PandaTextMain,
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold
                        )
                        PandaPillButton(
                            label = "← 返回",
                            highlighted = false,
                            onClick = onBack
                        )
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    LazyColumn(
                        state = settingsListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 36.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item { PandaSectionHeader("资源库") }
                        item {
                            PandaActionRow(
                                title = "资源库 · 订阅与节目单（扫码同步）",
                                rightText = "管理（${state.subscriptionCount}源 / ${state.channelCount}台）",
                                modifier = Modifier.focusRequester(sourcesRowFocus),
                                onClick = {
                                    restoreFocusTarget = sourcesRowFocus
                                    subPage = PandaSubPage.SOURCES_SPLIT
                                }
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "EPG 电子节目单",
                                rightText = state.epgSummary,
                                onClick = onRefreshEpg
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "EPG 节目单地址",
                                rightText = state.epgUrl.ifBlank { "未设置" },
                                modifier = Modifier.focusRequester(epgUrlRowFocus),
                                onClick = {
                                    restoreFocusTarget = epgUrlRowFocus
                                    showEpgUrlDialog = true
                                }
                            )
                        }
                        item {
                            PandaToggleRow(
                                title = "订阅跟随发布者自动更新",
                                checked = state.subAutoUpdate,
                                onToggle = onToggleSubAutoUpdate
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "自动更新间隔",
                                rightText = "${state.subUpdateIntervalHours} 小时",
                                onClick = { onCycleSubInterval(1) },
                                onLeft = { onCycleSubInterval(-1) },
                                onRight = { onCycleSubInterval(1) }
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "订阅上次更新",
                                rightText = state.subLastUpdateText,
                                onClick = onRefreshEpg
                            )
                        }
                        item {
                            PandaToggleRow(
                                title = "同名频道合并多线路",
                                checked = state.mergeChannels,
                                onToggle = onToggleMergeChannels
                            )
                        }
                        item {
                            PandaToggleRow(
                                title = "失效线路自动剔除（3 次失败停用 7 天）",
                                checked = state.deadRoutePrune,
                                onToggle = onToggleDeadRoutePrune
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "已剔除失效线路",
                                rightText = if (state.deadRouteCount > 0) "${state.deadRouteCount} 条 · 点击清除" else "无",
                                onClick = onClearDeadRoutes
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "资源库 · 影视库与网盘挂载（WebDAV / Emby / Jellyfin / 本地）",
                                rightText = "管理（${state.mountCount} 个）",
                                onClick = onOpenMountManager
                            )
                        }

                        item { PandaSectionHeader("可信同步设备") }
                        if (trustedDevices.isEmpty()) {
                            item {
                                Text(
                                    text = "暂无可信设备。手机首次扫码同步需在电视上遥控确认，确认后记为可信；" +
                                        "局域网同步走明文 HTTP，只应在可信家庭网络使用，不要端口转发到公网。",
                                    color = PandaTextSub,
                                    fontSize = 14.sp,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
                                )
                            }
                        } else {
                            items(trustedDevices, key = { it.deviceId }) { device ->
                                val lastText = if (device.lastSeen > 0L) {
                                    java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                                        .format(java.util.Date(device.lastSeen))
                                } else "未知"
                                PandaActionRow(
                                    title = device.deviceName.ifBlank { "手机" },
                                    rightText = "上次同步 $lastText · 点击撤销信任",
                                    isDanger = true,
                                    onClick = {
                                        if (onRevokeTrustedDevice(device.deviceId)) {
                                            trustedDevices = trustedDevicesProvider()
                                            Toast.makeText(
                                                context,
                                                "已撤销该设备信任，其令牌立即失效",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                )
                            }
                        }

                        item { PandaSectionHeader("显示与声音") }
                        item {
                            PandaFontSizeRow(
                                selectedIndex = state.fontScaleIndex,
                                onChange = onChangeFontScale
                            )
                        }
                        item {
                            PandaToggleRow(
                                title = "启动音效",
                                checked = state.startupSound,
                                onToggle = onToggleStartupSound
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "液态玻璃模式",
                                rightText = state.glassMode,
                                onClick = { onCycleGlassMode(1) },
                                onLeft = { onCycleGlassMode(-1) },
                                onRight = { onCycleGlassMode(1) }
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "液态玻璃强度",
                                rightText = "${state.glassStrength}%",
                                onClick = { onCycleGlassStrength(1) },
                                onLeft = { onCycleGlassStrength(-1) },
                                onRight = { onCycleGlassStrength(1) }
                            )
                        }
                        item {
                            PandaToggleRow(
                                title = "频道焦点停留预览（悬停预览）",
                                checked = state.hoverPreview,
                                onToggle = onToggleHoverPreview
                            )
                        }

                        item { PandaSectionHeader("播放") }
                        item {
                            PandaToggleRow(
                                title = "自动播放下一集",
                                checked = state.autoPlayNext,
                                onToggle = onToggleAutoPlayNext
                            )
                        }
                        item {
                            PandaToggleRow(
                                title = "自动跳过片头片尾",
                                checked = state.autoSkipIntroOutro,
                                onToggle = onToggleAutoSkipIntroOutro
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "默认清晰度",
                                rightText = state.defaultResolution,
                                onClick = { onCycleResolution(1) },
                                onLeft = { onCycleResolution(-1) },
                                onRight = { onCycleResolution(1) }
                            )
                        }
                        item {
                            val speedLabel = "${String.format(java.util.Locale.US, "%.2f", state.defaultPlaybackSpeed).trimEnd('0').trimEnd('.').let { if (!it.contains(".")) "$it.0" else it }}×"
                            PandaActionRow(
                                title = "默认倍速",
                                rightText = speedLabel,
                                onClick = { onCyclePlaybackSpeed(1) },
                                onLeft = { onCyclePlaybackSpeed(-1) },
                                onRight = { onCyclePlaybackSpeed(1) }
                            )
                        }
                        item {
                            PandaToggleRow(
                                title = "HDR / 杜比视界直通",
                                checked = state.hdrPassthrough,
                                onToggle = onToggleHdrPassthrough
                            )
                        }
                        item {
                            PandaToggleRow(
                                title = "多源失效自动切换",
                                checked = state.autoFailover,
                                onToggle = onToggleAutoFailover
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "解码模式",
                                rightText = state.decodeMode,
                                onClick = { onCycleDecodeMode(1) },
                                onLeft = { onCycleDecodeMode(-1) },
                                onRight = { onCycleDecodeMode(1) }
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "AI 播放与解码诊断",
                                rightText = "查看",
                                onClick = onOpenDiagnostics
                            )
                        }

                        item { PandaSectionHeader("遥控器") }
                        item {
                            PandaToggleRow(
                                title = "数字键跳台",
                                checked = state.remoteNumberJump,
                                onToggle = onToggleRemoteNumberJump
                            )
                        }
                        item {
                            PandaToggleRow(
                                title = "频道上下键循环切换",
                                checked = state.remoteWrapChannel,
                                onToggle = onToggleRemoteWrap
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "遥控器按键说明",
                                rightText = "方向键移动 · 确认全屏/频道栏 · 长按确认菜单 · 返回逐级 · 菜单键频道菜单",
                                onClick = { }
                            )
                        }

                        item { PandaSectionHeader("AI 接口（自带 Key）") }
                        item {
                            PandaToggleRow(
                                title = "启用 AI 接口",
                                checked = state.aiEnabled,
                                onToggle = onToggleAiEnabled
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "AI 服务预设",
                                rightText = "${state.aiPreset} · ${state.aiModel}",
                                onClick = { onCycleAiPreset(1) },
                                onLeft = { onCycleAiPreset(-1) },
                                onRight = { onCycleAiPreset(1) }
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "AI API Key（加密存本机）",
                                rightText = if (state.aiHasKey) "已设置 · 点击更换" else "未设置 · 点击填写",
                                modifier = Modifier.focusRequester(aiKeyRowFocus),
                                onClick = {
                                    restoreFocusTarget = aiKeyRowFocus
                                    showAiKeyDialog = true
                                }
                            )
                        }

                        if (securityUnlocked) {
                        item { PandaSectionHeader("安全与隐私") }
                        item {
                            PandaToggleRow(
                                title = "分类密码锁（海外 / 成人频道保护）",
                                checked = state.pinLockEnabled,
                                onToggle = onRequestTogglePinLock
                            )
                        }
                        item {
                            PandaActionRow(
                                title = if (securitySessionUnlocked)
                                    "受保护内容已解锁（点击重新锁定）"
                                else "解锁受保护内容（本次会话）",
                                rightText = if (securitySessionUnlocked) "重新锁定" else "解锁",
                                onClick = onToggleSecuritySessionUnlock
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "设置 / 修改访问密码",
                                rightText = if (state.hasPassword) "已设密码" else "未设置（可选）",
                                onClick = onRequestChangePin
                            )
                        }
                        if (state.hasPassword) {
                        item {
                            PandaActionRow(
                                title = "清除访问密码",
                                rightText = "清除",
                                isDanger = true,
                                onClick = onClearPassword
                            )
                        }
                        }
                        item {
                            PandaActionRow(
                                title = "自定义受保护分组",
                                rightText = "已选 ${state.customLockedGroups.size} 个",
                                modifier = Modifier.focusRequester(protectedRowFocus),
                                onClick = {
                                    restoreFocusTarget = protectedRowFocus
                                    subPage = PandaSubPage.PROTECTED_GROUPS
                                }
                            )
                        }
                        }

                        item { PandaSectionHeader("数据") }
                        item {
                            PandaActionRow(
                                title = "清空观看历史",
                                rightText = if (state.watchHistoryCount > 0) "清空（${state.watchHistoryCount}）" else "清空",
                                isDanger = true,
                                onClick = onClearWatchHistory
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "清空搜索记录",
                                rightText = if (state.searchHistoryCount > 0) "清空（${state.searchHistoryCount}）" else "清空",
                                isDanger = true,
                                onClick = onClearSearchHistory
                            )
                        }
                        item {
                            val cacheMb = String.format(java.util.Locale.US, "%.1f MB", state.cacheSizeBytes / (1024.0 * 1024.0))
                            PandaActionRow(
                                title = "清理应用缓存（$cacheMb）",
                                rightText = "清空",
                                isDanger = true,
                                onClick = onClearCache
                            )
                        }

                        item { PandaSectionHeader("关于") }
                        item {
                            val updateRight = when (updatePhase) {
                                PandaUpdatePhase.IDLE -> "检查更新"
                                PandaUpdatePhase.CHECKING -> "正在检查更新…"
                                PandaUpdatePhase.UP_TO_DATE -> "已是最新版本"
                                PandaUpdatePhase.FOUND -> "发现新版本 ${updateResult?.latestVersion.orEmpty()}"
                                PandaUpdatePhase.DOWNLOADING -> if (downloadProgress > 0) "正在下载更新… $downloadProgress%" else "正在下载更新…"
                                PandaUpdatePhase.ERROR -> "检查失败，点击重试"
                            }
                            PandaActionRow(
                                title = "版本 ${state.appVersion}",
                                rightText = updateRight,
                                rightHighlightMint = updatePhase == PandaUpdatePhase.FOUND || updatePhase == PandaUpdatePhase.DOWNLOADING,
                                onClick = {
                                    if (updatePhase == PandaUpdatePhase.FOUND && updateResult != null) {
                                        showUpdateDialog = true
                                    } else {
                                        triggerCheckUpdate()
                                    }
                                }
                            )
                        }
                        item {
                            PandaToggleRow(
                                title = "更新下载镜像加速",
                                checked = state.useUpdateMirror,
                                onToggle = onToggleUpdateMirror
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "开源许可证",
                                rightText = "查看",
                                modifier = Modifier.focusRequester(licenseRowFocus),
                                onClick = {
                                    restoreFocusTarget = licenseRowFocus
                                    subPage = PandaSubPage.OPEN_SOURCE_LICENSE
                                }
                            )
                        }
                        item {
                            PandaActionRow(
                                title = "第三方片源说明",
                                rightText = "查看",
                                modifier = Modifier.focusRequester(noticeRowFocus),
                                onClick = {
                                    restoreFocusTarget = noticeRowFocus
                                    subPage = PandaSubPage.THIRD_PARTY_NOTICE
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showEpgUrlDialog) {
        PandaTextInputDialog(
            title = "EPG 节目单地址",
            initial = state.epgUrl,
            hint = "https://example.com/epg.xml.gz",
            isPassword = false,
            onDismiss = { showEpgUrlDialog = false },
            onConfirm = { value ->
                showEpgUrlDialog = false
                onSaveEpgUrl(value)
            }
        )
    }
    if (showAiKeyDialog) {
        PandaTextInputDialog(
            title = "AI API Key",
            initial = "",
            hint = "粘贴或输入 Key，加密存本机不上传",
            isPassword = true,
            onDismiss = { showAiKeyDialog = false },
            onConfirm = { value ->
                showAiKeyDialog = false
                onSaveAiKey(value)
            }
        )
    }
    if (showUpdateDialog && updateResult != null) {
        val res = updateResult!!
        PandaUpdateConfirmDialog(
            latestVersion = res.latestVersion,
            releaseNotes = res.releaseNotes,
            onCancel = { showUpdateDialog = false },
            onDownload = { triggerDownloadAndInstall(res) }
        )
    }
}

@Composable
fun TvPandaSourcesSplitScreen(
    qrAccessUrl: String,
    pairingCodeProvider: () -> Pair<String, Long> = { "" to 0L },
    sources: List<PandaSourceEntry>,
    onToggleSource: (String) -> Unit,
    onDeleteSource: (String) -> Unit,
    onRestartLanServer: () -> Unit,
    onBack: () -> Unit
) {
    val backFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60L); runCatching { backFocus.requestFocus() } }
    val qrBitmap = remember(qrAccessUrl) { generateRealQrBitmap(qrAccessUrl, 512) }
    var pairingState by remember { mutableStateOf(pairingCodeProvider()) }
    LaunchedEffect(Unit) { while (true) { pairingState = pairingCodeProvider(); delay(1000L) } }
    val vodSources = sources.filter { it.isVod }
    val liveSources = sources.filter { !it.isVod }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(PandaBgTop.copy(alpha = 0.72f), PandaBgBottom.copy(alpha = 0.88f))
                )
            )
            .padding(horizontal = 48.dp, vertical = 28.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "资源库 · 订阅与节目单",
                color = PandaTextMain,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold
            )
            PandaPillButton(label = "← 返回", highlighted = false, modifier = Modifier.focusRequester(backFocus), onClick = onBack)
        }

        Spacer(modifier = Modifier.height(16.dp))
        Spacer(modifier = Modifier.height(20.dp))

        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(28.dp)
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(0.58f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                item {
                    Text(
                        text = "点播线路",
                        color = PandaTextMain,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                            }
                if (vodSources.isEmpty()) {
                    item {
                        Text(
                            text = "暂无点播线路，可通过右侧手机扫码推送点播源",
                            color = PandaTextSub,
                            fontSize = 15.sp,
                            modifier = Modifier.padding(vertical = 10.dp)
                        )
                    }
                } else {
                    items(vodSources, key = { "vod_${it.id}" }) { item ->
                        SourceSplitRow(
                            name = item.name,
                            enabled = item.enabled,
                            onToggle = { onToggleSource(item.id) },
                            onDelete = { onDeleteSource(item.id) }
                        )
                    }
                }

                item {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "直播源",
                        color = PandaTextMain,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                            }
                if (liveSources.isEmpty()) {
                    item {
                        Text(
                            text = "暂无直播源，请使用右侧手机扫码推送 M3U 链接",
                            color = PandaTextSub,
                            fontSize = 15.sp,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }
                } else {
                    items(liveSources, key = { "live_${it.id}" }) { item ->
                        SourceSplitRow(
                            name = item.name,
                            enabled = item.enabled,
                            onToggle = { onToggleSource(item.id) },
                            onDelete = { onDeleteSource(item.id) }
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(0.42f)
                    .fillMaxHeight()
                    .padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Top
            ) {
                Text(
                    text = "手机管理",
                    color = PandaTextMain,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(20.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White,
                    modifier = Modifier.size(240.dp)
                ) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "扫码推送订阅二维码",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp)
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                // 只显示地址与配对码，绝不把二维码 URL 里的 token/pairing 明文打在屏幕上。
                Text(
                    text = qrAccessUrl.substringBefore("?"),
                    color = PandaMint,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "用手机 Bulusky 扫码连接；首次同步需在电视上确认",
                    color = PandaTextSub,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(10.dp))
                Surface(shape = RoundedCornerShape(10.dp), color = Color(0xFF151922)) {
                    val formattedCode = pairingState.first.chunked(3).joinToString(" ")
                    Text(
                        text = if (pairingState.first.isBlank()) "配对服务未启动" else "配对码：$formattedCode  (${pairingState.second}s)",
                        color = PandaMint,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "同一网络下扫码同步订阅、挂载、历史与收藏。局域网明文 HTTP，只应在可信家庭网络使用。",
                    color = PandaTextSub,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    lineHeight = 20.sp
                )
                Spacer(modifier = Modifier.height(18.dp))
                PandaPillButton(
                    label = "重新配对",
                    highlighted = false,
                    onClick = onRestartLanServer
                )
            }
        }
    }
}

@Composable
private fun SourceSplitRow(
    name: String,
    enabled: Boolean,
    onToggle: () -> Unit,
    onDelete: (() -> Unit)?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = name,
            color = PandaTextMain,
            fontSize = 17.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PandaPillButton(
                label = if (enabled) "使用中" else "停用",
                highlighted = enabled,
                onClick = onToggle
            )
            if (onDelete != null) {
                PandaPillButton(
                    label = "删除",
                    highlighted = false,
                    isDanger = true,
                    onClick = onDelete
                )
            }
        }
    }
}

@Composable
private fun TvPandaLongTextScreen(
    title: String,
    content: String,
    onBack: () -> Unit
) {
    val scrollState = rememberScrollState()
    val backFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60L); runCatching { backFocus.requestFocus() } }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 48.dp, vertical = 28.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                color = PandaTextMain,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold
            )
            PandaPillButton(label = "← 返回", highlighted = false, modifier = Modifier.focusRequester(backFocus), onClick = onBack)
        }
        Spacer(modifier = Modifier.height(18.dp))
        Box(
            modifier = Modifier.fillMaxSize()
                .tvGlassSurface(LocalTvGlassSpec.current, 18, PandaRowBg.copy(alpha = 0.86f))
        ) {
            val scrollScope = rememberCoroutineScope()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .focusable()
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && (ev.key == Key.DirectionDown || ev.key == Key.DirectionUp)) {
                            val delta = if (ev.key == Key.DirectionDown) 320 else -320
                            scrollScope.launch {
                                scrollState.animateScrollTo((scrollState.value + delta).coerceIn(0, scrollState.maxValue))
                            }
                            true
                        } else false
                    }
                    .verticalScroll(scrollState)
                    .padding(28.dp)
            ) {
                Text(
                    text = content,
                    color = PandaTextMain.copy(alpha = 0.92f),
                    fontSize = 16.sp,
                    lineHeight = 26.sp
                )
            }
        }
    }
}

@Composable
private fun PandaSectionHeader(title: String) {
    Text(
        text = title,
        color = PandaMint,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 12.dp, bottom = 2.dp, start = 4.dp)
    )
}

@Composable
private fun PandaActionRow(
    title: String,
    rightText: String,
    isDanger: Boolean = false,
    rightHighlightMint: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLeft: (() -> Unit)? = null,
    onRight: (() -> Unit)? = null
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(62.dp)
            .pandaRowSurface(focused, isDanger)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    when (ev.key) {
                        Key.DirectionLeft -> if (onLeft != null) { onLeft(); true } else false
                        Key.DirectionRight -> if (onRight != null) { onRight(); true } else false
                        else -> false
                    }
                } else false
            }
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                color = PandaTextMain,
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(16.dp))
            Text(
                text = rightText,
                color = when {
                    isDanger -> PandaDanger
                    rightHighlightMint -> PandaMint
                    else -> PandaTextMain.copy(alpha = 0.88f)
                },
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun PandaToggleRow(
    title: String,
    checked: Boolean,
    onToggle: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(62.dp)
            .pandaRowSurface(focused)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onToggle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                color = PandaTextMain,
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            PandaToggleSwitch(checked = checked)
        }
    }
}

@Composable
private fun PandaFontSizeRow(
    selectedIndex: Int,
    onChange: (Int) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val labels = listOf("标准 100%", "大号 115%", "超大 130%")
    val safeIdx = selectedIndex.coerceIn(0, labels.lastIndex)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(66.dp)
            .pandaRowSurface(focused)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    when (ev.key) {
                        Key.DirectionLeft -> {
                            onChange((safeIdx + labels.size - 1) % labels.size)
                            true
                        }
                        Key.DirectionRight -> {
                            onChange((safeIdx + 1) % labels.size)
                            true
                        }
                        else -> false
                    }
                } else false
            }
            .clickable { onChange((safeIdx + 1) % labels.size) }
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "字体大小",
                color = PandaTextMain,
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(text = "‹", color = PandaTextSub, fontSize = 20.sp)
                    Text(
                        text = labels[safeIdx],
                        color = PandaTextMain,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(text = "›", color = PandaTextSub, fontSize = 20.sp)
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    labels.indices.forEach { i ->
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (i == safeIdx) PandaMint else Color.White.copy(alpha = 0.35f))
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PandaToggleSwitch(checked: Boolean) {
    Box(
        modifier = Modifier
            .width(54.dp)
            .height(30.dp)
            .clip(RoundedCornerShape(50))
            .background(if (checked) PandaMint else Color(0xFF535B6B))
            .padding(3.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(if (checked) Color(0xFF1A202B) else Color(0xFFE5EAF2))
        )
    }
}

@Composable
fun PandaPillButton(
    label: String,
    highlighted: Boolean,
    isDanger: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val borderColor = when {
        focused && isDanger -> PandaDanger
        focused -> PandaMintBorder
        highlighted -> PandaMint.copy(alpha = 0.55f)
        else -> Color.White.copy(alpha = 0.16f)
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = when {
            focused && highlighted -> Color(0xFFE6FFF4)
            focused -> Color(0xFF454E60)
            highlighted -> Color(0xFF394452)
            else -> Color(0xFF2D3340)
        },
        border = BorderStroke(if (focused) 2.dp else 1.dp, borderColor),
        modifier = modifier
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            color = when {
                focused && highlighted -> Color(0xFF101820)
                isDanger -> PandaDanger
                else -> PandaTextMain
            },
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 9.dp)
        )
    }
}

@Composable
private fun PandaUpdateConfirmDialog(
    latestVersion: String,
    releaseNotes: String,
    onCancel: () -> Unit,
    onDownload: () -> Unit
) {
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60L); runCatching { cancelFocus.requestFocus() } }
    Dialog(onDismissRequest = onCancel) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xFF2B313E),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
            modifier = Modifier.width(460.dp)
        ) {
            Column(modifier = Modifier.padding(28.dp)) {
                Text(
                    text = "发现新版本 $latestVersion",
                    color = PandaTextMain,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (releaseNotes.isNotBlank()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = releaseNotes.take(260),
                        color = PandaTextSub,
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
                    PandaPillButton(label = "取消", highlighted = false, modifier = Modifier.focusRequester(cancelFocus), onClick = onCancel)
                    Spacer(modifier = Modifier.width(12.dp))
                    PandaPillButton(label = "下载更新", highlighted = true, onClick = onDownload)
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

@Composable
private fun TvProtectedGroupsScreen(
    groups: List<String>,
    selectedGroups: Set<String>,
    onToggleGroup: (String) -> Unit,
    onBack: () -> Unit
) {
    val backFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60L); runCatching { backFocus.requestFocus() } }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 48.dp, vertical = 28.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "自定义受保护分组",
                color = PandaTextMain,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold
            )
            PandaPillButton(label = "← 返回", highlighted = false, modifier = Modifier.focusRequester(backFocus), onClick = onBack)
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
                        color = PandaTextSub,
                        fontSize = 16.sp
                    )
                }
            } else {
                items(groups, key = { it }) { grp ->
                    val locked = selectedGroups.contains(grp)
                    PandaToggleRow(
                        title = grp,
                        checked = locked,
                        onToggle = { onToggleGroup(grp) }
                    )
                }
            }
        }
    }
}


/** 单字段输入弹窗：初始焦点锁定输入框，键盘打开时方向键归键盘，Done 回到确认按钮。 */
@Composable
private fun PandaTextInputDialog(
    title: String,
    initial: String,
    hint: String,
    isPassword: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var value by remember { mutableStateOf(initial) }
    val fieldFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { runCatching { fieldFocus.requestFocus() } }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .width(560.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF1E2230))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(title, color = PandaTextMain, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(hint) },
                singleLine = true,
                visualTransformation = if (isPassword) PasswordVisualTransformation()
                    else androidx.compose.ui.text.input.VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (isPassword) KeyboardType.Password else KeyboardType.Uri,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = {
                    // Done 只关键盘并把焦点给保存按钮，不直接提交防误触。
                    keyboard?.hide()
                    runCatching { saveFocus.requestFocus() }
                }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color.White,
                    unfocusedBorderColor = Color(0x44FFFFFF),
                    focusedLabelColor = Color.White,
                    unfocusedLabelColor = Color(0xAAFFFFFF)
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                PandaPillButton(label = "取消", highlighted = false, onClick = {
                    keyboard?.hide(); onDismiss()
                })
                Spacer(modifier = Modifier.width(10.dp))
                PandaPillButton(
                    label = "保存", highlighted = true,
                    modifier = Modifier.focusRequester(saveFocus),
                    onClick = {
                        keyboard?.hide(); onConfirm(value.trim())
                    }
                )
            }
        }
    }
}
