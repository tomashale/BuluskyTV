package com.bulusky.tv.mobile

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.ui.PlayerView
import com.bulusky.tv.core.Channel
import com.bulusky.tv.core.LocalCrashReporter
import com.bulusky.tv.core.Platform
import com.bulusky.tv.core.SecurityUtils
import com.bulusky.tv.core.SmartPreloader
import com.bulusky.tv.core.StartupOptimizer
import com.bulusky.tv.data.CacheCleaner
import com.bulusky.tv.mobile.ui.BuluskyAmbientBackground
import com.bulusky.tv.mobile.ui.GlassState
import com.bulusky.tv.mobile.ui.MobileLayoutMode
import com.bulusky.tv.mobile.ui.buluskyGlassSurface
import com.bulusky.tv.mobile.ui.layoutModeFor
import com.bulusky.tv.mobile.ui.posterColumnsFor
import com.bulusky.tv.mobile.ai.BuluskyAdvancedAIClient
import com.bulusky.tv.mobile.ai.BuluskyAIConfig
import com.bulusky.tv.mobile.ai.BuluskyAIPresets
import com.bulusky.tv.mobile.ui.rememberGlassState
import com.bulusky.tv.player.Media3PlayerAdapter
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        StartupOptimizer.markAppStart()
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

private enum class MobileTab(val label: String) {
    HOME("首页"), LIVE("直播"), LIBRARY("影视库"), MINE("我的"), SETTINGS("设置")
}

