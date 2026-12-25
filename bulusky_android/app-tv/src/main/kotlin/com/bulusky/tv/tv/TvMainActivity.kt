package com.bulusky.tv.tv

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import com.bulusky.tv.core.BuluskyDesignTokens
import com.bulusky.tv.core.HomeCacheStore
import com.bulusky.tv.core.Platform
import com.bulusky.tv.core.SmartPreloader
import com.bulusky.tv.core.StartupOptimizer
import com.bulusky.tv.data.CacheCleaner
import com.bulusky.tv.data.EnhancedEpgEngine
import com.bulusky.tv.data.FailoverSource
import com.bulusky.tv.data.GithubMirrorFetcher
import com.bulusky.tv.data.MultiSourceChannelAggregator
import com.bulusky.tv.player.AndroidDeviceDetector
import com.bulusky.tv.player.Media3PlayerAdapter
import com.bulusky.tv.tv.ui.BuluskyAmbientBackground
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

private val TvBgPrimary = Color(BuluskyDesignTokens.BG_PRIMARY)
private val TvBgSurface = Color(BuluskyDesignTokens.BG_SURFACE)
private val TvBgElevated = Color(BuluskyDesignTokens.BG_SURFACE_ELEVATED)
private val TvAccentBlue = Color(BuluskyDesignTokens.FOCUS_RING_COLOR)
private val TvAccentCyan = Color(0xFF6EE7B7)
private val TvTextPrimary = Color(BuluskyDesignTokens.TEXT_PRIMARY)
private val TvTextSecondary = Color(BuluskyDesignTokens.TEXT_SECONDARY)

private enum class TvTopTab(val label: String) {
    LIVE("直播"),
    FAVORITES("收藏"),
    SEARCH("搜索"),
    RESOURCES("资源库"),
    SETTINGS("设置")
}

private data class TvChannelItem(
    val id: String,
    val name: String,
    val group: String,
    val url: String,
    val tvgId: String = ""
)

private data class TvSubscriptionItem(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val isVod: Boolean = false
)

private enum class PinPromptPurpose {
    UNLOCK_GROUP,
    ENABLE_LOCK_SET_PIN,
    DISABLE_LOCK_VERIFY,
    CHANGE_PIN_VERIFY_OLD,
    CHANGE_PIN_SET_NEW
}

private data class ActivePinPrompt(
    val purpose: PinPromptPurpose,
    val title: String,
    val subtitle: String,
    val targetGroup: String? = null
)

class TvMainActivity : ComponentActivity() {
    private var onStepChannel: ((Int) -> Unit)? = null
    private var onToggleChannelBar: (() -> Unit)? = null
    private var onOpenQrOrSettings: (() -> Unit)? = null
    private var onPushSubscription: ((String, String, Boolean) -> Unit)? = null
    private var onHandleBackNavigation: (() -> Boolean)? = null
    private var isFullscreenLiveMode: (() -> Boolean)? = null

    private val remoteControlHelper = TvRemoteControlHelper()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var qrServerUrlState by mutableStateOf("http://127.0.0.1:8899/")

