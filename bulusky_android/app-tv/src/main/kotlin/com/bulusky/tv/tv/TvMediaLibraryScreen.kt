@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.bulusky.tv.tv

import android.content.Intent
import com.bulusky.tv.core.LibraryNameRules
import com.bulusky.tv.core.LocalCrashReporter
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items as lazyItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 墙面窗口原始行页大小（6 列网格约 40 行，焦点近尾提前续读）。 */
private const val TV_WALL_PAGE_SIZE = 240

/**
 * 扫描状态进程级持有者：切导航页面 dispose 不取消扫描、不丢进度/墙面。
 * 页面只是观察者；取消只走显式按钮。状态用 Compose MutableState
 * 跨组合存活，作用域独立于页面生命周期。
 */
internal object TvLibraryScanHolder {
    val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.Main
    )
    val items = mutableStateOf<List<TvMediaItem>>(emptyList())
    val statusText = mutableStateOf("正在加载影视库...")
    val isScanning = mutableStateOf(false)
    val selectedId = mutableStateOf<String?>(null)
    val lastFocusedItemId = mutableStateOf<String?>(null)
    var scanJob: Job? = null
    /** 单调显示计数：扫描进度只增不减，切走回来不回退。 */
    var displayCount: Int = 0
    /** 扫描序号：每次真触发递增，日志脱敏只记序号/来源/计数。 */
    var scanSeq: Long = 0
    /** 进页序号：切导航销毁重进才递增，普通重组不递增。 */
    var entrySeq: Long = 0
    var gridIndex: Int = 0
    var gridOffset: Int = 0
}

/** 按堆分档扫描并发：低堆盒子（armeabi-v7a 常见 128-192MB）降并发保命。 */
internal fun tvScanConcurrency(context: android.content.Context): Int {
    val am = context.getSystemService(
        android.content.Context.ACTIVITY_SERVICE
    ) as? android.app.ActivityManager
    val heapMb = am?.memoryClass ?: 128
    return when {
        am?.isLowRamDevice == true || heapMb <= 128 -> 2
        heapMb <= 192 -> 2
        heapMb <= 256 -> 3
        else -> 4
    }
}

/**
 * 影视条目。新增字段全部带默认值（旧构造兼容），只填真实元数据：
 * Emby/Jellyfin/极空间/绿联由服务端字段填充，本地填文件大小，
 * WebDAV 由扫描器填充（未填即空，UI 隐藏，绝不编造）。
 */
data class TvMediaItem(
    val id: String,
    val title: String,
    val category: String,
    val genre: String,
    val region: String,
    val year: String,
    val rating: String,
    val subText: String,
    val posterUrl: String,
    val playUrl: String,
    val updatedAt: Long = 0L,
    val headers: Map<String, String> = emptyMap(),
    val episodes: List<Pair<String, String>> = emptyList(),
    val overview: String = "",
    val cast: String = "",
    val durationMs: Long = 0L,
    val premiereDate: String = "",
    val quality: String = "",
    val fileSizeBytes: Long = 0L,
    val sourceName: String = "",
    val sourceType: String = "",
    val seasonCount: Int = 0
)

private data class TvLocalEntry(
    val docId: String, val name: String, val mime: String,
    val modifiedMs: Long, val sizeBytes: Long
)

internal fun tvFormatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600; val m = (totalSec % 3600) / 60; val sec = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

internal fun tvFormatSize(bytes: Long): String = when {
    bytes <= 0L -> ""
    bytes >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", bytes / 1073741824.0)
    bytes >= 1L shl 20 -> String.format(Locale.US, "%.0f MB", bytes / 1048576.0)
    else -> "${bytes / 1024} KB"
}

/** 真实元数据一行：有才显示，缺失隐藏；来源只显示挂载名与类型，无地址账号。 */
internal fun tvMetaLine(item: TvMediaItem): String = listOf(
    if (item.rating.isNotBlank()) "★ ${item.rating}" else "",
    item.premiereDate.ifBlank { item.year },
    item.category, item.genre, item.region, item.quality,
    if (item.durationMs > 0L) tvFormatMs(item.durationMs) else "",
    tvFormatSize(item.fileSizeBytes),
    when {
        item.seasonCount > 0 && item.episodes.size > 1 ->
            "${item.seasonCount} 季 · 共 ${item.episodes.size} 集"
        item.episodes.size > 1 -> "共 ${item.episodes.size} 集"
        else -> ""
    },
    listOf(item.sourceName, item.sourceType).filter { it.isNotBlank() }
        .distinct().joinToString(" · ")
).filter { it.isNotBlank() && it != "未知" }.distinct().joinToString(" · ")

/**
 * 扫描/刮削异常落盘（与 LocalCrashReporter 同一文件 bulusky_crash.log）：
 * 只写异常类与堆栈帧（类/方法/行号），不写消息正文，防地址凭据入日志。
 */
internal fun tvAppendLibraryErrorLog(
    context: android.content.Context, where: String, e: Throwable
) {
    // v21：走 LocalCrashReporter 轮转+脱敏写入，不再无上限 append。
    // OOM 等 Error 也要留痕：非 Exception 时只记类型名包装，不带消息
    // （消息可能含地址/凭据，且 OOM 时构造大字符串本身有风险）。
    val logged = if (e is Exception) e
        else RuntimeException(e.javaClass.simpleName)
    LocalCrashReporter.append(context.filesDir, "Library $where", logged)
}

/**
 * 播放地址规范键：scheme/host 小写、默认端口剥离、路径百分号
 * 解码并折叠 // 与 ./..、去尾斜杠与片段、查询参数排序且剥离
 * 鉴权类参数（api_key/token 变化不算新条目）。同一文件经编码
 * 变体、默认端口、http/https 升级前地址、重复挂载记录进入库时
 * 此前各成一张卡（9409 重复形态），原始字符串比对去不掉。
 * 路径大小写保留（大小写敏感服务器上是不同文件）。
 */
internal fun tvCanonicalLibraryUrl(rawUrl: String): String {
    val url = rawUrl.trim()
    if (!url.startsWith("http://", true) &&
        !url.startsWith("https://", true)
    ) return url
    val uri = runCatching { URI(url) }.getOrNull() ?: return url
    val host = uri.host?.lowercase() ?: return url
    val scheme = uri.scheme.orEmpty().lowercase()
    val hostForUrl =
        if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
    val isDefaultPort = (scheme == "http" && uri.port == 80) ||
        (scheme == "https" && uri.port == 443)
    val segments = mutableListOf<String>()
    for (seg in TvWebDavConfig.percentDecode(uri.rawPath.orEmpty())
        .split('/')) {
        when (seg) {
            "", "." -> Unit
            ".." -> if (segments.isNotEmpty()) {
                segments.removeAt(segments.lastIndex)
            }
            else -> segments.add(seg)
        }
    }
    val authParams = setOf(
        "api_key", "apikey", "token", "access_token",
        "x-emby-token", "x-mediabrowser-token", "auth"
    )
    val query = uri.rawQuery.orEmpty().split('&')
        .filter { it.isNotEmpty() }
        .filter {
            it.substringBefore('=').lowercase() !in authParams
        }
        .sorted().joinToString("&")
    return buildString {
        append(scheme).append("://").append(hostForUrl)
        if (uri.port > 0 && !isDefaultPort) append(':').append(uri.port)
        append('/').append(segments.joinToString("/"))
        if (query.isNotEmpty()) append('?').append(query)
    }
}

/**
 * 真重复去重：规范播放地址（或整组集地址）相同只留一张卡，
 * 跨挂载记录的同一地址同样合并（同库重复挂载不再双倍上墙）；
 * 鉴权头不同（同服务器不同账号）不合并，防保留错账号条目。
 * 同名但地址不同（不同目录/版本）不合并，宁可多一张不误删。
 * 注：DB 行数（wallTotal）仍含未去重行，窗口内卡片已合并；
 * 完整重扫 SUCCESS 删未见行后计数才收敛（见汇报残留项）。
 */
internal fun tvDedupeLibraryItems(
    list: List<TvMediaItem>
): List<TvMediaItem> {
    val seen = HashSet<String>()
    return list.filter { item ->
        val urls = if (item.episodes.isNotEmpty()) {
            item.episodes.map { tvCanonicalLibraryUrl(it.second) }.sorted()
        } else {
            listOf(tvCanonicalLibraryUrl(item.playUrl))
        }
        if (urls.all { it.isBlank() }) {
            true
        } else {
            val authTag = item.headers.entries
                .firstOrNull { it.key.equals("Authorization", true) }
                ?.value?.hashCode()?.toString().orEmpty()
            seen.add(authTag + "|" + urls.joinToString("|"))
        }
    }
}

/**
 * 静音真实片段预览：约 30 秒循环，从续播点或中段起播；
 * 不写历史、不改续播进度（只读 resumeMs）；失活即停，离开组合即释放。
 */
@Composable
internal fun TvPreviewPlayer(
    playUrl: String,
    headers: Map<String, String>,
    resumeMs: Long,
    active: Boolean,
    modifier: Modifier = Modifier,
    // 与正式播放同口径：绿联自签 verifyCert=false、WebDAV Digest 凭据。
    verifyCert: Boolean = true,
    digestUsername: String = "",
    digestPassword: String = ""
) {
    val context = LocalContext.current
    val player = remember(context) {
        ExoPlayer.Builder(context).build().apply { volume = 0f }
    }
    var windowStartMs by remember(playUrl) { mutableLongStateOf(-1L) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && windowStartMs < 0L) {
                    val duration = player.duration
                    val start = when {
                        resumeMs > 0L -> resumeMs
                        duration > 90_000L -> duration / 3
                        else -> 0L
                    }
                    windowStartMs = start
                    if (start > 0L) player.seekTo(start)
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.stop()
            player.release()
        }
    }
    // 键含全部凭据字段（headers/verifyCert/digestUsername/digestPassword）：
    // 只改密码也要重建数据源，否则预览仍用旧凭据。
    LaunchedEffect(
        playUrl, headers, active, verifyCert, digestUsername, digestPassword
    ) {
        if (!active || playUrl.isBlank()) {
            player.pause()
            return@LaunchedEffect
        }
        windowStartMs = -1L
        // http(s) 走自带数据源（证书开关 + Digest 应答 + 跨 origin 剥头）；
        // content:// 本地 SAF 走默认数据源。
        val dataSourceFactory = if (
            playUrl.startsWith("http://", true) ||
            playUrl.startsWith("https://", true)
        ) {
            androidx.media3.datasource.DataSource.Factory {
                TvPreviewHttpDataSource(
                    verifyCert = verifyCert,
                    digestUsername = digestUsername,
                    digestPassword = digestPassword,
                    defaultHeaders = headers
                )
            }
        } else {
            DefaultDataSource.Factory(
                context, DefaultHttpDataSource.Factory()
            )
        }
        // 预览拉流失败只停预览，绝不让异常冒泡崩掉整页。
        try {
            val source = DefaultMediaSourceFactory(dataSourceFactory)
                .createMediaSource(MediaItem.fromUri(playUrl))
            player.stop()
            player.clearMediaItems()
            player.setMediaSource(source)
            player.volume = 0f
            player.prepare()
            player.playWhenReady = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            runCatching { tvAppendLibraryErrorLog(context, "preview", e) }
            runCatching { player.pause() }
        }
    }
    LaunchedEffect(active, playUrl) {
        while (active && playUrl.isNotBlank()) {
            delay(500L)
            val start = windowStartMs
            if (start >= 0L && player.playbackState != Player.STATE_BUFFERING) {
                val pos = player.currentPosition
                if (pos > start + 30_000L ||
                    player.playbackState == Player.STATE_ENDED
                ) {
                    player.seekTo(start)
                    player.playWhenReady = true
                }
            }
        }
    }
    if (playUrl.isNotBlank()) {
        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = false
                    setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                }
            },
            update = { view -> view.player = player }
        )
    }
}

/** 续看集优先：有续播进度的集 > 第一集；返回 (集名, 地址, 续播位置)。 */
internal fun tvResumeEpisode(
    item: TvMediaItem,
    resumeMsForUrl: (String) -> Long
): Triple<String?, String, Long> {
    if (item.episodes.isEmpty()) {
        return Triple(null, item.playUrl, resumeMsForUrl(item.playUrl))
    }
    val resumed = item.episodes
        .map { (title, url) -> Triple(title, url, resumeMsForUrl(url)) }
        .filter { it.third > 0L }
        .maxByOrNull { it.third }
    if (resumed != null) return resumed
    val first = item.episodes.first()
    return Triple(first.first, first.second, resumeMsForUrl(first.second))
}

