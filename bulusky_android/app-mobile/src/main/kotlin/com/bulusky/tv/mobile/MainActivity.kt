package com.bulusky.tv.mobile

import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen

import android.app.Activity
import android.app.PictureInPictureParams
import android.util.Rational
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.ui.zIndex
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.bulusky.tv.core.Channel
import com.bulusky.tv.core.LocalCrashReporter
import com.bulusky.tv.core.Platform
import com.bulusky.tv.core.SecurityUtils
import com.bulusky.tv.core.SmartPreloader
import com.bulusky.tv.core.StartupOptimizer
import com.bulusky.tv.data.CacheCleaner
import com.bulusky.tv.data.UpdateChecker
import java.io.File
import com.bulusky.tv.mobile.ui.BuluskyAmbientBackground
import com.bulusky.tv.mobile.ui.GlassState
import com.bulusky.tv.mobile.ui.MobileLayoutMode
import com.bulusky.tv.mobile.ui.BuluskyGlassCapsule
import com.bulusky.tv.mobile.ui.buluskyGlassSurface
import com.bulusky.tv.mobile.ui.buluskyHazeSource
import com.bulusky.tv.mobile.ui.buluskyTypography
import com.bulusky.tv.mobile.ui.layoutModeFor
import com.bulusky.tv.mobile.ui.posterColumnsFor
import com.bulusky.tv.mobile.ai.BuluskyAdvancedAIClient
import com.bulusky.tv.mobile.ai.BuluskyAIConfig
import com.bulusky.tv.mobile.ai.BuluskyAIPresets
import com.bulusky.tv.mobile.ui.rememberGlassState
import com.bulusky.tv.player.Media3PlayerAdapter
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * PiP 桥（v16 E6）：播放状态由 Compose 外壳写入，Activity 在 onUserLeaveHint
 * 读取；pipMode 由系统回调写入，外壳据此只渲染画面。suppress 用于打开 SAF
 * 选文件夹等系统界面时不误进画中画。
 */
internal object MobilePipState {
    @Volatile var playing: Boolean = false
    @Volatile var videoWidth: Int = 0
    @Volatile var videoHeight: Int = 0
    @Volatile var suppress: Boolean = false
    val pipMode = mutableStateOf(false)
}

/** 系统 Splash 保持到应用内动画就绪，防首帧重活把动画挤成一闪而过。 */
private object MobileSplashGate {
    @Volatile var overlayReady: Boolean = false
}

class MainActivity : ComponentActivity() {
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // 播放中切到后台自动进画中画（API 26+）；未播放/被抑制时不进。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            MobilePipState.playing && !MobilePipState.suppress &&
            !isInPictureInPictureMode
        ) {
            val w = MobilePipState.videoWidth.takeIf { it > 0 } ?: 16
            val h = MobilePipState.videoHeight.takeIf { it > 0 } ?: 9
            // 系统要求宽高比在 1/2.39..2.39 之间，超限钳制避免抛异常
            val ratio = (w.toFloat() / h.toFloat()).coerceIn(1f / 2.39f, 2.39f)
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
                .build()
            runCatching { enterPictureInPictureMode(params) }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        MobilePipState.pipMode.value = isInPictureInPictureMode
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        StartupOptimizer.markAppStart()
        MobileSplashGate.overlayReady = false
        installSplashScreen().setKeepOnScreenCondition {
            !MobileSplashGate.overlayReady
        }
        // 兜底：3 秒后无论如何放行系统 Splash，绝不卡死在开机画面。
        Handler(Looper.getMainLooper()).postDelayed({
            MobileSplashGate.overlayReady = true
        }, 3000L)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        Thread { CacheCleaner.autoClean(applicationContext, isTv = false) }.start()
        LocalCrashReporter.install(filesDir)
        SmartPreloader.warmUpAfterFirstFrame(
            context = this,
            onCacheReady = { _, _ -> },
            onNetworkRefreshNeeded = { }
        )
        window.decorView.post { StartupOptimizer.markFirstFrameDrawn("MobileMainActivity") }
        setContent { MobileAppShell() }
    }
}

/** 底栏新规格：直播/影视库/收藏（居中）/搜索/设置。旧首页/我的内容并入收藏页。 */
private enum class MobileTab(val label: String, val iconRes: Int) {
    LIVE("直播", R.drawable.ic_tab_live),
    LIBRARY("影视库", R.drawable.ic_tab_library),
    FAVORITES("收藏", R.drawable.ic_tab_favorite),
    SEARCH("搜索", R.drawable.ic_tab_search),
    SETTINGS("设置", R.drawable.ic_tab_settings)
}

private data class NowPlaying(
    val title: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val kind: String = "live",
    val channelKey: String = "",
    val group: String = "",
    val refId: String = "",
    val posterUrl: String = "",
    val resumePositionMs: Long = 0L,
    val episodeIndex: Int = -1,
    val subtitleUrl: String = ""
)

private enum class PasswordPurpose { UNLOCK, SET, CHANGE, CLEAR }

