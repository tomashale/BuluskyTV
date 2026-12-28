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
import androidx.compose.foundation.border
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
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
import androidx.compose.ui.res.painterResource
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    LIBRARY("影视库"),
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
    val tvgId: String = "",
    val headers: Map<String, String> = emptyMap()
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
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
            .hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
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
                            pairingCodeProvider = { qrSubscriptionServer.activePairingCode() },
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
                                    mainHandler.post {
                                        if (!restartedUrl.isNullOrBlank()) {
                                            qrServerUrlState = restartedUrl
                                            onResult(restartedUrl)
                                        } else {
                                            Toast.makeText(this@TvMainActivity, "推源服务重启失败，请稍后重试", Toast.LENGTH_LONG).show()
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

    private var centerDownAt = 0L
    private var centerLongFired = false
    private val centerLongRunnable = Runnable {
        centerLongFired = true
        onLongPressCenter?.invoke()
    }
    var onLongPressCenter: (() -> Unit)? = null
    var onDigitKey: ((Int) -> Unit)? = null
    var onMediaKey: ((Int) -> Unit)? = null
    var imeVisible: () -> Boolean = { false }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (imeVisible()) return super.onKeyDown(keyCode, event)
        val repeat = event?.repeatCount ?: 0
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                if (repeat > 0) return true
                if (onHandleBackNavigation?.invoke() == true) return true
                if (!remoteControlHelper.shouldExitOnBack()) {
                    Toast.makeText(this, "再按一次返回键退出 Bulusky", Toast.LENGTH_SHORT).show()
                    return true
                }
                return super.onKeyDown(keyCode, event)
            }
            KeyEvent.KEYCODE_MENU -> {
                if (repeat == 0) onOpenQrOrSettings?.invoke()
                return true
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> { onStepChannel?.invoke(-1); return true }
            KeyEvent.KEYCODE_CHANNEL_UP -> { onStepChannel?.invoke(1); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_VOLUME_MUTE -> { if (repeat == 0) onMediaKey?.invoke(keyCode); return true }
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> return super.onKeyDown(keyCode, event)
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                if (repeat == 0) onDigitKey?.invoke(keyCode - KeyEvent.KEYCODE_0)
                return true
            }
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> {
                if (repeat == 0) onDigitKey?.invoke(keyCode - KeyEvent.KEYCODE_NUMPAD_0)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                val inFullscreen = isFullscreenLiveMode?.invoke() == true
                if (inFullscreen || currentFocus == null) {
                    if (repeat == 0) {
                        centerDownAt = System.currentTimeMillis()
                        centerLongFired = false
                        mainHandler.postDelayed(centerLongRunnable, 650L)
                    }
                    return true
                }
                return super.onKeyDown(keyCode, event)
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (isFullscreenLiveMode?.invoke() == true || currentFocus == null) {
                    onStepChannel?.invoke(-1); return true
                }
                return super.onKeyDown(keyCode, event)
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (isFullscreenLiveMode?.invoke() == true || currentFocus == null) {
                    onStepChannel?.invoke(1); return true
                }
                return super.onKeyDown(keyCode, event)
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (isFullscreenLiveMode?.invoke() == true) {
                    onToggleChannelBar?.invoke(); return true
                }
                return super.onKeyDown(keyCode, event)
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            mainHandler.removeCallbacks(centerLongRunnable)
            val wasFullscreen = isFullscreenLiveMode?.invoke() == true
            if (!centerLongFired && (wasFullscreen || currentFocus == null)) {
                onToggleChannelBar?.invoke()
                return true
            }
            if (centerLongFired) return true
        }
        return super.onKeyUp(keyCode, event)
    }

}

