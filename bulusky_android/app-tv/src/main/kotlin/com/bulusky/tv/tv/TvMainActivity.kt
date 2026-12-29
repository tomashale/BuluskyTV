package com.bulusky.tv.tv

import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalConfiguration
import android.content.res.Configuration
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import com.bulusky.tv.tv.ui.buluskyTvTypography
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID

private val TvBgPrimary = Color(BuluskyDesignTokens.BG_PRIMARY)
private val TvBgSurface = Color(BuluskyDesignTokens.BG_SURFACE)
private val TvBgElevated = Color(BuluskyDesignTokens.BG_SURFACE_ELEVATED)
private val TvAccentBlue = Color(BuluskyDesignTokens.FOCUS_RING_COLOR)
private val TvAccentCyan = Color(0xFF6EE7B7)
private val TvTextPrimary = Color(BuluskyDesignTokens.TEXT_PRIMARY)
private val TvTextSecondary = Color(BuluskyDesignTokens.TEXT_SECONDARY)

/**
 * 玻璃规格（液态/正常实心/跟随系统 + 强度），经 CompositionLocal 下发给顶栏/胶囊/频道卡。
 * 诚实边界：Haze 采样的是 Compose 背景层（整屏渐变），视频走 SurfaceView 不在采样范围内，
 * 因此玻璃面模糊的是背景渐变而非实时视频画面；不得宣称为视频采样模糊。
 */
internal data class TvGlassSpec(
    val hazeState: HazeState,
    val useGlass: Boolean,
    val strength: Int
)

internal val LocalTvGlassSpec = compositionLocalOf<TvGlassSpec?> { null }

internal fun Modifier.tvGlassSurface(
    spec: TvGlassSpec?,
    cornerDp: Int,
    solidColor: Color
): Modifier {
    val clipped = this.clip(RoundedCornerShape(cornerDp.dp))
    return if (spec != null && spec.useGlass) {
        val s = spec.strength.coerceIn(0, 100)
        clipped.hazeEffect(spec.hazeState) {
            style = HazeStyle(
                backgroundColor = Color(0xFF101828),
                tints = listOf(
                    HazeTint(Color.White.copy(alpha = 0.04f + s / 100f * 0.14f))
                ),
                blurRadius = (6 + s * 0.32f).dp,
                noiseFactor = 0f
            )
        }
    } else {
        clipped.background(solidColor)
    }
}

// 顶栏规格：直播/影视库/收藏/搜索 + ⚙设置；资源库只在设置内（订阅与节目单、影视库与网盘）。
private enum class TvTopTab(val label: String) {
    LIVE("直播"),
    LIBRARY("影视库"),
    FAVORITES("收藏"),
    SEARCH("搜索"),
    SETTINGS("⚙ 设置")
}

private data class TvChannelItem(
    val id: String,
    val name: String,
    val group: String,
    val url: String,
    val tvgId: String = "",
    val logoUrl: String = "",
    val headers: Map<String, String> = emptyMap()
)

/**
 * 观看历史明细（v16 组E）：与手机 HistoryEntry 同口径 title/url/kind/ts/poster/refId/
 * positionMs/durationMs。加密落盘 watch_history_detail_json；旧 watch_history_json
 * （name|url 字符串表）继续同步写入，旧版本/同步链路向后兼容。
 */
