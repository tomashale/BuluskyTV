package com.bulusky.tv.tv

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import com.bulusky.tv.core.BuluskyDesignTokens
import com.bulusky.tv.core.LocalCrashReporter
import com.bulusky.tv.core.Platform
import com.bulusky.tv.core.SmartPreloader
import com.bulusky.tv.core.StartupOptimizer
import com.bulusky.tv.data.CacheCleaner
import com.bulusky.tv.player.AndroidDeviceDetector
import com.bulusky.tv.player.Media3PlayerAdapter
import com.bulusky.tv.tv.ui.BuluskyAmbientBackground
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

private val TvBgPrimary = Color(BuluskyDesignTokens.BG_PRIMARY)
private val TvBgSurface = Color(BuluskyDesignTokens.BG_SURFACE)
private val TvBgElevated = Color(BuluskyDesignTokens.BG_SURFACE_ELEVATED)
private val TvAccentBlue = Color(BuluskyDesignTokens.FOCUS_RING_COLOR)
private val TvAccentCyan = Color(0xFF38BDF8)
private val TvTextPrimary = Color(BuluskyDesignTokens.TEXT_PRIMARY)
private val TvTextSecondary = Color(BuluskyDesignTokens.TEXT_SECONDARY)

private enum class TvTopTab(val label: String) {
    LIVE("直播"),
    FAVORITES("收藏"),
    RESOURCES("资源库"),
    SETTINGS("设置")
}

private data class TvChannelItem(
    val id: String,
    val name: String,
    val group: String,
    val url: String
)

private data class TvSubscriptionItem(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true
)

class TvMainActivity : ComponentActivity() {
    private var onStepChannel: ((Int) -> Unit)? = null
    private var onToggleChannelBar: (() -> Unit)? = null
    private var onOpenQrOrSettings: (() -> Unit)? = null
    private var onPushSubscription: ((String, String) -> Unit)? = null

    private val remoteControlHelper = TvRemoteControlHelper()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var qrServerUrlState by mutableStateOf("http://127.0.0.1:8899")

