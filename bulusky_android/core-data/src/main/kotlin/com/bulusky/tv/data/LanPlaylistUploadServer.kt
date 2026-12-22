package com.bulusky.tv.data

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Item 2: Lightweight embedded LAN HTTP server for TV QR-code subscription upload.
 * Zero external dependencies, zero cloud relay.
 */
class LanPlaylistUploadServer(
    private val port: Int = 8989,
    private val onUrlPushed: (String) -> Unit,
    private val onPlaylistTextUploaded: (fileName: String, content: String) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()

    fun getLocalAccessUrl(): String {
        val ip = detectLanIpv4() ?: "127.0.0.1"
        return "http://$ip:$port/"
    }

    fun start(): String {
        if (running.compareAndSet(false, true)) {
            serverSocket = ServerSocket(port)
            executor.execute {
                while (running.get()) {
                    val client = runCatching { serverSocket?.accept() }.getOrNull() ?: break
                    executor.execute { handleClient(client) }
                }
            }
        }
        return getLocalAccessUrl()
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0) ?: return
            val path = parts.getOrNull(1) ?: "/"

            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            val body = if (contentLength > 0) {
                val buf = CharArray(contentLength.coerceAtMost(2_000_000))
                var readTotal = 0
                while (readTotal < buf.size) {
                    val r = reader.read(buf, readTotal, buf.size - readTotal)
                    if (r <= 0) break
                    readTotal += r
                }
                String(buf, 0, readTotal)
            } else {
                ""
            }

            when {
                method == "GET" && path == "/" ->
                    writeResponse(s.getOutputStream(), "200 OK", "text/html; charset=utf-8", UPLOAD_HTML)

                method == "POST" && path == "/upload/url" -> {
                    val url = extractFormField(body, "url").trim()
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        onUrlPushed(url)
                        writeResponse(s.getOutputStream(), "200 OK", "application/json", """{"ok":true}""")
                    } else {
                        writeResponse(s.getOutputStream(), "400 Bad Request", "application/json", """{"ok":false,"error":"invalid url"}""")
                    }
                }

                method == "POST" && path == "/upload/text" -> {
                    val name = extractFormField(body, "name").ifBlank { "lan_upload.m3u" }
                    val content = extractFormField(body, "content")
                    if (content.isNotBlank()) {
                        onPlaylistTextUploaded(name, content)
                        writeResponse(s.getOutputStream(), "200 OK", "application/json", """{"ok":true}""")
                    } else {
                        writeResponse(s.getOutputStream(), "400 Bad Request", "application/json", """{"ok":false,"error":"empty content"}""")
                    }
                }

                else ->
                    writeResponse(s.getOutputStream(), "404 Not Found", "application/json", """{"ok":false,"error":"not found"}""")
            }
        }
    }

    private fun extractFormField(body: String, field: String): String {
        for (pair in body.split("&")) {
            val k = pair.substringBefore("=")
            if (k == field) {
                return URLDecoder.decode(pair.substringAfter("=", ""), "UTF-8")
            }
        }
        return ""
    }

    private fun writeResponse(out: OutputStream, status: String, contentType: String, payload: String) {
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $status\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun detectLanIpv4(): String? {
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        }.getOrNull()
    }

    private companion object {
        const val UPLOAD_HTML = """<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>bulusky TV 局域网推送</title>
<style>body{font-family:system-ui,sans-serif;background:#0f172a;color:#e2e8f0;padding:20px;max-width:520px;margin:auto}
h2{margin-top:0}textarea,input{width:100%;box-sizing:border-box;padding:10px;border-radius:8px;border:1px solid #334155;background:#1e293b;color:#fff;margin:8px 0}
button{width:100%;padding:12px;border:none;border-radius:8px;background:#2563eb;color:#fff;font-weight:600;margin-top:6px}</style></head>
<body><h2>bulusky TV 局域网推送订阅</h2>
<label>推送订阅链接 (M3U / TXT / JSON)</label>
<input id="u" placeholder="https://example.com/playlist.m3u">
<button onclick="sendUrl()">推送链接到电视</button><hr style="border-color:#334155;margin:20px 0">
<label>或直接粘贴 M3U / TXT / JSON 内容</label>
<textarea id="t" rows="6" placeholder="#EXTM3U..."></textarea>
<button onclick="sendText()">上传内容到电视</button><p id="m"></p>
<script>
async function sendUrl(){const r=await fetch('/upload/url',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'url='+encodeURIComponent(u.value)});m.textContent=r.ok?'已推送到电视':'链接无效';}
async function sendText(){const r=await fetch('/upload/text',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'name=lan.m3u&content='+encodeURIComponent(t.value)});m.textContent=r.ok?'已上传到电视':'内容为空';}
</script></body></html>"""
    }
}
