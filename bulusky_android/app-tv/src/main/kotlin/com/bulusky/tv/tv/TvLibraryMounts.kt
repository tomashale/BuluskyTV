package com.bulusky.tv.tv

import android.content.Context
import android.util.Log
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties

/** 挂载类型：WebDAV / Emby / Jellyfin / 本地目录（本地走 SAF 目录授权，见影视库页）。 */
enum class TvMountType(val label: String) {
    WEBDAV("WebDAV"),
    EMBY("Emby"),
    JELLYFIN("Jellyfin"),
    LOCAL("本地目录")
}

data class TvMount(
    val id: String = UUID.randomUUID().toString().take(8),
    val type: TvMountType = TvMountType.WEBDAV,
    val name: String = "",
    val serverUrl: String = "",
    val path: String = "/dav",
    val username: String = "",
    val password: String = "",
    val token: String = "",
    val userId: String = "",
    val enabled: Boolean = true
) {
    fun displayName(): String = name.ifBlank {
        val host = serverUrl.removePrefix("http://").removePrefix("https://").substringBefore("/")
        if (host.isBlank()) type.label else "${type.label} · $host"
    }

    fun toWebDavConfig(): TvWebDavConfig = TvWebDavConfig(serverUrl, path, username, password)
}

/**
 * 挂载导入结果：[added] 新增、[updated] 已有挂载被更新（名称/密码/启用状态变化）、
 * [skipped] 无效条目或与已有完全相同而跳过、[total] 落盘后挂载总数，
 * [mounts] 为落盘后重新加载的列表（密码已走加密存储往返，可直接刷新界面）。
 */
data class TvMountImportResult(
    val added: Int,
    val updated: Int,
    val skipped: Int,
    val total: Int,
    val mounts: List<TvMount>
)

/** 凭据只加密存本机（Android KeyStore AES-GCM），不进明文配置、不上云。 */
object TvCrypto {
    private const val ALIAS = "bulusky_tv_credentials"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            "enc1:" + Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(body, Base64.NO_WRAP)
        }.getOrDefault("")
    }

    fun decrypt(stored: String): String = decryptOrNull(stored).orEmpty()

    /**
     * 解密并区分失败：空串返回 ""；enc1: 密文损坏/密钥失效返回 null（调用方必须
     * 明示并保留原数据，绝不把失败当空值静默覆盖）；非 enc1: 格式返回 null。
     */
    fun decryptOrNull(stored: String): String? {
        if (stored.isEmpty()) return ""
        if (!stored.startsWith("enc1:")) return null
        return runCatching {
            val parts = stored.split(":")
            require(parts.size == 3)
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val body = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(body), Charsets.UTF_8)
        }.getOrNull()
    }
}

/**
 * 多挂载存储：整份 mounts_json（含 serverUrl/path/username/userId/name 与
 * 内层密码/令牌密文）以 TvCrypto(KeyStore AES-GCM) 整体加密存 SharedPreferences，
 * 备份 mounts_json_backup 同样只存密文。旧版明文 JSON 在 load 时解析后立即
 * 迁移为密文（主记录与备份一并加密，不留明文副本）。保存前备份上一版；
 * 加密失败时中止保存并保留旧数据，绝不写空串/明文兜底。
 * 解密/解析失败经 [lastLoadError]/[lastSaveError] 明示（UI 应展示并引导重新填写），
 * 主记录坏时尝试备份；两者都坏返回空且不覆盖、不删除原密文与备份。
 * 旧版单 WebDAV 配置只迁移一次（迁移标记落盘）：迁移后清除旧 prefs 全部
 * 地址/账号/密码键；挂载记录键已存在（含删光后的空数组）时绝不再迁移，
 * 删除最后一挂载不会复活。
 */
object TvMountStore {
    private const val PREF_NAME = "bulusky_tv_mounts"
    private const val KEY_JSON = "mounts_json"
    private const val KEY_BACKUP = "mounts_json_backup"
    private const val KEY_MIGRATION_DONE = "legacy_webdav_migration_done_v1"

