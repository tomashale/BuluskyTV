package com.bulusky.tv.tv

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import java.security.SecureRandom

/**
 * TVBUS 阶段 0（无 SDK 模拟）主程序侧。
 * 边界：不打包 SDK、不加载 libtvcore.so、不联网；只识别 tvbus://、
 * 检查独立 Companion 组件、取得用户风险授权、经显式绑定 IPC 控制会话。
 * IPC 字段穷举（设计稿第五节）：Probe / StartSession(sessionToken,
 * tvbusUrl, uploadLimitKbps) / StopSession(sessionToken) /
 * QueryState -> (state, downKbps, upKbps, bufferedMs, errorCode)。
 * 禁止字段：订阅、挂载凭据、影视库、历史、收藏、设备标识、
 * AI/TMDB 密钥、打赏/收款信息、任意路径/命令——本文件不构造此类字段。
 */
object TvBusContract {
    const val COMPANION_PACKAGE = "com.bulusky.tvbus.companion"
    const val COMPANION_SERVICE = "com.bulusky.tvbus.companion.TvBusCompanionService"
    const val PROTOCOL_VERSION = 1
    const val MSG_PROBE = 1
    const val MSG_START_SESSION = 2
    const val MSG_STOP_SESSION = 3
    const val MSG_QUERY_STATE = 4
    const val KEY_SESSION_TOKEN = "sessionToken"
    const val KEY_TVBUS_URL = "tvbusUrl"
    const val KEY_UPLOAD_LIMIT_KBPS = "uploadLimitKbps"
    const val KEY_COMPONENT_VERSION = "componentVersion"
    const val KEY_PROTOCOL_VERSION = "protocolVersion"
    const val KEY_CAPABILITIES = "capabilities"
    const val KEY_STATE = "state"
    const val KEY_DOWN_KBPS = "downKbps"
    const val KEY_UP_KBPS = "upKbps"
    const val KEY_BUFFERED_MS = "bufferedMs"
    const val KEY_ERROR_CODE = "errorCode"
    const val KEY_LOOPBACK_URL = "loopbackUrl"
    const val MAX_RETRIES = 3
    const val RISK_TEXT =
        "开启后将使用 P2P 连接，可能向其他节点或服务器暴露您的公网 IP，" +
        "并占用上行带宽和流量；还可能连接未知节点，出现卡顿、连接异常" +
        "或其他损失。请确认您已理解并愿意自行承担相关风险，能够承受" +
        "由此带来的损失，接受后才能开启。tvbus:// 地址本身可能内嵌" +
        "账号、令牌或授权标识，该地址即敏感信息，请勿外传。"
    fun isTvBusUrl(url: String): Boolean =
        url.trim().startsWith("tvbus://", ignoreCase = true)
}

enum class TvBusState { DISABLED, ENABLED_IDLE, CONNECTING, PLAYING, STOPPING, FAILED, BLOCKED }
enum class TvBusComponent { NOT_INSTALLED, INSTALLED, VERIFY_FAILED }

data class TvBusStatus(
    val component: TvBusComponent = TvBusComponent.NOT_INSTALLED,
    val componentVersion: String = "",
    val state: TvBusState = TvBusState.DISABLED,
    val riskAccepted: Boolean = false,
    val downKbps: Int = -1,
    val upKbps: Int = -1,
    val errorText: String = ""
)

class TvBusController(private val context: Context) {
    private val prefs = context.getSharedPreferences("bulusky_tvbus", Context.MODE_PRIVATE)
    var status: TvBusStatus = TvBusStatus(riskAccepted = prefs.getBoolean("risk_accepted", false))
        private set
    private var messenger: Messenger? = null
    private var bound = false
    private var sessionToken: String? = null
    private var failures = 0
    private var onLoopback: ((String) -> Unit)? = null
    private var onStatus: ((TvBusStatus) -> Unit)? = null

