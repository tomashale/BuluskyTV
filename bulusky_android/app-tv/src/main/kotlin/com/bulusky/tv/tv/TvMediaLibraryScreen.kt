package com.bulusky.tv.tv

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as lazyItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    val episodes: List<Pair<String, String>> = emptyList()
)

private data class TvLocalEntry(
    val docId: String, val name: String, val mime: String, val modifiedMs: Long
)

internal fun tvFormatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600; val m = (totalSec % 3600) / 60; val sec = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

@Composable
fun TvMediaLibraryScreen(
    // 播放回调带完整条目：主屏据此记历史（海报/refId）、续播与鉴权头，不丢上下文。
    onPlayVideo: (item: TvMediaItem, episodeTitle: String?, playUrl: String, resumeMs: Long) -> Unit,
    onBack: () -> Unit = {},
    initialShowMountManager: Boolean = false,
    // 安全会话已解锁才显示受保护影视条目；未解锁一律隔离（与直播同一口径）。
    securityUnlocked: Boolean = false,
    // 主屏返回键分层信号：递增一次只关一层覆盖层，无覆盖层才退出影视库。
    backRequestTick: Int = 0,
    // 影视收藏（主屏持久化）：详情层切换，卡片显示标记。
    filmFavoriteIds: Set<String> = emptySet(),
    onToggleFilmFavorite: (TvMediaItem) -> Unit = {},
    // 扫描结果回传主屏缓存：顶栏搜索/收藏页搜挂载、收藏条目补鉴权头/选集。
    onItemsChanged: (List<TvMediaItem>) -> Unit = {},
    // 按播放 URL 查续播位置（主屏历史），详情/选集显示「继续播放」。
    resumeMsForUrl: (String) -> Long = { 0L }
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var mounts by remember { mutableStateOf(TvMountStore.load(context)) }
    var items by remember { mutableStateOf<List<TvMediaItem>>(emptyList()) }
    var statusText by remember { mutableStateOf(TvMountStore.lastLoadError ?: "正在加载影视库...") }
    var isScanning by remember { mutableStateOf(false) }
    var showMountManager by remember { mutableStateOf(initialShowMountManager) }
    var editingMount by remember { mutableStateOf<TvMount?>(null) }
    var episodeItem by remember { mutableStateOf<TvMediaItem?>(null) }
    var detailItem by remember { mutableStateOf<TvMediaItem?>(null) }
    // 焦点记忆：记录最后聚焦的海报卡，详情/选集/挂载层关闭后把焦点还给它，
    // 遥控焦点不消失（卡已滚出组合时回退初始焦点）。
    var lastFocusedItemId by remember { mutableStateOf<String?>(null) }
    val cardFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val initialFocus = remember { FocusRequester() }
    var initialFocusDone by remember { mutableStateOf(false) }
    var overlayWasOpen by remember { mutableStateOf(false) }

    // 返回分层：表单 > 选集 > 详情 > 挂载管理 > 退出影视库，逐级关闭不被吞、不跳级。
    fun handleLibraryBack() {
        when {
            editingMount != null -> editingMount = null
            episodeItem != null -> episodeItem = null
            detailItem != null -> detailItem = null
            showMountManager -> showMountManager = false
            else -> onBack()
        }
    }
    val overlayOpen = editingMount != null || episodeItem != null ||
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
    LaunchedEffect(Unit) {
        delay(80L)
        if (!initialFocusDone) {
            initialFocusDone = true
            // 挂载管理直达时不抢其初始焦点，关闭后由焦点还原逻辑接回。
            if (!showMountManager) runCatching { initialFocus.requestFocus() }
        }
    }
    LaunchedEffect(items) {
        if (items.isNotEmpty()) onItemsChanged(items)
    }
    BackHandler { handleLibraryBack() }
    val initialBackTick = remember { backRequestTick }
    LaunchedEffect(backRequestTick) {
        if (backRequestTick > initialBackTick) handleLibraryBack()
    }

    var selCat by remember { mutableStateOf("全部") }
    var selSort by remember { mutableStateOf("最新更新") }
    var selGenre by remember { mutableStateOf("全部") }
    var selRegion by remember { mutableStateOf("全部") }
    var selYear by remember { mutableStateOf("全部") }

    // 凭据只走 TvMountStore 加密存储；旧版单 WebDAV prefs 的明文密码键在迁移/保存后清除，
    // 不再把明文写回旧 prefs（旧 prefs 仅保留非凭据字段供回退识别）。
    fun clearLegacyPlaintextCredentials() {
        // 旧单 WebDAV 配置全部键清除（地址/账号/密码/备份/加密副本），防删光复活。
        TvWebDavScanner.clearLegacyConfig(context)
    }

    fun persistMounts(next: List<TvMount>) {
        mounts = next
        if (!TvMountStore.save(context, next)) {
            statusText = TvMountStore.lastSaveError ?: "挂载记录保存失败，旧记录已保留"
        }
        clearLegacyPlaintextCredentials()
    }

    fun triggerScan(targets: List<TvMount> = mounts) {
        val enabled = targets.filter { it.enabled }
        if (enabled.isEmpty()) {
            statusText = "尚未挂载影视库，请点击右上角「挂载管理」添加 WebDAV / Emby / Jellyfin / 本地目录"
            items = emptyList()
            return
        }
        if (isScanning) return
        scope.launch {
            isScanning = true
            statusText = "正在扫描 ${enabled.size} 个挂载..."
            val collected = mutableListOf<TvMediaItem>()
            val errors = mutableListOf<String>()
            var currentMounts = targets
            for (mount in enabled) {
                statusText = "正在扫描 ${mount.displayName()}..."
                when (mount.type) {
                    TvMountType.WEBDAV -> {
                        val (scanned, err) = TvWebDavScanner.scanRecursive(
                            mount.toWebDavConfig(), maxDepth = 6, maxVideos = 2000
                        )
                        collected.addAll(scanned.map { it.copy(id = "mount:${mount.id}:${it.id}") })
                        if (err != null && scanned.isEmpty()) errors.add("${mount.displayName()}：$err")
                    }
                    TvMountType.EMBY, TvMountType.JELLYFIN -> {
                        var active = mount
                        if (active.token.isBlank() || active.userId.isBlank()) {
                            val (loggedIn, loginMsg) = TvMediaServerClient.login(active)
                            if (loggedIn == null) {
                                errors.add("${mount.displayName()}：$loginMsg")
                                continue
                            }
                            active = loggedIn
                            currentMounts = currentMounts.map { if (it.id == active.id) active else it }
                            persistMounts(currentMounts)
                        }
                        val (fetched, err) = TvMediaServerClient.fetchLibrary(active)
                        collected.addAll(fetched)
                        if (err != null && fetched.isEmpty()) errors.add("${mount.displayName()}：$err")
                    }
                    TvMountType.LOCAL -> {
                        val scanned = scanLocalTree(context, mount)
                        collected.addAll(scanned)
                        if (scanned.isEmpty()) errors.add("${mount.displayName()}：未发现视频或目录授权已失效")
                    }
                }
            }
            items = collected
            statusText = when {
                collected.isNotEmpty() && errors.isEmpty() ->
                    "已扫描 ${collected.size} 部影片（${enabled.size} 个挂载）"
                collected.isNotEmpty() ->
                    "已扫描 ${collected.size} 部影片；部分挂载失败：${errors.first()}"
                errors.isNotEmpty() -> errors.first()
                else -> "已连通，但挂载中未发现视频文件"
            }
            isScanning = false
        }
    }

    // TvMountStore.load 已完成旧配置迁移（加密落盘）时，清掉旧 prefs 明文密码键。
    LaunchedEffect(Unit) {
        if (mounts.isNotEmpty()) clearLegacyPlaintextCredentials()
        triggerScan()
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
                type = TvMountType.LOCAL,
                name = "本地目录",
                serverUrl = uri.toString(),
                path = ""
            )
            val next = mounts + mount
            persistMounts(next)
            showMountManager = false
            triggerScan(next)
        }
    }

    val visibleItems = remember(items, securityUnlocked) {
        if (securityUnlocked) items else items.filter { item ->
            !TvPinLockManager.isTitleProtected(
                context, item.title, item.category, item.genre, item.subText
            )
        }
    }
    // Hero 精选：只取真实挂载条目且有真实海报的，按真实更新时间取前 8；
    // 无海报/无挂载时整行隐藏，绝不造假海报或假评分；受保护条目已在 visibleItems 隔离。
    val heroItems = remember(visibleItems) {
        visibleItems.filter { it.posterUrl.isNotBlank() }
            .distinctBy { it.id }
            .sortedByDescending { it.updatedAt }
            .take(8)
    }
    val showHero = heroItems.isNotEmpty() && selCat == "全部" && selGenre == "全部" &&
        selRegion == "全部" && selYear == "全部"

    // 筛选选项来自真实元数据：只列挂载条目实际出现的分类/类型/地区/年份，
    // 含「未知」使无元数据条目也可达；不写死不存在的选项。
    fun realOptions(values: List<String>, preferred: List<String>): List<String> {
        val present = values.filter { it.isNotBlank() }.distinct()
        val ordered = preferred.filter { present.contains(it) } +
            present.filter { it !in preferred }.sorted()
        return listOf("全部") + ordered
    }
    val categoryOptions = remember(visibleItems) {
        realOptions(
            visibleItems.map { it.category },
            listOf("电视剧", "电影", "动漫", "综艺", "演唱会", "纪录片")
        )
    }
    val genreOptions = remember(visibleItems) {
        realOptions(
            visibleItems.map { it.genre },
            listOf("剧情", "喜剧", "动作", "爱情", "惊悚", "犯罪", "悬疑", "战争", "科幻", "动画")
        )
    }
    val regionOptions = remember(visibleItems) {
        realOptions(
            visibleItems.map { it.region },
            listOf("中国大陆", "中国香港", "中国台湾", "新加坡", "欧美", "美国", "韩国", "日本", "泰国")
        )
    }
    val yearOptions = remember(visibleItems) {
        val years = visibleItems.mapNotNull { it.year.toIntOrNull() }
            .filter { it in 1900..2100 }.distinct().sortedDescending()
        val decades = years.map { (it / 10) * 10 }.distinct().sortedDescending()
            .map { "${it}年代" }
        listOf("全部") + years.map { it.toString() } + decades
    }
    // 扫描后选项变化时，失效的已选筛选回退「全部」，不留选不中的死状态。
    LaunchedEffect(categoryOptions, genreOptions, regionOptions, yearOptions) {
        if (selCat !in categoryOptions) selCat = "全部"
        if (selGenre !in genreOptions) selGenre = "全部"
        if (selRegion !in regionOptions) selRegion = "全部"
        if (selYear !in yearOptions) selYear = "全部"
    }

    val filtered = remember(visibleItems, selCat, selSort, selGenre, selRegion, selYear) {
        val base = visibleItems.filter { item ->
            val matchCat = selCat == "全部" || item.category == selCat
            val matchGenre = selGenre == "全部" || item.genre == selGenre
            val matchRegion = selRegion == "全部" || item.region == selRegion
            val matchYear = when {
                selYear == "全部" -> true
                selYear.endsWith("年代") -> {
                    val start = selYear.take(4).toIntOrNull()
                    val y = item.year.toIntOrNull()
                    start != null && y != null && y in start..(start + 9)
                }
                else -> item.year == selYear
            }
            matchCat && matchGenre && matchRegion && matchYear
        }
        when (selSort) {
            // 评分排序只用真实评分（NFO/Emby/Jellyfin），无评分一律最后，绝不编造。
            "影片评分" -> base.sortedWith(
                compareByDescending<TvMediaItem> {
                    it.rating.toDoubleOrNull() ?: Double.NEGATIVE_INFINITY
                }.thenByDescending { it.updatedAt }
            )
            "最新上映" -> base.sortedWith(
                compareByDescending<TvMediaItem> { it.year.toIntOrNull() ?: -1 }
                    .thenByDescending { it.updatedAt }
            )
            else -> base.sortedByDescending { it.updatedAt }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            // 半透明连续渐变叠主屏整屏背景，卡片/胶囊走玻璃面，无分块分割线。
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF0B0E14).copy(alpha = 0.55f),
                        Color(0xFF0D111C).copy(alpha = 0.72f)
                    )
                )
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 32.dp, vertical = 18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = "影视库",
                        color = Color.White,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Text(
                        text = statusText,
                        color = Color(0x99FFFFFF),
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 3.dp).widthIn(max = 560.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionCapsule(label = if (isScanning) "扫描中..." else "刷新扫描") {
                        if (!isScanning) triggerScan()
                    }
                    TvActionCapsule(label = "返回") { handleLibraryBack() }
                    TvActionCapsule(label = "挂载管理（${mounts.size}）") {
                        showMountManager = true
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (showHero) {
                TvHeroRow(
                    items = heroItems,
                    firstCardModifier = Modifier.focusRequester(initialFocus),
                    onFocused = { lastFocusedItemId = it.id },
                    onOpen = { detailItem = it }
                )
                Spacer(modifier = Modifier.height(12.dp))
            }

            TvFilterPillRow(
                "分类", categoryOptions, selCat,
                firstOptionModifier = if (showHero) Modifier
                    else Modifier.focusRequester(initialFocus)
            ) { selCat = it }
            TvFilterPillRow("排序", listOf("最新更新", "最新上映", "影片评分"), selSort) { selSort = it }
            TvFilterPillRow("类型", genreOptions, selGenre) { selGenre = it }
            TvFilterPillRow("地区", regionOptions, selRegion) { selRegion = it }
            TvFilterPillRow("年份", yearOptions, selYear) { selYear = it }

            Spacer(modifier = Modifier.height(16.dp))

            if (filtered.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = if (isScanning) "正在扫描挂载影片与海报..."
                                else if (mounts.isEmpty()) "尚未挂载影视库"
                                else if (items.isEmpty()) "尚未加载到影片资源"
                                else "当前筛选条件下暂无影片",
                            color = Color(0xCCFFFFFF),
                            fontSize = 16.sp
                        )
                        if (!isScanning && items.isEmpty()) {
                            Spacer(modifier = Modifier.height(14.dp))
                            TvActionCapsule(label = "添加挂载（WebDAV / Emby / Jellyfin / 本地）") {
                                showMountManager = true
                            }
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(6),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(filtered, key = { it.id }) { item ->
                        TvPosterCard(
                            item = item,
                            modifier = Modifier.focusRequester(
                                cardFocusRequesters.getOrPut(item.id) { FocusRequester() }
                            ),
                            isFavorite = filmFavoriteIds.contains(item.id),
                            onFocused = { lastFocusedItemId = item.id },
                            onClick = { detailItem = item }
                        )
                    }
                }
            }
        }

        if (showMountManager && editingMount == null) {
            TvMountManagerOverlay(
                mounts = mounts,
                onDismiss = { showMountManager = false },
                onAdd = { type ->
                    if (type == TvMountType.LOCAL) {
                        localDirLauncher.launch(null)
                    } else {
                        editingMount = TvMount(type = type)
                    }
                },
                onEdit = { editingMount = it },
                onToggle = { mount ->
                    persistMounts(mounts.map {
                        if (it.id == mount.id) it.copy(enabled = !it.enabled) else it
                    })
                },
                onDelete = { mount ->
                    persistMounts(mounts.filter { it.id != mount.id })
                },
                onRescan = {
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
                    val next = if (exists) mounts.map { if (it.id == saved.id) saved else it }
                        else mounts + saved
                    persistMounts(next)
                    editingMount = null
                    showMountManager = false
                    triggerScan(next)
                }
            )
        }

        detailItem?.let { item ->
            TvMediaDetailOverlay(
                item = item,
                isFavorite = filmFavoriteIds.contains(item.id),
                resumeMs = resumeMsForUrl(item.playUrl),
                onDismiss = { detailItem = null },
                onPlay = {
                    if (item.episodes.size > 1) {
                        episodeItem = item
                    } else if (item.playUrl.isNotBlank()) {
                        onPlayVideo(item, null, item.playUrl, resumeMsForUrl(item.playUrl))
                    }
                },
                onToggleFavorite = { onToggleFilmFavorite(item) }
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
    }
}

