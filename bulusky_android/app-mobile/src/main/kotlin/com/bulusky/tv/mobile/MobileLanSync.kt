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
 *
 * 安全边界（诚实说明）：配对码不再进二维码/URL query（二维码只含地址，配对码
 * 在手机屏幕单独显示、手输或经 X-Bulusky-Code 请求头传递），但本服务仍是明文
 * HTTP：配对码与订阅列表可被局域网嗅探，配对码验证成功即轮换、失败有锁定。
 * 全量同步（含挂载密码）走 BuluskySyncClient 的 v2 加密协议，不走本服务。
 * 只应在可信家庭局域网临时开启，用完关闭，不要端口转发到公网。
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

    // 二维码只含地址，配对码单独在屏幕显示手输，永不进 URL。
    fun qrPayload(): String = accessUrl()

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
            s.soTimeout = 10_000
            val input = java.io.BufferedInputStream(s.getInputStream())
            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0).orEmpty()
            val rawPath = parts.getOrNull(1) ?: "/"
            val path = rawPath.substringBefore("?")
            // URL query 中的 code 一律忽略，配对码只认请求头/表单字段。
            var contentLength = 0
            var codeHeader = ""
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx <= 0) continue
                val name = line.substring(0, idx).trim().lowercase()
                val value = line.substring(idx + 1).trim()
                when (name) {
                    "content-length" -> contentLength = value.toIntOrNull()?.coerceAtLeast(0) ?: 0
                    "x-bulusky-code" -> codeHeader = value
                }
            }
            // 按字节精确读取请求体（Content-Length 是字节数，含中文不再卡死）。
            val body = if (contentLength > 0) {
                if (contentLength > 200_000) {
                    respond(s.getOutputStream(), "413 Payload Too Large", "application/json", "{\"ok\":false}")
                    return
                }
                val bytes = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val r = input.read(bytes, read, contentLength - read)
                    if (r <= 0) break
                    read += r
                }
                String(bytes, 0, read, Charsets.UTF_8)
            } else ""

            when {
                method == "GET" && path == "/" ->
                    respond(s.getOutputStream(), "200 OK", "text/html; charset=utf-8", pageHtml())
                method == "POST" && path == "/push" -> {
                    val form = parseForm(body)
                    if (!verify(form["code"].orEmpty())) {
                        respond(s.getOutputStream(), "403 Forbidden", "application/json", "{\"ok\":false}")
                        return
                    }
                    val url = form["url"].orEmpty().trim()
                    val name = form["name"].orEmpty().trim().ifBlank { "局域网推送源" }
                    if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                        onSubscriptionPushed(name, url)
                        respond(s.getOutputStream(), "200 OK", "application/json", "{\"ok\":true}")
                    } else {
                        respond(s.getOutputStream(), "400 Bad Request", "application/json", "{\"ok\":false}")
                    }
                }
                method == "GET" && path == "/export" -> {
                    if (!verify(codeHeader)) {
                        respond(s.getOutputStream(), "403 Forbidden", "application/json", "{\"ok\":false}")
                        return
                    }
                    val arr = JSONArray()
                    exportSubscriptions().forEach { sub ->
                        arr.put(JSONObject().put("name", sub.name).put("url", sub.url).put("enabled", sub.enabled))
                    }
                    respond(s.getOutputStream(), "200 OK", "application/json", JSONObject().put("subscriptions", arr).toString())
                }
                else -> respond(s.getOutputStream(), "404 Not Found", "application/json", "{\"ok\":false}")
            }
        }
    }

    private fun readAsciiLine(input: java.io.BufferedInputStream): String? {
        val buffer = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buffer.size() == 0) null
                else String(buffer.toByteArray(), Charsets.UTF_8).trimEnd('\r')
            }
            if (b == '\n'.code) break
            buffer.write(b)
            if (buffer.size() > 16 * 1024) break
        }
        return String(buffer.toByteArray(), Charsets.UTF_8).trimEnd('\r')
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

    private fun pageHtml(): String {
        return """<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Bulusky 局域网同步</title>
<style>body{font-family:system-ui,sans-serif;background:#0b0e14;color:#f2f5fa;padding:20px;max-width:520px;margin:auto}
input{width:100%;box-sizing:border-box;padding:12px;border-radius:10px;border:1px solid #334155;background:#141923;color:#fff;margin:8px 0}
button{width:100%;padding:13px;border:none;border-radius:10px;background:#4da3ff;color:#fff;font-weight:600;margin-top:8px}</style></head>
<body><h2>Bulusky 局域网同步</h2><p>输入手机上显示的配对码，把订阅推送到手机。</p>
<input id="c" placeholder="6 位配对码" inputmode="numeric">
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
        val conn = (URL("$root/export").openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000
            readTimeout = 8000
            // 配对码走请求头，不进 URL query。
            setRequestProperty("X-Bulusky-Code", code.trim())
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
