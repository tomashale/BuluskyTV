package com.bulusky.tv.mobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.bulusky.tv.core.LibraryNameRules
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
    val tvgId: String = "",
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
    val refId: String = "",
    /** 续播位置（毫秒），点播播放中持续记录，同步载荷带 positionMs。 */
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
)

data class LibraryEpisode(
    val title: String, val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** 同名外挂字幕地址（扫描真发现才填，空=无外挂字幕）。 */
    val subtitleUrl: String = ""
)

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
    val updatedAt: Long = 0L,
    /** 搜索筛选元数据：只来自 NFO/媒体服务器/路径真实派生，派生不出为空，不造假。 */
    val mediaType: String = "", // 电视剧/电影/动漫/综艺/演唱会/纪录片
    val genres: List<String> = emptyList(),
    val region: String = "",
    val seasonCount: Int = 0,
    /** 同名外挂字幕地址（单片条目；剧集在各集 episode 内）。 */
    val subtitleUrl: String = "",
    /** 海报回源是否校验证书：媒体服务器挂载 verifyCert=false 时为 false，
     *  否则自签 https 海报全被拒（v21 海报零显示根因之一）。 */
    val posterVerifyCert: Boolean = true
) {
    /** 评分数值（由真实 ratingText 解析，无评分返回 0 供排序沉底）。 */
    val ratingValue: Double get() = ratingText.toDoubleOrNull() ?: 0.0
}

/** 旧版条目 id（无挂载前缀）与新版 id 的兼容匹配：喜欢/历史不因 id 升级丢失。 */
fun libraryIdMatches(entryId: String, storedId: String): Boolean =
    entryId == storedId || entryId.endsWith(":" + storedId) || storedId.endsWith(":" + entryId)

fun libraryEntryLiked(entry: LibraryEntry, likedIds: Collection<String>): Boolean =
    likedIds.any { libraryIdMatches(entry.id, it) }

data class WebDavMount(
    val serverUrl: String = "", val path: String = "/dav",
    val username: String = "", val password: String = "", val name: String = "",
    val enabled: Boolean = true
) {
    /** 稳定挂载标识（不含密码）：条目 id 前缀防多挂载碰撞。 */
    fun mountKey(): String = "dav" + MobileCrypto.sha256Hex(
        serverUrl.trim().lowercase() + "|" + path.trim() + "|" + username
    ).take(10)
}
data class MediaServerMount(
    val type: String = "Emby", // Emby / Jellyfin
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val token: String = "",
    val userId: String = "",
    val name: String = "",
    val enabled: Boolean = true,
    // 证书校验（绿联云自签证书可关；只对这一挂载的登录/拉取生效，默认开）。
    val verifyCert: Boolean = true
) {
    fun mountKey(): String = "ms" + MobileCrypto.sha256Hex(
        type.lowercase() + "|" + serverUrl.trim().lowercase() + "|" + username
    ).take(10)
}

/**
 * 本地文件夹挂载（SAF OpenDocumentTree）：treeUri 为持久授权的 content:// 树地址，
 * 只存本机（加密字段），不参与扫码同步（对方设备无此授权，同步过去也播不了）。
 */