    /** 最近一次加载错误（解密失败/记录损坏/凭据解密失败），成功加载后清空。UI 须展示。 */
    @Volatile
    var lastLoadError: String? = null
        private set

    /** 最近一次保存错误（加密失败已中止保存、旧数据保留），成功保存后清空。UI 须展示。 */
    @Volatile
    var lastSaveError: String? = null
        private set

    @Synchronized
    fun load(context: Context): List<TvMount> {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (sp.contains(KEY_JSON)) {
            // 已有挂载记录（含空数组=用户删光）：只做旧凭据清理，永不迁移复活。
            if (!sp.getBoolean(KEY_MIGRATION_DONE, false)) {
                sp.edit().putBoolean(KEY_MIGRATION_DONE, true).apply()
                TvWebDavScanner.clearLegacyConfig(context)
            }
            val raw = sp.getString(KEY_JSON, null)
            if (raw.isNullOrBlank()) {
                lastLoadError = null
                return emptyList()
            }
            val decoded = decodeStored(raw)
            if (decoded != null) {
                val (mounts, credentialErrors) = decoded
                lastLoadError = if (credentialErrors > 0) {
                    "有 $credentialErrors 个挂载的密码/令牌解密失败，请重新填写该挂载凭据"
                } else null
                if (credentialErrors > 0) {
                    Log.w("BuluskyMounts", "mount credential decrypt failed count=$credentialErrors")
                }
                // 旧版明文 JSON：立即迁移为整体密文（备份同步加密），不留明文。
                // 凭据解密失败时不迁移保存，避免把失败的空密码写回覆盖原密文。
                if (!raw.startsWith("enc1:") && credentialErrors == 0) save(context, mounts)
                return mounts
            }
            // 主记录解密/解析失败：尝试备份；备份可用则明示恢复，绝不覆盖原密文。
            val backup = sp.getString(KEY_BACKUP, null)
            val backupDecoded = if (!backup.isNullOrBlank()) decodeStored(backup) else null
            if (backupDecoded != null) {
                lastLoadError = "挂载记录损坏，已从备份恢复；请检查挂载列表是否完整"
                Log.w("BuluskyMounts", "mounts_json undecodable; recovered from backup")
                if (!backup!!.startsWith("enc1:") && backupDecoded.second == 0) {
                    save(context, backupDecoded.first)
                }
                return backupDecoded.first
            }
            lastLoadError = "挂载记录解密失败且备份不可用，原始数据已保留未覆盖，请重新添加挂载"
            Log.w("BuluskyMounts", "mounts_json and backup undecodable; keeping originals")
            return emptyList()
        }
        if (sp.getBoolean(KEY_MIGRATION_DONE, false)) {
            TvWebDavScanner.clearLegacyConfig(context)
            return emptyList()
        }
        // 首次且无挂载记录：迁移旧版单 WebDAV 配置一次，随后清旧键并落标记。
        val legacy = TvWebDavScanner.loadConfig(context)
        sp.edit().putBoolean(KEY_MIGRATION_DONE, true).apply()
        if (legacy.serverUrl.isNotBlank()) {
            val migrated = listOf(
                TvMount(
                    type = TvMountType.WEBDAV,
                    serverUrl = legacy.serverUrl,
                    path = legacy.path,
                    username = legacy.username,
                    password = legacy.password
                )
            )
            save(context, migrated)
            TvWebDavScanner.clearLegacyConfig(context)
            return migrated
        }
        TvWebDavScanner.clearLegacyConfig(context)
        return emptyList()
    }

