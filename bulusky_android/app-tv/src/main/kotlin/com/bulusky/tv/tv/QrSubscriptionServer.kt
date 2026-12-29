package com.bulusky.tv.tv

import android.content.Context
import android.util.Base64
import com.bulusky.tv.core.PairResult
import com.bulusky.tv.core.PairingManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/** 可信同步设备（对外只暴露标识与最近同步时间，不暴露令牌哈希/配对码）。 */
data class TrustedSyncDevice(
    val deviceId: String,
    val deviceName: String,
    val lastSeen: Long
)

/**
 * 局域网扫码服务：保留原订阅推送（GET / 表单、POST /submit、POST /api/pair、POST /api/push），
 * 新增手机全量同步 POST /sync。
 *
 * 二维码 URL（[currentUrl]，服务启动后取）：
 *   http://<电视局域网IP>:<port>/?token=<同步令牌>&pairing=<配对码>&pairingCode=<配对码>
 * token 与 pairing 是与本服务实例绑定的快照：配对码在 PairingManager 内每 5 分钟轮换、
 * 手动配对后也会轮换，但已展示二维码里的 pairing 在服务重启（stop 后再 start）前始终有效，
 * 避免扫码后因配对码轮换导致同步解密失败。pairing 与 pairingCode 为同一值的两个参数名，
 * 分别供手机端与电视端现有解析代码读取。
 *
 * POST /sync 协议（手机端须严格按此实现）：
 *   请求头：Authorization: Bearer <token>（也接受 X-Bulusky-Token 头、?token= 查询参数或 JSON token 字段）
 *   请求体 JSON：{"v":1,"deviceId":"...","deviceName":"...","confirm":true,"payloadEnc":"<Base64>"}
 *   payloadEnc = Base64( IV(12 字节) || AES-256-GCM 密文(含 16 字节标签) )
 *   密钥 = SHA-256( (pairingCode + token) 的 UTF-8 字节 )，字符串直接拼接、无分隔符。
 *   明文 JSON：{"subscriptions":[{"name","url","enabled"}],
 *              "mounts":[{"type","name","address","port","path","username","password","enabled"}],
 *              "history":[{"title","url","positionMs","updatedAt"}],
 *              "favorites":[{"title","url"}],"settings":{}}
 *   首次同步必须 confirm=true；成功后设备记为可信（deviceId + token 的 SHA-256 哈希 +
 *   配对码 + lastSeen 持久化，令牌本身不落盘），之后同一 deviceId 带同一 token 可
 *   confirm=false/缺省自动同步，即使电视端重启后二维码 token 已轮换。
 *   成功返回 {"ok":true,...计数}；失败返回 {"ok":false,"code":"...","error":"<中文原因>"}，
 *   错误信息不包含令牌、配对码或载荷内容。
 *
 * 回调：校验与解密全部通过后在客户端线程调用 [onSyncPayload]（调用方需自行切主线程，
 * 与原 onSubscriptionReceived 一致）。入参为明文 JSON 字段与信封字段合并后的 JSON：
 * 顶层直接含 subscriptions/mounts/history/favorites/settings 明文字段，同时含
 * v/deviceId/deviceName/confirm=true/payloadEnc 及服务端已验证的 token/pairingCode，
 * 兼容 TvMainActivity 现有 applySyncPayload 的信封解密入口；只读明文字段的调用方忽略多余字段即可。
 *
 * 可信设备持久化：构造时可传 [initialTrustedDevicesFile]，或在 Activity.onCreate 调用
 * [attachContext]（推荐，存 SharedPreferences）/ [attachTrustedDevicesFile]。
 * 两者都未接时可信记录只存内存，进程重启后需重新扫码确认——接线方不要漏掉这一步。
 *
 * 安全边界（诚实说明）：本服务是局域网明文 HTTP（电视端无可用证书做 HTTPS），
 * 同一局域网内的攻击者可截获请求；payloadEnc 本身为 AES-GCM 加密、token 有过期
 * 并轮换、首次同步必须电视端遥控确认、可信设备可在设置中撤销，但传输层元数据
 * 与 token 仍可能被局域网嗅探。只应在可信家庭局域网使用，不要端口转发到公网。
 * 二维码内容含 token 仅供手机扫码，电视屏幕上不以明文文字展示 token/pairing。
 */
/** 未可信设备同步时电视端确认请求（不含 token/pairing/载荷内容）。 */
data class SyncConfirmationRequest(
    val deviceId: String,
    val deviceName: String,
    val summary: String
)

