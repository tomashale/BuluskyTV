package com.bulusky.tv.tv

import com.bulusky.tv.tv.ui.BuluskyAmbientBackground

import com.bulusky.tv.data.CacheCleaner

import com.bulusky.tv.core.SmartPreloader
import com.bulusky.tv.core.StartupOptimizer

import android.content.Context

import android.widget.Toast

import com.bulusky.tv.core.LocalCrashReporter

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import com.bulusky.tv.core.Platform
import com.bulusky.tv.player.AndroidDeviceDetector
import com.bulusky.tv.player.Media3PlayerAdapter

class TvMainActivity : ComponentActivity() {
    private var onChannelStep: ((Int) -> Unit)? = null
    private var onToggleOverlay: ((String) -> Unit)? = null

    private val remoteControlHelper = TvRemoteControlHelper()

    private val qrSubscriptionServer = QrSubscriptionServer { name, url ->
        runOnUiThread {
            getSharedPreferences("bulusky_qr_subscriptions", Context.MODE_PRIVATE)
                .edit()
                .putString("latest_name", name)
                .putString("latest_url", url)
                .putLong("latest_time", System.currentTimeMillis())
                .apply()
            Toast.makeText(this, "收到手机推送订阅：$name", Toast.LENGTH_LONG).show()
        }
    }
    private var qrServerUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        StartupOptimizer.markAppStart()
        super.onCreate(savedInstanceState)
        Thread { CacheCleaner.autoClean(applicationContext, isTv = true) }.start()

        window.decorView.postDelayed({
            Thread({
                qrServerUrl = qrSubscriptionServer.start()
            }, "BuluskyQrBoot").start()
        }, 1500L)
        LocalCrashReporter.install(filesDir)
        SmartPreloader.warmUpAfterFirstFrame(
            context = this,
            onCacheReady = { _, _ -> /* 本地缓存已预热，可供首页立即消费 */ },
            onNetworkRefreshNeeded = { /* 缓存已过期且网络可用，交由后台静默更新 */ }
        )
        window.decorView.post { StartupOptimizer.markFirstFrameDrawn("TvMainActivity") }
        setContent {
        BuluskyAmbientBackground {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    TvAppShell(
                        adapterFactory = { onError ->
                            Media3PlayerAdapter(this@TvMainActivity, Platform.ANDROID_TV, onError)
                        },
                        registerKeyCallbacks = { stepCb, overlayCb ->
                            onChannelStep = stepCb
                            onToggleOverlay = overlayCb
                        }
                    )
                }
            }
                }
    }
    }

    // D-pad remote control mapping compliant with Android TV rules.
    override fun onDestroy() {
        qrSubscriptionServer.stop()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // 对高频方向键与确认键做零阻塞快速分发，ACTION_DOWN 瞬间响应
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER -> {
                    // 交由当前焦点视图立即处理，避免额外拦截
                    return super.dispatchKeyEvent(event)
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (!remoteControlHelper.shouldExitOnBack()) {
                Toast.makeText(this, "再按一次返回键退出 Bulusky TV", Toast.LENGTH_SHORT).show()
                return true
            }
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                onChannelStep?.invoke(-1)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                onChannelStep?.invoke(1)
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                onToggleOverlay?.invoke("channels")
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                onToggleOverlay?.invoke("epg")
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                onToggleOverlay?.invoke("controls")
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }
}

@Composable
private fun TvAppShell(
    adapterFactory: ((String) -> Unit) -> Media3PlayerAdapter,
    registerKeyCallbacks: (((Int) -> Unit), ((String) -> Unit)) -> Unit
) {
    val playerAdapter = remember { adapterFactory {} }
    val capability = remember { playerAdapter.probeVideoCapability() }
    val deviceInfo = remember { AndroidDeviceDetector.detect(Platform.ANDROID_TV, "1.0.0", 100) }
    var overlay by remember { mutableStateOf("controls") }
    var channelOffset by remember { mutableStateOf(0) }

    DisposableEffect(Unit) {
        registerKeyCallbacks(
            { delta -> channelOffset += delta },
            { panel -> overlay = panel }
        )
        onDispose { playerAdapter.release() }
    }

    Row(modifier = Modifier.fillMaxSize().padding(24.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(modifier = Modifier.width(260.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("bulusky TV", style = MaterialTheme.typography.headlineSmall)
            Text("${deviceInfo.model} | Android ${deviceInfo.osVersion} | v${deviceInfo.appVersionName}")
            Text("输出上限: ${capability.maxWidth}x${capability.maxHeight}")
            Text("HDR: ${capability.supportedHdrTypes.joinToString { it.name }}")
            Text("当前面板: $overlay (索引偏移: $channelOffset)")
            Button(onClick = { overlay = "channels" }) { Text("频道列表 (左键)") }
            Button(onClick = { overlay = "epg" }) { Text("EPG 指南 (右键)") }
            Button(onClick = { overlay = "qr_pair" }) { Text("手机扫码配置") }
            Button(onClick = { overlay = "diagnostics" }) { Text("AI 诊断") }
            Button(onClick = { overlay = "ota" }) { Text("版本与在线升级") }
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = playerAdapter.getOrCreatePlayer()
                }
            }
        )
    }


}
