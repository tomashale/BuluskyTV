package com.bulusky.tv.mobile

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.bulusky.tv.mobile.ui.BuluskyGlassCapsule
import com.bulusky.tv.mobile.ui.GlassState
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * 相机扫码：CameraX 实时预览 + ZXing 解码（二维码）。
 * 无相机权限/无相机时可用相册选图或粘贴挂载码文本，同一解析入口。
 */
@Composable
fun QrScanDialog(onDismiss: () -> Unit, onResult: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var delivered by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var pasteText by remember { mutableStateOf("") }
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    fun deliver(text: String) {
        if (delivered || text.isBlank()) return
        delivered = true
        onResult(text.trim())
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
        if (!granted) errorText = "未获得相机权限，可从相册选图或粘贴挂载码"
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val bitmap = BitmapFactory.decodeStream(input) ?: return@use null
                        decodeQrBitmap(bitmap)
                    }
                }.getOrNull()
            }
            if (decoded.isNullOrBlank()) errorText = "图片中未识别到二维码，请换一张清晰的图片"
            else deliver(decoded)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier.fillMaxSize().background(Color(0xFF0B0E14)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("扫码导入 / 同步", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "扫其他 Bulusky 设备主页二维码同步全部数据，或扫其他软件的挂载码导入影视库",
                        color = Color(0xFFA3B0C2), fontSize = 13.sp
                    )
                }
                TextButton(onClick = onDismiss) { Text("关闭", color = Color.White) }
            }

            Box(
                modifier = Modifier.fillMaxWidth().weight(1f)
                    .clip(RoundedCornerShape(18.dp)).background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                if (hasPermission) {
                    CameraPreview(onDecoded = { deliver(it) }, onError = { errorText = it })
                    Text(
                        "将二维码放入框内",
                        color = Color.White, fontSize = 13.sp,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(14.dp)
                            .background(Color(0x99000000), RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(20.dp)
                    ) {
                        Text("需要相机权限才能扫码", color = Color.White, fontSize = 15.sp)
                        Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                            Text("授予相机权限")
                        }
                    }
                }
            }

            errorText?.let { Text(it, color = Color(0xFFF28B82), fontSize = 13.sp) }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { galleryLauncher.launch("image/*") }) { Text("从相册选图") }
            }
            OutlinedTextField(
                value = pasteText, onValueChange = { pasteText = it },
                label = { Text("或粘贴挂载码 / 同步链接") },
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = {
                    if (pasteText.isBlank()) errorText = "请先粘贴挂载码内容" else deliver(pasteText)
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("使用粘贴内容") }
        }
    }
}

@Composable
private fun CameraPreview(onDecoded: (String) -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = context as? LifecycleOwner
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val previewView = remember {
        PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    }

    DisposableEffect(lifecycleOwner) {
        if (lifecycleOwner == null) {
            onError("无法启动相机，请从相册选图或粘贴挂载码")
            return@DisposableEffect onDispose { analysisExecutor.shutdown() }
        }
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            runCatching {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { useCase ->
                        useCase.setAnalyzer(analysisExecutor) { proxy ->
                            try {
                                decodeQrFrame(proxy)?.let(onDecoded)
                            } catch (_: Throwable) {
                                // 单帧解码失败继续下一帧
                            } finally {
                                proxy.close()
                            }
                        }
                    }
                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
                )
            }.onFailure {
                onError("相机启动失败，可从相册选图或粘贴挂载码")
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() }
            analysisExecutor.shutdown()
        }
    }

    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
}

private fun qrReader(): MultiFormatReader = MultiFormatReader().apply {
    setHints(mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true
    ))
}