@Composable
private fun MobileAppShell() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val store = remember { MobileStore(context) }
    val hazeState = rememberHazeState()

    // ---- 全部状态 hoist 在外壳层：展开/折叠/旋转只换布局分支，不丢播放/滚动/选中 ----
    var tabName by rememberSaveable { mutableStateOf(MobileTab.LIVE.name) }
    // 旧版保存的 HOME/MINE 页签迁移到收藏页，不丢入口
    val tab = runCatching { MobileTab.valueOf(tabName) }.getOrDefault(MobileTab.FAVORITES)
    var glassModeName by rememberSaveable { mutableStateOf(store.glassMode.name) }
    val glassMode = runCatching { GlassMode.valueOf(glassModeName) }.getOrDefault(GlassMode.GLASS)
    var glassStrength by rememberSaveable { mutableStateOf(store.glassStrength) }
    val glass = rememberGlassState(glassMode, hazeState, glassStrength)

    val subscriptions = remember { mutableStateListOf<MobileSubscription>().apply { addAll(store.subscriptions) } }
    val channels = remember { mutableStateListOf<MobileChannel>() }
    val library = remember { mutableStateListOf<LibraryEntry>().apply { addAll(store.loadLibrarySnapshot()) } }
    val favoriteKeys = remember { mutableStateListOf<String>().apply { addAll(store.favoriteKeys) } }
    val likedIds = remember { mutableStateListOf<String>().apply { addAll(store.likedLibraryIds) } }
    val history = remember { mutableStateListOf<HistoryEntry>().apply { addAll(store.history) } }
    // 首次使用空态（无订阅且无任何挂载）：直播/影视库空态突出扫码同步/导入入口（v16 F）
    val onboardingEmpty = subscriptions.isEmpty() && channels.isEmpty() && store.mountCount() == 0

    var notice by remember { mutableStateOf<String?>(if (store.loadFailed) "配置读取失败，已保留原文件，请在设置中处理" else null) }
    // 提示条自动消失：不再永久压列表/画面（v16 A2）。新提示重置计时。
    LaunchedEffect(notice) {
        if (notice != null) { delay(2600); notice = null }
    }
    var selectedCategory by rememberSaveable { mutableStateOf("全部") }
    var selectedSubCategory by rememberSaveable { mutableStateOf("") }
    var selectedChannelKey by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedLibraryId by rememberSaveable { mutableStateOf<String?>(null) }
    var libraryDetailOpen by rememberSaveable { mutableStateOf(false) }
    var librarySourceFilter by rememberSaveable { mutableStateOf("全部") }
    var nowPlaying by remember { mutableStateOf<NowPlaying?>(null) }
    var playingRouteUrl by remember { mutableStateOf<String?>(null) }
    var immersive by rememberSaveable { mutableStateOf(false) }
    var chromeVisible by remember { mutableStateOf(true) }
    var lastChromeTapAt by remember { mutableLongStateOf(0L) }
    var securityUnlocked by remember { mutableStateOf(false) }
    var securityRevealed by remember { mutableStateOf(false) }
    var protectedEnabled by remember { mutableStateOf(store.protectedEnabled) }
    val protectedGroups = remember { mutableStateListOf<String>().apply { addAll(store.protectedGroups) } }
    var hasPassword by remember { mutableStateOf(store.passwordHash.isNotBlank()) }
    var passwordPurpose by remember { mutableStateOf<PasswordPurpose?>(null) }
    var routeDialogKey by remember { mutableStateOf<String?>(null) }
    var deadRouteTick by remember { mutableIntStateOf(0) }
    var channelsVersion by remember { mutableIntStateOf(0) }
    var manualImmersive by rememberSaveable { mutableStateOf(false) }
    var isDualLayout by remember { mutableStateOf(false) }
    var reloadPending by remember { mutableStateOf(false) }
    var refreshingSubs by remember { mutableStateOf(false) }
    var scanningLibrary by remember { mutableStateOf(false) }
    var showSplash by remember { mutableStateOf(true) }
    var scanOpen by remember { mutableStateOf(false) }
    var pendingMount by remember { mutableStateOf<ParsedMount?>(null) }
    var pendingCrossScreen by remember {
        mutableStateOf<MountImportParser.CrossScreenTarget?>(null)
    }
    var scanProgressText by remember { mutableStateOf<String?>(null) }
    var scanCancelRequested by remember { mutableStateOf(false) }
    var resizeModeName by rememberSaveable { mutableStateOf(store.resizeModeName) }
    var pendingSync by remember { mutableStateOf<BuluskySyncTarget?>(null) }
    var syncBusy by remember { mutableStateOf(false) }
    var syncResult by remember { mutableStateOf<String?>(null) }
    val liveListState = rememberLazyListState()
    val triedRoutes = remember { mutableSetOf<String>() }
    /** 设置页强制刷新计数：扫码导入/撤销可信/编辑挂载后表单与列表立即显示新值。 */
    var settingsTick by remember { mutableIntStateOf(0) }
    val epg = remember { MobileEpg(context.cacheDir) }
    var epgTick by remember { mutableIntStateOf(0) }
    var epgStatus by remember { mutableStateOf<String?>(null) }
    var epgRefreshing by remember { mutableStateOf(false) }

    fun persist(force: Boolean = false) {
        store.subscriptions = subscriptions.toMutableList()
        store.favoriteKeys = favoriteKeys.toMutableSet()
        store.likedLibraryIds = likedIds.toMutableSet()
        store.history = history.toMutableList()
        // 必须读状态变量当前值：glassMode 是组合期快照，切换当帧 persist 会把旧值写回覆盖
        store.glassMode = runCatching { GlassMode.valueOf(glassModeName) }.getOrDefault(GlassMode.GLASS)
        store.glassStrength = glassStrength.coerceIn(0f, 1f)
        store.protectedEnabled = protectedEnabled
        store.protectedGroups = protectedGroups.toMutableSet()
        if (!store.save(force)) {
            // 加密失败/保存失败如实报错，绝不报成功（旧文件已保留）
            notice = store.lastSaveError ?: "保存失败，旧配置已保留"
        }
    }

    // 敏感分组默认隔离（不受开关影响）；自定义分组受 protectedEnabled 控制（默认开启）
    fun isProtectedGroup(group: String): Boolean =
        isSensitiveGroup(group) || (protectedEnabled && protectedGroups.contains(group.trim()))

    var mergeChannels by remember { mutableStateOf(store.mergeChannels) }
    val mergedChannels = remember(channelsVersion, deadRouteTick, mergeChannels) {
        if (mergeChannels) {
            MobilePlaylist.merge(channels.toList()) { store.isRoutePruned(it) }
        } else {
            channels.map { ch ->
                MergedChannel(
                    key = ch.id, name = ch.name, tvgId = ch.tvgId, group = ch.group,
                    logoUrl = ch.logoUrl, routes = listOf(ch)
                )
            }
        }
    }
    fun visibleMerged(forTab: MobileTab): List<MergedChannel> = mergedChannels.filter { merged ->
        !isProtectedGroup(merged.group) || (forTab == MobileTab.LIVE && securityUnlocked)
    }
    val displayedLive = remember(
        mergedChannels, selectedCategory, selectedSubCategory, tab,
        securityUnlocked, protectedEnabled, protectedGroups.size
    ) {
        val visible = visibleMerged(MobileTab.LIVE)
        when {
            selectedCategory == "全部" -> visible
            // 国家/语言二级钻取：二级关键词命中的频道即使一级关键词未命中也纳入，
            // 只用真实频道名/分组归类，不编造 iptv-org 数据（v16 组D）。
            selectedSubCategory.isNotBlank() -> visible.filter {
                matchesLiveSubFilter(selectedCategory, selectedSubCategory, it.name, it.group)
            }
            else -> visible.filter { fixedCategoriesOf(it.name, it.group).contains(selectedCategory) }
        }
    }
    val liveSubOptions = remember(mergedChannels, selectedCategory, tab, securityUnlocked) {
        liveSubFilterOptions(selectedCategory, visibleMerged(MobileTab.LIVE))
    }
    val mergedChannelsState = rememberUpdatedState(mergedChannels)
    val selectedChannel = mergedChannels.firstOrNull { it.key == selectedChannelKey }
    val selectedLibrary = library.firstOrNull { it.id == selectedLibraryId }

    // ---- 播放器单例：布局切换只换 PlayerView 挂载点，不释放、不重播 ----
    var playRouteRef: ((MobileChannel, MergedChannel, Boolean) -> Unit)? = null
    // 直链过期重拉续播入口（定义在 scanLibrary 之后，此处先声明引用）
    var libraryExpiryRetryRef: ((NowPlaying, Long) -> Unit)? = null
    val expiryRetriedKeys = remember { mutableSetOf<String>() }
    val rejectedCountByUrl = remember { mutableMapOf<String, Int>() }
    val playerAdapter = remember {
        Media3PlayerAdapter(context, Platform.ANDROID_MOBILE) { rawError ->
            mainHandler.post {
                val message = chineseError(rawError)
                if (message.contains("软解")) {
                    notice = message
                    return@post
                }
                val playing = nowPlaying
                if (playing != null && playing.kind == "live") {
                    // 死线路计数与自动换线解耦（v16 B6）：关自动换线也计数剔除。
                    store.markRouteFailed(playing.url)
                    deadRouteTick++
                    if (store.autoFailover) {
                        val merged = mergedChannelsState.value.firstOrNull { it.key == playing.channelKey }
                        val backup = merged?.routes?.firstOrNull {
                            it.url != playing.url && it.url !in triedRoutes && !store.isRoutePruned(it.url)
                        }
                        if (backup != null) {
                            notice = "主线路异常，已自动切换备用线路"
                            playRouteRef?.invoke(backup, merged, true)
                            return@post
                        }
                    }
                }
                notice = message
            }
        }
    }
    DisposableEffect(Unit) { onDispose { playerAdapter.release() } }
    // 直链过期判定（结构化分类）：401/410 立即重拉；403/428 先让
    // 适配器换 UA 重试，第二次被拒才判定直链过期重拉，避免双重试打架。
    playerAdapter.onPlaybackErrorInfo = { info ->
        mainHandler.post {
            val playing = nowPlaying
            if (playing != null && playing.kind == "library") {
                val expired = when {
                    info.httpStatus == 401 || info.httpStatus == 410 -> true
                    info.kind ==
                        com.bulusky.tv.core.PlaybackErrorKind.REQUEST_REJECTED -> {
                        val count =
                            (rejectedCountByUrl[playing.url] ?: 0) + 1
                        rejectedCountByUrl[playing.url] = count
                        count >= 2
                    }
                    else -> false
                }
                if (expired) {
                    val position = runCatching {
                        playerAdapter.getOrCreatePlayer().currentPosition
                    }.getOrDefault(0L)
                    libraryExpiryRetryRef?.invoke(playing, position)
                }
            }
        }
    }

    // 播放与画质/声音与字幕设置真下发播放器（画质只约束真实轨道、缓冲真 LoadControl）
    fun applyPlaybackSettings() {
        playerAdapter.applyPlaybackPreferences(
            playbackSpeed = 1f,
            maxResolution = store.qualityTier,
            autoSkipIntroOutro = false,
            bufferMode = store.bufferMode
        )
        playerAdapter.setAudioSubtitlePreferences(
            subtitleEnabled = store.subtitleEnabled,
            audioLanguage = store.preferredAudioLanguage,
            textLanguage = store.preferredTextLanguage
        )
    }
    LaunchedEffect(Unit) { applyPlaybackSettings() }

    fun recordHistory(entry: HistoryEntry, protectedContent: Boolean) {
        if (protectedContent) return
        history.removeAll { it.url == entry.url && it.kind == entry.kind }
        history.add(0, entry)
        while (history.size > 50) history.removeAt(history.lastIndex)
        persist()
    }

    fun startPlayback(playing: NowPlaying) {
        nowPlaying = playing
        playingRouteUrl = playing.url
        runCatching {
            playerAdapter.playChannel(
                subtitleUrl = playing.subtitleUrl,
                rawChannel = Channel(
                    id = playing.channelKey.ifBlank { playing.title.hashCode().toString() },
                    channelKey = playing.channelKey.ifBlank { playing.title },
                    subscriptionId = "mobile",
                    name = playing.title,
                    streamUrl = playing.url,
                    httpHeaders = playing.headers
                )
            )
            // 续播：点播从历史记录位置继续（media3 支持 prepare 前 pending seek）
            if (playing.kind == "library" && playing.resumePositionMs > 5_000L) {
                runCatching { playerAdapter.getOrCreatePlayer().seekTo(playing.resumePositionMs) }
            }
        }.onFailure { notice = "播放启动失败，请稍后重试" }
    }

    fun playRoute(route: MobileChannel, merged: MergedChannel, isFailover: Boolean = false) {
        if (!isFailover) triedRoutes.clear()
        triedRoutes.add(route.url)
        selectedChannelKey = merged.key
        tabName = MobileTab.LIVE.name
        val protectedContent = isProtectedGroup(merged.group)
        if (!protectedContent && securityUnlocked) securityUnlocked = false // 切普通频道自动上锁
        startPlayback(
            NowPlaying(
                title = merged.name, url = route.url, headers = route.headers,
                kind = "live", channelKey = merged.key, group = merged.group,
                refId = merged.key, posterUrl = merged.logoUrl
            )
        )
        recordHistory(
            HistoryEntry(merged.name, route.url, "live", System.currentTimeMillis(), merged.logoUrl, merged.key),
            protectedContent
        )
        notice = "正在播放：${merged.name}"
    }

    playRouteRef = { route, merged, failover -> playRoute(route, merged, failover) }

    fun playMerged(merged: MergedChannel) {
        // 记住每频道上次成功线路优先播（存 URL 哈希不落明文），失败由自动换线顺序回退
        val lastHash = store.lastRouteHashByChannel[merged.key]
        val route = merged.routes.firstOrNull {
            lastHash != null && MobileCrypto.sha256Hex(it.url) == lastHash &&
                !store.isRoutePruned(it.url)
        } ?: merged.routes.firstOrNull { !store.isRoutePruned(it.url) }
            ?: merged.routes.firstOrNull()
        if (route == null) {
            notice = "该频道暂无可用线路"
            return
        }
        playRoute(route, merged)
    }

    fun playLibrary(
        url: String, title: String, headers: Map<String, String>, entry: LibraryEntry?,
        resumePositionMs: Long = 0L
    ) {
        if (url.isBlank()) {
            notice = "该资源暂无可播放地址"
            return
        }
        if (securityUnlocked) securityUnlocked = false
        if (entry != null) {
            selectedLibraryId = entry.id
            libraryDetailOpen = !isDualLayout
            tabName = MobileTab.LIBRARY.name
        }
        val episode = entry?.episodes?.firstOrNull { it.url == url }
        startPlayback(
            NowPlaying(
                title = title, url = url, headers = headers, kind = "library",
                refId = entry?.id.orEmpty(), posterUrl = entry?.posterUrl.orEmpty(),
                resumePositionMs = resumePositionMs,
                episodeIndex = entry?.episodes?.indexOfFirst { it.url == url } ?: -1,
                // 外挂字幕：选集同名优先，单片条目次之（扫描真发现才有）
                subtitleUrl = episode?.subtitleUrl?.ifBlank {
                    entry?.subtitleUrl.orEmpty()
                } ?: entry?.subtitleUrl.orEmpty()
            )
        )
        recordHistory(
            HistoryEntry(
                title, url, "library", System.currentTimeMillis(),
                entry?.posterUrl.orEmpty(), entry?.id.orEmpty(),
                positionMs = resumePositionMs
            ),
            protectedContent = false
        )
        notice = "正在播放：$title"
    }

    fun currentLibraryEntry(): LibraryEntry? =
        nowPlaying?.takeIf { it.kind == "library" }?.let { playing ->
            library.firstOrNull { libraryIdMatches(it.id, playing.refId) }
        }

    fun playEpisodeAt(index: Int) {
        val entry = currentLibraryEntry() ?: return
        val episode = entry.episodes.getOrNull(index) ?: return
        playLibrary(episode.url, "${entry.title} ${episode.title}", episode.headers, entry)
    }

    fun cycleResizeMode() {
        resizeModeName = when (resizeModeName) {
            "填充" -> "适应"
            "适应" -> "拉伸"
            else -> "填充"
        }
        store.resizeModeName = resizeModeName
        persist()
        notice = "画面模式：$resizeModeName"
    }

    fun enterManualPip() {
        val activity = context as? Activity
        if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            notice = "当前系统不支持画中画"
            return
        }
        val exo = runCatching { playerAdapter.getOrCreatePlayer() }.getOrNull()
        val w = exo?.videoSize?.width?.takeIf { it > 0 } ?: 16
        val h = exo?.videoSize?.height?.takeIf { it > 0 } ?: 9
        val ratio = (w.toFloat() / h.toFloat()).coerceIn(1f / 2.39f, 2.39f)
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
            .build()
        val entered = runCatching { activity.enterPictureInPictureMode(params) }.getOrDefault(false)
        if (!entered) notice = "画中画启动失败，请确认系统已允许"
    }

    fun toggleCurrentFavorite() {
        val playing = nowPlaying ?: return
        when (playing.kind) {
            "live" -> {
                val merged = mergedChannels.firstOrNull { it.key == playing.channelKey } ?: return
                if (isProtectedGroup(merged.group)) {
                    notice = "受保护频道不进入喜欢"
                } else {
                    if (favoriteKeys.contains(merged.key)) favoriteKeys.remove(merged.key)
                    else favoriteKeys.add(merged.key)
                    persist()
                    notice = if (favoriteKeys.contains(merged.key)) "已收藏频道" else "已取消收藏"
                }
            }
            "library" -> {
                val entry = currentLibraryEntry() ?: return
                if (libraryEntryLiked(entry, likedIds)) {
                    likedIds.removeAll { libraryIdMatches(entry.id, it) }
                    notice = "已取消收藏"
                } else {
                    likedIds.add(entry.id)
                    notice = "已收藏影片"
                }
                persist()
            }
        }
    }

    fun currentIsFavorite(): Boolean {
        val playing = nowPlaying ?: return false
        return when (playing.kind) {
            "live" -> favoriteKeys.contains(playing.channelKey)
            "library" -> currentLibraryEntry()?.let { libraryEntryLiked(it, likedIds) } ?: false
            else -> false
        }
    }

    // 轮询真实播放状态：成功清死线路、记录续播位置、卡顿看门狗自动重试
    LaunchedEffect(nowPlaying?.url) {
        var bufferingSince = 0L
        var stallRetried = false
        while (true) {
            delay(1500L)
            val playing = nowPlaying
            if (playing == null) {
                MobilePipState.playing = false
                continue
            }
            val exo = runCatching { playerAdapter.getOrCreatePlayer() }.getOrNull() ?: continue
            // PiP 桥：真实播放状态与视频尺寸供 onUserLeaveHint 使用
            MobilePipState.playing = exo.isPlaying
            MobilePipState.videoWidth = exo.videoSize.width
            MobilePipState.videoHeight = exo.videoSize.height
            if (exo.isPlaying) {
                store.markRouteSuccess(playing.url)
                if (playing.kind == "live" && playing.channelKey.isNotBlank()) {
                    val hash = MobileCrypto.sha256Hex(playing.url)
                    if (store.lastRouteHashByChannel[playing.channelKey] != hash) {
                        store.lastRouteHashByChannel[playing.channelKey] = hash
                        persist()
                    }
                }
                bufferingSince = 0L
                stallRetried = false
                // 点播续播位置写入历史（同步载荷带 positionMs），变化超 4 秒才落盘
                if (playing.kind == "library" && exo.currentPosition > 0L) {
                    val idx = history.indexOfFirst { it.url == playing.url && it.kind == "library" }
                    if (idx >= 0 && kotlin.math.abs(history[idx].positionMs - exo.currentPosition) > 4_000L) {
                        history[idx] = history[idx].copy(
                            positionMs = exo.currentPosition,
                            durationMs = exo.duration.takeIf { it > 0L } ?: history[idx].durationMs
                        )
                        persist()
                    }
                }
            } else if (exo.playbackState == androidx.media3.common.Player.STATE_ENDED &&
                playing.kind == "library" && store.autoPlayNext
            ) {
                // 自动播放下一集真接线：按当前条目选集顺序续下一集，无下一集不动作
                val entry = library.firstOrNull { libraryIdMatches(it.id, playing.refId) }
                val nextIndex = playing.episodeIndex + 1
                val next = entry?.episodes?.getOrNull(nextIndex)
                if (entry != null && next != null) {
                    notice = "自动播放下一集：${next.title}"
                    playLibrary(next.url, "${entry.title} ${next.title}", next.headers, entry)
                }
            } else if (exo.playbackState == androidx.media3.common.Player.STATE_BUFFERING) {
                val now = System.currentTimeMillis()
                if (bufferingSince == 0L) bufferingSince = now
                val stuckMs = now - bufferingSince
                if (stuckMs > 15_000L && !stallRetried) {
                    // 长时间缓冲：自动重试一次（重新拉流），不假装在播
                    stallRetried = true
                    notice = "缓冲时间较长，正在自动重试…"
                    startPlayback(playing)
                } else if (stuckMs > 35_000L) {
                    notice = "线路卡顿，请切换线路或稍后重试"
                    bufferingSince = now // 避免反复刷提示
                }
            } else {
                bufferingSince = 0L
            }
        }
    }

    // ---- EPG：地址来自订阅声明或设置；拉取失败诚实报错，不造假节目 ----
    fun refreshEpg(force: Boolean = false) {
        val url = store.epgUrl.trim()
        if (url.isBlank()) {
            epgStatus = "尚未设置 EPG 地址（订阅未声明时可在设置中填写）"
            return
        }
        if (epgRefreshing) return
        epgRefreshing = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { epg.refresh(url, force) }
            }
            epgRefreshing = false
            result.onSuccess { count ->
                store.epgLastRefreshTs = System.currentTimeMillis()
                persist()
                epgTick++
                // EPG 状态只写设置页状态行，不弹全局提示条（未配置更不打扰）。
                epgStatus = if (count > 0) "节目单已更新，共 $count 条" else "节目单为空，请检查 EPG 地址"
            }.onFailure {
                epgStatus = "节目单拉取失败，请检查网络或 EPG 地址"
            }
        }
    }

    // ---- 订阅加载：失败保留旧列表；按设置间隔自动更新 ----
    fun reloadSubscriptions(silent: Boolean = false) {
        if (refreshingSubs) {
            reloadPending = true
            return
        }
        val active = subscriptions.filter { it.enabled }
        if (active.isEmpty()) {
            if (!silent) notice = "尚未添加订阅，请在设置中添加"
            return
        }
        refreshingSubs = true
        if (!silent) notice = "正在更新订阅…"
        scope.launch {
            val oldBySource = channels.groupBy { it.sourceId }
            var failedSources = 0
            val (collected, foundEpgUrls) = withContext(Dispatchers.IO) {
                val all = mutableListOf<MobileChannel>()
                val epgUrls = mutableListOf<String>()
                for (sub in active) {
                    runCatching { MobilePlaylist.loadSubscription(sub, store.mirrorEnabled) }
                        .onSuccess { load ->
                            all.addAll(load.channels)
                            epgUrls.addAll(load.epgUrls)
                        }
                        .onFailure {
                            // 按源保留：单源失败保留该源旧频道，不静默撤下（原子刷新）
                            failedSources++
                            oldBySource[sub.id]?.let { all.addAll(it) }
                        }
                }
                all to epgUrls.distinct()
            }
            // 订阅声明的 EPG 地址保留并自动拉取（此前被丢弃）
            val subscriptionEpg = foundEpgUrls.firstOrNull()
            if (subscriptionEpg != null && subscriptionEpg != store.epgUrl) {
                store.epgUrl = subscriptionEpg
                persist()
                refreshEpg()
            }
            refreshingSubs = false
            if (reloadPending) {
                reloadPending = false
                reloadSubscriptions(silent = true)
            }
            if (collected.isEmpty()) {
                notice = if (channels.isNotEmpty()) {
                    "更新失败，已保留原有 ${channels.size} 个频道"
                } else {
                    "未解析到可用频道，请检查网络或订阅地址"
                }
                return@launch
            }
            channels.clear()
            channels.addAll(collected)
            channelsVersion++
            store.lastSubscriptionRefreshTs = System.currentTimeMillis()
            persist()
            // 快照不存受保护频道
            store.saveChannelsSnapshot(collected.filter { !isProtectedGroup(it.group) })
            if (!silent) notice = if (failedSources > 0) {
                "已加载 ${collected.size} 个频道，$failedSources 个订阅源更新失败，已保留其原有频道"
            } else {
                "已加载 ${collected.size} 个频道"
            }
        }
    }

    /**
     * 影视库扫描（v21 对齐 TV 口径）：增量合并数量不回退——
     * 单挂载完整成功才整表替换该挂载（真删除才撤下），partial/
     * 失败/取消只按 id 合并保留旧墙；partial 节流落盘标未完成，
     * 崩溃/退出下次显示已扫部分如实标注；手动刷新与自动增量
     * 同走合并路径，区别在启动 12h 策略（见 LaunchedEffect）。
     * 手机端无目录级 ETag 缓存，增量指墙面合并+partial 落盘，
     * 不冒充 TV 的目录增量校验。
     */
    fun scanLibrary(
        silent: Boolean = false,
        onComplete: (Boolean) -> Unit = {}
    ) {
        if (scanningLibrary) {
            onComplete(false)
            return
        }
        val webDavMounts = store.allWebDavMounts()
        val mediaServers = store.allMediaServers().filter { it.token.isNotBlank() }
        val localMounts = store.allLocalMounts()
        if (webDavMounts.isEmpty() && mediaServers.isEmpty() && localMounts.isEmpty()) {
            if (!silent) notice = "尚未挂载资源，请在设置中配置或扫码导入"
            onComplete(false)
            return
        }
        scanningLibrary = true
        scanCancelRequested = false
        scanProgressText = "正在扫描影视库…"
        if (!silent) notice = "正在扫描影视库…"
        scope.launch {
            val errors = mutableListOf<String>()
            // 有条目但不完整（如媒体服务器分页触顶）的诚实提示，与失败分开报
            val notes = mutableListOf<String>()
            var cancelled = false
            var lastPartialSaveMs = 0L
            var partialSaveJob: Job? = null

            // 增量合并：complete 才整表替换；否则新条目按 id 覆盖、
            // 旧条目保留，墙面数量不回退从头涨。
            fun mergeMount(
                label: String, items: List<LibraryEntry>, complete: Boolean
            ) {
                val mapped = items.map { it.copy(sourceLabel = label) }
                if (complete) {
                    library.removeAll { it.sourceLabel == label }
                    library.addAll(mapped)
                } else {
                    val byId = LinkedHashMap<String, LibraryEntry>()
                    library.filter { it.sourceLabel == label }
                        .forEach { byId[it.id] = it }
                    mapped.forEach { byId[it.id] = it }
                    library.removeAll { it.sourceLabel == label }
                    library.addAll(byId.values)
                }
            }

            // partial 节流落盘（8 秒）：complete=false 如实标注未完成。
            fun partialSave() {
                val now = System.currentTimeMillis()
                if (now - lastPartialSaveMs < 8_000L) return
                if (library.isEmpty()) return
                lastPartialSaveMs = now
                val snapshot = library.toList()
                partialSaveJob = scope.launch(Dispatchers.IO) {
                    store.saveLibrarySnapshot(snapshot, complete = false)
                }
            }

            fun applyMountResult(
                label: String, items: List<LibraryEntry>, error: String?
            ) {
                when {
                    items.isNotEmpty() -> {
                        mergeMount(label, items, complete = error == null)
                        if (error != null) notes.add(error)
                    }
                    error != null -> errors.add(error) // 失败保留旧墙
                    else -> mergeMount(label, emptyList(), complete = true)
                }
                partialSave()
            }

            for ((index, mount) in webDavMounts.withIndex()) {
                if (scanCancelRequested) { cancelled = true; break }
                val label = webDavSourceLabel(
                    mount, isPrimary = index == 0 && mount == store.webDav
                )
                val (items, error) = MobileWebDavScanner.scan(
                    mount,
                    onProgress = { found ->
                        mainHandler.post {
                            scanProgressText =
                                "正在扫描 ${mount.name.ifBlank { "WebDAV" }}，" +
                                    "已发现 $found 部…"
                        }
                    },
                    isCancelled = { scanCancelRequested },
                    onPartial = { partial ->
                        mainHandler.post {
                            if (scanningLibrary) {
                                mergeMount(label, partial, complete = false)
                                partialSave()
                            }
                        }
                    }
                )
                if (scanCancelRequested) cancelled = true
                applyMountResult(label, items, error)
            }
            if (!cancelled) {
                for (mount in localMounts) {
                    if (scanCancelRequested) { cancelled = true; break }
                    val label = localSourceLabel(mount)
                    val (items, error) = MobileLocalScanner.scan(context, mount)
                    applyMountResult(label, items, error)
                }
            }
            if (!cancelled) {
                for ((index, mount) in mediaServers.withIndex()) {
                    if (scanCancelRequested) { cancelled = true; break }
                    val label = mediaServerSourceLabel(
                        mount,
                        isPrimary = index == 0 && mount == store.mediaServer
                    )
                    var (items, error) =
                        MobileMediaServerClient.fetchLibrary(mount)
                    // token 过期自动用已存密码重登一次并回写
                    if (items.isEmpty() &&
                        error?.contains("登录已失效") == true &&
                        mount.password.isNotBlank()
                    ) {
                        val (relogged, _) =
                            MobileMediaServerClient.login(mount)
                        if (relogged != null) {
                            if (index == 0 && mount == store.mediaServer) {
                                store.mediaServer = relogged
                            } else {
                                val extraIndex =
                                    store.extraMediaServers.indexOfFirst {
                                        it.serverUrl == mount.serverUrl &&
                                            it.username == mount.username
                                    }
                                if (extraIndex >= 0) {
                                    store.extraMediaServers[extraIndex] =
                                        relogged
                                }
                            }
                            persist()
                            val retry =
                                MobileMediaServerClient.fetchLibrary(relogged)
                            items = retry.first
                            error = retry.second
                        }
                    }
                    applyMountResult(label, items, error)
                }
            }
            // 旧版喜欢 id（无挂载前缀）迁移到新 id，收藏不丢
            var likedMigrated = false
            for (i in likedIds.indices) {
                val stored = likedIds[i]
                if (library.none { it.id == stored }) {
                    library.firstOrNull { libraryIdMatches(it.id, stored) }
                        ?.let { match ->
                            likedIds[i] = match.id
                            likedMigrated = true
                        }
                }
            }
            if (likedMigrated) persist()
            scanningLibrary = false
            scanProgressText = null
            val completeOverall =
                !cancelled && errors.isEmpty() && notes.isEmpty()
            // 等在途 partial 落盘，避免其迟到覆盖 complete 标记。
            partialSaveJob?.join()
            // 结果必落盘：完整成功标 complete；partial/失败/取消保存
            // 已合并墙面标未完成，下次打开续显不重扫。真空库完整
            // 扫描清快照；partial 空不覆盖旧快照（store 内守卫）。
            val saved = store.saveLibrarySnapshot(
                library.toList(), complete = completeOverall
            )
            if (!saved && library.isNotEmpty()) {
                notice = store.lastSaveError ?: "影视快照保存失败，已保留旧快照"
            } else if (cancelled) {
                notice = "扫描已取消，已显示 ${library.size} 部（未完成）"
            } else if (!silent) {
                notice = when {
                    errors.isNotEmpty() && library.isEmpty() -> errors.first()
                    notes.isNotEmpty() -> notes.first()
                    errors.isNotEmpty() -> "部分来源更新失败，已保留原有影视库"
                    else -> "影视库已更新，共 ${library.size} 部"
                }
            } else if (errors.isNotEmpty() && library.isEmpty()) {
                notice = errors.first()
            }
            onComplete(completeOverall || library.isNotEmpty())
        }
    }

    /**
     * 直链过期重拉续播（v21）：重扫影视库拿新直链/新令牌头，
     * 按条目 id + 集序号找回同一集，从出错位置续播；每条直链
     * 只重试一次，失败如实提示不循环。媒体服务器 token 过期
     * 由扫描内的自动重登刷新；WebDAV 地址稳定时以新鉴权头重播。
     */
    fun retryLibraryAfterExpiry(playing: NowPlaying, positionMs: Long) {
        val key = playing.refId + "|" + playing.episodeIndex + "|" +
            playing.url.hashCode()
        if (!expiryRetriedKeys.add(key)) return
        notice = "播放地址可能已过期，正在重新获取并续播…"
        scanLibrary(silent = true) { ok ->
            val entry = library.firstOrNull {
                libraryIdMatches(it.id, playing.refId)
            }
            if (!ok || entry == null) {
                notice = "重新获取播放地址失败，请手动刷新影视库后重试"
                return@scanLibrary
            }
            val episode = entry.episodes.getOrNull(playing.episodeIndex)
            val freshUrl = episode?.url ?: entry.playUrl
            val freshHeaders = episode?.headers ?: entry.headers
            if (freshUrl.isBlank()) {
                notice = "重新获取播放地址失败，请手动刷新影视库后重试"
                return@scanLibrary
            }
            notice = "已重新获取播放地址，正在续播"
            playLibrary(
                freshUrl, playing.title, freshHeaders, entry,
                resumePositionMs = positionMs
            )
        }
    }
    libraryExpiryRetryRef = { playing, position ->
        retryLibraryAfterExpiry(playing, position)
    }

    fun pushSync(target: BuluskySyncTarget, confirm: Boolean = true) {
        if (syncBusy) return
        persist() // 先把界面状态落回 store，载荷才与当前数据一致
        syncBusy = true
        syncResult = null
        scope.launch {
            val (ok, message) = BuluskySyncClient.push(store, target, confirm = confirm)
            syncBusy = false
            if (ok) {
                // 记住可信设备；加密失败如实提示（同步本身已成功，不假装已记住）
                val remembered = runCatching {
                    store.rememberTrustedDevice(
                        address = target.baseUrl, token = target.token,
                        pairingCode = target.pairingCode, name = target.deviceName
                    )
                }.isSuccess
                persist()
                settingsTick++
                if (!remembered) {
                    notice = "同步成功，但可信设备保存失败，下次扫码需重新确认"
                    pendingSync = null
                    return@launch
                }
                pendingSync = null
                notice = "已同步到 ${target.deviceName.ifBlank { "对方设备" }}：订阅、挂载、记录、收藏与设置"
            } else {
                syncResult = message
                notice = message
            }
        }
    }

    // ---- 扫码结果分发：Bulusky 同步码 -> 确认页；其余 -> 挂载导入预览 ----
    fun onScanResult(text: String) {
        scanOpen = false
        // 跨屏输入码优先识别：手机填写回传 TV 当前输入框
        val crossScreen = MountImportParser.parseCrossScreenTarget(text)
        if (crossScreen != null) {
            pendingCrossScreen = crossScreen
            return
        }
        val syncTarget = MountImportParser.parseSyncTarget(text)
        if (syncTarget != null) {
            syncResult = null
            // 已可信设备（地址 + token 哈希匹配）：免确认直接同步 confirm=false
            val trusted = store.trustedDevices.any { device ->
                device.address.trimEnd('/').equals(syncTarget.baseUrl.trimEnd('/'), true) &&
                    device.tokenHash == MobileCrypto.sha256Hex(syncTarget.token)
            }
            if (trusted) {
                notice = "已识别可信设备，正在自动同步…"
                pushSync(syncTarget, confirm = false)
            } else {
                pendingSync = syncTarget // 首次配对仍弹确认页
            }
        } else {
            pendingMount = MountImportParser.parse(text)
        }
    }

    fun resyncTrusted(device: TrustedDevice) {
        val token = MobileCrypto.decrypt(device.tokenEnc)
        if (token.isBlank()) {
            notice = "该设备的配对已失效，请重新扫对方二维码同步"
            return
        }
        pushSync(
            BuluskySyncTarget(
                baseUrl = device.address, token = token,
                pairingCode = MobileCrypto.decrypt(device.pairingCodeEnc),
                deviceName = device.name
            ),
            confirm = false // 已可信设备免确认
        )
    }

    LaunchedEffect(Unit) {
        val snapshot = store.loadChannelsSnapshot()
        if (snapshot.isNotEmpty() && channels.isEmpty()) {
            channels.addAll(snapshot)
            channelsVersion++
        }
        // 解码模式与播放器 prefs 对齐（store 为准）
        context.getSharedPreferences("bulusky_decode", Context.MODE_PRIVATE)
            .edit().putString("pref_decode_mode", store.decodeMode).apply()
        val stale = System.currentTimeMillis() - store.lastSubscriptionRefreshTs >=
            store.subIntervalHours.coerceIn(1, 168) * 3600_000L
        if (subscriptions.any { it.enabled } && (stale || snapshot.isEmpty())) {
            reloadSubscriptions(silent = snapshot.isNotEmpty())
        }
        // 启动扫描策略（v21 对齐 TV 12h）：快照完整且距上次完整
        // 扫描 <12h 不自动重扫（先显示缓存）；未完成如实标注并
        // 后台增量续扫；超 12h 后台增量检查。手动刷新才全量。
        if (store.mountCount() > 0) {
            val staleMs = 12L * 60 * 60 * 1000
            val lastComplete = store.libraryLastCompleteAtMs
            when {
                library.isEmpty() -> scanLibrary(silent = true)
                !store.libraryCacheComplete -> {
                    notice = "上次扫描未完成，已显示 ${library.size} 部，" +
                        "正在后台增量续扫…"
                    scanLibrary(silent = true)
                }
                lastComplete == 0L ||
                    System.currentTimeMillis() - lastComplete >= staleMs ->
                    scanLibrary(silent = true)
                else -> Unit // 完整且新鲜：不自动重扫
            }
        }
        if (store.epgUrl.isNotBlank()) refreshEpg()
    }
    LaunchedEffect(subscriptions.size, store.subAutoUpdate, store.subIntervalHours) {
        while (true) {
            delay(store.subIntervalHours.coerceIn(1, 168) * 3600_000L)
            if (store.subAutoUpdate && subscriptions.any { it.enabled }) {
                reloadSubscriptions(silent = true)
            }
        }
    }
    LaunchedEffect(tab) {
        if (tab != MobileTab.LIVE && securityUnlocked) securityUnlocked = false
        // 离开设置即重隐安全区，下次进入需重新触发
        if (tab != MobileTab.SETTINGS && securityRevealed) securityRevealed = false
    }
    LaunchedEffect(immersive, lastChromeTapAt) {
        if (immersive) {
            chromeVisible = true
            delay(4000L)
            chromeVisible = false
        } else {
            chromeVisible = true
        }
    }
    SideEffect {
        val activity = context as? Activity ?: return@SideEffect
        val controller = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
        if (immersive) controller.hide(WindowInsetsCompat.Type.systemBars())
        else controller.show(WindowInsetsCompat.Type.systemBars())
    }

    // 完整品牌色板（v16 A4）：primary/secondary/容器色全部品牌青系，
    // 不留 Material 基线紫给 Switch/Chip/底栏指示器。
    val colorScheme = if (glass.dark) {
        darkColorScheme(
            primary = glass.accent, onPrimary = Color(0xFF04222B),
            primaryContainer = Color(0xFF0E3A47), onPrimaryContainer = Color(0xFFBDEFFF),
            secondary = glass.accent, onSecondary = Color(0xFF04222B),
            secondaryContainer = Color(0xFF12303D), onSecondaryContainer = Color(0xFFD6F4FF),
            tertiary = Color(0xFF2BD9A7), onTertiary = Color(0xFF04231A),
            background = Color(0xFF0B0E14), onBackground = glass.textPrimary,
            surface = Color(0xFF141923), onSurface = glass.textPrimary,
            surfaceVariant = Color(0xFF1C2331), onSurfaceVariant = glass.textSecondary,
            outline = Color(0xFF3A465C), outlineVariant = Color(0xFF28324A),
            error = Color(0xFFF28B82), onError = Color(0xFF3A0A08)
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF0086A8), onPrimary = Color.White,
            primaryContainer = Color(0xFFCDEFFA), onPrimaryContainer = Color(0xFF06303E),
            secondary = Color(0xFF0086A8), onSecondary = Color.White,
            secondaryContainer = Color(0xFFD9F1F9), onSecondaryContainer = Color(0xFF06303E),
            tertiary = Color(0xFF0B7A5C), onTertiary = Color.White,
            background = Color(0xFFF4F6FA), onBackground = glass.textPrimary,
            surface = Color.White, onSurface = glass.textPrimary,
            surfaceVariant = Color(0xFFE3EAF4), onSurfaceVariant = glass.textSecondary,
            outline = Color(0xFF8A97AC), outlineVariant = Color(0xFFC4CFDE),
            error = Color(0xFFB3261E), onError = Color.White
        )
    }

    MaterialTheme(colorScheme = colorScheme, typography = buluskyTypography()) {
        BuluskyAmbientBackground(glass) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val widthDp = maxWidth.value.toInt()
                val heightDp = maxHeight.value.toInt()
                val mode = layoutModeFor(widthDp, heightDp)
                val dual = mode == MobileLayoutMode.EXPANDED_DUAL
                val landscapeImmersiveLayout = mode == MobileLayoutMode.LANDSCAPE_IMMERSIVE

                // 横屏且正在播放自动沉浸；竖屏/展开靠手动全屏按钮
                SideEffect { isDualLayout = dual }
                LaunchedEffect(landscapeImmersiveLayout, nowPlaying?.url) {
                    if (landscapeImmersiveLayout && nowPlaying != null) immersive = true
                    if (mode == MobileLayoutMode.COMPACT_SINGLE && immersive && !manualImmersive) {
                        immersive = false
                    }
                }

                BackHandler {
                    when {
                        immersive -> { immersive = false; manualImmersive = false }
                        libraryDetailOpen -> libraryDetailOpen = false
                        tab != MobileTab.LIVE -> tabName = MobileTab.LIVE.name
                        else -> (context as? Activity)?.finish()
                    }
                }

                val inPip by MobilePipState.pipMode
                if (inPip && nowPlaying != null) {
                    // 画中画小窗只渲染画面，不缩排整套 UI
                    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                        PlayerSurface(playerAdapter, Modifier.fillMaxSize(), resizeModeName)
                    }
                } else if (immersive && nowPlaying != null) {
                    // ---- 沉浸全屏：点按唤出/隐藏，闲置 4 秒自动隐藏，顶栏不出现 ----
                    Box(
                        modifier = Modifier.fillMaxSize().background(Color.Black)
                    ) {
                        PlayerSurface(playerAdapter, Modifier.fillMaxSize(), resizeModeName)
                        PlayerControlsOverlay(
                            adapter = playerAdapter,
                            isLiveHint = nowPlaying!!.kind == "live",
                            onNotice = { notice = it },
                            glass = glass,
                            episodes = currentLibraryEntry()?.episodes.orEmpty(),
                            currentEpisodeIndex = nowPlaying!!.episodeIndex,
                            onPlayEpisode = { index -> playEpisodeAt(index) },
                            isFavorite = currentIsFavorite(),
                            onToggleFavorite = { toggleCurrentFavorite() },
                            onPip = { enterManualPip() },
                            resizeModeName = resizeModeName,
                            onCycleResizeMode = { cycleResizeMode() },
                            onTapChrome = {
                                chromeVisible = !chromeVisible
                                lastChromeTapAt = System.currentTimeMillis()
                            }
                        )
                        // 沉浸 chrome 真隐藏（v16 组D）：闲置 4 秒或点按后
                        // 返回/标题/提示整组消失，不再写死 if(true)。
                        if (chromeVisible) {
                            Row(
                                modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter)
                                    .statusBarsPadding()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(onClick = { immersive = false; manualImmersive = false }) {
                                    Text("返回", color = Color.White)
                                }
                                Text(
                                    nowPlaying!!.title, color = Color.White, fontSize = 16.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            notice?.let {
                                Text(
                                    it, color = Color.White, fontSize = 13.sp,
                                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)
                                        .background(Color(0x99000000), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                } else {
                    Box(modifier = Modifier.fillMaxSize()) {
                        // ---- 左上角悬浮图标（v20 用户拍板）：无整条顶栏、无字母字标，
                        // 只留透明底矢量图标与内容同层，不占独立高度。
                        // 直播播放中隐藏，画面区上移贴顶。
                        if (!(tab == MobileTab.LIVE && nowPlaying != null)) Image(
                            painter = painterResource(id = R.drawable.ic_cinema_fg),
                            contentDescription = "Bulusky",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.align(Alignment.TopStart)
                                .statusBarsPadding()
                                .padding(start = 14.dp, top = 6.dp)
                                .size(40.dp)
                                .buluskyGlassSurface(glass, 999.dp)
                                .padding(4.dp)
                                .zIndex(2f)
                        )

                        Box(
                            modifier = Modifier.fillMaxSize()
                                // 采样源铺满全屏并延伸到悬浮底栏/顶栏图标下方，
                                // 否则玻璃只能采样空白，视觉上等于实心块。
                                .buluskyHazeSource(glass)
                        ) {
                          Box(
                            modifier = Modifier.fillMaxSize().padding(
                                top = if (tab == MobileTab.LIVE && nowPlaying != null) 8.dp else 76.dp,
                                bottom = 86.dp
                            )
                          ) {
                            when {
                                tab == MobileTab.SEARCH -> SearchTab(
                                    glass = glass,
                                    dual = dual,
                                    widthDp = widthDp,
                                    live = visibleMerged(MobileTab.SEARCH),
                                    library = library.toList(),
                                    onPlayLive = { merged -> tabName = MobileTab.LIVE.name; playMerged(merged) },
                                    onOpenLibrary = { entry ->
                                        selectedLibraryId = entry.id
                                        libraryDetailOpen = !dual
                                        tabName = MobileTab.LIBRARY.name
                                    },
                                    searchHistory = store.searchHistory.toList(),
                                    onRecordSearch = { term ->
                                        val clean = term.trim()
                                        if (clean.isNotBlank()) {
                                            store.searchHistory.removeAll { it.equals(clean, true) }
                                            store.searchHistory.add(0, clean)
                                            while (store.searchHistory.size > 20) {
                                                store.searchHistory.removeAt(store.searchHistory.lastIndex)
                                            }
                                            persist()
                                            settingsTick++
                                        }
                                    },
                                    onClearSearchHistory = {
                                        store.searchHistory.clear()
                                        persist()
                                        settingsTick++
                                    }
                                )
                                tab == MobileTab.FAVORITES -> FavoritesTab(
                                    glass = glass,
                                    history = history.toList(),
                                    favoriteLive = visibleMerged(MobileTab.FAVORITES)
                                        .filter { favoriteKeys.contains(it.key) },
                                    likedLibrary = library.filter { libraryEntryLiked(it, likedIds) },
                                    library = library.toList(),
                                    onClearHistory = { history.clear(); persist(); notice = "观看历史已清空" },
                                    onDeleteHistory = { entry ->
                                        history.removeAll { it.url == entry.url && it.kind == entry.kind }
                                        persist()
                                        notice = "已删除该条观看记录"
                                    },
                                    onPlayLive = { merged -> tabName = MobileTab.LIVE.name; playMerged(merged) },
                                    onOpenLibrary = { entry ->
                                        selectedLibraryId = entry.id
                                        libraryDetailOpen = !dual
                                        tabName = MobileTab.LIBRARY.name
                                    },
                                    onToggleFavoriteLive = { merged ->
                                        if (favoriteKeys.contains(merged.key)) favoriteKeys.remove(merged.key)
                                        else favoriteKeys.add(merged.key)
                                        persist()
                                    },
                                    onShowRoutes = { merged -> routeDialogKey = merged.key },
                                    onGoLive = { tabName = MobileTab.LIVE.name },
                                    onGoLibrary = { tabName = MobileTab.LIBRARY.name },
                                    onPlayHistory = { entry ->
                                        val merged = mergedChannels.firstOrNull { it.key == entry.refId }
                                        val route = merged?.routes?.firstOrNull { it.url == entry.url }
                                            ?: merged?.routes?.firstOrNull()
                                        val lib = library.firstOrNull { libraryIdMatches(it.id, entry.refId) }
                                        when {
                                            entry.kind == "library" && lib != null ->
                                                playLibrary(
                                                    lib.playUrl.ifBlank { entry.url }, entry.title,
                                                    lib.headers, lib, resumePositionMs = entry.positionMs
                                                )
                                            merged != null && route != null -> {
                                                tabName = MobileTab.LIVE.name
                                                playRoute(route, merged)
                                            }
                                            else -> startPlayback(
                                                NowPlaying(
                                                    entry.title, entry.url, kind = entry.kind,
                                                    refId = entry.refId,
                                                    resumePositionMs = entry.positionMs
                                                )
                                            )
                                        }
                                    }
                                )
                                tab == MobileTab.LIVE -> LiveTab(
                                    glass = glass,
                                    dual = dual,
                                    playerAdapter = playerAdapter,
                                    nowPlaying = nowPlaying,
                                    categories = FixedLiveCategories,
                                    selectedCategory = selectedCategory,
                                    onCategory = { selectedCategory = it; selectedSubCategory = "" },
                                    subOptions = liveSubOptions,
                                    selectedSub = selectedSubCategory,
                                    onSubCategory = { selectedSubCategory = it },
                                    channels = displayedLive,
                                    selectedKey = selectedChannelKey,
                                    favoriteKeys = favoriteKeys,
                                    listState = liveListState,
                                    hasSubscriptions = subscriptions.isNotEmpty(),
                                    onboardingEmpty = onboardingEmpty,
                                    onScanSync = { scanOpen = true },
                                    refreshing = refreshingSubs,
                                    onRefresh = { reloadSubscriptions() },
                                    onGoSettings = { tabName = MobileTab.SETTINGS.name },
                                    onPlay = { playMerged(it) },
                                    onToggleFavorite = { merged ->
                                        if (isProtectedGroup(merged.group)) {
                                            notice = "受保护频道不进入喜欢"
                                        } else {
                                            if (favoriteKeys.contains(merged.key)) favoriteKeys.remove(merged.key)
                                            else favoriteKeys.add(merged.key)
                                            persist()
                                        }
                                    },
                                    onShowRoutes = { routeDialogKey = it.key },
                                    onFullscreen = { manualImmersive = true; immersive = true },
                                    epgTextOf = { merged ->
                                        // 读 epgTick 使节目单刷新后列表重组显示新节目
                                        epgTick.let { epg.nowNextText(merged.tvgId, merged.name) }
                                    },
                                    epgProgressOf = { merged ->
                                        epgTick.let { epg.nowProgress(merged.tvgId, merged.name) }
                                    },
                                    onNotice = { notice = it },
                                    resizeModeName = resizeModeName,
                                    onCycleResizeMode = { cycleResizeMode() },
                                    onPip = { enterManualPip() },
                                    isCurrentFavorite = currentIsFavorite(),
                                    onToggleCurrentFavorite = { toggleCurrentFavorite() }
                                )
                                tab == MobileTab.LIBRARY -> LibraryTab(
                                    glass = glass,
                                    dual = dual,
                                    widthDp = widthDp,
                                    items = library.toList(),
                                    sourceFilter = librarySourceFilter,
                                    onSourceFilter = { librarySourceFilter = it },
                                    selected = selectedLibrary,
                                    detailOpen = libraryDetailOpen,
                                    likedIds = likedIds,
                                    scanning = scanningLibrary,
                                    onRefresh = { scanLibrary() },
                                    onScanImport = { scanOpen = true },
                                    onboardingEmpty = onboardingEmpty,
                                    onGoSettings = { tabName = MobileTab.SETTINGS.name },
                                    onSelect = { entry ->
                                        selectedLibraryId = entry.id
                                        if (!dual) libraryDetailOpen = true
                                    },
                                    onCloseDetail = { libraryDetailOpen = false },
                                    onToggleLike = { entry ->
                                        if (libraryEntryLiked(entry, likedIds)) {
                                            likedIds.removeAll { libraryIdMatches(entry.id, it) }
                                        } else likedIds.add(entry.id)
                                        persist()
                                    },
                                    onPlay = { url, title, headers ->
                                        val resume = history.firstOrNull {
                                            it.url == url && it.kind == "library"
                                        }?.positionMs ?: 0L
                                        playLibrary(url, title, headers, selectedLibrary, resume)
                                    },
                                    playerAdapter = playerAdapter,
                                    nowPlaying = nowPlaying,
                                    onFullscreen = { manualImmersive = true; immersive = true },
                                    onNotice = { notice = it },
                                    resizeModeName = resizeModeName,
                                    onCycleResizeMode = { cycleResizeMode() },
                                    onPip = { enterManualPip() },
                                    episodes = currentLibraryEntry()?.episodes.orEmpty(),
                                    currentEpisodeIndex = nowPlaying?.episodeIndex ?: -1,
                                    onPlayEpisode = { index -> playEpisodeAt(index) },
                                    isCurrentFavorite = currentIsFavorite(),
                                    onToggleCurrentFavorite = { toggleCurrentFavorite() },
                                    scanProgressText = scanProgressText,
                                    onCancelScan = {
                                        scanCancelRequested = true
                                        notice = "正在停止扫描，已发现的资源会保留显示"
                                    },
                                    resumePositionMs = selectedLibrary?.let { entry ->
                                        history.firstOrNull {
                                            it.kind == "library" && libraryIdMatches(entry.id, it.refId)
                                        }?.positionMs ?: 0L
                                    } ?: 0L,
                                    related = selectedLibrary?.let { entry ->
                                        library.filter { other ->
                                            other.id != entry.id && (
                                                (entry.mediaType.isNotBlank() && other.mediaType == entry.mediaType) ||
                                                    other.genres.any { it in entry.genres }
                                                )
                                        }.sortedByDescending { it.updatedAt }.take(8)
                                    }.orEmpty(),
                                    onPlayFromStart = { url, title, headers ->
                                        playLibrary(url, title, headers, selectedLibrary, 0L)
                                    }
                                )
                                tab == MobileTab.SETTINGS -> SettingsTab(
                                    glass = glass,
                                    glassMode = glassMode,
                                    onGlassMode = { mode -> glassModeName = mode.name; store.glassMode = mode; persist() },
                                    glassStrength = glassStrength,
                                    onGlassStrength = { value -> glassStrength = value },
                                    onGlassStrengthFinished = { persist() },
                                    onOpenScan = { scanOpen = true },
                                    settingsTick = settingsTick,
                                    onSettingsChanged = { settingsTick++ },
                                    epgStatus = epgStatus,
                                    epgRefreshing = epgRefreshing,
                                    onRefreshEpg = { force -> refreshEpg(force) },
                                    mergeChannels = mergeChannels,
                                    onMergeChannels = { enabled ->
                                        mergeChannels = enabled
                                        store.mergeChannels = enabled
                                        persist()
                                    },
                                    onResyncTrusted = { device -> resyncTrusted(device) },
                                    onRevokeTrusted = { device ->
                                        store.trustedDevices.removeAll {
                                            it.address.equals(device.address, true)
                                        }
                                        persist()
                                        settingsTick++
                                        notice = "已撤销可信设备，下次扫码将重新确认"
                                    },
                                    onUpdateExtraWebDav = { index, mount ->
                                        val old = store.extraWebDavMounts.getOrNull(index)
                                        if (old != null) {
                                            if (!mount.enabled) {
                                                library.removeAll {
                                                    it.sourceLabel == webDavSourceLabel(old, isPrimary = false)
                                                }
                                                if (library.isNotEmpty()) store.saveLibrarySnapshot(library.toList())
                                            }
                                            store.extraWebDavMounts[index] = mount
                                            persist()
                                            settingsTick++
                                            notice = if (mount.enabled) "挂载已保存，正在重新扫描…" else "挂载已停用"
                                            if (mount.enabled) scanLibrary()
                                        }
                                    },
                                    onUpdateExtraMediaServer = { index, mount ->
                                        val old = store.extraMediaServers.getOrNull(index)
                                        if (old != null) {
                                            if (!mount.enabled) {
                                                library.removeAll {
                                                    it.sourceLabel == mediaServerSourceLabel(old, isPrimary = false)
                                                }
                                                if (library.isNotEmpty()) store.saveLibrarySnapshot(library.toList())
                                            }
                                            store.extraMediaServers[index] = mount
                                            persist()
                                            settingsTick++
                                            notice = if (mount.enabled) "挂载已保存，正在重新扫描…" else "挂载已停用"
                                            if (mount.enabled) scanLibrary()
                                        }
                                    },
                                    onDeleteExtraWebDav = { index ->
                                        val mount = store.extraWebDavMounts.getOrNull(index)
                                        if (mount != null) {
                                            library.removeAll {
                                                it.sourceLabel == webDavSourceLabel(mount, isPrimary = false)
                                            }
                                            store.extraWebDavMounts.removeAt(index)
                                            persist()
                                            notice = "已删除挂载"
                                        }
                                    },
                                    onDeleteExtraMediaServer = { index ->
                                        val mount = store.extraMediaServers.getOrNull(index)
                                        if (mount != null) {
                                            library.removeAll {
                                                it.sourceLabel == mediaServerSourceLabel(mount, isPrimary = false)
                                            }
                                            store.extraMediaServers.removeAt(index)
                                            persist()
                                            notice = "已删除挂载"
                                        }
                                    },
                                    onAddLocalMount = { mount ->
                                        store.saveLocalMount(mount)
                                        persist()
                                        settingsTick++
                                        notice = "本地挂载已添加，正在扫描影视库…"
                                        scanLibrary()
                                    },
                                    onUpdateLocalMount = { index, mount ->
                                        val old = store.localMounts.getOrNull(index)
                                        if (old != null) {
                                            if (!mount.enabled) {
                                                library.removeAll {
                                                    it.sourceLabel == localSourceLabel(old)
                                                }
                                                if (library.isNotEmpty()) store.saveLibrarySnapshot(library.toList())
                                            }
                                            store.localMounts[index] = mount
                                            persist()
                                            settingsTick++
                                            notice = if (mount.enabled) "挂载已启用，正在重新扫描…" else "挂载已停用"
                                            if (mount.enabled) scanLibrary()
                                        }
                                    },
                                    onDeleteLocalMount = { index ->
                                        val mount = store.localMounts.getOrNull(index)
                                        if (mount != null) {
                                            library.removeAll {
                                                it.sourceLabel == localSourceLabel(mount)
                                            }
                                            if (library.isNotEmpty()) store.saveLibrarySnapshot(library.toList())
                                            store.localMounts.removeAt(index)
                                            persist()
                                            settingsTick++
                                            notice = "已删除本地挂载"
                                        }
                                    },
                                    aiContext = buildString {
                                        val titles = library.take(60).joinToString("、") { it.title }
                                        if (titles.isNotBlank()) append("用户影视库已有影片：").append(titles).append("。")
                                        val names = mergedChannels.take(40).joinToString("、") { it.name }
                                        if (names.isNotBlank()) append("用户直播频道示例：").append(names).append("。")
                                    },
                                    subscriptions = subscriptions,
                                    channelCount = channels.size,
                                    refreshing = refreshingSubs,
                                    onAddSubscription = { name, url ->
                                        subscriptions.removeAll { it.url.equals(url, true) }
                                        subscriptions.add(0, MobileSubscription(UUID.randomUUID().toString().take(8), name, url, true))
                                        persist()
                                        reloadSubscriptions()
                                    },
                                    onToggleSubscription = { sub ->
                                        val idx = subscriptions.indexOfFirst { it.id == sub.id }
                                        if (idx >= 0) {
                                            subscriptions[idx] = sub.copy(enabled = !sub.enabled)
                                            persist()
                                            reloadSubscriptions()
                                        }
                                    },
                                    onDeleteSubscription = { sub ->
                                        subscriptions.removeAll { it.id == sub.id }
                                        persist()
                                        if (subscriptions.none { it.enabled }) { channels.clear(); channelsVersion++ } else reloadSubscriptions()
                                    },
                                    onRefreshSubscriptions = { reloadSubscriptions() },
                                    onUpdateSubscription = { updated ->
                                        val idx = subscriptions.indexOfFirst { it.id == updated.id }
                                        if (idx >= 0) {
                                            subscriptions[idx] = updated
                                            persist()
                                            reloadSubscriptions()
                                        }
                                    },
                                    onMoveSubscription = { sub, delta ->
                                        val idx = subscriptions.indexOfFirst { it.id == sub.id }
                                        val target = idx + delta
                                        if (idx >= 0 && target in subscriptions.indices) {
                                            val moved = subscriptions.removeAt(idx)
                                            subscriptions.add(target, moved)
                                            persist()
                                            settingsTick++
                                            notice = "订阅顺序已调整，靠前来源线路优先"
                                        }
                                    },
                                    store = store,
                                    scanning = scanningLibrary,
                                    onScanLibrary = { scanLibrary() },
                                    onNotice = { notice = it },
                                    onPersist = { persist() },
                                    securityRevealed = securityRevealed,
                                    onRevealSecurity = { securityRevealed = true },
                                    protectedEnabled = protectedEnabled,
                                    onProtectedEnabled = { enabled ->
                                        protectedEnabled = enabled
                                        if (!enabled) {
                                            securityUnlocked = false
                                        } else {
                                            val protectedKeys = mergedChannels
                                                .filter { protectedGroups.contains(it.group.trim()) || isSensitiveGroup(it.group) }
                                                .map { it.key }.toSet()
                                            history.removeAll { protectedKeys.contains(it.refId) }
                                            favoriteKeys.removeAll { protectedKeys.contains(it) }
                                        }
                                        persist()
                                    },
                                    protectedGroups = protectedGroups,
                                    allGroups = channels.map { it.group }.distinct().sorted(),
                                    onToggleProtectedGroup = { group ->
                                        if (protectedGroups.contains(group)) {
                                            protectedGroups.remove(group)
                                        } else {
                                            protectedGroups.add(group)
                                            val protectedKeys = mergedChannels
                                                .filter { it.group.trim() == group }
                                                .map { it.key }.toSet()
                                            history.removeAll { protectedKeys.contains(it.refId) }
                                            favoriteKeys.removeAll { protectedKeys.contains(it) }
                                        }
                                        persist()
                                    },
                                    hasPassword = hasPassword,
                                    securityUnlocked = securityUnlocked,
                                    onPasswordAction = { purpose -> passwordPurpose = purpose },
                                    onUnlockDirect = {
                                        securityUnlocked = true
                                        tabName = MobileTab.LIVE.name
                                        notice = "已解锁，受保护频道已在直播中显示"
                                    },
                                    onLock = { securityUnlocked = false; notice = "已上锁" },
                                    onResetConfig = {
                                        persist(force = true)
                                        notice = "配置已按当前内容重新保存"
                                    },
                                    onPlaybackSettingsChanged = { applyPlaybackSettings() },
                                    scanProgressText = scanProgressText,
                                    onCancelScan = {
                                        scanCancelRequested = true
                                        notice = "正在停止扫描，已发现的资源会保留显示"
                                    }
                                )
                            }
                        }

                          }
                        notice?.let { text ->
                            Text(
                                text, color = glass.textPrimary, fontSize = 13.sp,
                                modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter)
                                    .padding(horizontal = 14.dp)
                                    .padding(bottom = 92.dp)
                                    .buluskyGlassSurface(glass, 14.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }

                        // 底栏五按钮带真实图标，收藏居中（手机/平板一致，沉浸播放时整栏隐藏）
                        NavigationBar(
                            containerColor = Color.Transparent,
                            tonalElevation = 0.dp,
                            modifier = Modifier.align(Alignment.BottomCenter)
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                .buluskyGlassSurface(glass, 26.dp)
                                .navigationBarsPadding()
                        ) {
                            MobileTab.entries.forEach { item ->
                                NavigationBarItem(
                                    selected = tab == item,
                                    onClick = { tabName = item.name },
                                    icon = {
                                        Icon(
                                            painter = painterResource(id = item.iconRes),
                                            contentDescription = item.label,
                                            tint = if (tab == item) glass.accent else glass.textSecondary
                                        )
                                    },
                                    label = { Text(item.label) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = glass.accent,
                                        selectedTextColor = glass.textPrimary,
                                        indicatorColor = glass.accent.copy(alpha = 0.18f),
                                        unselectedIconColor = glass.textSecondary,
                                        unselectedTextColor = glass.textSecondary
                                    )
                                )
                            }
                        }
                    }
                }

                if (showSplash) {
                    SplashOverlay { showSplash = false }
                }
            }
        }
    }

    // 线路切换
    routeDialogKey?.let { key ->
        val merged = mergedChannels.firstOrNull { it.key == key }
        if (merged != null) {
            AlertDialog(
                containerColor = if (glass.dark) Color(0xFF1C2331) else Color.White,
                titleContentColor = glass.textPrimary,
                textContentColor = glass.textPrimary,
                onDismissRequest = { routeDialogKey = null },
                title = { Text("${merged.name} · 切换线路") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        merged.routes.forEachIndexed { index, route ->
                            val pruned = store.isRoutePruned(route.url)
                            TextButton(
                                onClick = {
                                    routeDialogKey = null
                                    tabName = MobileTab.LIVE.name
                                    playRoute(route, merged)
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    "线路 ${index + 1}" +
                                        (if (route.url == playingRouteUrl) "（正在播放）" else "") +
                                        (if (pruned) "（近期不可用）" else ""),
                                    color = glass.textPrimary
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { routeDialogKey = null }) { Text("关闭") }
                }
            )
        } else {
            routeDialogKey = null
        }
    }

    // 密码：设置/修改/清除/解锁（密码可选，未设置时不强制）
    passwordPurpose?.let { purpose ->
        PasswordDialog(
            purpose = purpose,
            onDismiss = { passwordPurpose = null },
            onSubmit = { oldInput, input ->
                when (purpose) {
                    PasswordPurpose.UNLOCK -> {
                        if (SecurityUtils.verifyPassword(input, store.passwordHash)) {
                            securityUnlocked = true
                            passwordPurpose = null
                            tabName = MobileTab.LIVE.name
                            notice = "已解锁，受保护频道已在直播中显示"
                            null
                        } else "密码错误，请重试"
                    }
                    PasswordPurpose.CHANGE -> {
                        when {
                            !SecurityUtils.verifyPassword(oldInput, store.passwordHash) ->
                                "旧密码错误，未修改"
                            input.length < 4 -> "新密码至少需要 4 位"
                            else -> {
                                store.passwordHash = SecurityUtils.hashPassword(input)
                                hasPassword = true
                                persist()
                                passwordPurpose = null
                                notice = "密码已修改"
                                null
                            }
                        }
                    }
                    PasswordPurpose.SET -> {
                        if (input.length < 4) "密码至少需要 4 位"
                        else {
                            store.passwordHash = SecurityUtils.hashPassword(input)
                            hasPassword = true
                            persist()
                            passwordPurpose = null
                            notice = "密码已设置"
                            null
                        }
                    }
                    PasswordPurpose.CLEAR -> {
                        if (SecurityUtils.verifyPassword(input, store.passwordHash)) {
                            store.passwordHash = ""
                            hasPassword = false
                            persist()
                            passwordPurpose = null
                            notice = "密码已清除"
                            null
                        } else "密码错误，请重试"
                    }
                }
            }
        )
    }
    // 扫码导入 / 同步确认（设置与影视库入口共用）
    if (scanOpen) {
        QrScanDialog(onDismiss = { scanOpen = false }, onResult = { onScanResult(it) })
    }
    pendingMount?.let { parsed ->
        MountImportPreviewDialog(
            glass = glass,
            parsed = parsed,
            onDismiss = { pendingMount = null },
            onSaveWebDav = { mount ->
                store.saveImportedWebDav(mount)
                pendingMount = null
                persist()
                settingsTick++
                notice = "挂载已保存，正在扫描影视库…"
                scanLibrary()
            },
            onSaveMediaServer = { mount ->
                store.saveImportedMediaServer(mount)
                pendingMount = null
                persist()
                settingsTick++
                notice = "${mount.type} 登录成功，正在同步影视库…"
                scanLibrary()
            },
            onSaveSubscription = { name, url ->
                subscriptions.removeAll { it.url.equals(url, true) }
                subscriptions.add(0, MobileSubscription(UUID.randomUUID().toString().take(8), name, url, true))
                pendingMount = null
                persist()
                notice = "订阅已添加，正在更新…"
                reloadSubscriptions()
            }
        )
    }
    pendingCrossScreen?.let { target ->
        CrossScreenInputDialog(
            glass = glass,
            target = target,
            onDismiss = { pendingCrossScreen = null },
            onNotice = { notice = it }
        )
    }
    pendingSync?.let { target ->
        SyncConfirmDialog(
            glass = glass,
            target = target,
            counts = BuluskySyncClient.counts(store),
            busy = syncBusy,
            resultText = syncResult,
            onConfirm = { pushSync(target) },
            onDismiss = { if (!syncBusy) pendingSync = null }
        )
    }

}


/** 影视库来源标签：主槽保持旧标签（兼容已有快照），额外挂载带名称区分。 */
private fun webDavSourceLabel(mount: WebDavMount, isPrimary: Boolean): String =
    if (isPrimary) "WebDAV" else "WebDAV·" + mount.name.ifBlank { hostLabel(mount.serverUrl) }

private fun mediaServerSourceLabel(mount: MediaServerMount, isPrimary: Boolean): String =
    if (isPrimary) mount.type else mount.type + "·" + mount.name.ifBlank { hostLabel(mount.serverUrl) }

private fun localSourceLabel(mount: LocalMount): String =
    "本地·" + mount.name.ifBlank { "文件夹" }

private fun hostLabel(serverUrl: String): String =
    serverUrl.removePrefix("http://").removePrefix("https://").trimEnd('/').ifBlank { "挂载" }

@Composable
private fun SplashOverlay(onFinished: () -> Unit) {
    // 图标先入，随后 B-u-l-u-s-k-y 整字依次出现（与 TV 同一套 3D logo
    // 实测裁切区间，禁止半个字母显现）；点按可跳过（v16 组C）。
    val slices = listOf(
        0.000f to 0.271f, // 图标
        0.319f to 0.422f, // B
        0.430f to 0.530f, // u
        0.542f to 0.584f, // l
        0.594f to 0.695f, // u
        0.702f to 0.786f, // s
        0.793f to 0.894f, // k
        0.894f to 1.000f  // y
    )
    val progress = remember { Animatable(0f) }
    val overlayAlpha = remember { Animatable(1f) }
    var finished by remember { mutableStateOf(false) }
    fun finishOnce() {
        if (!finished) {
            finished = true
            onFinished()
        }
    }
    LaunchedEffect(Unit) {
        // 先让系统 Splash 稳定显示图标，再放行并开始整字动画，
        // 避免首帧组合/扫描重活占用主线程时动画按时间跳完看不见。
        delay(420L)
        MobileSplashGate.overlayReady = true
        delay(80L)
        val easeOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
        progress.animateTo(1f, tween(1600, easing = easeOut))
        delay(350L)
        overlayAlpha.animateTo(0f, tween(450, easing = CubicBezierEasing(0.55f, 0f, 0.55f, 0.2f)))
        finishOnce()
    }
    Box(
        modifier = Modifier.fillMaxSize().alpha(overlayAlpha.value).background(Color(0xFF040814))
            .clickable { finishOnce() },
        contentAlignment = Alignment.Center
    ) {
        // 离散时隙：图标→B→u→l→u→s→k→y，每时隙只淡入一个完整字母，
        // 无位移/缩放/连续裁切，无底衬无接缝，宽度随屏不裁右侧 y。
        Box(modifier = Modifier.fillMaxWidth(0.84f).widthIn(max = 360.dp)) {
            slices.forEachIndexed { index, (startFrac, endFrac) ->
                val slotStart = index / slices.size.toFloat()
                val slotFade = 0.6f / slices.size
                val alpha = ((progress.value - slotStart) / slotFade).coerceIn(0f, 1f)
                Image(
                    painter = painterResource(id = R.drawable.bulusky_logo_3d),
                    contentDescription = if (index == 0) "Bulusky" else null,
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth()
                        .graphicsLayer { this.alpha = alpha }
                        .drawWithContent {
                            clipRect(
                                left = size.width * startFrac, top = 0f,
                                right = size.width * endFrac, bottom = size.height
                            ) { this@drawWithContent.drawContent() }
                        }
                )
            }
        }
    }
}

@Composable
private fun PlayerSurface(
    adapter: Media3PlayerAdapter,
    modifier: Modifier = Modifier,
    resizeModeName: String = "填充"
) {
    AndroidView(
        modifier = modifier.background(Color.Black),
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = when (resizeModeName) {
                    "适应" -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    "拉伸" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                    else -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                }
                player = adapter.getOrCreatePlayer()
            }
        },
        update = { view ->
            view.resizeMode = when (resizeModeName) {
                "适应" -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                "拉伸" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                else -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            }
            val current = adapter.getOrCreatePlayer()
            if (view.player != current) view.player = current
        },
        onRelease = { view -> view.player = null }
    )
}

@Composable
private fun PasswordDialog(
    purpose: PasswordPurpose,
    onDismiss: () -> Unit,
    onSubmit: (oldInput: String, input: String) -> String?
) {
    var oldInput by remember { mutableStateOf("") }
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val title = when (purpose) {
        PasswordPurpose.UNLOCK -> "解锁受保护频道"
        PasswordPurpose.SET -> "设置密码"
        PasswordPurpose.CHANGE -> "修改密码"
        PasswordPurpose.CLEAR -> "清除密码"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (purpose == PasswordPurpose.CHANGE) {
                    OutlinedTextField(
                        value = oldInput,
                        onValueChange = { oldInput = it },
                        label = { Text("旧密码（修改前必须验证）") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text(if (purpose == PasswordPurpose.SET || purpose == PasswordPurpose.CHANGE) "新密码（至少 4 位）" else "请输入密码") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                error?.let { Text(it, color = Color(0xFFF28B82), fontSize = 13.sp) }
            }
        },
        confirmButton = {
            Button(onClick = { error = onSubmit(oldInput, input) }) { Text("确认") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun SectionTitle(text: String, glass: GlassState) {
    Text(text, color = glass.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

@Composable
private fun EmptyState(
    glass: GlassState,
    title: String,
    actionLabel: String,
    subtitle: String = "",
    secondaryLabel: String = "",
    onSecondary: (() -> Unit)? = null,
    onAction: () -> Unit
) {
    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Image(
                painter = painterResource(id = R.drawable.bulusky_icon_3d),
                contentDescription = "Bulusky",
                modifier = Modifier.size(72.dp)
            )
            Text(title, color = glass.textSecondary, fontSize = 15.sp)
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = glass.textSecondary, fontSize = 13.sp)
            }
            Button(onClick = onAction) { Text(actionLabel) }
            if (secondaryLabel.isNotBlank() && onSecondary != null) {
                TextButton(onClick = onSecondary) { Text(secondaryLabel, color = glass.accent) }
            }
        }
    }
}

@Composable
private fun ChannelRow(
    merged: MergedChannel,
    glass: GlassState,
    selected: Boolean,
    favorite: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: (() -> Unit)?,
    onShowRoutes: (() -> Unit)?,
    epgText: String = "",
    epgProgress: Float? = null
) {
    val context = LocalContext.current
    var logo by remember(merged.logoUrl) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(merged.logoUrl) {
        if (merged.logoUrl.isNotBlank()) {
            logo = MobilePosterLoader.load(context, merged.logoUrl, merged.routes.firstOrNull()?.headers.orEmpty())
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp)
            // 行内不再逐行 hazeEffect（长列表性能 + 采样源已是内容层）：
            // 整表一层采样，行只用低透明度面区分（v16 组C）。
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (selected) glass.accent.copy(alpha = 0.14f)
                else Color.White.copy(alpha = if (glass.dark) 0.05f else 0.55f)
            )
            .clickable { onPlay() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val bmp = logo
        if (bmp != null) {
            // tvg-logo 台标（真实订阅数据；无台标走首字占位，不造假图）
            Image(bitmap = bmp.asImageBitmap(), contentDescription = merged.name,
                contentScale = ContentScale.Fit, modifier = Modifier.size(40.dp))
            Spacer(Modifier.width(10.dp))
        } else {
            Box(
                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp))
                    .background(glass.accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    merged.name.trim().take(1).ifBlank { "台" },
                    color = glass.accent, fontSize = 16.sp, fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.width(10.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(merged.name, color = if (selected) glass.accent else glass.textPrimary,
                fontSize = 15.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(merged.group, if (merged.routes.size > 1) "${merged.routes.size} 条线路" else "")
                    .filter { it.isNotBlank() }.joinToString(" · "),
                color = glass.textSecondary, fontSize = 12.sp, maxLines = 1
            )
            if (epgText.isNotBlank()) {
                Text(
                    epgText, color = glass.accent, fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (epgProgress != null) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(top = 3.dp).height(3.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth(epgProgress.coerceIn(0f, 1f))
                                .fillMaxHeight().background(glass.accent)
                        )
                    }
                }
            }
        }
        if (onShowRoutes != null && merged.routes.size > 1) {
            TextButton(onClick = onShowRoutes) { Text("线路", color = glass.textSecondary) }
        }
        if (onToggleFavorite != null) {
            IconButton(onClick = onToggleFavorite) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_tab_favorite),
                    contentDescription = if (favorite) "取消喜欢" else "喜欢",
                    tint = if (favorite) glass.accent else glass.textSecondary,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun LiveTab(
    glass: GlassState,
    dual: Boolean,
    playerAdapter: Media3PlayerAdapter,
    nowPlaying: NowPlaying?,
    categories: List<String>,
    selectedCategory: String,
    onCategory: (String) -> Unit,
    subOptions: List<String> = emptyList(),
    selectedSub: String = "",
    onSubCategory: (String) -> Unit = {},
    channels: List<MergedChannel>,
    selectedKey: String?,
    favoriteKeys: List<String>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    hasSubscriptions: Boolean,
    onboardingEmpty: Boolean = false,
    onScanSync: () -> Unit = {},
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onGoSettings: () -> Unit,
    onPlay: (MergedChannel) -> Unit,
    onToggleFavorite: (MergedChannel) -> Unit,
    onShowRoutes: (MergedChannel) -> Unit,
    onFullscreen: () -> Unit,
    epgTextOf: (MergedChannel) -> String = { "" },
    epgProgressOf: (MergedChannel) -> Float? = { null },
    onNotice: (String) -> Unit = {},
    resizeModeName: String = "填充",
    onCycleResizeMode: (() -> Unit)? = null,
    onPip: (() -> Unit)? = null,
    isCurrentFavorite: Boolean = false,
    onToggleCurrentFavorite: (() -> Unit)? = null
) {
    val categoryRow: @Composable () -> Unit = {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            items(categories, key = { it }) { category ->
                BuluskyGlassCapsule(glass = glass, 
                    selected = selectedCategory == category,
                    onClick = { onCategory(category) },
                    label = category
                )
            }
            item {
                TextButton(onClick = onRefresh) {
                    Text(if (refreshing) "更新中…" else "刷新订阅", color = glass.accent)
                }
            }
        }
        // 国家/语言二级钻取（只列真实命中的选项；点已选二级项取消钻取）
        if (subOptions.isNotEmpty()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp)
            ) {
                items(subOptions, key = { it }) { sub ->
                    BuluskyGlassCapsule(
                        glass = glass,
                        selected = selectedSub == sub,
                        onClick = { onSubCategory(if (selectedSub == sub) "" else sub) },
                        label = sub
                    )
                }
            }
        }
    }
    val channelList: @Composable (Modifier) -> Unit = { modifier ->
        if (channels.isEmpty()) {
            Box(modifier = modifier.padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (onboardingEmpty) {
                        // 首次使用：突出扫码同步/导入（扫挂载码导入，或扫其他设备二维码同步），
                        // 手动添加为次入口；不造假频道（v16 F）。
                        Image(
                            painter = painterResource(id = R.drawable.bulusky_icon_3d),
                            contentDescription = "Bulusky",
                            modifier = Modifier.size(72.dp)
                        )
                        Text("还没有直播源和影视挂载", color = glass.textPrimary, fontSize = 16.sp,
                            fontWeight = FontWeight.Bold)
                        Text("扫挂载码直接导入，或扫其他 Bulusky 设备二维码同步本机数据",
                            color = glass.textSecondary, fontSize = 13.sp)
                        Button(onClick = onScanSync) { Text("扫码同步 / 导入") }
                        TextButton(onClick = onGoSettings) {
                            Text("手动添加订阅", color = glass.accent)
                        }
                    } else {
                        Text(
                            if (hasSubscriptions) "该分类下暂无频道" else "尚未添加订阅",
                            color = glass.textSecondary, fontSize = 15.sp
                        )
                        Button(onClick = if (hasSubscriptions) onRefresh else onGoSettings) {
                            Text(if (hasSubscriptions) "刷新订阅" else "添加订阅")
                        }
                    }
                }
            }
        } else {
            LazyColumn(state = listState, modifier = modifier) {
                items(channels, key = { it.key }) { merged ->
                    ChannelRow(
                        merged = merged, glass = glass,
                        selected = merged.key == selectedKey,
                        favorite = favoriteKeys.contains(merged.key),
                        onPlay = { onPlay(merged) },
                        onToggleFavorite = { onToggleFavorite(merged) },
                        onShowRoutes = { onShowRoutes(merged) },
                        epgText = epgTextOf(merged),
                        epgProgress = epgProgressOf(merged)
                    )
                }
                item { Spacer(Modifier.height(14.dp)) }
            }
        }
    }
    val playerPane: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier = modifier) {
            Box(
                // 画面全出血贴边，不再圆角矩形面板（v16 组C/D）
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                    .background(Color.Black)
            ) {
                if (nowPlaying != null) {
                    PlayerSurface(playerAdapter, Modifier.fillMaxSize(), resizeModeName)
                    PlayerControlsOverlay(
                        adapter = playerAdapter,
                        isLiveHint = nowPlaying.kind == "live",
                        onFullscreen = onFullscreen,
                        onNotice = onNotice,
                        glass = glass,
                        isFavorite = isCurrentFavorite,
                        onToggleFavorite = onToggleCurrentFavorite,
                        onPip = onPip,
                        resizeModeName = resizeModeName,
                        onCycleResizeMode = onCycleResizeMode
                    )
                }
            }
            if (nowPlaying != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(nowPlaying.title, color = glass.textPrimary, fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f))
                    val playingEpg = channels.firstOrNull { it.key == selectedKey }
                        ?.let { epgTextOf(it) }.orEmpty()
                    if (playingEpg.isNotBlank()) {
                        Text(playingEpg, color = glass.accent, fontSize = 12.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }

    if (dual) {
        // 展开双栏：左列表、右播放/详情
        Row(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.weight(0.42f).fillMaxHeight()) {
                categoryRow()
                channelList(Modifier.weight(1f).fillMaxWidth())
            }
            Column(
                modifier = Modifier.weight(0.58f).fillMaxHeight()
                    .padding(start = 6.dp, end = 16.dp, top = 8.dp)
            ) {
                if (nowPlaying != null) playerPane(Modifier.fillMaxWidth())
                val selected = channels.firstOrNull { it.key == selectedKey }
                if (selected != null) {
                    Text(
                        listOf(selected.group, "${selected.routes.size} 条线路").joinToString(" · "),
                        color = glass.textSecondary, fontSize = 13.sp
                    )
                    val epgText = epgTextOf(selected)
                    if (epgText.isNotBlank()) {
                        Text(epgText, color = glass.accent, fontSize = 13.sp)
                    }
                }
            }
        }
    } else {
        // 手机竖屏：没播放不预留黑播放区；空状态整屏居中，
        // 有频道时分类悬浮行 + 列表整屏连续，播放后顶部 16:9 预览。
        Column(modifier = Modifier.fillMaxSize()) {
            if (nowPlaying != null) playerPane(Modifier.fillMaxWidth())
            if (channels.isNotEmpty()) categoryRow()
            channelList(Modifier.weight(1f).fillMaxWidth())
        }
    }
}

@Composable
private fun LibraryTab(
    glass: GlassState,
    dual: Boolean,
    widthDp: Int,
    items: List<LibraryEntry>,
    sourceFilter: String,
    onSourceFilter: (String) -> Unit,
    selected: LibraryEntry?,
    detailOpen: Boolean,
    likedIds: List<String>,
    scanning: Boolean,
    onRefresh: () -> Unit,
    onScanImport: () -> Unit,
    onboardingEmpty: Boolean = false,
    onGoSettings: () -> Unit,
    onSelect: (LibraryEntry) -> Unit,
    onCloseDetail: () -> Unit,
    onToggleLike: (LibraryEntry) -> Unit,
    onPlay: (String, String, Map<String, String>) -> Unit,
    playerAdapter: Media3PlayerAdapter,
    nowPlaying: NowPlaying?,
    onFullscreen: () -> Unit,
    onNotice: (String) -> Unit = {},
    resizeModeName: String = "填充",
    onCycleResizeMode: (() -> Unit)? = null,
    onPip: (() -> Unit)? = null,
    episodes: List<LibraryEpisode> = emptyList(),
    currentEpisodeIndex: Int = -1,
    onPlayEpisode: ((Int) -> Unit)? = null,
    isCurrentFavorite: Boolean = false,
    onToggleCurrentFavorite: (() -> Unit)? = null,
    scanProgressText: String? = null,
    onCancelScan: (() -> Unit)? = null,
    resumePositionMs: Long = 0L,
    related: List<LibraryEntry> = emptyList(),
    onPlayFromStart: ((String, String, Map<String, String>) -> Unit)? = null
) {
    val sources = remember(items) {
        listOf("全部") + items.map { it.sourceLabel }.filter { it.isNotBlank() }.distinct()
    }
    val filtered = if (sourceFilter == "全部") items else items.filter { it.sourceLabel == sourceFilter }

    if (!dual && detailOpen && selected != null) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (nowPlaying?.kind == "library") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
                        .aspectRatio(16f / 9f).background(Color.Black)
                ) {
                    PlayerSurface(playerAdapter, Modifier.fillMaxSize(), resizeModeName)
                    PlayerControlsOverlay(
                        adapter = playerAdapter,
                        isLiveHint = false,
                        onFullscreen = onFullscreen,
                        onNotice = onNotice,
                        glass = glass,
                        episodes = episodes,
                        currentEpisodeIndex = currentEpisodeIndex,
                        onPlayEpisode = onPlayEpisode,
                        isFavorite = isCurrentFavorite,
                        onToggleFavorite = onToggleCurrentFavorite,
                        onPip = onPip,
                        resizeModeName = resizeModeName,
                        onCycleResizeMode = onCycleResizeMode
                    )
                }
            }
            LibraryDetailPane(
                entry = selected, glass = glass,
                liked = libraryEntryLiked(selected, likedIds),
                onToggleLike = { onToggleLike(selected) },
                onPlay = onPlay, onClose = onCloseDetail,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                resumePositionMs = resumePositionMs,
                onPlayFromStart = onPlayFromStart,
                related = related,
                onSelectRelated = onSelect
            )
        }
        return
    }

    val gridPane: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier = modifier) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                items(sources, key = { it }) { source ->
                    BuluskyGlassCapsule(glass = glass, 
                        selected = sourceFilter == source,
                        onClick = { onSourceFilter(source) },
                        label = source
                    )
                }
                item {
                    TextButton(onClick = onRefresh) {
                        Text(if (scanning) "扫描中…" else "刷新扫描", color = glass.accent)
                    }
                }
                item {
                    TextButton(onClick = onScanImport) {
                        Text("扫码导入", color = glass.accent)
                    }
                }
                item {
                    TextButton(onClick = onGoSettings) {
                        Text("添加挂载", color = glass.accent)
                    }
                }
            }
            if (scanning && scanProgressText != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(scanProgressText, color = glass.accent, fontSize = 13.sp,
                        modifier = Modifier.weight(1f))
                    if (onCancelScan != null) {
                        TextButton(onClick = onCancelScan) {
                            Text("停止扫描", color = Color(0xFFF28B82))
                        }
                    }
                }
            }
            if (filtered.isEmpty()) {
                if (onboardingEmpty) {
                    EmptyState(
                        glass,
                        "还没有直播源和影视挂载",
                        "扫码同步 / 导入",
                        subtitle = "扫挂载码直接导入，或扫其他 Bulusky 设备二维码同步本机数据",
                        secondaryLabel = "手动添加挂载",
                        onSecondary = onGoSettings
                    ) { onScanImport() }
                } else {
                    EmptyState(glass, "暂无影视资源，请挂载 WebDAV、媒体服务器或本地文件夹", "前往设置挂载") { onGoSettings() }
                }
            } else {
                // Hero 轮播：真实海报条目最新 5 部，无海报时整行隐藏（v16 E1）
                LibraryHeroCarousel(
                    items = filtered,
                    glass = glass,
                    onSelect = onSelect,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
                )
                LibraryPosterGrid(
                    items = filtered,
                    columns = posterColumnsFor(widthDp, dual),
                    glass = glass,
                    selectedId = selected?.id,
                    onSelect = onSelect,
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp)
                )
            }
        }
    }

    if (dual) {
        Row(modifier = Modifier.fillMaxSize()) {
            gridPane(Modifier.weight(0.58f).fillMaxHeight())
            Box(modifier = Modifier.weight(0.42f).fillMaxHeight()) {
                if (selected != null) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (nowPlaying?.kind == "library") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
                                    .aspectRatio(16f / 9f).background(Color.Black)
                            ) {
                                PlayerSurface(playerAdapter, Modifier.fillMaxSize(), resizeModeName)
                                PlayerControlsOverlay(
                                    adapter = playerAdapter,
                                    isLiveHint = false,
                                    onFullscreen = onFullscreen,
                                    onNotice = onNotice,
                                    glass = glass,
                                    episodes = episodes,
                                    currentEpisodeIndex = currentEpisodeIndex,
                                    onPlayEpisode = onPlayEpisode,
                                    isFavorite = isCurrentFavorite,
                                    onToggleFavorite = onToggleCurrentFavorite,
                                    onPip = onPip,
                                    resizeModeName = resizeModeName,
                                    onCycleResizeMode = onCycleResizeMode
                                )
                            }
                        }
                        LibraryDetailPane(
                            entry = selected, glass = glass,
                            liked = libraryEntryLiked(selected, likedIds),
                            onToggleLike = { onToggleLike(selected) },
                            onPlay = onPlay, onClose = null,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            resumePositionMs = resumePositionMs,
                            onPlayFromStart = onPlayFromStart,
                            related = related,
                            onSelectRelated = onSelect
                        )
                    }
                } else {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text("选择左侧影片查看详情", color = glass.textSecondary, fontSize = 14.sp)
                    }
                }
            }
        }
    } else {
        gridPane(Modifier.fillMaxSize())
    }
}

