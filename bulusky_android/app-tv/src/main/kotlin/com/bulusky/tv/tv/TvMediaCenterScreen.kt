package com.bulusky.tv.tv

import com.bulusky.tv.tv.i18n.BuluskyL10n
import androidx.compose.ui.platform.LocalContext

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bulusky.tv.data.LibraryItem

@Composable
fun TvMediaCenterScreen(
    items: List<LibraryItem> = emptyList(),
    onPlay: (LibraryItem) -> Unit = {},
    onOpenSources: () -> Unit = {}
) {
    var activeNav by remember { mutableStateOf(BuluskyL10n.t(LocalContext.current, "library")) }
    val navs = listOf(BuluskyL10n.t(LocalContext.current, "library"), "直播频道", "资源库", BuluskyL10n.t(LocalContext.current, "settings"))

    Row(modifier = Modifier.fillMaxSize().background(Color(0xFF0E1117)).padding(24.dp)) {
        Column(modifier = Modifier.width(160.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("bulusky TV", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            navs.forEach { nav ->
                var focused by remember { mutableStateOf(false) }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (activeNav == nav || focused) Color(0xFF2B6CB0) else Color(0xFF1A202C),
                    border = if (focused) BorderStroke(2.dp, Color.White) else null,
                    modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.focusable().clickable {
                        activeNav = nav
                        if (nav == "资源库") onOpenSources()
                    }
                ) {
                    Text(nav, color = Color.White, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                }
            }
        }

        Spacer(Modifier.width(24.dp))

        Column(modifier = Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text("电影与剧集海报墙（支持遥控器方向键选片）", color = Color.White, style = MaterialTheme.typography.titleMedium)
            if (items.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("请在「资源库」挂载 WebDAV / Xtream / Jellyfin 或 M3U 列表", color = Color(0xFFA0AEC0))
                                Text("或手机连接同一 Wi‑Fi 后访问：http://<电视IP>:8899 推送订阅", color = Color(0xFF38BDF8))
                            }
                }
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    items(items, key = { it.id }) { item ->
                        var focused by remember { mutableStateOf(false) }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF1A202C),
                            border = if (focused) BorderStroke(3.dp, Color(0xFF63B3ED)) else null,
                            modifier = Modifier.width(160.dp).onFocusChanged { focused = it.isFocused }.focusable().clickable { onPlay(item) }
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Box(modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(Color(0xFF2D3748), RoundedCornerShape(8.dp)))
                                Spacer(Modifier.height(8.dp))
                                Text(item.title, color = Color.White, maxLines = 1)
                                Text(if (item.rating > 0) "${String.format("%.1f", item.rating)}分" else (item.year?.toString() ?: ""), color = Color(0xFFA0AEC0), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
