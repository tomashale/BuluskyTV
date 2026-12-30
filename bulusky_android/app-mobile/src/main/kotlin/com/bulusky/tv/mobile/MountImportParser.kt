package com.bulusky.tv.mobile

import android.os.Build
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 万能扫码导入解析：其他软件的挂载码形态各异，统一解析为可预览/可补填的挂载草稿。
 * 支持：
 *  - webdav://账号:密码@地址:端口/路径、webdavs://（转 https）
 *  - http(s)://账号:密码@地址:端口/路径（带凭据 URL）
 *  - emby:// / jellyfin:// 地址码；端口 8096/8920 或路径含 emby/jellyfin 自动识别媒体服务器
 *  - JSON 对象/数组（中英键：type/类型、address/host/server/url/地址/服务器、port/端口、
 *    path/路径、username/user/account/账号/用户名、password/pass/密码、name/名称）
 *  - 文本键值（每行 键:值 / 键=值，中英键同上）
 *  - 裸地址 host:port/path；订阅地址（.m3u/.m3u8/.txt 或 type=直播源）
 * 解析不出的字段列入 missing，预览页提示并可手动补齐，绝不编造凭据。
 */
enum class ImportKind { WEBDAV, EMBY, JELLYFIN, FNOS, ZSPACE, UGREEN, SMB, SUBSCRIPTION, UNKNOWN }

data class ParsedMount(
    val kind: ImportKind,
    val name: String = "",
    val serverUrl: String = "",
    val path: String = "/dav",
    val username: String = "",
    val password: String = "",
    val missing: List<String> = emptyList(),
    val note: String = ""
)

/** Bulusky 同步二维码目标：其他端主页二维码，URL 含 token（可带 pairingCode）。 */
data class BuluskySyncTarget(
    val baseUrl: String,
    val token: String,
    val pairingCode: String = "",
    val deviceName: String = ""
)

object MountImportParser {

    /** 跨屏输入二维码：http://电视IP:端口/input?t=一次性令牌（TV 内置键盘生成）。 */
    data class CrossScreenTarget(val submitUrl: String, val token: String)

    fun parseCrossScreenTarget(raw: String): CrossScreenTarget? {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if ((uri.path ?: "") != "/input") return null
        val token = parseQuery(uri.rawQuery)["t"].orEmpty()
        if (token.isBlank() || uri.host.isNullOrBlank()) return null
        val portPart = if (uri.port > 0) ":${uri.port}" else ""
        return CrossScreenTarget("$scheme://${uri.host}$portPart/input/submit", token)
    }