/**
 * 收藏页（底栏居中）：旧首页/我的内容归宿——继续观看（带续播位置）、
 * 喜欢的频道、喜欢的影片，数据与入口不丢。
 */
@Composable
private fun FavoritesTab(
    glass: GlassState,
    history: List<HistoryEntry>,
    favoriteLive: List<MergedChannel>,
    likedLibrary: List<LibraryEntry>,
    library: List<LibraryEntry> = emptyList(),
    onClearHistory: () -> Unit,
    onDeleteHistory: (HistoryEntry) -> Unit = {},
    onPlayLive: (MergedChannel) -> Unit,
    onOpenLibrary: (LibraryEntry) -> Unit,
    onToggleFavoriteLive: ((MergedChannel) -> Unit)? = null,
    onShowRoutes: ((MergedChannel) -> Unit)? = null,
    onGoLive: (() -> Unit)? = null,
    onGoLibrary: (() -> Unit)? = null,
    onPlayHistory: (HistoryEntry) -> Unit
) {
    if (history.isEmpty() && favoriteLive.isEmpty() && likedLibrary.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("暂无收藏与历史", color = glass.textPrimary, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold)
                Text("播放频道或影片、点喜欢后，将在这里继续观看",
                    color = glass.textSecondary, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onGoLive != null) Button(onClick = onGoLive) { Text("去看直播") }
                    if (onGoLibrary != null) {
                        TextButton(onClick = onGoLibrary) { Text("去影视库", color = glass.accent) }
                    }
                }
            }
        }
        return
    }
    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (history.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(end = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.weight(1f)) { SectionTitle("继续观看", glass) }
                    TextButton(onClick = onClearHistory) { Text("清空", color = glass.textSecondary) }
                }
            }
            itemsIndexed(history, key = { index, it -> "$index-${it.kind}-${it.url}" }) { _, entry ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp)
                        .buluskyGlassSurface(glass, 14.dp)
                        .clickable { onPlayHistory(entry) }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // 海报/台标：优先影视库条目真实海报+鉴权头，回退历史存的 posterUrl
                    val libEntry = if (entry.kind == "library") {
                        library.firstOrNull { libraryIdMatches(it.id, entry.refId) }
                    } else null
                    HistoryPosterImage(
                        posterUrl = libEntry?.posterUrl?.ifBlank { entry.posterUrl } ?: entry.posterUrl,
                        posterHeaders = libEntry?.posterHeaders.orEmpty(),
                        title = entry.title,
                        glass = glass,
                        modifier = Modifier.width(44.dp).aspectRatio(2f / 3f)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(entry.title, color = glass.textPrimary, fontSize = 15.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val progress = if (entry.kind == "library" && entry.positionMs > 0L) {
                            val posMin = entry.positionMs / 60000
                            val durMin = entry.durationMs / 60000
                            if (durMin > 0) "影视 · 看到 $posMin/$durMin 分钟" else "影视 · 看到 $posMin 分钟"
                        } else if (entry.kind == "library") "影视" else "直播"
                        Text(progress, color = glass.textSecondary, fontSize = 12.sp)
                        // 观看进度条：真实 position/duration，无时长不画不造假
                        if (entry.kind == "library" && entry.durationMs > 0L && entry.positionMs > 0L) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(top = 5.dp).height(3.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color.White.copy(alpha = 0.14f))
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(
                                            (entry.positionMs.toFloat() / entry.durationMs.toFloat())
                                                .coerceIn(0f, 1f)
                                        )
                                        .fillMaxHeight().background(glass.accent)
                                )
                            }
                        }
                    }
                    Text("播放", color = glass.accent, fontSize = 13.sp)
                    TextButton(onClick = { onDeleteHistory(entry) }) {
                        Text("删除", color = Color(0xFFF28B82), fontSize = 13.sp)
                    }
                }
            }
        }
        if (favoriteLive.isNotEmpty()) {
            item { SectionTitle("喜欢的频道", glass) }
            items(favoriteLive, key = { it.key }) { merged ->
                ChannelRow(merged, glass, selected = false, favorite = true,
                    onPlay = { onPlayLive(merged) },
                    onToggleFavorite = onToggleFavoriteLive?.let { toggle -> { toggle(merged) } },
                    onShowRoutes = onShowRoutes?.let { show -> { show(merged) } })
            }
        }
        if (likedLibrary.isNotEmpty()) {
            item { SectionTitle("喜欢的影片", glass) }
            items(likedLibrary, key = { it.id }) { entry ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp)
                        .buluskyGlassSurface(glass, 14.dp)
                        .clickable { onOpenLibrary(entry) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PosterImage(entry, glass, Modifier.width(44.dp).aspectRatio(2f / 3f))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(entry.title, color = glass.textPrimary, fontSize = 15.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val meta = listOf(entry.year, entry.sourceLabel).filter { it.isNotBlank() }.joinToString(" · ")
                        if (meta.isNotBlank()) Text(meta, color = glass.textSecondary, fontSize = 12.sp)
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

/**
 * 搜索页规格：搜索栏 + 筛选行（分类/排序/类型/地区/年份，选项只来自真实元数据）
 * + 海报网格（评分/季数只显示真实值）；同时覆盖直播频道。
 */
@Composable
private fun SearchTab(
    glass: GlassState,
    dual: Boolean,
    widthDp: Int,
    live: List<MergedChannel>,
    library: List<LibraryEntry>,
    onPlayLive: (MergedChannel) -> Unit,
    onOpenLibrary: (LibraryEntry) -> Unit,
    searchHistory: List<String> = emptyList(),
    onRecordSearch: ((String) -> Unit)? = null,
    onClearSearchHistory: (() -> Unit)? = null
) {
    var query by rememberSaveable { mutableStateOf("") }
    var mediaType by rememberSaveable { mutableStateOf("全部") }
    var sortBy by rememberSaveable { mutableStateOf("最新更新") }
    var genre by rememberSaveable { mutableStateOf("全部类型") }
    var region by rememberSaveable { mutableStateOf("全部地区") }
    var year by rememberSaveable { mutableStateOf("全部年份") }

    val mediaTypes = listOf("全部", "电视剧", "电影", "动漫", "综艺", "演唱会", "纪录片")
    val sorts = listOf("最新更新", "最新上映", "影片评分")
    val genres = remember(library) {
        listOf("全部类型") + library.flatMap { it.genres }.distinct().sorted()
    }
    val regions = remember(library) {
        listOf("全部地区") + library.map { it.region }.filter { it.isNotBlank() }.distinct().sorted()
    }
    val years = remember(library) {
        listOf("全部年份") + library.map { it.year }.filter { it.isNotBlank() }.distinct().sortedDescending()
    }

    val q = query.trim()
    LaunchedEffect(q) {
        if (q.length >= 2) {
            delay(1200L)
            onRecordSearch?.invoke(q)
        }
    }
    // 直播命中不因影视分类筛选消失：分类只筛影视，频道始终按关键词显示
    val liveHits = if (q.isBlank()) emptyList()
    else live.filter { it.name.contains(q, true) || it.group.contains(q, true) }
    val libraryHits = library.filter { entry ->
        (q.isBlank() || entry.title.contains(q, true) || entry.overview.contains(q, true) ||
            entry.genres.any { it.contains(q, true) } || entry.region.contains(q, true)) &&
            (mediaType == "全部" || entry.mediaType == mediaType) &&
            (genre == "全部类型" || entry.genres.contains(genre)) &&
            (region == "全部地区" || entry.region == region) &&
            (year == "全部年份" || entry.year == year)
    }.let { filtered ->
        when (sortBy) {
            "最新上映" -> filtered.sortedWith(
                compareByDescending<LibraryEntry> { it.year.toIntOrNull() ?: 0 }
                    .thenByDescending { it.updatedAt }
            )
            "影片评分" -> filtered.sortedByDescending { it.ratingValue }
            else -> filtered.sortedByDescending { it.updatedAt }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("搜索频道或影片") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
        )
        if (query.isBlank() && searchHistory.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("最近搜索", color = glass.textSecondary, fontSize = 12.sp)
                Spacer(Modifier.width(8.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(searchHistory, key = { it }) { term ->
                        BuluskyGlassCapsule(glass = glass, selected = false,
                            onClick = { query = term }, label = term)
                    }
                }
                if (onClearSearchHistory != null) {
                    TextButton(onClick = onClearSearchHistory) {
                        Text("清空", color = glass.textSecondary, fontSize = 12.sp)
                    }
                }
            }
        }
        @Composable
        fun filterRow(options: List<String>, selected: String, onSelect: (String) -> Unit) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp)
            ) {
                items(options, key = { it }) { option ->
                    BuluskyGlassCapsule(glass = glass, 
                        selected = selected == option,
                        onClick = { onSelect(option) },
                        label = option
                    )
                }
            }
        }
        filterRow(mediaTypes, mediaType) { mediaType = it }
        filterRow(sorts, sortBy) { sortBy = it }
        if (genres.size > 1) filterRow(genres, genre) { genre = it }
        if (regions.size > 1) filterRow(regions, region) { region = it }
        if (years.size > 1) filterRow(years, year) { year = it }

        if (liveHits.isEmpty() && libraryHits.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    if (library.isEmpty() && live.isEmpty()) "暂无可搜索内容，请先添加订阅或挂载影视库"
                    else "没有找到相关内容",
                    color = glass.textSecondary, fontSize = 15.sp
                )
            }
            return@Column
        }
        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (liveHits.isNotEmpty()) {
                item { SectionTitle("直播频道", glass) }
                items(liveHits, key = { it.key }) { merged ->
                    ChannelRow(merged, glass, selected = false, favorite = false,
                        onPlay = { onPlayLive(merged) }, onToggleFavorite = null, onShowRoutes = null)
                }
            }
            if (libraryHits.isNotEmpty()) {
                item { SectionTitle("影视", glass) }
                // 按行懒渲染：几万条命中也只组合可见行，不再整表 chunked 一次全画
                val columns = posterColumnsFor(widthDp, dual).coerceAtLeast(2)
                items(
                    libraryHits.chunked(columns),
                    key = { rowItems -> rowItems.firstOrNull()?.id ?: "empty" }
                ) { rowItems ->
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        run {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                rowItems.forEach { entry ->
                                    Column(
                                        modifier = Modifier.weight(1f)
                                            .clickable { onOpenLibrary(entry) }
                                    ) {
                                        PosterImage(
                                            entry, glass,
                                            Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(entry.title, color = glass.textPrimary, fontSize = 13.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val meta = listOf(
                                            entry.year,
                                            if (entry.seasonCount > 0) "共 ${entry.seasonCount} 季" else "",
                                            entry.region
                                        ).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                                        if (meta.isNotBlank()) {
                                            Text(meta, color = glass.textSecondary, fontSize = 11.sp,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                                repeat(columns - rowItems.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun SettingsSection(glass: GlassState, title: String, content: @Composable () -> Unit) {
    // v16 A：设置去卡片堆叠，整屏连续背景上的无框行组（标题+内容），不做板块分割。
    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .buluskyGlassSurface(glass, 24.dp)
            .padding(horizontal = 18.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(title, color = glass.textPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
private fun SettingsTab(
    glass: GlassState,
    glassMode: GlassMode,
    onGlassMode: (GlassMode) -> Unit,
    glassStrength: Float,
    onGlassStrength: (Float) -> Unit,
    onGlassStrengthFinished: () -> Unit,
    onOpenScan: () -> Unit,
    settingsTick: Int,
    onSettingsChanged: () -> Unit,
    epgStatus: String?,
    epgRefreshing: Boolean,
    onRefreshEpg: (Boolean) -> Unit,
    mergeChannels: Boolean,
    onMergeChannels: (Boolean) -> Unit,
    onResyncTrusted: (TrustedDevice) -> Unit,
    onRevokeTrusted: (TrustedDevice) -> Unit,
    onDeleteExtraWebDav: (Int) -> Unit,
    onDeleteExtraMediaServer: (Int) -> Unit,
    onUpdateExtraWebDav: (Int, WebDavMount) -> Unit,
    onUpdateExtraMediaServer: (Int, MediaServerMount) -> Unit,
    onAddLocalMount: (LocalMount) -> Unit = {},
    onUpdateLocalMount: (Int, LocalMount) -> Unit = { _, _ -> },
    onDeleteLocalMount: (Int) -> Unit = {},
    aiContext: String,
    subscriptions: List<MobileSubscription>,
    channelCount: Int,
    refreshing: Boolean,
    onAddSubscription: (String, String) -> Unit,
    onToggleSubscription: (MobileSubscription) -> Unit,
    onDeleteSubscription: (MobileSubscription) -> Unit,
    onRefreshSubscriptions: () -> Unit,
    onUpdateSubscription: (MobileSubscription) -> Unit = {},
    onMoveSubscription: (MobileSubscription, Int) -> Unit = { _, _ -> },
    store: MobileStore,
    scanning: Boolean,
    onScanLibrary: () -> Unit,
    onNotice: (String) -> Unit,
    onPersist: () -> Unit,
    securityRevealed: Boolean,
    onRevealSecurity: () -> Unit,
    protectedEnabled: Boolean,
    onProtectedEnabled: (Boolean) -> Unit,
    protectedGroups: List<String>,
    allGroups: List<String>,
    onToggleProtectedGroup: (String) -> Unit,
    hasPassword: Boolean,
    securityUnlocked: Boolean,
    onPasswordAction: (PasswordPurpose) -> Unit,
    onUnlockDirect: () -> Unit,
    onLock: () -> Unit,
    onResetConfig: () -> Unit,
    onPlaybackSettingsChanged: () -> Unit = {},
    scanProgressText: String? = null,
    onCancelScan: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var subName by remember { mutableStateOf("") }
    var subUrl by remember { mutableStateOf("") }
    var editingSubscriptionId by remember { mutableStateOf<String?>(null) }
    var subIntervalInput by remember(store.subIntervalHours) {
        mutableStateOf(store.subIntervalHours.toString())
    }
    var settingsCategory by rememberSaveable { mutableStateOf("播放与画质") }
    var cacheSizeBytes by remember { mutableLongStateOf(-1L) }
    LaunchedEffect(settingsCategory) {
        if (settingsCategory == "网络与缓存") {
            cacheSizeBytes = withContext(Dispatchers.IO) {
                context.cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            }
        }
    }
    // 挂载表单（图标切换单表单，v20）：8 类型点图标切换同一位置表单，
    // 不再堆叠 WebDAV/媒体服务器/添加三份表单。editingMountKey=null 为新增，
    // mainDav/mainServer/extraDav:<i>/extraServer:<i>/local:<i> 为编辑已挂载，
    // 编辑时自动切到对应类型图标并回填，保存写回原挂载不新增重复。
    var addMountType by remember { mutableStateOf("WebDAV") }
    var addMountName by remember { mutableStateOf("") }
    // 协议/主机/端口分栏（与电视端/跨屏同一矩阵）：地址只填主机，
    // 端口可选、示例常显，不填按类型默认生效并明文显示实际值。
    var addMountScheme by remember { mutableStateOf("http") }
    var addMountUrl by remember { mutableStateOf("") }
    var addMountPort by remember { mutableStateOf("") }
    // 路径默认留空：WebDAV 留空待探测（先 / 后 /dav），Jellyfin
    // 基础路径可选；Emby/飞牛/极空间/绿联无路径字段。
    var addMountPath by remember { mutableStateOf("") }
    // 无路径字段类型编辑/粘贴带入的既有后缀（如 /emby）：不显示
    // 路径框、保存原样保留，避免改名保存把反代后缀弄丢。
    var addMountSuffix by remember { mutableStateOf("") }
    var addMountUser by remember { mutableStateOf("") }
    var addMountPass by remember { mutableStateOf("") }
    var addMountShowPass by remember { mutableStateOf(false) }
    var formVerifyCert by remember { mutableStateOf(true) }
    var editingMountKey by remember { mutableStateOf<String?>(null) }
    var epgUrlInput by remember(store.epgUrl) { mutableStateOf(store.epgUrl) }
    // 智能粘贴：本地解析、打码预览，填入后清空粘贴框，不上报。
    var smartPasteText by remember { mutableStateOf("") }
    fun clearMountForm(type: String) {
        addMountType = type
        addMountScheme = mobileMountSpec(type).defaultScheme
        addMountName = ""; addMountUrl = ""; addMountPort = ""
        addMountPath = ""; addMountSuffix = ""
        addMountUser = ""; addMountPass = ""; addMountShowPass = false
        formVerifyCert = true; smartPasteText = ""
    }
    fun applySmartPasteToForm(parsed: MobileSmartPaste) {
        val targetType = parsed.type.ifEmpty { addMountType }
        if (targetType != addMountType || editingMountKey != null) {
            editingMountKey = null
            clearMountForm(targetType)
        }
        val spec = mobileMountSpec(targetType)
        addMountScheme = if (spec.probeOnly) "smb" else parsed.scheme
        addMountUrl = parsed.host
        addMountPort = parsed.port
        when (spec.pathKind) {
            MobileMountPathKind.WEBDAV,
            MobileMountPathKind.JELLYFIN_BASE -> {
                addMountPath = parsed.path; addMountSuffix = ""
            }
            MobileMountPathKind.SMB_SHARE -> {
                addMountPath = parsed.path.trim('/'); addMountSuffix = ""
            }
            MobileMountPathKind.NONE -> {
                addMountPath = ""; addMountSuffix = parsed.path
            }
        }
        if (parsed.name.isNotEmpty()) addMountName = parsed.name
        // 粘贴无凭据时保留已填账号/密码，禁止空值覆盖。
        if (parsed.username.isNotEmpty()) addMountUser = parsed.username
        if (parsed.password.isNotEmpty()) addMountPass = parsed.password
        smartPasteText = ""
        onNotice("已填入挂载表单，请核对后保存；粘贴内容已清空")
    }
    fun selectMountType(type: String) {
        // 点图标切换表单；编辑中点其他类型即退出编辑、按新增填该类型。
        if (type != addMountType || editingMountKey != null) {
            editingMountKey = null
            clearMountForm(type)
        }
    }
    fun editWebDavForm(key: String, mount: WebDavMount) {
        editingMountKey = key
        addMountType = "WebDAV"
        val parts = mobileMountSplitUrl("WebDAV", mount.serverUrl)
        addMountScheme = parts.scheme; addMountUrl = parts.host
        addMountPort = parts.port
        addMountName = mount.name
        // 路径字段优先；旧数据路径拼在地址里时拆回路径栏不丢失。
        addMountPath = mount.path.ifBlank { parts.path }
        addMountSuffix = ""
        addMountUser = mount.username
        addMountPass = mount.password; addMountShowPass = false
        formVerifyCert = true; smartPasteText = ""
    }
    fun editMediaForm(key: String, mount: MediaServerMount) {
        editingMountKey = key
        addMountType = if (mobileMountTypeSpecs.any { it.type == mount.type }) {
            mount.type
        } else "Emby"
        val parts = mobileMountSplitUrl(addMountType, mount.serverUrl)
        addMountScheme = parts.scheme; addMountUrl = parts.host
        addMountPort = parts.port
        addMountName = mount.name
        // Jellyfin 基础路径拆回路径栏；其余媒体无路径字段，既有
        // 后缀（如 /emby）保留待保存原样拼回，/dav 泄漏丢弃。
        if (addMountType == "Jellyfin") {
            addMountPath = parts.path; addMountSuffix = ""
        } else {
            addMountPath = ""
            addMountSuffix = if (parts.path == "/dav") "" else parts.path
        }
        addMountUser = mount.username
        addMountPass = mount.password; addMountShowPass = false
        formVerifyCert = mount.verifyCert; smartPasteText = ""
    }
    fun editLocalForm(index: Int, mount: LocalMount) {
        editingMountKey = "local:$index"
        addMountType = "本地影片"
        addMountName = mount.name; addMountUrl = ""; addMountPort = ""
        addMountPath = ""; addMountSuffix = ""
        addMountUser = ""; addMountPass = ""; addMountShowPass = false
        formVerifyCert = true; smartPasteText = ""
    }
    // 本地 SAF：选文件夹后取持久授权，重启/升级后仍可读
    val localTreeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        MobilePipState.suppress = false
        if (uri != null) {
            val granted = runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }.isSuccess
            if (!granted) {
                onNotice("文件夹授权失败，请重新选择")
            } else {
                val folderName = runCatching {
                    DocumentFile.fromTreeUri(context, uri)?.name
                }.getOrNull().orEmpty()
                onAddLocalMount(
                    LocalMount(
                        treeUri = uri.toString(),
                        name = addMountName.trim().ifBlank { folderName }
                    )
                )
                addMountName = ""
            }
        }
    }

    // 挂载表单保存分发：新增走 saveImported（主槽空进主槽、否则额外列表、
    // 同地址去重），编辑写回原挂载；媒体服务器先真登录拿到令牌才落盘，
    // 登录失败不保存不假成功。SMB 未接通不可保存。
    fun saveMountForm() {
        val key = editingMountKey
        when (addMountType) {
            "本地影片" -> {
                val localIndex = key?.removePrefix("local:")?.toIntOrNull()
                if (key != null && localIndex != null) {
                    val mount = store.localMounts.getOrNull(localIndex)
                    if (mount == null) {
                        onNotice("该本地挂载已不存在")
                    } else {
                        onUpdateLocalMount(
                            localIndex,
                            mount.copy(name = addMountName.trim())
                        )
                        onNotice("本地挂载名称已保存")
                    }
                    editingMountKey = null
                    clearMountForm("本地影片")
                } else {
                    // 打开系统选文件夹期间抑制 PiP，避免播放中误进画中画
                    MobilePipState.suppress = true
                    runCatching { localTreeLauncher.launch(null) }
                        .onFailure {
                            MobilePipState.suppress = false
                            onNotice("无法打开文件夹选择器")
                        }
                }
            }
            "SMB" -> onNotice("SMB 尚未接通，不能保存；请改用 WebDAV 挂载")
            "WebDAV" -> {
                mobileMountFormError(
                    addMountType, addMountScheme, addMountUrl, addMountPort,
                    addMountPath, addMountUser, addMountPass
                )?.let { onNotice(it); return }
                // 路径留空保持留空（探测先 / 后 /dav），不预填 /dav；
                // 填写值原样保存并优先试。
                val mount = WebDavMount(
                    mobileMountBuildUrl(
                        addMountType, addMountScheme, addMountUrl,
                        addMountPort, addMountPath
                    ),
                    addMountPath.trim(),
                    addMountUser.trim(), addMountPass, addMountName.trim(),
                    enabled = when {
                        key == "mainDav" -> store.webDav.enabled
                        key?.startsWith("extraDav:") == true ->
                            store.extraWebDavMounts
                                .getOrNull(key.removePrefix("extraDav:").toIntOrNull() ?: -1)
                                ?.enabled ?: true
                        else -> true
                    }
                )
                when {
                    key == "mainDav" -> {
                        store.webDav = mount
                        onPersist(); onSettingsChanged()
                        onNotice("挂载已保存，正在重新扫描…")
                    }
                    key?.startsWith("extraDav:") == true -> {
                        val idx = key.removePrefix("extraDav:").toIntOrNull()
                        if (idx == null || store.extraWebDavMounts.getOrNull(idx) == null) {
                            onNotice("该挂载已不存在")
                            return
                        }
                        onUpdateExtraWebDav(idx, mount)
                        onNotice("挂载已保存，正在重新扫描…")
                    }
                    else -> {
                        store.saveImportedWebDav(mount)
                        onPersist(); onSettingsChanged()
                        onNotice("挂载已添加，正在扫描影视库…")
                    }
                }
                editingMountKey = null
                clearMountForm("WebDAV")
                onScanLibrary()
            }
            else -> {
                mobileMountFormError(
                    addMountType, addMountScheme, addMountUrl, addMountPort,
                    addMountPath, addMountUser, addMountPass
                )?.let { onNotice(it); return }
                val mount = MediaServerMount(
                    addMountType,
                    mobileMountBuildUrl(
                        addMountType, addMountScheme, addMountUrl,
                        addMountPort, addMountPath, addMountSuffix
                    ),
                    addMountUser.trim(), addMountPass,
                    name = addMountName.trim(),
                    enabled = when {
                        key == "mainServer" -> store.mediaServer.enabled
                        key?.startsWith("extraServer:") == true ->
                            store.extraMediaServers
                                .getOrNull(key.removePrefix("extraServer:").toIntOrNull() ?: -1)
                                ?.enabled ?: true
                        else -> true
                    },
                    verifyCert = formVerifyCert
                )
                scope.launch {
                    val (loggedIn, message) = MobileMediaServerClient.login(mount)
                    onNotice(message)
                    if (loggedIn != null) {
                        when {
                            key == "mainServer" -> {
                                store.mediaServer = loggedIn
                                onPersist(); onSettingsChanged()
                            }
                            key?.startsWith("extraServer:") == true -> {
                                val idx = key.removePrefix("extraServer:").toIntOrNull()
                                if (idx != null &&
                                    store.extraMediaServers.getOrNull(idx) != null
                                ) {
                                    onUpdateExtraMediaServer(idx, loggedIn)
                                } else {
                                    onNotice("该挂载已不存在")
                                }
                            }
                            else -> {
                                store.saveImportedMediaServer(loggedIn)
                                onPersist(); onSettingsChanged()
                            }
                        }
                        editingMountKey = null
                        clearMountForm(addMountType)
                        onScanLibrary()
                    }
                }
            }
        }
    }

    var lanRunning by remember { mutableStateOf(false) }
    var lanUrl by remember { mutableStateOf("") }
    var lanCode by remember { mutableStateOf("") }
    var lanQr by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var peerUrl by remember { mutableStateOf("") }
    var peerCode by remember { mutableStateOf("") }
    val lanServer = remember {
        MobileLanSyncServer(
            onSubscriptionPushed = { name, url ->
                mainHandler.post { onAddSubscription(name, url) }
            },
            exportSubscriptions = { subscriptions }
        )
    }
    DisposableEffect(Unit) { onDispose { lanServer.stop() } }
    LaunchedEffect(lanRunning) {
        while (lanRunning) {
            val (code, _) = lanServer.pairingCode()
            if (code != lanCode) {
                lanCode = code
                lanQr = runCatching { generateQrBitmap(lanServer.qrPayload()) }.getOrNull()
            }
            delay(1000L)
        }
    }

    var versionTapTimes by remember { mutableStateOf<List<Long>>(emptyList()) }
    val versionName = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "1.0"
    }

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                // contentPadding 让首尾胶囊完整显示，横滑到尾不切半字
                contentPadding = PaddingValues(horizontal = 14.dp),
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            ) {
                items(
                    listOf(
                        "播放与画质", "订阅与节目单", "影视库与网盘", "声音与字幕",
                        "主题", "网络与缓存", "更新与关于", "支持与打赏"
                    ),
                    key = { it }
                ) { category ->
                    BuluskyGlassCapsule(glass = glass, selected = settingsCategory == category,
                        onClick = { settingsCategory = category }, label = category)
                }
            }
        }

        if (settingsCategory == "订阅与节目单") {
item {
            SettingsSection(glass, "订阅与节目单") {
                OutlinedTextField(subName, { subName = it }, label = { Text("订阅名称（可不填）") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(subUrl, { subUrl = it }, label = { Text("订阅地址") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val url = subUrl.trim()
                        val editingId = editingSubscriptionId
                        when {
                            url.isBlank() -> onNotice("请输入订阅地址")
                            subscriptions.any {
                                it.url.equals(url, true) && it.id != editingId
                            } -> onNotice("该订阅地址已存在，未重复添加；如需修改请点原订阅的编辑")
                            editingId != null -> {
                                val old = subscriptions.firstOrNull { it.id == editingId }
                                if (old != null) {
                                    onUpdateSubscription(
                                        old.copy(
                                            name = subName.trim().ifBlank { old.name },
                                            url = url
                                        )
                                    )
                                    onNotice("订阅已保存，正在更新…")
                                }
                                editingSubscriptionId = null
                                subName = ""; subUrl = ""
                            }
                            else -> {
                                onAddSubscription(
                                    subName.trim().ifBlank { "直播源 ${subscriptions.size + 1}" }, url
                                )
                                subName = ""; subUrl = ""
                            }
                        }
                    }) { Text(if (editingSubscriptionId != null) "保存订阅" else "添加订阅") }
                    if (editingSubscriptionId != null) {
                        TextButton(onClick = {
                            editingSubscriptionId = null; subName = ""; subUrl = ""
                        }) { Text("取消编辑", color = glass.textSecondary) }
                    }
                    TextButton(onClick = onRefreshSubscriptions) {
                        Text(if (refreshing) "更新中…" else "立即更新", color = glass.accent)
                    }
                }
                subscriptions.forEach { sub ->
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(sub.name, color = glass.textPrimary, fontSize = 14.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "••••••••",
                                color = glass.textSecondary, fontSize = 11.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(checked = sub.enabled, onCheckedChange = { onToggleSubscription(sub) })
                        TextButton(onClick = {
                            editingSubscriptionId = sub.id
                            subName = sub.name
                            subUrl = sub.url
                        }) { Text("编辑", color = glass.accent) }
                        TextButton(onClick = { onMoveSubscription(sub, -1) }) {
                            Text("上移", color = glass.textSecondary)
                        }
                        TextButton(onClick = { onMoveSubscription(sub, 1) }) {
                            Text("下移", color = glass.textSecondary)
                        }
                        TextButton(onClick = { onDeleteSubscription(sub) }) {
                            Text("删除", color = Color(0xFFF28B82))
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("自动更新订阅", color = glass.textPrimary, fontSize = 14.sp)
                        Text("上次更新：" + if (store.lastSubscriptionRefreshTs > 0L)
                            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                                .format(java.util.Date(store.lastSubscriptionRefreshTs)) else "尚未更新",
                            color = glass.textSecondary, fontSize = 12.sp)
                    }
                    Switch(checked = store.subAutoUpdate, onCheckedChange = { enabled ->
                        store.subAutoUpdate = enabled
                        onPersist()
                        onSettingsChanged()
                    })
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("每", color = glass.textSecondary, fontSize = 13.sp)
                    OutlinedTextField(
                        subIntervalInput,
                        { input -> subIntervalInput = input.filter { it.isDigit() }.take(3) },
                        singleLine = true,
                        modifier = Modifier.width(96.dp)
                    )
                    Text("小时自动更新（1–168）", color = glass.textSecondary, fontSize = 13.sp)
                    TextButton(onClick = {
                        val hours = subIntervalInput.toIntOrNull()
                        if (hours == null || hours !in 1..168) {
                            onNotice("请输入 1–168 之间的小时数")
                        } else {
                            store.subIntervalHours = hours
                            onPersist()
                            onSettingsChanged()
                            onNotice("自动更新间隔已保存")
                        }
                    }) { Text("保存", color = glass.accent) }
                }
            }
        }
        }

        if (settingsCategory == "影视库与网盘") {
item {
            SettingsSection(glass, "影视库与网盘") {
                // 扫码入口醒目置顶：手机是扫码主控端，扫挂载码导入/扫其他设备同步
                Button(onClick = onOpenScan, modifier = Modifier.fillMaxWidth()) {
                    Text("扫码添加 / 同步到其他设备")
                }
                if (scanning && scanProgressText != null) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(scanProgressText, color = glass.accent, fontSize = 13.sp,
                            modifier = Modifier.weight(1f))
                        if (onCancelScan != null) {
                            TextButton(onClick = onCancelScan) {
                                Text("停止扫描", color = Color(0xFFF28B82))
                            }
                        }
                    }
                }
                MobileMountTypeGrid(glass, addMountType) { selectMountType(it) }
                val mountSpec = mobileMountSpec(addMountType)
                val mountFormError = mobileMountFormError(
                    addMountType, addMountScheme, addMountUrl, addMountPort,
                    addMountPath, addMountUser, addMountPass
                )
                Text(mountSpec.hint,
                    color = if (mountSpec.probeOnly) Color(0xFFFBBF24)
                    else glass.textSecondary, fontSize = 12.sp)
                if (editingMountKey != null) {
                    Text("正在编辑已挂载，保存后写回原挂载；点其他图标退出编辑。",
                        color = glass.accent, fontSize = 12.sp)
                }
                if (!mountSpec.isLocal) {
                    // 智能粘贴入口：本地解析、打码预览，填入后清空。
                    val smartParsed = if (smartPasteText.isBlank()) null
                    else mobileParseSmartPaste(smartPasteText)
                    OutlinedTextField(smartPasteText, { smartPasteText = it },
                        label = { Text("智能粘贴") },
                        placeholder = {
                            Text("粘贴完整链接或带地址/账号/密码的文本，本地解析")
                        },
                        minLines = 2, maxLines = 3,
                        modifier = Modifier.fillMaxWidth())
                    if (smartPasteText.isNotBlank()) {
                        Text(
                            smartParsed?.let {
                                mobileSmartPastePreview(it, addMountType)
                            } ?: "未能解析：请粘贴完整链接，或带「地址 / 账号 / 密码」标签的文本。",
                            color = glass.accent, fontSize = 12.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    smartParsed?.let { applySmartPasteToForm(it) }
                                },
                                enabled = smartParsed != null
                            ) { Text("解析并填入") }
                            TextButton(onClick = { smartPasteText = "" }) {
                                Text("清空", color = glass.textSecondary)
                            }
                        }
                    }
                }
                OutlinedTextField(addMountName, { addMountName = it },
                    label = { Text("挂载名称（可不填）") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                if (!mountSpec.isLocal) {
                    // 协议选择器：当前值明文带 ✓；切换协议不自动改端口。
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("协议：${addMountScheme.uppercase()}",
                            color = glass.textPrimary, fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1)
                        if (mountSpec.probeOnly) {
                            BuluskyGlassCapsule(glass, "SMB ✓", true, onClick = { })
                        } else {
                            BuluskyGlassCapsule(
                                glass,
                                if (addMountScheme == "http") "HTTP ✓" else "HTTP",
                                addMountScheme == "http"
                            , onClick = { addMountScheme = "http" })
                            BuluskyGlassCapsule(
                                glass,
                                if (addMountScheme == "https") "HTTPS ✓" else "HTTPS",
                                addMountScheme == "https"
                            , onClick = { addMountScheme = "https" })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top) {
                        OutlinedTextField(addMountUrl, { value ->
                            // 整段粘贴完整链接进地址栏时转智能粘贴预览，
                            // 不把协议/凭据留在地址栏。
                            if (value.contains("://") &&
                                value.length > addMountUrl.length + 8
                            ) {
                                smartPasteText = value
                            } else {
                                addMountUrl = value
                            }
                        },
                            label = { Text("服务器地址 *") },
                            placeholder = { Text("主机名或 IP（不带协议）") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri
                            ),
                            modifier = Modifier.weight(1f))
                        OutlinedTextField(addMountPort,
                            { addMountPort = it.filter { c -> c.isDigit() }.take(5) },
                            label = { Text("端口（可不填）") },
                            placeholder = {
                                Text("例：" + mobileMountExamplePort(
                                    addMountType, addMountScheme))
                            },
                            supportingText = {
                                Text("例：" + mobileMountExamplePort(
                                    addMountType, addMountScheme) +
                                    "，可不填；不填使用该端口")
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Number
                            ),
                            modifier = Modifier.width(132.dp))
                    }
                    // 实际生效协议+端口明文常显（不显示主机地址）。
                    val effectivePort = mobileMountEffectivePort(
                        addMountType, addMountScheme, addMountPort)
                    Text(
                        "将使用：" + addMountScheme.uppercase() + " · 端口 " +
                            (effectivePort?.toString() ?: "不正确（1–65535）") +
                            (if (addMountPort.isBlank() && effectivePort != null)
                                "（默认）" else "") +
                            (if (addMountType == "绿联云" ||
                                (addMountScheme == "https" &&
                                    mountSpec.pathKind !=
                                    MobileMountPathKind.WEBDAV)
                            ) " · 证书校验" +
                                (if (formVerifyCert) "开" else "关")
                            else "") +
                            (if (addMountSuffix.isNotBlank())
                                " · 含已保存路径后缀（打码）" else ""),
                        color = glass.accent, fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    when (mountSpec.pathKind) {
                        MobileMountPathKind.WEBDAV -> OutlinedTextField(
                            addMountPath, { addMountPath = it },
                            label = { Text("挂载路径（可不填，留空自动识别）") },
                            placeholder = { Text("留空自动识别（先根目录再 /dav）") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        MobileMountPathKind.JELLYFIN_BASE -> OutlinedTextField(
                            addMountPath, { addMountPath = it },
                            label = { Text("基础路径（可不填）") },
                            placeholder = { Text("例：/jellyfin（反向代理子路径）") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        MobileMountPathKind.SMB_SHARE -> OutlinedTextField(
                            addMountPath, { addMountPath = it },
                            label = { Text("共享名") },
                            placeholder = { Text("例：Movies") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        MobileMountPathKind.NONE -> Unit
                    }
                    OutlinedTextField(addMountUser, { addMountUser = it },
                        label = {
                            Text(if (mountSpec.usernameRequired) "账号 *"
                            else "账号（可不填）")
                        },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(addMountPass, { addMountPass = it },
                        label = {
                            Text(if (mountSpec.passwordRequired) "密码 *"
                            else "密码（可不填）")
                        },
                        singleLine = true,
                        visualTransformation = if (addMountShowPass) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            TextButton(
                                onClick = { addMountShowPass = !addMountShowPass }
                            ) {
                                Text(if (addMountShowPass) "隐藏" else "显示",
                                    color = glass.accent, fontSize = 13.sp)
                            }
                        },
                        modifier = Modifier.fillMaxWidth())
                    if (addMountType == "绿联云" ||
                        (addMountScheme == "https" &&
                            mountSpec.pathKind != MobileMountPathKind.WEBDAV &&
                            !mountSpec.probeOnly)
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("证书校验：" +
                                    (if (formVerifyCert) "开" else "关"),
                                    color = glass.textPrimary, fontSize = 14.sp)
                                if (!formVerifyCert) {
                                    Text("已关闭：自签证书可连接，但有中间人风险",
                                        color = Color(0xFFFCA5A5), fontSize = 12.sp)
                                }
                            }
                            Switch(checked = formVerifyCert,
                                onCheckedChange = { formVerifyCert = it })
                        }
                    }
                    if (mountFormError != null && !mountSpec.probeOnly &&
                        (addMountUrl.isNotBlank() || addMountUser.isNotBlank() ||
                            addMountPass.isNotEmpty() || addMountPort.isNotBlank())
                    ) {
                        Text(mountFormError, color = Color(0xFFFCA5A5),
                            fontSize = 12.sp)
                    }
                }
                if (mountSpec.isLocal && editingMountKey != null) {
                    Text("编辑本地挂载只改名称；换文件夹请删除后重新添加。",
                        color = glass.textSecondary, fontSize = 12.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { saveMountForm() },
                        enabled = mountFormError == null
                    ) {
                        Text(when {
                            addMountType == "SMB" -> "SMB 未接通"
                            addMountType == "本地影片" && editingMountKey == null ->
                                "选择本地文件夹"
                            editingMountKey != null -> "保存并重新扫描"
                            addMountType == "WebDAV" -> if (scanning) "扫描中…" else "添加并扫描"
                            else -> "登录并添加"
                        })
                    }
                    if (addMountType == "WebDAV") {
                        TextButton(
                            enabled = mountFormError == null,
                            onClick = {
                                val mount = WebDavMount(
                                    mobileMountBuildUrl(
                                        addMountType, addMountScheme, addMountUrl,
                                        addMountPort, addMountPath
                                    ),
                                    addMountPath.trim(),
                                    addMountUser.trim(), addMountPass, addMountName.trim()
                                )
                                scope.launch {
                                    val (ok, message) =
                                        MobileWebDavScanner.testConnection(mount)
                                    onNotice(message)
                                    if (ok && editingMountKey == null) {
                                        store.saveImportedWebDav(mount)
                                        onPersist(); onSettingsChanged()
                                    }
                                }
                            }
                        ) { Text("测试连接", color = glass.accent) }
                    }
                    if (editingMountKey != null) {
                        TextButton(onClick = {
                            val type = addMountType
                            editingMountKey = null
                            clearMountForm(type)
                        }) { Text("取消编辑", color = glass.textSecondary) }
                    }
                }
            }
        }
item {
            SettingsSection(glass, "已挂载") {
                val hasAnyMount = store.webDav.serverUrl.isNotBlank() ||
                    store.mediaServer.serverUrl.isNotBlank() ||
                    store.extraWebDavMounts.isNotEmpty() ||
                    store.extraMediaServers.isNotEmpty() ||
                    store.localMounts.isNotEmpty()

                if (store.webDav.serverUrl.isNotBlank()) {
                    MobileMountListRow(
                        glass = glass,
                        title = "WebDAV" + store.webDav.name
                            .let { if (it.isBlank()) "" else " · $it" },
                        subtitle = SecurityUtils.redactUrl(
                            store.webDav.serverUrl + store.webDav.path
                        ),
                        enabled = store.webDav.enabled,
                        onToggle = { enabled ->
                            store.webDav = store.webDav.copy(enabled = enabled)
                            onPersist(); onSettingsChanged()
                            if (enabled) onScanLibrary()
                        },
                        onEdit = { editWebDavForm("mainDav", store.webDav) },
                        onDelete = {
                            store.webDav = WebDavMount()
                            if (editingMountKey == "mainDav") {
                                editingMountKey = null
                                clearMountForm("WebDAV")
                            }
                            onPersist(); onSettingsChanged()
                            onNotice("WebDAV 挂载已删除，重新扫描后条目将移除")
                        }
                    )
                }
                if (store.mediaServer.serverUrl.isNotBlank()) {
                    MobileMountListRow(
                        glass = glass,
                        title = store.mediaServer.type + store.mediaServer.name
                            .let { if (it.isBlank()) "" else " · $it" },
                        subtitle = SecurityUtils.redactUrl(store.mediaServer.serverUrl) +
                            if (store.mediaServer.token.isNotBlank()) " · 已登录" else " · 未登录",
                        enabled = store.mediaServer.enabled,
                        onToggle = { enabled ->
                            store.mediaServer = store.mediaServer.copy(enabled = enabled)
                            onPersist(); onSettingsChanged()
                            if (enabled) onScanLibrary()
                        },
                        onEdit = { editMediaForm("mainServer", store.mediaServer) },
                        onDelete = {
                            store.mediaServer = MediaServerMount()
                            if (editingMountKey == "mainServer") {
                                editingMountKey = null
                                clearMountForm(addMountType)
                            }
                            onPersist(); onSettingsChanged()
                            onNotice("媒体服务器挂载已删除，重新扫描后条目将移除")
                        }
                    )
                }
                store.extraWebDavMounts.forEachIndexed { index, mount ->
                    MobileMountListRow(
                        glass = glass,
                        title = "WebDAV" + mount.name
                            .let { if (it.isBlank()) "" else " · $it" },
                        subtitle = SecurityUtils.redactUrl(mount.serverUrl + mount.path),
                        enabled = mount.enabled,
                        onToggle = { enabled ->
                            onUpdateExtraWebDav(index, mount.copy(enabled = enabled))
                        },
                        onEdit = { editWebDavForm("extraDav:$index", mount) },
                        onDelete = {
                            if (editingMountKey == "extraDav:$index") {
                                editingMountKey = null
                                clearMountForm("WebDAV")
                            }
                            onDeleteExtraWebDav(index)
                        }
                    )
                }
                store.extraMediaServers.forEachIndexed { index, mount ->
                    MobileMountListRow(
                        glass = glass,
                        title = mount.type + mount.name
                            .let { if (it.isBlank()) "" else " · $it" },
                        subtitle = SecurityUtils.redactUrl(mount.serverUrl),
                        enabled = mount.enabled,
                        onToggle = { enabled ->
                            onUpdateExtraMediaServer(index, mount.copy(enabled = enabled))
                        },
                        onEdit = { editMediaForm("extraServer:$index", mount) },
                        onDelete = {
                            if (editingMountKey == "extraServer:$index") {
                                editingMountKey = null
                                clearMountForm(addMountType)
                            }
                            onDeleteExtraMediaServer(index)
                        }
                    )
                }
                store.localMounts.forEachIndexed { index, mount ->
                    MobileMountListRow(
                        glass = glass,
                        title = "本地 · " + mount.name.ifBlank { "文件夹" },
                        subtitle = "系统授权文件夹",
                        enabled = mount.enabled,
                        onToggle = { enabled ->
                            onUpdateLocalMount(index, mount.copy(enabled = enabled))
                        },
                        onEdit = { editLocalForm(index, mount) },
                        onDelete = {
                            // 删除时释放持久授权，不留无主授权
                            runCatching {
                                context.contentResolver.releasePersistableUriPermission(
                                    Uri.parse(mount.treeUri),
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                                )
                            }
                            if (editingMountKey == "local:$index") {
                                editingMountKey = null
                                clearMountForm("本地影片")
                            }
                            onDeleteLocalMount(index)
                        }
                    )
                }
            }
        }
        }

        if (settingsCategory == "主题") {
item {
            SettingsSection(glass, "主题") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    listOf(
                        GlassMode.GLASS to "液态玻璃",
                        GlassMode.SOLID to "正常",
                        GlassMode.SYSTEM to "跟随系统"
                    ).forEach { (mode, label) ->
                        BuluskyGlassCapsule(glass = glass, selected = glassMode == mode, onClick = { onGlassMode(mode) },
                            label = label)
                    }
                }
                Text("玻璃强度 ${(glassStrength * 100).toInt()}%",
                    color = glass.textSecondary, fontSize = 13.sp)
                Slider(
                    value = glassStrength,
                    onValueChange = { onGlassStrength(it) },
                    onValueChangeFinished = onGlassStrengthFinished,
                    valueRange = 0f..1f,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Logo 风格", color = glass.textPrimary, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BuluskyGlassCapsule(glass = glass, selected = true,
                        onClick = { onNotice("当前使用经典版 Logo") }, label = "经典版（当前）")
                    BuluskyGlassCapsule(glass = glass, selected = false,
                        onClick = {
                            onNotice("星空版素材尚未随手机包上传，暂不可选；上传后即可切换")
                        }, label = "星空版（待素材）")
                }
                Text("手机包当前只有经典版 Logo 素材，星空版不做假切换。",
                    color = glass.textSecondary, fontSize = 12.sp)
            }
        }
        }

        if (settingsCategory == "影视库与网盘") {
item {
            SettingsSection(glass, "同步到其他设备") {
                Text(
                    "手机已配好后，点上方「扫码添加」扫其他 Bulusky 设备主页二维码，即可同步直播源、影视挂载、观看记录、收藏与设置（首次需在手机确认，加密传输）；" +
                        "也可扫其他软件的挂载码（WebDAV / Emby / Jellyfin）直接导入。",
                    color = glass.textSecondary, fontSize = 13.sp
                )
                if (store.trustedDevices.isNotEmpty()) {
                    Text("可信设备（已确认同步过）", color = glass.textPrimary, fontSize = 14.sp,
                        fontWeight = FontWeight.Bold)
                    store.trustedDevices.forEach { device ->
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(device.name.ifBlank { "Bulusky 设备" }, color = glass.textPrimary, fontSize = 14.sp)
                                Text(device.address, color = glass.textSecondary, fontSize = 11.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = { onResyncTrusted(device) }) {
                                Text("再次同步", color = glass.accent)
                            }
                            TextButton(onClick = { onRevokeTrusted(device) }) {
                                Text("撤销", color = Color(0xFFF28B82))
                            }
                        }
                    }
                }
            }
        }
        }

        if (settingsCategory == "更新与关于") {
item {
            AiSettingsSection(glass = glass, aiContext = aiContext, onNotice = onNotice)
        }
        }

        if (settingsCategory == "播放与画质") {
item {
            SettingsSection(glass, "播放与画质") {
                Text("画质", color = glass.textPrimary, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    listOf("720", "1080", "2K", "4K HDR").forEach { tier ->
                        BuluskyGlassCapsule(glass = glass, selected = store.qualityTier == tier,
                            onClick = {
                                store.qualityTier = tier
                                onPersist(); onSettingsChanged(); onPlaybackSettingsChanged()
                            }, label = tier)
                    }
                }
                Text("解码方式", color = glass.textPrimary, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    listOf(
                        "smart" to "智能",
                        "hardware" to "硬解",
                        "software" to "软解"
                    ).forEach { (mode, label) ->
                        BuluskyGlassCapsule(glass = glass, 
                            selected = store.decodeMode == mode,
                            onClick = {
                                store.decodeMode = mode
                                context.getSharedPreferences("bulusky_decode", Context.MODE_PRIVATE)
                                    .edit().putString("pref_decode_mode", mode).apply()
                                onPersist()
                                onSettingsChanged()
                            },
                            label = label
                        )
                    }
                }
                Text("播放缓冲", color = glass.textPrimary, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("低延迟", "均衡", "流畅").forEach { mode ->
                        BuluskyGlassCapsule(glass = glass, selected = store.bufferMode == mode,
                            onClick = {
                                store.bufferMode = mode
                                onPersist(); onSettingsChanged(); onPlaybackSettingsChanged()
                            }, label = mode)
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("自动播放下一集", color = glass.textPrimary, fontSize = 14.sp)
                    }
                    Switch(checked = store.autoPlayNext, onCheckedChange = { enabled ->
                        store.autoPlayNext = enabled
                        onPersist(); onSettingsChanged()
                    })
                }
            }
        }
        }

        if (settingsCategory == "网络与缓存") {
item {
            SettingsSection(glass, "局域网同步") {
                if (!lanRunning) {
                    Button(onClick = {
                        scope.launch(Dispatchers.IO) {
                            val url = lanServer.start()
                            withContext(Dispatchers.Main) {
                                if (url != null) {
                                    lanUrl = url
                                    lanRunning = true
                                    onNotice("局域网同步已开启")
                                } else {
                                    onNotice("开启失败，请检查网络后重试")
                                }
                            }
                        }
                    }) { Text("开启同步服务") }
                } else {
                    lanQr?.let { qr ->
                        Image(bitmap = qr.asImageBitmap(), contentDescription = "同步二维码",
                            modifier = Modifier.size(180.dp).clip(RoundedCornerShape(12.dp)))
                    }
                    Text("地址：$lanUrl", color = glass.textPrimary, fontSize = 13.sp)
                    Text("配对码：$lanCode", color = glass.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    TextButton(onClick = {
                        lanServer.stop()
                        lanRunning = false
                        onNotice("局域网同步已关闭")
                    }) { Text("关闭同步服务", color = Color(0xFFF28B82)) }
                }
                OutlinedTextField(peerUrl, { peerUrl = it }, label = { Text("对方设备地址") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(peerCode, { peerCode = it }, label = { Text("对方配对码") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        if (peerUrl.isBlank() || peerCode.isBlank()) {
                            onNotice("请输入对方地址与配对码")
                            return@Button
                        }
                        scope.launch(Dispatchers.IO) {
                            val pulled = runCatching {
                                MobileLanSyncClient.pullSubscriptions(peerUrl, peerCode)
                            }.getOrNull()
                            withContext(Dispatchers.Main) {
                                if (pulled.isNullOrEmpty()) {
                                    onNotice("拉取失败，请核对地址与配对码")
                                } else {
                                    pulled.forEach { (name, url) -> onAddSubscription(name, url) }
                                    onNotice("已同步 ${pulled.size} 个订阅")
                                }
                            }
                        }
                    }) { Text("从对方拉取订阅") }
                }
            }
        }
        }

if (securityRevealed) {
            item {
                SettingsSection(glass, "安全与隐私") {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("隐藏受保护分组", color = glass.textPrimary, fontSize = 14.sp)
                        }
                        Switch(checked = protectedEnabled, onCheckedChange = onProtectedEnabled)
                    }
                    if (allGroups.isNotEmpty()) {
                        Text("选择受保护分组（敏感分组自动受保护）", color = glass.textSecondary, fontSize = 13.sp)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(allGroups, key = { it }) { group ->
                                BuluskyGlassCapsule(glass = glass, 
                                    selected = protectedGroups.contains(group) || isSensitiveGroup(group),
                                    onClick = { if (!isSensitiveGroup(group)) onToggleProtectedGroup(group) },
                                    label = group
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!hasPassword) {
                            TextButton(onClick = { onPasswordAction(PasswordPurpose.SET) }) {
                                Text("设置密码（可选）", color = glass.accent)
                            }
                        } else {
                            TextButton(onClick = { onPasswordAction(PasswordPurpose.CHANGE) }) {
                                Text("修改密码", color = glass.accent)
                            }
                            TextButton(onClick = { onPasswordAction(PasswordPurpose.CLEAR) }) {
                                Text("清除密码", color = glass.accent)
                            }
                        }
                    }
                    if (securityUnlocked) {
                        Button(onClick = onLock) { Text("立即上锁") }
                    } else {
                        Button(onClick = {
                            if (hasPassword) onPasswordAction(PasswordPurpose.UNLOCK) else onUnlockDirect()
                        }) { Text("解锁并到直播查看") }
                    }
                }
            }
        }

        if (settingsCategory == "订阅与节目单") {
item {
            SettingsSection(glass, "节目单 EPG") {
                OutlinedTextField(
                    epgUrlInput, { epgUrlInput = it },
                    label = { Text("EPG 地址（XMLTV）") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        store.epgUrl = epgUrlInput.trim()
                        onPersist()
                        onRefreshEpg(true)
                    }) { Text(if (epgRefreshing) "拉取中…" else "保存并刷新节目单") }
                }
                val epgInfo = epgStatus ?: if (store.epgLastRefreshTs > 0L) {
                    "上次刷新：" + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                        .format(java.util.Date(store.epgLastRefreshTs))
                } else "尚未拉取节目单"
                Text(epgInfo, color = glass.textSecondary, fontSize = 13.sp)
            }
        }
        }

        if (settingsCategory == "更新与关于") {
item {
            OtaSettingsSection(glass = glass, currentVersion = versionName, onNotice = onNotice)
        }
        }

        if (settingsCategory == "更新与关于") {
item {
            SettingsSection(glass, "关于") {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clickable {
                            val now = System.currentTimeMillis()
                            val taps = (versionTapTimes + now).filter { now - it <= 3000L }
                            versionTapTimes = taps
                            if (taps.size >= 5) {
                                versionTapTimes = emptyList()
                                onRevealSecurity()
                            }
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.bulusky_logo_3d),
                        contentDescription = "Bulusky",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.height(28.dp).width(104.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text("版本 $versionName", color = glass.textSecondary, fontSize = 13.sp)
                }
                if (store.loadFailed) {
                    Text("配置读取失败，原文件已保留未覆盖。确认后可按当前内容重新保存。",
                        color = Color(0xFFF28B82), fontSize = 13.sp)
                    Button(onClick = onResetConfig) { Text("按当前内容重新保存配置") }
                }
            }
        }
        }

        if (settingsCategory == "声音与字幕") {
item {
            SettingsSection(glass, "声音与字幕") {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("显示字幕", color = glass.textPrimary, fontSize = 14.sp)
                    }
                    Switch(checked = store.subtitleEnabled, onCheckedChange = { enabled ->
                        store.subtitleEnabled = enabled
                        onPersist(); onSettingsChanged(); onPlaybackSettingsChanged()
                    })
                }
                Text("偏好音轨语言", color = glass.textPrimary, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    listOf("" to "自动", "zh" to "中文", "en" to "英文", "ja" to "日文", "ko" to "韩文")
                        .forEach { (code, label) ->
                            BuluskyGlassCapsule(glass = glass,
                                selected = store.preferredAudioLanguage == code,
                                onClick = {
                                    store.preferredAudioLanguage = code
                                    onPersist(); onSettingsChanged(); onPlaybackSettingsChanged()
                                }, label = label)
                        }
                }
                Text("偏好字幕语言", color = glass.textPrimary, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    listOf("" to "自动", "zh" to "中文", "en" to "英文", "ja" to "日文", "ko" to "韩文")
                        .forEach { (code, label) ->
                            BuluskyGlassCapsule(glass = glass,
                                selected = store.preferredTextLanguage == code,
                                onClick = {
                                    store.preferredTextLanguage = code
                                    onPersist(); onSettingsChanged(); onPlaybackSettingsChanged()
                                }, label = label)
                        }
                }
                Text("语言偏好只在影片存在对应音轨/字幕轨时生效，不生成假字幕。",
                    color = glass.textSecondary, fontSize = 12.sp)
            }
        }
        }

        if (settingsCategory == "网络与缓存") {
item {
            SettingsSection(glass, "网络与缓存") {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("订阅拉取镜像加速（GitHub 源）", color = glass.textPrimary, fontSize = 14.sp)
                    }
                    Switch(checked = store.mirrorEnabled, onCheckedChange = { enabled ->
                        store.mirrorEnabled = enabled
                        onPersist(); onSettingsChanged()
                    })
                }
                Text(
                    if (cacheSizeBytes < 0L) "缓存大小计算中…"
                    else "缓存占用约 " + (cacheSizeBytes / 1024 / 1024) + " MB（节目单/图片等临时缓存）",
                    color = glass.textSecondary, fontSize = 13.sp
                )
                TextButton(onClick = {
                    scope.launch {
                        val cleared = withContext(Dispatchers.IO) {
                            runCatching {
                                context.cacheDir.listFiles()?.forEach { child ->
                                    child.deleteRecursively()
                                }
                                true
                            }.getOrDefault(false)
                        }
                        cacheSizeBytes = withContext(Dispatchers.IO) {
                            context.cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                        }
                        onNotice(
                            if (cleared) "缓存已清除，订阅、挂载与观看记录不受影响"
                            else "缓存清除失败，请稍后重试"
                        )
                    }
                }) { Text("清除缓存", color = glass.accent) }
            }
        }
        }

        if (settingsCategory == "支持与打赏") {
item {
            SettingsSection(glass, "支持与打赏") {
            }
        }
        }

        if (settingsCategory == "更新与关于") {
item {
            SettingsSection(glass, "海报与元数据") {
            }
        }
        }

item { Spacer(Modifier.height(18.dp)) }
}

}

/** 版本比较含 -fixNN：core normalize 会丢弃 fix 后缀，这里补齐（不改 core）。 */
private fun compareVersionWithFix(a: String, b: String): Int {
    fun parts(raw: String): Pair<List<Int>, Int> {
        val clean = raw.trim().removePrefix("v").removePrefix("V")
        val core = clean.substringBefore("-").split(".")
            .map { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
        val fix = Regex("fix(\\d+)").find(clean)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        return core to fix
    }
    val (coreA, fixA) = parts(a)
    val (coreB, fixB) = parts(b)
    for (i in 0 until maxOf(coreA.size, coreB.size)) {
        val va = coreA.getOrElse(i) { 0 }
        val vb = coreB.getOrElse(i) { 0 }
        if (va != vb) return va.compareTo(vb)
    }
    return fixA.compareTo(fixB)
}

/**
 * OTA 应用内更新：复用 core-data UpdateChecker 检查/下载，
 * FileProvider + 系统安装器安装；失败/无权限诚实提示。
 */
@Composable
private fun OtaSettingsSection(glass: GlassState, currentVersion: String, onNotice: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var latestVersion by remember { mutableStateOf<String?>(null) }
    var hasUpdate by remember { mutableStateOf(false) }
    var downloadUrl by remember { mutableStateOf("") }
    var expectedSha by remember { mutableStateOf<String?>(null) }
    var releaseNotes by remember { mutableStateOf("") }
    var downloading by remember { mutableStateOf(false) }
    var downloadCancelRequested by remember { mutableStateOf(false) }
    var assetName by remember { mutableStateOf("") }
    var assetSizeBytes by remember { mutableLongStateOf(0L) }
    var assetMissing by remember { mutableStateOf(false) }
    var downloadPercent by remember { mutableIntStateOf(0) }
    var statusText by remember { mutableStateOf<String?>(null) }

    fun installApk(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            statusText = "尚未允许安装未知应用，请在系统设置中允许后重新点下载安装"
            onNotice(statusText!!)
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + context.packageName)
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(
                context, context.packageName + ".fileprovider", file
            )
            context.startActivity(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }.onFailure {
            statusText = "拉起安装器失败，请手动安装已下载的安装包"
            onNotice(statusText!!)
        }
    }

    SettingsSection(glass, "检查更新") {
        Text("当前版本 $currentVersion" +
            (latestVersion?.let { " · 最新版本 $it" } ?: ""),
            color = glass.textSecondary, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                if (checking) return@Button
                checking = true
                statusText = null
                scope.launch {
                    val abis = Build.SUPPORTED_ABIS.toList()
                    val result = withContext(Dispatchers.IO) {
                        UpdateChecker.checkLatestRelease(
                            currentVersion = currentVersion,
                            preferredAbi = abis.firstOrNull().orEmpty(),
                            preferTvApk = false,
                            supportedAbis = abis
                        )
                    }
                    checking = false
                    val updateError = result.errorMessage
                    if (result.noRelease) {
                        latestVersion = null
                        hasUpdate = false
                        downloadUrl = ""
                        assetMissing = false
                        statusText = "暂无正式版发布，正式版发布后可在此更新"
                    } else if (updateError != null) {
                        statusText = updateError
                        onNotice(updateError)
                    } else {
                        latestVersion = result.latestVersion
                        // -fixNN 比较补齐：core 比较会漏掉 fix 递增
                        hasUpdate = result.hasUpdate ||
                            compareVersionWithFix(result.latestVersion, currentVersion) > 0
                        downloadUrl = result.downloadUrl
                        expectedSha = result.expectedSha256
                        releaseNotes = result.releaseNotes
                        assetName = result.assetName
                        assetSizeBytes = result.assetSizeBytes
                        assetMissing = result.assetMissing ||
                            (hasUpdate && result.downloadUrl.isBlank())
                        statusText = when {
                            assetMissing ->
                                "发现新版本 ${result.latestVersion}，但暂无匹配本机架构的手机安装包，已拒绝用其它包替代"
                            hasUpdate -> "发现新版本 ${result.latestVersion}"
                            else -> "已是最新版本"
                        }
                    }
                }
            }) { Text(if (checking) "检查中…" else "检查更新") }
            if (hasUpdate && !assetMissing && downloadUrl.endsWith(".apk", true)) {
                Button(onClick = {
                    if (downloading) return@Button
                    downloading = true
                    downloadCancelRequested = false
                    downloadPercent = 0
                    statusText = "正在下载更新…"
                    scope.launch {
                        val dir = File(
                            context.getExternalFilesDir(null) ?: context.cacheDir, "updates"
                        ).apply { mkdirs() }
                        val target = File(dir, "bulusky-update.apk")
                        val result = withContext(Dispatchers.IO) {
                            UpdateChecker.downloadApk(
                                downloadUrl = downloadUrl,
                                targetFile = target,
                                expectedSha256 = expectedSha,
                                onProgress = { percent, _, _ ->
                                    downloadPercent = percent
                                },
                                expectedSizeBytes = assetSizeBytes,
                                context = context,
                                isCancelled = { downloadCancelRequested }
                            )
                        }
                        downloading = false
                        result.onSuccess { file ->
                            statusText = "下载完成，正在打开安装器…"
                            installApk(file)
                        }.onFailure { error ->
                            statusText = if (downloadCancelRequested) {
                                "已取消下载"
                            } else {
                                "下载失败：" + (error.message ?: "网络异常") +
                                    "，请检查网络后重试"
                            }
                            onNotice(statusText!!)
                        }
                    }
                }) {
                    Text(if (downloading) "下载中 $downloadPercent%" else "下载并安装")
                }
                if (downloading) {
                    TextButton(onClick = { downloadCancelRequested = true }) {
                        Text("取消下载", color = Color(0xFFF28B82))
                    }
                }
            }
        }
        if (assetName.isNotBlank()) {
            Text("安装包：$assetName" +
                if (assetSizeBytes > 0L) "（约 ${assetSizeBytes / 1024 / 1024} MB）" else "",
                color = glass.textSecondary, fontSize = 12.sp)
        }
        if (assetMissing) {
            Text("已按手机包与本机架构精确匹配，未找到对应安装包时不会下载电视包或其它架构包。",
                color = glass.textSecondary, fontSize = 13.sp)
        }
        statusText?.let { Text(it, color = glass.textSecondary, fontSize = 13.sp) }
        if (releaseNotes.isNotBlank()) {
            Text(releaseNotes.take(600), color = glass.textSecondary, fontSize = 12.sp)
        }
    }
}

/**
 * AI 设置与使用：预设/Key（加密存本机）+ 找片/问答真调用 chat() 并显示结果。
 * 找片只基于用户真实影视库/频道清单推荐，不编造片源与评分。
 */
@Composable
private fun AiSettingsSection(glass: GlassState, aiContext: String, onNotice: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val loaded = remember { BuluskyAIConfig.load(context) }
    var enabled by remember { mutableStateOf(loaded.enabled) }
    var preset by remember { mutableStateOf(loaded.preset) }
    var baseUrl by remember { mutableStateOf(loaded.baseUrl) }
    var model by remember { mutableStateOf(loaded.model) }
    var apiKeyInput by remember { mutableStateOf("") }
    var hasSavedKey by remember { mutableStateOf(loaded.apiKey.isNotBlank()) }
    var keyCleared by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun currentConfig(): BuluskyAIConfig = BuluskyAIConfig(
        enabled = enabled,
        preset = preset,
        baseUrl = baseUrl.trim(),
        apiKey = when {
            keyCleared -> ""
            apiKeyInput.isNotBlank() -> apiKeyInput.trim()
            else -> BuluskyAIConfig.load(context).apiKey
        },
        model = model.trim()
    )

    /** 保存失败（加密失败等）返回 null 并报错，绝不报保存成功、旧 Key 保留。 */
    fun saveConfig(): BuluskyAIConfig? {
        val cfg = currentConfig()
        return try {
            cfg.save(context)
            hasSavedKey = cfg.apiKey.isNotBlank()
            keyCleared = false
            apiKeyInput = ""
            cfg
        } catch (e: Exception) {
            onNotice("AI 设置加密保存失败，旧设置已保留，请重试")
            null
        }
    }

    fun ask(findTitle: Boolean) {
        val question = prompt.trim()
        if (question.isBlank()) {
            onNotice(if (findTitle) "请先输入想找的影片或类型" else "请先输入问题")
            return
        }
        val cfg = saveConfig() ?: return
        if (!cfg.enabled) {
            answer = "AI 未启用，请先打开上方开关并保存 Key。"
            return
        }
        busy = true
        answer = null
        scope.launch {
            val system = if (findTitle) {
                "你是 Bulusky 找片助手。只根据用户提供的影视库与频道清单推荐，" +
                    "清单里没有的不要编造片源、评分或播放地址；没有合适的就直说并给出相近选择。简短列出片名与理由。"
            } else {
                "你是 Bulusky 影音助手，请简短精准回答。"
            }
            val fullPrompt = if (findTitle) {
                (if (aiContext.isNotBlank()) aiContext + "\n" else "") + "我想找：" + question
            } else question
            val (result, error) = withContext(Dispatchers.IO) {
                BuluskyAdvancedAIClient.chatResult(context, fullPrompt, system)
            }
            busy = false
            answer = result ?: error
        }
    }

    SettingsSection(glass, "AI 助手（自带 Key）") {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("启用 AI", color = glass.textPrimary, fontSize = 14.sp)
                Text("Key 只加密存本机；豆包/DeepSeek/ChatGPT/Gemini/Muse 均为 OpenAI 兼容接口。",
                    color = glass.textSecondary, fontSize = 12.sp)
            }
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(BuluskyAIPresets.all, key = { it.name }) { item ->
                BuluskyGlassCapsule(glass = glass, 
                    selected = preset == item.name,
                    onClick = {
                        preset = item.name
                        if (item.baseUrl.isNotBlank()) baseUrl = item.baseUrl
                        if (item.model.isNotBlank()) model = item.model
                    },
                    label = item.name
                )
            }
        }
        if (!BuluskyAIPresets.isCurrentPreset(preset)) {
            Text(
                "旧预设「$preset」配置已保留（地址/模型/Key 不变），" +
                    "点选上方预设将切换。",
                color = glass.textSecondary, fontSize = 12.sp
            )
        }
        BuluskyAIPresets.all.firstOrNull { it.name == preset }
            ?.hint?.takeIf { it.isNotBlank() }?.let { hint ->
                Text(hint, color = glass.textSecondary, fontSize = 12.sp)
            }
        OutlinedTextField(baseUrl, { baseUrl = it }, label = { Text("接口地址（Base URL）") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(model, { model = it }, label = { Text("模型") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            apiKeyInput, { apiKeyInput = it },
            label = { Text(if (hasSavedKey && !keyCleared) "API Key（已保存，留空不改）" else "API Key") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                if (saveConfig() != null) onNotice("AI 设置已保存")
            }) { Text("保存 AI 设置") }
            if (hasSavedKey) {
                TextButton(onClick = {
                    keyCleared = true
                    apiKeyInput = ""
                    if (saveConfig() != null) onNotice("API Key 已清除")
                }) { Text("清除 Key", color = Color(0xFFF28B82)) }
            }
        }
        OutlinedTextField(
            prompt, { prompt = it },
            label = { Text("找片或提问，例如：想看悬疑电影 / 这部剧讲什么") },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { ask(findTitle = true) }, enabled = !busy) {
                Text(if (busy) "思考中…" else "AI 找片")
            }
            Button(onClick = { ask(findTitle = false) }, enabled = !busy) {
                Text("AI 问答")
            }
        }
        answer?.let {
            Text(it, color = glass.textPrimary, fontSize = 14.sp,
                modifier = Modifier.fillMaxWidth()
                    .background(
                        if (glass.dark) Color(0xFF141923) else Color(0xFFF4F6FA),
                        RoundedCornerShape(12.dp)
                    )
                    .padding(12.dp))
        }
    }
}
