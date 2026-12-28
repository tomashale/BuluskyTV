package com.bulusky.tv.tv

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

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
    val updatedAt: Long = 0L
)

@Composable
fun TvMediaLibraryScreen(
    onPlayVideo: (playUrl: String, title: String) -> Unit,
    onBack: () -> Unit = {}
) {
    BackHandler { onBack() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var config by remember { mutableStateOf(TvWebDavScanner.loadConfig(context)) }
    var items by remember { mutableStateOf<List<TvMediaItem>>(emptyList()) }
    var statusText by remember { mutableStateOf("正在加载影视库...") }
    var isScanning by remember { mutableStateOf(false) }
    var showMountDialog by remember { mutableStateOf(false) }

    var selCat by remember { mutableStateOf("全部") }
    var selSort by remember { mutableStateOf("最新更新") }
    var selGenre by remember { mutableStateOf("全部") }
    var selRegion by remember { mutableStateOf("全部") }
    var selYear by remember { mutableStateOf("全部") }

    fun triggerScan(targetCfg: TvWebDavConfig) {
        if (targetCfg.serverUrl.isBlank()) {
            statusText = "尚未挂载 WebDAV，请点击右上角「配置 WebDAV」"
            items = emptyList()
            return
        }
        scope.launch {
            isScanning = true
            statusText = "正在扫描挂载影片..."
            val (scanned, err) = TvWebDavScanner.scanRecursive(targetCfg, maxDepth = 3, maxVideos = 300)
            items = scanned
            statusText = when {
                err != null && scanned.isEmpty() -> err
                scanned.isEmpty() -> "已连通，但当前路径下未发现视频文件"
                else -> "已扫描 ${scanned.size} 部影片"
            }
            isScanning = false
        }
    }

    LaunchedEffect(Unit) {
        triggerScan(config)
    }

    val filtered = remember(items, selCat, selSort, selGenre, selRegion, selYear) {
        val base = items.filter { item ->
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
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF1F222E), Color(0xFF12141B))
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
                        text = "影片筛选",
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
                        modifier = Modifier.padding(bottom = 3.dp).widthIn(max = 520.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionCapsule(label = if (isScanning) "扫描中..." else "刷新扫描") {
                        if (!isScanning) triggerScan(config)
                    }
                    TvActionCapsule(label = "返回") { onBack() }
                    TvActionCapsule(label = "配置 WebDAV") {
                        showMountDialog = true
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
                            text = if (isScanning) "正在递归扫描网盘影片与海报..." else if (items.isEmpty()) "尚未加载到影片资源" else "当前筛选条件下暂无影片",
                            color = Color(0xCCFFFFFF),
                            fontSize = 16.sp
                        )
                        if (!isScanning && items.isEmpty()) {
                            Spacer(modifier = Modifier.height(14.dp))
                            TvActionCapsule(label = "立即配置 WebDAV 挂载源") {
                                showMountDialog = true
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
                            cfg = config,
                            onClick = {
                                if (item.playUrl.isNotBlank()) {
                                    onPlayVideo(item.playUrl, item.title)
                                }
                            }
                        )
                    }
                }
            }
        }

        if (showMountDialog) {
            TvWebDavMountOverlay(
                initial = config,
                onDismiss = { showMountDialog = false },
                onSaved = { newCfg ->
                    TvWebDavScanner.saveConfig(context, newCfg)
                    config = newCfg
                    showMountDialog = false
                    triggerScan(newCfg)
                }
            )
        }
    }
}

@Composable
private fun TvPosterCard(item: TvMediaItem, cfg: TvWebDavConfig, onClick: () -> Unit) {
    val context = LocalContext.current
    var isFocused by remember { mutableStateOf(false) }
    var posterBitmap by remember(item.posterUrl) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(item.posterUrl) {
        if (item.posterUrl.isNotBlank()) {
            posterBitmap = TvWebDavScanner.loadPosterBitmap(context, item.posterUrl, cfg)
        }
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
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF232838))
                .border(
                    width = if (isFocused) 2.5.dp else 1.dp,
                    color = if (isFocused) Color.White else Color(0x22FFFFFF),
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
private fun TvActionCapsule(label: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (focused) Color.White else Color(0x26FFFFFF))
            .border(1.5.dp, if (focused) Color.White else Color(0x33FFFFFF), RoundedCornerShape(18.dp))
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
                        .clip(RoundedCornerShape(18.dp))
                        .background(
                            when {
                                isSel -> Color.White
                                isFocused -> Color(0x44FFFFFF)
                                else -> Color.Transparent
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
private fun TvWebDavMountOverlay(
    initial: TvWebDavConfig,
    onDismiss: () -> Unit,
    onSaved: (TvWebDavConfig) -> Unit
) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(initial.serverUrl) }
    var path by remember { mutableStateOf(initial.path.ifBlank { "/dav" }) }
    var user by remember { mutableStateOf(initial.username) }
    var pass by remember { mutableStateOf(initial.password) }
    var msg by remember { mutableStateOf("地址未填路径时将自动拼接右侧默认路径") }
    var testing by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val urlFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { urlFocus.requestFocus() } }
    val focusManager = LocalFocusManager.current

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        focusedBorderColor = Color.White,
        unfocusedBorderColor = Color(0x44FFFFFF),
        focusedLabelColor = Color.White,
        unfocusedLabelColor = Color(0xAAFFFFFF)
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB3000000)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .width(560.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF1E2230))
                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(18.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("配置 WebDAV 影视库", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("服务器地址 (如 http://192.168.1.10:5005)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Right) }),
                    colors = fieldColors,
                    modifier = Modifier.weight(2.2f).focusRequester(urlFocus)
                )
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text("默认路径") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                    colors = fieldColors,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = user,
                    onValueChange = { user = it },
                    label = { Text("账号") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Right) }),
                    colors = fieldColors,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = pass,
                    onValueChange = { pass = it },
                    label = { Text("密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }),
                    colors = fieldColors,
                    modifier = Modifier.weight(1f)
                )
            }
            Text(msg, color = Color(0xFF7DD3FC), fontSize = 13.sp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TvActionCapsule("取消") { keyboard?.hide(); onDismiss() }
                Spacer(modifier = Modifier.width(10.dp))
                TvActionCapsule(if (testing) "测试中..." else "测试并保存") {
                    if (!testing) {
                        testing = true
                        keyboard?.hide()
                        val candidate = TvWebDavConfig(url, path, user, pass)
                        scope.launch {
                            msg = "正在测试连通性..."
                            val (ok, detail) = TvWebDavScanner.testConnection(candidate)
                            msg = detail
                            testing = false
                            if (ok) onSaved(candidate)
                        }
                    }
                }
                Spacer(modifier = Modifier.width(10.dp))
                TvActionCapsule("仅保存") {
                    keyboard?.hide()
                    onSaved(TvWebDavConfig(url, path, user, pass))
                }
            }
        }
    }
}