    /** 跨屏输入提交：表单 token+text 一次性消费，成功 200；密码不在本机落盘。 */
    suspend fun submitCrossScreen(target: CrossScreenTarget, text: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            try {
                val conn = (URL(target.submitUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 8000
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                }
                try {
                    val body = "token=" + java.net.URLEncoder.encode(target.token, "UTF-8") +
                        "&text=" + java.net.URLEncoder.encode(text, "UTF-8")
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    when (conn.responseCode) {
                        in 200..299 -> true to "已发送到电视"
                        403 -> false to "输入链接已失效，请在电视上重新生成二维码"
                        410 -> false to "输入链接已过期，请在电视上重新生成二维码"
                        413 -> false to "内容过长，请缩短后重新发送"
                        else -> false to "发送失败，请确认手机与电视在同一局域网"
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (_: Exception) {
                false to "发送失败，请确认手机与电视在同一局域网"
            }
        }

    private val typeKeys = listOf("type", "kind", "protocol", "类型", "协议", "挂载类型")
    private val nameKeys = listOf("name", "title", "label", "名称", "名字", "备注")
    private val addrKeys = listOf("address", "host", "server", "serverurl", "server_url", "url", "地址", "服务器", "主机", "服务器地址")
    private val portKeys = listOf("port", "端口")
    private val pathKeys = listOf("path", "directory", "dir", "路径", "目录", "挂载路径")
    private val userKeys = listOf("username", "user", "account", "账号", "用户名", "账户")
    private val passKeys = listOf("password", "pass", "pwd", "密码")

    /** 识别 Bulusky 同步 URL：bulusky:// 或 http(s) URL 带 token 参数且无 userinfo。 */
    fun parseSyncTarget(raw: String): BuluskySyncTarget? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "bulusky" && scheme != "http" && scheme != "https") return null
        val params = parseQuery(uri.rawQuery)
        val token = params["token"].orEmpty()
        if (token.isBlank()) return null
        // 带账号密码的 http URL 是挂载码，不是同步码
        if (scheme != "bulusky" && !uri.userInfo.isNullOrBlank()) return null
        // http 同步码只认根路径或 sync/pair 路径（或带 pairing 参数），
        // 避免把带 token 的挂载/订阅地址误判为同步码
        if (scheme != "bulusky") {
            val path = (uri.path ?: "").lowercase()
            val hasPairing = params.containsKey("pairingcode") || params.containsKey("pairing")
            if (!hasPairing && path.isNotBlank() && path != "/" &&
                !path.contains("sync") && !path.contains("pair")
            ) return null
        }
        val pairing = params["pairingcode"] ?: params["pairing"] ?: params["code"] ?: ""
        val name = params["name"] ?: params["device"] ?: params["devicename"] ?: ""
        val base = if (scheme == "bulusky") {
            // bulusky://sync?host=192.168.1.8:8899&token=... 或 bulusky://192.168.1.8:8899/sync?token=...
            val hostParam = params["host"] ?: params["address"] ?: ""
            when {
                hostParam.isNotBlank() ->
                    if (hostParam.startsWith("http")) hostParam.trimEnd('/') else "http://${hostParam.trimEnd('/')}"
                !uri.host.isNullOrBlank() && uri.host != "sync" ->
                    "http://${uri.host}" + if (uri.port > 0) ":${uri.port}" else ""
                else -> return null
            }
        } else {
            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            val pathPart = (uri.path ?: "").trimEnd('/')
            "$scheme://${uri.host}$portPart$pathPart"
        }
        if (base.isBlank()) return null
        return BuluskySyncTarget(base, token, pairing, name)
    }

    fun parse(raw: String): ParsedMount {
        val text = raw.trim()
        if (text.isEmpty()) {
            return ParsedMount(ImportKind.UNKNOWN, missing = listOf("服务器地址", "账号", "密码"),
                note = "未识别到内容，请手动填写")
        }
        // JSON 形态
        if (text.startsWith("{") || text.startsWith("[")) {
            parseJson(text)?.let { return it }
        }
        // 键值文本（至少命中一个已知键才按此解析）
        parseKeyValues(text)?.let { return it }
        // URL / 裸地址
        return parseUrlLike(text)
    }

    private fun parseJson(text: String): ParsedMount? {
        val obj: JSONObject = runCatching {
            if (text.startsWith("[")) {
                val arr = JSONArray(text)
                (0 until arr.length()).firstNotNullOfOrNull { arr.optJSONObject(it) }
            } else JSONObject(text)
        }.getOrNull() ?: return null
        // 兼容一层嵌套：{"mount": {...}} / {"data": {...}} / {"webdav": {...}}
        val root = listOf("mount", "data", "config", "webdav", "emby", "jellyfin", "server")
            .firstNotNullOfOrNull { obj.optJSONObject(it) } ?: obj
        val fields = mutableMapOf<String, String>()
        root.keys().forEach { k -> fields[k.lowercase()] = root.optString(k).trim() }
        if (fields.isEmpty()) return null
        return buildFromFields(fields, note = "")
    }

    private fun parseKeyValues(text: String): ParsedMount? {
        val fields = mutableMapOf<String, String>()
        val known = (typeKeys + nameKeys + addrKeys + portKeys + pathKeys + userKeys + passKeys).toSet()
        for (line in text.lines()) {
            val trimmed = line.trim().trim(',', ';', '，', '；')
            if (trimmed.isEmpty()) continue
            val sep = trimmed.indexOfFirst { it == ':' || it == '：' || it == '=' }
            if (sep <= 0) continue
            val key = trimmed.substring(0, sep).trim().lowercase()
            // URL 行（http://...）的键是 http，不算键值
            if (key == "http" || key == "https" || key == "webdav" || key == "webdavs") continue
            val value = trimmed.substring(sep + 1).trim().trim('"', '\'', ',')
            if (key in known && value.isNotEmpty()) fields[key] = value
        }
        if (fields.isEmpty()) return null
        return buildFromFields(fields, note = "")
    }

    private fun pick(fields: Map<String, String>, keys: List<String>): String =
        keys.firstNotNullOfOrNull { fields[it]?.takeIf { v -> v.isNotBlank() } }.orEmpty()

    private fun buildFromFields(fields: Map<String, String>, note: String): ParsedMount {
        val typeText = pick(fields, typeKeys).lowercase()
        val name = pick(fields, nameKeys)
        var address = pick(fields, addrKeys)
        val port = pick(fields, portKeys).filter { it.isDigit() }
        var path = pick(fields, pathKeys)
        var username = pick(fields, userKeys)
        var password = pick(fields, passKeys)

        // 地址本身可能是完整 URL（带凭据/端口/路径），先拆解再用显式字段覆盖
        var scheme = ""
        var host = ""
        var urlPort = -1
        if (address.isNotBlank()) {
            val withScheme = if (address.contains("://")) address else "http://$address"
            val uri = runCatching { URI(withScheme) }.getOrNull()
            if (uri?.host != null) {
                scheme = when (uri.scheme?.lowercase()) {
                    "webdav" -> "http"
                    "webdavs" -> "https"
                    "emby", "jellyfin" -> "http"
                    else -> uri.scheme?.lowercase() ?: "http"
                }
                host = uri.host
                urlPort = uri.port
                if (path.isBlank() && !uri.path.isNullOrBlank() && uri.path != "/") path = uri.path
                if (!uri.userInfo.isNullOrBlank()) {
                    val (u, p) = splitUserInfo(uri.userInfo)
                    if (username.isBlank()) username = u
                    if (password.isBlank()) password = p
                }
            }
        }
        val finalPort = port.toIntOrNull() ?: urlPort
        val kind = detectKind(typeText, address, finalPort, path)
        val serverUrl = when {
            host.isNotBlank() -> buildServerUrl(scheme.ifBlank { defaultScheme(kind, finalPort) }, host, finalPort)
            address.isNotBlank() -> address.trimEnd('/')
            else -> ""
        }
        return finish(kind, name, serverUrl, path, username, password, note)
    }

    private fun parseUrlLike(text: String): ParsedMount {
        val firstLine = text.lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val hasScheme = firstLine.contains("://")
        val candidate = if (hasScheme) firstLine else "http://$firstLine"
        val uri = runCatching { URI(candidate) }.getOrNull()
        if (uri?.host == null) {
            return ParsedMount(ImportKind.UNKNOWN, missing = listOf("服务器地址", "账号", "密码"),
                note = "未能识别该二维码内容，请手动补齐后保存")
        }
        val rawScheme = uri.scheme?.lowercase().orEmpty()
        val (username, password) = splitUserInfo(uri.userInfo.orEmpty())
        val path = uri.path.orEmpty()
        val lowerPath = path.lowercase()
        val isSubscription = lowerPath.endsWith(".m3u") || lowerPath.endsWith(".m3u8") ||
            lowerPath.endsWith(".txt") || lowerPath.contains("get.php")
        if (isSubscription && rawScheme != "webdav" && rawScheme != "webdavs") {
            return ParsedMount(ImportKind.SUBSCRIPTION, serverUrl = firstLine,
                username = username, password = password, note = "识别为直播订阅地址")
        }
        val kind = when (rawScheme) {
            "webdav", "webdavs" -> ImportKind.WEBDAV
            "emby" -> ImportKind.EMBY
            "jellyfin" -> ImportKind.JELLYFIN
            "smb", "cifs" -> ImportKind.SMB
            else -> detectKind("", firstLine, uri.port, path)
        }
        val scheme = when (rawScheme) {
            "webdav", "emby", "jellyfin" -> "http"
            "webdavs" -> "https"
            "http", "https" -> rawScheme
            else -> defaultScheme(kind, uri.port)
        }
        val serverUrl = buildServerUrl(scheme, uri.host, uri.port)
        // 媒体服务器地址不带业务路径（登录接口在根路径）；WebDAV 保留路径
        val mountPath = if (kind == ImportKind.WEBDAV) path.ifBlank { "/dav" } else "/dav"
        val note = when {
            kind == ImportKind.SMB ->
                "识别为 SMB 挂载：手机端 SMB 尚未接通（待引入 SMB 客户端并真机验证），暂不能保存，可改用该设备的 WebDAV 方式挂载"
            kind == ImportKind.FNOS -> "按 8005 端口识别为飞牛影视，走其媒体服务登录（真机未验证，登录失败请核对地址/账号）"
            kind == ImportKind.ZSPACE -> "按 8021 端口识别为极空间影视，走其媒体服务登录（真机未验证，登录失败请核对地址/账号）"
            kind == ImportKind.UGREEN -> "按 9443 端口识别为绿联云，走其媒体服务登录（真机未验证，自签证书可能导致失败）"
            kind == ImportKind.EMBY || kind == ImportKind.JELLYFIN ->
                "按端口/路径识别为媒体服务器，可在下方切换 Emby / Jellyfin"
            !hasScheme -> "按裸地址识别，请确认类型与端口"
            else -> ""
        }
        return finish(kind, "", serverUrl, mountPath, username, password, note)
    }

    private fun detectKind(typeText: String, address: String, port: Int, path: String): ImportKind {
        val t = typeText.lowercase()
        val a = address.lowercase()
        val p = path.lowercase()
        return when {
            t.contains("smb") || t.contains("cifs") || a.startsWith("smb://") -> ImportKind.SMB
            t.contains("飞牛") || t.contains("fnos") || port == 8005 -> ImportKind.FNOS
            t.contains("极空间") || t.contains("zspace") || port == 8021 -> ImportKind.ZSPACE
            t.contains("绿联") || t.contains("ugreen") || port == 9443 -> ImportKind.UGREEN
            t.contains("jellyfin") || a.startsWith("jellyfin://") || p.contains("/jellyfin") -> ImportKind.JELLYFIN
            t.contains("emby") || a.startsWith("emby://") || p.contains("/emby") -> ImportKind.EMBY
            t.contains("webdav") || t == "dav" || a.startsWith("webdav://") || a.startsWith("webdavs://") -> ImportKind.WEBDAV
            t.contains("订阅") || t.contains("m3u") || t.contains("subscription") || t.contains("iptv") -> ImportKind.SUBSCRIPTION
            port == 8096 || port == 8920 -> ImportKind.EMBY
            p.contains("/dav") -> ImportKind.WEBDAV
            else -> ImportKind.WEBDAV
        }
    }

    private fun defaultScheme(kind: ImportKind, port: Int): String =
        if (port == 8920 || port == 443 || port == 9443) "https" else "http"

    private fun buildServerUrl(scheme: String, host: String, port: Int): String {
        val hostPart = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
        val portPart = if (port > 0) ":$port" else ""
        return "$scheme://$hostPart$portPart"
    }

    private fun splitUserInfo(userInfo: String): Pair<String, String> {
        if (userInfo.isBlank()) return "" to ""
        val idx = userInfo.indexOf(':')
        val user = if (idx >= 0) userInfo.substring(0, idx) else userInfo
        val pass = if (idx >= 0) userInfo.substring(idx + 1) else ""
        return urlDecode(user) to urlDecode(pass)
    }

    private fun urlDecode(s: String): String =
        runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private fun parseQuery(query: String?): Map<String, String> {
        if (query.isNullOrBlank()) return emptyMap()
        return query.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else pair.substring(0, idx).lowercase() to urlDecode(pair.substring(idx + 1))
        }.toMap()
    }

    private fun finish(
        kind: ImportKind, name: String, serverUrl: String, path: String,
        username: String, password: String, note: String
    ): ParsedMount {
        val missing = mutableListOf<String>()
        if (serverUrl.isBlank()) missing.add("服务器地址")
        if (kind != ImportKind.SUBSCRIPTION) {
            if (username.isBlank()) missing.add("账号")
            if (password.isBlank()) missing.add("密码")
        }
        return ParsedMount(
            kind = kind, name = name, serverUrl = serverUrl,
            path = path.ifBlank { "/dav" }, username = username, password = password,
            missing = missing, note = note
        )
    }
}

/**
 * Bulusky 全量同步推送（手机 -> 其他端）：确认后加密推送
 * 直播订阅 + 挂载（含解密后密码，仅加密传输）+ 观看记录 + 收藏 + 设置。
 *
 * 协议 v2（与电视端 QrSubscriptionServer 严格对应）：
 *   POST {base}/sync，body {v:2, deviceId, deviceName, confirm, salt, payloadEnc}，
 *   不带 Authorization/token/pairing 任何字段或请求头——配对秘密永不上网。
 *   PSK 材料 = "bulusky-sync-v2\n" + token + "\n" + pairingCode（二维码无 pairing 时取 token），
 *   密钥 = HKDF-SHA256(PSK, 随机 salt 16 字节, info="bulusky-sync-v2/request")，
 *   payloadEnc = Base64(IV12 || AES-256-GCM(明文JSON，含 sentAt))，
 *   AAD="bulusky-sync-v2|<deviceId>|<confirm 1/0>"。
 *   成功响应 responseEnc 以 info="bulusky-sync-v2/response" 加密回送，
 *   本端解密验不过一律不报成功。旧版 v1 明文令牌协议已停用：对方回
 *   upgrade_required/bad_version 时明示升级，不静默降级。
 * 安全等级：防局域网被动嗅探（得不到 token/pairing，载荷与成功响应皆密文）；
 * 不防主动中间人冒充接收端（首次信任来自二维码光学通道 + 电视端遥控确认）。
 * 首次配对 confirm=true；已可信设备 confirm=false 免确认自动同步。
 */
object BuluskySyncClient {