class QrSubscriptionServer(
    private val port: Int = 8899,
    private val pairingManager: PairingManager = PairingManager(),
    // apply 回调必须等真正落盘完成才返回 true；未注册/失败返回 false，
    // 服务端据此回错误且不记可信，绝不假报同步成功。
    private val onSyncPayload: (String) -> Boolean = { false },
    initialTrustedDevicesFile: File? = null,
    // 未可信设备同步的电视端确认：阻塞等待遥控确认，超时/拒绝返回 false。
    private val onSyncConfirmationRequest: ((SyncConfirmationRequest) -> Boolean)? = null,
    private val onSubscriptionReceived: (name: String, url: String, replaceAll: Boolean) -> Unit
) {
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var clientExecutor: ExecutorService? = null
    private val running = AtomicBoolean(false)
    private var everStarted = false

    private val secureRandom = SecureRandom()

    /** 与二维码 pairing 快照绑定的同步令牌；重启或过期时轮换，旧二维码随之失效。 */
    @Volatile
    private var syncToken: String = generateHexToken()
    @Volatile
    private var syncTokenExpiresAt: Long = System.currentTimeMillis() + SYNC_TOKEN_TTL_MS
    @Volatile
    private var syncPairingCode: String = pairingManager.getActiveCode().first
    // 同步串行锁：确认弹窗与 apply 一次只处理一台设备，避免并发确认互相覆盖。
    private val syncLock = Any()

    private data class TrustedDeviceRecord(
        val deviceId: String,
        val deviceName: String,
        val tokenHash: String,
        val pairingCode: String,
        val lastSeen: Long,
        val expiresAt: Long = 0L
    )

    private val trustedLock = Any()
    private val trustedDevices = LinkedHashMap<String, TrustedDeviceRecord>()
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var trustedDevicesFile: File? = initialTrustedDevicesFile

    init {
        if (trustedDevicesFile != null) loadTrustedDevices()
    }

    fun activePairingCode(): Pair<String, Long> = pairingManager.getActiveCode()

    /**
     * 接入应用 Context 以持久化可信设备（SharedPreferences，只存 token 哈希）。
     * 在 Activity.onCreate 调用一次即可；重复调用会合并已持久化记录。
     */
    fun attachContext(context: Context) {
        appContext = context.applicationContext
        loadTrustedDevices()
    }

    /** 以文件方式持久化可信设备（与 [attachContext] 二选一，Context 优先）。 */
    fun attachTrustedDevicesFile(file: File) {
        trustedDevicesFile = file
        loadTrustedDevices()
    }

    /** 当前可信设备列表（按最近同步倒序，已过期自动剔除），供设置页展示/撤销。 */
    fun trustedSyncDevices(): List<TrustedSyncDevice> = synchronized(trustedLock) {
        val now = System.currentTimeMillis()
        val expiredIds = trustedDevices.values
            .filter { it.expiresAt in 1..now }.map { it.deviceId }
        if (expiredIds.isNotEmpty()) {
            expiredIds.forEach { trustedDevices.remove(it) }
            persistTrustedDevicesLocked()
        }
        trustedDevices.values
            .sortedByDescending { it.lastSeen }
            .map { TrustedSyncDevice(it.deviceId, it.deviceName, it.lastSeen) }
    }

    /** 撤销可信设备：之后该设备同步必须重新扫码并 confirm=true。返回是否确有该记录。 */
    fun revokeTrustedDevice(deviceId: String): Boolean = synchronized(trustedLock) {
        val removed = trustedDevices.remove(deviceId.trim()) != null
        if (removed) persistTrustedDevicesLocked()
        removed
    }

    @Synchronized
    fun start(): String? {
        if (running.get() && serverSocket?.isClosed == false) {
            return currentUrl()
        }
        return runCatching {
            // 首次启动沿用构造时的 token/pairing，使启动前取到的 currentUrl() 仍有效；
            // 重启则轮换，旧二维码随之失效（可信设备自动同步不受影响，见类注释）。
            if (everStarted) rotateSyncCredentials()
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
            everStarted = true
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

    /**
     * 二维码 URL：同时含 token 与 pairing（当前快照配对码），手机扫码后据此 POST /sync。
     * token 过期后调用本函数即轮换出新 token/配对码，旧二维码失效；
     * 调用方应周期性刷新展示的二维码（见 TvMainActivity 定时刷新）。
     * 注意：此 URL 只进二维码图案，禁止以明文文字显示在电视屏幕上。
     */
    fun currentUrl(): String {
        if (System.currentTimeMillis() >= syncTokenExpiresAt) rotateSyncCredentials()
        val ip = getLocalIpAddress() ?: "127.0.0.1"
        val token = URLEncoder.encode(syncToken, "UTF-8")
        val pairing = URLEncoder.encode(syncPairingCode, "UTF-8")
        return "http://$ip:$port/?token=$token&pairing=$pairing&pairingCode=$pairing"
    }

    /** 当前二维码 token 是否已过期（供调用方决定是否刷新二维码）。 */
    fun isSyncTokenExpired(): Boolean = System.currentTimeMillis() >= syncTokenExpiresAt

    private fun rotateSyncCredentials() {
        syncToken = generateHexToken()
        syncTokenExpiresAt = System.currentTimeMillis() + SYNC_TOKEN_TTL_MS
        syncPairingCode = pairingManager.getActiveCode().first
    }

    private fun generateHexToken(): String {
        val bytes = ByteArray(24).also { secureRandom.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            val input = BufferedInputStream(socket.getInputStream())
            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0)?.uppercase().orEmpty()
            val rawPath = parts.getOrNull(1).orEmpty().ifEmpty { "/" }
            val path = rawPath.substringBefore("?")
            val queryParams = parseFormUrlEncoded(rawPath.substringAfter("?", ""))

            var contentLength = 0
            var chunked = false
            var expectContinue = false
            var authorizationHeader: String? = null
            var tokenHeader: String? = null
            var pairingHeader: String? = null
            while (true) {
                val header = readAsciiLine(input) ?: break
                if (header.isEmpty()) break
                val idx = header.indexOf(':')
                if (idx <= 0) continue
                val name = header.substring(0, idx).trim().lowercase()
                val value = header.substring(idx + 1).trim()
                when (name) {
                    "content-length" ->
                        contentLength = value.toIntOrNull()?.coerceAtLeast(0) ?: 0
                    "transfer-encoding" ->
                        if (value.contains("chunked", ignoreCase = true)) chunked = true
                    "expect" ->
                        if (value.contains("100-continue", ignoreCase = true)) expectContinue = true
                    "authorization" -> authorizationHeader = value
                    "x-bulusky-token", "x-token" -> tokenHeader = value
                    "x-bulusky-pairing", "x-pairing-code" -> pairingHeader = value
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
                val okBytes = """{"ok":true,"service":"BuluskyTV-LAN-Push","port":$port,"authRequired":true,"sync":true,"syncPath":"/sync"}""".toByteArray(Charsets.UTF_8)
                sendRawResponse(socket, 200, "OK", "application/json; charset=utf-8", okBytes)
                return
            }

            // 请求体按字节精确读取（Content-Length 是字节数；旧实现按字符数读，
            // 含中文的表单/JSON 会一直等不到足够字符而超时）。支持 chunked。
            var body = ""
            if (method == "POST") {
                if (!chunked && contentLength > MAX_BODY_BYTES) {
                    sendJsonError(socket, 413, "Payload Too Large", "too_large", "同步数据过大，请减少历史记录后重试")
                    return
                }
                if (expectContinue) {
                    runCatching {
                        val out = socket.getOutputStream()
                        out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                }
                val bodyBytes = readBodyBytes(input, contentLength, chunked)
                if (bodyBytes == null) {
                    sendJsonError(socket, 400, "Bad Request", "bad_request", "请求内容不完整或过大，请重试")
                    return
                }
                body = String(bodyBytes, Charsets.UTF_8)
            }

            if (method == "POST" && path == "/sync") {
                handleSync(socket, body, authorizationHeader, tokenHeader, pairingHeader, queryParams)
                return
            }

            if (method == "POST" && path == "/api/pair") {
                val code = extractCode(body)
                when (val res = pairingManager.verifyAndPair(code)) {
                    is PairResult.Success -> {
                        val json = """{"ok":true,"token":"${res.token}"}""".toByteArray(Charsets.UTF_8)
                        sendRawResponse(socket, 200, "OK", "application/json; charset=utf-8", json)
                    }
                    is PairResult.InvalidCode -> {
                        val json = """{"ok":false,"error":"invalid_code","remainingAttempts":${res.remainingAttempts}}""".toByteArray(Charsets.UTF_8)
                        sendRawResponse(socket, 401, "Unauthorized", "application/json; charset=utf-8", json)
                    }
                    is PairResult.Locked -> {
                        val json = """{"ok":false,"error":"locked","retryAfterSeconds":${res.retryAfterSeconds}}""".toByteArray(Charsets.UTF_8)
                        sendRawResponse(socket, 429, "Too Many Requests", "application/json; charset=utf-8", json)
                    }
                }
                return
            }

            if (method == "POST" && path == "/api/push") {
                val token = extractToken(authorizationHeader, tokenHeader, queryParams, null)
                if (!isTokenAuthorized(token)) {
                    val json = """{"ok":false,"error":"unauthorized"}""".toByteArray(Charsets.UTF_8)
                    sendRawResponse(socket, 401, "Unauthorized", "application/json; charset=utf-8", json)
                    return
                }
                val params = parseFormUrlEncoded(body)
                val name = params["name"].orEmpty().trim().ifEmpty { "扫码订阅" }
                val url = params["url"].orEmpty().trim()
                val replaceAll = params["replace"] == "1" || params["replace"].equals("true", ignoreCase = true)
                if (url.isEmpty()) {
                    val json = """{"ok":false,"error":"empty_url"}""".toByteArray(Charsets.UTF_8)
                    sendRawResponse(socket, 400, "Bad Request", "application/json; charset=utf-8", json)
                    return
                }
                onSubscriptionReceived(name, url, replaceAll)
                val json = """{"ok":true}""".toByteArray(Charsets.UTF_8)
                sendRawResponse(socket, 200, "OK", "application/json; charset=utf-8", json)
                return
            }

            if (method == "POST" && path == "/submit") {
                val params = parseFormUrlEncoded(body)
                val formToken = params["token"].orEmpty().trim()
                val presentedToken = formToken.ifBlank {
                    extractToken(authorizationHeader, tokenHeader, queryParams, null)
                }
                var activeToken = presentedToken

                if (!isTokenAuthorized(presentedToken)) {
                    val code = params["code"].orEmpty().trim()
                    if (code.isEmpty()) {
                        val html = indexHtml("未配对：请输入电视端显示的 6 位配对码", isError = true)
                        sendRawResponse(socket, 401, "Unauthorized", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                        return
                    }
                    when (val res = pairingManager.verifyAndPair(code)) {
                        is PairResult.Success -> activeToken = res.token
                        is PairResult.InvalidCode -> {
                            val html = indexHtml("配对码错误，还剩 ${res.remainingAttempts} 次机会", isError = true)
                            sendRawResponse(socket, 401, "Unauthorized", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                            return
                        }
                        is PairResult.Locked -> {
                            val html = indexHtml("尝试次数过多，已锁定 ${res.retryAfterSeconds} 秒", isError = true)
                            sendRawResponse(socket, 429, "Too Many Requests", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                            return
                        }
                    }
                }

                val name = params["name"].orEmpty().trim().ifEmpty { "扫码订阅" }
                val url = params["url"].orEmpty().trim()
                val replaceAll = params["replace"] == "1" || params["replace"].equals("true", ignoreCase = true)
                val html = if (url.isNotEmpty()) {
                    onSubscriptionReceived(name, url, replaceAll)
                    val actionLabel = if (replaceAll) "已替换并推送" else "推送成功"
                    indexHtml("$actionLabel：$name，电视端正在刷新频道列表", token = activeToken)
                } else {
                    indexHtml("请输入有效的 M3U / M3U8 / 订阅链接", isError = true, token = activeToken)
                }
                sendRawResponse(socket, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                return
            }

            // 浏览器扫码打开根路径：URL 带有效 token 时直接进入已配对推送表单。
            val queryToken = queryParams["token"].orEmpty().trim()
            val html = if (isTokenAuthorized(queryToken)) indexHtml(null, token = queryToken) else indexHtml(null)
            sendRawResponse(socket, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
        }
    }

    /**
     * POST /sync：校验协议版本/deviceId/token/confirm，解密后回调明文（合并信封字段）。
     * 任一步失败都返回中文错误且不回调、不记录可信设备、不泄漏凭据细节。
     */
    private fun handleSync(
        socket: Socket,
        body: String,
        authorizationHeader: String?,
        tokenHeader: String?,
        pairingHeader: String?,
        queryParams: Map<String, String>
    ) {
        val root = runCatching { JSONObject(body) }.getOrNull()
        if (root == null) {
            sendJsonError(socket, 400, "Bad Request", "bad_json", "同步请求格式不正确，请在手机端重试")
            return
        }
        if (root.optInt("v", 0) != 1) {
            sendJsonError(socket, 400, "Bad Request", "bad_version", "同步协议版本不支持，请升级手机端后重试")
            return
        }
        val deviceId = root.optString("deviceId", "").trim()
        val deviceName = root.optString("deviceName", "").trim().take(128)
        val confirm = root.optBoolean("confirm", false)
        val payloadEnc = root.optString("payloadEnc", "").trim()
        if (deviceId.isEmpty() || deviceId.length > 128) {
            sendJsonError(socket, 400, "Bad Request", "bad_device", "设备标识无效，请在手机端重试")
            return
        }
        if (payloadEnc.isEmpty()) {
            sendJsonError(socket, 400, "Bad Request", "empty_payload", "同步数据为空，请在手机端重试")
            return
        }

        val token = extractToken(authorizationHeader, tokenHeader, queryParams, root)
        if (token.isEmpty()) {
            sendJsonError(socket, 401, "Unauthorized", "missing_token", "未授权：缺少同步令牌，请重新扫描电视二维码")
            return
        }
        val trustedRecord = synchronized(trustedLock) {
            val rec = trustedDevices[deviceId]
            if (rec != null && rec.expiresAt in 1..System.currentTimeMillis()) {
                // 可信 token 过期：立即失效并删除记录，须重新扫码+电视确认。
                trustedDevices.remove(deviceId)
                persistTrustedDevicesLocked()
                null
            } else rec
        }
        val tokenMatchesTrusted = trustedRecord != null &&
            constantTimeEquals(sha256Hex(token), trustedRecord.tokenHash)
        val tokenValid = isTokenAuthorized(token) || tokenMatchesTrusted
        if (!tokenValid) {
            sendJsonError(socket, 401, "Unauthorized", "invalid_token", "令牌无效或已过期，请重新扫描电视二维码")
            return
        }
        // 首次同步必须经手机确认；已可信设备带同一 token 可免 confirm 自动同步。
        if (!confirm && !tokenMatchesTrusted) {
            sendJsonError(socket, 403, "Forbidden", "confirm_required", "首次同步需要在手机上确认后重试")
            return
        }

        val pairingCandidates = listOf(
            root.optString("pairing", ""),
            root.optString("pairingCode", ""),
            root.optString("code", ""),
            pairingHeader.orEmpty(),
            queryParams["pairing"].orEmpty(),
            queryParams["pairingCode"].orEmpty(),
            if (tokenMatchesTrusted) trustedRecord?.pairingCode.orEmpty() else "",
            if (constantTimeEquals(token, syncToken)) syncPairingCode else "",
            pairingManager.getActiveCode().first
        ).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        val decrypted = decryptSyncPayload(payloadEnc, token, pairingCandidates)
        if (decrypted == null) {
            sendJsonError(socket, 400, "Bad Request", "decrypt_failed", "同步数据解密失败，请重新扫码后重试")
            return
        }
        val (plaintext, pairingUsed) = decrypted
        val payloadJson = runCatching { JSONObject(plaintext) }.getOrNull()
        if (payloadJson == null || !isValidSyncPayload(payloadJson)) {
            sendJsonError(socket, 400, "Bad Request", "bad_payload", "同步数据内容无效，请在手机端重试")
            return
        }

        // 未可信设备：必须电视端遥控确认后才 apply；可信设备（未过期、未撤销）免确认。
        // 确认与 apply 在 syncLock 内串行，apply 等真完成才回 ok 并记可信。
        synchronized(syncLock) {
            if (!tokenMatchesTrusted) {
                val confirmCallback = onSyncConfirmationRequest
                if (confirmCallback == null) {
                    sendJsonError(socket, 403, "Forbidden", "tv_confirm_unavailable", "电视端确认未就绪，请稍后重试")
                    return
                }
                val summary = "订阅 ${payloadJson.optJSONArray("subscriptions")?.length() ?: 0}、" +
                    "挂载 ${payloadJson.optJSONArray("mounts")?.length() ?: 0}、" +
                    "历史 ${payloadJson.optJSONArray("history")?.length() ?: 0}、" +
                    "收藏 ${payloadJson.optJSONArray("favorites")?.length() ?: 0}"
                val approved = runCatching {
                    confirmCallback(
                        SyncConfirmationRequest(
                            deviceId = deviceId,
                            deviceName = deviceName.ifBlank { "手机" },
                            summary = summary
                        )
                    )
                }.getOrDefault(false)
                if (!approved) {
                    sendJsonError(socket, 403, "Forbidden", "tv_rejected", "电视端已拒绝或确认超时，未同步任何数据")
                    return
                }
            }

            // 明文字段 + 信封字段合并回调（见类注释）；confirm 置 true 表示服务端已核验
            // “手机已确认且电视已确认，或可信设备自动同步”。
            val forwarded = JSONObject(plaintext)
                .put("v", 1)
                .put("deviceId", deviceId)
                .put("deviceName", deviceName)
                .put("confirm", true)
                .put("payloadEnc", payloadEnc)
                .put("token", token)
                .put("pairing", pairingUsed)
                .put("pairingCode", pairingUsed)
            val applied = runCatching { onSyncPayload(forwarded.toString()) }.getOrDefault(false)
            if (!applied) {
                // apply 未注册/失败/超时：回错误且不记可信，手机不得显示同步成功。
                sendJsonError(socket, 500, "Internal Server Error", "apply_failed", "电视端应用同步数据失败，请稍后重试")
                return
            }

            val persisted = rememberTrustedDevice(deviceId, deviceName, token, pairingUsed)
            val counts = JSONObject()
                .put("subscriptions", payloadJson.optJSONArray("subscriptions")?.length() ?: 0)
                .put("mounts", payloadJson.optJSONArray("mounts")?.length() ?: 0)
                .put("history", payloadJson.optJSONArray("history")?.length() ?: 0)
                .put("favorites", payloadJson.optJSONArray("favorites")?.length() ?: 0)
                .put("hasSettings", payloadJson.optJSONObject("settings") != null)
            val result = JSONObject()
                .put("ok", true)
                .put("message", "同步成功")
                .put("trusted", true)
                .put("trustedPersisted", persisted)
                .put("autoSync", tokenMatchesTrusted && !confirm)
                .put("counts", counts)
                .put("serverTime", System.currentTimeMillis())
            sendJson(socket, 200, "OK", result)
        }
    }

    /** 明文结构校验：已知字段若出现必须类型正确，且至少含一类可同步数据。 */
    private fun isValidSyncPayload(payload: JSONObject): Boolean {
        var hasAny = false
        for (key in listOf("subscriptions", "mounts", "history", "favorites")) {
            if (!payload.has(key) || payload.isNull(key)) continue
            if (payload.optJSONArray(key) == null) return false
            hasAny = true
        }
        if (payload.has("settings") && !payload.isNull("settings")) {
            if (payload.optJSONObject("settings") == null) return false
            hasAny = true
        }
        return hasAny
    }

    /**
     * 解密 payloadEnc：Base64(IV12 || AES-256-GCM 密文)，密钥 SHA-256(pairingCode+token)。
     * 逐个候选配对码尝试，GCM 标签校验通过才返回（明文 to 实际配对码）。
     */
    private fun decryptSyncPayload(
        payloadEnc: String,
        token: String,
        pairingCandidates: List<String>
    ): Pair<String, String>? {
        val raw = decodeBase64(payloadEnc) ?: return null
        // IV 12 + GCM 标签 16 + 至少 "{}" 明文
        if (raw.size <= 12 + 16) return null
        val iv = raw.copyOfRange(0, 12)
        val cipherBytes = raw.copyOfRange(12, raw.size)
        for (pairing in pairingCandidates) {
            val plain = runCatching {
                val keyBytes = MessageDigest.getInstance("SHA-256")
                    .digest((pairing + token).toByteArray(Charsets.UTF_8))
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(keyBytes, "AES"),
                    GCMParameterSpec(128, iv)
                )
                String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
            }.getOrNull()
            if (plain != null) return plain to pairing
        }
        return null
    }

    /** 标准 Base64，兼容 URL-safe 与缺省填充；非法输入返回 null。 */
    private fun decodeBase64(value: String): ByteArray? = runCatching {
        var normalized = value.replace("\\s".toRegex(), "")
            .replace('-', '+')
            .replace('_', '/')
        val remainder = normalized.length % 4
        if (remainder != 0) normalized += "=".repeat(4 - remainder)
        Base64.decode(normalized, Base64.DEFAULT)
    }.getOrNull()

    private fun rememberTrustedDevice(
        deviceId: String,
        deviceName: String,
        token: String,
        pairingCode: String
    ): Boolean = synchronized(trustedLock) {
        val now = System.currentTimeMillis()
        trustedDevices[deviceId] = TrustedDeviceRecord(
            deviceId = deviceId,
            deviceName = deviceName,
            tokenHash = sha256Hex(token),
            pairingCode = pairingCode,
            lastSeen = now,
            expiresAt = now + TRUSTED_TOKEN_TTL_MS
        )
        while (trustedDevices.size > MAX_TRUSTED_DEVICES) {
            val oldest = trustedDevices.values.minByOrNull { it.lastSeen } ?: break
            trustedDevices.remove(oldest.deviceId)
        }
        persistTrustedDevicesLocked()
    }

    /** 须在 trustedLock 内调用。无持久化后端（未 attachContext/文件）时返回 false。 */
    private fun persistTrustedDevicesLocked(): Boolean {
        val arr = JSONArray()
        trustedDevices.values.forEach { record ->
            arr.put(
                JSONObject()
                    .put("deviceId", record.deviceId)
                    .put("deviceName", record.deviceName)
                    .put("tokenHash", record.tokenHash)
                    // pairingCode 加密落盘（TvCrypto/KeyStore），不明文存储；
                    // 加密不可用时存空串，该设备下次需重新扫码而非明文兜底。
                    .put("pairingCodeEnc", TvCrypto.encrypt(record.pairingCode))
                    .put("lastSeen", record.lastSeen)
                    .put("expiresAt", record.expiresAt)
            )
        }
        val raw = arr.toString()
        val context = appContext
        if (context != null) {
            return runCatching {
                context.getSharedPreferences(TRUSTED_PREF_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(TRUSTED_PREF_KEY, raw)
                    .commit()
            }.getOrDefault(false)
        }
        val file = trustedDevicesFile ?: return false
        return runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(raw, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(raw, Charsets.UTF_8)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    /** 从已接入的持久化后端加载可信设备并与内存合并（lastSeen 较新者胜）。 */
    private fun loadTrustedDevices() {
        val raw = runCatching {
            val context = appContext
            when {
                context != null -> context
                    .getSharedPreferences(TRUSTED_PREF_NAME, Context.MODE_PRIVATE)
                    .getString(TRUSTED_PREF_KEY, null)
                trustedDevicesFile?.exists() == true ->
                    trustedDevicesFile?.readText(Charsets.UTF_8)
                else -> null
            }
        }.getOrNull()
        if (raw.isNullOrBlank()) return
        val parsed = runCatching { JSONArray(raw) }.getOrNull() ?: return
        var needsMigrationPersist = false
        synchronized(trustedLock) {
            for (i in 0 until parsed.length()) {
                val obj = parsed.optJSONObject(i) ?: continue
                val deviceId = obj.optString("deviceId", "").trim()
                val tokenHash = obj.optString("tokenHash", "").trim()
                if (deviceId.isEmpty() || tokenHash.isEmpty()) continue
                val enc = obj.optString("pairingCodeEnc", "")
                val legacyPlain = obj.optString("pairingCode", "")
                if (legacyPlain.isNotEmpty()) needsMigrationPersist = true
                val lastSeen = obj.optLong("lastSeen", 0L)
                var expiresAt = obj.optLong("expiresAt", 0L)
                if (expiresAt <= 0L) {
                    // 旧记录无过期字段：按最近同步时间补 30 天有效期并迁移落盘。
                    expiresAt = (if (lastSeen > 0L) lastSeen else System.currentTimeMillis()) +
                        TRUSTED_TOKEN_TTL_MS
                    needsMigrationPersist = true
                }
                if (expiresAt <= System.currentTimeMillis()) {
                    needsMigrationPersist = true
                    continue
                }
                val record = TrustedDeviceRecord(
                    deviceId = deviceId,
                    deviceName = obj.optString("deviceName", ""),
                    tokenHash = tokenHash,
                    pairingCode = if (enc.isNotBlank()) TvCrypto.decrypt(enc) else legacyPlain,
                    lastSeen = lastSeen,
                    expiresAt = expiresAt
                )
                val existing = trustedDevices[deviceId]
                if (existing == null || record.lastSeen >= existing.lastSeen) {
                    trustedDevices[deviceId] = record
                }
            }
            // 旧明文 pairingCode / 无过期字段：立即以加密+过期格式重写，删除明文。
            if (needsMigrationPersist) persistTrustedDevicesLocked()
        }
    }

    /** token 是否为未过期的当前二维码同步令牌或 PairingManager 已配对令牌。 */
    private fun isTokenAuthorized(token: String): Boolean {
        if (token.isEmpty()) return false
        val qrTokenValid = System.currentTimeMillis() < syncTokenExpiresAt &&
            constantTimeEquals(token, syncToken)
        return qrTokenValid || pairingManager.isBearerAuthorized("Bearer $token")
    }

    private fun extractToken(
        authorizationHeader: String?,
        tokenHeader: String?,
        queryParams: Map<String, String>,
        json: JSONObject?
    ): String {
        val auth = authorizationHeader.orEmpty().trim()
        if (auth.startsWith("Bearer ", ignoreCase = true)) {
            val bearer = auth.substring(7).trim()
            if (bearer.isNotEmpty()) return bearer
        }
        tokenHeader?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        queryParams["token"]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return json?.optString("token", "")?.trim().orEmpty()
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        val aBytes = a.toByteArray(Charsets.UTF_8)
        val bBytes = b.toByteArray(Charsets.UTF_8)
        return aBytes.size == bBytes.size && MessageDigest.isEqual(aBytes, bBytes)
    }

    private fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buffer.size() == 0) null
                else String(buffer.toByteArray(), Charsets.UTF_8).trimEnd('\r')
            }
            if (b == '\n'.code) break
            buffer.write(b)
            if (buffer.size() > MAX_LINE_BYTES) break
        }
        return String(buffer.toByteArray(), Charsets.UTF_8).trimEnd('\r')
    }

    /** 按字节读请求体；超限/截断/chunked 格式错误返回 null。 */
    private fun readBodyBytes(
        input: BufferedInputStream,
        contentLength: Int,
        chunked: Boolean
    ): ByteArray? {
        if (!chunked) {
            if (contentLength <= 0) return ByteArray(0)
            return readExactBytes(input, contentLength)
        }
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input) ?: return null
            val size = sizeLine.substringBefore(";").trim().toIntOrNull(16) ?: return null
            if (size == 0) {
                // 消费 trailer 头直到空行
                while (true) {
                    val trailer = readAsciiLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            if (size < 0 || out.size() + size > MAX_BODY_BYTES) return null
            val chunk = readExactBytes(input, size) ?: return null
            out.write(chunk)
            val first = input.read()
            if (first == '\r'.code) {
                input.read()
            } else if (first != '\n'.code && first != -1) {
                return null
            }
        }
        return out.toByteArray()
    }

    private fun readExactBytes(input: BufferedInputStream, count: Int): ByteArray? {
        val bytes = ByteArray(count)
        var readTotal = 0
        while (readTotal < count) {
            val r = input.read(bytes, readTotal, count - readTotal)
            if (r <= 0) return null
            readTotal += r
        }
        return bytes
    }

    private fun extractCode(body: String): String {
        val trimmed = body.trim()
        if (trimmed.startsWith("{")) {
            val m = Regex(""""code"\s*:\s*"?([0-9]{4,8})"?""").find(trimmed)
            return m?.groupValues?.getOrNull(1).orEmpty()
        }
        return parseFormUrlEncoded(trimmed)["code"].orEmpty().trim()
    }

    private fun sendJson(socket: Socket, statusCode: Int, statusText: String, json: JSONObject) {
        sendRawResponse(
            socket,
            statusCode,
            statusText,
            "application/json; charset=utf-8",
            json.toString().toByteArray(Charsets.UTF_8)
        )
    }

    private fun sendJsonError(
        socket: Socket,
        statusCode: Int,
        statusText: String,
        code: String,
        chineseMessage: String
    ) {
        sendJson(
            socket,
            statusCode,
            statusText,
            JSONObject()
                .put("ok", false)
                .put("code", code)
                .put("error", chineseMessage)
        )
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
            val idx = pair.indexOf('='.code.toChar())
            if (idx > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault("")
                val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault("")
                if (k.isNotEmpty()) map[k] = v
            }
        }
        return map
    }

    private fun indexHtml(notice: String?, isError: Boolean = false, token: String = ""): String {
        val msgClass = if (isError) "msg err" else "msg"
        val noticeHtml = if (!notice.isNullOrBlank()) {
            """<div class="$msgClass">${escapeHtml(notice)}</div>"""
        } else ""
        val codeBlock = if (token.isBlank()) {
            """
              <label>电视端 6 位配对码（必填）</label>
              <input name="code" inputmode="numeric" maxlength="6" required placeholder="输入电视屏幕上的 6 位数字" />
            """.trimIndent()
        } else {
            """<input type="hidden" name="token" value="${escapeHtml(token)}" /><div class="paired">已通过配对认证，可直接继续推送</div>"""
        }
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>Bulusky 手机管理</title>
              <style>
                body{margin:0;padding:24px;background:#141820;color:#f1f5f9;font-family:-apple-system,BlinkMacSystemFont,sans-serif}
                .card{max-width:520px;margin:0 auto;background:#232833;border-radius:16px;padding:22px;border:1px solid rgba(255,255,255,.12)}
                h1{margin:0 0 8px;font-size:20px;color:#6ee7b7}
                p{margin:0 0 18px;font-size:14px;color:#cbd5e1}
                label{display:block;font-size:13px;margin:12px 0 6px;color:#94a3b8}
                input,textarea{width:100%;box-sizing:border-box;padding:12px;border-radius:10px;border:1px solid #3b4456;background:#151922;color:#fff;font-size:15px}
                button{margin-top:16px;width:100%;padding:13px;border:0;border-radius:999px;background:#6ee7b7;color:#0f172a;font-weight:700;font-size:16px}
                .msg{margin-bottom:14px;padding:12px;border-radius:10px;background:rgba(110,231,183,.15);border:1px solid #6ee7b7;color:#a7f3d0;font-size:14px}
                .msg.err{background:rgba(248,113,113,.15);border-color:#f87171;color:#fecaca}
                .paired{margin:10px 0;padding:8px 12px;border-radius:8px;background:rgba(56,189,248,.14);color:#7dd3fc;font-size:13px}
              </style>
            </head>
            <body>
              <div class="card">
                <h1>Bulusky 手机推送订阅</h1>
                <p>输入电视端 6 位配对码与直播源地址，验证通过后立即同步到电视端。</p>
                $noticeHtml
                <form method="POST" action="/submit">
                  $codeBlock
                  <label>线路名称</label>
                  <input name="name" placeholder="例如：央视频道 / 家庭直播源" />
                  <label>订阅链接（URL）</label>
                  <textarea name="url" rows="3" required placeholder="https://example.com/playlist.m3u"></textarea>
                  <label style="display:flex;align-items:center;gap:8px;margin-top:12px;color:#e2e8f0;font-size:14px"><input type="checkbox" name="replace" value="1" style="width:18px;height:18px;margin:0" />替换现有全部订阅源（不勾选则为新增）</label>
                  <button type="submit">验证并推送到电视</button>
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

    private companion object {
        const val MAX_BODY_BYTES = 4 * 1024 * 1024
        const val MAX_LINE_BYTES = 16 * 1024
        const val MAX_TRUSTED_DEVICES = 32
        const val SYNC_TOKEN_TTL_MS = 30L * 60L * 1000L
        const val TRUSTED_TOKEN_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        const val TRUSTED_PREF_NAME = "bulusky_tv_trusted_devices"
        const val TRUSTED_PREF_KEY = "trusted_devices_json"
    }
}