    /**
     * 整体加密保存。返回是否真落盘：任一凭据或整份 JSON 加密失败时中止、
     * 保留旧主记录与旧备份、置 [lastSaveError]，绝不写空串/明文假装成功。
     * 备份只写密文：上一版已是密文且可解密才原样备份；上一版明文先加密再备份；
     * 上一版已损坏则保留既有备份不被坏数据覆盖。
     */
    @Synchronized
    fun save(context: Context, mounts: List<TvMount>): Boolean {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val arr = JSONArray()
        for (m in mounts) {
            val passwordEnc = TvCrypto.encrypt(m.password)
            val tokenEnc = TvCrypto.encrypt(m.token)
            if ((m.password.isNotEmpty() && passwordEnc.isEmpty()) ||
                (m.token.isNotEmpty() && tokenEnc.isEmpty())
            ) {
                lastSaveError = "挂载凭据加密失败，未保存，旧挂载记录已保留"
                Log.w("BuluskyMounts", "mount credential encrypt failed; save aborted")
                return false
            }
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("type", m.type.name)
                    .put("name", m.name)
                    .put("serverUrl", m.serverUrl)
                    .put("path", m.path)
                    .put("username", m.username)
                    .put("passwordEnc", passwordEnc)
                    .put("tokenEnc", tokenEnc)
                    .put("userId", m.userId)
                    .put("enabled", m.enabled)
            )
        }
        val encrypted = TvCrypto.encrypt(arr.toString())
        if (encrypted.isEmpty()) {
            lastSaveError = "挂载记录加密失败，未保存，旧挂载记录已保留"
            Log.w("BuluskyMounts", "mounts_json encrypt failed; save aborted")
            return false
        }
        val editor = sp.edit()
        val previous = sp.getString(KEY_JSON, null)
        if (!previous.isNullOrBlank() && previous != encrypted) {
            val backupValue = when {
                previous.startsWith("enc1:") ->
                    if (TvCrypto.decryptOrNull(previous) != null) previous else null
                decodeStored(previous) != null -> TvCrypto.encrypt(previous).ifEmpty { null }
                else -> null
            }
            // backupValue 为 null（上一版损坏/加密不可用）时保留既有备份，不覆盖。
            if (backupValue != null) editor.putString(KEY_BACKUP, backupValue)
        }
        val committed = editor.putString(KEY_JSON, encrypted)
            .putBoolean(KEY_MIGRATION_DONE, true)
            .commit()
        if (!committed) {
            lastSaveError = "挂载记录写入失败，旧挂载记录已保留"
            return false
        }
        lastSaveError = null
        // 保存（含删光）后清旧单 WebDAV 配置全部键，杜绝删光后迁移复活。
        TvWebDavScanner.clearLegacyConfig(context)
        return true
    }

    /**
     * 合并导入挂载（扫码同步用）：与现有挂载按
     * 类型 + 规范化服务器地址 + 路径 + 用户名 去重，入参内部重复同样合并（后者胜）。
     * 已有挂载保留原 id 与 Emby/Jellyfin 登录令牌；名称/启用状态以导入为准，
     * 密码导入非空才覆盖（为空保留本地密码），密码变化时清掉旧令牌强制重新登录。
     * 不删除本地已有挂载。结果经 [save] 加密落盘（保存前备份上一版）并重新加载返回。
     * 涉及 KeyStore 加解密，调用方应在后台线程执行。
     */
    @Synchronized
    fun importMounts(context: Context, incoming: List<TvMount>): TvMountImportResult {
        val existing = load(context).toMutableList()
        val indexByKey = HashMap<String, Int>()
        existing.forEachIndexed { index, mount ->
            if (!indexByKey.containsKey(mountKey(mount))) indexByKey[mountKey(mount)] = index
        }
        var added = 0
        var updated = 0
        var skipped = 0
        for (raw in incoming) {
            val candidate = normalizeIncoming(raw)
            if (candidate == null) {
                skipped++
                continue
            }
            val key = mountKey(candidate)
            val index = indexByKey[key]
            if (index == null) {
                existing.add(candidate)
                indexByKey[key] = existing.lastIndex
                added++
            } else {
                val old = existing[index]
                val passwordChanged = candidate.password.isNotBlank() &&
                    candidate.password != old.password
                val merged = old.copy(
                    name = candidate.name.ifBlank { old.name },
                    password = if (candidate.password.isNotBlank()) candidate.password else old.password,
                    token = if (passwordChanged) "" else old.token,
                    userId = if (passwordChanged) "" else old.userId,
                    enabled = candidate.enabled
                )
                if (merged != old) {
                    existing[index] = merged
                    updated++
                } else {
                    skipped++
                }
            }
        }
        val saved = save(context, existing)
        val persisted = load(context)
        // 加密保存失败时不假报新增/更新，原因见 lastSaveError。
        return if (saved) {
            TvMountImportResult(added, updated, skipped, persisted.size, persisted)
        } else {
            TvMountImportResult(0, 0, skipped + added + updated, persisted.size, persisted)
        }
    }

    /**
     * 按扫码同步明文协议导入 mounts 数组：
     * [{"type":"webdav|emby|jellyfin|local","name","address","port","path",
     *   "username","password","enabled"}]
     * address 可为纯主机/IP 或带 scheme 的地址，port 为独立字段（>0 时以它为准）；
     * 也兼容 address 缺失时取 serverUrl/url/host 字段。type 缺失默认 WebDAV，
     * 无法识别的 type 跳过该条（不猜测）。合并去重与加密存储见 [importMounts]。
     */
    @Synchronized
    fun importMountsJson(context: Context, mounts: JSONArray?): TvMountImportResult {
        if (mounts == null || mounts.length() == 0) {
            val current = load(context)
            return TvMountImportResult(0, 0, 0, current.size, current)
        }
        val incoming = mutableListOf<TvMount>()
        var invalid = 0
        for (i in 0 until mounts.length()) {
            val obj = mounts.optJSONObject(i)
            if (obj == null) {
                invalid++
                continue
            }
            val typeRaw = obj.optString("type", "").trim()
            val type = parseMountType(typeRaw)
            if (type == null) {
                invalid++
                continue
            }
            val address = listOf("address", "serverUrl", "url", "host")
                .firstNotNullOfOrNull { key ->
                    obj.optString(key, "").trim().takeIf { it.isNotEmpty() }
                }.orEmpty()
            val port = obj.optInt("port", 0)
            val path = obj.optString("path", "").trim()
                .ifBlank { if (type == TvMountType.WEBDAV) "/dav" else "" }
            incoming.add(
                TvMount(
                    type = type,
                    name = obj.optString("name", "").trim(),
                    serverUrl = buildServerUrl(address, port, type),
                    path = path,
                    username = obj.optString("username", "").trim(),
                    password = obj.optString("password", ""),
                    enabled = obj.optBoolean("enabled", true)
                )
            )
        }
        val result = importMounts(context, incoming)
        return result.copy(skipped = result.skipped + invalid)
    }

    private fun parseMountType(raw: String): TvMountType? = when (raw.lowercase()) {
        "" -> TvMountType.WEBDAV
        "webdav" -> TvMountType.WEBDAV
        "emby" -> TvMountType.EMBY
        "jellyfin" -> TvMountType.JELLYFIN
        "local" -> TvMountType.LOCAL
        else -> runCatching { TvMountType.valueOf(raw.uppercase()) }.getOrNull()
    }

    /** 规范化一条待导入挂载；地址为空（本地目录地址与路径皆空）视为无效返回 null。 */
    private fun normalizeIncoming(raw: TvMount): TvMount? {
        val serverUrl = buildServerUrl(raw.serverUrl, 0, raw.type)
        val path = raw.path.trim().ifBlank {
            if (raw.type == TvMountType.WEBDAV) "/dav" else ""
        }
        if (serverUrl.isBlank() && path.isBlank()) return null
        if (raw.type != TvMountType.LOCAL && serverUrl.isBlank()) return null
        return raw.copy(
            name = raw.name.trim(),
            serverUrl = serverUrl.ifBlank { path },
            path = path,
            username = raw.username.trim()
        )
    }

    /**
     * 由 address + port 组装服务器地址：无 scheme 时补 http（port=443 补 https），
     * 显式 port 覆盖地址内端口，默认端口（80/443）省略，地址内基础路径保留。
     * 本地目录（SAF URI/路径）原样返回。
     */
    private fun buildServerUrl(addressRaw: String, port: Int, type: TvMountType): String {
        var address = addressRaw.trim()
        if (address.isEmpty()) return ""
        if (type == TvMountType.LOCAL) return address
        val hasScheme = address.startsWith("http://", true) ||
            address.startsWith("https://", true)
        if (!hasScheme) {
            address = (if (port == 443) "https://" else "http://") + address
        }
        val uri = runCatching { URI(address) }.getOrNull()
        val host = uri?.host
        if (uri == null || host.isNullOrBlank()) return address.trimEnd('/')
        val scheme = (uri.scheme ?: "http").lowercase()
        val hostForUrl = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val effectivePort = when {
            port in 1..65535 -> port
            uri.port != -1 -> uri.port
            else -> -1
        }
        val isDefaultPort = (scheme == "http" && effectivePort == 80) ||
            (scheme == "https" && effectivePort == 443)
        val basePath = uri.rawPath.orEmpty().trimEnd('/')
        return buildString {
            append(scheme).append("://").append(hostForUrl)
            if (effectivePort != -1 && !isDefaultPort) append(':').append(effectivePort)
            append(basePath)
        }
    }

    /** 去重键：类型 + 规范化地址（scheme/host 小写、默认端口省略）+ 路径 + 用户名（小写）。 */
    private fun mountKey(mount: TvMount): String {
        val url = buildServerUrl(mount.serverUrl, 0, mount.type)
        val schemeEnd = url.indexOf("://")
        val keyUrl = if (schemeEnd >= 0) {
            val rest = url.substring(schemeEnd + 3)
            val hostPart = rest.substringBefore("/")
            val pathPart = rest.substringAfter("/", "")
            url.substring(0, schemeEnd).lowercase() + "://" + hostPart.lowercase() +
                (if (pathPart.isEmpty()) "" else "/$pathPart")
        } else {
            url
        }
        var path = mount.path.trim()
        if (path.isBlank() && mount.type == TvMountType.WEBDAV) path = "/dav"
        if (path.isNotEmpty() && !path.startsWith("/")) path = "/$path"
        if (path.length > 1) path = path.trimEnd('/')
        return listOf(
            mount.type.name,
            keyUrl,
            path,
            mount.username.trim().lowercase()
        ).joinToString("|")
    }

    /**
     * 解码一份已存储记录：enc1: 整体密文先解密，旧版明文 JSON 直接解析。
     * 返回 (挂载列表, 凭据解密失败数)；整份解密/解析失败返回 null（与空列表区分）。
     */
    private fun decodeStored(raw: String): Pair<List<TvMount>, Int>? {
        val json = if (raw.startsWith("enc1:")) {
            TvCrypto.decryptOrNull(raw) ?: return null
        } else raw
        return parseOrNull(json)
    }

    private fun parseOrNull(raw: String): Pair<List<TvMount>, Int>? = runCatching {
        val arr = JSONArray(raw)
        val out = mutableListOf<TvMount>()
        var credentialErrors = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val type = runCatching { TvMountType.valueOf(o.optString("type", "WEBDAV")) }
                .getOrDefault(TvMountType.WEBDAV)
            val passwordEnc = o.optString("passwordEnc", "")
            val tokenEnc = o.optString("tokenEnc", "")
            val password = TvCrypto.decryptOrNull(passwordEnc)
            val token = TvCrypto.decryptOrNull(tokenEnc)
            if ((passwordEnc.isNotBlank() && password.isNullOrEmpty()) ||
                (tokenEnc.isNotBlank() && token.isNullOrEmpty())
            ) credentialErrors++
            out.add(
                TvMount(
                    id = o.optString("id", UUID.randomUUID().toString().take(8)),
                    type = type,
                    name = o.optString("name", ""),
                    serverUrl = o.optString("serverUrl", ""),
                    path = o.optString("path", "/dav"),
                    username = o.optString("username", ""),
                    password = password.orEmpty(),
                    token = token.orEmpty(),
                    userId = o.optString("userId", ""),
                    enabled = o.optBoolean("enabled", true)
                )
            )
        }
        out to credentialErrors
    }.getOrNull()

}

