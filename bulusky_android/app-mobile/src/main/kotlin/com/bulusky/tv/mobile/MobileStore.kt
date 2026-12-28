package com.bulusky.tv.mobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class GlassMode { GLASS, SOLID, SYSTEM }

data class MobileSubscription(val id: String, val name: String, val url: String, val enabled: Boolean = true)

data class MobileChannel(
    val id: String,
    val name: String,
    val group: String,
    val url: String,
    val tvgId: String = "",
    val logoUrl: String = "",
    val headers: Map<String, String> = emptyMap(),
    val sourceId: String = ""
)

/** 同名（或同 tvg-id）多源合并后的一行，routes 为可切换线路。 */
data class MergedChannel(
    val key: String,
    val name: String,
    val group: String,
    val logoUrl: String,
    val routes: List<MobileChannel>
)

data class HistoryEntry(
    val title: String,
    val url: String,
    val kind: String, // live / library
    val ts: Long,
    val posterUrl: String = "",
    val refId: String = ""
)

data class LibraryEpisode(val title: String, val url: String, val headers: Map<String, String> = emptyMap())

data class LibraryEntry(
    val id: String,
    val title: String,
    val playUrl: String,
    val posterUrl: String = "",
    val posterHeaders: Map<String, String> = emptyMap(),
    val year: String = "",
    val ratingText: String = "",
    val overview: String = "",
    val subText: String = "",
    val sourceLabel: String = "",
    val headers: Map<String, String> = emptyMap(),
    val episodes: List<LibraryEpisode> = emptyList(),
    val updatedAt: Long = 0L
)

data class WebDavMount(
    val serverUrl: String = "", val path: String = "/dav",
    val username: String = "", val password: String = "", val name: String = ""
)
data class MediaServerMount(
    val type: String = "Emby", // Emby / Jellyfin
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val token: String = "",
    val userId: String = "",
    val name: String = ""
)

/**
 * 已确认同步过的可信设备：地址 + token 哈希做身份识别；
 * token 本身只以 KeyStore 加密形式存本机（tokenEnc），供后续一键自动同步，
 * 明文 token 不落盘。
 */
data class TrustedDevice(
    val address: String,
    val tokenHash: String,
    val name: String = "",
    val lastSyncTs: Long = 0L,
    val tokenEnc: String = "",
    val pairingCodeEnc: String = ""
)

/** 凭据只加密存本机（Android KeyStore AES-GCM），不进明文配置、不上云。 */
object MobileCrypto {
    private const val ALIAS = "bulusky_mobile_credentials"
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

    fun decrypt(stored: String): String {
        if (!stored.startsWith("enc1:")) return ""
        return runCatching {
            val parts = stored.split(":")
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val body = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(body), Charsets.UTF_8)
        }.getOrDefault("")
    }

    /**
     * 字段级加密（订阅 URL / 快照地址 / 请求头等可能含凭据的字段）：
     * 加密成功存 enc1: 密文；KeyStore 异常时回退明文，绝不因加密失败丢用户数据
     * （配置保全优先，下次保存成功加密后自动转为密文）。
     */
    fun encryptField(plain: String): String {
        if (plain.isEmpty()) return ""
        val enc = encrypt(plain)
        return if (enc.isNotBlank()) enc else plain
    }

    /** 读字段：enc1: 前缀走解密；无前缀视为旧版明文（迁移兼容），原样返回。 */
    fun decryptField(stored: String): String =
        if (stored.startsWith("enc1:")) decrypt(stored) else stored

    fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}

/**
 * 手机端配置存储：单 JSON 文件 + 保存前备份 + 临时文件原子改名。
 * 加载失败绝不覆盖原文件（save 被拦截，需用户在设置里明确重置）。
 */
class MobileStore(context: Context) {
    private val dir: File = context.applicationContext.filesDir
    private val file = File(dir, "bulusky_mobile_config.json")
    private val backupFile = File(dir, "bulusky_mobile_config.json.bak")
    private val channelsFile = File(dir, "bulusky_mobile_channels.json")
    private val libraryFile = File(dir, "bulusky_mobile_library.json")

    var loadFailed: Boolean = false
        private set

