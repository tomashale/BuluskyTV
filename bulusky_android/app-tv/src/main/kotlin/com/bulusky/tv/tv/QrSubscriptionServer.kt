package com.bulusky.tv.tv

import android.content.Context
import android.util.Log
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
import javax.crypto.Mac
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
 * 局域网扫码服务：订阅推送（GET / 表单、POST /submit、POST /api/pair、POST /api/push）
 * 与手机全量同步 POST /sync（协议 v2，见下）。
 *
 * 二维码 URL（[currentUrl]，服务启动后取）：
 *   http://<电视局域网IP>:<port>/?token=<同步令牌>&pairing=<配对码>&pairingCode=<配对码>
 * token/pairing 只经二维码光学通道交给手机 Bulusky 扫码解析；本服务不再接受
 * URL 查询参数里的 token/pairing（GET /、/api/push、/submit、/sync 均忽略 query 凭据），
 * 同步请求中 token/pairing 永不以明文出现。残留风险（诚实说明）：若用户用通用相机
 * 把二维码当普通网址打开，浏览器仍会把完整 URL（含 token）以明文 HTTP 发出；
 * 本服务对此不自动认证（仍要求手输电视屏幕 6 位配对码），但该次请求本身可被局域网
 * 嗅探。彻底消除需把二维码改为 bulusky:// 专用 scheme 并同步改设置页地址展示，
 * 属 TvMainActivity/设置页接线，未在本文件范围内擅自变更。
 * token 与 pairing 是与本服务实例绑定的快照，30 分钟过期轮换后旧二维码失效。
 *
 * POST /sync 协议 v2（手机端 BuluskySyncClient 严格按此实现）：
 *   请求体 JSON：{"v":2,"deviceId":"...","deviceName":"...","confirm":true,
 *                 "salt":"<Base64 16 字节>","payloadEnc":"<Base64>"}
 *   不带 Authorization/token/pairing 任何字段或请求头。
 *   PSK 材料 = "bulusky-sync-v2\n" + token + "\n" + pairingCode
 *     （token 为二维码同步令牌或已可信设备保存的令牌；pairingCode 缺失时手机端取 token）。
 *   密钥 = HKDF-SHA256(IKM=PSK 材料, salt=随机16字节,
 *           info="bulusky-sync-v2/request", 32 字节) -> AES-256-GCM，
 *   payloadEnc = Base64( IV(12) || 密文+标签 )，AAD="bulusky-sync-v2|<deviceId>|<confirm 1/0>"。
 *   明文 JSON 含 subscriptions/mounts/history/favorites/settings 及 sentAt（毫秒，
 *   与电视时间相差超过 10 分钟拒绝）；salt+payloadEnc 摘要在内存中防重放 15 分钟。
 *   服务端依次用「该 deviceId 可信记录保存的令牌（KeyStore 加密落盘）」与
 *   「当前未过期二维码令牌」试解密，GCM 标签通过即证明对方持有配对秘密。
 *   成功响应同样加密：{"v":2,"ok":true,"responseEnc":Base64(IV||AES-256-GCM(结果JSON))}，
 *   密钥 info="bulusky-sync-v2/response"，AAD="bulusky-sync-v2/response|<deviceId>"，
 *   手机端验不过不报成功。错误响应为明文中文原因（不含凭据/载荷），中间人至多伪造失败。
 *   v1（明文 Bearer token + SHA-256(pairing+token)）已停用：收到 v1 直接回
 *   code=upgrade_required 明示升级，绝不静默降级。旧版可信记录只存 token 哈希、
 *   无令牌密文，无法做 v2 认证，该设备需重新扫码一次，之后自动同步恢复。
 *   首次同步 confirm=true 且必须电视端遥控确认；可信设备（30 天、未撤销）
 *   confirm=false 免确认自动同步。apply 真完成才回成功并记可信。
 *
 * /api/push 与 /submit（浏览器/局域网订阅推送）：token 只认请求头或表单字段、
 * 不认 URL query；无论 token 或配对码认证通过，应用订阅前都必须电视端遥控确认
 * （与同步同一确认弹窗：初始焦点拒绝、60 秒超时拒绝），无确认回调或被拒绝
 * 一律不应用、不假报成功。/api/pair 仍以明文 HTTP 返回配对 token（浏览器流程
 * 无共享秘密可用），但仅凭嗅探到的 token 已不能静默推送——电视确认是硬门槛。
 *
 * 回调：校验与解密全部通过后在客户端线程调用 [onSyncPayload]（调用方自行切主线程）。
 * 为兼容 TvMainActivity.applySyncPayload 现有「v1 信封再解密」入口，服务端在进程内
 * 把明文重新封装为 v1 信封（一次性内部 token/pairing + payloadEnc）再回调；
 * 该信封永不离开本进程、永不上网。待 applySyncPayload 改为直接接受明文字段后，
 * 应删除此桥接封装（见 handleSync 内注释）。
 *
 * 安全等级（诚实说明）：v2 对局域网被动嗅探提供保密与完整性——嗅探者得不到
 * token/pairing，载荷（含挂载密码）与成功响应均为 AES-256-GCM 密文，重放被拒。
 * 不防主动中间人冒充电视：首次扫码时手机信任二维码里的地址+秘密，攻击者若能
 * 抢先冒充该 IP:端口并诱导扫码其二维码，仍可骗取同步；电视端确认弹窗与
 * 二维码 30 分钟轮换降低但不消除此风险。元数据（deviceId/deviceName/包大小/时序）
 * 仍明文。只应在可信家庭局域网使用，不要端口转发到公网。
 * 电视屏幕上不以明文文字展示 token/pairing。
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
    // v2 防重放：已接受请求的 salt+payloadEnc 摘要 -> 过期时间（仅内存）。
    private val seenSyncNonces = LinkedHashMap<String, Long>()

    private data class TrustedDeviceRecord(
        val deviceId: String,
        val deviceName: String,
        val tokenHash: String,
        // v2 认证需要令牌本身做 PSK：只以 TvCrypto(KeyStore) 密文落盘（tokenEnc），
        // 内存中为明文；旧记录无此字段时为空，该设备需重新扫码一次。
        val token: String = "",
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

            var contentLength = 0
            var chunked = false
            var expectContinue = false
            var authorizationHeader: String? = null
            var tokenHeader: String? = null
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
                val okBytes = """{"ok":true,"service":"BuluskyTV-LAN-Push","port":$port,"authRequired":true,"sync":true,"syncPath":"/sync","syncVersion":2}""".toByteArray(Charsets.UTF_8)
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
                handleSync(socket, body)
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
                // token 只认请求头，URL query 中的 token 一律忽略（防日志/嗅探扩散）。
                val token = extractToken(authorizationHeader, tokenHeader, null)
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
                // 与全量同步同一电视确认门槛：嗅探到的 token 不能静默推送/替换订阅。
                if (!confirmPushFromTv(name, replaceAll) { onSubscriptionReceived(name, url, replaceAll) }) {
                    val json = """{"ok":false,"error":"tv_rejected"}""".toByteArray(Charsets.UTF_8)
                    sendRawResponse(socket, 403, "Forbidden", "application/json; charset=utf-8", json)
                    return
                }
                val json = """{"ok":true}""".toByteArray(Charsets.UTF_8)
                sendRawResponse(socket, 200, "OK", "application/json; charset=utf-8", json)
                return
            }

            if (method == "POST" && path == "/submit") {
                val params = parseFormUrlEncoded(body)
                val formToken = params["token"].orEmpty().trim()
                val presentedToken = formToken.ifBlank {
                    extractToken(authorizationHeader, tokenHeader, null)
                }

                if (!isTokenAuthorized(presentedToken)) {
                    val code = params["code"].orEmpty().trim()
                    if (code.isEmpty()) {
                        val html = indexHtml("未配对：请输入电视端显示的 6 位配对码", isError = true)
                        sendRawResponse(socket, 401, "Unauthorized", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                        return
                    }
                    when (val res = pairingManager.verifyAndPair(code)) {
                        is PairResult.Success -> Unit // 配对成功；token 不回填进页面，避免明文扩散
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
                if (url.isEmpty()) {
                    val html = indexHtml("请输入有效的 M3U / M3U8 / 订阅链接", isError = true)
                    sendRawResponse(socket, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                    return
                }
                // 与全量同步同一电视确认门槛（初始焦点拒绝、超时拒绝）后才应用。
                if (!confirmPushFromTv(name, replaceAll) { onSubscriptionReceived(name, url, replaceAll) }) {
                    val html = indexHtml("电视端已拒绝或确认超时，未推送任何订阅", isError = true)
                    sendRawResponse(socket, 403, "Forbidden", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                    return
                }
                val actionLabel = if (replaceAll) "已替换并推送" else "推送成功"
                val html = indexHtml("$actionLabel：$name，电视端正在刷新频道列表")
                sendRawResponse(socket, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                return
            }

            // 浏览器打开根路径：不认 URL query token（二维码 token 只供 Bulusky 扫码解析，
            // 永不作为请求凭据），一律手输电视屏幕 6 位配对码。
            val html = indexHtml(null)
            sendRawResponse(socket, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
        }
    }

    /**
     * POST /sync v2：token/pairing 永不上网，GCM 解密成功即认证（见类注释）。
     * 任一步失败都返回中文错误且不回调、不记录可信设备、不泄漏凭据细节。
     */
    private fun handleSync(socket: Socket, body: String) {
        val root = runCatching { JSONObject(body) }.getOrNull()
        if (root == null) {
            sendJsonError(socket, 400, "Bad Request", "bad_json", "同步请求格式不正确，请在手机端重试")
            return
        }
        when (val version = root.optInt("v", 0)) {
            2 -> Unit
            1 -> {
                // v1 明文令牌协议已停用，明示升级，绝不静默降级接受。
                sendJsonError(socket, 400, "Bad Request", "upgrade_required",
                    "手机端同步协议过旧（旧版明文令牌已停用），请升级手机端后重新扫码")
                return
            }
            else -> {
                sendJsonError(socket, 400, "Bad Request", "bad_version",
                    "同步协议版本不支持（v$version），请升级两端后重试")
                return
            }
        }
        val deviceId = root.optString("deviceId", "").trim()
        val deviceName = root.optString("deviceName", "").trim().take(128)
        val confirm = root.optBoolean("confirm", false)
        val saltB64 = root.optString("salt", "").trim()
        val payloadEnc = root.optString("payloadEnc", "").trim()
        if (deviceId.isEmpty() || deviceId.length > 128) {
            sendJsonError(socket, 400, "Bad Request", "bad_device", "设备标识无效，请在手机端重试")
            return
        }
        val salt = decodeBase64(saltB64)
        if (salt == null || salt.size != 16 || payloadEnc.isEmpty()) {
            sendJsonError(socket, 400, "Bad Request", "empty_payload", "同步数据为空或不完整，请在手机端重试")
            return
        }

        val trustedRecord = synchronized(trustedLock) {
            val rec = trustedDevices[deviceId]
            if (rec != null && rec.expiresAt in 1..System.currentTimeMillis()) {
                trustedDevices.remove(deviceId)
                persistTrustedDevicesLocked()
                null
            } else rec
        }
        // 候选秘密：可信记录令牌（自动同步）与当前二维码令牌（首次/重新扫码）。
        // pairing 候选含 token 本身，兼容二维码无 pairing 时手机端以 token 充当 pairing。
        data class SecretCandidate(val token: String, val pairing: String, val fromTrusted: Boolean)
        val candidates = mutableListOf<SecretCandidate>()
        if (trustedRecord != null && trustedRecord.token.isNotBlank()) {
            candidates.add(SecretCandidate(trustedRecord.token, trustedRecord.pairingCode, true))
            candidates.add(SecretCandidate(trustedRecord.token, trustedRecord.token, true))
        }
        if (System.currentTimeMillis() < syncTokenExpiresAt) {
            candidates.add(SecretCandidate(syncToken, syncPairingCode, false))
            candidates.add(SecretCandidate(syncToken, syncToken, false))
        }
        var plaintext: String? = null
        var used: SecretCandidate? = null
        for (candidate in candidates.distinctBy { it.token to it.pairing }) {
            val plain = decryptSyncPayloadV2(payloadEnc, salt, candidate.token, candidate.pairing, deviceId, confirm)
            if (plain != null) {
                plaintext = plain
                used = candidate
                break
            }
        }
        val usedSecret = used
        if (plaintext == null || usedSecret == null) {
            // 含旧版可信记录（只有哈希、无令牌密文）无法 v2 认证的情形：明示重新扫码。
            sendJsonError(socket, 401, "Unauthorized", "decrypt_failed",
                "同步认证失败：配对已失效或版本不兼容，请重新扫描电视二维码")
            return
        }
        val plainText = plaintext
        val payloadJson = runCatching { JSONObject(plainText) }.getOrNull()
        if (payloadJson == null || !isValidSyncPayload(payloadJson)) {
            sendJsonError(socket, 400, "Bad Request", "bad_payload", "同步数据内容无效，请在手机端重试")
            return
        }
        val sentAt = payloadJson.optLong("sentAt", 0L)
        if (sentAt <= 0L || kotlin.math.abs(System.currentTimeMillis() - sentAt) > SYNC_CLOCK_SKEW_MS) {
            sendJsonError(socket, 400, "Bad Request", "clock_skew",
                "两台设备时间相差过大，请校准系统时间后重新同步")
            return
        }
        // 防重放：同一 salt+payloadEnc 只接受一次（内存保留 15 分钟）。
        val nonceKey = sha256Hex(saltB64 + "|" + payloadEnc)
        val replayed = synchronized(seenSyncNonces) {
            val now = System.currentTimeMillis()
            seenSyncNonces.entries.removeAll { it.value <= now }
            if (seenSyncNonces.containsKey(nonceKey)) true
            else {
                seenSyncNonces[nonceKey] = now + SYNC_NONCE_TTL_MS
                false
            }
        }
        if (replayed) {
            sendJsonError(socket, 409, "Conflict", "replay", "同步请求已处理，请在手机端重新发起同步")
            return
        }

        val tokenMatchesTrusted = trustedRecord != null &&
            constantTimeEquals(sha256Hex(usedSecret.token), trustedRecord.tokenHash)
        if (!confirm && !tokenMatchesTrusted) {
            sendJsonError(socket, 403, "Forbidden", "confirm_required", "首次同步需要在手机上确认后重试")
            return
        }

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
                    "收藏 ${favoritesCount(payloadJson)}"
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

            // 进程内桥接信封：TvMainActivity.applySyncPayload 现仍按 v1 信封再解密，
            // 故用一次性内部 token/pairing 把已验证明文重新封装后回调；该信封永不
            // 离开本进程。applySyncPayload 改为直接接受明文字段后应删除此桥接。
            val bridgeToken = generateHexToken()
            val bridgePairing = generateHexToken()
            val bridgePlainText = normalizePayloadForApply(plainText)
            val bridgePayloadEnc = encryptLegacyBridgePayload(bridgePlainText, bridgePairing, bridgeToken)
            if (bridgePayloadEnc == null) {
                sendJsonError(socket, 500, "Internal Server Error", "apply_failed", "电视端处理同步数据失败，请稍后重试")
                return
            }
            val forwarded = JSONObject(bridgePlainText)
                .put("v", 1)
                .put("deviceId", deviceId)
                .put("deviceName", deviceName)
                .put("confirm", true)
                .put("payloadEnc", bridgePayloadEnc)
                .put("token", bridgeToken)
                .put("pairing", bridgePairing)
                .put("pairingCode", bridgePairing)
            val applied = runCatching { onSyncPayload(forwarded.toString()) }.getOrDefault(false)
            if (!applied) {
                sendJsonError(socket, 500, "Internal Server Error", "apply_failed", "电视端应用同步数据失败，请稍后重试")
                return
            }

            val persisted = rememberTrustedDevice(deviceId, deviceName, usedSecret.token, usedSecret.pairing)
            val counts = JSONObject()
                .put("subscriptions", payloadJson.optJSONArray("subscriptions")?.length() ?: 0)
                .put("mounts", payloadJson.optJSONArray("mounts")?.length() ?: 0)
                .put("history", payloadJson.optJSONArray("history")?.length() ?: 0)
                .put("favorites", favoritesCount(payloadJson))
                .put("hasSettings", payloadJson.optJSONObject("settings") != null)
            val resultPlain = JSONObject()
                .put("ok", true)
                .put("message", "同步成功")
                .put("trusted", true)
                .put("trustedPersisted", persisted)
                .put("autoSync", tokenMatchesTrusted && !confirm)
                .put("counts", counts)
                .put("serverTime", System.currentTimeMillis())
            // 成功响应加密回送，手机端验不过不报成功，中间人无法伪造同步成功。
            val responseEnc = encryptSyncResponseV2(
                resultPlain.toString(), salt, usedSecret.token, usedSecret.pairing, deviceId
            )
            if (responseEnc == null) {
                sendJsonError(socket, 500, "Internal Server Error", "apply_failed",
                    "电视端已应用同步但响应加密失败，请在手机端确认后勿重复推送")
                return
            }
            sendJson(socket, 200, "OK", JSONObject()
                .put("v", 2).put("ok", true).put("responseEnc", responseEnc))
        }
    }

    /**
     * 订阅推送（/api/push、/submit）的电视确认：复用同步确认弹窗与回调
     * （初始焦点拒绝、60 秒超时拒绝由 TvMainActivity 实现）。无回调一律拒绝，
     * 绝不静默应用。确认与应用在 syncLock 内串行，避免与全量同步弹窗互相覆盖；
     * 确认通过后在同一锁内执行 apply，避免确认与应用之间被其他同步插入。
     */
    private fun confirmPushFromTv(name: String, replaceAll: Boolean, apply: () -> Unit): Boolean {
        val confirmCallback = onSyncConfirmationRequest ?: return false
        val summary = (if (replaceAll) "替换全部订阅为：" else "新增订阅：") + name.take(64)
        return synchronized(syncLock) {
            val approved = runCatching {
                confirmCallback(
                    SyncConfirmationRequest(
                        deviceId = "lan-push",
                        deviceName = "局域网推送",
                        summary = summary
                    )
                )
            }.getOrDefault(false)
            if (approved) apply()
            approved
        }
    }

    /** 明文结构校验：已知字段若出现必须类型正确，且至少含一类可同步数据。 */
    /**
     * 桥接字段归一（手机载荷 -> TvMainActivity.applySyncPayload 现有字段名）：
     * mounts.serverUrl -> address（apply 只读 address，缺失会整条跳过挂载）、
     * history.ts -> updatedAt。favorites 手机端为 {live,library} 键集合，
     * apply 现只认 [{title,url}] 数组且键无法反推 URL，此项仍需 apply 端适配，
     * 在此不伪造转换。归一失败回退原文，不阻断同步。
     */
    private fun normalizePayloadForApply(plainText: String): String = runCatching {
        val payload = JSONObject(plainText)
        payload.optJSONArray("mounts")?.let { mounts ->
            for (i in 0 until mounts.length()) {
                val mount = mounts.optJSONObject(i) ?: continue
                if (mount.optString("address").isBlank() &&
                    mount.optString("serverUrl").isNotBlank()
                ) {
                    mount.put("address", mount.optString("serverUrl"))
                }
            }
        }
        payload.optJSONArray("history")?.let { history ->
            for (i in 0 until history.length()) {
                val entry = history.optJSONObject(i) ?: continue
                if (entry.optLong("updatedAt", 0L) <= 0L && entry.optLong("ts", 0L) > 0L) {
                    entry.put("updatedAt", entry.optLong("ts"))
                }
            }
        }
        payload.toString()
    }.getOrDefault(plainText)

    /** 手机端 favorites 为 {live:[],library:[]} 对象，兼容旧数组形态计数。 */
    private fun favoritesCount(payload: JSONObject): Int {
        payload.optJSONArray("favorites")?.let { return it.length() }
        val obj = payload.optJSONObject("favorites") ?: return 0
        return (obj.optJSONArray("live")?.length() ?: 0) +
            (obj.optJSONArray("library")?.length() ?: 0)
    }

    private fun isValidSyncPayload(payload: JSONObject): Boolean {
        var hasAny = false
        for (key in listOf("subscriptions", "mounts", "history")) {
            if (!payload.has(key) || payload.isNull(key)) continue
            if (payload.optJSONArray(key) == null) return false
            hasAny = true
        }
        if (payload.has("favorites") && !payload.isNull("favorites")) {
            // 手机端发 {live,library} 对象；旧形态为数组，两者都接受。
            if (payload.optJSONArray("favorites") == null &&
                payload.optJSONObject("favorites") == null
            ) return false
            hasAny = true
        }
        if (payload.has("settings") && !payload.isNull("settings")) {
            if (payload.optJSONObject("settings") == null) return false
            hasAny = true
        }
        return hasAny
    }

    /** HKDF-SHA256（RFC 5869），仅用 javax.crypto.Mac 标准 API。 */
    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        val out = ByteArrayOutputStream()
        var previous = ByteArray(0)
        var counter = 1
        while (out.size() < length) {
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            out.write(previous)
            counter++
        }
        return out.toByteArray().copyOf(length)
    }

    private fun syncKeyV2(salt: ByteArray, token: String, pairing: String, info: String): SecretKeySpec {
        val ikm = ("bulusky-sync-v2\n" + token + "\n" + pairing).toByteArray(Charsets.UTF_8)
        return SecretKeySpec(hkdfSha256(ikm, salt, info.toByteArray(Charsets.UTF_8)), "AES")
    }

    /** v2 请求解密：Base64(IV12 || AES-256-GCM)，AAD 绑定 deviceId 与 confirm。 */
    private fun decryptSyncPayloadV2(
        payloadEnc: String,
        salt: ByteArray,
        token: String,
        pairing: String,
        deviceId: String,
        confirm: Boolean
    ): String? {
        val raw = decodeBase64(payloadEnc) ?: return null
        if (raw.size <= 12 + 16) return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                syncKeyV2(salt, token, pairing, "bulusky-sync-v2/request"),
                GCMParameterSpec(128, raw.copyOfRange(0, 12))
            )
            cipher.updateAAD(
                ("bulusky-sync-v2|" + deviceId + "|" + if (confirm) "1" else "0")
                    .toByteArray(Charsets.UTF_8)
            )
            String(cipher.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8)
        }.getOrNull()
    }

    /** v2 成功响应加密：与请求不同 info/AAD，随机 IV，Base64(IV12 || 密文)。 */
    private fun encryptSyncResponseV2(
        plainJson: String,
        salt: ByteArray,
        token: String,
        pairing: String,
        deviceId: String
    ): String? = runCatching {
        val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            syncKeyV2(salt, token, pairing, "bulusky-sync-v2/response"),
            GCMParameterSpec(128, iv)
        )
        cipher.updateAAD(("bulusky-sync-v2/response|" + deviceId).toByteArray(Charsets.UTF_8))
        Base64.encodeToString(iv + cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }.getOrNull()

    /**
     * 进程内桥接封装（非网络协议）：按 TvMainActivity.applySyncPayload 现有
     * v1 解密方式 SHA-256(pairing+token) 加密明文，仅供本进程回调使用。
     */
    private fun encryptLegacyBridgePayload(plainJson: String, pairing: String, token: String): String? =
        runCatching {
            val keyBytes = MessageDigest.getInstance("SHA-256")
                .digest((pairing + token).toByteArray(Charsets.UTF_8))
            val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
            Base64.encodeToString(iv + cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }.getOrNull()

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
            token = token,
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
                    // v2 PSK 令牌只加密落盘；加密不可用存空串（下次重新扫码），不明文兜底。
                    .put("tokenEnc", TvCrypto.encrypt(record.token))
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
                val tokenEnc = obj.optString("tokenEnc", "")
                val recordToken = if (tokenEnc.isNotBlank()) TvCrypto.decrypt(tokenEnc) else ""
                if (tokenEnc.isNotBlank() && recordToken.isBlank()) {
                    // 解密失败不静默删记录：保留条目，该设备自动同步将认证失败并提示重新扫码。
                    Log.w("BuluskySync", "trusted device token decrypt failed; re-scan required")
                }
                val record = TrustedDeviceRecord(
                    deviceId = deviceId,
                    deviceName = obj.optString("deviceName", ""),
                    tokenHash = tokenHash,
                    token = recordToken,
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

    /** token 只认 Authorization/X-Bulusky-Token 请求头，永不认 URL query 或 JSON 字段。 */
    private fun extractToken(
        authorizationHeader: String?,
        tokenHeader: String?,
        json: JSONObject?
    ): String {
        val auth = authorizationHeader.orEmpty().trim()
        if (auth.startsWith("Bearer ", ignoreCase = true)) {
            val bearer = auth.substring(7).trim()
            if (bearer.isNotEmpty()) return bearer
        }
        tokenHeader?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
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

    private fun indexHtml(notice: String?, isError: Boolean = false): String {
        val msgClass = if (isError) "msg err" else "msg"
        val noticeHtml = if (!notice.isNullOrBlank()) {
            """<div class="$msgClass">${escapeHtml(notice)}</div>"""
        } else ""
        val codeBlock = """
              <label>电视端 6 位配对码（必填）</label>
              <input name="code" inputmode="numeric" maxlength="6" required placeholder="输入电视屏幕上的 6 位数字" />
            """.trimIndent()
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
        const val SYNC_CLOCK_SKEW_MS = 10L * 60L * 1000L
        const val SYNC_NONCE_TTL_MS = 15L * 60L * 1000L
        const val TRUSTED_PREF_NAME = "bulusky_tv_trusted_devices"
        const val TRUSTED_PREF_KEY = "trusted_devices_json"
    }
}