/** 本地目录扫描（SAF 授权目录，DocumentsContract 递归列举视频与同名海报）。 */
internal suspend fun scanLocalTree(
    context: android.content.Context,
    mount: TvMount
): List<TvMediaItem> = withContext(Dispatchers.IO) {
    val treeUri = runCatching { Uri.parse(mount.serverUrl) }.getOrNull()
        ?: return@withContext emptyList()
    val videoExt = setOf("mp4", "mkv", "avi", "mov", "ts", "m2ts", "flv", "wmv", "webm", "rmvb")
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
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                ),
                null, null, null
            )?.use { cursor ->
                val modIdx = cursor.getColumnIndex(
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                )
                while (cursor.moveToNext()) {
                    rows.add(
                        TvLocalEntry(
                            docId = cursor.getString(0).orEmpty(),
                            name = cursor.getString(1).orEmpty(),
                            mime = cursor.getString(2).orEmpty(),
                            modifiedMs = if (modIdx >= 0) {
                                runCatching { cursor.getLong(modIdx) }.getOrDefault(0L)
                            } else 0L
                        )
                    )
                }
            }
        }
        return rows
    }

    fun walk(docId: String, depth: Int) {
        if (depth > 6 || out.size >= 2000) return
        val children = listChildren(docId)
        val posters = children.filter {
            it.name.substringAfterLast('.', "").lowercase() in imageExt
        }.associateBy { it.name.substringBeforeLast('.').lowercase() }
        for (child in children) {
            val childId = child.docId
            val name = child.name
            val mime = child.mime
            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                walk(childId, depth + 1)
            } else {
                val ext = name.substringAfterLast('.', "").lowercase()
                if (ext in videoExt) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    val title = name.substringBeforeLast('.')
                    val poster = posters[title.lowercase()]?.let {
                        DocumentsContract.buildDocumentUriUsingTree(treeUri, it.docId).toString()
                    }.orEmpty()
                    out.add(
                        TvMediaItem(
                            id = "mount:${mount.id}:$childId",
                            title = title,
                            category = "电影",
                            genre = "",
                            region = "",
                            year = Regex("\\b(19\\d{2}|20[0-2]\\d)\\b").find(title)?.value.orEmpty(),
                            rating = "",
                            subText = "本地目录",
                            posterUrl = poster,
                            playUrl = docUri.toString(),
                            // 真实文件修改时间；提供方未给时才回退扫描时刻。
                            updatedAt = child.modifiedMs.takeIf { it > 0L }
                                ?: System.currentTimeMillis()
                        )
                    )
                }
            }
        }
    }
    walk(rootDocId, 0)
    out
}

