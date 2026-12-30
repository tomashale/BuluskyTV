package com.bulusky.tv.tv

import android.content.Intent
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
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
 * 静音真实片段预览：约 30 秒循环，从续播点或中段起播；
 * 不写历史、不改续播进度（只读 resumeMs）；失活即停，离开组合即释放。
 */
@Composable
internal fun TvPreviewPlayer(
    playUrl: String,
    headers: Map<String, String>,
    resumeMs: Long,
    active: Boolean,
    modifier: Modifier = Modifier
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
    LaunchedEffect(playUrl, headers, active) {
        if (!active || playUrl.isBlank()) {
            player.pause()
            return@LaunchedEffect
        }
        windowStartMs = -1L
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("BuluskyTV-AndroidTV/1.0")
            .apply {
                if (headers.isNotEmpty()) setDefaultRequestProperties(headers)
            }
        val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)
        val source = DefaultMediaSourceFactory(dataSourceFactory)
            .createMediaSource(MediaItem.fromUri(playUrl))
        player.stop()
        player.clearMediaItems()
        player.setMediaSource(source)
        player.volume = 0f
        player.prepare()
        player.playWhenReady = true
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
    val scope = rememberCoroutineScope()

    var mounts by remember { mutableStateOf(TvMountStore.load(context)) }
    var items by remember { mutableStateOf<List<TvMediaItem>>(emptyList()) }
    var statusText by remember {
        mutableStateOf(
            tvSanitizeStatus(null, TvMountStore.lastLoadError ?: "正在加载影视库...")
        )
    }
    var isScanning by remember { mutableStateOf(false) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    // WebDAV 目录缓存跨扫描复用（ETag/修改时间校验，进程内 LRU）。
    val webDavDirCache = TvWebDavSharedCache.cache
    var showMountManager by remember { mutableStateOf(initialShowMountManager) }
    var editingMount by remember { mutableStateOf<TvMount?>(null) }
    var episodeItem by remember { mutableStateOf<TvMediaItem?>(null) }
    var detailItem by remember { mutableStateOf<TvMediaItem?>(null) }
    var menuItem by remember { mutableStateOf<TvMediaItem?>(null) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var previewId by remember { mutableStateOf<String?>(null) }
    var lastFocusedItemId by remember { mutableStateOf<String?>(null) }
    val cardFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val initialFocus = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    var overlayWasOpen by remember { mutableStateOf(false) }

    fun handleLibraryBack() {
        when {
            menuItem != null -> menuItem = null
            editingMount != null -> editingMount = null
            episodeItem != null -> episodeItem = null
            detailItem != null -> detailItem = null
            showMountManager -> showMountManager = false
            else -> onBack()
        }
    }
    val overlayOpen = menuItem != null || editingMount != null || episodeItem != null ||
        detailItem != null || showMountManager
    LaunchedEffect(overlayOpen) {
        if (overlayOpen) {
            overlayWasOpen = true
        } else if (overlayWasOpen) {
            overlayWasOpen = false
            delay(60L)
            val target = lastFocusedItemId?.let { cardFocusRequesters[it] }
            val restored = target != null &&
                runCatching { target.requestFocus() }.isSuccess
            if (!restored) runCatching { initialFocus.requestFocus() }
        }
    }
    BackHandler { handleLibraryBack() }
    val initialBackTick = remember { backRequestTick }
    LaunchedEffect(backRequestTick) {
        if (backRequestTick > initialBackTick) handleLibraryBack()
    }
    LaunchedEffect(items) {
        if (items.isNotEmpty()) onItemsChanged(items)
        // 在线刮削：缓存先补空字段上墙（不覆盖 NFO/服务端数据），
        // 缺海报/简介后台限速入队，边刮边更新；受保护内容引擎内过滤。
        if (items.isNotEmpty()) {
            val enriched = items.map { TvMetadataScraper.enrich(context, it) }
            if (enriched != items) {
                items = enriched
            } else {
                TvMetadataScraper.enqueue(context, items)
            }
        }
    }
    // 刮削新结果到达：重新合并上墙；空集表示整库重刮请求，重新入队。
    val latestItems by rememberUpdatedState(items)
    DisposableEffect(Unit) {
        TvMetadataScraper.onResultsUpdated = { _ ->
            scope.launch {
                val current = latestItems
                if (current.isNotEmpty()) {
                    val enriched = current.map {
                        TvMetadataScraper.enrich(context, it)
                    }
                    if (enriched != current) items = enriched
                    TvMetadataScraper.enqueue(context, enriched)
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

    /**
     * 增量扫描：先显示缓存，逐挂载/逐页更新上墙，进度可见可取消；
     * 单挂载重扫只替换该挂载结果。WebDAV 走 scanIncremental 边扫边上墙
     * （批次回调切主线程 + 进度），目录缓存复用，探测路径自动填回保存。
     */
    fun triggerScan(targets: List<TvMount> = mounts, onlyMountId: String? = null) {
        val enabled = targets.filter {
            it.enabled && (onlyMountId == null || it.id == onlyMountId)
        }
        if (enabled.isEmpty()) {
            statusText = if (targets.isEmpty()) {
                "尚未挂载影视库，可扫码添加或手动添加"
            } else "挂载已停用，可在挂载管理中启用"
            if (onlyMountId == null && targets.isEmpty()) items = emptyList()
            return
        }
        scanJob?.cancel()
        scanJob = scope.launch {
            val currentScanJob = coroutineContext[Job]
            isScanning = true
            val byMount = items.groupBy { mountIdOf(it) }.toMutableMap()
            var currentMounts = targets
            val errors = mutableListOf<String>()
            val partialWarnings = mutableListOf<String>()
            var lastPublishMs = 0L
            fun publish() {
                // 几万部时 flatten+distinct+sort 是 O(n log n)，只在节流/收尾时做。
                items = byMount.values.flatten()
                    .distinctBy { it.id }
                    .sortedByDescending { it.updatedAt }
                lastPublishMs = System.currentTimeMillis()
            }
            /** 增量批次上墙节流：最多每 500ms 全量发布一次，避免 O(n²)。 */
            fun publishThrottled() {
                if (System.currentTimeMillis() - lastPublishMs >= 500L) publish()
            }
            fun recordScan(mount: TvMount, ok: Boolean, message: String) {
                val clean = tvSanitizeStatus(mount, message)
                currentMounts = currentMounts.map {
                    if (it.id == mount.id) {
                        it.copy(
                            lastScanMs = System.currentTimeMillis(),
                            lastScanStatus = clean
                        )
                    } else it
                }
                persistMounts(currentMounts)
                if (!ok) errors.add("${mount.displayName()}：$clean")
            }
            try {
                for (mount in enabled) {
                    statusText = "${mount.displayName()}：正在扫描，已显示 ${items.size} 部"
                    when (mount.type) {
                        TvMountType.WEBDAV -> {
                            val batchItems = mutableListOf<TvMediaItem>()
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
                            val result = TvWebDavScanner.scanIncremental(
                                mount.toWebDavConfig(),
                                maxDepth = 10,
                                concurrency = 6,
                                maxDirs = 100_000,
                                cache = webDavDirCache
                            ) { batch, progress ->
                                // 批次回调在 IO 线程：只累积不拷贝全量快照；
                                // 切主线程后按 500ms 节流上墙+进度（几万部防 O(n²)）。
                                synchronized(batchItems) {
                                    batchItems.addAll(mapWebDavItems(batch))
                                }
                                scope.launch {
                                    if (currentScanJob?.isActive != true) {
                                        return@launch
                                    }
                                    if (System.currentTimeMillis() -
                                        lastPublishMs >= 500L
                                    ) {
                                        byMount[mount.id] =
                                            synchronized(batchItems) {
                                                batchItems.toList()
                                            }
                                        publish()
                                        statusText =
                                            "${mount.displayName()}：正在扫描，" +
                                            "已发现 ${progress.foundVideos} 部" +
                                            "（已扫 ${progress.scannedDirs} 个目录，" +
                                            "已显示 ${items.size} 部）"
                                    }
                                }
                            }
                            val mapped = mapWebDavItems(result.items)
                            // 整轮失败且无结果时保留旧墙面，不清空已扫影片。
                            if (mapped.isNotEmpty() ||
                                !result.diagnostic.isError
                            ) {
                                byMount[mount.id] = mapped
                                publish()
                            }
                            // 探测路径回填：同步改 serverUrl=origin（照表单
                            // withResolvedPath），不只改 path，避免基础路径重复拼。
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
                                currentMounts = currentMounts.map {
                                    if (it.id == mount.id) effectiveMount else it
                                }
                            }
                            val diagnostic = result.diagnostic
                            // 截断/部分失败上屏：不报完整计数。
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
                            if (partialNotes.isNotEmpty() && !diagnostic.isError) {
                                partialWarnings.add(
                                    "${mount.displayName()}：" +
                                        partialNotes.joinToString("；")
                                )
                            }
                            recordScan(
                                effectiveMount,
                                !diagnostic.isError || mapped.isNotEmpty(),
                                when {
                                    diagnostic.isError -> diagnostic.message
                                    partialNotes.isNotEmpty() ->
                                        "已扫描 ${mapped.size} 部（" +
                                            partialNotes.joinToString("；") + "）"
                                    else -> "已扫描 ${mapped.size} 部"
                                }
                            )
                        }
                        TvMountType.EMBY, TvMountType.JELLYFIN,
                        TvMountType.FEINIU, TvMountType.ZSPACE, TvMountType.UGREEN -> {
                            var active = mount
                            if (active.token.isBlank() || active.userId.isBlank()) {
                                val (loggedIn, loginMsg) = TvMediaServerClient.login(active)
                                if (loggedIn == null) {
                                    // 登录失败保留旧墙面，不清空已扫影片。
                                    recordScan(mount, false, loginMsg)
                                    continue
                                }
                                active = loggedIn
                                currentMounts = currentMounts.map {
                                    if (it.id == active.id) active else it
                                }
                                persistMounts(currentMounts)
                            }
                            val (fetched, err) =
                                TvMediaServerClient.fetchLibraryIncremental(active) { batch ->
                                    byMount[mount.id] = batch
                                    publishThrottled()
                                    statusText = "${mount.displayName()}：正在扫描，" +
                                        "已显示 ${items.size} 部"
                                }
                            // 分页异常/整轮失败且无结果时保留旧墙面不清墙；
                            // 部分结果（fetched 非空带 err）照常上墙并明示不完整。
                            if (fetched.isNotEmpty() || err == null) {
                                byMount[mount.id] = fetched
                                publish()
                            }
                            if (err != null && fetched.isNotEmpty()) {
                                partialWarnings.add(
                                    "${mount.displayName()}：" +
                                        tvSanitizeStatus(mount, err)
                                )
                            }
                            recordScan(
                                mount, err == null || fetched.isNotEmpty(),
                                err ?: "已扫描 ${fetched.size} 部"
                            )
                        }
                        TvMountType.LOCAL -> {
                            var localTruncated = false
                            val scanned = scanLocalTree(
                                context, mount,
                                onTruncated = { localTruncated = true }
                            ) { batch ->
                                byMount[mount.id] = batch
                                publishThrottled()
                                statusText = "${mount.displayName()}：正在扫描，" +
                                    "已显示 ${items.size} 部"
                            }
                            byMount[mount.id] = scanned
                            publish()
                            if (localTruncated) {
                                partialWarnings.add(
                                    "${mount.displayName()}：" +
                                        "目录数已达安全上限，结果可能不完整"
                                )
                            }
                            recordScan(
                                mount, scanned.isNotEmpty(),
                                when {
                                    scanned.isEmpty() ->
                                        "未发现视频或目录授权已失效（路径问题）"
                                    localTruncated ->
                                        "已扫描 ${scanned.size} 部" +
                                            "（目录数已达安全上限，结果可能不完整）"
                                    else -> "已扫描 ${scanned.size} 部"
                                }
                            )
                        }
                        TvMountType.SMB -> {
                            val (reachable, detail) = TvSmbProbe.probe(mount)
                            // SMB 读取未接通：保留旧墙面，不清空。
                            recordScan(mount, false, detail)
                            if (reachable) {
                                statusText = "${mount.displayName()}：$detail"
                            }
                        }
                    }
                }
                TvLibraryCache.save(context, currentMounts, items)
                val baseStatus = when {
                    items.isNotEmpty() && errors.isEmpty() &&
                        partialWarnings.isEmpty() ->
                        "已扫描 ${items.size} 部影片（${enabled.size} 个挂载）"
                    items.isNotEmpty() && errors.isNotEmpty() ->
                        "已扫描 ${items.size} 部影片；部分挂载失败：${errors.first()}"
                    items.isNotEmpty() ->
                        "已扫描 ${items.size} 部影片；${partialWarnings.first()}"
                    errors.isNotEmpty() -> errors.first()
                    partialWarnings.isNotEmpty() -> partialWarnings.first()
                    else -> "已连通，但挂载中未发现视频文件"
                }
                statusText = TvMountStore.lastLoadError?.let { loadError ->
                    "$loadError；$baseStatus"
                } ?: baseStatus
            } catch (e: CancellationException) {
                statusText = "扫描已取消，已显示 ${items.size} 部（保留已扫结果）"
                throw e
            } finally {
                isScanning = false
            }
        }
    }

    val localDirLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val mount = TvMount(
                type = TvMountType.LOCAL, name = "本地影片", serverUrl = uri.toString(),
                path = ""
            )
            val next = mounts + mount
            persistMounts(next)
            showMountManager = false
            triggerScan(next)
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
        // 旧单 WebDAV 配置只在挂载 save 回读校验通过后由 store 清理，
        // 进页面禁止无条件清（迁移未落盘时会丢旧配置）。
        // 先上缓存墙，后台增量刷新，禁止白屏全量重扫。
        val cached = TvLibraryCache.load(context, mounts)
        if (cached.isNotEmpty()) {
            items = cached
            statusText = "已显示上次扫描的 ${cached.size} 部，正在后台刷新..."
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
        triggerScan()
    }
    DisposableEffect(Unit) {
        onDispose { scanJob?.cancel() }
    }
    // 设置页点「编辑」直达该挂载表单（id 可带 #tick 重复定位）。
    LaunchedEffect(initialEditMountId) {
        val targetId = initialEditMountId?.substringBefore('#')?.takeIf { it.isNotBlank() }
        if (targetId != null) {
            val target = mounts.firstOrNull { it.id == targetId }
                ?: TvMountStore.load(context).firstOrNull { it.id == targetId }
            if (target != null) {
                showMountManager = true
                editingMount = target
            }
        }
    }

    // 受保护隔离：未解锁受保护条目不进列表、不进预览（与直播同一口径）。
    val visibleItems = remember(items, securityUnlocked) {
        val base = if (securityUnlocked) items else items.filter { item ->
            !TvPinLockManager.isTitleProtected(
                context, item.title, item.category, item.genre, item.subText
            )
        }
        base.sortedByDescending { it.updatedAt }
    }
    val selectedItem = visibleItems.firstOrNull { it.id == selectedId }
        ?: visibleItems.firstOrNull()
    // 快速移动防抖：停稳 450ms 才拉流预览，详情随选中同步切换。
    LaunchedEffect(selectedItem?.id) {
        if (selectedItem == null) {
            previewId = null
        } else {
            delay(450L)
            previewId = selectedItem.id
        }
    }
    val previewItem = visibleItems.firstOrNull { it.id == previewId }
    LaunchedEffect(visibleItems.isEmpty(), showMountManager) {
        if (!showMountManager && editingMount == null) {
            delay(80L)
            if (lastFocusedItemId == null) {
                runCatching { initialFocus.requestFocus() }
            }
        }
    }

    fun playDirect(item: TvMediaItem, fromStart: Boolean = false) {
        val (episodeTitle, url, resume) = tvResumeEpisode(item, resumeMsForUrl)
        if (url.isNotBlank()) {
            onPlayVideo(item, episodeTitle, url, if (fromStart) 0L else resume)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0B0E14))) {
        // 整屏真实预览层 + 连续渐变，海报/详情悬浮其上，无硬分割。
        val previewEpisode = previewItem?.let { tvResumeEpisode(it, resumeMsForUrl) }
        if (previewItem != null && previewEpisode != null &&
            previewEpisode.second.isNotBlank()
        ) {
            TvPreviewPlayer(
                playUrl = previewEpisode.second,
                headers = previewItem.headers,
                resumeMs = previewEpisode.third,
                active = !overlayOpen,
                modifier = Modifier.fillMaxSize()
            )
        } else if (selectedItem != null && selectedItem.posterUrl.isNotBlank()) {
            TvLibraryPoster(
                selectedItem, Modifier.fillMaxSize(),
                config = posterConfigFor(selectedItem), maxWidth = 1280
            )
        }
        Box(
            modifier = Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF0B0E14).copy(alpha = 0.55f),
                        Color(0xFF0B0E14).copy(alpha = 0.18f),
                        Color(0xFF0B0E14).copy(alpha = 0.88f)
                    )
                )
            )
        )

        Column(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = 36.dp, vertical = 18.dp)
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
                        tvSanitizeStatus(null, statusText),
                        color = Color(0xB3FFFFFF), fontSize = 13.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 3.dp).widthIn(max = 560.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (isScanning) {
                        TvActionCapsule("取消扫描") { scanJob?.cancel() }
                    } else {
                        TvActionCapsule("刷新扫描") { triggerScan() }
                    }
                    TvActionCapsule("挂载管理（${mounts.size}）") {
                        showMountManager = true
                    }
                    TvActionCapsule("返回") { handleLibraryBack() }
                }
            }

            if (selectedItem != null) {
                Spacer(modifier = Modifier.height(14.dp))
                Column(modifier = Modifier.fillMaxWidth(0.72f)) {
                    Text(
                        selectedItem.title, color = Color.White, fontSize = 34.sp,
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
                    Spacer(modifier = Modifier.height(10.dp))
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

            Spacer(modifier = Modifier.height(16.dp))

            if (visibleItems.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            when {
                                isScanning -> "正在扫描挂载影片与海报..."
                                mounts.isEmpty() -> "尚未挂载影视库"
                                else -> "尚未加载到影片资源"
                            },
                            color = Color(0xE6FFFFFF), fontSize = 17.sp
                        )
                        if (!isScanning) {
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
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(visibleItems, key = { it.id }) { item ->
                        TvPosterCard(
                            item = item,
                            config = posterConfigFor(item),
                            modifier = Modifier.focusRequester(
                                if (item.id == visibleItems.first().id) {
                                    initialFocus
                                } else {
                                    cardFocusRequesters.getOrPut(item.id) {
                                        FocusRequester()
                                    }
                                }
                            ),
                            isFavorite = filmFavoriteIds.contains(item.id),
                            isSelected = item.id == selectedItem?.id,
                            onFocused = {
                                lastFocusedItemId = item.id
                                selectedId = item.id
                            },
                            onHover = { selectedId = item.id },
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
                    persistMounts(mounts.map {
                        if (it.id == mount.id) it.copy(enabled = !it.enabled) else it
                    })
                },
                onDelete = { mount ->
                    persistMounts(mounts.filter { it.id != mount.id })
                    items = items.filter { mountIdOf(it) != mount.id }
                },
                onRescanMount = { mount ->
                    showMountManager = false
                    triggerScan(mounts, onlyMountId = mount.id)
                },
                onRescanAll = {
                    showMountManager = false
                    triggerScan()
                }
            )
        }

        editingMount?.let { mount ->
            TvMountFormOverlay(
                initial = mount,
                onDismiss = { editingMount = null },
                onSaved = { saved ->
                    val exists = mounts.any { it.id == saved.id }
                    val next = if (exists) {
                        mounts.map { if (it.id == saved.id) saved else it }
                    } else mounts + saved
                    persistMounts(next)
                    editingMount = null
                    showMountManager = false
                    triggerScan(next, onlyMountId = saved.id)
                }
            )
        }

        detailItem?.let { item ->
            val related = visibleItems.filter {
                it.id != item.id &&
                    (it.category == item.category || it.genre == item.genre)
            }.take(10)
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
                previewPlayUrl = tvResumeEpisode(item, resumeMsForUrl).second
            )
        }

        episodeItem?.let { item ->
            TvEpisodeOverlay(
                item = item,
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
                    if (TvPinLockManager.isTitleProtected(
                            context, item.title, item.category,
                            item.genre, item.subText
                        )
                    ) {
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

    suspend fun walk(docId: String, depth: Int) {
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
        val posters = children.filter {
            it.name.substringAfterLast('.', "").lowercase() in imageExt
        }.associateBy { it.name.substringBeforeLast('.').lowercase() }
        for (child in children) {
            if (child.mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                walk(child.docId, depth + 1)
            } else {
                val ext = child.name.substringAfterLast('.', "").lowercase()
                if (ext in videoExt) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(
                        treeUri, child.docId
                    )
                    val title = child.name.substringBeforeLast('.')
                    val poster = posters[title.lowercase()]?.let {
                        DocumentsContract.buildDocumentUriUsingTree(
                            treeUri, it.docId
                        ).toString()
                    }.orEmpty()
                    out.add(
                        TvMediaItem(
                            id = "mount:${mount.id}:${child.docId}",
                            title = title,
                            category = "电影",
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
                    if (out.size % 500 == 0) onBatch(out.toList())
                }
            }
        }
    }
    walk(rootDocId, 0)
    onBatch(out.toList())
    out
}

/** 真实海报加载（带条目 headers）；无海报/失败不渲染假图。 */
@Composable
internal fun TvLibraryPoster(
    item: TvMediaItem,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    config: TvWebDavConfig = TvWebDavConfig(),
    maxWidth: Int = 420
) {
    val context = LocalContext.current
    var posterBitmap by remember(item.posterUrl, maxWidth) {
        mutableStateOf<Bitmap?>(null)
    }
    LaunchedEffect(item.posterUrl, item.headers, config, maxWidth) {
        posterBitmap = if (item.posterUrl.isNotBlank()) {
            // 传真实挂载配置回源；空配置时扫描器以 posterUrl origin 建
            // session，caller headers 只发给该 origin。
            TvWebDavScanner.loadPosterBitmap(
                context, item.posterUrl, config, item.headers, maxWidth
            )
        } else null
    }
    val bmp = posterBitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = item.title,
            contentScale = contentScale,
            modifier = modifier
        )
    }
}

/**
 * 海报卡：半透明融入背景，未聚焦略暗，聚焦清晰 + 单青框；
 * 方向键焦点与指针 hover/点击都能选，长按出菜单。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TvPosterCard(
    item: TvMediaItem,
    modifier: Modifier = Modifier,
    config: TvWebDavConfig = TvWebDavConfig(),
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
                    width = if (isFocused || hovered) 2.5.dp else 0.dp,
                    color = if (isFocused || hovered) {
                        Color(0xFF38E1FF)
                    } else Color.Transparent,
                    shape = RoundedCornerShape(10.dp)
                )
        ) {
            if (item.posterUrl.isNotBlank()) {
                TvLibraryPoster(item, Modifier.fillMaxSize(), config = config)
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        item.title.take(2), color = Color(0x66FFFFFF),
                        fontSize = 26.sp, fontWeight = FontWeight.Bold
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
            item.title,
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
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = modifier
            .then(
                when {
                    focused || hovered -> Modifier.clip(RoundedCornerShape(18.dp))
                        .background(
                            if (accent) Color(0xFF0E7490) else Color.White
                        )
                    accent -> Modifier.clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF38E1FF).copy(alpha = 0.28f))
                    else -> Modifier.tvGlassSurface(
                        LocalTvGlassSpec.current, 18,
                        Color(0xFF232838).copy(alpha = 0.72f)
                    )
                }
            )
            .border(
                if (focused || hovered || accent) 1.5.dp else 0.dp,
                if (focused || hovered || accent) {
                    Color(0xFF38E1FF)
                } else Color.Transparent,
                RoundedCornerShape(18.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 7.dp)
    ) {
        Text(
            label,
            color = if ((focused || hovered) && !accent) {
                Color(0xFF14161C)
            } else Color.White,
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
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0x80000000)),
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

@Composable
internal fun TvEpisodeOverlay(
    item: TvMediaItem,
    resumeMsForUrl: (String) -> Long = { 0L },
    onDismiss: () -> Unit,
    onPlay: (String, String) -> Unit
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xD90B0E14))
            .padding(horizontal = 48.dp, vertical = 36.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                item.title, color = Color.White, fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                "选集 · 共 ${item.episodes.size} 集",
                color = Color(0xB3FFFFFF), fontSize = 14.sp
            )
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                itemsIndexed(item.episodes, key = { index, ep -> "$index:${ep.second}" }) { _, (title, url) ->
                    val resume = resumeMsForUrl(url)
                    TvActionCapsule(
                        label = if (resume > 0L) {
                            "$title · 看到 ${tvFormatMs(resume)}"
                        } else title,
                        modifier = if (url == item.episodes.first().second) {
                            Modifier.focusRequester(firstFocus)
                        } else Modifier
                    ) { onPlay(title, url) }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TvActionCapsule("关闭") { onDismiss() }
            }
        }
    }
}

/**
 * 影片详情（定版）：整屏静音预览/背景连续无硬分割，标题一次，
 * 真实元数据有才显示；继续播放透明青色液态玻璃 + 真实续播位置，
 * 进度线只在主按钮下，从头播放独立，无下载按钮；
 * 相关推荐同库真实条目竖版半透明海报。默认焦点继续播放，再 OK 全屏。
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
    posterConfigFor: (TvMediaItem) -> TvWebDavConfig = { posterConfig }
) {
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(item.id) {
        delay(60L)
        runCatching { playFocus.requestFocus() }
    }
    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0B0E14))) {
        if (previewPlayUrl.isNotBlank()) {
            TvPreviewPlayer(
                playUrl = previewPlayUrl,
                headers = item.headers,
                resumeMs = resumeMs,
                active = true,
                modifier = Modifier.fillMaxSize()
            )
        } else if (item.posterUrl.isNotBlank()) {
            TvLibraryPoster(
                item, Modifier.fillMaxSize(),
                config = posterConfig, maxWidth = 1280
            )
        }
        Box(
            modifier = Modifier.fillMaxSize().background(
                Brush.horizontalGradient(
                    colors = listOf(
                        Color(0xFF0B0E14).copy(alpha = 0.88f),
                        Color(0xFF0B0E14).copy(alpha = 0.45f),
                        Color.Transparent
                    )
                )
            )
        )
        Column(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = 48.dp, vertical = 32.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TvActionCapsule("‹ 返回") { onDismiss() }
                TvActionCapsule(if (isFavorite) "♥ 已收藏" else "♡ 收藏") {
                    onToggleFavorite()
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                item.title, color = Color.White, fontSize = 40.sp,
                fontWeight = FontWeight.Bold, maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(0.72f)
            )
            val meta = tvMetaLine(item)
            if (meta.isNotBlank()) {
                Text(meta, color = Color(0xE6FFFFFF), fontSize = 15.sp)
            }
            if (item.overview.isNotBlank()) {
                Text(
                    item.overview, color = Color(0xCCFFFFFF), fontSize = 14.sp,
                    maxLines = 4, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(0.68f)
                )
            }
            if (item.cast.isNotBlank()) {
                Text(
                    "演职：${item.cast}", color = Color(0xB3FFFFFF),
                    fontSize = 13.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(0.68f)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column {
                    TvActionCapsule(
                        label = when {
                            resumeMs > 0L -> "继续播放 ${tvFormatMs(resumeMs)}"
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
                                        (resumeMs.toFloat() / item.durationMs)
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
                if (item.episodes.size > 1 && onOpenEpisodes != null) {
                    TvActionCapsule("选集") { onOpenEpisodes() }
                }
            }
            if (relatedItems.isNotEmpty()) {
                Spacer(modifier = Modifier.height(18.dp))
                Text(
                    "相关推荐", color = Color.White, fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    lazyItems(relatedItems, key = { it.id }) { related ->
                        TvPosterCard(
                            item = related,
                            config = posterConfigFor(related),
                            modifier = Modifier.width(128.dp),
                            onClick = { onSelectRelated(related) }
                        )
                    }
                }
            }
        }
    }
}

/**
 * 挂载管理定版整屏子页：第一行居中大扫码，第二/三行八图标同尺寸四列对齐，
 * 无“添加挂载”字样；已连接挂载状态/上次扫描在下方列表，
 * 焦点挂载操作对齐在其正下方，删除二次确认，不暴露地址账号。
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
    onRescanAll: () -> Unit
) {
    val qrFocus = remember { FocusRequester() }
    var focusedMountId by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<TvMount?>(null) }
    LaunchedEffect(Unit) {
        delay(60L)
        runCatching { qrFocus.requestFocus() }
    }
    BackHandler(enabled = deleteTarget != null) { deleteTarget = null }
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
    Box(modifier = Modifier.fillMaxSize().background(Color(0xF20B0E14))) {
        Column(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = 56.dp, vertical = 30.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "影视库与网盘", color = Color.White, fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionCapsule("重新扫描全部") { onRescanAll() }
                    TvActionCapsule("返回") { onDismiss() }
                }
            }
            TvMountStore.lastLoadError?.let { loadError ->
                Text(
                    tvSanitizeStatus(null, loadError),
                    color = Color(0xFFFCA5A5), fontSize = 14.sp
                )
            }
            // 第一行：居中大号扫码添加（默认焦点）
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                var qrFocused by remember { mutableStateOf(false) }
                val qrInteraction = remember { MutableInteractionSource() }
                val qrHovered by qrInteraction.collectIsHoveredAsState()
                Column(
                    modifier = Modifier.width(520.dp).height(104.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(
                            if (qrFocused || qrHovered) {
                                Color(0xFF0E7490).copy(alpha = 0.85f)
                            } else Color(0xFF38E1FF).copy(alpha = 0.16f)
                        )
                        .border(
                            1.5.dp, Color(0xFF38E1FF), RoundedCornerShape(20.dp)
                        )
                        .focusRequester(qrFocus)
                        .onFocusChanged { qrFocused = it.isFocused }
                        .hoverable(qrInteraction)
                        .clickable { onQrAdd() },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        "扫码添加", color = Color.White, fontSize = 26.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "手机填写，电视自动接收",
                        color = Color(0xCCFFFFFF), fontSize = 14.sp
                    )
                }
            }
            rows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    row.forEach { type ->
                        TvMountTypeTile(
                            type = type,
                            count = mounts.count { it.type == type },
                            modifier = Modifier.weight(1f)
                        ) { onAdd(type) }
                    }
                }
            }
            if (mounts.isNotEmpty()) {
                Text(
                    "已连接", color = Color.White, fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                mounts.forEach { mount ->
                    val isFocusedMount = focusedMountId == mount.id
                    Column {
                        var rowFocused by remember(mount.id) { mutableStateOf(false) }
                        val rowInteraction = remember(mount.id) {
                            MutableInteractionSource()
                        }
                        val rowHovered by rowInteraction.collectIsHoveredAsState()
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (rowFocused || rowHovered) {
                                        Color(0xFF38E1FF).copy(alpha = 0.18f)
                                    } else Color(0x14FFFFFF)
                                )
                                .border(
                                    if (rowFocused || rowHovered) 1.5.dp else 0.dp,
                                    if (rowFocused || rowHovered) {
                                        Color(0xFF38E1FF)
                                    } else Color.Transparent,
                                    RoundedCornerShape(14.dp)
                                )
                                .onFocusChanged {
                                    rowFocused = it.isFocused
                                    if (it.isFocused) focusedMountId = mount.id
                                }
                                .hoverable(rowInteraction)
                                .clickable { focusedMountId = mount.id }
                                .padding(horizontal = 18.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(
                                    mount.displayName(), color = Color.White,
                                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    mount.type.label, color = Color(0x99FFFFFF),
                                    fontSize = 12.sp
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    when {
                                        !mount.enabled -> "已停用"
                                        mount.lastScanStatus.isNotBlank() ->
                                            tvSanitizeStatus(mount, mount.lastScanStatus)
                                        else -> "尚未扫描"
                                    },
                                    color = Color(0xCCFFFFFF), fontSize = 13.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                if (mount.lastScanMs > 0L) {
                                    Text(
                                        "上次扫描 " + SimpleDateFormat(
                                            "MM-dd HH:mm", Locale.getDefault()
                                        ).format(Date(mount.lastScanMs)),
                                        color = Color(0x80FFFFFF), fontSize = 12.sp
                                    )
                                }
                            }
                        }
                        if (isFocusedMount) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .padding(start = 18.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                TvActionCapsule("重新扫描") { onRescanMount(mount) }
                                if (mount.type != TvMountType.LOCAL) {
                                    TvActionCapsule("编辑") { onEdit(mount) }
                                }
                                TvActionCapsule(
                                    if (mount.enabled) "停用" else "启用"
                                ) { onToggle(mount) }
                                TvActionCapsule("删除") { deleteTarget = mount }
                            }
                        }
                    }
                }
            }
        }
        deleteTarget?.let { target ->
            val cancelFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { cancelFocus.requestFocus() } }
            Box(
                modifier = Modifier.fillMaxSize().background(Color(0x99000000)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier.width(420.dp)
                        .tvGlassSurface(
                            LocalTvGlassSpec.current, 18,
                            Color(0xFF1E2230).copy(alpha = 0.92f)
                        )
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        "删除挂载「${target.displayName()}」？",
                        color = Color.White, fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "只删除本机挂载记录，不删除服务器上的文件。",
                        color = Color(0xB3FFFFFF), fontSize = 13.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvActionCapsule(
                            "取消", Modifier.focusRequester(cancelFocus)
                        ) { deleteTarget = null }
                        TvActionCapsule("确认删除") {
                            onDelete(target)
                            deleteTarget = null
                            focusedMountId = null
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
        modifier = modifier.height(118.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(
                if (focused || hovered) {
                    Color(0xFF38E1FF).copy(alpha = 0.22f)
                } else Color(0x14FFFFFF)
            )
            .border(
                if (focused || hovered) 2.dp else 0.dp,
                if (focused || hovered) Color(0xFF38E1FF) else Color.Transparent,
                RoundedCornerShape(18.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .clickable { onClick() },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.size(52.dp).clip(CircleShape)
                .background(Color(0xFF38E1FF).copy(alpha = 0.20f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                glyph, color = Color.White, fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(label, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (count > 0) {
            Text("已连接 $count 个", color = Color(0x99FFFFFF), fontSize = 12.sp)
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
    val type = initial.type
    val parsedInitial = remember(initial.id) {
        tvParseSmartPaste(initial.serverUrl)
    }
    var name by remember { mutableStateOf(initial.name) }
    var scheme by remember {
        mutableStateOf(parsedInitial?.scheme ?: type.defaultScheme)
    }
    var host by remember {
        mutableStateOf(
            parsedInitial?.host
                ?: initial.serverUrl.removePrefix("smb://").substringBefore('/')
        )
    }
    var port by remember {
        mutableStateOf(
            parsedInitial?.port?.ifBlank { null }
                ?: type.defaultPort.takeIf { it > 0 }?.toString().orEmpty()
        )
    }
    var path by remember {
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
    var user by remember { mutableStateOf(initial.username) }
    var pass by remember { mutableStateOf(initial.password) }
    var verifyCert by remember { mutableStateOf(initial.verifyCert) }
    var msg by remember {
        mutableStateOf(
            when (type) {
                TvMountType.FEINIU -> "飞牛影视默认 HTTP 8005，密码可选；保存将真实登录验证"
                TvMountType.ZSPACE -> "极空间影视默认 HTTP 8021；保存将真实登录验证"
                TvMountType.UGREEN -> "绿联云默认 HTTPS 9443，密码可选；保存将真实登录验证"
                TvMountType.SMB -> "保存将做 SMB 协议协商探测；当前版本文件读取未接通"
                TvMountType.WEBDAV -> "地址可粘贴完整链接自动拆分；未填路径时使用默认路径"
                else -> "保存将真实登录验证，令牌加密存本机"
            }
        )
    }
    var testing by remember { mutableStateOf(false) }

    val nameFocus = remember { FocusRequester() }
    val hostFocus = remember { FocusRequester() }
    val portFocus = remember { FocusRequester() }
    val pathFocus = remember { FocusRequester() }
    val userFocus = remember { FocusRequester() }
    val passFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(60L)
        runCatching { hostFocus.requestFocus() }
    }

    fun applySmartPaste(text: String): Boolean {
        val parsed = tvParseSmartPaste(text) ?: return false
        scheme = if (type == TvMountType.SMB) "smb" else parsed.scheme
        host = parsed.host
        if (parsed.port.isNotBlank()) port = parsed.port
        if (parsed.path.isNotBlank()) path = parsed.path
        if (parsed.username.isNotBlank()) user = parsed.username
        if (parsed.password.isNotBlank()) pass = parsed.password
        msg = "已拆分粘贴的链接，请确认各字段后保存"
        return true
    }

    fun candidate(): TvMount {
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
            user.trim() == initial.username && pass == initial.password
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
            token = if (unchanged) initial.token else "",
            userId = if (unchanged) initial.userId else ""
        )
    }

    fun validate(cand: TvMount): String? = when {
        host.isBlank() -> "请填写服务器地址"
        port.isNotBlank() && (port.trim().toIntOrNull() !in 1..65535) ->
            "端口不正确，请填写 1-65535"
        type.isMediaServer && user.isBlank() -> "请填写用户名"
        type.isMediaServer && !type.passwordOptional && pass.isBlank() ->
            "请填写密码"
        type == TvMountType.SMB && path.isBlank() -> "请填写共享名"
        else -> null
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xF20B0E14))
            .padding(horizontal = 56.dp, vertical = 28.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                if (initial.serverUrl.isBlank()) {
                    "添加${type.label}"
                } else "编辑${type.label}",
                color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold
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
                    TvActionCapsule("HTTP", accent = scheme == "http") {
                        scheme = "http"
                    }
                    TvActionCapsule("HTTPS", accent = scheme == "https") {
                        scheme = "https"
                    }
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
                        if (!applySmartPaste(text)) host = text
                    },
                    label = "服务器地址（可粘贴完整链接）",
                    placeholder = "局域网地址或域名",
                    kind = TvKeyboardKind.URL,
                    onDone = { applySmartPaste(host) },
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
                    label = "用户名",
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
                    label = if (type.passwordOptional) "密码（可选）" else "密码",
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
                    if (testing) "验证中..." else "验证并保存",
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
                                                cand.toWebDavConfig()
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
                                            TvMediaServerClient.login(cand)
                                        testing = false
                                        msg = tvSanitizeStatus(cand, detail)
                                        if (loggedIn != null) onSaved(loggedIn)
                                    }
                                    TvMountType.SMB -> {
                                        val (ok, detail) = TvSmbProbe.probe(cand)
                                        testing = false
                                        msg = tvSanitizeStatus(cand, detail)
                                        if (ok) onSaved(cand)
                                    }
                                    TvMountType.LOCAL -> {
                                        testing = false
                                        onSaved(cand)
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
