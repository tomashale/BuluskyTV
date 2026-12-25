package com.bulusky.tv.tv

import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class QrSubscriptionServer(
    private val port: Int = 8899,
    private val onSubscriptionReceived: (name: String, url: String, replaceAll: Boolean) -> Unit
) {
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var clientExecutor: ExecutorService? = null
    private val running = AtomicBoolean(false)

    @Synchronized
    fun start(): String? {
        if (running.get() && serverSocket?.isClosed == false) {
            return currentUrl()
        }
        return runCatching {
            val exec = Executors.newCachedThreadPool { runnable ->
                Thread(runnable, "BuluskyQrClient").apply { isDaemon = true }
            }
            clientExecutor = exec
            val socket = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", port), 32)
            }
            serverSocket = socket
            running.set(true)
            thread(name = "BuluskyQrHttpServer", isDaemon = true) {
                while (running.get() && !socket.isClosed) {
                    try {
                        val client = socket.accept()
                        client.soTimeout = 10_000
                        val activeExec = clientExecutor
                        if (activeExec != null && !activeExec.isShutdown) {
                            activeExec.execute { handleClient(client) }
                        } else {
                            runCatching { client.close() }
                        }
                    } catch (_: Exception) {
                        if (!running.get() || socket.isClosed) break
                    }
                }
            }
            currentUrl()
        }.getOrNull()
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { clientExecutor?.shutdownNow() }
        clientExecutor = null
    }

    fun currentUrl(): String {
        val ip = getLocalIpAddress() ?: "127.0.0.1"
        return "http://$ip:$port/"
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            val input = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val requestLine = input.readLine() ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0)?.uppercase().orEmpty()
            val rawPath = parts.getOrNull(1).orEmpty().ifEmpty { "/" }
            val path = rawPath.substringBefore("?")

            var contentLength = 0
            var line: String?
            while (input.readLine().also { line = it } != null) {
                val header = line.orEmpty()
                if (header.isEmpty()) break
                if (header.lowercase().startsWith("content-length:")) {
                    contentLength = header.substringAfter(":").trim().toIntOrNull()?.coerceIn(0, 1_048_576) ?: 0
                }
            }

            if (method == "HEAD") {
                val sampleBody = indexHtml(null).toByteArray(Charsets.UTF_8)
                sendRawResponse(
                    socket = socket,
                    statusCode = 200,
                    statusText = "OK",
                    contentType = "text/html; charset=utf-8",
                    body = ByteArray(0),
                    declaredLength = sampleBody.size
                )
                return
            }

            if (method == "GET" && path == "/health") {
                val okBytes = """{"ok":true,"service":"BuluskyTV-LAN-Push","port":$port}""".toByteArray(Charsets.UTF_8)
                sendRawResponse(socket, 200, "OK", "application/json; charset=utf-8", okBytes)
                return
            }

            if (method == "POST" && path == "/submit") {
                val bodyChars = CharArray(contentLength)
                var readTotal = 0
                while (readTotal < contentLength) {
                    val r = input.read(bodyChars, readTotal, contentLength - readTotal)
                    if (r <= 0) break
                    readTotal += r
                }
                val body = String(bodyChars, 0, readTotal)
                val params = parseFormUrlEncoded(body)
                val name = params["name"].orEmpty().trim().ifEmpty { "扫码订阅" }
                val url = params["url"].orEmpty().trim()
                val replaceAll = params["replace"] == "1" || params["replace"].equals("true", ignoreCase = true)
                val html = if (url.isNotEmpty()) {
                    onSubscriptionReceived(name, url, replaceAll)
                    val actionLabel = if (replaceAll) "已替换并推送" else "推送成功"
                    indexHtml("$actionLabel：$name，电视端正在刷新频道列表")
                } else {
                    indexHtml("请输入有效的 M3U / M3U8 / 订阅链接")
                }
                sendRawResponse(socket, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                return
            }

            val html = indexHtml(null)
            sendRawResponse(socket, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
        }
    }

    private fun sendRawResponse(
        socket: Socket,
        statusCode: Int,
        statusText: String,
        contentType: String,
        body: ByteArray,
        declaredLength: Int = body.size
    ) {
        val out = BufferedOutputStream(socket.getOutputStream())
        val headers = buildString {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: $declaredLength\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.UTF_8))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    private fun parseFormUrlEncoded(raw: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        if (raw.isBlank()) return map
        raw.split("&").forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault("")
                val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault("")
                if (k.isNotEmpty()) map[k] = v
            }
        }
        return map
    }

    private fun indexHtml(notice: String?): String {
        val noticeHtml = if (!notice.isNullOrBlank()) {
            """<div class="msg">${escapeHtml(notice)}</div>"""
        } else ""
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>Bulusky TV 手机管理</title>
              <style>
                body{margin:0;padding:24px;background:#141820;color:#f1f5f9;font-family:-apple-system,BlinkMacSystemFont,sans-serif}
                .card{max-width:520px;margin:0 auto;background:#232833;border-radius:16px;padding:22px;border:1px solid rgba(255,255,255,.12)}
                h1{margin:0 0 8px;font-size:20px;color:#6ee7b7}
                p{margin:0 0 18px;font-size:14px;color:#cbd5e1}
                label{display:block;font-size:13px;margin:12px 0 6px;color:#94a3b8}
                input,textarea{width:100%;box-sizing:border-box;padding:12px;border-radius:10px;border:1px solid #3b4456;background:#151922;color:#fff;font-size:15px}
                button{margin-top:16px;width:100%;padding:13px;border:0;border-radius:999px;background:#6ee7b7;color:#0f172a;font-weight:700;font-size:16px}
                .msg{margin-bottom:14px;padding:12px;border-radius:10px;background:rgba(110,231,183,.15);border:1px solid #6ee7b7;color:#a7f3d0;font-size:14px}
              </style>
            </head>
            <body>
              <div class="card">
                <h1>Bulusky TV 手机推送订阅</h1>
                <p>输入直播源 M3U / M3U8 / Xtream 地址，提交后将立即同步到电视端。</p>
                $noticeHtml
                <form method="POST" action="/submit">
                  <label>线路名称</label>
                  <input name="name" placeholder="例如：央视频道 / 家庭直播源" />
                  <label>订阅链接（URL）</label>
                  <textarea name="url" rows="3" required placeholder="https://example.com/playlist.m3u"></textarea>
                  <label style="display:flex;align-items:center;gap:8px;margin-top:12px;color:#e2e8f0;font-size:14px"><input type="checkbox" name="replace" value="1" style="width:18px;height:18px;margin:0" />替换现有全部订阅源（不勾选则为新增）</label>
                  <button type="submit">立即推送到电视</button>
                </form>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun escapeHtml(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun getLocalIpAddress(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            var fallback: String? = null
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val n = nif.name.lowercase()
                if (n.startsWith("tun") || n.startsWith("tap") || n.startsWith("docker") || n.startsWith("dummy")) continue
                val addrs = nif.inetAddresses?.toList().orEmpty()
                for (addr in addrs) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress ?: continue
                        if (addr.isSiteLocalAddress) return@runCatching host
                        if (fallback == null) fallback = host
                    }
                }
            }
            fallback
        }.getOrNull()
    }
}