    data class SyncCounts(
        val subscriptions: Int, val mounts: Int, val history: Int,
        val favorites: Int, val settings: Int
    )

    fun counts(store: MobileStore): SyncCounts = SyncCounts(
        subscriptions = store.subscriptions.size,
        // 本地 SAF 挂载不参与同步（对方无授权），计数与实际同步数一致
        mounts = store.mountCount() - store.allLocalMounts(includeDisabled = true).size,
        history = store.history.size,
        favorites = store.favoriteKeys.size + store.likedLibraryIds.size,
        settings = 12 // 自动更新/间隔/合并/死链/自动换线/解码/玻璃/EPG/受保护等白名单项
    )

    /** 明文载荷从 MobileStore 真实数据组装；密码哈希不外发。 */
    fun buildPayload(store: MobileStore): JSONObject {
        val mounts = JSONArray()
        store.allWebDavMounts(includeDisabled = true).forEach { m ->
            mounts.put(JSONObject()
                .put("type", "WebDAV").put("name", m.name)
                .put("serverUrl", m.serverUrl).put("path", m.path)
                .put("username", m.username).put("password", m.password))
        }
        store.allMediaServers(includeDisabled = true).forEach { m ->
            mounts.put(JSONObject()
                .put("type", m.type).put("name", m.name)
                .put("serverUrl", m.serverUrl)
                .put("username", m.username).put("password", m.password))
        }
        return JSONObject()
            .put("subscriptions", JSONArray().apply {
                store.subscriptions.forEach { s ->
                    put(JSONObject().put("name", s.name).put("url", s.url).put("enabled", s.enabled))
                }
            })
            .put("mounts", mounts)
            .put("history", JSONArray().apply {
                store.history.forEach { h ->
                    put(JSONObject().put("title", h.title).put("url", h.url).put("kind", h.kind)
                        .put("ts", h.ts).put("posterUrl", h.posterUrl).put("refId", h.refId)
                        .put("positionMs", h.positionMs).put("durationMs", h.durationMs))
                }
            })
            .put("favorites", JSONObject()
                .put("live", JSONArray(store.favoriteKeys.toList()))
                .put("library", JSONArray(store.likedLibraryIds.toList())))
            // 设置白名单与 TV 接收端对齐（键名/取值格式按 TV applySyncPayload）；
            // 绝不外发 AI Key、密码哈希、媒体服务器 token/userId
            .put("settings", JSONObject()
                .put("glassMode", store.glassMode.name.lowercase())
                .put("glassStrength", (store.glassStrength * 100).toInt())
                .put("protectedEnabled", store.protectedEnabled)
                .put("protectedGroups", JSONArray(store.protectedGroups.toList()))
                .put("subAutoUpdate", store.subAutoUpdate)
                .put("subIntervalHours", store.subIntervalHours)
                .put("mergeChannels", store.mergeChannels)
                .put("deadRoutePrune", store.deadRoutePrune)
                .put("autoFailover", store.autoFailover)
                .put("decodeMode", store.decodeMode)
                .put("epgUrl", store.epgUrl))
    }