data class LocalMount(
    val treeUri: String = "",
    val name: String = "",
    val enabled: Boolean = true
) {
    fun mountKey(): String = "loc" + MobileCrypto.sha256Hex(treeUri.trim()).take(10)
}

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

    /**
     * 加密失败抛 IllegalStateException，绝不静默返回空串丢密码/token/Key；
     * 调用方必须把失败报给 UI 且不得报保存成功、不得覆盖旧值。
     */
    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            "enc1:" + Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(body, Base64.NO_WRAP)
        } catch (e: Exception) {
            throw IllegalStateException("加密失败，凭据未保存", e)
        }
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
     * 加密失败抛错，绝不回退明文落盘；保存路径捕获后保留旧文件并向 UI 报错。
     */
    fun encryptField(plain: String): String = encrypt(plain)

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
    /** 受保护默认开启：敏感分组默认隔离（见 MainActivity isProtectedGroup）。 */
    var protectedEnabled: Boolean = true
    var protectedGroups: MutableSet<String> = mutableSetOf()
    var passwordHash: String = ""
    var webDav: WebDavMount = WebDavMount()
    var mediaServer: MediaServerMount = MediaServerMount()
    /** 扫码导入的额外挂载（主槽 webDav/mediaServer 之外，多挂载并存不互覆盖）。 */
    var extraWebDavMounts: MutableList<WebDavMount> = mutableListOf()
    var extraMediaServers: MutableList<MediaServerMount> = mutableListOf()
    /** 本地 SAF 文件夹挂载（可多个，与 WebDAV/媒体服务器并存）。 */
    var localMounts: MutableList<LocalMount> = mutableListOf()
    var trustedDevices: MutableList<TrustedDevice> = mutableListOf()
    /** 本机设备标识（同步协议 deviceId），首次生成后持久化。 */
    var deviceId: String = ""
    var lastSubscriptionRefreshTs: Long = 0L
    /** EPG（XMLTV）地址：订阅 x-tvg-url/epg 字段自动填入，设置里可改。 */
    var epgUrl: String = ""
    var epgLastRefreshTs: Long = 0L
    // 与 TV/Windows 基线对齐的设置项（同步白名单，见 MountImportParser.buildPayload）
    var subAutoUpdate: Boolean = true
    var subIntervalHours: Int = 6
    var mergeChannels: Boolean = true
    var deadRoutePrune: Boolean = true
    var autoFailover: Boolean = true
    /** 解码模式 smart/hardware/software，与播放器 bulusky_decode prefs 同步。 */
    var decodeMode: String = "smart"
    /** 画质档位（播放与画质定版）：720 / 1080 / 2K / 4K HDR，只约束真实线路/轨道，不假升。 */
    var qualityTier: String = "1080"
    /** 播放缓冲档位：低延迟 / 均衡 / 流畅，真下发播放器 LoadControl。 */
    var bufferMode: String = "均衡"
    /** 自动播放下一集（点播剧集播完自动续下一集）。 */
    var autoPlayNext: Boolean = true
    /** Logo 风格：星空版 / 经典版（应用内顶栏/启动/关于；桌面图标系统固定）。 */
    var logoStyle: String = "星空版"
    /** 声音与字幕：默认字幕开关与偏好语言（空=跟随内容），真下发轨道选择参数。 */
    var subtitleEnabled: Boolean = true
    var preferredAudioLanguage: String = ""
    var preferredTextLanguage: String = ""
    /** 每频道上次成功线路：channelKey -> url 哈希（不落明文地址），下次优先播。 */
    var lastRouteHashByChannel: MutableMap<String, String> = mutableMapOf()
    /** 搜索历史（仅本机，最多 20 条）。 */
    var searchHistory: MutableList<String> = mutableListOf()
    /** 订阅拉取镜像加速（GitHub 源）；关闭后直连。 */
    var mirrorEnabled: Boolean = true
    /** 画面缩放：适应 / 填充 / 拉伸（播放控制层切换）。 */
    var resizeModeName: String = "填充"
    /** 最近一次保存失败原因（加密失败等），UI 据此报错不报成功。 */
    var lastSaveError: String? = null
        private set

    /** 全部 WebDAV 挂载（主槽在前）；默认只含已启用，同步/计数传 includeDisabled。 */
    fun allWebDavMounts(includeDisabled: Boolean = false): List<WebDavMount> =
        (listOf(webDav) + extraWebDavMounts).filter {
            it.serverUrl.isNotBlank() && (includeDisabled || it.enabled)
        }

    fun allMediaServers(includeDisabled: Boolean = false): List<MediaServerMount> =
        (listOf(mediaServer) + extraMediaServers).filter {
            it.serverUrl.isNotBlank() && (includeDisabled || it.enabled)
        }

    fun allLocalMounts(includeDisabled: Boolean = false): List<LocalMount> =
        localMounts.filter { it.treeUri.isNotBlank() && (includeDisabled || it.enabled) }

    fun mountCount(): Int =
        allWebDavMounts(includeDisabled = true).size + allMediaServers(includeDisabled = true).size +
            allLocalMounts(includeDisabled = true).size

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
                    o.optString("refId"),
                    o.optLong("positionMs", 0L), o.optLong("durationMs", 0L)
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
        protectedEnabled = root.optBoolean("protectedEnabled", true)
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
        localMounts = mutableListOf()
        root.optJSONArray("localMounts")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val uri = MobileCrypto.decryptField(o.optString("treeUriEnc").ifBlank { o.optString("treeUri") })
                if (uri.isNotBlank()) localMounts.add(
                    LocalMount(uri, o.optString("name"), o.optBoolean("enabled", true))
                )
            }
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
        epgUrl = MobileCrypto.decryptField(root.optString("epgUrlEnc").ifBlank { root.optString("epgUrl") })
        epgLastRefreshTs = root.optLong("epgLastRefreshTs", 0L)
        subAutoUpdate = root.optBoolean("subAutoUpdate", true)
        subIntervalHours = root.optInt("subIntervalHours", 6).coerceIn(1, 168)
        mergeChannels = root.optBoolean("mergeChannels", true)
        deadRoutePrune = root.optBoolean("deadRoutePrune", true)
        autoFailover = root.optBoolean("autoFailover", true)
        decodeMode = root.optString("decodeMode", "smart")
            .takeIf { it in listOf("smart", "hardware", "software") } ?: "smart"
        qualityTier = root.optString("qualityTier", "1080")
            .takeIf { it in listOf("720", "1080", "2K", "4K HDR") } ?: "1080"
        bufferMode = root.optString("bufferMode", "均衡")
            .takeIf { it in listOf("低延迟", "均衡", "流畅") } ?: "均衡"
        autoPlayNext = root.optBoolean("autoPlayNext", true)
        logoStyle = root.optString("logoStyle", "星空版")
            .takeIf { it in listOf("星空版", "经典版") } ?: "星空版"
        subtitleEnabled = root.optBoolean("subtitleEnabled", true)
        preferredAudioLanguage = root.optString("preferredAudioLanguage", "")
        preferredTextLanguage = root.optString("preferredTextLanguage", "")
        lastRouteHashByChannel = mutableMapOf()
        root.optJSONObject("lastRouteHashByChannel")?.let { obj ->
            obj.keys().forEach { k -> obj.optString(k).takeIf { it.isNotBlank() }
                ?.let { lastRouteHashByChannel[k] = it } }
        }
        searchHistory = mutableListOf()
        root.optJSONArray("searchHistory")?.let { arr ->
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }
                ?.let { searchHistory.add(it) }
        }
        mirrorEnabled = root.optBoolean("mirrorEnabled", true)
        resizeModeName = root.optString("resizeModeName", "填充")
            .takeIf { it in listOf("适应", "填充", "拉伸") } ?: "填充"
    }

    private fun parseWebDav(o: JSONObject): WebDavMount = WebDavMount(
        o.optString("serverUrl"), o.optString("path", "/dav"), o.optString("username"),
        MobileCrypto.decrypt(o.optString("passwordEnc")), o.optString("name"),
        o.optBoolean("enabled", true)
    )

    private fun parseMediaServer(o: JSONObject): MediaServerMount = MediaServerMount(
        o.optString("type", "Emby"), o.optString("serverUrl"), o.optString("username"),
        MobileCrypto.decrypt(o.optString("passwordEnc")),
        MobileCrypto.decrypt(o.optString("tokenEnc")), o.optString("userId"), o.optString("name"),
        o.optBoolean("enabled", true), o.optBoolean("verifyCert", true)
    )

    private fun webDavJson(m: WebDavMount): JSONObject = JSONObject()
        .put("serverUrl", m.serverUrl).put("path", m.path)
        .put("username", m.username).put("passwordEnc", MobileCrypto.encrypt(m.password))
        .put("name", m.name).put("enabled", m.enabled)

    private fun mediaServerJson(m: MediaServerMount): JSONObject = JSONObject()
        .put("type", m.type).put("serverUrl", m.serverUrl)
        .put("username", m.username)
        .put("passwordEnc", MobileCrypto.encrypt(m.password))
        .put("tokenEnc", MobileCrypto.encrypt(m.token))
        .put("userId", m.userId).put("name", m.name).put("enabled", m.enabled)
        .put("verifyCert", m.verifyCert)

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
            // 订阅 URL 常含账号/token，只存密文（加密失败抛错，保存中止保留旧文件）
            subscriptions.forEach { put(JSONObject().put("id", it.id).put("name", it.name)
                .put("urlEnc", MobileCrypto.encryptField(it.url)).put("enabled", it.enabled)) }
        })
        root.put("favoriteKeys", JSONArray(favoriteKeys.toList()))
        root.put("likedLibraryIds", JSONArray(likedLibraryIds.toList()))
        root.put("history", JSONArray().apply {
            history.forEach { put(JSONObject().put("title", it.title)
                .put("urlEnc", MobileCrypto.encryptField(it.url)).put("kind", it.kind).put("ts", it.ts)
                .put("posterUrlEnc", MobileCrypto.encryptField(it.posterUrl)).put("refId", it.refId)
                    .put("positionMs", it.positionMs).put("durationMs", it.durationMs)) }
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
        root.put("localMounts", JSONArray().apply {
            localMounts.forEach { m ->
                put(JSONObject().put("treeUriEnc", MobileCrypto.encryptField(m.treeUri))
                    .put("name", m.name).put("enabled", m.enabled))
            }
        })
        root.put("trustedDevices", JSONArray().apply {
            trustedDevices.forEach { d ->
                put(JSONObject().put("address", d.address).put("tokenHash", d.tokenHash)
                    .put("name", d.name).put("lastSyncTs", d.lastSyncTs)
                    .put("tokenEnc", d.tokenEnc).put("pairingCodeEnc", d.pairingCodeEnc))
            }
        })
        root.put("lastSubscriptionRefreshTs", lastSubscriptionRefreshTs)
        root.put("epgUrlEnc", MobileCrypto.encryptField(epgUrl))
        root.put("epgLastRefreshTs", epgLastRefreshTs)
        root.put("subAutoUpdate", subAutoUpdate)
        root.put("subIntervalHours", subIntervalHours)
        root.put("mergeChannels", mergeChannels)
        root.put("deadRoutePrune", deadRoutePrune)
        root.put("autoFailover", autoFailover)
        root.put("decodeMode", decodeMode)
        root.put("qualityTier", qualityTier)
        root.put("bufferMode", bufferMode)
        root.put("autoPlayNext", autoPlayNext)
        root.put("logoStyle", logoStyle)
        root.put("subtitleEnabled", subtitleEnabled)
        root.put("preferredAudioLanguage", preferredAudioLanguage)
        root.put("preferredTextLanguage", preferredTextLanguage)
        root.put("lastRouteHashByChannel", JSONObject(lastRouteHashByChannel as Map<*, *>))
        root.put("searchHistory", JSONArray(searchHistory.take(20)))
        root.put("mirrorEnabled", mirrorEnabled)
        root.put("resizeModeName", resizeModeName)
        return root
    }

    /** 原子写：先写临时文件，旧文件复制为备份，再改名替换。 */
    private fun atomicWrite(target: File, text: String): Boolean {
        return runCatching {
            val tmp = File(dir, target.name + "." + Thread.currentThread().id + ".tmp")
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
        if (loadFailed && !force) {
            lastSaveError = "配置读取失败，已保留原文件，未覆盖"
            return false
        }
        // toJson 内加密失败抛错：中止保存，旧文件原样保留，错误上报 UI
        val text = try {
            toJson().toString()
        } catch (e: Exception) {
            lastSaveError = "加密保存失败，旧配置已保留，请重试"
            return false
        }
        val ok = atomicWrite(file, text)
        lastSaveError = if (ok) null else "配置保存失败，旧配置已保留"
        if (ok && force) loadFailed = false
        return ok
    }

    // ---- 频道 / 影视库离线快照（失败保留旧列表） ----
    fun saveChannelsSnapshot(channels: List<MobileChannel>): Boolean {
        if (channels.isEmpty()) return true
        return try { saveChannelsSnapshotInner(channels) } catch (e: Exception) {
            lastSaveError = "频道快照加密保存失败，已保留旧快照"; false
        }
    }

    private fun saveChannelsSnapshotInner(channels: List<MobileChannel>): Boolean {
        val arr = JSONArray()
        channels.forEach { ch ->
            // 频道地址与请求头（UA/Referer/Cookie/Authorization）可能含凭据，密文落盘
            arr.put(JSONObject().put("id", ch.id).put("name", ch.name).put("group", ch.group)
                .put("urlEnc", MobileCrypto.encryptField(ch.url)).put("tvgId", ch.tvgId)
                .put("logoUrlEnc", MobileCrypto.encryptField(ch.logoUrl))
                .put("headersEnc", MobileCrypto.encryptField(JSONObject(ch.headers).toString()))
                .put("sourceId", ch.sourceId))
        }
        return atomicWrite(channelsFile, arr.toString())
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

    // ---- 影视库快照完整性元数据（v21 对齐 TV）：12h 策略与 partial 标注 ----
    private val libraryMetaPrefs =
        context.applicationContext.getSharedPreferences(
            "bulusky_mobile_library_meta", Context.MODE_PRIVATE
        )

    /** 上次快照是否完整扫描保存；无元数据的旧快照视为未完成，触发增量续扫。 */
    val libraryCacheComplete: Boolean
        get() = libraryMetaPrefs.getBoolean("complete", false)

    /** 最近一次完整扫描成功时刻（partial 保存不刷新）；0=从未完整扫完。 */
    val libraryLastCompleteAtMs: Long
        get() = libraryMetaPrefs.getLong("last_complete_at", 0L)

    /**
     * 保存影视库快照（字段级加密口径不变）。
     * [complete]=true 仅全量扫描完整成功：刷新 lastComplete；
     * false=partial/取消/部分失败：标未完成、不刷新 lastComplete，
     * 下次打开显示已扫部分并后台续扫；null=用户编辑挂载后的保存，
     * 不改变完整性元数据。空列表：complete=true 才清快照（真空库），
     * partial 空结果绝不覆盖旧快照。
     */
    fun saveLibrarySnapshot(
        items: List<LibraryEntry>, complete: Boolean? = null
    ): Boolean {
        if (items.isEmpty()) {
            if (complete == true) {
                runCatching { libraryFile.delete() }
                runCatching {
                    File(dir, libraryFile.name + ".bak").delete()
                }
                val now = System.currentTimeMillis()
                libraryMetaPrefs.edit().putBoolean("complete", true)
                    .putLong("saved_at", now)
                    .putLong("last_complete_at", now).apply()
            }
            return true
        }
        return try {
            val arr = JSONArray()
            items.forEach { e ->
                // 播放/海报/字幕地址与鉴权请求头（含选集）全部密文落盘，
                // 重启后海报/播放直接带头，不必等重扫；加密失败抛错保留旧快照
                arr.put(JSONObject().put("id", e.id).put("title", e.title)
                    .put("playUrlEnc", MobileCrypto.encryptField(e.playUrl))
                    .put("posterUrlEnc", MobileCrypto.encryptField(e.posterUrl))
                    .put("subtitleUrlEnc", MobileCrypto.encryptField(e.subtitleUrl))
                    .put("posterVerifyCert", e.posterVerifyCert)
                    .put("headersEnc", MobileCrypto.encryptField(JSONObject(e.headers).toString()))
                    .put("posterHeadersEnc", MobileCrypto.encryptField(JSONObject(e.posterHeaders).toString()))
                    .put("year", e.year).put("ratingText", e.ratingText)
                    .put("overview", e.overview).put("subText", e.subText).put("sourceLabel", e.sourceLabel)
                    .put("updatedAt", e.updatedAt)
                    .put("mediaType", e.mediaType).put("genres", JSONArray(e.genres))
                    .put("region", e.region).put("seasonCount", e.seasonCount)
                    .put("episodes", JSONArray().apply {
                        e.episodes.forEach { ep -> put(JSONObject().put("title", ep.title)
                            .put("urlEnc", MobileCrypto.encryptField(ep.url))
                            .put("subtitleUrlEnc", MobileCrypto.encryptField(ep.subtitleUrl))
                            .put("headersEnc", MobileCrypto.encryptField(JSONObject(ep.headers).toString()))) }
                    }))
            }
            val ok = atomicWrite(libraryFile, arr.toString())
            if (ok && complete != null) {
                val now = System.currentTimeMillis()
                val edit = libraryMetaPrefs.edit()
                    .putBoolean("complete", complete)
                    .putLong("saved_at", now)
                if (complete) edit.putLong("last_complete_at", now)
                edit.apply()
            }
            ok
        } catch (e: Exception) {
            lastSaveError = "影视快照加密保存失败，已保留旧快照"
            false
        }
    }

    private fun decryptHeaders(o: JSONObject, key: String): Map<String, String> {
        val enc = o.optString(key)
        if (enc.isBlank()) return emptyMap()
        return runCatching { jsonHeaders(JSONObject(MobileCrypto.decryptField(enc))) }
            .getOrDefault(emptyMap())
    }

    /**
     * 加载快照并清洗旧缓存垃圾（v21）：推广条目剔除、纯数字/季目录
     * 标题按播放地址路径段补真实剧名、选集自然排序（1,2,10）。
     * 清洗只作用于展示列表，不回写覆盖快照文件（下次扫描自然刷新）。
     */
    fun loadLibrarySnapshot(): List<LibraryEntry> {
        val text = listOf(libraryFile, File(dir, libraryFile.name + ".bak"))
            .firstOrNull { it.exists() && it.length() > 0 }
            ?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() } ?: return emptyList()
        val loaded = runCatching {
            val arr = JSONArray(text)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val eps = mutableListOf<LibraryEpisode>()
                o.optJSONArray("episodes")?.let { ea ->
                    for (j in 0 until ea.length()) {
                        val eo = ea.optJSONObject(j) ?: continue
                        eps.add(LibraryEpisode(eo.optString("title"),
                            MobileCrypto.decryptField(eo.optString("urlEnc").ifBlank { eo.optString("url") }),
                            decryptHeaders(eo, "headersEnc"),
                            MobileCrypto.decryptField(eo.optString("subtitleUrlEnc"))))
                    }
                }
                LibraryEntry(
                    id = o.optString("id", i.toString()), title = o.optString("title", "未命名"),
                    playUrl = MobileCrypto.decryptField(o.optString("playUrlEnc").ifBlank { o.optString("playUrl") }),
                    posterUrl = MobileCrypto.decryptField(o.optString("posterUrlEnc").ifBlank { o.optString("posterUrl") }),
                    subtitleUrl = MobileCrypto.decryptField(o.optString("subtitleUrlEnc")),
                    posterVerifyCert = o.optBoolean("posterVerifyCert", true),
                    year = o.optString("year"), ratingText = o.optString("ratingText"),
                    overview = o.optString("overview"), subText = o.optString("subText"),
                    sourceLabel = o.optString("sourceLabel"), episodes = eps,
                    updatedAt = o.optLong("updatedAt"),
                    headers = decryptHeaders(o, "headersEnc"),
                    posterHeaders = decryptHeaders(o, "posterHeadersEnc"),
                    mediaType = o.optString("mediaType"),
                    genres = o.optJSONArray("genres")?.let { ga ->
                        (0 until ga.length()).mapNotNull { ga.optString(it).takeIf { g -> g.isNotBlank() } }
                    } ?: emptyList(),
                    region = o.optString("region"),
                    seasonCount = o.optInt("seasonCount", 0)
                )
            }
        }.getOrDefault(emptyList())
        return loaded.mapNotNull { cleanCachedEntry(it) }
    }

    /** 旧缓存单条清洗：推广剔除（null）、数字标题补名、选集自然排序。 */
    private fun cleanCachedEntry(entry: LibraryEntry): LibraryEntry? {
        if (LibraryNameRules.isPromoJunkName(entry.title)) return null
        val cleanEpisodes = entry.episodes
            .filter { !LibraryNameRules.isPromoJunkName(it.title) }
            .sortedWith(compareBy(LibraryNameRules.naturalComparator) { it.title })
        var title = entry.title
        if (LibraryNameRules.isNumericEpisodeTitle(title)) {
            // 按播放地址路径段补名：跳季目录/通用目录取真实剧名。
            val segs = runCatching {
                java.net.URI(entry.playUrl).rawPath.orEmpty()
            }.getOrDefault("")
                .trim('/').split('/').filter { it.isNotBlank() }
                .map {
                    runCatching {
                        java.net.URLDecoder.decode(it, "UTF-8")
                    }.getOrDefault(it)
                }
                .dropLast(1) // 末段是文件名本身
            val derived = LibraryNameRules.seriesTitleFromSegments(segs)
            if (derived.isNotBlank() &&
                !LibraryNameRules.isNumericEpisodeTitle(derived)
            ) {
                title = derived
            }
        }
        return entry.copy(title = title, episodes = cleanEpisodes)
    }

    private fun jsonHeaders(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = mutableMapOf<String, String>()
        obj.keys().forEach { k -> obj.optString(k).takeIf { it.isNotBlank() }?.let { out[k] = it } }
        return out
    }

    // ---- 死线路：连续失败 3 次剔除 7 天，成功即清除 ----
    fun isRoutePruned(url: String): Boolean {
        if (!deadRoutePrune) return false
        val e = deadRoutes[deadRouteKey(url)] ?: return false
        return e[0] >= 3 && System.currentTimeMillis() < e[1]
    }

    fun markRouteFailed(url: String) {
        if (!deadRoutePrune) return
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

    /** 添加本地挂载：同 treeUri 去重更新（重新授权同一文件夹不产生重复挂载）。 */
    fun saveLocalMount(mount: LocalMount) {
        val idx = localMounts.indexOfFirst { it.treeUri == mount.treeUri }
        if (idx >= 0) localMounts[idx] = mount else localMounts.add(mount)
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
