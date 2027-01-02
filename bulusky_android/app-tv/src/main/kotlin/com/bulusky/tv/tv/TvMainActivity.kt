@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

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
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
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
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import com.bulusky.tv.core.BuluskyDesignTokens
import com.bulusky.tv.core.HomeCacheStore
import com.bulusky.tv.core.LocalCrashReporter
import com.bulusky.tv.core.M3uSubscriptionParser
import com.bulusky.tv.core.PlaybackErrorKind
import com.bulusky.tv.core.PlaybackUrlSafety
import com.bulusky.tv.core.Platform
import com.bulusky.tv.core.SmartPreloader
import com.bulusky.tv.core.StartupOptimizer
import com.bulusky.tv.data.CacheCleaner
import com.bulusky.tv.data.EnhancedEpgEngine
import com.bulusky.tv.data.FailoverSource
import com.bulusky.tv.data.GithubMirrorFetcher
import com.bulusky.tv.data.JsonLiveParser
import com.bulusky.tv.data.TxtLiveParser
import com.bulusky.tv.data.MultiSourceChannelAggregator
import com.bulusky.tv.player.AndroidDeviceDetector
import com.bulusky.tv.player.BundledTrust
import com.bulusky.tv.player.Media3PlayerAdapter
import com.bulusky.tv.tv.ui.BuluskyAmbientBackground
import com.bulusky.tv.tv.ui.buluskyTvTypography
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
private val TvAccentCyan = Color(BuluskyDesignTokens.BRAND_CYAN)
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
                    HazeTint(Color.White.copy(alpha = 0.02f + s / 100f * 0.05f))
                ),
                blurRadius = (4 + s * 0.14f).dp, // 上限18dp: 大半径全屏模糊是遥控迟钝主因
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
    SETTINGS("设置")
}

private data class TvChannelItem(
    val id: String,
    val name: String,
    val group: String,
    val url: String,
    val tvgId: String = "",
    val logoUrl: String = "",
    val headers: Map<String, String> = emptyMap(),
    // v17 接线追加（带默认值，旧构造/旧快照兼容）：所属订阅源、跨刷新稳定键
    // （源 id + tvg-id/归一台名，用户覆盖与线路记忆据此对齐）、生效行键覆盖
    // （合并指向目标行 / 拆分每行独立；空则按 tvg-id/台名分组）。
    val sourceId: String = "",
    val stableKey: String = "",
    val routeKeyOverride: String = "",
    // 分类诊断：groupTitle 保留源真实分组（无分组为 null，不提前
    // 写死「未分类」）；group 仍为显示回退。状态区分源无分类/
    // 解析失败/旧快照关联缺失，只作内部诊断不上 UI。
    val groupTitle: String? = null,
    val categoryStatus: TvCategoryStatus = TvCategoryStatus.MISSING_IN_SOURCE
)

/**
 * 频道用户覆盖（只存本机加密存储，发布者刷新不得冲掉）：改名/分组/隐藏/
 * 置顶/合并到目标频道/拆分线路/锁定线路（存线路地址，加密落盘不上屏）。
 */
private data class TvChannelOverride(
    val name: String = "",
    val group: String = "",
    // group 为空且 groupSet=true 表示用户明确清空分组（未分组），与未设置区分。
    val groupSet: Boolean = false,
    val hidden: Boolean = false,
    val pinned: Boolean = false,
    val mergedIntoKey: String = "",
    val splitLines: Boolean = false,
    val lockedLineUrl: String = ""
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
    val isVod: Boolean = false,
    // v17 接线追加（带默认值，旧订阅 JSON 缺字段时按默认值兼容）：
    // 单源 EPG、自动更新开关与间隔、上次成功更新时刻。
    val epgUrl: String = "",
    val autoUpdate: Boolean = true,
    val intervalHours: Int = 6,
    val lastUpdateTs: Long = 0L
)

private enum class PinPromptPurpose {
    UNLOCK_GROUP,
    ENABLE_LOCK_SET_PIN,
    DISABLE_LOCK_VERIFY,
    CHANGE_PIN_VERIFY_OLD,
    CHANGE_PIN_SET_NEW,
    CLEAR_PASSWORD_VERIFY,
    TOGGLE_GROUP_VERIFY
}

private data class ActivePinPrompt(
    val purpose: PinPromptPurpose,
    val title: String,
    val subtitle: String,
    val targetGroup: String? = null
)

private val XMLTV_OFFSET_REGEX = Regex("([+-])(\\d{2})(\\d{2})")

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
    // 退出提示走液态玻璃浮层，不用系统白胶囊 Toast。
    private var exitHintVisible by mutableStateOf(false)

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
    // 手机遥控「主页」：系统 HOME 键普通应用注入不了，走应用内回直播主页。
    @Volatile
    private var onRemoteHomeRequest: (() -> Unit)? = null

    /**
     * 手机遥控按键真执行（主线程）：方向/确定/返回/菜单/频道/播放经
     * dispatchKeyEvent 走与实体遥控完全相同的 onKeyDown/onKeyUp 路径；
     * 音量走 AudioManager；主页走应用内导航回调。返回 null 成功。
     */
    private fun executeRemoteKey(wire: String): String? {
        val key = RemoteKey.fromWire(wire) ?: return "不支持的按键"
        val latch = java.util.concurrent.CountDownLatch(1)
        var error: String? = null
        mainHandler.post {
            error = runCatching {
                when (key) {
                    RemoteKey.HOME -> {
                        val home = onRemoteHomeRequest
                            ?: return@runCatching "主页导航尚未就绪"
                        home()
                        null
                    }
                    RemoteKey.VOL_UP, RemoteKey.VOL_DOWN, RemoteKey.MUTE -> {
                        val am = getSystemService(Context.AUDIO_SERVICE)
                            as AudioManager
                        val direction = when (key) {
                            RemoteKey.VOL_UP -> AudioManager.ADJUST_RAISE
                            RemoteKey.VOL_DOWN -> AudioManager.ADJUST_LOWER
                            else -> AudioManager.ADJUST_TOGGLE_MUTE
                        }
                        am.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC, direction,
                            AudioManager.FLAG_SHOW_UI
                        )
                        null
                    }
                    else -> {
                        val now = android.os.SystemClock.uptimeMillis()
                        dispatchKeyEvent(KeyEvent(
                            now, now, KeyEvent.ACTION_DOWN, key.keyCode, 0))
                        dispatchKeyEvent(KeyEvent(
                            now, now, KeyEvent.ACTION_UP, key.keyCode, 0))
                        null
                    }
                }
            }.getOrElse { "电视执行按键失败" }
            latch.countDown()
        }
        val done = runCatching {
            latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
        }.getOrDefault(false)
        return if (done) error else "电视执行按键超时"
    }
    private var isFullscreenLiveMode: (() -> Boolean)? = null

    private val remoteControlHelper = TvRemoteControlHelper()
    private val mainHandler = Handler(Looper.getMainLooper())
    // 二维码就绪门控（硬验收）：初始为空 URL + 未就绪，绝不把 127.0.0.1
    // 假地址上屏；一切展示以 QrSubscriptionServer.status()/readyUrl() 为准。
    private var qrServerUrlState by mutableStateOf("")
    private var qrServerReadyState by mutableStateOf(false)
    private var qrServerErrorState by mutableStateOf<String?>("扫码服务正在启动，请稍候")
    private var webImportGeneration = 0
    // 统一管理回调（主屏注册）：订阅/挂载/文件/设置真保存入口。
    @Volatile
    private var manageHandlers: UnifiedManageHandlers? = null

    /** 把服务端就绪快照同步到 UI 状态（必须在主线程调用）。 */
    private fun applyQrStatus(status: QrServerStatus) {
        qrServerReadyState = status.ready
        qrServerUrlState = if (status.ready) status.qrContent else ""
        qrServerErrorState = if (status.ready) null else status.errorText
    }

    /**
     * 网页导入入口被选中时先生成新会话再显示二维码：后台调用
     * beginWebImportSession（轮换新令牌/配对码，旧码失效），就绪才上屏，
     * 未就绪传空 URL + 错误文案。代次守卫防离开后迟到回调复活旧会话展示。
     */
    private fun beginWebImport() {
        val generation = ++webImportGeneration
        Thread({
            // 统一码：订阅与挂载入口共用同一管理页二维码。
            val handlers = manageHandlers
            if (handlers != null) {
                val info = qrSubscriptionServer.createUnifiedManageSession(handlers)
                mainHandler.post {
                    if (generation != webImportGeneration) return@post
                    qrServerReadyState = info.ready
                    qrServerUrlState = if (info.ready) info.qrContent else ""
                    qrServerErrorState = if (info.ready) null else info.errorText
                }
                return@Thread
            }
            val info = qrSubscriptionServer.beginWebImportSession()
            mainHandler.post {
                if (generation != webImportGeneration) return@post
                qrServerReadyState = info.ready
                qrServerUrlState = if (info.ready) info.qrContent else ""
                qrServerErrorState = if (info.ready) null else info.errorText
            }
        }, "BuluskyWebImportBegin").start()
    }

    /** 离开/取消网页导入：轮换凭据使已展示二维码失效，并按 status() 回落展示。 */
    private fun cancelWebImport() {
        webImportGeneration++
        Thread({
            qrSubscriptionServer.cancelUnifiedManageSession()
            qrSubscriptionServer.cancelWebImportSession()
            val status = qrSubscriptionServer.status()
            mainHandler.post { applyQrStatus(status) }
        }, "BuluskyWebImportCancel").start()
    }

    /** 挂载扫码添加会话（后台创建，避免阻塞主线程启动服务）。 */
    private fun beginMountImport(
        onMount: (MountImportRequest) -> String?,
        onResult: (MountImportSessionInfo) -> Unit
    ) {
        Thread({
            // 与订阅入口同一统一管理码，不再生成挂载专用码。
            val handlers = manageHandlers
            val info = if (handlers != null) {
                val u = qrSubscriptionServer.createUnifiedManageSession(handlers)
                MountImportSessionInfo(u.qrContent, u.expiresAtMs, u.ready,
                    u.errorText, qrSubscriptionServer.virtualAddressWarning())
            } else {
                qrSubscriptionServer.createMountImportSession(onMount)
            }
            mainHandler.post { onResult(info) }
        }, "BuluskyMountImportBegin").start()
    }

    private fun cancelMountImport() {
        Thread({
            qrSubscriptionServer.cancelUnifiedManageSession()
            qrSubscriptionServer.cancelMountImportSession()
        }, "BuluskyMountImportCancel").start()
    }

    // 进程内单例：Activity 重建/叠加共用同一扫码服务，不再多实例抢端口；
    // onDestroy 走 release(owner) 计数释放。回调随最新 Activity 重绑。
    private val qrSubscriptionServer = QrSubscriptionServer.acquire(
        owner = this,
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
        // 崩溃日志落盘（此前只有手机端装了，TV 崩溃无迹可查）：
        // 写 filesDir/bulusky_crash.log 后仍交回系统默认处理。
        LocalCrashReporter.install(filesDir)
        // 崩溃安全模式（TvSafeMode）：10 分钟内崩溃 ≥2 次则本次启动
        // 关闭玻璃/刮削/自动播放。必须在 LocalCrashReporter 之后装，
        // 计数处理器链式交回它写崩溃日志。刮削靠其 isEnabled 门控
        // 全局生效（含影视库页 enqueue），故临时挂起开关并记账，
        // 干净运行后恢复用户原设置；玻璃/自动播放只压生效值不改偏好。
        if (TvSafeMode.beginLaunch(applicationContext) &&
            TvMetadataScraper.isEnabled(applicationContext) &&
            !TvSafeMode.scrapingSuspended(applicationContext)
        ) {
            TvMetadataScraper.setEnabled(applicationContext, false)
            TvSafeMode.setScrapingSuspended(applicationContext, true)
        }
        // 稳定运行满 CLEAN_RUN_MS 视为干净运行：清崩溃计数（下次启动
        // 恢复正常模式）并恢复被安全模式挂起的刮削开关。Activity
        // 提前销毁时 onDestroy 清回调，本次不记干净运行。
        mainHandler.postDelayed({
            TvSafeMode.markCleanRun(applicationContext)
            if (TvSafeMode.scrapingSuspended(applicationContext)) {
                TvMetadataScraper.setEnabled(applicationContext, true)
                TvSafeMode.setScrapingSuspended(applicationContext, false)
            }
        }, TvSafeMode.CLEAN_RUN_MS)
        StartupOptimizer.markAppStart()
        // 系统启动窗保留到首帧真正上屏，避免重主屏组合期间露出无 Logo 蓝底；
        // 首帧即应用内启动页（Activity 根层，默认经典版无光晕 Logo），两者同深色底衔接。
        var firstFrameDrawn = false
        installSplashScreen().setKeepOnScreenCondition { !firstFrameDrawn }
        window.decorView.post { firstFrameDrawn = true }
        super.onCreate(savedInstanceState)
        // DeviceId 持久化：启动绑定一次（媒体服务器登录/扫描共用）。
        TvMediaServerClient.bindContext(applicationContext)
        // 自带 CA 合并信任：订阅/挂载 https 在老电视上不再握手失败。
        Thread { BundledTrust.installAsDefault(applicationContext) }.start()
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
            .hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        Thread { CacheCleaner.autoClean(applicationContext, isTv = true) }.start()

        qrSubscriptionServer.attachContext(applicationContext)
        // 就绪状态变化（启动成功/失败、停止）切主线程更新 UI；启动前不取
        // currentUrl()，未就绪时 URL 保持为空、只显示错误文案。
        qrSubscriptionServer.onReadyStateChanged = { status ->
            mainHandler.post { applyQrStatus(status) }
        }
        applyQrStatus(qrSubscriptionServer.status())
        window.decorView.postDelayed({
            Thread({
                qrSubscriptionServer.start()
                val status = qrSubscriptionServer.status()
                mainHandler.post { applyQrStatus(status) }
            }, "BuluskyQrStart").start()
        }, 300L)
        // 30 秒刷新以 status()/readyUrl() 为准：就绪才更新二维码（token 过期
        // 轮换后新码上屏、旧码失效），未就绪保持空 URL + 错误文案。
        val qrRefreshRunnable = object : Runnable {
            override fun run() {
                applyQrStatus(qrSubscriptionServer.status())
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
                        color = Color.Transparent
                    ) {
                        CompositionLocalProvider(
                            LocalCrossScreenInputProvider provides crossScreenInputProvider
                        ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                        // 首帧只组合启动页（轻量，默认经典版无光晕 Logo），下一帧再组合重主屏，
                        // 启动页不透明盖在最上层：冷启动不见无 Logo 蓝屏。
                        var splashIntroVisible by remember {
                            mutableStateOf(true)
                        }
                        var contentStarted by remember {
                            mutableStateOf(false)
                        }
                        LaunchedEffect(Unit) {
                            // 主屏重组合延后到启动动画过半，避免抢帧卡图标
                            delay(600L)
                            contentStarted = true
                        }
                        // 启动页硬超时兜底：动画协程异常/被取消时也不许
                        // 永久卡在 Logo 页（大频道表冷启动曾卡 26 秒后退出）。
                        LaunchedEffect(Unit) {
                            delay(4_000L)
                            splashIntroVisible = false
                        }
                        val splashLogoStyle = remember {
                            getSharedPreferences(
                                "bulusky_tv_state",
                                android.content.Context.MODE_PRIVATE
                            ).getString("pref_logo_style", "classic")
                                ?: "classic"
                        }
                        if (contentStarted) {
                        TvLiveExperienceScreen(
                            qrAccessUrl = qrServerUrlState,
                            qrServerReady = qrServerReadyState,
                            qrServerError = qrServerErrorState,
                            onBeginWebImport = { beginWebImport() },
                            onCancelWebImport = { cancelWebImport() },
                            onBeginMountImport = { onMount, onResult ->
                                beginMountImport(onMount, onResult)
                            },
                            onCancelMountImport = { cancelMountImport() },
                            trustedDevicesProvider = { qrSubscriptionServer.trustedSyncDevices() },
                            onRevokeTrustedDevice = { deviceId ->
                                qrSubscriptionServer.revokeTrustedDevice(deviceId)
                            },
                            pairingCodeProvider = {
                                // 未就绪不显示配对码（与二维码同一门控）。
                                if (qrServerReadyState) {
                                    qrSubscriptionServer.activePairingCode()
                                } else "" to 0L
                            },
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
                            registerManageHandlers = { handlers ->
                                manageHandlers = handlers
                            },
                            registerFullscreenCheck = { checker ->
                                isFullscreenLiveMode = checker
                            },
                            showSplashIntro = splashIntroVisible,
                            onSplashFinished = {
                                splashIntroVisible = false
                            },
                            remoteKeyExecutor = { wire -> executeRemoteKey(wire) },
                            registerRemoteHome = { handler ->
                                onRemoteHomeRequest = handler
                            },
                            onRestartQrServer = { onResult ->
                                Thread({
                                    qrSubscriptionServer.stop()
                                    qrSubscriptionServer.start()
                                    val status = qrSubscriptionServer.status()
                                    mainHandler.post {
                                        applyQrStatus(status)
                                        if (status.ready) {
                                            onResult(status.qrContent)
                                        } else {
                                            onResult("")
                                            Toast.makeText(
                                                this@TvMainActivity,
                                                status.errorText ?: "推源服务重启失败，请稍后重试",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    }
                                }, "BuluskyQrRestart").start()
                            }
                        )
                        }
                        pendingSyncConfirmation?.let { pending ->
                            TvSyncConfirmationDialog(
                                request = pending.request,
                                onApprove = { resolveSyncConfirmation(true) },
                                onReject = { resolveSyncConfirmation(false) }
                            )
                        }
                        if (exitHintVisible) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.BottomCenter
                            ) {
                                Box(
                                    modifier = Modifier
                                        .padding(bottom = 56.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(
                                            Color.White.copy(alpha = 0.14f)
                                        )
                                        .padding(
                                            horizontal = 22.dp,
                                            vertical = 10.dp
                                        )
                                ) {
                                    Text(
                                        "再按一次返回键退出 Bulusky",
                                        color = Color.White,
                                        fontSize = 15.sp
                                    )
                                }
                            }
                        }
                        if (splashIntroVisible) {
                            TvSplashIntroOverlay(
                                logoStyle = splashLogoStyle,
                                onFinished = { splashIntroVisible = false }
                            )
                        }
                        }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        // 单例按 owner 计数释放：还有新 Activity 持有时不停止、不清回调，
        // 避免旧实例销毁误杀新实例的扫码服务；最后一个 owner 才真停。
        QrSubscriptionServer.release(this)
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private var centerDownAt = 0L
    private var centerLongFired = false
    private val centerLongRunnable = Runnable {
        // Only mark fired when the handler actually handled it.
        // Previously every 650ms hold (settings, library, keyboard,
        // dialogs) swallowed the key-up, breaking combinedClickable
        // long-click completion and plain click release there.
        centerLongFired = onLongPressCenter?.invoke() == true
    }
    var onLongPressCenter: (() -> Boolean)? = null
    // 返回 true 表示已作跳台数字消费；false 放行给聚焦输入框（搜索框数字归输入）。
    var onDigitKey: ((Int) -> Boolean)? = null
    var onMediaKey: ((Int) -> Unit)? = null
    var imeVisible: () -> Boolean = { false }
    // v17 主屏唤出/搜索键/数字确认回调（沉浸任意键唤出、搜索键直达输入框）。
    var onWakeChrome: (() -> Unit)? = null
    // 播放菜单定版：沉浸态按键分工（确认=菜单/下=选集或频道条/上=信息/左右=快进退），参数为 keyCode 与 repeatCount。
    var onPlaybackKey: ((Int, Int) -> Unit)? = null
    var onSearchKey: (() -> Unit)? = null
    var onConfirmDigit: (() -> Boolean)? = null

    /**
     * 跨屏输入 provider（内置键盘组件消费）：内部调 QrSubscriptionServer
     * 跨屏会话接口并做字段映射；onText 切主线程再更新 UI。
     * 假设服务端接口：createCrossScreenSession(fieldLabel, isPassword, onText)
     * 返回 CrossScreenSessionInfo(qrContent, expiresAtMs, ready, errorText)，
     * cancelCrossScreenSession() 取消；协调者最后对齐。
     */
    val crossScreenInputProvider: CrossScreenInputProvider by lazy {
        object : CrossScreenInputProvider {
            override fun createSession(
                fieldLabel: String,
                isPassword: Boolean,
                onText: (String) -> Unit
            ): CrossScreenSession {
                val info = qrSubscriptionServer.createCrossScreenSession(
                    fieldLabel, isPassword
                ) { text -> mainHandler.post { onText(text) } }
                return CrossScreenSession(
                    qrContent = info.qrContent,
                    expiresAtMs = info.expiresAtMs,
                    ready = info.ready,
                    errorText = info.errorText
                )
            }
            override fun cancelSession() {
                qrSubscriptionServer.cancelCrossScreenSession()
            }
        }
    }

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
                    exitHintVisible = true
                    mainHandler.postDelayed(
                        { exitHintVisible = false }, 2000L
                    )
                    return true
                }
                return super.onKeyDown(keyCode, event)
            }
            KeyEvent.KEYCODE_SEARCH -> {
                if (repeat == 0) onSearchKey?.invoke()
                return true
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_F9 -> {
                if (repeat == 0) {
                    if (isFullscreenLiveMode?.invoke() == true) onWakeChrome?.invoke()
                    else onOpenQrOrSettings?.invoke()
                }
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
                if (repeat == 0 && onConfirmDigit?.invoke() == true) return true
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
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                mainHandler.removeCallbacks(centerLongRunnable)
                // 沉浸隐藏态任意方向键只唤出控制层，不切台/不乱跳；
                // 无焦点非沉浸时左右键切台保留。
                if (isFullscreenLiveMode?.invoke() == true) {
                    onPlaybackKey?.invoke(keyCode, repeat)
                    return true
                }
                if (currentFocus == null &&
                    (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                        keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                ) {
                    onStepChannel?.invoke(
                        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                    )
                    return true
                }
                return super.onKeyDown(keyCode, event)
            }
            KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_INFO,
            KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_PROG_GREEN,
            KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_PROG_BLUE -> {
                if (isFullscreenLiveMode?.invoke() == true) {
                    if (repeat == 0) onWakeChrome?.invoke()
                    return true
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
                if (wasFullscreen) onPlaybackKey?.invoke(KeyEvent.KEYCODE_DPAD_CENTER, 0)
                else onToggleChannelBar?.invoke()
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
    qrServerReady: Boolean = false,
    qrServerError: String? = null,
    onBeginWebImport: () -> Unit = {},
    onCancelWebImport: () -> Unit = {},
    onBeginMountImport: (
        (MountImportRequest) -> String?,
        (MountImportSessionInfo) -> Unit
    ) -> Unit = { _, _ -> },
    onCancelMountImport: () -> Unit = {},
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
    registerManageHandlers: (UnifiedManageHandlers?) -> Unit = {},
    registerFullscreenCheck: (() -> Boolean) -> Unit,
    onRestartQrServer: ((String) -> Unit) -> Unit,
    // 启动层状态由 Activity 根层持有（首帧先上启动页、再组合重主屏），
    // 本屏只消费门控（焦点/返回），不再自带覆盖层。
    showSplashIntro: Boolean = true,
    onSplashFinished: () -> Unit = {},
    // 手机遥控按键执行（Activity 实现 dispatchKeyEvent/音量/主页分发）。
    remoteKeyExecutor: (String) -> String? = { "手机遥控尚未接通" },
    registerRemoteHome: ((() -> Unit)?) -> Unit = {}
) {
    val context = LocalContext.current
    val uiHandler = remember { Handler(Looper.getMainLooper()) }
    val prefs = remember { context.getSharedPreferences("bulusky_tv_state", Context.MODE_PRIVATE) }
    val appVersion = remember { TvOtaInstaller.getAppVersionName(context) }
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    androidx.compose.runtime.SideEffect {
        (context as? TvMainActivity)?.imeVisible = { imeBottom > 0 }
    }
    // 安全模式生效值（TvSafeMode.beginLaunch 已在 onCreate 判定）：
    // 玻璃/刮削/自动播放只压生效值，用户偏好不被改写。
    val safeMode = remember { TvSafeMode.isSafeMode }
    // EPG 缓存隔离：每订阅源一个引擎实例 + 独立缓存目录，键 =
    // 源 id + EPG 地址哈希（源改 EPG 地址自动换新隔离区，旧区按 TTL
    // 清理）；无源归属的频道走 global 引擎（沿用旧 cacheDir/epg，
    // 既有缓存不丢）。单源刷新失败/空结果只影响该源，绝不清空
    // 其它源或该源已有节目单。TTL 内非强制刷新直接复用已加载数据。
    val epgEngines = remember { mutableMapOf<String, EnhancedEpgEngine>() }
    val epgCountsByKey = remember { mutableStateMapOf<String, Int>() }
    val epgUrlBySource = remember { mutableStateMapOf<String, String>() }
    val epgInFlightKeys = remember { mutableSetOf<String>() }
    val epgTtlMs = 6L * 60L * 60L * 1000L
    fun epgKeyFor(sourceId: String, url: String): String {
        if (sourceId.isBlank() || url.isBlank()) return "global"
        val safeId = sourceId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .take(48).ifBlank { "src" }
        val urlHash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(url.trim().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(12)
        return "$safeId-$urlHash"
    }
    fun epgEngineForKey(key: String): EnhancedEpgEngine =
        // 多源并发刷新在后台线程取引擎，注册表访问须同步。
        synchronized(epgEngines) { epgEngines.getOrPut(key) {
            EnhancedEpgEngine(
                if (key == "global") File(context.cacheDir, "epg")
                else File(context.cacheDir, "epg_src/$key")
            )
        } }
    val failoverAggregator = remember { MultiSourceChannelAggregator() }
    // [TvPlaybackMemory] 播放记忆/线路健康/缓冲统计（可移除模块，
    // 删除 TvPlaybackMemory.kt 与本文件全部 [TvPlaybackMemory] 钩子即卸载）。
    val playbackMemory = remember { TvPlaybackMemory(context) }
    val bufferStats = remember { TvBufferStatsCollector() }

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
    // TVBUS 阶段0：控制器+状态（无 SDK/不联网，见 TvBusPhase0.kt）。
    val tvBusController = remember { TvBusController(context) }
    var tvBusStatus by remember { mutableStateOf(tvBusController.status) }
    LaunchedEffect(Unit) {
        tvBusController.setListener { tvBusStatus = it }
        tvBusController.probe()
    }
    var statusNotice by remember {
        mutableStateOf<String?>(
            if (safeMode) {
                "安全模式已启用（近期多次崩溃）：液态玻璃、在线刮削、自动播放已暂停，稳定运行后下次启动自动恢复"
            } else null
        )
    }
    var activeStreamUrl by remember { mutableStateOf<String?>(null) }
    var securityRevealTick by remember { mutableIntStateOf(0) }
    var securitySessionUnlocked by remember { mutableStateOf(false) }
    var digitBuffer by remember { mutableStateOf("") }
    var showChannelMenu by remember { mutableStateOf(false) }
    var chromeVisible by remember { mutableStateOf(true) }
    var lastInteractionAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var deadRouteTick by remember { mutableIntStateOf(0) }
    // 死线路表进程内缓存：isRoutePruned 会被大频道表逐条调用，
    // 绝不能每次都解密+解析 JSON（11199 频道曾把主线程拖到 ANR）。
    var deadRouteCache by remember {
        mutableStateOf<Map<String, LongArray>?>(null)
    }
    var reloadGeneration by remember { mutableIntStateOf(0) }
    val channelListState = rememberLazyListState()
    val menuPressTimes = remember { mutableListOf<Long>() }
    val liveFocusRequester = remember { FocusRequester() }
    val hazeState = rememberHazeState()
    // Throttled: called on every focus move; writing lastInteractionAt
    // (read by hide-timer effects in this root scope) recomposed the
    // whole screen per D-pad repeat step. 250ms still extends the
    // 4s hide timers while navigating.
    fun touchChrome() {
        val now = System.currentTimeMillis()
        if (now - lastInteractionAt >= 250L) lastInteractionAt = now
        if (!chromeVisible) chromeVisible = true
    }
    // 敏感数据加密落盘助手：订阅 URL/历史 URL/收藏 URL/死线路 URL 等经
    // TvCrypto（KeyStore AES-GCM）存 <key>_enc；旧明文读到后迁移并删明文键；
    // 加密失败不回退明文（保留旧密文，调用方提示）。
    // 配置保全：保存前把旧密文备份到 <key>_backup_enc，单次编辑原子提交；
    // 加密失败保留旧密文绝不写明文；读取解密失败回退备份，不返回空覆盖。
    fun putEncryptedPref(key: String, plain: String): Boolean {
        val enc = TvCrypto.encrypt(plain)
        if (enc.isEmpty()) return false
        val prev = prefs.getString(key + "_enc", null)
        val editor = prefs.edit()
        // 主密文已损坏时不得覆盖仍可用的备份；损坏原文转存 corrupt 键保留，
        // 不让恢复保存把原始数据彻底抹掉。
        if (!prev.isNullOrBlank() && prev != enc) {
            if (TvCrypto.decrypt(prev).isNotBlank()) {
                editor.putString(key + "_backup_enc", prev)
            } else if (prefs.getString(key + "_corrupt_enc", null).isNullOrBlank()) {
                editor.putString(key + "_corrupt_enc", prev)
            }
        }
        // commit 同步落盘：电视断电/进程被杀时 apply 异步写会丢最后一次保存。
        if (!editor.putString(key + "_enc", enc).remove(key).commit()) return false
        return TvCrypto.decrypt(prefs.getString(key + "_enc", null) ?: "") == plain
    }
    fun getEncryptedPref(key: String): String? {
        val enc = prefs.getString(key + "_enc", null)
        if (!enc.isNullOrBlank()) {
            TvCrypto.decrypt(enc).takeIf { it.isNotBlank() }?.let { return it }
            val backup = prefs.getString(key + "_backup_enc", null)
            if (!backup.isNullOrBlank()) {
                TvCrypto.decrypt(backup).takeIf { it.isNotBlank() }?.let { return it }
            }
            return null
        }
        val legacy = prefs.getString(key, null) ?: return null
        if (legacy.isNotBlank()) putEncryptedPref(key, legacy)
        return legacy
    }
    // 状态文案脱敏：地址/令牌/账号参数永不进 Toast/状态行/AI 提示词/诊断页。
    fun sanitizeNotice(raw: String): String = raw
        .replace(Regex("https?://\\S+"), "[地址已隐藏]")
        .replace(Regex("(?i)(token|password|passwd|username|api[_-]?key)=[^&\\s]+"), "$1=[已隐藏]")
        .take(160)

    /**
     * 播放启动异常脱敏落盘（与影视库 tvAppendLibraryErrorLog 同口径）：
     * 只记异常类与堆栈帧，Error 只记类型名，防地址/凭据入日志；
     * 落盘本身失败绝不二次崩溃。未捕获异常另由 onCreate 已装的
     * LocalCrashReporter 全局处理器落盘后交回系统。
     */
    fun logPlaybackStartFailure(where: String, err: Throwable) {
        val logged = if (err is Exception) err
            else RuntimeException(err.javaClass.simpleName)
        runCatching {
            LocalCrashReporter.append(context.filesDir, where, logged)
        }
    }

    fun deadRouteMap(): MutableMap<String, LongArray> {
        deadRouteCache?.let { cached ->
            return cached.mapValues { it.value.clone() }.toMutableMap()
        }
        val raw = getEncryptedPref("dead_routes_json")
        if (raw == null) {
            deadRouteCache = emptyMap()
            return mutableMapOf()
        }
        val out = mutableMapOf<String, LongArray>()
        runCatching {
            val obj = JSONObject(raw)
            obj.keys().forEach { k ->
                val a = obj.getJSONArray(k)
                out[k] = longArrayOf(a.optLong(0), a.optLong(1))
            }
        }
        deadRouteCache = out.mapValues { it.value.clone() }
        return out
    }
    fun saveDeadRouteMap(m: Map<String, LongArray>) {
        deadRouteCache = m.mapValues { it.value.clone() }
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
    var autoPlayNext by remember {
        mutableStateOf(prefs.getBoolean("pref_auto_play_next", true) && !safeMode)
    }
    var autoSkipIntroOutro by remember { mutableStateOf(prefs.getBoolean("pref_auto_skip_intro_outro", false)) }
    var defaultResolution by remember { mutableStateOf(prefs.getString("pref_default_resolution", "自动") ?: "自动") }
    var defaultPlaybackSpeed by remember { mutableFloatStateOf(prefs.getFloat("pref_default_speed", 1.0f)) }
    var hdrPassthrough by remember { mutableStateOf(prefs.getBoolean("pref_hdr_passthrough", true)) }
    var autoFailover by remember { mutableStateOf(true) } // 内部默认强制开，忽略旧偏好
    var useUpdateMirror by remember { mutableStateOf(prefs.getBoolean("pref_update_mirror", true)) }
    // 手机推送安装开关（默认关）：与 ApkPushSettings 同一 pref，电视设置里切换。
    var apkPushEnabled by remember {
        mutableStateOf(prefs.getBoolean(ApkPushSettings.PREF_KEY, false))
    }
    // 高级兼容（bulusky_compat，播放器/拉取层同读）：硬解解码器、
    // GitHub 代理、DNS、RTSP 传输。
    val compatPrefs = remember {
        context.getSharedPreferences("bulusky_compat", Context.MODE_PRIVATE)
    }
    var hwDecoderName by remember {
        mutableStateOf(compatPrefs.getString("pref_hw_decoder", "") ?: "")
    }
    val hwDecoderOptions = remember {
        Media3PlayerAdapter.listHardwareVideoDecoders()
    }
    var githubProxyMode by remember {
        mutableStateOf(
            compatPrefs.getString("pref_github_proxy", null)
                ?: if (useUpdateMirror) "ghfast" else "direct")
    }
    var githubProxyCustom by remember {
        mutableStateOf(
            compatPrefs.getString("pref_github_proxy_custom", "") ?: "")
    }
    var dnsMode by remember {
        mutableStateOf(compatPrefs.getString("pref_dns_mode", "system") ?: "system")
    }
    var rtspTcp by remember {
        mutableStateOf(compatPrefs.getBoolean("pref_rtsp_tcp", true))
    }
    fun saveCompatProxy(mode: String, custom: String = githubProxyCustom) {
        githubProxyMode = mode
        githubProxyCustom = custom
        useUpdateMirror = mode != "direct"
        compatPrefs.edit().putString("pref_github_proxy", mode)
            .putString("pref_github_proxy_custom", custom).apply()
        prefs.edit().putBoolean("pref_update_mirror", useUpdateMirror).apply()
    }
    var pinLockEnabled by remember { mutableStateOf(TvPinLockManager.isEnabled(context)) }
    var cacheSizeBytes by remember { mutableLongStateOf(CacheCleaner.getCacheSizeBytes(context)) }
    var epgUrl by remember { mutableStateOf(getEncryptedPref("pref_epg_url") ?: "https://epg.112114.xyz/pp.xml.gz") }
    var epgProgramCount by remember { mutableIntStateOf(0) }
    var epgRefreshing by remember { mutableStateOf(false) }
    var epgRefreshTick by remember { mutableIntStateOf(0) }
    // Windows 基线同步参数
    var subAutoUpdate by remember { mutableStateOf(true) } // 内部默认强制开，忽略旧偏好
    var subIntervalHours by remember { mutableIntStateOf(prefs.getInt("pref_sub_interval_hours", 6)) }
    var subLastUpdateTs by remember { mutableLongStateOf(prefs.getLong("pref_sub_last_update_ts", 0L)) }
    var mergeChannels by remember { mutableStateOf(true) } // 内部默认强制开，忽略旧偏好
    var deadRoutePrune by remember { mutableStateOf(true) } // 内部默认强制开，忽略旧偏好
    var decodeMode by remember {
        mutableStateOf(
            context.getSharedPreferences("bulusky_decode", Context.MODE_PRIVATE)
                .getString("pref_decode_mode", "smart") ?: "smart"
        )
    }
    var glassMode by remember { mutableStateOf(prefs.getString("pref_glass_mode", "glass") ?: "glass") }
    var glassStrength by remember { mutableIntStateOf(prefs.getInt("pref_glass_strength", 60)) }
    // Logo 风格：classic=经典版（默认，无光晕素材）/ galaxy=星空版（素材自带辉光，设置里可选）。
    var logoStyle by remember { mutableStateOf(prefs.getString("pref_logo_style", "classic") ?: "classic") }
    var hoverPreview by remember { mutableStateOf(true) } // 内部默认强制开，忽略旧偏好
    var remoteNumberJump by remember { mutableStateOf(true) } // 内部默认强制开，忽略旧偏好
    var remoteWrap by remember { mutableStateOf(true) } // 内部默认强制开，忽略旧偏好
    LaunchedEffect(Unit) {
        prefs.edit()
            .putBoolean("pref_auto_failover", true)
            .putBoolean("pref_merge_channels", true)
            .putBoolean("pref_dead_route_prune", true)
            .putBoolean("pref_hover_preview", true)
            .putBoolean("pref_remote_number_jump", true)
            .putBoolean("pref_remote_wrap", true)
            .putBoolean("pref_sub_auto_update", true)
            .apply()
    }
    var aiConfig by remember { mutableStateOf(com.bulusky.tv.tv.ai.BuluskyAIConfig.load(context)) }
    // 在线刮削状态（引擎在 TvMetadataScraper；此处只承载开关/密钥有无/状态文案）。
    var scrapeEnabled by remember {
        mutableStateOf(TvMetadataScraper.isEnabled(context) && !safeMode)
    }
    var tmdbHasUserKey by remember { mutableStateOf(TvMetadataScraper.hasUserKey(context)) }
    var scrapeStatusText by remember { mutableStateOf(TvMetadataScraper.statusText(context)) }
    LaunchedEffect(activeTab) {
        // 设置页停留期间每 2 秒刷新刮削进度；离开即停。
        while (activeTab == TvTopTab.SETTINGS) {
            scrapeStatusText = TvMetadataScraper.statusText(context)
            delay(2000L)
        }
    }
    var aiBusy by remember { mutableStateOf(false) }
    var aiPanelTitle by remember { mutableStateOf("") }
    var aiPanelText by remember { mutableStateOf<String?>(null) }
    var mountManagerRequested by remember { mutableStateOf(false) }
    var libraryBackTick by remember { mutableIntStateOf(0) }
    var settingsBackTick by remember { mutableIntStateOf(0) }
    var settingsSubPageOpen by remember { mutableStateOf(false) }
    var initialLoadDone by remember { mutableStateOf(false) }
    // 冷启动自动起播门控：启动页结束且频道表稳定后再拉流，
    // 避免大表发布、列表组合与解码器初始化同帧抢内存。
    var liveAutoplayReady by remember { mutableStateOf(false) }
    var focusedChannelIndex by remember { mutableIntStateOf(-1) }
    val uiModeNight = (LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    val effectiveGlass = !safeMode && when (glassMode) {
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
    // 频道表版本计数：remember 键用它，禁止 allChannels.toList()
    // 每帧拷贝+11199 条等值比较（遥控迟钝实锤）。
    var channelsVersion by remember { mutableIntStateOf(0) }
    // 原始频道表（订阅解析原样，用户覆盖不写回此表）；allChannels 为覆盖
    // 生效后的展示表。刷新只替换 rawChannels 再重新套覆盖，覆盖不被冲掉。
    val rawChannels = remember { mutableStateListOf<TvChannelItem>() }
    // 设置页频道管理/挂载条目（稳定列表实例，回调后以新列表整体更新）。
    var channelEntriesState by remember { mutableStateOf<List<PandaChannelEntry>>(emptyList()) }
    var managerSourceId by remember { mutableStateOf("") }
    var mountEntriesState by remember { mutableStateOf<List<PandaMountEntry>>(emptyList()) }
    // 设置页挂载类型直达与兜底幂等：类型/扫码先行处理后短时抑制紧随的
    // onOpenMountManager 兜底调用，避免重复打开或扫码页被挂载管理覆盖。
    var pendingMountType by remember { mutableStateOf<String?>(null) }
    var pendingEditMountId by remember { mutableStateOf<String?>(null) }
    var pendingSettingsCategory by remember { mutableStateOf<String?>(null) }
    var settingsLocateTick by remember { mutableIntStateOf(0) }
    var suppressMountFallbackUntil by remember { mutableLongStateOf(0L) }
    var webImportActive by remember { mutableStateOf(false) }
    var mountImportActive by remember { mutableStateOf(false) }
    // 频道管理条目 id -> 稳定键（回调定位覆盖记录）；停用源的频道数据缓存。
    val channelEntryKeyMap = remember { mutableMapOf<String, String>() }
    var channelOverridesCache by remember {
        mutableStateOf<Map<String, TvChannelOverride>?>(null)
    }
    val managerChannelCache = remember { mutableMapOf<String, List<TvChannelItem>>() }
    // WebDAV 目录缓存跨扫描复用（ETag/修改时间校验，进程内）。
    val webDavDirCache = TvWebDavSharedCache.cache
    // 请求被拒（403/428）计数：首次换 UA 重试不记死线路，再次被拒才换线。
    val rejectedRouteCounts = remember { mutableMapOf<String, Int>() }
    val favoriteIds = remember { mutableStateListOf<String>() }
    val watchHistory = remember { mutableStateListOf<String>() }
    val searchHistory = remember { mutableStateListOf<String>() }
    // 历史明细/影视收藏/挂载条目缓存（搜索搜挂载、收藏页继续观看+喜欢影片）
    val historyEntries = remember { mutableStateListOf<TvHistoryEntry>() }
    val filmFavorites = remember { mutableStateListOf<TvMediaItem>() }
    var libraryItemsCache by remember { mutableStateOf<List<TvMediaItem>>(emptyList()) }
    var libraryScanning by remember { mutableStateOf(false) }
    var searchSort by remember { mutableStateOf("最新更新") }
    var searchCategory by remember { mutableStateOf("全部") }
    var searchGenre by remember { mutableStateOf("全部") }
    var searchRegion by remember { mutableStateOf("全部") }
    var searchYear by remember { mutableStateOf("全部") }
    var searchKeyboardOpen by remember { mutableStateOf(false) }
    var searchInputFocused by remember { mutableStateOf(false) }
    val searchInputFocus = remember { FocusRequester() }
    val searchFirstFilterFocus = remember { FocusRequester() }
    val searchLastFilterFocus = remember { FocusRequester() }
    val searchPosterFocus = remember { FocusRequester() }
    val favFirstFocus = remember { FocusRequester() }
    val searchTabFocus = remember { FocusRequester() }
    var lastSearchReturnFocus by remember { mutableStateOf<FocusRequester?>(null) }
    // 点播播放器状态（与直播沉浸分离：vodItem 非空即点播控制层）。
    var vodItem by remember { mutableStateOf<TvMediaItem?>(null) }
    var vodEpisodeTitle by remember { mutableStateOf<String?>(null) }
    var vodControlsVisible by remember { mutableStateOf(true) }
    var vodMenu by remember { mutableStateOf<String?>(null) }
    var vodEpisodeStripVisible by remember { mutableStateOf(false) }
    var vodSeekOverlayText by remember { mutableStateOf<String?>(null) }
    var vodLoopEnabled by remember { mutableStateOf(false) }
    var vodSleepMinutes by remember { mutableIntStateOf(0) }
    var vodShowStats by remember { mutableStateOf(false) }
    var vodPositionMs by remember { mutableLongStateOf(0L) }
    var vodDurationMs by remember { mutableLongStateOf(0L) }
    var vodBufferedMs by remember { mutableLongStateOf(0L) }
    var vodPlaying by remember { mutableStateOf(false) }
    var vodSpeed by remember { mutableFloatStateOf(1.0f) }
    var vodClockText by remember { mutableStateOf("") }
    var vodResizeIndex by remember { mutableIntStateOf(0) }
    var vodTrackOptions by remember { mutableStateOf<List<TvTrackOption>>(emptyList()) }
    var vodVideoTrackOptions by remember { mutableStateOf<List<TvTrackOption>>(emptyList()) }
    val vodPlayFocus = remember { FocusRequester() }
    val vodProgressFocus = remember { FocusRequester() }
    // 直播全屏控制层状态（与选台栏 showOverlayBar 分开：OK 唤出控制层，
    // 选台栏可由控制层「选台」钮开关；面板 liveMenu 取值
    // subtitle/audio/speed/line，返回键先关面板、再收控制层、再退全屏）。
    var liveControlsVisible by remember { mutableStateOf(false) }
    var liveMenu by remember { mutableStateOf<String?>(null) }
    var liveShowStats by remember { mutableStateOf(false) }
    var livePlaying by remember { mutableStateOf(false) }
    var liveSpeed by remember { mutableFloatStateOf(1.0f) }
    var livePositionMs by remember { mutableLongStateOf(0L) }
    var liveBufferedMs by remember { mutableLongStateOf(0L) }
    var liveTrackOptions by remember {
        mutableStateOf<List<TvTrackOption>>(emptyList())
    }
    var liveVideoTrackOptions by remember {
        mutableStateOf<List<TvTrackOption>>(emptyList())
    }
    val livePlayFocus = remember { FocusRequester() }
    val liveMenuFirstFocus = remember { FocusRequester() }
    // 画质档位/缓冲：读设置页定版键（协调者对齐键名），旧 defaultResolution 兼容。
    var qualityTierText by remember {
        mutableStateOf(
            prefs.getString("pref_quality_tier", null)
                ?: prefs.getString("pref_playback_quality", null)
                ?: prefs.getString("pref_default_resolution", "自动") ?: "自动"
        )
    }
    var bufferModeText by remember {
        mutableStateOf(
            (prefs.getString("pref_playback_buffer", null)
                ?: prefs.getString("pref_buffer_mode", "均衡") ?: "均衡")
                .takeIf { it in listOf("低延迟", "均衡", "流畅") } ?: "均衡"
        )
    }
    var manualRouteUrl by remember { mutableStateOf<String?>(null) }
    // 线路测速：结果变化 tick（菜单标签刷新）与在途探测任务（切台取消）。
    var routeSpeedTick by remember { mutableIntStateOf(0) }
    var routeProbeJob by remember { mutableStateOf<Job?>(null) }
    var subscriptionsLoadFailed by remember { mutableStateOf(false) }
    // 每源最近一次拉取/解析失败分类（设置页订阅行与直播空状态真展示，
    // 旧逻辑只写 statusNotice，而它只在直播浮层渲染，设置页添加失败无感知）。
    val subscriptionLastErrors = remember { mutableStateMapOf<String, String>() }
    // 磁盘订阅是否已载入内存：未载入前任何保存都禁止（扫码同步回调可能
    // 先于初始加载触发，只含同步源的内存表会覆盖磁盘已有订阅）。
    var subscriptionsLoadedFromDisk by remember { mutableStateOf(false) }
    var historyLoadFailed by remember { mutableStateOf(false) }
    var filmFavoritesLoadFailed by remember { mutableStateOf(false) }
    var channelOverridesLoadFailed by remember { mutableStateOf(false) }
    val sourceRefreshGen = remember { mutableMapOf<String, Int>() }
    val sourceAutoAttemptMs = remember { mutableMapOf<String, Long>() }
    var tabPausedPlayback by remember { mutableStateOf(false) }
    var playNextEpisodeRef by remember { mutableStateOf<(() -> Boolean)?>(null) }
    var libraryDetailItem by remember { mutableStateOf<TvMediaItem?>(null) }
    var diagnosticMount by remember { mutableStateOf<TvMount?>(null) }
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
    // Real current focus (cleared on blur), unlike the last-focused
    // memory above. Restore verification checks this, not the
    // requestFocus() return value.
    var mainRealFocusedKey by remember { mutableStateOf<String?>(null) }
    fun realFocusTracker(key: String): Modifier =
        Modifier.onFocusChanged {
            if (it.hasFocus) mainRealFocusedKey = key
            else if (mainRealFocusedKey == key) mainRealFocusedKey = null
        }
    val channelCardFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val filmCardFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    var mainOverlayWasOpen by remember { mutableStateOf(false) }

    val playerAdapter = remember {
        adapterFactory { errMsg ->
            uiHandler.post { statusNotice = "播放提示：" + sanitizeNotice(errMsg) }
        }
    }
    // 重启后把落盘缓冲档灌回适配器（否则只在设置页切换时才生效）。
    LaunchedEffect(Unit) { playerAdapter.setBufferMode(bufferModeText) }
    val capability = remember { playerAdapter.probeVideoCapability() }
    val deviceInfo = remember { AndroidDeviceDetector.detect(Platform.ANDROID_TV, appVersion, 1) }

    // 生效分组：显示分组优先，缺失/占位时回退源 group-title；
    // 两者皆无返回空（归「未分类」）。分类表与筛选共用同一口径，
    // 禁止一处看 group、一处看 groupTitle 导致分类有按钮点开为空。
    fun tvEffectiveGroup(ch: TvChannelItem): String {
        // 显示名归一：内部/英文枚举不露给用户（Undefined 等归未分类，
        // General/News/Entertainment 等映射中文并合并计数）；原始
        // group-title 保留在数据层不改写。仅整串精确匹配，不动用户
        // 自定义分组名。
        val uiLanguage = TvLanguage.resolved(context)
        fun normalize(v: String): String =
            TvLanguage.localizeCategory(v, uiLanguage)
        fun real(v: String?): String = v?.trim()?.takeIf {
            it.isNotEmpty() && it != "默认分组" && it != "全部频道" &&
                it != "未分类"
        }?.let { normalize(it) }.orEmpty()
        return real(ch.group).ifEmpty { real(ch.groupTitle) }
    }
    fun fixedCategoryOf(ch: TvChannelItem): Set<String> {
        val t = (tvEffectiveGroup(ch) + " " + ch.name).lowercase()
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

    // 分类以订阅真实 group-title 为准（按频道数降序），无真实分组时
    // 回退固定关键词分类；「未分类」只在确有无分组频道时出现。
    val categories = remember(channelsVersion) {
        val realGroups = allChannels.map { tvEffectiveGroup(it) }
            .filter { it.isNotEmpty() }
            .groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.map { it.key }
        val hasUngrouped = allChannels.any { tvEffectiveGroup(it).isEmpty() }
        if (realGroups.isEmpty()) {
            // 无真实分组只列确有频道命中的固定分类，禁止一排空按钮；
            // 无分组频道归「未分类」保证点开必有频道。
            val hitFixed = listOf(
                "国家", "语言", "电影", "体育", "新闻", "少儿", "时尚旅游"
            ).filter { cat ->
                allChannels.any { fixedCategoryOf(it).contains(cat) }
            }
            listOf("全部") + hitFixed +
                if (hasUngrouped) listOf("未分类") else emptyList()
        } else {
            listOf("全部") + realGroups.take(40) +
                if (hasUngrouped) listOf("未分类") else emptyList()
        }
    }

    // 线路索引：频道表发布时一次建好。旧 routesFor 每次全表扫
    // 11204 条且逐条克隆死线路表，台卡组合/选线/菜单反复调用
    // 在主线程抢 CPU，是直播列表与起播变卡的实锤嫌疑之一。
    // Was routeCountsFor(allChannels) inline at both bottom-bar call
    // sites: O(channel table) groupBy on every root recomposition,
    // i.e. every focus move.
    val routeCounts = remember(channelsVersion) {
        routeCountsFor(allChannels)
    }
    // Settings state construction ran these over the full channel
    // table on every root recomposition while in settings.
    val availableGroupsCached = remember(channelsVersion) {
        allChannels.map { it.group }.distinct().sorted()
    }
    val deadRouteCountCached = remember(deadRouteTick) {
        deadRouteMap().count { it.value[0] >= 3 }
    }
    val routesByKey = remember(channelsVersion) {
        allChannels.groupBy { ch ->
            ch.routeKeyOverride.ifBlank { ch.tvgId.ifBlank { ch.name }.lowercase() }
        }.mapValues { (_, list) -> list.distinctBy { it.url } }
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
        val text = (tvEffectiveGroup(ch) + " " + ch.name).lowercase()
        return keywords.any { text.contains(it) }
    }
    val tvSubOptions = remember(selectedCategory, channelsVersion) {
        val table = tvSubKeywords[selectedCategory].orEmpty()
        table.filter { (_, keywords) ->
            allChannels.any { ch ->
                val text = (tvEffectiveGroup(ch) + " " + ch.name).lowercase()
                keywords.any { text.contains(it) }
            }
        }.map { it.first }
    }

    // remember 键含内容指纹（频道/收藏/自定义分组列表本身，data class 等值比较），
    // 静默刷新同数内容变化、收藏/受保护同数变化都会重算，不再显示陈旧列表。
    val displayedChannels = remember(
        activeTab, selectedCategory, selectedSubCategory, searchQuery,
        channelsVersion, favoriteIds, pinLockEnabled, securitySessionUnlocked,
        customLockedGroups, deadRouteTick, mergeChannels
    ) {
        // 大频道表只做 O(n) 预计算：逐条读偏好/解密/全表扫描是
        // 11199 频道主页卡死自动退出的主因之一。
        val pruneEnabled = prefs.getBoolean("pref_dead_route_prune", true)
        val nowMs = System.currentTimeMillis()
        val prunedUrls = if (!pruneEnabled) emptySet() else {
            deadRouteMap().entries
                .filter { it.value[0] >= 3 && nowMs < it.value[1] }
                .map { it.key }.toSet()
        }
        fun routeKeyOf(ch: TvChannelItem): String =
            ch.routeKeyOverride.ifBlank { ch.tvgId.ifBlank { ch.name } }
        val aliveRouteKeys = allChannels
            .filter { it.url !in prunedUrls }
            .map { routeKeyOf(it) }.toSet()
        val sensitiveRegex = Regex(
            "(?i)(成人|18\\+|福利|午夜|情色|伦理|adult|nsfw|xxx)"
        )
        fun isProtected(ch: TvChannelItem): Boolean {
            if (!pinLockEnabled) return false
            val group = ch.group.trim()
            if (group.isNotEmpty() && group != "全部频道" &&
                (customLockedGroups.contains(group) ||
                    sensitiveRegex.containsMatchIn(group))
            ) return true
            val name = ch.name.trim()
            return name.isNotEmpty() && sensitiveRegex.containsMatchIn(name)
        }
        fun isAllowed(ch: TvChannelItem): Boolean {
            if (isProtected(ch) &&
                !(activeTab == TvTopTab.LIVE && securitySessionUnlocked)
            ) return false
            if (ch.url in prunedUrls && routeKeyOf(ch) in aliveRouteKeys) {
                return false
            }
            return true
        }
        when (activeTab) {
            TvTopTab.FAVORITES -> allChannels.filter { favoriteIds.contains(it.id) && isAllowed(it) }
            TvTopTab.SEARCH -> {
                val q = searchQuery.trim()
                if (q.isEmpty()) allChannels.filter { isAllowed(it) }
                else allChannels.filter {
                    isAllowed(it) && (TvPinyin.matches(it.name, q) || TvPinyin.matches(it.group, q))
                }
            }
            else -> when {
                selectedCategory == "全部" -> allChannels.filter { isAllowed(it) }
                // 二级钻取命中的频道即使一级关键词未命中也纳入（真实名/分组归类）
                selectedSubCategory.isNotBlank() -> allChannels.filter {
                    isAllowed(it) && matchesTvSubFilter(selectedCategory, selectedSubCategory, it)
                }
                selectedCategory == "未分类" -> allChannels.filter {
                    isAllowed(it) && tvEffectiveGroup(it).isEmpty()
                }
                allChannels.any { tvEffectiveGroup(it) == selectedCategory } ->
                    allChannels.filter {
                        isAllowed(it) &&
                            tvEffectiveGroup(it) == selectedCategory
                    }
                else -> allChannels.filter { isAllowed(it) && fixedCategoryOf(it).contains(selectedCategory) }
            }
        }.let { list ->
            if (!mergeChannels) list else {
                // 同名/tvg-id 合并为一行（其余线路走备用线路切换），保留首条
                val seen = HashSet<String>()
                list.filter { ch ->
                    val key = ch.routeKeyOverride.ifBlank {
                        ch.tvgId.ifBlank { ch.name }.lowercase()
                    }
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
    // 安全模式下即使同步/设置改回 autoPlayNext，生效值仍为关。
    val latestAutoPlayNext by rememberUpdatedState(autoPlayNext && !safeMode)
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
    val latestVodItem by rememberUpdatedState(vodItem)
    val latestVodMenu by rememberUpdatedState(vodMenu)
    val latestVodControlsVisible by rememberUpdatedState(vodControlsVisible)
    val latestVodEpisodeStripVisible by rememberUpdatedState(vodEpisodeStripVisible)
    val latestLiveMenu by rememberUpdatedState(liveMenu)
    val latestLiveControlsVisible by rememberUpdatedState(liveControlsVisible)
    val latestSearchKeyboardOpen by rememberUpdatedState(searchKeyboardOpen)
    val latestSearchInputFocused by rememberUpdatedState(searchInputFocused)
    val latestShowSplashIntro by rememberUpdatedState(showSplashIntro)

    /**
     * 按频道所属订阅源隔离查询 EPG：优先该源自己的引擎（已加载才用），
     * 该源无 EPG/未加载/刷新失败时退回 global 引擎；两者皆无数据返回
     * 空表，不编造。单源失败绝不影响其它源的查询结果。
     */
    fun epgLookup(ch: TvChannelItem) = run {
        val sourceUrl = epgUrlBySource[ch.sourceId]
            ?: subscriptions.firstOrNull { it.id == ch.sourceId }?.epgUrl
            ?: ""
        val sourceKey = epgKeyFor(ch.sourceId, sourceUrl)
        val key = when {
            sourceKey != "global" && (epgCountsByKey[sourceKey] ?: 0) > 0 -> sourceKey
            (epgCountsByKey["global"] ?: 0) > 0 -> "global"
            else -> null
        }
        if (key == null) emptyList()
        else epgEngineForKey(key).lookup(ch.tvgId.ifBlank { null }, ch.name)
    }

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
            // XMLTV 时区偏移（如 +0800）必须解析，跨时区节目不错位；无偏移按本地。
            val offsetMatch = XMLTV_OFFSET_REGEX
                .find(raw.substring(digits.length))
            val zone = if (offsetMatch != null) {
                val sign = if (offsetMatch.groupValues[1] == "-") -1 else 1
                val offsetMs = sign * (offsetMatch.groupValues[2].toInt() * 60 +
                    offsetMatch.groupValues[3].toInt()) * 60_000
                java.util.SimpleTimeZone(offsetMs, "XMLTV")
            } else java.util.TimeZone.getDefault()
            val cal = java.util.GregorianCalendar(zone)
            cal.set(year, month, day, hour, min, sec)
            cal.set(java.util.Calendar.MILLISECOND, 0)
            cal.timeInMillis
        }.getOrNull()
    }

    // EPG per-channel cache (1-minute bucket): card composition used
    // to re-run lookup + parse every programme timestamp (Regex +
    // GregorianCalendar each) twice per visible card on every focus
    // move. Cache key includes epgRefreshTick via remember below.
    val epgInfoCache = remember(epgRefreshTick) {
        mutableMapOf<String, Triple<String, String, Float?>>()
    }
    fun epgNowNext(ch: TvChannelItem): Triple<String, String, Float?> {
        val bucket = System.currentTimeMillis() / 60_000L
        val cacheKey = ch.id + "|" + bucket
        epgInfoCache[cacheKey]?.let { return it }
        val progs = epgLookup(ch)
        if (progs.isEmpty()) {
            val empty = Triple("", "", null)
            epgInfoCache[cacheKey] = empty
            return empty
        }
        val nowMs = System.currentTimeMillis()
        var current = ""
        var next = ""
        var progress: Float? = null
        for (prog in progs) {
            val st = parseXmltvEpochMs(prog.start) ?: continue
            val en = parseXmltvEpochMs(prog.stop) ?: continue
            if (nowMs in st until en) {
                current = prog.title
                if (en > st) progress =
                    ((nowMs - st).toFloat() / (en - st).toFloat()).coerceIn(0f, 1f)
            } else if (st > nowMs && next.isEmpty()) {
                next = prog.title
            }
        }
        val result = Triple(current, next, progress)
        if (epgInfoCache.size > 512) epgInfoCache.clear()
        epgInfoCache[cacheKey] = result
        return result
    }

    val currentEpgTitle = remember(activeChannel?.id, activeChannel?.name, epgRefreshTick) {
        if (activeChannel == null) {
            null
        } else {
            val (current, next, _) = epgNowNext(activeChannel)
            when {
                current.isNotBlank() && next.isNotBlank() ->
                    "$current → 下一档：$next"
                current.isNotBlank() -> current
                next.isNotBlank() -> "即将播出：$next"
                else -> epgLookup(activeChannel).firstOrNull()?.title
            }
        }
    }

    fun epgTextFor(ch: TvChannelItem): String {
        val (current, next, _) = epgNowNext(ch)
        return when {
            current.isNotBlank() && next.isNotBlank() ->
                "正在播：$current · 下一档：$next"
            current.isNotBlank() -> "正在播：$current"
            next.isNotBlank() -> "即将播出：$next"
            else -> ""
        }
    }
    fun epgProgressFor(ch: TvChannelItem): Float? = epgNowNext(ch).third

    LaunchedEffect(activeChannel?.id, activeStreamUrl, autoSkipIntroOutro, autoPlayNext) {
        playerAdapter.setOnAutoSkipNext {
            // 片尾跳过：点播走下一集，直播才切频道（不冒充下一集）。
            if (latestAutoPlayNext && playNextEpisodeRef?.invoke() != true &&
                latestDirectPlaybackUrl == null
            ) {
                val channels = latestDisplayedChannels
                if (channels.size > 1) {
                    currentChannelIndex =
                        (latestCurrentChannelIndex + 1) % channels.size
                }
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

    /**
     * 订阅持久化门禁：
     * - 初始加载完成前禁止保存（内存空表覆盖磁盘是「订阅疑似丢失」主因之一）；
     * - 加载失败且内存为空禁止覆盖；加载失败后新增恢复时，损坏原文先转存
     *   corrupt 键，备份不被坏数据覆盖；
     * - 空列表写回需显式 allowEmpty（用户删光），否则磁盘非空时拦截；
     * - 保存前备份上一版可解密密文，commit 同步落盘并回读校验。
     */
    fun persistSubscriptions(allowEmpty: Boolean = false) {
        if (!subscriptionsLoadedFromDisk) return
        if (subscriptionsLoadFailed && subscriptions.isEmpty()) return
        val prevEnc = prefs.getString("subscriptions_json_enc", null)
        val prevPlain = prevEnc?.takeIf { it.isNotBlank() }
            ?.let { TvCrypto.decrypt(it) }?.takeIf { it.isNotBlank() }
        if (subscriptions.isEmpty() && !allowEmpty && prevPlain != null) {
            val prevCount = runCatching { JSONArray(prevPlain).length() }
                .getOrDefault(0)
            if (prevCount > 0) {
                statusNotice = "已阻止以空列表覆盖已有 $prevCount 个订阅源"
                return
            }
        }
        val arr = JSONArray()
        subscriptions.forEach { sub ->
            arr.put(
                JSONObject()
                    .put("id", sub.id)
                    .put("name", sub.name)
                    .put("url", sub.url)
                    .put("enabled", sub.enabled)
                    .put("isVod", sub.isVod)
                    .put("epgUrl", sub.epgUrl)
                    .put("autoUpdate", sub.autoUpdate)
                    .put("intervalHours", sub.intervalHours)
                    .put("lastUpdateTs", sub.lastUpdateTs)
            )
        }
        val enc = TvCrypto.encrypt(arr.toString())
        if (enc.isEmpty()) {
            statusNotice = "订阅保存失败：加密不可用，已保留原有订阅"
            return
        }
        val editor = prefs.edit()
        if (!prevEnc.isNullOrBlank() && prevEnc != enc) {
            if (prevPlain != null) {
                editor.putString("subscriptions_json_backup_enc", prevEnc)
            } else if (
                prefs.getString("subscriptions_json_corrupt_enc", null).isNullOrBlank()
            ) {
                editor.putString("subscriptions_json_corrupt_enc", prevEnc)
            }
        }
        val committed = editor.putString("subscriptions_json_enc", enc)
            .remove("subscriptions_json")
            .remove("subscriptions_json_backup")
            .commit()
        val readBack = prefs.getString("subscriptions_json_enc", null)
            ?.let { TvCrypto.decrypt(it) }
        if (!committed || readBack != arr.toString()) {
            statusNotice = "订阅保存失败：写入未确认，已保留原有订阅备份"
        }
    }

    fun persistFavorites() {
        val prev = prefs.getStringSet("favorite_ids", null)
        val editor = prefs.edit()
        if (favoriteIds.isEmpty()) {
            editor.remove("favorite_ids_backup")
        } else if (!prev.isNullOrEmpty()) {
            editor.putStringSet("favorite_ids_backup", prev)
        }
        editor.putStringSet("favorite_ids", favoriteIds.toSet()).apply()
    }

    fun persistStringList(key: String, list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        putEncryptedPref(key, arr.toString())
    }

    fun persistHistoryDetail() {
        // 加载损坏时禁止保存覆盖（显式清空会先清标志）。
        if (historyLoadFailed) return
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
        if (tvIsProtectedItem(context, item)) return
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
        if (filmFavoritesLoadFailed) return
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

    // Index once per library publish: rehydratedFilm and favorites
    // cards previously linear-scanned tens of thousands of items
    // per visible card on every recomposition.
    val libraryById = remember(
        System.identityHashCode(libraryItemsCache),
        libraryItemsCache.size
    ) { libraryItemsCache.associateBy { it.id } }
    fun rehydratedFilm(item: TvMediaItem): TvMediaItem =
        libraryById[item.id] ?: item

    fun loadHistoryAndFilmFavorites() {
        val detailRaw = getEncryptedPref("watch_history_detail_json")
        if (detailRaw == null &&
            !prefs.getString("watch_history_detail_json_enc", null).isNullOrBlank()
        ) historyLoadFailed = true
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
            }.onFailure { historyLoadFailed = true }
        }
        if (historyEntries.isEmpty() && !historyLoadFailed) {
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
        } else if (historyEntries.isNotEmpty()) {
            watchHistory.clear()
            historyEntries.forEach { watchHistory.add("${it.title}|${it.url}") }
        }
        if (getEncryptedPref("film_favorites_json") == null &&
            !prefs.getString("film_favorites_json_enc", null).isNullOrBlank()
        ) filmFavoritesLoadFailed = true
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
            }.onFailure { filmFavoritesLoadFailed = true }
        }
    }

    // ---- 画质档位消费（720/1080/2K/4K HDR 只选真实线路/版本，禁止假升）----
    // 数据缺口：TvChannelItem/TvMediaItem 无分辨率字段，只能从台名/分组/
    // 副标题/地址中的真实标记（4K/2160/2K/1440/1080/720/480）推断；
    // 无标记线路按未知处理（不排斥、不冒充高清）。协调者需补字段见汇报。
    fun qualityTierHeight(): Int? {
        val t = qualityTierText.uppercase()
        return when {
            t.contains("4K") || t.contains("2160") || t.contains("HDR") -> 2160
            t.contains("2K") || t.contains("1440") -> 1440
            t.contains("1080") -> 1080
            t.contains("720") -> 720
            t.contains("480") -> 480
            else -> null
        }
    }
    fun inferHeight(vararg texts: String): Int? {
        val t = texts.joinToString(" ").lowercase()
        return when {
            Regex("(^|[^0-9])2160p?([^0-9]|$)|4k|uhd").containsMatchIn(t) -> 2160
            Regex("(^|[^0-9])1440p?([^0-9]|$)|2k|qhd").containsMatchIn(t) -> 1440
            Regex("(^|[^0-9])1080p?([^0-9]|$)|fhd|fullhd").containsMatchIn(t) -> 1080
            Regex("(^|[^0-9])720p?([^0-9]|$)|(^|[^a-z])hd([^a-z]|$)").containsMatchIn(t) -> 720
            Regex("(^|[^0-9])480p?([^0-9]|$)|(^|[^a-z])sd([^a-z]|$)").containsMatchIn(t) -> 480
            Regex("(^|[^0-9])360p?([^0-9]|$)").containsMatchIn(t) -> 360
            else -> null
        }
    }
    fun channelRouteKey(ch: TvChannelItem): String =
        ch.routeKeyOverride.ifBlank { ch.tvgId.ifBlank { ch.name }.lowercase() }
    fun routesFor(ch: TvChannelItem): List<TvChannelItem> {
        val all = routesByKey[channelRouteKey(ch)].orEmpty()
        if (all.isEmpty()) return listOf(ch)
        // 死线路表只取一次快照，不再逐条克隆整表。
        val prune = prefs.getBoolean("pref_dead_route_prune", true)
        if (!prune) return all
        val dead = deadRouteMap()
        val nowMs = System.currentTimeMillis()
        val alive = all.filter { route ->
            val e = dead[route.url]
            e == null || e[0] < 3 || nowMs >= e[1]
        }
        return alive.ifEmpty { all }
    }
    /** 频道在直播「全部」合并列表中的下标（搜索/收藏点播回直播定位）。 */
    fun liveIndexOf(ch: TvChannelItem): Int {
        val key = channelRouteKey(ch)
        val merged = allChannels.distinctBy { channelRouteKey(it) }
        return merged.indexOfFirst { channelRouteKey(it) == key }
            .coerceAtLeast(0)
    }
    fun formatUpdateTs(ts: Long): String = if (ts > 0L) {
        java.text.SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            .format(java.util.Date(ts))
    } else "尚未更新"

    /** 设置/扫码分屏共用的订阅源条目（新字段从订阅存储真填充）。 */
    fun pandaSources(): List<PandaSourceEntry> = subscriptions.map { sub ->
        PandaSourceEntry(
            id = sub.id,
            name = sub.name,
            url = sub.url,
            enabled = sub.enabled,
            isVod = sub.isVod,
            epgUrl = sub.epgUrl,
            autoUpdate = sub.autoUpdate,
            intervalHours = sub.intervalHours,
            lastUpdateText = subscriptionLastErrors[sub.id]
                ?.let { "更新失败：$it" }
                ?: formatUpdateTs(sub.lastUpdateTs)
        )
    }

    fun mountTypeKey(type: TvMountType): String = when (type) {
        TvMountType.WEBDAV -> "webdav"
        TvMountType.EMBY -> "emby"
        TvMountType.JELLYFIN -> "jellyfin"
        TvMountType.LOCAL -> "local"
        TvMountType.FEINIU -> "fnos"
        TvMountType.ZSPACE -> "zspace"
        TvMountType.UGREEN -> "ugreen"
        TvMountType.SMB -> "smb"
    }

    /** 挂载条目从 TvMountStore 真填充（只名称/类型/状态/上次扫描，无地址账号）。 */
    fun refreshMountEntries() {
        mountEntriesState = TvMountStore.load(context).map { mount ->
            PandaMountEntry(
                id = mount.id,
                name = mount.displayName(),
                typeKey = mountTypeKey(mount.type),
                typeLabel = mount.type.label,
                statusText = sanitizeNotice(tvMountStatusText(mount)),
                lastScanText = tvMountLastScanText(mount),
                enabled = mount.enabled,
                maskedAddress = tvMaskedMountAddress(mount)
            )
        }
    }

    fun sha256Hex16(raw: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
            .take(20)

    /** 跨刷新稳定键：源 id + tvg-id（优先）或归一台名。 */
    fun stableKeyOf(sourceId: String, tvgId: String, name: String): String {
        val identity = tvgId.trim().lowercase().ifBlank {
            name.trim().lowercase().filter { it.isLetterOrDigit() }
        }
        return sourceId + "|" + identity
    }

    fun stableKeyOf(ch: TvChannelItem): String = ch.stableKey.ifBlank {
        stableKeyOf(
            ch.sourceId.ifBlank { ch.id.substringBefore("_") },
            ch.tvgId, ch.name
        )
    }

    /** 用户覆盖加密存储（备份/原子提交见 putEncryptedPref，加载失败不覆盖）。 */
    fun loadChannelOverrides(): MutableMap<String, TvChannelOverride> {
        channelOverridesCache?.let { return it.toMutableMap() }
        val out = mutableMapOf<String, TvChannelOverride>()
        val raw = getEncryptedPref("channel_overrides_json")
        if (raw == null) {
            if (!prefs.getString("channel_overrides_json_enc", null)
                    .isNullOrBlank()
            ) channelOverridesLoadFailed = true
            channelOverridesCache = emptyMap()
            return out
        }
        runCatching {
            val obj = JSONObject(raw)
            obj.keys().forEach { key ->
                val o = obj.optJSONObject(key) ?: return@forEach
                out[key] = TvChannelOverride(
                    name = o.optString("name", ""),
                    group = o.optString("group", ""),
                    groupSet = o.optBoolean("groupSet", false),
                    hidden = o.optBoolean("hidden", false),
                    pinned = o.optBoolean("pinned", false),
                    mergedIntoKey = o.optString("mergedIntoKey", ""),
                    splitLines = o.optBoolean("splitLines", false),
                    lockedLineUrl = o.optString("lockedLineUrl", "")
                )
            }
        }.onFailure { channelOverridesLoadFailed = true }
        channelOverridesCache = out.toMap()
        return out
    }

    fun saveChannelOverrides(map: Map<String, TvChannelOverride>): Boolean {
        if (channelOverridesLoadFailed) return false
        val obj = JSONObject()
        map.forEach { (key, o) ->
            if (o == TvChannelOverride()) return@forEach
            obj.put(
                key,
                JSONObject()
                    .put("name", o.name)
                    .put("group", o.group)
                    .put("groupSet", o.groupSet)
                    .put("hidden", o.hidden)
                    .put("pinned", o.pinned)
                    .put("mergedIntoKey", o.mergedIntoKey)
                    .put("splitLines", o.splitLines)
                    .put("lockedLineUrl", o.lockedLineUrl)
            )
        }
        val saved = putEncryptedPref("channel_overrides_json", obj.toString())
        if (saved) channelOverridesCache = map.toMap()
        return saved
    }

    /**
     * 把用户覆盖套到原始频道表生成生效表：隐藏撤下、改名/分组、置顶靠前、
     * 合并线路并入目标行、拆分每行独立。被删频道（原始表已无）的覆盖保留
     * 在存储中不清除，频道回来自动恢复；收藏/历史不随覆盖增删。
     */
    fun applyChannelOverrides(raw: List<TvChannelItem>): List<TvChannelItem> {
        val overrides = loadChannelOverrides()
        if (overrides.isEmpty()) return raw
        val groups = raw.groupBy { stableKeyOf(it) }
        fun baseOf(key: String): TvChannelItem? = groups[key]?.firstOrNull()
        fun effectiveName(key: String): String {
            val base = baseOf(key) ?: return ""
            return overrides[key]?.name?.ifBlank { null } ?: base.name
        }
        fun effectiveGroup(key: String): String {
            val base = baseOf(key) ?: return ""
            val o = overrides[key]
            return if (o != null && o.groupSet) o.group else base.group
        }
        // 生效分组同步回 groupTitle：用户改组/清组/合并后分类表口径
        // 不得残留源 group-title（否则清组被回退逻辑复活、合并行串组）。
        fun syncedGroupTitle(group: String): String? =
            group.trim().takeIf {
                it.isNotEmpty() && it != "默认分组" && it != "全部频道" &&
                    it != "未分类"
            }
        fun syncedCategoryStatus(group: String): TvCategoryStatus =
            if (syncedGroupTitle(group) != null) TvCategoryStatus.PARSED
            else TvCategoryStatus.MISSING_IN_SOURCE
        fun resolveMergeTarget(key: String): String? {
            var cur = key
            val seen = mutableSetOf(key)
            repeat(8) {
                val target = overrides[cur]?.mergedIntoKey.orEmpty()
                if (target.isBlank() || target in seen || baseOf(target) == null) {
                    return if (cur == key) null else cur
                }
                seen.add(target)
                cur = target
            }
            return if (cur == key) null else cur
        }
        val out = mutableListOf<Pair<Boolean, TvChannelItem>>()
        for ((key, routes) in groups) {
            val o = overrides[key] ?: TvChannelOverride()
            val mergeTarget = resolveMergeTarget(key)
            if (o.hidden) continue
            if (mergeTarget != null) {
                val targetOverride = overrides[mergeTarget]
                if (targetOverride?.hidden == true) continue
                val targetBase = baseOf(mergeTarget) ?: continue
                val targetName = effectiveName(mergeTarget)
                val targetGroup = effectiveGroup(mergeTarget)
                val rowKey = targetBase.tvgId.ifBlank { targetName }.lowercase()
                routes.distinctBy { it.url }.forEach { route ->
                    out.add(
                        (targetOverride?.pinned == true) to route.copy(
                            name = targetName,
                            group = targetGroup,
                            groupTitle = syncedGroupTitle(targetGroup),
                            categoryStatus =
                                syncedCategoryStatus(targetGroup),
                            tvgId = targetBase.tvgId,
                            routeKeyOverride = rowKey
                        )
                    )
                }
                continue
            }
            val name = effectiveName(key)
            val group = effectiveGroup(key)
            val distinct = routes.distinctBy { it.url }
            if (o.splitLines && distinct.size > 1) {
                distinct.forEachIndexed { index, route ->
                    out.add(
                        o.pinned to route.copy(
                            name = name,
                            group = group,
                            groupTitle = syncedGroupTitle(group),
                            categoryStatus = syncedCategoryStatus(group),
                            routeKeyOverride = key + "#split" + index
                        )
                    )
                }
            } else {
                distinct.forEach { route ->
                    out.add(
                        o.pinned to route.copy(
                            name = name,
                            group = group,
                            groupTitle = syncedGroupTitle(group),
                            categoryStatus = syncedCategoryStatus(group)
                        )
                    )
                }
            }
        }
        // 置顶靠前（稳定排序保持其余原顺序）。
        return out.sortedByDescending { it.first }.map { it.second }
    }

    /** 线路成功记忆表（行键 -> 地址，加密存储；旧 route_success_json 兼容）。 */
    fun routeSuccessMap(): Map<String, String> {
        val raw = getEncryptedPref("route_success_json") ?: return emptyMap()
        val out = mutableMapOf<String, String>()
        runCatching {
            val obj = JSONObject(raw)
            obj.keys().forEach { k ->
                obj.optString(k, "").takeIf { it.isNotBlank() }?.let { out[k] = it }
            }
        }
        return out
    }

    fun aggregatorIdentity(ch: TvChannelItem): Pair<String?, String> =
        if (ch.routeKeyOverride.contains("#split")) {
            null to ch.routeKeyOverride
        } else {
            ch.tvgId.ifBlank { null } to ch.name
        }

    /**
     * 重建聚合器并恢复线路记忆/手动锁：注册生效表全部线路，注入持久化的
     * 上次成功与锁定线路，刷新后 pruneStaleMemory 清掉指向已删线路的记忆。
     */
    fun rebuildAggregator(effective: List<TvChannelItem>) {
        failoverAggregator.reset()
        effective.forEach { ch ->
            val (tvgId, name) = aggregatorIdentity(ch)
            failoverAggregator.register(
                tvgId, name, FailoverSource(url = ch.url, headers = ch.headers)
            )
        }
        val successMap = routeSuccessMap()
        val overrides = loadChannelOverrides()
        val lockedUrls = overrides.values
            .map { it.lockedLineUrl }.filter { it.isNotBlank() }.toSet()
        val rowsByKey = effective.groupBy { channelRouteKey(it) }
        rowsByKey.forEach { (rowKey, rowRoutes) ->
            val ch = rowRoutes.first()
            val (tvgId, name) = aggregatorIdentity(ch)
            val locked = rowRoutes.firstOrNull { it.url in lockedUrls }?.url
            failoverAggregator.restoreMemory(
                tvgId, name,
                successMap[rowKey],
                locked
            )
            // 设置页锁线与聚合器手动锁对接（锁线只试锁定线路，不自动换线）。
            failoverAggregator.setManualLock(tvgId, name, locked)
        }
        failoverAggregator.pruneStaleMemory()
    }

    /** 某频道管理条目的线路表：自身线路 + 合并进来的线路（与条目 lines 同序）。 */
    fun routesForEntryKey(key: String, sourceChannels: List<TvChannelItem>): List<TvChannelItem> {
        val overrides = loadChannelOverrides()
        val own = sourceChannels.filter { stableKeyOf(it) == key }
        val mergedIn = (rawChannels + sourceChannels).filter { ch ->
            stableKeyOf(ch) != key &&
                overrides[stableKeyOf(ch)]?.mergedIntoKey == key
        }
        return (own + mergedIn).distinctBy { it.url }
    }

    fun lineLabel(index: Int, route: TvChannelItem): String {
        val height = inferHeight(route.name, route.group, route.url)
        val quality = when (height) {
            2160 -> "4K"
            1440 -> "2K"
            1080 -> "1080P"
            720 -> "720P"
            480 -> "480P"
            else -> ""
        }
        // 线路标签只含序号与真实画质标记，禁止地址。
        return if (quality.isBlank()) "线路 ${index + 1}"
        else "线路 ${index + 1} · $quality"
    }

    /**
     * 频道管理数据：按稳定键分组，含隐藏/置顶/锁定状态与线路标签；
     * 已合并到现存目标的频道不再单独成行（目标行线路含合并线路）。
     */
    fun buildChannelEntries(sourceId: String): List<PandaChannelEntry> {
        val sourceChannels = rawChannels.filter { it.sourceId == sourceId }
            .ifEmpty { managerChannelCache[sourceId].orEmpty() }
        if (sourceChannels.isEmpty()) return emptyList()
        val overrides = loadChannelOverrides()
        val sourceName = subscriptions.firstOrNull { it.id == sourceId }?.name.orEmpty()
        val allKnownKeys = (rawChannels + sourceChannels)
            .map { stableKeyOf(it) }.toSet()
        val mergedInByTarget = (rawChannels + sourceChannels)
            .filter { ch ->
                overrides[stableKeyOf(ch)]?.mergedIntoKey
                    ?.isNotBlank() == true
            }
            .groupBy { overrides[stableKeyOf(it)]!!.mergedIntoKey }
        val entries = mutableListOf<PandaChannelEntry>()
        for ((key, routes) in sourceChannels.groupBy { stableKeyOf(it) }) {
            val o = overrides[key] ?: TvChannelOverride()
            val mergeTarget = o.mergedIntoKey
            if (mergeTarget.isNotBlank() && mergeTarget in allKnownKeys) {
                continue
            }
            val base = routes.first()
            val entryId = "ch_" + sha256Hex16(key)
            channelEntryKeyMap[entryId] = key
            val name = o.name.ifBlank { base.name }
            val group = if (o.groupSet) o.group else base.group
            val distinct = routes.distinctBy { it.url }
            if (o.splitLines && distinct.size > 1) {
                distinct.forEachIndexed { index, route ->
                    entries.add(
                        PandaChannelEntry(
                            id = entryId + "#split" + index,
                            name = name,
                            group = group,
                            hidden = o.hidden,
                            pinned = o.pinned,
                            lines = listOf(lineLabel(index, route)),
                            lockedLineIndex = if (o.lockedLineUrl == route.url) 0 else -1,
                            sourceName = sourceName
                        )
                    )
                }
            } else {
                val entryRoutes = (distinct +
                    mergedInByTarget[key].orEmpty().filter {
                        stableKeyOf(it) != key
                    }).distinctBy { it.url }
                entries.add(
                    PandaChannelEntry(
                        id = entryId,
                        name = name,
                        group = group,
                        hidden = o.hidden,
                        pinned = o.pinned,
                        lines = entryRoutes.mapIndexed { index, route ->
                            lineLabel(index, route)
                        },
                        lockedLineIndex = entryRoutes.indexOfFirst {
                            it.url == o.lockedLineUrl
                        },
                        sourceName = sourceName
                    )
                )
            }
        }
        return entries
    }

    fun refreshChannelEntries() {
        if (managerSourceId.isBlank()) return
        channelEntriesState = buildChannelEntries(managerSourceId)
    }

    /**
     * 发布频道表：原始表落位、套用户覆盖生成生效表、重建聚合器并恢复
     * 线路记忆/手动锁、刷新频道管理条目。订阅刷新/覆盖变更共用此入口。
     */
    fun publishChannels(raw: List<TvChannelItem>) {
        rawChannels.clear()
        rawChannels.addAll(raw)
        val effective = applyChannelOverrides(raw)
        allChannels.clear()
        allChannels.addAll(effective)
        channelsVersion++
        // 测速缓存只保留仍存在的线路（已删线路结果不残留误选）。
        TvRouteSpeedTester.retainOnly(effective.map { it.url }.toSet())
        rebuildAggregator(effective)
        refreshChannelEntries()
    }

    fun lastSuccessRouteUrl(ch: TvChannelItem): String? = runCatching {
        val raw = getEncryptedPref("route_success_json") ?: return null
        JSONObject(raw).optString(channelRouteKey(ch), "").ifBlank { null }
    }.getOrNull()
    fun rememberRouteSuccess(ch: TvChannelItem, url: String) {
        // 线路记忆加密持久化（重启经 rebuildAggregator/restoreMemory 恢复）；
        // 聚合器内存标记由播放监听的 markSuccess 同步。
        runCatching {
            val obj = JSONObject(getEncryptedPref("route_success_json") ?: "{}")
            if (obj.optString(channelRouteKey(ch)) != url) {
                obj.put(channelRouteKey(ch), url)
                putEncryptedPref("route_success_json", obj.toString())
            }
        }
    }

    /** 当前行手动锁定线路（覆盖存储或聚合器记忆），无锁返回 null。 */
    fun lockedRouteFor(ch: TvChannelItem): TvChannelItem? {
        val routes = routesFor(ch)
        val overrides = loadChannelOverrides()
        val lockedUrls = overrides.values
            .map { it.lockedLineUrl }.filter { it.isNotBlank() }.toSet()
        routes.firstOrNull { it.url in lockedUrls }?.let { return it }
        val (tvgId, name) = aggregatorIdentity(ch)
        val lockedUrl = failoverAggregator.manualLockUrl(tvgId, name)
        return routes.firstOrNull { it.url == lockedUrl }
    }
    /**
     * 画质档位候选过滤：先按档位选最接近的一组（同距离取更高画质组），
     * 测速只在同档位候选内比快慢；无已知画质标记时全部线路为候选
     * （未知不冒充高清，也不被排斥）。未设档位时全部为候选。
     */
    fun qualityCandidates(routes: List<TvChannelItem>): List<TvChannelItem> {
        val tier = qualityTierHeight() ?: return routes
        val known = routes.mapNotNull { r ->
            inferHeight(r.name, r.group, r.url)?.let { r to it }
        }
        if (known.isEmpty()) return routes
        fun distance(height: Int): Double =
            kotlin.math.abs(kotlin.math.ln(height.toDouble() / tier.toDouble()))
        val bestKey = known.minWithOrNull(
            compareBy<Pair<TvChannelItem, Int>> { distance(it.second) }
                .thenByDescending { it.second }
        )!!.second
        val bestDistance = distance(bestKey)
        return known.filter {
            it.second == bestKey && distance(it.second) == bestDistance
        }.map { it.first }
    }

    /** 测速排序键：新鲜成功按毫秒，未测速居中，测速失败最后。 */
    fun routeSpeedRank(url: String, index: Int): Long {
        val result = TvRouteSpeedTester.cached(url)
        return when {
            result?.latencyMs != null -> result.latencyMs
            result != null -> 1_000_000L + index
            else -> 500_000L + index
        }
    }

    /**
     * 后台测速该频道其余线路（不拖首帧：调用方在起播后触发，
     * 排除正在播放线路，锁线时不测）。切台取消上一轮探测。
     */
    fun probeRoutesInBackground(
        ch: TvChannelItem,
        excludeUrl: String?,
        delayMs: Long = 1200L
    ) {
        val routes = routesFor(ch)
        if (routes.size < 2 || lockedRouteFor(ch) != null) return
        routeProbeJob?.cancel()
        routeProbeJob = mainScope.launch {
            if (delayMs > 0) delay(delayMs)
            // 首帧未出/缓冲余量不足时不测速：探测与其余线路连接
            // 与正在起播的流抢带宽和连接，是“刷不出来/反复缓冲”
            // 的嫌疑之一。等 READY 且预加载余量 >=3s 再测，
            // 最多等 20s（超时仍测，供失败切换，不无限拖）。
            var waitedMs = 0L
            while (waitedMs < 20_000L) {
                val exo = runCatching {
                    playerAdapter.getOrCreatePlayer()
                }.getOrNull() ?: break
                val ready = exo.playbackState == Player.STATE_READY
                val aheadMs = (exo.bufferedPosition -
                    exo.currentPosition).coerceAtLeast(0L)
                if (ready && aheadMs >= 3_000L) break
                delay(500L)
                waitedMs += 500L
            }
            TvRouteSpeedTester.probeAll(
                routes.map { it.url to it.headers },
                excludeUrl = excludeUrl
            )
            routeSpeedTick++
        }
    }

    /**
     * 选线顺序：手动锁线 > 画质档位候选内测速最快（与上次成功速度
     * 接近时优先上次成功，避免频繁跳线）> 上次成功 > 原顺序。
     * 无新鲜测速时立即按上次成功/原顺序起播，不等测速（不拖首帧），
     * 其余线路后台测速供失败切换与下次选线。
     */
    fun bestRouteFor(ch: TvChannelItem): TvChannelItem {
        val routes = routesFor(ch)
        if (routes.size == 1) return routes[0]
        // 设置页锁线/聚合器手动锁优先于一切自动选线，测速不覆盖。
        lockedRouteFor(ch)?.let { return it }
        manualRouteUrl?.let { locked ->
            routes.firstOrNull { it.url == locked }?.let { return it }
        }
        val candidates = qualityCandidates(routes)
        val lastSuccess = lastSuccessRouteUrl(ch)
            ?.let { url -> candidates.firstOrNull { it.url == url } }
        val measured = candidates.mapNotNull { route ->
            TvRouteSpeedTester.cached(route.url)?.latencyMs?.let { route to it }
        }
        if (measured.isNotEmpty()) {
            val fastest = measured.minByOrNull { it.second }!!
            val lastLatency = lastSuccess?.let {
                TvRouteSpeedTester.cached(it.url)?.latencyMs
            }
            // 速度接近（1.5 倍 + 150ms 内）优先上次成功，防频繁跳线。
            if (lastSuccess != null && lastLatency != null &&
                lastLatency <= fastest.second * 3 / 2 + 150L
            ) {
                return lastSuccess
            }
            return fastest.first
        }
        if (lastSuccess != null) return lastSuccess
        // [TvPlaybackMemory] 无测速/无上次成功时，用跨重启线路健康分
        // 选线：只在有真实样本、未在失败冷却、且健康分不低于中性
        // 附近时生效；全是已知差线路时落回聚合器顺序，不硬选。
        val (healthTvgId, healthName) = aggregatorIdentity(ch)
        candidates
            .filter { route ->
                (playbackMemory.lineHealth(route.url)?.samples ?: 0) > 0 &&
                    !failoverAggregator.isInFailureCooldown(
                        healthTvgId, healthName, route.url
                    )
            }
            .maxByOrNull { playbackMemory.lineScore(it.url) }
            ?.takeIf { playbackMemory.lineScore(it.url) >= 0.45 }
            ?.let { return it }
        val (aggTvgId, aggName) = aggregatorIdentity(ch)
        val sequence = failoverAggregator.failoverSequence(aggTvgId, aggName)
        sequence.firstOrNull { seq ->
            candidates.any { it.url == seq.url }
        }?.let { preferred ->
            candidates.firstOrNull { it.url == preferred.url }?.let { return it }
        }
        return candidates.firstOrNull { it.url == ch.url } ?: candidates[0]
    }

    /**
     * 失败/卡顿/手动换线：锁线时不自动换线；其余先在画质候选内按
     * 测速快慢取下一条（已测最快优先，不逐条试错等超时），候选
     * 耗尽再扩到其余线路；失败冷却期内的线路跳过（全在冷却时兜底）。
     */
    fun nextRouteFor(ch: TvChannelItem, currentUrl: String?): TvChannelItem? {
        if (lockedRouteFor(ch) != null) return null
        val routes = routesFor(ch).filter { it.url != currentUrl }
        if (routes.isEmpty()) return null
        val candidates = qualityCandidates(routesFor(ch))
            .filter { it.url != currentUrl }
        val others = routes.filter { r -> candidates.none { it.url == r.url } }
        fun speedOrdered(list: List<TvChannelItem>): List<TvChannelItem> =
            list.withIndex()
                // [TvPlaybackMemory] 测速排序键折入线路健康分：
                // 历史好线路提前、反复失败/卡顿线路延后（不跨测速分桶翻转）。
                .sortedBy {
                    playbackMemory.healthAdjustedRank(
                        routeSpeedRank(it.value.url, it.index), it.value.url
                    )
                }
                .map { it.value }
        val ordered = speedOrdered(candidates) + speedOrdered(others)
        val (aggTvgId, aggName) = aggregatorIdentity(ch)
        return ordered.firstOrNull {
            !failoverAggregator.isInFailureCooldown(aggTvgId, aggName, it.url)
        } ?: ordered.firstOrNull()
    }
    fun adapterResolutionCap(): String = when (qualityTierHeight()) {
        480 -> "480P"
        720 -> "720P"
        1080 -> "1080P"
        // 适配器尚无 2K 上限档：2K/4K HDR 统一封顶 4K（不假升，见汇报缺口）。
        1440, 2160 -> "4K"
        else -> defaultResolution
    }

    fun playStreamDirect(
        url: String, channelName: String, groupName: String = "直播",
        tvgId: String = "", headers: Map<String, String> = emptyMap(),
        verifyCert: Boolean = true,
        digestUsername: String = "", digestPassword: String = ""
    ) {
        val clean = url.trim()
        if (clean.isEmpty()) return
        // TVBUS 阶段0：tvbus:// 只经独立组件回环流播放，未授权/未装诚实拒绝，
        // 不影响其他线路；回环地址不落盘、不进历史。
        if (TvBusContract.isTvBusUrl(clean)) {
            val error = tvBusController.startSession(clean) { loopback ->
                playStreamDirect(loopback, channelName, groupName, tvgId)
            }
            if (error != null) statusNotice = error
            return
        }
        activeStreamUrl = clean
        runCatching {
        playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, adapterResolutionCap(), autoSkipIntroOutro, hdrPassthrough)
            playerAdapter.playChannel(
                com.bulusky.tv.core.Channel(
                    id = channelName.hashCode().toString(),
                    channelKey = "default_${channelName.hashCode()}",
                    subscriptionId = "default",
                    name = channelName,
                    streamUrl = clean,
                    tvgId = tvgId.ifBlank { null },
                    httpHeaders = headers
                ),
                verifyCert = verifyCert,
                digestUsername = digestUsername,
                digestPassword = digestPassword
            )
            statusNotice = "正在播放：$channelName"
            // [TvPlaybackMemory] 新会话开始计起播/卡顿；上一会话未结束
            // 的缓冲中断按真实时长结算进该线路健康（切台/换线时）。
            val prevSession = bufferStats.onSessionStart(clean)
            if (prevSession != null) {
                playbackMemory.recordLineRebufferByHash(
                    prevSession.sessionLineHash,
                    prevSession.openRebufferMs(System.currentTimeMillis())
                )
            }
        }.onFailure { err ->
            // 起播同步异常留脱敏痕（此前只弹提示，自动退出无迹可查）；
            // Error（如 OOM）落盘后仍上抛给全局崩溃处理器，不假装恢复。
            logPlaybackStartFailure("Playback start", err)
            if (err is Error) throw err
            statusNotice = "播放启动失败，请稍后重试"
        }
    }
    /**
     * 主屏挂载扫描（搜索搜挂载/收藏补 headers/设置页重新扫描）：与影视库
     * 同一套扫描器与 id 口径，结果进 libraryItemsCache；WebDAV 走增量接口
     * 边扫边上墙（批次回调切主线程更新 + 进度提示），目录缓存跨扫描复用，
     * 探测到的真实路径自动填回挂载并保存。八种类型穷举：媒体服务走
     * 登录+分页拉取，SMB 只做协议探测并如实报状态（文件读取未接通）。
     */
    fun scanMountsMain(onlyMountId: String? = null, notify: Boolean = false) {
        // 全局单扫描锁：与影视库扫描互斥，防并发快照互相覆盖。
        val gateToken = TvMountScanGate.tryAcquire()
        if (gateToken == null) {
            // 锁忙登记待扫轮询重发，请求不丢失（同影视库口径）。
            if (notify) statusNotice = "正在扫描挂载，请稍候"
            if (TvMountScanGate.markPending()) {
                mainScope.launch {
                    var waitedMs = 0L
                    while (TvMountScanGate.isRunning() && waitedMs < 600_000L) {
                        delay(1_000L)
                        waitedMs += 1_000L
                    }
                    TvMountScanGate.clearPending()
                    if (!TvMountScanGate.isRunning()) {
                        scanMountsMain(onlyMountId, notify)
                    }
                }
            }
            return
        }
        val mounts = TvMountStore.load(context)
        val targets = mounts.filter {
            it.enabled && (onlyMountId == null || it.id == onlyMountId)
        }
        if (targets.isEmpty()) {
            TvMountScanGate.release(gateToken)
            if (onlyMountId == null) {
                // 全部停用/删除即撤墙。
                val enabledIds = mounts.filter { it.enabled }
                    .map { it.id }.toSet()
                libraryItemsCache = libraryItemsCache.filter {
                    tvMountIdOf(it) in enabledIds
                }
            }
            if (notify) {
                statusNotice = if (onlyMountId != null) {
                    "该挂载已停用，请先启用再重新扫描"
                } else "尚未挂载影视库"
            }
            return
        }
        libraryScanning = true
        // 扫描内存瘦身（同影视库）：刮削/目录缓存序列化暂停、
        // 海报位图释放、全量库缓存只留首窗（真相在 SQLite，
        // 搜索/收藏进页按需重载），频道表与库表不再双全量。
        TvMetadataScraper.scanActive = true
        TvWebDavSharedCache.scanActive = true
        TvWebDavScanner.clearPosterMemoryCache()
        if (libraryItemsCache.size > 240) {
            libraryItemsCache = libraryItemsCache.take(240)
        }
        mainScope.launch {
            // 以旧缓存播种：FAILED 保留旧墙，SUCCESS 整表替换，
            // PARTIAL 上墙标注不完整且不覆盖旧全量缓存。
            val collectedByMount = targets.associate { target ->
                target.id to libraryItemsCache.filter {
                    it.id.startsWith("mount:${target.id}:")
                }
            }.toMutableMap()
            val oldWall = collectedByMount.mapValues { it.value.toList() }
            var anyFailedOrPartial = false
            var lastPublishMs = 0L
            var lastPartialSaveMs = 0L
            var partialSaveJob: Job? = null
            val priorComplete = TvLibraryCache.meta(
                context, TvMountStore.load(context)
            ).first
            // 同影视库：扫描开始先落盘标未完成，进程被杀不误判完整。
            runCatching {
                TvLibraryCache.markPartial(
                    context, TvMountStore.load(context)
                )
            }
            // 增量合并：partial/批次与旧墙按 id 合并，数量不回退；
            // 删除条目只在完整 SUCCESS 整表替换时移除。
            fun mergeCollected(
                mountId: String, fresh: List<TvMediaItem>
            ): List<TvMediaItem> {
                val byId = LinkedHashMap<String, TvMediaItem>()
                oldWall[mountId].orEmpty().forEach { byId[it.id] = it }
                fresh.forEach { byId[it.id] = it }
                return byId.values.toList()
            }
            // 冻结发布：扫描中不合并全量、不整表落盘，批次已
            // 流式写 SQLite；终态只推进元数据。
            fun publishCollected(force: Boolean = true) { }
            // recordScan 只合并 lastScan 到最新落盘列表，防旧快照覆盖。
            fun recordMountScan(mount: TvMount, ok: Boolean, message: String) {
                val merged = tvRecordMountScan(
                    context, mount.id, message, mount
                )
                if (merged == null) {
                    statusNotice = TvMountStore.lastSaveError
                        ?: "挂载记录保存失败，旧记录已保留"
                }
                refreshMountEntries()
                if (notify) {
                    statusNotice = "${mount.displayName()}：" +
                        tvSanitizeStatus(mount, message)
                }
            }
            try {
                TvWebDavSharedCache.ensureLoaded(context)
                for (mount in targets) {
                    if (!TvMountScanGate.isCurrent(gateToken)) break
                    when (mount.type) {
                        TvMountType.WEBDAV -> {
                            TvLibraryCache.beginStreamingScan(
                                context, mount.id
                            )
                            val result = TvWebDavScanner.scanIncremental(
                                mount.toWebDavConfig(),
                                maxDepth = 10,
                                concurrency = tvScanConcurrency(context),
                                maxDirs = 100_000,
                                cache = webDavDirCache,
                                context = context,
                                retainItems = false
                            ) { batch, progress ->
                                if (batch.isNotEmpty()) {
                                    val mappedBatch = batch.map {
                                        it.copy(
                                            id = "mount:${mount.id}:${it.id}",
                                            sourceName = it.sourceName
                                                .ifBlank {
                                                    mount.displayName()
                                                },
                                            sourceType = it.sourceType
                                                .ifBlank { mount.type.label }
                                        )
                                    }
                                    TvLibraryCache
                                        .upsertStreamingBatchSync(
                                            context, mounts, mappedBatch,
                                            progress.foundItems,
                                            seenMountId = mount.id
                                        )
                                }
                                if (notify) {
                                    uiHandler.post {
                                        statusNotice =
                                            "${mount.displayName()}：正在扫描，" +
                                            "已发现 ${progress.foundItems} 部" +
                                            "（已扫 ${progress.scannedDirs} 个目录）"
                                    }
                                }
                            }
                            if (result.status !=
                                TvWebDavScanStatus.SUCCESS
                            ) {
                                anyFailedOrPartial = true
                            }
                            runCatching {
                                TvLibraryCache.finishStreamingMount(
                                    context, mount.id,
                                    success = result.status ==
                                        TvWebDavScanStatus.SUCCESS
                                )
                            }
                            var effectiveMount = mount
                            // 探测最终路径回写落盘：留空探测到根目录 /
                            // 也要写回（旧 trimEnd 比较会把 / 与留空判等漏写）。
                            val resolvedConfig = result.resolvedPath
                                .takeIf { it.isNotBlank() }
                                ?.let {
                                    mount.toWebDavConfig()
                                        .withResolvedPath(it)
                                }
                            if (resolvedConfig != null &&
                                resolvedConfig.path != mount.path.trim()
                            ) {
                                val resolved = resolvedConfig
                                effectiveMount = mount.copy(
                                    serverUrl = resolved.serverUrl,
                                    path = resolved.path,
                                    username = mount.username
                                        .ifBlank { resolved.username },
                                    password = mount.password
                                        .ifEmpty { resolved.password }
                                )
                                val latest = TvMountStore.load(context)
                                val next = latest.map {
                                    if (it.id == mount.id) {
                                        it.copy(
                                            serverUrl =
                                                effectiveMount.serverUrl,
                                            path = effectiveMount.path,
                                            username =
                                                effectiveMount.username,
                                            password =
                                                effectiveMount.password
                                        )
                                    } else it
                                }
                                TvMountStore.save(context, next)
                            }
                            recordMountScan(
                                effectiveMount,
                                result.status != TvWebDavScanStatus.FAILED,
                                when (result.status) {
                                    TvWebDavScanStatus.FAILED ->
                                        result.diagnostic.message.ifBlank {
                                            "扫描失败，已保留上次结果"
                                        }
                                    TvWebDavScanStatus.PARTIAL ->
                                        "已扫描 ${result.foundItems} 部（结果不完整）"
                                    TvWebDavScanStatus.SUCCESS ->
                                        "已扫描 ${result.foundItems} 部"
                                }
                            )
                        }
                        TvMountType.EMBY, TvMountType.JELLYFIN,
                        TvMountType.FEINIU, TvMountType.ZSPACE,
                        TvMountType.UGREEN -> {
                            var active = mount
                            if (active.token.isBlank() || active.userId.isBlank()) {
                                val (loggedIn, loginMsg) =
                                    TvMediaServerClient.login(active, context)
                                if (loggedIn == null) {
                                    // 登录失败保留旧墙，不清墙、不报成功。
                                    anyFailedOrPartial = true
                                    publishCollected()
                                    recordMountScan(mount, false, loginMsg)
                                    continue
                                }
                                active = loggedIn
                                tvPersistUpdatedMount(context, active)
                            }
                            TvLibraryCache.beginStreamingScan(
                                context, mount.id
                            )
                            val result =
                                TvMediaServerClient.fetchLibraryStructured(
                                    active,
                                    context = context,
                                    onMountUpdated = { updated ->
                                        tvPersistUpdatedMount(
                                            context, updated
                                        )
                                    }
                                ) { batch ->
                                    if (TvMountScanGate.isCurrent(gateToken)) {
                                        // 落库异常上抛走失败收尾，
                                        // 不吞后按 SUCCESS 删未见行。
                                        TvLibraryCache
                                            .upsertStreamingBatchSync(
                                                context, mounts, batch, 0,
                                                seenMountId = mount.id
                                            )
                                    }
                                }
                            result.updatedMount?.let { updated ->
                                tvPersistUpdatedMount(context, updated)
                            }
                            if (result.status !=
                                TvLibraryFetchStatus.SUCCESS
                            ) {
                                anyFailedOrPartial = true
                            }
                            runCatching {
                                TvLibraryCache.finishStreamingMount(
                                    context, mount.id,
                                    success = result.status ==
                                        TvLibraryFetchStatus.SUCCESS
                                )
                            }
                            recordMountScan(
                                mount,
                                result.status != TvLibraryFetchStatus.FAILED,
                                when (result.status) {
                                    TvLibraryFetchStatus.FAILED ->
                                        result.message
                                            ?: "扫描失败，已保留上次结果"
                                    TvLibraryFetchStatus.PARTIAL ->
                                        "已扫描 ${result.items.size} 部（结果不完整）"
                                    TvLibraryFetchStatus.SUCCESS ->
                                        "已扫描 ${result.items.size} 部"
                                }
                            )
                        }
                        TvMountType.LOCAL -> {
                            val hasGrant = runCatching {
                                context.contentResolver
                                    .persistedUriPermissions.any {
                                        it.uri.toString() == mount.serverUrl &&
                                            it.isReadPermission
                                    }
                            }.getOrDefault(false)
                            if (!hasGrant) {
                                anyFailedOrPartial = true
                                publishCollected()
                                recordMountScan(
                                    mount, false,
                                    "本地目录授权已失效，请在挂载管理中" +
                                        "重新选择目录授权"
                                )
                                continue
                            }
                            var localTruncated = false
                            TvLibraryCache.beginStreamingScan(
                                context, mount.id
                            )
                            val scanned = scanLocalTree(
                                context, mount,
                                onTruncated = { localTruncated = true }
                            ) { batch ->
                                if (TvMountScanGate.isCurrent(gateToken)) {
                                    TvLibraryCache
                                        .upsertStreamingBatchSync(
                                            context, mounts, batch, 0,
                                            seenMountId = mount.id
                                        )
                                }
                            }
                            if (localTruncated) anyFailedOrPartial = true
                            runCatching {
                                TvLibraryCache.finishStreamingMount(
                                    context, mount.id,
                                    success = !localTruncated
                                )
                            }
                            recordMountScan(
                                mount, true,
                                when {
                                    scanned.isEmpty() ->
                                        "已扫描 0 部（目录中未发现视频）"
                                    localTruncated ->
                                        "已扫描 ${scanned.size} 部" +
                                            "（目录数已达安全上限，结果可能不完整）"
                                    else -> "已扫描 ${scanned.size} 部"
                                }
                            )
                        }
                        TvMountType.SMB -> {
                            val diagnostic =
                                TvSmbProbe.probeDiagnostic(mount)
                            // SMB 未接通：保留旧墙，只报探测，不写缓存。
                            anyFailedOrPartial = true
                            publishCollected()
                            recordMountScan(
                                mount, false,
                                "未接通：仅协议探测；${diagnostic.message}"
                            )
                        }
                    }
                }
                if (TvMountScanGate.isCurrent(gateToken)) {
                    TvWebDavSharedCache.scanActive = false
                    runCatching { TvWebDavSharedCache.flush(context) }
                    runCatching {
                        withContext(Dispatchers.IO) {
                            TvLibraryCache.markScanMeta(
                                context, TvMountStore.load(context),
                                complete = !anyFailedOrPartial &&
                                    (onlyMountId == null || priorComplete)
                            )
                        }
                    }
                }
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                if (notify) statusNotice = "扫描已取消，已保留已扫结果"
                throw e
            } catch (e: Throwable) {
                // 含 OOM Error：只报错保留已落库部分，不闪退。
                runCatching {
                    tvAppendLibraryErrorLog(context, "main-scan", e)
                }
                if (notify) {
                    statusNotice = if (e is OutOfMemoryError) {
                        "扫描内存不足已停止，已扫部分已保留"
                    } else {
                        "扫描异常，已扫部分已保留（日志已落盘）"
                    }
                }
            } finally {
                libraryScanning = false
                TvMetadataScraper.scanActive = false
                TvWebDavSharedCache.scanActive = false
                TvMountScanGate.release(gateToken)
                refreshMountEntries()
            }
        }
    }

    fun ensureLibraryScan() {
        // 缓存非空也要查新鲜度：旧逻辑直接返回，过期库永不增量。
        if (libraryScanning) return
        val mounts = TvMountStore.load(context)
        if (mounts.none { it.enabled }) return
        // 先载入上次缓存墙（完整/partial 都显示），策略与影视库一致：
        // 缓存为空/未完成/距完整扫描超 12 小时才后台增量，
        // 完整且新鲜不打服务器、不从头重扫。
        mainScope.launch {
            // 大库不全量预载进主屏缓存（与频道表双驻留 OOM）；
            // 只读元数据判新鲜度，搜索/收藏进页按需加载。
            val dbTotal = withContext(Dispatchers.IO) {
                runCatching {
                    TvLibraryCache.dbCount(context, mounts)
                }.getOrDefault(0)
            }
            val (metaComplete, metaLastComplete) =
                TvLibraryCache.meta(context, mounts)
            if (dbTotal in 1..8_000 && libraryItemsCache.isEmpty()) {
                val snapshot = withContext(Dispatchers.IO) {
                    TvLibraryCache.loadSnapshot(context, mounts)
                }
                if (snapshot.items.isNotEmpty()) {
                    libraryItemsCache = snapshot.items
                }
            }
            val staleMs = 12L * 60 * 60 * 1000
            // 与影视库同口径自动冷却：未完成且 10 分钟内刚收尾、
            // 已有缓存时不因切页/ensure 重复触发整轮扫描。
            val lastSaved = TvLibraryCache.lastSavedAtMs(context, mounts)
            val autoCooldown = dbTotal > 0 && !metaComplete &&
                lastSaved > 0 &&
                System.currentTimeMillis() - lastSaved < 10L * 60 * 1000
            val needScan = !autoCooldown && (
                dbTotal == 0 ||
                    !metaComplete ||
                    System.currentTimeMillis() - metaLastComplete > staleMs
                )
            android.util.Log.i(
                "BuluskyScan",
                "auto-main total=$dbTotal complete=$metaComplete " +
                    "cooldown=$autoCooldown need=$needScan"
            )
            if (needScan && !libraryScanning) scanMountsMain()
        }
    }

    /** 设置页挂载操作：经 TvMountStore 真落盘并刷新条目与影视库缓存。 */
    fun toggleMountFromSettings(mountId: String) {
        val mounts = TvMountStore.load(context)
        val target = mounts.firstOrNull { it.id == mountId } ?: return
        val next = mounts.map {
            if (it.id == mountId) it.copy(enabled = !it.enabled) else it
        }
        if (!TvMountStore.save(context, next)) {
            statusNotice = TvMountStore.lastSaveError ?: "挂载保存失败，旧记录已保留"
            return
        }
        if (target.enabled) {
            // 停用即撤墙（主屏）+ 清缓存条目。
            libraryItemsCache = libraryItemsCache.filter {
                !it.id.startsWith("mount:$mountId:")
            }
            mainScope.launch {
                // 只删该挂载 DB 行：大库时 libraryItemsCache 未全量
                // 预载，整表 save 会把未加载行当已删清掉。
                TvLibraryCache.removeMount(
                    context, mounts, next, mountId,
                    complete = TvLibraryCache.meta(context, mounts).first
                )
            }
        }
        refreshMountEntries()
        statusNotice = if (target.enabled) {
            "已停用挂载：${target.displayName()}"
        } else {
            "已启用挂载：${target.displayName()}"
        }
        if (!target.enabled) scanMountsMain(onlyMountId = mountId, notify = true)
    }

    fun deleteMountFromSettings(mountId: String) {
        val mounts = TvMountStore.load(context)
        val target = mounts.firstOrNull { it.id == mountId } ?: return
        val next = mounts.filter { it.id != mountId }
        if (!TvMountStore.save(context, next)) {
            statusNotice = TvMountStore.lastSaveError ?: "挂载删除失败，旧记录已保留"
            return
        }
        // 影片撤下影视库，观看历史/收藏保留（收藏标记来源已删除）。
        libraryItemsCache = libraryItemsCache.filter {
            !it.id.startsWith("mount:$mountId:")
        }
        if (target.type == TvMountType.LOCAL &&
            next.none { it.serverUrl == target.serverUrl }
        ) {
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    android.net.Uri.parse(target.serverUrl),
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        mainScope.launch {
            TvLibraryCache.removeMount(
                context, mounts, next, mountId,
                complete = TvLibraryCache.meta(context, mounts).first
            )
        }
        refreshMountEntries()
        statusNotice =
            "已删除挂载：${target.displayName()}（收藏将标记来源已删除）"
    }

    /**
     * 打开影视库挂载管理（可直达类型表单）。设置页点类型/扫码后紧随的
     * onOpenMountManager 兜底调用被抑制窗吸收，保证幂等不重复打开。
     */
    fun openMountManager(typeKey: String? = null) {
        pendingMountType = when (typeKey?.lowercase()) {
            "fnos", "feiniu", "fnnas" -> "FEINIU"
            "zspace" -> "ZSPACE"
            "ugreen" -> "UGREEN"
            "smb" -> "SMB"
            "webdav" -> "WEBDAV"
            "emby" -> "EMBY"
            "jellyfin" -> "JELLYFIN"
            "local" -> "LOCAL"
            else -> typeKey
        }
        suppressMountFallbackUntil = System.currentTimeMillis() + 1_000L
        mountManagerRequested = true
        showMediaLibrary = true
    }

    fun openMountManagerFallback() {
        if (System.currentTimeMillis() < suppressMountFallbackUntil) return
        pendingMountType = null
        mountManagerRequested = true
        showMediaLibrary = true
    }

    /** 网页导入入口：先生成新会话再显示扫码分屏（未就绪只显示错误文案）。 */
    fun openQrImport() {
        webImportActive = true
        onBeginWebImport()
        showQrSplitScreen = true
    }

    /**
     * 手动输入/去设置订阅：跳设置页。设置页暂无初始分类定位参数（分类为
     * 页内状态，默认播放与画质），现有机制下以提示引导到「订阅与节目单」
     * 分类；待设置页提供定位参数后此处直达（见汇报半落地清单）。
     */
    fun openSettingsSubscription() {
        settingsLocateTick += 1
        pendingSettingsCategory = "SUBSCRIPTION#$settingsLocateTick"
        activeTab = TvTopTab.SETTINGS
    }

    /**
     * 挂载扫码添加：挂载专用页，手机填写挂载信息、电视真保存并扫描；
     * 不再跳订阅扫码页。抑制挂载管理兜底，返回回到影视库挂载管理。
     */
    fun openMountScanImport() {
        suppressMountFallbackUntil = System.currentTimeMillis() + 1_000L
        mountImportActive = true
    }

    fun closeMountImport() {
        onCancelMountImport()
        mountImportActive = false
        refreshMountEntries()
        mountManagerRequested = true
        showMediaLibrary = true
    }

    /** 手机提交挂载：校验类型/重复后真保存，成功即触发该挂载扫描。 */
    fun saveMountFromPhone(request: MountImportRequest): String? {
        val type = TvMountType.values().firstOrNull { it.name == request.type }
            ?: return "挂载类型不支持，请重新选择"
        if (type == TvMountType.LOCAL || type == TvMountType.SMB) {
            return "该类型不能扫码添加，请在电视上手动添加"
        }
        // 路径口径：WebDAV 留空保持留空，扫描探测（先 / 后 /dav）
        // 后回写真实路径；媒体服务器恰为 /dav 属旧默认泄漏，清空；
        // 其他填写值原样保留。绝不给任何类型预填 /dav。
        val effectivePath = if (type.isMediaServer &&
            request.path.trim() == "/dav"
        ) "" else request.path.trim()
        val current = TvMountStore.load(context)
        val duplicate = current.any {
            it.type == type &&
                it.serverUrl.trimEnd('/') == request.address.trimEnd('/') &&
                // WebDAV 一侧留空=未探测，与已探测的 / 或 /dav 视为同源。
                (it.path.trim().trimEnd('/') ==
                    effectivePath.trimEnd('/') ||
                    (type == TvMountType.WEBDAV &&
                        (it.path.isBlank() || effectivePath.isBlank()) &&
                        it.path.trim().trimEnd('/') in
                        setOf("", "/dav") &&
                        effectivePath.trimEnd('/') in
                        setOf("", "/dav"))) &&
                it.username == request.username
        }
        if (duplicate) return "该挂载已存在，无需重复添加"
        val mount = TvMount(
            type = type,
            name = request.name,
            serverUrl = request.address,
            path = effectivePath,
            username = request.username,
            password = request.password,
            verifyCert = request.verifyCert
        )
        if (!TvMountStore.save(context, current + mount)) {
            // 保存层必填/加密失败原因回显手机页（文案不含地址凭据）。
            return TvMountStore.lastSaveError
                ?: "电视保存挂载失败，旧挂载已保留，请检查后重试"
        }
        uiHandler.post {
            refreshMountEntries()
            statusNotice = "挂载已添加：${mount.displayName()}，正在扫描"
            scanMountsMain(onlyMountId = mount.id, notify = true)
        }
        return null
    }

    /** 点播统一入口：记历史、设直播放守卫、续播 seek 排队、真切流。 */
    fun playLibraryItem(
        item: TvMediaItem, episodeTitle: String?, url: String,
        resumeMs: Long, fullscreen: Boolean
    ) {
        // 起播前置工作（版本选择/历史/挂载定位）异常此前未捕获，
        // 直接自动退出；统一脱敏落盘 + 提示，Error 落盘后上抛。
        runCatching {
        if (url.isBlank()) return
        // 播放优先：取消在途挂载扫描，扫描/刮削不再与播放抢
        // 网络与 CPU（卡顿主因之一）；已扫结果已 partial 落盘，
        // 返回影视库按未完成策略增量续扫，不丢库。
        if (TvMountScanGate.isRunning()) TvMountScanGate.cancel()
        TvMetadataScraper.playbackActive = true
        var full = rehydratedFilm(item)
        var playUrl = url
        // 多版本按画质档位选真实文件：同名条目视为版本（单集/电影），
        // 从标题/副标题/地址真实标记推断分辨率，选最接近档，禁止假升。
        val tier = qualityTierHeight()
        if (tier != null && episodeTitle.isNullOrBlank() && full.episodes.size <= 1) {
            val norm = full.title.trim().lowercase()
            val versions = libraryItemsCache.filter {
                it.title.trim().lowercase() == norm && it.playUrl.isNotBlank() &&
                    it.episodes.size <= 1
            }.distinctBy { it.playUrl }
            if (versions.size > 1) {
                val known = versions.mapNotNull { v ->
                    inferHeight(v.title, v.subText, v.playUrl)?.let { v to it }
                }
                val chosen = known.minWithOrNull(
                    compareBy<Pair<TvMediaItem, Int>> {
                        kotlin.math.abs(
                            kotlin.math.ln(it.second.toDouble() / tier.toDouble())
                        )
                    }.thenByDescending { it.second }
                )?.first
                if (chosen != null) {
                    full = chosen
                    playUrl = chosen.playUrl
                }
            }
        }
        vodItem = full
        vodEpisodeTitle = episodeTitle
        vodMenu = null
        vodControlsVisible = true
        recordLibraryHistory(full, episodeTitle, playUrl, resumeMs)
        directPlaybackUrl = playUrl
        pendingResumeMs = resumeMs
        pendingResumeUrl = playUrl
        if (fullscreen) {
            isFullscreenPreview = true
            showOverlayBar = true
            touchChrome()
        }
        val playMount = tvMountForItem(context, full)
        // WebDAV 鉴权头以当前挂载凭据重建，不用条目落库时的旧
        // Authorization：改密码/换账号后旧头会让全部条目 401
        // 直到重扫（9409 全播不了形态之一）。其余头原样保留；
        // 播放地址与挂载不同源（strm 外链）时扫描器已不带头，
        // 此处只在条目原本带 Authorization 时替换，不新增加。
        val freshHeaders = if (
            playMount?.type == TvMountType.WEBDAV &&
            full.headers.keys.any { it.equals("Authorization", true) }
        ) {
            full.headers.filterKeys {
                !it.equals("Authorization", ignoreCase = true)
            } + playMount.toWebDavConfig().authHeaders()
        } else {
            full.headers
        }
        playStreamDirect(
            playUrl,
            if (episodeTitle.isNullOrBlank()) full.title
                else "${full.title} · $episodeTitle",
            "影视库", headers = freshHeaders,
            verifyCert = playMount?.verifyCert ?: true,
            digestUsername = if (playMount?.type == TvMountType.WEBDAV) {
                playMount.username
            } else "",
            digestPassword = if (playMount?.type == TvMountType.WEBDAV) {
                playMount.password
            } else ""
        )
        }.onFailure { err ->
            logPlaybackStartFailure("Playback start (library)", err)
            if (err is Error) throw err
            statusNotice = "播放启动失败，请稍后重试"
        }
    }

    fun exitVodPlayback() {
        vodMenu = null
        vodLoopEnabled = false
        vodSleepMinutes = 0
        vodShowStats = false
        vodPositionMs = 0L
        vodDurationMs = 0L
        vodBufferedMs = 0L
        vodPlaying = false
        vodVideoTrackOptions = emptyList()
        vodTrackOptions = emptyList()
        playerAdapter.resetTransientPlaybackSession(stopPlayer = true)
        activeStreamUrl = null
        vodItem = null
        vodEpisodeTitle = null
        directPlaybackUrl = null
        isFullscreenPreview = false
        showOverlayBar = true
        chromeVisible = true
    }

    // 刮削暂停门与点播状态同步：退出播放（vodItem 清空）即恢复刮削，
    // 覆盖所有退出路径，不依赖逐处清理。
    SideEffect {
        TvMetadataScraper.playbackActive = vodItem != null
    }

    // 自动播放下一集真实现：点播按 episodes 顺序播下一集（续播位置照旧）。
    SideEffect {
        playNextEpisodeRef = {
        val item = vodItem
        val eps = item?.episodes.orEmpty()
        val idx = eps.indexOfFirst { it.second == directPlaybackUrl }
        if (item != null && idx in 0 until eps.lastIndex) {
            val (t, u) = eps[idx + 1]
            playLibraryItem(item, t, u, resumeMsForUrl(u), fullscreen = true)
            true
        } else false
        }
    }

    /**
     * 按源隔离刷新 EPG：[sourceId] 为空走 global，其余走该源独立
     * 引擎/缓存目录。失败或空结果（count<=0）绝不清空该源已有
     * 节目单、更不影响其它源；非强制刷新在 TTL 内且已有数据时
     * 直接复用，不重复拉取。引擎内部磁盘缓存策略不在本文件可见
     * 范围：进程重启后首次非强制刷新仍调 loadUrl(forceRefresh=false)
     * 由引擎决定读盘或拉网，TTL 只保证进程内不重复刷新。
     */
    fun refreshEpg(
        targetUrl: String = epgUrl,
        forceRefresh: Boolean = true,
        silent: Boolean = false,
        sourceId: String = ""
    ) {
        if (targetUrl.isBlank()) return
        val key = epgKeyFor(sourceId, targetUrl)
        if (sourceId.isNotBlank()) epgUrlBySource[sourceId] = targetUrl
        if (key in epgInFlightKeys) return
        val nowMs = System.currentTimeMillis()
        if (!forceRefresh && (epgCountsByKey[key] ?: 0) > 0 &&
            nowMs - prefs.getLong("epg_ok_$key", 0L) in 0 until epgTtlMs
        ) return
        epgInFlightKeys.add(key)
        epgRefreshing = true
        if (!silent) statusNotice = "正在更新 EPG 节目单…"
        // 主线程先算活跃隔离键，后台清理过期孤儿目录时不读订阅快照表。
        val activeKeys = subscriptions.map { epgKeyFor(it.id, it.epgUrl) }.toSet() +
            epgUrlBySource.map { (id, url) -> epgKeyFor(id, url) } +
            epgInFlightKeys + key
        Thread({
            val count = runCatching {
                epgEngineForKey(key).loadUrl(targetUrl, forceRefresh = forceRefresh)
            }.getOrElse { -1 }
            if (count > 0) {
                // 清理已删源/已改 EPG 地址留下的过期隔离目录（超 TTL
                // 且不在活跃键内）；活跃源与 global 永不触碰。
                runCatching {
                    File(context.cacheDir, "epg_src").listFiles()
                        ?.filter {
                            it.isDirectory && it.name !in activeKeys &&
                                nowMs - it.lastModified() > epgTtlMs
                        }
                        ?.forEach { it.deleteRecursively() }
                }
            }
            uiHandler.post {
                epgInFlightKeys.remove(key)
                epgRefreshing = epgInFlightKeys.isNotEmpty()
                if (count > 0) {
                    epgCountsByKey[key] = count
                    epgProgramCount = epgCountsByKey.values.sum()
                    epgRefreshTick++
                    prefs.edit()
                        .putLong("epg_ok_$key", System.currentTimeMillis())
                        .apply()
                    if (!silent) statusNotice = "EPG 已更新（共 $count 条节目）"
                } else if (!silent) {
                    // 手动刷新才提示；自动/未配置 EPG 不弹失败、不阻塞播放。
                    // 失败/空结果保留旧节目单（计数与引擎数据均不动）。
                    statusNotice = "EPG 加载失败，已保留旧节目单"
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

    /**
     * 订阅内容原子解析：M3U 走 core M3uSubscriptionParser.parseAtomic
     * （名称含逗号按引号外第一个逗号切分、EXTVLCOPT/EXTHTTP/管道请求头
     * 透传、截断整次判失败）；TXT 走 TxtLiveParser.parseAtomic 并预提取
     * 管道请求头按地址回填（名称含逗号、多线路 # 分隔不丢头）；JSON 走
     * JsonLiveParser.parseAtomic（引用型 playlists 在后台线程递归拉取合并）。
     * 返回 (频道表, 探测到的 EPG, 错误文案)：频道表为 null 表示整次失败，
     * 调用方必须保留旧频道表与用户覆盖，禁止写入残缺结果。
     */
    fun parsePlaylistContent(
        raw: String,
        sourceLabel: String,
        depth: Int = 0,
        baseUrl: String? = null
    ): Triple<List<TvChannelItem>?, String?, String> {
        val content = raw.trimStart('\uFEFF').trim()
        if (content.isEmpty()) {
            return Triple(null, null, "订阅内容为空，已保留原频道列表")
        }
        // 拉到网页（登录/验证/门户页）明确分类，不再笼统报解析 0 频道。
        val headLower = content.take(512).lowercase()
        if (headLower.startsWith("<!doctype html") ||
            headLower.startsWith("<html") ||
            (headLower.startsWith("<") && headLower.contains("<head"))
        ) {
            return Triple(
                null, null,
                "订阅地址返回的是网页（可能是登录或验证页），不是频道列表，已保留原频道列表"
            )
        }
        fun makeItem(
            index: Int, name: String, group: String, url: String,
            tvgId: String, logo: String, headers: Map<String, String>
        ): TvChannelItem {
            val cleanName = name.trim()
                .ifEmpty { tvgId.trim() }
                .ifEmpty { "未命名频道" }
            val realGroup = group.trim().takeIf {
                it.isNotEmpty() && it != "默认分组" && it != "全部频道" &&
                    it != "未分类"
            }
            return TvChannelItem(
                id = "${sourceLabel}_${index}_${(cleanName + url).hashCode()}",
                name = cleanName,
                group = realGroup ?: "默认分组",
                groupTitle = realGroup,
                categoryStatus = if (realGroup != null) {
                    TvCategoryStatus.PARSED
                } else {
                    TvCategoryStatus.MISSING_IN_SOURCE
                },
                url = url.trim(),
                tvgId = tvgId.trim(),
                logoUrl = logo.trim(),
                headers = headers,
                sourceId = sourceLabel,
                stableKey = stableKeyOf(sourceLabel, tvgId, cleanName)
            )
        }
        // JSON 订阅（TVBox lives/channels 等形状）
        if (content.startsWith("{") || content.startsWith("[")) {
            val outcome = JsonLiveParser.parseAtomic(content)
            if (!outcome.success) return Triple(null, null, outcome.error)
            val items = outcome.result.channels.mapIndexed { index, ch ->
                makeItem(
                    index, ch.name, ch.group, ch.url, "", ch.logo, ch.headers
                )
            }.toMutableList()
            var detectedEpg = outcome.result.channels
                .firstOrNull { it.epgUrl.isNotBlank() }?.epgUrl
            // 引用型 playlist：后台递归拉取解析合并（限深防环）。
            if (outcome.result.playlists.isNotEmpty() && depth >= 2) {
                return Triple(null, null, "订阅引用层级过深，已保留原频道列表")
            }
            if (depth < 2) {
                for (ref in outcome.result.playlists) {
                    if (detectedEpg.isNullOrBlank() && ref.epgUrl.isNotBlank()) {
                        detectedEpg = ref.epgUrl
                    }
                    val body = runCatching {
                        GithubMirrorFetcher.fetchTextWithMirrors(ref.url).first
                    }.getOrNull()
                        ?: return Triple(null, null, "订阅引用拉取失败，已保留原频道列表")
                    val nested = parsePlaylistContent(body, sourceLabel, depth + 1)
                    if (nested.first == null) {
                        return Triple(null, null, nested.third.ifBlank {
                            "订阅引用解析失败，已保留原频道列表"
                        })
                    }
                    nested.first?.let { nestedItems ->
                        val offset = items.size
                        items.addAll(
                            nestedItems.mapIndexed { i, item ->
                                item.copy(
                                    id = "${sourceLabel}_${offset + i}_" +
                                        (item.name + item.url).hashCode()
                                )
                            }
                        )
                    }
                    if (detectedEpg.isNullOrBlank()) detectedEpg = nested.second
                }
            }
            return if (items.isEmpty()) {
                Triple(null, detectedEpg, "未解析到可用频道，已保留原频道列表")
            } else {
                Triple(items, detectedEpg, "")
            }
        }
        // HLS 播放清单本身（订阅链接直指 .m3u8 流）：整链即一个频道，
        // 不把分片当频道。名称取主机名，用户可在频道管理改名。
        val lowerAll = content.lowercase()
        if ((lowerAll.contains("#ext-x-stream-inf") ||
                lowerAll.contains("#ext-x-targetduration")) &&
            !baseUrl.isNullOrBlank() && TvPlaylistFormats.isAllowedStreamUrl(baseUrl)
        ) {
            val host = runCatching { java.net.URI(baseUrl).host }.getOrNull()
                .orEmpty().ifBlank { "直播流" }
            return Triple(
                listOf(makeItem(0, host, "默认分组", baseUrl, "", "", emptyMap())),
                null, ""
            )
        }
        // 格式判定顺序（根因修复）：M3U/TXT 小视分组必须先于嗅探格式。
        // EXTINF 行含逗号+tvg-logo 的 https 地址，曾被 CSV 嗅探劫持，
        // 整表只剩裸 URL 行，台名变「频道 N」、group-title 全丢分类为空。
        val lower = content.lowercase()
        val isM3u = lower.contains("#extinf") || lower.contains("#extm3u")
        val hasTxtGenre = lower.contains(",#genre#")
        // PLS/XSPF/ASX/WPL/OPML/通用XML/CSV/TSV/YAML：内容嗅探解析，
        // 协议白名单与条目上限在解析器内把关；空表整次判失败保旧表。
        if (!isM3u && !hasTxtGenre) TvPlaylistFormats.parse(content, baseUrl)?.let { parsed ->
            if (parsed.isEmpty()) {
                return Triple(null, null, "未解析到可用频道（格式不支持或地址不合法），已保留原频道列表")
            }
            return Triple(
                parsed.mapIndexed { index, e ->
                    makeItem(index, e.name, e.group, e.url, "", e.logo, e.headers)
                }, null, ""
            )
        }
        val isTxt = !isM3u && (
            hasTxtGenre ||
                Regex(""",\s*(https?|rtsp|rtmp|udp|rtp)://""").containsMatchIn(lower)
            )
        if (isTxt) {
            // 预提取管道请求头（url|User-Agent=..&Referer=..）：先按地址
            // 记录并从文本剥离，避免请求头污染地址校验或在 TXT 分支丢失。
            val headersByUrl = mutableMapOf<String, Map<String, String>>()
            val pipeRegex = Regex(
                """((?:https?|rtsp|rtmp|udp|rtp)://[^\s#|,]+)\|([^\s#]+)""",
                RegexOption.IGNORE_CASE
            )
            pipeRegex.findAll(content).forEach { match ->
                val url = match.groupValues[1].trim()
                val headers = mutableMapOf<String, String>()
                match.groupValues[2].split("&").forEach { pair ->
                    val k = pair.substringBefore("=").trim()
                    val vRaw = pair.substringAfter("=", "").trim()
                    val v = runCatching {
                        java.net.URLDecoder.decode(vRaw, "UTF-8")
                    }.getOrDefault(vRaw)
                    val canonical = when (k.lowercase()) {
                        "user-agent", "ua" -> "User-Agent"
                        "referer", "referrer" -> "Referer"
                        "cookie" -> "Cookie"
                        "origin" -> "Origin"
                        else -> k
                    }
                    if (PlaybackUrlSafety.isSafeHeaderName(canonical) &&
                        PlaybackUrlSafety.isSafeHeaderValue(v)
                    ) {
                        headers[canonical] = v
                    }
                }
                if (headers.isNotEmpty()) headersByUrl[url] = headers
            }
            val cleaned = pipeRegex.replace(content) { it.groupValues[1] }
            val outcome = TxtLiveParser.parseAtomic(cleaned)
            if (!outcome.success) return Triple(null, null, outcome.error)
            val items = outcome.channels.mapIndexed { index, ch ->
                makeItem(
                    index, ch.name, ch.group, ch.url, "", "",
                    headersByUrl[ch.url].orEmpty()
                )
            }
            return if (items.isEmpty()) {
                Triple(null, null, "未解析到可用频道，已保留原频道列表")
            } else {
                Triple(items, null, "")
            }
        }
        // M3U / 裸地址列表：core 原子解析（截断/HLS 清单/空结果整次失败）。
        val outcome = M3uSubscriptionParser.parseAtomic(content, sourceLabel, baseUrl)
        if (!outcome.success) {
            return Triple(null, outcome.report.epgUrl, outcome.error)
        }
        val items = outcome.channels.mapIndexed { index, ch ->
            makeItem(
                index, ch.name, ch.rawGroup.orEmpty(), ch.streamUrl,
                ch.tvgId.orEmpty(), ch.logoUrl.orEmpty(), ch.httpHeaders
            )
        }
        return Triple(items, outcome.report.epgUrl, "")
    }

    val homeCache = remember(context) { HomeCacheStore(context) }

    fun saveChannelsSnapshot(list: List<TvChannelItem>) {
        // 大表序列化+落盘走后台线程，绝不阻塞主页首帧/遥控响应。
        val copy = list.toList()
        val subUrls = subscriptions.associate { it.id to it.url }
        val runId = TvScanTrace.newRunId()
        Thread({
          runCatching {
            TvScanTrace.log(runId, "", "snapshot",
                TvScanStage.DB_TRANSACTION_STARTED, copy.size)
            val arr = JSONArray()
            copy.filter { !TvPinLockManager.isChannelProtected(context, it.name, it.group) }.forEach { ch ->
                arr.put(
                    JSONObject()
                        .put("id", ch.id)
                        .put("name", ch.name)
                        .put("group", ch.group)
                        .put("url", ch.url)
                        .put("tvgId", ch.tvgId)
                        .put("logoUrl", ch.logoUrl)
                        .put("headers", JSONObject(ch.headers))
                        .put("sourceId", ch.sourceId)
                        .put("stableKey", stableKeyOf(ch))
                        .put("groupTitle", ch.groupTitle ?: JSONObject.NULL)
                        .put("categoryStatus", ch.categoryStatus.name)
                )
            }
            homeCache.saveHomeMenuSnapshot(arr.toString())
            // 元数据与快照同批提交：频道/分类计数、指纹、解析版本、
            // 完整性一次 commit；失败则下次判读不完整重拉，不假命中。
            val nowMs = System.currentTimeMillis()
            val metas = copy.groupBy { it.sourceId }
                .filterKeys { it.isNotBlank() && subUrls.containsKey(it) }
                .map { (id, items) ->
                    TvSubscriptionCacheMeta.Meta(
                        subscriptionId = id,
                        sourceFingerprint =
                            TvSubscriptionCacheMeta.fingerprint(subUrls[id]!!),
                        parserVersion = TvSubscriptionCacheMeta.PARSER_VERSION,
                        channelCount = items.size,
                        categoryCount = items.mapNotNull { it.groupTitle }
                            .distinct().size,
                        etag = null, lastModifiedMs = 0L,
                        lastSuccessfulSyncMs = nowMs,
                        cacheVersion = TvSubscriptionCacheMeta.CACHE_VERSION,
                        isComplete = true
                    )
                }
            val committed = TvSubscriptionCacheMeta.commit(
                context, metas, subUrls.keys)
            TvScanTrace.log(runId, "", "snapshot",
                if (committed) TvScanStage.DB_TRANSACTION_COMMITTED
                else TvScanStage.SCAN_FAILED, copy.size)
          }.onFailure {
            TvScanTrace.log(runId, "", "snapshot",
                TvScanStage.SCAN_FAILED, copy.size)
          }
        }, "BuluskyTvSnapshotSave").start()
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
                            id = obj.optString("id", "").ifBlank {
                                "ch-" + (obj.optString("name", "") + url)
                                    .hashCode().toString()
                            },
                            name = obj.optString("name", "未命名频道"),
                            group = obj.optString("group", "全部频道"),
                            url = url,
                            tvgId = obj.optString("tvgId", ""),
                            logoUrl = obj.optString("logoUrl", ""),
                            headers = obj.optJSONObject("headers")?.let { h ->
                                h.keys().asSequence().associateWith { h.optString(it, "") }.filterValues { it.isNotEmpty() }
                            } ?: emptyMap(),
                            sourceId = obj.optString("sourceId", "")
                                .ifBlank {
                                    obj.optString("id", "").substringBefore("_")
                                },
                            stableKey = obj.optString("stableKey", ""),
                            groupTitle = if (obj.has("groupTitle") &&
                                !obj.isNull("groupTitle")
                            ) obj.optString("groupTitle").ifBlank { null }
                            else null,
                            categoryStatus = runCatching {
                                TvCategoryStatus.valueOf(
                                    obj.optString("categoryStatus", "")
                                )
                            }.getOrDefault(
                                // 旧快照无分类字段：关联缺失，与源无分类区分。
                                TvCategoryStatus.RELATION_MISSING
                            )
                        )
                    )
                }
            }
            restored
        }.getOrDefault(emptyList())
    }

    fun fetchSourceChannelsLocked(
        sub: TvSubscriptionItem,
        trigger: String
    ): Triple<List<TvChannelItem>?, String?, String> {
        val runId = TvScanTrace.newRunId()
        TvScanTrace.log(runId, sub.id, trigger,
            TvScanStage.SUBSCRIPTION_REQUESTED)
        TvScanTrace.log(runId, sub.id, trigger,
            TvScanStage.DOWNLOAD_STARTED)
        var normalized = normalizeXtreamUrl(sub.url.trim())
        // scheme 大小写不敏感（旧逻辑只认小写 http://，HTTP:// 开头会被
        // 当成订阅正文解析，整表 0 频道）；无 scheme 的主机/路径写法补 http。
        val schemeEnd = normalized.indexOf("://")
        if (schemeEnd > 0) {
            normalized = normalized.substring(0, schemeEnd).lowercase() +
                normalized.substring(schemeEnd)
        } else if (!normalized.contains(" ") && !normalized.contains("\n") &&
            !normalized.startsWith("{") && !normalized.startsWith("[") &&
            !normalized.contains("#EXTINF", ignoreCase = true) &&
            (normalized.contains('.') || normalized.contains(':'))
        ) {
            normalized = "http://$normalized"
        }
        val mirrors = when (githubProxyMode) {
            "ghfast" -> listOf(
                "https://ghfast.top/", "https://gh-proxy.com/")
            "ghproxy" -> listOf(
                "https://gh-proxy.com/", "https://ghfast.top/")
            "custom" -> listOfNotNull(
                githubProxyCustom.trim()
                    .takeIf { it.startsWith("https://") }
                    ?.let { if (it.endsWith("/")) it else "$it/" },
                "https://ghfast.top/")
            else -> emptyList()
        }
        fun mirrorsFor(url: String): List<String> =
            // 含凭据类参数的地址永不走第三方镜像（防 token/key/auth 泄露）。
            if (url.contains("github", ignoreCase = true) &&
                !Regex(
                    "(?i)[?&](token|access_token|api[_-]?key|key|auth|secret|" +
                        "sign|signature|credential|password|passwd|username)="
                ).containsMatchIn(url)
            ) mirrors else emptyList()
        if (normalized.startsWith("http://") || normalized.startsWith("https://")) {
            if (!PlaybackUrlSafety.isHttpUrl(normalized)) {
                return Triple(null, null, "订阅地址不合法，已保留原频道列表")
            }
            val fetched = runCatching {
                GithubMirrorFetcher.fetchTextDetailed(
                    normalized, mirrorsFor(normalized),
                    preferMirror = githubProxyMode != "direct"
                )
            }.getOrElse { err ->
                return Triple(
                    null, null,
                    sanitizeNotice(err.message ?: "订阅拉取失败，已保留原频道列表")
                )
            }
            TvScanTrace.log(runId, sub.id, trigger,
                TvScanStage.DOWNLOAD_COMPLETED)
            TvScanTrace.log(runId, sub.id, trigger,
                TvScanStage.PARSE_STARTED)
            // 相对播放地址按重定向后的最终地址解析。
            val parsed = parsePlaylistContent(
                fetched.body, sub.id, baseUrl = fetched.finalUrl)
            TvScanTrace.log(runId, sub.id, trigger,
                if (parsed.first != null) TvScanStage.PARSE_COMPLETED
                else TvScanStage.SCAN_FAILED, parsed.first?.size ?: -1)
            return parsed
        }
        // 直播流直链订阅（rtsp/rtmp 等单频道）：整链即一个频道。
        if (TvPlaylistFormats.isAllowedStreamUrl(normalized) &&
            !normalized.startsWith("http://") && !normalized.startsWith("https://") &&
            !normalized.contains("\n")
        ) {
            val host = runCatching { java.net.URI(normalized).host }.getOrNull()
                .orEmpty().ifBlank { sub.name }
            return Triple(
                listOf(
                    TvChannelItem(
                        id = "${sub.id}_0_" + (host + normalized).hashCode(),
                        name = sub.name.ifBlank { host },
                        group = "默认分组",
                        url = normalized,
                        sourceId = sub.id,
                        stableKey = stableKeyOf(sub.id, "", sub.name.ifBlank { host })
                    )
                ), null, ""
            )
        }
        if (normalized.contains("#EXTINF", ignoreCase = true) ||
            normalized.contains("://") || normalized.trimStart().startsWith("{") ||
            normalized.trimStart().startsWith("[") ||
            normalized.trimStart().startsWith("<") ||
            normalized.contains("[playlist]", ignoreCase = true)
        ) {
            return parsePlaylistContent(normalized, sub.id)
        }
        return Triple(null, null, "订阅地址不合法，已保留原频道列表")
    }

    /**
     * 拉取并原子解析单个订阅源（后台线程调用）：成功返回频道表，失败返回
     * null + 中文原因（不含地址），调用方保留该源旧频道与用户覆盖。
     */
    fun fetchSourceChannels(
        sub: TvSubscriptionItem,
        trigger: String = "fetch"
    ): Triple<List<TvChannelItem>?, String?, String> {
        // 同源互斥：全量/单源/管理拉取并发时串行，防覆盖竞态。
        return TvSubscriptionLocks.withLock(sub.id) {
            fetchSourceChannelsLocked(sub, trigger)
        }
    }


    fun adoptDetectedEpg(detected: String?, sourceId: String = "") {
        // 该源自己的 EPG 先进该源隔离区刷新（TTL 内自动跳过），
        // 与 global 互不覆盖；源无自带 EPG 时其频道查询退回 global。
        if (sourceId.isNotBlank() && !detected.isNullOrBlank() &&
            PlaybackUrlSafety.isHttpUrl(detected)
        ) {
            refreshEpg(detected, forceRefresh = false, silent = true, sourceId = sourceId)
        }
        // 订阅自带 EPG 只在用户未手动设置时采用，不静默覆盖手动地址。
        val epgIsAuto = prefs.getBoolean("pref_epg_auto", true)
        if (epgIsAuto && !detected.isNullOrBlank() && detected != epgUrl &&
            PlaybackUrlSafety.isHttpUrl(detected)
        ) {
            epgUrl = detected
            putEncryptedPref("pref_epg_url", epgUrl)
        }
        if ((epgCountsByKey["global"] ?: 0) == 0 && epgUrl.isNotBlank()) {
            refreshEpg(epgUrl, forceRefresh = false, silent = true)
        }
    }

    fun reloadAllSubscriptions(silent: Boolean = false) {
        val generation = ++reloadGeneration
        val activeSubs = subscriptions.filter { it.enabled }
        // 全量重拉也记尝试时刻：失败源不被自动循环每分钟重试。
        val attemptNow = System.currentTimeMillis()
        activeSubs.forEach { sourceAutoAttemptMs[it.id] = attemptNow }
        android.util.Log.i(
            "BuluskyScan",
            "sub-reload gen=$generation silent=$silent " +
                "sources=${activeSubs.size}"
        )
        if (activeSubs.isEmpty()) {
            // 无启用源：频道表清空，收藏/历史/用户覆盖保留不清除。
            publishChannels(emptyList())
            currentChannelIndex = 0
            return
        }
        val playingUrlBeforeRefresh = activeChannel?.url
        val oldRaw = rawChannels.toList()
        Thread({
            val collected = mutableListOf<TvChannelItem>()
            var foundEpg: String? = null
            // 每源 EPG 分别收集、分别进隔离区刷新，不再首源赢家通吃。
            val epgBySource = mutableMapOf<String, String>()
            val successIds = mutableSetOf<String>()
            val failures = mutableListOf<String>()
            val failureBySource = mutableMapOf<String, String>()
            // 原子刷新：单源失败保留该源旧频道，残缺结果不整表替换。
            val oldBySource = oldRaw.groupBy { it.sourceId }
            for (sub in activeSubs) {
                val (items, parsedEpg, error) = fetchSourceChannels(sub, "reload-all")
                if (items != null) {
                    collected.addAll(items)
                    successIds.add(sub.id)
                    val subEpg = sub.epgUrl.ifBlank { parsedEpg.orEmpty() }
                    if (subEpg.isNotBlank()) epgBySource[sub.id] = subEpg
                    if (foundEpg == null) {
                        foundEpg = subEpg.ifBlank { null }
                    }
                } else {
                    oldBySource[sub.id]?.let { collected.addAll(it) }
                    failures.add("「${sub.name}」$error")
                    failureBySource[sub.id] = error
                }
            }
            uiHandler.post {
                if (generation != reloadGeneration) return@post
                // 每源失败分类落到订阅行（设置页可见），成功源清除旧错误。
                failureBySource.forEach { (id, err) ->
                    subscriptionLastErrors[id] = err
                }
                successIds.forEach { subscriptionLastErrors.remove(it) }
                // 完成时按当前订阅表过滤/合并：刷新期间新增的源频道保留，
                // 已删/停用/改址源的旧结果不复活（替代旧 reloadGeneration
                // 递增作废整轮结果——那会让新源频道被静默丢弃）。
                val capturedUrls = activeSubs.associate { it.id to it.url }
                val stillValidIds = subscriptions.filter { sub ->
                    sub.enabled && capturedUrls[sub.id] == sub.url
                }.map { it.id }.toSet()
                val extraCurrent = rawChannels.filter { ch ->
                    ch.sourceId !in stillValidIds &&
                        subscriptions.any { it.id == ch.sourceId && it.enabled }
                }
                val mergedCollected =
                    collected.filter { it.sourceId in stillValidIds } + extraCurrent
                collected.clear()
                collected.addAll(mergedCollected)
                successIds.retainAll(stillValidIds)
                if (successIds.isNotEmpty()) saveChannelsSnapshot(collected)
                if (collected.isEmpty()) {
                    statusNotice = if (failures.isNotEmpty()) {
                        failures.first()
                    } else {
                        "未解析到可用频道，请检查网络或订阅源"
                    }
                    return@post
                }
                // 订阅更新成功：对应线路测速结果失效，重新测速选线。
                if (successIds.isNotEmpty()) {
                    TvRouteSpeedTester.invalidate(collected.map { it.url })
                }
                publishChannels(collected)
                if (successIds.isNotEmpty()) {
                    val now = System.currentTimeMillis()
                    for (i in subscriptions.indices) {
                        if (subscriptions[i].id in successIds) {
                            subscriptions[i] =
                                subscriptions[i].copy(lastUpdateTs = now)
                        }
                    }
                    persistSubscriptions()
                    subLastUpdateTs = now
                    prefs.edit().putLong("pref_sub_last_update_ts", now).apply()
                }
                // 同步收藏按 URL 对齐到新加载的频道 id（同步时频道可能尚未加载）；
                // 被删频道的收藏记录保留，不在此清除。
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
                val effective = allChannels.toList()
                val matchedIdx = if (!targetUrl.isNullOrBlank()) {
                    effective.indexOfFirst { it.url == targetUrl }
                } else -1
                // 刷新不重置用户分类/频道位置：索引只做边界钳制，
                // 分类与焦点由现有状态保持（切导航回来不丢）。
                if (collected.isNotEmpty()) {
                    currentChannelIndex = currentChannelIndex
                        .coerceIn(0, collected.lastIndex)
                }
                statusNotice = when {
                    failures.isNotEmpty() && successIds.isNotEmpty() ->
                        "已更新 ${collected.size} 个频道；${failures.first()}"
                    failures.isNotEmpty() -> failures.first()
                    silent -> "已静默更新 ${collected.size} 个频道"
                    else -> "已加载 ${collected.size} 个频道"
                }
                epgBySource.forEach { (id, url) -> adoptDetectedEpg(url, id) }
                adoptDetectedEpg(foundEpg)
            }
        }, "BuluskyTvSubLoad").start()
    }

    /**
     * 立即更新单个订阅源（原子刷新）：成功替换该源频道并更新上次更新
     * 时间，失败保留旧频道与用户覆盖并如实提示。
     */
    fun refreshSingleSource(sourceId: String, notify: Boolean = true) {
        val sub = subscriptions.firstOrNull { it.id == sourceId } ?: return
        val reqGen = (sourceRefreshGen[sourceId] ?: 0) + 1
        sourceRefreshGen[sourceId] = reqGen
        sourceAutoAttemptMs[sourceId] = System.currentTimeMillis()
        val reqUrl = sub.url
        if (notify) statusNotice = "正在更新订阅「${sub.name}」…"
        Thread({
            val (items, parsedEpg, error) = fetchSourceChannels(sub, "refresh-single")
            uiHandler.post {
                // 旧结果不得覆盖：已被同源更新的刷新取代，或源已删/改址。
                // 不再因全量重载代次变化整结果静默丢弃（添加新源后其它操作
                // 触发代次递增会让新源频道永不出现且无任何提示）；合并时
                // 只替换本源条目，与全量重载完成合并互不覆盖。
                if (sourceRefreshGen[sourceId] != reqGen ||
                    subscriptions.firstOrNull { it.id == sourceId }?.url != reqUrl
                ) return@post
                if (items == null) {
                    subscriptionLastErrors[sourceId] = error
                    if (notify) {
                        statusNotice = "「${sub.name}」更新失败：$error"
                    }
                    refreshChannelEntries()
                    return@post
                }
                subscriptionLastErrors.remove(sourceId)
                val now = System.currentTimeMillis()
                val idx = subscriptions.indexOfFirst { it.id == sourceId }
                if (idx >= 0) {
                    subscriptions[idx] = subscriptions[idx].copy(lastUpdateTs = now)
                    persistSubscriptions()
                }
                subLastUpdateTs = now
                prefs.edit().putLong("pref_sub_last_update_ts", now).apply()
                managerChannelCache[sourceId] = items
                val current = subscriptions.firstOrNull { it.id == sourceId }
                if (current?.enabled == true) {
                    val oldRaw = rawChannels.toList()
                    val insertAt = oldRaw.indexOfFirst { it.sourceId == sourceId }
                    val others = oldRaw.filter { it.sourceId != sourceId }
                    val newRaw = others.toMutableList().apply {
                        addAll(
                            if (insertAt < 0) size else insertAt.coerceAtMost(size),
                            items
                        )
                    }
                    saveChannelsSnapshot(newRaw)
                    TvRouteSpeedTester.invalidate(items.map { it.url })
                    publishChannels(newRaw)
                } else {
                    refreshChannelEntries()
                }
                if (notify) {
                    statusNotice = "已更新「${sub.name}」：${items.size} 个频道"
                }
                adoptDetectedEpg(
                    sub.epgUrl.ifBlank { parsedEpg.orEmpty() }.ifBlank { null },
                    sourceId = sub.id
                )
            }
        }, "BuluskyTvSubRefreshOne").start()
    }

    /**
     * 频道管理数据加载：已有原始表直接填充；停用/未加载源后台拉取一份
     * 供管理（不进直播表），失败如实提示且保留已有条目。
     */
    fun requestChannelData(sourceId: String) {
        managerSourceId = sourceId
        channelEntriesState = buildChannelEntries(sourceId)
        if (channelEntriesState.isNotEmpty() ||
            rawChannels.any { it.sourceId == sourceId } ||
            managerChannelCache.containsKey(sourceId)
        ) return
        val sub = subscriptions.firstOrNull { it.id == sourceId } ?: return
        val reqUrl = sub.url
        statusNotice = "正在加载「${sub.name}」频道数据…"
        Thread({
            val (items, _, error) = fetchSourceChannels(sub, "manager")
            uiHandler.post {
                if (managerSourceId != sourceId) return@post
                if (subscriptions.firstOrNull { it.id == sourceId }?.url !=
                    reqUrl
                ) return@post
                if (items == null) {
                    subscriptionLastErrors[sourceId] = error
                    statusNotice = "「${sub.name}」频道加载失败：$error"
                    return@post
                }
                subscriptionLastErrors.remove(sourceId)
                managerChannelCache[sourceId] = items
                val current = subscriptions.firstOrNull { it.id == sourceId }
                if (current?.enabled == true &&
                    rawChannels.none { it.sourceId == sourceId }
                ) {
                    publishChannels(rawChannels.toList() + items)
                }
                channelEntriesState = buildChannelEntries(sourceId)
                statusNotice = "已加载「${sub.name}」${items.size} 个频道"
            }
        }, "BuluskyTvChannelData").start()
    }

    // ---- 设置页订阅回调真接线（全部真持久化到现有订阅存储） ----

    fun addSourceFromSettings(
        name: String, url: String, sourceEpgUrl: String,
        autoUpdate: Boolean, intervalHours: Int
    ) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty() || PlaybackUrlSafety.hasControlCharacters(cleanUrl)) {
            statusNotice = "订阅地址不合法，未添加"
            return
        }
        // 重复地址已在设置页弹窗确认（更新已有/仍然添加），此处尊重用户选择。
        val item = TvSubscriptionItem(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifEmpty { "直播源 ${subscriptions.size + 1}" },
            url = cleanUrl,
            enabled = true,
            isVod = name.contains("点播") || cleanUrl.contains("vod", ignoreCase = true),
            epgUrl = sourceEpgUrl.trim(),
            autoUpdate = autoUpdate,
            intervalHours = intervalHours.coerceIn(1, 720)
        )
        subscriptions.add(item)
        persistSubscriptions()
        // 分类筛选残留会让新源频道在直播页被过滤得无影无踪：添加后回全部。
        selectedCategory = "全部"
        selectedSubCategory = ""
        prefs.edit().putBoolean("default_sub_seeded_v1", true).apply()
        statusNotice = "已添加订阅「${item.name}」，正在首次更新…"
        refreshSingleSource(item.id)
    }

    fun saveSourceFromSettings(entry: PandaSourceEntry, testAfterSave: Boolean) {
        val idx = subscriptions.indexOfFirst { it.id == entry.id }
        if (idx < 0) return
        val old = subscriptions[idx]
        val cleanUrl = entry.url.trim()
        if (cleanUrl.isEmpty() || PlaybackUrlSafety.hasControlCharacters(cleanUrl)) {
            statusNotice = "订阅地址不合法，未保存"
            return
        }
        val updated = old.copy(
            name = entry.name.trim().ifEmpty { old.name },
            url = cleanUrl,
            enabled = entry.enabled,
            epgUrl = entry.epgUrl.trim(),
            autoUpdate = entry.autoUpdate,
            intervalHours = entry.intervalHours.coerceIn(1, 720)
        )
        subscriptions[idx] = updated
        persistSubscriptions()
        if (updated.epgUrl.isNotBlank() && updated.epgUrl != old.epgUrl &&
            PlaybackUrlSafety.isHttpUrl(updated.epgUrl)
        ) {
            epgUrl = updated.epgUrl
            prefs.edit().putBoolean("pref_epg_auto", false).apply()
            putEncryptedPref("pref_epg_url", epgUrl)
            refreshEpg(epgUrl, forceRefresh = true, silent = true)
            // 该源隔离区同步换新地址刷新（新键新目录，旧区按 TTL 清理）。
            refreshEpg(updated.epgUrl, forceRefresh = true, silent = true, sourceId = updated.id)
        }
        when {
            !updated.enabled && old.enabled -> {
                publishChannels(rawChannels.filter { it.sourceId != updated.id })
                saveChannelsSnapshot(rawChannels.toList())
                statusNotice = "已停用订阅「${updated.name}」"
            }
            testAfterSave || updated.url != old.url ||
                (updated.enabled && !old.enabled) -> {
                statusNotice = "已保存订阅「${updated.name}」，正在更新…"
                refreshSingleSource(updated.id)
            }
            else -> statusNotice = "已保存订阅「${updated.name}」"
        }
    }

    fun moveSourceFromSettings(sourceId: String, delta: Int) {
        val idx = subscriptions.indexOfFirst { it.id == sourceId }
        val target = idx + delta
        if (idx < 0 || target !in subscriptions.indices) return
        val item = subscriptions.removeAt(idx)
        subscriptions.add(target, item)
        persistSubscriptions()
        // 频道表按新订阅顺序重排（线路优先级随调序生效）。
        val order = subscriptions.mapIndexed { i, sub -> sub.id to i }.toMap()
        publishChannels(
            rawChannels.toList().sortedBy { order[it.sourceId] ?: Int.MAX_VALUE }
        )
    }

    fun setSubIntervalHoursFromSettings(hours: Int) {
        subIntervalHours = hours.coerceIn(1, 720)
        prefs.edit().putInt("pref_sub_interval_hours", subIntervalHours).apply()
    }

    fun toggleSourceFromSettings(sourceId: String) {
        val idx = subscriptions.indexOfFirst { it.id == sourceId }
        if (idx < 0) return
        val cur = subscriptions[idx]
        subscriptions[idx] = cur.copy(enabled = !cur.enabled)
        persistSubscriptions()
        if (cur.enabled) {
            publishChannels(rawChannels.filter { it.sourceId != sourceId })
            saveChannelsSnapshot(rawChannels.toList())
            statusNotice = "已停用订阅「${cur.name}」"
        } else {
            refreshSingleSource(sourceId)
        }
    }

    fun deleteSourceFromSettings(sourceId: String) {
        val removed = subscriptions.firstOrNull { it.id == sourceId } ?: return
        subscriptions.removeAll { it.id == sourceId }
        subscriptionLastErrors.remove(sourceId)
        persistSubscriptions(allowEmpty = true)
        context.getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
            .edit().remove("latest_url").remove("latest_name")
            .remove("latest_time").apply()
        managerChannelCache.remove(sourceId)
        sourceRefreshGen[sourceId] = (sourceRefreshGen[sourceId] ?: 0) + 1
        // 频道撤下，收藏/历史/用户覆盖保留（频道回来自动恢复对齐）。
        // 快照同步更新，重启不复活已删源频道。
        publishChannels(rawChannels.filter { it.sourceId != sourceId })
        saveChannelsSnapshot(rawChannels.toList())
        statusNotice = "已删除订阅「${removed.name}」（收藏与观看历史保留）"
    }

    // ---- 频道用户覆盖回调（加密持久化，刷新后仍生效） ----

    fun overrideKeyForEntry(entryId: String): String? =
        channelEntryKeyMap[entryId.substringBefore("#split")]

    fun updateChannelOverride(
        entryId: String,
        transform: (TvChannelOverride) -> TvChannelOverride
    ) {
        val key = overrideKeyForEntry(entryId) ?: return
        val map = loadChannelOverrides()
        val next = transform(map[key] ?: TvChannelOverride())
        if (next == TvChannelOverride()) map.remove(key) else map[key] = next
        if (!saveChannelOverrides(map)) {
            statusNotice = "频道修改保存失败：加密不可用，已保留原设置"
            return
        }
        publishChannels(rawChannels.toList())
    }

    fun mergeChannelFromSettings(entryId: String, targetEntryId: String) {
        val key = overrideKeyForEntry(entryId) ?: return
        val targetKey = overrideKeyForEntry(targetEntryId) ?: return
        if (key == targetKey) return
        val map = loadChannelOverrides()
        map[key] = (map[key] ?: TvChannelOverride()).copy(
            mergedIntoKey = targetKey, splitLines = false
        )
        // 目标链若绕回源频道则解除那一环，避免合并成环。
        var chainKey = targetKey
        val seen = mutableSetOf<String>()
        while (chainKey.isNotBlank() && seen.add(chainKey)) {
            val node = map[chainKey] ?: break
            if (node.mergedIntoKey == key) {
                val cleared = node.copy(mergedIntoKey = "")
                if (cleared == TvChannelOverride()) map.remove(chainKey)
                else map[chainKey] = cleared
                break
            }
            chainKey = node.mergedIntoKey
        }
        if (!saveChannelOverrides(map)) {
            statusNotice = "频道合并保存失败：加密不可用，已保留原设置"
            return
        }
        publishChannels(rawChannels.toList())
        statusNotice = "已合并频道，线路并入目标频道"
    }

    fun splitChannelFromSettings(entryId: String) {
        val key = overrideKeyForEntry(entryId) ?: return
        val map = loadChannelOverrides()
        map[key] = (map[key] ?: TvChannelOverride()).copy(
            splitLines = true, mergedIntoKey = ""
        )
        // 拆分同时解除合并进本频道的记录（合并的撤销路径）。
        map.keys.toList().forEach { otherKey ->
            val other = map[otherKey] ?: return@forEach
            if (otherKey != key && other.mergedIntoKey == key) {
                val cleared = other.copy(mergedIntoKey = "")
                if (cleared == TvChannelOverride()) map.remove(otherKey)
                else map[otherKey] = cleared
            }
        }
        if (!saveChannelOverrides(map)) {
            statusNotice = "频道拆分保存失败：加密不可用，已保留原设置"
            return
        }
        publishChannels(rawChannels.toList())
        statusNotice = "已拆分线路为独立频道"
    }

    fun lockChannelLineFromSettings(entryId: String, lineIndex: Int) {
        val key = overrideKeyForEntry(entryId) ?: return
        if (lineIndex < 0) {
            updateChannelOverride(entryId) { it.copy(lockedLineUrl = "") }
            statusNotice = "已解除线路锁定，恢复自动选线"
            return
        }
        val sourceChannels = rawChannels.filter { it.sourceId == managerSourceId }
            .ifEmpty { managerChannelCache[managerSourceId].orEmpty() }
        val route = if (entryId.contains("#split")) {
            val splitIndex = entryId.substringAfter("#split").toIntOrNull() ?: -1
            sourceChannels.filter { stableKeyOf(it) == key }
                .distinctBy { it.url }.getOrNull(splitIndex)
        } else {
            routesForEntryKey(key, sourceChannels).getOrNull(lineIndex)
        }
        if (route == null) {
            statusNotice = "该线路已不存在，未锁定"
            return
        }
        updateChannelOverride(entryId) { it.copy(lockedLineUrl = route.url) }
        statusNotice = "已锁定线路 ${lineIndex + 1}，不再自动换线"
    }

    fun addOrPushSubscription(
        name: String, url: String, replaceAll: Boolean = false,
        closeQrScreen: Boolean = true
    ) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return
        val cleanName = name.trim().ifEmpty { "直播源 ${subscriptions.size + 1}" }
        val isVodGuess = cleanName.contains("点播") || cleanUrl.contains("vod", ignoreCase = true)
        // 同址重推复用原 id 与单源设置：换 id 会让频道 id/EPG
        // 隔离区/收藏覆盖全部对不上，表现为分类与收藏丢失。
        val existingSameUrl = subscriptions.firstOrNull {
            it.url.equals(cleanUrl, ignoreCase = true)
        }
        if (replaceAll) {
            subscriptions.clear()
        } else {
            subscriptions.removeAll { it.url.equals(cleanUrl, ignoreCase = true) }
        }
        subscriptions.add(
            0,
            TvSubscriptionItem(
                id = existingSameUrl?.id ?: UUID.randomUUID().toString(),
                name = cleanName,
                url = cleanUrl,
                enabled = true,
                isVod = isVodGuess,
                epgUrl = existingSameUrl?.epgUrl.orEmpty(),
                autoUpdate = existingSameUrl?.autoUpdate ?: true,
                intervalHours = existingSameUrl?.intervalHours ?: 6,
                lastUpdateTs = existingSameUrl?.lastUpdateTs ?: 0L
            )
        )
        persistSubscriptions()
        // 扫码推送的订阅已落入订阅表（加密），清掉旧 prefs 明文 latest_url 副本。
        context.getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
            .edit().remove("latest_url").remove("latest_name").remove("latest_time").apply()
        prefs.edit().putBoolean("default_sub_seeded_v1", true).apply()
        if (closeQrScreen) {
            activeTab = TvTopTab.LIVE
            selectedCategory = "全部"
            showQrSplitScreen = false
        }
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
            "解码模式 $decodeMode，EPG $epgProgramCount 条，当前状态：${sanitizeNotice(statusNotice ?: "暂无")}，" +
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
                        id = UUID.randomUUID().toString(),
                        name = o.optString("name", "同步订阅").ifBlank { "同步订阅" },
                        url = url,
                        enabled = o.optBoolean("enabled", true),
                        isVod = o.optString("name", "").contains("点播") ||
                            url.contains("vod", ignoreCase = true),
                        epgUrl = o.optString("epgUrl", o.optString("epg_url", "")),
                        autoUpdate = o.optBoolean("autoUpdate", true),
                        intervalHours = o.optInt("intervalHours", 6).coerceIn(1, 720)
                    )
                )
                addedSubs++
            }
            if (addedSubs > 0) persistSubscriptions()
        }

        var addedMounts = 0
        val incomingMounts = payload.optJSONArray("mounts")
        if (incomingMounts != null && incomingMounts.length() > 0) {
            // 类型别名（fnos/zspace/ugreen/smb 等）、去重与加密落盘统一走
            // TvMountStore.importMountsJson，不再在本处猜类型或明文保存。
            val result = TvMountStore.importMountsJson(context, incomingMounts)
            addedMounts = result.added + result.updated
            if (addedMounts > 0) {
                uiHandler.post { scanMountsMain(notify = true) }
            }
            // 导入的本地挂载 SAF 授权不随同步迁移：无持久授权的标需重新选择。
            val importedLocal = result.mounts.filter {
                it.type == TvMountType.LOCAL
            }
            if (importedLocal.isNotEmpty()) {
                val grants = runCatching {
                    context.contentResolver.persistedUriPermissions
                        .map { it.uri.toString() }.toSet()
                }.getOrDefault(emptySet())
                val needReselect = importedLocal
                    .filter { it.serverUrl !in grants }
                    .map { it.id }.toSet()
                if (needReselect.isNotEmpty()) {
                    val latest = TvMountStore.load(context)
                    TvMountStore.save(
                        context,
                        latest.map {
                            if (it.id in needReselect) {
                                it.copy(
                                    lastScanStatus =
                                        "导入的本地目录需重新选择目录授权"
                                )
                            } else it
                        }
                    )
                    statusNotice =
                        "导入的本地挂载需重新选择目录授权后才能扫描"
                }
            }
            if (addedMounts > 0) {
                refreshMountEntries()
                libraryItemsCache = emptyList()
            } else if (TvMountStore.lastSaveError != null) {
                statusNotice = TvMountStore.lastSaveError
            }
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
                autoFailover = true; editor.putBoolean("pref_auto_failover", true) // 内部默认，同步不得关闭
            }
            boolOf("mergeChannels", "merge_channels")?.let {
                mergeChannels = true; editor.putBoolean("pref_merge_channels", true) // 内部默认，同步不得关闭
            }
            boolOf("deadRoutePrune", "dead_route_prune")?.let {
                deadRoutePrune = true
                editor.putBoolean("pref_dead_route_prune", true); deadRouteTick++
            }
            boolOf("hoverPreview", "hover_preview")?.let {
                hoverPreview = true; editor.putBoolean("pref_hover_preview", true) // 内部默认，同步不得关闭
            }
            boolOf("remoteNumberJump", "remote_number_jump")?.let {
                remoteNumberJump = true; editor.putBoolean("pref_remote_number_jump", true) // 内部默认，同步不得关闭
            }
            boolOf("remoteWrap", "remote_wrap")?.let {
                remoteWrap = true; editor.putBoolean("pref_remote_wrap", true) // 内部默认，同步不得关闭
            }
            boolOf("subAutoUpdate", "sub_auto_update")?.let {
                subAutoUpdate = true; editor.putBoolean("pref_sub_auto_update", true) // 内部默认，同步不得关闭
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


    // 手机遥控主页回调（应用内回直播主页并关扫码分屏）。
    DisposableEffect(Unit) {
        registerRemoteHome {
            showQrSplitScreen = false
            activeTab = TvTopTab.LIVE
        }
        onDispose { registerRemoteHome(null) }
    }

    // 统一管理页回调：手机提交切主线程真保存；设置只镜像已有键，
    // 凭据（EPG/AI Key/挂载密码）永不下发到页面。
    DisposableEffect(Unit) {
        registerManageHandlers(UnifiedManageHandlers(
            onSubscription = { name, url, replace ->
                uiHandler.post {
                    addOrPushSubscription(name, url, replace, closeQrScreen = false)
                    statusNotice = "手机已保存订阅：$name"
                }
                null
            },
            onMount = { request -> saveMountFromPhone(request) },
            onFileImport = { name, content ->
                uiHandler.post {
                    // 源文件正文作为内联播放列表订阅真解析（fetchSourceChannels
                    // 对 #EXTINF/含 :// 正文直接 parsePlaylistContent）。
                    addOrPushSubscription(name, content, false, closeQrScreen = false)
                    statusNotice = "手机已导入本地源文件：$name"
                }
                null
            },
            settingsProvider = {
                listOf(
                    ManageSettingItem("quality", "画质", "播放与画质", "select",
                        listOf("720P" to "720P", "1080P" to "1080P",
                            "2K" to "2K", "4K HDR" to "4K HDR"),
                        qualityTierText),
                    ManageSettingItem("buffer", "播放缓冲", "播放与画质", "select",
                        listOf("低延迟" to "低延迟", "均衡" to "均衡",
                            "流畅" to "流畅"), bufferModeText),
                    ManageSettingItem("decode", "解码方式", "播放与画质", "select",
                        listOf("smart" to "智能", "hardware" to "硬解",
                            "software" to "软解"), decodeMode),
                    ManageSettingItem("speed", "默认倍速", "播放与画质", "select",
                        listOf("0.75" to "0.75×", "1.0" to "1.0×",
                            "1.25" to "1.25×", "1.5" to "1.5×", "2.0" to "2.0×"),
                        defaultPlaybackSpeed.toString()),
                    ManageSettingItem("auto_next", "自动播放下一集", "播放与画质",
                        "toggle", value = if (autoPlayNext) "1" else "0"),
                    ManageSettingItem("skip", "自动跳过片头片尾", "播放与画质",
                        "toggle", value = if (autoSkipIntroOutro) "1" else "0"),
                    ManageSettingItem("hdr", "HDR 直通", "播放与画质", "toggle",
                        value = if (hdrPassthrough) "1" else "0"),
                    ManageSettingItem("glass", "液态玻璃", "主题", "select",
                        listOf("glass" to "液态玻璃", "solid" to "正常",
                            "system" to "跟随系统"), glassMode),
                    ManageSettingItem("glass_strength", "玻璃强度", "主题", "range",
                        value = glassStrength.toString()),
                    ManageSettingItem("logo", "Logo 风格", "主题", "select",
                        listOf("classic" to "经典版", "galaxy" to "星空版"),
                        logoStyle),
                    ManageSettingItem("font", "界面字号", "主题", "select",
                        listOf("0" to "标准", "1" to "大", "2" to "特大"),
                        fontScaleIndex.toString()),
                    ManageSettingItem("startup_sound", "启动音效", "主题", "toggle",
                        value = if (startupSound) "1" else "0"),
                    ManageSettingItem("sub_interval", "订阅更新间隔", "网络与缓存",
                        "select",
                        listOf("1" to "1 小时", "3" to "3 小时", "6" to "6 小时",
                            "12" to "12 小时", "24" to "24 小时"),
                        subIntervalHours.toString()),
                    ManageSettingItem("hw_decoder", "硬解解码器", "播放与画质",
                        "select",
                        listOf("" to "自动") +
                            hwDecoderOptions.map { it to it },
                        hwDecoderName),
                    ManageSettingItem("rtsp", "RTSP 传输", "播放与画质",
                        "select",
                        listOf("tcp" to "TCP", "udp" to "UDP"),
                        if (rtspTcp) "tcp" else "udp"),
                    ManageSettingItem("proxy", "GitHub 代理", "网络与缓存",
                        "select",
                        listOf("direct" to "直连", "ghfast" to "ghfast",
                            "ghproxy" to "gh-proxy", "custom" to "自定义"),
                        githubProxyMode),
                    ManageSettingItem("proxy_custom", "自定义代理前缀",
                        "网络与缓存", "text", value = githubProxyCustom),
                    ManageSettingItem("dns", "DNS 服务", "网络与缓存",
                        "select",
                        listOf("system" to "系统", "aliyun" to "阿里",
                            "google" to "Google",
                            "cloudflare" to "Cloudflare"),
                        dnsMode)
                )
            },
            onSettings = { params ->
                uiHandler.post {
                    params["quality"]?.takeIf {
                        it in listOf("720P", "1080P", "2K", "4K HDR")
                    }?.let { value ->
                        qualityTierText = value
                        defaultResolution = when (value) {
                            "720P" -> "720P"
                            "1080P", "2K" -> "1080P"
                            else -> "4K"
                        }
                        prefs.edit().putString("pref_quality_tier", value)
                            .putString("pref_default_resolution", defaultResolution)
                            .apply()
                    }
                    params["buffer"]?.takeIf {
                        it in listOf("低延迟", "均衡", "流畅")
                    }?.let { value ->
                        bufferModeText = value
                        prefs.edit().putString("pref_playback_buffer", value)
                            .putString("pref_buffer_mode", value).apply()
                        playerAdapter.setBufferMode(value)
                    }
                    params["decode"]?.takeIf {
                        it in listOf("smart", "hardware", "software")
                    }?.let { value ->
                        decodeMode = value
                        context.getSharedPreferences(
                            "bulusky_decode", Context.MODE_PRIVATE)
                            .edit().putString("pref_decode_mode", value).apply()
                    }
                    params["speed"]?.toFloatOrNull()?.let { value ->
                        defaultPlaybackSpeed = value
                        prefs.edit().putFloat("pref_default_speed", value).apply()
                    }
                    autoPlayNext = params["auto_next"] == "1"
                    prefs.edit().putBoolean("pref_auto_play_next", autoPlayNext).apply()
                    autoSkipIntroOutro = params["skip"] == "1"
                    prefs.edit().putBoolean(
                        "pref_auto_skip_intro_outro", autoSkipIntroOutro).apply()
                    hdrPassthrough = params["hdr"] == "1"
                    prefs.edit().putBoolean("pref_hdr_passthrough", hdrPassthrough).apply()
                    playerAdapter.applyPlaybackPreferences(
                        defaultPlaybackSpeed, adapterResolutionCap(),
                        autoSkipIntroOutro, hdrPassthrough)
                    params["glass"]?.takeIf {
                        it in listOf("glass", "solid", "system")
                    }?.let { value ->
                        glassMode = value
                        prefs.edit().putString("pref_glass_mode", value).apply()
                    }
                    params["glass_strength"]?.toIntOrNull()?.let { value ->
                        glassStrength = value.coerceIn(0, 100)
                        prefs.edit().putInt("pref_glass_strength", glassStrength).apply()
                    }
                    params["logo"]?.takeIf {
                        it in listOf("classic", "galaxy")
                    }?.let { value ->
                        logoStyle = value
                        prefs.edit().putString("pref_logo_style", value).apply()
                    }
                    params["font"]?.toIntOrNull()?.let { value ->
                        fontScaleIndex = value.coerceIn(0, 2)
                        prefs.edit().putInt("pref_font_scale_index", fontScaleIndex).apply()
                    }
                    startupSound = params["startup_sound"] == "1"
                    prefs.edit().putBoolean("pref_startup_sound", startupSound).apply()
                    params["sub_interval"]?.toIntOrNull()?.let { value ->
                        subIntervalHours = value
                        prefs.edit().putInt("pref_sub_interval_hours", value).apply()
                    }
                    params["hw_decoder"]?.let { value ->
                        if (value.isEmpty() || value in hwDecoderOptions) {
                            hwDecoderName = value
                            compatPrefs.edit()
                                .putString("pref_hw_decoder", value).apply()
                            playerAdapter.applyCompatSettings()
                        }
                    }
                    params["rtsp"]?.let { value ->
                        rtspTcp = value != "udp"
                        compatPrefs.edit()
                            .putBoolean("pref_rtsp_tcp", rtspTcp).apply()
                    }
                    params["proxy"]?.takeIf {
                        it in listOf("direct", "ghfast", "ghproxy", "custom")
                    }?.let { mode ->
                        val custom = params["proxy_custom"]?.trim()
                            ?.takeIf { it.startsWith("https://") }
                            ?: githubProxyCustom
                        saveCompatProxy(mode, custom)
                    }
                    params["dns"]?.takeIf {
                        it in listOf("system", "aliyun", "google", "cloudflare")
                    }?.let { value ->
                        dnsMode = value
                        compatPrefs.edit()
                            .putString("pref_dns_mode", value).apply()
                    }
                    statusNotice = "手机已更新电视设置"
                }
                null
            },
            onRemoteKey = { wire -> remoteKeyExecutor(wire) },
            // 配置导出（脱敏）：订阅地址去 userinfo/query（常含令牌），
            // 挂载只出类型/名称/地址/路径，账号密码令牌永不导出；
            // 设置只出白名单键，文本类与敏感键一律不出。
            onConfigExport = {
                runCatching {
                    val subs = org.json.JSONArray()
                    subscriptions.toList().forEach { sub ->
                        val (cleanUrl, redacted) =
                            ConfigExportSanitizer.sanitizeUrl(sub.url)
                        subs.put(org.json.JSONObject()
                            .put("name", sub.name)
                            .put("url", cleanUrl)
                            .put("urlRedacted", redacted)
                            .put("enabled", sub.enabled)
                            .put("isVod", sub.isVod))
                    }
                    val mounts = org.json.JSONArray()
                    TvMountStore.load(context).forEach { mount ->
                        val (cleanAddr, _) =
                            ConfigExportSanitizer.sanitizeUrl(mount.serverUrl)
                        mounts.put(org.json.JSONObject()
                            .put("type", mount.type.name)
                            .put("name", mount.name)
                            .put("address", cleanAddr)
                            .put("path", mount.path)
                            .put("verifyCert", mount.verifyCert)
                            .put("credentialsOmitted", true))
                    }
                    val settings = org.json.JSONObject()
                    listOf(
                        "quality" to qualityTierText,
                        "buffer" to bufferModeText,
                        "decode" to decodeMode,
                        "speed" to defaultPlaybackSpeed.toString(),
                        "auto_next" to if (autoPlayNext) "1" else "0",
                        "skip" to if (autoSkipIntroOutro) "1" else "0",
                        "hdr" to if (hdrPassthrough) "1" else "0",
                        "glass" to glassMode,
                        "glass_strength" to glassStrength.toString(),
                        "logo" to logoStyle,
                        "font" to fontScaleIndex.toString(),
                        "startup_sound" to if (startupSound) "1" else "0",
                        "sub_interval" to subIntervalHours.toString(),
                        "rtsp" to if (rtspTcp) "tcp" else "udp",
                        "dns" to dnsMode
                    ).forEach { (k, v) ->
                        if (!ConfigExportSanitizer.isSensitiveSettingKey(k)) {
                            settings.put(k, v)
                        }
                    }
                    org.json.JSONObject()
                        .put("format", ConfigTransferFormat.FORMAT)
                        .put("version", ConfigTransferFormat.VERSION)
                        .put("exportedAt", System.currentTimeMillis())
                        .put("subscriptions", subs)
                        .put("mounts", mounts)
                        .put("settings", settings)
                        .toString(2)
                }.getOrNull()
            },
            // 配置导入：只认脱敏格式；被遮蔽的订阅地址与无凭据挂载
            // 诚实跳过并计数，绝不把残缺地址当真源存进电视。
            onConfigImport = { raw ->
                val root = ConfigTransferFormat.parse(raw)
                if (root == null) {
                    "导入失败：不是 Bulusky 配置文件"
                } else {
                    var subAdded = 0
                    var subSkipped = 0
                    val subsArr = root.optJSONArray("subscriptions")
                    val toAdd = mutableListOf<Pair<String, String>>()
                    if (subsArr != null) {
                        for (i in 0 until subsArr.length()) {
                            val item = subsArr.optJSONObject(i) ?: continue
                            val url = item.optString("url", "").trim()
                            if (url.isBlank() ||
                                item.optBoolean("urlRedacted", false) ||
                                !PlaybackUrlSafety.isHttpUrl(url)
                            ) {
                                subSkipped++
                            } else {
                                toAdd.add(
                                    item.optString("name", "导入订阅") to url)
                                subAdded++
                            }
                        }
                    }
                    val mountCount =
                        root.optJSONArray("mounts")?.length() ?: 0
                    val settingsObj = root.optJSONObject("settings")
                    val settingsMap = mutableMapOf<String, String>()
                    if (settingsObj != null) {
                        val keys = settingsObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            if (!ConfigExportSanitizer
                                    .isSensitiveSettingKey(k)) {
                                settingsMap[k] = settingsObj.optString(k, "")
                            }
                        }
                    }
                    uiHandler.post {
                        toAdd.forEach { (name, url) ->
                            addOrPushSubscription(
                                name, url, false, closeQrScreen = false)
                        }
                        // 设置只落白名单 pref（与管理页 onSettings 同键）；
                        // 播放类生效值下次打开播放/重启后完全一致。
                        val editor = prefs.edit()
                        settingsMap["quality"]?.takeIf {
                            it in listOf("720P", "1080P", "2K", "4K HDR")
                        }?.let { editor.putString("pref_quality_tier", it) }
                        settingsMap["buffer"]?.takeIf {
                            it in listOf("低延迟", "均衡", "流畅")
                        }?.let { editor.putString("pref_playback_buffer", it) }
                        settingsMap["auto_next"]?.let {
                            editor.putBoolean("pref_auto_play_next", it == "1")
                        }
                        settingsMap["skip"]?.let {
                            editor.putBoolean(
                                "pref_auto_skip_intro_outro", it == "1")
                        }
                        settingsMap["hdr"]?.let {
                            editor.putBoolean("pref_hdr_passthrough", it == "1")
                        }
                        settingsMap["glass"]?.takeIf {
                            it in listOf("glass", "solid", "system")
                        }?.let { editor.putString("pref_glass_mode", it) }
                        settingsMap["logo"]?.takeIf {
                            it in listOf("classic", "galaxy")
                        }?.let { editor.putString("pref_logo_style", it) }
                        editor.apply()
                        statusNotice = "手机已导入配置"
                    }
                    "导入完成：订阅 $subAdded 个已提交" +
                        (if (subSkipped > 0)
                            "，$subSkipped 个因地址脱敏跳过（请手动补填）"
                        else "") +
                        (if (mountCount > 0)
                            "；挂载 $mountCount 个未导入（不含账号密码，请在电视上重新添加）"
                        else "") +
                        "；设置 ${settingsMap.size} 项已保存"
                }
            },
            apkPushEnabled = { apkPushEnabled }
        ))
        onDispose { registerManageHandlers(null) }
    }

    LaunchedEffect(Unit) {
        // 快照秒开优先：先在 IO 解析缓存频道并上墙，再解密订阅/历史，
        // 不让订阅加载排在频道显示前面（每次打开等 2-3 秒的主因之一）。
        var startupCachedCount = 0
        val startupRunId = TvScanTrace.newRunId()
        TvScanTrace.log(startupRunId, "", "startup",
            TvScanStage.CACHE_LOOKUP_STARTED)
        val startupCached = withContext(Dispatchers.IO) {
            restoreChannelsSnapshot()
        }
        TvScanTrace.log(startupRunId, "", "startup",
            TvScanStage.CACHE_LOOKUP_COMPLETED, startupCached.size)
        TvScanTrace.log(startupRunId, "", "startup",
            if (startupCached.isNotEmpty()) TvScanStage.CACHE_HIT
            else TvScanStage.CACHE_MISS, startupCached.size)
        if (startupCached.isNotEmpty() && allChannels.isEmpty()) {
            publishChannels(startupCached)
            TvScanTrace.log(startupRunId, "", "startup",
                TvScanStage.PAGE_DATA_OBSERVED, startupCached.size)
            startupCachedCount = startupCached.size
            val lastUrl = homeCache.getLastChannel()?.third
            val lastIdx = if (!lastUrl.isNullOrBlank()) {
                startupCached.indexOfFirst { it.url == lastUrl }
            } else -1
            currentChannelIndex = if (lastIdx >= 0) lastIdx else 0
            statusNotice = "已秒开本地缓存（${startupCached.size} 个频道）"
            // 缓存已上墙即视为初始加载完成，起播不等订阅解密。
            initialLoadDone = true
        }
        runCatching { liveFocusRequester.requestFocus() }
        if (startupSound) {
            runCatching {
                val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 42)
                tone.startTone(ToneGenerator.TONE_PROP_BEEP, 85)
                uiHandler.postDelayed({ runCatching { tone.release() } }, 220L)
            }
        }
        // 主集合存在（含空集）以主集合为准，空集不回退备份复活。
        val loadedFavIds = prefs.getStringSet("favorite_ids", null)
            ?: prefs.getStringSet("favorite_ids_backup", null)
        loadedFavIds?.let { favoriteIds.addAll(it) }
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
        // 订阅加载：主记录状态分三类——有效（含有效空数组，删光后不复活
        // 备份）/ 缺失 / 损坏（解密或解析失败才回退备份并置加载失败标志，
        // 禁止空表覆盖）。解析先入临时表，整表成功才上墙，半截解析不污染。
        fun parseSubscriptionArray(rawJson: String): List<TvSubscriptionItem>? =
            runCatching {
                val arr = JSONArray(rawJson)
                val parsed = mutableListOf<TvSubscriptionItem>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val url = obj.optString("url", "").trim()
                    if (url.isBlank()) continue
                    parsed.add(
                        TvSubscriptionItem(
                            // 缺 id 时按地址确定性派生，跨加载稳定，
                            // 不再每次随机生成导致频道/EPG/收藏对不上。
                            id = obj.optString("id", "").ifBlank {
                                "sub-" + java.security.MessageDigest
                                    .getInstance("SHA-256")
                                    .digest(url.toByteArray(Charsets.UTF_8))
                                    .joinToString("") { "%02x".format(it) }
                                    .take(16)
                            },
                            name = obj.optString("name", "直播源"),
                            url = url,
                            enabled = obj.optBoolean("enabled", true),
                            isVod = obj.optBoolean("isVod", false),
                            epgUrl = obj.optString("epgUrl", ""),
                            autoUpdate = obj.optBoolean("autoUpdate", true),
                            intervalHours = obj.optInt("intervalHours", 6)
                                .coerceIn(1, 720),
                            lastUpdateTs = obj.optLong("lastUpdateTs", 0L)
                        )
                    )
                }
                // 原文有条目但全被跳过属损坏，不当有效空表。
                if (arr.length() > 0 && parsed.isEmpty()) {
                    null
                } else {
                    // 历史短 id 可能撞车：重复 id 后到者按地址派生
                    // 新 id，避免两源共用 id 互相覆盖频道/错误状态。
                    val seen = mutableSetOf<String>()
                    parsed.map { item ->
                        if (seen.add(item.id)) {
                            item
                        } else {
                            val derived = "sub-" +
                                java.security.MessageDigest
                                    .getInstance("SHA-256")
                                    .digest(
                                        item.url.toByteArray(Charsets.UTF_8)
                                    )
                                    .joinToString("") { "%02x".format(it) }
                                    .take(16)
                            seen.add(derived)
                            item.copy(id = derived)
                        }
                    }
                }
            }.getOrNull()
        val mainEncPresent =
            !prefs.getString("subscriptions_json_enc", null).isNullOrBlank()
        val mainPlain = getEncryptedPref("subscriptions_json")
        val mainParsed = mainPlain?.let { parseSubscriptionArray(it) }
        when {
            mainParsed != null -> {
                // 扫码同步可能已先行加入内存：按地址去重合并，磁盘为准补齐。
                val existingUrls = subscriptions.map { it.url.lowercase() }.toSet()
                subscriptions.addAll(
                    mainParsed.filter { it.url.lowercase() !in existingUrls }
                )
            }
            mainEncPresent || mainPlain != null -> {
                subscriptionsLoadFailed = true
                val backupPlain = getEncryptedPref("subscriptions_json_backup")
                val backupParsed = backupPlain?.let { parseSubscriptionArray(it) }
                if (!backupParsed.isNullOrEmpty()) {
                    subscriptions.addAll(backupParsed)
                    statusNotice = "订阅记录损坏，已从备份恢复 ${backupParsed.size} 个订阅源"
                } else {
                    statusNotice = "订阅记录读取失败，原始数据已保留未覆盖，请重新添加订阅源"
                }
            }
            else -> {
                // 主记录缺失：备份存在才恢复（旧版迁移），否则真空状态。
                val backupPlain = getEncryptedPref("subscriptions_json_backup")
                val backupParsed = backupPlain?.let { parseSubscriptionArray(it) }
                if (!backupParsed.isNullOrEmpty()) {
                    subscriptions.addAll(backupParsed)
                }
            }
        }
        subscriptionsLoadedFromDisk = true
        // 同步先行加入的订阅在加载合并后补落盘（加载前保存被门禁拦截）。
        if (!subscriptionsLoadFailed && subscriptions.isNotEmpty()) {
            val diskUrls = (mainParsed.orEmpty()).map { it.url.lowercase() }.toSet()
            if (subscriptions.any { it.url.lowercase() !in diskUrls }) {
                persistSubscriptions()
            }
        }
        // 旧版明文 latest_url 一次性迁移（幂等）：已消费/已存在才清键；
        // 未消费先入订阅表并落盘成功后由 addOrPushSubscription 清键，
        // 加载失败时不迁移（避免覆盖损坏主记录），旧键保留下次重试。
        val qrPrefs = context.getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
        val latestUrl = qrPrefs.getString("latest_url", null)
        val latestName = qrPrefs.getString("latest_name", "扫码推送源")
        val latestTime = qrPrefs.getLong("latest_time", 0L)
        val consumedTime = prefs.getLong("qr_consumed_time", 0L)
        val latestAlreadyKnown = !latestUrl.isNullOrBlank() &&
            subscriptions.any { it.url == latestUrl }
        if (!latestUrl.isNullOrBlank() && latestTime > consumedTime &&
            !latestAlreadyKnown && !subscriptionsLoadFailed
        ) {
            prefs.edit().putLong("qr_consumed_time", latestTime).commit()
            addOrPushSubscription(latestName ?: "扫码推送源", latestUrl, false)
            if (startupCachedCount > 0 && subscriptions.isNotEmpty()) {
                mainScope.launch {
                    delay(5_000L)
                    reloadAllSubscriptions(silent = true)
                }
            }
        } else {
            if (latestUrl.isNullOrBlank() || latestTime <= consumedTime ||
                latestAlreadyKnown
            ) {
                qrPrefs.edit().remove("latest_url").remove("latest_name")
                    .remove("latest_time").apply()
            }
            if (subscriptions.isNotEmpty()) {
                // 过期条件在冷启动同样生效：有缓存墙且无源到期时
                // 不整表重拉（旧逻辑每次冷启动无视间隔全量更新，
                // 是反复扫描主因之一）；无缓存或有源到期才拉。
                val nowMs = System.currentTimeMillis()
                val cacheMetas = TvSubscriptionCacheMeta.load(context)
                val anyDue = subscriptions.any { sub ->
                    sub.enabled && (
                        // 缓存不完整/指纹变/解析版本旧：到期重拉。
                        !TvSubscriptionCacheMeta.isUsable(
                            cacheMetas[sub.id], sub.url) ||
                        sub.lastUpdateTs <= 0L ||
                            nowMs - sub.lastUpdateTs >=
                            sub.intervalHours.coerceIn(1, 720) *
                            60L * 60L * 1000L
                        )
                }
                android.util.Log.i(
                    "BuluskyScan",
                    "sub-startup cached=$startupCachedCount due=$anyDue"
                )
                if (startupCachedCount > 0 && !anyDue) {
                    statusNotice =
                        "已秒开本地缓存（${startupCachedCount} 个频道）"
                } else if (startupCachedCount > 0) {
                    // 缓存已秒开：静默更新延后，先让首帧与起播稳定，
                    // 避免大表二次发布与预览抢主线程/内存。
                    mainScope.launch {
                        delay(5_000L)
                        reloadAllSubscriptions(silent = true)
                    }
                } else {
                    reloadAllSubscriptions(silent = false)
                }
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
            // 空状态扫码导入：先生成网页导入会话再显示二维码。
            openQrImport()
            statusNotice = "用手机 Bulusky 扫码，即可同步订阅、挂载与观看历史"
        }
    }

    // 自动更新：全局开关为总闸，单源开关与单源间隔分别生效；每分钟检查
    // 到期源并单源原子刷新（失败保留旧频道），不整表重拉。
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            // 全局总闸已去掉（强制开），只看单源开关与间隔。
            val now = System.currentTimeMillis()
            subscriptions.filter { sub ->
                if (!sub.enabled || !sub.autoUpdate) return@filter false
                val intervalMs =
                    sub.intervalHours.coerceIn(1, 720) * 60L * 60L * 1000L
                val dueBySuccess = sub.lastUpdateTs <= 0L ||
                    now - sub.lastUpdateTs >= intervalMs
                // 失败退避：上次尝试 30 分钟内不自动重试。旧逻辑
                // lastUpdateTs>0 时不看尝试时刻，过期源拉取失败后
                // 每分钟被自动循环重试一轮（反复扫描实锤）。
                val attempt = sourceAutoAttemptMs[sub.id]
                val backoffOk = attempt == null ||
                    now - attempt >= 30L * 60L * 1000L
                dueBySuccess && backoffOk
            }.forEach { sub -> refreshSingleSource(sub.id, notify = false) }
        }
    }

    // 网页导入会话生命周期：进入设置（订阅扫码）生成新会话；离开设置且
    // 不在扫码分屏时取消会话使旧二维码失效。扫码分屏由 openQrImport 生成。
    LaunchedEffect(activeTab, showQrSplitScreen, showMediaLibrary, isFullscreenPreview) {
        if (activeTab != TvTopTab.SETTINGS) {
            // 离开设置清零揭示计数，进程内不残留安全段。
            securityRevealTick = 0
            menuPressTimes.clear()
        }
        // 切收藏/搜索/设置/影视库暂停主播放器（不毁状态），回直播恢复。
        val awayFromLive = activeTab != TvTopTab.LIVE ||
            showMediaLibrary || showQrSplitScreen
        runCatching { playerAdapter.getOrCreatePlayer() }.getOrNull()?.let { exo ->
            if (awayFromLive && !isFullscreenPreview && exo.isPlaying) {
                exo.pause()
                tabPausedPlayback = true
            } else if (!awayFromLive && tabPausedPlayback) {
                tabPausedPlayback = false
                exo.play()
            }
        }
        when {
            activeTab == TvTopTab.SETTINGS && !showQrSplitScreen &&
                !showMediaLibrary -> {
                if (!webImportActive) {
                    webImportActive = true
                    onBeginWebImport()
                }
                refreshMountEntries()
            }
            showQrSplitScreen -> Unit
            webImportActive -> {
                webImportActive = false
                onCancelWebImport()
            }
        }
        if (!showMediaLibrary) {
            // 从影视库返回后挂载可能已增删改，刷新设置页条目。
            refreshMountEntries()
            pendingMountType = null
            mountManagerRequested = false
        }
    }
    // 焦点/鼠标停留预览：停稳 900ms 才拉流（快速划过防抖不逐个拉流），
    // 切换保留旧画面到新帧（播放器表面不清空）；点播/菜单期间不触发。
    LaunchedEffect(focusedChannelIndex, hoverPreview, activeTab) {
        if (hoverPreview && activeTab == TvTopTab.LIVE &&
            directPlaybackUrl == null && !showChannelMenu &&
            focusedChannelIndex in displayedChannels.indices &&
            focusedChannelIndex != currentChannelIndex
        ) {
            delay(900L)
            if (focusedChannelIndex in displayedChannels.indices) {
                currentChannelIndex = focusedChannelIndex
            }
        }
    }

    // 起播：直播页签自动起播；收藏/搜索点播进全屏后同样真切流到所点频道（不看旧流）。
    LaunchedEffect(initialLoadDone, showSplashIntro) {
        // 安全模式不自动起播：手动点选频道仍可播放（直达 playStreamDirect）。
        if (!safeMode && initialLoadDone && !showSplashIntro && !liveAutoplayReady) {
            // 有缓存频道时只等 300ms 让首帧落位即起播；无缓存（首装/大表
            // 网络发布）保留 2.5s 防 ANR 门控。
            delay(if (allChannels.isNotEmpty()) 300L else 2_500L)
            liveAutoplayReady = true
        }
    }
    LaunchedEffect(
        activeChannel?.id, activeChannel?.url, activeTab,
        isFullscreenPreview, liveAutoplayReady
    ) {
        if (!liveAutoplayReady && !isFullscreenPreview) return@LaunchedEffect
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
        val route = bestRouteFor(ch)
        homeCache.saveLastChannel(ch.id, ch.name, route.url)
        recordWatchHistory(ch)
        if (activeStreamUrl != route.url) {
            playStreamDirect(route.url, ch.name, ch.group, ch.tvgId, route.headers)
        }
    }
    // 起播后后台测速其余线路（延迟 1.2s 让首帧先行，排除正在播放
    // 线路防单连接抢占）；测速结果供失败切换与下次选线，不拖首帧。
    LaunchedEffect(activeChannel?.id, activeStreamUrl) {
        val ch = activeChannel ?: return@LaunchedEffect
        if (directPlaybackUrl != null) return@LaunchedEffect
        if (routesFor(ch).size > 1) {
            probeRoutesInBackground(ch, excludeUrl = activeStreamUrl)
        }
    }
    // 首帧超时/持续卡顿看门狗：10s 未出首帧或出画后持续缓冲 12s，
    // 记该线路失败并切到已测最快备用线（锁线/关自动换线不切）。
    LaunchedEffect(activeStreamUrl, activeChannel?.id) {
        val url = activeStreamUrl ?: return@LaunchedEffect
        val ch = activeChannel ?: return@LaunchedEffect
        if (directPlaybackUrl != null) return@LaunchedEffect
        var readySeen = false
        var bufferingSince = 0L
        val startedAt = System.currentTimeMillis()
        while (true) {
            delay(2000L)
            if (latestActiveStreamUrl != url ||
                latestDirectPlaybackUrl != null
            ) {
                return@LaunchedEffect
            }
            val state = runCatching {
                playerAdapter.getOrCreatePlayer().playbackState
            }.getOrNull() ?: return@LaunchedEffect
            val now = System.currentTimeMillis()
            when (state) {
                Player.STATE_READY -> {
                    readySeen = true
                    bufferingSince = 0L
                }
                Player.STATE_BUFFERING -> {
                    if (bufferingSince == 0L) bufferingSince = now
                }
                else -> bufferingSince = 0L
            }
            val firstFrameTimeout = !readySeen && now - startedAt > 10_000L
            val stallTimeout = readySeen && bufferingSince > 0L &&
                now - bufferingSince > 12_000L
            if (!firstFrameTimeout && !stallTimeout) continue
            if (!latestAutoFailover || lockedRouteFor(ch) != null) {
                return@LaunchedEffect
            }
            val backup = nextRouteFor(ch, url) ?: return@LaunchedEffect
            val (aggTvgId, aggName) = aggregatorIdentity(ch)
            failoverAggregator.markFailed(aggTvgId, aggName, url)
            markRouteFailed(url)
            // [TvPlaybackMemory] 看门狗超时/持续卡顿记线路健康失败。
            playbackMemory.recordLineFailure(url)
            val speedText = TvRouteSpeedTester.cached(backup.url)
                ?.latencyMs?.let { "（响应约 ${it}ms）" } ?: ""
            statusNotice = if (firstFrameTimeout) {
                "主线路响应超时，已自动切换备用线路$speedText：${ch.name}"
            } else {
                "主线路持续卡顿，已自动切换备用线路$speedText：${ch.name}"
            }
            playStreamDirect(backup.url, ch.name, ch.group, ch.tvgId, backup.headers)
            return@LaunchedEffect
        }
    }
    LaunchedEffect(currentChannelIndex, displayedChannels.size) {
        if (displayedChannels.isNotEmpty()) {
            runCatching { channelListState.animateScrollToItem(currentChannelIndex.coerceIn(0, displayedChannels.lastIndex)) }
        }
    }
    LaunchedEffect(
        isFullscreenPreview, lastInteractionAt, vodItem,
        liveMenu, livePlaying
    ) {
        if (isFullscreenPreview && vodItem == null) {
            // 面板打开/暂停时不误隐藏（与点播控制层同口径）；
            // 恢复播放或关面板后经 lastInteractionAt/livePlaying 重计时。
            if (liveMenu == null && livePlaying) {
                delay(4000L)
                chromeVisible = false
                showOverlayBar = false
                liveControlsVisible = false
            }
        } else if (!isFullscreenPreview) {
            chromeVisible = true
            liveControlsVisible = false
            liveMenu = null
            liveShowStats = false
        }
    }
    // 直播控制层焦点交接：唤出落播放钮、开面板落面板首项、
    // 关面板回播放钮，遥控焦点永不丢失/不可见。
    LaunchedEffect(liveControlsVisible, liveMenu, isFullscreenPreview) {
        if (!isFullscreenPreview || vodItem != null) {
            return@LaunchedEffect
        }
        delay(60L)
        when {
            liveMenu != null -> tvRequestFocusVerified(
                liveMenuFirstFocus
            ) { mainRealFocusedKey == "liveMenuFirst" }
            liveControlsVisible -> tvRequestFocusVerified(
                livePlayFocus
            ) { mainRealFocusedKey == "livePlay" }
            else -> Unit
        }
    }
    // 线路面板打开即后台测速其余线路（排除正在播放），标签经
    // routeSpeedTick 刷新；未测显示未测速不编造。
    LaunchedEffect(liveMenu, activeChannel?.id) {
        if (liveMenu == "line") {
            activeChannel?.let { ch ->
                probeRoutesInBackground(
                    ch, excludeUrl = activeStreamUrl, delayMs = 0L
                )
            }
        }
    }
    // 点播控制层闲置隐藏：暂停/菜单打开时不误隐藏。
    LaunchedEffect(vodControlsVisible, lastInteractionAt, vodMenu, vodPlaying, vodItem) {
        if (vodItem != null && vodControlsVisible && vodMenu == null && vodPlaying) {
            delay(4000L)
            vodControlsVisible = false
        }
    }
    LaunchedEffect(vodEpisodeStripVisible, lastInteractionAt) {
        if (vodEpisodeStripVisible) {
            delay(8000L)
            vodEpisodeStripVisible = false
        }
    }
    LaunchedEffect(vodSeekOverlayText) {
        if (vodSeekOverlayText != null) {
            delay(1200L)
            vodSeekOverlayText = null
        }
    }
    LaunchedEffect(vodMenu, lastInteractionAt, vodPlaying) {
        if (vodMenu != null && vodPlaying) {
            delay(10000L)
            vodMenu = null
        }
    }
    // 状态提示自动消失，不常驻压画面。
    LaunchedEffect(statusNotice) {
        if (!statusNotice.isNullOrBlank()) {
            delay(5000L)
            statusNotice = null
        }
    }
    // 点播状态轮询：进度/缓冲/播放态/倍速/时钟/真实轨道列表。
    LaunchedEffect(directPlaybackUrl, vodItem) {
        if (vodItem == null) return@LaunchedEffect
        while (true) {
            val exo = runCatching { playerAdapter.getOrCreatePlayer() }.getOrNull()
            if (exo != null) {
                vodPositionMs = exo.currentPosition.coerceAtLeast(0L)
                vodDurationMs = exo.duration.coerceAtLeast(0L)
                vodBufferedMs = exo.bufferedPosition.coerceAtLeast(0L)
                vodPlaying = exo.isPlaying
                vodSpeed = exo.playbackParameters.speed
                val opts = buildTvTrackOptions(exo)
                if (opts != vodTrackOptions) vodTrackOptions = opts
                val vopts = mutableListOf<TvTrackOption>()
                exo.currentTracks.groups.forEachIndexed { gi, group ->
                    if (group.type == C.TRACK_TYPE_VIDEO) {
                        for (ti in 0 until group.length) {
                            if (!group.isTrackSupported(ti)) continue
                            val f = group.getTrackFormat(ti)
                            val label = when {
                                f.height > 0 && f.width > 0 ->
                                    "${f.height}P (${f.width}×${f.height})"
                                f.height > 0 -> "${f.height}P"
                                else -> "视频轨 ${ti + 1}"
                            } + (f.bitrate.takeIf { it > 0 }
                                ?.let { " · ${"%.1f".format(it / 1_000_000.0)}Mbps" }
                                ?: "")
                            vopts.add(TvTrackOption(C.TRACK_TYPE_VIDEO, gi, ti, label, group.isTrackSelected(ti)))
                        }
                    }
                }
                if (vopts != vodVideoTrackOptions) vodVideoTrackOptions = vopts
            }
            vodClockText = java.text.SimpleDateFormat("HH:mm", Locale.getDefault())
                .format(java.util.Date())
            delay(500L)
        }
    }
    // 直播全屏状态轮询：播放态/倍速/缓冲/真实轨道列表（与点播
    // 同一 buildTvTrackOptions 口径），供控制层按钮与面板真接线。
    LaunchedEffect(isFullscreenPreview, vodItem, activeStreamUrl) {
        if (!isFullscreenPreview || vodItem != null) {
            return@LaunchedEffect
        }
        while (true) {
            val exo = runCatching {
                playerAdapter.getOrCreatePlayer()
            }.getOrNull()
            if (exo != null) {
                // 播放器重建/释放瞬间读状态可能抛 IllegalState：
                // 单轮跳过不崩、不刷日志，下一轮读新实例。
                runCatching {
                    livePlaying = exo.isPlaying
                    liveSpeed = exo.playbackParameters.speed
                    livePositionMs =
                        exo.currentPosition.coerceAtLeast(0L)
                    liveBufferedMs =
                        exo.bufferedPosition.coerceAtLeast(0L)
                    // [TvPlaybackMemory] 预加载余量样本（收集器内节流）。
                    bufferStats.onBufferSample(
                        (liveBufferedMs - livePositionMs).coerceAtLeast(0L)
                    )
                    val opts = buildTvTrackOptions(exo)
                    if (opts != liveTrackOptions) {
                        liveTrackOptions = opts
                    }
                    val vopts = mutableListOf<TvTrackOption>()
                    exo.currentTracks.groups.forEachIndexed { gi, group ->
                        if (group.type == C.TRACK_TYPE_VIDEO) {
                            for (ti in 0 until group.length) {
                                if (!group.isTrackSupported(ti)) continue
                                val f = group.getTrackFormat(ti)
                                val label = when {
                                    f.height > 0 && f.width > 0 ->
                                        "${f.height}P (${f.width}×${f.height})"
                                    f.height > 0 -> "${f.height}P"
                                    else -> "视频轨 ${ti + 1}"
                                } + (f.bitrate.takeIf { it > 0 }
                                    ?.let {
                                        " · ${"%.1f".format(it / 1_000_000.0)}Mbps"
                                    } ?: "")
                                vopts.add(
                                    TvTrackOption(
                                        C.TRACK_TYPE_VIDEO, gi, ti,
                                        label, group.isTrackSelected(ti)
                                    )
                                )
                            }
                        }
                    }
                    if (vopts != liveVideoTrackOptions) {
                        liveVideoTrackOptions = vopts
                    }
                }
            }
            delay(500L)
        }
    }
    // 切导航回直播：恢复频道滚动位置与焦点卡，不回第一张。
    LaunchedEffect(activeTab, showMediaLibrary) {
        if (activeTab == TvTopTab.LIVE && !showMediaLibrary &&
            displayedChannels.isNotEmpty()
        ) {
            delay(80L)
            val idx = currentChannelIndex
                .coerceIn(0, displayedChannels.lastIndex)
            runCatching { channelListState.scrollToItem(idx) }
            val targetId = lastFocusedChannelId
                ?.takeIf { id -> displayedChannels.any { it.id == id } }
                ?: displayedChannels[idx].id
            val cardTarget = channelCardFocusRequesters[targetId]
            val restored = cardTarget != null &&
                tvRequestFocusVerified(cardTarget) {
                    mainRealFocusedKey == "ch:$targetId"
                }
            if (!restored) {
                tvRequestFocusVerified(liveFocusRequester) {
                    mainRealFocusedKey == "liveTab"
                }
            }
        }
    }
    // 每页初始焦点：搜索第一行分类、收藏第一行、直播当前频道卡。
    LaunchedEffect(activeTab, showMediaLibrary, showQrSplitScreen, showSplashIntro) {
        if (showSplashIntro || showMediaLibrary || showQrSplitScreen) {
            return@LaunchedEffect
        }
        delay(80L)
        when (activeTab) {
            TvTopTab.SEARCH -> tvRequestFocusVerified(
                searchFirstFilterFocus
            ) { mainRealFocusedKey == "searchFirst" }
            TvTopTab.FAVORITES -> tvRequestFocusVerified(
                favFirstFocus
            ) { mainRealFocusedKey == "favFirst" }
            else -> Unit
        }
    }
    LaunchedEffect(vodSleepMinutes) {
        if (vodSleepMinutes > 0) {
            delay(vodSleepMinutes * 60_000L)
            runCatching { playerAdapter.getOrCreatePlayer().pause() }
            vodSleepMinutes = 0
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
            // Verify by real focus state: runCatching{}.isSuccess
            // only proved no exception, so the fallback below was
            // unreachable and focus silently vanished.
            val filmId = lastFocusedFilmId
            val filmTarget = filmId?.let { filmCardFocusRequesters[it] }
            val channelId = lastFocusedChannelId
            val channelTarget = channelId?.let {
                channelCardFocusRequesters[it]
            }
            var restored = filmTarget != null &&
                tvRequestFocusVerified(filmTarget) {
                    mainRealFocusedKey == "film:$filmId"
                }
            if (!restored && activeTab == TvTopTab.FAVORITES) {
                restored = tvRequestFocusVerified(favFirstFocus) {
                    mainRealFocusedKey == "favFirst"
                }
            }
            if (!restored) {
                restored = channelTarget != null &&
                    tvRequestFocusVerified(channelTarget) {
                        mainRealFocusedKey == "ch:$channelId"
                    }
            }
            if (!restored) {
                tvRequestFocusVerified(liveFocusRequester) {
                    mainRealFocusedKey == "liveTab"
                }
            }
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
        // 直播控制层显示时焦点归播放钮（见 liveControlsVisible
        // 焦点交接），选台栏不得抢焦点；仅选台栏单独显示时落频道卡。
        if (isFullscreenPreview && showOverlayBar &&
            !liveControlsVisible && vodItem == null
        ) {
            delay(60L)
            val targetId = activeChannel?.id
            val target = targetId?.let { channelCardFocusRequesters[it] }
            if (target != null) {
                tvRequestFocusVerified(target) {
                    mainRealFocusedKey == "ch:$targetId"
                }
            }
            // 无频道卡时焦点留在原处，方向/OK 仍由全屏拦截路径处理。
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
            val cardId = lastFocusedChannelId
            val cardTarget = cardId?.let {
                channelCardFocusRequesters[it]
            }
            val restored = cardTarget != null &&
                tvRequestFocusVerified(cardTarget) {
                    mainRealFocusedKey == "ch:$cardId"
                }
            if (!restored) {
                tvRequestFocusVerified(liveFocusRequester) {
                    mainRealFocusedKey == "liveTab"
                }
            }
        }
    }

    DisposableEffect(playerAdapter) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val ch = latestActiveChannel
                val currentUrl = latestActiveStreamUrl ?: ch?.url
                // 错误分类门控（适配器语义）：参数集缺失/解码失败不是线路
                // 问题，不记死线路、不自动换线；请求被拒首次由适配器换
                // 浏览器标识重试，同样不记死线路，再次被拒才走换线。
                val errorInfo = Media3PlayerAdapter.classifyPlaybackError(error)
                when (errorInfo.kind) {
                    PlaybackErrorKind.PARAMETER_SET_MISSING,
                    PlaybackErrorKind.DECODER_FAILURE -> return
                    PlaybackErrorKind.REQUEST_REJECTED -> {
                        val count = currentUrl?.let { rejectedRouteCounts[it] } ?: 0
                        if (count <= 1) return
                    }
                    else -> Unit
                }
                if (Media3PlayerAdapter.isDecoderError(error)) return
                // 手动锁定的线路失败不记死线路、不自动换线，提示用户处理。
                if (ch != null && currentUrl != null &&
                    lockedRouteFor(ch)?.url == currentUrl
                ) {
                    uiHandler.post {
                        statusNotice = "锁定线路播放失败，可在频道管理解除锁定或切换线路"
                    }
                    return
                }
                // 影片直播放出错不走直播换线（会误切到频道备用线路）。
                if (currentUrl != null && currentUrl == latestDirectPlaybackUrl) {
                    uiHandler.post {
                        statusNotice = "影片播放失败，请检查挂载连接后重试"
                    }
                    return
                }
                if (ch != null && !currentUrl.isNullOrBlank()) {
                    // 死线路计数与自动换线解耦（v16 B6）：关自动换线也计数剔除。
                    val (aggTvgId, aggName) = aggregatorIdentity(ch)
                    failoverAggregator.markFailed(aggTvgId, aggName, currentUrl)
                    markRouteFailed(currentUrl)
                    // [TvPlaybackMemory] 与死线路计数同门控记健康失败
                    // （解码/参数集/锁线/点播错误已在上方提前返回，不记）。
                    playbackMemory.recordLineFailure(currentUrl)
                    val backup = if (latestAutoFailover) {
                        nextRouteFor(ch, currentUrl)
                    } else null
                    if (backup != null) {
                        uiHandler.post {
                            // 延迟执行前复核仍是同一条流，避免覆盖用户已切走的新频道。
                            if (latestActiveStreamUrl == currentUrl) {
                                val speedText = TvRouteSpeedTester
                                    .cached(backup.url)?.latencyMs
                                    ?.let { "（响应约 ${it}ms）" } ?: ""
                                statusNotice =
                                    "主线路异常，已自动切换备用线路$speedText：${ch.name}"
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
                // [TvPlaybackMemory] 缓冲统计喂入 + 真实事件记健康：
                // 首帧成功只记一次（卡顿恢复的 READY 不刷分），
                // 卡顿结束记时长；点播直播放不记线路健康。
                val bufferEvent = bufferStats.onPlaybackStateChanged(playbackState)
                if (latestDirectPlaybackUrl == null) {
                    val eventUrl = latestActiveStreamUrl
                    val eventChannel = latestActiveChannel
                    if (!eventUrl.isNullOrBlank() && eventChannel != null &&
                        bufferStats.state.sessionLineHash ==
                        playbackMemory.lineHash(eventUrl)
                    ) {
                        when (bufferEvent.kind) {
                            TvBufferEvent.Kind.FIRST_READY -> {
                                playbackMemory.recordLineSuccess(
                                    eventUrl,
                                    bufferEvent.startupMs.takeIf { it >= 0 }
                                )
                                playbackMemory.recordChannelPlayed(
                                    channelRouteKey(eventChannel),
                                    routesFor(eventChannel)
                                        .indexOfFirst { it.url == eventUrl },
                                    eventUrl
                                )
                            }
                            TvBufferEvent.Kind.REBUFFER_ENDED ->
                                playbackMemory.recordLineRebuffer(
                                    eventUrl, bufferEvent.durationMs
                                )
                            TvBufferEvent.Kind.NONE -> Unit
                        }
                    }
                }
                if (playbackState == Player.STATE_READY) {
                    latestActiveStreamUrl?.let { url ->
                        markRouteSuccess(url)
                        if (latestDirectPlaybackUrl == null) {
                            latestActiveChannel?.let { ch ->
                                val (aggTvgId, aggName) = aggregatorIdentity(ch)
                                failoverAggregator.markSuccess(aggTvgId, aggName, url)
                                rememberRouteSuccess(ch, url)
                                rejectedRouteCounts.remove(url)
                            }
                        }
                    }
                }
                if (playbackState == Player.STATE_ENDED && latestAutoPlayNext) {
                    uiHandler.post {
                        // 点播播下一集；无下一集不切直播。直播结束才切频道。
                        if (playNextEpisodeRef?.invoke() != true &&
                            latestDirectPlaybackUrl == null
                        ) {
                            val channels = latestDisplayedChannels
                            if (channels.size > 1) {
                                currentChannelIndex =
                                    (latestCurrentChannelIndex + 1) % channels.size
                            }
                        }
                    }
                }
            }
        }
        // 结构化错误分类消费：中文分类提示（不暴露地址），与死线路门控
        // 共用同一分类语义。post 到下一帧避免被适配器通用错误提示覆盖。
        playerAdapter.onPlaybackErrorInfo = { info ->
            val url = latestActiveStreamUrl
            if (info.kind == PlaybackErrorKind.REQUEST_REJECTED && url != null) {
                rejectedRouteCounts[url] = (rejectedRouteCounts[url] ?: 0) + 1
            }
            val notice = when (info.kind) {
                PlaybackErrorKind.PARAMETER_SET_MISSING ->
                    "该线路视频参数不完整（黑屏），请切换线路或解码模式"
                PlaybackErrorKind.REQUEST_REJECTED ->
                    "源站拒绝了播放请求，正在换浏览器标识重试"
                PlaybackErrorKind.DECODER_FAILURE ->
                    "解码失败，已尝试软解重试；仍失败可在设置切换解码模式"
                PlaybackErrorKind.FORMAT_UNSUPPORTED ->
                    "该线路格式不受支持，请切换线路"
                PlaybackErrorKind.VIDEO_TRACK_UNSUPPORTED ->
                    "该线路只有声音、视频轨不受支持，请切换线路或解码模式"
                PlaybackErrorKind.HTTP_ERROR ->
                    if (info.httpStatus != null) {
                        "线路请求失败（HTTP ${info.httpStatus}），正在尝试备用线路"
                    } else "线路请求失败，正在尝试备用线路"
                PlaybackErrorKind.NETWORK_ERROR ->
                    "网络连接失败，请检查电视网络后重试"
                PlaybackErrorKind.UNKNOWN -> sanitizeNotice(info.message)
            }
            uiHandler.post { statusNotice = notice }
        }
        // 经适配器注册表挂载：软解重建播放器后监听自动恢复到新实例。
        playerAdapter.addListener(listener)
        onDispose {
            playerAdapter.onPlaybackErrorInfo = null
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
                    latestActivePinPrompt != null || latestShowChannelMenu ||
                        latestVodItem != null || latestShowMediaLibrary ||
                        latestShowQrSplitScreen ||
                        latestActiveTab == TvTopTab.SETTINGS -> false
                    latestLibraryDetailItem != null ||
                        latestLibraryEpisodeItem != null -> false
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
                            true
                        } else false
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
                            true
                        } else false
                    }
                    else -> false
                }
            }
            act.onMediaKey = { code ->
                // Modal trap for playback keys: next/previous used to
                // switch channel/episode behind dialogs, settings,
                // library and PIN/search keyboards. Volume mute stays
                // global; transport keys only act on playback surfaces.
                val modalOpen = latestActivePinPrompt != null ||
                    latestShowChannelMenu || latestAiPanelText != null ||
                    latestLibraryDetailItem != null ||
                    latestLibraryEpisodeItem != null ||
                    latestSearchKeyboardOpen || latestShowMediaLibrary ||
                    latestShowQrSplitScreen ||
                    latestActiveTab == TvTopTab.SETTINGS
                if (!modalOpen ||
                    code == android.view.KeyEvent.KEYCODE_VOLUME_MUTE
                ) {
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
                        val eps = latestVodItem?.episodes.orEmpty()
                        val epIdx = eps.indexOfFirst { it.second == latestDirectPlaybackUrl }
                        if (eps.isNotEmpty() && epIdx in 0 until eps.lastIndex) {
                            val (t, u) = eps[epIdx + 1]
                            latestVodItem?.let {
                                playLibraryItem(it, t, u, resumeMsForUrl(u), fullscreen = true)
                            }
                        } else if (latestVodItem == null) {
                        val channels = latestDisplayedChannels
                        if (channels.isNotEmpty()) {
                            directPlaybackUrl = null
                            currentChannelIndex =
                                (latestCurrentChannelIndex + 1) % channels.size
                        }
                        }
                    }
                    android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                        val eps = latestVodItem?.episodes.orEmpty()
                        val epIdx = eps.indexOfFirst { it.second == latestDirectPlaybackUrl }
                        if (eps.isNotEmpty() && epIdx > 0) {
                            val (t, u) = eps[epIdx - 1]
                            latestVodItem?.let {
                                playLibraryItem(it, t, u, resumeMsForUrl(u), fullscreen = true)
                            }
                        } else if (latestVodItem == null) {
                        val channels = latestDisplayedChannels
                        if (channels.isNotEmpty()) {
                            directPlaybackUrl = null
                            currentChannelIndex =
                                (latestCurrentChannelIndex - 1 + channels.size) %
                                    channels.size
                        }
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
            act.onWakeChrome = {
                touchChrome()
                if (latestVodItem != null) {
                    vodControlsVisible = true
                } else if (latestIsFullscreenPreview) {
                    // OK/方向键唤出直播控制层（焦点落播放钮）；
                    // 选台栏一并显示，可由控制层「选台」钮开关。
                    liveControlsVisible = true
                    showOverlayBar = true
                    chromeVisible = true
                }
            }
            act.onPlaybackKey = { keyCode, repeat ->
                touchChrome()
                val item = latestVodItem
                if (item != null) {
                    when (keyCode) {
                        android.view.KeyEvent.KEYCODE_DPAD_CENTER -> {
                            vodEpisodeStripVisible = false
                            vodControlsVisible = true
                            vodMenu = "settings"
                        }
                        android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                            if (item.episodes.size > 1) {
                                vodMenu = null
                                vodControlsVisible = false
                                vodEpisodeStripVisible = true
                            } else {
                                vodControlsVisible = true
                            }
                        }
                        android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                            vodEpisodeStripVisible = false
                            vodMenu = null
                            vodControlsVisible = true
                        }
                        android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                        android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            val stepSec = when {
                                repeat >= 12 -> 60L
                                repeat >= 6 -> 30L
                                repeat >= 2 -> 20L
                                else -> 10L
                            }
                            val delta = if (keyCode ==
                                android.view.KeyEvent.KEYCODE_DPAD_LEFT
                            ) -stepSec * 1000L else stepSec * 1000L
                            val exo = runCatching {
                                playerAdapter.getOrCreatePlayer()
                            }.getOrNull()
                            if (exo != null) {
                                val target = (exo.currentPosition + delta)
                                    .coerceIn(0L, exo.duration.coerceAtLeast(0L))
                                runCatching { exo.seekTo(target) }
                                vodPositionMs = target
                                vodSeekOverlayText =
                                    (if (delta < 0) "快退 " else "快进 ") +
                                        stepSec + " 秒 · " + tvFormatMs(target)
                            }
                        }
                    }
                } else if (latestIsFullscreenPreview) {
                    when (keyCode) {
                        android.view.KeyEvent.KEYCODE_DPAD_CENTER -> {
                            // 直播确认键菜单：控制行即菜单（清晰度/线路/收藏/统计）。
                            showOverlayBar = false
                            chromeVisible = true
                            liveControlsVisible = true
                        }
                        android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                            liveMenu = null
                            liveControlsVisible = false
                            chromeVisible = true
                            showOverlayBar = true
                        }
                        android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                            showOverlayBar = false
                            chromeVisible = true
                            liveControlsVisible = true
                        }
                        android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                        android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (repeat == 0) {
                                val channels = latestDisplayedChannels
                                if (channels.isNotEmpty()) {
                                    val delta = if (keyCode ==
                                        android.view.KeyEvent.KEYCODE_DPAD_LEFT
                                    ) -1 else 1
                                    directPlaybackUrl = null
                                    currentChannelIndex =
                                        (latestCurrentChannelIndex + delta +
                                            channels.size) % channels.size
                                }
                            }
                        }
                    }
                }
            }
            act.onSearchKey = {
                touchChrome()
                when {
                    latestVodItem != null -> vodControlsVisible = true
                    latestActiveTab == TvTopTab.SEARCH &&
                        !latestShowMediaLibrary && !latestShowQrSplitScreen ->
                        runCatching { searchInputFocus.requestFocus() }
                    !latestShowMediaLibrary && !latestShowQrSplitScreen &&
                        !latestIsFullscreenPreview -> {
                        activeTab = TvTopTab.SEARCH
                        mainScope.launch {
                            delay(120L)
                            tvRequestFocusVerified(searchInputFocus) {
                                searchInputFocused
                            }
                        }
                    }
                }
            }
            act.onConfirmDigit = {
                val buf = latestDigitBuffer
                val n = buf.toIntOrNull()
                if (buf.isNotEmpty() && n != null &&
                    n in 1..latestDisplayedChannels.size
                ) {
                    digitBuffer = ""
                    directPlaybackUrl = null
                    vodItem = null
                    currentChannelIndex = n - 1
                    touchChrome()
                    true
                } else false
            }
        }
        registerHostCallbacks(
            { delta ->
                val channels = latestDisplayedChannels
                if (channels.isNotEmpty() && latestActiveTab == TvTopTab.LIVE && !latestShowQrSplitScreen &&
                    !latestShowAdvancedDiagnostics && !latestShowMediaLibrary &&
                    latestActivePinPrompt == null && !latestShowChannelMenu) {
                    directPlaybackUrl = null
                    vodItem = null
                    manualRouteUrl = null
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
                // 确认键：全屏唤出/隐藏控制层+选台栏；浏览态进全屏
                touchChrome()
                if (latestIsFullscreenPreview) {
                    val show = !latestLiveControlsVisible
                    liveControlsVisible = show
                    if (!show) liveMenu = null
                    showOverlayBar = show
                    chromeVisible = show
                } else if (latestActiveTab == TvTopTab.LIVE && latestActiveChannel != null) {
                    isFullscreenPreview = true
                    liveControlsVisible = true
                    showOverlayBar = true
                    chromeVisible = true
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
            // 沉浸隐藏态（直播选台栏隐藏 / 点播控制层隐藏）Activity 拦截
            // 方向/OK 只唤出；控制层显示时按键归 Compose 焦点。
            latestIsFullscreenPreview &&
                !latestShowQrSplitScreen &&
                !latestShowAdvancedDiagnostics &&
                latestActivePinPrompt == null &&
                latestShowSplashIntro.not() &&
                if (latestVodItem != null) !latestVodControlsVisible && !latestVodEpisodeStripVisible && latestVodMenu == null
                else latestActiveTab == TvTopTab.LIVE &&
                    !latestLiveControlsVisible &&
                    !latestShowOverlayBar &&
                    latestLiveMenu == null
        }
        // 返回分层读最新状态（rememberUpdatedState），禁止首帧捕获：
        // AI 面板先关面板、影视库/设置子页逐级关覆盖层、直播浏览态逐级退出不被吞。
        registerBackHandler {
            when {
                // 返回分层一层一按：弹窗>菜单>键盘>子页>收控制层>退出全屏>
                // 回直播>双击返回退出（末层由 Activity 双击逻辑处理）。
                latestShowSplashIntro -> { onSplashFinished(); true }
                latestActivePinPrompt != null -> { activePinPrompt = null; true }
                latestAiPanelText != null -> { aiPanelText = null; true }
                latestShowChannelMenu -> { showChannelMenu = false; true }
                // 直播返回分层一：先关面板（字幕/音轨/倍速/线路），
                // 控制层保持显示、焦点回播放钮。
                latestLiveMenu != null -> {
                    liveMenu = null; touchChrome(); true
                }
                latestVodMenu != null -> { vodMenu = null; touchChrome(); true }
                latestSearchKeyboardOpen -> {
                    searchKeyboardOpen = false
                    val target = lastSearchReturnFocus ?: searchInputFocus
                    mainScope.launch {
                        delay(60L)
                        if (!tvRequestFocusVerified(target)) {
                            tvRequestFocusVerified(
                                searchFirstFilterFocus
                            ) { mainRealFocusedKey == "searchFirst" }
                        }
                    }
                    true
                }
                latestSearchInputFocused &&
                    latestActiveTab == TvTopTab.SEARCH -> {
                    val target = lastSearchReturnFocus ?: searchFirstFilterFocus
                    runCatching { target.requestFocus() }
                    true
                }
                latestLibraryEpisodeItem != null -> { libraryEpisodeItem = null; true }
                latestLibraryDetailItem != null -> { libraryDetailItem = null; true }
                latestDigitBuffer.isNotEmpty() -> { digitBuffer = ""; true }
                latestVodItem != null && latestVodEpisodeStripVisible -> {
                    vodEpisodeStripVisible = false; true
                }
                latestVodItem != null && latestVodControlsVisible -> {
                    vodControlsVisible = false; true
                }
                latestVodItem != null -> { exitVodPlayback(); true }
                latestShowMediaLibrary -> { libraryBackTick++; true }
                latestShowQrSplitScreen -> { showQrSplitScreen = false; true }
                latestShowAdvancedDiagnostics -> { showAdvancedDiagnostics = false; true }
                latestActiveTab == TvTopTab.SETTINGS && latestSettingsSubPageOpen -> {
                    settingsBackTick++; true
                }
                latestActiveTab == TvTopTab.SETTINGS -> { activeTab = TvTopTab.LIVE; true }
                // 直播返回分层二：收控制层+选台栏（仍全屏播放）。
                latestIsFullscreenPreview &&
                    (latestLiveControlsVisible || latestShowOverlayBar) -> {
                    liveMenu = null
                    liveControlsVisible = false
                    showOverlayBar = false; chromeVisible = false; true
                }
                // 直播返回分层三：退出全屏回浏览态。
                latestIsFullscreenPreview -> { isFullscreenPreview = false; showOverlayBar = true; chromeVisible = true; true }
                latestActiveTab != TvTopTab.LIVE -> { activeTab = TvTopTab.LIVE; showOverlayBar = true; true }
                latestShowOverlayBar -> { showOverlayBar = false; true }
                else -> false
            }
        }
        playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, adapterResolutionCap(), autoSkipIntroOutro, hdrPassthrough)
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

    // ---- 内容分段：Method too large 拆分（2026-12-30 CI 确证根因）----
    // 原 Box 内容 lambda 单个 invoke 超 JVM 64KB 方法上限
    // （TvLiveExperienceScreen$36.invoke）。以下把各分支整段机械抽为
    // 独立的 @Composable 内容 lambda（各自独立 invoke 方法），通过捕获
    // 本函数已声明的状态/回调工作：行为、UI、焦点、文案、默认值不变，
    // remember/LaunchedEffect 随整段搬走，调用点仍在原分支位置。
    // BoxScope 接收者与原调用点一致，Modifier.align 语义不变。
    // 扫码分屏（原 4633-4695 行）
    val qrSplitContent: @Composable BoxScope.() -> Unit = {
        TvPandaSourcesSplitScreen(
            qrAccessUrl = if (qrServerReady) qrAccessUrl else "",
            pairingCodeProvider = pairingCodeProvider,
            sources = pandaSources(),
            onToggleSource = { id -> toggleSourceFromSettings(id) },
            onDeleteSource = { id -> deleteSourceFromSettings(id) },
            onRestartLanServer = {
                onRestartQrServer { restartedUrl ->
                    if (restartedUrl.isNotBlank()) {
                        statusNotice = "推源服务已重启"
                        Toast.makeText(
                            context, "推源服务已重启", Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            },
            onBack = { showQrSplitScreen = false },
            onAddSource = { name, url, sourceEpg, auto, hours ->
                addSourceFromSettings(name, url, sourceEpg, auto, hours)
            },
            onSaveSource = { entry, testAfter ->
                saveSourceFromSettings(entry, testAfter)
            },
            onMoveSource = { id, delta ->
                moveSourceFromSettings(id, delta)
            },
            onRefreshSource = { id -> refreshSingleSource(id) },
            onViewChannels = { sourceId ->
                // 直达设置「订阅与节目单」频道管理子页（pending 定位）。
                requestChannelData(sourceId)
                settingsLocateTick += 1
                pendingSettingsCategory =
                    "SUBSCRIPTION#CHANNEL_MANAGER#$settingsLocateTick"
                showQrSplitScreen = false
                activeTab = TvTopTab.SETTINGS
            },
            onSaveGlobalEpg = { value ->
                if (value.isNotBlank() &&
                    PlaybackUrlSafety.isHttpUrl(value.trim())
                ) {
                    epgUrl = value.trim()
                    prefs.edit().putBoolean("pref_epg_auto", false).apply()
                    putEncryptedPref("pref_epg_url", epgUrl)
                    refreshEpg(epgUrl, forceRefresh = true)
                } else if (value.isNotBlank()) {
                    statusNotice = "EPG 地址不合法，未保存"
                }
            },
            onToggleGlobalAutoUpdate = {
                subAutoUpdate = true
                prefs.edit()
                    .putBoolean("pref_sub_auto_update", true)
                    .apply()
            },
            onSetGlobalInterval = { hours ->
                setSubIntervalHoursFromSettings(hours)
            },
            qrServerReady = qrServerReady,
            qrServerError = qrServerError,
            globalEpgUrl = epgUrl,
            globalAutoUpdate = subAutoUpdate,
            globalIntervalHours = subIntervalHours
        )
    }

    // 影视库挂载页（原 4699-4743 行）
    val mediaLibraryContent: @Composable BoxScope.() -> Unit = {
        Column(modifier = Modifier.fillMaxSize()) {
            TvPersistentTopBar(logoStyle, TvTopTab.LIBRARY) { tab ->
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
                    fullscreen = true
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
            resumeMsForUrl = { resumeMsForUrl(it) },
            onQrAddMount = { openMountScanImport() },
            initialMountType = pendingMountType,
            initialEditMountId = pendingEditMountId
        )
            }
        }
    }

    // 高级诊断页（原 4747-4760 行）
    val diagnosticsContent: @Composable BoxScope.() -> Unit = {
        TvAdvancedDiagnosticsScreen(
            deviceModel = deviceInfo.model,
            osVersion = deviceInfo.osVersion,
            appVersion = appVersion,
            abi = TvOtaInstaller.getPreferredAbi().ifEmpty { "universal" },
            maxResolution = "${capability.maxWidth}x${capability.maxHeight}",
            hdrSummary = capability.supportedHdrTypes.joinToString { it.name }.ifEmpty { "SDR" },
            epgCount = epgProgramCount,
            notice = sanitizeNotice(
                listOfNotNull(
                    statusNotice,
                    TvWebDavScanner.loadLastFailure(context)?.let { (diag, ts) ->
                        "WebDAV 最近失败：" + diag.message +
                            if (ts > 0L) {
                                "（" + java.text.SimpleDateFormat(
                                    "MM-dd HH:mm", java.util.Locale.getDefault()
                                ).format(java.util.Date(ts)) + "）"
                            } else {
                                ""
                            }
                    },
                    subscriptionLastErrors.values.firstOrNull()
                        ?.let { "订阅最近失败：$it" }
                ).joinToString("\n").ifBlank { "暂无播放状态" }
            ),
            aiBusy = aiBusy,
            aiText = aiPanelText,
            onAiDiagnose = { runAiDiagnostics() },
            onBack = { showAdvancedDiagnostics = false }
        )
    }

    // 设置页（原 4764-5263 行）
    val settingsContent: @Composable BoxScope.() -> Unit = {
        Column(modifier = Modifier.fillMaxSize()) {
            TvPersistentTopBar(logoStyle, TvTopTab.SETTINGS) { tab ->
                when (tab) {
                    TvTopTab.SETTINGS -> Unit
                    TvTopTab.LIBRARY -> showMediaLibrary = true
                    else -> {
                        activeTab = tab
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
                // 直选画质档优先展示（2K/4K HDR 不被旧档位吞掉）。
                defaultResolution = qualityTierText.takeIf {
                    it in listOf("720P", "1080P", "2K", "4K HDR", "4K")
                } ?: defaultResolution,
                defaultPlaybackSpeed = defaultPlaybackSpeed,
                hdrPassthrough = hdrPassthrough,
                autoFailover = autoFailover,
                pinLockEnabled = pinLockEnabled,
                useUpdateMirror = useUpdateMirror,
                apkPushEnabled = apkPushEnabled,
                epgSummary = epgText,
                watchHistoryCount = watchHistory.size,
                searchHistoryCount = searchHistory.size,
                cacheSizeBytes = cacheSizeBytes,
                subscriptionCount = subscriptions.size,
                channelCount = allChannels.size,
                availableGroups = availableGroupsCached,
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
                deadRouteCount = deadRouteCountCached,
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
                mountCount = mountEntriesState.size,
                playbackBufferMode = bufferModeText,
                mountEntries = mountEntriesState,
                channelEntries = channelEntriesState,
                scrapeEnabled = scrapeEnabled,
                tmdbHasUserKey = tmdbHasUserKey,
                tmdbBuiltInKey = TvMetadataScraper.builtInKeyInjected(),
                scrapeStatusText = scrapeStatusText,
                logoStyle = if (logoStyle == "classic") "经典版" else "星空版",
                hwDecoderName = hwDecoderName,
                hwDecoderOptions = hwDecoderOptions,
                githubProxyMode = githubProxyMode,
                githubProxyCustom = githubProxyCustom,
                dnsMode = dnsMode,
                rtspTcp = rtspTcp,
                tvBusComponentText = when (tvBusStatus.component) {
                    TvBusComponent.NOT_INSTALLED -> "未安装"
                    TvBusComponent.VERIFY_FAILED -> "校验失败"
                    TvBusComponent.INSTALLED ->
                        "已安装" + tvBusStatus.componentVersion.takeIf { it.isNotBlank() }
                            ?.let { "（$it）" }.orEmpty()
                },
                tvBusStateText = when (tvBusStatus.state) {
                    TvBusState.DISABLED -> "已禁用"
                    TvBusState.ENABLED_IDLE -> "已启用，未连接"
                    TvBusState.CONNECTING -> "连接中"
                    TvBusState.PLAYING -> "运行中"
                    TvBusState.STOPPING -> "停止中"
                    TvBusState.FAILED -> "失败"
                    TvBusState.BLOCKED -> "已阻止"
                },
                tvBusRiskAccepted = tvBusStatus.riskAccepted,
                tvBusTrafficText = if (tvBusStatus.downKbps < 0) "--"
                    else "上行 ${tvBusStatus.upKbps} / 下行 ${tvBusStatus.downKbps} kbps",
                tvBusErrorText = tvBusStatus.errorText
            ),
            pairingCodeProvider = pairingCodeProvider,
            securityRevealTick = securityRevealTick,
            onClearPassword = {
                if (AdultGateHelper.hasPassword(context)) {
                    activePinPrompt = ActivePinPrompt(
                        purpose = PinPromptPurpose.CLEAR_PASSWORD_VERIFY,
                        title = "验证原密码",
                        subtitle = "请输入原 4 位访问密码以清除密码"
                    )
                } else {
                    TvPinLockManager.clearPassword(context)
                    pinLockEnabled = TvPinLockManager.isEnabled(context)
                    Toast.makeText(context, "访问密码已清除", Toast.LENGTH_SHORT).show()
                }
            },
            qrAccessUrl = if (qrServerReady) qrAccessUrl else "",
            sources = pandaSources(),
            onBack = { activeTab = TvTopTab.LIVE },
            onToggleSource = { id -> toggleSourceFromSettings(id) },
            onDeleteSource = { id -> deleteSourceFromSettings(id) },
            onRestartLanServer = {
                onRestartQrServer { restartedUrl ->
                    if (restartedUrl.isNotBlank()) {
                        statusNotice = "推源服务已重启"
                        Toast.makeText(
                            context, "推源服务已重启", Toast.LENGTH_SHORT
                        ).show()
                    }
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
                if (safeMode) {
                    statusNotice = "安全模式中自动播放已暂停，稳定运行后下次启动恢复"
                } else {
                    autoPlayNext = !autoPlayNext
                    prefs.edit().putBoolean("pref_auto_play_next", autoPlayNext).apply()
                }
            },
            onToggleAutoSkipIntroOutro = {
                autoSkipIntroOutro = !autoSkipIntroOutro
                prefs.edit().putBoolean("pref_auto_skip_intro_outro", autoSkipIntroOutro).apply()
                playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, adapterResolutionCap(), autoSkipIntroOutro, hdrPassthrough)
            },
            onCycleResolution = { delta ->
                val order = listOf("自动", "480P", "720P", "1080P", "4K")
                val curIdx = order.indexOf(defaultResolution).let { if (it >= 0) it else 0 }
                val next = order[(curIdx + delta + order.size) % order.size]
                defaultResolution = next
                qualityTierText = next
                prefs.edit()
                    .putString("pref_default_resolution", next)
                    .putString("pref_quality_tier", next)
                    .apply()
                playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, adapterResolutionCap(), autoSkipIntroOutro, hdrPassthrough)
            },
            onCyclePlaybackSpeed = { delta ->
                val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                val idx = speeds.indexOfFirst { kotlin.math.abs(it - defaultPlaybackSpeed) < 0.05f }
                val baseIdx = if (idx >= 0) idx else 1
                val next = speeds[(baseIdx + delta + speeds.size) % speeds.size]
                defaultPlaybackSpeed = next
                prefs.edit().putFloat("pref_default_speed", next).apply()
                playerAdapter.applyPlaybackPreferences(defaultPlaybackSpeed, adapterResolutionCap(), autoSkipIntroOutro, hdrPassthrough)
            },
            onToggleHdrPassthrough = {
                hdrPassthrough = !hdrPassthrough
                prefs.edit().putBoolean("pref_hdr_passthrough", hdrPassthrough).apply()
            },
            onToggleAutoFailover = {
                autoFailover = true // 内部默认强制开
                prefs.edit().putBoolean("pref_auto_failover", true).apply()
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
                if (AdultGateHelper.hasPassword(context)) {
                    activePinPrompt = ActivePinPrompt(
                        purpose = PinPromptPurpose.TOGGLE_GROUP_VERIFY,
                        title = "验证原密码",
                        subtitle = "请输入原 4 位访问密码以修改受保护分组",
                        targetGroup = grpName
                    )
                } else {
                    TvPinLockManager.toggleCustomLockedGroup(context, grpName)
                    customLockedGroups =
                        TvPinLockManager.getCustomLockedGroups(context)
                }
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
                historyLoadFailed = false
                historyEntries.clear()
                watchHistory.clear()
                persistHistoryDetail()
                // 同步历史一并清，防重启/迁移复活。
                putEncryptedPref("sync_history_json", "[]")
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
                saveCompatProxy(if (useUpdateMirror) "direct" else "ghfast")
            },
            onToggleApkPush = {
                apkPushEnabled = !apkPushEnabled
                ApkPushSettings.setEnabled(context, apkPushEnabled)
                statusNotice = if (apkPushEnabled) {
                    "已允许手机推送安装（仅同签名 Bulusky 更新包，安装前电视确认）"
                } else {
                    "已关闭手机推送安装"
                }
            },
            onCycleHwDecoder = {
                val options = listOf("") + hwDecoderOptions
                val idx = options.indexOf(hwDecoderName)
                    .let { if (it >= 0) it else 0 }
                hwDecoderName = options[(idx + 1) % options.size]
                compatPrefs.edit()
                    .putString("pref_hw_decoder", hwDecoderName).apply()
                playerAdapter.applyCompatSettings()
                statusNotice = "硬解解码器：" +
                    hwDecoderName.ifBlank { "自动" }
            },
            onSelectGithubProxy = { mode -> saveCompatProxy(mode) },
            onSaveGithubProxyCustom = { value ->
                if (value.startsWith("https://") &&
                    value.removePrefix("https://")
                        .substringBefore('/').contains('.')
                ) {
                    saveCompatProxy("custom", value)
                    statusNotice = "自定义代理已保存"
                } else {
                    statusNotice = "代理前缀须为 https 地址，未保存"
                }
            },
            onSelectDns = { mode ->
                dnsMode = mode
                compatPrefs.edit().putString("pref_dns_mode", mode).apply()
            },
            onSelectRtspTcp = { tcp ->
                rtspTcp = tcp
                compatPrefs.edit().putBoolean("pref_rtsp_tcp", tcp).apply()
            },
            onTvBusAcceptRisk = { accepted -> tvBusController.acceptRisk(accepted) },
            onTvBusStop = { tvBusController.stopSession() },
            onTvBusRetry = { tvBusController.manualRetry(); tvBusController.queryState() },
            onTvBusUninstall = {
                runCatching { context.startActivity(tvBusController.uninstallIntent()) }
                    .onFailure { statusNotice = "未安装 TVBUS 组件" }
            },
            onToggleSubAutoUpdate = {
                subAutoUpdate = true // 内部默认强制开
                prefs.edit().putBoolean("pref_sub_auto_update", true).apply()
            },
            onCycleSubInterval = { delta ->
                val order = listOf(1, 3, 6, 12, 24)
                val idx = order.indexOf(subIntervalHours).let { if (it >= 0) it else 2 }
                subIntervalHours = order[(idx + delta + order.size) % order.size]
                prefs.edit().putInt("pref_sub_interval_hours", subIntervalHours).apply()
            },
            onToggleMergeChannels = {
                mergeChannels = true // 内部默认强制开
                prefs.edit().putBoolean("pref_merge_channels", true).apply()
            },
            onToggleDeadRoutePrune = {
                deadRoutePrune = true // 内部默认强制开
                prefs.edit().putBoolean("pref_dead_route_prune", true).apply()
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
            onSelectLogoStyle = { style ->
                logoStyle = if (style == "经典版") "classic" else "galaxy"
                prefs.edit().putString("pref_logo_style", logoStyle).apply()
            },
            onToggleHoverPreview = {
                hoverPreview = true // 内部默认强制开
                prefs.edit().putBoolean("pref_hover_preview", true).apply()
            },
            onToggleRemoteNumberJump = {
                remoteNumberJump = true // 内部默认强制开
                prefs.edit().putBoolean("pref_remote_number_jump", true).apply()
            },
            onToggleRemoteWrap = {
                remoteWrap = true // 内部默认强制开
                prefs.edit().putBoolean("pref_remote_wrap", true).apply()
            },
            onSaveEpgUrl = { value ->
                if (value.isNotBlank() &&
                    PlaybackUrlSafety.isHttpUrl(value.trim())
                ) {
                    epgUrl = value.trim()
                    prefs.edit().putBoolean("pref_epg_auto", false).apply()
                    putEncryptedPref("pref_epg_url", epgUrl)
                    refreshEpg(epgUrl, forceRefresh = true)
                } else if (value.isNotBlank()) {
                    statusNotice = "EPG 地址不合法，未保存"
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
            onOpenMountManager = { openMountManagerFallback() },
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
            onSubPageOpenChanged = { settingsSubPageOpen = it },
            // ---- v17 新回调全接线 ----
            onSelectResolution = { value ->
                if (value in listOf("720P", "1080P", "2K", "4K HDR")) {
                    qualityTierText = value
                    defaultResolution = when (value) {
                        "720P" -> "720P"
                        "1080P", "2K" -> "1080P"
                        else -> "4K"
                    }
                    prefs.edit()
                        .putString("pref_quality_tier", value)
                        .putString(
                            "pref_default_resolution", defaultResolution
                        )
                        .apply()
                    // 即时生效：选线按新档位、适配器上限同步下发。
                    playerAdapter.applyPlaybackPreferences(
                        defaultPlaybackSpeed, adapterResolutionCap(),
                        autoSkipIntroOutro, hdrPassthrough
                    )
                    activeChannel?.let { ch ->
                        val route = bestRouteFor(ch)
                        if (route.url != activeStreamUrl &&
                            directPlaybackUrl == null
                        ) {
                            playStreamDirect(
                                route.url, ch.name, ch.group,
                                ch.tvgId, route.headers
                            )
                        }
                    }
                }
            },
            onSelectBufferMode = { value ->
                if (value in listOf("低延迟", "均衡", "流畅")) {
                    bufferModeText = value
                    prefs.edit()
                        .putString("pref_playback_buffer", value)
                        .putString("pref_buffer_mode", value)
                        .apply()
                    // 缓冲档位真下发适配器 LoadControl（重建播放器）。
                    playerAdapter.setBufferMode(value)
                    statusNotice = "播放缓冲已切换为「$value」"
                }
            },
            onAddSource = { name, url, sourceEpg, auto, hours ->
                addSourceFromSettings(name, url, sourceEpg, auto, hours)
            },
            onSaveSource = { entry, testAfter ->
                saveSourceFromSettings(entry, testAfter)
            },
            onMoveSource = { id, delta ->
                moveSourceFromSettings(id, delta)
            },
            onRefreshSource = { id -> refreshSingleSource(id) },
            onSetSubIntervalHours = { hours ->
                setSubIntervalHoursFromSettings(hours)
            },
            onRequestChannelData = { sourceId ->
                requestChannelData(sourceId)
            },
            onChannelRename = { entryId, newName ->
                updateChannelOverride(entryId) {
                    it.copy(name = newName.trim())
                }
            },
            onChannelSetGroup = { entryId, group ->
                updateChannelOverride(entryId) {
                    it.copy(group = group.trim(), groupSet = true)
                }
            },
            onChannelSetHidden = { entryId, hidden ->
                updateChannelOverride(entryId) {
                    it.copy(hidden = hidden)
                }
            },
            onChannelSetPinned = { entryId, pinned ->
                updateChannelOverride(entryId) {
                    it.copy(pinned = pinned)
                }
            },
            onChannelMerge = { entryId, targetId ->
                mergeChannelFromSettings(entryId, targetId)
            },
            onChannelSplit = { entryId ->
                splitChannelFromSettings(entryId)
            },
            onChannelLockLine = { entryId, lineIndex ->
                lockChannelLineFromSettings(entryId, lineIndex)
            },
            onOpenMountType = { typeKey -> openMountManager(typeKey) },
            onOpenMountScan = { openMountScanImport() },
            onRescanMount = { mountId ->
                scanMountsMain(onlyMountId = mountId, notify = true)
            },
            onEditMount = { mountId ->
                // 直达该挂载编辑表单（tick 后缀保证重复点击也定位）。
                settingsLocateTick += 1
                pendingEditMountId = "$mountId#$settingsLocateTick"
                openMountManager()
            },
            onToggleMount = { mountId ->
                toggleMountFromSettings(mountId)
            },
            onDeleteMount = { mountId ->
                deleteMountFromSettings(mountId)
            },
            onMountsChanged = { refreshMountEntries() },
            onDiagnoseMount = { mountId ->
                diagnosticMount = TvMountStore.load(context)
                    .firstOrNull { it.id == mountId }
                if (diagnosticMount == null) {
                    statusNotice = "挂载记录不存在，无法诊断"
                }
            },
            qrServerReady = qrServerReady,
            qrServerError = qrServerError,
            // 打赏二维码未配置：保持空串占位，禁止编造收款信息。
            donationQrContent = "",
            onToggleScrape = {
                if (safeMode) {
                    statusNotice = "安全模式中在线刮削已暂停，稳定运行后自动恢复"
                } else {
                scrapeEnabled = !scrapeEnabled
                TvMetadataScraper.setEnabled(context, scrapeEnabled)
                scrapeStatusText = TvMetadataScraper.statusText(context)
                if (scrapeEnabled) {
                    TvMetadataScraper.enqueue(
                        context, libraryItemsCache
                    )
                }
                }
            },
            onSaveTmdbKey = { value ->
                val ok = TvMetadataScraper.saveUserKey(context, value)
                tmdbHasUserKey =
                    TvMetadataScraper.hasUserKey(context)
                scrapeStatusText = TvMetadataScraper.statusText(context)
                Toast.makeText(
                    context,
                    when {
                        !ok -> "密钥保存失败，旧设置已保留"
                        value.isBlank() -> "TMDB 自填密钥已清除"
                        else -> "TMDB 密钥已加密保存"
                    },
                    Toast.LENGTH_SHORT
                ).show()
                if (ok && value.isNotBlank()) {
                    TvMetadataScraper.enqueue(
                        context, libraryItemsCache
                    )
                }
            },
            onRescrapeAll = {
                if (safeMode) {
                    statusNotice = "安全模式中在线刮削已暂停，稳定运行后自动恢复"
                } else {
                    TvMetadataScraper.requestRescrapeAll(context)
                    TvMetadataScraper.enqueue(
                        context, libraryItemsCache
                    )
                    scrapeStatusText = TvMetadataScraper.statusText(context)
                    Toast.makeText(
                        context, "已开始整库重新刮削（后台限速）",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            initialCategory = pendingSettingsCategory
        )
            }
        }
    }

    // TV 点播播放器层（原 5348-5922 行）
    val vodPlayerContent: @Composable BoxScope.() -> Unit = {
        // ---------- TV 点播播放器 ----------
        val item = vodItem!!
        var scrubMs by remember { mutableStateOf<Long?>(null) }
        var progressWidthPx by remember { mutableIntStateOf(1) }
        val menuFirstFocus = remember { FocusRequester() }
        LaunchedEffect(vodControlsVisible, vodItem?.id) {
            if (vodControlsVisible && vodMenu == null) {
                delay(60L)
                tvRequestFocusVerified(vodPlayFocus) {
                    mainRealFocusedKey == "vodPlay"
                }
            }
        }
        LaunchedEffect(vodMenu) {
            delay(60L)
            if (vodMenu != null) {
                tvRequestFocusVerified(menuFirstFocus) {
                    mainRealFocusedKey == "vodMenuFirst"
                }
            } else if (vodControlsVisible) {
                tvRequestFocusVerified(vodPlayFocus) {
                    mainRealFocusedKey == "vodPlay"
                }
            }
        }
        fun seekBy(deltaMs: Long) {
            val exo = runCatching {
                playerAdapter.getOrCreatePlayer()
            }.getOrNull() ?: return
            val target = (exo.currentPosition + deltaMs)
                .coerceIn(0L, exo.duration.coerceAtLeast(0L))
            runCatching { exo.seekTo(target) }
            vodPositionMs = target
            touchChrome()
        }
        fun playEpisodeAt(index: Int) {
            val eps = item.episodes
            if (index !in eps.indices) return
            val (t, u) = eps[index]
            vodMenu = null
            playLibraryItem(
                item, t, u, resumeMsForUrl(u), fullscreen = true
            )
        }
        val episodeIndex = item.episodes
            .indexOfFirst { it.second == directPlaybackUrl }
        if (vodControlsVisible) {
            Column(
                modifier = Modifier.fillMaxSize()
                    .padding(horizontal = 36.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column {
                        Row(
                            horizontalArrangement =
                                Arrangement.spacedBy(12.dp),
                            verticalAlignment =
                                Alignment.CenterVertically
                        ) {
                            TvPlayerButton(label = "← 返回") {
                                exitVodPlayback()
                            }
                            Text(
                                item.title,
                                color = TvTextPrimary,
                                style = MaterialTheme
                                    .typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        val knownHeight = inferHeight(
                            item.title, item.subText,
                            directPlaybackUrl ?: ""
                        )
                        val metaLine = listOfNotNull(
                            vodEpisodeTitle?.takeIf { it.isNotBlank() },
                            knownHeight?.let { "${it}P" }
                        ).joinToString(" · ")
                        if (metaLine.isNotBlank()) {
                            Text(
                                metaLine,
                                color = TvTextSecondary,
                                style = MaterialTheme
                                    .typography.bodyLarge
                            )
                        }
                    }
                    Text(
                        vodClockText,
                        color = TvTextPrimary,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(12.dp)
                ) {
                    // 进度条：已播青/缓冲浅/剩余淡，拖动时间气泡。
                    val duration = vodDurationMs
                    val shownMs = scrubMs ?: vodPositionMs
                    if (scrubMs != null) {
                        Text(
                            tvFormatMs(shownMs) + " / " +
                                tvFormatMs(duration),
                            color = TvAccentCyan,
                            style = MaterialTheme
                                .typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                        )
                    }
                    var progressFocused by remember {
                        mutableStateOf(false)
                    }
                    Box(
                        modifier = Modifier.fillMaxWidth()
                            .height(28.dp)
                            .focusRequester(vodProgressFocus)
                            .onFocusChanged {
                                progressFocused = it.isFocused
                                if (it.isFocused) touchChrome()
                            }
                            .focusable()
                            .onPreviewKeyEvent { ev ->
                                if (ev.type != KeyEventType.KeyDown) {
                                    false
                                } else when (ev.key) {
                                    Key.DirectionLeft -> {
                                        seekBy(-10_000L); true
                                    }
                                    Key.DirectionRight -> {
                                        seekBy(10_000L); true
                                    }
                                    Key.DirectionUp -> {
                                        runCatching {
                                            vodPlayFocus
                                                .requestFocus()
                                        }
                                        true
                                    }
                                    Key.DirectionDown -> true
                                    else -> false
                                }
                            }
                            .pointerInput(duration) {
                                detectTapGestures { offset ->
                                    if (duration > 0L) {
                                        val frac = (offset.x /
                                            size.width.toFloat())
                                            .coerceIn(0f, 1f)
                                        val target =
                                            (duration * frac).toLong()
                                        runCatching {
                                            playerAdapter
                                                .getOrCreatePlayer()
                                                .seekTo(target)
                                        }
                                        vodPositionMs = target
                                        touchChrome()
                                    }
                                }
                            }
                            .pointerInput(duration) {
                                detectHorizontalDragGestures(
                                    onDragStart = { offset ->
                                        progressWidthPx = size.width
                                        if (duration > 0L) {
                                            scrubMs = (duration *
                                                (offset.x /
                                                    size.width
                                                        .toFloat())
                                                    .coerceIn(0f, 1f))
                                                .toLong()
                                        }
                                    },
                                    onHorizontalDrag = { change, _ ->
                                        if (duration > 0L) {
                                            scrubMs = (duration *
                                                (change.position.x /
                                                    progressWidthPx
                                                        .toFloat())
                                                    .coerceIn(0f, 1f))
                                                .toLong()
                                        }
                                    },
                                    onDragEnd = {
                                        scrubMs?.let { target ->
                                            runCatching {
                                                playerAdapter
                                                    .getOrCreatePlayer()
                                                    .seekTo(target)
                                            }
                                            vodPositionMs = target
                                        }
                                        scrubMs = null
                                        touchChrome()
                                    },
                                    onDragCancel = {
                                        scrubMs = null
                                    }
                                )
                            },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth()
                                .height(if (progressFocused) 7.dp else 5.dp)
                                .clip(CircleShape)
                                .background(
                                    Color.White.copy(alpha = 0.22f)
                                )
                        ) {
                            if (duration > 0L) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(
                                            (vodBufferedMs.toFloat() /
                                                duration.toFloat())
                                                .coerceIn(0f, 1f)
                                        )
                                        .fillMaxHeight()
                                        .background(
                                            Color.White
                                                .copy(alpha = 0.45f)
                                        )
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(
                                            (shownMs.toFloat() /
                                                duration.toFloat())
                                                .coerceIn(0f, 1f)
                                        )
                                        .fillMaxHeight()
                                        .background(TvAccentCyan)
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            // Focus moves refresh idle-hide timer:
                            // navigating VOD controls no longer lets
                            // the layer hide under the user.
                            .onFocusChanged {
                                if (it.hasFocus) touchChrome()
                            }
                            .onPreviewKeyEvent { ev ->
                                if (ev.type ==
                                    KeyEventType.KeyDown &&
                                    ev.key == Key.DirectionDown &&
                                    vodMenu == null
                                ) {
                                    runCatching {
                                        vodProgressFocus
                                            .requestFocus()
                                    }
                                    true
                                } else false
                            },
                        horizontalArrangement =
                            Arrangement.SpaceBetween,
                        verticalAlignment =
                            Alignment.CenterVertically
                    ) {
                        Text(
                            tvFormatMs(vodPositionMs) + " / " +
                                tvFormatMs(duration),
                            color = TvTextPrimary,
                            style = MaterialTheme
                                .typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            horizontalArrangement =
                                Arrangement.spacedBy(6.dp),
                            verticalAlignment =
                                Alignment.CenterVertically
                        ) {
                            if (item.episodes.size > 1) {
                                TvPlayerButton(
                                    label = "上一集",
                                    enabled = episodeIndex > 0
                                ) { playEpisodeAt(episodeIndex - 1) }
                            }
                            TvPlayerButton(label = "快退10秒") {
                                seekBy(-10_000L)
                            }
                            TvPlayerButton(
                                label = if (vodPlaying) "暂停"
                                    else "播放",
                                modifier = Modifier
                                    .focusRequester(vodPlayFocus)
                                        .then(realFocusTracker("vodPlay")),
                                primary = true
                            ) {
                                val exo = runCatching {
                                    playerAdapter
                                        .getOrCreatePlayer()
                                }.getOrNull()
                                if (exo?.isPlaying == true) {
                                    exo.pause()
                                } else exo?.play()
                                touchChrome()
                            }
                            TvPlayerButton(label = "快进10秒") {
                                seekBy(10_000L)
                            }
                            if (item.episodes.size > 1) {
                                TvPlayerButton(
                                    label = "下一集",
                                    enabled = episodeIndex in
                                        0 until item.episodes
                                            .lastIndex
                                ) { playEpisodeAt(episodeIndex + 1) }
                            }
                        }
                        Row(
                            horizontalArrangement =
                                Arrangement.spacedBy(6.dp),
                            verticalAlignment =
                                Alignment.CenterVertically
                        ) {
                            TvPlayerButton(label = "清晰度") {
                                vodMenu = "quality"
                                touchChrome()
                            }
                            val isFavFilm = filmFavorites
                                .any { it.id == item.id }
                            TvPlayerButton(
                                label = if (isFavFilm) "♥ 已收藏"
                                    else "♡ 收藏"
                            ) {
                                toggleFilmFavorite(item)
                                touchChrome()
                            }
                            TvPlayerButton(label = "设置") {
                                vodMenu = "settings"
                                touchChrome()
                            }
                        }
                    }
                }
            }
            if (vodSeekOverlayText != null) {
                Text(
                    vodSeekOverlayText!!,
                    color = TvTextPrimary,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.Center)
                        .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 28.dp, vertical = 16.dp)
                )
            }
            if (vodEpisodeStripVisible && item.episodes.size > 1) {
                val stripState = rememberLazyListState(
                    initialFirstVisibleItemIndex = episodeIndex.coerceAtLeast(0)
                )
                Column(
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.Black.copy(alpha = 0.55f),
                                    Color.Black.copy(alpha = 0.88f)
                                )
                            )
                        )
                        .padding(horizontal = 48.dp, vertical = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        "选集 · 共 ${item.episodes.size} 集",
                        color = TvTextPrimary,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    LazyRow(
                        state = stripState,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(item.episodes) { index, ep ->
                            val resume = resumeMsForUrl(ep.second)
                            val label = "第" + tvEpisodeShortLabel(ep.first, index) + "集" +
                                when {
                                    index == episodeIndex -> " · 正在播"
                                    resume > 0L -> " · 看到 " + tvFormatMs(resume)
                                    else -> ""
                                }
                            TvPlayerButton(
                                label = label,
                                primary = index == episodeIndex,
                                // episodeIndex can be -1 (playing URL
                                // not in list): then no item owned the
                                // requester and focus went nowhere.
                                modifier = if (index ==
                                    episodeIndex.coerceAtLeast(0)
                                ) {
                                    Modifier.focusRequester(menuFirstFocus)
                                        .then(realFocusTracker("vodMenuFirst"))
                                } else Modifier
                            ) {
                                vodEpisodeStripVisible = false
                                playEpisodeAt(index)
                            }
                        }
                    }
                }
                LaunchedEffect(vodEpisodeStripVisible) {
                    delay(60L)
                    tvRequestFocusVerified(menuFirstFocus) {
                        mainRealFocusedKey == "vodMenuFirst"
                    }
                }
            }
            if (vodShowStats) {
                val exoStats = runCatching {
                    playerAdapter.getOrCreatePlayer()
                }.getOrNull()
                val vf = exoStats?.videoFormat
                val af = exoStats?.audioFormat
                Text(
                    listOfNotNull(
                        vf?.let {
                            "视频 ${it.width}×${it.height} " +
                                (it.codecs ?: it.sampleMimeType ?: "")
                        },
                        vf?.frameRate?.takeIf { it > 0 }
                            ?.let { "帧率 ${"%.2f".format(it)} fps" },
                        vf?.bitrate?.takeIf { it > 0 }
                            ?.let { "视频轨道码率 ${it / 1000} kbps" },
                        af?.bitrate?.takeIf { it > 0 }
                            ?.let { "音频轨道码率 ${it / 1000} kbps" },
                        "缓冲健康 ${(vodBufferedMs - vodPositionMs).coerceAtLeast(0L) / 1000}s 预加载",
                        "带宽估计 ${playerAdapter.networkBitrateBps() / 1000} kbps",
                        "丢帧 ${playerAdapter.droppedFramesTotal}",
                        af?.let {
                            "音频 " + (it.codecs ?: it.sampleMimeType ?: "") +
                                " ${it.channelCount} 声道"
                        },
                        "缓冲 ${vodBufferedMs / 1000}s / ${vodDurationMs / 1000}s"
                    ).joinToString("\n"),
                    color = TvTextPrimary,
                    modifier = Modifier.align(Alignment.TopStart)
                        .padding(28.dp)
                        .background(
                            Color(0x99000000),
                            RoundedCornerShape(10.dp)
                        )
                        .padding(12.dp)
                )
            }
            // 点播菜单：选集/字幕/音轨/倍速/音量，真实数据接线。
            val menu = vodMenu
            if (menu != null) {
                Box(
                    modifier = Modifier.align(
                        if (menu == "subtitle" || menu == "audio" || menu == "settings" || menu == "quality") {
                            Alignment.BottomCenter
                        } else Alignment.CenterEnd
                    )
                        .padding(
                            end = if (menu == "subtitle" || menu == "audio" || menu == "settings" || menu == "quality") 0.dp else 36.dp,
                            bottom = if (menu == "settings") 0.dp else if (menu == "subtitle" || menu == "audio" || menu == "quality") 36.dp else 0.dp
                        )
                        .then(
                            if (menu == "settings") {
                                Modifier.fillMaxWidth().background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            Color.Black.copy(alpha = 0.55f),
                                            Color.Black.copy(alpha = 0.88f)
                                        )
                                    )
                                )
                            } else {
                                Modifier.width(
                                    if (menu == "subtitle" || menu == "audio" || menu == "quality") 920.dp else 380.dp
                                ).tvGlassSurface(
                                    LocalTvGlassSpec.current, 18,
                                    TvBgElevated.copy(alpha = 0.97f)
                                )
                            }
                        )
                ) {
                    Column(
                        modifier = Modifier
                            .padding(
                                horizontal = if (menu == "settings") 48.dp else 20.dp,
                                vertical = if (menu == "settings") 28.dp else 20.dp
                            )
                            .heightIn(max = 460.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement =
                            Arrangement.spacedBy(10.dp)
                    ) {
                        if (menu != "settings") Text(
                            when (menu) {
                                "episodes" -> "选集"
                                "subtitle" -> "字幕"
                                "audio" -> "音轨"
                                "speed" -> "倍速"
                                "settings" -> "播放设置"
                                "quality" -> "清晰度"
                                else -> "音量"
                            },
                            color = TvTextPrimary,
                            style = MaterialTheme
                                .typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        when (menu) {
                            "episodes" -> {
                                // 播放内选集紧凑格：集号小格，当前集青底。
                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(8),
                                    horizontalArrangement =
                                        Arrangement.spacedBy(8.dp),
                                    verticalArrangement =
                                        Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.heightIn(max = 320.dp)
                                ) {
                                    gridItemsIndexed(item.episodes) { idx, (t, u) ->
                                        TvFocusChip(
                                            label = tvEpisodeShortLabel(t, idx),
                                            selected = u == directPlaybackUrl,
                                            modifier = if (idx == episodeIndex ||
                                                (episodeIndex < 0 && idx == 0)
                                            ) {
                                                Modifier.focusRequester(
                                                    menuFirstFocus
                                                )
                                            } else Modifier,
                                            onClick = { playEpisodeAt(idx) }
                                        )
                                    }
                                }
                            }
                            "subtitle", "audio" -> {
                                val type = if (menu == "subtitle") {
                                    C.TRACK_TYPE_TEXT
                                } else C.TRACK_TYPE_AUDIO
                                val opts = vodTrackOptions
                                    .filter { it.type == type }
                                if (menu == "subtitle") {
                                    TvFocusChip(
                                        label = "关闭字幕",
                                        selected = opts.none {
                                            it.selected
                                        },
                                        modifier = Modifier
                                            .focusRequester(
                                                menuFirstFocus
                                            ),
                                        onClick = {
                                            applyTrackSelection(
                                                playerAdapter, type, null
                                            )
                                            playerAdapter.setSessionSubtitleDisabled(true)
                                            vodMenu = null
                                            touchChrome()
                                        }
                                    )
                                }
                                if (opts.isEmpty()) {
                                    Text(
                                        if (menu == "subtitle") {
                                            "当前影片无字幕轨"
                                        } else "当前影片无可选音轨",
                                        color = TvTextSecondary,
                                        style = MaterialTheme
                                            .typography.bodyLarge
                                    )
                                }
                                opts.forEachIndexed { idx, opt ->
                                    TvFocusChip(
                                        label = (if (opt.selected) "✓ " else "") + opt.label,
                                        selected = opt.selected,
                                        modifier = if (idx == 0 &&
                                            menu == "audio"
                                        ) {
                                            Modifier.focusRequester(
                                                menuFirstFocus
                                            )
                                        } else Modifier,
                                        onClick = {
                                            applyTrackSelection(
                                                playerAdapter,
                                                type, opt
                                            )
                                            if (type == C.TRACK_TYPE_TEXT) {
                                                playerAdapter.setSessionSubtitleDisabled(false)
                                            }
                                            vodMenu = null
                                            touchChrome()
                                        }
                                    )
                                }
                            }
                            "quality" -> {
                                TvFocusChip(
                                    label = (if (vodVideoTrackOptions.none { it.selected }) "✓ " else "") + "自动（按网络自适应）",
                                    selected = vodVideoTrackOptions.none { it.selected },
                                    modifier = Modifier.focusRequester(menuFirstFocus)
                                        .then(realFocusTracker("vodMenuFirst")),
                                    onClick = {
                                        applyTrackSelection(playerAdapter, C.TRACK_TYPE_VIDEO, null)
                                        vodMenu = null; touchChrome()
                                    }
                                )
                                vodVideoTrackOptions.forEach { opt ->
                                    TvFocusChip(
                                        label = (if (opt.selected) "✓ " else "") + opt.label,
                                        selected = opt.selected,
                                        onClick = {
                                            applyTrackSelection(playerAdapter, C.TRACK_TYPE_VIDEO, opt)
                                            vodMenu = null; touchChrome()
                                        }
                                    )
                                }
                            }
                            "speed" -> listOf(
                                0.5f, 0.75f, 1.0f, 1.25f,
                                1.5f, 2.0f
                            ).forEachIndexed { idx, speed ->
                                TvFocusChip(
                                    label = trimSpeed(speed) + "×",
                                    selected = kotlin.math.abs(
                                        vodSpeed - speed
                                    ) < 0.01f,
                                    modifier = if (idx == 0) {
                                        Modifier.focusRequester(
                                            menuFirstFocus
                                        )
                                    } else Modifier,
                                    onClick = {
                                        runCatching {
                                            playerAdapter
                                                .getOrCreatePlayer()
                                                .setPlaybackSpeed(speed)
                                        }
                                        vodSpeed = speed
                                        defaultPlaybackSpeed = speed
                                        prefs.edit().putFloat(
                                            "pref_default_speed", speed
                                        ).apply()
                                        vodMenu = null
                                        touchChrome()
                                    }
                                )
                            }
                            "settings" -> {
                                // 底部渐变层：左标签 + 行内 chips 直接选，
                                // 清晰度/字幕/音轨/倍速不再跳子菜单。
                                TvVodSettingRow("清晰度") {
                                    Row(
                                        horizontalArrangement =
                                            Arrangement.spacedBy(8.dp)
                                    ) {
                                        TvFocusChip(
                                            label = "自动",
                                            selected = vodVideoTrackOptions
                                                .none { it.selected },
                                            modifier = Modifier
                                                .focusRequester(
                                                    menuFirstFocus
                                                ),
                                            onClick = {
                                                applyTrackSelection(
                                                    playerAdapter,
                                                    C.TRACK_TYPE_VIDEO, null
                                                )
                                                touchChrome()
                                            }
                                        )
                                        vodVideoTrackOptions.forEach { opt ->
                                            TvFocusChip(
                                                label = opt.label,
                                                selected = opt.selected,
                                                onClick = {
                                                    applyTrackSelection(
                                                        playerAdapter,
                                                        C.TRACK_TYPE_VIDEO,
                                                        opt
                                                    )
                                                    touchChrome()
                                                }
                                            )
                                        }
                                        if (vodVideoTrackOptions.size <= 1) {
                                            Text(
                                                "当前源仅单版本",
                                                color = TvTextSecondary,
                                                style = MaterialTheme
                                                    .typography.bodyMedium,
                                                modifier = Modifier
                                                    .align(
                                                        Alignment
                                                            .CenterVertically
                                                    )
                                            )
                                        }
                                    }
                                }
                                TvVodSettingRow("字幕") {
                                    Row(
                                        horizontalArrangement =
                                            Arrangement.spacedBy(8.dp)
                                    ) {
                                        val opts = vodTrackOptions.filter {
                                            it.type == C.TRACK_TYPE_TEXT
                                        }
                                        TvFocusChip(
                                            label = "关闭",
                                            selected = opts.none {
                                                it.selected
                                            },
                                            onClick = {
                                                applyTrackSelection(
                                                    playerAdapter,
                                                    C.TRACK_TYPE_TEXT, null
                                                )
                                                playerAdapter
                                                    .setSessionSubtitleDisabled(
                                                        true
                                                    )
                                                touchChrome()
                                            }
                                        )
                                        opts.forEach { opt ->
                                            TvFocusChip(
                                                label = opt.label,
                                                selected = opt.selected,
                                                onClick = {
                                                    applyTrackSelection(
                                                        playerAdapter,
                                                        C.TRACK_TYPE_TEXT, opt
                                                    )
                                                    playerAdapter
                                                        .setSessionSubtitleDisabled(
                                                            false
                                                        )
                                                    touchChrome()
                                                }
                                            )
                                        }
                                        if (opts.isEmpty()) {
                                            Text(
                                                "无字幕轨",
                                                color = TvTextSecondary,
                                                style = MaterialTheme
                                                    .typography.bodyMedium,
                                                modifier = Modifier
                                                    .align(
                                                        Alignment
                                                            .CenterVertically
                                                    )
                                            )
                                        }
                                    }
                                }
                                TvVodSettingRow("音轨") {
                                    Row(
                                        horizontalArrangement =
                                            Arrangement.spacedBy(8.dp)
                                    ) {
                                        val opts = vodTrackOptions.filter {
                                            it.type == C.TRACK_TYPE_AUDIO
                                        }
                                        opts.forEach { opt ->
                                            TvFocusChip(
                                                label = opt.label,
                                                selected = opt.selected,
                                                onClick = {
                                                    applyTrackSelection(
                                                        playerAdapter,
                                                        C.TRACK_TYPE_AUDIO, opt
                                                    )
                                                    touchChrome()
                                                }
                                            )
                                        }
                                        if (opts.isEmpty()) {
                                            Text(
                                                "无可选音轨",
                                                color = TvTextSecondary,
                                                style = MaterialTheme
                                                    .typography.bodyMedium,
                                                modifier = Modifier
                                                    .align(
                                                        Alignment
                                                            .CenterVertically
                                                    )
                                            )
                                        }
                                    }
                                }
                                TvVodSettingRow("倍速") {
                                    Row(
                                        horizontalArrangement =
                                            Arrangement.spacedBy(8.dp)
                                    ) {
                                        listOf(
                                            0.5f, 0.75f, 1.0f, 1.25f,
                                            1.5f, 2.0f
                                        ).forEach { speed ->
                                            TvFocusChip(
                                                label = trimSpeed(speed) + "×",
                                                selected = kotlin.math.abs(
                                                    vodSpeed - speed
                                                ) < 0.01f,
                                                onClick = {
                                                    runCatching {
                                                        playerAdapter
                                                            .getOrCreatePlayer()
                                                            .setPlaybackSpeed(
                                                                speed
                                                            )
                                                    }
                                                    vodSpeed = speed
                                                    defaultPlaybackSpeed =
                                                        speed
                                                    prefs.edit().putFloat(
                                                        "pref_default_speed",
                                                        speed
                                                    ).apply()
                                                    touchChrome()
                                                }
                                            )
                                        }
                                    }
                                }
                                TvVodSettingRow("更多") {
                                    Row(
                                        horizontalArrangement =
                                            Arrangement.spacedBy(8.dp)
                                    ) {
                                        if (item.episodes.size > 1) {
                                            TvFocusChip(
                                                label = "选集",
                                                selected = false,
                                                onClick = {
                                                    vodMenu = "episodes"
                                                }
                                            )
                                        }
                                        TvFocusChip(
                                            label = listOf(
                                                "画面·适应", "画面·铺满",
                                                "画面·拉伸"
                                            )[vodResizeIndex],
                                            selected = false,
                                            onClick = {
                                                vodResizeIndex =
                                                    (vodResizeIndex + 1) % 3
                                                touchChrome()
                                            }
                                        )
                                        TvFocusChip(
                                            label = "音量",
                                            selected = false,
                                            onClick = {
                                                vodMenu = "volume"
                                            }
                                        )
                                        TvFocusChip(
                                            label = "跳过片头片尾 " +
                                                if (autoSkipIntroOutro) "开"
                                                else "关",
                                            selected = autoSkipIntroOutro,
                                            onClick = {
                                                autoSkipIntroOutro =
                                                    !autoSkipIntroOutro
                                                prefs.edit().putBoolean(
                                                    "pref_auto_skip_intro_outro",
                                                    autoSkipIntroOutro
                                                ).apply()
                                                playerAdapter
                                                    .applyPlaybackPreferences(
                                                        defaultPlaybackSpeed,
                                                        adapterResolutionCap(),
                                                        autoSkipIntroOutro,
                                                        hdrPassthrough
                                                    )
                                                touchChrome()
                                            }
                                        )
                                        TvFocusChip(
                                            label = "循环播放 " +
                                                if (vodLoopEnabled) "开"
                                                else "关",
                                            selected = vodLoopEnabled,
                                            onClick = {
                                                vodLoopEnabled =
                                                    !vodLoopEnabled
                                                runCatching {
                                                    playerAdapter
                                                        .getOrCreatePlayer()
                                                        .repeatMode =
                                                        if (vodLoopEnabled) {
                                                            androidx.media3.common.Player.REPEAT_MODE_ONE
                                                        } else {
                                                            androidx.media3.common.Player.REPEAT_MODE_OFF
                                                        }
                                                }
                                                touchChrome()
                                            }
                                        )
                                        TvFocusChip(
                                            label = "睡眠计时 " +
                                                if (vodSleepMinutes == 0) "关"
                                                else "$vodSleepMinutes 分钟",
                                            selected = vodSleepMinutes > 0,
                                            onClick = {
                                                vodSleepMinutes =
                                                    when (vodSleepMinutes) {
                                                        0 -> 15; 15 -> 30
                                                        30 -> 60; else -> 0
                                                    }
                                                touchChrome()
                                            }
                                        )
                                        TvFocusChip(
                                            label = "统计资料 " +
                                                if (vodShowStats) "开"
                                                else "关",
                                            selected = vodShowStats,
                                            onClick = {
                                                vodShowStats = !vodShowStats
                                                touchChrome()
                                            }
                                        )
                                    }
                                }
                            }
                            else -> {
                                val am = context.getSystemService(
                                    Context.AUDIO_SERVICE
                                ) as AudioManager
                                TvFocusChip(
                                    label = "音量 +",
                                    selected = false,
                                    modifier = Modifier
                                        .focusRequester(
                                            menuFirstFocus
                                        ),
                                    onClick = {
                                        am.adjustStreamVolume(
                                            AudioManager.STREAM_MUSIC,
                                            AudioManager.ADJUST_RAISE,
                                            AudioManager.FLAG_SHOW_UI
                                        )
                                        touchChrome()
                                    }
                                )
                                TvFocusChip(
                                    label = "音量 −",
                                    selected = false,
                                    onClick = {
                                        am.adjustStreamVolume(
                                            AudioManager.STREAM_MUSIC,
                                            AudioManager.ADJUST_LOWER,
                                            AudioManager.FLAG_SHOW_UI
                                        )
                                        touchChrome()
                                    }
                                )
                                TvFocusChip(
                                    label = "静音/取消静音",
                                    selected = false,
                                    onClick = {
                                        am.adjustStreamVolume(
                                            AudioManager.STREAM_MUSIC,
                                            AudioManager
                                                .ADJUST_TOGGLE_MUTE,
                                            AudioManager.FLAG_SHOW_UI
                                        )
                                        touchChrome()
                                    }
                                )
                            }
                        }
                        TvFocusChip(
                            label = "关闭",
                            selected = false,
                            onClick = {
                                vodMenu = null
                                touchChrome()
                            }
                        )
                    }
                }
            }
        }
    }

    // 直播沉浸/选台层（原 5924-6031 行）
    val liveFullscreenContent: @Composable BoxScope.() -> Unit = {
        // ---------- 直播沉浸/选台层 ----------
        if (chromeVisible && activeChannel != null) {
            val (nowTitle, nextTitle, epgProg) =
                epgNowNext(activeChannel)
            Column(
                modifier = Modifier.align(Alignment.TopStart)
                    .padding(36.dp)
            ) {
                Text(
                    "${currentChannelIndex + 1}  ${activeChannel.name}",
                    color = TvTextPrimary,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                if (nowTitle.isNotBlank()) {
                    Text(
                        "正在播：$nowTitle",
                        color = TvTextPrimary,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (nextTitle.isNotBlank()) {
                    Text(
                        "下一档：$nextTitle",
                        color = TvTextSecondary,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (epgProg != null) {
                    Box(
                        modifier = Modifier.width(320.dp)
                            .padding(top = 8.dp).height(4.dp)
                            .clip(CircleShape)
                            .background(
                                Color.White.copy(alpha = 0.22f)
                            )
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(epgProg)
                                .fillMaxHeight()
                                .background(TvAccentCyan)
                        )
                    }
                }
                statusNotice?.let {
                    Text(
                        sanitizeNotice(it),
                        color = TvAccentCyan,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
        // 直播统计浮层（控制层「统计」开关，真实播放器数据，
        // 与点播统计同口径；控制层收起时一并隐藏）。
        if (liveShowStats && liveControlsVisible &&
            activeChannel != null
        ) {
            val exoStats = runCatching {
                playerAdapter.getOrCreatePlayer()
            }.getOrNull()
            val vf = exoStats?.videoFormat
            val af = exoStats?.audioFormat
            val statRoutes = routesFor(activeChannel)
            val statRouteIndex = statRoutes.indexOfFirst {
                it.url == activeStreamUrl
            }
            Text(
                listOfNotNull(
                    vf?.let {
                        "视频 ${it.width}×${it.height} " +
                            (it.codecs ?: it.sampleMimeType ?: "")
                    },
                    vf?.frameRate?.takeIf { it > 0 }
                        ?.let { "帧率 ${"%.2f".format(it)} fps" },
                    vf?.bitrate?.takeIf { it > 0 }
                        ?.let { "视频轨道码率 ${it / 1000} kbps" },
                    af?.bitrate?.takeIf { it > 0 }
                        ?.let { "音频轨道码率 ${it / 1000} kbps" },
                    "缓冲健康 ${(liveBufferedMs - livePositionMs).coerceAtLeast(0L) / 1000}s 预加载",
                    "带宽估计 ${playerAdapter.networkBitrateBps() / 1000} kbps",
                    "丢帧 ${playerAdapter.droppedFramesTotal}",
                    af?.let {
                        "音频 " + (it.codecs ?: it.sampleMimeType ?: "") +
                            " ${it.channelCount} 声道"
                    },
                    if (statRouteIndex >= 0) {
                        "线路 ${statRouteIndex + 1}/${statRoutes.size}"
                    } else {
                        "线路共 ${statRoutes.size} 条"
                    },
                    // [TvPlaybackMemory] 本会话真实缓冲统计与线路健康，
                    // 无样本如实显示未测/无记录，不编造数字。
                    bufferStats.state.let { buf ->
                        val startup = if (buf.startupMs >= 0) {
                            "起播 ${buf.startupMs}ms"
                        } else {
                            "起播未测"
                        }
                        "$startup · 本会话卡顿 ${buf.rebufferCount} 次" +
                            " 共 ${buf.rebufferTotalMs / 1000}s"
                    },
                    activeStreamUrl?.let { url ->
                        val health = playbackMemory.lineHealth(url)
                        if (health != null && health.samples > 0) {
                            "线路健康 ${(playbackMemory.lineScore(url) * 100).toInt()}" +
                                "（成功 ${health.successCount}/失败 ${health.failCount}）"
                        } else {
                            "线路健康 无历史记录"
                        }
                    },
                    bufferStats.state.suggestedBufferMode(bufferModeText)
                        ?.let { "缓冲建议：卡顿较多，可在设置试「$it」档" },
                    "倍速 ${trimSpeed(liveSpeed)}×"
                ).joinToString("\n"),
                color = TvTextPrimary,
                modifier = Modifier.align(Alignment.TopEnd)
                    .padding(36.dp)
                    .background(
                        Color(0x99000000),
                        RoundedCornerShape(10.dp)
                    )
                    .padding(12.dp)
            )
        }
        // 底部整屏连续层：面板（字幕/音轨/倍速/线路）+ 控制行 +
        // 选台栏同列堆叠，无分割横条；OK 唤出控制行，返回先关
        // 面板、再收本层、再退全屏（见 registerBackHandler）。
        Column(
            modifier = Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 36.dp, vertical = 18.dp)
                .tvGlassSurface(
                    LocalTvGlassSpec.current, 22,
                    TvBgElevated.copy(alpha = 0.72f)
                )
                .padding(horizontal = 18.dp, vertical = 14.dp)
                // 焦点在本层内移动即重置闲置隐藏计时，遥控浏览
                // 控制行/面板/选台栏期间不被自动收起。
                .onFocusChanged {
                    if (it.hasFocus) touchChrome()
                },
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (liveControlsVisible && activeChannel != null) {
                val ch = activeChannel
                val menu = liveMenu
                if (menu != null) {
                    val trackType = if (menu == "subtitle") {
                        C.TRACK_TYPE_TEXT
                    } else C.TRACK_TYPE_AUDIO
                    val trackOpts = liveTrackOptions
                        .filter { it.type == trackType }
                    val menuRoutes = routesFor(ch)
                    // 面板首项可聚焦判定：无首项时焦点落「关闭」，
                    // 遥控焦点不消失（点播面板空音轨的已知缺口在此补齐）。
                    val panelHasFirstItem = when (menu) {
                        "subtitle", "speed", "clarity" -> true
                        "audio" -> trackOpts.isNotEmpty()
                        "line" -> menuRoutes.isNotEmpty()
                        else -> false
                    }
                    Box(
                        modifier = Modifier.fillMaxWidth()
                            .tvGlassSurface(
                                LocalTvGlassSpec.current, 18,
                                TvBgElevated.copy(alpha = 0.97f)
                            )
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp)
                                .heightIn(max = 320.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement =
                                Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                when (menu) {
                                    "subtitle" -> "字幕"
                                    "audio" -> "音轨"
                                    "speed" -> "倍速"
                                    "clarity" -> "清晰度"
                                    else -> "切换线路（共 ${menuRoutes.size} 条）" +
                                        if (routeSpeedTick < 0) "" else ""
                                },
                                color = TvTextPrimary,
                                style = MaterialTheme
                                    .typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            when (menu) {
                                "clarity" -> {
                                    TvFocusChip(
                                        label = (if (liveVideoTrackOptions
                                                .none { it.selected }
                                            ) "✓ " else "") +
                                            "自动（按网络自适应）",
                                        selected = liveVideoTrackOptions
                                            .none { it.selected },
                                        modifier = Modifier
                                            .focusRequester(liveMenuFirstFocus)
                                            .then(realFocusTracker("liveMenuFirst")),
                                        onClick = {
                                            applyTrackSelection(
                                                playerAdapter,
                                                C.TRACK_TYPE_VIDEO, null
                                            )
                                            liveMenu = null
                                            touchChrome()
                                        }
                                    )
                                    liveVideoTrackOptions.forEach { opt ->
                                        TvFocusChip(
                                            label = (if (opt.selected) "✓ "
                                                else "") + opt.label,
                                            selected = opt.selected,
                                            onClick = {
                                                applyTrackSelection(
                                                    playerAdapter,
                                                    C.TRACK_TYPE_VIDEO, opt
                                                )
                                                liveMenu = null
                                                touchChrome()
                                            }
                                        )
                                    }
                                    // 真实线路画质档：同频道多线路带
                                    // 画质标记时按档选线，无标记不编造。
                                    val lineHeights = menuRoutes
                                        .mapNotNull { r ->
                                            inferHeight(
                                                r.name, r.group, r.url
                                            )?.let { it to r }
                                        }
                                        .distinctBy { it.first }
                                        .sortedByDescending { it.first }
                                    if (liveVideoTrackOptions.size <= 1 &&
                                        lineHeights.size > 1
                                    ) {
                                        lineHeights.forEach { (h, route) ->
                                            TvFocusChip(
                                                label = "${h}P 线路",
                                                selected =
                                                    route.url == activeStreamUrl,
                                                onClick = {
                                                    manualRouteUrl = route.url
                                                    directPlaybackUrl = null
                                                    vodItem = null
                                                    playStreamDirect(
                                                        route.url, ch.name,
                                                        ch.group, ch.tvgId,
                                                        route.headers
                                                    )
                                                    liveMenu = null
                                                    touchChrome()
                                                }
                                            )
                                        }
                                    }
                                    if (liveVideoTrackOptions.size <= 1 &&
                                        lineHeights.size <= 1
                                    ) {
                                        Text(
                                            "当前源仅单版本，无额外清晰度可切",
                                            color = TvTextSecondary,
                                            style = MaterialTheme
                                                .typography.bodyLarge
                                        )
                                    }
                                }
                                "subtitle", "audio" -> {
                                    if (menu == "subtitle") {
                                        TvFocusChip(
                                            label = "关闭字幕",
                                            selected = trackOpts.none {
                                                it.selected
                                            },
                                            modifier = Modifier
                                                .focusRequester(
                                                    liveMenuFirstFocus
                                                ),
                                            onClick = {
                                                applyTrackSelection(
                                                    playerAdapter,
                                                    trackType, null
                                                )
                                                playerAdapter
                                                    .setSessionSubtitleDisabled(true)
                                                liveMenu = null
                                                touchChrome()
                                            }
                                        )
                                    }
                                    if (trackOpts.isEmpty()) {
                                        Text(
                                            if (menu == "subtitle") {
                                                "当前频道无字幕轨"
                                            } else {
                                                "当前频道无可选音轨"
                                            },
                                            color = TvTextSecondary,
                                            style = MaterialTheme
                                                .typography.bodyLarge
                                        )
                                    }
                                    trackOpts.forEachIndexed { idx, opt ->
                                        TvFocusChip(
                                            label = (if (opt.selected) {
                                                "✓ "
                                            } else "") + opt.label,
                                            selected = opt.selected,
                                            modifier = if (idx == 0 &&
                                                menu == "audio"
                                            ) {
                                                Modifier.focusRequester(
                                                    liveMenuFirstFocus
                                                ).then(realFocusTracker("liveMenuFirst"))
                                            } else Modifier,
                                            onClick = {
                                                applyTrackSelection(
                                                    playerAdapter,
                                                    trackType, opt
                                                )
                                                if (trackType ==
                                                    C.TRACK_TYPE_TEXT
                                                ) {
                                                    playerAdapter
                                                        .setSessionSubtitleDisabled(false)
                                                }
                                                liveMenu = null
                                                touchChrome()
                                            }
                                        )
                                    }
                                }
                                "speed" -> listOf(
                                    0.5f, 0.75f, 1.0f, 1.25f,
                                    1.5f, 2.0f
                                ).forEachIndexed { idx, speed ->
                                    TvFocusChip(
                                        label = trimSpeed(speed) + "×",
                                        selected = kotlin.math.abs(
                                            liveSpeed - speed
                                        ) < 0.01f,
                                        modifier = if (idx == 0) {
                                            Modifier.focusRequester(
                                                liveMenuFirstFocus
                                            ).then(realFocusTracker("liveMenuFirst"))
                                        } else Modifier,
                                        onClick = {
                                            runCatching {
                                                playerAdapter
                                                    .getOrCreatePlayer()
                                                    .setPlaybackSpeed(speed)
                                            }
                                            liveSpeed = speed
                                            defaultPlaybackSpeed = speed
                                            prefs.edit().putFloat(
                                                "pref_default_speed", speed
                                            ).apply()
                                            liveMenu = null
                                            touchChrome()
                                        }
                                    )
                                }
                                else -> menuRoutes
                                    .forEachIndexed { index, route ->
                                        val isCurrent =
                                            route.url == activeStreamUrl
                                        val isLocked =
                                            lockedRouteFor(ch)?.url ==
                                                route.url
                                        val speedLabel =
                                            TvRouteSpeedTester
                                                .cached(route.url)
                                                ?.label() ?: "未测速"
                                        TvFocusChip(
                                            label = lineLabel(index, route) +
                                                " · " + speedLabel +
                                                (if (isCurrent) {
                                                    " · 当前"
                                                } else "") +
                                                (if (isLocked) {
                                                    " · 已锁定"
                                                } else ""),
                                            selected = isCurrent,
                                            modifier = if (index == 0) {
                                                Modifier.focusRequester(
                                                    liveMenuFirstFocus
                                                ).then(realFocusTracker("liveMenuFirst"))
                                            } else Modifier,
                                            onClick = {
                                                if (!isCurrent) {
                                                    manualRouteUrl =
                                                        route.url
                                                    directPlaybackUrl = null
                                                    vodItem = null
                                                    playStreamDirect(
                                                        route.url, ch.name,
                                                        ch.group, ch.tvgId,
                                                        route.headers
                                                    )
                                                    statusNotice =
                                                        "已切换线路：${ch.name}"
                                                }
                                                liveMenu = null
                                                touchChrome()
                                            }
                                        )
                                    }
                            }
                            TvFocusChip(
                                label = "关闭",
                                selected = false,
                                modifier = if (!panelHasFirstItem) {
                                    Modifier.focusRequester(
                                        liveMenuFirstFocus
                                    ).then(realFocusTracker("liveMenuFirst"))
                                } else Modifier,
                                onClick = {
                                    liveMenu = null
                                    touchChrome()
                                }
                            )
                        }
                    }
                }
                // 控制行：每钮真接线（播放器/轨道面板/收藏/线路/
                // 统计/选台栏），焦点青框+放大与点播同组件。
                Box(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            // Focus moves refresh idle-hide timer.
                            .onFocusChanged {
                                if (it.hasFocus) touchChrome()
                            }
                            .padding(
                                horizontal = 14.dp, vertical = 10.dp
                            ),
                        horizontalArrangement =
                            Arrangement.spacedBy(
                                6.dp, Alignment.CenterHorizontally
                            ),
                        verticalAlignment =
                            Alignment.CenterVertically
                    ) {
                        TvPlayerButton(
                            label = if (livePlaying) "暂停" else "播放",
                            modifier = Modifier
                                .focusRequester(livePlayFocus)
                                .then(realFocusTracker("livePlay")),
                            primary = true
                        ) {
                            val exo = runCatching {
                                playerAdapter.getOrCreatePlayer()
                            }.getOrNull()
                            if (exo?.isPlaying == true) {
                                exo.pause()
                                livePlaying = false
                            } else {
                                exo?.play()
                                livePlaying = true
                            }
                            touchChrome()
                        }
                        TvPlayerButton(label = "清晰度") {
                            liveMenu = "clarity"
                            touchChrome()
                        }
                        if (liveTrackOptions.count {
                                it.type == C.TRACK_TYPE_TEXT
                            } > 1
                        ) {
                            TvPlayerButton(label = "字幕") {
                                liveMenu = "subtitle"
                                touchChrome()
                            }
                        }
                        if (liveTrackOptions.count {
                                it.type == C.TRACK_TYPE_AUDIO
                            } > 1
                        ) {
                            TvPlayerButton(label = "音轨") {
                                liveMenu = "audio"
                                touchChrome()
                            }
                        }
                        TvPlayerButton(
                            label = "线路·${routesFor(ch).size}"
                        ) {
                            liveMenu = "line"
                            touchChrome()
                        }
                        val isFavLive = favoriteIds.contains(ch.id)
                        TvPlayerButton(
                            label = if (isFavLive) "♥ 已收藏"
                                else "♡ 收藏"
                        ) {
                            if (isFavLive) {
                                favoriteIds.remove(ch.id)
                            } else {
                                favoriteIds.add(ch.id)
                            }
                            persistFavorites()
                            touchChrome()
                        }
                        TvPlayerButton(
                            label = "统计·" +
                                if (liveShowStats) "开" else "关"
                        ) {
                            liveShowStats = !liveShowStats
                            touchChrome()
                        }
                    }
                }
            }
            if (showOverlayBar) {
            TvLiveBottomBar(
                categories = categories,
                selectedCategory = selectedCategory,
                subOptions = tvSubOptions,
                selectedSubCategory = selectedSubCategory,
                channels = displayedChannels,
                currentIndex = currentChannelIndex,
                channelListState = channelListState,
                routeCounts = routeCounts,
                epgTextFor = { epgTextFor(it) },
                epgProgressFor = { epgProgressFor(it) },
                cardFocusRequesters = channelCardFocusRequesters,
                onCategory = { cat ->
                    selectedCategory = cat
                    selectedSubCategory = ""
                    currentChannelIndex = 0
                    touchChrome()
                },
                onSubCategory = { sub ->
                    selectedSubCategory =
                        if (selectedSubCategory == sub) "" else sub
                    currentChannelIndex = 0
                    touchChrome()
                },
                onCardFocused = { idx, ch ->
                    focusedChannelIndex = idx
                    lastFocusedChannelId = ch.id
                    lastFocusedFilmId = null
                    touchChrome()
                },
                onCardClick = { idx, ch ->
                    directPlaybackUrl = null
                    vodItem = null
                    manualRouteUrl = null
                    currentChannelIndex = idx
                    val route = bestRouteFor(ch)
                    playStreamDirect(
                        route.url, ch.name, ch.group,
                        ch.tvgId, route.headers
                    )
                    liveMenu = null
                    liveControlsVisible = false
                    showOverlayBar = false
                    chromeVisible = false
                    touchChrome()
                },
                onCardLongClick = { _, _ -> }, // 长按统一收口 Activity 650ms 通道，防双触发
                onCardRealFocus = { id, has ->
                    if (has) mainRealFocusedKey = "ch:$id"
                    else if (mainRealFocusedKey == "ch:$id") {
                        mainRealFocusedKey = null
                    }
                }
            )
            }
        }
    }

    // 搜索页（原 6033-6581 行）
    val searchContent: @Composable BoxScope.() -> Unit = {
        // ---------- 搜索页 ----------
        // 几万条时筛选/选项/排序全部 remember，避免每次重组全量重算；
        // 正则只编译一次（原 splitMeta 每条目新建 Regex）。
        val metaSplitRegex = remember { Regex("[,，/、|]") }
        val searchYearRegex = remember { Regex("(19|20)\\d{2}") }
        val visibleLibrary = remember(
            System.identityHashCode(libraryItemsCache),
            libraryItemsCache.size, securitySessionUnlocked
        ) {
            libraryItemsCache.filter {
                securitySessionUnlocked || !tvIsProtectedItem(context, it)
            }
        }
        fun splitMeta(raw: String): List<String> = raw
            .split(metaSplitRegex).map { it.trim() }
            .filter { it.isNotBlank() && it != "未知" }
        fun metaOptions(
            pick: (TvMediaItem) -> String
        ): List<String> {
            val values = visibleLibrary
                .flatMap { splitMeta(pick(it)) }
                .distinct().sorted()
            // 空 category/genre/region 归「全部」，不生成「未知」筛选维度。
            return listOf("全部") + values
        }
        fun matchesSearchCategory(
            item: TvMediaItem, cat: String
        ): Boolean {
            if (cat == "全部") return true
            val c = item.category
            return when (cat) {
                "电视剧" -> c.contains("电视剧") ||
                    c.contains("剧集") || c.contains("电视")
                "电影" -> c.contains("电影")
                "动漫" -> c.contains("动漫") ||
                    c.contains("动画")
                "综艺" -> c.contains("综艺")
                "演唱会" -> c.contains("演唱会") ||
                    c.contains("音乐")
                "纪录片" -> c.contains("纪录")
                else -> c.contains(cat)
            }
        }
        val categoryOptions = remember(System.identityHashCode(visibleLibrary), visibleLibrary.size) {
            listOf("全部") + listOf(
                "电视剧", "电影", "动漫", "综艺", "演唱会", "纪录片"
            ).filter { cat ->
                visibleLibrary.any {
                    matchesSearchCategory(it, cat)
                }
            }
        }
        val genreOptions = remember(System.identityHashCode(visibleLibrary), visibleLibrary.size) {
            metaOptions { it.genre }
        }
        val regionOptions = remember(System.identityHashCode(visibleLibrary), visibleLibrary.size) {
            metaOptions { it.region }
        }
        val yearOptions = remember(System.identityHashCode(visibleLibrary), visibleLibrary.size) {
            listOf("全部") + visibleLibrary
                .mapNotNull {
                    searchYearRegex.find(it.year)?.value
                }.distinct().sortedDescending()
        }
        val query = searchQuery.trim()
        val filmResults = remember(
            System.identityHashCode(visibleLibrary), visibleLibrary.size,
            searchCategory, searchGenre,
            searchRegion, searchYear, query, searchSort
        ) {
        val filmMatched = visibleLibrary.filter { item ->
            matchesSearchCategory(item, searchCategory) &&
                (searchGenre == "全部" ||
                    splitMeta(item.genre).contains(searchGenre)) &&
                (searchRegion == "全部" ||
                    splitMeta(item.region).contains(searchRegion)) &&
                (searchYear == "全部" ||
                    item.year.contains(searchYear)) &&
                (query.isEmpty() ||
                    TvPinyin.matches(item.title, query) ||
                    TvPinyin.matches(item.category, query) ||
                    item.genre.contains(query, true) ||
                    item.region.contains(query, true) ||
                    item.year.contains(query, true))
        }
        when (searchSort) {
            "影片评分" -> filmMatched.sortedWith(
                compareByDescending<TvMediaItem> {
                    it.rating.toDoubleOrNull()
                        ?: Double.NEGATIVE_INFINITY
                }.thenByDescending { it.updatedAt }
            )
            "最新上映" -> filmMatched.sortedWith(
                compareByDescending<TvMediaItem> {
                    searchYearRegex.find(it.year)
                        ?.value?.toIntOrNull() ?: -1
                }.thenByDescending { it.updatedAt }
            )
            else -> filmMatched.sortedByDescending { it.updatedAt }
        }.distinctBy { it.id }
        }
        data class FilterRowSpec(
            val label: String,
            val options: List<String>,
            val selected: String,
            val onSelect: (String) -> Unit
        )
        val filterRows = mutableListOf(
            FilterRowSpec(
                "分类", categoryOptions, searchCategory
            ) { searchCategory = it },
            FilterRowSpec(
                "排序",
                listOf("最新更新", "最新上映", "影片评分"),
                searchSort
            ) { searchSort = it }
        )
        if (genreOptions.size > 1) filterRows.add(
            FilterRowSpec("类型", genreOptions, searchGenre) {
                searchGenre = it
            }
        )
        if (regionOptions.size > 1) filterRows.add(
            FilterRowSpec("地区", regionOptions, searchRegion) {
                searchRegion = it
            }
        )
        if (yearOptions.size > 1) filterRows.add(
            FilterRowSpec("年份", yearOptions, searchYear) {
                searchYear = it
            }
        )
        Column(
            modifier = Modifier.fillMaxSize()
                .padding(
                    start = 48.dp, end = 48.dp,
                    top = 24.dp, bottom = 88.dp
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TvMainTopBar(
                logoStyle = logoStyle,
                activeTab = activeTab,
                liveFocusRequester = liveFocusRequester,
                activeTabFocusRequester = searchTabFocus,
                liveFocusTracker = realFocusTracker("liveTab"),
                onTab = { tab ->
                    if (tab == TvTopTab.LIBRARY) {
                        showMediaLibrary = true
                    } else activeTab = tab
                }
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.onPreviewKeyEvent { ev ->
                    when {
                        ev.type == KeyEventType.KeyDown &&
                            ev.key == Key.Search -> {
                            runCatching {
                                searchInputFocus.requestFocus()
                            }
                            true
                        }
                        // 长按下键跳海报区（重复按键判定）。
                        ev.type == KeyEventType.KeyDown &&
                            ev.key == Key.DirectionDown &&
                            ev.nativeKeyEvent.repeatCount >= 2 -> {
                            runCatching {
                                searchPosterFocus.requestFocus()
                            }
                            true
                        }
                        else -> false
                    }
                }
            ) {
                filterRows.forEachIndexed { rowIdx, row ->
                    Row(
                        verticalAlignment =
                            Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            row.label,
                            color = TvTextSecondary,
                            style = MaterialTheme
                                .typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.width(52.dp)
                        )
                        LazyRow(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement =
                                Arrangement.spacedBy(10.dp)
                        ) {
                            items(row.options) { opt ->
                                val chipFocus =
                                    filmCardFocusRequesters
                                        .getOrPut(
                                            "search:${row.label}:$opt"
                                        ) { FocusRequester() }
                                TvFocusChip(
                                    label = opt,
                                    selected =
                                        row.selected == opt,
                                    modifier = when {
                                        rowIdx == 0 &&
                                            opt == row.options
                                                .first() ->
                                            Modifier.focusRequester(
                                                searchFirstFilterFocus
                                            ).then(
                                                realFocusTracker(
                                                    "searchFirst"
                                                )
                                            )
                                        rowIdx ==
                                            filterRows.lastIndex &&
                                            opt == row.options
                                                .first() ->
                                            Modifier.focusRequester(
                                                searchLastFilterFocus
                                            )
                                        else -> Modifier
                                            .focusRequester(
                                                chipFocus
                                            )
                                    },
                                    onFocused = {
                                        lastSearchReturnFocus =
                                            when {
                                                rowIdx == 0 &&
                                                    opt == row
                                                        .options
                                                        .first() ->
                                                    searchFirstFilterFocus
                                                rowIdx ==
                                                    filterRows
                                                        .lastIndex &&
                                                    opt == row
                                                        .options
                                                        .first() ->
                                                    searchLastFilterFocus
                                                else -> chipFocus
                                            }
                                    },
                                    onPreviewKey = { ev ->
                                        if (rowIdx == 0 &&
                                            ev.type ==
                                            KeyEventType.KeyDown &&
                                            ev.key ==
                                            Key.DirectionUp
                                        ) {
                                            // Up leaves the filter
                                            // stack to the top nav.
                                            // Was: bottom search
                                            // input, whose Up returns
                                            // here — top nav was
                                            // unreachable by D-pad.
                                            runCatching {
                                                searchTabFocus
                                                    .requestFocus()
                                            }
                                            true
                                        } else false
                                    },
                                    onClick = {
                                        row.onSelect(opt)
                                    }
                                )
                            }
                        }
                    }
                }
            }
            if (query.isNotEmpty() &&
                displayedChannels.isNotEmpty()
            ) {
                Text(
                    "直播频道（${displayedChannels.size}）",
                    color = TvTextPrimary,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                LazyRow(
                    horizontalArrangement =
                        Arrangement.spacedBy(14.dp)
                ) {
                    itemsIndexed(
                        displayedChannels,
                        key = { _, ch -> ch.id }
                    ) { idx, ch ->
                        TvChannelPosterCard(
                            channel = ch,
                            selected = false,
                            routeCount = routesFor(ch).size,
                            epgText = epgTextFor(ch),
                            epgProgress = epgProgressFor(ch),
                            modifier = Modifier.focusRequester(
                                channelCardFocusRequesters
                                    .getOrPut(ch.id) {
                                        FocusRequester()
                                    }
                            ).then(realFocusTracker("ch:" + ch.id)),
                            onFocused = {
                                lastFocusedChannelId = ch.id
                                lastSearchReturnFocus =
                                    channelCardFocusRequesters[ch.id]
                            },
                            onClick = {
                                directPlaybackUrl = null
                                vodItem = null
                                manualRouteUrl = null
                                selectedCategory = "全部"
                                selectedSubCategory = ""
                                activeTab = TvTopTab.LIVE
                                currentChannelIndex =
                                    liveIndexOf(ch)
                                val route = bestRouteFor(ch)
                                playStreamDirect(
                                    route.url, ch.name,
                                    ch.group, ch.tvgId,
                                    route.headers
                                )
                                isFullscreenPreview = true
                                showOverlayBar = false
                                chromeVisible = false
                                touchChrome()
                            },
                            onLongClick = {} // 长按统一收口 Activity 650ms 通道，防双触发
                        )
                    }
                }
            }
            when {
                libraryScanning && libraryItemsCache.isEmpty() ->
                    Text(
                        "正在扫描挂载影片…",
                        color = TvTextSecondary,
                        style = MaterialTheme.typography.bodyLarge
                    )
                filmResults.isEmpty() -> Column(
                    verticalArrangement =
                        Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        if (visibleLibrary.isEmpty()) {
                            "尚未挂载影视库，添加挂载后可按真实元数据筛选搜索"
                        } else "没有符合筛选的影片",
                        color = TvTextSecondary,
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Row(
                        horizontalArrangement =
                            Arrangement.spacedBy(12.dp)
                    ) {
                        if (visibleLibrary.isEmpty()) {
                            TvFocusChip(
                                label = "去影视库添加挂载",
                                selected = true,
                                onClick = {
                                    mountManagerRequested = true
                                    showMediaLibrary = true
                                }
                            )
                        } else {
                            TvFocusChip(
                                label = "清除筛选",
                                selected = true,
                                onClick = {
                                    searchCategory = "全部"
                                    searchGenre = "全部"
                                    searchRegion = "全部"
                                    searchYear = "全部"
                                    searchQuery = ""
                                }
                            )
                        }
                    }
                }
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(6),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement =
                        Arrangement.spacedBy(16.dp),
                    verticalArrangement =
                        Arrangement.spacedBy(16.dp),
                    contentPadding = PaddingValues(bottom = 8.dp)
                ) {
                    gridItemsIndexed(
                        filmResults, key = { _, it -> it.id }
                    ) { idx, item ->
                        val cardFocus = if (idx == 0) {
                            searchPosterFocus
                        } else filmCardFocusRequesters
                            .getOrPut(item.id) { FocusRequester() }
                        TvMainPosterCard(
                            item = item,
                            posterConfig = tvPosterConfigFor(context, item),
                            isFavorite = filmFavorites
                                .any { it.id == item.id },
                            modifier = Modifier
                                .focusRequester(cardFocus)
                                .then(realFocusTracker("film:" + item.id))
                                .onPreviewKeyEvent { ev ->
                                    if (idx < 6 &&
                                        ev.type ==
                                        KeyEventType.KeyDown &&
                                        ev.key ==
                                        Key.DirectionUp
                                    ) {
                                        runCatching {
                                            searchLastFilterFocus
                                                .requestFocus()
                                        }
                                        true
                                    } else false
                                },
                            onFocused = {
                                lastFocusedFilmId = item.id
                                lastSearchReturnFocus = cardFocus
                            },
                            onClick = {
                                libraryDetailItem = item
                            },
                            onLongClick = {} // 长按统一收口 Activity 650ms 通道，防双重切换抵消
                        )
                    }
                }
            }
        }
        // 底部居中悬浮搜索框：全屏只出现一次，点开内置键盘。
        Box(
            modifier = Modifier.align(Alignment.BottomCenter)
                .padding(bottom = 16.dp)
        ) {
            var inputFocused by remember {
                mutableStateOf(false)
            }
            Box(
                modifier = Modifier.width(560.dp).height(52.dp)
                    .tvGlassSurface(
                        LocalTvGlassSpec.current, 28,
                        TvBgElevated.copy(alpha = 0.96f)
                    )
                    .border(
                        width = if (inputFocused) 1.5.dp
                            else 0.dp,
                        color = if (inputFocused) TvAccentCyan
                            else Color.Transparent,
                        shape = RoundedCornerShape(28.dp)
                    )
                    .focusRequester(searchInputFocus)
                    .onFocusChanged {
                        inputFocused = it.isFocused
                        searchInputFocused = it.isFocused
                    }
                    .onPreviewKeyEvent { ev ->
                        when {
                            ev.type == KeyEventType.KeyUp &&
                                (ev.key == Key.Escape) -> {
                                val target =
                                    lastSearchReturnFocus
                                        ?: searchFirstFilterFocus
                                runCatching {
                                    target.requestFocus()
                                }
                                true
                            }
                            ev.type == KeyEventType.KeyDown &&
                                ev.key == Key.DirectionUp -> {
                                val target =
                                    lastSearchReturnFocus
                                        ?: searchFirstFilterFocus
                                runCatching {
                                    target.requestFocus()
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    .clickable { searchKeyboardOpen = true }
                    .padding(horizontal = 22.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Text(
                    if (searchQuery.isBlank()) {
                        "搜索频道与影片（点按输入）"
                    } else searchQuery,
                    color = if (searchQuery.isBlank()) {
                        TvTextSecondary
                    } else TvTextPrimary,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (searchKeyboardOpen) {
            TvKeyboardOverlay(
                initialValue = searchQuery,
                label = "搜索频道与影片",
                kind = TvKeyboardKind.TEXT,
                crossScreenEnabled = true,
                onConfirm = { text ->
                    searchQuery = text
                    currentChannelIndex = 0
                    val q = text.trim()
                    if (q.isNotBlank()) {
                        searchHistory.remove(q)
                        searchHistory.add(0, q)
                        while (searchHistory.size > 30) {
                            searchHistory.removeAt(
                                searchHistory.lastIndex
                            )
                        }
                        persistStringList(
                            "search_history_json", searchHistory
                        )
                    }
                    searchKeyboardOpen = false
                    val target = lastSearchReturnFocus
                        ?: searchFirstFilterFocus
                    mainScope.launch {
                        delay(60L)
                        // Return target may be gone after the query
                        // changed the result set: fall back to the
                        // first filter chip (real-focus verified).
                        if (!tvRequestFocusVerified(target)) {
                            tvRequestFocusVerified(searchFirstFilterFocus) {
                                mainRealFocusedKey == "searchFirst"
                            }
                        }
                    }
                },
                onDismiss = {
                    searchKeyboardOpen = false
                    val target = lastSearchReturnFocus
                        ?: searchInputFocus
                    mainScope.launch {
                        delay(60L)
                        if (!tvRequestFocusVerified(target)) {
                            tvRequestFocusVerified(searchFirstFilterFocus) {
                                mainRealFocusedKey == "searchFirst"
                            }
                        }
                    }
                }
            )
        }
    }

    // 收藏页（原 6583-6923 行）
    val favoritesContent: @Composable BoxScope.() -> Unit = {
        // ---------- 收藏页：三行同时可见，一块连续背景 ----------
        // Remembered: these ran on every recomposition (every focus
        // move) including per-item protected checks.
        val visibleHistory = remember(
            System.identityHashCode(historyEntries), historyEntries.size,
            securitySessionUnlocked
        ) {
            historyEntries.filter {
                securitySessionUnlocked ||
                    !TvPinLockManager.isTitleProtected(context, it.title)
            }
        }
        val visibleFilmFavorites = remember(
            System.identityHashCode(filmFavorites), filmFavorites.size,
            securitySessionUnlocked
        ) {
            filmFavorites.distinctBy { it.id }.filter {
                securitySessionUnlocked || !tvIsProtectedItem(context, it)
            }
        }
        Column(
            modifier = Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 48.dp, end = 48.dp, top = 24.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TvMainTopBar(
                logoStyle = logoStyle,
                activeTab = activeTab,
                liveFocusRequester = liveFocusRequester,
                liveFocusTracker = realFocusTracker("liveTab"),
                onTab = { tab ->
                    if (tab == TvTopTab.LIBRARY) {
                        showMediaLibrary = true
                    } else activeTab = tab
                }
            )
            Text(
                "继续观看",
                color = TvTextPrimary,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            if (visibleHistory.isEmpty()) {
                Row(
                    horizontalArrangement =
                        Arrangement.spacedBy(12.dp),
                    verticalAlignment =
                        Alignment.CenterVertically
                ) {
                    Text(
                        "暂无观看记录",
                        color = TvTextSecondary,
                        style = MaterialTheme
                            .typography.bodyLarge
                    )
                    TvFocusChip(
                        label = "去直播",
                        selected = true,
                        modifier = Modifier
                            .focusRequester(favFirstFocus)
                            .then(realFocusTracker("favFirst")),
                        onClick = {
                            activeTab = TvTopTab.LIVE
                        }
                    )
                    TvFocusChip(
                        label = "去影视库",
                        selected = false,
                        onClick = { showMediaLibrary = true }
                    )
                }
            } else {
                LazyRow(
                    horizontalArrangement =
                        Arrangement.spacedBy(16.dp)
                ) {
                    items(
                        visibleHistory,
                        key = { it.kind + "|" + it.url }
                    ) { entry ->
                        val isFirst =
                            entry == visibleHistory.first()
                        TvContinueCard(
                            entry = entry,
                            posterHeaders = libraryById[entry.refId]
                                ?.headers ?: emptyMap(),
                            posterConfig = libraryById[entry.refId]
                                ?.let { tvPosterConfigFor(context, it) }
                                ?: TvWebDavConfig(),
                            modifier = Modifier.focusRequester(
                                if (isFirst) favFirstFocus
                                else filmCardFocusRequesters
                                    .getOrPut(
                                        "hist:" + entry.url
                                    ) { FocusRequester() }
                            ).then(
                                realFocusTracker(
                                    if (isFirst) "favFirst"
                                    else "film:hist:" + entry.url
                                )
                            ),
                            onFocused = {
                                lastFocusedFilmId =
                                    "hist:" + entry.url
                            },
                            onPlay = {
                                if (entry.kind == "library") {
                                    val cached =
                                        libraryItemsCache
                                            .firstOrNull {
                                                it.id ==
                                                    entry.refId
                                            }
                                    val item = cached
                                        ?: TvMediaItem(
                                            id = entry.refId
                                                .ifBlank {
                                                    entry.url
                                                },
                                            title = entry.title
                                                .substringBefore(
                                                    " · "
                                                ),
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
                                        item, epTitle,
                                        entry.url,
                                        resumeMsForUrl(
                                            entry.url
                                        ),
                                        fullscreen = true
                                    )
                                } else {
                                    val ch = allChannels
                                        .firstOrNull {
                                            it.url == entry.url
                                        }
                                    vodItem = null
                                    directPlaybackUrl = null
                                    vodLoopEnabled = false
                                    vodSleepMinutes = 0
                                    vodShowStats = false
                                    vodMenu = null
                                    playerAdapter
                                        .resetTransientPlaybackSession(
                                            stopPlayer = false
                                        )
                                    activeTab = TvTopTab.LIVE
                                    if (ch != null) {
                                        selectedCategory = "全部"
                                        selectedSubCategory = ""
                                        currentChannelIndex =
                                            liveIndexOf(ch)
                                        recordWatchHistory(ch)
                                        val route =
                                            bestRouteFor(ch)
                                        playStreamDirect(
                                            route.url, ch.name,
                                            ch.group, ch.tvgId,
                                            route.headers
                                        )
                                    } else {
                                        playStreamDirect(
                                            entry.url,
                                            entry.title
                                        )
                                    }
                                    isFullscreenPreview = true
                                    showOverlayBar = false
                                    chromeVisible = false
                                    touchChrome()
                                }
                            },
                            onDetail = {
                                if (entry.kind == "library") {
                                    val cached =
                                        libraryItemsCache
                                            .firstOrNull {
                                                it.id ==
                                                    entry.refId
                                            }
                                    libraryDetailItem = cached
                                        ?: TvMediaItem(
                                            id = entry.refId
                                                .ifBlank {
                                                    entry.url
                                                },
                                            title = entry.title
                                                .substringBefore(
                                                    " · "
                                                ),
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
                                }
                            }
                        )
                    }
                }
            }
            Text(
                "喜欢的影片",
                color = TvTextPrimary,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            if (visibleFilmFavorites.isEmpty()) {
                Row(
                    horizontalArrangement =
                        Arrangement.spacedBy(12.dp),
                    verticalAlignment =
                        Alignment.CenterVertically
                ) {
                    Text(
                        "暂无喜欢的影片",
                        color = TvTextSecondary,
                        style = MaterialTheme
                            .typography.bodyLarge
                    )
                    TvFocusChip(
                        label = "去影视库挑选",
                        selected = true,
                        modifier = Modifier,
                        onClick = { showMediaLibrary = true }
                    )
                }
            } else {
                LazyRow(
                    horizontalArrangement =
                        Arrangement.spacedBy(16.dp)
                ) {
                    items(
                        visibleFilmFavorites,
                        key = { it.id }
                    ) { fav ->
                        val item = rehydratedFilm(fav)
                        Box(modifier = Modifier.width(92.dp)) {
                            TvMainPosterCard(
                                item = item,
                                posterConfig = tvPosterConfigFor(
                                    context, item
                                ),
                                sourceDeleted = tvMountIdOf(item)
                                    .isNotBlank() &&
                                    mountEntriesState.none {
                                        it.id == tvMountIdOf(item)
                                    },
                                isFavorite = true,
                                translucent = true,
                                modifier = Modifier
                                    .focusRequester(
                                        filmCardFocusRequesters
                                            .getOrPut(item.id) {
                                                FocusRequester()
                                            }
                                    )
                                    .then(
                                        realFocusTracker(
                                            "film:" + item.id
                                        )
                                    ),
                                onFocused = {
                                    lastFocusedFilmId = item.id
                                },
                                onClick = {
                                    libraryDetailItem = item
                                },
                                onLongClick = {} // 长按统一收口 Activity 650ms 通道，防双重切换抵消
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
            if (displayedChannels.isEmpty()) {
                Row(
                    horizontalArrangement =
                        Arrangement.spacedBy(12.dp),
                    verticalAlignment =
                        Alignment.CenterVertically
                ) {
                    Text(
                        "暂无喜欢的频道，长按频道卡可收藏",
                        color = TvTextSecondary,
                        style = MaterialTheme
                            .typography.bodyLarge
                    )
                    TvFocusChip(
                        label = "去直播选台",
                        selected = true,
                        onClick = {
                            activeTab = TvTopTab.LIVE
                        }
                    )
                }
            } else {
                LazyRow(
                    horizontalArrangement =
                        Arrangement.spacedBy(20.dp)
                ) {
                    itemsIndexed(
                        displayedChannels,
                        key = { _, ch -> ch.id }
                    ) { idx, ch ->
                        TvFavChannelCard(
                            channel = ch,
                            epgText = epgNowNext(ch).first,
                            modifier = Modifier.focusRequester(
                                channelCardFocusRequesters
                                    .getOrPut(ch.id) {
                                        FocusRequester()
                                    }
                            ).then(realFocusTracker("ch:" + ch.id)),
                            onFocused = {
                                lastFocusedChannelId = ch.id
                            },
                            onClick = {
                                directPlaybackUrl = null
                                vodItem = null
                                manualRouteUrl = null
                                selectedCategory = "全部"
                                selectedSubCategory = ""
                                activeTab = TvTopTab.LIVE
                                currentChannelIndex =
                                    liveIndexOf(ch)
                                val route = bestRouteFor(ch)
                                playStreamDirect(
                                    route.url, ch.name,
                                    ch.group, ch.tvgId,
                                    route.headers
                                )
                                isFullscreenPreview = true
                                showOverlayBar = false
                                chromeVisible = false
                                touchChrome()
                            },
                            onLongClick = {} // 长按统一收口 Activity 650ms 通道，防双触发
                        )
                    }
                }
            }
        }
    }

    // 直播浏览层（原 6925-7100 行）
    val liveBrowseContent: @Composable BoxScope.() -> Unit = {
        // ---------- 直播浏览：全屏画面 + 底部悬浮频道卡 ----------
        Column(
            modifier = Modifier.fillMaxSize()
                .padding(start = 48.dp, end = 48.dp, top = 24.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TvMainTopBar(
                logoStyle = logoStyle,
                activeTab = activeTab,
                liveFocusRequester = liveFocusRequester,
                liveFocusTracker = realFocusTracker("liveTab"),
                onTab = { tab ->
                    if (tab == TvTopTab.LIBRARY) {
                        showMediaLibrary = true
                    } else activeTab = tab
                }
            )
            if (activeChannel != null) {
                val (nowTitle, nextTitle, epgProg) =
                    epgNowNext(activeChannel)
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        activeChannel.name,
                        color = TvTextPrimary,
                        style = MaterialTheme
                            .typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (nowTitle.isNotBlank()) {
                        Text(
                            "正在播：$nowTitle",
                            color = TvTextPrimary,
                            style = MaterialTheme
                                .typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (nextTitle.isNotBlank()) {
                        Text(
                            "下一档：$nextTitle",
                            color = TvTextSecondary,
                            style = MaterialTheme
                                .typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (epgProg != null) {
                        Box(
                            modifier = Modifier.width(320.dp)
                                .padding(top = 4.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(
                                    Color.White
                                        .copy(alpha = 0.22f)
                                )
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(epgProg)
                                    .fillMaxHeight()
                                    .background(TvAccentCyan)
                            )
                        }
                    }
                    statusNotice?.let {
                        Text(
                            sanitizeNotice(it),
                            color = TvAccentCyan,
                            style = MaterialTheme
                                .typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            } else {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        when {
                            !initialLoadDone -> "正在加载…"
                            subscriptions.isEmpty() -> "尚未导入直播频道"
                            allChannels.isNotEmpty() -> "当前分类下暂无频道"
                            else -> "直播源已添加，但暂无频道"
                        },
                        color = TvTextPrimary,
                        style = MaterialTheme
                            .typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        when {
                            !initialLoadDone ->
                                "正在读取本机订阅与挂载记录"
                            subscriptions.isEmpty() ->
                                "用手机扫码同步，或到设置里手动输入订阅源"
                            allChannels.isNotEmpty() ->
                                "已加载 ${allChannels.size} 个频道，请切换到「全部」分类查看"
                            subscriptionLastErrors.isNotEmpty() ->
                                "更新失败：" +
                                    subscriptionLastErrors.values.first() +
                                    "。请到设置里检查订阅源后点立即更新"
                            subscriptions.none { it.enabled } ->
                                "订阅源均已停用，请到设置里启用后更新"
                            else ->
                                "正在拉取频道，或拉取未完成；请到设置里查看订阅状态并点立即更新"
                        },
                        color = TvTextSecondary,
                        style = MaterialTheme
                            .typography.bodyLarge
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            if (displayedChannels.isEmpty()) {
                Row(
                    horizontalArrangement =
                        Arrangement.spacedBy(14.dp)
                ) {
                    TvFocusChip(
                        label = "扫码导入",
                        selected = true,
                        onClick = { openQrImport() }
                    )
                    TvFocusChip(
                        label = "手动输入订阅",
                        selected = false,
                        onClick = { openSettingsSubscription() }
                    )
                    TvFocusChip(
                        label = "去设置订阅",
                        selected = false,
                        onClick = { openSettingsSubscription() }
                    )
                }
            } else {
                TvLiveBottomBar(
                    categories = categories,
                    selectedCategory = selectedCategory,
                    subOptions = tvSubOptions,
                    selectedSubCategory = selectedSubCategory,
                    channels = displayedChannels,
                    currentIndex = currentChannelIndex,
                    channelListState = channelListState,
                    routeCounts = routeCounts,
                    epgTextFor = { epgTextFor(it) },
                    epgProgressFor = { epgProgressFor(it) },
                    cardFocusRequesters =
                        channelCardFocusRequesters,
                    onCategory = { cat ->
                        selectedCategory = cat
                        selectedSubCategory = ""
                        currentChannelIndex = 0
                    },
                    onSubCategory = { sub ->
                        selectedSubCategory =
                            if (selectedSubCategory == sub) {
                                ""
                            } else sub
                        currentChannelIndex = 0
                    },
                    onCardFocused = { idx, ch ->
                        focusedChannelIndex = idx
                        lastFocusedChannelId = ch.id
                        lastFocusedFilmId = null
                    },
                    onCardClick = { idx, ch ->
                        directPlaybackUrl = null
                        vodItem = null
                        manualRouteUrl = null
                        currentChannelIndex = idx
                        val route = bestRouteFor(ch)
                        playStreamDirect(
                            route.url, ch.name, ch.group,
                            ch.tvgId, route.headers
                        )
                        isFullscreenPreview = true
                        showOverlayBar = false
                        chromeVisible = false
                        touchChrome()
                    },
                    onCardLongClick = { _, _ -> }, // 长按统一收口 Activity 650ms 通道，防双触发
                    onCardRealFocus = { id, has ->
                        if (has) mainRealFocusedKey = "ch:$id"
                        else if (mainRealFocusedKey == "ch:$id") {
                            mainRealFocusedKey = null
                        }
                    }
                )
            }
        }
    }

    // 挂载诊断整屏页（独立内容块，不并入既有 10 块防 Method too large）
    val mountDiagnosticsContent: @Composable BoxScope.() -> Unit = {
        diagnosticMount?.let { mount ->
            TvMountDiagnosticsOverlay(
                mount = mount,
                onDismiss = { diagnosticMount = null },
                onMountUpdated = { updated ->
                    tvPersistUpdatedMount(context, updated)
                    refreshMountEntries()
                }
            )
        }
    }

    // 详情/选集/频道菜单/AI/启动/PIN 覆盖层（原 7105-7376 行）
    val overlaysContent: @Composable BoxScope.() -> Unit = {
        libraryDetailItem?.let { rawItem ->
            val item = rehydratedFilm(rawItem)
            TvMediaDetailOverlay(
                item = item,
                posterConfig = tvPosterConfigFor(context, item),
                posterConfigFor = { tvPosterConfigFor(context, it) },
                isFavorite = filmFavorites.any { it.id == item.id },
                resumeMs = item.episodes.filter { it.second.isNotBlank() }
                    .lastOrNull { resumeMsForUrl(it.second) > 0L }
                    ?.let { resumeMsForUrl(it.second) }
                    ?: resumeMsForUrl(item.playUrl),
                onDismiss = { libraryDetailItem = null },
                onPlay = {
                    val eps = item.episodes.filter { it.second.isNotBlank() }
                    val chosen = eps.lastOrNull { resumeMsForUrl(it.second) > 0L }
                        ?: eps.firstOrNull()
                    if (chosen != null) {
                        libraryDetailItem = null
                        playLibraryItem(
                            item, chosen.first, chosen.second,
                            resumeMsForUrl(chosen.second), fullscreen = true
                        )
                    } else if (item.playUrl.isNotBlank()) {
                        libraryDetailItem = null
                        playLibraryItem(
                            item, null, item.playUrl,
                            resumeMsForUrl(item.playUrl), fullscreen = true
                        )
                    } else {
                        statusNotice = "该影片暂无可播放地址"
                    }
                },
                onToggleFavorite = { toggleFilmFavorite(item) },
                relatedItems = libraryItemsCache.filter {
                    it.id != item.id && it.title != item.title &&
                        (securitySessionUnlocked ||
                            !tvIsProtectedItem(context, it)) &&
                        ((it.category.isNotBlank() &&
                            it.category == item.category) ||
                            (item.genre.isNotBlank() &&
                                it.genre == item.genre))
                }.take(12),
                onSelectRelated = { libraryDetailItem = it },
                onPlayFromStart = {
                    libraryDetailItem = null
                    if (item.episodes.size > 1) {
                        val (t, u) = item.episodes.first()
                        playLibraryItem(item, t, u, 0L, fullscreen = true)
                    } else if (item.playUrl.isNotBlank()) {
                        playLibraryItem(
                            item, null, item.playUrl, 0L, fullscreen = true
                        )
                    }
                },
                onOpenEpisodes = if (item.episodes.size > 1) {
                    { libraryEpisodeItem = item }
                } else null,
                resumeMsForUrl = { resumeMsForUrl(it) },
                onPlayEpisode = if (item.episodes.size > 1) {
                    { title, url ->
                        libraryDetailItem = null
                        playLibraryItem(
                            item, title, url, resumeMsForUrl(url),
                            fullscreen = true
                        )
                    }
                } else null
            )
        }
        libraryEpisodeItem?.let { item ->
            TvEpisodeOverlay(
                item = item,
                posterConfig = tvPosterConfigFor(context, item),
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
            TvDialogInitialFocus(menuFocus, ch.id)
            Box(
                modifier = Modifier.align(Alignment.Center).width(420.dp)
                    .tvDialogFocusTrap()
                    .tvGlassSurface(LocalTvGlassSpec.current, 18, TvBgElevated.copy(alpha = 0.97f))
            ) {
                Column(
                    modifier = Modifier.padding(20.dp)
                        .heightIn(max = 600.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(ch.name, color = TvTextPrimary, style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TvFocusChip(label = if (isFav) "取消收藏" else "收藏频道", selected = isFav,
                        modifier = Modifier.focusRequester(menuFocus), onClick = {
                        if (isFav) favoriteIds.remove(ch.id) else favoriteIds.add(ch.id)
                        persistFavorites(); showChannelMenu = false
                    })
                    // 线路列表：每条显示真实测速结果（快/中/慢+毫秒），
                    // 没测的显示未测速不编造；打开菜单即后台测速其余
                    // 线路（排除正在播放），结果回来经 tick 刷新标签。
                    val menuRoutes = routesFor(ch)
                    val speedTick = routeSpeedTick
                    LaunchedEffect(ch.id) {
                        probeRoutesInBackground(
                            ch,
                            excludeUrl = activeStreamUrl,
                            delayMs = 0L
                        )
                    }
                    Text(
                        "切换线路（共 ${menuRoutes.size} 条）" +
                            if (speedTick < 0) "" else "",
                        color = TvTextSecondary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    menuRoutes.forEachIndexed { index, route ->
                        val isCurrent = route.url == activeStreamUrl
                        val isLocked = lockedRouteFor(ch)?.url == route.url
                        val speedLabel = TvRouteSpeedTester
                            .cached(route.url)?.label() ?: "未测速"
                        TvFocusChip(
                            label = lineLabel(index, route) +
                                " · " + speedLabel +
                                if (isCurrent) " · 当前" else "" +
                                if (isLocked) " · 已锁定" else "",
                            selected = isCurrent,
                            onClick = {
                                if (!isCurrent) {
                                    manualRouteUrl = route.url
                                    directPlaybackUrl = null
                                    vodItem = null
                                    playStreamDirect(
                                        route.url, ch.name, ch.group,
                                        ch.tvgId, route.headers
                                    )
                                    statusNotice = "已切换线路：${ch.name}"
                                }
                                showChannelMenu = false
                            }
                        )
                    }
                    TvFocusChip(label = if (isFullscreenPreview) "退出全屏" else "全屏播放", selected = false, onClick = {
                        if (isFullscreenPreview) {
                            isFullscreenPreview = false
                            showOverlayBar = true
                            chromeVisible = true
                        } else {
                            isFullscreenPreview = true
                            showOverlayBar = false
                            chromeVisible = false
                        }
                        touchChrome(); showChannelMenu = false
                    })
                    TvFocusChip(label = "关闭菜单", selected = false, onClick = { showChannelMenu = false })
                }
            }
        }
        if (aiPanelText != null && !showAdvancedDiagnostics) {
            val aiCloseFocus = remember { FocusRequester() }
            TvDialogInitialFocus(aiCloseFocus)
            Box(
                modifier = Modifier.align(Alignment.Center).width(760.dp)
                    .tvDialogFocusTrap()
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
        // 启动覆盖层在 Activity 根层（见 onCreate setContent），此处不再重复组合，
        // 避免重主屏首帧组合完成前无启动页、只剩环境蓝渐变。

        val prompt = activePinPrompt
        if (prompt != null) {
            // PIN 走内置键盘 kind=PIN（不弹跨屏、不用系统输入法），
            // 键盘自带初始焦点；输错重开并提示。
            TvKeyboardOverlay(
                initialValue = "",
                label = prompt.title,
                isPassword = true,
                kind = TvKeyboardKind.PIN,
                crossScreenEnabled = false,
                onConfirm = { pin ->
                    val (ok, msg) = when (prompt.purpose) {
                        PinPromptPurpose.ENABLE_LOCK_SET_PIN,
                        PinPromptPurpose.CHANGE_PIN_SET_NEW ->
                            if (TvPinLockManager.setPasswordDirect(context, pin)) {
                                true to ""
                            } else false to "密码需为 4 位数字"
                        else -> AdultGateHelper.verifyOrSet(context, pin)
                    }
                    if (!ok) {
                        statusNotice = msg.ifBlank { "密码校验失败，请重试" }
                        val cur = prompt
                        activePinPrompt = null
                        uiHandler.postDelayed({
                            if (activePinPrompt == null) activePinPrompt = cur
                        }, 120L)
                    } else {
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
                            PinPromptPurpose.CLEAR_PASSWORD_VERIFY -> {
                                TvPinLockManager.clearPassword(context)
                                pinLockEnabled =
                                    TvPinLockManager.isEnabled(context)
                                activePinPrompt = null
                                Toast.makeText(context, "访问密码已清除", Toast.LENGTH_SHORT).show()
                            }
                            PinPromptPurpose.TOGGLE_GROUP_VERIFY -> {
                                prompt.targetGroup?.let { grp ->
                                    TvPinLockManager
                                        .toggleCustomLockedGroup(context, grp)
                                    customLockedGroups = TvPinLockManager
                                        .getCustomLockedGroups(context)
                                }
                                activePinPrompt = null
                            }
                        }
                    }
                },
                onDismiss = { activePinPrompt = null }
            )
        }
    }

    CompositionLocalProvider(
        LocalDensity provides Density(currentDensity.density, currentDensity.fontScale * fontScaleFactor),
        LocalTvGlassSpec provides TvGlassSpec(hazeState, effectiveGlass, glassStrength)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 连续极光背景（BuluskyAmbientBackground）在外层；此处只叠半透明
            // 渐变保文字对比，不再用不透明底盖死极光。Haze 采样此层。
            Box(modifier = Modifier.fillMaxSize().hazeSource(hazeState)
                // 单色均匀遮罩：多段渐变会在顶部形成可见色带/边框感
                .background(TvBgPrimary.copy(alpha = 0.58f)))
            when {
                mountImportActive -> {
                    TvMountQrImportScreen(
                        onBeginMountImport = onBeginMountImport,
                        onCancelMountImport = onCancelMountImport,
                        onMountReceived = { request ->
                            saveMountFromPhone(request)
                        },
                        onClose = { closeMountImport() }
                    )
                }

                showQrSplitScreen -> {
                    qrSplitContent()
                }

                showMediaLibrary -> {
                    mediaLibraryContent()
                }

                showAdvancedDiagnostics -> {
                    diagnosticsContent()
                }

                activeTab == TvTopTab.SETTINGS -> {
                    settingsContent()
                }

                else -> {
                    Box(
                        modifier = Modifier.fillMaxSize()
                            .background(
                                if (isFullscreenPreview) Color.Black
                                else Color.Transparent
                            )
                    ) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                PlayerView(ctx).apply {
                                    player = playerAdapter.getOrCreatePlayer()
                                    useController = false
                                    setBackgroundColor(android.graphics.Color.BLACK)
                                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                                }
                            },
                            update = { view ->
                                val p = playerAdapter.getOrCreatePlayer()
                                if (view.player !== p) view.player = p
                                // 直播默认适应不裁剪；铺满/拉伸只属于点播。
                                view.resizeMode = when (
                                    if (vodItem == null) 0 else vodResizeIndex
                                ) {
                                    1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                                }
                            }
                        )
                        if (!isFullscreenPreview) {
                            // 一层平滑连续遮罩融入整屏：直播轻渐变保画面清晰，
                            // 搜索/收藏压暗一层（极光大幅减弱），无面板分割/噪点。
                            if (activeTab == TvTopTab.LIVE) {
                                Box(
                                    modifier = Modifier.fillMaxSize().background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                TvBgPrimary.copy(alpha = 0.38f),
                                                Color.Transparent,
                                                Color.Transparent,
                                                TvBgPrimary.copy(alpha = 0.72f)
                                            )
                                        )
                                    )
                                )
                            } else {
                                Box(
                                    modifier = Modifier.fillMaxSize()
                                        .background(TvBgPrimary.copy(alpha = 0.68f))
                                )
                            }
                        }
                    }

                    // 沉浸隐藏态：鼠标移动/点击/触摸唤出（任意键由 Activity 唤出）。
                    val immersiveHidden = isFullscreenPreview &&
                        if (vodItem != null) !vodControlsVisible && !vodEpisodeStripVisible && vodMenu == null
                        else !liveControlsVisible && !showOverlayBar &&
                            liveMenu == null
                    if (immersiveHidden) {
                        Box(
                            modifier = Modifier.fillMaxSize()
                                .pointerInput(vodItem) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            if (event.type ==
                                                PointerEventType.Move
                                            ) {
                                                touchChrome()
                                                if (vodItem != null) {
                                                    vodControlsVisible = true
                                                } else {
                                                    liveControlsVisible = true
                                                    showOverlayBar = true
                                                    chromeVisible = true
                                                }
                                            }
                                        }
                                    }
                                }
                                .pointerInput(vodItem) {
                                detectTapGestures {
                                    touchChrome()
                                    if (vodItem != null) vodControlsVisible = true
                                    else {
                                        liveControlsVisible = true
                                        showOverlayBar = true
                                        chromeVisible = true
                                    }
                                }
                            }
                        )
                    }

                    if (vodItem != null && isFullscreenPreview) {
                        vodPlayerContent()
                    } else if (isFullscreenPreview) {
                        liveFullscreenContent()
                    } else if (activeTab == TvTopTab.SEARCH) {
                        searchContent()
                    } else if (activeTab == TvTopTab.FAVORITES) {
                        favoritesContent()
                    } else {
                        liveBrowseContent()
                    }
                }
            }

            overlaysContent()
            mountDiagnosticsContent()
        }
    }
}

// tvg-logo 台标内存缓存（真实订阅台标；失败缓存 null 不反复请求，首字占位）
// Bounded: unbounded map retained every logo (and failure) for the
// process lifetime while scrolling thousands of channels.
private val tvLogoCache = LinkedHashMap<String, Bitmap?>()
// 台标并发闸：可见台卡几十张同时拉图与直播流抢带宽/连接，
// 限 4 并发；解码降采样到台卡实际尺寸量级，防大图占堆。
private val tvLogoGate = kotlinx.coroutines.sync.Semaphore(4)

private suspend fun loadTvChannelLogo(url: String, headers: Map<String, String>): Bitmap? {
    synchronized(tvLogoCache) {
        if (tvLogoCache.containsKey(url)) return tvLogoCache[url]
    }
    tvLogoGate.acquire()
    val bmp = try {
        withContext(Dispatchers.IO) {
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
                else conn.inputStream.use { input ->
                    // Cap logo bytes: readBytes() was unbounded, a huge
                    // or endless logo response could OOM the TV box.
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    var overflow = false
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        total += read
                        if (total > 2 * 1024 * 1024) { overflow = true; break }
                        out.write(buf, 0, read)
                    }
                    val bytes = if (overflow) ByteArray(0) else out.toByteArray()
                    val bounds = BitmapFactory.Options()
                        .apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.size, bounds
                    )
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= 128 &&
                        bounds.outHeight / (sample * 2) >= 96
                    ) sample *= 2
                    BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.size,
                        BitmapFactory.Options()
                            .apply { inSampleSize = sample }
                    )
                }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
        }
    } finally {
        tvLogoGate.release()
    }
    synchronized(tvLogoCache) {
        tvLogoCache[url] = bmp
        while (tvLogoCache.size > 256) {
            tvLogoCache.remove(tvLogoCache.keys.first())
        }
    }
    return bmp
}

/** 子页持久顶栏：与主屏同一轻量悬浮形态，进设置/影视库顶栏不消失。 */
@Composable
private fun TvPersistentTopBar(logoStyle: String, activeTab: TvTopTab, onTab: (TvTopTab) -> Unit) {
    // v18：边距与设置页页边距 32dp 对齐，纵向 18→12dp 收轻。
    Box(modifier = Modifier.fillMaxWidth().padding(start = 48.dp, end = 48.dp, top = 24.dp, bottom = 12.dp)) {
        TvMainTopBar(logoStyle = logoStyle, activeTab = activeTab, onTab = onTab)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvChannelPosterCard(
    channel: TvChannelItem,
    selected: Boolean,
    surfaceAlpha: Float = 0.92f,
    routeCount: Int = 1,
    epgText: String = "",
    epgProgress: Float? = null,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    onHover: () -> Unit = {},
    onClick: () -> Unit,
    onLongClick: () -> Unit = {}
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    LaunchedEffect(hovered) { if (hovered) onHover() }
    val active = focused || hovered
    // 低宽极简台卡：156x52，只留台标+台名+EPG/正在播一行；实心半透明保滚动帧率。
    Box(
        modifier = modifier
            .width(156.dp)
            .height(52.dp)
            .graphicsLayer { val sc = if (active) 1.03f else 1f; scaleX = sc; scaleY = sc }
            .clip(RoundedCornerShape(10.dp))
            .background(
                (if (selected) TvBgElevated else TvBgSurface)
                    .copy(alpha = if (active) 0.96f else surfaceAlpha)
            )
            .border(
                width = if (focused) 1.5.dp else 0.dp,
                color = if (focused) TvAccentCyan else Color.Transparent,
                shape = RoundedCornerShape(10.dp)
            )
            .hoverable(interaction)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        var logo by remember(channel.logoUrl) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(channel.logoUrl) {
            if (channel.logoUrl.isNotBlank()) {
                logo = loadTvChannelLogo(channel.logoUrl, channel.headers)
            }
        }
        Row(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val bmp = logo
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = channel.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.width(32.dp).height(24.dp)
                )
            } else {
                Box(
                    modifier = Modifier.width(32.dp).height(24.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(TvAccentCyan.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        channel.name.trim().take(1).ifBlank { "台" },
                        color = TvAccentCyan,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = channel.name,
                    color = TvTextPrimary,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val sub = when {
                    epgText.isNotBlank() -> epgText
                    selected -> "正在播"
                    routeCount > 1 -> "$routeCount 条线路"
                    else -> ""
                }
                if (sub.isNotBlank()) Text(
                    text = sub,
                    color = if (epgText.isNotBlank() || selected || active) {
                        TvAccentCyan
                    } else TvTextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (epgProgress != null) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                            .height(3.dp).clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.18f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(epgProgress.coerceIn(0f, 1f))
                                .fillMaxHeight()
                                .background(TvAccentCyan)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvFocusChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    surfaceAlpha: Float = 0.88f,
    // v18 追加（带默认值）：顶栏导航紧凑档，其余调用保持原尺寸。
    compact: Boolean = false,
    // v20 追加：bare=未聚焦无底托（顶栏导航），其余调用保持原样。
    bare: Boolean = false,
    // 分类胶囊限宽：长 group-title 截断省略，不再一颗按钮占半屏。
    maxLabelWidthDp: Int? = null,
    // 分类胶囊：焦点靠放大+提亮，不用描边硬框，底高透明。
    noBorderFocus: Boolean = false,
    onFocused: () -> Unit = {},
    onPreviewKey: (androidx.compose.ui.input.key.KeyEvent) -> Boolean =
        { false }
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    // 全局只有一个焦点高亮：青框/青底只给真焦点，hover 只弱高亮不描边。
    val radius = BuluskyDesignTokens.RADIUS_BUTTON_DP
    Box(
        modifier = modifier
            .then(
                if (maxLabelWidthDp != null) {
                    Modifier.widthIn(max = maxLabelWidthDp.dp)
                } else Modifier
            )
            .graphicsLayer {
                val sc = if (focused) {
                    if (noBorderFocus) 1.10f else 1.05f
                } else 1f; scaleX = sc; scaleY = sc
            }
            .clip(RoundedCornerShape(radius.dp))
            .background(
                when {
                    focused && noBorderFocus ->
                        TvAccentCyan.copy(alpha = 0.45f)
                    focused -> TvAccentCyan.copy(alpha = 0.32f)
                    bare -> Color.Transparent
                    selected -> TvAccentCyan.copy(alpha = 0.16f)
                    hovered -> Color.White.copy(alpha = 0.12f)
                    else -> TvBgElevated.copy(alpha = surfaceAlpha)
                }
            )
            .border(
                width = if (focused && !noBorderFocus) 1.5.dp else 0.dp,
                color = if (focused && !noBorderFocus) TvAccentCyan
                    else Color.Transparent,
                shape = RoundedCornerShape(radius.dp)
            )
            .hoverable(interaction)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .onPreviewKeyEvent(onPreviewKey)
            .clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            color = if (bare && selected && !focused) TvAccentCyan
                else TvTextPrimary,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected || focused) FontWeight.Bold
                else FontWeight.SemiBold,
            fontSize = if (compact) 13.sp else 14.sp,
            lineHeight = if (compact) 16.sp else 20.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(
                horizontal = if (compact) 11.dp else 14.dp,
                vertical = if (compact) 5.dp else 7.dp
            )
        )
    }
}

@Composable
private fun TvSplashIntroOverlay(logoStyle: String, onFinished: () -> Unit) {
    // 图标先入，随后 B-u-l-u-s-k-y 字母依次出现：按 3D logo 图面实测列区间逐片裁切显现，
    // 保留立体字原图，不退化成纯文字。区间为 logo 宽度分数（图标/B/u/l/u/s/k-y）。
    // 3D logo 原图 2232x652 实测横向区间换算（整字裁切，禁止半个字母显现）：
    // 图标 0-605，B 711-943，u 959-1184，l 1210-1303，u 1327-1552，s 1567-1755，k 1769-1996，y 1996-2232
    val logoRes = if (logoStyle == "classic") {
        R.drawable.bulusky_logo_3d
    } else {
        R.drawable.bulusky_logo_galaxy
    }
    val progress = remember { Animatable(0f) }
    var splashFinished by remember { mutableStateOf(false) }
    val splashFocus = remember { FocusRequester() }
    fun finishSplash() {
        if (!splashFinished) {
            splashFinished = true
            onFinished()
        }
    }
    LaunchedEffect(Unit) {
        runCatching { splashFocus.requestFocus() }
        val easeOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
        progress.animateTo(1f, tween(1500, easing = easeOut))
        delay(350L)
        finishSplash()
    }
    // 启动层完全不透明：不淡出透出下层二维码/配对页；任意键/点击可跳过，
    // 动画期按键被启动层消费，不盲操作下层。
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF040814), Color(0xFF0B0E14))
                )
            )
            .focusRequester(splashFocus)
            .focusProperties { exit = { FocusRequester.Cancel } }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    finishSplash()
                    true
                } else false
            }
            .focusable()
            .clickable { finishSplash() },
        contentAlignment = Alignment.Center
    ) {
        // 离散时隙揭示：8 个时隙依次只淡入一个完整图形（图标→B→u→l→u→s→k→y）。
        // 每片裁切区间固定、只变 alpha，禁止连续右边界裁切（半个字母）、
        // 禁止逐片缩放/位移（竖接缝+霜状底衬）。整屏连续背景，无底衬。
        val slices = listOf(
            0.000f to 0.271f, 0.319f to 0.422f, 0.430f to 0.530f,
            0.542f to 0.584f, 0.594f to 0.695f, 0.702f to 0.786f,
            0.793f to 0.894f, 0.894f to 1.000f
        )
        // 星空素材为无透明通道的烘焙底图，按经典区间切片必出
        // 竖接缝+霜状矩形底衬：星空版整图淡入不切片（逐字母需
        // 透明底高清素材重做，残留明示）；经典版离散逐字母。
        if (logoStyle != "classic") {
            Image(
                painter = painterResource(id = logoRes),
                contentDescription = "Bulusky",
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                modifier = Modifier.widthIn(max = 560.dp)
                    .fillMaxWidth(0.72f)
                    .graphicsLayer {
                        alpha = progress.value.coerceIn(0f, 1f)
                        val sc = 0.97f + 0.03f * progress.value
                        scaleX = sc; scaleY = sc
                    }
            )
        } else Box(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(0.72f)
        ) {
            slices.forEachIndexed { index, (startFrac, endFrac) ->
                val slotStart = index / slices.size.toFloat()
                val slotFade = 0.6f / slices.size
                val alpha = ((progress.value - slotStart) / slotFade).coerceIn(0f, 1f)
                Image(
                    painter = painterResource(id = logoRes),
                    contentDescription = if (index == 0) "Bulusky" else null,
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
            .padding(horizontal = 32.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // v18 页眉成组：返回 + 标题左对齐，AI 诊断紧随其后。
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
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
            Text(
                text = "播放与解码诊断",
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
            PandaPillButton(
                label = if (aiBusy) "AI 诊断中…" else "AI 诊断",
                highlighted = true,
                onClick = onAiDiagnose,
                fontSizeSp = 13,
                horizontalPaddingDp = 12,
                verticalPaddingDp = 6
            )
        }
        Box(modifier = Modifier.fillMaxWidth()) {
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
    TvDialogInitialFocus(rejectFocus, request.deviceName)
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xB3000000))
            .tvDialogFocusTrap(),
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
                    "确认后按上述方式应用到本机，该设备记为可信；" +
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
    posterConfig: TvWebDavConfig = TvWebDavConfig(),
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
                        Modifier.fillMaxSize(), config = posterConfig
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

// ---- v17 主屏共享组件 ----

private data class TvTrackOption(
    val type: Int,
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val selected: Boolean
)

/**
 * 真实轨道列表（点播/直播共用同一口径）：字幕+音轨逐条列全，
 * 同名轨按真实元数据/编号区分，绝不合并隐藏；Atmos 只在真实
 * 元数据（codecs/label）含 atmos/joc 时标注。
 */
private fun buildTvTrackOptions(player: Player): List<TvTrackOption> {
    val opts = mutableListOf<TvTrackOption>()
    player.currentTracks.groups.forEachIndexed { gi, group ->
        val type = group.type
        if (type == C.TRACK_TYPE_TEXT || type == C.TRACK_TYPE_AUDIO) {
            for (ti in 0 until group.length) {
                val format = group.getTrackFormat(ti)
                val lang = format.language
                    ?.takeIf { it.isNotBlank() }?.let {
                        Locale.forLanguageTag(it)
                            .getDisplayLanguage(Locale.SIMPLIFIED_CHINESE)
                            .ifBlank { it }
                    }
                val codecText = listOfNotNull(
                    format.codecs, format.sampleMimeType
                ).joinToString(" ").lowercase()
                val codec = when {
                    "truehd" in codecText || "mlp" in codecText -> "TrueHD"
                    "eac3" in codecText || "ec-3" in codecText -> "E-AC-3"
                    "ac3" in codecText || "ac-3" in codecText -> "AC-3"
                    "dts" in codecText -> "DTS"
                    "pgs" in codecText || "hdmv" in codecText -> "PGS"
                    "ass" in codecText -> "ASS"
                    "vtt" in codecText -> "VTT"
                    "srt" in codecText || "subrip" in codecText -> "SRT"
                    "aac" in codecText -> "AAC"
                    else -> null
                }
                val atmos = if ("atmos" in codecText ||
                    "joc" in codecText ||
                    format.label?.contains("atmos", true) == true
                ) "Atmos" else null
                val channels = when (format.channelCount) {
                    8 -> "7.1"; 6 -> "5.1"; 2 -> "2.0"
                    else -> null
                }
                val baseLabel = listOfNotNull(
                    format.label?.takeIf { it.isNotBlank() },
                    lang?.let { "[$it]" },
                    codec?.let { "($it)" },
                    atmos, channels
                ).distinct().joinToString(" ").ifBlank {
                    if (type == C.TRACK_TYPE_TEXT) "字幕 ${ti + 1}"
                    else "音轨 ${ti + 1}"
                }
                val dupCount = opts.count {
                    it.label == baseLabel ||
                        it.label.startsWith("$baseLabel ·")
                }
                val label = if (dupCount > 0) {
                    "$baseLabel · ${dupCount + 1}"
                } else baseLabel
                opts.add(
                    TvTrackOption(
                        type = type,
                        groupIndex = gi,
                        trackIndex = ti,
                        label = label,
                        selected = group.isTrackSelected(ti)
                    )
                )
            }
        }
    }
    return opts
}

private fun trimSpeed(speed: Float): String =
    if (speed == speed.toInt().toFloat()) speed.toInt().toString()
    else speed.toString().trimEnd('0').trimEnd('.')

private fun applyTrackSelection(
    adapter: Media3PlayerAdapter,
    type: Int,
    option: TvTrackOption?
) {
    runCatching {
        val exo = adapter.getOrCreatePlayer()
        val builder = exo.trackSelectionParameters.buildUpon()
        if (option == null) {
            builder.clearOverridesOfType(type)
            // null 对字幕=关闭，对视频=自动，绝不能禁用视频轨。
            builder.setTrackTypeDisabled(type, type == C.TRACK_TYPE_TEXT)
        } else {
            val group = exo.currentTracks.groups
                .getOrNull(option.groupIndex) ?: return
            builder.setTrackTypeDisabled(type, false)
            builder.setOverrideForType(
                TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex)
            )
        }
        exo.trackSelectionParameters = builder.build()
    }
}

private fun routeCountsFor(channels: List<TvChannelItem>): Map<String, Int> =
    channels.groupBy {
        it.routeKeyOverride.ifBlank { it.tvgId.ifBlank { it.name }.lowercase() }
    }
        .mapValues { (_, list) -> list.distinctBy { it.url }.size }

/** 轻量悬浮顶栏：Logo 与页签各自悬浮胶囊融入整屏，无整宽横条。 */
@Composable
private fun TvMainTopBar(
    logoStyle: String,
    activeTab: TvTopTab,
    liveFocusRequester: FocusRequester? = null,
    activeTabFocusRequester: FocusRequester? = null,
    liveFocusTracker: Modifier = Modifier,
    onTab: (TvTopTab) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Logo 直接悬浮无深色药丸底，识别度更高；默认经典版素材无光晕/无矩形底衬。
        Image(
            painter = painterResource(
                id = if (logoStyle == "classic") {
                    R.drawable.bulusky_logo_3d
                } else {
                    R.drawable.bulusky_logo_galaxy
                }
            ),
            contentDescription = "Bulusky",
            modifier = Modifier.height(34.dp)
        )
        // 导航页签直接悬浮在连续背景上：无整组药丸底托/色带（旧版右侧
        // 白 12% 胶囊底在整屏背景上是一条突兀色带），选中靠青字加粗、
        // 真焦点靠青底+青框，整屏一块。
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TvTopTab.entries.forEach { tab ->
                TvFocusChip(
                    label = tab.label,
                    selected = activeTab == tab,
                    compact = true,
                    bare = true,
                    modifier = when {
                        tab == TvTopTab.LIVE &&
                            liveFocusRequester != null ->
                            Modifier.focusRequester(liveFocusRequester)
                                .then(liveFocusTracker)
                        tab == activeTab &&
                            activeTabFocusRequester != null ->
                            Modifier.focusRequester(
                                activeTabFocusRequester
                            )
                        else -> Modifier
                    },
                    onClick = { onTab(tab) }
                )
            }
        }
    }
}

/** 直播底部悬浮层：固定分类胶囊在频道卡上方，卡行实心半透明（不上折射玻璃）。 */
@Composable
private fun TvLiveBottomBar(
    categories: List<String>,
    selectedCategory: String,
    subOptions: List<String>,
    selectedSubCategory: String,
    channels: List<TvChannelItem>,
    currentIndex: Int,
    channelListState: androidx.compose.foundation.lazy.LazyListState,
    routeCounts: Map<String, Int>,
    epgTextFor: (TvChannelItem) -> String,
    epgProgressFor: (TvChannelItem) -> Float?,
    cardFocusRequesters: MutableMap<String, FocusRequester>,
    onCategory: (String) -> Unit,
    onSubCategory: (String) -> Unit,
    onCardFocused: (Int, TvChannelItem) -> Unit,
    onCardClick: (Int, TvChannelItem) -> Unit,
    onCardLongClick: (Int, TvChannelItem) -> Unit,
    onCardRealFocus: (String, Boolean) -> Unit = { _, _ -> }
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(categories) { cat ->
                TvFocusChip(
                    label = cat,
                    selected = selectedCategory == cat,
                    compact = true,
                    bare = true,
                    noBorderFocus = true,
                    maxLabelWidthDp = 168,
                    onClick = { onCategory(cat) }
                )
            }
        }
        if (subOptions.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(subOptions) { sub ->
                    TvFocusChip(
                        label = sub,
                        selected = selectedSubCategory == sub,
                        compact = true,
                        bare = true,
                        noBorderFocus = true,
                        maxLabelWidthDp = 168,
                        onClick = { onSubCategory(sub) }
                    )
                }
            }
        }
        if (channels.isNotEmpty()) {
            LazyRow(
                state = channelListState,
                contentPadding = PaddingValues(end = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(channels, key = { _, ch -> ch.id }) { idx, ch ->
                    TvChannelPosterCard(
                        channel = ch,
                        selected = idx == currentIndex,
                        routeCount = routeCounts[
                            ch.routeKeyOverride.ifBlank {
                                ch.tvgId.ifBlank { ch.name }.lowercase()
                            }
                        ] ?: 1,
                        epgText = epgTextFor(ch),
                        epgProgress = epgProgressFor(ch),
                        modifier = Modifier.focusRequester(
                            cardFocusRequesters.getOrPut(ch.id) {
                                FocusRequester()
                            }
                        ).onFocusChanged {
                            onCardRealFocus(ch.id, it.hasFocus)
                        },
                        onFocused = { onCardFocused(idx, ch) },
                        onHover = { onCardFocused(idx, ch) },
                        onClick = { onCardClick(idx, ch) },
                        onLongClick = { onCardLongClick(idx, ch) }
                    )
                }
            }
        }
    }
}

/** 点播控制按钮：指针/hover/方向键均可，单一青色焦点框。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvPlayerButton(
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    onFocused: () -> Unit = {},
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = modifier
            .graphicsLayer {
                val sc = if (focused) 1.06f else 1f
                scaleX = sc; scaleY = sc
                alpha = if (enabled) 1f else 0.4f
            }
            .tvGlassSurface(
                LocalTvGlassSpec.current, 22,
                TvBgElevated.copy(alpha = 0.72f)
            )
            .background(
                if (primary) TvAccentCyan.copy(alpha = 0.22f)
                else Color.Transparent,
                RoundedCornerShape(22.dp)
            )
            .border(
                width = if (focused) 1.5.dp else 0.dp,
                color = if (focused) TvAccentCyan
                    else Color.Transparent,
                shape = RoundedCornerShape(22.dp)
            )
            .hoverable(interaction)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(
            label,
            color = TvTextPrimary,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (primary || focused) FontWeight.Bold
                else FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

/** 搜索/收藏海报卡：2:3 半透明，评分右下，标题与季/集数在海报下。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvMainPosterCard(
    item: TvMediaItem,
    modifier: Modifier = Modifier,
    isFavorite: Boolean = false,
    translucent: Boolean = false,
    posterConfig: TvWebDavConfig = TvWebDavConfig(),
    sourceDeleted: Boolean = false,
    onFocused: () -> Unit = {},
    onClick: () -> Unit,
    onLongClick: () -> Unit = {}
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val active = focused || hovered
    Column(
        modifier = modifier
            .graphicsLayer {
                val sc = if (active) 1.05f else 1f
                scaleX = sc; scaleY = sc
                alpha = when {
                    active -> 1f
                    translucent -> 0.72f
                    else -> 0.88f
                }
            }
            .hoverable(interaction)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .background(TvBgSurface.copy(alpha = 0.35f))
                .border(
                    width = if (focused) 1.5.dp else 0.dp,
                    color = if (focused) TvAccentCyan else Color.Transparent,
                    shape = RoundedCornerShape(10.dp)
                )
        ) {
            if (item.posterUrl.isNotBlank()) {
                TvLibraryPoster(
                    item, Modifier.fillMaxSize(), config = posterConfig
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        item.title.take(2),
                        color = TvTextSecondary,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            if (isFavorite) {
                Text(
                    "♥",
                    color = TvAccentCyan,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopEnd)
                        .padding(end = 8.dp, top = 6.dp)
                )
            }
            if (item.rating.isNotBlank()) {
                Text(
                    item.rating,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomEnd)
                        .background(
                            Color.Black.copy(alpha = 0.55f),
                            RoundedCornerShape(6.dp)
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            item.title,
            color = TvTextPrimary,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (sourceDeleted) {
            Text(
                "来源已删除",
                color = Color(0xFFFBBF24),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1
            )
        }
        val seasonText = Regex("第\\s*[0-9一二三四五六七八九十]+\\s*季")
            .find(item.subText)?.value
            ?: if (item.episodes.size > 1) "共 ${item.episodes.size} 集" else ""
        if (seasonText.isNotBlank()) {
            Text(
                seasonText,
                color = TvTextSecondary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1
            )
        }
    }
}

/** 继续观看卡：横向剧照+季集+真实进度+剩余时间，播放键直续、海报进详情。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvContinueCard(
    entry: TvHistoryEntry,
    posterHeaders: Map<String, String> = emptyMap(),
    posterConfig: TvWebDavConfig = TvWebDavConfig(),
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    onPlay: () -> Unit,
    onDetail: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val active = focused || hovered
    Column(modifier = Modifier.width(216.dp)) {
        Box(
            modifier = modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .graphicsLayer {
                    val sc = if (active) 1.04f else 1f
                    scaleX = sc; scaleY = sc
                    alpha = if (active) 1f else 0.82f
                }
                .clip(RoundedCornerShape(10.dp))
                .background(TvBgSurface.copy(alpha = 0.35f))
                .border(
                    width = if (focused) 1.5.dp else 0.dp,
                    color = if (focused) TvAccentCyan else Color.Transparent,
                    shape = RoundedCornerShape(10.dp)
                )
                .hoverable(interaction)
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) onFocused()
                }
                .combinedClickable(
                    onClick = {
                        if (entry.kind == "library") onDetail() else onPlay()
                    },
                    onLongClick = onPlay
                )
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
                    Modifier.fillMaxSize(), config = posterConfig
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        entry.title.trim().take(2).ifBlank { "影" },
                        color = TvTextSecondary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            // 播放键单独可聚焦直续（与海报进详情分离）。
            var playFocused by remember { mutableStateOf(false) }
            Box(
                modifier = Modifier.align(Alignment.BottomEnd)
                    .padding(8.dp).size(40.dp)
                    .clip(CircleShape)
                    .background(
                        if (playFocused) TvAccentCyan
                        else Color.Black.copy(alpha = 0.55f)
                    )
                    .border(
                        width = if (playFocused) 1.5.dp else 0.dp,
                        color = if (playFocused) Color.White
                            else Color.Transparent,
                        shape = CircleShape
                    )
                    .onFocusChanged { playFocused = it.isFocused }
                    .clickable { onPlay() },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "▶",
                    color = if (playFocused) Color.Black else Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            if (entry.kind == "library" && entry.durationMs > 0L &&
                entry.positionMs > 0L
            ) {
                Box(
                    modifier = Modifier.align(Alignment.BottomStart)
                        .fillMaxWidth().height(4.dp)
                        .background(Color.White.copy(alpha = 0.22f))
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
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            entry.title,
            color = TvTextPrimary,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        val remainText = when {
            entry.kind == "library" && entry.durationMs > 0L &&
                entry.positionMs > 0L -> {
                val remain = (entry.durationMs - entry.positionMs)
                    .coerceAtLeast(0L)
                "看到 ${tvFormatMs(entry.positionMs)} · 剩余 ${tvFormatMs(remain)}"
            }
            entry.kind == "library" && entry.positionMs > 0L ->
                "看到 ${tvFormatMs(entry.positionMs)}"
            entry.kind == "library" -> "影视库"
            else -> "直播频道"
        }
        Text(
            remainText,
            color = TvTextSecondary,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 喜欢频道无框卡：只台标/名称/当前节目，焦点框区分，无卡片边框底板。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvFavChannelCard(
    channel: TvChannelItem,
    epgText: String = "",
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    onClick: () -> Unit,
    onLongClick: () -> Unit = {}
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val active = focused || hovered
    var logo by remember(channel.logoUrl) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(channel.logoUrl) {
        if (channel.logoUrl.isNotBlank()) {
            logo = loadTvChannelLogo(channel.logoUrl, channel.headers)
        }
    }
    Column(
        modifier = modifier.width(176.dp)
            .graphicsLayer {
                val sc = if (active) 1.05f else 1f
                scaleX = sc; scaleY = sc
                alpha = if (active) 1f else 0.85f
            }
            .clip(RoundedCornerShape(12.dp))
            .border(
                width = if (focused) 1.5.dp else 0.dp,
                color = if (focused) TvAccentCyan else Color.Transparent,
                shape = RoundedCornerShape(12.dp)
            )
            .hoverable(interaction)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val bmp = logo
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = channel.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.width(64.dp).height(40.dp)
            )
        } else {
            Text(
                channel.name.trim().take(1).ifBlank { "台" },
                color = TvAccentCyan,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
        }
        Text(
            channel.name,
            color = TvTextPrimary,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (epgText.isNotBlank()) {
            Text(
                epgText,
                color = TvTextSecondary,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}


@Composable
private fun TvMountQrImportScreen(
    onBeginMountImport: (
        (MountImportRequest) -> String?,
        (MountImportSessionInfo) -> Unit
    ) -> Unit,
    onCancelMountImport: () -> Unit,
    onMountReceived: (MountImportRequest) -> String?,
    onClose: () -> Unit
) {
    var session by remember { mutableStateOf<MountImportSessionInfo?>(null) }
    var savedNotice by remember { mutableStateOf("") }
    val backFocus = remember { FocusRequester() }
    fun begin() {
        savedNotice = ""
        session = null
        onBeginMountImport({ request ->
            val error = onMountReceived(request)
            if (error == null) {
                savedNotice = "挂载已保存，正在扫描，返回后在影视库查看"
            }
            error
        }) { info -> session = info }
    }
    LaunchedEffect(Unit) { begin() }
    TvDialogInitialFocus(backFocus)
    DisposableEffect(Unit) {
        onDispose { onCancelMountImport() }
    }
    BackHandler { onClose() }
    Box(
        modifier = Modifier.fillMaxSize()
            .background(Color(0xB80B0E14))
            .tvDialogFocusTrap(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = 32.dp, vertical = 16.dp)
        ) {
            Text(
                "手机扫码管理", color = Color.White, fontSize = 26.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                "手机填写，电视自动接收并扫描",
                color = Color(0xB3FFFFFF), fontSize = 14.sp
            )
            val current = session
            when {
                current == null -> Text(
                    "正在生成二维码...", color = Color(0xB3FFFFFF), fontSize = 14.sp
                )
                !current.ready -> Text(
                    current.errorText ?: "扫码服务未就绪，请检查电视网络后重试",
                    color = Color(0xFFFFC9C9), fontSize = 14.sp
                )
                else -> {
                    var qrBitmap by remember {
                        mutableStateOf<android.graphics.Bitmap?>(null)
                    }
                    LaunchedEffect(current.qrContent) {
                        qrBitmap = tvQrBitmapPeek(current.qrContent)
                            ?: tvQrBitmapCached(current.qrContent)
                    }
                    val qrBmp = qrBitmap
                    if (qrBmp != null) {
                        Box(
                            modifier = Modifier.clip(RoundedCornerShape(16.dp))
                                .background(Color.White)
                                .padding(14.dp)
                        ) {
                            Image(
                                bitmap = qrBmp.asImageBitmap(),
                                contentDescription = "挂载添加二维码",
                                modifier = Modifier.size(196.dp)
                            )
                        }
                    } else {
                        Text(
                            "二维码生成失败，请刷新重试",
                            color = Color(0xFFFFC9C9), fontSize = 14.sp
                        )
                    }
                    current.virtualAddressWarning?.let { warning ->
                        Text(
                            warning, color = Color(0xFFFFD28A), fontSize = 13.sp,
                            modifier = Modifier.widthIn(max = 640.dp)
                        )
                    }
                    Text(
                        "二维码 5 分钟内有效，提交后自动失效；SMB 未接通请改用 WebDAV",
                        color = Color(0x8CFFFFFF), fontSize = 12.sp
                    )
                }
            }
            if (savedNotice.isNotBlank()) {
                Text(savedNotice, color = Color(0xFF6EE7B7), fontSize = 14.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvActionCapsule(
                    "返回", Modifier.focusRequester(backFocus)
                ) { onClose() }
                TvActionCapsule("刷新二维码") { begin() }
            }
        }
    }
}


/** 点播播放设置行：左标签 + 行内横滚 chips（顶层声明，避免本地 Composable 兼容风险）。 */
@Composable
private fun TvVodSettingRow(
    label: String,
    content: @Composable () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            label,
            color = TvTextSecondary,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(72.dp)
        )
        Box(
            modifier = Modifier.weight(1f)
                .horizontalScroll(rememberScrollState())
        ) { content() }
    }
}