private fun decodeQrFrame(proxy: ImageProxy): String? {
    val plane = proxy.planes.firstOrNull() ?: return null
    val buffer = plane.buffer
    val width = proxy.width
    val height = proxy.height
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val data: ByteArray = if (pixelStride == 1 && rowStride == width) {
        ByteArray(buffer.remaining()).also { buffer.get(it) }
    } else {
        // 按行拷出 Y 分量，处理 rowStride/pixelStride 间隔
        val out = ByteArray(width * height)
        val row = ByteArray(rowStride)
        for (y in 0 until height) {
            buffer.position(y * rowStride)
            val toRead = minOf(rowStride, buffer.remaining())
            buffer.get(row, 0, toRead)
            if (pixelStride == 1) {
                System.arraycopy(row, 0, out, y * width, minOf(width, toRead))
            } else {
                for (x in 0 until width) {
                    val idx = x * pixelStride
                    if (idx < toRead) out[y * width + x] = row[idx]
                }
            }
        }
        out
    }
    val source = PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false)
    return runCatching {
        qrReader().decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
    }.getOrNull()?.takeIf { it.isNotBlank() }
}

private fun decodeQrBitmap(bitmap: android.graphics.Bitmap): String? {
    val maxSide = 2048
    val scaled = if (bitmap.width > maxSide || bitmap.height > maxSide) {
        val ratio = maxSide.toFloat() / maxOf(bitmap.width, bitmap.height)
        android.graphics.Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    } else bitmap
    val pixels = IntArray(scaled.width * scaled.height)
    scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
    val source = RGBLuminanceSource(scaled.width, scaled.height, pixels)
    return runCatching {
        qrReader().decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
    }.getOrNull()?.takeIf { it.isNotBlank() }
}

/**
 * 挂载导入预览：解析结果可改可补，缺什么明确提示；
 * Emby/Jellyfin 必须真登录验证通过才保存，WebDAV 先测试连接（可明确跳过验证保存）。
 */