@Composable
fun TvMediaLibraryScreen(
    onPlayVideo: (item: TvMediaItem, episodeTitle: String?, playUrl: String, resumeMs: Long) -> Unit,
    onBack: () -> Unit = {},
    initialShowMountManager: Boolean = false,
    securityUnlocked: Boolean = false,
    backRequestTick: Int = 0,
    filmFavoriteIds: Set<String> = emptySet(),
    onToggleFilmFavorite: (TvMediaItem) -> Unit = {},
    onItemsChanged: (List<TvMediaItem>) -> Unit = {},
    resumeMsForUrl: (String) -> Long = { 0L },
    // 扫码添加挂载入口（协调者在主屏接线二维码页）；默认空实现不崩。
    onQrAddMount: () -> Unit = {},
    // 设置页点类型图标直达对应表单：类型名（枚举名或中文/别名），未知忽略。
    initialMountType: String? = null,
    // 设置页点某挂载「编辑」直达其表单（挂载 id，可带 #tick 重复定位）。
    initialEditMountId: String? = null
) {
    val context = LocalContext.current
    val scope = TvLibraryScanHolder.scope

    var mounts by remember { mutableStateOf(TvMountStore.load(context)) }
    var items by TvLibraryScanHolder.items
    var statusText by TvLibraryScanHolder.statusText
    var isScanning by TvLibraryScanHolder.isScanning
    // WebDAV 目录缓存跨扫描复用（ETag/修改时间校验，进程内 LRU）。
    val webDavDirCache = TvWebDavSharedCache.cache
    var showMountManager by remember { mutableStateOf(initialShowMountManager) }
    var editingMount by remember { mutableStateOf<TvMount?>(null) }
    var diagnosticMount by remember { mutableStateOf<TvMount?>(null) }
    // 本地挂载重新选择目录的目标（null=新增）；改名目标同理。
    var localReselectTarget by remember { mutableStateOf<TvMount?>(null) }
    var localRenameTarget by remember { mutableStateOf<TvMount?>(null) }
    var episodeItem by remember { mutableStateOf<TvMediaItem?>(null) }
    var detailItem by remember { mutableStateOf<TvMediaItem?>(null) }
    var menuItem by remember { mutableStateOf<TvMediaItem?>(null) }
    var selectedId by TvLibraryScanHolder.selectedId
    var previewId by remember { mutableStateOf<String?>(null) }
    var lastFocusedItemId by TvLibraryScanHolder.lastFocusedItemId
    // 扫描结束后不自动恢复预览：必须等用户把焦点移到另一张卡，
    // 避免没动遥控器时突然拉流。焦点恢复到同一张卡不解除阻断。
    var previewBlockedAfterScan by remember { mutableStateOf(false) }
    var focusIdWhenScanBlocked by remember { mutableStateOf<String?>(null) }
    val cardFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val initialFocus = remember { FocusRequester() }
    val gridState = rememberLazyGridState(
        TvLibraryScanHolder.gridIndex, TvLibraryScanHolder.gridOffset
    )
    LaunchedEffect(gridState) {
        snapshotFlow {
            gridState.firstVisibleItemIndex to
                gridState.firstVisibleItemScrollOffset
        }.collect { (i, o) ->
            TvLibraryScanHolder.gridIndex = i
            TvLibraryScanHolder.gridOffset = o
        }
    }
    var overlayWasOpen by remember { mutableStateOf(false) }
    // 墙面窗口读：打开只解密首窗（240 行原始行），焦点近尾再
    // 从 SQLite 读下一窗追加，整库不进内存。wallWindowed=true
    // 时 items 只是已加载窗口、不是全量：绝不经 onItemsChanged
    // 冒充全量喂主屏搜索/收藏（主屏进搜索/收藏页自有全量缓存
    // 加载），也绝不整表 save（会误删未加载行，见 removeMount）。
    // 扫描开始时先从 DB 补齐全量种子再合并（扫描合并/落盘需要
    // 全量旧墙），扫完本会话保留全量，下次打开重新窗口读。
    var wallWindowed by remember { mutableStateOf(false) }
    var wallHasMore by remember { mutableStateOf(false) }
    var wallDbOffset by remember { mutableStateOf(0) }
    var wallTotal by remember { mutableStateOf(0) }
    var wallLoadingMore by remember { mutableStateOf(false) }
    // 窗口代次：扫描/挂载变更使在途窗口读作废，迟到结果不回填。
    var wallGeneration by remember { mutableStateOf(0) }

    fun handleLibraryBack() {
        when {
            menuItem != null -> menuItem = null
            diagnosticMount != null -> diagnosticMount = null
            localRenameTarget != null -> localRenameTarget = null
            editingMount != null -> editingMount = null
            episodeItem != null -> episodeItem = null
            detailItem != null -> detailItem = null
            showMountManager -> showMountManager = false
            else -> onBack()
        }
    }
    val overlayOpen = menuItem != null || editingMount != null || episodeItem != null ||
        detailItem != null || showMountManager || diagnosticMount != null ||
        localRenameTarget != null
    LaunchedEffect(overlayOpen) {
        if (overlayOpen) {
            overlayWasOpen = true
        } else if (overlayWasOpen) {
            overlayWasOpen = false
            delay(60L)
            val target = lastFocusedItemId?.let { cardFocusRequesters[it] }
            val restored = target != null &&
                runCatching { target.requestFocus() }.isSuccess
            if (!restored) {
                val first = items.firstOrNull()?.id
                    ?.let { cardFocusRequesters[it] }
                val okFirst = first != null &&
                    runCatching { first.requestFocus() }.isSuccess
                if (!okFirst) runCatching { initialFocus.requestFocus() }
            }
        }
    }
    BackHandler { handleLibraryBack() }
    val initialBackTick = remember { backRequestTick }
    LaunchedEffect(backRequestTick) {
        if (backRequestTick > initialBackTick) handleLibraryBack()
    }
    var initialCacheLoaded by remember { mutableStateOf(false) }
    // 上次缓存是否完整扫描保存（决定自动增量策略与单挂载保存口径）。
    var cacheComplete by remember { mutableStateOf(false) }
    LaunchedEffect(items, isScanning, wallWindowed) {
        // 初始缓存加载后空墙也同步主屏（停用/删除撤墙不残留主屏）。
        // 窗口模式 items 不是全量：不发布，主屏搜索/收藏自有
        // 全量缓存加载（进页触发），发布窗口会截断搜索结果。
        // 扫描期冻结：不向主屏发布全量（主屏全量缓存+墙面双驻留
        // 是 OOM 叠加项），扫完窗口重读后主屏按需自载。
        if (!isScanning && !wallWindowed &&
            (items.isNotEmpty() || initialCacheLoaded)
        ) {
            onItemsChanged(items)
        }
        // 窗口模式只 enrich/enqueue 已加载窗口，未滚到的条目续读
        // 追加后由本效应补齐，不为刮削把整库拉进内存。
        // 扫描期间不做全量 enrich/enqueue：publish 每批都触发全表映射+
        // 入队检查会挤占主线程，遥控按键排队表现为焦点卡死；扫完
        // isScanning 翻转后本效应重跑，一次补齐。防抖合并连续 publish。
        if (items.isEmpty() || isScanning) return@LaunchedEffect
        delay(800L)
        try {
            val snapshot = items
            val enriched = withContext(Dispatchers.Default) {
                snapshot.map { TvMetadataScraper.enrich(context, it) }
            }
            if (enriched != snapshot) {
                // 期间墙面又变了就不覆盖新墙，下一轮效应再合并。
                if (items == snapshot) items = enriched
            } else {
                withContext(Dispatchers.Default) {
                    TvMetadataScraper.enqueue(context, snapshot)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            runCatching { tvAppendLibraryErrorLog(context, "enrich", e) }
        }
    }
    // 刮削新结果到达：重新合并上墙；空集表示整库重刮请求，重新入队。
    val latestItems by rememberUpdatedState(items)
    DisposableEffect(Unit) {
        TvMetadataScraper.onResultsUpdated = { _ ->
            if (!isScanning) scope.launch {
                // 刮削回调节流：批量结果连续到达时只合并最后一轮，
                // 映射移出主线程，异常隔离不崩页。
                delay(600L)
                try {
                    val current = latestItems
                    if (current.isNotEmpty()) {
                        val enriched = withContext(Dispatchers.Default) {
                            current.map {
                                TvMetadataScraper.enrich(context, it)
                            }
                        }
                        if (enriched != current && latestItems == current) {
                            items = enriched
                        }
                        withContext(Dispatchers.Default) {
                            TvMetadataScraper.enqueue(context, enriched)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    runCatching {
                        tvAppendLibraryErrorLog(context, "scrape-callback", e)
                    }
                }
            }
        }
        onDispose { TvMetadataScraper.onResultsUpdated = null }
    }

    fun persistMounts(next: List<TvMount>) {
        // 加载失败守卫在 TvMountStore.save 内（空列表不覆盖原记录）；
        // 旧单 WebDAV 配置只在 save 回读校验通过后由 store 清理，
        // 这里禁止无条件清。保存失败回滚到落盘列表，不假装已保存。
        if (TvMountStore.save(context, next)) {
            mounts = next
        } else {
            mounts = TvMountStore.load(context)
            statusText = tvSanitizeStatus(
                null, TvMountStore.lastSaveError ?: "挂载记录保存失败，旧记录已保留"
            )
        }
    }

    fun mountIdOf(item: TvMediaItem): String =
        item.id.removePrefix("mount:").substringBefore(':')

    /** 条目所属挂载的海报回源配置：WebDAV 带真实凭据，其余带 origin+证书开关。 */
    fun posterConfigFor(item: TvMediaItem): TvWebDavConfig {
        val mount = mounts.firstOrNull { it.id == mountIdOf(item) }
            ?: return TvWebDavConfig()
        return if (mount.type == TvMountType.WEBDAV) {
            mount.toWebDavConfig()
        } else {
            TvWebDavConfig(serverUrl = mount.serverUrl, verifyCert = mount.verifyCert)
        }
    }

    /** 应用一窗读结果（首窗/挂载变更后重读首窗共用）。 */
    fun applyWallWindow(window: TvLibraryCache.TvLibraryWindow) {
        items = window.items
        wallDbOffset = window.nextOffset
        wallTotal = window.total
        wallHasMore = window.hasMore
        wallWindowed = window.hasMore
        wallLoadingMore = false
    }

    /**
     * 焦点近尾续读下一窗并追加（已有卡位置/焦点不动，新卡只
     * 追加在后）。代次或偏移已变（扫描/挂载变更插队）则丢弃
     * 迟到结果；追加按 id 去重，网格 key 不冲突。
     */
    fun loadMoreWall() {
        if (!wallWindowed || !wallHasMore || wallLoadingMore ||
            isScanning
        ) {
            return
        }
        val generation = wallGeneration
        val offset = wallDbOffset
        val mountsSnapshot = mounts
        wallLoadingMore = true
        scope.launch {
            try {
                val window = TvLibraryCache.loadWindow(
                    context, mountsSnapshot, offset, TV_WALL_PAGE_SIZE
                )
                if (generation == wallGeneration &&
                    offset == wallDbOffset && !isScanning
                ) {
                    val knownIds = items.map { it.id }.toHashSet()
                    items = items + window.items.filter {
                        knownIds.add(it.id)
                    }
                    wallDbOffset = window.nextOffset
                    wallTotal = window.total
                    wallHasMore = window.hasMore
                    wallWindowed = window.hasMore
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                runCatching {
                    tvAppendLibraryErrorLog(context, "wall-load-more", e)
                }
            } finally {
                if (generation == wallGeneration) {
                    wallLoadingMore = false
                }
            }
        }
    }

    /**
     * 单挂载撤墙（停用/删除）：内存先撤卡，DB 只删该挂载行。
     * 窗口模式下随后重读首窗（偏移已变，旧窗口作废），并向
     * 主屏发空集失效信号——主屏进搜索/收藏页会按新挂载集
     * 重新全量加载，绝不拿窗口冒充全量、也不留已删挂载残影。
     * 全量模式下过滤后的 items 本就是全量，效应照常同步主屏。
     */
    fun removeMountFromWall(
        mountsBefore: List<TvMount>, next: List<TvMount>,
        mountId: String
    ) {
        items = items.filter { mountIdOf(it) != mountId }
        if (!wallWindowed) {
            scope.launch {
                TvLibraryCache.removeMount(
                    context, mountsBefore, next, mountId, cacheComplete
                )
            }
            return
        }
        wallGeneration++
        val generation = wallGeneration
        wallHasMore = false
        wallLoadingMore = false
        onItemsChanged(emptyList())
        scope.launch {
            try {
                TvLibraryCache.removeMount(
                    context, mountsBefore, next, mountId, cacheComplete
                )
                val window = TvLibraryCache.loadWindow(
                    context, next, 0, TV_WALL_PAGE_SIZE
                )
                if (generation == wallGeneration && !isScanning) {
                    applyWallWindow(window)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                runCatching {
                    tvAppendLibraryErrorLog(context, "wall-remove-mount", e)
                }
            }
        }
    }

    /**
     * 增量扫描：先显示缓存，逐挂载/逐页更新上墙，进度可见可取消；
     * 单挂载重扫只替换该挂载结果。WebDAV 走 scanIncremental 边扫边上墙
     * （批次回调切主线程 + 进度），目录缓存复用，探测路径自动填回保存。
     */
    fun triggerScan(
        targets: List<TvMount> = mounts,
        onlyMountId: String? = null,
        // 手动刷新=true：WebDAV 不读目录缓存真全量；自动增量=false。
        fullRefresh: Boolean = false,
        // 触发源（auto-entry/manual/mount-change/pending-retry），
        // 只入脱敏日志，定位重复扫描是哪一层触发。
        source: String = "manual"
    ) {
        val enabled = targets.filter {
            it.enabled && (onlyMountId == null || it.id == onlyMountId)
        }
        if (enabled.isEmpty()) {
            statusText = if (targets.isEmpty()) {
                "尚未挂载影视库，可扫码添加或手动添加"
            } else "挂载已停用，可在挂载管理中启用"
            if (onlyMountId == null) {
                // 全部停用/删除即撤墙，不留旧墙冒充。
                wallGeneration++
                wallWindowed = false
                wallHasMore = false
                wallDbOffset = 0
                wallTotal = 0
                wallLoadingMore = false
                items = emptyList()
            }
            return
        }
        // 全局单扫描锁：与主屏扫描互斥，防并发快照互相覆盖。
        val gateToken = TvMountScanGate.tryAcquire()
        if (gateToken == null) {
            // 锁被主屏扫描占用：登记待扫并轮询重发，请求不丢失；
            // 旧逻辑直接返回，缓存为空时影视库永久停在空墙。
            statusText = "正在扫描挂载，请稍候"
            if (TvMountScanGate.markPending()) {
                scope.launch {
                    var waitedMs = 0L
                    while (TvMountScanGate.isRunning() && waitedMs < 600_000L) {
                        delay(1_000L)
                        waitedMs += 1_000L
                    }
                    TvMountScanGate.clearPending()
                    if (!TvMountScanGate.isRunning()) {
                        triggerScan(
                            targets, onlyMountId, fullRefresh,
                            source = "pending-retry:$source"
                        )
                    }
                }
            }
            return
        }
        if (fullRefresh) TvLibraryScanHolder.displayCount = 0
        val scanId = ++TvLibraryScanHolder.scanSeq
        android.util.Log.i(
            "BuluskyScan",
            "scanId=$scanId start source=$source " +
                "full=$fullRefresh only=${onlyMountId != null} " +
                "mounts=${enabled.size}"
        )
        TvLibraryScanHolder.scanJob = scope.launch {
            isScanning = true
            // 扫描内存瘦身（v28）：刮削暂停、海报位图缓存释放、
            // 目录缓存禁止整库序列化；墙面冻结只留首窗，绝不
            // 再把全量旧墙种子读进内存合并（几万部双驻留 OOM）。
            // 条目真相在 SQLite，批次流式落库+seen 集收尾，
            // 扫完重读首窗上墙。
            TvMetadataScraper.scanActive = true
            TvWebDavSharedCache.scanActive = true
            // 扫描一开始就落盘标未完成：进程被杀/断电后下次打开
            // 不会把半成品误判为完整新鲜而永不续扫。终态
            // markScanMeta 再按真实结果推进完整性。
            runCatching {
                TvLibraryCache.markPartial(
                    context, TvMountStore.load(context)
                )
            }
            wallGeneration++
            if (items.size > TV_WALL_PAGE_SIZE) {
                items = items.take(TV_WALL_PAGE_SIZE)
                if (selectedId != null &&
                    items.none { it.id == selectedId }
                ) {
                    selectedId = items.firstOrNull()?.id
                }
            }
            wallWindowed = true
            wallHasMore = false
            wallLoadingMore = false
            var seedIncomplete = false
            // 全量扫描只保留启用挂载的旧墙（停用/已删撤墙）；
            // 单挂载重扫保留其他挂载墙面。
            val enabledIds = enabled.map { it.id }.toSet()
            val byMount = items.groupBy { mountIdOf(it) }
                .filterKeys { onlyMountId != null || it in enabledIds }
                .toMutableMap()
            val oldWall = byMount.mapValues { it.value.toList() }
            val scanMounts = mounts
            var lastProgressMs = 0L
            val errors = mutableListOf<String>()
            val partialWarnings = mutableListOf<String>()
            var anyFailedOrPartial = false
            var lastPublishMs = 0L
            // 扫描中稳定顺序：已上墙条目位置不动，新条目追加在后；
            // 每批按 updatedAt 重排会让焦点卡在遥控下漂移/丢失，
            // 表现为方向键失效。全部扫完才 final 一次排序。
            var lastPartialSaveMs = 0L
            var partialSaveJob: Job? = null
            // 增量合并：新扫条目按 id 覆盖旧条目，旧条目保留；
            // 已删除条目只在该挂载完整扫描 SUCCESS 整表替换时移除，
            // partial/失败/扫描中途绝不让墙面数量回退从头涨。
            fun mergeMountItems(
                mountId: String, fresh: List<TvMediaItem>
            ): List<TvMediaItem> {
                val byId = LinkedHashMap<String, TvMediaItem>()
                oldWall[mountId].orEmpty().forEach { byId[it.id] = it }
                fresh.forEach { byId[it.id] = it }
                return byId.values.toList()
            }
            // 冻结墙面：扫描中 publish 不上墙、不合并、不落盘，
            // 只更新进度文案；终态重读 DB 首窗一次上墙。
            fun publish(final: Boolean = false) {
                if (!final) return
                if (!TvMountScanGate.isCurrent(gateToken)) return
                lastPublishMs = System.currentTimeMillis()
            }
            suspend fun publishFinalWindow() {
                if (!TvMountScanGate.isCurrent(gateToken)) return
                try {
                    val window = TvLibraryCache.loadWindow(
                        context, TvMountStore.load(context),
                        0, TV_WALL_PAGE_SIZE
                    )
                    applyWallWindow(window)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    runCatching {
                        tvAppendLibraryErrorLog(context, "wall-final", e)
                    }
                }
            }
            fun publishThrottled() { publish() }
            // recordScan 只合并 lastScan 到最新落盘列表，防旧快照覆盖并发改动。
            fun recordScan(mount: TvMount, ok: Boolean, message: String) {
                val merged = try {
                    tvRecordMountScan(context, mount.id, message, mount)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    runCatching {
                        tvAppendLibraryErrorLog(context, "record-scan", e)
                    }
                    null
                }
                if (merged != null) {
                    mounts = merged
                } else {
                    statusText = tvSanitizeStatus(
                        null,
                        TvMountStore.lastSaveError ?: "挂载记录保存失败，旧记录已保留"
                    )
                }
                if (!ok) {
                    errors.add(
                        "${mount.displayName()}：" +
                            tvSanitizeStatus(mount, message)
                    )
                }
            }
            try {
                // 目录缓存跨重启载入后再扫，ETag 增量校验才生效。
                TvWebDavSharedCache.ensureLoaded(context)
                for (mount in enabled) {
                    if (!TvMountScanGate.isCurrent(gateToken)) break
                    statusText = "${mount.displayName()}：正在扫描，已显示 ${items.size} 部"
                    try {
                    when (mount.type) {
                        TvMountType.WEBDAV -> {
                            fun mapWebDavItems(
                                list: List<TvMediaItem>
                            ): List<TvMediaItem> = list.map {
                                it.copy(
                                    id = "mount:${mount.id}:${it.id}",
                                    sourceName = it.sourceName
                                        .ifBlank { mount.displayName() },
                                    sourceType = it.sourceType
                                        .ifBlank { mount.type.label }
                                )
                            }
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
                                forceRefresh = fullRefresh,
                                retainItems = false
                            ) { batch, progress ->
                                // 同步落库形成背压：不 launch 排队积压
                                // 批次、不合并墙面，墙面冻结只报进度。
                                if (batch.isNotEmpty()) {
                                    val mappedBatch = mapWebDavItems(batch)
                                    try {
                                        TvLibraryCache
                                            .upsertStreamingBatchSync(
                                                context, scanMounts,
                                                mappedBatch,
                                                progress.foundItems,
                                                seenMountId = mount.id
                                            )
                                    } catch (e: Throwable) {
                                        runCatching {
                                            tvAppendLibraryErrorLog(
                                                context, "stream-upsert", e
                                            )
                                        }
                                        throw e
                                    }
                                }
                                val nowMs = System.currentTimeMillis()
                                if (nowMs - lastProgressMs >= 2_000L) {
                                    lastProgressMs = nowMs
                                    scope.launch {
                                        if (TvMountScanGate
                                                .isCurrent(gateToken)
                                        ) {
                                            TvLibraryScanHolder.displayCount =
                                                maxOf(
                                                    TvLibraryScanHolder.displayCount,
                                                    progress.foundItems
                                                )
                                            statusText =
                                                "${mount.displayName()}：正在扫描，" +
                                                "本轮已扫 ${progress.scannedDirs} 个目录，" +
                                                "已发现 ${TvLibraryScanHolder.displayCount} 部"
                                        }
                                    }
                                }
                            }
                            // FAILED/PARTIAL 保旧行；SUCCESS 删未见行。
                            if (result.status !=
                                TvWebDavScanStatus.SUCCESS
                            ) {
                                anyFailedOrPartial = true
                            }
                            try {
                                TvLibraryCache.finishStreamingMount(
                                    context, mount.id,
                                    success = result.status ==
                                        TvWebDavScanStatus.SUCCESS
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                runCatching {
                                    tvAppendLibraryErrorLog(
                                        context, "stream-finish", e
                                    )
                                }
                            }
                            var effectiveMount = mount
                            if (result.resolvedPath.isNotBlank() &&
                                result.resolvedPath.trimEnd('/') !=
                                mount.path.trimEnd('/')
                            ) {
                                val resolved = mount.toWebDavConfig()
                                    .withResolvedPath(result.resolvedPath)
                                effectiveMount = mount.copy(
                                    serverUrl = resolved.serverUrl,
                                    path = resolved.path,
                                    username = mount.username
                                        .ifBlank { resolved.username },
                                    password = mount.password
                                        .ifEmpty { resolved.password }
                                )
                                // 探测路径合并到最新落盘列表，不整表覆盖。
                                val latest = TvMountStore.load(context)
                                val next = latest.map {
                                    if (it.id == mount.id) {
                                        it.copy(
                                            serverUrl = effectiveMount.serverUrl,
                                            path = effectiveMount.path,
                                            username = effectiveMount.username,
                                            password = effectiveMount.password
                                        )
                                    } else it
                                }
                                if (TvMountStore.save(context, next)) {
                                    mounts = next
                                }
                            }
                            val diagnostic = result.diagnostic
                            val partialNotes = mutableListOf<String>()
                            if (result.truncatedByLimit) {
                                partialNotes.add("已达扫描上限，结果可能不完整")
                            }
                            if (result.failedDirs > 0) {
                                partialNotes.add(
                                    "${result.failedDirs} 个目录读取失败，结果可能不完整"
                                )
                            }
                            if (result.xmlErrorCount > 0) {
                                partialNotes.add(
                                    "${result.xmlErrorCount} 个目录数据无法解析"
                                )
                            }
                            result.firstFailure?.takeIf {
                                partialNotes.isNotEmpty()
                            }?.let { partialNotes.add(it.message) }
                            if (result.status == TvWebDavScanStatus.PARTIAL &&
                                partialNotes.isEmpty()
                            ) {
                                partialNotes.add("结果可能不完整")
                            }
                            if (partialNotes.isNotEmpty() &&
                                result.status != TvWebDavScanStatus.FAILED
                            ) {
                                partialWarnings.add(
                                    "${mount.displayName()}：" +
                                        partialNotes.joinToString("；")
                                )
                            }
                            recordScan(
                                effectiveMount,
                                result.status != TvWebDavScanStatus.FAILED,
                                when (result.status) {
                                    TvWebDavScanStatus.FAILED ->
                                        diagnostic.message.ifBlank {
                                            "扫描失败，已保留上次结果"
                                        }
                                    TvWebDavScanStatus.PARTIAL ->
                                        "已扫描 ${result.foundItems} 部（" +
                                            partialNotes.joinToString("；") + "）"
                                    TvWebDavScanStatus.SUCCESS ->
                                        "已扫描 ${result.foundItems} 部"
                                }
                            )
                        }
                        TvMountType.EMBY, TvMountType.JELLYFIN,
                        TvMountType.FEINIU, TvMountType.ZSPACE, TvMountType.UGREEN -> {
                            var active = mount
                            if (active.token.isBlank() || active.userId.isBlank()) {
                                val (loggedIn, loginMsg) =
                                    TvMediaServerClient.login(active, context)
                                if (loggedIn == null) {
                                    anyFailedOrPartial = true
                                    publish()
                                    recordScan(mount, false, loginMsg)
                                    continue
                                }
                                active = loggedIn
                                tvPersistUpdatedMount(context, active)?.let {
                                    mounts = it
                                }
                            }
                            TvLibraryCache.beginStreamingScan(
                                context, mount.id
                            )
                            val result =
                                TvMediaServerClient.fetchLibraryStructured(
                                    active,
                                    context = context,
                                    onMountUpdated = { updated ->
                                        // 401 自动重登新令牌合并落盘。
                                        tvPersistUpdatedMount(context, updated)
                                            ?.let { mounts = it }
                                    }
                                ) { batch ->
                                    if (TvMountScanGate.isCurrent(gateToken)) {
                                        // 落库异常必须上抛走单挂载失败
                                        // 收尾，吞掉后按 SUCCESS 删未见
                                        // 行会误删旧行。
                                        TvLibraryCache
                                            .upsertStreamingBatchSync(
                                                context, scanMounts,
                                                batch, 0,
                                                seenMountId = mount.id
                                            )
                                        statusText =
                                            "${mount.displayName()}：正在扫描"
                                    }
                                }
                            result.updatedMount?.let { updated ->
                                tvPersistUpdatedMount(context, updated)?.let {
                                    mounts = it
                                }
                            }
                            when (result.status) {
                                TvLibraryFetchStatus.FAILED -> {
                                    anyFailedOrPartial = true
                                }
                                TvLibraryFetchStatus.PARTIAL -> {
                                    anyFailedOrPartial = true
                                    partialWarnings.add(
                                        "${mount.displayName()}：结果不完整" +
                                            (result.message?.let {
                                                "（${tvSanitizeStatus(mount, it)}）"
                                            } ?: "")
                                    )
                                }
                                TvLibraryFetchStatus.SUCCESS -> Unit
                            }
                            runCatching {
                                TvLibraryCache.finishStreamingMount(
                                    context, mount.id,
                                    success = result.status ==
                                        TvLibraryFetchStatus.SUCCESS
                                )
                            }
                            recordScan(
                                mount,
                                result.status != TvLibraryFetchStatus.FAILED,
                                when (result.status) {
                                    TvLibraryFetchStatus.FAILED ->
                                        result.message ?: "扫描失败，已保留上次结果"
                                    TvLibraryFetchStatus.PARTIAL ->
                                        "已扫描 ${result.items.size} 部（结果不完整）"
                                    TvLibraryFetchStatus.SUCCESS ->
                                        "已扫描 ${result.items.size} 部"
                                }
                            )
                        }
                        TvMountType.LOCAL -> {
                            // 权限失效分类：无持久授权时引导重新授权，保留旧墙。
                            val hasGrant = runCatching {
                                context.contentResolver.persistedUriPermissions
                                    .any {
                                        it.uri.toString() == mount.serverUrl &&
                                            it.isReadPermission
                                    }
                            }.getOrDefault(false)
                            val rootReadable = hasGrant && runCatching {
                                val treeUri = Uri.parse(mount.serverUrl)
                                val rootDocId =
                                    DocumentsContract.getTreeDocumentId(treeUri)
                                val rootUri = DocumentsContract
                                    .buildDocumentUriUsingTree(treeUri, rootDocId)
                                context.contentResolver.query(
                                    rootUri,
                                    arrayOf(
                                        DocumentsContract.Document
                                            .COLUMN_DOCUMENT_ID
                                    ),
                                    null, null, null
                                )?.use { it.moveToFirst() } == true
                            }.getOrDefault(false)
                            if (!rootReadable) {
                                anyFailedOrPartial = true
                                publish()
                                recordScan(
                                    mount, false,
                                    "本地目录授权已失效，请在挂载管理中重新选择目录授权"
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
                                            context, scanMounts,
                                            batch, 0,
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
                            if (localTruncated) {
                                partialWarnings.add(
                                    "${mount.displayName()}：" +
                                        "目录数已达安全上限，结果可能不完整"
                                )
                            }
                            recordScan(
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
                            val diagnostic = TvSmbProbe.probeDiagnostic(mount)
                            // SMB 未接通：保留旧墙，不假装扫描成功，不写缓存。
                            anyFailedOrPartial = true
                            publish()
                            recordScan(
                                mount, false,
                                if (diagnostic.isError) {
                                    "未接通：仅协议探测；${diagnostic.message}"
                                } else {
                                    "未接通：仅协议探测；${diagnostic.message}"
                                }
                            )
                        }
                    }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // 单挂载异常隔离（含 OOM 等 Error：catch Exception
                        // 接不住，几万部扫描内存峰值会直接闪退）：保留该挂载旧墙、如实报错、
                        // 继续扫其他挂载，绝不整页崩溃退出。
                        runCatching {
                            tvAppendLibraryErrorLog(context, "scan-mount", e)
                        }
                        anyFailedOrPartial = true
                        runCatching {
                            TvLibraryCache.finishStreamingMount(
                                context, mount.id, success = false
                            )
                        }
                        runCatching {
                            recordScan(
                                mount, false,
                                "扫描异常，已保留上次结果（日志已落盘）"
                            )
                        }
                    }
                }
                // 终态只推进元数据并重读首窗，绝不整表 save。
                TvWebDavSharedCache.scanActive = false
                try {
                    TvWebDavSharedCache.flush(context)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    runCatching {
                        tvAppendLibraryErrorLog(context, "dir-cache-flush", e)
                    }
                }
                if (TvMountScanGate.isCurrent(gateToken)) {
                    val nowComplete = !anyFailedOrPartial &&
                        !seedIncomplete &&
                        (onlyMountId == null || cacheComplete)
                    try {
                        withContext(Dispatchers.IO) {
                            TvLibraryCache.markScanMeta(
                                context, TvMountStore.load(context),
                                complete = nowComplete
                            )
                        }
                        cacheComplete = nowComplete
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        runCatching {
                            tvAppendLibraryErrorLog(context, "cache-meta", e)
                        }
                    }
                    publishFinalWindow()
                }
                val baseStatus = when {
                    errors.isNotEmpty() && items.isNotEmpty() ->
                        "已显示 $wallTotal 部影片；部分挂载失败（保留上次结果）：" +
                            errors.first()
                    errors.isNotEmpty() -> errors.first()
                    partialWarnings.isNotEmpty() ->
                        "已扫描 $wallTotal 部影片；${partialWarnings.first()}"
                    items.isNotEmpty() ->
                        "已扫描 $wallTotal 部影片（${enabled.size} 个挂载）"
                    else -> "已连通，但挂载中未发现视频文件"
                }
                statusText = TvMountStore.lastLoadError?.let { loadError ->
                    "$loadError；$baseStatus"
                } ?: baseStatus
            } catch (e: CancellationException) {
                statusText = "扫描已取消（保留已扫结果）"
                withContext(NonCancellable) {
                    try {
                        TvWebDavSharedCache.scanActive = false
                        withContext(Dispatchers.IO) {
                            TvLibraryCache.markScanMeta(
                                context, TvMountStore.load(context),
                                complete = false
                            )
                        }
                        cacheComplete = false
                        TvWebDavSharedCache.flush(context)
                    } catch (ignored: Throwable) {
                        runCatching {
                            tvAppendLibraryErrorLog(
                                context, "cache-cancel-meta", ignored
                            )
                        }
                    }
                }
                throw e
            } catch (e: Throwable) {
                // 扫描兜底：任何未预期异常（含 OOM Error）只报错保留
                // 墙面，不崩溃退出，
                // 不报成功；日志落盘供下次定位。
                runCatching { tvAppendLibraryErrorLog(context, "scan", e) }
                statusText = if (e is OutOfMemoryError) {
                    "扫描内存不足已停止，已显示 ${items.size} 部" +
                        "（保留已扫结果，请重新打开影视库续扫）"
                } else {
                    "扫描异常，已显示 ${items.size} 部" +
                        "（保留已扫结果，日志已落盘）"
                }
            } finally {
                android.util.Log.i(
                    "BuluskyScan",
                    "scanId=$scanId end source=$source " +
                        "failedOrPartial=$anyFailedOrPartial " +
                        "errors=${errors.size}"
                )
                isScanning = false
                TvMetadataScraper.scanActive = false
                TvWebDavSharedCache.scanActive = false
                TvMountScanGate.release(gateToken)
            }
        }
    }

    /**
     * 换目录/换凭据后重扫单挂载：先删该挂载 DB 行再扫描，
     * 否则窗口模式扫描种子会把旧账号/旧目录条目读回旧墙。
     * 窗口模式先重读首窗使窗口有效（扫描被锁排队时墙面仍可
     * 续读），再触发扫描补齐全量种子。
     */
    fun removeMountThenScan(
        mountsBefore: List<TvMount>, next: List<TvMount>,
        mountId: String
    ) {
        items = items.filter { mountIdOf(it) != mountId }
        wallGeneration++
        val generation = wallGeneration
        wallHasMore = false
        wallLoadingMore = false
        if (wallWindowed) onItemsChanged(emptyList())
        scope.launch {
            try {
                TvLibraryCache.removeMount(
                    context, mountsBefore, next, mountId, cacheComplete
                )
                if (wallWindowed && generation == wallGeneration) {
                    applyWallWindow(
                        TvLibraryCache.loadWindow(
                            context, next, 0, TV_WALL_PAGE_SIZE
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                runCatching {
                    tvAppendLibraryErrorLog(context, "wall-remove-scan", e)
                }
            }
            if (generation == wallGeneration) {
                triggerScan(next, onlyMountId = mountId)
            }
        }
    }

    val localDirLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        val reselect = localReselectTarget
        localReselectTarget = null
        if (uri != null) {
            val granted = runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                // 回读校验：持久授权真落盘才保存，失败不保存不毁旧记录。
                context.contentResolver.persistedUriPermissions.any {
                    it.uri == uri && it.isReadPermission
                }
            }.getOrDefault(false)
            if (!granted) {
                statusText = "目录授权未生效，未保存；请重新选择目录并允许访问"
                showMountManager = true
                return@rememberLauncherForActivityResult
            }
            val duplicate = mounts.firstOrNull {
                it.type == TvMountType.LOCAL &&
                    it.serverUrl == uri.toString() &&
                    it.id != reselect?.id
            }
            if (duplicate != null) {
                statusText = "该本地目录已挂载（${duplicate.displayName()}），未重复添加"
                showMountManager = true
                return@rememberLauncherForActivityResult
            }
            if (reselect != null) {
                // 重新选择目录：保留挂载 id/名称，只换 SAF URI；
                // 旧目录 DB 行先删再扫，种子不复活旧条目。
                val mountsBefore = mounts
                val next = mounts.map {
                    if (it.id == reselect.id) {
                        it.copy(serverUrl = uri.toString(), path = "")
                    } else it
                }
                persistMounts(next)
                showMountManager = false
                removeMountThenScan(mountsBefore, next, reselect.id)
            } else {
                val mount = TvMount(
                    type = TvMountType.LOCAL, name = "本地影片",
                    serverUrl = uri.toString(), path = ""
                )
                val next = mounts + mount
                persistMounts(next)
                showMountManager = false
                triggerScan(next, onlyMountId = mount.id)
            }
        }
    }

    fun openAddForm(type: TvMountType) {
        if (type == TvMountType.LOCAL) {
            localDirLauncher.launch(null)
        } else {
            editingMount = TvMount(type = type, path = type.defaultPath)
        }
    }

    LaunchedEffect(Unit) {
        val entryId = ++TvLibraryScanHolder.entrySeq
        android.util.Log.i("BuluskyScan", "library-entry entryId=$entryId scanning=${TvLibraryScanHolder.isScanning.value}")
        TvMediaServerClient.bindContext(context)
        TvWebDavSharedCache.bind(context)
        // 旧单 WebDAV 配置只在挂载 save 回读校验通过后由 store 清理，
        // 进页面禁止无条件清（迁移未落盘时会丢旧配置）。
        // 打开先上缓存墙；自动扫描策略克制，禁止每次打开全量重扫：
        // 缓存为空/上次未完成/距上次完整扫描超 12 小时才后台增量，
        // 完整且新鲜只显示缓存（手动「刷新扫描」才全量）。
        // 缓存墙只保留启用且仍存在的挂载条目（停用/删除即撤墙）。
        val enabledMountIds = mounts.filter { it.enabled }
            .map { it.id }.toSet()
        // 缓存解码/解密移出主线程：大库在主线程同步读盘会让页面
        // 长时间停在“正在加载影视库...”且遥控无响应。
        // 只读首窗上墙（DB 按 updated_at 倒序，与旧缓存墙同序），
        // 整库不进内存；焦点近尾再续读下一窗。
        val window = TvLibraryCache.loadWindow(
            context, mounts, 0, TV_WALL_PAGE_SIZE
        )
        initialCacheLoaded = true
        cacheComplete = window.complete
        applyWallWindow(window)
        val staleMs = 12L * 60 * 60 * 1000
        // 自动重扫冷却：上次未完成/失败收尾在 10 分钟内且已有
        // 缓存墙时，切导航回来不立刻再触发一轮（失败源会让每次
        // 进页都重扫，表现为反复扫描）；手动刷新不受冷却限制，
        // 空库不冷却。savedAt 由扫描开始/收尾落盘推进。
        val autoCooldown = window.total > 0 && !window.complete &&
            window.savedAtMs > 0 &&
            System.currentTimeMillis() - window.savedAtMs < 10L * 60 * 1000
        val needAutoScan = !autoCooldown &&
            enabledMountIds.isNotEmpty() && (
            window.total == 0 ||
                (window.items.isEmpty() && !window.hasMore) ||
                !window.complete ||
                System.currentTimeMillis() - window.lastCompleteAtMs > staleMs
            )
        android.util.Log.i(
            "BuluskyScan",
            "auto-entry entryId=$entryId total=${window.total} complete=${window.complete} " +
                "cooldown=$autoCooldown need=$needAutoScan"
        )
        if (window.total > 0) {
            statusText = when {
                !window.complete && autoCooldown ->
                    "上次扫描未完成，已显示 ${window.total} 部，" +
                        "可手动刷新扫描续扫"
                !window.complete ->
                    "上次扫描未完成，已显示 ${window.total} 部，" +
                        "正在后台增量续扫..."
                needAutoScan ->
                    "已显示上次扫描的 ${window.total} 部，" +
                        "正在后台增量检查..."
                else -> "已显示上次扫描的 ${window.total} 部"
            }
        }
        val directType = initialMountType?.let { raw ->
            TvMountType.values().firstOrNull {
                it.name.equals(raw, true) || it.label == raw
            } ?: when (raw.lowercase()) {
                "feiniu", "fnnas" -> TvMountType.FEINIU
                "zspace" -> TvMountType.ZSPACE
                "ugreen" -> TvMountType.UGREEN
                "smb" -> TvMountType.SMB
                "webdav" -> TvMountType.WEBDAV
                "emby" -> TvMountType.EMBY
                "jellyfin" -> TvMountType.JELLYFIN
                "local" -> TvMountType.LOCAL
                else -> null
            }
        }
        if (directType != null) {
            showMountManager = true
            openAddForm(directType)
        }
        if (needAutoScan && !isScanning) {
            triggerScan(source = "auto-entry")
        }
    }
    // 切导航不取消扫描：扫描归进程级持有者，回来继续看进度。
    // 设置页点「编辑」直达该挂载表单（id 可带 #tick 重复定位）。
    LaunchedEffect(initialEditMountId) {
        val targetId = initialEditMountId?.substringBefore('#')?.takeIf { it.isNotBlank() }
        if (targetId != null) {
            val target = mounts.firstOrNull { it.id == targetId }
                ?: TvMountStore.load(context).firstOrNull { it.id == targetId }
            if (target != null) {
                showMountManager = true
                if (target.type == TvMountType.LOCAL) {
                    // 本地挂载硬拦截表单编辑（防毁 SAF URI）：
                    // 只给重新选择目录/改名，见挂载管理详情。
                    statusText = "本地挂载请在详情中重新选择目录或改名"
                } else {
                    editingMount = target
                }
            }
        }
    }

    // 受保护隔离：未解锁受保护条目不进列表、不进预览（与直播同一口径）。
    val visibleItems = remember(items, securityUnlocked) {
        val base = if (securityUnlocked) items else items.filter { item ->
            !tvIsProtectedItem(context, item)
        }
        // 顺序由 publish/缓存加载决定，扫描中不再重排（焦点稳定）；
        // 真重复（同挂载同地址）只留一张。
        tvDedupeLibraryItems(base)
    }
    val selectedItem = visibleItems.firstOrNull { it.id == selectedId }
        ?: visibleItems.firstOrNull()
    // 窗口续读兜底：首窗全被受保护隐藏/去重时可见为空、没有卡
    // 可聚焦，主动续读下一窗直到有可见卡或读尽；鼠标/触摸滚动
    // 不经焦点时按网格末尾可见下标续读。遥控主路是卡片 onFocused
    // 近尾触发（见网格），三路共用 loadMoreWall 的防重入。
    LaunchedEffect(visibleItems.isEmpty(), wallHasMore, isScanning) {
        if (visibleItems.isEmpty() && wallHasMore && !isScanning) {
            loadMoreWall()
        }
    }
    LaunchedEffect(visibleItems.size, wallHasMore, isScanning) {
        if (!wallHasMore || isScanning) return@LaunchedEffect
        snapshotFlow {
            gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
        }.collect { lastVisible ->
            if (lastVisible != null &&
                lastVisible >= visibleItems.size - 36
            ) {
                loadMoreWall()
            }
        }
    }
    LaunchedEffect(isScanning) {
        if (isScanning) {
            previewBlockedAfterScan = true
            focusIdWhenScanBlocked = lastFocusedItemId ?: selectedId
            previewId = null
        }
    }
    // 快速移动防抖：停稳 450ms 才拉流预览，详情随选中同步切换。
    LaunchedEffect(selectedItem?.id, isScanning, previewBlockedAfterScan) {
        // 扫描期间不拉流预览：与扫描抢带宽/解码器是卡顿与崩溃
        // 嫌疑之一；只显示海报背景。扫完也不自动恢复，必须等
        // 用户移动焦点到另一张卡后才重新允许预览。
        if (selectedItem == null || isScanning || previewBlockedAfterScan) {
            previewId = null
        } else {
            delay(450L)
            previewId = selectedItem.id
        }
    }
    val previewItem = visibleItems.firstOrNull { it.id == previewId }
    // 海报预加载窗口：只预加载可见 + 下一行（6 列网格）；
    // 扫描/预览播放/浮层时暂停，不与扫描、播放抢资源，
    // 失败不清空墙面与缓存。整屏正式播放离开本页即取消。
    TvPosterPreloadEffect(
        items = visibleItems,
        gridState = gridState,
        columns = 6,
        paused = isScanning || previewItem != null || overlayOpen,
        configFor = { posterConfigFor(it) }
    )
    var initialWallFocusDone by remember { mutableStateOf(false) }
    LaunchedEffect(visibleItems.isEmpty(), showMountManager) {
        if (!showMountManager && editingMount == null &&
            !initialWallFocusDone
        ) {
            // 只在墙面首次出现时请求焦点（未组合完成则短重试）；
            // 扫描 publish 不再抢焦点、不随首项漂移。
            var attempt = 0
            while (attempt < 12 && lastFocusedItemId == null &&
                !initialWallFocusDone
            ) {
                delay(90L)
                attempt++
                val firstId = visibleItems.firstOrNull()?.id
                val target = firstId?.let { cardFocusRequesters[it] }
                val ok = target != null &&
                    runCatching { target.requestFocus() }.isSuccess
                if (ok || lastFocusedItemId != null) {
                    initialWallFocusDone = true
                } else if (visibleItems.isEmpty() && attempt >= 3) {
                    if (runCatching { initialFocus.requestFocus() }
                            .isSuccess
                    ) {
                        initialWallFocusDone = true
                    }
                }
            }
            if (lastFocusedItemId != null) initialWallFocusDone = true
        }
    }

    fun playDirect(item: TvMediaItem, fromStart: Boolean = false) {
        val (episodeTitle, url, resume) = tvResumeEpisode(item, resumeMsForUrl)
        if (url.isNotBlank()) {
            onPlayVideo(item, episodeTitle, url, if (fromStart) 0L else resume)
        }
    }

    // 整屏整体：不自带实心底色，极光连续背景贯穿导航与内容，
    // 无色带无分割；海报/预览层悬浮其上。
    Box(modifier = Modifier.fillMaxSize()) {
        // 整屏真实预览层悬浮其上，无硬分割。
        val previewEpisode = previewItem?.let { tvResumeEpisode(it, resumeMsForUrl) }
        if (previewItem != null && previewEpisode != null &&
            previewEpisode.second.isNotBlank()
        ) {
            val previewConfig = posterConfigFor(previewItem)
            TvPreviewPlayer(
                playUrl = previewEpisode.second,
                headers = previewItem.headers,
                resumeMs = previewEpisode.third,
                active = !overlayOpen && !isScanning,
                modifier = Modifier.fillMaxSize(),
                verifyCert = previewConfig.verifyCert,
                digestUsername = previewConfig.username,
                digestPassword = previewConfig.password
            )
        } else if (!isScanning && selectedItem != null &&
            selectedItem.posterUrl.isNotBlank()
        ) {
            // 扫描期不解码整屏背景海报（960 宽位图+回源网络）。
            TvLibraryPoster(
                selectedItem,
                Modifier.fillMaxSize().graphicsLayer { alpha = 0.5f },
                config = posterConfigFor(selectedItem), maxWidth = 960
            )
        }
        // 均匀轻压暗保证文字可读，整屏同一层、无横向色带跳变。
        Box(
            modifier = Modifier.fillMaxSize()
                .background(Color(0xFF0B0E14).copy(alpha = 0.45f))
        )

        Column(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = 32.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        "影视库", color = Color.White, fontSize = 26.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Text(
                        tvSanitizeStatus(null, statusText) +
                            if (!isScanning && visibleItems.isNotEmpty()) {
                                " · " + TvMetadataScraper.statusText(context)
                            } else "",
                        color = Color(0xB3FFFFFF), fontSize = 13.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 3.dp).widthIn(max = 560.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (isScanning) {
                        TvActionCapsule("取消扫描") {
                        TvMountScanGate.cancel()
                        TvLibraryScanHolder.scanJob?.cancel()
                    }
                    } else {
                        TvActionCapsule("刷新扫描") { triggerScan(fullRefresh = true) }
                    }
                    TvActionCapsule("挂载管理（${mounts.size}）") {
                        showMountManager = true
                    }
                    TvActionCapsule("返回") { handleLibraryBack() }
                }
            }

            if (selectedItem != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(0.72f)
                        .height(148.dp)
                ) {
                    Text(
                        tvDisplayTitle(selectedItem), color = Color.White,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable { detailItem = selectedItem }
                    )
                    val meta = tvMetaLine(selectedItem)
                    if (meta.isNotBlank()) {
                        Text(
                            meta, color = Color(0xD9FFFFFF), fontSize = 14.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (selectedItem.overview.isNotBlank()) {
                        Text(
                            selectedItem.overview, color = Color(0xB3FFFFFF),
                            fontSize = 13.sp, maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvActionCapsule("立即播放", accent = true) {
                            playDirect(selectedItem)
                        }
                        TvActionCapsule("详情") { detailItem = selectedItem }
                        TvActionCapsule(
                            if (filmFavoriteIds.contains(selectedItem.id)) {
                                "♥ 已收藏"
                            } else "♡ 收藏"
                        ) { onToggleFilmFavorite(selectedItem) }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (visibleItems.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            when {
                                // Loading 与 Empty 分开：缓存未读完/
                                // 扫描中不报空库。
                                isScanning -> "正在扫描挂载影片与海报..."
                                !initialCacheLoaded -> "正在加载影视库..."
                                mounts.isEmpty() -> "尚未挂载影视库"
                                else -> "暂无影片，可刷新扫描"
                            },
                            color = Color(0xE6FFFFFF), fontSize = 17.sp
                        )
                        if (!isScanning && initialCacheLoaded) {
                            Spacer(modifier = Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                TvActionCapsule(
                                    "扫码添加",
                                    Modifier.focusRequester(initialFocus),
                                    accent = true
                                ) { onQrAddMount() }
                                TvActionCapsule("挂载管理") { showMountManager = true }
                                TvActionCapsule("手动添加") { showMountManager = true }
                            }
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(6),
                    state = gridState,
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier.fillMaxWidth().weight(1f)
                ) {
                    itemsIndexed(
                        visibleItems, key = { _, item -> item.id },
                        contentType = { _, _ -> "poster" }
                    ) { index, item ->
                        TvPosterCard(
                            item = item,
                            config = posterConfigFor(item),
                            loadPoster = !isScanning,
                            modifier = Modifier.focusRequester(
                                cardFocusRequesters.getOrPut(item.id) {
                                    FocusRequester()
                                }
                            ),
                            isFavorite = filmFavoriteIds.contains(item.id),
                            isSelected = item.id == selectedItem?.id,
                            onFocused = {
                                if (!isScanning && previewBlockedAfterScan &&
                                    item.id != focusIdWhenScanBlocked
                                ) {
                                    previewBlockedAfterScan = false
                                }
                                lastFocusedItemId = item.id
                                selectedId = item.id
                                // 焦点进入末尾 6 行内提前续读下一窗，
                                // 追加只在尾部，已有卡焦点不漂移。
                                if (index >= visibleItems.size - 36) {
                                    loadMoreWall()
                                }
                            },
                            onHover = {
                                if (!isScanning && previewBlockedAfterScan &&
                                    item.id != focusIdWhenScanBlocked
                                ) {
                                    previewBlockedAfterScan = false
                                }
                                selectedId = item.id
                            },
                            onLongClick = { menuItem = item },
                            onClick = {
                                if (selectedId == item.id) {
                                    detailItem = item
                                } else {
                                    selectedId = item.id
                                    lastFocusedItemId = item.id
                                }
                            }
                        )
                    }
                    if (wallLoadingMore) {
                        item(
                            key = "wall-loading-more",
                            span = { GridItemSpan(maxLineSpan) }
                        ) {
                            Text(
                                "正在加载更多影片（已加载 " +
                                    "${visibleItems.size} / $wallTotal 部）...",
                                color = Color(0xB3FFFFFF), fontSize = 13.sp,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }
                    }
                }
            }
        }

        if (showMountManager && editingMount == null) {
            TvMountManagerOverlay(
                mounts = mounts,
                onDismiss = { showMountManager = false },
                onQrAdd = onQrAddMount,
                onAdd = { openAddForm(it) },
                onEdit = { editingMount = it },
                onToggle = { mount ->
                    val next = mounts.map {
                        if (it.id == mount.id) it.copy(enabled = !it.enabled) else it
                    }
                    val mountsBefore = mounts
                    persistMounts(next)
                    if (mount.enabled) {
                        // 停用即撤墙（影视库）+ DB 只删该挂载行
                        // （窗口模式绝不整表 save 误删未加载行）。
                        removeMountFromWall(mountsBefore, next, mount.id)
                        statusText = "已停用挂载：${mount.displayName()}，影片已撤下"
                    } else {
                        triggerScan(next, onlyMountId = mount.id)
                    }
                },
                onDelete = { mount ->
                    val mountsBefore = mounts
                    val next = mounts.filter { it.id != mount.id }
                    persistMounts(next)
                    if (mount.type == TvMountType.LOCAL) {
                        // 删除本地挂载释放持久授权（无其他挂载共用同一 URI 时）。
                        if (next.none { it.serverUrl == mount.serverUrl }) {
                            runCatching {
                                context.contentResolver
                                    .releasePersistableUriPermission(
                                        Uri.parse(mount.serverUrl),
                                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                                    )
                            }
                        }
                    }
                    // DB 只删该挂载行（窗口模式不整表 save）。
                    removeMountFromWall(mountsBefore, next, mount.id)
                    statusText =
                        "已删除挂载：${mount.displayName()}（收藏将标记来源已删除）"
                },
                onDiagnose = { mount -> diagnosticMount = mount },
                onReselectLocal = { mount ->
                    localReselectTarget = mount
                    localDirLauncher.launch(null)
                },
                onRenameLocal = { mount -> localRenameTarget = mount },
                onRescanMount = { mount ->
                    showMountManager = false
                    triggerScan(
                        mounts, onlyMountId = mount.id, fullRefresh = true
                    )
                },
                onRescanAll = {
                    showMountManager = false
                    triggerScan(fullRefresh = true)
                }
            )
        }

        editingMount?.let { mount ->
            TvMountFormOverlay(
                initial = mount,
                onDismiss = { editingMount = null },
                onSaved = { saved ->
                    // 重复挂载拦截（与扫码添加同口径）：同类型+同地址+
                    // 同账号只保留一份，防两份同源互相覆盖扫描结果。
                    val duplicateMount = mounts.firstOrNull {
                        it.id != saved.id && it.type == saved.type &&
                            it.serverUrl.trimEnd('/') ==
                                saved.serverUrl.trimEnd('/') &&
                            it.path.trimEnd('/') == saved.path.trimEnd('/') &&
                            it.username == saved.username
                    }
                    if (duplicateMount != null) {
                        statusText = "该挂载已存在（" +
                            duplicateMount.displayName() + "），未重复添加"
                        editingMount = null
                        showMountManager = true
                    } else {
                    val mountsBefore = mounts
                    val previous = mounts.firstOrNull { it.id == saved.id }
                    val credentialChanged = previous != null &&
                        (previous.username != saved.username ||
                            previous.password != saved.password ||
                            previous.userId != saved.userId ||
                            previous.serverUrl != saved.serverUrl)
                    val exists = mounts.any { it.id == saved.id }
                    val next = if (exists) {
                        mounts.map { if (it.id == saved.id) saved else it }
                    } else mounts + saved
                    persistMounts(next)
                    editingMount = null
                    showMountManager = false
                    if (credentialChanged) {
                        // 凭据/账号/地址变化：旧墙与旧 DB 行先撤
                        // 再扫，防旧账号影片残留/种子复活。
                        removeMountThenScan(mountsBefore, next, saved.id)
                    } else {
                        triggerScan(next, onlyMountId = saved.id)
                    }
                    }
                }
            )
        }

        diagnosticMount?.let { mount ->
            TvMountDiagnosticsOverlay(
                mount = mount,
                onDismiss = { diagnosticMount = null },
                onMountUpdated = { updated ->
                    tvPersistUpdatedMount(context, updated)?.let { mounts = it }
                }
            )
        }

        localRenameTarget?.let { target ->
            var renameText by remember(target.id) {
                mutableStateOf(target.name)
            }
            val renameFocus = remember { FocusRequester() }
            TvDialogInitialFocus(renameFocus, target.id)
            Box(
                modifier = Modifier.fillMaxSize()
                    .background(Color(0x99000000))
                    .tvDialogFocusTrap(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF1A2130).copy(alpha = 0.78f))
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        "本地挂载改名",
                        color = Color.White, fontSize = 17.sp,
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
                        TvActionCapsule("取消") { localRenameTarget = null }
                        TvActionCapsule("保存名称", accent = true) {
                            persistMounts(mounts.map {
                                if (it.id == target.id) {
                                    it.copy(name = renameText.trim())
                                } else it
                            })
                            localRenameTarget = null
                        }
                    }
                }
            }
        }

        detailItem?.let { item ->
            // 全量模式直接过滤墙面；窗口模式墙面只有已加载部分，
            // 相关推荐走 DB 分页扫描（凑够 10 条即停），不因
            // 窗口化让详情推荐只剩首窗范围。点选相关条目换
            // detailItem 后按新条目重新查询。
            var dbRelated by remember(item.id) {
                mutableStateOf<List<TvMediaItem>>(emptyList())
            }
            LaunchedEffect(item.id, wallWindowed, securityUnlocked) {
                if (wallWindowed) {
                    dbRelated = try {
                        TvLibraryCache.related(
                            context, mounts, item, securityUnlocked
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        runCatching {
                            tvAppendLibraryErrorLog(
                                context, "detail-related", e
                            )
                        }
                        emptyList()
                    }
                }
            }
            val related = if (wallWindowed) {
                dbRelated
            } else {
                visibleItems.filter {
                    it.id != item.id &&
                        (securityUnlocked ||
                            !tvIsProtectedItem(context, it)) &&
                        ((it.category.isNotBlank() &&
                            it.category == item.category) ||
                            (it.genre.isNotBlank() &&
                                it.genre == item.genre))
                }.take(10)
            }
            TvMediaDetailOverlay(
                item = item,
                posterConfig = posterConfigFor(item),
                posterConfigFor = { posterConfigFor(it) },
                isFavorite = filmFavoriteIds.contains(item.id),
                resumeMs = tvResumeEpisode(item, resumeMsForUrl).third,
                relatedItems = related,
                onSelectRelated = { detailItem = it },
                onDismiss = { detailItem = null },
                onPlay = { playDirect(item) },
                onPlayFromStart = { playDirect(item, fromStart = true) },
                onOpenEpisodes = if (item.episodes.size > 1) {
                    { episodeItem = item }
                } else null,
                onToggleFavorite = { onToggleFilmFavorite(item) },
                previewPlayUrl = tvResumeEpisode(item, resumeMsForUrl).second,
                resumeMsForUrl = resumeMsForUrl,
                onPlayEpisode = if (item.episodes.size > 1) {
                    { title, url ->
                        onPlayVideo(item, title, url, resumeMsForUrl(url))
                    }
                } else null
            )
        }

        episodeItem?.let { item ->
            TvEpisodeOverlay(
                item = item,
                posterConfig = posterConfigFor(item),
                resumeMsForUrl = resumeMsForUrl,
                onDismiss = { episodeItem = null },
                onPlay = { title, url ->
                    onPlayVideo(item, title, url, resumeMsForUrl(url))
                }
            )
        }

        menuItem?.let { item ->
            TvLongPressMenu(
                item = item,
                isFavorite = filmFavoriteIds.contains(item.id),
                onDismiss = { menuItem = null },
                onPlay = { menuItem = null; playDirect(item) },
                onDetail = { menuItem = null; detailItem = item },
                onToggleFavorite = {
                    menuItem = null
                    onToggleFilmFavorite(item)
                },
                onRescrape = {
                    menuItem = null
                    if (tvIsProtectedItem(context, item)) {
                        statusText = "受保护内容不参与在线刮削"
                    } else {
                        TvMetadataScraper.enqueue(
                            context, listOf(item), forceIds = setOf(item.id)
                        )
                        statusText = "已加入刮削队列：${item.title}"
                    }
                }
            )
        }
    }
}

/** 本地目录扫描（SAF，递归视频与同名海报；分批回调增量上墙）。 */
internal suspend fun scanLocalTree(
    context: android.content.Context,
    mount: TvMount,
    onTruncated: () -> Unit = {},
    onBatch: (List<TvMediaItem>) -> Unit = {}
): List<TvMediaItem> = withContext(Dispatchers.IO) {
    val treeUri = runCatching { Uri.parse(mount.serverUrl) }.getOrNull()
        ?: return@withContext emptyList()
    // 与 WebDAV/Windows 对齐的扩展名（含 strm/m4v/mpg/mpeg/3gp/f4v/vob）。
    val videoExt = setOf(
        "mp4", "mkv", "avi", "mov", "ts", "m2ts", "mts", "flv", "wmv",
        "webm", "rmvb", "rm", "iso", "strm", "m4v", "mpg", "mpeg",
        "3gp", "f4v", "vob", "asf", "ogv", "divx"
    )
    val yearRegex = Regex("\\b(19\\d{2}|20[0-2]\\d)\\b")
    // 几万部规模：视频数不设上限；目录数仅防环路安全上限，撞限明示截断。
    val visitedDirs = HashSet<String>()
    var scannedDirs = 0
    var truncated = false
    val imageExt = setOf("jpg", "jpeg", "png", "webp")
    val out = mutableListOf<TvMediaItem>()
    val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        ?: return@withContext emptyList()

    fun listChildren(docId: String): List<TvLocalEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val rows = mutableListOf<TvLocalEntry>()
        runCatching {
            context.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    DocumentsContract.Document.COLUMN_SIZE
                ),
                null, null, null
            )?.use { cursor ->
                val modIdx = cursor.getColumnIndex(
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                )
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                while (cursor.moveToNext()) {
                    rows.add(
                        TvLocalEntry(
                            docId = cursor.getString(0).orEmpty(),
                            name = cursor.getString(1).orEmpty(),
                            mime = cursor.getString(2).orEmpty(),
                            modifiedMs = if (modIdx >= 0) {
                                runCatching { cursor.getLong(modIdx) }.getOrDefault(0L)
                            } else 0L,
                            sizeBytes = if (sizeIdx >= 0) {
                                runCatching { cursor.getLong(sizeIdx) }.getOrDefault(0L)
                            } else 0L
                        )
                    )
                }
            }
        }
        return rows
    }

    suspend fun walk(docId: String, depth: Int, segs: List<String> = emptyList()) {
        if (depth > 10) return
        if (!visitedDirs.add(docId)) return // 防环路/重复目录
        if (++scannedDirs > 100_000) {
            if (!truncated) { truncated = true; onTruncated() }
            return
        }
        if (scannedDirs % 200 == 0 &&
            kotlinx.coroutines.currentCoroutineContext()[Job]?.isActive == false
        ) throw CancellationException()
        val children = listChildren(docId)
        val posterChildren = children.filter {
            it.name.substringAfterLast('.', "").lowercase() in imageExt
        }
        val posters = posterChildren
            .associateBy { it.name.substringBeforeLast('.').lowercase() }
        // 文件夹海报（poster/cover/folder 优先）：同名图缺失时回退，
        // 此前本地扫描只有同名图，剧集目录海报全空。
        val folderPoster = posterChildren.firstOrNull {
            val lower = it.name.lowercase()
            lower.contains("poster") || lower.contains("cover") ||
                lower.contains("folder")
        }
        for (child in children) {
            if (child.mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                walk(child.docId, depth + 1, segs + child.name)
            } else {
                val ext = child.name.substringAfterLast('.', "").lowercase()
                if (ext in videoExt) {
                    // 推广垃圾过滤（保守规则同 WebDAV/手机）。
                    if (LibraryNameRules.isPromoJunkName(
                            child.name.substringBeforeLast('.')
                        )
                    ) {
                        continue
                    }
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(
                        treeUri, child.docId
                    )
                    val rawTitle = child.name.substringBeforeLast('.')
                    // 纯数字集名补真实剧名（跳季目录/通用目录）。
                    val title = if (
                        LibraryNameRules.isNumericEpisodeTitle(rawTitle)
                    ) {
                        LibraryNameRules.seriesTitleFromSegments(segs)
                            .ifBlank { rawTitle }
                    } else {
                        rawTitle
                    }
                    val poster = (posters[rawTitle.lowercase()]
                        ?: folderPoster)?.let {
                        DocumentsContract.buildDocumentUriUsingTree(
                            treeUri, it.docId
                        ).toString()
                    }.orEmpty()
                    out.add(
                        TvMediaItem(
                            id = "mount:${mount.id}:${child.docId}",
                            title = title,
                            // 本地无真实分类元数据：留空归「全部」，不猜电影。
                            category = "",
                            genre = "", region = "",
                            year = yearRegex.find(title)?.value.orEmpty(),
                            rating = "",
                            subText = mount.displayName(),
                            posterUrl = poster,
                            playUrl = docUri.toString(),
                            updatedAt = child.modifiedMs.takeIf { it > 0L }
                                ?: System.currentTimeMillis(),
                            fileSizeBytes = child.sizeBytes,
                            sourceName = mount.displayName(),
                            sourceType = "本地影片"
                        )
                    )
                    if (out.size % 500 == 0) onBatch(out.takeLast(500))
                }
            }
        }
    }
    walk(rootDocId, 0)
    if (out.size % 500 != 0) onBatch(out.takeLast(out.size % 500))
    out
}

/** 真实海报加载（带条目 headers）；无海报/失败不渲染假图。 */
@Composable
internal fun TvLibraryPoster(
    item: TvMediaItem,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    config: TvWebDavConfig = TvWebDavConfig(),
    maxWidth: Int = 420,
    enabled: Boolean = true
) {
    val context = LocalContext.current
    var posterBitmap by remember(item.posterUrl, maxWidth) {
        mutableStateOf(
            TvWebDavScanner.peekPosterMemoryCache(
                item.posterUrl, config, item.headers, maxWidth
            )
        )
    }
    LaunchedEffect(item.posterUrl, item.headers, config, maxWidth, enabled) {
        // enabled 只门控新加载，扫描期间保留已显示海报不退占位。
        if (enabled && item.posterUrl.isNotBlank() &&
            posterBitmap == null
        ) {
            posterBitmap =
            // 传真实挂载配置回源；空配置时扫描器以 posterUrl origin 建
            // session，caller headers 只发给该 origin。
            TvWebDavScanner.loadPosterBitmap(
                context, item.posterUrl, config, item.headers, maxWidth
            )
        }
    }
    // 占位常驻底层、海报到了直接盖上：无空白帧、无长相跳变。
    Box(modifier = modifier.background(Color(0xFF1A2130).copy(alpha = 0.35f))) {
        if (maxWidth <= 640) {
            Text(
                tvDisplayTitle(item).take(1).ifBlank { "影" },
                color = Color(0x8CFFFFFF), fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center)
            )
        }
        posterBitmap?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = item.title,
                contentScale = contentScale,
                modifier = Modifier.matchParentSize()
            )
        }
    }
}

/**
 * 海报卡：半透明融入背景，未聚焦略暗，聚焦清晰 + 单青框；
 * 方向键焦点与指针 hover/点击都能选，长按出菜单。
 * 与 TvActionCapsule 同口径：强青框只给真焦点，hover 只弱高亮，
 * 指针悬停在别卡时不得与焦点卡双强框。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TvPosterCard(
    item: TvMediaItem,
    modifier: Modifier = Modifier,
    config: TvWebDavConfig = TvWebDavConfig(),
    loadPoster: Boolean = true,
    isFavorite: Boolean = false,
    isSelected: Boolean = false,
    onFocused: () -> Unit = {},
    onHover: () -> Unit = {},
    onLongClick: () -> Unit = {},
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    LaunchedEffect(hovered) { if (hovered) onHover() }
    val alpha = when {
        isFocused || hovered -> 1f
        isSelected -> 0.94f
        else -> 0.72f
    }
    Column(
        modifier = modifier
            .graphicsLayer {
                val sc = if (isFocused) 1.05f else 1f
                scaleX = sc; scaleY = sc
                this.alpha = alpha
            }
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .hoverable(interaction)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF232838).copy(alpha = 0.55f))
                .border(
                    // 真焦点唯一强青框；hover 细框低透明弱高亮（同 TvActionCapsule）。
                    width = when {
                        isFocused -> 2.5.dp
                        hovered -> 1.dp
                        else -> 0.dp
                    },
                    color = when {
                        isFocused -> Color(0xFF38E1FF)
                        hovered -> Color.White.copy(alpha = 0.30f)
                        else -> Color.Transparent
                    },
                    shape = RoundedCornerShape(10.dp)
                )
        ) {
            if (item.posterUrl.isNotBlank()) {
                TvLibraryPoster(
                    item, Modifier.fillMaxSize(), config = config,
                    enabled = loadPoster
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize()
                        .background(Color(0xFF1A2130).copy(alpha = 0.78f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        tvDisplayTitle(item).take(1).ifBlank { "影" },
                        color = Color(0x8CFFFFFF),
                        fontSize = 28.sp, fontWeight = FontWeight.Bold
                    )
                }
            }
            if (isFavorite) {
                Text(
                    "♥", color = Color(0xFF38E1FF), fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopEnd)
                        .padding(end = 8.dp, top = 6.dp)
                )
            }
            if (item.rating.isNotBlank()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(44.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color(0xCC000000))
                            )
                        )
                )
                Text(
                    item.rating, color = Color.White, fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomEnd)
                        .padding(end = 8.dp, bottom = 6.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            tvDisplayTitle(item),
            color = if (isFocused) Color.White else Color(0xE6FFFFFF),
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Text(
            listOf(
                item.subText,
                if (item.episodes.size > 1) "共 ${item.episodes.size} 集" else ""
            ).filter { it.isNotBlank() }.distinct().joinToString(" · "),
            color = Color(0x88FFFFFF), fontSize = 12.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun TvActionCapsule(
    label: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = modifier
            .then(
                when {
                    // 全局只有一个焦点高亮：实心只给真焦点，hover 只弱高亮，
                    // accent 非焦点只浅青强调，不得与焦点同色实心。
                    focused && danger -> Modifier.clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFFF28B82))
                    focused -> Modifier.clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF38E1FF).copy(alpha = 0.92f))
                    accent -> Modifier.clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF38E1FF).copy(alpha = 0.14f))
                    hovered -> Modifier.clip(RoundedCornerShape(18.dp))
                        .background(Color.White.copy(alpha = 0.14f))
                    // 未聚焦无底托：只留文字融入整屏背景，聚焦才高亮。
                    else -> Modifier
                }
            )
            .border(
                when {
                    focused -> 2.dp
                    hovered -> 1.dp
                    else -> 0.dp
                },
                when {
                    focused && danger -> Color(0xFFF28B82)
                    focused -> Color(0xFF38E1FF)
                    hovered -> Color.White.copy(alpha = 0.30f)
                    else -> Color.Transparent
                },
                RoundedCornerShape(18.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(
            label,
            color = when {
                focused && danger -> Color(0xFF2B0606)
                focused -> Color(0xFF06222B)
                danger -> Color(0xFFF28B82)
                else -> Color.White
            },
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun TvLongPressMenu(
    item: TvMediaItem,
    isFavorite: Boolean,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onDetail: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRescrape: () -> Unit = {}
) {
    val firstFocus = remember { FocusRequester() }
    TvDialogInitialFocus(firstFocus, item.id)
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xE6000000))
            .tvDialogFocusTrap(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.width(340.dp)
                .tvGlassSurface(
                    LocalTvGlassSpec.current, 18,
                    Color(0xFF1E2230).copy(alpha = 0.88f)
                )
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                item.title, color = Color.White, fontSize = 17.sp,
                fontWeight = FontWeight.Bold, maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            TvActionCapsule("立即播放", Modifier.focusRequester(firstFocus), accent = true) {
                onPlay()
            }
            TvActionCapsule("查看详情") { onDetail() }
            TvActionCapsule(if (isFavorite) "取消收藏" else "收藏影片") {
                onToggleFavorite()
            }
            TvActionCapsule("重新刮削海报") { onRescrape() }
            TvActionCapsule("关闭") { onDismiss() }
        }
    }
}

/** 集标题季号解析：只认真实标题里的 Sxx/第x季/Season x，无标记返回 null 不编造分季。 */
internal fun tvEpisodeSeason(title: String): Int? =
    Regex("""(?i)S(\d{1,2})E\d{1,4}""").find(title)?.groupValues?.get(1)?.toIntOrNull()
        ?: Regex("""第\s*(\d{1,2})\s*季""").find(title)?.groupValues?.get(1)?.toIntOrNull()
        ?: Regex("""(?i)Season\s*(\d{1,2})""").find(title)?.groupValues?.get(1)?.toIntOrNull()

/** 集格短标签：优先真实集号（Exx/第x集），否则序号；完整标题不塞进小格。 */
internal fun tvEpisodeShortLabel(title: String, index: Int): String =
    Regex("""(?i)S\d{1,2}E(\d{1,4})""").find(title)?.groupValues?.get(1)?.toIntOrNull()?.toString()
        ?: Regex("""第\s*(\d{1,4})\s*[集话回]""").find(title)?.groupValues?.get(1)?.toIntOrNull()?.toString()
        ?: Regex("""(?i)(?:EP?|Episode)\s*\.?\s*(\d{1,4})""").find(title)?.groupValues?.get(1)?.toIntOrNull()?.toString()
        ?: (index + 1).toString()

/**
 * 紧凑选集格（详情/选集页共用）：多季真实标题才出季 chips；
 * 续播集青框+进度点+「看到 mm:ss」，其余只显示集号。
 * 无每集时长数据，不标「已看完」假状态。
 */
@Composable
internal fun TvEpisodeGrid(
    item: TvMediaItem,
    resumeMsForUrl: (String) -> Long,
    onPlay: (String, String) -> Unit,
    modifier: Modifier = Modifier,
    requestInitialFocus: Boolean = false
) {
    val seasons = remember(item.episodes) {
        item.episodes.mapNotNull { tvEpisodeSeason(it.first) }.distinct().sorted()
    }
    val resumeUrl = remember(item.episodes) {
        item.episodes.lastOrNull { resumeMsForUrl(it.second) > 0L }?.second
    }
    var season by remember(item.id) {
        mutableStateOf(
            resumeUrl?.let { url ->
                item.episodes.firstOrNull { it.second == url }
                    ?.let { tvEpisodeSeason(it.first) }
            } ?: seasons.firstOrNull()
        )
    }
    val visible = remember(item.episodes, season, seasons) {
        item.episodes.withIndex().filter { (_, ep) ->
            seasons.size <= 1 || tvEpisodeSeason(ep.first) == season
        }
    }
    val firstFocus = remember { FocusRequester() }
    if (requestInitialFocus) {
        TvDialogInitialFocus(firstFocus, item.id)
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "选集 · 共 ${item.episodes.size} 集",
                color = Color.White, fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (seasons.size > 1) {
                seasons.forEach { s ->
                    TvActionCapsule(
                        label = "第 $s 季",
                        accent = s == season
                    ) { season = s }
                }
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(8),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f)
        ) {
            itemsIndexed(
                visible,
                key = { _, indexed -> "${indexed.index}:${indexed.value.second}" }
            ) { _, indexed ->
                val (title, url) = indexed.value
                val resume = resumeMsForUrl(url)
                val isResume = url == resumeUrl
                var focused by remember(url) { mutableStateOf(false) }
                val interaction = remember(url) { MutableInteractionSource() }
                val hovered by interaction.collectIsHoveredAsState()
                Column(
                    modifier = Modifier.height(46.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            when {
                                focused -> Color(0xFF38E1FF)
                                isResume -> Color(0xFF38E1FF).copy(alpha = 0.22f)
                                hovered -> Color.White.copy(alpha = 0.16f)
                                else -> Color.White.copy(alpha = 0.08f)
                            }
                        )
                        .border(
                            if (isResume && !focused) 1.5.dp else 0.dp,
                            if (isResume) Color(0xFF38E1FF) else Color.Transparent,
                            RoundedCornerShape(10.dp)
                        )
                        .then(
                            if (indexed.index == visible.firstOrNull {
                                    it.value.second == resumeUrl
                                }?.index ||
                                (resumeUrl == null &&
                                    indexed.index ==
                                    visible.firstOrNull()?.index)
                            ) Modifier.focusRequester(firstFocus) else Modifier
                        )
                        .onFocusChanged { focused = it.isFocused }
                        .hoverable(interaction)
                        .clickable { onPlay(title, url) }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        tvEpisodeShortLabel(title, indexed.index),
                        color = if (focused) Color(0xFF06222B) else Color.White,
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                    if (resume > 0L) {
                        Text(
                            "看到 ${tvFormatMs(resume)}",
                            color = if (focused) Color(0xFF06222B)
                            else Color(0xFF38E1FF),
                            fontSize = 9.sp, maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

/** 详情/选集整屏背景：真实海报铺满 + 左暗右透渐变，无海报纯深底，不造假图。 */
@Composable
private fun TvDetailBackdrop(item: TvMediaItem, posterConfig: TvWebDavConfig) {
    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0B0E14))) {
        if (item.posterUrl.isNotBlank()) {
            TvLibraryPoster(
                item, Modifier.fillMaxSize(),
                config = posterConfig, maxWidth = 1280
            )
        }
        Box(
            modifier = Modifier.fillMaxSize().background(
                Brush.horizontalGradient(
                    colors = listOf(
                        Color(0xFF0B0E14).copy(alpha = 0.94f),
                        Color(0xFF0B0E14).copy(alpha = 0.72f),
                        Color(0xFF0B0E14).copy(alpha = 0.35f)
                    )
                )
            )
        )
        Box(
            modifier = Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color(0xFF0B0E14).copy(alpha = 0.55f)
                    )
                )
            )
        )
    }
}

/** 左侧竖版海报：真实海报，无则首字占位。 */
@Composable
private fun TvDetailPoster(item: TvMediaItem, posterConfig: TvWebDavConfig) {
    Box(
        modifier = Modifier.width(176.dp).aspectRatio(2f / 3f)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center
    ) {
        if (item.posterUrl.isNotBlank()) {
            TvLibraryPoster(item, Modifier.fillMaxSize(), config = posterConfig)
        } else {
            Text(
                item.title.trim().take(1).ifBlank { "影" },
                color = Color(0xFF38E1FF), fontSize = 44.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
internal fun TvEpisodeOverlay(
    item: TvMediaItem,
    resumeMsForUrl: (String) -> Long = { 0L },
    onDismiss: () -> Unit,
    onPlay: (String, String) -> Unit,
    posterConfig: TvWebDavConfig = TvWebDavConfig()
) {
    Box(
        modifier = Modifier.fillMaxSize()
            .tvDialogFocusTrap()
    ) {
        TvDetailBackdrop(item, posterConfig)
        Row(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = 48.dp, vertical = 36.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                TvDetailPoster(item, posterConfig)
                TvActionCapsule("‹ 返回") { onDismiss() }
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    item.title, color = Color.White, fontSize = 28.sp,
                    fontWeight = FontWeight.Bold, maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = tvMetaLine(item)
                if (meta.isNotBlank()) {
                    Text(meta, color = Color(0xE6FFFFFF), fontSize = 14.sp)
                }
                TvEpisodeGrid(
                    item = item,
                    resumeMsForUrl = resumeMsForUrl,
                    onPlay = onPlay,
                    modifier = Modifier.weight(1f),
                    requestInitialFocus = true
                )
            }
        }
    }
}

/**
 * 影片详情：整屏真实海报背景连续无分割，左竖版海报，右标题/真实元数据
 * （有才显示）/简介/演职；继续播放带真实续播位置与进度线；
 * 剧集直接在详情内紧凑选集（多季 chips、续播标记），电影显示相关推荐。
 * 默认焦点继续播放。
 */
@Composable
internal fun TvMediaDetailOverlay(
    item: TvMediaItem,
    isFavorite: Boolean,
    resumeMs: Long,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    relatedItems: List<TvMediaItem> = emptyList(),
    onSelectRelated: (TvMediaItem) -> Unit = {},
    onPlayFromStart: () -> Unit = onPlay,
    onOpenEpisodes: (() -> Unit)? = null,
    previewPlayUrl: String = item.playUrl,
    posterConfig: TvWebDavConfig = TvWebDavConfig(),
    posterConfigFor: (TvMediaItem) -> TvWebDavConfig = { posterConfig },
    resumeMsForUrl: (String) -> Long = { 0L },
    onPlayEpisode: ((String, String) -> Unit)? = null
) {
    val playFocus = remember { FocusRequester() }
    TvDialogInitialFocus(playFocus, item.id)
    Box(
        modifier = Modifier.fillMaxSize()
            .tvDialogFocusTrap()
    ) {
        TvDetailBackdrop(item, posterConfig)
        Row(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = 48.dp, vertical = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                TvDetailPoster(item, posterConfig)
                TvActionCapsule("‹ 返回") { onDismiss() }
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TvActionCapsule(if (isFavorite) "♥ 已收藏" else "♡ 收藏") {
                        onToggleFavorite()
                    }
                }
                Text(
                    item.title, color = Color.White, fontSize = 34.sp,
                    fontWeight = FontWeight.Bold, maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = tvMetaLine(item)
                if (meta.isNotBlank()) {
                    Text(meta, color = Color(0xE6FFFFFF), fontSize = 14.sp)
                }
                if (item.overview.isNotBlank()) {
                    Text(
                        item.overview, color = Color(0xCCFFFFFF),
                        fontSize = 13.sp, maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (item.cast.isNotBlank()) {
                    Text(
                        "演职：${item.cast}", color = Color(0xB3FFFFFF),
                        fontSize = 12.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Column {
                        TvActionCapsule(
                            label = when {
                                resumeMs > 0L ->
                                    "继续播放 ${tvFormatMs(resumeMs)}"
                                item.episodes.size > 1 -> "播放"
                                else -> "立即播放"
                            },
                            modifier = Modifier.focusRequester(playFocus)
                                .widthIn(min = 200.dp),
                            accent = true
                        ) { onPlay() }
                        if (resumeMs > 0L && item.durationMs > resumeMs) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Box(
                                modifier = Modifier.width(200.dp).height(3.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(Color(0x40FFFFFF))
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(
                                            (resumeMs.toFloat() /
                                                item.durationMs)
                                                .coerceIn(0f, 1f)
                                        )
                                        .fillMaxHeight()
                                        .background(Color(0xFF38E1FF))
                                )
                            }
                        }
                    }
                    if (resumeMs > 0L) {
                        TvActionCapsule("从头播放") { onPlayFromStart() }
                    }
                    if (item.episodes.size > 1 && onPlayEpisode == null &&
                        onOpenEpisodes != null
                    ) {
                        TvActionCapsule("选集") { onOpenEpisodes() }
                    }
                }
                if (item.episodes.size > 1 && onPlayEpisode != null) {
                    TvEpisodeGrid(
                        item = item,
                        resumeMsForUrl = resumeMsForUrl,
                        onPlay = onPlayEpisode,
                        modifier = Modifier.weight(1f)
                    )
                } else if (relatedItems.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "相关推荐", color = Color.White, fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        lazyItems(relatedItems, key = { it.id }) { related ->
                            TvPosterCard(
                                item = related,
                                config = posterConfigFor(related),
                                modifier = Modifier.width(96.dp),
                                onClick = { onSelectRelated(related) }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 挂载管理整屏子页（v18 修正信息架构）：先列已有挂载（状态/上次扫描行内，
 * 焦点行操作对齐其正下方，OK 进详情：状态/上次扫描/打码地址 +
 * 重新扫描/编辑/停用，删除单独危险操作+确认）；「新增挂载」才进类型选择
 * 网格（第一行居中大扫码，第二/三行八图标同尺寸四列对齐，无“添加挂载”
 * 字样）。无已有挂载时直接显示新增网格。覆盖层不透明 + 焦点陷阱，
 * 底层不可读、不可聚焦。
 */
@Composable
private fun TvMountManagerOverlay(
    mounts: List<TvMount>,
    onDismiss: () -> Unit,
    onQrAdd: () -> Unit,
    onAdd: (TvMountType) -> Unit,
    onEdit: (TvMount) -> Unit,
    onToggle: (TvMount) -> Unit,
    onDelete: (TvMount) -> Unit,
    onRescanMount: (TvMount) -> Unit,
    onRescanAll: () -> Unit,
    onDiagnose: (TvMount) -> Unit = {},
    onReselectLocal: (TvMount) -> Unit = {},
    onRenameLocal: (TvMount) -> Unit = {}
) {
    var focusedMountId by remember { mutableStateOf<String?>(null) }
    var detailMountId by remember { mutableStateOf<String?>(null) }
    var showAddGrid by remember { mutableStateOf(mounts.isEmpty()) }
    var deleteTarget by remember { mutableStateOf<TvMount?>(null) }
    val firstFocus = remember { FocusRequester() }
    val scanFocus = remember { FocusRequester() }
    val addButtonFocus = remember { FocusRequester() }
    val detailBackFocus = remember { FocusRequester() }
    val detailMount = mounts.firstOrNull { it.id == detailMountId }
    var hadMounts by remember { mutableStateOf(mounts.isNotEmpty()) }
    LaunchedEffect(mounts.isEmpty()) {
        if (mounts.isNotEmpty()) {
            hadMounts = true
        } else if (hadMounts) {
            detailMountId = null
            showAddGrid = true
        }
    }
    LaunchedEffect(Unit) {
        delay(60L)
        runCatching { firstFocus.requestFocus() }
    }
    var wasAddGrid by remember { mutableStateOf(showAddGrid) }
    LaunchedEffect(showAddGrid, detailMountId) {
        when {
            detailMountId != null -> {
                delay(60L)
                runCatching { detailBackFocus.requestFocus() }
            }
            showAddGrid && mounts.isNotEmpty() -> {
                delay(60L)
                runCatching { scanFocus.requestFocus() }
            }
            !showAddGrid && wasAddGrid && mounts.isNotEmpty() -> {
                delay(60L)
                runCatching { addButtonFocus.requestFocus() }
            }
        }
        wasAddGrid = showAddGrid
    }
    BackHandler {
        when {
            deleteTarget != null -> deleteTarget = null
            detailMountId != null -> detailMountId = null
            showAddGrid && mounts.isNotEmpty() -> showAddGrid = false
            else -> onDismiss()
        }
    }
    val rows = listOf(
        listOf(
            TvMountType.WEBDAV, TvMountType.EMBY,
            TvMountType.FEINIU, TvMountType.LOCAL
        ),
        listOf(
            TvMountType.JELLYFIN, TvMountType.UGREEN,
            TvMountType.ZSPACE, TvMountType.SMB
        )
    )
    Box(
        modifier = Modifier.fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0B0E14), Color(0xFF101828), Color(0xFF0D111C))
                )
            )
            .focusProperties { exit = { FocusRequester.Cancel } }
            .pointerInput(Unit) {
                // 吞掉覆盖层空白处指针，防穿透点击底层海报。
                detectTapGestures { }
            }
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = 44.dp, vertical = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    when {
                        detailMount != null -> detailMount.displayName()
                        showAddGrid && mounts.isNotEmpty() -> "新增挂载"
                        else -> "影视库与网盘"
                    },
                    color = Color.White, fontSize = 23.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (detailMount == null && !showAddGrid) {
                        TvActionCapsule("重新扫描全部") { onRescanAll() }
                    }
                    TvActionCapsule(
                        "返回",
                        if (detailMount != null) {
                            Modifier.focusRequester(detailBackFocus)
                        } else Modifier
                    ) {
                        when {
                            detailMountId != null -> detailMountId = null
                            showAddGrid && mounts.isNotEmpty() ->
                                showAddGrid = false
                            else -> onDismiss()
                        }
                    }
                }
            }
            TvMountStore.lastLoadError?.let { loadError ->
                Text(
                    tvSanitizeStatus(null, loadError),
                    color = Color(0xFFFCA5A5), fontSize = 14.sp
                )
            }
            when {
                detailMount != null -> {
                    // ---- 已有挂载详情 ----
                    val mount = detailMount
                    val statusText = tvMountStatusText(mount)
                    val lastScanText = tvMountLastScanText(mount)
                    Column(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()
                    ) {
                        listOf(
                            "类型" to if (mount.type == TvMountType.LOCAL) {
                                "本地影片"
                            } else mount.type.label,
                            "连接状态" to statusText,
                            (if (mount.type == TvMountType.SMB) {
                                "上次探测"
                            } else "上次扫描") to lastScanText,
                            "地址" to tvMaskedMountAddress(mount)
                        ).forEach { (label, value) ->
                            Row(
                                modifier = Modifier.fillMaxWidth().height(42.dp)
                                    .padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    label, color = Color(0x99FFFFFF),
                                    fontSize = 14.sp,
                                    modifier = Modifier.width(110.dp)
                                )
                                Text(
                                    value, color = Color.White, fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TvActionCapsule(
                                if (mount.type == TvMountType.SMB) {
                                    "重新探测"
                                } else "重新扫描",
                                accent = true
                            ) { onRescanMount(mount) }
                            if (mount.type == TvMountType.LOCAL) {
                                TvActionCapsule("重新选择目录") {
                                    onReselectLocal(mount)
                                }
                                TvActionCapsule("改名") {
                                    onRenameLocal(mount)
                                }
                            } else {
                                TvActionCapsule("编辑") { onEdit(mount) }
                            }
                            TvActionCapsule("运行诊断") { onDiagnose(mount) }
                            TvActionCapsule(
                                if (mount.enabled) "停用" else "启用"
                            ) { onToggle(mount) }
                        }
                        if (mount.type == TvMountType.SMB) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                "SMB 文件读取未接通：当前仅协议探测，不会扫描出影片。",
                                color = Color(0xFFFBBF24), fontSize = 13.sp
                            )
                        }
                        Spacer(modifier = Modifier.height(22.dp))
                        TvActionCapsule("删除挂载") { deleteTarget = mount }
                    }
                }
                showAddGrid -> {
                    // ---- 新增挂载：居中大扫码 + 八图标四列对齐 ----
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            modifier = Modifier.widthIn(max = 760.dp)
                                .fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                var qrFocused by remember { mutableStateOf(false) }
                                val qrInteraction = remember {
                                    MutableInteractionSource()
                                }
                                val qrHovered by qrInteraction
                                    .collectIsHoveredAsState()
                                val qrShape = RoundedCornerShape(16.dp)
                                Column(
                                    modifier = Modifier.width(400.dp)
                                        .height(80.dp)
                                        .clip(qrShape)
                                        .background(
                                            when {
                                                qrFocused ->
                                                    Color(0xFF38E1FF)
                                                        .copy(alpha = 0.92f)
                                                qrHovered -> Color.White
                                                    .copy(alpha = 0.08f)
                                                else -> Color(0xFF38E1FF)
                                                    .copy(alpha = 0.10f)
                                            }
                                        )
                                        .border(
                                            if (qrFocused) 2.5.dp else 1.dp,
                                            if (qrFocused) Color(0xFF38E1FF)
                                            else Color(0xFF38E1FF)
                                                .copy(alpha = 0.45f),
                                            qrShape
                                        )
                                        .focusRequester(
                                            if (mounts.isEmpty()) firstFocus
                                            else scanFocus
                                        )
                                        .onFocusChanged {
                                            qrFocused = it.isFocused
                                        }
                                        .hoverable(qrInteraction)
                                        .clickable(
                                            interactionSource = qrInteraction,
                                            indication = null
                                        ) { onQrAdd() },
                                    horizontalAlignment =
                                        Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(
                                        "扫码添加",
                                        color = if (qrFocused) {
                                            Color(0xFF06222B)
                                        } else Color.White,
                                        fontSize = 22.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        "手机填写，电视自动接收",
                                        color = if (qrFocused) {
                                            Color(0xFF06222B)
                                        } else Color(0xCCFFFFFF),
                                        fontSize = 13.sp
                                    )
                                }
                            }
                            rows.forEach { row ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement =
                                        Arrangement.spacedBy(14.dp)
                                ) {
                                    row.forEach { type ->
                                        TvMountTypeTile(
                                            type = type,
                                            count = mounts.count {
                                                it.type == type
                                            },
                                            modifier = Modifier.weight(1f)
                                        ) { onAdd(type) }
                                    }
                                }
                            }
                            if (mounts.isEmpty()) {
                                Text(
                                    "还没有挂载：扫码添加，或点上方类型在电视上填写。" +
                                        "同一类型可以添加多个。" +
                                        "SMB 当前未接通，仅协议探测。",
                                    color = Color(0x99FFFFFF), fontSize = 13.sp
                                )
                            }
                        }
                    }
                }
                else -> {
                    // ---- 已有挂载列表（默认页） ----
                    Text(
                        "已保存挂载（${mounts.size}）",
                        color = Color(0xFF38E1FF), fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    mounts.forEach { mount ->
                        val isFocusedMount = focusedMountId == mount.id
                        Column {
                            var rowFocused by remember(mount.id) {
                                mutableStateOf(false)
                            }
                            val rowInteraction = remember(mount.id) {
                                MutableInteractionSource()
                            }
                            val rowHovered by rowInteraction
                                .collectIsHoveredAsState()
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(
                                        when {
                                            rowFocused -> Color(0xFF38E1FF)
                                                .copy(alpha = 0.18f)
                                            rowHovered -> Color.White
                                                .copy(alpha = 0.08f)
                                            else -> Color(0x14FFFFFF)
                                        }
                                    )
                                    .border(
                                        if (rowFocused) 2.dp else 0.dp,
                                        if (rowFocused) Color(0xFF38E1FF)
                                        else Color.Transparent,
                                        RoundedCornerShape(14.dp)
                                    )
                                    .then(
                                        if (mount.id == mounts.first().id) {
                                            Modifier.focusRequester(firstFocus)
                                        } else Modifier
                                    )
                                    .onFocusChanged {
                                        rowFocused = it.isFocused
                                        if (it.isFocused) {
                                            focusedMountId = mount.id
                                        }
                                    }
                                    .hoverable(rowInteraction)
                                    .clickable(
                                        interactionSource = rowInteraction,
                                        indication = null
                                    ) {
                                        focusedMountId = mount.id
                                        detailMountId = mount.id
                                    }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(
                                        mount.displayName(),
                                        color = Color.White,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        if (mount.type == TvMountType.LOCAL) {
                                            "本地影片"
                                        } else mount.type.label,
                                        color = Color(0x99FFFFFF),
                                        fontSize = 12.sp
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        tvMountStatusText(mount),
                                        color = Color(0xCCFFFFFF),
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        tvMountLastScanText(mount),
                                        color = Color(0x80FFFFFF),
                                        fontSize = 12.sp
                                    )
                                }
                            }
                            if (isFocusedMount) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(start = 16.dp),
                                    horizontalArrangement =
                                        Arrangement.spacedBy(10.dp)
                                ) {
                                    TvActionCapsule(
                                        if (mount.type == TvMountType.SMB) {
                                            "重新探测"
                                        } else "重新扫描",
                                        accent = true
                                    ) {
                                        onRescanMount(mount)
                                    }
                                    if (mount.type == TvMountType.LOCAL) {
                                        TvActionCapsule("重新选择目录") {
                                            onReselectLocal(mount)
                                        }
                                        TvActionCapsule("改名") {
                                            onRenameLocal(mount)
                                        }
                                    } else {
                                        TvActionCapsule("编辑") { onEdit(mount) }
                                    }
                                    TvActionCapsule("运行诊断") {
                                        onDiagnose(mount)
                                    }
                                    TvActionCapsule(
                                        if (mount.enabled) "停用" else "启用"
                                    ) { onToggle(mount) }
                                    TvActionCapsule("删除") {
                                        deleteTarget = mount
                                    }
                                }
                            }
                        }
                    }
                    TvActionCapsule(
                        "＋ 新增挂载",
                        Modifier.focusRequester(addButtonFocus),
                        accent = true
                    ) { showAddGrid = true }
                }
            }
        }
        deleteTarget?.let { target ->
            val cancelFocus = remember { FocusRequester() }
            BackHandler { deleteTarget = null }
            TvDialogInitialFocus(cancelFocus, target.id)
            Box(
                modifier = Modifier.fillMaxSize()
                    .background(Color(0x99000000))
                    .tvDialogFocusTrap(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier.width(420.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF1A2130).copy(alpha = 0.78f))
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        "删除挂载「${target.displayName()}」？",
                        color = Color.White, fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "只删除本机挂载记录，不删除服务器上的文件。",
                        color = Color(0xB3FFFFFF), fontSize = 13.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvActionCapsule(
                            "取消", Modifier.focusRequester(cancelFocus)
                        ) { deleteTarget = null }
                        TvActionCapsule("确认删除", danger = true) {
                            onDelete(target)
                            deleteTarget = null
                            focusedMountId = null
                            if (detailMountId == target.id) {
                                detailMountId = null
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvMountTypeTile(
    type: TvMountType,
    count: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val glyph = when (type) {
        TvMountType.WEBDAV -> "W"
        TvMountType.EMBY -> "E"
        TvMountType.FEINIU -> "飞"
        TvMountType.LOCAL -> "本"
        TvMountType.JELLYFIN -> "J"
        TvMountType.UGREEN -> "绿"
        TvMountType.ZSPACE -> "极"
        TvMountType.SMB -> "S"
    }
    val label = if (type == TvMountType.LOCAL) "本地影片" else type.label
    Column(
        modifier = modifier.height(92.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                when {
                    focused -> Color(0xFF38E1FF).copy(alpha = 0.18f)
                    hovered -> Color.White.copy(alpha = 0.08f)
                    else -> Color(0x14FFFFFF)
                }
            )
            .border(
                if (focused) 2.dp else 0.dp,
                if (focused) Color(0xFF38E1FF) else Color.Transparent,
                RoundedCornerShape(16.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .clickable(
                interactionSource = interaction, indication = null
            ) { onClick() },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.size(40.dp).clip(CircleShape)
                .background(
                    if (focused) Color(0xFF38E1FF).copy(alpha = 0.92f)
                    else Color.White.copy(alpha = 0.08f)
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                glyph,
                color = if (focused) Color(0xFF06222B)
                else Color(0xFF38E1FF),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(5.dp))
        Text(
            label, color = Color.White, fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 1
        )
        if (type == TvMountType.SMB) {
            Text(
                "未接通：仅探测", color = Color(0xFFFBBF24), fontSize = 11.sp
            )
        } else if (count > 0) {
            Text(
                "已保存 $count 个", color = Color(0x99FFFFFF), fontSize = 11.sp
            )
        }
    }
}

/**
 * 挂载表单（八类型共用，本地走 SAF 不进此表单）。
 * 所有文本输入统一内置键盘 TvTextInputField（禁止系统输入法直接编辑）：
 * 名称/地址(URL,兼智能粘贴)/端口(NUMBER)/路径/用户名/密码(isPassword)。
 * 智能粘贴：地址框填入完整 URL（键盘或跨屏）即拆协议/地址/端口/路径/账号。
 * 保存必须真发请求验证（登录/PROPFIND/SMB 协商探测），失败分类错误不保存。
 */
@Composable
private fun TvMountFormOverlay(
    initial: TvMount,
    onDismiss: () -> Unit,
    onSaved: (TvMount) -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val type = initial.type
    val parsedInitial = remember(initial.id) {
        tvParseSmartPaste(initial.serverUrl)
    }
    // 全部字段 remember(initial.id)：切换编辑对象不串字段。
    val isNewMount = initial.serverUrl.isBlank()
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var scheme by remember(initial.id) {
        mutableStateOf(
            parsedInitial?.scheme?.takeIf { it == "http" || it == "https" }
                ?: type.defaultScheme
        )
    }
    var host by remember(initial.id) {
        mutableStateOf(
            parsedInitial?.host
                ?: initial.serverUrl.removePrefix("smb://").substringBefore('/')
        )
    }
    var port by remember(initial.id) {
        mutableStateOf(
            when {
                parsedInitial != null && parsedInitial.port.isNotBlank() ->
                    parsedInitial.port
                // 编辑回填不改原端口：原地址无端口保持空，不填默认值。
                !isNewMount -> ""
                else -> type.defaultPort.takeIf { it > 0 }?.toString().orEmpty()
            }
        )
    }
    var path by remember(initial.id) {
        mutableStateOf(
            when {
                type == TvMountType.SMB -> initial.path
                initial.path.isNotBlank() && initial.path != type.defaultPath ->
                    initial.path
                parsedInitial != null && parsedInitial.path.isNotBlank() ->
                    parsedInitial.path
                else -> type.defaultPath
            }
        )
    }
    var user by remember(initial.id) { mutableStateOf(initial.username) }
    var pass by remember(initial.id) { mutableStateOf(initial.password) }
    var domain by remember(initial.id) { mutableStateOf(initial.domain) }
    var verifyCert by remember(initial.id) {
        mutableStateOf(initial.verifyCert)
    }
    var msg by remember(initial.id) {
        mutableStateOf(
            when (type) {
                TvMountType.FEINIU ->
                    "飞牛影视默认 HTTP 8005；请填影视密码（与 NAS 密码可能不同），" +
                        "密码可选；保存将真实登录验证"
                TvMountType.ZSPACE ->
                    "极空间影视默认 HTTP 8021；请先开启媒体库服务、用专用账号；" +
                        "保存将真实登录验证"
                TvMountType.UGREEN ->
                    "绿联云默认 HTTPS 9443；请先在影视中心开启媒体服务器、" +
                        "用专用账号（注意固件要求），密码可选；保存将真实登录验证"
                TvMountType.SMB ->
                    "SMB 文件读取未接通：保存只做协议协商探测，不会扫描影片"
                TvMountType.WEBDAV -> "地址可粘贴完整链接自动拆分；未填路径时使用默认路径"
                else -> "保存将真实登录验证，令牌加密存本机"
            }
        )
    }
    var testing by remember(initial.id) { mutableStateOf(false) }
    var pendingPaste by remember(initial.id) { mutableStateOf<TvSmartPaste?>(null) }

    val nameFocus = remember { FocusRequester() }
    val hostFocus = remember { FocusRequester() }
    val portFocus = remember { FocusRequester() }
    val pathFocus = remember { FocusRequester() }
    val userFocus = remember { FocusRequester() }
    val passFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    TvDialogInitialFocus(hostFocus)

    fun applySmartPaste(text: String): Boolean {
        var normalized = text.trim()
        val lower = normalized.lowercase()
        normalized = when {
            lower.startsWith("emby://") -> "http://" + normalized.substring(7)
            lower.startsWith("jellyfin://") -> "http://" + normalized.substring(11)
            else -> normalized
        }
        val parsed = tvParseSmartPaste(normalized) ?: return false
        if (parsed.scheme !in listOf("http", "https", "smb")) return false
        // 本地预览确认后才覆盖字段；预览全打码，不上屏完整地址/凭据。
        pendingPaste = parsed
        msg = "已解析粘贴链接，请核对预览后点应用"
        return true
    }

    fun confirmSmartPaste() {
        val parsed = pendingPaste ?: return
        scheme = if (type == TvMountType.SMB) "smb"
            else if (parsed.scheme == "smb") "http" else parsed.scheme
        host = parsed.host
        port = parsed.port
        path = parsed.path.removeSuffix("/web/index.html")
            .removeSuffix("/web").removeSuffix("/web/")
            .let { if (it == "/") "" else it }
        // 粘贴无凭据时保留原用户名/密码，禁止掩码/空值回写覆盖。
        if (parsed.username.isNotBlank()) user = parsed.username
        if (parsed.password.isNotBlank()) pass = parsed.password
        pendingPaste = null
        msg = "已应用粘贴链接，请确认各字段后保存"
    }

    /** host 栏手填 host:port（非 IPv6）拆分到端口栏。 */
    fun splitHostPort(text: String): Boolean {
        val value = text.trim()
        if (value.contains("://") || value.startsWith("[")) return false
        val parts = value.split(":")
        if (parts.size != 2) return false
        val portNum = parts[1].toIntOrNull() ?: return false
        if (parts[0].isBlank() || portNum !in 1..65535) return false
        host = parts[0]
        port = portNum.toString()
        return true
    }

    fun candidate(): TvMount {
        // 未改动地址字段时原样返回保存配置，默认值/掩码绝不回写覆盖。
        val untouched = !isNewMount && scheme == (parsedInitial?.scheme ?: scheme) &&
            host == (parsedInitial?.host ?: host) &&
            port == (parsedInitial?.port ?: port) &&
            user == initial.username && pass == initial.password &&
            (path == initial.path || path == type.defaultPath)
        if (untouched) return initial.copy(name = name.trim(), verifyCert = verifyCert)
        val cleanHost = host.trim().trim('/')
        // IPv6 地址拼 URL 必须加方括号（已带方括号不重复加）。
        val hostForUrl = if (cleanHost.contains(':') &&
            !cleanHost.startsWith("[")
        ) "[$cleanHost]" else cleanHost
        val portNum = port.trim().toIntOrNull()
        val serverUrl = when (type) {
            TvMountType.SMB -> buildString {
                append("smb://").append(hostForUrl)
                if (portNum != null && portNum != 445) append(':').append(portNum)
            }
            else -> buildString {
                append(scheme).append("://").append(hostForUrl)
                val isDefault = (scheme == "http" && portNum == 80) ||
                    (scheme == "https" && portNum == 443)
                if (portNum != null && !isDefault) append(':').append(portNum)
                if (type.isMediaServer && path.trim().isNotBlank()) {
                    append('/').append(path.trim().trim('/'))
                }
            }
        }
        // 地址/用户名/密码任一变化都清旧 token/userId，强制重新登录；
        // 只改密码保留旧 token 会拿旧令牌冒充新凭据。
        val unchanged = serverUrl == initial.serverUrl &&
            user.trim() == initial.username && pass == initial.password &&
            domain.trim() == initial.domain
        return initial.copy(
            name = name.trim(),
            serverUrl = serverUrl,
            path = when (type) {
                TvMountType.WEBDAV -> path.trim().ifBlank { "/dav" }
                    .let { if (it.startsWith("/")) it else "/$it" }
                TvMountType.SMB -> path.trim().trim('/')
                else -> path.trim()
            },
            username = user.trim(),
            password = pass,
            verifyCert = verifyCert,
            domain = if (type == TvMountType.SMB) domain.trim() else initial.domain,
            token = if (unchanged) initial.token else "",
            userId = if (unchanged) initial.userId else ""
        )
    }

    fun validate(cand: TvMount): String? {
        val cleanHost = host.trim().trim('/')
        return when {
            cleanHost.isBlank() -> "请填写服务器地址"
            cleanHost.any { it.isWhitespace() || it.isISOControl() } ||
                cleanHost.contains("://") || cleanHost.contains('@') ||
                cleanHost.contains('/') || cleanHost.contains('?') ||
                cleanHost.contains('#') ->
                "服务器地址不正确，请只填主机名或 IP（可粘贴完整链接自动拆分）"
            port.isNotBlank() && (port.trim().toIntOrNull() !in 1..65535) ->
                "端口不正确，请填写 1-65535"
            type.isMediaServer && user.isBlank() -> "请填写用户名"
            // Emby/Jellyfin 无密码用户放行；其余媒体服务按 passwordOptional。
            type.isMediaServer &&
                type !in listOf(TvMountType.EMBY, TvMountType.JELLYFIN) &&
                !type.passwordOptional && pass.isBlank() ->
                "请填写密码"
            type == TvMountType.SMB && path.isBlank() -> "请填写共享名"
            else -> null
        }
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF0B0E14).copy(alpha = 0.72f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .padding(horizontal = 44.dp, vertical = 22.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                if (initial.serverUrl.isBlank()) {
                    "添加${type.label}"
                } else "编辑${type.label}",
                color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold
            )
            TvTextInputField(
                value = name,
                onValueChange = { name = it },
                label = "名称（可选，留空自动获取）",
                placeholder = type.label,
                kind = TvKeyboardKind.TEXT,
                modifier = Modifier.fillMaxWidth()
                    .focusRequester(nameFocus)
                    .focusProperties { down = hostFocus; next = hostFocus }
            )
            if (type != TvMountType.SMB) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("协议", color = Color(0xCCFFFFFF), fontSize = 14.sp)
                    // 切换协议绝不自动改端口（编辑回填覆盖根源）；端口以保存值为准。
                    TvActionCapsule("HTTP", accent = scheme == "http") { scheme = "http" }
                    TvActionCapsule("HTTPS", accent = scheme == "https") { scheme = "https" }
                    if (scheme == "https") {
                        Spacer(modifier = Modifier.width(16.dp))
                        Text("证书校验", color = Color(0xCCFFFFFF), fontSize = 14.sp)
                        Switch(
                            checked = verifyCert,
                            onCheckedChange = { verifyCert = it }
                        )
                        if (!verifyCert) {
                            Text(
                                "已关闭：自签证书可连接，但有中间人风险",
                                color = Color(0xFFFCA5A5), fontSize = 12.sp
                            )
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvTextInputField(
                    value = host,
                    onValueChange = { text ->
                        if (!applySmartPaste(text) && !splitHostPort(text)) {
                            host = text
                        }
                    },
                    label = if (initial.serverUrl.isBlank()) {
                        "服务器地址（可粘贴完整链接）"
                    } else "服务器地址（已打码，可粘贴新链接）",
                    placeholder = "局域网地址或域名",
                    isPassword = initial.serverUrl.isNotBlank(),
                    kind = TvKeyboardKind.URL,
                    onDone = {
                        if (!applySmartPaste(host)) splitHostPort(host)
                    },
                    modifier = Modifier.weight(2.2f)
                        .focusRequester(hostFocus)
                        .focusProperties {
                            up = nameFocus; right = portFocus; down = pathFocus
                            next = portFocus; previous = nameFocus
                        }
                )
                TvTextInputField(
                    value = port,
                    onValueChange = { port = it.filter { c -> c.isDigit() } },
                    label = "端口",
                    placeholder = type.defaultPort.takeIf { it > 0 }
                        ?.toString().orEmpty(),
                    kind = TvKeyboardKind.NUMBER,
                    modifier = Modifier.weight(1f)
                        .focusRequester(portFocus)
                        .focusProperties {
                            up = nameFocus; left = hostFocus; down = userFocus
                            next = pathFocus; previous = hostFocus
                        }
                )
            }
            TvTextInputField(
                value = path,
                onValueChange = { text ->
                    if (!applySmartPaste(text)) path = text
                },
                label = when (type) {
                    TvMountType.WEBDAV -> "路径（默认 /dav，完整路径自动识别）"
                    TvMountType.SMB -> "共享名"
                    else -> "路径（可选）"
                },
                placeholder = type.defaultPath,
                kind = TvKeyboardKind.URL,
                modifier = Modifier.fillMaxWidth()
                    .focusRequester(pathFocus)
                    .focusProperties {
                        up = hostFocus; down = userFocus
                        next = userFocus; previous = portFocus
                    }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvTextInputField(
                    value = user,
                    onValueChange = { user = it },
                    label = if (initial.username.isBlank()) "用户名"
                    else "用户名（已打码）",
                    isPassword = initial.username.isNotBlank(),
                    kind = TvKeyboardKind.TEXT,
                    modifier = Modifier.weight(1f)
                        .focusRequester(userFocus)
                        .focusProperties {
                            up = pathFocus; right = passFocus; down = cancelFocus
                            next = passFocus; previous = pathFocus
                        }
                )
                TvTextInputField(
                    value = pass,
                    onValueChange = { pass = it },
                    label = if (
                        type.passwordOptional ||
                        type in listOf(TvMountType.EMBY, TvMountType.JELLYFIN)
                    ) "密码（可选）" else "密码",
                    isPassword = true,
                    kind = TvKeyboardKind.TEXT,
                    modifier = Modifier.weight(1f)
                        .focusRequester(passFocus)
                        .focusProperties {
                            up = portFocus; left = userFocus; down = saveFocus
                            next = saveFocus; previous = userFocus
                        }
                )
            }
            if (type == TvMountType.SMB) {
                TvTextInputField(
                    value = domain,
                    onValueChange = { domain = it },
                    label = "域 / 工作组（可选）",
                    placeholder = "WORKGROUP",
                    kind = TvKeyboardKind.TEXT,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "SMB 文件读取未接通：保存只做协议探测，不会扫描出影片。",
                    color = Color(0xFFFBBF24), fontSize = 13.sp
                )
            }
            pendingPaste?.let { parsed ->
                Text(
                    "粘贴预览：" + tvSmartPastePreview(parsed),
                    color = Color(0xFFFBBF24), fontSize = 13.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionCapsule("应用粘贴", accent = true) { confirmSmartPaste() }
                    TvActionCapsule("取消粘贴") { pendingPaste = null }
                }
            }
            Text(
                tvSanitizeStatus(null, msg),
                color = Color(0xFF7DD3FC), fontSize = 13.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TvActionCapsule(
                    "取消",
                    Modifier.focusRequester(cancelFocus)
                        .focusProperties {
                            up = userFocus; right = saveFocus; next = saveFocus
                        }
                ) { onDismiss() }
                Spacer(modifier = Modifier.width(12.dp))
                TvActionCapsule(
                    when {
                        testing -> "验证中..."
                        type == TvMountType.SMB -> "探测并保存"
                        else -> "验证并保存"
                    },
                    Modifier.focusRequester(saveFocus)
                        .focusProperties {
                            up = passFocus; left = cancelFocus
                            previous = cancelFocus
                        },
                    accent = true
                ) {
                    if (!testing) {
                        val cand = candidate()
                        val invalid = validate(cand)
                        if (invalid != null) {
                            msg = invalid
                        } else {
                            testing = true
                            msg = "正在真实验证连接..."
                            scope.launch {
                                when (type) {
                                    TvMountType.WEBDAV -> {
                                        // 详细测试：默认路径失败时探测真实根，
                                        // resolvedPath 自动填回表单并随保存落盘。
                                        val result = TvWebDavScanner
                                            .testConnectionDetailed(
                                                cand.toWebDavConfig(),
                                                context = context
                                            )
                                        testing = false
                                        msg = tvSanitizeStatus(
                                            cand, result.diagnostic.message
                                        )
                                        if (result.ok) {
                                            val resolved = result.resolvedConfig
                                            val savedMount = if (resolved != null) {
                                                path = resolved.path
                                                cand.copy(
                                                    serverUrl = resolved.serverUrl,
                                                    path = resolved.path,
                                                    username = cand.username
                                                        .ifBlank { resolved.username },
                                                    password = cand.password
                                                        .ifEmpty { resolved.password }
                                                )
                                            } else if (result.resolvedPath
                                                .isNotBlank()
                                            ) {
                                                // 回填同步改 serverUrl=origin，
                                                // 不只改 path。
                                                val fb = cand.toWebDavConfig()
                                                    .withResolvedPath(
                                                        result.resolvedPath
                                                    )
                                                path = fb.path
                                                cand.copy(
                                                    serverUrl = fb.serverUrl,
                                                    path = fb.path,
                                                    username = cand.username
                                                        .ifBlank { fb.username },
                                                    password = cand.password
                                                        .ifEmpty { fb.password }
                                                )
                                            } else cand
                                            onSaved(savedMount)
                                        }
                                    }
                                    TvMountType.EMBY, TvMountType.JELLYFIN,
                                    TvMountType.FEINIU, TvMountType.ZSPACE,
                                    TvMountType.UGREEN -> {
                                        val (loggedIn, detail) =
                                            TvMediaServerClient.login(cand, context)
                                        testing = false
                                        msg = tvSanitizeStatus(cand, detail)
                                        if (loggedIn != null) onSaved(loggedIn)
                                    }
                                    TvMountType.SMB -> {
                                        val diagnostic =
                                            TvSmbProbe.probeDiagnostic(cand)
                                        testing = false
                                        msg = tvSanitizeStatus(
                                            cand,
                                            "未接通：仅协议探测；" +
                                                diagnostic.message
                                        )
                                        if (!diagnostic.isError) onSaved(cand)
                                    }
                                    TvMountType.LOCAL -> {
                                        // 本地挂载禁止表单保存（防毁 SAF URI）。
                                        testing = false
                                        msg = "本地挂载请重新选择目录或改名，" +
                                            "不能在此编辑"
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


private fun tvDisplayTitle(item: TvMediaItem): String {
    val title = item.title.trim()
    // 无信息标题（如分享链接默认名）不展示，改用真实分类/类型兜底。
    return if (title.isBlank() || title.contains("链接分享") ||
        title.contains("来自分享")
    ) {
        item.category.ifBlank { item.genre }.ifBlank { "影片" }
    } else title
}
