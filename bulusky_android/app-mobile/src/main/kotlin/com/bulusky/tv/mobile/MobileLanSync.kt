package com.bulusky.tv.mobile

import android.graphics.Bitmap
import com.bulusky.tv.core.PairResult
import com.bulusky.tv.core.PairingManager
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

fun generateQrBitmap(payload: String, sizePx: Int = 512): Bitmap {
    val safe = payload.trim().ifEmpty { "http://127.0.0.1/" }
    val hints = mapOf(
        EncodeHintType.CHARACTER_SET to "UTF-8",
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to 2
    )
    val matrix = QRCodeWriter().encode(safe, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    val pixels = IntArray(matrix.width * matrix.height)
    for (y in 0 until matrix.height) {
        for (x in 0 until matrix.width) {
            pixels[y * matrix.width + x] = if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
    }
    return Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888).apply {
        setPixels(pixels, 0, matrix.width, 0, 0, matrix.width, matrix.height)
    }
}

/**
 * 局域网同步（无云端）：本机开临时服务，另一台设备扫二维码或打开地址，
 * 输入 6 位配对码后可推送订阅到本机，也可拉取本机订阅列表（不含任何账号密码）。
 */
class MobileLanSyncServer(
    private val port: Int = 8901,
    private val onSubscriptionPushed: (name: String, url: String) -> Unit,
    private val exportSubscriptions: () -> List<MobileSubscription>
) {
    private val pairingManager = PairingManager()
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()

    fun pairingCode(): Pair<String, Long> = pairingManager.getActiveCode()

    fun accessUrl(): String = "http://${detectLanIpv4() ?: "127.0.0.1"}:$port/"

    fun qrPayload(): String = accessUrl() + "?code=" + pairingCode().first

    fun start(): String? {
        if (!running.compareAndSet(false, true)) return accessUrl()
        return try {
            serverSocket = ServerSocket(port)
            executor.execute {
                while (running.get()) {
                    val client = runCatching { serverSocket?.accept() }.getOrNull() ?: break
                    executor.execute { runCatching { handleClient(client) } }
                }
            }
            accessUrl()
        } catch (_: Exception) {
            running.set(false)
            null
        }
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
            val method = parts.getOrNull(0).orEmpty()
            val rawPath = parts.getOrNull(1) ?: "/"
            val path = rawPath.substringBefore("?")
            val query = parseForm(rawPath.substringAfter("?", ""))
            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }
            val body = if (contentLength > 0) {
                val buf = CharArray(contentLength.coerceAtMost(200_000))
                var read = 0
                while (read < buf.size) {
                    val r = reader.read(buf, read, buf.size - read)
                    if (r <= 0) break
                    read += r
                }
                String(buf, 0, read)
            } else ""

            when {
                method == "GET" && path == "/" ->
                    respond(s.getOutputStream(), "200 OK", "text/html; charset=utf-8", pageHtml(query["code"].orEmpty()))
                method == "POST" && path == "/push" -> {
                    val form = parseForm(body)
                    if (!verify(form["code"].orEmpty())) {
                        respond(s.getOutputStream(), "403 Forbidden", "application/json", """{"ok":false}""")
                        return
                    }
                    val url = form["url"].orEmpty().trim()
                    val name = form["name"].orEmpty().trim().ifBlank { "局域网推送源" }
                    if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                        onSubscriptionPushed(name, url)
                        respond(s.getOutputStream(), "200 OK", "application/json", """{"ok":true}""")
                    } else {
                        respond(s.getOutputStream(), "400 Bad Request", "application/json", """{"ok":false}""")
                    }
                }
                method == "GET" && path == "/export" -> {
                    if (!verify(query["code"].orEmpty())) {
                        respond(s.getOutputStream(), "403 Forbidden", "application/json", """{"ok":false}""")
                        return
                    }
                    val arr = JSONArray()
                    exportSubscriptions().forEach { sub ->
                        arr.put(JSONObject().put("name", sub.name).put("url", sub.url).put("enabled", sub.enabled))
                    }
                    respond(s.getOutputStream(), "200 OK", "application/json", JSONObject().put("subscriptions", arr).toString())
                }
                else -> respond(s.getOutputStream(), "404 Not Found", "application/json", """{"ok":false}""")
            }
        }
    }

    private fun verify(code: String): Boolean = pairingManager.verifyAndPair(code) is PairResult.Success

    private fun parseForm(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return raw.split("&").mapNotNull { pair ->
            val k = pair.substringBefore("=", "")
            if (k.isBlank()) null
            else k to runCatching { URLDecoder.decode(pair.substringAfter("=", ""), "UTF-8") }.getOrDefault("")
        }.toMap()
    }

    private fun respond(out: OutputStream, status: String, contentType: String, payload: String) {
        val bytes = payload.toByteArray(Charsets.UTF_8)
        out.write("HTTP/1.1 $status\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun pageHtml(prefillCode: String): String {
        val code = prefillCode.filter { it.isDigit() }.take(6)
        return """<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Bulusky 局域网同步</title>
<style>body{font-family:system-ui,sans-serif;background:#0b0e14;color:#f2f5fa;padding:20px;max-width:520px;margin:auto}
input{width:100%;box-sizing:border-box;padding:12px;border-radius:10px;border:1px solid #334155;background:#141923;color:#fff;margin:8px 0}
button{width:100%;padding:13px;border:none;border-radius:10px;background:#4da3ff;color:#fff;font-weight:600;margin-top:8px}</style></head>
<body><h2>Bulusky 局域网同步</h2><p>输入手机上显示的配对码，把订阅推送到手机。</p>
<input id="c" placeholder="6 位配对码" value="$code" inputmode="numeric">
<input id="n" placeholder="订阅名称（可不填）">
<input id="u" placeholder="订阅地址（M3U / TXT / JSON / Xtream）">
<button onclick="push()">推送到手机</button><p id="m"></p>
<script>async function push(){const b=new URLSearchParams({code:c.value,name:n.value,url:u.value});
const r=await fetch('/push',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:b});
m.textContent=r.ok?'已推送':'推送失败，请核对配对码与地址';}</script></body></html>"""
    }

    private fun detectLanIpv4(): String? = runCatching {
        val ifaces = NetworkInterface.getNetworkInterfaces()
        while (ifaces.hasMoreElements()) {
            val iface = ifaces.nextElement()
            if (!iface.isUp || iface.isLoopback) continue
            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress) return addr.hostAddress
            }
        }
        null
    }.getOrNull()
}