/**
 * Emby / Jellyfin 客户端（与 app-mobile 同步包同源实现，适配 TV 的 TvMediaItem）：
 * 账号登录换令牌、拉电影/剧集/单集、海报与直连播放地址，令牌只加密存本机。
 */
object TvMediaServerClient {

    private fun base(mount: TvMount): String {
        var addr = mount.serverUrl.trim().trimEnd('/')
        if (addr.isNotEmpty() && !addr.startsWith("http://", true) && !addr.startsWith("https://", true)) {
            addr = "http://$addr"
        }
        return addr
    }

    private fun authHeader(token: String = ""): Map<String, String> {
        val value = buildString {
            append("MediaBrowser Client=\"Bulusky\", Device=\"Android TV\", DeviceId=\"bulusky-tv\", Version=\"1.0\"")
            if (token.isNotBlank()) append(", Token=\"$token\"")
        }
        return mapOf("Authorization" to value, "X-Emby-Authorization" to value)
    }

    private fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        jsonBody: JSONObject? = null
    ): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 15000
            requestMethod = method
            instanceFollowRedirects = true
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (jsonBody != null) {
                conn.outputStream.use { it.write(jsonBody.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return code to body
        } finally {
            conn.disconnect()
        }
    }

    /** 登录并返回更新后的挂载（含令牌与用户标识），失败返回中文原因。 */
    suspend fun login(mount: TvMount): Pair<TvMount?, String> = withContext(Dispatchers.IO) {
        val root = base(mount)
        if (root.isBlank()) return@withContext null to "请输入服务器地址"
        try {
            val (code, body) = request(
                "$root/Users/AuthenticateByName", "POST", authHeader(),
                JSONObject().put("Username", mount.username).put("Pw", mount.password)
            )
            when {
                code in 200..299 -> {
                    val obj = JSONObject(body)
                    val token = obj.optString("AccessToken")
                    val userId = obj.optJSONObject("User")?.optString("Id").orEmpty()
                    if (token.isBlank() || userId.isBlank()) null to "登录响应异常，请检查服务器"
                    else mount.copy(serverUrl = root, token = token, userId = userId) to "登录成功"
                }
                code == 401 || code == 403 -> null to "账号或密码不正确"
                else -> null to "服务器响应异常，请检查地址"
            }
        } catch (_: Exception) {
            null to "连接失败，请检查网络与地址"
        }
    }

    /**
     * 拉取影视库：StartIndex/Limit 分页直到 TotalRecordCount 或短页，不再只取前 1000 条。
     * 单页失败时若已有部分结果则返回部分结果并明示不完整，绝不假装全量。
     * updatedAt 取服务器 DateCreated（回退 PremiereDate），无真实时间记 0，不造假为当前时间。
     */
    suspend fun fetchLibrary(mount: TvMount): Pair<List<TvMediaItem>, String?> = withContext(Dispatchers.IO) {
        val root = base(mount)
        if (root.isBlank() || mount.token.isBlank() || mount.userId.isBlank()) {
            return@withContext emptyList<TvMediaItem>() to "尚未登录媒体服务器"
        }
        try {
            val playHeaders = mapOf("Authorization" to "MediaBrowser Token=\"${mount.token}\"")
            val result = mutableListOf<TvMediaItem>()
            val seenIds = HashSet<String>()
            var startIndex = 0
            var totalRecordCount = Int.MAX_VALUE
            var incomplete = false
            while (startIndex < totalRecordCount && result.size < MAX_LIBRARY_ITEMS) {
                val query = "Recursive=true&IncludeItemTypes=Movie,Series" +
                    "&Fields=Overview,ProductionYear,CommunityRating,Genres,DateCreated,PremiereDate" +
                    "&StartIndex=$startIndex&Limit=$PAGE_SIZE"
                val (code, body) = request("$root/Users/${mount.userId}/Items?$query", headers = authHeader(mount.token))
                if (code !in 200..299) {
                    if (result.isEmpty()) {
                        return@withContext emptyList<TvMediaItem>() to
                            if (code == 401 || code == 403) "登录已失效，请重新登录" else "读取影视库失败，请稍后重试"
                    }
                    incomplete = true
                    break
                }
                val page = JSONObject(body)
                totalRecordCount = page.optInt("TotalRecordCount", -1)
                    .takeIf { it >= 0 } ?: Int.MAX_VALUE
                val items = page.optJSONArray("Items")
                if (items == null || items.length() == 0) break
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val id = item.optString("Id")
                    val name = item.optString("Name", "未命名")
                    val type = item.optString("Type")
                    if (id.isBlank() || !seenIds.add(id)) continue
                    val year = item.optInt("ProductionYear", 0).takeIf { it > 0 }?.toString().orEmpty()
                    val rating = item.optDouble("CommunityRating", 0.0).takeIf { it > 0 }
                        ?.let { String.format(java.util.Locale.US, "%.1f", it) }.orEmpty()
                    val genre = item.optJSONArray("Genres")?.optString(0).orEmpty()
                    val isSeries = type.equals("Series", true)
                    val episodes = if (isSeries) fetchEpisodes(root, mount, id, playHeaders) else emptyList()
                    result.add(
                        TvMediaItem(
                            id = "mount:${mount.id}:$id",
                            title = name,
                            category = if (isSeries) "电视剧" else "电影",
                            genre = genre,
                            region = "",
                            year = year,
                            rating = rating,
                            subText = when {
                                isSeries && episodes.isNotEmpty() -> "共 ${episodes.size} 集 · ${mount.displayName()}"
                                else -> listOf(year, mount.displayName()).filter { it.isNotBlank() }.joinToString(" · ")
                            },
                            posterUrl = "$root/Items/$id/Images/Primary",
                            playUrl = if (isSeries) episodes.firstOrNull()?.second.orEmpty()
                                else "$root/Videos/$id/stream?static=true",
                            updatedAt = parseServerDate(item.optString("DateCreated"))
                                ?: parseServerDate(item.optString("PremiereDate")) ?: 0L,
                            headers = playHeaders,
                            episodes = episodes
                        )
                    )
                }
                startIndex += items.length()
                if (items.length() < PAGE_SIZE) break
            }
            if (result.isEmpty()) {
                emptyList<TvMediaItem>() to "影视库为空"
            } else {
                result to if (incomplete) "影视库读取不完整（已加载 ${result.size} 条），请稍后重试" else null
            }
        } catch (_: Exception) {
            emptyList<TvMediaItem>() to "读取影视库失败，请检查网络后重试"
        }
    }

    /** 解析 Emby/Jellyfin ISO8601 时间（可带 7 位小数/时区），失败返回 null。 */
    private fun parseServerDate(raw: String?): Long? {
        var text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        // 小数秒截到毫秒（服务器常见 .0000000Z），SimpleDateFormat 只认 3 位。
        text = Regex("""(\.\d{3})\d+""").replace(text) { it.groupValues[1] }
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSS",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd"
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                val format = java.text.SimpleDateFormat(pattern, java.util.Locale.US)
                format.isLenient = false
                if (pattern.endsWith("'Z'")) {
                    format.timeZone = java.util.TimeZone.getTimeZone("UTC")
                }
                format.parse(text)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private const val PAGE_SIZE = 500
    private const val MAX_LIBRARY_ITEMS = 20_000

    private fun fetchEpisodes(
        root: String,
        mount: TvMount,
        seriesId: String,
        playHeaders: Map<String, String>
    ): List<Pair<String, String>> {
        return runCatching {
            val user = URLEncoder.encode(mount.userId, "UTF-8")
            val (code, body) = request(
                "$root/Shows/$seriesId/Episodes?UserId=$user&Fields=Overview",
                headers = authHeader(mount.token)
            )
            if (code !in 200..299) return emptyList()
            val items = JSONObject(body).optJSONArray("Items") ?: return emptyList()
            (0 until items.length()).mapNotNull { i ->
                val ep = items.optJSONObject(i) ?: return@mapNotNull null
                val epId = ep.optString("Id")
                if (epId.isBlank()) null
                else ep.optString("Name", "第 ${i + 1} 集") to "$root/Videos/$epId/stream?static=true"
            }
        }.getOrDefault(emptyList())
    }
}