    private val qrSubscriptionServer = QrSubscriptionServer { name, url, replaceAll ->
        mainHandler.post {
            getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
                .edit()
                .putString("latest_name", name)
                .putString("latest_url", url)
                .putLong("latest_time", System.currentTimeMillis())
                .apply()
            onPushSubscription?.invoke(name, url, replaceAll)
            val tip = if (replaceAll) "已替换为新订阅：$name" else "已收到推送订阅：$name"
            Toast.makeText(this, tip, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        StartupOptimizer.markAppStart()
        super.onCreate(savedInstanceState)
        Thread { CacheCleaner.autoClean(applicationContext, isTv = true) }.start()

        qrServerUrlState = qrSubscriptionServer.currentUrl()
        window.decorView.postDelayed({
            Thread({
                val startedUrl = qrSubscriptionServer.start()
                if (!startedUrl.isNullOrBlank()) {
                    mainHandler.post { qrServerUrlState = startedUrl }
                }
            }, "BuluskyQrStart").start()
        }, 300L)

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
                            registerFullscreenCheck = { checker ->
                                isFullscreenLiveMode = checker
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

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (onHandleBackNavigation?.invoke() == true) return true
            if (!remoteControlHelper.shouldExitOnBack()) {
                Toast.makeText(this, "再按一次返回键退出 Bulusky TV", Toast.LENGTH_SHORT).show()
                return true
            }
        }
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            onOpenQrOrSettings?.invoke()
            return true
        }
        val inFullscreen = isFullscreenLiveMode?.invoke() == true
        return when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                onStepChannel?.invoke(-1)
                true
            }
            KeyEvent.KEYCODE_CHANNEL_UP -> {
                onStepChannel?.invoke(1)
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (inFullscreen) {
                    onStepChannel?.invoke(-1)
                    true
                } else super.onKeyDown(keyCode, event)
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (inFullscreen) {
                    onStepChannel?.invoke(1)
                    true
                } else super.onKeyDown(keyCode, event)
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (inFullscreen) {
                    onToggleChannelBar?.invoke()
                    true
                } else super.onKeyDown(keyCode, event)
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
        ((String, String, Boolean) -> Unit)
    ) -> Unit,
    registerBackHandler: (() -> Boolean) -> Unit,
    registerFullscreenCheck: (() -> Boolean) -> Unit,
    onRestartQrServer: ((String) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val uiHandler = remember { Handler(Looper.getMainLooper()) }
    val prefs = remember { context.getSharedPreferences("bulusky_tv_state", Context.MODE_PRIVATE) }
    val appVersion = remember { TvOtaInstaller.getAppVersionName(context) }
    val epgEngine = remember { EnhancedEpgEngine(File(context.cacheDir, "epg")) }
    val failoverAggregator = remember { MultiSourceChannelAggregator() }

    var activeTab by remember { mutableStateOf(TvTopTab.LIVE) }
    var selectedCategory by remember { mutableStateOf("全部频道") }
    var searchQuery by remember { mutableStateOf("") }
    var customLockedGroups by remember { mutableStateOf(TvPinLockManager.getCustomLockedGroups(context)) }
    var liveProgressFraction by remember { mutableFloatStateOf(0f) }
    var showOverlayBar by remember { mutableStateOf(true) }
    var showQrSplitScreen by remember { mutableStateOf(false) }
    var showAdvancedDiagnostics by remember { mutableStateOf(false) }
    var isFullscreenPreview by remember { mutableStateOf(false) }
    var currentChannelIndex by remember { mutableIntStateOf(0) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var activeStreamUrl by remember { mutableStateOf<String?>(null) }
    var showSplashIntro by remember { mutableStateOf(true) }

    var fontScaleIndex by remember { mutableIntStateOf(prefs.getInt("pref_font_scale_index", 0)) }
    var startupSound by remember { mutableStateOf(prefs.getBoolean("pref_startup_sound", true)) }
    var autoPlayNext by remember { mutableStateOf(prefs.getBoolean("pref_auto_play_next", true)) }
    var autoSkipIntroOutro by remember { mutableStateOf(prefs.getBoolean("pref_auto_skip_intro_outro", false)) }
    var defaultResolution by remember { mutableStateOf(prefs.getString("pref_default_resolution", "自动") ?: "自动") }
    var defaultPlaybackSpeed by remember { mutableFloatStateOf(prefs.getFloat("pref_default_speed", 1.0f)) }
    var hdrPassthrough by remember { mutableStateOf(prefs.getBoolean("pref_hdr_passthrough", true)) }
    var autoFailover by remember { mutableStateOf(prefs.getBoolean("pref_auto_failover", true)) }
    var useUpdateMirror by remember { mutableStateOf(prefs.getBoolean("pref_update_mirror", true)) }
    var pinLockEnabled by remember { mutableStateOf(TvPinLockManager.isEnabled(context)) }
    var cacheSizeBytes by remember { mutableLongStateOf(CacheCleaner.getCacheSizeBytes(context)) }
    var epgUrl by remember { mutableStateOf(prefs.getString("pref_epg_url", "https://epg.112114.xyz/pp.xml.gz") ?: "https://epg.112114.xyz/pp.xml.gz") }
    var epgProgramCount by remember { mutableIntStateOf(0) }
    var epgRefreshing by remember { mutableStateOf(false) }
    var epgRefreshTick by remember { mutableIntStateOf(0) }

    var activePinPrompt by remember { mutableStateOf<ActivePinPrompt?>(null) }
    val unlockedGroups = remember { mutableStateListOf<String>() }

    val subscriptions = remember { mutableStateListOf<TvSubscriptionItem>() }
    val allChannels = remember { mutableStateListOf<TvChannelItem>() }
    val favoriteIds = remember { mutableStateListOf<String>() }
    val watchHistory = remember { mutableStateListOf<String>() }
    val searchHistory = remember { mutableStateListOf<String>() }

    val playerAdapter = remember {
        adapterFactory { errMsg ->
            uiHandler.post { statusNotice = "播放提示：$errMsg" }
        }
    }
    val capability = remember { playerAdapter.probeVideoCapability() }
    val deviceInfo = remember { AndroidDeviceDetector.detect(Platform.ANDROID_TV, appVersion, 1) }

    val categories = remember(allChannels.size) {
        val dynamicGroups = allChannels.map { it.group.trim() }.filter { it.isNotEmpty() && it != "全部频道" }.distinct()
        listOf("全部频道") + dynamicGroups
    }

    val displayedChannels = remember(activeTab, selectedCategory, searchQuery, allChannels.size, favoriteIds.size, pinLockEnabled, unlockedGroups.size, customLockedGroups.size) {
        fun isAllowed(ch: TvChannelItem): Boolean {
            return !pinLockEnabled ||
                !TvPinLockManager.isGroupProtected(context, ch.group) ||
                unlockedGroups.contains(ch.group.trim())
        }
        when (activeTab) {
            TvTopTab.FAVORITES -> allChannels.filter { favoriteIds.contains(it.id) && isAllowed(it) }
            TvTopTab.SEARCH -> {
                val q = searchQuery.trim()
                if (q.isEmpty()) allChannels.filter { isAllowed(it) }
                else allChannels.filter {
                    isAllowed(it) && (it.name.contains(q, ignoreCase = true) || it.group.contains(q, ignoreCase = true))
                }
            }
            else -> if (selectedCategory == "全部频道") {
                allChannels.filter { isAllowed(it) }
            } else {
                allChannels.filter { it.group.trim() == selectedCategory && isAllowed(it) }
            }
        }
    }

    val activeChannel = displayedChannels.getOrNull(currentChannelIndex) ?: displayedChannels.firstOrNull()

    fun parseXmltvEpochMs(raw: String): Long? {
        val digits = raw.takeWhile { it.isDigit() }
        if (digits.length < 12) return null
        return runCatching {
            val year = digits.substring(0, 4).toInt()
            val month = digits.substring(4, 6).toInt() - 1
            val day = digits.substring(6, 8).toInt()
            val hour = digits.substring(8, 10).toInt()
            val min = digits.substring(10, 12).toInt()
            val sec = if (digits.length >= 14) digits.substring(12, 14).toInt() else 0
            val cal = java.util.GregorianCalendar(java.util.TimeZone.getDefault())
            cal.set(year, month, day, hour, min, sec)
            cal.set(java.util.Calendar.MILLISECOND, 0)
            cal.timeInMillis
        }.getOrNull()
    }

    val currentEpgTitle = remember(activeChannel?.id, activeChannel?.name, epgRefreshTick) {
        if (activeChannel == null || epgProgramCount <= 0) {
            null
        } else {
            val progs = epgEngine.lookup(activeChannel.tvgId.ifBlank { null }, activeChannel.name)
            val nowMs = System.currentTimeMillis()
            val matched = progs.firstOrNull { p ->
                val s = parseXmltvEpochMs(p.start)
                val e = parseXmltvEpochMs(p.stop)
                s != null && e != null && nowMs in s..e
            }
            val nextProg = progs.firstOrNull { p ->
                val s = parseXmltvEpochMs(p.start)
                s != null && s > nowMs
            }
            when {
                matched != null && nextProg != null -> " → 下一档："
                matched != null -> matched.title
                nextProg != null -> "即将播出："
                else -> progs.firstOrNull()?.title
            }
        }
    }

    LaunchedEffect(activeChannel?.id, activeStreamUrl, autoSkipIntroOutro, autoPlayNext) {
        playerAdapter.setOnAutoSkipNext {
            if (autoPlayNext && displayedChannels.size > 1) {
                currentChannelIndex = (currentChannelIndex + 1) % displayedChannels.size
            }
        }
        while (true) {
            delay(1500L)
            val exo = runCatching { playerAdapter.getOrCreatePlayer() }.getOrNull()
            if (exo != null && exo.duration > 0L && exo.currentPosition >= 0L) {
                liveProgressFraction = (exo.currentPosition.toFloat() / exo.duration.toFloat()).coerceIn(0.02f, 1f)
            } else {
                liveProgressFraction = if (activeChannel != null) 0.35f else 0.08f
            }
            playerAdapter.evaluateAutoSkipIntroOutro()
        }
    }

    fun persistSubscriptions() {
        val arr = JSONArray()
        subscriptions.forEach { sub ->
            arr.put(
                JSONObject()
                    .put("id", sub.id)
                    .put("name", sub.name)
                    .put("url", sub.url)
                    .put("enabled", sub.enabled)
                    .put("isVod", sub.isVod)
            )
        }
        prefs.edit().putString("subscriptions_json", arr.toString()).apply()
    }

    fun persistFavorites() {
        prefs.edit().putStringSet("favorite_ids", favoriteIds.toSet()).apply()
    }

    fun persistStringList(key: String, list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    fun recordWatchHistory(channel: TvChannelItem) {
        val entry = "${channel.name}|${channel.url}"
        watchHistory.remove(entry)
        watchHistory.add(0, entry)
        while (watchHistory.size > 50) watchHistory.removeAt(watchHistory.lastIndex)
        persistStringList("watch_history_json", watchHistory)
    }

    fun playStreamDirect(url: String, channelName: String, groupName: String = "直播", tvgId: String = "") {
        val clean = url.trim()
        if (clean.isEmpty()) return
        activeStreamUrl = clean
        runCatching {
            playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, defaultResolution, autoSkipIntroOutro, hdrPassthrough)
            playerAdapter.playChannel(
                com.bulusky.tv.core.Channel(
                    id = channelName.hashCode().toString(),
                    channelKey = "default_${channelName.hashCode()}",
                    subscriptionId = "default",
                    name = channelName,
                    streamUrl = clean,
                    tvgId = tvgId.ifBlank { null }
                )
            )
            statusNotice = "正在播放：$channelName"
        }.onFailure { err ->
            statusNotice = "播放启动失败：${err.message ?: "未知错误"}"
        }
    }
    fun refreshEpg(targetUrl: String = epgUrl, forceRefresh: Boolean = true) {
        if (epgRefreshing || targetUrl.isBlank()) return
        epgRefreshing = true
        statusNotice = "正在更新 EPG 节目单…"
        Thread({
            val count = runCatching { epgEngine.loadUrl(targetUrl, forceRefresh = forceRefresh) }.getOrElse { -1 }
            uiHandler.post {
                epgRefreshing = false
                if (count >= 0) {
                    epgProgramCount = count
                    epgRefreshTick++
                    statusNotice = "EPG 已更新（共 $count 条节目）"
                } else {
                    statusNotice = "EPG 加载失败，请稍后重试"
                }
            }
        }, "BuluskyEpgLoad").start()
    }

    fun normalizeXtreamUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.contains("username=", ignoreCase = true) &&
            trimmed.contains("password=", ignoreCase = true) &&
            !trimmed.contains("get.php", ignoreCase = true)
        ) {
            val basePart = trimmed.substringBefore("?").trimEnd('/')
            val queryPart = trimmed.substringAfter("?", "")
            return "$basePart/get.php?$queryPart&type=m3u_plus&output=ts"
        }
        return trimmed
    }

    fun parsePlaylistContent(raw: String, sourceLabel: String): Pair<List<TvChannelItem>, String?> {
        val parsed = mutableListOf<TvChannelItem>()
        var detectedEpgUrl: String? = null
        var pendingName = ""
        var pendingGroup = "默认分组"
        var pendingTvgId = ""
        var txtGenre = "默认分组"

        raw.replace("\r\n", "\n").replace("\r", "\n").lines().forEachIndexed { idx, rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEachIndexed
            if (line.startsWith("#EXTM3U", ignoreCase = true)) {
                val epgMatch = Regex("""(?:x-tvg-url|url-tvg)=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(line)
                val firstUrl = epgMatch?.groupValues?.getOrNull(1)?.split(",")?.firstOrNull()?.trim()
                if (!firstUrl.isNullOrBlank()) detectedEpgUrl = firstUrl
            } else if (line.startsWith("#EXTINF:")) {
                val grpMatch = Regex("""group-title=["']([^"']+)["']""").find(line)
                val idMatch = Regex("""tvg-id=["']([^"']+)["']""").find(line)
                pendingGroup = grpMatch?.groupValues?.getOrNull(1)?.trim().orEmpty().ifEmpty { "默认分组" }
                pendingTvgId = idMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
                val commaIdx = line.lastIndexOf(',')
                pendingName = if (commaIdx >= 0 && commaIdx + 1 < line.length) {
                    line.substring(commaIdx + 1).trim()
                } else {
                    "频道 ${parsed.size + 1}"
                }
            } else if (line.contains(",#genre#")) {
                txtGenre = line.substringBefore(",#genre#").trim().ifEmpty { "默认分组" }
            } else if (!line.startsWith("#")) {
                if (line.contains(",http://") || line.contains(",https://") || line.contains(",rtsp://")) {
                    val splitIdx = line.indexOf(',')
                    val chName = line.substring(0, splitIdx).trim().ifEmpty { "频道 ${parsed.size + 1}" }
                    val streamUrl = line.substring(splitIdx + 1).substringBefore("#").substringBefore("|").trim()
                    if (streamUrl.startsWith("http://") || streamUrl.startsWith("https://") || streamUrl.startsWith("rtsp://")) {
                        parsed.add(
                            TvChannelItem(
                                id = "${sourceLabel}_${idx}_${chName.hashCode()}",
                                name = chName,
                                group = txtGenre,
                                url = streamUrl
                            )
                        )
                    }
                } else {
                    val streamUrl = line.substringBefore("|").trim()
                    if (streamUrl.startsWith("http://") || streamUrl.startsWith("https://") || streamUrl.startsWith("rtsp://")) {
                        val chName = pendingName.ifEmpty { "频道 ${parsed.size + 1}" }
                        parsed.add(
                            TvChannelItem(
                                id = "${sourceLabel}_${idx}_${chName.hashCode()}",
                                name = chName,
                                group = pendingGroup,
                                url = streamUrl,
                                tvgId = pendingTvgId
                            )
                        )
                    }
                    pendingName = ""
                    pendingGroup = "默认分组"
                    pendingTvgId = ""
                }
            }
        }
        return parsed to detectedEpgUrl
    }

    val homeCache = remember(context) { HomeCacheStore(context) }

    fun saveChannelsSnapshot(list: List<TvChannelItem>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { ch ->
                arr.put(
                    JSONObject()
                        .put("id", ch.id)
                        .put("name", ch.name)
                        .put("group", ch.group)
                        .put("url", ch.url)
                        .put("tvgId", ch.tvgId)
                )
            }
            homeCache.saveHomeMenuSnapshot(arr.toString())
        }
    }

    fun restoreChannelsSnapshot(): List<TvChannelItem> {
        val snapshot = homeCache.getHomeMenuSnapshot() ?: return emptyList()
        return runCatching {
            val arr = JSONArray(snapshot)
            val restored = mutableListOf<TvChannelItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val url = obj.optString("url", "")
                if (url.isNotBlank()) {
                    restored.add(
                        TvChannelItem(
                            id = obj.optString("id", UUID.randomUUID().toString().take(8)),
                            name = obj.optString("name", "未命名频道"),
                            group = obj.optString("group", "全部频道"),
                            url = url,
                            tvgId = obj.optString("tvgId", "")
                        )
                    )
                }
            }
            restored
        }.getOrDefault(emptyList())
    }

    fun reloadAllSubscriptions(silent: Boolean = false) {
        val activeSubs = subscriptions.filter { it.enabled }
        if (activeSubs.isEmpty()) {
            allChannels.clear()
            currentChannelIndex = 0
            return
        }
        val playingUrlBeforeRefresh = activeChannel?.url
        Thread({
            val collected = mutableListOf<TvChannelItem>()
            var foundEpg: String? = null
            val mirrors = if (useUpdateMirror) listOf("https://ghfast.top/", "https://gh-proxy.com/") else emptyList()

            for (sub in activeSubs) {
                val normalized = normalizeXtreamUrl(sub.url)
                if (normalized.startsWith("http://") || normalized.startsWith("https://")) {
                    runCatching {
                        GithubMirrorFetcher.fetchTextWithMirrors(normalized, mirrors).first
                    }.getOrNull()?.let { body ->
                        val (items, parsedEpg) = parsePlaylistContent(body, sub.id)
                        collected.addAll(items)
                        if (foundEpg == null && !parsedEpg.isNullOrBlank()) foundEpg = parsedEpg
                    }
                } else if (normalized.contains("#EXTINF") || normalized.contains("://")) {
                    val (items, parsedEpg) = parsePlaylistContent(normalized, sub.id)
                    collected.addAll(items)
                    if (foundEpg == null && !parsedEpg.isNullOrBlank()) foundEpg = parsedEpg
                }
            }

            if (collected.isNotEmpty()) {
                saveChannelsSnapshot(collected)
                collected.forEach { ch ->
                    failoverAggregator.register(ch.tvgId.ifBlank { null }, ch.name, FailoverSource(url = ch.url))
                }
            }

            uiHandler.post {
                if (collected.isEmpty()) {
                    if (allChannels.isNotEmpty()) {
                        statusNotice = "网络异常，已保留本地缓存（${allChannels.size} 个频道）"
                    } else {
                        statusNotice = "未解析到可用频道，请检查网络或订阅源"
                    }
                    return@post
                }
                allChannels.clear()
                allChannels.addAll(collected)
                val targetUrl = playingUrlBeforeRefresh ?: homeCache.getLastChannel()?.third
                val matchedIdx = if (!targetUrl.isNullOrBlank()) {
                    collected.indexOfFirst { it.url == targetUrl }
                } else -1
                if (!silent) {
                    selectedCategory = "全部频道"
                    currentChannelIndex = if (matchedIdx >= 0) matchedIdx else 0
                } else if (matchedIdx >= 0) {
                    currentChannelIndex = matchedIdx
                }
                statusNotice = if (silent) "已静默更新 ${collected.size} 个频道" else "已加载 ${collected.size} 个频道"
                if (!foundEpg.isNullOrBlank() && foundEpg != epgUrl) {
                    epgUrl = foundEpg!!
                    prefs.edit().putString("pref_epg_url", epgUrl).apply()
                }
                if (epgProgramCount == 0) {
                    refreshEpg(epgUrl, forceRefresh = false)
                }
            }
        }, "BuluskyTvSubLoad").start()
    }

    fun addOrPushSubscription(name: String, url: String, replaceAll: Boolean = false) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return
        val cleanName = name.trim().ifEmpty { "直播源 ${subscriptions.size + 1}" }
        val isVodGuess = cleanName.contains("点播") || cleanUrl.contains("vod", ignoreCase = true)
        if (replaceAll) {
            subscriptions.clear()
        } else {
            subscriptions.removeAll { it.url.equals(cleanUrl, ignoreCase = true) }
        }
        subscriptions.add(
            0,
            TvSubscriptionItem(
                id = UUID.randomUUID().toString().take(8),
                name = cleanName,
                url = cleanUrl,
                enabled = true,
                isVod = isVodGuess
            )
        )
        persistSubscriptions()
        prefs.edit().putBoolean("default_sub_seeded_v1", true).apply()
        activeTab = TvTopTab.LIVE
        selectedCategory = "全部频道"
        showQrSplitScreen = false
        reloadAllSubscriptions()
    }

    LaunchedEffect(Unit) {
        if (startupSound) {
            runCatching {
                val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 42)
                tone.startTone(ToneGenerator.TONE_PROP_BEEP, 85)
                uiHandler.postDelayed({ runCatching { tone.release() } }, 220L)
            }
        }
        prefs.getStringSet("favorite_ids", null)?.let { favoriteIds.addAll(it) }
        prefs.getString("watch_history_json", null)?.let { raw ->
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i)
                    if (v.isNotBlank()) watchHistory.add(v)
                }
            }
        }
        prefs.getString("search_history_json", null)?.let { raw ->
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i)
                    if (v.isNotBlank()) searchHistory.add(v)
                }
            }
        }
        prefs.getString("subscriptions_json", null)?.let { rawJson ->
            runCatching {
                val arr = JSONArray(rawJson)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    subscriptions.add(
                        TvSubscriptionItem(
                            id = obj.optString("id", UUID.randomUUID().toString().take(8)),
                            name = obj.optString("name", "直播源"),
                            url = obj.optString("url", ""),
                            enabled = obj.optBoolean("enabled", true),
                            isVod = obj.optBoolean("isVod", false)
                        )
                    )
                }
            }
        }
        val qrPrefs = context.getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
        val latestUrl = qrPrefs.getString("latest_url", null)
        val latestName = qrPrefs.getString("latest_name", "扫码推送源")
        if (!latestUrl.isNullOrBlank() && subscriptions.none { it.url == latestUrl }) {
            addOrPushSubscription(latestName ?: "扫码推送源", latestUrl, false)
        } else {
            val defaultSeeded = prefs.getBoolean("default_sub_seeded_v1", false)
            if (!defaultSeeded && subscriptions.isEmpty()) {
                subscriptions.add(
                    TvSubscriptionItem(
                        id = "default_aptv",
                        name = "APTV 综合直播源",
                        url = "https://raw.githubusercontent.com/Kimentanm/aptv/master/m3u/iptv.m3u",
                        enabled = true,
                        isVod = false
                    )
                )
                persistSubscriptions()
                prefs.edit().putBoolean("default_sub_seeded_v1", true).apply()
            }
            val cachedList = restoreChannelsSnapshot()
            if (cachedList.isNotEmpty() && allChannels.isEmpty()) {
                allChannels.addAll(cachedList)
                cachedList.forEach { ch ->
                    failoverAggregator.register(ch.tvgId.ifBlank { null }, ch.name, FailoverSource(url = ch.url))
                }
                val lastUrl = homeCache.getLastChannel()?.third
                val lastIdx = if (!lastUrl.isNullOrBlank()) cachedList.indexOfFirst { it.url == lastUrl } else -1
                currentChannelIndex = if (lastIdx >= 0) lastIdx else 0
                statusNotice = "已秒开本地缓存（${cachedList.size} 个频道）"
            }
            if (subscriptions.isNotEmpty()) {
                reloadAllSubscriptions(silent = cachedList.isNotEmpty())
            }
        }
    }

    LaunchedEffect(subscriptions.size) {
        while (true) {
            delay(30 * 60 * 1000L)
            if (subscriptions.any { it.enabled } && homeCache.isHomeCacheExpired(30 * 60 * 1000L)) {
                reloadAllSubscriptions(silent = true)
            }
        }
    }

    LaunchedEffect(activeChannel?.id, activeChannel?.url) {
        val ch = activeChannel ?: return@LaunchedEffect
        homeCache.saveLastChannel(ch.id, ch.name, ch.url)
        recordWatchHistory(ch)
        playStreamDirect(ch.url, ch.name, ch.group, ch.tvgId)
    }

    DisposableEffect(playerAdapter) {
        val player = playerAdapter.getOrCreatePlayer()
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val ch = activeChannel
                val currentUrl = activeStreamUrl ?: ch?.url
                if (autoFailover && ch != null && !currentUrl.isNullOrBlank()) {
                    failoverAggregator.markFailed(ch.tvgId.ifBlank { null }, ch.name, currentUrl)
                    val backup = failoverAggregator.nextBackup(ch.tvgId.ifBlank { null }, ch.name, currentUrl)
                    if (backup != null) {
                        uiHandler.post {
                            statusNotice = "主线路异常，已自动切换备用线路：${ch.name}"
                            playStreamDirect(backup.url, ch.name, ch.group, ch.tvgId)
                        }
                        return
                    }
                }
                uiHandler.post {
                    statusNotice = "播放失败（${error.errorCodeName}），可按左右键切换频道"
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && autoPlayNext && displayedChannels.size > 1) {
                    uiHandler.post {
                        currentChannelIndex = (currentChannelIndex + 1) % displayedChannels.size
                    }
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
        }
    }

    DisposableEffect(Unit) {
        registerHostCallbacks(
            { delta ->
                if (displayedChannels.isNotEmpty() && activeTab == TvTopTab.LIVE && !showQrSplitScreen && !showAdvancedDiagnostics) {
                    currentChannelIndex = (currentChannelIndex + delta + displayedChannels.size) % displayedChannels.size
                    showOverlayBar = true
                }
            },
            {
                if (showQrSplitScreen) {
                    showQrSplitScreen = false
                } else if (activeTab == TvTopTab.LIVE) {
                    isFullscreenPreview = false
                    showOverlayBar = true
                }
            },
            {
                if (activeTab == TvTopTab.SETTINGS) {
                    activeTab = TvTopTab.LIVE
                } else {
                    showQrSplitScreen = false
                    showAdvancedDiagnostics = false
                    activeTab = TvTopTab.SETTINGS
                }
            },
            { name, url, replaceAll ->
                addOrPushSubscription(name, url, replaceAll)
            }
        )
        registerFullscreenCheck {
            activeTab == TvTopTab.LIVE &&
                isFullscreenPreview &&
                !showQrSplitScreen &&
                !showAdvancedDiagnostics &&
                activePinPrompt == null
        }
        registerBackHandler {
            when {
                activePinPrompt != null -> { activePinPrompt = null; true }
                showQrSplitScreen -> { showQrSplitScreen = false; true }
                showAdvancedDiagnostics -> { showAdvancedDiagnostics = false; true }
                activeTab == TvTopTab.SETTINGS -> { activeTab = TvTopTab.LIVE; true }
                isFullscreenPreview -> { isFullscreenPreview = false; showOverlayBar = true; true }
                activeTab != TvTopTab.LIVE -> { activeTab = TvTopTab.LIVE; showOverlayBar = true; true }
                showOverlayBar -> { showOverlayBar = false; true }
                else -> false
            }
        }
        playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, defaultResolution, autoSkipIntroOutro, hdrPassthrough)
        onDispose {
            uiHandler.removeCallbacksAndMessages(null)
            playerAdapter.release()
        }
    }

    val currentDensity = LocalDensity.current
    val fontScaleFactor = when (fontScaleIndex) {
        1 -> 1.15f
        2 -> 1.30f
        else -> 1.0f
    }

    CompositionLocalProvider(
        LocalDensity provides Density(currentDensity.density, currentDensity.fontScale * fontScaleFactor)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(TvBgPrimary)
        ) {
            when {
                showQrSplitScreen -> {
                    TvPandaSourcesSplitScreen(
                        qrAccessUrl = qrAccessUrl,
                        sources = subscriptions.map {
                            PandaSourceEntry(it.id, it.name, it.url, it.enabled, it.isVod)
                        },
                        onToggleSource = { id ->
                            val idx = subscriptions.indexOfFirst { it.id == id }
                            if (idx >= 0) {
                                val cur = subscriptions[idx]
                                subscriptions[idx] = cur.copy(enabled = !cur.enabled)
                                persistSubscriptions()
                                reloadAllSubscriptions()
                            }
                        },
                        onDeleteSource = { id ->
                            subscriptions.removeAll { it.id == id }
                            persistSubscriptions()
                            reloadAllSubscriptions()
                        },
                        onRestartLanServer = {
                            onRestartQrServer { restartedUrl ->
                                statusNotice = "推源服务已重启：$restartedUrl"
                                Toast.makeText(context, "推源服务已重启：$restartedUrl", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onBack = { showQrSplitScreen = false }
                    )
                }

                showAdvancedDiagnostics -> {
                    TvAdvancedDiagnosticsScreen(
                        deviceModel = deviceInfo.model,
                        osVersion = deviceInfo.osVersion,
                        appVersion = appVersion,
                        abi = TvOtaInstaller.getPreferredAbi().ifEmpty { "universal" },
                        maxResolution = "${capability.maxWidth}x${capability.maxHeight}",
                        hdrSummary = capability.supportedHdrTypes.joinToString { it.name }.ifEmpty { "SDR" },
                        epgCount = epgProgramCount,
                        notice = statusNotice ?: "播放器运行正常",
                        onBack = { showAdvancedDiagnostics = false }
                    )
                }

                activeTab == TvTopTab.SETTINGS -> {
                    val epgText = when {
                        epgRefreshing -> "正在更新…"
                        epgProgramCount > 0 -> "已加载 $epgProgramCount 条（点击刷新）"
                        else -> "点击拉取节目单"
                    }
                    TvPandaSettingsScreen(
                        state = PandaSettingsState(
                            appVersion = appVersion,
                            fontScaleIndex = fontScaleIndex,
                            startupSound = startupSound,
                            autoPlayNext = autoPlayNext,
                            autoSkipIntroOutro = autoSkipIntroOutro,
                            defaultResolution = defaultResolution,
                            defaultPlaybackSpeed = defaultPlaybackSpeed,
                            hdrPassthrough = hdrPassthrough,
                            autoFailover = autoFailover,
                            pinLockEnabled = pinLockEnabled,
                            useUpdateMirror = useUpdateMirror,
                            epgSummary = epgText,
                            watchHistoryCount = watchHistory.size,
                            searchHistoryCount = searchHistory.size,
                            cacheSizeBytes = cacheSizeBytes,
                            subscriptionCount = subscriptions.size,
                            channelCount = allChannels.size
                        ),
                        qrAccessUrl = qrAccessUrl,
                        sources = subscriptions.map {
                            PandaSourceEntry(it.id, it.name, it.url, it.enabled, it.isVod)
                        },
                        onBack = { activeTab = TvTopTab.LIVE },
                        onToggleSource = { id ->
                            val idx = subscriptions.indexOfFirst { it.id == id }
                            if (idx >= 0) {
                                val cur = subscriptions[idx]
                                subscriptions[idx] = cur.copy(enabled = !cur.enabled)
                                persistSubscriptions()
                                reloadAllSubscriptions()
                            }
                        },
                        onDeleteSource = { id ->
                            subscriptions.removeAll { it.id == id }
                            persistSubscriptions()
                            reloadAllSubscriptions()
                        },
                        onRestartLanServer = {
                            onRestartQrServer { restartedUrl ->
                                statusNotice = "推源服务已重启：$restartedUrl"
                                Toast.makeText(context, "推源服务已重启：$restartedUrl", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onChangeFontScale = { nextIdx ->
                            fontScaleIndex = nextIdx.coerceIn(0, 2)
                            prefs.edit().putInt("pref_font_scale_index", fontScaleIndex).apply()
                        },
                        onToggleStartupSound = {
                            startupSound = !startupSound
                            prefs.edit().putBoolean("pref_startup_sound", startupSound).apply()
                        },
                        onToggleAutoPlayNext = {
                            autoPlayNext = !autoPlayNext
                            prefs.edit().putBoolean("pref_auto_play_next", autoPlayNext).apply()
                        },
                        onToggleAutoSkipIntroOutro = {
                            autoSkipIntroOutro = !autoSkipIntroOutro
                            prefs.edit().putBoolean("pref_auto_skip_intro_outro", autoSkipIntroOutro).apply()
                            playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, defaultResolution, autoSkipIntroOutro, hdrPassthrough)
                        },
                        onCycleResolution = { delta ->
                            val order = listOf("自动", "480P", "720P", "1080P", "4K")
                            val curIdx = order.indexOf(defaultResolution).let { if (it >= 0) it else 0 }
                            val next = order[(curIdx + delta + order.size) % order.size]
                            defaultResolution = next
                            prefs.edit().putString("pref_default_resolution", next).apply()
                            playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, defaultResolution, autoSkipIntroOutro, hdrPassthrough)
                        },
                        onCyclePlaybackSpeed = { delta ->
                            val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                            val idx = speeds.indexOfFirst { kotlin.math.abs(it - defaultPlaybackSpeed) < 0.05f }
                            val baseIdx = if (idx >= 0) idx else 1
                            val next = speeds[(baseIdx + delta + speeds.size) % speeds.size]
                            defaultPlaybackSpeed = next
                            prefs.edit().putFloat("pref_default_speed", next).apply()
                            playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, defaultResolution, autoSkipIntroOutro, hdrPassthrough)
                        },
                        onToggleHdrPassthrough = {
                            hdrPassthrough = !hdrPassthrough
                            prefs.edit().putBoolean("pref_hdr_passthrough", hdrPassthrough).apply()
                        },
                        onToggleAutoFailover = {
                            autoFailover = !autoFailover
                            prefs.edit().putBoolean("pref_auto_failover", autoFailover).apply()
                        },
                        onOpenDiagnostics = { showAdvancedDiagnostics = true },
                        onRequestTogglePinLock = {
                            if (pinLockEnabled) {
                                activePinPrompt = ActivePinPrompt(
                                    purpose = PinPromptPurpose.DISABLE_LOCK_VERIFY,
                                    title = "关闭分类密码锁",
                                    subtitle = "请输入当前 4 位访问密码以关闭保护"
                                )
                            } else if (AdultGateHelper.hasPassword(context)) {
                                TvPinLockManager.setEnabled(context, true)
                                pinLockEnabled = true
                                unlockedGroups.clear()
                                Toast.makeText(context, "已开启分类密码锁", Toast.LENGTH_SHORT).show()
                            } else {
                                activePinPrompt = ActivePinPrompt(
                                    purpose = PinPromptPurpose.ENABLE_LOCK_SET_PIN,
                                    title = "首次设置访问密码",
                                    subtitle = "请设置 4 位数字密码保护海外及成人分组"
                                )
                            }
                        },
                        onToggleCustomGroup = { grpName ->
                            TvPinLockManager.toggleCustomLockedGroup(context, grpName)
                            customLockedGroups = TvPinLockManager.getCustomLockedGroups(context)
                        },
                        onRequestChangePin = {
                            if (AdultGateHelper.hasPassword(context)) {
                                activePinPrompt = ActivePinPrompt(
                                    purpose = PinPromptPurpose.CHANGE_PIN_VERIFY_OLD,
                                    title = "验证原密码",
                                    subtitle = "请输入原 4 位访问密码"
                                )
                            } else {
                                activePinPrompt = ActivePinPrompt(
                                    purpose = PinPromptPurpose.ENABLE_LOCK_SET_PIN,
                                    title = "设置访问密码",
                                    subtitle = "请设置 4 位数字密码"
                                )
                            }
                        },
                        onRefreshEpg = { refreshEpg(epgUrl, forceRefresh = true) },
                        onClearWatchHistory = {
                            watchHistory.clear()
                            persistStringList("watch_history_json", emptyList())
                            Toast.makeText(context, "已清空观看历史", Toast.LENGTH_SHORT).show()
                        },
                        onClearSearchHistory = {
                            searchHistory.clear()
                            persistStringList("search_history_json", emptyList())
                            Toast.makeText(context, "已清空搜索记录", Toast.LENGTH_SHORT).show()
                        },
                        onClearCache = {
                            Thread({
                                val res = CacheCleaner.clearAll(context)
                                val afterBytes = CacheCleaner.getCacheSizeBytes(context)
                                uiHandler.post {
                                    cacheSizeBytes = afterBytes
                                    val freedMb = String.format(Locale.US, "%.1f", res.freedBytes / (1024.0 * 1024.0))
                                    Toast.makeText(context, "已清理缓存（释放 $freedMb MB）", Toast.LENGTH_SHORT).show()
                                }
                            }, "BuluskyClearCache").start()
                        },
                        onToggleUpdateMirror = {
                            useUpdateMirror = !useUpdateMirror
                            prefs.edit().putBoolean("pref_update_mirror", useUpdateMirror).apply()
                        }
                    )
                }

                else -> {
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
                        if (!isFullscreenPreview) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.horizontalGradient(
                                            colors = listOf(
                                                TvBgPrimary.copy(alpha = 0.88f),
                                                TvBgPrimary.copy(alpha = 0.42f),
                                                Color.Transparent
                                            )
                                        )
                                    )
                            )
                        }
                    }

                    if (isFullscreenPreview) {
                        TvFocusChip(
                            label = "退出全屏",
                            selected = true,
                            onClick = {
                                isFullscreenPreview = false
                                showOverlayBar = true
                            },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(28.dp)
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 36.dp, vertical = 24.dp),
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
                                                if (tab == TvTopTab.RESOURCES) {
                                                    showQrSplitScreen = true
                                                } else {
                                                    activeTab = tab
                                                    currentChannelIndex = 0
                                                }
                                            }
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(vertical = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.width(460.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = activeChannel?.name ?: "尚未导入直播频道",
                                        color = TvTextPrimary,
                                        style = MaterialTheme.typography.headlineMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val subLine = when {
                                        activeChannel != null && !currentEpgTitle.isNullOrBlank() ->
                                            "${activeChannel.group} · 正在播出：$currentEpgTitle"
                                        activeChannel != null ->
                                            "${activeChannel.group} · ${statusNotice ?: "正在直播"}"
                                        else ->
                                            "前往「资源库」或按遥控器菜单键进入设置与扫码推源"
                                    }
                                    Text(
                                        text = subLine,
                                        color = TvTextSecondary,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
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
                                                .fillMaxWidth(liveProgressFraction)
                                                .fillMaxHeight()
                                                .background(TvAccentCyan)
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        TvFocusChip(
                                            label = "全屏播放",
                                            selected = false,
                                            onClick = {
                                                if (activeChannel != null) {
                                                    isFullscreenPreview = true
                                                } else {
                                                    showQrSplitScreen = true
                                                }
                                            }
                                        )
                                        TvFocusChip(
                                            label = "线路与扫码",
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
                                    if (activeTab == TvTopTab.SEARCH) {
                                        val presets = listOf("全部", "CCTV", "卫视", "4K", "体育", "电影", "新闻")
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            items(presets) { kw ->
                                                val chosen = if (kw == "全部") searchQuery.isBlank() else searchQuery.equals(kw, ignoreCase = true)
                                                TvFocusChip(
                                                    label = kw,
                                                    selected = chosen,
                                                    onClick = {
                                                        val nextQ = if (kw == "全部") "" else kw
                                                        searchQuery = nextQ
                                                        currentChannelIndex = 0
                                                        if (nextQ.isNotBlank()) {
                                                            searchHistory.remove(nextQ)
                                                            searchHistory.add(0, nextQ)
                                                            while (searchHistory.size > 30) searchHistory.removeAt(searchHistory.lastIndex)
                                                            persistStringList("search_history_json", searchHistory)
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    if (activeTab == TvTopTab.SEARCH) {
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            items(listOf("全部", "CCTV", "卫视", "4K", "体育", "电影", "新闻")) { kw ->
                                                val chosen = if (kw == "全部") searchQuery.isBlank() else searchQuery.equals(kw, ignoreCase = true)
                                                TvFocusChip(label = kw, selected = chosen, onClick = {
                                                    val nextQ = if (kw == "全部") "" else kw
                                                    searchQuery = nextQ; currentChannelIndex = 0
                                                    if (nextQ.isNotBlank()) { searchHistory.remove(nextQ); searchHistory.add(0, nextQ); while (searchHistory.size > 30) searchHistory.removeAt(searchHistory.lastIndex); persistStringList("search_history_json", searchHistory) }
                                                })
                                            }
                                        }
                                    }
                                    if (activeTab == TvTopTab.LIVE) {
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            items(categories) { cat ->
                                                val locked = pinLockEnabled &&
                                                    TvPinLockManager.isGroupProtected(context, cat) &&
                                                    !unlockedGroups.contains(cat)
                                                TvFocusChip(
                                                    label = if (locked) "🔒 $cat" else cat,
                                                    selected = selectedCategory == cat,
                                                    onClick = {
                                                        if (locked) {
                                                            activePinPrompt = ActivePinPrompt(
                                                                purpose = PinPromptPurpose.UNLOCK_GROUP,
                                                                title = "解锁分类：$cat",
                                                                subtitle = "该分组受密码保护，请输入 4 位访问密码",
                                                                targetGroup = cat
                                                            )
                                                        } else {
                                                            selectedCategory = cat
                                                            currentChannelIndex = 0
                                                        }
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
                                                    text = "暂无可展示频道，打开「线路与扫码」用手机扫码推送 M3U 订阅即可观看。",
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
                                                TvChannelPosterCard(
                                                    channel = ch,
                                                    selected = idx == currentChannelIndex,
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

            if (showSplashIntro) {
                TvSplashIntroOverlay(onFinished = { showSplashIntro = false })
            }

            val prompt = activePinPrompt
            if (prompt != null) {
                val dialogMode = when (prompt.purpose) {
                    PinPromptPurpose.ENABLE_LOCK_SET_PIN,
                    PinPromptPurpose.CHANGE_PIN_SET_NEW -> TvPinDialogMode.SET_NEW
                    else -> TvPinDialogMode.VERIFY
                }
                TvPinLockDialog(
                    title = prompt.title,
                    subtitle = prompt.subtitle,
                    mode = dialogMode,
                    onVerifyOrSet = { pin ->
                        when (prompt.purpose) {
                            PinPromptPurpose.ENABLE_LOCK_SET_PIN,
                            PinPromptPurpose.CHANGE_PIN_SET_NEW -> {
                                if (TvPinLockManager.setPasswordDirect(context, pin)) true to ""
                                else false to "密码需为 4 位数字"
                            }
                            else -> AdultGateHelper.verifyOrSet(context, pin)
                        }
                    },
                    onSuccess = {
                        when (prompt.purpose) {
                            PinPromptPurpose.UNLOCK_GROUP -> {
                                prompt.targetGroup?.let { grp ->
                                    if (!unlockedGroups.contains(grp)) unlockedGroups.add(grp)
                                    selectedCategory = grp
                                    currentChannelIndex = 0
                                }
                                activePinPrompt = null
                            }
                            PinPromptPurpose.ENABLE_LOCK_SET_PIN -> {
                                pinLockEnabled = true
                                unlockedGroups.clear()
                                activePinPrompt = null
                                Toast.makeText(context, "密码已设置并开启分类保护", Toast.LENGTH_SHORT).show()
                            }
                            PinPromptPurpose.DISABLE_LOCK_VERIFY -> {
                                TvPinLockManager.setEnabled(context, false)
                                pinLockEnabled = false
                                activePinPrompt = null
                                Toast.makeText(context, "已关闭分类密码锁", Toast.LENGTH_SHORT).show()
                            }
                            PinPromptPurpose.CHANGE_PIN_VERIFY_OLD -> {
                                activePinPrompt = ActivePinPrompt(
                                    purpose = PinPromptPurpose.CHANGE_PIN_SET_NEW,
                                    title = "设置新密码",
                                    subtitle = "请输入新的 4 位数字访问密码"
                                )
                            }
                            PinPromptPurpose.CHANGE_PIN_SET_NEW -> {
                                pinLockEnabled = true
                                activePinPrompt = null
                                Toast.makeText(context, "访问密码已更新", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onDismiss = { activePinPrompt = null }
                )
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
            .width(184.dp)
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
            focused -> Color(0xFF394659)
            selected -> TvAccentCyan.copy(alpha = 0.22f)
            else -> TvBgElevated.copy(alpha = 0.88f)
        },
        border = BorderStroke(
            width = if (focused) 2.dp else 1.dp,
            color = if (focused) TvAccentCyan else if (selected) TvAccentCyan.copy(alpha = 0.6f) else Color.White.copy(alpha = 0.14f)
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
private fun TvSplashIntroOverlay(onFinished: () -> Unit) {
    var visible by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(850L)
        visible = false
        onFinished()
    }
    if (visible) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(0xFF141820), Color(0xFF1D2432)))),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.scale(1.02f).alpha(0.98f)
            ) {
                Text(
                    text = "Bulusky TV",
                    color = Color.White,
                    fontSize = 42.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "4K · HDR · 多源聚合直播与影院播放器",
                    color = TvAccentCyan,
                    fontSize = 16.sp
                )
            }
        }
    }
}

@Composable
private fun TvAdvancedDiagnosticsScreen(
    deviceModel: String,
    osVersion: String,
    appVersion: String,
    abi: String,
    maxResolution: String,
    hdrSummary: String,
    epgCount: Int,
    notice: String,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF151922), Color(0xFF1E2430))))
            .padding(horizontal = 48.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "AI 播放与解码诊断",
                color = Color.White,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold
            )
            PandaPillButton(label = "← 返回", highlighted = false, onClick = onBack)
        }
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0xFF2B313D),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(26.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("设备型号：$deviceModel（Android $osVersion / $abi）", color = Color(0xFFF3F6FA), fontSize = 17.sp)
                Text("应用版本：v$appVersion", color = Color(0xFFF3F6FA), fontSize = 17.sp)
                Text("硬件解码上限：$maxResolution", color = Color(0xFFF3F6FA), fontSize = 17.sp)
                Text("HDR / 杜比支持：$hdrSummary", color = Color(0xFFF3F6FA), fontSize = 17.sp)
                Text("EPG 节目缓存：$epgCount 条", color = Color(0xFFF3F6FA), fontSize = 17.sp)
                Text("当前状态：$notice", color = Color(0xFF6EE7B7), fontSize = 17.sp)
            }
        }
    }
}
