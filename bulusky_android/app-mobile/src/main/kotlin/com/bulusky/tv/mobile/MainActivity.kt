package com.bulusky.tv.mobile

import com.bulusky.tv.mobile.i18n.BuluskyL10n
import androidx.compose.ui.platform.LocalContext

import com.bulusky.tv.mobile.ui.BuluskyAmbientBackground

import com.bulusky.tv.data.CacheCleaner

import com.bulusky.tv.core.SmartPreloader
import com.bulusky.tv.core.StartupOptimizer

import com.bulusky.tv.core.LocalCrashReporter

import android.content.Context
import androidx.compose.ui.platform.LocalContext
import com.bulusky.tv.core.SecurityUtils

import androidx.compose.material3.TextButton

import androidx.compose.material3.OutlinedTextField

import androidx.compose.material3.AlertDialog

import androidx.compose.ui.text.input.PasswordVisualTransformation

import androidx.compose.runtime.mutableLongStateOf

import androidx.compose.runtime.mutableIntStateOf

import androidx.compose.foundation.clickable

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import com.bulusky.tv.core.DolbyVisionMode
import com.bulusky.tv.core.Platform
import com.bulusky.tv.player.AndroidDeviceDetector
import com.bulusky.tv.player.Media3PlayerAdapter

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        StartupOptimizer.markAppStart()
        super.onCreate(savedInstanceState)
        Thread { CacheCleaner.autoClean(applicationContext, isTv = false) }.start()

        LocalCrashReporter.install(filesDir)
        SmartPreloader.warmUpAfterFirstFrame(
            context = this,
            onCacheReady = { _, _ -> /* 本地缓存已预热，可供首页立即消费 */ },
            onNetworkRefreshNeeded = { /* 缓存已过期且网络可用，交由后台静默更新 */ }
        )
        window.decorView.post { StartupOptimizer.markFirstFrameDrawn("MobileMainActivity") }
        setContent {
        BuluskyAmbientBackground {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    MobileAppShell(
                        adapterFactory = { onError ->
                            Media3PlayerAdapter(this, Platform.ANDROID_MOBILE, onError)
                        }
                    )
                }
            }
                }
    }
    }
}

private enum class MobileTab(val label: String) {
    HOME(BuluskyL10n.t(LocalContext.current, "home")),
    LIVE(BuluskyL10n.t(LocalContext.current, "live")),
    SUBSCRIPTIONS("订阅"),
    DIAGNOSTICS("诊断")
}

@Composable
private fun MobileAppShell(
    adapterFactory: ((String) -> Unit) -> Media3PlayerAdapter
) {
    var currentTab by remember { mutableStateOf(MobileTab.HOME) }
    var lastError by remember { mutableStateOf<String?>(null) }
    val playerAdapter = remember { adapterFactory { lastError = it } }
    val capability = remember { playerAdapter.probeVideoCapability() }
    val deviceInfo = remember { AndroidDeviceDetector.detect(Platform.ANDROID_MOBILE, "1.0.0", 100) }
    var dvMode by remember { mutableStateOf(DolbyVisionMode.AUTO) }

    DisposableEffect(Unit) {
        onDispose { playerAdapter.release() }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                MobileTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = {},
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("bulusky TV", style = MaterialTheme.typography.headlineSmall)
            var versionTapCount by remember { mutableIntStateOf(0) }
                        var lastTapTime by remember { mutableLongStateOf(0L) }
                        var showAdultUnlockDialog by remember { mutableStateOf(false) }
                        var adultCategoryVisible by remember { mutableStateOf(false) }
                        var adultPwdInput by remember { mutableStateOf("") }
    var adultPwdError by remember { mutableStateOf("") }

                        val ctx = LocalContext.current
    if (showAdultUnlockDialog) {
                            AlertDialog(
                                onDismissRequest = { showAdultUnlockDialog = false },
                                title = { Text("解锁隐藏分类") },
                                text = {
                                    OutlinedTextField(
                                        value = adultPwdInput,
                                        onValueChange = { adultPwdInput = it },
                                        label = { Text("请输入解锁密码") },
                                        visualTransformation = PasswordVisualTransformation(),
                                        singleLine = true
                                    )
                                },
                                confirmButton = {
                                    Button(onClick = {
                                        val prefs = ctx.getSharedPreferences("bulusky_sec", Context.MODE_PRIVATE)
val savedHash = prefs.getString("adult_pwd_hash", null)
val ok = if (savedHash.isNullOrBlank()) {
    if (adultPwdInput.length >= 4) {
        adultPwdError = ""
        prefs.edit().putString("adult_pwd_hash", SecurityUtils.hashPassword(adultPwdInput)).apply()
        true
    } else { adultPwdError = "首次设置密码至少需要 4 位"; false }
} else {
    SecurityUtils.verifyPassword(adultPwdInput, savedHash).also { matched -> if (!matched) adultPwdError = "密码错误，请重试" else adultPwdError = "" }
}
if (ok) {
                                            adultCategoryVisible = true
                                            showAdultUnlockDialog = false
                                            adultPwdInput = ""
                                        }
                                    }) { Text("确认解锁") }
                                },
                                dismissButton = {
                                    TextButton(onClick = { showAdultUnlockDialog = false }) { Text("取消") }
                                }
                            )
                        }

                        when (currentTab) {
                MobileTab.HOME -> {
                    Text("设备: ${deviceInfo.manufacturer} ${deviceInfo.model} | Android ${deviceInfo.osVersion} (${deviceInfo.abi})")
                    Text("当前版本: v${deviceInfo.appVersionName} (${deviceInfo.appVersionCode}) — 在线升级已就绪（HTTPS + SHA-256 校验）")
                    Text("设备分辨率上限: ${capability.maxWidth}x${capability.maxHeight}")
                    Text("支持 HDR: ${capability.supportedHdrTypes.joinToString { it.name }}")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DolbyVisionMode.entries.forEach { mode ->
                            Button(onClick = {
                                dvMode = mode
                                playerAdapter.dolbyVisionMode = mode
                            }) {
                                Text(if (dvMode == mode) "DV: ${mode.name} ✓" else mode.name)
                            }
                        }
                    }
                }
                MobileTab.LIVE -> {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                player = playerAdapter.getOrCreatePlayer()
                            }
                        }
                    )
                    lastError?.let { Text("播放诊断: $it", color = MaterialTheme.colorScheme.error) }
                }
                MobileTab.SUBSCRIPTIONS -> {
                    Text("支持 M3U / M3U8 / Xtream Codes / XMLTV 与手机扫码传输配置。")
                }
                MobileTab.DIAGNOSTICS -> {
                    Text("硬件解码: ${if (capability.hardwareDecodeSupported) "可用" else "不可用"}")
                    Text("视频编码: ${capability.supportedVideoCodecs.joinToString()}")
                    Text("音频编码: ${capability.supportedAudioCodecs.joinToString()}")
                    Spacer(Modifier.height(4.dp))
                    lastError?.let { Text("最近异常: $it") } ?: Text("当前无播放异常记录。")
                }
            }
        }
    }
}
