package com.bulusky.tv.mobile

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bulusky.tv.mobile.ui.GlassState
import com.bulusky.tv.mobile.ui.buluskyGlassSurface
import kotlinx.coroutines.delay

/** 真实海报：只加载挂载源/NFO 给出的海报地址，无海报时显示标题占位，不造假海报。 */
@Composable
fun PosterImage(entry: LibraryEntry, glass: GlassState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var bitmap by remember(entry.posterUrl, entry.posterVerifyCert) {
        mutableStateOf<Bitmap?>(null)
    }
    LaunchedEffect(entry.posterUrl, entry.posterVerifyCert, entry.title) {
        if (entry.posterUrl.isNotBlank()) {
            bitmap = MobilePosterLoader.load(
                context, entry.posterUrl, entry.posterHeaders,
                verifyCert = entry.posterVerifyCert
            )
        }
        if (bitmap == null) {
            // 挂载无海报时 TMDB 刮削填空（内置/自填密钥），无匹配保留占位不造假
            val scraped = MobileTmdb.posterUrlFor(context, entry.title, entry.year)
            if (scraped.isNotBlank()) {
                bitmap = MobilePosterLoader.load(context, scraped, emptyMap())
            }
        }
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (glass.dark) Brush.verticalGradient(listOf(Color(0xFF16202F), Color(0xFF0D1420)))
                else Brush.verticalGradient(listOf(Color(0xFFE8F2FA), Color(0xFFDCE3EE)))
            ),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = entry.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // 品牌占位：3D 图标+真实片名，不造假海报（v16 B2）。
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(8.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.bulusky_icon_3d),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(40.dp)
                )
                Text(
                    text = entry.title,
                    color = glass.textSecondary,
                    fontSize = 13.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (entry.seasonCount > 0) {
            Text(
                text = "共 ${entry.seasonCount} 季",
                color = Color.White,
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .background(Color(0xAA000000), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
        if (entry.ratingText.isNotBlank()) {
            Text(
                text = entry.ratingText,
                color = Color.White,
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .background(Color(0xAA000000), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
fun LibraryPosterGrid(
    items: List<LibraryEntry>,
    columns: Int,
    glass: GlassState,
    selectedId: String?,
    onSelect: (LibraryEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    val gridState = rememberLazyGridState()
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns.coerceAtLeast(2)),
        state = gridState,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier
    ) {
        items(items, key = { it.id }) { entry ->
            Column(modifier = Modifier.clickable { onSelect(entry) }) {
                PosterImage(
                    entry = entry,
                    glass = glass,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(2f / 3f)
                        .then(
                            if (entry.id == selectedId) {
                                Modifier.background(glass.accent.copy(alpha = 0.25f), RoundedCornerShape(12.dp)).padding(2.dp)
                            } else Modifier
                        )
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    entry.title,
                    color = glass.textPrimary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = listOf(entry.year, entry.mediaType, entry.region, entry.sourceLabel).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(meta, color = glass.textSecondary, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
    }
}

/** 影视详情：双栏时在右栏、单列时全屏；播放/选集/喜欢都真实接线。 */
@Composable
fun LibraryDetailPane(
    entry: LibraryEntry,
    glass: GlassState,
    liked: Boolean,
    onToggleLike: () -> Unit,
    onPlay: (url: String, title: String, headers: Map<String, String>) -> Unit,
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    // v19：续播位置真实显示 + 重新开始分开；相关推荐只用同库真实条目
    resumePositionMs: Long = 0L,
    onPlayFromStart: ((url: String, title: String, headers: Map<String, String>) -> Unit)? = null,
    related: List<LibraryEntry> = emptyList(),
    onSelectRelated: ((LibraryEntry) -> Unit)? = null
) {
    LazyColumn(modifier = modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                PosterImage(
                    entry = entry,
                    glass = glass,
                    modifier = Modifier
                        .fillMaxWidth(0.36f)
                        .aspectRatio(2f / 3f)
                )
                Column(modifier = Modifier.padding(start = 14.dp)) {
                    Text(entry.title, color = glass.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    val meta = listOf(entry.year, entry.mediaType, entry.region, entry.genres.joinToString("/"), entry.subText, entry.sourceLabel)
                        .filter { it.isNotBlank() }.distinct().joinToString(" · ")
                    if (meta.isNotBlank()) Text(meta, color = glass.textSecondary, fontSize = 13.sp)
                    if (entry.ratingText.isNotBlank()) {
                        Text("评分 ${entry.ratingText}", color = glass.textSecondary, fontSize = 13.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (entry.playUrl.isNotBlank()) {
                            Button(onClick = { onPlay(entry.playUrl, entry.title, entry.headers) }) {
                                Text(
                                    when {
                                        resumePositionMs > 5_000L ->
                                            "继续播放 ${resumePositionMs / 60000} 分钟处"
                                        entry.episodes.isNotEmpty() -> "播放第一集"
                                        else -> "播放"
                                    }
                                )
                            }
                            if (resumePositionMs > 5_000L && onPlayFromStart != null) {
                                TextButton(onClick = {
                                    onPlayFromStart(entry.playUrl, entry.title, entry.headers)
                                }) { Text("重新开始", color = glass.accent) }
                            }
                        }
                        TextButton(onClick = onToggleLike) {
                            Text(if (liked) "已喜欢" else "喜欢", color = glass.accent)
                        }
                        if (onClose != null) {
                            TextButton(onClick = onClose) { Text("返回", color = glass.textSecondary) }
                        }
                    }
                }
            }
        }
        if (entry.overview.isNotBlank()) {
            item {
                Box(modifier = Modifier.fillMaxWidth().buluskyGlassSurface(glass, 16.dp).padding(14.dp)) {
                    Text(entry.overview, color = glass.textPrimary, fontSize = 14.sp, lineHeight = 20.sp)
                }
            }
        }
        if (entry.episodes.isNotEmpty()) {
            item { Text("选集", color = glass.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
            itemsIndexed(entry.episodes, key = { index, it -> "$index-${it.url}" }) { _, episode ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .buluskyGlassSurface(glass, 12.dp)
                        .clickable { onPlay(episode.url, "${entry.title} ${episode.title}", episode.headers) }
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Text(episode.title, color = glass.textPrimary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (related.isNotEmpty() && onSelectRelated != null) {
            item { Text("相关推荐", color = glass.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    related.take(4).forEach { rel ->
                        Column(
                            modifier = Modifier.weight(1f).clickable { onSelectRelated(rel) }
                        ) {
                            PosterImage(
                                entry = rel, glass = glass,
                                modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                rel.title, color = glass.textPrimary, fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 影视库 Hero 轮播（v16 E1）：只取挂载条目中真实海报非空者，按真实 updatedAt
 * 取最新 5 部，6 秒自动轮播、点指示点切换、点横幅进详情（与网格同入口）。
 * 无海报条目时整行隐藏；不造假海报/评分（评分只显示条目真实 ratingText）。
 * 影视库条目无受保护标记（受保护仅直播分组），Hero 不含直播受保护频道。
 */
@Composable
fun LibraryHeroCarousel(
    items: List<LibraryEntry>,
    glass: GlassState,
    onSelect: (LibraryEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    val heroItems = remember(items) {
        items.filter { it.posterUrl.isNotBlank() }
            .distinctBy { it.id }
            .sortedByDescending { it.updatedAt }
            .take(5)
    }
    if (heroItems.isEmpty()) return
    var index by remember(heroItems.map { it.id }) { mutableIntStateOf(0) }
    LaunchedEffect(index, heroItems.size) {
        if (heroItems.size > 1) {
            delay(6000L)
            index = (index + 1) % heroItems.size
        }
    }
    val entry = heroItems[index.coerceIn(0, heroItems.lastIndex)]
    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(16.dp))
                .clickable { onSelect(entry) }
        ) {
            PosterImage(entry = entry, glass = glass, modifier = Modifier.fillMaxSize())
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.4f to Color.Transparent,
                            1f to Color(0xCC000000)
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Text(
                    entry.title,
                    color = Color.White,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = listOf(
                    entry.year, entry.mediaType, entry.region,
                    if (entry.ratingText.isNotBlank()) "评分 ${entry.ratingText}" else "",
                    entry.subText
                ).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(meta, color = Color(0xFFD6DEE8), fontSize = 12.sp, maxLines = 1)
                }
            }
        }
        if (heroItems.size > 1) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(top = 6.dp, end = 4.dp)
            ) {
                heroItems.forEachIndexed { i, _ ->
                    Box(
                        modifier = Modifier
                            .size(width = if (i == index) 18.dp else 7.dp, height = 7.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (i == index) glass.accent
                                else glass.textSecondary.copy(alpha = 0.4f)
                            )
                            .clickable { index = i }
                    )
                }
            }
        }
    }
}

/** 历史行海报/台标：真实 posterUrl 加载（带鉴权头），无图显示品牌图标占位不造假。 */
@Composable
fun HistoryPosterImage(
    posterUrl: String,
    posterHeaders: Map<String, String>,
    title: String,
    glass: GlassState,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var bitmap by remember(posterUrl) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(posterUrl) {
        bitmap = if (posterUrl.isNotBlank()) {
            MobilePosterLoader.load(context, posterUrl, posterHeaders)
        } else null
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (glass.dark) Brush.verticalGradient(listOf(Color(0xFF16202F), Color(0xFF0D1420)))
                else Brush.verticalGradient(listOf(Color(0xFFE8F2FA), Color(0xFFDCE3EE)))
            ),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Image(
                painter = painterResource(id = R.drawable.bulusky_icon_3d),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}