/** 从另一台 Bulusky 设备拉取订阅 / 向它推送一条订阅（局域网直连）。 */
object MobileLanSyncClient {
    fun pullSubscriptions(baseUrl: String, code: String): List<Pair<String, String>> {
        val root = baseUrl.trim().trimEnd('/')
        val conn = (URL("$root/export?code=${URLEncoder.encode(code.trim(), "UTF-8")}").openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000
            readTimeout = 8000
        }
        try {
            if (conn.responseCode !in 200..299) throw IllegalStateException("配对失败")
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = JSONObject(body).optJSONArray("subscriptions") ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val url = o.optString("url")
                if (url.isBlank()) null else o.optString("name", "同步订阅") to url
            }
        } finally {
            conn.disconnect()
        }
    }

    fun pushSubscription(baseUrl: String, code: String, name: String, url: String): Boolean {
        val root = baseUrl.trim().trimEnd('/')
        val conn = (URL("$root/push").openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000
            readTimeout = 8000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        try {
            val body = "code=${URLEncoder.encode(code.trim(), "UTF-8")}" +
                "&name=${URLEncoder.encode(name, "UTF-8")}" +
                "&url=${URLEncoder.encode(url, "UTF-8")}"
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            return conn.responseCode in 200..299
        } finally {
            conn.disconnect()
        }
    }
}
