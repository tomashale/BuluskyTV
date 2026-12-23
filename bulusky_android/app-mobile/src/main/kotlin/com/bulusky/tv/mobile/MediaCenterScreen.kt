package com.bulusky.tv.mobile

import com.bulusky.tv.mobile.i18n.BuluskyL10n
import androidx.compose.ui.platform.LocalContext

import com.bulusky.tv.mobile.ui.buluskyGlassCard

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bulusky.tv.data.LibraryItem
import com.bulusky.tv.data.LibrarySortMode
import com.bulusky.tv.data.MediaLibraryHelper

@Composable
fun MediaCenterScreen(
    items: List<LibraryItem> = emptyList(),
    onPlay: (LibraryItem) -> Unit = {},
    onOpenSources: () -> Unit = {}
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var sortMode by remember { mutableStateOf(LibrarySortMode.YEAR_DESC) }
    var selectedCategory by remember { mutableStateOf("全部") }
    var selectedYear by remember { mutableStateOf("全部") }

    val categories = listOf("全部", BuluskyL10n.t(LocalContext.current, "movies"), "电视剧", "动漫", "综艺", "纪录片")
    val years = listOf("全部", "2026", "2025", "2024", "2023")

    val filtered = remember(items, searchQuery, sortMode, selectedYear) {
        MediaLibraryHelper.filterAndSort(items, searchQuery, sortMode)
            .filter { selectedYear == "全部" || it.year?.toString() == selectedYear }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = selectedTab == 0, onClick = { selectedTab = 0 }, icon = {}, label = { Text(BuluskyL10n.t(LocalContext.current, "library")) })
                NavigationBarItem(selected = selectedTab == 1, onClick = { selectedTab = 1; onOpenSources() }, icon = {}, label = { Text("资源库") })
                NavigationBarItem(selected = selectedTab == 2, onClick = { selectedTab = 2 }, icon = {}, label = { Text("我的") })
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp)) {
            Text("bulusky TV 媒体库", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("输入影片名称搜索") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(categories) { cat ->
                    FilterChip(selected = selectedCategory == cat, onClick = { selectedCategory = cat }, label = { Text(cat) })
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(years) { y ->
                    FilterChip(selected = selectedYear == y, onClick = { selectedYear = y }, label = { Text(y) })
                }
            }
            Spacer(Modifier.height(8.dp))
            if (filtered.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("暂无影视资源", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Button(onClick = onOpenSources) { Text("前往资源库挂载 WebDAV / M3U") }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 140.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(filtered, key = { it.id }) { item ->
                        Column(modifier = Modifier.clickable { onPlay(item) }) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(2f / 3f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF1F2430)),
                                contentAlignment = Alignment.BottomEnd
                            ) {
                                if (item.rating > 0) {
                                    Text(
                                        text = "${String.format("%.1f", item.rating)}分",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(6.dp).background(Color(0xAA000000), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                            Text(item.year?.toString() ?: "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