/** 真实海报加载（带条目 headers）；无海报/加载失败不渲染假图，由调用方占位。 */
@Composable
internal fun TvLibraryPoster(
    item: TvMediaItem,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop
) {
    val context = LocalContext.current
    var posterBitmap by remember(item.posterUrl) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.posterUrl, item.headers) {
        posterBitmap = if (item.posterUrl.isNotBlank()) {
            TvWebDavScanner.loadPosterBitmap(
                context, item.posterUrl, TvWebDavConfig(), item.headers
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

@Composable
internal fun TvPosterCard(
    item: TvMediaItem,
    modifier: Modifier = Modifier,
    isFavorite: Boolean = false,
    onFocused: () -> Unit = {},
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .graphicsLayer {
                val sc = if (isFocused) 1.05f else 1f
                scaleX = sc; scaleY = sc
            }
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .clickable { onClick() }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .tvGlassSurface(LocalTvGlassSpec.current, 10, Color(0xFF232838))
                .border(
                    width = if (isFocused) 2.5.dp else 0.dp,
                    color = if (isFocused) Color.White else Color.Transparent,
                    shape = RoundedCornerShape(10.dp)
                )
        ) {
            if (item.posterUrl.isNotBlank()) {
                TvLibraryPoster(item, Modifier.fillMaxSize())
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = item.title.take(2),
                        color = Color(0x66FFFFFF),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            if (isFavorite) {
                Text(
                    text = "♥",
                    color = Color(0xFF38E1FF),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopEnd)
                        .padding(end = 8.dp, top = 6.dp)
                )
            }
            if (item.rating.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color(0xCC000000))
                            )
                        )
                )
                Text(
                    text = item.rating,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 8.dp, bottom = 6.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = item.title,
            color = if (isFocused) Color.White else Color(0xE6FFFFFF),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = listOf(
                item.subText,
                if (item.episodes.size > 1) "共 ${item.episodes.size} 集" else ""
            ).filter { it.isNotBlank() }.distinct().joinToString(" · "),
            color = Color(0x88FFFFFF),
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun TvActionCapsule(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .then(
                if (focused) Modifier.clip(RoundedCornerShape(18.dp)).background(Color.White)
                else Modifier.tvGlassSurface(
                    LocalTvGlassSpec.current, 18, Color(0xFF232838).copy(alpha = 0.86f)
                )
            )
            .border(
                if (focused) 1.5.dp else 0.dp,
                if (focused) Color.White else Color.Transparent,
                RoundedCornerShape(18.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            color = if (focused) Color(0xFF14161C) else Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun TvFilterPillRow(
    label: String,
    options: List<String>,
    selected: String,
    firstOptionModifier: Modifier = Modifier,
    onSelect: (String) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(56.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0x24FFFFFF))
                .padding(vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(label, color = Color(0xCCFFFFFF), fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(modifier = Modifier.width(12.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEachIndexed { optIndex, opt ->
                val isSel = opt == selected
                var isFocused by remember { mutableStateOf(false) }
                Box(
                    modifier = (if (optIndex == 0) firstOptionModifier else Modifier)
                        .then(
                            when {
                                isSel -> Modifier.clip(RoundedCornerShape(18.dp))
                                    .background(Color.White)
                                isFocused -> Modifier.clip(RoundedCornerShape(18.dp))
                                    .background(Color(0x44FFFFFF))
                                else -> Modifier.tvGlassSurface(
                                    LocalTvGlassSpec.current, 18,
                                    Color(0xFF232838).copy(alpha = 0.72f)
                                )
                            }
                        )
                        .border(
                            width = if (isFocused) 1.5.dp else 0.dp,
                            color = if (isFocused) Color.White else Color.Transparent,
                            shape = RoundedCornerShape(18.dp)
                        )
                        .onFocusChanged { isFocused = it.isFocused }
                        .clickable { onSelect(opt) }
                        .padding(horizontal = 14.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = opt,
                        color = if (isSel) Color(0xFF14161C) else Color(0xD9FFFFFF),
                        fontSize = 13.sp,
                        fontWeight = if (isSel || isFocused) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

@Composable
private fun TvMountManagerOverlay(
    mounts: List<TvMount>,
    onDismiss: () -> Unit,
    onAdd: (TvMountType) -> Unit,
    onEdit: (TvMount) -> Unit,
    onToggle: (TvMount) -> Unit,
    onDelete: (TvMount) -> Unit,
    onRescan: () -> Unit
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xB3000000)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .width(720.dp)
                .tvGlassSurface(LocalTvGlassSpec.current, 18, Color(0xFF1E2230).copy(alpha = 0.96f))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("挂载管理", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            if (mounts.isEmpty()) {
                Text(
                    "尚未挂载。添加 WebDAV、Emby、Jellyfin 或本地目录后，影片将合并上墙。",
                    color = Color(0xAAFFFFFF), fontSize = 14.sp
                )
            } else {
                Column(
                    modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    mounts.forEach { mount ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    mount.displayName(),
                                    color = Color.White, fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    if (mount.type == TvMountType.LOCAL) "本地目录（系统授权）"
                                    else mount.serverUrl,
                                    color = Color(0x88FFFFFF), fontSize = 12.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            TvActionCapsule(if (mount.enabled) "已启用" else "已停用") { onToggle(mount) }
                            if (mount.type != TvMountType.LOCAL) {
                                TvActionCapsule("编辑") { onEdit(mount) }
                            }
                            TvActionCapsule("删除") { onDelete(mount) }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionCapsule("＋ WebDAV", Modifier.focusRequester(firstFocus)) { onAdd(TvMountType.WEBDAV) }
                TvActionCapsule("＋ Emby") { onAdd(TvMountType.EMBY) }
                TvActionCapsule("＋ Jellyfin") { onAdd(TvMountType.JELLYFIN) }
                TvActionCapsule("＋ 本地目录") { onAdd(TvMountType.LOCAL) }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TvActionCapsule("关闭") { onDismiss() }
                Spacer(modifier = Modifier.width(10.dp))
                TvActionCapsule("重新扫描全部") { onRescan() }
            }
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
        modifier = Modifier.fillMaxSize().background(Color(0xB3000000)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .width(560.dp)
                .tvGlassSurface(LocalTvGlassSpec.current, 18, Color(0xFF1E2230).copy(alpha = 0.96f))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(item.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Column(
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item.episodes.forEachIndexed { index, (title, url) ->
                    val resume = resumeMsForUrl(url)
                    TvActionCapsule(
                        label = if (resume > 0L) "$title · 看到 ${tvFormatMs(resume)}" else title,
                        modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier
                    ) { onPlay(title, url) }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TvActionCapsule("关闭") { onDismiss() }
            }
        }
    }
}

/**
 * 挂载表单（WebDAV / Emby / Jellyfin 共用）。
 * 焦点锁定：每个输入框与按钮都用 focusProperties 显式指定上下左右邻居，
 * 初始焦点固定在服务器地址；键盘打开时方向键归键盘（不拦截），
 * 关闭键盘后焦点回到当前输入框，数字键由 IME 处理不退出。
 */
@Composable
private fun TvMountFormOverlay(
    initial: TvMount,
    onDismiss: () -> Unit,
    onSaved: (TvMount) -> Unit
) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(initial.serverUrl) }
    var path by remember { mutableStateOf(initial.path.ifBlank { "/dav" }) }
    var user by remember { mutableStateOf(initial.username) }
    var pass by remember { mutableStateOf(initial.password) }
    var msg by remember {
        mutableStateOf(
            if (initial.type == TvMountType.WEBDAV) "地址未填路径时将自动拼接右侧默认路径"
            else "填写服务器地址与账号，测试将真实登录并保存令牌（加密存本机）"
        )
    }
    var testing by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0

    val urlFocus = remember { FocusRequester() }
    val pathFocus = remember { FocusRequester() }
    val userFocus = remember { FocusRequester() }
    val passFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val testFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { urlFocus.requestFocus() } }

    // 键盘打开时不拦截方向键（归 IME 选字/选数字）；关闭时按视觉顺序显式移动，禁止乱跳
    fun trapKeys(targets: Map<Key, FocusRequester>): Modifier = Modifier.onPreviewKeyEvent { ev ->
        if (imeVisible || ev.type != KeyEventType.KeyDown) {
            false
        } else {
            val target = targets[ev.key]
            if (target != null) {
                runCatching { target.requestFocus() }
                true
            } else false
        }
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        focusedBorderColor = Color.White,
        unfocusedBorderColor = Color(0x44FFFFFF),
        focusedLabelColor = Color.White,
        unfocusedLabelColor = Color(0xAAFFFFFF)
    )

    fun candidate(): TvMount = initial.copy(
        serverUrl = url.trim(),
        path = path.trim().ifEmpty { "/dav" },
        username = user.trim(),
        password = pass,
        token = if (url.trim() == initial.serverUrl && user.trim() == initial.username) initial.token else "",
        userId = if (url.trim() == initial.serverUrl && user.trim() == initial.username) initial.userId else ""
    )

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xB3000000)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .width(560.dp)
                .tvGlassSurface(LocalTvGlassSpec.current, 18, Color(0xFF1E2230).copy(alpha = 0.96f))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "配置 ${initial.type.label} 影视库",
                color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = {
                        Text(
                            if (initial.type == TvMountType.WEBDAV)
                                "服务器地址 (如 http://192.168.1.10:5005)"
                            else "服务器地址 (如 http://192.168.1.10:8096)"
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = {
                        runCatching {
                            (if (initial.type == TvMountType.WEBDAV) pathFocus else userFocus).requestFocus()
                        }
                    }),
                    colors = fieldColors,
                    modifier = Modifier.weight(2.2f)
                        .focusRequester(urlFocus)
                        .focusProperties {
                            right = if (initial.type == TvMountType.WEBDAV) pathFocus else userFocus
                            down = userFocus
                            next = if (initial.type == TvMountType.WEBDAV) pathFocus else userFocus
                        }
                        .then(
                            trapKeys(
                                mapOf(
                                    Key.DirectionRight to if (initial.type == TvMountType.WEBDAV) pathFocus else userFocus,
                                    Key.DirectionDown to userFocus
                                )
                            )
                        )
                )
                if (initial.type == TvMountType.WEBDAV) {
                    OutlinedTextField(
                        value = path,
                        onValueChange = { path = it },
                        label = { Text("默认路径") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = {
                            runCatching { userFocus.requestFocus() }
                        }),
                        colors = fieldColors,
                        modifier = Modifier.weight(1f)
                            .focusRequester(pathFocus)
                            .focusProperties {
                                left = urlFocus
                                down = passFocus
                                next = userFocus
                                previous = urlFocus
                            }
                            .then(
                                trapKeys(
                                    mapOf(
                                        Key.DirectionLeft to urlFocus,
                                        Key.DirectionDown to passFocus
                                    )
                                )
                            )
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = user,
                    onValueChange = { user = it },
                    label = { Text("账号") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = {
                        runCatching { passFocus.requestFocus() }
                    }),
                    colors = fieldColors,
                    modifier = Modifier.weight(1f)
                        .focusRequester(userFocus)
                        .focusProperties {
                            up = urlFocus
                            right = passFocus
                            down = cancelFocus
                            next = passFocus
                            previous = if (initial.type == TvMountType.WEBDAV) pathFocus else urlFocus
                        }
                        .then(
                            trapKeys(
                                mapOf(
                                    Key.DirectionUp to urlFocus,
                                    Key.DirectionRight to passFocus,
                                    Key.DirectionDown to cancelFocus
                                )
                            )
                        )
                )
                OutlinedTextField(
                    value = pass,
                    onValueChange = { pass = it },
                    label = { Text("密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        keyboard?.hide()
                        runCatching { testFocus.requestFocus() }
                    }),
                    colors = fieldColors,
                    modifier = Modifier.weight(1f)
                        .focusRequester(passFocus)
                        .focusProperties {
                            up = if (initial.type == TvMountType.WEBDAV) pathFocus else urlFocus
                            left = userFocus
                            down = testFocus
                            next = testFocus
                            previous = userFocus
                        }
                        .then(
                            trapKeys(
                                mapOf(
                                    Key.DirectionUp to if (initial.type == TvMountType.WEBDAV) pathFocus else urlFocus,
                                    Key.DirectionLeft to userFocus,
                                    Key.DirectionDown to testFocus
                                )
                            )
                        )
                )
            }
            Text(msg, color = Color(0xFF7DD3FC), fontSize = 13.sp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TvActionCapsule(
                    "取消",
                    Modifier.focusRequester(cancelFocus)
                        .focusProperties { up = userFocus; right = testFocus; next = testFocus }
                        .then(trapKeys(mapOf(Key.DirectionUp to userFocus, Key.DirectionRight to testFocus)))
                ) { keyboard?.hide(); onDismiss() }
                Spacer(modifier = Modifier.width(10.dp))
                TvActionCapsule(
                    if (testing) "测试中..." else "测试并保存",
                    Modifier.focusRequester(testFocus)
                        .focusProperties { up = passFocus; left = cancelFocus; right = saveFocus; next = saveFocus; previous = cancelFocus }
                        .then(
                            trapKeys(
                                mapOf(
                                    Key.DirectionUp to passFocus,
                                    Key.DirectionLeft to cancelFocus,
                                    Key.DirectionRight to saveFocus
                                )
                            )
                        )
                ) {
                    if (!testing) {
                        testing = true
                        keyboard?.hide()
                        val cand = candidate()
                        scope.launch {
                            msg = "正在测试连通性..."
                            when (cand.type) {
                                TvMountType.WEBDAV -> {
                                    val (ok, detail) = TvWebDavScanner.testConnection(cand.toWebDavConfig())
                                    msg = detail
                                    testing = false
                                    if (ok) onSaved(cand)
                                }
                                TvMountType.EMBY, TvMountType.JELLYFIN -> {
                                    val (loggedIn, detail) = TvMediaServerClient.login(cand)
                                    msg = detail
                                    testing = false
                                    if (loggedIn != null) onSaved(loggedIn)
                                }
                                TvMountType.LOCAL -> {
                                    testing = false
                                    onSaved(cand)
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.width(10.dp))
                TvActionCapsule(
                    "仅保存",
                    Modifier.focusRequester(saveFocus)
                        .focusProperties { up = passFocus; left = testFocus; previous = testFocus }
                        .then(trapKeys(mapOf(Key.DirectionUp to passFocus, Key.DirectionLeft to testFocus)))
                ) {
                    keyboard?.hide()
                    onSaved(candidate())
                }
            }
        }
    }
}

/**
 * Hero 精选行（v16 组E）：真实挂载海报横幅轮播，6 秒自动推进；
 * 焦点进入行内即暂停自动推进，遥控左右选、OK 进详情。不造假海报/评分。
 */
@Composable
private fun TvHeroRow(
    items: List<TvMediaItem>,
    firstCardModifier: Modifier = Modifier,
    onFocused: (TvMediaItem) -> Unit,
    onOpen: (TvMediaItem) -> Unit
) {
    val listState = rememberLazyListState()
    var focusedId by remember { mutableStateOf<String?>(null) }
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(items.size, focusedId) {
        if (items.size > 1 && focusedId == null) {
            while (true) {
                delay(6000L)
                index = (index + 1) % items.size
                runCatching { listState.animateScrollToItem(index) }
            }
        }
    }
    Column {
        Text(
            text = "精选",
            color = Color.White,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(8.dp))
        LazyRow(
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            lazyItems(items, key = { it.id }) { item ->
                var isFocused by remember(item.id) { mutableStateOf(false) }
                Box(
                    modifier = (if (item.id == items.first().id) firstCardModifier else Modifier)
                        .width(320.dp)
                        .height(150.dp)
                        .graphicsLayer {
                            val sc = if (isFocused) 1.04f else 1f
                            scaleX = sc; scaleY = sc
                        }
                        .tvGlassSurface(LocalTvGlassSpec.current, 14, Color(0xFF232838))
                        .border(
                            width = if (isFocused) 2.5.dp else 0.dp,
                            color = if (isFocused) Color(0xFF38E1FF) else Color.Transparent,
                            shape = RoundedCornerShape(14.dp)
                        )
                        .onFocusChanged {
                            isFocused = it.isFocused
                            if (it.isFocused) {
                                focusedId = item.id
                                index = items.indexOf(item).coerceAtLeast(0)
                                onFocused(item)
                            } else if (focusedId == item.id) {
                                focusedId = null
                            }
                        }
                        .clickable { onOpen(item) }
                ) {
                    TvLibraryPoster(item, Modifier.fillMaxSize())
                    Box(
                        modifier = Modifier.fillMaxSize().background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color(0xB3000000)
                                )
                            )
                        )
                    )
                    Column(
                        modifier = Modifier.align(Alignment.BottomStart)
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = item.title,
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val meta = listOf(
                            item.year, item.category,
                            if (item.rating.isNotBlank()) "★ ${item.rating}" else "",
                            if (item.episodes.size > 1) "共 ${item.episodes.size} 集" else ""
                        ).filter { it.isNotBlank() }.joinToString(" · ")
                        if (meta.isNotBlank()) {
                            Text(
                                text = meta,
                                color = Color(0xCCFFFFFF),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 影视详情层：真实海报+真实元数据（缺失不显示、不编造），
 * 播放/选集、收藏切换、关闭；初始焦点在播放按钮。
 */
@Composable
internal fun TvMediaDetailOverlay(
    item: TvMediaItem,
    isFavorite: Boolean,
    resumeMs: Long,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { playFocus.requestFocus() } }
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xB3000000)),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .width(760.dp)
                .tvGlassSurface(LocalTvGlassSpec.current, 18, Color(0xFF1E2230).copy(alpha = 0.96f))
                .padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Box(
                modifier = Modifier.width(180.dp).height(270.dp)
                    .tvGlassSurface(LocalTvGlassSpec.current, 12, Color(0xFF232838))
            ) {
                if (item.posterUrl.isNotBlank()) {
                    TvLibraryPoster(item, Modifier.fillMaxSize())
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = item.title.take(2),
                            color = Color(0x66FFFFFF),
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    item.title, color = Color.White, fontSize = 24.sp,
                    fontWeight = FontWeight.Bold, maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = listOf(
                    item.year, item.category, item.genre, item.region,
                    if (item.rating.isNotBlank()) "★ ${item.rating}" else "",
                    if (item.episodes.size > 1) "共 ${item.episodes.size} 集" else ""
                ).filter { it.isNotBlank() && it != "未知" }.distinct()
                    .joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(meta, color = Color(0xCCFFFFFF), fontSize = 14.sp)
                }
                if (item.subText.isNotBlank()) {
                    Text(
                        item.subText, color = Color(0x99FFFFFF), fontSize = 13.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionCapsule(
                        label = when {
                            item.episodes.size > 1 -> "选集播放"
                            resumeMs > 0L -> "继续播放 ${tvFormatMs(resumeMs)}"
                            else -> "播放"
                        },
                        modifier = Modifier.focusRequester(playFocus)
                    ) { onPlay() }
                    TvActionCapsule(
                        label = if (isFavorite) "♥ 已收藏" else "♡ 收藏影片"
                    ) { onToggleFavorite() }
                    TvActionCapsule(label = "关闭") { onDismiss() }
                }
            }
        }
    }
}
