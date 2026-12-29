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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bulusky.tv.mobile.ui.GlassState
import com.bulusky.tv.mobile.ui.buluskyGlassSurface

/** 真实海报：只加载挂载源/NFO 给出的海报地址，无海报时显示标题占位，不造假海报。 */
@Composable
fun PosterImage(entry: LibraryEntry, glass: GlassState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var bitmap by remember(entry.posterUrl) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(entry.posterUrl) {
        if (entry.posterUrl.isNotBlank()) {
            bitmap = MobilePosterLoader.load(context, entry.posterUrl, entry.posterHeaders)
        }
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (glass.dark) Color(0xFF1C2331) else Color(0xFFDCE3EE)),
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
            Text(
                text = entry.title,
                color = glass.textSecondary,
                fontSize = 13.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(8.dp)
            )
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
    modifier: Modifier = Modifier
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
                                Text(if (entry.episodes.isNotEmpty()) "播放第一集" else "播放")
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
    }
}