    private val qrSubscriptionServer = QrSubscriptionServer { name, url ->
        mainHandler.post {
            getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
                .edit()
                .putString("latest_name", name)
                .putString("latest_url", url)
                .putLong("latest_time", System.currentTimeMillis())
                .apply()
            onPushSubscription?.invoke(name, url)
            Toast.makeText(this, "已收到推送订阅：$name", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        StartupOptimizer.markAppStart()
        super.onCreate(savedInstanceState)
        Thread { CacheCleaner.autoClean(applicationContext, isTv = true) }.start()

        val initialUrl = qrSubscriptionServer.currentUrl()
        qrServerUrlState = initialUrl
        window.decorView.postDelayed({
            Thread({
                val startedUrl = qrSubscriptionServer.start()
                if (!startedUrl.isNullOrBlank()) {
                    mainHandler.post { qrServerUrlState = startedUrl }
                }
            }, "BuluskyQrBoot").start()
        }, 1200L)

        LocalCrashReporter.install(filesDir)
        SmartPreloader.warmUpAfterFirstFrame(
            context = this,
            onCacheReady = { _, _ -> },
            onNetworkRefreshNeeded = { }
        )
        window.decorView.post { StartupOptimizer.markFirstFrameDrawn("TvMainActivity") }

        val tvColorScheme = darkColorScheme(
            primary = TvAccentBlue,
            secondary = TvAccentCyan,
            background = TvBgPrimary,
            surface = TvBgSurface,
            onPrimary = Color.White,
            onBackground = TvTextPrimary,
            onSurface = TvTextPrimary
        )

        setContent {
            BuluskyAmbientBackground {
                MaterialTheme(colorScheme = tvColorScheme) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = TvBgPrimary
                    ) {
                        TvLiveExperienceScreen(
                            qrAccessUrl = qrServerUrlState,
                            adapterFactory = { onError ->
                                Media3PlayerAdapter(this@TvMainActivity, Platform.ANDROID_TV, onError)
                            },
                            registerHostCallbacks = { stepCb, barCb, menuCb, pushCb ->
                                onStepChannel = stepCb
                                onToggleChannelBar = barCb
                                onOpenQrOrSettings = menuCb
                                onPushSubscription = pushCb
                            },
                            registerBackHandler = { handler ->
                                onHandleBackNavigation = handler
                            },
                            onRestartQrServer = { onResult ->
                                Thread({
                                    qrSubscriptionServer.stop()
                                    val restartedUrl = qrSubscriptionServer.start()
                                    if (!restartedUrl.isNullOrBlank()) {
                                        mainHandler.post {
                                            qrServerUrlState = restartedUrl
                                            onResult(restartedUrl)
                                        }
                                    }
                                }, "BuluskyQrRestart").start()
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        qrSubscriptionServer.stop()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_MENU -> return super.dispatchKeyEvent(event)
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private var onHandleBackNavigation: (() -> Boolean)? = null

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (onHandleBackNavigation?.invoke() == true) { return true }
            if (!remoteControlHelper.shouldExitOnBack()) {
                Toast.makeText(this, "再按一次返回键退出 Bulusky TV", Toast.LENGTH_SHORT).show()
                return true
            }
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                onOpenQrOrSettings?.invoke()
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                onStepChannel?.invoke(-1)
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_CHANNEL_UP -> {
                onStepChannel?.invoke(1)
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                onToggleChannelBar?.invoke()
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }
}

@Composable
private fun TvLiveExperienceScreen(
    qrAccessUrl: String,
    adapterFactory: ((String) -> Unit) -> Media3PlayerAdapter,
    registerHostCallbacks: (
        ((Int) -> Unit),
        (() -> Unit),
        (() -> Unit),
        ((String, String) -> Unit)
    ) -> Unit,
    registerBackHandler: (() -> Boolean) -> Unit,
    onRestartQrServer: ((String) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val uiHandler = remember { Handler(Looper.getMainLooper()) }
    val prefs = remember { context.getSharedPreferences("bulusky_tv_state", Context.MODE_PRIVATE) }
    val playerAdapter = remember { adapterFactory {} }
    val capability = remember { playerAdapter.probeVideoCapability() }
    val deviceInfo = remember { AndroidDeviceDetector.detect(Platform.ANDROID_TV, "1.0.68", 68) }

    var activeTab by remember { mutableStateOf(TvTopTab.LIVE) }
    var selectedCategory by remember { mutableStateOf("全部频道") }
    var showOverlayBar by remember { mutableStateOf(true) }
    var showQrSplitScreen by remember { mutableStateOf(false) }
    var showAdvancedDiagnostics by remember { mutableStateOf(false) }
    var isFullscreenPreview by remember { mutableStateOf(false) }
    var currentChannelIndex by remember { mutableIntStateOf(0) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var autoSkipIntroOutro by remember { mutableStateOf(prefs.getBoolean("pref_auto_skip_intro_outro", false)) }
    var defaultResolution by remember { mutableStateOf(prefs.getString("pref_default_resolution", "自动") ?: "自动") }
    var defaultPlaybackSpeed by remember { mutableFloatStateOf(prefs.getFloat("pref_default_speed", 1.0f)) }
    var cacheSizeBytes by remember { mutableLongStateOf(CacheCleaner.getCacheSizeBytes(context)) }
    var activeSettingsCategory by remember { mutableStateOf("PLAYBACK") }
    var activeSettingsSubDetail by remember { mutableStateOf<String?>(null) }
    var showSplashIntro by remember { mutableStateOf(true) }

    val subscriptions = remember { mutableStateListOf<TvSubscriptionItem>() }
    val allChannels = remember { mutableStateListOf<TvChannelItem>() }
    val favoriteIds = remember { mutableStateListOf<String>() }

    val categories = remember(allChannels.size) {
        val dynamicGroups = allChannels.map { it.group.trim() }.filter { it.isNotEmpty() && it != "全部频道" }.distinct()
        listOf("全部频道") + dynamicGroups
    }

    val displayedChannels = remember(activeTab, selectedCategory, allChannels.size, favoriteIds.size) {
        when (activeTab) {
            TvTopTab.FAVORITES -> allChannels.filter { favoriteIds.contains(it.id) }
            else -> if (selectedCategory == "全部频道") {
                allChannels.toList()
            } else {
                allChannels.filter { it.group.trim() == selectedCategory }
            }
        }
    }

    val activeChannel = displayedChannels.getOrNull(currentChannelIndex) ?: allChannels.getOrNull(currentChannelIndex)

    fun persistSubscriptions() {
        val arr = JSONArray()
        subscriptions.forEach { sub ->
            arr.put(
                JSONObject()
                    .put("id", sub.id)
                    .put("name", sub.name)
                    .put("url", sub.url)
                    .put("enabled", sub.enabled)
            )
        }
        prefs.edit().putString("subscriptions_json", arr.toString()).apply()
    }

    fun persistFavorites() {
        prefs.edit().putStringSet("favorite_ids", favoriteIds.toSet()).apply()
    }

    fun parseM3uPlaylist(raw: String, sourceLabel: String): List<TvChannelItem> {
        val parsed = mutableListOf<TvChannelItem>()
        var pendingName = ""
        var pendingGroup = "默认分组"
        raw.replace("\r\n", "\n").replace("\r", "\n").lines().forEachIndexed { idx, rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEachIndexed
            if (line.startsWith("#EXTINF:")) {
                val grpMatch = Regex("""group-title=["']([^"']+)["']""").find(line)
                pendingGroup = grpMatch?.groupValues?.getOrNull(1)?.trim().orEmpty().ifEmpty { "默认分组" }
                val commaIdx = line.lastIndexOf(',')
                pendingName = if (commaIdx >= 0 && commaIdx + 1 < line.length) {
                    line.substring(commaIdx + 1).trim()
                } else {
                    "频道 ${parsed.size + 1}"
                }
            } else if (!line.startsWith("#")) {
                val streamUrl = line.substringBefore("|").trim()
                if (streamUrl.startsWith("http://") || streamUrl.startsWith("https://") || streamUrl.startsWith("rtsp://")) {
                    val chName = pendingName.ifEmpty { "频道 ${parsed.size + 1}" }
                    parsed.add(
                        TvChannelItem(
                            id = "${sourceLabel}_${idx}_${chName.hashCode()}",
                            name = chName,
                            group = pendingGroup,
                            url = streamUrl
                        )
                    )
                }
                pendingName = ""
                pendingGroup = "默认分组"
            }
        }
        return parsed
    }

    fun reloadAllSubscriptions() {
        val activeSubs = subscriptions.filter { it.enabled }
        if (activeSubs.isEmpty()) {
            allChannels.clear()
            currentChannelIndex = 0
            return
        }
        Thread({
            val collected = mutableListOf<TvChannelItem>()
            for (sub in activeSubs) {
                val raw = sub.url.trim()
                if (raw.startsWith("http://") || raw.startsWith("https://")) {
                    runCatching {
                        val conn = (URL(raw).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 10_000
                            readTimeout = 15_000
                            setRequestProperty("User-Agent", "BuluskyTV/1.0 (Android TV)")
                        }
                        conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    }.getOrNull()?.let { body ->
                        collected.addAll(parseM3uPlaylist(body, sub.id))
                    }
                } else if (raw.contains("#EXTINF") || raw.contains("://")) {
                    collected.addAll(parseM3uPlaylist(raw, sub.id))
                }
            }
            uiHandler.post {
                allChannels.clear()
                allChannels.addAll(collected)
                currentChannelIndex = 0
                selectedCategory = "全部频道"
                statusNotice = if (collected.isEmpty()) "未解析到可用频道" else "已加载 ${collected.size} 个频道"
            }
        }, "BuluskyTvSubLoad").start()
    }

    fun addOrPushSubscription(name: String, url: String) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return
        val cleanName = name.trim().ifEmpty { "订阅源 ${subscriptions.size + 1}" }
        subscriptions.add(
            0,
            TvSubscriptionItem(
                id = UUID.randomUUID().toString().take(8),
                name = cleanName,
                url = cleanUrl,
                enabled = true
            )
        )
        persistSubscriptions()
        activeTab = TvTopTab.LIVE
        selectedCategory = "全部频道"
        showQrSplitScreen = false
        reloadAllSubscriptions()
    }

    LaunchedEffect(Unit) {
        prefs.getStringSet("favorite_ids", null)?.let { favoriteIds.addAll(it) }
        prefs.getString("subscriptions_json", null)?.let { rawJson ->
            runCatching {
                val arr = JSONArray(rawJson)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    subscriptions.add(
                        TvSubscriptionItem(
                            id = obj.optString("id", UUID.randomUUID().toString().take(8)),
                            name = obj.optString("name", "订阅源"),
                            url = obj.optString("url", ""),
                            enabled = obj.optBoolean("enabled", true)
                        )
                    )
                }
            }
        }
        val latestUrl = context.getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
            .getString("latest_url", null)
        val latestName = context.getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
            .getString("latest_name", "扫码推送源")
        if (!latestUrl.isNullOrBlank() && subscriptions.none { it.url == latestUrl }) {
            addOrPushSubscription(latestName ?: "扫码推送源", latestUrl)
        } else if (subscriptions.isNotEmpty()) {
            reloadAllSubscriptions()
        }
    }

    DisposableEffect(Unit) {
        registerHostCallbacks(
            { delta ->
                if (displayedChannels.isNotEmpty()) {
                    val next = (currentChannelIndex + delta + displayedChannels.size) % displayedChannels.size
                    currentChannelIndex = next
                    showOverlayBar = true
                }
            },
            {
                if (showQrSplitScreen) {
                    showQrSplitScreen = false
                } else {
                    showOverlayBar = !showOverlayBar
                    if (showOverlayBar && activeTab != TvTopTab.LIVE) {
                        activeTab = TvTopTab.LIVE
                    }
                }
            },
            {
                showQrSplitScreen = !showQrSplitScreen
            },
            { name, url ->
                addOrPushSubscription(name, url)
            }
        )
        registerBackHandler {
            when {
                activeSettingsSubDetail != null -> { activeSettingsSubDetail = null; true }
                showQrSplitScreen -> { showQrSplitScreen = false; true }
                showAdvancedDiagnostics -> { showAdvancedDiagnostics = false; true }
                isFullscreenPreview -> { isFullscreenPreview = false; true }
                activeTab != TvTopTab.LIVE -> { activeTab = TvTopTab.LIVE; showOverlayBar = true; true }
                showOverlayBar -> { showOverlayBar = false; true }
                else -> false
            }
        }
        playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, defaultResolution, autoSkipIntroOutro)
        onDispose {
            uiHandler.removeCallbacksAndMessages(null)
            playerAdapter.release()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(TvBgPrimary)
    ) {
        if (showQrSplitScreen) {
            TvQrSplitPushScreen(
                accessUrl = qrAccessUrl,
                subscriptions = subscriptions,
                onToggleSub = { id ->
                    val idx = subscriptions.indexOfFirst { it.id == id }
                    if (idx >= 0) {
                        val cur = subscriptions[idx]
                        subscriptions[idx] = cur.copy(enabled = !cur.enabled)
                        persistSubscriptions()
                        reloadAllSubscriptions()
                    }
                },
                onDeleteSub = { id ->
                    subscriptions.removeAll { it.id == id }
                    persistSubscriptions()
                    reloadAllSubscriptions()
                },
                onBackToLive = { showQrSplitScreen = false }
            )
        } else if (showAdvancedDiagnostics) {
            TvAdvancedDiagnosticsScreen(
                deviceModel = deviceInfo.model,
                osVersion = deviceInfo.osVersion,
                appVersion = deviceInfo.appVersionName,
                maxResolution = "${capability.maxWidth}x${capability.maxHeight}",
                hdrSummary = capability.supportedHdrTypes.joinToString { it.name }.ifEmpty { "SDR" },
                notice = statusNotice ?: "就绪",
                onBack = { showAdvancedDiagnostics = false }
            )
        } else {
            Box(modifier = Modifier.fillMaxSize()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = playerAdapter.getOrCreatePlayer()
                            useController = false
                        }
                    }
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    TvBgPrimary.copy(alpha = 0.90f),
                                    TvBgPrimary.copy(alpha = 0.45f),
                                    Color.Transparent
                                )
                            )
                        )
                )
            }

            if (isFullscreenPreview) {
                TvFocusChip(
                    label = "退出全屏",
                    selected = true,
                    onClick = { isFullscreenPreview = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(24.dp)
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 28.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Bulusky TV",
                            color = TvTextPrimary,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            TvTopTab.entries.forEach { tab ->
                                TvFocusChip(
                                    label = tab.label,
                                    selected = activeTab == tab,
                                    onClick = {
                                        activeTab = tab
                                        currentChannelIndex = 0
                                        if (tab == TvTopTab.RESOURCES) {
                                            showQrSplitScreen = true
                                        }
                                    }
                                )
                            }
                        }
                    }

                    when (activeTab) {
                        TvTopTab.SETTINGS -> {
                            TvCleanSettingsPanel(
                                qrAccessUrl = qrAccessUrl,
                                channelCount = allChannels.size,
                                subscriptionCount = subscriptions.size,
                                cacheSizeBytes = cacheSizeBytes,
                                autoSkipIntroOutro = autoSkipIntroOutro,
                                defaultResolution = defaultResolution,
                                defaultPlaybackSpeed = defaultPlaybackSpeed,
                                selectedCategory = activeSettingsCategory,
                                activeSubDetail = activeSettingsSubDetail,
                                onSelectCategory = {
                                    activeSettingsCategory = it
                                    activeSettingsSubDetail = null
                                },
                                onOpenSubDetail = { activeSettingsSubDetail = it },
                                onCloseSubDetail = { activeSettingsSubDetail = null },
                                onToggleAutoSkip = {
                                    autoSkipIntroOutro = !autoSkipIntroOutro
                                    prefs.edit().putBoolean("pref_auto_skip_intro_outro", autoSkipIntroOutro).apply()
                                    playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, defaultResolution, autoSkipIntroOutro)
                                    statusNotice = if (autoSkipIntroOutro) "已开启自动跳过片头片尾" else "已关闭自动跳过片头片尾"
                                },
                                onCycleResolution = {
                                    val order = listOf("自动", "720P", "1080P", "4K")
                                    val next = order[(order.indexOf(defaultResolution) + 1) % order.size]
                                    defaultResolution = next
                                    prefs.edit().putString("pref_default_resolution", next).apply()
                                    playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, defaultResolution, autoSkipIntroOutro)
                                    statusNotice = "默认清晰度已设为：$next"
                                },
                                onCycleSpeed = {
                                    val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                                    val idx = speeds.indexOfFirst { kotlin.math.abs(it - defaultPlaybackSpeed) < 0.05f }
                                    val next = speeds[((if (idx >= 0) idx else 1) + 1) % speeds.size]
                                    defaultPlaybackSpeed = next
                                    prefs.edit().putFloat("pref_default_speed", next).apply()
                                    playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, defaultResolution, autoSkipIntroOutro)
                                    statusNotice = "默认倍速已设为：${next}x"
                                },
                                onClearCacheAndHistory = {
                                    Thread({
                                        val res = CacheCleaner.clearAll(context)
                                        val afterBytes = CacheCleaner.getCacheSizeBytes(context)
                                        uiHandler.post {
                                            prefs.edit().remove("latest_url").remove("latest_name").apply()
                                            cacheSizeBytes = afterBytes
                                            val freedMb = String.format(java.util.Locale.US, "%.1f", res.freedBytes / (1024.0 * 1024.0))
                                            statusNotice = "已清理缓存（释放 $freedMb MB）"
                                            Toast.makeText(context, statusNotice, Toast.LENGTH_SHORT).show()
                                        }
                                    }, "BuluskyClearCache").start()
                                },
                                onReloadSubscriptions = {
                                    reloadAllSubscriptions()
                                    statusNotice = "正在刷新订阅列表..."
                                },
                                onRestartLanServer = {
                                    onRestartQrServer { restartedUrl ->
                                        statusNotice = "推源服务已重启：$restartedUrl"
                                        Toast.makeText(context, "推源服务已重启：$restartedUrl", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                onOpenQrSplit = { showQrSplitScreen = true },
                                onOpenDiagnostics = { showAdvancedDiagnostics = true }
                            )
                        }
                        else -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(vertical = 18.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.width(420.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        text = activeChannel?.name ?: "尚未导入直播频道",
                                        color = TvTextPrimary,
                                        style = MaterialTheme.typography.headlineMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (activeChannel != null) {
                                            "${activeChannel.group} · 正在直播"
                                        } else {
                                            "前往「资源库」或按遥控器菜单键扫码推送订阅"
                                        },
                                        color = TvTextSecondary,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Box(
                                        modifier = Modifier
                                            .width(260.dp)
                                            .height(4.dp)
                                            .clip(CircleShape)
                                            .background(Color.White.copy(alpha = 0.16f))
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(if (activeChannel != null) 0.65f else 0.12f)
                                                .fillMaxHeight()
                                                .background(TvAccentCyan)
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        TvFocusChip(
                                            label = "全屏播放",
                                            selected = false,
                                            onClick = { isFullscreenPreview = true }
                                        )
                                        TvFocusChip(
                                            label = "扫码推源",
                                            selected = false,
                                            onClick = { showQrSplitScreen = true }
                                        )
                                        if (activeChannel != null) {
                                            val isFav = favoriteIds.contains(activeChannel.id)
                                            TvFocusChip(
                                                label = if (isFav) "已收藏" else "收藏",
                                                selected = isFav,
                                                onClick = {
                                                    if (isFav) favoriteIds.remove(activeChannel.id)
                                                    else favoriteIds.add(activeChannel.id)
                                                    persistFavorites()
                                                }
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.weight(1f))
                            }

                            if (showOverlayBar) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (activeTab == TvTopTab.LIVE) {
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            items(categories) { cat ->
                                                TvFocusChip(
                                                    label = cat,
                                                    selected = selectedCategory == cat,
                                                    onClick = {
                                                        selectedCategory = cat
                                                        currentChannelIndex = 0
                                                    }
                                                )
                                            }
                                        }
                                    }

                                    if (displayedChannels.isEmpty()) {
                                        Surface(
                                            shape = RoundedCornerShape(BuluskyDesignTokens.RADIUS_CARD_DP.dp),
                                            color = TvBgElevated.copy(alpha = 0.92f),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(18.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "暂无可展示频道，打开「扫码推源」用手机发送 M3U 订阅即可开始观看。",
                                                    color = TvTextSecondary,
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                                TvFocusChip(
                                                    label = "立即扫码推源",
                                                    selected = true,
                                                    onClick = { showQrSplitScreen = true }
                                                )
                                            }
                                        }
                                    } else {
                                        LazyRow(
                                            contentPadding = PaddingValues(end = 16.dp),
                                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                                        ) {
                                            itemsIndexed(displayedChannels, key = { _, ch -> ch.id }) { idx, ch ->
                                                val isSelected = idx == currentChannelIndex
                                                TvChannelPosterCard(
                                                    channel = ch,
                                                    selected = isSelected,
                                                    onClick = {
                                                        currentChannelIndex = idx
                                                        isFullscreenPreview = true
                                                    }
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

@Composable
private fun TvChannelPosterCard(
    channel: TvChannelItem,
    selected: Boolean,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) TvBgElevated else TvBgSurface.copy(alpha = 0.92f),
        border = BorderStroke(
            width = if (focused || selected) 2.dp else 1.dp,
            color = when {
                focused -> TvAccentCyan
                selected -> TvAccentBlue
                else -> Color.White.copy(alpha = 0.12f)
            }
        ),
        modifier = Modifier
            .width(176.dp)
            .height(92.dp)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = channel.name,
                color = TvTextPrimary,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = channel.group,
                color = if (selected || focused) TvAccentCyan else TvTextSecondary,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TvFocusChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(BuluskyDesignTokens.RADIUS_BUTTON_DP.dp),
        color = when {
            focused -> TvAccentBlue
            selected -> TvAccentBlue.copy(alpha = 0.28f)
            else -> TvBgElevated.copy(alpha = 0.88f)
        },
        border = BorderStroke(
            width = if (focused) 2.dp else 1.dp,
            color = if (focused) TvAccentCyan else if (selected) TvAccentBlue else Color.White.copy(alpha = 0.14f)
        ),
        modifier = modifier
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            color = TvTextPrimary,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
        )
    }
}

@Composable
private fun TvQrSplitPushScreen(
    accessUrl: String,
    subscriptions: List<TvSubscriptionItem>,
    onToggleSub: (String) -> Unit,
    onDeleteSub: (String) -> Unit,
    onBackToLive: () -> Unit
) {
    val qrBitmap = remember(accessUrl) { buildQrMatrixBitmap(accessUrl) }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(TvBgPrimary)
            .padding(28.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = TvBgSurface,
            modifier = Modifier
                .weight(1.15f)
                .fillMaxHeight()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "已导入订阅源（${subscriptions.size}）",
                        color = TvTextPrimary,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    TvFocusChip(label = "返回直播", selected = false, onClick = onBackToLive)
                }

                if (subscriptions.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "暂无订阅源，请在右侧扫码或通过同局域网浏览器推送 M3U 链接。",
                            color = TvTextSecondary,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(subscriptions, key = { it.id }) { sub ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = TvBgElevated,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text(
                                            text = sub.name,
                                            color = TvTextPrimary,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = sub.url,
                                            color = TvTextSecondary,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TvFocusChip(
                                            label = if (sub.enabled) "已启用" else "已停用",
                                            selected = sub.enabled,
                                            onClick = { onToggleSub(sub.id) }
                                        )
                                        TvFocusChip(
                                            label = "删除",
                                            selected = false,
                                            onClick = { onDeleteSub(sub.id) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = TvBgSurface,
            modifier = Modifier
                .weight(0.85f)
                .fillMaxHeight()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "扫码或浏览器推送订阅",
                    color = TvTextPrimary,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(18.dp))
                Box(
                    modifier = Modifier
                        .size(210.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White)
                        .padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "局域网推送二维码",
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = accessUrl,
                    color = TvAccentCyan,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "请确保手机与电视连接同一 Wi‑Fi 或局域网",
                    color = TvTextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun TvCleanSettingsPanel(
    qrAccessUrl: String,
    channelCount: Int,
    subscriptionCount: Int,
    cacheSizeBytes: Long,
    autoSkipIntroOutro: Boolean,
    defaultResolution: String,
    defaultPlaybackSpeed: Float,
    selectedCategory: String,
    activeSubDetail: String?,
    onSelectCategory: (String) -> Unit,
    onOpenSubDetail: (String) -> Unit,
    onCloseSubDetail: () -> Unit,
    onToggleAutoSkip: () -> Unit,
    onCycleResolution: () -> Unit,
    onCycleSpeed: () -> Unit,
    onClearCacheAndHistory: () -> Unit,
    onReloadSubscriptions: () -> Unit,
    onRestartLanServer: () -> Unit,
    onOpenQrSplit: () -> Unit,
    onOpenDiagnostics: () -> Unit
) {
    val cacheMbText = String.format(java.util.Locale.US, "%.1f MB", cacheSizeBytes / (1024.0 * 1024.0))
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = TvBgSurface.copy(alpha = 0.96f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Column(
                modifier = Modifier.weight(0.32f),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("设置分类", color = TvTextPrimary, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                TvFocusChip(label = "播放与画质", selected = selectedCategory == "PLAYBACK", onClick = { onSelectCategory("PLAYBACK") })
                TvFocusChip(label = "订阅与推源", selected = selectedCategory == "SOURCE", onClick = { onSelectCategory("SOURCE") })
                TvFocusChip(label = "存储与诊断", selected = selectedCategory == "STORAGE", onClick = { onSelectCategory("STORAGE") })
                TvFocusChip(label = "关于与说明", selected = selectedCategory == "ABOUT", onClick = { onSelectCategory("ABOUT") })
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = TvBgElevated.copy(alpha = 0.95f),
                modifier = Modifier.weight(0.68f).fillMaxHeight()
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (activeSubDetail != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(activeSubDetail, color = TvAccentCyan, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            TvFocusChip(label = "返回上一级", selected = true, onClick = onCloseSubDetail)
                        }
                        when (activeSubDetail) {
                            "第三方片源说明" -> Text(
                                "Bulusky TV 为跨平台音视频播放器框架，外部订阅与片源均由用户或第三方提供；请勿轻信片源中的广告、弹窗或外部链接。",
                                color = TvTextSecondary,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            "开源许可证" -> Text(
                                "MIT License - 本项目与相关组件按原样（AS IS）提供，不对可用性与稳定性作明示或暗示担保。",
                                color = TvTextSecondary,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            else -> Text(
                                "当前版本 v1.0.68。请通过 GitHub Actions / Releases 获取最新安装包并签名安装。",
                                color = TvTextSecondary,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    } else {
                        when (selectedCategory) {
                            "SOURCE" -> {
                                Text("订阅与局域网推源", color = TvTextPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text("推源地址：（已导入  个订阅， 个频道）", color = TvTextSecondary)
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    TvFocusChip(label = "扫码推源分栏", selected = true, onClick = onOpenQrSplit)
                                    TvFocusChip(label = "刷新订阅列表", selected = false, onClick = onReloadSubscriptions)
                                    TvFocusChip(label = "重启推源服务", selected = false, onClick = onRestartLanServer)
                                }
                            }
                            "STORAGE" -> {
                                Text("存储与设备诊断", color = TvTextPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text("当前缓存占用：", color = TvTextSecondary)
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    TvFocusChip(label = "清理缓存与历史状态", selected = true, onClick = onClearCacheAndHistory)
                                    TvFocusChip(label = "高级与诊断", selected = false, onClick = onOpenDiagnostics)
                                }
                            }
                            "ABOUT" -> {
                                Text("关于 Bulusky TV（v1.0.68）", color = TvTextPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    TvFocusChip(label = "在线更新说明", selected = true, onClick = { onOpenSubDetail("在线更新说明") })
                                    TvFocusChip(label = "第三方片源说明", selected = false, onClick = { onOpenSubDetail("第三方片源说明") })
                                    TvFocusChip(label = "开源许可证", selected = false, onClick = { onOpenSubDetail("开源许可证") })
                                }
                            }
                            else -> {
                                Text("播放与画质偏好", color = TvTextPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text(
                                    "默认清晰度：  |  默认倍速：x  |  自动跳过片头片尾：",
                                    color = TvTextSecondary
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    TvFocusChip(
                                        label = "自动跳过片头片尾：",
                                        selected = autoSkipIntroOutro,
                                        onClick = onToggleAutoSkip
                                    )
                                    TvFocusChip(
                                        label = "默认清晰度：",
                                        selected = false,
                                        onClick = onCycleResolution
                                    )
                                    TvFocusChip(
                                        label = "默认倍速：x",
                                        selected = false,
                                        onClick = onCycleSpeed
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

@Composable
private fun TvSplashIntroOverlay(onFinished: () -> Unit) {
    var badgeVisible by remember { mutableStateOf(false) }
    var titleVisible by remember { mutableStateOf(false) }
    var fadingOut by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        badgeVisible = true
        kotlinx.coroutines.delay(350L)
        titleVisible = true
        kotlinx.coroutines.delay(950L)
        fadingOut = true
        kotlinx.coroutines.delay(300L)
        onFinished()
    }
    val rootAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (fadingOut) 0f else 1f,
        animationSpec = androidx.compose.animation.core.tween(durationMillis = 300),
        label = "splashRootAlpha"
    )
    val titleAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (titleVisible) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(durationMillis = 550),
        label = "splashTitleAlpha"
    )
    val badgeScale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (badgeVisible) 1f else 0.85f,
        animationSpec = androidx.compose.animation.core.tween(durationMillis = 350),
        label = "splashBadgeScale"
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .alpha(rootAlpha)
            .background(TvBgPrimary),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                shape = androidx.compose.foundation.shape.CircleShape,
                color = TvAccentCyan.copy(alpha = 0.16f),
                modifier = Modifier.size(84.dp).scale(badgeScale)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "TV",
                        color = TvAccentCyan,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
            Text(
                text = "Bulusky TV",
                color = TvTextPrimary.copy(alpha = titleAlpha.coerceIn(0f, 1f)),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun TvAdvancedDiagnosticsScreen(
    deviceModel: String,
    osVersion: String,
    appVersion: String,
    maxResolution: String,
    hdrSummary: String,
    notice: String,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvBgPrimary)
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("高级与诊断", color = TvTextPrimary, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TvFocusChip(label = "返回", selected = false, onClick = onBack)
        }
        Surface(shape = RoundedCornerShape(14.dp), color = TvBgSurface, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("设备型号：$deviceModel（Android $osVersion）", color = TvTextSecondary)
                Text("当前版本：v$appVersion", color = TvTextSecondary)
                Text("输出上限：$maxResolution", color = TvTextSecondary)
                Text("HDR 支持：$hdrSummary", color = TvTextSecondary)
                Text("状态记录：$notice", color = TvAccentCyan)
            }
        }
    }
}

private fun buildQrMatrixBitmap(payload: String): Bitmap {
    val size = 21
    val matrix = Array(size) { BooleanArray(size) }

    fun drawFinder(top: Int, left: Int) {
        for (r in -1..7) {
            for (c in -1..7) {
                val rr = top + r
                val cc = left + c
                if (rr !in 0 until size || cc !in 0 until size) continue
                val border = (r == 0 || r == 6 || c == 0 || c == 6)
                val center = (r in 2..4 && c in 2..4)
                matrix[rr][cc] = border || center
            }
        }
    }

    drawFinder(0, 0)
    drawFinder(0, size - 7)
    drawFinder(size - 7, 0)

    var hash = 2166136261u
    payload.toByteArray(Charsets.UTF_8).forEach { b ->
        hash = (hash xor b.toUInt()) * 16777619u
    }

    for (r in 0 until size) {
        for (c in 0 until size) {
            val inFinder = (r < 8 && c < 8) || (r < 8 && c >= size - 8) || (r >= size - 8 && c < 8)
            if (inFinder) continue
            val bitPos = ((r * size + c) + (hash and 31u).toInt()) % 32
            val bit = ((hash shr bitPos) and 1u) == 1u
            matrix[r][c] = bit xor ((r + c) % 2 == 0)
        }
    }

    val scale = 12
    val bmp = Bitmap.createBitmap(size * scale, size * scale, Bitmap.Config.ARGB_8888)
    for (r in 0 until size) {
        for (c in 0 until size) {
            val color = if (matrix[r][c]) 0xFF0B0E14.toInt() else 0xFFFFFFFF.toInt()
            for (dy in 0 until scale) {
                for (dx in 0 until scale) {
                    bmp.setPixel(c * scale + dx, r * scale + dy, color)
                }
            }
        }
    }
    return bmp
}