@Composable
fun MountImportPreviewDialog(
    glass: GlassState,
    parsed: ParsedMount,
    onDismiss: () -> Unit,
    onSaveWebDav: (WebDavMount) -> Unit,
    onSaveMediaServer: (MediaServerMount) -> Unit,
    onSaveSubscription: (String, String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var kind by remember(parsed) {
        mutableStateOf(if (parsed.kind == ImportKind.UNKNOWN) ImportKind.WEBDAV else parsed.kind)
    }
    var name by remember(parsed) { mutableStateOf(parsed.name) }
    var serverUrl by remember(parsed) { mutableStateOf(parsed.serverUrl) }
    var path by remember(parsed) { mutableStateOf(parsed.path) }
    var username by remember(parsed) { mutableStateOf(parsed.username) }
    var password by remember(parsed) { mutableStateOf(parsed.password) }
    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var allowSkipVerify by remember { mutableStateOf(false) }

    val missingNow = buildList {
        if (serverUrl.isBlank()) add("服务器地址")
        if (kind != ImportKind.SUBSCRIPTION) {
            if (username.isBlank()) add("账号")
            if (password.isBlank()) add("密码")
        }
    }

    fun saveWebDav() {
        onSaveWebDav(WebDavMount(serverUrl.trim(), path.trim().ifBlank { "/dav" },
            username.trim(), password, name.trim()))
    }

    AlertDialog(
        containerColor = if (glass.dark) Color(0xFF1C2331) else Color.White,
        titleContentColor = glass.textPrimary,
        textContentColor = glass.textPrimary,
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("确认导入") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (parsed.note.isNotBlank()) {
                    Text(parsed.note, color = glass.textSecondary, fontSize = 13.sp)
                }
                if (missingNow.isNotEmpty()) {
                    Text(
                        "还缺：${missingNow.joinToString("、")}，补齐后即可保存" +
                            if (kind == ImportKind.WEBDAV) "（WebDAV 无账号的公开目录可留空）" else "",
                        color = Color(0xFFF28B82), fontSize = 13.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        ImportKind.WEBDAV to "WebDAV",
                        ImportKind.EMBY to "Emby",
                        ImportKind.JELLYFIN to "Jellyfin",
                        ImportKind.FNOS to "飞牛影视",
                        ImportKind.ZSPACE to "极空间影视",
                        ImportKind.UGREEN to "绿联云",
                        ImportKind.SUBSCRIPTION to "直播订阅"
                    ).forEach { (k, label) ->
                        BuluskyGlassCapsule(glass = glass, selected = kind == k,
                            onClick = { kind = k; errorText = null }, label = label)
                    }
                }
                OutlinedTextField(name, { name = it }, label = { Text("名称（可不填）") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(serverUrl, { serverUrl = it },
                    label = { Text(if (kind == ImportKind.SUBSCRIPTION) "订阅地址" else "服务器地址") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                if (kind == ImportKind.WEBDAV) {
                    OutlinedTextField(path, { path = it }, label = { Text("挂载路径") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                if (kind != ImportKind.SUBSCRIPTION) {
                    OutlinedTextField(username, { username = it }, label = { Text("账号") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(password, { password = it }, label = { Text("密码") },
                        singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth())
                    Text("密码只加密存本机，不上云。", color = glass.textSecondary, fontSize = 12.sp)
                }
                errorText?.let { Text(it, color = Color(0xFFF28B82), fontSize = 13.sp) }
                if (allowSkipVerify && kind == ImportKind.WEBDAV) {
                    TextButton(onClick = { saveWebDav() }) {
                        Text("跳过验证，直接保存", color = glass.accent)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                onClick = {
                    errorText = null
                    when (kind) {
                        ImportKind.SUBSCRIPTION -> {
                            if (serverUrl.isBlank()) errorText = "请填写订阅地址"
                            else onSaveSubscription(name.trim().ifBlank { "扫码订阅" }, serverUrl.trim())
                        }
                        ImportKind.WEBDAV -> {
                            if (serverUrl.isBlank()) {
                                errorText = "请填写服务器地址"
                            } else {
                                busy = true
                                scope.launch {
                                    val mount = WebDavMount(serverUrl.trim(),
                                        path.trim().ifBlank { "/dav" }, username.trim(), password, name.trim())
                                    val (ok, message) = MobileWebDavScanner.testConnection(mount)
                                    busy = false
                                    if (ok) onSaveWebDav(mount)
                                    else {
                                        errorText = "$message。可核对后重试，或跳过验证保存。"
                                        allowSkipVerify = true
                                    }
                                }
                            }
                        }
                        ImportKind.SMB -> errorText =
                            "SMB 尚未接通，暂不能保存；可改用该设备的 WebDAV 方式挂载"
                        ImportKind.EMBY, ImportKind.JELLYFIN,
                        ImportKind.FNOS, ImportKind.ZSPACE, ImportKind.UGREEN -> {
                            when {
                                serverUrl.isBlank() -> errorText = "请填写服务器地址"
                                username.isBlank() -> errorText = "请补填账号，登录验证通过后才能保存"
                                password.isBlank() -> errorText = "请补填密码，登录验证通过后才能保存"
                                else -> {
                                    busy = true
                                    scope.launch {
                                        val type = when (kind) {
                                            ImportKind.EMBY -> "Emby"
                                            ImportKind.JELLYFIN -> "Jellyfin"
                                            ImportKind.FNOS -> "飞牛影视"
                                            ImportKind.ZSPACE -> "极空间影视"
                                            else -> "绿联云"
                                        }
                                        val mount = MediaServerMount(type, serverUrl.trim(),
                                            username.trim(), password, name = name.trim())
                                        val (loggedIn, message) = MobileMediaServerClient.login(mount)
                                        busy = false
                                        if (loggedIn != null) onSaveMediaServer(loggedIn)
                                        else errorText = message
                                    }
                                }
                            }
                        }
                        ImportKind.UNKNOWN -> errorText = "请选择导入类型"
                    }
                }
            ) {
                Text(when {
                    busy -> "验证中…"
                    kind in listOf(ImportKind.EMBY, ImportKind.JELLYFIN, ImportKind.FNOS,
                        ImportKind.ZSPACE, ImportKind.UGREEN) -> "登录验证并保存"
                    kind == ImportKind.WEBDAV -> "测试并保存"
                    else -> "保存"
                })
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        }
    )
}

/**
 * 同步确认页（首次配对必须在手机上确认）：明示将同步的数量与目标，
 * 确认后才加密推送；挂载密码只在加密载荷内传输。
 */
@Composable
fun SyncConfirmDialog(
    glass: GlassState,
    target: BuluskySyncTarget,
    counts: BuluskySyncClient.SyncCounts,
    busy: Boolean,
    resultText: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        containerColor = if (glass.dark) Color(0xFF1C2331) else Color.White,
        titleContentColor = glass.textPrimary,
        textContentColor = glass.textPrimary,
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("同步到这台设备？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "目标：${target.deviceName.ifBlank { "Bulusky 设备" }}（${target.baseUrl}）",
                    color = glass.textPrimary, fontSize = 14.sp
                )
                Text("将同步以下内容（加密传输）：", color = glass.textSecondary, fontSize = 13.sp)
                Text("· 直播源订阅 ${counts.subscriptions} 个", color = glass.textPrimary, fontSize = 14.sp)
                Text("· 影视挂载 ${counts.mounts} 个（含账号密码，加密传输）", color = glass.textPrimary, fontSize = 14.sp)
                Text("· 观看记录 ${counts.history} 条", color = glass.textPrimary, fontSize = 14.sp)
                Text("· 收藏 ${counts.favorites} 个", color = glass.textPrimary, fontSize = 14.sp)
                Text("· 设置 ${counts.settings} 项（自动更新/合并/解码/玻璃/EPG 等）", color = glass.textPrimary, fontSize = 14.sp)
                Spacer(Modifier.height(2.dp))
                Text(
                    "首次配对需在此确认；确认后该设备记为可信设备，后续可在设置中一键再次同步。",
                    color = glass.textSecondary, fontSize = 12.sp
                )
                resultText?.let { Text(it, color = glass.accent, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, enabled = !busy) {
                Text(if (busy) "同步中…" else "确认同步")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        }
    )
}

/**
 * 跨屏输入（手机发送端）：扫 TV 内置键盘的一次性二维码后在此填写，
 * 提交到 TV /input/submit，令牌一次性消费；内容不在本机落盘。
 * 密码字段由 TV 端确认，手机端提供掩码显示切换。
 */
@Composable
fun CrossScreenInputDialog(
    glass: GlassState,
    target: MountImportParser.CrossScreenTarget,
    onDismiss: () -> Unit,
    onNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var text by remember(target) { mutableStateOf("") }
    var masked by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        containerColor = if (glass.dark) Color(0xFF1C2331) else Color.White,
        titleContentColor = glass.textPrimary,
        textContentColor = glass.textPrimary,
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("跨屏输入") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "在手机上填写，发送后电视自动填入当前输入框。链接一次性有效，过期请在电视上重新生成。",
                    color = glass.textSecondary, fontSize = 13.sp
                )
                OutlinedTextField(
                    text, { text = it },
                    label = { Text("输入内容") },
                    singleLine = false,
                    visualTransformation = if (masked) PasswordVisualTransformation()
                    else androidx.compose.ui.text.input.VisualTransformation.None,
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(onClick = { masked = !masked }) {
                    Text(if (masked) "显示内容" else "掩码显示（密码用）", color = glass.accent)
                }
                errorText?.let { Text(it, color = Color(0xFFF28B82), fontSize = 13.sp) }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                onClick = {
                    busy = true
                    errorText = null
                    scope.launch {
                        val (ok, message) = MountImportParser.submitCrossScreen(target, text)
                        busy = false
                        if (ok) {
                            onNotice(message)
                            onDismiss()
                        } else {
                            errorText = message
                        }
                    }
                }
            ) { Text(if (busy) "发送中…" else "发送到电视") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        }
    )
}