    var subscriptions: MutableList<MobileSubscription> = mutableListOf()
    var favoriteKeys: MutableSet<String> = mutableSetOf()
    var likedLibraryIds: MutableSet<String> = mutableSetOf()
    var history: MutableList<HistoryEntry> = mutableListOf()
    /** url -> [连续失败次数, 剔除到期时间戳] */
    var deadRoutes: MutableMap<String, LongArray> = mutableMapOf()
    var glassMode: GlassMode = GlassMode.GLASS
    /** 玻璃强度 0..1：驱动 Haze 模糊半径与染色浓度，持久化。 */
    var glassStrength: Float = 0.5f
    var protectedEnabled: Boolean = false
    var protectedGroups: MutableSet<String> = mutableSetOf()
    var passwordHash: String = ""
    var webDav: WebDavMount = WebDavMount()
    var mediaServer: MediaServerMount = MediaServerMount()
    /** 扫码导入的额外挂载（主槽 webDav/mediaServer 之外，多挂载并存不互覆盖）。 */
    var extraWebDavMounts: MutableList<WebDavMount> = mutableListOf()
    var extraMediaServers: MutableList<MediaServerMount> = mutableListOf()
    var trustedDevices: MutableList<TrustedDevice> = mutableListOf()
    /** 本机设备标识（同步协议 deviceId），首次生成后持久化。 */
    var deviceId: String = ""
    var lastSubscriptionRefreshTs: Long = 0L

    /** 全部 WebDAV 挂载（主槽在前），只含已配置地址的。 */
    fun allWebDavMounts(): List<WebDavMount> =
        (listOf(webDav) + extraWebDavMounts).filter { it.serverUrl.isNotBlank() }

    /** 全部媒体服务器挂载（主槽在前），只含已配置地址的。 */
    fun allMediaServers(): List<MediaServerMount> =
        (listOf(mediaServer) + extraMediaServers).filter { it.serverUrl.isNotBlank() }

    fun mountCount(): Int = allWebDavMounts().size + allMediaServers().size

    init { load() }

    private fun load() {
        val text = readFirstValid(listOf(file, backupFile))
        if (text == null) {
            // 两份都不存在 = 首次启动；存在但读不出 = 加载失败，禁止覆盖
            loadFailed = file.exists() || backupFile.exists()
            return
        }
        runCatching { parseConfig(JSONObject(text)) }
            .onFailure { loadFailed = true }
    }

    private fun readFirstValid(files: List<File>): String? {
        for (f in files) {
            if (!f.exists() || f.length() == 0L) continue
            val t = runCatching { f.readText(Charsets.UTF_8) }.getOrNull() ?: continue
            if (runCatching { JSONObject(t) }.isSuccess) return t
        }
        return null
    }

