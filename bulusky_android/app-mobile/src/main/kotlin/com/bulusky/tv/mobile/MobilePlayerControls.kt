package com.bulusky.tv.mobile

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import com.bulusky.tv.player.Media3PlayerAdapter
import kotlinx.coroutines.delay
import kotlin.math.abs
import com.bulusky.tv.mobile.ui.GlassState
import com.bulusky.tv.mobile.ui.buluskyGlassSurface

private fun formatMs(ms: Long): String {
    if (ms <= 0L) return "00:00"
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

private data class TrackOption(
    val label: String,
    val selected: Boolean,
    val groupIndex: Int,
    val trackIndex: Int
)

/**
 * 播放器控件层（覆盖在 PlayerView 上）：进度拖动、倍速、音轨/字幕轨真列表选择、
 * 手势（横滑进度、左半屏上下亮度、右半屏上下音量）、缓冲指示。
 * 直播不可回看时不显示无意义进度拖动，只显示直播标识；可回看（seekable）才给进度条。
 */
@Composable
fun PlayerControlsOverlay(
    adapter: Media3PlayerAdapter,
    isLiveHint: Boolean,
    modifier: Modifier = Modifier,
    onFullscreen: (() -> Unit)? = null,
    onNotice: (String) -> Unit = {},
    glass: GlassState? = null,
    onTapChrome: (() -> Unit)? = null,
    // v19 定版补齐：上下集/选集/收藏/画中画/画面缩放（无真实现的不放死按钮，投屏无 Cast SDK 不放）
    episodes: List<LibraryEpisode> = emptyList(),
    currentEpisodeIndex: Int = -1,
    onPlayEpisode: ((Int) -> Unit)? = null,
    isFavorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
    onPip: (() -> Unit)? = null,
    resizeModeName: String = "填充",
    onCycleResizeMode: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var controlsVisible by remember { mutableStateOf(true) }
    var lastTapAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var bufferedMs by remember { mutableLongStateOf(0L) }
    var isPlaying by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(false) }
    var seekable by remember { mutableStateOf(false) }
    var isLive by remember { mutableStateOf(isLiveHint) }
    var speed by remember { mutableFloatStateOf(1f) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubValue by remember { mutableFloatStateOf(0f) }
    var gestureText by remember { mutableStateOf<String?>(null) }
    var showSpeed by remember { mutableStateOf(false) }
    var showEpisodes by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }
    var trackDialogType by remember { mutableIntStateOf(-1) } // C.TRACK_TYPE_*，-1 不显示
    var showPlaybackSettings by remember { mutableStateOf(false) }
    var loopEnabled by remember { mutableStateOf(false) }
    var sleepMinutes by remember { mutableIntStateOf(0) }
    var showStats by remember { mutableStateOf(false) }
    val skipPrefs = remember {
        context.getSharedPreferences("bulusky_skip_marks", Context.MODE_PRIVATE)
    }
    var skipEnabled by remember {
        mutableStateOf(skipPrefs.getBoolean("enabled", false))
    }
    var viewWidth by remember { mutableIntStateOf(1) }
    var viewHeight by remember { mutableIntStateOf(1) }

    fun player(): Player? = runCatching { adapter.getOrCreatePlayer() }.getOrNull()

    LaunchedEffect(adapter) {
        while (true) {
            val exo = player()
            if (exo != null) {
                if (!scrubbing) positionMs = exo.currentPosition.coerceAtLeast(0L)
                durationMs = exo.duration.takeIf { it > 0L } ?: 0L
                bufferedMs = exo.bufferedPosition.coerceAtLeast(0L)
                isPlaying = exo.isPlaying
                buffering = exo.playbackState == Player.STATE_BUFFERING
                seekable = exo.isCurrentMediaItemSeekable && durationMs > 0L
                isLive = isLiveHint || exo.isCurrentMediaItemLive
                speed = exo.playbackParameters.speed
                if (skipEnabled && seekable && durationMs > 180_000L) {
                    val key = exo.currentMediaItem?.mediaId?.hashCode()?.toString()
                        ?: exo.currentMediaItem?.localConfiguration?.uri?.toString()
                            ?.hashCode()?.toString() ?: ""
                    val introEnd = skipPrefs.getLong("intro_$key", 0L)
                    val outroStart = skipPrefs.getLong("outro_$key", 0L)
                    when {
                        introEnd > 0L && positionMs in 0 until introEnd ->
                            exo.seekTo(introEnd)
                        outroStart > 0L && positionMs >= outroStart &&
                            durationMs - positionMs > 5_000L ->
                            exo.seekTo(durationMs - 3_000L)
                    }
                }
            }
            delay(500L)
        }
    }
    LaunchedEffect(sleepMinutes) {
        if (sleepMinutes > 0) {
            delay(sleepMinutes * 60_000L)
            player()?.pause()
            onNotice("睡眠计时结束，已暂停")
            sleepMinutes = 0
        }
    }
    LaunchedEffect(controlsVisible, lastTapAt, isPlaying) {
        if (controlsVisible && isPlaying) {
            delay(4500L)
            controlsVisible = false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { viewWidth = it.width.coerceAtLeast(1); viewHeight = it.height.coerceAtLeast(1) }
            .clickable {
                controlsVisible = !controlsVisible
                lastTapAt = System.currentTimeMillis()
                // 沉浸顶栏与控件同一次点按一起显/隐（v16 组D）
                onTapChrome?.invoke()
            }
            .pointerInput(seekable, viewWidth) {
                // 双击左/右半屏快退/快进 10 秒（定版手势）；直播不可回看不触发
                detectTapGestures(onDoubleTap = { offset ->
                    if (!locked && seekable) {
                        val exo = player()
                        if (exo != null) {
                            val delta = if (offset.x < viewWidth / 2f) -10_000L else 10_000L
                            val target = (exo.currentPosition + delta)
                                .coerceIn(0L, exo.duration.takeIf { it > 0L } ?: Long.MAX_VALUE)
                            exo.seekTo(target)
                            gestureText = if (delta < 0) "快退 10 秒" else "快进 10 秒"
                            controlsVisible = true
                            lastTapAt = System.currentTimeMillis()
                        }
                    }
                })
            }
            .pointerInput(isLive, seekable, durationMs, viewWidth, viewHeight) {
                var totalX = 0f
                var totalY = 0f
                var startX = 0f
                var startPosition = 0L
                var startBrightness = -1f
                var startVolume = -1
                detectDragGestures(
                    onDragStart = { offset ->
                        totalX = 0f; totalY = 0f; startX = offset.x
                        startPosition = player()?.currentPosition ?: 0L
                        val activity = context as? Activity
                        startBrightness = activity?.window?.attributes?.screenBrightness ?: -1f
                        if (startBrightness < 0f) startBrightness = 0.5f
                        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                        startVolume = audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
                        controlsVisible = true
                        lastTapAt = System.currentTimeMillis()
                    },
                    onDragEnd = {
                        // 横滑结束才真正 seek（点播/可回看）
                        if (abs(totalX) > abs(totalY) && seekable && durationMs > 0L) {
                            val deltaMs = (totalX / viewWidth * durationMs).toLong()
                            val target = (startPosition + deltaMs).coerceIn(0L, durationMs)
                            player()?.seekTo(target)
                            positionMs = target
                        }
                        gestureText = null
                    },
                    onDragCancel = { gestureText = null }
                ) { change, dragAmount ->
                    change.consume()
                    totalX += dragAmount.x
                    totalY += dragAmount.y
                    if (abs(totalX) > abs(totalY)) {
                        // 左右滑动：进度（直播不可回看时诚实提示）
                        if (seekable && durationMs > 0L) {
                            val deltaMs = (totalX / viewWidth * durationMs).toLong()
                            val target = (startPosition + deltaMs).coerceIn(0L, durationMs)
                            gestureText = "${formatMs(target)} / ${formatMs(durationMs)}"
                        } else if (isLive) {
                            gestureText = "直播不可回看"
                        }
                    } else {
                        // 上下滑动：左半屏亮度、右半屏音量
                        val fraction = -totalY / viewHeight
                        if (startX < viewWidth / 2f) {
                            val activity = context as? Activity
                            val target = (startBrightness + fraction).coerceIn(0.05f, 1f)
                            activity?.window?.let { window ->
                                window.attributes = window.attributes.apply { screenBrightness = target }
                            }
                            gestureText = "亮度 ${(target * 100).toInt()}%"
                        } else {
                            val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                            if (audio != null && startVolume >= 0) {
                                val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                val target = (startVolume + (fraction * maxVol).toInt()).coerceIn(0, maxVol)
                                audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                                gestureText = "音量 ${if (maxVol > 0) target * 100 / maxVol else 0}%"
                            }
                        }
                    }
                }
            }
    ) {
        if (buffering) {
            CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.align(Alignment.Center)
            )
        }
        gestureText?.let { text ->
            Text(
                text, color = Color.White, fontSize = 15.sp,
                modifier = Modifier.align(Alignment.Center)
                    .background(Color(0x99000000), RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
        if (locked) {
            TextButton(
                onClick = { locked = false; controlsVisible = true },
                modifier = Modifier.align(Alignment.CenterEnd).padding(12.dp)
                    .background(Color(0x66000000), RoundedCornerShape(999.dp))
            ) { Text("解锁", color = Color.White) }
        }
        if (controlsVisible && !locked) {
            Column(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .then(
                        // 浮动玻璃控件条（采样内容层）；无玻璃状态时半透明黑降级
                        if (glass != null) Modifier.buluskyGlassSurface(glass, 18.dp)
                        else Modifier.background(Color(0x80000000), RoundedCornerShape(18.dp))
                    )
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                if (seekable) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(formatMs(positionMs), color = Color.White, fontSize = 12.sp)
                        Slider(
                            value = if (scrubbing) scrubValue
                            else if (durationMs > 0L) positionMs.toFloat() / durationMs else 0f,
                            onValueChange = { scrubbing = true; scrubValue = it },
                            onValueChangeFinished = {
                                val target = (scrubValue * durationMs).toLong()
                                player()?.seekTo(target)
                                positionMs = target
                                scrubbing = false
                                lastTapAt = System.currentTimeMillis()
                            },
                            valueRange = 0f..1f,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                        )
                        Text(formatMs(durationMs), color = Color.White, fontSize = 12.sp)
                    }
                } else if (isLive) {
                    Text(
                        "直播" + if (buffering) " · 缓冲中…" else "",
                        color = Color(0xFFFF8A80), fontSize = 12.sp
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    TextButton(onClick = {
                        val exo = player()
                        if (exo?.isPlaying == true) exo.pause() else exo?.play()
                        lastTapAt = System.currentTimeMillis()
                    }) { Text(if (isPlaying) "暂停" else "播放", color = Color.White) }
                    if (seekable) {
                        TextButton(onClick = {
                            player()?.let { exo ->
                                exo.seekTo((exo.currentPosition - 10_000L).coerceAtLeast(0L))
                            }
                            lastTapAt = System.currentTimeMillis()
                        }) { Text("-10s", color = Color.White) }
                        TextButton(onClick = {
                            player()?.let { exo ->
                                val dur = exo.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                                exo.seekTo((exo.currentPosition + 10_000L).coerceAtMost(dur))
                            }
                            lastTapAt = System.currentTimeMillis()
                        }) { Text("+10s", color = Color.White) }
                    }
                    if (episodes.size > 1 && onPlayEpisode != null) {
                        TextButton(
                            onClick = { onPlayEpisode(currentEpisodeIndex - 1) },
                            enabled = currentEpisodeIndex > 0
                        ) { Text("上一集", color = Color.White) }
                        TextButton(
                            onClick = { onPlayEpisode(currentEpisodeIndex + 1) },
                            enabled = currentEpisodeIndex in 0 until episodes.lastIndex
                        ) { Text("下一集", color = Color.White) }
                        TextButton(onClick = { showEpisodes = true }) {
                            Text("选集", color = Color.White)
                        }
                    }
                    if (onToggleFavorite != null) {
                        TextButton(onClick = onToggleFavorite) {
                            Text(if (isFavorite) "已收藏" else "收藏", color = Color.White)
                        }
                    }
                    TextButton(onClick = { showSpeed = true }) {
                        Text("倍速 ${speed}x", color = Color.White)
                    }
                    TextButton(onClick = { trackDialogType = C.TRACK_TYPE_AUDIO }) {
                        Text("音轨", color = Color.White)
                    }
                    TextButton(onClick = { trackDialogType = C.TRACK_TYPE_TEXT }) {
                        Text("字幕", color = Color.White)
                    }
                    TextButton(onClick = { showPlaybackSettings = true }) {
                        Text("设置", color = Color.White)
                    }
                    Box(Modifier.weight(1f))
                    if (bufferedMs > positionMs && seekable) {
                        Text("已缓冲 ${formatMs(bufferedMs)}", color = Color(0xFFB0BEC5), fontSize = 11.sp)
                    }
                    if (onCycleResizeMode != null) {
                        TextButton(onClick = onCycleResizeMode) {
                            Text("画面·$resizeModeName", color = Color.White)
                        }
                    }
                    if (onPip != null) {
                        TextButton(onClick = onPip) { Text("画中画", color = Color.White) }
                    }
                    TextButton(onClick = { captureScreenshot(context, onNotice) }) {
                        Text("截屏", color = Color.White)
                    }
                    TextButton(onClick = { locked = true; controlsVisible = false }) {
                        Text("锁屏", color = Color.White)
                    }
                    if (onFullscreen != null) {
                        TextButton(onClick = onFullscreen) { Text("全屏", color = Color.White) }
                    }
                }
            }
        }
    }

    if (showSpeed) {
        AlertDialog(
            onDismissRequest = { showSpeed = false },
            title = { Text("播放倍速") },
            text = {
                Column {
                    listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { option ->
                        TextButton(onClick = {
                            player()?.setPlaybackSpeed(option)
                            speed = option
                            showSpeed = false
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "${option}x" + if (option == speed) "（当前）" else "",
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSpeed = false }) { Text("关闭") } }
        )
    }

    if (showEpisodes && onPlayEpisode != null) {
        AlertDialog(
            onDismissRequest = { showEpisodes = false },
            title = { Text("选集") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    items(episodes.indices.toList()) { index ->
                        TextButton(
                            onClick = {
                                showEpisodes = false
                                onPlayEpisode(index)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                episodes[index].title +
                                    if (index == currentEpisodeIndex) "（正在播放）" else "",
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showEpisodes = false }) { Text("关闭") }
            }
        )
    }

    if (showStats) {
        val exo = runCatching { adapter.getOrCreatePlayer() }.getOrNull()
        val vf = exo?.videoFormat
        val af = exo?.audioFormat
        Text(
            listOfNotNull(
                vf?.let { "视频 ${it.width}×${it.height} ${it.codecs ?: it.sampleMimeType ?: ""}" },
                vf?.frameRate?.takeIf { it > 0 }?.let { "帧率 ${"%.2f".format(it)} fps" },
                vf?.bitrate?.takeIf { it > 0 }?.let { "视频码率 ${it / 1000} kbps" },
                af?.bitrate?.takeIf { it > 0 }?.let { "音频码率 ${it / 1000} kbps" },
                af?.let { "音频 ${it.codecs ?: it.sampleMimeType ?: ""} ${it.channelCount} 声道" },
                "缓冲健康 ${(bufferedMs - positionMs).coerceAtLeast(0L) / 1000}s 预加载",
                "网络速度 ${adapter.networkBitrateBps() / 1000} kbps",
                "丢帧 ${adapter.droppedFramesTotal}",
                "缓冲 ${formatMs(bufferedMs)} / ${formatMs(durationMs)}"
            ).joinToString("\n"),
            color = Color.White, fontSize = 12.sp,
            modifier = Modifier.padding(14.dp)
                .background(Color(0x99000000), RoundedCornerShape(10.dp))
                .padding(10.dp)
        )
    }
    if (showPlaybackSettings) {
        Box(
            modifier = Modifier.fillMaxSize().clickable { showPlaybackSettings = false },
            contentAlignment = Alignment.CenterEnd
        ) {
            Column(
                modifier = Modifier.width(330.dp).fillMaxHeight()
                    .clickable(enabled = false) {}
                    .then(
                        if (glass != null) Modifier.buluskyGlassSurface(glass, 0.dp)
                        else Modifier.background(Color(0xE6101828))
                    )
                    .padding(horizontal = 18.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("播放设置", color = Color.White, fontSize = 19.sp)
                @Composable
                fun settingRow(label: String, value: String, action: () -> Unit) {
                    TextButton(onClick = action, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth()) {
                            Text(label, color = Color.White, modifier = Modifier.weight(1f))
                            Text(value, color = Color(0xFFA3B0C2))
                        }
                    }
                }
                settingRow("播放速度", "${speed}x") {
                    showPlaybackSettings = false; showSpeed = true
                }
                settingRow("字幕", "") {
                    showPlaybackSettings = false; trackDialogType = C.TRACK_TYPE_TEXT
                }
                settingRow("音轨", "") {
                    showPlaybackSettings = false; trackDialogType = C.TRACK_TYPE_AUDIO
                }
                settingRow("循环播放", if (loopEnabled) "开" else "关") {
                    loopEnabled = !loopEnabled
                    player()?.repeatMode =
                        if (loopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                }
                settingRow("跳过片头片尾", if (skipEnabled) "开" else "关") {
                    skipEnabled = !skipEnabled
                    skipPrefs.edit().putBoolean("enabled", skipEnabled).apply()
                }
                settingRow("标记片头结束", formatMs(positionMs)) {
                    val exo = player()
                    val key = exo?.currentMediaItem?.mediaId?.hashCode()?.toString()
                        ?: exo?.currentMediaItem?.localConfiguration?.uri?.toString()
                            ?.hashCode()?.toString() ?: ""
                    if (key.isNotBlank()) {
                        skipPrefs.edit().putLong("intro_$key", positionMs).apply()
                        onNotice("已标记片头结束 ${formatMs(positionMs)}")
                    }
                }
                settingRow("标记片尾开始", formatMs(positionMs)) {
                    val exo = player()
                    val key = exo?.currentMediaItem?.mediaId?.hashCode()?.toString()
                        ?: exo?.currentMediaItem?.localConfiguration?.uri?.toString()
                            ?.hashCode()?.toString() ?: ""
                    if (key.isNotBlank()) {
                        skipPrefs.edit().putLong("outro_$key", positionMs).apply()
                        onNotice("已标记片尾开始 ${formatMs(positionMs)}")
                    }
                }
                settingRow("睡眠计时", if (sleepMinutes == 0) "关" else "$sleepMinutes 分钟") {
                    sleepMinutes = when (sleepMinutes) {
                        0 -> 15; 15 -> 30; 30 -> 60; else -> 0
                    }
                }
                settingRow("统计资料", if (showStats) "开" else "关") {
                    showStats = !showStats
                }
                settingRow("锁定画面", "") {
                    showPlaybackSettings = false; locked = true; controlsVisible = false
                }
            }
        }
    }
    if (trackDialogType >= 0) {
        val type = trackDialogType
        val exo = player()
        val options = mutableListOf<TrackOption>()
        exo?.currentTracks?.groups?.forEachIndexed { groupIndex, group ->
            if (group.type == type) {
                for (i in 0 until group.length) {
                    val format = group.getTrackFormat(i)
                    val lang = format.language?.takeIf { it.isNotBlank() }?.let {
                        java.util.Locale.forLanguageTag(it)
                            .getDisplayLanguage(java.util.Locale.SIMPLIFIED_CHINESE)
                            .ifBlank { it }
                    }
                    val codecText = listOfNotNull(format.codecs, format.sampleMimeType)
                        .joinToString(" ").lowercase()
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
                        "opus" in codecText -> "Opus"
                        "flac" in codecText -> "FLAC"
                        else -> null
                    }
                    val atmos = if ("atmos" in codecText || "joc" in codecText ||
                        format.label?.contains("atmos", true) == true
                    ) "Atmos" else null
                    val channels = when (format.channelCount) {
                        8 -> "7.1"; 6 -> "5.1"; 2 -> "2.0"; 1 -> "1.0"
                        else -> if (format.channelCount > 0) "${format.channelCount} 声道" else null
                    }
                    val base = listOfNotNull(
                        format.label?.takeIf { it.isNotBlank() },
                        lang?.let { "[$it]" },
                        codec?.let { "($it)" },
                        atmos, channels
                    ).distinct().joinToString(" ")
                        .ifBlank { "轨道 ${options.size + 1}" }
                    val dup = options.count { it.label == base || it.label.startsWith("$base ·") }
                    val label = if (dup > 0) "$base · ${dup + 1}" else base
                    options.add(TrackOption(label, group.isTrackSelected(i), groupIndex, i))
                }
            }
        }
        Box(
            modifier = Modifier.fillMaxSize()
                .clickable { trackDialogType = -1 },
            contentAlignment = Alignment.CenterEnd
        ) {
            Column(
                modifier = Modifier.width(330.dp).fillMaxHeight()
                    .clickable(enabled = false) {}
                    .then(
                        if (glass != null) Modifier.buluskyGlassSurface(glass, 0.dp)
                        else Modifier.background(Color(0xE6101828))
                    )
                    .padding(horizontal = 18.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (type == C.TRACK_TYPE_AUDIO) "音频" else "字幕",
                        color = Color.White, fontSize = 19.sp,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { trackDialogType = -1 }) {
                        Text("关闭", color = Color.White)
                    }
                }
                if (options.isEmpty()) {
                    Text(
                        if (type == C.TRACK_TYPE_AUDIO) "当前内容无可选音轨"
                        else "当前内容无字幕轨",
                        color = Color(0xFFA3B0C2)
                    )
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (type == C.TRACK_TYPE_TEXT) {
                            item {
                                TextButton(onClick = {
                                    exo?.let { p ->
                                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                            .build()
                                    }
                                    trackDialogType = -1
                                    onNotice("字幕已关闭")
                                }, modifier = Modifier.fillMaxWidth()) {
                                    Text("关闭字幕", color = Color.White)
                                }
                            }
                        }
                        items(options) { option ->
                            TextButton(onClick = {
                                val p = exo
                                val group = p?.currentTracks?.groups?.getOrNull(option.groupIndex)
                                if (p != null && group != null) {
                                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                        .setTrackTypeDisabled(type, false)
                                        .setOverrideForType(
                                            TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex)
                                        )
                                        .build()
                                }
                                trackDialogType = -1
                            }, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    (if (option.selected) "✓ " else "") + option.label,
                                    color = if (option.selected) Color(0xFF22D3EE) else Color.White,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 截屏：PixelCopy 抓当前窗口（含视频画面）存入相册 Pictures/Bulusky。
 * 抓取失败如实提示，不报假成功。API 26+ PixelCopy，低版本明示不支持。
 */
private fun captureScreenshot(context: Context, onNotice: (String) -> Unit) {
    val activity = context as? Activity
    if (activity == null || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) {
        onNotice("当前系统不支持截屏")
        return
    }
    val decor = activity.window.decorView
    val bitmap = android.graphics.Bitmap.createBitmap(
        decor.width.coerceAtLeast(1), decor.height.coerceAtLeast(1),
        android.graphics.Bitmap.Config.ARGB_8888
    )
    android.view.PixelCopy.request(
        activity.window, bitmap,
        { result ->
            if (result != android.view.PixelCopy.SUCCESS) {
                onNotice("截屏失败，请稍后重试")
                return@request
            }
            val saved = runCatching {
                val name = "Bulusky-" + System.currentTimeMillis() + ".png"
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        put(
                            android.provider.MediaStore.Images.Media.RELATIVE_PATH,
                            android.os.Environment.DIRECTORY_PICTURES + "/Bulusky"
                        )
                    }
                }
                val uri = context.contentResolver.insert(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                ) ?: return@runCatching false
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                } ?: return@runCatching false
                true
            }.getOrDefault(false)
            onNotice(if (saved) "截屏已保存到相册 Pictures/Bulusky" else "截屏保存失败")
        },
        android.os.Handler(android.os.Looper.getMainLooper())
    )
}
