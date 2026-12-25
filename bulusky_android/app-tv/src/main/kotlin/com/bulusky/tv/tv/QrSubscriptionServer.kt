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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * 轻量级局域网 HTTP 接收服务（零第三方依赖），用于手机扫码/浏览器向 Android TV 推送 M3U / Xtream 订阅链接。
 */
class QrSubscriptionServer(
    private val port: Int = 8899,
    private val onSubscriptionReceived: (name: String, url: String) -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private val clientExecutor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "BuluskyQrClient").apply { isDaemon = true }
    }

    fun start(): String? {
        if (running.get() && serverSocket?.isClosed == false) {
            return currentUrl()
        }
        return runCatching {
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
                        clientExecutor.execute {
                            handleClient(client)
                        }
                    } catch (_: Exception) {
                        if (!running.get() || socket.isClosed) break
                    }
                }
            }
            currentUrl()
        }.getOrNull()
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        clientExecutor.shutdownNow()
    }

    fun currentUrl(): String {
        val ip = getLocalIpAddress() ?: "127.0.0.1"
        return "http://$ip:$port"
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
                val html = if (url.isNotEmpty()) {
                    onSubscriptionReceived(name, url)
                    successHtml(name, url)
                } else {
                    indexHtml("订阅链接不能为空，请重新输入")
                }
                sendRawResponse(socket, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                return
            }

            val html = indexHtml(null)
            sendRawResponse(socket, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
        }
    }

    private fun parseFormUrlEncoded(body: String): Map<String, String> {
        if (body.isBlank()) return emptyMap()
        val map = mutableMapOf<String, String>()
        body.split("&").forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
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
            append("Cache-Control: no-store, no-cache, must-revalidate\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        out.write(headers.toByteArray(Charsets.ISO_8859_1))
        if (body.isNotEmpty()) {
            out.write(body)
        }
        out.flush()
    }

    private fun getLocalIpAddress(): String? {
        return runCatching {
            val candidates = mutableListOf<String>()
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val ip = addr.hostAddress ?: continue
                        if (!ip.startsWith("169.254.") && !ip.startsWith("127.")) {
                            candidates.add(ip)
                        }
                    }
                }
            }
            candidates.firstOrNull { it.startsWith("192.168.") }
                ?: candidates.firstOrNull { it.startsWith("10.") }
                ?: candidates.firstOrNull { isPrivate172(it) }
                ?: candidates.firstOrNull()
        }.getOrNull()
    }

    private fun isPrivate172(ip: String): Boolean {
        val parts = ip.split(".")
        if (parts.size != 4 || parts[0] != "172") return false
        val second = parts[1].toIntOrNull() ?: return false
        return second in 16..31
    }

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun indexHtml(error: String?): String {
        val errBlock = if (error != null) {
            "<p style='color:#f87171;font-size:14px;margin:10px 0 0;'>${escapeHtml(error)}</p>"
        } else {
            ""
        }
        return """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Bulusky TV 扫码推送订阅</title>
<style>
  body { background:#0f172a; color:#f8fafc; font-family:-apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif; padding:24px; margin:0; }
  .card { background:#1e293b; border-radius:14px; padding:20px; max-width:460px; margin:0 auto; box-shadow:0 12px 30px rgba(0,0,0,.35); }
  h2 { margin-top:0; font-size:20px; color:#38bdf8; }
  label { display:block; margin-top:14px; font-size:14px; color:#cbd5e1; }
  input, textarea { width:100%; box-sizing:border-box; margin-top:6px; padding:12px; border-radius:8px; border:1px solid #334155; background:#0f172a; color:#fff; font-size:15px; }
  button { width:100%; margin-top:20px; padding:14px; border:none; border-radius:10px; background:#0ea5e9; color:#fff; font-size:16px; font-weight:600; cursor:pointer; }
</style>
</head>
<body>
  <div class="card">
    <h2>Bulusky TV 推送订阅</h2>
    $errBlock
    <form method="POST" action="/submit">
      <label>订阅名称（可选）</label>
      <input name="name" placeholder="例如：家庭直播源" />
      <label>M3U / Xtream / WebDAV 链接</label>
      <textarea name="url" rows="4" placeholder="粘贴 http:// 或 https:// 订阅地址" required></textarea>
      <button type="submit">推送到电视</button>
    </form>
  </div>
</body>
</html>"""
    }

    private fun successHtml(name: String, url: String): String = """<!DOCTYPE html>
<html lang="zh-CN">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>推送成功</title></head>
<body style="background:#0f172a;color:#f8fafc;font-family:-apple-system,BlinkMacSystemFont,'PingFang SC',sans-serif;padding:40px;text-align:center;">
  <h2 style="color:#4ade80;">已推送到 Bulusky TV</h2>
  <p style="color:#cbd5e1;word-break:break-all;">名称：${escapeHtml(name)}<br/>地址：${escapeHtml(url)}</p>
  <a href="/" style="color:#38bdf8;display:inline-block;margin-top:20px;">继续推送其他订阅</a>
</body>
</html>"""
}