    private fun parseConfig(root: JSONObject) {
        subscriptions = mutableListOf()
        root.optJSONArray("subscriptions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                // 新版 urlEnc 密文；旧版 url 明文迁移兼容，下次保存自动转密文
                val url = MobileCrypto.decryptField(o.optString("urlEnc").ifBlank { o.optString("url") })
                if (url.isNotBlank()) subscriptions.add(
                    MobileSubscription(o.optString("id", url.hashCode().toString()), o.optString("name", "直播源"), url, o.optBoolean("enabled", true))
                )
            }
        }
        favoriteKeys = jsonStringSet(root.optJSONArray("favoriteKeys"))
        likedLibraryIds = jsonStringSet(root.optJSONArray("likedLibraryIds"))
        history = mutableListOf()
        root.optJSONArray("history")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                history.add(HistoryEntry(
                    o.optString("title"),
                    MobileCrypto.decryptField(o.optString("urlEnc").ifBlank { o.optString("url") }),
                    o.optString("kind", "live"), o.optLong("ts"),
                    MobileCrypto.decryptField(o.optString("posterUrlEnc").ifBlank { o.optString("posterUrl") }),
                    o.optString("refId")
                ))
            }
        }
        deadRoutes = mutableMapOf()
        root.optJSONObject("deadRoutes")?.let { obj ->
            obj.keys().forEach { k ->
                val a = obj.optJSONArray(k)
                // 键统一为 URL 的 SHA-256（旧版明文 URL 键在此迁移哈希，不落明文凭据地址）
                if (a != null) deadRoutes[deadRouteKey(k)] = longArrayOf(a.optLong(0), a.optLong(1))
            }
        }
        glassMode = runCatching { GlassMode.valueOf(root.optString("glassMode", "GLASS")) }.getOrDefault(GlassMode.GLASS)
        glassStrength = root.optDouble("glassStrength", 0.5).toFloat().coerceIn(0f, 1f)
        deviceId = root.optString("deviceId").ifBlank { UUID.randomUUID().toString() }
        protectedEnabled = root.optBoolean("protectedEnabled", false)
        protectedGroups = jsonStringSet(root.optJSONArray("protectedGroups"))
        passwordHash = root.optString("passwordHash", "")
        root.optJSONObject("webDav")?.let { o -> webDav = parseWebDav(o) }
        root.optJSONObject("mediaServer")?.let { o -> mediaServer = parseMediaServer(o) }
        extraWebDavMounts = mutableListOf()
        root.optJSONArray("extraWebDavMounts")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { extraWebDavMounts.add(parseWebDav(it)) }
        }
        extraMediaServers = mutableListOf()
        root.optJSONArray("extraMediaServers")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { extraMediaServers.add(parseMediaServer(it)) }
        }
        trustedDevices = mutableListOf()
        root.optJSONArray("trustedDevices")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val addr = o.optString("address")
                if (addr.isNotBlank()) trustedDevices.add(
                    TrustedDevice(addr, o.optString("tokenHash"), o.optString("name"),
                        o.optLong("lastSyncTs"), o.optString("tokenEnc"), o.optString("pairingCodeEnc"))
                )
            }
        }
        lastSubscriptionRefreshTs = root.optLong("lastSubscriptionRefreshTs", 0L)
    }

    private fun parseWebDav(o: JSONObject): WebDavMount = WebDavMount(
        o.optString("serverUrl"), o.optString("path", "/dav"), o.optString("username"),
        MobileCrypto.decrypt(o.optString("passwordEnc")), o.optString("name")
    )

    private fun parseMediaServer(o: JSONObject): MediaServerMount = MediaServerMount(
        o.optString("type", "Emby"), o.optString("serverUrl"), o.optString("username"),
        MobileCrypto.decrypt(o.optString("passwordEnc")),
        MobileCrypto.decrypt(o.optString("tokenEnc")), o.optString("userId"), o.optString("name")
    )

    private fun webDavJson(m: WebDavMount): JSONObject = JSONObject()
        .put("serverUrl", m.serverUrl).put("path", m.path)
        .put("username", m.username).put("passwordEnc", MobileCrypto.encrypt(m.password))
        .put("name", m.name)

    private fun mediaServerJson(m: MediaServerMount): JSONObject = JSONObject()
        .put("type", m.type).put("serverUrl", m.serverUrl)
        .put("username", m.username)
        .put("passwordEnc", MobileCrypto.encrypt(m.password))
        .put("tokenEnc", MobileCrypto.encrypt(m.token))
        .put("userId", m.userId).put("name", m.name)

    /** 死线路键：URL 的 SHA-256；已是 64 位十六进制哈希则原样保留（防二次哈希）。 */
    private fun deadRouteKey(urlOrHash: String): String =
        if (urlOrHash.length == 64 && urlOrHash.all { it in '0'..'9' || it in 'a'..'f' }) urlOrHash
        else MobileCrypto.sha256Hex(urlOrHash)

    private fun jsonStringSet(arr: JSONArray?): MutableSet<String> {
        val out = mutableSetOf<String>()
        if (arr != null) for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { out.add(it) }
        return out
    }

    private fun toJson(): JSONObject {
        val root = JSONObject()
        root.put("subscriptions", JSONArray().apply {
            // 订阅 URL 常含账号/token，只存密文（加密失败回退明文保数据，见 encryptField）
            subscriptions.forEach { put(JSONObject().put("id", it.id).put("name", it.name)
                .put("urlEnc", MobileCrypto.encryptField(it.url)).put("enabled", it.enabled)) }
        })
        root.put("favoriteKeys", JSONArray(favoriteKeys.toList()))
        root.put("likedLibraryIds", JSONArray(likedLibraryIds.toList()))
        root.put("history", JSONArray().apply {
            history.forEach { put(JSONObject().put("title", it.title)
                .put("urlEnc", MobileCrypto.encryptField(it.url)).put("kind", it.kind).put("ts", it.ts)
                .put("posterUrlEnc", MobileCrypto.encryptField(it.posterUrl)).put("refId", it.refId)) }
        })
        root.put("deadRoutes", JSONObject().apply {
            deadRoutes.forEach { (k, v) -> put(k, JSONArray().put(v[0]).put(v[1])) }
        })
        root.put("glassMode", glassMode.name)
        root.put("glassStrength", glassStrength.toDouble())
        root.put("deviceId", deviceId.ifBlank { UUID.randomUUID().toString().also { deviceId = it } })
        root.put("protectedEnabled", protectedEnabled)
        root.put("protectedGroups", JSONArray(protectedGroups.toList()))
        root.put("passwordHash", passwordHash)
        root.put("webDav", webDavJson(webDav))
        root.put("mediaServer", mediaServerJson(mediaServer))
        root.put("extraWebDavMounts", JSONArray().apply { extraWebDavMounts.forEach { put(webDavJson(it)) } })
        root.put("extraMediaServers", JSONArray().apply { extraMediaServers.forEach { put(mediaServerJson(it)) } })
        root.put("trustedDevices", JSONArray().apply {
            trustedDevices.forEach { d ->
                put(JSONObject().put("address", d.address).put("tokenHash", d.tokenHash)
                    .put("name", d.name).put("lastSyncTs", d.lastSyncTs)
                    .put("tokenEnc", d.tokenEnc).put("pairingCodeEnc", d.pairingCodeEnc))
            }
        })
        root.put("lastSubscriptionRefreshTs", lastSubscriptionRefreshTs)
        return root
    }

    /** 原子写：先写临时文件，旧文件复制为备份，再改名替换。 */
    private fun atomicWrite(target: File, text: String): Boolean {
        return runCatching {
            val tmp = File(dir, target.name + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (target.exists() && target.length() > 0) {
                runCatching { target.copyTo(File(dir, target.name + ".bak"), overwrite = true) }
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    fun save(force: Boolean = false): Boolean {
        if (loadFailed && !force) return false
        val ok = atomicWrite(file, toJson().toString())
        if (ok && force) loadFailed = false
        return ok
    }

    // ---- 频道 / 影视库离线快照（失败保留旧列表） ----
    fun saveChannelsSnapshot(channels: List<MobileChannel>) {
        if (channels.isEmpty()) return
        val arr = JSONArray()
        channels.forEach { ch ->
            // 频道地址与请求头（UA/Referer/Cookie/Authorization）可能含凭据，密文落盘
            arr.put(JSONObject().put("id", ch.id).put("name", ch.name).put("group", ch.group)
                .put("urlEnc", MobileCrypto.encryptField(ch.url)).put("tvgId", ch.tvgId)
                .put("logoUrlEnc", MobileCrypto.encryptField(ch.logoUrl))
                .put("headersEnc", MobileCrypto.encryptField(JSONObject(ch.headers).toString()))
                .put("sourceId", ch.sourceId))
        }
        atomicWrite(channelsFile, arr.toString())
    }

    fun loadChannelsSnapshot(): List<MobileChannel> {
        val text = listOf(channelsFile, File(dir, channelsFile.name + ".bak"))
            .firstOrNull { it.exists() && it.length() > 0 }
            ?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() } ?: return emptyList()
        return runCatching {
            val arr = JSONArray(text)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val url = MobileCrypto.decryptField(o.optString("urlEnc").ifBlank { o.optString("url") })
                val headers = o.optString("headersEnc").takeIf { it.isNotBlank() }?.let { enc ->
                    runCatching { jsonHeaders(JSONObject(MobileCrypto.decryptField(enc))) }.getOrDefault(emptyMap())
                } ?: jsonHeaders(o.optJSONObject("headers")) // 旧版明文 headers 迁移兼容
                if (url.isBlank()) null else MobileChannel(
                    o.optString("id", url.hashCode().toString()), o.optString("name", "未命名频道"),
                    o.optString("group", "默认分组"), url, o.optString("tvgId"),
                    MobileCrypto.decryptField(o.optString("logoUrlEnc").ifBlank { o.optString("logoUrl") }),
                    headers, o.optString("sourceId")
                )
            }
        }.getOrDefault(emptyList())
    }

    fun saveLibrarySnapshot(items: List<LibraryEntry>) {
        if (items.isEmpty()) return
        val arr = JSONArray()
        items.forEach { e ->
            // 播放/海报地址常带 token（Emby api_key、WebDAV 凭据），密文落盘；
            // 请求头仍不落快照，离线播放按来源重新挂载
            arr.put(JSONObject().put("id", e.id).put("title", e.title)
                .put("playUrlEnc", MobileCrypto.encryptField(e.playUrl))
                .put("posterUrlEnc", MobileCrypto.encryptField(e.posterUrl))
                .put("year", e.year).put("ratingText", e.ratingText)
                .put("overview", e.overview).put("subText", e.subText).put("sourceLabel", e.sourceLabel)
                .put("updatedAt", e.updatedAt)
                .put("episodes", JSONArray().apply {
                    e.episodes.forEach { ep -> put(JSONObject().put("title", ep.title)
                        .put("urlEnc", MobileCrypto.encryptField(ep.url))) }
                }))
        }
        atomicWrite(libraryFile, arr.toString())
    }

    fun loadLibrarySnapshot(): List<LibraryEntry> {
        val text = listOf(libraryFile, File(dir, libraryFile.name + ".bak"))
            .firstOrNull { it.exists() && it.length() > 0 }
            ?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() } ?: return emptyList()
        return runCatching {
            val arr = JSONArray(text)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val eps = mutableListOf<LibraryEpisode>()
                o.optJSONArray("episodes")?.let { ea ->
                    for (j in 0 until ea.length()) {
                        val eo = ea.optJSONObject(j) ?: continue
                        eps.add(LibraryEpisode(eo.optString("title"),
                            MobileCrypto.decryptField(eo.optString("urlEnc").ifBlank { eo.optString("url") })))
                    }
                }
                LibraryEntry(
                    id = o.optString("id", i.toString()), title = o.optString("title", "未命名"),
                    playUrl = MobileCrypto.decryptField(o.optString("playUrlEnc").ifBlank { o.optString("playUrl") }),
                    posterUrl = MobileCrypto.decryptField(o.optString("posterUrlEnc").ifBlank { o.optString("posterUrl") }),
                    year = o.optString("year"), ratingText = o.optString("ratingText"),
                    overview = o.optString("overview"), subText = o.optString("subText"),
                    sourceLabel = o.optString("sourceLabel"), episodes = eps,
                    updatedAt = o.optLong("updatedAt")
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun jsonHeaders(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = mutableMapOf<String, String>()
        obj.keys().forEach { k -> obj.optString(k).takeIf { it.isNotBlank() }?.let { out[k] = it } }
        return out
    }

    // ---- 死线路：连续失败 3 次剔除 7 天，成功即清除 ----
    fun isRoutePruned(url: String): Boolean {
        val e = deadRoutes[deadRouteKey(url)] ?: return false
        return e[0] >= 3 && System.currentTimeMillis() < e[1]
    }

    fun markRouteFailed(url: String) {
        val key = deadRouteKey(url)
        val e = deadRoutes[key] ?: longArrayOf(0, 0)
        e[0] += 1
        if (e[0] >= 3) e[1] = System.currentTimeMillis() + 7L * 24 * 3600 * 1000
        deadRoutes[key] = e
        save()
    }

    fun markRouteSuccess(url: String) {
        if (deadRoutes.remove(deadRouteKey(url)) != null) save()
    }

    // ---- 扫码导入挂载：主槽空则进主槽，否则进额外列表；同地址+账号去重更新 ----
    fun saveImportedWebDav(mount: WebDavMount) {
        fun same(a: WebDavMount) = a.serverUrl.equals(mount.serverUrl, true) &&
            a.path.equals(mount.path, true) && a.username == mount.username
        when {
            webDav.serverUrl.isBlank() || same(webDav) -> webDav = mount
            else -> {
                val idx = extraWebDavMounts.indexOfFirst { same(it) }
                if (idx >= 0) extraWebDavMounts[idx] = mount else extraWebDavMounts.add(mount)
            }
        }
    }

    fun saveImportedMediaServer(mount: MediaServerMount) {
        fun same(a: MediaServerMount) = a.type.equals(mount.type, true) &&
            a.serverUrl.equals(mount.serverUrl, true) && a.username == mount.username
        when {
            mediaServer.serverUrl.isBlank() || same(mediaServer) -> mediaServer = mount
            else -> {
                val idx = extraMediaServers.indexOfFirst { same(it) }
                if (idx >= 0) extraMediaServers[idx] = mount else extraMediaServers.add(mount)
            }
        }
    }

    /** 同步成功后记住可信设备（同地址覆盖更新），token/pairing 只存加密形式。 */
    fun rememberTrustedDevice(address: String, token: String, pairingCode: String, name: String) {
        val device = TrustedDevice(
            address = address,
            tokenHash = MobileCrypto.sha256Hex(token),
            name = name,
            lastSyncTs = System.currentTimeMillis(),
            tokenEnc = MobileCrypto.encrypt(token),
            pairingCodeEnc = MobileCrypto.encrypt(pairingCode)
        )
        val idx = trustedDevices.indexOfFirst { it.address.equals(address, true) }
        if (idx >= 0) trustedDevices[idx] = device else trustedDevices.add(0, device)
    }
}
