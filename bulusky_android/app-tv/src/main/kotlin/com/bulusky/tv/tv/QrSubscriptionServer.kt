package com.bulusky.tv.tv

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * 轻量级局域网 HTTP 接收服务（零第三方依赖），用于手机扫码向 Android TV 推送 M3U / Xtream 订阅链接。
 */
class QrSubscriptionServer(
    private val port: Int = 8899,
    private val onSubscriptionReceived: (name: String, url: String) -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private val running = AtomicBoolean(false)

    fun start(): String? {
        if (running.get()) return currentUrl()
        return runCatching {
            val socket = ServerSocket(port)
            serverSocket = socket
            running.set(true)
            thread(name = "BuluskyQrHttpServer", isDaemon = true) {
                while (running.get()) {
                    try {
                        val client = socket.accept()
                        handleClient(client)
                    } catch (_: Exception) {
                        if (!running.get()) break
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
    }

    fun currentUrl(): String {
        val ip = getLocalIpAddress() ?: "127.0.0.1"
        return "http://$ip:$port"
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0) ?: "GET"
            val path = parts.getOrNull(1) ?: "/"

            var contentLength = 0
            var line: String?
            while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                if (line!!.lowercase().startsWith("content-length:")) {
                    contentLength = line!!.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            if (method == "POST" && path.startsWith("/submit")) {
                val bodyChars = CharArray(contentLength)
                var readTotal = 0
                while (readTotal < contentLength) {
                    val r = reader.read(bodyChars, readTotal, contentLength - readTotal)
                    if (r == -1) break
                    readTotal += r
                }
                val body = String(bodyChars, 0, readTotal)
                val params = parseFormUrlEncoded(body)
                val name = params["name"].orEmpty().trim().ifEmpty { "扫码订阅" }
                val url = params["url"].orEmpty().trim()
                if (url.isNotEmpty()) {
                    onSubscriptionReceived(name, url)
                    sendHtml(socket, successHtml(name, url))
                } else {
                    sendHtml(socket, indexHtml("订阅链接不能为空，请重新输入"))
                }
            } else {
                sendHtml(socket, indexHtml(null))
            }
        }
    }

    private fun parseFormUrlEncoded(body: String): Map<String, String> {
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

    private fun sendHtml(socket: Socket, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        val writer = OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8)
        writer.write("HTTP/1.1 200 OK\r\n")
        writer.write("Content-Type: text/html; charset=utf-8\r\n")
        writer.write("Content-Length: ${bytes.size}\r\n")
        writer.write("Connection: close\r\n\r\n")
        writer.flush()
        socket.getOutputStream().write(bytes)
        socket.getOutputStream().flush()
    }

    private fun getLocalIpAddress(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return@runCatching addr.hostAddress
                    }
                }
            }
            null
        }.getOrNull()
    }

    private fun indexHtml(error: String?): String {
        val errBlock = if (error != null) "<p style='color:#f87171;font-size:14px;'>$error</p>" else ""
        return """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Bulusky TV 扫码推送订阅</title>
<style>
  body { background:#0f172a; color:#f8fafc; font-family:-apple-system,sans-serif; padding:24px; margin:0; }
  .card { background:#1e293b; border-radius:14px; padding:20px; max-width:460px; margin:0 auto; }
  h2 { margin-top:0; font-size:20px; color:#38bdf8; }
  label { display:block; margin-top:14px; font-size:14px; color:#cbd5e1; }
  input, textarea { width:100%; box-sizing:border-box; margin-top:6px; padding:12px; border-radius:8px; border:1px solid #334155; background:#0f172a; color:#fff; font-size:15px; }
  button { width:100%; margin-top:20px; padding:14px; border:none; border-radius:10px; background:#0ea5e9; color:#fff; font-size:16px; font-weight:600; }
</style>
</head>
<body>
  <div class="card">
    <h2>📺 Bulusky TV 推送订阅</h2>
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
<body style="background:#0f172a;color:#f8fafc;font-family:-apple-system,sans-serif;padding:40px;text-align:center;">
  <h2 style="color:#4ade80;">✅ 已推送到 Bulusky TV</h2>
  <p style="color:#cbd5e1;word-break:break-all;">名称：$name<br/>地址：$url</p>
  <a href="/" style="color:#38bdf8;display:inline-block;margin-top:20px;">继续推送其他订阅</a>
</body>
</html>"""
}