@Composable
private fun TvLiveExperienceScreen(
    qrAccessUrl: String,
    pairingCodeProvider: () -> Pair<String, Long> = { "------" to 0L },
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
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    androidx.compose.runtime.SideEffect {
        (context as? TvMainActivity)?.imeVisible = { imeBottom > 0 }
    }
    val epgEngine = remember { EnhancedEpgEngine(File(context.cacheDir, "epg")) }
    val failoverAggregator = remember { MultiSourceChannelAggregator() }

    var activeTab by remember { mutableStateOf(TvTopTab.LIVE) }
    var selectedCategory by remember { mutableStateOf("全部") }
    var searchQuery by remember { mutableStateOf("") }
    var customLockedGroups by remember { mutableStateOf(TvPinLockManager.getCustomLockedGroups(context)) }
    var liveProgressFraction by remember { mutableFloatStateOf(0f) }
    var showOverlayBar by remember { mutableStateOf(true) }
    var showQrSplitScreen by remember { mutableStateOf(false) }
    var showMediaLibrary by remember { mutableStateOf(false) }
    var showAdvancedDiagnostics by remember { mutableStateOf(false) }
    var isFullscreenPreview by remember { mutableStateOf(false) }
    var currentChannelIndex by remember { mutableIntStateOf(0) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var activeStreamUrl by remember { mutableStateOf<String?>(null) }
    var showSplashIntro by remember { mutableStateOf(true) }
    var securityRevealTick by remember { mutableIntStateOf(0) }
    var securitySessionUnlocked by remember { mutableStateOf(false) }
    var digitBuffer by remember { mutableStateOf("") }
    var showChannelMenu by remember { mutableStateOf(false) }
    var chromeVisible by remember { mutableStateOf(true) }
    var lastInteractionAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var deadRouteTick by remember { mutableIntStateOf(0) }
    var reloadGeneration by remember { mutableIntStateOf(0) }
    val channelListState = rememberLazyListState()
    val menuPressTimes = remember { mutableListOf<Long>() }
    val liveFocusRequester = remember { FocusRequester() }
    val hazeState = rememberHazeState()
    fun touchChrome() { lastInteractionAt = System.currentTimeMillis(); chromeVisible = true }
    fun deadRouteMap(): MutableMap<String, LongArray> {
        val raw = prefs.getString("dead_routes_json", null) ?: return mutableMapOf()
        val out = mutableMapOf<String, LongArray>()
        runCatching {
            val obj = JSONObject(raw)
            obj.keys().forEach { k ->
                val a = obj.getJSONArray(k)
                out[k] = longArrayOf(a.optLong(0), a.optLong(1))
            }
        }
        return out
    }
    fun saveDeadRouteMap(m: Map<String, LongArray>) {
        val obj = JSONObject()
        m.forEach { (k, v) -> obj.put(k, JSONArray().put(v[0]).put(v[1])) }
        prefs.edit().putString("dead_routes_json", obj.toString()).apply()
        deadRouteTick++
    }
    fun isRoutePruned(url: String): Boolean {
        val e = deadRouteMap()[url] ?: return false
        return e[0] >= 3 && System.currentTimeMillis() < e[1]
    }
    fun markRouteFailed(url: String) {
        val m = deadRouteMap()
        val e = m[url] ?: longArrayOf(0, 0)
        e[0] += 1
        if (e[0] >= 3) e[1] = System.currentTimeMillis() + 7L * 24 * 3600 * 1000
        m[url] = e
        saveDeadRouteMap(m)
    }
    fun markRouteSuccess(url: String) {
        val m = deadRouteMap()
        if (m.remove(url) != null) saveDeadRouteMap(m)
    }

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

    val categories = listOf("全部", "国家", "语言", "电影", "体育", "新闻", "少儿", "时尚旅游")
    fun fixedCategoryOf(ch: TvChannelItem): Set<String> {
        val t = (ch.group + " " + ch.name).lowercase()
        val out = mutableSetOf<String>()
        if (listOf("电影","影院","movie","film","cinema").any { t.contains(it) }) out.add("电影")
        if (listOf("体育","sport","足球","篮球","nba","cba","f1","网球","高尔夫").any { t.contains(it) }) out.add("体育")
        if (listOf("新闻","news","资讯","财经").any { t.contains(it) }) out.add("新闻")
        if (listOf("少儿","儿童","动画","kids","cartoon","卡通").any { t.contains(it) }) out.add("少儿")
        if (listOf("时尚","旅游","旅行","fashion","travel","美食","生活").any { t.contains(it) }) out.add("时尚旅游")
        if (listOf("央视","卫视","cctv","中国","china","香港","台湾","澳门").any { t.contains(it) }) out.add("国家")
        if (listOf("english","中文","粤语","闽南","客家","维语","藏语","蒙语","language").any { t.contains(it) }) out.add("语言")
        return out
    }

    val displayedChannels = remember(activeTab, selectedCategory, searchQuery, allChannels.size, favoriteIds.size, pinLockEnabled, securitySessionUnlocked, customLockedGroups.size, deadRouteTick) {
        fun isAllowed(ch: TvChannelItem): Boolean {
            val protectedCh = pinLockEnabled && TvPinLockManager.isGroupProtected(context, ch.group)
            if (protectedCh && !(activeTab == TvTopTab.LIVE && securitySessionUnlocked)) return false
            if (isRoutePruned(ch.url)) {
                val key = ch.tvgId.ifBlank { ch.name }
                val hasAliveRoute = allChannels.any {
                    it.url != ch.url && it.tvgId.ifBlank { it.name } == key && !isRoutePruned(it.url)
                }
                if (hasAliveRoute) return false
            }
            return true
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
            else -> if (selectedCategory == "全部") {
                allChannels.filter { isAllowed(it) }
            } else {
                allChannels.filter { isAllowed(it) && fixedCategoryOf(it).contains(selectedCategory) }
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
                matched != null && nextProg != null -> "${matched.title} → 下一档：${nextProg.title}"
                matched != null -> matched.title
                nextProg != null -> "即将播出：${nextProg.title}"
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
            liveProgressFraction = if (exo != null && exo.duration > 0L && exo.currentPosition >= 0L) {
                (exo.currentPosition.toFloat() / exo.duration.toFloat()).coerceIn(0f, 1f)
            } else 0f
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
        val prev = prefs.getString("subscriptions_json", null)
        val editor = prefs.edit()
        if (!prev.isNullOrBlank()) editor.putString("subscriptions_json_backup", prev)
        editor.putString("subscriptions_json", arr.toString()).apply()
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
        if (pinLockEnabled && TvPinLockManager.isGroupProtected(context, channel.group)) return
        val entry = "${channel.name}|${channel.url}"
        watchHistory.remove(entry)
        watchHistory.add(0, entry)
        while (watchHistory.size > 50) watchHistory.removeAt(watchHistory.lastIndex)
        persistStringList("watch_history_json", watchHistory)
    }

    fun playStreamDirect(url: String, channelName: String, groupName: String = "直播", tvgId: String = "", headers: Map<String, String> = emptyMap()) {
        val clean = url.trim()
        if (clean.isEmpty()) return
        activeStreamUrl = clean
        runCatching {
            (context as? TvMainActivity)?.let { act ->
            act.onDigitKey = { d ->
                if (activeTab == TvTopTab.LIVE && !showMediaLibrary && !showQrSplitScreen && activePinPrompt == null) {
                    if (digitBuffer.length < 4) digitBuffer += d.toString()
                    touchChrome()
                }
            }
            act.onLongPressCenter = {
                if (activeTab == TvTopTab.LIVE && activeChannel != null) showChannelMenu = true
            }
            act.onMediaKey = { code ->
                val exo = runCatching { playerAdapter.getOrCreatePlayer() }.getOrNull()
                when (code) {
                    android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ->
                        if (exo?.isPlaying == true) exo.pause() else exo?.play()
                    android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> exo?.play()
                    android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> exo?.pause()
                    android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ->
                        exo?.let { it.seekTo((it.currentPosition + 10_000L).coerceAtMost(it.duration.coerceAtLeast(0L))) }
                    android.view.KeyEvent.KEYCODE_MEDIA_REWIND ->
                        exo?.let { it.seekTo((it.currentPosition - 10_000L).coerceAtLeast(0L)) }
                    android.view.KeyEvent.KEYCODE_MEDIA_NEXT ->
                        if (displayedChannels.isNotEmpty()) currentChannelIndex = (currentChannelIndex + 1) % displayedChannels.size
                    android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS ->
                        if (displayedChannels.isNotEmpty()) currentChannelIndex = (currentChannelIndex - 1 + displayedChannels.size) % displayedChannels.size
                    android.view.KeyEvent.KEYCODE_VOLUME_MUTE -> {
                        val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                        am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                            android.media.AudioManager.ADJUST_TOGGLE_MUTE, android.media.AudioManager.FLAG_SHOW_UI)
                    }
                }
                touchChrome()
            }
        }
        playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, defaultResolution, autoSkipIntroOutro, hdrPassthrough)
            playerAdapter.playChannel(
                com.bulusky.tv.core.Channel(
                    id = channelName.hashCode().toString(),
                    channelKey = "default_${channelName.hashCode()}",
                    subscriptionId = "default",
                    name = channelName,
                    streamUrl = clean,
                    tvgId = tvgId.ifBlank { null },
                    httpHeaders = headers
                )
            )
            statusNotice = "正在播放：$channelName"
        }.onFailure { err ->
            statusNotice = "播放启动失败，请稍后重试"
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
        var pendingHeaders = mutableMapOf<String, String>()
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
            } else if (line.startsWith("#EXTVLCOPT:", ignoreCase = true)) {
                val opt = line.substringAfter(":").trim()
                val k = opt.substringBefore("=").trim().lowercase()
                val v = opt.substringAfter("=", "").trim()
                if (v.isNotEmpty()) {
                    when (k) {
                        "http-user-agent" -> pendingHeaders["User-Agent"] = v
                        "http-referrer", "http-referer" -> pendingHeaders["Referer"] = v
                    }
                }
            } else if (line.startsWith("#EXTHTTP:", ignoreCase = true)) {
                runCatching {
                    val obj = JSONObject(line.substringAfter(":").trim())
                    obj.keys().forEach { key ->
                        val v = obj.optString(key, "")
                        if (v.isNotEmpty()) pendingHeaders[key] = v
                    }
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
                                tvgId = pendingTvgId,
                                headers = pendingHeaders.toMap()
                            )
                        )
                    }
                    pendingName = ""
                    pendingGroup = "默认分组"
                    pendingTvgId = ""
                    pendingHeaders = mutableMapOf()
                }
            }
        }
        return parsed to detectedEpgUrl
    }

    val homeCache = remember(context) { HomeCacheStore(context) }

    fun saveChannelsSnapshot(list: List<TvChannelItem>) {
        runCatching {
            val arr = JSONArray()
            list.filter { !(pinLockEnabled && TvPinLockManager.isGroupProtected(context, it.group)) }.forEach { ch ->
                arr.put(
                    JSONObject()
                        .put("id", ch.id)
                        .put("name", ch.name)
                        .put("group", ch.group)
                        .put("url", ch.url)
                        .put("tvgId", ch.tvgId)
                        .put("headers", JSONObject(ch.headers))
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
                            tvgId = obj.optString("tvgId", ""),
                            headers = obj.optJSONObject("headers")?.let { h ->
                                h.keys().asSequence().associateWith { h.optString(it, "") }.filterValues { it.isNotEmpty() }
                            } ?: emptyMap()
                        )
                    )
                }
            }
            restored
        }.getOrDefault(emptyList())
    }

    fun reloadAllSubscriptions(silent: Boolean = false) {
        val generation = ++reloadGeneration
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
            fun mirrorsFor(url: String): List<String> =
                if (url.contains("github", ignoreCase = true) && !url.contains("password=", ignoreCase = true) &&
                    !url.contains("username=", ignoreCase = true)) mirrors else emptyList()

            for (sub in activeSubs) {
                val normalized = normalizeXtreamUrl(sub.url)
                if (normalized.startsWith("http://") || normalized.startsWith("https://")) {
                    runCatching {
                        GithubMirrorFetcher.fetchTextWithMirrors(normalized, mirrorsFor(normalized)).first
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
                    failoverAggregator.register(ch.tvgId.ifBlank { null }, ch.name, FailoverSource(url = ch.url, headers = ch.headers))
                }
            }

            uiHandler.post {
                if (generation != reloadGeneration) return@post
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
                    selectedCategory = "全部"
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
        selectedCategory = "全部"
        showQrSplitScreen = false
        reloadAllSubscriptions()
    }

    LaunchedEffect(Unit) {
        runCatching { liveFocusRequester.requestFocus() }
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
        val latestTime = qrPrefs.getLong("latest_time", 0L)
        val consumedTime = prefs.getLong("qr_consumed_time", 0L)
        if (!latestUrl.isNullOrBlank() && latestTime > consumedTime && subscriptions.none { it.url == latestUrl }) {
            prefs.edit().putLong("qr_consumed_time", latestTime).apply()
            addOrPushSubscription(latestName ?: "扫码推送源", latestUrl, false)
        } else {
            if (subscriptions.isEmpty()) {
                // 纯播放器不内置内容；解析失败时尝试备份，绝不覆盖原数据
                val backup = prefs.getString("subscriptions_json_backup", null)
                if (!backup.isNullOrBlank()) {
                    runCatching {
                        val arr = JSONArray(backup)
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            subscriptions.add(TvSubscriptionItem(
                                id = obj.optString("id", UUID.randomUUID().toString().take(8)),
                                name = obj.optString("name", "直播源"),
                                url = obj.optString("url", ""),
                                enabled = obj.optBoolean("enabled", true),
                                isVod = obj.optBoolean("isVod", false)
                            ))
                        }
                    }
                }
            }
            val cachedList = restoreChannelsSnapshot()
            if (cachedList.isNotEmpty() && allChannels.isEmpty()) {
                allChannels.addAll(cachedList)
                cachedList.forEach { ch ->
                    failoverAggregator.register(ch.tvgId.ifBlank { null }, ch.name, FailoverSource(url = ch.url, headers = ch.headers))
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
            delay(6 * 60 * 60 * 1000L)
            if (subscriptions.any { it.enabled }) {
                reloadAllSubscriptions(silent = true)
            }
        }
    }

    LaunchedEffect(activeChannel?.id, activeChannel?.url, activeTab) {
        val ch = activeChannel ?: return@LaunchedEffect
        if (activeTab != TvTopTab.LIVE) return@LaunchedEffect
        if (pinLockEnabled && !TvPinLockManager.isGroupProtected(context, ch.group)) {
            securitySessionUnlocked = false
        }
        homeCache.saveLastChannel(ch.id, ch.name, ch.url)
        recordWatchHistory(ch)
        if (activeStreamUrl != ch.url) playStreamDirect(ch.url, ch.name, ch.group, ch.tvgId, ch.headers)
    }
    LaunchedEffect(currentChannelIndex, displayedChannels.size) {
        if (displayedChannels.isNotEmpty()) {
            runCatching { channelListState.animateScrollToItem(currentChannelIndex.coerceIn(0, displayedChannels.lastIndex)) }
        }
    }
    LaunchedEffect(isFullscreenPreview, lastInteractionAt) {
        if (isFullscreenPreview) {
            delay(4000L)
            chromeVisible = false
            showOverlayBar = false
        } else {
            chromeVisible = true
        }
    }
    LaunchedEffect(digitBuffer) {
        if (digitBuffer.isNotEmpty()) {
            delay(2500L)
            val n = digitBuffer.toIntOrNull()
            digitBuffer = ""
            if (n != null && n in 1..displayedChannels.size) {
                currentChannelIndex = n - 1
                touchChrome()
            }
        }
    }

    DisposableEffect(playerAdapter) {
        val player = playerAdapter.getOrCreatePlayer()
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val ch = activeChannel
                val currentUrl = activeStreamUrl ?: ch?.url
                if (autoFailover && ch != null && !currentUrl.isNullOrBlank()) {
                    failoverAggregator.markFailed(ch.tvgId.ifBlank { null }, ch.name, currentUrl)
                    markRouteFailed(currentUrl)
                    val backup = failoverAggregator.nextBackup(ch.tvgId.ifBlank { null }, ch.name, currentUrl)
                    if (backup != null) {
                        uiHandler.post {
                            statusNotice = "主线路异常，已自动切换备用线路：${ch.name}"
                            playStreamDirect(backup.url, ch.name, ch.group, ch.tvgId, backup.headers)
                        }
                        return
                    }
                }
                uiHandler.post {
                    statusNotice = "播放失败，线路暂时不可用，可按左右键切换频道"
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    activeStreamUrl?.let { markRouteSuccess(it) }
                }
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
                if (displayedChannels.isNotEmpty() && activeTab == TvTopTab.LIVE && !showQrSplitScreen &&
                    !showAdvancedDiagnostics && !showMediaLibrary && activePinPrompt == null && !showChannelMenu) {
                    currentChannelIndex = (currentChannelIndex + delta + displayedChannels.size) % displayedChannels.size
                    showOverlayBar = true
                    touchChrome()
                }
            },
            {
                // 确认键：全屏唤出/隐藏频道栏；浏览态进全屏
                touchChrome()
                if (isFullscreenPreview) {
                    showOverlayBar = !showOverlayBar
                    chromeVisible = showOverlayBar
                } else if (activeTab == TvTopTab.LIVE && activeChannel != null) {
                    isFullscreenPreview = true
                    showOverlayBar = true
                }
            },
            {
                touchChrome()
                when {
                    activePinPrompt != null || showChannelMenu -> { }
                    activeTab == TvTopTab.SETTINGS && !showQrSplitScreen && !showMediaLibrary -> {
                        val now = System.currentTimeMillis()
                        menuPressTimes.removeAll { now - it > 3000L }
                        menuPressTimes.add(now)
                        if (menuPressTimes.size >= 5) {
                            menuPressTimes.clear()
                            securityRevealTick++
                        }
                    }
                    activeTab == TvTopTab.LIVE && !showQrSplitScreen && !showMediaLibrary -> {
                        showChannelMenu = true
                    }
                    else -> {
                        showQrSplitScreen = false
                        showAdvancedDiagnostics = false
                        showMediaLibrary = false
                        activeTab = TvTopTab.SETTINGS
                    }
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
                showChannelMenu -> { showChannelMenu = false; true }
                digitBuffer.isNotEmpty() -> { digitBuffer = ""; true }
                showMediaLibrary -> { showMediaLibrary = false; true }
                showQrSplitScreen -> { showQrSplitScreen = false; true }
                showAdvancedDiagnostics -> { showAdvancedDiagnostics = false; true }
                activeTab == TvTopTab.SETTINGS -> { activeTab = TvTopTab.LIVE; securitySessionUnlocked = false; true }
                isFullscreenPreview -> { isFullscreenPreview = false; showOverlayBar = true; chromeVisible = true; true }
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
            Box(modifier = Modifier.fillMaxSize().hazeSource(hazeState)
                .background(Brush.verticalGradient(listOf(TvBgPrimary, Color(0xFF101828), TvBgPrimary))))
            when {
                showQrSplitScreen -> {
                    TvPandaSourcesSplitScreen(
                        qrAccessUrl = qrAccessUrl,
                        pairingCodeProvider = pairingCodeProvider,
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
                            val removed = subscriptions.firstOrNull { it.id == id }
                            subscriptions.removeAll { it.id == id }
                            persistSubscriptions()
                            if (removed != null) {
                                val qrPrefs = context.getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
                                if (qrPrefs.getString("latest_url", null) == removed.url) {
                                    qrPrefs.edit().remove("latest_url").remove("latest_name").apply()
                                }
                            }
                            if (subscriptions.none { it.enabled }) {
                                allChannels.clear()
                                saveChannelsSnapshot(emptyList())
                            }
                            reloadAllSubscriptions()
                        },
                        onRestartLanServer = {
                            onRestartQrServer { restartedUrl ->
                                statusNotice = "推源服务已重启"
                                Toast.makeText(context, "推源服务已重启", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onBack = { showQrSplitScreen = false }
                    )
                }

                showMediaLibrary -> {
                    TvMediaLibraryScreen(
                        onPlayVideo = { playUrl, title ->
                            showMediaLibrary = false
                            activeTab = TvTopTab.LIVE
                            playStreamDirect(playUrl, title, "影视库")
                        },
                        onBack = { showMediaLibrary = false }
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
                        notice = statusNotice ?: "暂无播放状态",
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
                            channelCount = allChannels.size,
                            availableGroups = allChannels.map { it.group }.distinct().sorted(),
                            customLockedGroups = customLockedGroups,
                            hasPassword = AdultGateHelper.hasPassword(context)
                        ),
                        pairingCodeProvider = pairingCodeProvider,
                        securityRevealTick = securityRevealTick,
                        onClearPassword = {
                            TvPinLockManager.clearPassword(context)
                            pinLockEnabled = TvPinLockManager.isEnabled(context)
                            Toast.makeText(context, "访问密码已清除", Toast.LENGTH_SHORT).show()
                        },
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
                            val removed = subscriptions.firstOrNull { it.id == id }
                            subscriptions.removeAll { it.id == id }
                            persistSubscriptions()
                            if (removed != null) {
                                val qrPrefs = context.getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
                                if (qrPrefs.getString("latest_url", null) == removed.url) {
                                    qrPrefs.edit().remove("latest_url").remove("latest_name").apply()
                                }
                            }
                            if (subscriptions.none { it.enabled }) {
                                allChannels.clear()
                                saveChannelsSnapshot(emptyList())
                            }
                            reloadAllSubscriptions()
                        },
                        onRestartLanServer = {
                            onRestartQrServer { restartedUrl ->
                                statusNotice = "推源服务已重启"
                                Toast.makeText(context, "推源服务已重启", Toast.LENGTH_SHORT).show()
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
                            } else {
                                // 密码可选：无密码也可开启隐藏保护，密码在隐藏段内自行设置
                                TvPinLockManager.setEnabled(context, true)
                                pinLockEnabled = true
                                securitySessionUnlocked = false
                                Toast.makeText(context, "已开启分类保护", Toast.LENGTH_SHORT).show()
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
                            },
                            update = { view -> view.player = playerAdapter.getOrCreatePlayer() }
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
                        if (chromeVisible && activeChannel != null) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = TvBgElevated.copy(alpha = 0.92f),
                                modifier = Modifier.align(Alignment.TopStart).padding(28.dp)
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                                    Text("${currentChannelIndex + 1}  ${activeChannel.name}", color = TvTextPrimary,
                                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                    Text(activeChannel.group + (currentEpgTitle?.let { " · $it" } ?: ""),
                                        color = TvTextSecondary, style = MaterialTheme.typography.bodyMedium)
                                    Text(statusNotice ?: "", color = TvAccentCyan, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 36.dp, vertical = 24.dp),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(20.dp))
                                    .hazeEffect(hazeState) {
                                        style = HazeStyle(
                                            blurRadius = 24.dp,
                                            backgroundColor = TvBgPrimary.copy(alpha = 0.55f),
                                            tints = listOf(HazeTint(Color.White.copy(alpha = 0.08f)))
                                        )
                                    }
                                    .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(20.dp))
                                    .padding(horizontal = 18.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.bulusky_logo_3d),
                                    contentDescription = "Bulusky",
                                    modifier = Modifier.height(44.dp)
                                )

                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    TvTopTab.entries.forEach { tab ->
                                        TvFocusChip(
                                            label = tab.label,
                                            selected = activeTab == tab,
                                            modifier = if (tab == TvTopTab.LIVE) Modifier.focusRequester(liveFocusRequester) else Modifier,
                                            onClick = {
                                                if (tab == TvTopTab.LIBRARY) {
                                                        showMediaLibrary = true
                                                    } else if (tab == TvTopTab.RESOURCES) {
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
                                        val keyboard = LocalSoftwareKeyboardController.current
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalAlignment = Alignment.CenterVertically) {
                                            OutlinedTextField(
                                                value = searchQuery,
                                                onValueChange = { searchQuery = it; currentChannelIndex = 0 },
                                                label = { Text("搜索频道") },
                                                singleLine = true,
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Search),
                                                keyboardActions = KeyboardActions(onSearch = {
                                                    keyboard?.hide()
                                                    val q = searchQuery.trim()
                                                    if (q.isNotBlank()) {
                                                        searchHistory.remove(q); searchHistory.add(0, q)
                                                        while (searchHistory.size > 30) searchHistory.removeAt(searchHistory.lastIndex)
                                                        persistStringList("search_history_json", searchHistory)
                                                    }
                                                }),
                                                modifier = Modifier.width(420.dp)
                                            )
                                            searchHistory.take(5).forEach { h ->
                                                TvFocusChip(label = h, selected = searchQuery == h, onClick = {
                                                    searchQuery = h; currentChannelIndex = 0
                                                })
                                            }
                                        }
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
                                            if (pinLockEnabled && allChannels.any { TvPinLockManager.isGroupProtected(context, it.group) }) {
                                                item {
                                                    TvFocusChip(
                                                        label = if (securitySessionUnlocked) "受保护（已解锁）" else "🔒 受保护",
                                                        selected = securitySessionUnlocked,
                                                        onClick = {
                                                            if (securitySessionUnlocked) {
                                                                securitySessionUnlocked = false
                                                            } else if (AdultGateHelper.hasPassword(context)) {
                                                                activePinPrompt = ActivePinPrompt(
                                                                    purpose = PinPromptPurpose.UNLOCK_GROUP,
                                                                    title = "解锁受保护频道",
                                                                    subtitle = "请输入 4 位访问密码",
                                                                    targetGroup = null
                                                                )
                                                            } else {
                                                                securitySessionUnlocked = true
                                                                selectedCategory = "全部"
                                                            }
                                                        }
                                                    )
                                                }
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
                                            state = channelListState,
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

            if (digitBuffer.isNotEmpty()) {
                Surface(shape = RoundedCornerShape(16.dp), color = TvBgElevated.copy(alpha = 0.95f),
                    modifier = Modifier.align(Alignment.TopEnd).padding(36.dp)) {
                    Text(digitBuffer, color = TvTextPrimary, fontSize = 40.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
                }
            }
            if (showChannelMenu && activeChannel != null) {
                val ch = activeChannel
                val isFav = favoriteIds.contains(ch.id)
                Surface(shape = RoundedCornerShape(18.dp), color = TvBgElevated.copy(alpha = 0.97f),
                    modifier = Modifier.align(Alignment.Center).width(420.dp)) {
                    Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(ch.name, color = TvTextPrimary, style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TvFocusChip(label = if (isFav) "取消收藏" else "收藏频道", selected = isFav, onClick = {
                            if (isFav) favoriteIds.remove(ch.id) else favoriteIds.add(ch.id)
                            persistFavorites(); showChannelMenu = false
                        })
                        TvFocusChip(label = "切换备用线路", selected = false, onClick = {
                            val backup = failoverAggregator.nextBackup(ch.tvgId.ifBlank { null }, ch.name, ch.url)
                            if (backup != null) {
                                playStreamDirect(backup.url, ch.name, ch.group, ch.tvgId, backup.headers)
                                statusNotice = "已切换备用线路：${ch.name}"
                            } else {
                                statusNotice = "该频道暂无其他线路"
                            }
                            showChannelMenu = false
                        })
                        TvFocusChip(label = if (isFullscreenPreview) "退出全屏" else "全屏播放", selected = false, onClick = {
                            isFullscreenPreview = !isFullscreenPreview
                            showOverlayBar = true; touchChrome(); showChannelMenu = false
                        })
                        TvFocusChip(label = "关闭菜单", selected = false, onClick = { showChannelMenu = false })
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
                                securitySessionUnlocked = true
                                selectedCategory = "全部"
                                currentChannelIndex = 0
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
            .graphicsLayer { val sc = if (focused) 1.06f else 1f; scaleX = sc; scaleY = sc }
            .onFocusChanged { focused = it.isFocused }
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
            .graphicsLayer { val sc = if (focused) 1.06f else 1f; scaleX = sc; scaleY = sc }
            .onFocusChanged { focused = it.isFocused }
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
    val logoAlpha = remember { Animatable(0f) }
    val logoScale = remember { Animatable(0.96f) }
    val overlayAlpha = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        val easeOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
        coroutineScope {
            launch { logoAlpha.animateTo(1f, tween(600, easing = easeOut)) }
            launch { logoScale.animateTo(1f, tween(600, easing = easeOut)) }
        }
        delay(900L)
        overlayAlpha.animateTo(0f, tween(500, easing = CubicBezierEasing(0.55f, 0f, 0.55f, 0.2f)))
        onFinished()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .alpha(overlayAlpha.value)
            .background(Color(0xFF040814)),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.bulusky_logo_3d),
            contentDescription = "Bulusky",
            modifier = Modifier.width(360.dp).scale(logoScale.value).alpha(logoAlpha.value)
        )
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
                text = "播放与解码诊断",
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

