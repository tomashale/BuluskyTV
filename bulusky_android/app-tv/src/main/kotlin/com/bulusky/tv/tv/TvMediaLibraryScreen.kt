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

@Composable
fun TvMediaLibraryScreen(
    onPlayVideo: (playUrl: String, title: String, headers: Map<String, String>) -> Unit,
    onBack: () -> Unit = {},
    initialShowMountManager: Boolean = false,
    // 安全会话已解锁才显示受保护影视条目；未解锁一律隔离（与直播同一口径）。
    securityUnlocked: Boolean = false,
    // 主屏返回键分层信号：递增一次只关一层覆盖层，无覆盖层才退出影视库。
    backRequestTick: Int = 0
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var mounts by remember { mutableStateOf(TvMountStore.load(context)) }
    var items by remember { mutableStateOf<List<TvMediaItem>>(emptyList()) }
    var statusText by remember { mutableStateOf("正在加载影视库...") }
    var isScanning by remember { mutableStateOf(false) }
    var showMountManager by remember { mutableStateOf(initialShowMountManager) }
    var editingMount by remember { mutableStateOf<TvMount?>(null) }
    var episodeItem by remember { mutableStateOf<TvMediaItem?>(null) }

    // 返回分层：表单 > 选集 > 挂载管理 > 退出影视库，逐级关闭不被吞、不跳级。
    fun handleLibraryBack() {
        when {
            editingMount != null -> editingMount = null
            episodeItem != null -> episodeItem = null
            showMountManager -> showMountManager = false
            else -> onBack()
        }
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
        TvMountStore.save(context, next)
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

    val filtered = remember(items, selCat, selSort, selGenre, selRegion, selYear, securityUnlocked) {
        val visible = if (securityUnlocked) items else items.filter { item ->
            !TvPinLockManager.isTitleProtected(
                context, item.title, item.category, item.genre, item.subText
            )
        }
        val base = visible.filter { item ->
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
            "最新上映" -> base.sortedByDescending { it.year }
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
                        Color(0xFF1F222E).copy(alpha = 0.72f),
                        Color(0xFF12141B).copy(alpha = 0.88f)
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

            TvFilterPillRow("分类", listOf("全部", "电视剧", "电影", "动漫", "综艺", "演唱会", "纪录片"), selCat) { selCat = it }
            TvFilterPillRow("排序", listOf("最新更新", "最新上映"), selSort) { selSort = it }
            TvFilterPillRow("类型", listOf("全部", "剧情", "喜剧", "动作", "爱情", "惊悚", "犯罪", "悬疑", "战争", "科幻", "动画"), selGenre) { selGenre = it }
            TvFilterPillRow("地区", listOf("全部", "中国大陆", "中国香港", "中国台湾", "新加坡", "欧美", "美国", "韩国", "日本", "泰国"), selRegion) { selRegion = it }
            TvFilterPillRow("年份", listOf("全部", "2020年代", "2026", "2025", "2024", "2023", "2022", "2021", "2020", "2010年代"), selYear) { selYear = it }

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
                            onClick = {
                                when {
                                    item.episodes.size > 1 -> episodeItem = item
                                    item.playUrl.isNotBlank() ->
                                        onPlayVideo(item.playUrl, item.title, item.headers)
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

        episodeItem?.let { item ->
            TvEpisodeOverlay(
                item = item,
                onDismiss = { episodeItem = null },
                onPlay = { title, url ->
                    episodeItem = null
                    onPlayVideo(url, "${item.title} · $title", item.headers)
                }
            )
        }
    }
}

/** 本地目录扫描（SAF 授权目录，DocumentsContract 递归列举视频与同名海报）。 */
private suspend fun scanLocalTree(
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

    fun listChildren(docId: String): List<Triple<String, String, String>> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val rows = mutableListOf<Triple<String, String, String>>()
        runCatching {
            context.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                ),
                null, null, null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    rows.add(
                        Triple(
                            cursor.getString(0).orEmpty(),
                            cursor.getString(1).orEmpty(),
                            cursor.getString(2).orEmpty()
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
            it.second.substringAfterLast('.', "").lowercase() in imageExt
        }.associateBy { it.second.substringBeforeLast('.').lowercase() }
        for ((childId, name, mime) in children) {
            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                walk(childId, depth + 1)
            } else {
                val ext = name.substringAfterLast('.', "").lowercase()
                if (ext in videoExt) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    val title = name.substringBeforeLast('.')
                    val poster = posters[title.lowercase()]?.let {
                        DocumentsContract.buildDocumentUriUsingTree(treeUri, it.first).toString()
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
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
            }
        }
    }
    walk(rootDocId, 0)
    out
}

@Composable
private fun TvPosterCard(item: TvMediaItem, onClick: () -> Unit) {
    val context = LocalContext.current
    var isFocused by remember { mutableStateOf(false) }
    var posterBitmap by remember(item.posterUrl) { mutableStateOf<Bitmap?>(null) }

    // 海报带条目真实 headers（WebDAV Basic / Emby Authorization）加载，需登录的库不再空白。
    LaunchedEffect(item.posterUrl, item.headers) {
        posterBitmap = if (item.posterUrl.isNotBlank()) {
            TvWebDavScanner.loadPosterBitmap(
                context, item.posterUrl, TvWebDavConfig(), item.headers
            )
        } else null
    }

    Column(
        modifier = Modifier
            .onFocusChanged { isFocused = it.isFocused }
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
            val bmp = posterBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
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
            text = item.subText,
            color = Color(0x88FFFFFF),
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TvActionCapsule(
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
            options.forEach { opt ->
                val isSel = opt == selected
                var isFocused by remember { mutableStateOf(false) }
                Box(
                    modifier = Modifier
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
private fun TvEpisodeOverlay(
    item: TvMediaItem,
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
                    TvActionCapsule(
                        label = title,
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
