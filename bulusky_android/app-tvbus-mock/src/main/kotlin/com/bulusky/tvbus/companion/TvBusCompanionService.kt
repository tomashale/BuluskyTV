package com.bulusky.tvbus.companion

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * TVBUS 阶段 0 模拟组件服务：与未来真实 Companion 同 IPC 合同。
 * 只接受 Bulusky 主程序包调用；不联网、不 P2P、无第三方 .so。
 * Start 后在 127.0.0.1 随机端口回送本地生成的测试 MPEG-TS
 * （空包流，明确标注测试流），请求须带一次性 sessionToken。
 * tvbusUrl 含 "mock-fail" 时模拟连接失败，供熔断验收。
 */
class TvBusCompanionService : Service() {
    private var server: ServerSocket? = null
    private var sessionToken: String? = null
    @Volatile private var running = false

    private val messenger = Messenger(Handler(Looper.getMainLooper()) { msg ->
        // 只接受主程序调用（Binder 调用方 UID 对应包名校验）。
        // 双向签名指纹（组件侧）：调用方包名确切且签名证书 SHA-256
        // 与本组件一致（同签名发布）才接受；异签名一律拒绝。
        val callerOk = runCatching {
            val pkgs = packageManager.getPackagesForUid(android.os.Binder.getCallingUid())
            pkgs?.contains("com.bulusky.tv.tv") == true &&
                signerDigest("com.bulusky.tv.tv") != null &&
                signerDigest("com.bulusky.tv.tv") == signerDigest(packageName)
        }.getOrDefault(false)
        if (!callerOk) return@Handler true
        val data = msg.data ?: Bundle.EMPTY
        when (msg.what) {
            1 -> reply(msg, Bundle().apply {
                putString("componentVersion", "0.1.0-mock")
                putInt("protocolVersion", 1)
                putInt("capabilities", 0)
            })
            2 -> {
                val token = data.getString("sessionToken").orEmpty()
                val url = data.getString("tvbusUrl").orEmpty()
                if (token.isEmpty() || url.contains("mock-fail")) {
                    reply(msg, Bundle().apply { putInt("errorCode", 1001) })
                } else {
                    sessionToken = token
                    val port = startLoopback(token)
                    reply(msg, Bundle().apply {
                        putInt("errorCode", if (port > 0) 0 else 1002)
                        if (port > 0) putString("loopbackUrl",
                            "http://127.0.0.1:$port/test.ts?token=$token")
                    })
                }
            }
            3 -> {
                if (data.getString("sessionToken") == sessionToken) stopLoopback()
            }
            4 -> reply(msg, Bundle().apply {
                putString("state", if (running) "PLAYING" else "ENABLED_IDLE")
                putInt("downKbps", if (running) 0 else -1)
                putInt("upKbps", 0)
                putInt("bufferedMs", 0)
                putInt("errorCode", 0)
            })
        }
        true
    })

    private fun reply(msg: Message, data: Bundle) {
        runCatching {
            msg.replyTo?.send(Message.obtain(null, msg.what).apply { this.data = data })
        }
    }

    private fun startLoopback(token: String): Int {
        stopLoopback()
        val socket = runCatching {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        }.getOrNull() ?: return -1
        server = socket; running = true
        thread(isDaemon = true) {
            while (running) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        val request = client.getInputStream().bufferedReader().readLine().orEmpty()
                        val out = client.getOutputStream()
                        if (!request.contains("token=$token")) {
                            out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n"
                                .toByteArray())
                        } else {
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\n" +
                                "X-Bulusky-Mock: test-stream\r\n\r\n").toByteArray())
                            // 可解码测试流（H.264+AAC，2 秒循环），非真实节目。
                            // 按约 160kbps 节奏发送，模拟直播码率。
                            val stream = MockTestStream.bytes
                            var offset = 0
                            while (running) {
                                val chunk = minOf(7520, stream.size - offset)
                                out.write(stream, offset, chunk); out.flush()
                                offset += chunk
                                if (offset >= stream.size) offset = 0
                                Thread.sleep(375)
                            }
                        }
                        out.flush()
                    }
                    runCatching { client.close() }
                }
            }
        }
        return socket.localPort
    }

    private fun stopLoopback() {
        running = false; sessionToken = null
        runCatching { server?.close() }; server = null
    }

    private fun signerDigest(pkg: String): String? = runCatching {
        val pm = packageManager
        val certs: List<ByteArray> = if (android.os.Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(pkg, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners?.map { it.toByteArray() } ?: emptyList()
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, android.content.pm.PackageManager.GET_SIGNATURES)
                .signatures?.map { it.toByteArray() } ?: emptyList()
        }
        certs.firstOrNull()?.let {
            java.security.MessageDigest.getInstance("SHA-256").digest(it)
                .joinToString("") { b -> "%02x".format(b) }
        }
    }.getOrNull()

    override fun onBind(intent: Intent?): IBinder = messenger.binder
    override fun onDestroy() { stopLoopback(); super.onDestroy() }
}