    /** HKDF-SHA256（RFC 5869），与电视端实现逐字节一致。 */
    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        val out = java.io.ByteArrayOutputStream()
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

    /** v2 请求加密：返回 payloadEnc（Base64 IV12||密文），AAD 绑定 deviceId 与 confirm。 */
    private fun encryptPayloadV2(
        plainJson: String,
        salt: ByteArray,
        pairingCode: String,
        token: String,
        deviceId: String,
        confirm: Boolean
    ): String {
        val effectivePairing = pairingCode.ifBlank { token }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            syncKeyV2(salt, token, effectivePairing, "bulusky-sync-v2/request"),
            GCMParameterSpec(128, iv)
        )
        cipher.updateAAD(
            ("bulusky-sync-v2|" + deviceId + "|" + if (confirm) "1" else "0")
                .toByteArray(Charsets.UTF_8)
        )
        val body = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + body, Base64.NO_WRAP)
    }

    /** v2 成功响应解密验真；失败返回 null，调用方不得报同步成功。 */
    private fun decryptResponseV2(
        responseEnc: String,
        salt: ByteArray,
        pairingCode: String,
        token: String,
        deviceId: String
    ): JSONObject? {
        val effectivePairing = pairingCode.ifBlank { token }
        val raw = runCatching { Base64.decode(responseEnc, Base64.DEFAULT) }.getOrNull()
            ?: return null
        if (raw.size <= 12 + 16) return null
        val plain = runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                syncKeyV2(salt, token, effectivePairing, "bulusky-sync-v2/response"),
                GCMParameterSpec(128, raw.copyOfRange(0, 12))
            )
            cipher.updateAAD(("bulusky-sync-v2/response|" + deviceId).toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8)
        }.getOrNull() ?: return null
        return runCatching { JSONObject(plain) }.getOrNull()
    }

    /** 真推送；confirm=false 仅用于已可信设备免确认自动同步。返回 (是否成功, 说明)。 */
    suspend fun push(
        store: MobileStore,
        target: BuluskySyncTarget,
        confirm: Boolean = true
    ): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val base = target.baseUrl.trimEnd('/')
            val endpoint = if (base.endsWith("/sync")) base else "$base/sync"
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val payload = buildPayload(store).put("sentAt", System.currentTimeMillis())
            val payloadEnc = encryptPayloadV2(
                payload.toString(), salt, target.pairingCode, target.token,
                store.deviceId, confirm
            )
            val body = JSONObject()
                .put("v", 2)
                .put("deviceId", store.deviceId)
                .put("deviceName", Build.MODEL ?: "Android 手机")
                .put("confirm", confirm)
                .put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                .put("payloadEnc", payloadEnc)
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    // 电视端遥控确认最长 60 秒，读超时必须覆盖确认+应用全程。
                    readTimeout = 75_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    // 不发送 Authorization/token/pairing：配对秘密只参与本地密钥派生。
                }
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val responseText = runCatching {
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                }.getOrDefault("")
                val responseJson = runCatching { JSONObject(responseText) }.getOrNull()
                val serverCode = responseJson?.optString("code").orEmpty()
                val serverError = responseJson?.optString("error").orEmpty()
                when {
                    code in 200..299 -> {
                        val responseEnc = responseJson?.optString("responseEnc").orEmpty()
                        val verified = if (responseEnc.isBlank()) null else decryptResponseV2(
                            responseEnc, salt, target.pairingCode, target.token, store.deviceId
                        )
                        if (verified != null && verified.optBoolean("ok", false)) {
                            true to verified.optString("message").ifBlank { "同步成功" }
                        } else {
                            false to "对方响应无法验证（可能版本过旧），请升级对方设备后重新扫码"
                        }
                    }
                    serverCode == "upgrade_required" || serverCode == "bad_version" ->
                        false to serverError.ifBlank { "对方同步协议过旧，请升级对方设备后重新扫码" }
                    serverCode == "tv_rejected" ->
                        false to "电视端已拒绝或确认超时，未同步任何数据"
                    serverCode == "decrypt_failed" || code == 401 ->
                        false to "配对已失效，请在对方设备重新打开二维码再扫"
                    serverError.isNotBlank() -> false to serverError
                    code == 403 -> false to "对方拒绝了同步，请在对方设备上确认后重试"
                    else -> false to "同步失败（HTTP $code），请确认两台设备在同一网络"
                }
            } catch (_: Exception) {
                false to "连接对方设备失败，请确认两台设备在同一局域网且对方同步页已打开"
            } finally {
                conn?.disconnect()
            }
        }
}