private data class TvHistoryEntry(
    val title: String,
    val url: String,
    val kind: String, // live / library
    val ts: Long,
    val posterUrl: String = "",
    val refId: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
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
    private var onSyncPayloadHandler: ((String) -> Boolean)? = null
    // 界面未注册推送回调前的内存队列（不再把订阅 URL 明文落盘到 latest_url）。
    private val pendingPushSubscriptions = mutableListOf<Triple<String, String, Boolean>>()

    private class PendingSyncConfirmation(
        val request: SyncConfirmationRequest,
        val latch: java.util.concurrent.CountDownLatch =
            java.util.concurrent.CountDownLatch(1)
    ) {
        @Volatile var approved: Boolean = false
    }

    private var pendingSyncConfirmation by mutableStateOf<PendingSyncConfirmation?>(null)

    private fun resolveSyncConfirmation(approved: Boolean) {
        val pending = pendingSyncConfirmation ?: return
        pending.approved = approved
        pendingSyncConfirmation = null
        pending.latch.countDown()
    }

    /** 电视端确认：阻塞同步请求线程等遥控确认，60 秒超时自动拒绝。 */
    private fun confirmSyncFromTv(request: SyncConfirmationRequest): Boolean {
        val pending = PendingSyncConfirmation(request)
        mainHandler.post { pendingSyncConfirmation = pending }
        val answered = runCatching {
            pending.latch.await(60, java.util.concurrent.TimeUnit.SECONDS)
        }.getOrDefault(false)
        if (!answered) {
            mainHandler.post {
                if (pendingSyncConfirmation === pending) pendingSyncConfirmation = null
            }
            return false
        }
        return pending.approved
    }

    /** apply 真完成才回 true：切主线程执行并等待结果，未注册/失败/超时回 false。 */
    private fun applySyncFromServer(json: String): Boolean {
        val handler = onSyncPayloadHandler ?: return false
        val latch = java.util.concurrent.CountDownLatch(1)
        val result = java.util.concurrent.atomic.AtomicBoolean(false)
        mainHandler.post {
            result.set(runCatching { handler(json) }.getOrDefault(false))
            latch.countDown()
        }
        val done = runCatching {
            latch.await(30, java.util.concurrent.TimeUnit.SECONDS)
        }.getOrDefault(false)
        return done && result.get()
    }
    private var onHandleBackNavigation: (() -> Boolean)? = null
    private var isFullscreenLiveMode: (() -> Boolean)? = null

    private val remoteControlHelper = TvRemoteControlHelper()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var qrServerUrlState by mutableStateOf("http://127.0.0.1:8899/")

    private val qrSubscriptionServer = QrSubscriptionServer(
        onSubscriptionReceived = { name, url, replaceAll ->
            mainHandler.post {
                // 不落盘明文 latest_url：回调已注册直接应用，未注册先内存排队。
                val handler = onPushSubscription
                if (handler != null) handler(name, url, replaceAll)
                else pendingPushSubscriptions.add(Triple(name, url, replaceAll))
                val tip = if (replaceAll) "已替换为新订阅：$name" else "已收到推送订阅：$name"
                Toast.makeText(this, tip, Toast.LENGTH_LONG).show()
            }
        },
        // 全量同步：等 apply 真完成才回执；未注册回调回错误且不记可信。
        onSyncPayload = { encryptedJson -> applySyncFromServer(encryptedJson) },
        // 未可信设备：电视上弹确认，遥控确认/拒绝，超时自动拒绝。
        onSyncConfirmationRequest = { request -> confirmSyncFromTv(request) }
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        StartupOptimizer.markAppStart()
        installSplashScreen()
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
            .hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        Thread { CacheCleaner.autoClean(applicationContext, isTv = true) }.start()

        qrSubscriptionServer.attachContext(applicationContext)
        qrServerUrlState = qrSubscriptionServer.currentUrl()
        window.decorView.postDelayed({
            Thread({
                val startedUrl = qrSubscriptionServer.start()
                if (!startedUrl.isNullOrBlank()) {
                    mainHandler.post { qrServerUrlState = startedUrl }
                }
            }, "BuluskyQrStart").start()
        }, 300L)
        // token 过期轮换后刷新二维码展示，旧码失效、新码自动上屏。
        val qrRefreshRunnable = object : Runnable {
            override fun run() {
                val url = qrSubscriptionServer.currentUrl()
                if (url != qrServerUrlState) qrServerUrlState = url
                mainHandler.postDelayed(this, 30_000L)
            }
        }
        mainHandler.postDelayed(qrRefreshRunnable, 30_000L)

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
                MaterialTheme(colorScheme = tvColorScheme, typography = buluskyTvTypography()) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = TvBgPrimary
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                        TvLiveExperienceScreen(
                            qrAccessUrl = qrServerUrlState,
                            trustedDevicesProvider = { qrSubscriptionServer.trustedSyncDevices() },
                            onRevokeTrustedDevice = { deviceId ->
                                qrSubscriptionServer.revokeTrustedDevice(deviceId)
                            },
                            pairingCodeProvider = { qrSubscriptionServer.activePairingCode() },
                            adapterFactory = { onError ->
                                Media3PlayerAdapter(this@TvMainActivity, Platform.ANDROID_TV, onError)
                            },
                            registerHostCallbacks = { stepCb, barCb, menuCb, pushCb ->
                                onStepChannel = stepCb
                                onToggleChannelBar = barCb
                                onOpenQrOrSettings = menuCb
                                onPushSubscription = pushCb
                                if (pendingPushSubscriptions.isNotEmpty()) {
                                    val queued = pendingPushSubscriptions.toList()
                                    pendingPushSubscriptions.clear()
                                    queued.forEach { (n, u, r) -> pushCb(n, u, r) }
                                }
                            },
                            registerBackHandler = { handler ->
                                onHandleBackNavigation = handler
                            },
                            registerSyncHandler = { handler ->
                                onSyncPayloadHandler = handler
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
                        pendingSyncConfirmation?.let { pending ->
                            TvSyncConfirmationDialog(
                                request = pending.request,
                                onApprove = { resolveSyncConfirmation(true) },
                                onReject = { resolveSyncConfirmation(false) }
                            )
                        }
                        }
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
    // 返回 true 表示已作跳台数字消费；false 放行给聚焦输入框（搜索框数字归输入）。
    var onDigitKey: ((Int) -> Boolean)? = null
    var onMediaKey: ((Int) -> Unit)? = null
    var imeVisible: () -> Boolean = { false }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (pendingSyncConfirmation != null) {
            // 同步确认弹窗期间只放行方向/确认/返回，其余按键吞掉防误操作底层。
            when (keyCode) {
                KeyEvent.KEYCODE_BACK -> {
                    if ((event?.repeatCount ?: 0) == 0) resolveSyncConfirmation(false)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER -> return super.onKeyDown(keyCode, event)
                else -> return true
            }
        }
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
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_F9 -> {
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
                if (repeat == 0 &&
                    onDigitKey?.invoke(keyCode - KeyEvent.KEYCODE_0) == true
                ) return true
                return super.onKeyDown(keyCode, event)
            }
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> {
                if (repeat == 0 &&
                    onDigitKey?.invoke(keyCode - KeyEvent.KEYCODE_NUMPAD_0) == true
                ) return true
                return super.onKeyDown(keyCode, event)
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                // 全状态长按检测：短按照常交给聚焦控件点击，长按 650ms 触发菜单
                // 并在抬键时吞掉点击；全屏无栏/无焦点时短按唤出频道栏。
                if (repeat == 0) {
                    centerDownAt = System.currentTimeMillis()
                    centerLongFired = false
                    mainHandler.postDelayed(centerLongRunnable, 650L)
                }
                val inFullscreen = isFullscreenLiveMode?.invoke() == true
                if (inFullscreen || currentFocus == null) return true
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
        if (pendingSyncConfirmation != null) {
            // 确认弹窗期间抬键只交给已聚焦按钮，避免无焦点时误触频道栏等底层动作。
            return if (currentFocus != null) super.onKeyUp(keyCode, event) else true
        }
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
    trustedDevicesProvider: () -> List<TrustedSyncDevice> = { emptyList() },
    onRevokeTrustedDevice: (String) -> Boolean = { false },
    pairingCodeProvider: () -> Pair<String, Long> = { "------" to 0L },
    adapterFactory: ((String) -> Unit) -> Media3PlayerAdapter,
    registerHostCallbacks: (
        ((Int) -> Unit),
        (() -> Unit),
        (() -> Unit),
        ((String, String, Boolean) -> Unit)
    ) -> Unit,
    registerBackHandler: (() -> Boolean) -> Unit,
    registerSyncHandler: (((String) -> Boolean)?) -> Unit = {},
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
    var selectedSubCategory by remember { mutableStateOf("") }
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
    // 敏感数据加密落盘助手：订阅 URL/历史 URL/收藏 URL/死线路 URL 等经
    // TvCrypto（KeyStore AES-GCM）存 <key>_enc；旧明文读到后迁移并删明文键；
    // 加密失败不回退明文（保留旧密文，调用方提示）。
    fun putEncryptedPref(key: String, plain: String): Boolean {
        val enc = TvCrypto.encrypt(plain)
        if (enc.isEmpty()) return false
        prefs.edit().putString(key + "_enc", enc).remove(key).apply()
        return true
    }
    fun getEncryptedPref(key: String): String? {
        val enc = prefs.getString(key + "_enc", null)
        if (!enc.isNullOrBlank()) return TvCrypto.decrypt(enc).takeIf { it.isNotBlank() }
        val legacy = prefs.getString(key, null) ?: return null
        if (legacy.isNotBlank()) putEncryptedPref(key, legacy)
        return legacy
    }

    fun deadRouteMap(): MutableMap<String, LongArray> {
        val raw = getEncryptedPref("dead_routes_json") ?: return mutableMapOf()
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
        putEncryptedPref("dead_routes_json", obj.toString())
        deadRouteTick++
    }
    fun isRoutePruned(url: String): Boolean {
        if (!prefs.getBoolean("pref_dead_route_prune", true)) return false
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
    var epgUrl by remember { mutableStateOf(getEncryptedPref("pref_epg_url") ?: "https://epg.112114.xyz/pp.xml.gz") }
    var epgProgramCount by remember { mutableIntStateOf(0) }
    var epgRefreshing by remember { mutableStateOf(false) }
    var epgRefreshTick by remember { mutableIntStateOf(0) }
    // Windows 基线同步参数
    var subAutoUpdate by remember { mutableStateOf(prefs.getBoolean("pref_sub_auto_update", true)) }
    var subIntervalHours by remember { mutableIntStateOf(prefs.getInt("pref_sub_interval_hours", 6)) }
    var subLastUpdateTs by remember { mutableLongStateOf(prefs.getLong("pref_sub_last_update_ts", 0L)) }
    var mergeChannels by remember { mutableStateOf(prefs.getBoolean("pref_merge_channels", true)) }
    var deadRoutePrune by remember { mutableStateOf(prefs.getBoolean("pref_dead_route_prune", true)) }
    var decodeMode by remember {
        mutableStateOf(
            context.getSharedPreferences("bulusky_decode", Context.MODE_PRIVATE)
                .getString("pref_decode_mode", "smart") ?: "smart"
        )
    }
    var glassMode by remember { mutableStateOf(prefs.getString("pref_glass_mode", "glass") ?: "glass") }
    var glassStrength by remember { mutableIntStateOf(prefs.getInt("pref_glass_strength", 60)) }
    var hoverPreview by remember { mutableStateOf(prefs.getBoolean("pref_hover_preview", true)) }
    var remoteNumberJump by remember { mutableStateOf(prefs.getBoolean("pref_remote_number_jump", true)) }
    var remoteWrap by remember { mutableStateOf(prefs.getBoolean("pref_remote_wrap", true)) }
    var aiConfig by remember { mutableStateOf(com.bulusky.tv.tv.ai.BuluskyAIConfig.load(context)) }
    var aiBusy by remember { mutableStateOf(false) }
    var aiPanelTitle by remember { mutableStateOf("") }
    var aiPanelText by remember { mutableStateOf<String?>(null) }
    var mountManagerRequested by remember { mutableStateOf(false) }
    var libraryBackTick by remember { mutableIntStateOf(0) }
    var settingsBackTick by remember { mutableIntStateOf(0) }
    var settingsSubPageOpen by remember { mutableStateOf(false) }
    var initialLoadDone by remember { mutableStateOf(false) }
    var focusedChannelIndex by remember { mutableIntStateOf(-1) }
    val uiModeNight = (LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    val effectiveGlass = when (glassMode) {
        "solid" -> false
        "system" -> uiModeNight
        else -> true
    }
    val glassSurfaceAlpha = if (effectiveGlass) {
        0.25f + (glassStrength.coerceIn(0, 100) / 100f) * 0.55f
    } else 0.96f

    var activePinPrompt by remember { mutableStateOf<ActivePinPrompt?>(null) }
    val unlockedGroups = remember { mutableStateListOf<String>() }

    val subscriptions = remember { mutableStateListOf<TvSubscriptionItem>() }
    val allChannels = remember { mutableStateListOf<TvChannelItem>() }
    val favoriteIds = remember { mutableStateListOf<String>() }
    val watchHistory = remember { mutableStateListOf<String>() }
    val searchHistory = remember { mutableStateListOf<String>() }
    // 历史明细/影视收藏/挂载条目缓存（搜索搜挂载、收藏页继续观看+喜欢影片）
    val historyEntries = remember { mutableStateListOf<TvHistoryEntry>() }
    val filmFavorites = remember { mutableStateListOf<TvMediaItem>() }
    var libraryItemsCache by remember { mutableStateOf<List<TvMediaItem>>(emptyList()) }
    var libraryScanning by remember { mutableStateOf(false) }
    var searchSort by remember { mutableStateOf("最新更新") }
    var libraryDetailItem by remember { mutableStateOf<TvMediaItem?>(null) }
    var libraryEpisodeItem by remember { mutableStateOf<TvMediaItem?>(null) }
    // 直接点播（影视库/搜索/收藏/历史）守卫：直播自动起播不得覆盖正在播的影片。
    var directPlaybackUrl by remember { mutableStateOf<String?>(null) }
    var pendingResumeMs by remember { mutableLongStateOf(0L) }
    var pendingResumeUrl by remember { mutableStateOf<String?>(null) }
    val mainScope = rememberCoroutineScope()
    val browseScrollState = rememberScrollState()
    // 焦点记忆（主屏）：频道卡/影片卡最后聚焦项，菜单/详情关闭后还原。
    var lastFocusedChannelId by remember { mutableStateOf<String?>(null) }
    var lastFocusedFilmId by remember { mutableStateOf<String?>(null) }
    val channelCardFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val filmCardFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    var mainOverlayWasOpen by remember { mutableStateOf(false) }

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

    // 国家/语言二级钻取（v16 组D）：只从真实频道名/分组关键词归类，
    // 选项只列实际命中的，不打包/不编造 iptv-org 数据。
    val tvSubKeywords: Map<String, List<Pair<String, List<String>>>> = mapOf(
        "国家" to listOf(
            "中国大陆" to listOf("央视", "卫视", "cctv", "中国", "china"),
            "香港" to listOf("香港", "hong kong"),
            "台湾" to listOf("台湾", "taiwan"),
            "澳门" to listOf("澳门", "macau", "macao"),
            "美国" to listOf("美国", "usa", "america"),
            "英国" to listOf("英国", "britain", "bbc"),
            "日本" to listOf("日本", "japan", "nhk"),
            "韩国" to listOf("韩国", "korea", "kbs", "mbc", "sbs"),
            "法国" to listOf("法国", "france"),
            "德国" to listOf("德国", "germany", "deutsch"),
            "印度" to listOf("印度", "india"),
            "阿拉伯" to listOf("阿拉伯", "arabic", "阿语", "al jazeera")
        ),
        "语言" to listOf(
            "中文" to listOf("中文", "国语", "普通话", "华语"),
            "粤语" to listOf("粤语", "广东话", "cantonese"),
            "英语" to listOf("english", "英语", "英文"),
            "法语" to listOf("法语", "french"),
            "阿拉伯语" to listOf("阿拉伯语", "阿语", "arabic"),
            "俄语" to listOf("俄语", "russian"),
            "日语" to listOf("日语", "japanese"),
            "韩语" to listOf("韩语", "korean"),
            "西班牙语" to listOf("西班牙语", "spanish"),
            "维语" to listOf("维语", "uyghur"),
            "藏语" to listOf("藏语", "tibetan"),
            "蒙语" to listOf("蒙语", "mongolian"),
            "闽南语" to listOf("闽南", "minnan"),
            "客家话" to listOf("客家", "hakka")
        )
    )
    fun matchesTvSubFilter(category: String, sub: String, ch: TvChannelItem): Boolean {
        val keywords = tvSubKeywords[category]?.firstOrNull { it.first == sub }?.second ?: return false
        val text = (ch.group + " " + ch.name).lowercase()
        return keywords.any { text.contains(it) }
    }
    val tvSubOptions = remember(selectedCategory, allChannels.toList()) {
        val table = tvSubKeywords[selectedCategory].orEmpty()
        table.filter { (_, keywords) ->
            allChannels.any { ch ->
                val text = (ch.group + " " + ch.name).lowercase()
                keywords.any { text.contains(it) }
            }
        }.map { it.first }
    }

    // remember 键含内容指纹（频道/收藏/自定义分组列表本身，data class 等值比较），
    // 静默刷新同数内容变化、收藏/受保护同数变化都会重算，不再显示陈旧列表。
    val displayedChannels = remember(
        activeTab, selectedCategory, selectedSubCategory, searchQuery, allChannels.toList(),
        favoriteIds.toList(), pinLockEnabled, securitySessionUnlocked,
        customLockedGroups, deadRouteTick, mergeChannels
    ) {
        fun isAllowed(ch: TvChannelItem): Boolean {
            val protectedCh = TvPinLockManager.isChannelProtected(context, ch.name, ch.group)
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
            else -> when {
                selectedCategory == "全部" -> allChannels.filter { isAllowed(it) }
                // 二级钻取命中的频道即使一级关键词未命中也纳入（真实名/分组归类）
                selectedSubCategory.isNotBlank() -> allChannels.filter {
                    isAllowed(it) && matchesTvSubFilter(selectedCategory, selectedSubCategory, it)
                }
                else -> allChannels.filter { isAllowed(it) && fixedCategoryOf(it).contains(selectedCategory) }
            }
        }.let { list ->
            if (!mergeChannels) list else {
                // 同名/tvg-id 合并为一行（其余线路走备用线路切换），保留首条
                val seen = HashSet<String>()
                list.filter { ch ->
                    val key = ch.tvgId.ifBlank { ch.name }.lowercase()
                    seen.add(key)
                }
            }
        }
    }

    val activeChannel = displayedChannels.getOrNull(currentChannelIndex) ?: displayedChannels.firstOrNull()

    // 首帧容错：长驻回调（播放监听/遥控步进/媒体键/同步）一律读 rememberUpdatedState 的
    // 最新值，禁止捕获首帧空列表/null —— 否则自动换线、死线路记录、左右切台全部失效。
    val latestDisplayedChannels by rememberUpdatedState(displayedChannels)
    val latestActiveChannel by rememberUpdatedState(activeChannel)
    val latestActiveStreamUrl by rememberUpdatedState(activeStreamUrl)
    val latestCurrentChannelIndex by rememberUpdatedState(currentChannelIndex)
    val latestAutoFailover by rememberUpdatedState(autoFailover)
    val latestAutoPlayNext by rememberUpdatedState(autoPlayNext)
    val latestActiveTab by rememberUpdatedState(activeTab)
    val latestShowQrSplitScreen by rememberUpdatedState(showQrSplitScreen)
    val latestShowMediaLibrary by rememberUpdatedState(showMediaLibrary)
    val latestShowAdvancedDiagnostics by rememberUpdatedState(showAdvancedDiagnostics)
    val latestActivePinPrompt by rememberUpdatedState(activePinPrompt)
    val latestShowChannelMenu by rememberUpdatedState(showChannelMenu)
    val latestRemoteWrap by rememberUpdatedState(remoteWrap)
    val latestRemoteNumberJump by rememberUpdatedState(remoteNumberJump)
    val latestIsFullscreenPreview by rememberUpdatedState(isFullscreenPreview)
    val latestDigitBuffer by rememberUpdatedState(digitBuffer)
    val latestAiPanelText by rememberUpdatedState(aiPanelText)
    val latestShowOverlayBar by rememberUpdatedState(showOverlayBar)
    val latestSettingsSubPageOpen by rememberUpdatedState(settingsSubPageOpen)
    val latestLibraryDetailItem by rememberUpdatedState(libraryDetailItem)
    val latestLibraryEpisodeItem by rememberUpdatedState(libraryEpisodeItem)
    val latestDirectPlaybackUrl by rememberUpdatedState(directPlaybackUrl)
    val latestFocusedChannelIndex by rememberUpdatedState(focusedChannelIndex)
    val latestLastFocusedFilmId by rememberUpdatedState(lastFocusedFilmId)
    val latestLibraryItemsCache by rememberUpdatedState(libraryItemsCache)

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

    // 每频道 EPG 当前/下一档 + 进度（真实 XMLTV 数据；无数据返回空/null 不造假）
    fun epgTextFor(ch: TvChannelItem): String {
        if (epgProgramCount <= 0) return ""
        val progs = epgEngine.lookup(ch.tvgId.ifBlank { null }, ch.name)
        if (progs.isEmpty()) return ""
        val nowMs = System.currentTimeMillis()
        val current = progs.firstOrNull { prog ->
            val s = parseXmltvEpochMs(prog.start)
            val e = parseXmltvEpochMs(prog.stop)
            s != null && e != null && nowMs in s..e
        }
        val next = progs.firstOrNull { prog ->
            val s = parseXmltvEpochMs(prog.start)
            s != null && s > nowMs
        }
        return when {
            current != null && next != null -> "正在播：${current.title} · 下一档：${next.title}"
            current != null -> "正在播：${current.title}"
            next != null -> "即将播出：${next.title}"
            else -> ""
        }
    }
    fun epgProgressFor(ch: TvChannelItem): Float? {
        if (epgProgramCount <= 0) return null
        val nowMs = System.currentTimeMillis()
        for (prog in epgEngine.lookup(ch.tvgId.ifBlank { null }, ch.name)) {
            val s = parseXmltvEpochMs(prog.start) ?: continue
            val e = parseXmltvEpochMs(prog.stop) ?: continue
            if (nowMs in s until e && e > s) {
                return ((nowMs - s).toFloat() / (e - s).toFloat()).coerceIn(0f, 1f)
            }
        }
        return null
    }

    LaunchedEffect(activeChannel?.id, activeStreamUrl, autoSkipIntroOutro, autoPlayNext) {
        playerAdapter.setOnAutoSkipNext {
            val channels = latestDisplayedChannels
            if (latestAutoPlayNext && channels.size > 1) {
                currentChannelIndex = (latestCurrentChannelIndex + 1) % channels.size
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
        // 订阅 URL 加密落盘（含备份）；加密失败保留旧密文不写明文并提示。
        val prevEnc = prefs.getString("subscriptions_json_enc", null)
        val enc = TvCrypto.encrypt(arr.toString())
        if (enc.isEmpty()) {
            statusNotice = "订阅保存失败：加密不可用，已保留原有订阅"
            return
        }
        val editor = prefs.edit()
        if (!prevEnc.isNullOrBlank()) editor.putString("subscriptions_json_backup_enc", prevEnc)
        editor.putString("subscriptions_json_enc", enc)
            .remove("subscriptions_json")
            .remove("subscriptions_json_backup")
            .apply()
    }

    fun persistFavorites() {
        prefs.edit().putStringSet("favorite_ids", favoriteIds.toSet()).apply()
    }

    fun persistStringList(key: String, list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        putEncryptedPref(key, arr.toString())
    }

    fun persistHistoryDetail() {
        val arr = JSONArray()
        historyEntries.forEach { e ->
            arr.put(
                JSONObject()
                    .put("title", e.title).put("url", e.url).put("kind", e.kind)
                    .put("ts", e.ts).put("posterUrl", e.posterUrl)
                    .put("refId", e.refId).put("positionMs", e.positionMs)
                    .put("durationMs", e.durationMs)
            )
        }
        putEncryptedPref("watch_history_detail_json", arr.toString())
        // 旧格式继续同步：旧版本与既有同步链路仍能读 name|url 表。
        watchHistory.clear()
        historyEntries.forEach { watchHistory.add("${it.title}|${it.url}") }
        persistStringList("watch_history_json", watchHistory)
    }

    fun upsertHistory(entry: TvHistoryEntry) {
        val existing = historyEntries.firstOrNull {
            it.url == entry.url && it.kind == entry.kind
        }
        historyEntries.removeAll { it.url == entry.url && it.kind == entry.kind }
        historyEntries.add(
            0,
            if (entry.positionMs == 0L && existing != null) {
                entry.copy(
                    positionMs = existing.positionMs,
                    durationMs = existing.durationMs
                )
            } else entry
        )
        while (historyEntries.size > 50) {
            historyEntries.removeAt(historyEntries.lastIndex)
        }
        persistHistoryDetail()
    }

    fun recordWatchHistory(channel: TvChannelItem) {
        if (TvPinLockManager.isChannelProtected(context, channel.name, channel.group)) return
        upsertHistory(
            TvHistoryEntry(
                title = channel.name, url = channel.url, kind = "live",
                ts = System.currentTimeMillis(), posterUrl = channel.logoUrl,
                refId = channel.id
            )
        )
    }

    fun recordLibraryHistory(
        item: TvMediaItem, episodeTitle: String?, url: String, resumeMs: Long
    ) {
        // 受保护影片不进历史（与直播隔离同一口径，锁定时历史页也不暴露）。
        if (TvPinLockManager.isTitleProtected(
                context, item.title, item.category, item.genre, item.subText
            )
        ) return
        upsertHistory(
            TvHistoryEntry(
                title = if (episodeTitle.isNullOrBlank()) item.title
                    else "${item.title} · $episodeTitle",
                url = url, kind = "library", ts = System.currentTimeMillis(),
                posterUrl = item.posterUrl, refId = item.id,
                positionMs = resumeMs
            )
        )
    }

    fun updateLibraryPosition(url: String, positionMs: Long, durationMs: Long) {
        val idx = historyEntries.indexOfFirst { it.url == url && it.kind == "library" }
        if (idx < 0 || positionMs <= 0L) return
        val cur = historyEntries[idx]
        if (kotlin.math.abs(cur.positionMs - positionMs) <= 4_000L) return
        historyEntries[idx] = cur.copy(
            positionMs = positionMs,
            durationMs = durationMs.takeIf { it > 0L } ?: cur.durationMs
        )
        persistHistoryDetail()
    }

    fun resumeMsForUrl(url: String): Long {
        val entry = historyEntries.firstOrNull {
            it.url == url && it.kind == "library"
        } ?: return 0L
        // 已接近片尾视为看完，从头播，不续到片尾。
        if (entry.durationMs > 0L && entry.positionMs > entry.durationMs - 10_000L) {
            return 0L
        }
        return entry.positionMs.coerceAtLeast(0L)
    }

    // 影视收藏持久化：加密落盘；不存 headers（鉴权头不落盘），
    // 播放时按 id 从挂载扫描缓存补回真实 headers/选集。
    fun persistFilmFavorites() {
        val arr = JSONArray()
        filmFavorites.forEach { item ->
            val eps = JSONArray()
            item.episodes.forEach { (t, u) ->
                eps.put(JSONObject().put("title", t).put("url", u))
            }
            arr.put(
                JSONObject()
                    .put("id", item.id).put("title", item.title)
                    .put("category", item.category).put("genre", item.genre)
                    .put("region", item.region).put("year", item.year)
                    .put("rating", item.rating).put("subText", item.subText)
                    .put("posterUrl", item.posterUrl).put("playUrl", item.playUrl)
                    .put("updatedAt", item.updatedAt).put("episodes", eps)
            )
        }
        putEncryptedPref("film_favorites_json", arr.toString())
    }

    fun toggleFilmFavorite(item: TvMediaItem) {
        if (filmFavorites.any { it.id == item.id }) {
            filmFavorites.removeAll { it.id == item.id }
        } else {
            filmFavorites.add(0, item.copy(headers = emptyMap()))
        }
        persistFilmFavorites()
    }

    fun rehydratedFilm(item: TvMediaItem): TvMediaItem =
        libraryItemsCache.firstOrNull { it.id == item.id } ?: item

    fun loadHistoryAndFilmFavorites() {
        val detailRaw = getEncryptedPref("watch_history_detail_json")
        if (!detailRaw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(detailRaw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val url = o.optString("url")
                    if (url.isBlank()) continue
                    historyEntries.add(
                        TvHistoryEntry(
                            title = o.optString("title"), url = url,
                            kind = o.optString("kind", "live"),
                            ts = o.optLong("ts"), posterUrl = o.optString("posterUrl"),
                            refId = o.optString("refId"),
                            positionMs = o.optLong("positionMs"),
                            durationMs = o.optLong("durationMs")
                        )
                    )
                }
            }
        }
        if (historyEntries.isEmpty()) {
            // 旧格式迁移：watch_history_json 的 name|url + 同步明细的 positionMs 合并，
            // 不丢既有历史；迁移后 persistHistoryDetail 双写新旧格式。
            val syncPositions = mutableMapOf<String, Long>()
            getEncryptedPref("sync_history_json")?.let { raw ->
                runCatching {
                    val arr = JSONArray(raw)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val u = o.optString("url")
                        if (u.isNotBlank()) syncPositions[u] = o.optLong("positionMs")
                    }
                }
            }
            watchHistory.forEach { entry ->
                val title = entry.substringBefore("|")
                val url = entry.substringAfter("|", "")
                if (url.isNotBlank()) {
                    val pos = syncPositions[url] ?: 0L
                    historyEntries.add(
                        TvHistoryEntry(
                            title = title, url = url,
                            kind = if (pos > 0L) "library" else "live",
                            ts = 0L, positionMs = pos
                        )
                    )
                }
            }
            if (historyEntries.isNotEmpty()) persistHistoryDetail()
        } else {
            watchHistory.clear()
            historyEntries.forEach { watchHistory.add("${it.title}|${it.url}") }
        }
        getEncryptedPref("film_favorites_json")?.let { raw ->
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val eps = mutableListOf<Pair<String, String>>()
                    val epsArr = o.optJSONArray("episodes")
                    if (epsArr != null) {
                        for (j in 0 until epsArr.length()) {
                            val eo = epsArr.optJSONObject(j) ?: continue
                            eps.add(eo.optString("title") to eo.optString("url"))
                        }
                    }
                    filmFavorites.add(
                        TvMediaItem(
                            id = o.optString("id"), title = o.optString("title"),
                            category = o.optString("category"),
                            genre = o.optString("genre"),
                            region = o.optString("region"),
                            year = o.optString("year"),
                            rating = o.optString("rating"),
                            subText = o.optString("subText"),
                            posterUrl = o.optString("posterUrl"),
                            playUrl = o.optString("playUrl"),
                            updatedAt = o.optLong("updatedAt"),
                            episodes = eps
                        )
                    )
                }
            }
        }
    }

    fun playStreamDirect(url: String, channelName: String, groupName: String = "直播", tvgId: String = "", headers: Map<String, String> = emptyMap()) {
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
                    tvgId = tvgId.ifBlank { null },
                    httpHeaders = headers
                )
            )
            statusNotice = "正在播放：$channelName"
        }.onFailure { err ->
            statusNotice = "播放启动失败，请稍后重试"
        }
    }
    /**
     * 主屏挂载扫描（搜索搜挂载/收藏补 headers）：与影视库同一套扫描器与 id 口径，
     * 结果进 libraryItemsCache；影视库页扫描也会经 onItemsChanged 回填同一缓存。
     */
    fun ensureLibraryScan() {
        if (libraryScanning || libraryItemsCache.isNotEmpty()) return
        val mounts = TvMountStore.load(context)
        val enabled = mounts.filter { it.enabled }
        if (enabled.isEmpty()) return
        libraryScanning = true
        mainScope.launch {
            val collected = mutableListOf<TvMediaItem>()
            var currentMounts = mounts
            for (mount in enabled) {
                when (mount.type) {
                    TvMountType.WEBDAV -> {
                        val (scanned, _) = TvWebDavScanner.scanRecursive(
                            mount.toWebDavConfig(), maxDepth = 6, maxVideos = 2000
                        )
                        collected.addAll(
                            scanned.map { it.copy(id = "mount:${mount.id}:${it.id}") }
                        )
                    }
                    TvMountType.EMBY, TvMountType.JELLYFIN -> {
                        var active = mount
                        if (active.token.isBlank() || active.userId.isBlank()) {
                            val (loggedIn, _) = TvMediaServerClient.login(active)
                            if (loggedIn == null) continue
                            active = loggedIn
                            currentMounts = currentMounts.map {
                                if (it.id == active.id) active else it
                            }
                            TvMountStore.save(context, currentMounts)
                        }
                        val (fetched, _) = TvMediaServerClient.fetchLibrary(active)
                        collected.addAll(fetched)
                    }
                    TvMountType.LOCAL -> collected.addAll(scanLocalTree(context, mount))
                }
            }
            if (collected.isNotEmpty()) libraryItemsCache = collected
            libraryScanning = false
        }
    }

    /** 点播统一入口：记历史、设直播放守卫、续播 seek 排队、真切流。 */
    fun playLibraryItem(
        item: TvMediaItem, episodeTitle: String?, url: String,
        resumeMs: Long, fullscreen: Boolean
    ) {
        if (url.isBlank()) return
        val full = rehydratedFilm(item)
        recordLibraryHistory(full, episodeTitle, url, resumeMs)
        directPlaybackUrl = url
        pendingResumeMs = resumeMs
        pendingResumeUrl = url
        if (fullscreen) {
            isFullscreenPreview = true
            showOverlayBar = true
            touchChrome()
        }
        playStreamDirect(
            url,
            if (episodeTitle.isNullOrBlank()) full.title
                else "${full.title} · $episodeTitle",
            "影视库", headers = full.headers
        )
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
        var pendingLogo = ""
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
                val logoMatch = Regex("""tvg-logo=["']([^"']+)["']""").find(line)
                pendingGroup = grpMatch?.groupValues?.getOrNull(1)?.trim().orEmpty().ifEmpty { "默认分组" }
                pendingTvgId = idMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
                pendingLogo = logoMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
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
                                logoUrl = pendingLogo,
                                headers = pendingHeaders.toMap()
                            )
                        )
                    }
                    pendingName = ""
                    pendingGroup = "默认分组"
                    pendingTvgId = ""
                    pendingLogo = ""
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
            list.filter { !TvPinLockManager.isChannelProtected(context, it.name, it.group) }.forEach { ch ->
                arr.put(
                    JSONObject()
                        .put("id", ch.id)
                        .put("name", ch.name)
                        .put("group", ch.group)
                        .put("url", ch.url)
                        .put("tvgId", ch.tvgId)
                        .put("logoUrl", ch.logoUrl)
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
                            logoUrl = obj.optString("logoUrl", ""),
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
                // 订阅刷新重建聚合器：旧失败标记/已删线路不残留（v16 B6）。
                failoverAggregator.reset()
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
                // 同步收藏按 URL 对齐到新加载的频道 id（同步时频道可能尚未加载）
                runCatching {
                    val favArr = JSONArray(getEncryptedPref("sync_favorites_json") ?: "[]")
                    var favChanged = false
                    for (i in 0 until favArr.length()) {
                        val favUrl = favArr.optJSONObject(i)?.optString("url", "") ?: continue
                        collected.firstOrNull { it.url == favUrl }?.let { ch ->
                            if (!favoriteIds.contains(ch.id)) {
                                favoriteIds.add(ch.id); favChanged = true
                            }
                        }
                    }
                    if (favChanged) persistFavorites()
                }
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
                subLastUpdateTs = System.currentTimeMillis()
                prefs.edit().putLong("pref_sub_last_update_ts", subLastUpdateTs).apply()
                statusNotice = if (silent) "已静默更新 ${collected.size} 个频道" else "已加载 ${collected.size} 个频道"
                if (!foundEpg.isNullOrBlank() && foundEpg != epgUrl) {
                    epgUrl = foundEpg!!
                    putEncryptedPref("pref_epg_url", epgUrl)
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
        // 扫码推送的订阅已落入订阅表（加密），清掉旧 prefs 明文 latest_url 副本。
        context.getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
            .edit().remove("latest_url").remove("latest_name").remove("latest_time").apply()
        prefs.edit().putBoolean("default_sub_seeded_v1", true).apply()
        activeTab = TvTopTab.LIVE
        selectedCategory = "全部"
        showQrSplitScreen = false
        reloadAllSubscriptions()
    }


    /** AI 真调用：后台线程发请求，结果/错误显示在面板；Key 只在引擎内使用，不进提示词不回显。 */
    fun runAi(title: String, prompt: String) {
        if (aiBusy) return
        aiBusy = true
        aiPanelTitle = title
        aiPanelText = "正在请求 ${aiConfig.preset}（${aiConfig.model}）…"
        Thread({
            val result = com.bulusky.tv.tv.ai.BuluskyAdvancedAIClient.chatResult(context, prompt)
            uiHandler.post {
                aiBusy = false
                aiPanelText = result.text ?: result.error ?: "AI 请求失败，请稍后重试"
            }
        }, "BuluskyAiChat").start()
    }

    fun runAiFindTitle() {
        val query = searchQuery.trim()
        val historyTitles = watchHistory.take(10).map { it.substringBefore("|") }
            .filter { it.isNotBlank() }
        val prompt = buildString {
            append("你是 Bulusky 影音助手。")
            if (query.isNotBlank()) {
                append("用户想找：$query。请给出片名/频道方向、类型、年份与观看建议，不要编造播放链接。")
            } else {
                append("用户未输入关键词。请结合其观看历史推荐值得看的影视/频道方向，不要编造播放链接。")
            }
            activeChannel?.let { append("当前频道：${it.name}（${it.group}）。") }
            if (historyTitles.isNotEmpty()) append("观看历史：${historyTitles.joinToString("、")}。")
        }
        runAi("AI 找片", prompt)
    }

    fun runAiDiagnostics() {
        val prompt = "你是 Bulusky 播放诊断助手。根据以下信息给出可能原因与排查步骤，简短分条：" +
            "设备 ${deviceInfo.model}，系统 ${deviceInfo.osVersion}，应用 v$appVersion，" +
            "解码上限 ${capability.maxWidth}x${capability.maxHeight}，" +
            "HDR ${capability.supportedHdrTypes.joinToString { it.name }.ifEmpty { "SDR" }}，" +
            "解码模式 $decodeMode，EPG $epgProgramCount 条，当前状态：${statusNotice ?: "暂无"}，" +
            "当前频道：${activeChannel?.name ?: "无"}。"
        runAi("AI 播放诊断", prompt)
    }

    /**
     * 全量同步应用（协议与手机端约定）：入参为 POST /sync 的 JSON
     * {v:1,deviceId,deviceName,confirm:true,payloadEnc:Base64}，payloadEnc 为
     * AES-256-GCM（IV 12 字节前置），密钥 = SHA-256(pairingCode + token)。
     * token/pairingCode 候选依次取：JSON 字段（服务端可注入）、二维码 URL 查询参数、
     * 当前配对码；GCM 标签校验通过才应用，任一候选解密失败不落任何数据。
     * 合并去重：只新增本地没有的订阅/挂载/历史/收藏，不删除、不覆盖本地已有项；
     * 挂载密码经 TvMountStore 加密存储；设置只接受白名单键，不接受 Key/密码类字段。
     */
    fun applySyncPayload(encryptedJson: String): Boolean {
        val root = runCatching { JSONObject(encryptedJson) }.getOrNull()
        if (root == null || root.optInt("v", 0) != 1 || !root.optBoolean("confirm", false)) {
            statusNotice = "同步数据无效，已忽略"
            return false
        }
        val payloadEnc = root.optString("payloadEnc", "")
        if (payloadEnc.isBlank()) {
            statusNotice = "同步数据缺少加密载荷，已忽略"
            return false
        }
        fun queryParam(url: String, key: String): String =
            Regex("[?&]$key=([^&]+)").find(url)?.groupValues?.getOrNull(1)
                ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                .orEmpty()
        val tokenCandidates = listOf(
            root.optString("token", ""),
            queryParam(qrAccessUrl, "token")
        ).filter { it.isNotBlank() }.distinct()
        val codeCandidates = listOf(
            root.optString("pairingCode", ""),
            root.optString("code", ""),
            queryParam(qrAccessUrl, "pairingCode"),
            queryParam(qrAccessUrl, "code"),
            pairingCodeProvider().first
        ).filter { it.isNotBlank() }.distinct()
        val cipherBytes = runCatching {
            android.util.Base64.decode(payloadEnc, android.util.Base64.DEFAULT)
        }.getOrNull() ?: runCatching {
            android.util.Base64.decode(payloadEnc, android.util.Base64.URL_SAFE)
        }.getOrNull()
        if (cipherBytes == null || cipherBytes.size <= 12) {
            statusNotice = "同步数据损坏，已忽略"
            return false
        }
        var plainJson: String? = null
        outer@ for (code in codeCandidates) {
            for (token in tokenCandidates) {
                plainJson = runCatching {
                    val keyBytes = java.security.MessageDigest.getInstance("SHA-256")
                        .digest((code + token).toByteArray(Charsets.UTF_8))
                    val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(
                        javax.crypto.Cipher.DECRYPT_MODE,
                        javax.crypto.spec.SecretKeySpec(keyBytes, "AES"),
                        javax.crypto.spec.GCMParameterSpec(128, cipherBytes.copyOfRange(0, 12))
                    )
                    String(
                        cipher.doFinal(cipherBytes.copyOfRange(12, cipherBytes.size)),
                        Charsets.UTF_8
                    )
                }.getOrNull()
                if (plainJson != null) break@outer
            }
        }
        val payload = plainJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (payload == null) {
            statusNotice = "同步解密失败：配对信息不匹配，请重新扫码"
            return false
        }

        var addedSubs = 0
        val incomingSubs = payload.optJSONArray("subscriptions")
        if (incomingSubs != null) {
            for (i in 0 until incomingSubs.length()) {
                val o = incomingSubs.optJSONObject(i) ?: continue
                val url = o.optString("url", "").trim()
                if (url.isBlank()) continue
                if (subscriptions.any { it.url.equals(url, ignoreCase = true) }) continue
                subscriptions.add(
                    TvSubscriptionItem(
                        id = UUID.randomUUID().toString().take(8),
                        name = o.optString("name", "同步订阅").ifBlank { "同步订阅" },
                        url = url,
                        enabled = o.optBoolean("enabled", true),
                        isVod = o.optString("name", "").contains("点播") ||
                            url.contains("vod", ignoreCase = true)
                    )
                )
                addedSubs++
            }
            if (addedSubs > 0) persistSubscriptions()
        }

        var addedMounts = 0
        val incomingMounts = payload.optJSONArray("mounts")
        if (incomingMounts != null && incomingMounts.length() > 0) {
            val existing = TvMountStore.load(context).toMutableList()
            for (i in 0 until incomingMounts.length()) {
                val o = incomingMounts.optJSONObject(i) ?: continue
                val type = when (o.optString("type", "").lowercase()) {
                    "emby" -> TvMountType.EMBY
                    "jellyfin" -> TvMountType.JELLYFIN
                    "local" -> TvMountType.LOCAL
                    else -> TvMountType.WEBDAV
                }
                var address = o.optString("address", "").trim().trimEnd('/')
                if (address.isBlank()) continue
                val port = o.optInt("port", 0)
                val hasScheme = address.startsWith("http://", true) ||
                    address.startsWith("https://", true)
                if (!hasScheme && type != TvMountType.LOCAL) address = "http://$address"
                val hostPart = address.substringAfter("://").substringBefore("/")
                if (port in 1..65535 && !hostPart.contains(":")) {
                    address = address.replace(hostPart, "$hostPart:$port")
                }
                val path = o.optString("path", "").trim()
                    .ifBlank { if (type == TvMountType.WEBDAV) "/dav" else "" }
                val username = o.optString("username", "")
                val duplicate = existing.any {
                    it.type == type &&
                        it.serverUrl.equals(address, ignoreCase = true) &&
                        it.path == path && it.username == username
                }
                if (duplicate) continue
                existing.add(
                    TvMount(
                        type = type,
                        name = o.optString("name", ""),
                        serverUrl = address,
                        path = path,
                        username = username,
                        password = o.optString("password", ""),
                        enabled = o.optBoolean("enabled", true)
                    )
                )
                addedMounts++
            }
            if (addedMounts > 0) TvMountStore.save(context, existing)
        }

        var addedHistory = 0
        val incomingHistory = payload.optJSONArray("history")
        if (incomingHistory != null && incomingHistory.length() > 0) {
            val detail = runCatching {
                JSONArray(getEncryptedPref("sync_history_json") ?: "[]")
            }.getOrDefault(JSONArray())
            val knownUrls = mutableSetOf<String>()
            for (i in 0 until detail.length()) {
                detail.optJSONObject(i)?.optString("url", "")?.let { knownUrls.add(it) }
            }
            val sorted = (0 until incomingHistory.length())
                .mapNotNull { incomingHistory.optJSONObject(it) }
                .sortedByDescending { it.optLong("updatedAt", 0L) }
            for (o in sorted) {
                val title = o.optString("title", "").trim()
                val url = o.optString("url", "").trim()
                if (title.isBlank() || url.isBlank()) continue
                val entry = "$title|$url"
                if (!watchHistory.contains(entry)) {
                    watchHistory.add(0, entry)
                    addedHistory++
                }
                if (knownUrls.add(url)) {
                    detail.put(
                        JSONObject().put("title", title).put("url", url)
                            .put("positionMs", o.optLong("positionMs", 0L))
                            .put("updatedAt", o.optLong("updatedAt", 0L))
                    )
                }
            }
            while (watchHistory.size > 50) watchHistory.removeAt(watchHistory.lastIndex)
            persistStringList("watch_history_json", watchHistory)
            putEncryptedPref("sync_history_json", detail.toString())
            // 同步历史同步进明细表（含 positionMs 续播），收藏页继续观看可见。
            sorted.forEach { o ->
                val t = o.optString("title", "")
                val u = o.optString("url", "")
                if (t.isNotBlank() && u.isNotBlank() &&
                    historyEntries.none { it.url == u }
                ) {
                    val pos = o.optLong("positionMs", 0L)
                    historyEntries.add(
                        TvHistoryEntry(
                            title = t, url = u,
                            kind = if (pos > 0L) "library" else "live",
                            ts = o.optLong("updatedAt", 0L)
                                .takeIf { it > 0L } ?: System.currentTimeMillis(),
                            positionMs = pos
                        )
                    )
                }
            }
            val sortedEntries = historyEntries.sortedByDescending { it.ts }.take(50)
            historyEntries.clear()
            historyEntries.addAll(sortedEntries)
            persistHistoryDetail()
        }

        var addedFavorites = 0
        val incomingFavorites = payload.optJSONArray("favorites")
        if (incomingFavorites != null && incomingFavorites.length() > 0) {
            val stored = runCatching {
                JSONArray(getEncryptedPref("sync_favorites_json") ?: "[]")
            }.getOrDefault(JSONArray())
            val knownUrls = mutableSetOf<String>()
            for (i in 0 until stored.length()) {
                stored.optJSONObject(i)?.optString("url", "")?.let { knownUrls.add(it) }
            }
            for (i in 0 until incomingFavorites.length()) {
                val o = incomingFavorites.optJSONObject(i) ?: continue
                val title = o.optString("title", "").trim()
                val url = o.optString("url", "").trim()
                if (url.isBlank()) continue
                if (knownUrls.add(url)) {
                    stored.put(JSONObject().put("title", title).put("url", url))
                    addedFavorites++
                }
                allChannels.firstOrNull { it.url == url }?.let { ch ->
                    if (!favoriteIds.contains(ch.id)) favoriteIds.add(ch.id)
                }
            }
            putEncryptedPref("sync_favorites_json", stored.toString())
            persistFavorites()
        }

        // 手机端收藏形状 {live:[tvgId/归一台名键], library:[影视条目id]}：
        // 直播键按 tvgId/台名匹配本机频道；影视 id 只在扫描缓存能对上真实条目时
        // 才加入影视收藏（对不上不造假条目，计数只算真加入的）。
        payload.optJSONObject("favorites")?.let { favObj ->
            fun normKey(raw: String): String =
                raw.trim().lowercase().filter { it.isLetterOrDigit() }
            val liveKeys = favObj.optJSONArray("live")
            if (liveKeys != null) {
                val wanted = mutableSetOf<String>()
                for (i in 0 until liveKeys.length()) {
                    liveKeys.optString(i).takeIf { it.isNotBlank() }?.let { wanted.add(normKey(it)) }
                }
                allChannels.forEach { ch ->
                    if ((normKey(ch.tvgId) in wanted || normKey(ch.name) in wanted) &&
                        !favoriteIds.contains(ch.id)
                    ) {
                        favoriteIds.add(ch.id)
                        addedFavorites++
                    }
                }
                if (addedFavorites > 0) persistFavorites()
            }
            val libIds = favObj.optJSONArray("library")
            if (libIds != null) {
                var addedFilms = 0
                for (i in 0 until libIds.length()) {
                    val id = libIds.optString(i)
                    if (id.isBlank() || filmFavorites.any { it.id == id }) continue
                    libraryItemsCache.firstOrNull { it.id == id }?.let { item ->
                        filmFavorites.add(0, item.copy(headers = emptyMap()))
                        addedFilms++
                    }
                }
                if (addedFilms > 0) {
                    persistFilmFavorites()
                    addedFavorites += addedFilms
                }
            }
        }

        payload.optJSONObject("settings")?.let { s ->
            fun boolOf(vararg keys: String): Boolean? =
                keys.firstOrNull { s.has(it) }?.let { s.optBoolean(it) }
            fun intOf(vararg keys: String): Int? =
                keys.firstOrNull { s.has(it) }?.let { s.optInt(it) }
            fun strOf(vararg keys: String): String? =
                keys.firstOrNull { s.has(it) }?.let { s.optString(it, "").ifBlank { null } }
            val editor = prefs.edit()
            boolOf("autoFailover", "auto_failover")?.let {
                autoFailover = it; editor.putBoolean("pref_auto_failover", it)
            }
            boolOf("mergeChannels", "merge_channels")?.let {
                mergeChannels = it; editor.putBoolean("pref_merge_channels", it)
            }
            boolOf("deadRoutePrune", "dead_route_prune")?.let {
                deadRoutePrune = it; editor.putBoolean("pref_dead_route_prune", it); deadRouteTick++
            }
            boolOf("hoverPreview", "hover_preview")?.let {
                hoverPreview = it; editor.putBoolean("pref_hover_preview", it)
            }
            boolOf("remoteNumberJump", "remote_number_jump")?.let {
                remoteNumberJump = it; editor.putBoolean("pref_remote_number_jump", it)
            }
            boolOf("remoteWrap", "remote_wrap")?.let {
                remoteWrap = it; editor.putBoolean("pref_remote_wrap", it)
            }
            boolOf("subAutoUpdate", "sub_auto_update")?.let {
                subAutoUpdate = it; editor.putBoolean("pref_sub_auto_update", it)
            }
            intOf("subIntervalHours", "sub_interval_hours")?.let {
                subIntervalHours = it.coerceIn(1, 24)
                editor.putInt("pref_sub_interval_hours", subIntervalHours)
            }
            strOf("glassMode", "glass_mode")?.let {
                if (it in listOf("glass", "solid", "system")) {
                    glassMode = it; editor.putString("pref_glass_mode", it)
                }
            }
            intOf("glassStrength", "glass_strength")?.let {
                glassStrength = it.coerceIn(0, 100)
                editor.putInt("pref_glass_strength", glassStrength)
            }
            strOf("epgUrl", "epg_url")?.let {
                epgUrl = it; putEncryptedPref("pref_epg_url", it)
            }
            strOf("decodeMode", "decode_mode")?.let {
                if (it in listOf("smart", "hardware", "software")) {
                    decodeMode = it
                    context.getSharedPreferences("bulusky_decode", Context.MODE_PRIVATE)
                        .edit().putString("pref_decode_mode", it).apply()
                }
            }
            editor.apply()
        }

        val deviceName = root.optString("deviceName", "").ifBlank { "手机" }
        statusNotice = "已同步 $deviceName：订阅 +$addedSubs、挂载 +$addedMounts、" +
            "历史 +$addedHistory、收藏 +$addedFavorites（本地已有内容保留）"
        showQrSplitScreen = false
        if (addedSubs > 0) reloadAllSubscriptions()
        return true
    }

    // 同步回调注册：经 rememberUpdatedState 转发，始终调用最新一帧的 applySyncPayload。
    val latestApplySyncPayload by rememberUpdatedState<(String) -> Boolean>({ applySyncPayload(it) })
    DisposableEffect(Unit) {
        registerSyncHandler { json -> latestApplySyncPayload(json) }
        // 注销时传 null：服务端据此回错误且不记可信，不再静默丢弃假报成功。
        onDispose { registerSyncHandler(null) }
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
        getEncryptedPref("watch_history_json")?.let { raw ->
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i)
                    if (v.isNotBlank()) watchHistory.add(v)
                }
            }
        }
        getEncryptedPref("search_history_json")?.let { raw ->
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i)
                    if (v.isNotBlank()) searchHistory.add(v)
                }
            }
        }
        loadHistoryAndFilmFavorites()
        getEncryptedPref("subscriptions_json")?.let { rawJson ->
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
        // 旧版明文 latest_url 一次性迁移：未消费的推送先入订阅表（加密），随后删明文键。
        val qrPrefs = context.getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
        val latestUrl = qrPrefs.getString("latest_url", null)
        val latestName = qrPrefs.getString("latest_name", "扫码推送源")
        val latestTime = qrPrefs.getLong("latest_time", 0L)
        val consumedTime = prefs.getLong("qr_consumed_time", 0L)
        qrPrefs.edit().remove("latest_url").remove("latest_name").remove("latest_time").apply()
        if (!latestUrl.isNullOrBlank() && latestTime > consumedTime && subscriptions.none { it.url == latestUrl }) {
            prefs.edit().putLong("qr_consumed_time", latestTime).apply()
            addOrPushSubscription(latestName ?: "扫码推送源", latestUrl, false)
        } else {
            if (subscriptions.isEmpty()) {
                // 纯播放器不内置内容；解析失败时尝试备份，绝不覆盖原数据
                val backup = getEncryptedPref("subscriptions_json_backup")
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
        initialLoadDone = true
    }

    // 无订阅、无挂载、无缓存频道的新设备：自动进入二维码同步页；有数据不打扰，
    // 用户返回后 initialLoadDone 不再变化，不会反复弹出。
    LaunchedEffect(initialLoadDone) {
        if (initialLoadDone && subscriptions.isEmpty() && allChannels.isEmpty() &&
            TvMountStore.load(context).isEmpty()
        ) {
            showQrSplitScreen = true
            statusNotice = "用手机 Bulusky 扫码，即可同步订阅、挂载与观看历史"
        }
    }

    LaunchedEffect(subscriptions.size, subAutoUpdate, subIntervalHours) {
        while (true) {
            delay(subIntervalHours.coerceIn(1, 24) * 60L * 60L * 1000L)
            if (subAutoUpdate && subscriptions.any { it.enabled }) {
                reloadAllSubscriptions(silent = true)
            }
        }
    }
    // 焦点停留预览：焦点停在频道卡 1.8 秒后才切换预览画面（悬停预览开关控制，
    // 设置可关）；浏览选台不再被 700ms 自动切台打断，影片点播/频道菜单期间不触发。
    LaunchedEffect(focusedChannelIndex, hoverPreview, activeTab) {
        if (hoverPreview && activeTab == TvTopTab.LIVE &&
            directPlaybackUrl == null && !showChannelMenu &&
            focusedChannelIndex in displayedChannels.indices &&
            focusedChannelIndex != currentChannelIndex
        ) {
            delay(1800L)
            if (focusedChannelIndex in displayedChannels.indices) {
                currentChannelIndex = focusedChannelIndex
            }
        }
    }

    // 起播：直播页签自动起播；收藏/搜索点播进全屏后同样真切流到所点频道（不看旧流）。
    LaunchedEffect(activeChannel?.id, activeChannel?.url, activeTab, isFullscreenPreview) {
        val ch = activeChannel ?: return@LaunchedEffect
        // 影片/历史直播放期间，直播自动起播不得覆盖（搜索/收藏进全屏同理）。
        if (directPlaybackUrl != null && activeStreamUrl == directPlaybackUrl) {
            return@LaunchedEffect
        }
        if (activeTab != TvTopTab.LIVE && !isFullscreenPreview) return@LaunchedEffect
        if (!TvPinLockManager.isChannelProtected(context, ch.name, ch.group)) {
            // 切到普通频道自动上锁并重新隐藏受保护内容。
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
                directPlaybackUrl = null
                currentChannelIndex = n - 1
                touchChrome()
            } else if (n != null) {
                statusNotice = "没有第 $n 台（共 ${displayedChannels.size} 台）"
            }
        }
    }

    // 续播 seek + 点播位置落盘：播放器时长就绪后 seek 到 positionMs，
    // 之后每 1.2 秒把真实位置写回历史（变化超 4 秒才落盘，见 updateLibraryPosition）。
    LaunchedEffect(directPlaybackUrl, activeStreamUrl) {
        val url = directPlaybackUrl ?: return@LaunchedEffect
        if (activeStreamUrl != url) return@LaunchedEffect
        if (pendingResumeUrl != null && pendingResumeUrl != url) return@LaunchedEffect
        var resumeTarget = pendingResumeMs
        while (true) {
            delay(500L)
            val exo = runCatching { playerAdapter.getOrCreatePlayer() }.getOrNull()
                ?: continue
            if (resumeTarget > 0L && exo.duration > 0L) {
                if (exo.duration > resumeTarget + 5_000L) {
                    runCatching { exo.seekTo(resumeTarget) }
                }
                resumeTarget = 0L
                pendingResumeMs = 0L
                pendingResumeUrl = null
            }
            if (exo.currentPosition > 0L) {
                updateLibraryPosition(url, exo.currentPosition, exo.duration)
            }
        }
    }

    // 进搜索/收藏页即扫挂载（缓存为空时），搜索结果与收藏 headers 才有真实数据。
    LaunchedEffect(activeTab) {
        if (activeTab == TvTopTab.SEARCH || activeTab == TvTopTab.FAVORITES) {
            ensureLibraryScan()
        }
    }

    // 主屏焦点记忆：频道菜单/AI 面板/影片详情关闭后，焦点还原到打开前的卡片，
    // 卡已不在组合时回退顶栏直播页签，焦点不消失。
    val mainOverlayOpen = showChannelMenu || aiPanelText != null ||
        libraryDetailItem != null || libraryEpisodeItem != null
    LaunchedEffect(mainOverlayOpen) {
        if (mainOverlayOpen) {
            mainOverlayWasOpen = true
        } else if (mainOverlayWasOpen) {
            mainOverlayWasOpen = false
            delay(60L)
            val filmTarget = lastFocusedFilmId?.let { filmCardFocusRequesters[it] }
            val channelTarget = lastFocusedChannelId?.let {
                channelCardFocusRequesters[it]
            }
            val restored = (filmTarget != null &&
                runCatching { filmTarget.requestFocus() }.isSuccess) ||
                (channelTarget != null &&
                    runCatching { channelTarget.requestFocus() }.isSuccess)
            if (!restored) runCatching { liveFocusRequester.requestFocus() }
        }
    }

    // 页面切换焦点交接：进全屏选台栏焦点落当前频道卡；退全屏/关影视库/
    // 关扫码页/设置回直播/启动动画结束，焦点回到直播页签或原频道卡，不丢失。
    var prevFullscreen by remember { mutableStateOf(false) }
    var prevShowLibrary by remember { mutableStateOf(false) }
    var prevShowQr by remember { mutableStateOf(false) }
    var prevTab by remember { mutableStateOf(TvTopTab.LIVE) }
    var prevSplash by remember { mutableStateOf(true) }
    LaunchedEffect(isFullscreenPreview, showOverlayBar) {
        if (isFullscreenPreview && showOverlayBar) {
            delay(60L)
            val target = activeChannel?.id?.let { channelCardFocusRequesters[it] }
            val restored = target != null &&
                runCatching { target.requestFocus() }.isSuccess
            if (!restored) {
                // 无频道卡时焦点留在原处，方向/OK 仍由全屏拦截路径处理。
            }
        }
    }
    LaunchedEffect(
        isFullscreenPreview, showMediaLibrary, showQrSplitScreen,
        activeTab, showSplashIntro
    ) {
        val backToBrowse = (prevFullscreen && !isFullscreenPreview) ||
            (prevShowLibrary && !showMediaLibrary) ||
            (prevShowQr && !showQrSplitScreen) ||
            (prevTab == TvTopTab.SETTINGS && activeTab == TvTopTab.LIVE) ||
            (prevSplash && !showSplashIntro)
        prevFullscreen = isFullscreenPreview
        prevShowLibrary = showMediaLibrary
        prevShowQr = showQrSplitScreen
        prevTab = activeTab
        prevSplash = showSplashIntro
        if (backToBrowse && !showMediaLibrary && !showQrSplitScreen &&
            activeTab != TvTopTab.SETTINGS
        ) {
            delay(60L)
            val cardTarget = lastFocusedChannelId?.let {
                channelCardFocusRequesters[it]
            }
            val restored = cardTarget != null &&
                runCatching { cardTarget.requestFocus() }.isSuccess
            if (!restored) runCatching { liveFocusRequester.requestFocus() }
        }
    }

    DisposableEffect(playerAdapter) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // 解码类错误只走适配器软解重试：不记死线路、不触发换线，同错只处理一次。
                if (Media3PlayerAdapter.isDecoderError(error)) {
                    uiHandler.post {
                        statusNotice = "解码异常，已尝试软解重试；仍失败可在设置切换解码模式"
                    }
                    return
                }
                val ch = latestActiveChannel
                val currentUrl = latestActiveStreamUrl ?: ch?.url
                // 影片直播放出错不走直播换线（会误切到频道备用线路）。
                if (currentUrl != null && currentUrl == latestDirectPlaybackUrl) {
                    uiHandler.post {
                        statusNotice = "影片播放失败，请检查挂载连接后重试"
                    }
                    return
                }
                if (ch != null && !currentUrl.isNullOrBlank()) {
                    // 死线路计数与自动换线解耦（v16 B6）：关自动换线也计数剔除。
                    failoverAggregator.markFailed(ch.tvgId.ifBlank { null }, ch.name, currentUrl)
                    markRouteFailed(currentUrl)
                    val backup = if (latestAutoFailover) {
                        failoverAggregator.nextBackup(ch.tvgId.ifBlank { null }, ch.name, currentUrl)
                    } else null
                    if (backup != null) {
                        uiHandler.post {
                            // 延迟执行前复核仍是同一条流，避免覆盖用户已切走的新频道。
                            if (latestActiveStreamUrl == currentUrl) {
                                statusNotice = "主线路异常，已自动切换备用线路：${ch.name}"
                                playStreamDirect(backup.url, ch.name, ch.group, ch.tvgId, backup.headers)
                            }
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
                    latestActiveStreamUrl?.let { url ->
                        markRouteSuccess(url)
                        latestActiveChannel?.let { ch ->
                            failoverAggregator.markSuccess(ch.tvgId.ifBlank { null }, ch.name, url)
                        }
                    }
                }
                val channels = latestDisplayedChannels
                if (playbackState == Player.STATE_ENDED && latestAutoPlayNext &&
                    latestDirectPlaybackUrl == null && channels.size > 1) {
                    uiHandler.post {
                        currentChannelIndex = (latestCurrentChannelIndex + 1) % channels.size
                    }
                }
            }
        }
        // 经适配器注册表挂载：软解重建播放器后监听自动恢复到新实例。
        playerAdapter.addListener(listener)
        onDispose {
            playerAdapter.removeListener(listener)
        }
    }

    DisposableEffect(Unit) {
        // 数字跳台/长按菜单/媒体键开机即注册（不再等首次播放才生效），读最新状态。
        (context as? TvMainActivity)?.let { act ->
            act.onDigitKey = { d ->
                if (latestRemoteNumberJump && latestActiveTab == TvTopTab.LIVE &&
                    !latestShowMediaLibrary && !latestShowQrSplitScreen &&
                    latestActivePinPrompt == null && !latestShowChannelMenu
                ) {
                    if (latestDigitBuffer.length < 4) {
                        digitBuffer = latestDigitBuffer + d.toString()
                    }
                    touchChrome()
                    true
                } else {
                    // 非直播页不消费：数字归聚焦输入框（搜索/表单）。
                    false
                }
            }
            act.onLongPressCenter = {
                when {
                    latestActivePinPrompt != null || latestShowChannelMenu -> Unit
                    latestLibraryDetailItem != null ||
                        latestLibraryEpisodeItem != null -> Unit
                    // 搜索/收藏长按影片卡：切换影视收藏。
                    (latestActiveTab == TvTopTab.SEARCH ||
                        latestActiveTab == TvTopTab.FAVORITES) &&
                        latestLastFocusedFilmId != null &&
                        !latestLastFocusedFilmId!!.startsWith("hist:") -> {
                        val item = latestLibraryItemsCache.firstOrNull {
                            it.id == latestLastFocusedFilmId
                        } ?: filmFavorites.firstOrNull {
                            it.id == latestLastFocusedFilmId
                        }
                        if (item != null) {
                            toggleFilmFavorite(item)
                            statusNotice = if (filmFavorites.any { it.id == item.id }) {
                                "已收藏影片：${item.title}"
                            } else {
                                "已取消收藏影片：${item.title}"
                            }
                        }
                    }
                    // 直播/收藏/搜索长按频道卡：频道菜单（以聚焦卡为准）。
                    latestActiveTab != TvTopTab.SETTINGS &&
                        !latestShowMediaLibrary && !latestShowQrSplitScreen &&
                        latestDisplayedChannels.isNotEmpty() -> {
                        val idx = latestFocusedChannelIndex
                        if (idx in latestDisplayedChannels.indices) {
                            currentChannelIndex = idx
                        }
                        if (latestActiveChannel != null ||
                            latestDisplayedChannels.isNotEmpty()
                        ) {
                            showChannelMenu = true
                        }
                    }
                    else -> Unit
                }
            }
            act.onMediaKey = { code ->
                val exo = runCatching { playerAdapter.getOrCreatePlayer() }.getOrNull()
                when (code) {
                    android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ->
                        if (exo?.isPlaying == true) exo.pause() else exo?.play()
                    android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> exo?.play()
                    android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> exo?.pause()
                    android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ->
                        exo?.let {
                            it.seekTo(
                                (it.currentPosition + 10_000L)
                                    .coerceAtMost(it.duration.coerceAtLeast(0L))
                            )
                        }
                    android.view.KeyEvent.KEYCODE_MEDIA_REWIND ->
                        exo?.let {
                            it.seekTo((it.currentPosition - 10_000L).coerceAtLeast(0L))
                        }
                    android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> {
                        val channels = latestDisplayedChannels
                        if (channels.isNotEmpty()) {
                            directPlaybackUrl = null
                            currentChannelIndex =
                                (latestCurrentChannelIndex + 1) % channels.size
                        }
                    }
                    android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                        val channels = latestDisplayedChannels
                        if (channels.isNotEmpty()) {
                            directPlaybackUrl = null
                            currentChannelIndex =
                                (latestCurrentChannelIndex - 1 + channels.size) %
                                    channels.size
                        }
                    }
                    android.view.KeyEvent.KEYCODE_VOLUME_MUTE -> {
                        val am = context.getSystemService(Context.AUDIO_SERVICE)
                            as android.media.AudioManager
                        am.adjustStreamVolume(
                            android.media.AudioManager.STREAM_MUSIC,
                            android.media.AudioManager.ADJUST_TOGGLE_MUTE,
                            android.media.AudioManager.FLAG_SHOW_UI
                        )
                    }
                }
                touchChrome()
            }
        }
        registerHostCallbacks(
            { delta ->
                val channels = latestDisplayedChannels
                if (channels.isNotEmpty() && latestActiveTab == TvTopTab.LIVE && !latestShowQrSplitScreen &&
                    !latestShowAdvancedDiagnostics && !latestShowMediaLibrary &&
                    latestActivePinPrompt == null && !latestShowChannelMenu) {
                    directPlaybackUrl = null
                    currentChannelIndex = if (latestRemoteWrap) {
                        (latestCurrentChannelIndex + delta + channels.size) % channels.size
                    } else {
                        (latestCurrentChannelIndex + delta).coerceIn(0, channels.lastIndex)
                    }
                    showOverlayBar = true
                    touchChrome()
                }
            },
            {
                // 确认键：全屏唤出/隐藏频道栏；浏览态进全屏
                touchChrome()
                if (latestIsFullscreenPreview) {
                    showOverlayBar = !showOverlayBar
                    chromeVisible = showOverlayBar
                } else if (latestActiveTab == TvTopTab.LIVE && latestActiveChannel != null) {
                    isFullscreenPreview = true
                    showOverlayBar = true
                }
            },
            {
                touchChrome()
                when {
                    latestActivePinPrompt != null || latestShowChannelMenu -> { }
                    latestActiveTab == TvTopTab.SETTINGS && !latestShowQrSplitScreen && !latestShowMediaLibrary -> {
                        val now = System.currentTimeMillis()
                        menuPressTimes.removeAll { now - it > 3000L }
                        menuPressTimes.add(now)
                        if (menuPressTimes.size >= 5) {
                            menuPressTimes.clear()
                            securityRevealTick++
                        }
                    }
                    (latestActiveTab == TvTopTab.LIVE ||
                        latestActiveTab == TvTopTab.FAVORITES ||
                        latestActiveTab == TvTopTab.SEARCH) &&
                        !latestShowQrSplitScreen && !latestShowMediaLibrary &&
                        latestDisplayedChannels.isNotEmpty() -> {
                        val idx = latestFocusedChannelIndex
                        if (idx in latestDisplayedChannels.indices) {
                            currentChannelIndex = idx
                        }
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
            // 仅全屏且选台栏隐藏时 Activity 拦截方向/OK（切台/唤栏）；
            // 选台栏显示时按键归 Compose 焦点（左右选卡、上下换行、OK 点卡）。
            latestActiveTab == TvTopTab.LIVE &&
                latestIsFullscreenPreview &&
                !latestShowOverlayBar &&
                !latestShowQrSplitScreen &&
                !latestShowAdvancedDiagnostics &&
                latestActivePinPrompt == null
        }
        // 返回分层读最新状态（rememberUpdatedState），禁止首帧捕获：
        // AI 面板先关面板、影视库/设置子页逐级关覆盖层、直播浏览态逐级退出不被吞。
        registerBackHandler {
            when {
                latestActivePinPrompt != null -> { activePinPrompt = null; true }
                latestAiPanelText != null -> { aiPanelText = null; true }
                latestShowChannelMenu -> { showChannelMenu = false; true }
                latestLibraryEpisodeItem != null -> { libraryEpisodeItem = null; true }
                latestLibraryDetailItem != null -> { libraryDetailItem = null; true }
                latestDigitBuffer.isNotEmpty() -> { digitBuffer = ""; true }
                latestShowMediaLibrary -> { libraryBackTick++; true }
                latestShowQrSplitScreen -> { showQrSplitScreen = false; true }
                latestShowAdvancedDiagnostics -> { showAdvancedDiagnostics = false; true }
                latestActiveTab == TvTopTab.SETTINGS && latestSettingsSubPageOpen -> {
                    settingsBackTick++; true
                }
                latestActiveTab == TvTopTab.SETTINGS -> { activeTab = TvTopTab.LIVE; true }
                latestIsFullscreenPreview && latestShowOverlayBar -> {
                    showOverlayBar = false; chromeVisible = false; true
                }
                latestIsFullscreenPreview -> { isFullscreenPreview = false; showOverlayBar = true; chromeVisible = true; true }
                latestActiveTab != TvTopTab.LIVE -> { activeTab = TvTopTab.LIVE; showOverlayBar = true; true }
                latestShowOverlayBar -> { showOverlayBar = false; true }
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
        LocalDensity provides Density(currentDensity.density, currentDensity.fontScale * fontScaleFactor),
        LocalTvGlassSpec provides TvGlassSpec(hazeState, effectiveGlass, glassStrength)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(TvBgPrimary)
        ) {
            // Haze 采样源是整屏 Compose 渐变背景；视频 Surface 不参与采样（见 TvGlassSpec 说明）。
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
                                context.getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
                                    .edit().remove("latest_url").remove("latest_name")
                                    .remove("latest_time").apply()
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
                    Column(modifier = Modifier.fillMaxSize()) {
                        TvPersistentTopBar(TvTopTab.LIBRARY) { tab ->
                            when (tab) {
                                TvTopTab.LIBRARY -> Unit
                                TvTopTab.SETTINGS -> {
                                    showMediaLibrary = false
                                    mountManagerRequested = false
                                    activeTab = TvTopTab.SETTINGS
                                }
                                else -> {
                                    showMediaLibrary = false
                                    mountManagerRequested = false
                                    activeTab = tab
                                    currentChannelIndex = 0
                                }
                            }
                        }
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    TvMediaLibraryScreen(
                        onPlayVideo = { item, episodeTitle, playUrl, resumeMs ->
                            showMediaLibrary = false
                            mountManagerRequested = false
                            activeTab = TvTopTab.LIVE
                            playLibraryItem(
                                item, episodeTitle, playUrl, resumeMs,
                                fullscreen = false
                            )
                        },
                        onBack = {
                            showMediaLibrary = false
                            mountManagerRequested = false
                        },
                        initialShowMountManager = mountManagerRequested,
                        securityUnlocked = securitySessionUnlocked,
                        backRequestTick = libraryBackTick,
                        filmFavoriteIds = filmFavorites.map { it.id }.toSet(),
                        onToggleFilmFavorite = { toggleFilmFavorite(it) },
                        onItemsChanged = { libraryItemsCache = it },
                        resumeMsForUrl = { resumeMsForUrl(it) }
                    )
                        }
                    }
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
                        aiBusy = aiBusy,
                        aiText = aiPanelText,
                        onAiDiagnose = { runAiDiagnostics() },
                        onBack = { showAdvancedDiagnostics = false }
                    )
                }

                activeTab == TvTopTab.SETTINGS -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        TvPersistentTopBar(TvTopTab.SETTINGS) { tab ->
                            when (tab) {
                                TvTopTab.SETTINGS -> Unit
                                TvTopTab.LIBRARY -> showMediaLibrary = true
                                else -> {
                                    activeTab = tab
                                    currentChannelIndex = 0
                                }
                            }
                        }
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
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
                            hasPassword = AdultGateHelper.hasPassword(context),
                            subAutoUpdate = subAutoUpdate,
                            subUpdateIntervalHours = subIntervalHours,
                            subLastUpdateText = if (subLastUpdateTs > 0L) {
                                java.text.SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                                    .format(java.util.Date(subLastUpdateTs))
                            } else "尚未更新",
                            mergeChannels = mergeChannels,
                            deadRoutePrune = deadRoutePrune,
                            deadRouteCount = deadRouteMap().count { it.value[0] >= 3 },
                            decodeMode = when (decodeMode) {
                                "hardware" -> "硬件解码"
                                "software" -> "软件解码"
                                else -> "智能解码"
                            },
                            glassMode = when (glassMode) {
                                "solid" -> "正常（实心）"
                                "system" -> "跟随系统"
                                else -> "液态玻璃"
                            },
                            glassStrength = glassStrength,
                            hoverPreview = hoverPreview,
                            remoteNumberJump = remoteNumberJump,
                            remoteWrapChannel = remoteWrap,
                            epgUrl = epgUrl,
                            aiEnabled = aiConfig.enabled,
                            aiPreset = aiConfig.preset,
                            aiModel = aiConfig.model,
                            aiHasKey = aiConfig.apiKey.isNotBlank(),
                            mountCount = TvMountStore.load(context).size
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
                                context.getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
                                    .edit().remove("latest_url").remove("latest_name")
                                    .remove("latest_time").apply()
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
                            historyEntries.clear()
                            persistHistoryDetail()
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
                        },
                        onToggleSubAutoUpdate = {
                            subAutoUpdate = !subAutoUpdate
                            prefs.edit().putBoolean("pref_sub_auto_update", subAutoUpdate).apply()
                        },
                        onCycleSubInterval = { delta ->
                            val order = listOf(1, 3, 6, 12, 24)
                            val idx = order.indexOf(subIntervalHours).let { if (it >= 0) it else 2 }
                            subIntervalHours = order[(idx + delta + order.size) % order.size]
                            prefs.edit().putInt("pref_sub_interval_hours", subIntervalHours).apply()
                        },
                        onToggleMergeChannels = {
                            mergeChannels = !mergeChannels
                            prefs.edit().putBoolean("pref_merge_channels", mergeChannels).apply()
                        },
                        onToggleDeadRoutePrune = {
                            deadRoutePrune = !deadRoutePrune
                            prefs.edit().putBoolean("pref_dead_route_prune", deadRoutePrune).apply()
                            deadRouteTick++
                        },
                        onClearDeadRoutes = {
                            saveDeadRouteMap(emptyMap())
                            Toast.makeText(context, "已清除失效线路记录", Toast.LENGTH_SHORT).show()
                        },
                        onCycleDecodeMode = { delta ->
                            val order = listOf("smart", "hardware", "software")
                            val idx = order.indexOf(decodeMode).let { if (it >= 0) it else 0 }
                            decodeMode = order[(idx + delta + order.size) % order.size]
                            context.getSharedPreferences("bulusky_decode", Context.MODE_PRIVATE)
                                .edit().putString("pref_decode_mode", decodeMode).apply()
                            activeChannel?.let { ch ->
                                playStreamDirect(ch.url, ch.name, ch.group, ch.tvgId, ch.headers)
                            }
                        },
                        onCycleGlassMode = { delta ->
                            val order = listOf("glass", "solid", "system")
                            val idx = order.indexOf(glassMode).let { if (it >= 0) it else 0 }
                            glassMode = order[(idx + delta + order.size) % order.size]
                            prefs.edit().putString("pref_glass_mode", glassMode).apply()
                        },
                        onCycleGlassStrength = { delta ->
                            glassStrength = (glassStrength + delta * 10).coerceIn(0, 100)
                            prefs.edit().putInt("pref_glass_strength", glassStrength).apply()
                        },
                        onToggleHoverPreview = {
                            hoverPreview = !hoverPreview
                            prefs.edit().putBoolean("pref_hover_preview", hoverPreview).apply()
                        },
                        onToggleRemoteNumberJump = {
                            remoteNumberJump = !remoteNumberJump
                            prefs.edit().putBoolean("pref_remote_number_jump", remoteNumberJump).apply()
                        },
                        onToggleRemoteWrap = {
                            remoteWrap = !remoteWrap
                            prefs.edit().putBoolean("pref_remote_wrap", remoteWrap).apply()
                        },
                        onSaveEpgUrl = { value ->
                            if (value.isNotBlank()) {
                                epgUrl = value
                                putEncryptedPref("pref_epg_url", epgUrl)
                                refreshEpg(epgUrl, forceRefresh = true)
                            }
                        },
                        onToggleAiEnabled = {
                            aiConfig = aiConfig.copy(enabled = !aiConfig.enabled)
                            aiConfig.save(context)
                        },
                        onCycleAiPreset = { delta ->
                            val presets = com.bulusky.tv.tv.ai.BuluskyAiPresets.presets
                            val idx = presets.indexOfFirst { it.first == aiConfig.preset }
                                .let { if (it >= 0) it else 0 }
                            val next = presets[(idx + delta + presets.size) % presets.size].first
                            aiConfig = com.bulusky.tv.tv.ai.BuluskyAiPresets.applyPreset(aiConfig, next)
                            aiConfig.save(context)
                        },
                        onSaveAiKey = { value ->
                            aiConfig = aiConfig.copy(apiKey = value)
                            aiConfig.save(context)
                            Toast.makeText(
                                context,
                                if (value.isBlank()) "AI Key 已清除" else "AI Key 已加密保存",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onOpenMountManager = {
                            mountManagerRequested = true
                            showMediaLibrary = true
                        },
                        trustedDevicesProvider = trustedDevicesProvider,
                        onRevokeTrustedDevice = onRevokeTrustedDevice,
                        securitySessionUnlocked = securitySessionUnlocked,
                        onToggleSecuritySessionUnlock = {
                            if (securitySessionUnlocked) {
                                securitySessionUnlocked = false
                                Toast.makeText(context, "受保护内容已重新锁定", Toast.LENGTH_SHORT).show()
                            } else if (AdultGateHelper.hasPassword(context)) {
                                activePinPrompt = ActivePinPrompt(
                                    purpose = PinPromptPurpose.UNLOCK_GROUP,
                                    title = "解锁受保护内容",
                                    subtitle = "请输入 4 位访问密码"
                                )
                            } else {
                                securitySessionUnlocked = true
                                Toast.makeText(context, "受保护内容已解锁，切到普通频道自动上锁", Toast.LENGTH_SHORT).show()
                            }
                        },
                        backRequestTick = settingsBackTick,
                        onSubPageOpenChanged = { settingsSubPageOpen = it }
                    )
                        }
                    }
                }

                else -> {
                    Box(modifier = Modifier.fillMaxSize().hazeSource(hazeState)) {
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
                            // 整屏连续背景：画面铺满全屏，左/下渐变与画面融为一体，无面板分割
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.horizontalGradient(
                                            colors = listOf(
                                                TvBgPrimary.copy(alpha = 0.92f),
                                                TvBgPrimary.copy(alpha = 0.55f),
                                                TvBgPrimary.copy(alpha = 0.08f),
                                                Color.Transparent
                                            )
                                        )
                                    )
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                TvBgPrimary.copy(alpha = 0.45f),
                                                Color.Transparent,
                                                Color.Transparent,
                                                TvBgPrimary.copy(alpha = 0.88f)
                                            )
                                        )
                                    )
                            )
                        }
                    }

                    if (isFullscreenPreview) {
                        if (chromeVisible && activeChannel != null) {
                            Box(
                                modifier = Modifier.align(Alignment.TopStart).padding(28.dp)
                                    .tvGlassSurface(
                                        LocalTvGlassSpec.current, 16,
                                        TvBgElevated.copy(alpha = 0.96f)
                                    )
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
                        // 全屏选台栏（v16 组D）：OK 唤出/隐藏，不退出全屏即可
                        // 切分类、二级钻取、点卡切流；闲置自动隐藏（chrome 计时）。
                        if (showOverlayBar) {
                            epgRefreshTick.let { }
                            Column(
                                modifier = Modifier.align(Alignment.BottomCenter)
                                    .fillMaxWidth().padding(horizontal = 36.dp, vertical = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    items(categories) { cat ->
                                        TvFocusChip(
                                            label = cat,
                                            selected = selectedCategory == cat,
                                            onClick = {
                                                selectedCategory = cat
                                                selectedSubCategory = ""
                                                currentChannelIndex = 0
                                                touchChrome()
                                            }
                                        )
                                    }
                                }
                                if (tvSubOptions.isNotEmpty()) {
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        items(tvSubOptions) { sub ->
                                            TvFocusChip(
                                                label = sub,
                                                selected = selectedSubCategory == sub,
                                                onClick = {
                                                    selectedSubCategory =
                                                        if (selectedSubCategory == sub) "" else sub
                                                    currentChannelIndex = 0
                                                    touchChrome()
                                                }
                                            )
                                        }
                                    }
                                }
                                if (displayedChannels.isNotEmpty()) {
                                    LazyRow(
                                        state = channelListState,
                                        contentPadding = PaddingValues(end = 16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                                    ) {
                                        itemsIndexed(displayedChannels, key = { _, ch -> ch.id }) { idx, ch ->
                                            TvChannelPosterCard(
                                                channel = ch,
                                                selected = idx == currentChannelIndex,
                                                surfaceAlpha = glassSurfaceAlpha,
                                                epgText = epgTextFor(ch),
                                                epgProgress = epgProgressFor(ch),
                                                modifier = Modifier.focusRequester(
                                                    channelCardFocusRequesters
                                                        .getOrPut(ch.id) { FocusRequester() }
                                                ),
                                                onFocused = {
                                                    focusedChannelIndex = idx
                                                    lastFocusedChannelId = ch.id
                                                    touchChrome()
                                                },
                                                onClick = {
                                                    directPlaybackUrl = null
                                                    currentChannelIndex = idx
                                                    touchChrome()
                                                    playStreamDirect(
                                                        ch.url, ch.name, ch.group,
                                                        ch.tvgId, ch.headers
                                                    )
                                                }
                                            )
                                        }
                                    }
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
                                    .tvGlassSurface(
                                        LocalTvGlassSpec.current, 24,
                                        TvBgElevated.copy(alpha = 0.96f)
                                    )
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
                                            "前往「⚙ 设置 → 资源库」扫码同步订阅与挂载"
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
                                                    activeTab = TvTopTab.SETTINGS
                                                }
                                            }
                                        )
                                        TvFocusChip(
                                            label = if (aiBusy) "AI 请求中…" else "AI 找片",
                                            selected = false,
                                            onClick = { runAiFindTitle() }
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
                                Column(
                                    modifier = if (activeTab == TvTopTab.FAVORITES ||
                                        activeTab == TvTopTab.SEARCH
                                    ) {
                                        Modifier.heightIn(max = 620.dp)
                                            .verticalScroll(browseScrollState)
                                    } else Modifier,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (activeTab == TvTopTab.SEARCH) {
                                        val keyboard = LocalSoftwareKeyboardController.current
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalAlignment = Alignment.CenterVertically) {
                                            OutlinedTextField(
                                                value = searchQuery,
                                                onValueChange = { searchQuery = it; currentChannelIndex = 0 },
                                                label = { Text("搜索频道与影片") },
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
                                    if (activeTab == TvTopTab.SEARCH) {
                                        // 搜挂载影片（v16 组E）：标题/分类/类型/年份真实元数据匹配，
                                        // 受保护条目锁定时隔离；排序含影片评分（无评分最后）。
                                        val filmQuery = searchQuery.trim()
                                        val filmMatched = if (filmQuery.isEmpty()) {
                                            emptyList()
                                        } else {
                                            libraryItemsCache.filter { item ->
                                                (securitySessionUnlocked ||
                                                    !TvPinLockManager.isTitleProtected(
                                                        context, item.title,
                                                        item.category, item.genre,
                                                        item.subText
                                                    )) &&
                                                    (item.title.contains(filmQuery, true) ||
                                                        item.category.contains(filmQuery, true) ||
                                                        item.genre.contains(filmQuery, true) ||
                                                        item.year.contains(filmQuery, true))
                                            }
                                        }
                                        val filmResults = when (searchSort) {
                                            "影片评分" -> filmMatched.sortedWith(
                                                compareByDescending<TvMediaItem> {
                                                    it.rating.toDoubleOrNull()
                                                        ?: Double.NEGATIVE_INFINITY
                                                }.thenByDescending { it.updatedAt }
                                            )
                                            "最新上映" -> filmMatched.sortedWith(
                                                compareByDescending<TvMediaItem> {
                                                    it.year.toIntOrNull() ?: -1
                                                }.thenByDescending { it.updatedAt }
                                            )
                                            else -> filmMatched
                                                .sortedByDescending { it.updatedAt }
                                        }.distinctBy { it.id }
                                        Row(
                                            horizontalArrangement =
                                                Arrangement.spacedBy(10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                "挂载影片（${filmResults.size}）",
                                                color = TvTextPrimary,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold
                                            )
                                            listOf("最新更新", "最新上映", "影片评分")
                                                .forEach { sort ->
                                                    TvFocusChip(
                                                        label = sort,
                                                        selected = searchSort == sort,
                                                        onClick = { searchSort = sort }
                                                    )
                                                }
                                        }
                                        when {
                                            libraryScanning &&
                                                libraryItemsCache.isEmpty() -> Text(
                                                "正在扫描挂载影片…",
                                                color = TvTextSecondary,
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                            filmQuery.isEmpty() -> Text(
                                                "输入关键词同时搜索直播频道与挂载影片",
                                                color = TvTextSecondary,
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                            filmResults.isEmpty() -> Text(
                                                "挂载影片无匹配（未挂载时请在影视库添加挂载）",
                                                color = TvTextSecondary,
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                            else -> LazyRow(
                                                horizontalArrangement =
                                                    Arrangement.spacedBy(14.dp)
                                            ) {
                                                items(
                                                    filmResults, key = { it.id }
                                                ) { item ->
                                                    Box(modifier = Modifier.width(120.dp)) {
                                                        TvPosterCard(
                                                            item = item,
                                                            modifier = Modifier.focusRequester(
                                                                filmCardFocusRequesters
                                                                    .getOrPut(item.id) {
                                                                        FocusRequester()
                                                                    }
                                                            ),
                                                            isFavorite = filmFavorites
                                                                .any { it.id == item.id },
                                                            onFocused = {
                                                                lastFocusedFilmId = item.id
                                                            },
                                                            onClick = {
                                                                libraryDetailItem = item
                                                            }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        Text(
                                            "直播频道",
                                            color = TvTextPrimary,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    if (activeTab == TvTopTab.FAVORITES) {
                                        // 收藏页（v16 组E）：继续观看（历史+续播）+
                                        // 喜欢的影片 + 喜欢的频道（下方频道行）。
                                        // 受保护条目锁定时隔离，不暴露标题。
                                        val visibleHistory = historyEntries.filter {
                                            securitySessionUnlocked ||
                                                !TvPinLockManager.isTitleProtected(
                                                    context, it.title
                                                )
                                        }
                                        Text(
                                            "继续观看",
                                            color = TvTextPrimary,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        if (visibleHistory.isEmpty()) {
                                            Text(
                                                "暂无观看历史",
                                                color = TvTextSecondary,
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        } else {
                                            LazyRow(
                                                horizontalArrangement =
                                                    Arrangement.spacedBy(14.dp)
                                            ) {
                                                items(
                                                    visibleHistory,
                                                    key = { it.kind + "|" + it.url }
                                                ) { entry ->
                                                    TvHistoryCard(
                                                        entry = entry,
                                                        posterHeaders = libraryItemsCache
                                                            .firstOrNull {
                                                                it.id == entry.refId
                                                            }?.headers ?: emptyMap(),
                                                        modifier = Modifier.focusRequester(
                                                            filmCardFocusRequesters.getOrPut(
                                                                "hist:" + entry.url
                                                            ) { FocusRequester() }
                                                        ),
                                                        onFocused = {
                                                            lastFocusedFilmId =
                                                                "hist:" + entry.url
                                                        },
                                                        onClick = {
                                                            if (entry.kind == "library") {
                                                                val cached =
                                                                    libraryItemsCache
                                                                        .firstOrNull {
                                                                            it.id == entry.refId
                                                                        }
                                                                val item = cached
                                                                    ?: TvMediaItem(
                                                                        id = entry.refId
                                                                            .ifBlank { entry.url },
                                                                        title = entry.title
                                                                            .substringBefore(" · "),
                                                                        category = "",
                                                                        genre = "",
                                                                        region = "",
                                                                        year = "",
                                                                        rating = "",
                                                                        subText = "",
                                                                        posterUrl =
                                                                            entry.posterUrl,
                                                                        playUrl = entry.url
                                                                    )
                                                                val epTitle = entry.title
                                                                    .substringAfter(
                                                                        " · ", ""
                                                                    ).ifBlank { null }
                                                                playLibraryItem(
                                                                    item, epTitle, entry.url,
                                                                    resumeMsForUrl(entry.url),
                                                                    fullscreen = true
                                                                )
                                                            } else {
                                                                val ch = allChannels
                                                                    .firstOrNull {
                                                                        it.url == entry.url
                                                                    }
                                                                directPlaybackUrl = entry.url
                                                                isFullscreenPreview = true
                                                                showOverlayBar = true
                                                                touchChrome()
                                                                if (ch != null) {
                                                                    recordWatchHistory(ch)
                                                                }
                                                                playStreamDirect(
                                                                    entry.url, entry.title,
                                                                    ch?.group ?: "直播",
                                                                    ch?.tvgId ?: "",
                                                                    ch?.headers
                                                                        ?: emptyMap()
                                                                )
                                                            }
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                        val visibleFilmFavorites = filmFavorites
                                            .distinctBy { it.id }.filter {
                                            securitySessionUnlocked ||
                                                !TvPinLockManager.isTitleProtected(
                                                    context, it.title, it.category,
                                                    it.genre, it.subText
                                                )
                                        }
                                        Text(
                                            "喜欢的影片（${visibleFilmFavorites.size}）",
                                            color = TvTextPrimary,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        if (visibleFilmFavorites.isEmpty()) {
                                            Text(
                                                "暂无喜欢的影片，在影视库影片详情里点「收藏影片」添加",
                                                color = TvTextSecondary,
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        } else {
                                            LazyRow(
                                                horizontalArrangement =
                                                    Arrangement.spacedBy(14.dp)
                                            ) {
                                                items(
                                                    visibleFilmFavorites,
                                                    key = { it.id }
                                                ) { fav ->
                                                    val item = rehydratedFilm(fav)
                                                    Box(modifier = Modifier.width(120.dp)) {
                                                        TvPosterCard(
                                                            item = item,
                                                            modifier = Modifier.focusRequester(
                                                                filmCardFocusRequesters
                                                                    .getOrPut(item.id) {
                                                                        FocusRequester()
                                                                    }
                                                            ),
                                                            isFavorite = true,
                                                            onFocused = {
                                                                lastFocusedFilmId = item.id
                                                            },
                                                            onClick = {
                                                                libraryDetailItem = item
                                                            }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        Text(
                                            "喜欢的频道",
                                            color = TvTextPrimary,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    if (activeTab == TvTopTab.LIVE) {
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            items(categories) { cat ->
                                                TvFocusChip(
                                                    label = cat,
                                                    selected = selectedCategory == cat,
                                                    onClick = {
                                                        selectedCategory = cat
                                                        selectedSubCategory = ""
                                                        currentChannelIndex = 0
                                                    }
                                                )
                                            }
                                        }
                                    }

                                    if (activeTab == TvTopTab.LIVE && tvSubOptions.isNotEmpty()) {
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            items(tvSubOptions) { sub ->
                                                TvFocusChip(
                                                    label = sub,
                                                    selected = selectedSubCategory == sub,
                                                    onClick = {
                                                        selectedSubCategory =
                                                            if (selectedSubCategory == sub) "" else sub
                                                        currentChannelIndex = 0
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    if (displayedChannels.isEmpty() &&
                                        activeTab != TvTopTab.LIVE
                                    ) {
                                        Text(
                                            text = if (activeTab == TvTopTab.FAVORITES) {
                                                "暂无喜欢的频道"
                                            } else {
                                                "直播频道无匹配"
                                            },
                                            color = TvTextSecondary,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                    } else if (displayedChannels.isEmpty()) {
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
                                                    text = "暂无可展示频道，打开「⚙ 设置 → 资源库」用手机扫码同步订阅即可观看。",
                                                    color = TvTextSecondary,
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                                TvFocusChip(
                                                    label = "前往设置 · 资源库",
                                                    selected = true,
                                                    onClick = { activeTab = TvTopTab.SETTINGS }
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
                                                    surfaceAlpha = glassSurfaceAlpha,
                                                    epgText = epgTextFor(ch),
                                                    epgProgress = epgProgressFor(ch),
                                                    modifier = Modifier.focusRequester(
                                                        channelCardFocusRequesters
                                                            .getOrPut(ch.id) {
                                                                FocusRequester()
                                                            }
                                                    ),
                                                    onFocused = {
                                                        focusedChannelIndex = idx
                                                        lastFocusedChannelId = ch.id
                                                    },
                                                    onClick = {
                                                        // 任何页签点播都真切流到所点频道，不看旧流。
                                                        directPlaybackUrl = null
                                                        currentChannelIndex = idx
                                                        isFullscreenPreview = true
                                                        showOverlayBar = true
                                                        touchChrome()
                                                        playStreamDirect(
                                                            ch.url, ch.name, ch.group,
                                                            ch.tvgId, ch.headers
                                                        )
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

            libraryDetailItem?.let { rawItem ->
                val item = rehydratedFilm(rawItem)
                TvMediaDetailOverlay(
                    item = item,
                    isFavorite = filmFavorites.any { it.id == item.id },
                    resumeMs = resumeMsForUrl(item.playUrl),
                    onDismiss = { libraryDetailItem = null },
                    onPlay = {
                        if (item.episodes.size > 1) {
                            libraryEpisodeItem = item
                        } else if (item.playUrl.isNotBlank()) {
                            libraryDetailItem = null
                            playLibraryItem(
                                item, null, item.playUrl,
                                resumeMsForUrl(item.playUrl), fullscreen = true
                            )
                        }
                    },
                    onToggleFavorite = { toggleFilmFavorite(item) }
                )
            }
            libraryEpisodeItem?.let { item ->
                TvEpisodeOverlay(
                    item = item,
                    resumeMsForUrl = { resumeMsForUrl(it) },
                    onDismiss = { libraryEpisodeItem = null },
                    onPlay = { title, url ->
                        libraryEpisodeItem = null
                        libraryDetailItem = null
                        playLibraryItem(
                            item, title, url, resumeMsForUrl(url),
                            fullscreen = true
                        )
                    }
                )
            }

            if (digitBuffer.isNotEmpty()) {
                Surface(shape = RoundedCornerShape(16.dp), color = TvBgElevated.copy(alpha = 0.95f),
                    modifier = Modifier.align(Alignment.TopEnd).padding(36.dp)) {
                    Column(
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(digitBuffer, color = TvTextPrimary, fontSize = 40.sp,
                            fontWeight = FontWeight.Bold)
                        Text("2.5 秒后跳台 · 返回取消", color = TvTextSecondary,
                            fontSize = 13.sp)
                    }
                }
            }
            if (showChannelMenu && activeChannel != null) {
                val ch = activeChannel
                val isFav = favoriteIds.contains(ch.id)
                val menuFocus = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { menuFocus.requestFocus() } }
                Box(
                    modifier = Modifier.align(Alignment.Center).width(420.dp)
                        .tvGlassSurface(LocalTvGlassSpec.current, 18, TvBgElevated.copy(alpha = 0.97f))
                ) {
                    Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(ch.name, color = TvTextPrimary, style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TvFocusChip(label = if (isFav) "取消收藏" else "收藏频道", selected = isFav,
                            modifier = Modifier.focusRequester(menuFocus), onClick = {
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
            if (aiPanelText != null && !showAdvancedDiagnostics) {
                val aiCloseFocus = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { aiCloseFocus.requestFocus() } }
                Box(
                    modifier = Modifier.align(Alignment.Center).width(760.dp)
                        .tvGlassSurface(LocalTvGlassSpec.current, 20, TvBgElevated.copy(alpha = 0.97f))
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            aiPanelTitle.ifBlank { "AI" },
                            color = TvTextPrimary,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            aiPanelText ?: "",
                            color = TvTextSecondary,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 12,
                            overflow = TextOverflow.Ellipsis
                        )
                        TvFocusChip(
                            label = "关闭",
                            selected = true,
                            modifier = Modifier.focusRequester(aiCloseFocus),
                            onClick = { aiPanelText = null }
                        )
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
                                TvPinLockManager.setEnabled(context, true)
                                pinLockEnabled = true
                                unlockedGroups.clear()
                                activePinPrompt = null
                                Toast.makeText(context, "密码已设置并开启分类保护", Toast.LENGTH_SHORT).show()
                            }
                            PinPromptPurpose.DISABLE_LOCK_VERIFY -> {
                                TvPinLockManager.setEnabled(context, false)
                                pinLockEnabled = false
                                securitySessionUnlocked = false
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
                                pinLockEnabled = TvPinLockManager.isEnabled(context)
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

// tvg-logo 台标内存缓存（真实订阅台标；失败缓存 null 不反复请求，首字占位）
private val tvLogoCache = mutableMapOf<String, Bitmap?>()

private suspend fun loadTvChannelLogo(url: String, headers: Map<String, String>): Bitmap? {
    synchronized(tvLogoCache) {
        if (tvLogoCache.containsKey(url)) return tvLogoCache[url]
    }
    val bmp = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", headers["User-Agent"] ?: "Bulusky/1.0 (Android TV)")
                headers["Referer"]?.let { setRequestProperty("Referer", it) }
            }
            try {
                if (conn.responseCode !in 200..299) null
                else conn.inputStream.use { BitmapFactory.decodeStream(it) }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
    synchronized(tvLogoCache) { tvLogoCache[url] = bmp }
    return bmp
}

/** 子页持久顶栏（v16 组C）：进设置/影视库顶栏不消失，同一整屏背景。 */
@Composable
private fun TvPersistentTopBar(activeTab: TvTopTab, onTab: (TvTopTab) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 36.dp, vertical = 18.dp)
            .tvGlassSurface(LocalTvGlassSpec.current, 24, TvBgElevated.copy(alpha = 0.96f))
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
                    onClick = { onTab(tab) }
                )
            }
        }
    }
}

@Composable
private fun TvChannelPosterCard(
    channel: TvChannelItem,
    selected: Boolean,
    surfaceAlpha: Float = 0.92f,
    epgText: String = "",
    epgProgress: Float? = null,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val glassSpec = LocalTvGlassSpec.current
    Box(
        modifier = modifier
            .width(208.dp)
            .height(118.dp)
            .graphicsLayer { val sc = if (focused) 1.06f else 1f; scaleX = sc; scaleY = sc }
            .tvGlassSurface(
                glassSpec, 14,
                (if (selected) TvBgElevated else TvBgSurface).copy(alpha = surfaceAlpha)
            )
            .border(
                width = if (focused || selected) 2.dp else 0.dp,
                color = when {
                    focused -> TvAccentCyan
                    selected -> TvAccentBlue
                    else -> Color.Transparent
                },
                shape = RoundedCornerShape(14.dp)
            )
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .clickable(onClick = onClick)
    ) {
        var logo by remember(channel.logoUrl) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(channel.logoUrl) {
            if (channel.logoUrl.isNotBlank()) {
                logo = loadTvChannelLogo(channel.logoUrl, channel.headers)
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val bmp = logo
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = channel.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.width(44.dp).height(32.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                } else {
                    Box(
                        modifier = Modifier.width(44.dp).height(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(TvAccentBlue.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            channel.name.trim().take(1).ifBlank { "台" },
                            color = TvAccentBlue,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                }
                Text(
                    text = channel.name,
                    color = TvTextPrimary,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Column {
                Text(
                    text = epgText.ifBlank { channel.group },
                    color = if (epgText.isNotBlank() || selected || focused) TvAccentCyan else TvTextSecondary,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (epgProgress != null) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(top = 5.dp).height(3.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.16f))
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth(epgProgress.coerceIn(0f, 1f))
                                .fillMaxHeight()
                                .background(TvAccentCyan)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TvFocusChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    surfaceAlpha: Float = 0.88f
) {
    var focused by remember { mutableStateOf(false) }
    val glassSpec = LocalTvGlassSpec.current
    val radius = BuluskyDesignTokens.RADIUS_BUTTON_DP
    Box(
        modifier = modifier
            .graphicsLayer { val sc = if (focused) 1.06f else 1f; scaleX = sc; scaleY = sc }
            .then(
                // 聚焦/选中保持玻璃面 + 品牌青染色与焦点环，不换实心绕过玻璃
                Modifier.tvGlassSurface(
                    glassSpec, radius, TvBgElevated.copy(alpha = surfaceAlpha)
                ).background(
                    when {
                        focused -> TvAccentBlue.copy(alpha = 0.28f)
                        selected -> TvAccentBlue.copy(alpha = 0.20f)
                        else -> Color.Transparent
                    },
                    RoundedCornerShape(radius.dp)
                )
            )
            .border(
                width = if (focused) 2.dp else 0.dp,
                color = if (focused) TvAccentBlue else Color.Transparent,
                shape = RoundedCornerShape(radius.dp)
            )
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
    // 图标先入，随后 B-u-l-u-s-k-y 字母依次出现：按 3D logo 图面实测列区间逐片裁切显现，
    // 保留立体字原图，不退化成纯文字。区间为 logo 宽度分数（图标/B/u/l/u/s/k-y）。
    // 3D logo 原图 2232x652 实测横向区间换算（整字裁切，禁止半个字母显现）：
    // 图标 0-605，B 711-943，u 959-1184，l 1210-1303，u 1327-1552，s 1567-1755，k 1769-1996，y 1996-2232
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
    var splashFinished by remember { mutableStateOf(false) }
    val splashFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { splashFocus.requestFocus() }
        val easeOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
        progress.animateTo(1f, tween(1500, easing = easeOut))
        delay(350L)
        overlayAlpha.animateTo(0f, tween(450, easing = CubicBezierEasing(0.55f, 0f, 0.55f, 0.2f)))
        if (!splashFinished) {
            splashFinished = true
            onFinished()
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .alpha(overlayAlpha.value)
            .background(Color(0xFF040814))
            .focusRequester(splashFocus)
            .focusable()
            .clickable {
                if (!splashFinished) {
                    splashFinished = true
                    onFinished()
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(modifier = Modifier.width(420.dp)) {
            slices.forEachIndexed { index, (startFrac, endFrac) ->
                // 图标 0~0.30 进度入场，字母依次错峰 0.09
                val localStart = if (index == 0) 0f else 0.26f + (index - 1) * 0.075f
                val local = ((progress.value - localStart) / 0.24f).coerceIn(0f, 1f)
                Image(
                    painter = painterResource(id = R.drawable.bulusky_logo_3d),
                    contentDescription = if (index == 0) "Bulusky" else null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            alpha = local
                            translationY = (1f - local) * 26f
                            val sc = 0.94f + 0.06f * local
                            scaleX = sc
                            scaleY = sc
                        }
                        .drawWithContent {
                            clipRect(
                                left = size.width * startFrac,
                                top = 0f,
                                right = size.width * endFrac,
                                bottom = size.height
                            ) {
                                this@drawWithContent.drawContent()
                            }
                        }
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
    aiBusy: Boolean = false,
    aiText: String? = null,
    onAiDiagnose: () -> Unit = {},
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
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PandaPillButton(
                    label = if (aiBusy) "AI 诊断中…" else "AI 诊断",
                    highlighted = true,
                    onClick = onAiDiagnose
                )
                PandaPillButton(label = "← 返回", highlighted = false, onClick = onBack)
            }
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
                if (!aiText.isNullOrBlank()) {
                    Text(
                        "AI 诊断：$aiText",
                        color = Color(0xFFF3F6FA),
                        fontSize = 16.sp,
                        maxLines = 10,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}


/**
 * 同步电视端确认弹窗：未可信设备请求同步时弹出，初始焦点在「拒绝」（安全默认），
 * 遥控左右移动、OK 确认、返回拒绝；60 秒超时由 Activity 自动拒绝。
 * 只显示设备名与数据计数，不显示 token/pairing/载荷内容。
 */
@Composable
private fun TvSyncConfirmationDialog(
    request: SyncConfirmationRequest,
    onApprove: () -> Unit,
    onReject: () -> Unit
) {
    val rejectFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { rejectFocus.requestFocus() } }
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xB3000000)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .width(640.dp)
                .tvGlassSurface(LocalTvGlassSpec.current, 20, TvBgElevated.copy(alpha = 0.97f))
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "允许同步到这台电视？",
                color = TvTextPrimary,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "设备「${request.deviceName}」请求同步：${request.summary}。" +
                    "确认后将合并到本机（不删除本地已有内容），该设备记为可信；" +
                    "可在「⚙ 设置 → 可信同步设备」中撤销。60 秒未操作自动拒绝。",
                color = TvTextSecondary,
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                text = "局域网同步走明文 HTTP，只应在可信家庭网络确认。",
                color = TvAccentCyan,
                style = MaterialTheme.typography.bodyMedium
            )
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TvFocusChip(
                    label = "拒绝",
                    selected = false,
                    modifier = Modifier.focusRequester(rejectFocus),
                    onClick = onReject
                )
                TvFocusChip(
                    label = "确认同步",
                    selected = true,
                    onClick = onApprove
                )
            }
        }
    }
}

/** 继续观看卡：真实海报/台标（无则首字占位）、真实续播进度，不造假。 */
@Composable
private fun TvHistoryCard(
    entry: TvHistoryEntry,
    posterHeaders: Map<String, String> = emptyMap(),
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val glassSpec = LocalTvGlassSpec.current
    Box(
        modifier = modifier
            .width(250.dp)
            .height(118.dp)
            .graphicsLayer {
                val sc = if (focused) 1.05f else 1f
                scaleX = sc; scaleY = sc
            }
            .tvGlassSurface(glassSpec, 14, TvBgSurface.copy(alpha = 0.92f))
            .border(
                width = if (focused) 2.dp else 0.dp,
                color = if (focused) TvAccentCyan else Color.Transparent,
                shape = RoundedCornerShape(14.dp)
            )
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier.width(62.dp).fillMaxHeight()
                    .clip(RoundedCornerShape(8.dp))
                    .background(TvAccentBlue.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                if (entry.posterUrl.isNotBlank()) {
                    TvLibraryPoster(
                        TvMediaItem(
                            id = entry.refId.ifBlank { entry.url },
                            title = entry.title, category = "", genre = "",
                            region = "", year = "", rating = "", subText = "",
                            posterUrl = entry.posterUrl, playUrl = entry.url,
                            headers = posterHeaders
                        ),
                        Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        entry.title.trim().take(1).ifBlank { "影" },
                        color = TvAccentBlue,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = entry.title,
                    color = TvTextPrimary,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Column {
                    Text(
                        text = when {
                            entry.kind == "library" && entry.positionMs > 0L &&
                                entry.durationMs > 0L ->
                                "看到 ${tvFormatMs(entry.positionMs)} / " +
                                    tvFormatMs(entry.durationMs)
                            entry.kind == "library" && entry.positionMs > 0L ->
                                "看到 ${tvFormatMs(entry.positionMs)}"
                            entry.kind == "library" -> "影视库"
                            else -> "直播频道"
                        },
                        color = TvAccentCyan,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (entry.kind == "library" && entry.durationMs > 0L &&
                        entry.positionMs > 0L
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(top = 5.dp)
                                .height(3.dp).clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.16f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(
                                        (entry.positionMs.toFloat() /
                                            entry.durationMs.toFloat())
                                            .coerceIn(0f, 1f)
                                    )
                                    .fillMaxHeight()
                                    .background(TvAccentCyan)
                            )
                        }
                    }
                }
            }
        }
    }
}