    private val replyMessenger = Messenger(Handler(Looper.getMainLooper()) { msg ->
        val data = msg.data ?: Bundle.EMPTY
        when (msg.what) {
            TvBusContract.MSG_PROBE -> {
                val proto = data.getInt(TvBusContract.KEY_PROTOCOL_VERSION, -1)
                status = if (proto != TvBusContract.PROTOCOL_VERSION) {
                    status.copy(state = TvBusState.BLOCKED, errorText = "组件协议版本不兼容")
                } else status.copy(
                    component = TvBusComponent.INSTALLED,
                    componentVersion = data.getString(TvBusContract.KEY_COMPONENT_VERSION) ?: ""
                )
                emit()
            }
            TvBusContract.MSG_START_SESSION -> {
                val url = data.getString(TvBusContract.KEY_LOOPBACK_URL).orEmpty()
                val err = data.getInt(TvBusContract.KEY_ERROR_CODE, 0)
                if (err == 0 && url.startsWith("http://127.0.0.1:")) {
                    failures = 0
                    status = status.copy(state = TvBusState.PLAYING, errorText = "")
                    emit(); onLoopback?.invoke(url)
                } else onSessionFailure("组件连接失败（$err），请换线重试")
            }
            TvBusContract.MSG_QUERY_STATE -> {
                status = status.copy(
                    downKbps = data.getInt(TvBusContract.KEY_DOWN_KBPS, -1),
                    upKbps = data.getInt(TvBusContract.KEY_UP_KBPS, -1)
                ); emit()
            }
        }
        true
    })

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            // 双向签名指纹（主程序侧）：确切包名+组件名，且组件签名
            // 证书 SHA-256 与主程序一致（同签名发布）才接受。
            if (name?.packageName != TvBusContract.COMPANION_PACKAGE ||
                name.className != TvBusContract.COMPANION_SERVICE ||
                !companionSignerMatches()) {
                status = status.copy(component = TvBusComponent.VERIFY_FAILED,
                    state = TvBusState.BLOCKED, errorText = "组件校验失败")
                emit(); unbind(); return
            }
            messenger = Messenger(service); bound = true
            send(TvBusContract.MSG_PROBE, Bundle())
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            messenger = null; bound = false
            if (status.state == TvBusState.PLAYING || status.state == TvBusState.CONNECTING) {
                onSessionFailure("组件已断开，请换线重试")
            }
        }
    }

    fun setListener(listener: (TvBusStatus) -> Unit) { onStatus = listener; emit() }
    private fun emit() { onStatus?.invoke(status) }

    /** 探针：只查包与显式服务组件存在性，不启动、不联网。 */
    fun probe() {
        val pm = context.packageManager
        val installed = runCatching {
            pm.getPackageInfo(TvBusContract.COMPANION_PACKAGE, 0)
        }.getOrNull()
        if (installed == null) {
            status = status.copy(component = TvBusComponent.NOT_INSTALLED,
                componentVersion = "",
                state = if (status.riskAccepted) TvBusState.ENABLED_IDLE else TvBusState.DISABLED)
            emit(); return
        }
        val service = runCatching {
            pm.getServiceInfo(
                ComponentName(TvBusContract.COMPANION_PACKAGE, TvBusContract.COMPANION_SERVICE), 0)
        }.getOrNull()
        status = if (service == null || !service.exported || !companionSignerMatches()) {
            status.copy(component = TvBusComponent.VERIFY_FAILED,
                state = TvBusState.BLOCKED, errorText = "组件校验失败")
        } else status.copy(
            component = TvBusComponent.INSTALLED,
            componentVersion = installed.versionName ?: "",
            state = when {
                status.state == TvBusState.BLOCKED -> TvBusState.BLOCKED
                status.riskAccepted -> TvBusState.ENABLED_IDLE
                else -> TvBusState.DISABLED
            })
        emit()
    }

    fun acceptRisk(accepted: Boolean) {
        prefs.edit().putBoolean("risk_accepted", accepted).apply()
        if (!accepted) stopSession()
        status = status.copy(riskAccepted = accepted,
            state = if (accepted && status.component == TvBusComponent.INSTALLED)
                TvBusState.ENABLED_IDLE else TvBusState.DISABLED)
        emit()
    }

    /** 播放 tvbus://：未授权/未装组件诚实拒绝；熔断后需手动重试。 */
    fun startSession(tvbusUrl: String, uploadLimitKbps: Int = 0,
                     onLoopbackUrl: (String) -> Unit): String? {
        if (!status.riskAccepted) return "TVBUS 未启用：请先在设置 TVBUS 页阅读并接受风险说明"
        probe()
        if (status.component == TvBusComponent.NOT_INSTALLED) return "未安装 TVBUS 组件，无法播放该线路"
        if (status.state == TvBusState.BLOCKED) return status.errorText.ifBlank { "TVBUS 组件不可用" }
        if (failures >= TvBusContract.MAX_RETRIES) return "TVBUS 连续失败已熔断，请在设置页手动重试"
        onLoopback = onLoopbackUrl
        sessionToken = ByteArray(16).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        status = status.copy(state = TvBusState.CONNECTING, errorText = ""); emit()
        val bundle = Bundle().apply {
            putString(TvBusContract.KEY_SESSION_TOKEN, sessionToken)
            putString(TvBusContract.KEY_TVBUS_URL, tvbusUrl)
            putInt(TvBusContract.KEY_UPLOAD_LIMIT_KBPS, uploadLimitKbps)
        }
        if (messenger != null) send(TvBusContract.MSG_START_SESSION, bundle)
        else bind { send(TvBusContract.MSG_START_SESSION, bundle) }
        return null
    }

    fun stopSession() {
        sessionToken?.let {
            send(TvBusContract.MSG_STOP_SESSION,
                Bundle().apply { putString(TvBusContract.KEY_SESSION_TOKEN, it) })
        }
        sessionToken = null
        if (status.state == TvBusState.PLAYING || status.state == TvBusState.CONNECTING) {
            status = status.copy(state = if (status.riskAccepted)
                TvBusState.ENABLED_IDLE else TvBusState.DISABLED, downKbps = -1, upKbps = -1)
            emit()
        }
    }

    fun queryState() = send(TvBusContract.MSG_QUERY_STATE, Bundle())
    fun manualRetry() { failures = 0; probe() }

    fun uninstallIntent(): Intent = Intent(Intent.ACTION_DELETE,
        android.net.Uri.parse("package:${TvBusContract.COMPANION_PACKAGE}"))

    private fun onSessionFailure(text: String) {
        failures++
        sessionToken = null
        status = status.copy(state = TvBusState.FAILED, errorText = text,
            downKbps = -1, upKbps = -1)
        emit()
        // FAILED 后回到 ENABLED_IDLE 供换线；熔断计数保留。
        status = status.copy(state = TvBusState.ENABLED_IDLE); emit()
    }

    private fun signerDigest(pkg: String): String? = runCatching {
        val pm = context.packageManager
        val certs: List<ByteArray> = if (android.os.Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners?.map { it.toByteArray() } ?: emptyList()
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
                .signatures?.map { it.toByteArray() } ?: emptyList()
        }
        certs.firstOrNull()?.let {
            java.security.MessageDigest.getInstance("SHA-256").digest(it)
                .joinToString("") { b -> "%02x".format(b) }
        }
    }.getOrNull()

    private fun companionSignerMatches(): Boolean {
        val own = signerDigest(context.packageName)
        val companion = signerDigest(TvBusContract.COMPANION_PACKAGE)
        return own != null && companion != null && own == companion
    }

    private var pendingAfterBind: (() -> Unit)? = null
    private fun bind(after: () -> Unit) {
        pendingAfterBind = after
        val intent = Intent().setComponent(ComponentName(
            TvBusContract.COMPANION_PACKAGE, TvBusContract.COMPANION_SERVICE))
        val ok = runCatching {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!ok) onSessionFailure("组件绑定失败，请换线重试")
    }
    private fun unbind() {
        if (bound) runCatching { context.unbindService(connection) }
        bound = false; messenger = null
    }
    private fun send(what: Int, data: Bundle) {
        val msg = Message.obtain(null, what).apply {
            this.data = data; replyTo = replyMessenger
        }
        runCatching { messenger?.send(msg) }
        if (what == TvBusContract.MSG_PROBE) pendingAfterBind?.invoke().also { pendingAfterBind = null }
    }
}
