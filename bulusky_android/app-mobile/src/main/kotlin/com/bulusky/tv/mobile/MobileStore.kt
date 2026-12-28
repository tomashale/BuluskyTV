package com.bulusky.tv.mobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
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

data class WebDavMount(val serverUrl: String = "", val path: String = "/dav", val username: String = "", val password: String = "")
data class MediaServerMount(
    val type: String = "Emby", // Emby / Jellyfin
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val token: String = "",
    val userId: String = ""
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
    var protectedEnabled: Boolean = false
    var protectedGroups: MutableSet<String> = mutableSetOf()
    var passwordHash: String = ""
    var webDav: WebDavMount = WebDavMount()
    var mediaServer: MediaServerMount = MediaServerMount()
    var lastSubscriptionRefreshTs: Long = 0L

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
                val url = o.optString("url")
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
                history.add(HistoryEntry(o.optString("title"), o.optString("url"), o.optString("kind", "live"), o.optLong("ts"), o.optString("posterUrl"), o.optString("refId")))
            }
        }
        deadRoutes = mutableMapOf()
        root.optJSONObject("deadRoutes")?.let { obj ->
            obj.keys().forEach { k ->
                val a = obj.optJSONArray(k)
                if (a != null) deadRoutes[k] = longArrayOf(a.optLong(0), a.optLong(1))
            }
        }
        glassMode = runCatching { GlassMode.valueOf(root.optString("glassMode", "GLASS")) }.getOrDefault(GlassMode.GLASS)
        protectedEnabled = root.optBoolean("protectedEnabled", false)
        protectedGroups = jsonStringSet(root.optJSONArray("protectedGroups"))
        passwordHash = root.optString("passwordHash", "")
        root.optJSONObject("webDav")?.let { o ->
            webDav = WebDavMount(o.optString("serverUrl"), o.optString("path", "/dav"), o.optString("username"), MobileCrypto.decrypt(o.optString("passwordEnc")))
        }
        root.optJSONObject("mediaServer")?.let { o ->
            mediaServer = MediaServerMount(
                o.optString("type", "Emby"), o.optString("serverUrl"), o.optString("username"),
                MobileCrypto.decrypt(o.optString("passwordEnc")),
                MobileCrypto.decrypt(o.optString("tokenEnc")), o.optString("userId")
            )
        }
        lastSubscriptionRefreshTs = root.optLong("lastSubscriptionRefreshTs", 0L)
    }

    private fun jsonStringSet(arr: JSONArray?): MutableSet<String> {
        val out = mutableSetOf<String>()
        if (arr != null) for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { out.add(it) }
        return out
    }

    private fun toJson(): JSONObject {
        val root = JSONObject()
        root.put("subscriptions", JSONArray().apply {
            subscriptions.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("enabled", it.enabled)) }
        })
        root.put("favoriteKeys", JSONArray(favoriteKeys.toList()))
        root.put("likedLibraryIds", JSONArray(likedLibraryIds.toList()))
        root.put("history", JSONArray().apply {
            history.forEach { put(JSONObject().put("title", it.title).put("url", it.url).put("kind", it.kind).put("ts", it.ts).put("posterUrl", it.posterUrl).put("refId", it.refId)) }
        })
        root.put("deadRoutes", JSONObject().apply {
            deadRoutes.forEach { (k, v) -> put(k, JSONArray().put(v[0]).put(v[1])) }
        })
        root.put("glassMode", glassMode.name)
        root.put("protectedEnabled", protectedEnabled)
        root.put("protectedGroups", JSONArray(protectedGroups.toList()))
        root.put("passwordHash", passwordHash)
        root.put("webDav", JSONObject()
            .put("serverUrl", webDav.serverUrl).put("path", webDav.path)
            .put("username", webDav.username).put("passwordEnc", MobileCrypto.encrypt(webDav.password)))
        root.put("mediaServer", JSONObject()
            .put("type", mediaServer.type).put("serverUrl", mediaServer.serverUrl)
            .put("username", mediaServer.username)
            .put("passwordEnc", MobileCrypto.encrypt(mediaServer.password))
            .put("tokenEnc", MobileCrypto.encrypt(mediaServer.token))
            .put("userId", mediaServer.userId))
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
            arr.put(JSONObject().put("id", ch.id).put("name", ch.name).put("group", ch.group)
                .put("url", ch.url).put("tvgId", ch.tvgId).put("logoUrl", ch.logoUrl)
                .put("headers", JSONObject(ch.headers)).put("sourceId", ch.sourceId))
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
                val url = o.optString("url")
                if (url.isBlank()) null else MobileChannel(
                    o.optString("id", url.hashCode().toString()), o.optString("name", "未命名频道"),
                    o.optString("group", "默认分组"), url, o.optString("tvgId"), o.optString("logoUrl"),
                    jsonHeaders(o.optJSONObject("headers")), o.optString("sourceId")
                )
            }
        }.getOrDefault(emptyList())
    }

    fun saveLibrarySnapshot(items: List<LibraryEntry>) {
        if (items.isEmpty()) return
        val arr = JSONArray()
        items.forEach { e ->
            arr.put(JSONObject().put("id", e.id).put("title", e.title).put("playUrl", e.playUrl)
                .put("posterUrl", e.posterUrl).put("year", e.year).put("ratingText", e.ratingText)
                .put("overview", e.overview).put("subText", e.subText).put("sourceLabel", e.sourceLabel)
                .put("updatedAt", e.updatedAt)
                .put("episodes", JSONArray().apply {
                    e.episodes.forEach { ep -> put(JSONObject().put("title", ep.title).put("url", ep.url)) }
                }))
        }
        // 快照不落凭据类请求头（Authorization 等），离线打开后播放时按来源重新挂载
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
                        eps.add(LibraryEpisode(eo.optString("title"), eo.optString("url")))
                    }
                }
                LibraryEntry(
                    id = o.optString("id", i.toString()), title = o.optString("title", "未命名"),
                    playUrl = o.optString("playUrl"), posterUrl = o.optString("posterUrl"),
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
        val e = deadRoutes[url] ?: return false
        return e[0] >= 3 && System.currentTimeMillis() < e[1]
    }

    fun markRouteFailed(url: String) {
        val e = deadRoutes[url] ?: longArrayOf(0, 0)
        e[0] += 1
        if (e[0] >= 3) e[1] = System.currentTimeMillis() + 7L * 24 * 3600 * 1000
        deadRoutes[url] = e
        save()
    }

    fun markRouteSuccess(url: String) {
        if (deadRoutes.remove(url) != null) save()
    }
}