private data class NowPlaying(
    val title: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val kind: String = "live",
    val channelKey: String = "",
    val group: String = "",
    val refId: String = "",
    val posterUrl: String = ""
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
    var tabName by rememberSaveable { mutableStateOf(MobileTab.HOME.name) }
    val tab = MobileTab.valueOf(tabName)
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

    var notice by remember { mutableStateOf<String?>(if (store.loadFailed) "配置读取失败，已保留原文件，请在设置中处理" else null) }
    var selectedCategory by rememberSaveable { mutableStateOf("全部") }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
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
    var pendingSync by remember { mutableStateOf<BuluskySyncTarget?>(null) }
    var syncBusy by remember { mutableStateOf(false) }
    var syncResult by remember { mutableStateOf<String?>(null) }
    val liveListState = rememberLazyListState()
    val triedRoutes = remember { mutableSetOf<String>() }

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
        if (!store.save(force) && store.loadFailed) {
            notice = "配置读取失败，已保留原文件，未覆盖"
        }
    }

    fun isProtectedGroup(group: String): Boolean =
        protectedEnabled && (protectedGroups.contains(group.trim()) || isSensitiveGroup(group))

    val mergedChannels = remember(channelsVersion, deadRouteTick) {
        MobilePlaylist.merge(channels.toList()) { store.isRoutePruned(it) }
    }
    fun visibleMerged(forTab: MobileTab): List<MergedChannel> = mergedChannels.filter { merged ->
        !isProtectedGroup(merged.group) || (forTab == MobileTab.LIVE && securityUnlocked)
    }
    val displayedLive = remember(mergedChannels, selectedCategory, tab, securityUnlocked, protectedEnabled, protectedGroups.size) {
        val visible = visibleMerged(MobileTab.LIVE)
        if (selectedCategory == "全部") visible
        else visible.filter { fixedCategoriesOf(it.name, it.group).contains(selectedCategory) }
    }
    val mergedChannelsState = rememberUpdatedState(mergedChannels)
    val selectedChannel = mergedChannels.firstOrNull { it.key == selectedChannelKey }
    val selectedLibrary = library.firstOrNull { it.id == selectedLibraryId }

    // ---- 播放器单例：布局切换只换 PlayerView 挂载点，不释放、不重播 ----
    var playRouteRef: ((MobileChannel, MergedChannel, Boolean) -> Unit)? = null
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
                    store.markRouteFailed(playing.url)
                    deadRouteTick++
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
                notice = message
            }
        }
    }
    DisposableEffect(Unit) { onDispose { playerAdapter.release() } }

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
                Channel(
                    id = playing.channelKey.ifBlank { playing.title.hashCode().toString() },
                    channelKey = playing.channelKey.ifBlank { playing.title },
                    subscriptionId = "mobile",
                    name = playing.title,
                    streamUrl = playing.url,
                    httpHeaders = playing.headers
                )
            )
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
        val route = merged.routes.firstOrNull { !store.isRoutePruned(it.url) } ?: merged.routes.firstOrNull()
        if (route == null) {
            notice = "该频道暂无可用线路"
            return
        }
        playRoute(route, merged)
    }

    fun playLibrary(url: String, title: String, headers: Map<String, String>, entry: LibraryEntry?) {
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
        startPlayback(
            NowPlaying(
                title = title, url = url, headers = headers, kind = "library",
                refId = entry?.id.orEmpty(), posterUrl = entry?.posterUrl.orEmpty()
            )
        )
        recordHistory(
            HistoryEntry(title, url, "library", System.currentTimeMillis(), entry?.posterUrl.orEmpty(), entry?.id.orEmpty()),
            protectedContent = false
        )
        notice = "正在播放：$title"
    }

    // 播放成功清除死线路计数（轮询真实播放状态，不靠猜）
    LaunchedEffect(nowPlaying?.url) {
        while (true) {
            delay(1500L)
            val playing = nowPlaying ?: continue
            val exo = runCatching { playerAdapter.getOrCreatePlayer() }.getOrNull()
            if (exo != null && exo.isPlaying) store.markRouteSuccess(playing.url)
        }
    }

    // ---- 订阅加载：失败保留旧列表；6 小时自动更新 ----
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
            val collected = withContext(Dispatchers.IO) {
                val all = mutableListOf<MobileChannel>()
                for (sub in active) {
                    runCatching { MobilePlaylist.loadSubscription(sub) }
                        .onSuccess { all.addAll(it) }
                }
                all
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
            if (!silent) notice = "已加载 ${collected.size} 个频道"
        }
    }

    fun scanLibrary(silent: Boolean = false) {
        if (scanningLibrary) return
        val webDavMounts = store.allWebDavMounts()
        val mediaServers = store.allMediaServers().filter { it.token.isNotBlank() }
        if (webDavMounts.isEmpty() && mediaServers.isEmpty()) {
            if (!silent) notice = "尚未挂载资源，请在设置中配置或扫码导入"
            return
        }
        scanningLibrary = true
        if (!silent) notice = "正在扫描影视库…"
        scope.launch {
            val errors = mutableListOf<String>()
            // 多挂载逐个扫描：单挂载失败保留其旧条目，不拖垮其他来源
            webDavMounts.forEachIndexed { index, mount ->
                val label = webDavSourceLabel(mount, isPrimary = index == 0 && mount == store.webDav)
                val (items, error) = MobileWebDavScanner.scan(mount)
                if (items.isNotEmpty()) {
                    library.removeAll { it.sourceLabel == label }
                    library.addAll(items.map { it.copy(sourceLabel = label) })
                } else if (error != null) errors.add(error)
            }
            mediaServers.forEachIndexed { index, mount ->
                val label = mediaServerSourceLabel(mount, isPrimary = index == 0 && mount == store.mediaServer)
                val (items, error) = MobileMediaServerClient.fetchLibrary(mount)
                if (items.isNotEmpty()) {
                    library.removeAll { it.sourceLabel == label }
                    library.addAll(items.map { it.copy(sourceLabel = label) })
                } else if (error != null) errors.add(error)
            }
            scanningLibrary = false
            if (library.isNotEmpty()) store.saveLibrarySnapshot(library.toList())
            notice = when {
                errors.isNotEmpty() && library.isEmpty() -> errors.first()
                errors.isNotEmpty() -> "部分来源更新失败，已保留原有影视库"
                else -> "影视库已更新，共 ${library.size} 部"
            }
        }
    }

    // ---- 扫码结果分发：Bulusky 同步码 -> 确认页；其余 -> 挂载导入预览 ----
    fun onScanResult(text: String) {
        scanOpen = false
        val syncTarget = MountImportParser.parseSyncTarget(text)
        if (syncTarget != null) {
            syncResult = null
            pendingSync = syncTarget
        } else {
            pendingMount = MountImportParser.parse(text)
        }
    }

    fun pushSync(target: BuluskySyncTarget) {
        if (syncBusy) return
        persist() // 先把界面状态落回 store，载荷才与当前数据一致
        syncBusy = true
        syncResult = null
        scope.launch {
            val (ok, message) = BuluskySyncClient.push(store, target)
            syncBusy = false
            if (ok) {
                store.rememberTrustedDevice(
                    address = target.baseUrl, token = target.token,
                    pairingCode = target.pairingCode, name = target.deviceName
                )
                persist()
                pendingSync = null
                notice = "已同步到 ${target.deviceName.ifBlank { "对方设备" }}：订阅、挂载、记录、收藏与设置"
            } else {
                syncResult = message
                notice = message
            }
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
            )
        )
    }

    LaunchedEffect(Unit) {
        val snapshot = store.loadChannelsSnapshot()
        if (snapshot.isNotEmpty() && channels.isEmpty()) {
            channels.addAll(snapshot)
            channelsVersion++
        }
        val stale = System.currentTimeMillis() - store.lastSubscriptionRefreshTs >= 6L * 3600 * 1000
        if (subscriptions.any { it.enabled } && (stale || snapshot.isEmpty())) {
            reloadSubscriptions(silent = snapshot.isNotEmpty())
        }
        if (library.isEmpty()) scanLibrary(silent = true)
    }
    LaunchedEffect(subscriptions.size) {
        while (true) {
            delay(6L * 60 * 60 * 1000)
            if (subscriptions.any { it.enabled }) reloadSubscriptions(silent = true)
        }
    }
    LaunchedEffect(tab) {
        if (tab != MobileTab.LIVE && securityUnlocked) securityUnlocked = false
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

    val colorScheme = if (glass.dark) {
        darkColorScheme(primary = glass.accent, background = Color(0xFF0B0E14), surface = Color(0xFF141923),
            onBackground = glass.textPrimary, onSurface = glass.textPrimary)
    } else {
        lightColorScheme(primary = glass.accent, background = Color(0xFFF4F6FA), surface = Color.White,
            onBackground = glass.textPrimary, onSurface = glass.textPrimary)
    }

    MaterialTheme(colorScheme = colorScheme) {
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
                        searchOpen -> { searchOpen = false; searchQuery = "" }
                        tab != MobileTab.HOME -> tabName = MobileTab.HOME.name
                        else -> (context as? Activity)?.finish()
                    }
                }

                if (immersive && nowPlaying != null) {
                    // ---- 沉浸全屏：点按唤出/隐藏，闲置 4 秒自动隐藏，顶栏不出现 ----
                    Box(
                        modifier = Modifier.fillMaxSize().background(Color.Black)
                            .clickable {
                                chromeVisible = !chromeVisible
                                lastChromeTapAt = System.currentTimeMillis()
                            }
                    ) {
                        PlayerSurface(playerAdapter, Modifier.fillMaxSize())
                        if (chromeVisible) {
                            Row(
                                modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter)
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
                                TextButton(onClick = {
                                    val exo = runCatching { playerAdapter.getOrCreatePlayer() }.getOrNull()
                                    if (exo?.isPlaying == true) exo.pause() else exo?.play()
                                    lastChromeTapAt = System.currentTimeMillis()
                                }) { Text("播放/暂停", color = Color.White) }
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
                        // ---- 悬浮顶栏：3D 品牌 + 搜索；播放沉浸时整栏隐藏 ----
                        Row(
                            modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter)
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                .buluskyGlassSurface(glass, 20.dp)
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.bulusky_logo_3d),
                                contentDescription = "Bulusky",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.height(30.dp).width(112.dp)
                            )
                            if (dual || landscapeImmersiveLayout) {
                                Spacer(Modifier.width(10.dp))
                                MobileTab.entries.forEach { item ->
                                    TextButton(onClick = { tabName = item.name }) {
                                        Text(
                                            item.label,
                                            color = if (tab == item) glass.accent else glass.textSecondary,
                                            fontWeight = if (tab == item) FontWeight.Bold else FontWeight.Normal
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            if (searchOpen) {
                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    placeholder = { Text("搜索频道或影片") },
                                    singleLine = true,
                                    modifier = Modifier.width(if (dual) 280.dp else 170.dp)
                                )
                                TextButton(onClick = { searchOpen = false; searchQuery = "" }) {
                                    Text("取消", color = glass.textSecondary)
                                }
                            } else {
                                TextButton(onClick = { searchOpen = true }) {
                                    Text("搜索", color = glass.textPrimary)
                                }
                            }
                        }

                        Box(
                            modifier = Modifier.fillMaxSize()
                                .padding(top = 78.dp, bottom = if (!dual && !landscapeImmersiveLayout) 86.dp else 10.dp)
                        ) {
                            when {
                                searchOpen && searchQuery.isNotBlank() -> {
                                    SearchResults(
                                        query = searchQuery,
                                        live = visibleMerged(MobileTab.HOME),
                                        library = library.toList(),
                                        glass = glass,
                                        onPlayLive = { merged -> tabName = MobileTab.LIVE.name; playMerged(merged) },
                                        onOpenLibrary = { entry ->
                                            selectedLibraryId = entry.id
                                            libraryDetailOpen = !dual
                                            tabName = MobileTab.LIBRARY.name
                                            searchOpen = false; searchQuery = ""
                                        }
                                    )
                                }
                                tab == MobileTab.HOME -> HomeTab(
                                    glass = glass,
                                    dual = dual,
                                    history = history.toList(),
                                    library = library.toList(),
                                    favorites = visibleMerged(MobileTab.HOME).filter { favoriteKeys.contains(it.key) },
                                    hasSubscriptions = subscriptions.isNotEmpty(),
                                    onGoSettings = { tabName = MobileTab.SETTINGS.name },
                                    onPlayHistory = { entry -> playHistoryEntry(entry, mergedChannels, library.toList()) { url, title, headers, lib ->
                                        if (entry.kind == "library") playLibrary(url, title, headers, lib)
                                        else {
                                            val merged = mergedChannels.firstOrNull { it.key == entry.refId }
                                            val route = merged?.routes?.firstOrNull { it.url == entry.url } ?: merged?.routes?.firstOrNull()
                                            if (merged != null && route != null) playRoute(route, merged)
                                            else startPlayback(NowPlaying(entry.title, entry.url, kind = "live", refId = entry.refId))
                                        }
                                    } },
                                    onPlayLive = { merged -> tabName = MobileTab.LIVE.name; playMerged(merged) },
                                    onOpenLibrary = { entry ->
                                        selectedLibraryId = entry.id
                                        libraryDetailOpen = !dual
                                        tabName = MobileTab.LIBRARY.name
                                    }
                                )
                                tab == MobileTab.LIVE -> LiveTab(
                                    glass = glass,
                                    dual = dual,
                                    playerAdapter = playerAdapter,
                                    nowPlaying = nowPlaying,
                                    categories = FixedLiveCategories,
                                    selectedCategory = selectedCategory,
                                    onCategory = { selectedCategory = it },
                                    channels = displayedLive,
                                    selectedKey = selectedChannelKey,
                                    favoriteKeys = favoriteKeys,
                                    listState = liveListState,
                                    hasSubscriptions = subscriptions.isNotEmpty(),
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
                                    onFullscreen = { manualImmersive = true; immersive = true }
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
                                    onGoSettings = { tabName = MobileTab.SETTINGS.name },
                                    onSelect = { entry ->
                                        selectedLibraryId = entry.id
                                        if (!dual) libraryDetailOpen = true
                                    },
                                    onCloseDetail = { libraryDetailOpen = false },
                                    onToggleLike = { entry ->
                                        if (likedIds.contains(entry.id)) likedIds.remove(entry.id) else likedIds.add(entry.id)
                                        persist()
                                    },
                                    onPlay = { url, title, headers -> playLibrary(url, title, headers, selectedLibrary) },
                                    playerAdapter = playerAdapter,
                                    nowPlaying = nowPlaying,
                                    onFullscreen = { manualImmersive = true; immersive = true }
                                )
                                tab == MobileTab.MINE -> MineTab(
                                    glass = glass,
                                    history = history.toList(),
                                    favoriteLive = visibleMerged(MobileTab.HOME).filter { favoriteKeys.contains(it.key) },
                                    likedLibrary = library.filter { likedIds.contains(it.id) },
                                    onClearHistory = { history.clear(); persist(); notice = "观看历史已清空" },
                                    onPlayLive = { merged -> tabName = MobileTab.LIVE.name; playMerged(merged) },
                                    onOpenLibrary = { entry ->
                                        selectedLibraryId = entry.id
                                        libraryDetailOpen = !dual
                                        tabName = MobileTab.LIBRARY.name
                                    },
                                    onPlayHistory = { entry ->
                                        val merged = mergedChannels.firstOrNull { it.key == entry.refId }
                                        val route = merged?.routes?.firstOrNull { it.url == entry.url } ?: merged?.routes?.firstOrNull()
                                        val lib = library.firstOrNull { it.id == entry.refId }
                                        when {
                                            entry.kind == "library" && lib != null ->
                                                playLibrary(lib.playUrl.ifBlank { entry.url }, entry.title, lib.headers, lib)
                                            merged != null && route != null -> {
                                                tabName = MobileTab.LIVE.name
                                                playRoute(route, merged)
                                            }
                                            else -> startPlayback(NowPlaying(entry.title, entry.url, kind = entry.kind, refId = entry.refId))
                                        }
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
                                    onResyncTrusted = { device -> resyncTrusted(device) },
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
                                    }
                                )
                            }
                        }

                        notice?.let { text ->
                            Text(
                                text, color = glass.textPrimary, fontSize = 13.sp,
                                modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter)
                                    .padding(horizontal = 14.dp)
                                    .padding(bottom = if (!dual && !landscapeImmersiveLayout) 92.dp else 14.dp)
                                    .buluskyGlassSurface(glass, 14.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }

                        if (!dual && !landscapeImmersiveLayout) {
                            NavigationBar(
                                containerColor = if (glass.dark) Color(0xFF101828) else Color.White,
                                modifier = Modifier.align(Alignment.BottomCenter)
                            ) {
                                MobileTab.entries.forEach { item ->
                                    NavigationBarItem(
                                        selected = tab == item,
                                        onClick = { tabName = item.name },
                                        icon = {},
                                        label = { Text(item.label) }
                                    )
                                }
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
            onSubmit = { input ->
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
                    PasswordPurpose.SET, PasswordPurpose.CHANGE -> {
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
                notice = "挂载已保存，正在扫描影视库…"
                scanLibrary()
            },
            onSaveMediaServer = { mount ->
                store.saveImportedMediaServer(mount)
                pendingMount = null
                persist()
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

private fun hostLabel(serverUrl: String): String =
    serverUrl.removePrefix("http://").removePrefix("https://").trimEnd('/').ifBlank { "挂载" }

private fun playHistoryEntry(
    entry: HistoryEntry,
    merged: List<MergedChannel>,
    library: List<LibraryEntry>,
    play: (String, String, Map<String, String>, LibraryEntry?) -> Unit
) {
    val lib = library.firstOrNull { it.id == entry.refId }
    if (entry.kind == "library" && lib != null) {
        play(lib.playUrl.ifBlank { entry.url }, entry.title, lib.headers, lib)
    } else {
        play(entry.url, entry.title, emptyMap(), null)
    }
}

@Composable
private fun SplashOverlay(onFinished: () -> Unit) {
    val logoAlpha = remember { Animatable(0f) }
    val logoScale = remember { Animatable(0.96f) }
    val overlayAlpha = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        val easeOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
        kotlinx.coroutines.coroutineScope {
            launch { logoAlpha.animateTo(1f, tween(600, easing = easeOut)) }
            launch { logoScale.animateTo(1f, tween(600, easing = easeOut)) }
        }
        delay(900L)
        overlayAlpha.animateTo(0f, tween(500, easing = CubicBezierEasing(0.55f, 0f, 0.55f, 0.2f)))
        onFinished()
    }
    Box(
        modifier = Modifier.fillMaxSize().alpha(overlayAlpha.value).background(Color(0xFF040814)),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.bulusky_logo_3d),
            contentDescription = "Bulusky",
            contentScale = ContentScale.Fit,
            modifier = Modifier.width(260.dp).scale(logoScale.value).alpha(logoAlpha.value)
        )
    }
}

@Composable
private fun PlayerSurface(adapter: Media3PlayerAdapter, modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier.background(Color.Black),
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                player = adapter.getOrCreatePlayer()
            }
        },
        update = { view ->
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
    onSubmit: (String) -> String?
) {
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
            Button(onClick = { error = onSubmit(input) }) { Text("确认") }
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
private fun EmptyState(glass: GlassState, title: String, actionLabel: String, onAction: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Image(
                painter = painterResource(id = R.drawable.bulusky_icon_3d),
                contentDescription = "Bulusky",
                modifier = Modifier.size(72.dp)
            )
            Text(title, color = glass.textSecondary, fontSize = 15.sp)
            Button(onClick = onAction) { Text(actionLabel) }
        }
    }
}

@Composable
private fun HomeTab(
    glass: GlassState,
    dual: Boolean,
    history: List<HistoryEntry>,
    library: List<LibraryEntry>,
    favorites: List<MergedChannel>,
    hasSubscriptions: Boolean,
    onGoSettings: () -> Unit,
    onPlayHistory: (HistoryEntry) -> Unit,
    onPlayLive: (MergedChannel) -> Unit,
    onOpenLibrary: (LibraryEntry) -> Unit
) {
    if (history.isEmpty() && library.isEmpty() && favorites.isEmpty()) {
        EmptyState(
            glass,
            if (hasSubscriptions) "暂无内容，订阅更新后将在这里显示" else "纯播放器不内置内容，请先添加订阅或挂载影视库",
            "前往设置添加"
        ) { onGoSettings() }
        return
    }
    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Hero 只用用户真实挂载资源，不造假海报/评分
        val hero = library.firstOrNull { it.posterUrl.isNotBlank() } ?: library.firstOrNull()
        if (hero != null) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        .aspectRatio(if (dual) 21f / 9f else 16f / 9f)
                        .clip(RoundedCornerShape(20.dp))
                        .clickable { onOpenLibrary(hero) }
                ) {
                    PosterImage(hero, glass, Modifier.fillMaxSize())
                    Column(
                        modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                            .background(Color(0x99000000)).padding(16.dp)
                    ) {
                        Text(hero.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val meta = listOf(hero.year, hero.subText, hero.sourceLabel)
                            .filter { it.isNotBlank() }.distinct().joinToString(" · ")
                        if (meta.isNotBlank()) Text(meta, color = Color(0xFFD6DEEA), fontSize = 13.sp)
                    }
                }
            }
        }
        if (history.isNotEmpty()) {
            item { SectionTitle("继续观看", glass) }
            item {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    items(history.take(12), key = { it.kind + it.url }) { entry ->
                        Column(
                            modifier = Modifier.width(128.dp).buluskyGlassSurface(glass, 14.dp)
                                .clickable { onPlayHistory(entry) }.padding(12.dp)
                        ) {
                            Text(entry.title, color = glass.textPrimary, fontSize = 14.sp,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(if (entry.kind == "library") "影视" else "直播",
                                color = glass.textSecondary, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        if (favorites.isNotEmpty()) {
            item { SectionTitle("喜欢的频道", glass) }
            items(favorites.take(8), key = { it.key }) { merged ->
                ChannelRow(merged, glass, selected = false, favorite = true,
                    onPlay = { onPlayLive(merged) }, onToggleFavorite = null, onShowRoutes = null)
            }
        }
        if (library.isNotEmpty()) {
            item { SectionTitle("影视库", glass) }
            item {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    items(library.take(12), key = { it.id }) { entry ->
                        Column(modifier = Modifier.width(104.dp).clickable { onOpenLibrary(entry) }) {
                            PosterImage(entry, glass, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                            Spacer(Modifier.height(4.dp))
                            Text(entry.title, color = glass.textPrimary, fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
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
    onShowRoutes: (() -> Unit)?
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
            .buluskyGlassSurface(glass, 14.dp)
            .clickable { onPlay() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val bmp = logo
        if (bmp != null) {
            Image(bitmap = bmp.asImageBitmap(), contentDescription = merged.name,
                contentScale = ContentScale.Fit, modifier = Modifier.size(40.dp))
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
        }
        if (onShowRoutes != null && merged.routes.size > 1) {
            TextButton(onClick = onShowRoutes) { Text("线路", color = glass.textSecondary) }
        }
        if (onToggleFavorite != null) {
            TextButton(onClick = onToggleFavorite) {
                Text(if (favorite) "已喜欢" else "喜欢", color = if (favorite) glass.accent else glass.textSecondary)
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
    channels: List<MergedChannel>,
    selectedKey: String?,
    favoriteKeys: List<String>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    hasSubscriptions: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onGoSettings: () -> Unit,
    onPlay: (MergedChannel) -> Unit,
    onToggleFavorite: (MergedChannel) -> Unit,
    onShowRoutes: (MergedChannel) -> Unit,
    onFullscreen: () -> Unit
) {
    val categoryRow: @Composable () -> Unit = {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            items(categories, key = { it }) { category ->
                FilterChip(
                    selected = selectedCategory == category,
                    onClick = { onCategory(category) },
                    label = { Text(category) }
                )
            }
            item {
                TextButton(onClick = onRefresh) {
                    Text(if (refreshing) "更新中…" else "刷新订阅", color = glass.accent)
                }
            }
        }
    }
    val channelList: @Composable (Modifier) -> Unit = { modifier ->
        if (channels.isEmpty()) {
            Box(modifier = modifier.padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (hasSubscriptions) "该分类下暂无频道" else "尚未添加订阅",
                        color = glass.textSecondary, fontSize = 15.sp
                    )
                    Button(onClick = if (hasSubscriptions) onRefresh else onGoSettings) {
                        Text(if (hasSubscriptions) "刷新订阅" else "添加订阅")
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
                        onShowRoutes = { onShowRoutes(merged) }
                    )
                }
                item { Spacer(Modifier.height(14.dp)) }
            }
        }
    }
    val playerPane: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier = modifier) {
            Box(
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(16.dp)).background(Color.Black)
            ) {
                if (nowPlaying != null) {
                    PlayerSurface(playerAdapter, Modifier.fillMaxSize())
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("选择频道开始播放", color = Color(0xFFA3B0C2), fontSize = 14.sp)
                    }
                }
            }
            if (nowPlaying != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(nowPlaying.title, color = glass.textPrimary, fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        val exo = runCatching { playerAdapter.getOrCreatePlayer() }.getOrNull()
                        if (exo?.isPlaying == true) exo.pause() else exo?.play()
                    }) { Text("播放/暂停", color = glass.accent) }
                    TextButton(onClick = onFullscreen) { Text("全屏", color = glass.accent) }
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
                playerPane(Modifier.fillMaxWidth())
                val selected = channels.firstOrNull { it.key == selectedKey }
                if (selected != null) {
                    Text(
                        listOf(selected.group, "${selected.routes.size} 条线路").joinToString(" · "),
                        color = glass.textSecondary, fontSize = 13.sp
                    )
                }
            }
        }
    } else {
        // 手机竖屏单列：播放区在上、分类与列表在下
        Column(modifier = Modifier.fillMaxSize()) {
            playerPane(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp))
            categoryRow()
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
    onGoSettings: () -> Unit,
    onSelect: (LibraryEntry) -> Unit,
    onCloseDetail: () -> Unit,
    onToggleLike: (LibraryEntry) -> Unit,
    onPlay: (String, String, Map<String, String>) -> Unit,
    playerAdapter: Media3PlayerAdapter,
    nowPlaying: NowPlaying?,
    onFullscreen: () -> Unit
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
                        .aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp)).background(Color.Black)
                ) {
                    PlayerSurface(playerAdapter, Modifier.fillMaxSize())
                    TextButton(
                        onClick = onFullscreen,
                        modifier = Modifier.align(Alignment.BottomEnd)
                    ) { Text("全屏", color = Color.White) }
                }
            }
            LibraryDetailPane(
                entry = selected, glass = glass,
                liked = likedIds.contains(selected.id),
                onToggleLike = { onToggleLike(selected) },
                onPlay = onPlay, onClose = onCloseDetail,
                modifier = Modifier.weight(1f).fillMaxWidth()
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
                    FilterChip(
                        selected = sourceFilter == source,
                        onClick = { onSourceFilter(source) },
                        label = { Text(source) }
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
            }
            if (filtered.isEmpty()) {
                EmptyState(glass, "暂无影视资源，请挂载 WebDAV 或登录媒体服务器", "前往设置挂载") { onGoSettings() }
            } else {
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
                                    .aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp)).background(Color.Black)
                            ) {
                                PlayerSurface(playerAdapter, Modifier.fillMaxSize())
                                TextButton(
                                    onClick = onFullscreen,
                                    modifier = Modifier.align(Alignment.BottomEnd)
                                ) { Text("全屏", color = Color.White) }
                            }
                        }
                        LibraryDetailPane(
                            entry = selected, glass = glass,
                            liked = likedIds.contains(selected.id),
                            onToggleLike = { onToggleLike(selected) },
                            onPlay = onPlay, onClose = null,
                            modifier = Modifier.weight(1f).fillMaxWidth()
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

@Composable
private fun MineTab(
    glass: GlassState,
    history: List<HistoryEntry>,
    favoriteLive: List<MergedChannel>,
    likedLibrary: List<LibraryEntry>,
    onClearHistory: () -> Unit,
    onPlayLive: (MergedChannel) -> Unit,
    onOpenLibrary: (LibraryEntry) -> Unit,
    onPlayHistory: (HistoryEntry) -> Unit
) {
    if (history.isEmpty() && favoriteLive.isEmpty() && likedLibrary.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("暂无历史与喜欢，播放或点喜欢后将在这里显示", color = glass.textSecondary, fontSize = 15.sp)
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
                    Box(Modifier.weight(1f)) { SectionTitle("观看历史", glass) }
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
                    Column(Modifier.weight(1f)) {
                        Text(entry.title, color = glass.textPrimary, fontSize = 15.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (entry.kind == "library") "影视" else "直播",
                            color = glass.textSecondary, fontSize = 12.sp)
                    }
                    Text("播放", color = glass.accent, fontSize = 13.sp)
                }
            }
        }
        if (favoriteLive.isNotEmpty()) {
            item { SectionTitle("喜欢的频道", glass) }
            items(favoriteLive, key = { it.key }) { merged ->
                ChannelRow(merged, glass, selected = false, favorite = true,
                    onPlay = { onPlayLive(merged) }, onToggleFavorite = null, onShowRoutes = null)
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

@Composable
private fun SearchResults(
    query: String,
    live: List<MergedChannel>,
    library: List<LibraryEntry>,
    glass: GlassState,
    onPlayLive: (MergedChannel) -> Unit,
    onOpenLibrary: (LibraryEntry) -> Unit
) {
    val q = query.trim()
    val liveHits = live.filter { it.name.contains(q, true) || it.group.contains(q, true) }
    val libraryHits = library.filter { it.title.contains(q, true) }
    if (liveHits.isEmpty() && libraryHits.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("没有找到相关内容", color = glass.textSecondary, fontSize = 15.sp)
        }
        return
    }
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        if (liveHits.isNotEmpty()) {
            item { SectionTitle("直播频道", glass) }
            items(liveHits, key = { it.key }) { merged ->
                ChannelRow(merged, glass, selected = false, favorite = false,
                    onPlay = { onPlayLive(merged) }, onToggleFavorite = null, onShowRoutes = null)
            }
        }
        if (libraryHits.isNotEmpty()) {
            item { SectionTitle("影视", glass) }
            items(libraryHits, key = { it.id }) { entry ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp)
                        .buluskyGlassSurface(glass, 14.dp)
                        .clickable { onOpenLibrary(entry) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PosterImage(entry, glass, Modifier.width(44.dp).aspectRatio(2f / 3f))
                    Spacer(Modifier.width(12.dp))
                    Text(entry.title, color = glass.textPrimary, fontSize = 15.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun SettingsSection(glass: GlassState, title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 5.dp)
            .buluskyGlassSurface(glass, 18.dp).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(title, color = glass.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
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
    onResyncTrusted: (TrustedDevice) -> Unit,
    onDeleteExtraWebDav: (Int) -> Unit,
    onDeleteExtraMediaServer: (Int) -> Unit,
    aiContext: String,
    subscriptions: List<MobileSubscription>,
    channelCount: Int,
    refreshing: Boolean,
    onAddSubscription: (String, String) -> Unit,
    onToggleSubscription: (MobileSubscription) -> Unit,
    onDeleteSubscription: (MobileSubscription) -> Unit,
    onRefreshSubscriptions: () -> Unit,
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
    onResetConfig: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var subName by remember { mutableStateOf("") }
    var subUrl by remember { mutableStateOf("") }
    var davUrl by remember { mutableStateOf(store.webDav.serverUrl) }
    var davPath by remember { mutableStateOf(store.webDav.path) }
    var davUser by remember { mutableStateOf(store.webDav.username) }
    var davPass by remember { mutableStateOf(store.webDav.password) }
    var serverType by remember { mutableStateOf(store.mediaServer.type) }
    var serverUrl by remember { mutableStateOf(store.mediaServer.serverUrl) }
    var serverUser by remember { mutableStateOf(store.mediaServer.username) }
    var serverPass by remember { mutableStateOf(store.mediaServer.password) }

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
            SettingsSection(glass, "直播订阅") {
                Text(
                    "支持 M3U、TXT、JSON 与 Xtream，多源同名频道自动合并为多线路，每 6 小时自动更新，失败保留原列表。当前共 $channelCount 个频道。",
                    color = glass.textSecondary, fontSize = 13.sp
                )
                OutlinedTextField(subName, { subName = it }, label = { Text("订阅名称（可不填）") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(subUrl, { subUrl = it }, label = { Text("订阅地址") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val url = subUrl.trim()
                        if (url.isBlank()) {
                            onNotice("请输入订阅地址")
                        } else {
                            onAddSubscription(subName.trim().ifBlank { "直播源 ${subscriptions.size + 1}" }, url)
                            subName = ""; subUrl = ""
                        }
                    }) { Text("添加订阅") }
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
                                com.bulusky.tv.core.SecurityUtils.redactUrl(sub.url),
                                color = glass.textSecondary, fontSize = 11.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(checked = sub.enabled, onCheckedChange = { onToggleSubscription(sub) })
                        TextButton(onClick = { onDeleteSubscription(sub) }) {
                            Text("删除", color = Color(0xFFF28B82))
                        }
                    }
                }
            }
        }
        item {
            SettingsSection(glass, "影视挂载 · WebDAV") {
                Text("扫描挂载目录生成海报墙，优先读取 NFO 刮削信息，海报与目录离线缓存。账号密码只加密存本机。",
                    color = glass.textSecondary, fontSize = 13.sp)
                OutlinedTextField(davUrl, { davUrl = it }, label = { Text("服务器地址") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(davPath, { davPath = it }, label = { Text("挂载路径") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(davUser, { davUser = it }, label = { Text("账号") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(davPass, { davPass = it }, label = { Text("密码") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        store.webDav = WebDavMount(davUrl.trim(), davPath.trim().ifBlank { "/dav" }, davUser.trim(), davPass)
                        onPersist()
                        onScanLibrary()
                    }) { Text(if (scanning) "扫描中…" else "保存并扫描") }
                    TextButton(onClick = {
                        val mount = WebDavMount(davUrl.trim(), davPath.trim().ifBlank { "/dav" }, davUser.trim(), davPass)
                        scope.launch {
                            val (ok, message) = MobileWebDavScanner.testConnection(mount)
                            onNotice(message)
                            if (ok) {
                                store.webDav = mount
                                onPersist()
                            }
                        }
                    }) { Text("测试连接", color = glass.accent) }
                }
            }
        }
        item {
            SettingsSection(glass, "影视挂载 · Emby / Jellyfin") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Emby", "Jellyfin").forEach { type ->
                        FilterChip(selected = serverType == type, onClick = { serverType = type },
                            label = { Text(type) })
                    }
                }
                OutlinedTextField(serverUrl, { serverUrl = it }, label = { Text("服务器地址") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(serverUser, { serverUser = it }, label = { Text("账号") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(serverPass, { serverPass = it }, label = { Text("密码") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth())
                Button(onClick = {
                    val mount = MediaServerMount(serverType, serverUrl.trim(), serverUser.trim(), serverPass)
                    scope.launch {
                        val (loggedIn, message) = MobileMediaServerClient.login(mount)
                        onNotice(message)
                        if (loggedIn != null) {
                            store.mediaServer = loggedIn
                            onPersist()
                            onScanLibrary()
                        }
                    }
                }) { Text("登录并同步影视库") }
                if (store.mediaServer.token.isNotBlank()) {
                    Text("已登录 ${store.mediaServer.type}，可直接刷新扫描影视库。",
                        color = glass.textSecondary, fontSize = 13.sp)
                }
            }
        }
        item {
            SettingsSection(glass, "外观") {
                Text("液态玻璃为真实背景模糊；正常为实心；跟随系统随系统深浅切换。",
                    color = glass.textSecondary, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        GlassMode.GLASS to "液态玻璃",
                        GlassMode.SOLID to "正常",
                        GlassMode.SYSTEM to "跟随系统"
                    ).forEach { (mode, label) ->
                        FilterChip(selected = glassMode == mode, onClick = { onGlassMode(mode) },
                            label = { Text(label) })
                    }
                }
                Text("玻璃强度 ${(glassStrength * 100).toInt()}%（模糊与染色浓度，立即生效并保存）",
                    color = glass.textSecondary, fontSize = 13.sp)
                Slider(
                    value = glassStrength,
                    onValueChange = { onGlassStrength(it) },
                    onValueChangeFinished = onGlassStrengthFinished,
                    valueRange = 0f..1f,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        item {
            SettingsSection(glass, "扫码导入 / 同步到其他设备") {
                Text(
                    "手机已配好后，扫其他 Bulusky 设备主页二维码，即可同步直播源、影视挂载、观看记录、收藏与设置（首次需在手机确认，加密传输）；" +
                        "也可扫其他软件的挂载码（WebDAV / Emby / Jellyfin）直接导入。",
                    color = glass.textSecondary, fontSize = 13.sp
                )
                Button(onClick = onOpenScan) { Text("打开扫码") }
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
                        }
                    }
                }
                if (store.extraWebDavMounts.isNotEmpty() || store.extraMediaServers.isNotEmpty()) {
                    Text("扫码导入的额外挂载", color = glass.textPrimary, fontSize = 14.sp,
                        fontWeight = FontWeight.Bold)
                    store.extraWebDavMounts.forEachIndexed { index, mount ->
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("WebDAV · ${mount.name.ifBlank { hostLabel(mount.serverUrl) }}",
                                    color = glass.textPrimary, fontSize = 14.sp)
                                Text(mount.serverUrl + mount.path, color = glass.textSecondary, fontSize = 11.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = { onDeleteExtraWebDav(index) }) {
                                Text("删除", color = Color(0xFFF28B82))
                            }
                        }
                    }
                    store.extraMediaServers.forEachIndexed { index, mount ->
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${mount.type} · ${mount.name.ifBlank { hostLabel(mount.serverUrl) }}",
                                    color = glass.textPrimary, fontSize = 14.sp)
                                Text(mount.serverUrl, color = glass.textSecondary, fontSize = 11.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = { onDeleteExtraMediaServer(index) }) {
                                Text("删除", color = Color(0xFFF28B82))
                            }
                        }
                    }
                }
            }
        }
        item {
            AiSettingsSection(glass = glass, aiContext = aiContext, onNotice = onNotice)
        }
        item {
            SettingsSection(glass, "播放") {
                Text("智能解码：硬解优先，失败自动软解重试，并按频道记住选择。",
                    color = glass.textSecondary, fontSize = 13.sp)
                TextButton(onClick = {
                    context.getSharedPreferences("bulusky_decode", Context.MODE_PRIVATE).edit().clear().apply()
                    onNotice("解码记忆已清除，下次播放恢复硬解优先")
                }) { Text("清除解码记忆", color = glass.accent) }
            }
        }
        item {
            SettingsSection(glass, "局域网同步") {
                Text("无云端：另一台设备扫二维码或打开地址，输入配对码即可推送订阅到本机；也可从对方设备拉取订阅。",
                    color = glass.textSecondary, fontSize = 13.sp)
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
        if (securityRevealed) {
            item {
                SettingsSection(glass, "安全与隐私") {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("隐藏受保护分组", color = glass.textPrimary, fontSize = 14.sp)
                            Text("受保护频道不进搜索、喜欢、历史与首页，解锁后仅在直播中显示，切到普通频道自动上锁。",
                                color = glass.textSecondary, fontSize = 12.sp)
                        }
                        Switch(checked = protectedEnabled, onCheckedChange = onProtectedEnabled)
                    }
                    if (allGroups.isNotEmpty()) {
                        Text("选择受保护分组（敏感分组自动受保护）", color = glass.textSecondary, fontSize = 13.sp)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(allGroups, key = { it }) { group ->
                                FilterChip(
                                    selected = protectedGroups.contains(group) || isSensitiveGroup(group),
                                    onClick = { if (!isSensitiveGroup(group)) onToggleProtectedGroup(group) },
                                    label = { Text(group) }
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
                Text("纯播放器：不内置内容源，所有频道与影片均来自你的订阅与挂载。",
                    color = glass.textSecondary, fontSize = 13.sp)
                if (store.loadFailed) {
                    Text("配置读取失败，原文件已保留未覆盖。确认后可按当前内容重新保存。",
                        color = Color(0xFFF28B82), fontSize = 13.sp)
                    Button(onClick = onResetConfig) { Text("按当前内容重新保存配置") }
                }
            }
        }
        item { Spacer(Modifier.height(18.dp)) }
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

    fun saveConfig(): BuluskyAIConfig {
        val cfg = currentConfig()
        cfg.save(context)
        hasSavedKey = cfg.apiKey.isNotBlank()
        keyCleared = false
        apiKeyInput = ""
        return cfg
    }

    fun ask(findTitle: Boolean) {
        val question = prompt.trim()
        if (question.isBlank()) {
            onNotice(if (findTitle) "请先输入想找的影片或类型" else "请先输入问题")
            return
        }
        val cfg = saveConfig()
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
                Text("Key 只加密存本机；Ollama 本机服务可免 Key。",
                    color = glass.textSecondary, fontSize = 12.sp)
            }
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(BuluskyAIPresets.all, key = { it.name }) { item ->
                FilterChip(
                    selected = preset == item.name,
                    onClick = {
                        preset = item.name
                        if (item.baseUrl.isNotBlank()) baseUrl = item.baseUrl
                        if (item.model.isNotBlank()) model = item.model
                    },
                    label = { Text(item.name) }
                )
            }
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
                saveConfig()
                onNotice("AI 设置已保存")
            }) { Text("保存 AI 设置") }
            if (hasSavedKey) {
                TextButton(onClick = {
                    keyCleared = true
                    apiKeyInput = ""
                    saveConfig()
                    onNotice("API Key 已清除")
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
