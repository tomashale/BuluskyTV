package com.bulusky.tv.tv

import com.bulusky.tv.core.LibraryNameRules

import android.content.Context
import android.util.Log
import com.bulusky.tv.core.PlaybackUrlSafety
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

/**
 * 挂载类型（定版八种）。枚举只追加不改名：旧数据按 name 反序列化，
 * 未知类型名在解析处跳过该条，绝不崩溃、绝不猜成 WebDAV。
 */
enum class TvMountType(val label: String) {
    WEBDAV("WebDAV"),
    EMBY("Emby"),
    JELLYFIN("Jellyfin"),
    LOCAL("本地目录"),
    FEINIU("飞牛影视"),
    ZSPACE("极空间影视"),
    UGREEN("绿联云"),
    SMB("SMB");

    /**
     * 表单字段矩阵（单一口径，表单只读这里，不再各处特判）：
     * 名称一律可选（留空自动）；地址必填（本地走 SAF 无地址字段）；
     * 端口一律可选、只给示例不预填（见 [examplePort]），留空时
     * 新建按示例端口生效、编辑已保存的隐式端口按协议默认生效；
     * 切换协议绝不自动改端口字段。用户名：媒体服务必填，
     * WebDAV/SMB 可选；密码：仅极空间必填，其余可选。
     * 路径字段：仅 Jellyfin（Base URL）、WebDAV、SMB（共享名）显示；
     * Emby/飞牛/极空间/绿联无路径字段（旧数据已有路径保存时原样保留）。
     * 证书校验开关：绿联常显，其余类型仅 HTTPS（或已保存为关）时显示。
     */
    /** 默认协议：绿联 https、SMB smb、其余 http（WebDAV 裸主机按 http）。 */
    val defaultScheme: String get() = when (this) {
        UGREEN -> "https"
        SMB -> "smb"
        else -> "http"
    }
    /** 端口示例（表单标签常显、占位提示）；0 表示无类型示例，用协议默认 80/443。 */
    val examplePort: Int get() = when (this) {
        FEINIU -> 8005
        ZSPACE -> 8021
        UGREEN -> 9443
        EMBY, JELLYFIN -> 8096
        SMB -> 445
        else -> 0
    }
    /** 兼容旧调用名：语义同 [examplePort]，不是预填值。 */
    val defaultPort: Int get() = examplePort
    /**
     * 新建表单路径默认值：一律留空。WebDAV 留空表示保存/扫描时自动探测
     * （先根目录 /，再 /dav，见 TvWebDavScanner.probeRoot）；
     * Jellyfin Base URL 可选、默认空，绝不预填 /dav 或 /jellyfin。
     */
    val defaultPath: String get() = ""
    val isMediaServer: Boolean get() = this in setOf(EMBY, JELLYFIN, FEINIU, ZSPACE, UGREEN)
    val usernameRequired: Boolean get() = isMediaServer
    val passwordRequired: Boolean get() = this == ZSPACE
    val passwordOptional: Boolean get() = !passwordRequired
    /** 是否显示路径/共享名字段（Emby 明确无路径字段）。 */
    val showsPathField: Boolean get() = this in setOf(WEBDAV, JELLYFIN, SMB)
}

data class TvMount(
    val id: String = UUID.randomUUID().toString().take(8),
    val type: TvMountType = TvMountType.WEBDAV,
    val name: String = "",
    val serverUrl: String = "",
    /** 挂载路径：WebDAV 可留空待探测回写；媒体服务器默认空。 */
    val path: String = "",
    val username: String = "",
    val password: String = "",
    val token: String = "",
    val userId: String = "",
    val enabled: Boolean = true,
    /** 上次扫描完成时刻（毫秒，0=从未扫描）；挂载管理显示用，真持久化。 */
    val lastScanMs: Long = 0L,
    /** 上次扫描状态分类文案（只含挂载名无关的阶段/原因，绝不含地址账号）。 */
    val lastScanStatus: String = "",
    /** HTTPS 证书校验开关（绿联云定版）；false 时连接真跳过证书链校验。 */
    val verifyCert: Boolean = true,
    /** SMB Windows 域/工作组（NTLM 认证用）；默认空兼容旧数据，其余类型不用。 */
    val domain: String = ""
) {
    /**
     * 上屏名：用户填名 > 服务端返回名（登录时写入 name）> 类型名。
     * 硬验收：绝不把主机地址当默认名上屏。
     */
    fun displayName(): String = name.ifBlank { type.label }

    /**
     * 必填校验（模型层单一口径，表单/扫码/导入/保存共用，不只靠 UI）：
     * 地址必填（本地为 SAF 目录地址）；媒体服务用户名必填、仅极空间
     * 密码必填；SMB 共享名必填（文件读取未接通，见 TvSmbProbe）；
     * WebDAV 路径可留空待探测、账号密码可选。合法返回 null，
     * 文案只含类型与字段名，绝不含地址/账号/密码。
     */
    fun validationError(): String? = when {
        type == TvMountType.LOCAL && serverUrl.isBlank() && path.isBlank() ->
            "请填写本地目录"
        type != TvMountType.LOCAL && serverUrl.isBlank() ->
            "请填写服务器地址"
        type.usernameRequired && username.isBlank() -> "请填写用户名"
        type.passwordRequired && password.isEmpty() -> "请填写密码"
        type == TvMountType.SMB && path.isBlank() -> "请填写共享名"
        else -> null
    }

    fun toWebDavConfig(): TvWebDavConfig =
        TvWebDavConfig(serverUrl, path, username, password, verifyCert)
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
 * WebDAV 目录缓存共享实例：主屏扫描与影视库扫描共用同一缓存，
 * 跨页面/跨重启复用已扫目录（ETag/修改时间校验，命中只发 Depth:0
 * 校验、跳过 Depth:1 全量拉取与 NFO 拉取）。
 * v20：目录缓存加密落盘（TvCrypto AES-GCM，与影视库缓存同口径），
 * 键为不透明哈希，条目含播放地址/headers 只存密文；put 后 5 秒
 * 窗口节流保存（IO 线程），扫描结束 flush 兜底。落盘失败只丢缓存，
 * 不影响扫描结果与用户配置。
 */
object TvWebDavSharedCache {
    val cache: TvWebDavMemoryCache =
        TvWebDavMemoryCache(onPut = { markDirty() })

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var loaded = false
    private val loadMutex = Mutex()
    private val saveMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var saveJob: Job? = null
    private var dirty = false

    // 扫描期禁止整库 JSON 序列化落盘（每 5 秒一份全量拷贝是
    // 几万部扫描 OOM 主峰之一）；只记 dirty，扫完 flush 再存，
    // 且 saveNow 有规模上限，超限放弃目录缓存持久化保扫描。
    @Volatile
    var scanActive: Boolean = false

    private fun cacheFile(context: Context) =
        java.io.File(context.filesDir, "bulusky_tv_dav_dir_cache.enc")

    fun bind(context: Context) {
        if (appContext == null) appContext = context.applicationContext
        if (!loaded) {
            scope.launch { ensureLoaded(context) }
        }
    }

    /** 扫描前调用：等落盘目录缓存载入内存再扫，增量校验才真正跨重启。 */
    suspend fun ensureLoaded(context: Context) {
        if (appContext == null) appContext = context.applicationContext
        if (loaded) return
        loadMutex.withLock {
            if (loaded) return
            withContext(Dispatchers.IO) {
                runCatching {
                    val file = cacheFile(context)
                    // 大缓存文件整读+解密+JSONObject 解析是扫描前
                    // 内存峰值；超 6MB 跳过载入（增量退化为重扫
                    // 目录，条目仍在 SQLite，不丢库）。
                    if (file.isFile && file.length() <= 6L * 1024 * 1024) {
                        val json = TvCrypto.decryptOrNull(
                            file.readText(Charsets.UTF_8)
                        )
                        if (json != null) {
                            val root = JSONObject(json)
                            val keys = root.keys()
                            while (keys.hasNext()) {
                                val key = keys.next()
                                val o = root.optJSONObject(key) ?: continue
                                val childArr = o.optJSONArray("child")
                                val child = if (childArr == null) {
                                    emptyList()
                                } else {
                                    (0 until childArr.length()).map {
                                        childArr.optString(it)
                                    }.filter { it.isNotBlank() }
                                }
                                val itemsArr = o.optJSONArray("items")
                                val items = if (itemsArr == null) {
                                    emptyList()
                                } else {
                                    (0 until itemsArr.length()).mapNotNull {
                                        itemsArr.optJSONObject(it)?.let { obj ->
                                            tvMediaItemFromJson(obj)
                                        }
                                    }
                                }
                                // 只补空位：载入期间新扫结果不被旧缓存覆盖。
                                cache.putIfAbsent(
                                    key,
                                    TvWebDavDirCacheEntry(
                                        etag = o.optString("etag")
                                            .takeIf { it.isNotBlank() },
                                        lastModifiedMs = o.optLong("modified"),
                                        childDirUrls = child,
                                        items = items,
                                        foundVideos = o.optInt("found")
                                    )
                                )
                            }
                        }
                    }
                }
            }
            loaded = true
        }
    }

    private fun markDirty() {
        val context = appContext ?: return
        synchronized(this) {
            dirty = true
            if (scanActive) return
            if (saveJob?.isActive == true) return
            saveJob = scope.launch {
                delay(5_000L)
                saveNow(context)
                // 保存期间又有新 put：再排一轮，不丢尾巴。
                val again = synchronized(this@TvWebDavSharedCache) {
                    dirty
                }
                if (again) markDirty()
            }
        }
    }

    /** 扫描结束兜底落盘（取消/崩溃前已由节流保存覆盖大部分）。 */
    suspend fun flush(context: Context) {
        if (appContext == null) appContext = context.applicationContext
        if (synchronized(this) { dirty }) saveNow(context)
    }

    private suspend fun saveNow(context: Context) {
        saveMutex.withLock {
            synchronized(this) { dirty = false }
            withContext(Dispatchers.IO) {
                runCatching {
                    val snapshot = cache.snapshot()
                    if (snapshot.isEmpty()) return@runCatching
                    // 规模上限：条目总数超 15000 时整库 JSON 峰值
                    // 不可接受，放弃本轮目录缓存持久化（内存缓存
                    // 本进程仍可用，条目已在 SQLite）。
                    val totalItems = snapshot.sumOf { it.second.items.size }
                    if (snapshot.size > 4_000 || totalItems > 15_000) {
                        return@runCatching
                    }
                    val root = JSONObject()
                    // 与内存 LRU 上限一致，防文件无限增长。
                    for ((key, entry) in snapshot.takeLast(4_000)) {
                        val items = JSONArray()
                        entry.items.forEach {
                            items.put(tvMediaItemToJson(it))
                        }
                        val child = JSONArray()
                        entry.childDirUrls.forEach { child.put(it) }
                        root.put(
                            key,
                            JSONObject()
                                .put("etag", entry.etag ?: "")
                                .put("modified", entry.lastModifiedMs)
                                .put("child", child)
                                .put("items", items)
                                .put("found", entry.foundVideos)
                        )
                    }
                    val enc = TvCrypto.encrypt(root.toString())
                    if (enc.isEmpty()) return@runCatching
                    val target = cacheFile(context)
                    val tmp = java.io.File(
                        context.filesDir, target.name + ".tmp"
                    )
                    tmp.writeText(enc, Charsets.UTF_8)
                    if (!tmp.renameTo(target)) {
                        target.writeText(enc, Charsets.UTF_8)
                        tmp.delete()
                    }
                }
            }
        }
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
    private const val KEY_CORRUPT = "mounts_json_corrupt_backup"

    /** 最近一次加载错误（解密失败/记录损坏/凭据解密失败），成功加载后清空。UI 须展示。 */
    @Volatile
    var lastLoadError: String? = null
        private set

    /** 最近一次保存错误（加密失败已中止保存、旧数据保留），成功保存后清空。UI 须展示。 */
    @Volatile
    var lastSaveError: String? = null
        private set

    /**
     * 一次性可见提示（如加载迁移清除了非 WebDAV 挂载误填的 /dav 路径）：
     * 挂载管理页经 [consumeLoadNotice] 取走展示一次；不含地址/账号。
     * 未被取走前一直保留（flag），同时已 Log 记录。
     */
    @Volatile
    var lastLoadNotice: String? = null
        private set

    /** 取走并清除一次性提示（UI 展示用）；无提示返回 null。 */
    @Synchronized
    fun consumeLoadNotice(): String? {
        val notice = lastLoadNotice
        lastLoadNotice = null
        return notice
    }

    /** 记录 /dav 路径清理提示（日志 + 可见 flag），文案不含任何服务器信息。 */
    private fun noteDavPathCleared(count: Int) {
        if (count <= 0) return
        lastLoadNotice =
            "已清除 $count 个非 WebDAV 挂载误填的 /dav 路径，其他路径未改动"
        Log.w("BuluskyMounts", "cleared leaked /dav path count=$count")
    }

    /**
     * 最近一次加载是否整体失败（主记录与备份均不可解）：为 true 时禁止以
     * 空列表保存覆盖原主记录；新增挂载恢复时原损坏记录先转存 corrupt 备份。
     */
    @Volatile
    var loadFailed: Boolean = false
        private set

    /** 未知类型条目原文（新版数据回退旧版）：保存时原样保留，绝不丢弃。 */
    private var preservedUnknownEntries: List<JSONObject> = emptyList()

    /** 凭据解密失败的挂载 id -> (密码失败, 令牌失败)：未重填前禁止保存覆盖。 */
    private var credentialFailedIds: Map<String, Pair<Boolean, Boolean>> = emptyMap()

    // Parsed-mounts cache keyed by the stored ciphertext. load() is
    // called per poster card (poster config) and per item in
    // protected-filter passes over tens of thousands of titles;
    // decrypting every mount credential on each call froze D-pad
    // navigation. Ciphertext equality is exact, so a hit is the
    // same record; save() refreshes the cache with the new record.
    private var cachedRaw: String? = null
    private var cachedMounts: List<TvMount>? = null

    @Synchronized
    fun load(context: Context): List<TvMount> {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (sp.contains(KEY_JSON)) {
            val raw = sp.getString(KEY_JSON, null)
            if (raw.isNullOrBlank()) {
                // 记录键存在但内容为空属损坏：明示并守卫，禁止空列表覆盖。
                loadFailed = true
                lastLoadError = "挂载记录为空或损坏，原始数据已保留未覆盖，请重新添加挂载"
                return emptyList()
            }
            val cached = cachedMounts
            if (cached != null && raw == cachedRaw) return cached
            val decoded = decodeStored(raw)
            if (decoded != null) {
                loadFailed = false
                preservedUnknownEntries = decoded.unknownEntries
                credentialFailedIds = decoded.credentialFailedIds
                lastLoadError = if (decoded.credentialErrors > 0) {
                    "有 ${decoded.credentialErrors} 个挂载的密码/令牌解密失败，请重新填写该挂载凭据"
                } else null
                if (decoded.credentialErrors > 0) {
                    Log.w(
                        "BuluskyMounts",
                        "mount credential decrypt failed count=${decoded.credentialErrors}"
                    )
                }
                noteDavPathCleared(decoded.clearedDavPathCount)
                // 旧版明文 JSON 立即迁移为整体密文；或迁移标记未落时经
                // save 回读校验后才清旧配置/写标记。凭据解密失败时不保存，
                // 避免把失败的空密码写回覆盖原密文，旧配置也保留不动。
                // 清理过误填 /dav 时一并回写落盘，迁移只发生一次；
                // 凭据解密失败时不保存（防空密码覆盖），下次加载再清再提示。
                if (decoded.credentialErrors == 0 &&
                    (!raw.startsWith("enc1:") ||
                        decoded.clearedDavPathCount > 0 ||
                        !sp.getBoolean(KEY_MIGRATION_DONE, false))
                ) {
                    save(context, decoded.mounts)
                } else if (decoded.credentialErrors == 0) {
                    cachedRaw = raw
                    cachedMounts = decoded.mounts
                }
                return decoded.mounts
            }
            // 主记录解密/解析失败：尝试备份；备份可用则明示恢复，绝不覆盖原密文。
            val backup = sp.getString(KEY_BACKUP, null)
            val backupDecoded = if (!backup.isNullOrBlank()) decodeStored(backup) else null
            if (backupDecoded != null) {
                loadFailed = false
                preservedUnknownEntries = backupDecoded.unknownEntries
                credentialFailedIds = backupDecoded.credentialFailedIds
                lastLoadError = "挂载记录损坏，已从备份恢复；请检查挂载列表是否完整"
                Log.w("BuluskyMounts", "mounts_json undecodable; recovered from backup")
                noteDavPathCleared(backupDecoded.clearedDavPathCount)
                if (backupDecoded.credentialErrors == 0 &&
                    (!backup!!.startsWith("enc1:") ||
                        backupDecoded.clearedDavPathCount > 0)
                ) {
                    save(context, backupDecoded.mounts)
                }
                return backupDecoded.mounts
            }
            loadFailed = true
            lastLoadError = "挂载记录解密失败且备份不可用，原始数据已保留未覆盖，请重新添加挂载"
            Log.w("BuluskyMounts", "mounts_json and backup undecodable; keeping originals")
            return emptyList()
        }
        // 无挂载记录：迁移旧版单 WebDAV 配置一次。即使旧版已写过迁移标记
        // （旧逻辑先写标记后保存，保存失败会丢配置），只要无挂载记录且旧
        // 配置还在就重新迁移；删光挂载时 KEY_JSON 为空数组，不会走到这里复活。
        val legacy = TvWebDavScanner.loadConfig(context)
        if (legacy.serverUrl.isBlank()) {
            // 无旧配置可迁：不清旧键、不写标记，下次仍可迁移。
            loadFailed = false
            return emptyList()
        }
        val migrated = listOf(
            TvMount(
                type = TvMountType.WEBDAV,
                serverUrl = legacy.serverUrl,
                path = legacy.path,
                username = legacy.username,
                password = legacy.password,
                verifyCert = legacy.verifyCert
            )
        )
        // save 成功且回读校验通过后，save 内部才写迁移标记并清旧配置；
        // 保存失败则旧配置与标记原样保留，下次启动重试迁移。
        if (save(context, migrated)) {
            loadFailed = false
            lastLoadError = null
        } else {
            lastLoadError = lastSaveError ?: "旧 WebDAV 配置迁移保存失败，旧配置已保留"
        }
        return migrated
    }

    /**
     * 保存前规范化（只动媒体服务器，其余原样）：路径字段或地址内嵌路径
     * 恰为 /dav 属旧默认泄漏，一并清除（WebDAV 的 /dav、SMB 共享名不动）；
     * Jellyfin Base URL 写在 path 字段时拼进 serverUrl 真生效（表单保存
     * 本就双写，扫码/导入只写 path 时此前被 base() 忽略）；Emby 等无
     * 路径字段类型旧 path 原样保留、不拼地址。返回 (挂载, 是否清了 /dav)。
     */
    private fun normalizeMountForSave(m: TvMount): Pair<TvMount, Boolean> {
        if (!m.type.isMediaServer) return m to false
        var cleared = false
        var path = m.path.trim()
        if (path.trimEnd('/') == "/dav") {
            path = ""
            cleared = true
        }
        var url = m.serverUrl.trim()
        val urlMatch = Regex("""^([A-Za-z][A-Za-z0-9+.-]*://[^/?#]+|[^/?#]+)(/[^?#]*)?([?#].*)?$""")
            .matchEntire(url)
        if (urlMatch != null) {
            val authority = urlMatch.groupValues[1]
            var urlPath = urlMatch.groupValues[2]
            val suffix = urlMatch.groupValues[3]
            if (urlPath.trimEnd('/') == "/dav") {
                urlPath = ""
                cleared = true
            }
            if (m.type == TvMountType.JELLYFIN && path.isNotBlank()) {
                val basePath = if (path.startsWith("/")) path.trimEnd('/')
                else "/${path.trimEnd('/')}"
                if (urlPath.trimEnd('/') != basePath) {
                    urlPath = urlPath.trimEnd('/') + basePath
                }
            }
            url = authority + urlPath + suffix
        }
        return m.copy(serverUrl = url, path = path) to cleared
    }

    /**
     * 整体加密保存。返回是否真落盘：任一凭据或整份 JSON 加密失败时中止、
     * 保留旧主记录与旧备份、置 [lastSaveError]，绝不写空串/明文假装成功。
     * 备份只写密文：上一版已是密文且可解密才原样备份；上一版明文先加密再备份；
     * 上一版已损坏则保留既有备份不被坏数据覆盖。
     */
    @Synchronized
    fun save(context: Context, mountsIn: List<TvMount>): Boolean {
        // 落盘前最后一道防线：媒体 /dav 泄漏（路径字段+地址内嵌）清除、
        // Jellyfin Base 拼进地址（见 normalizeMountForSave）。
        var clearedDav = 0
        val mounts = mountsIn.map { m ->
            val (normalized, cleared) = normalizeMountForSave(m)
            if (cleared) clearedDav++
            normalized
        }
        noteDavPathCleared(clearedDav)
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val previous = sp.getString(KEY_JSON, null)
        val previousDecoded = previous?.takeIf { it.isNotBlank() }
            ?.let { decodeStored(it) }
        // 加载整体失败守卫：禁止以空列表覆盖原主记录（新增恢复走下方
        // corrupt 转存后才允许非空保存）。
        if ((loadFailed || (previous != null && previousDecoded == null)) &&
            mounts.isEmpty()
        ) {
            lastSaveError = "挂载记录加载失败，已阻止以空列表覆盖原记录；请重新添加挂载恢复"
            Log.w("BuluskyMounts", "save empty blocked after load failure")
            return false
        }
        // 必填强制（保存层，不只 UI）：新增或改动了类型/地址/路径/账号/
        // 密码的挂载必须过 validationError，扫码/导入/直调 save 同口径；
        // 未改动的存量挂载不拦（启停/扫描状态/令牌回写/删除其他挂载
        // 不被旧数据不完整堵死，改它时才要求补齐）。
        val previousById = (previousDecoded?.mounts ?: emptyList())
            .associateBy { it.id }
            .mapValues { normalizeMountForSave(it.value).first }
        for (m in mounts) {
            val old = previousById[m.id]
            val changed = old == null || old.type != m.type ||
                old.serverUrl != m.serverUrl || old.path != m.path ||
                old.username != m.username || old.password != m.password
            if (changed) {
                val invalid = m.validationError()
                if (invalid != null) {
                    lastSaveError =
                        "挂载未保存：${m.type.label} $invalid（旧挂载记录已保留）"
                    Log.w("BuluskyMounts", "save blocked: required field missing")
                    return false
                }
            }
        }
        // 凭据解密失败守卫：该挂载密码/令牌未重新填写（仍为空）时禁止保存，
        // 防止把解密失败的空值写回覆盖原密文；重填后放行，删除该挂载也放行。
        val failedIds = credentialFailedIds +
            (previousDecoded?.credentialFailedIds ?: emptyMap())
        for (m in mounts) {
            val failed = failedIds[m.id] ?: continue
            if ((failed.first && m.password.isEmpty()) ||
                (failed.second && m.token.isEmpty())
            ) {
                lastSaveError =
                    "有挂载的密码/令牌解密失败，请先重新填写该挂载凭据再保存（原凭据已保留）"
                Log.w("BuluskyMounts", "save blocked: credential decrypt failed mount")
                return false
            }
        }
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
                    .put("lastScanMs", m.lastScanMs)
                    .put("lastScanStatus", m.lastScanStatus)
                    .put("verifyCert", m.verifyCert)
                    .put("domain", m.domain)
            )
        }
        // 未知类型条目原样保留（本次加载的 + 上一版记录里的），不丢弃。
        val knownIds = mounts.map { it.id }.toSet()
        val unknownByRaw = LinkedHashMap<String, JSONObject>()
        for (entry in preservedUnknownEntries +
            (previousDecoded?.unknownEntries ?: emptyList())) {
            if (entry.optString("id") !in knownIds) {
                unknownByRaw[entry.toString()] = entry
            }
        }
        for (entry in unknownByRaw.values) arr.put(JSONObject(entry.toString()))
        val encrypted = TvCrypto.encrypt(arr.toString())
        if (encrypted.isEmpty()) {
            lastSaveError = "挂载记录加密失败，未保存，旧挂载记录已保留"
            Log.w("BuluskyMounts", "mounts_json encrypt failed; save aborted")
            return false
        }
        val editor = sp.edit()
        if (!previous.isNullOrBlank() && previous != encrypted) {
            if (previousDecoded == null) {
                // 上一版已损坏：先转存 corrupt 备份（不覆盖已有转存），
                // 恢复保存不得让原始损坏记录彻底消失。
                if (sp.getString(KEY_CORRUPT, null).isNullOrBlank()) {
                    editor.putString(KEY_CORRUPT, previous)
                }
            } else {
                val backupValue = when {
                    previous.startsWith("enc1:") ->
                        if (TvCrypto.decryptOrNull(previous) != null) previous else null
                    else -> TvCrypto.encrypt(previous).ifEmpty { null }
                }
                // backupValue 为 null 时保留既有备份，不被坏数据覆盖。
                if (backupValue != null) editor.putString(KEY_BACKUP, backupValue)
            }
        }
        if (!editor.putString(KEY_JSON, encrypted).commit()) {
            lastSaveError = "挂载记录写入失败，旧挂载记录已保留"
            return false
        }
        // 回读校验：解密回读与入参一致后，才写迁移标记并清旧单 WebDAV 配置。
        val readBack = sp.getString(KEY_JSON, null)?.let { decodeStored(it) }
        val verified = readBack != null &&
            readBack.mounts.size == mounts.size &&
            readBack.mounts.zip(mounts).all { (stored, input) ->
                stored.id == input.id && stored.type == input.type &&
                    stored.serverUrl == input.serverUrl &&
                    stored.path == input.path &&
                    stored.username == input.username &&
                    stored.password == input.password &&
                    stored.token == input.token &&
                    stored.enabled == input.enabled &&
                    stored.verifyCert == input.verifyCert &&
                    stored.domain == input.domain
            }
        if (!verified) {
            lastSaveError = "挂载记录保存后回读校验失败，旧配置已保留未清理"
            Log.w("BuluskyMounts", "mounts save readback verify failed")
            return false
        }
        cachedRaw = encrypted
        cachedMounts = mounts
        preservedUnknownEntries = unknownByRaw.values.toList()
        credentialFailedIds = failedIds.filterKeys { id ->
            mounts.any { it.id == id }
        }.filter { (id, failed) ->
            val m = mounts.first { it.id == id }
            (failed.first && m.password.isEmpty()) ||
                (failed.second && m.token.isEmpty())
        }
        loadFailed = false
        lastSaveError = null
        // 迁移标记落盘成功后才清旧配置；标记失败则旧配置保留下次重试。
        if (sp.edit().putBoolean(KEY_MIGRATION_DONE, true).commit()) {
            TvWebDavScanner.clearLegacyConfig(context)
        }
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
        // 存量先规范化再去重/合并（Jellyfin Base、/dav 泄漏与候选同口径，
        // 防同一挂载因表示不同重复添加）；保存时一并落盘。
        val existing = load(context)
            .map { normalizeMountForSave(it).first }
            .toMutableList()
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
            // WebDAV 路径留空=尚未探测：与同地址同账号、路径已探测为
            // / 或 /dav 的已有挂载视为同一挂载，防空白默认改版后重复添加。
            val index = indexByKey[key] ?: if (
                candidate.type == TvMountType.WEBDAV &&
                candidate.path.isBlank()
            ) {
                existing.indexOfFirst { old ->
                    old.type == TvMountType.WEBDAV &&
                        buildServerUrl(old.serverUrl, 0, old.type) ==
                        candidate.serverUrl &&
                        old.username.trim().lowercase() ==
                        candidate.username.trim().lowercase() &&
                        old.path.trim().trimEnd('/') in setOf("", "/dav")
                }.takeIf { it >= 0 }
            } else null
            if (index == null) {
                // 必填不过的导入条目跳过计数，不整批失败、不假报新增。
                if (candidate.validationError() != null) {
                    skipped++
                    continue
                }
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
                    enabled = candidate.enabled,
                    verifyCert = candidate.verifyCert,
                    domain = candidate.domain.ifBlank { old.domain }
                )
                // 合并后校验（密码留空保留本地密码时以合并结果为准）：
                // 仍缺必填则跳过该条，不覆盖已有挂载。
                if (merged.validationError() != null) {
                    skipped++
                } else if (merged != old) {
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
                .ifBlank { type.defaultPath }
            // 地址内嵌 userinfo 拆凭据：字段已填优先，内嵌作兜底不丢弃。
            val (infoUser, infoPass) = extractUserInfo(address)
            incoming.add(
                TvMount(
                    type = type,
                    name = obj.optString("name", "").trim(),
                    serverUrl = buildServerUrl(address, port, type),
                    path = path,
                    username = obj.optString("username", "").trim()
                        .ifBlank { infoUser },
                    password = obj.optString("password", "")
                        .ifEmpty { infoPass },
                    enabled = obj.optBoolean("enabled", true),
                    verifyCert = obj.optBoolean("verifyCert", true),
                    domain = obj.optString("domain", "").trim()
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
        "feiniu", "fnnas", "fnos", "飞牛影视", "飞牛" -> TvMountType.FEINIU
        "zspace", "jikongjian", "极空间影视", "极影视", "极空间" -> TvMountType.ZSPACE
        "ugreen", "绿联云", "绿联" -> TvMountType.UGREEN
        "smb", "cifs" -> TvMountType.SMB
        else -> runCatching { TvMountType.valueOf(raw.uppercase()) }.getOrNull()
    }

    /** 规范化一条待导入挂载；地址为空（本地目录地址与路径皆空）视为无效返回 null。 */
    private fun normalizeIncoming(raw: TvMount): TvMount? {
        val serverUrl = buildServerUrl(raw.serverUrl, 0, raw.type)
        // 媒体服务器恰为 /dav 是旧默认泄漏，导入时清空；其余原样保留。
        // WebDAV 留空保持留空，保存/扫描探测后回写真实路径。
        val rawPath = raw.path.trim()
        // /dav 泄漏统一由下方 normalizeMountForSave 清除并计数，此处不重复记。
        val path = rawPath.ifBlank { raw.type.defaultPath }
        if (serverUrl.isBlank() && path.isBlank()) return null
        if (raw.type != TvMountType.LOCAL && serverUrl.isBlank()) return null
        val (infoUser, infoPass) = extractUserInfo(raw.serverUrl)
        val (normalized, clearedDav) = normalizeMountForSave(
            raw.copy(
                name = raw.name.trim(),
                serverUrl = serverUrl.ifBlank { path },
                path = path,
                username = raw.username.trim().ifBlank { infoUser },
                password = raw.password.ifEmpty { infoPass },
                domain = raw.domain.trim()
            )
        )
        if (clearedDav) noteDavPathCleared(1)
        return normalized
    }

    /** 拆地址内嵌 userinfo（百分号解码）；无内嵌凭据返回空对。 */
    private fun extractUserInfo(addressRaw: String): Pair<String, String> {
        var address = addressRaw.trim()
        if (address.isEmpty() || !address.contains('@')) return "" to ""
        address = when {
            address.startsWith("webdav://", true) ->
                "http://" + address.substring("webdav://".length)
            address.startsWith("davs://", true) ->
                "https://" + address.substring("davs://".length)
            address.contains("://") -> address
            else -> "http://$address"
        }
        val userInfo = runCatching { URI(address).userInfo }.getOrNull()
            ?: return "" to ""
        val decoded = TvWebDavConfig.percentDecode(userInfo)
        return decoded.substringBefore(':') to decoded.substringAfter(':', "")
    }

    /**
     * 由 address + port 组装服务器地址（导入/去重口径）：无 scheme 时按类型
     * 默认协议补（绿联 https、SMB smb、其余 http；显式 port=443 补 https），
     * 无端口时按类型示例端口补（Emby/Jellyfin 8096、飞牛 8005、极空间
     * 8021、绿联 9443；WebDAV 无示例不补）——仅当协议与类型默认一致或
     * 未写协议时补，显式 https 反代地址不被改成 :8096。显式 port 覆盖
     * 地址内端口，协议默认端口（80/443/445）省略，基础路径保留。
     * 本地目录（SAF URI/路径）原样返回。
     */
    private fun buildServerUrl(addressRaw: String, port: Int, type: TvMountType): String {
        var address = addressRaw.trim()
        if (address.isEmpty()) return ""
        if (type == TvMountType.LOCAL) return address
        // webdav:// 按 http、davs:// 按 https 规范化；smb:// 原样保留 scheme。
        address = when {
            address.startsWith("webdav://", true) ->
                "http://" + address.substring("webdav://".length)
            address.startsWith("davs://", true) ->
                "https://" + address.substring("davs://".length)
            else -> address
        }
        val hasScheme = address.startsWith("http://", true) ||
            address.startsWith("https://", true) ||
            address.startsWith("smb://", true)
        if (!hasScheme) {
            val scheme = when {
                port == 443 -> "https"
                port == 80 -> "http"
                else -> type.defaultScheme
            }
            // 裸 IPv6（多冒号无方括号）：整体加方括号，端口走独立字段。
            val authority = address.substringBefore('/')
            val rest = address.substring(authority.length)
            val bareIpv6 = !authority.startsWith("[") &&
                authority.count { it == ':' } >= 2 && !authority.contains('@')
            address = if (bareIpv6) "$scheme://[$authority]$rest"
            else "$scheme://$address"
        }
        val uri = runCatching { URI(address) }.getOrNull()
        val host = uri?.host
        if (uri == null || host.isNullOrBlank()) return address.trimEnd('/')
        val scheme = (uri.scheme ?: "http").lowercase()
        val hostForUrl = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val effectivePort = when {
            port in 1..65535 -> port
            uri.port != -1 -> uri.port
            // 无端口：协议与类型默认一致才补示例端口（裸主机已按默认
            // 协议组装，命中此路；显式 https 反代不补）。
            scheme == type.defaultScheme && type.examplePort > 0 ->
                type.examplePort
            else -> -1
        }
        val isDefaultPort = (scheme == "http" && effectivePort == 80) ||
            (scheme == "https" && effectivePort == 443) ||
            (scheme == "smb" && effectivePort == 445)
        // 重组地址不带 userinfo（凭据已拆到账号密码字段，见 extractUserInfo）。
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
        // WebDAV 留空=未探测，去重键保持空（与已探测 / 或 /dav 的
        // 同源挂载合并逻辑见 importMounts），不再冒充 /dav。
        var path = mount.path.trim()
        if (path.isNotEmpty() && !path.startsWith("/")) path = "/$path"
        if (path.length > 1) path = path.trimEnd('/')
        return listOf(
            mount.type.name,
            keyUrl,
            path,
            mount.username.trim().ifBlank { extractUserInfo(mount.serverUrl).first }
                .lowercase(),
            mount.domain.trim().lowercase()
        ).joinToString("|")
    }

    /** 一份已存储记录的解码结果（未知条目与凭据失败明细一并保留）。 */
    private data class DecodedMounts(
        val mounts: List<TvMount>,
        val credentialErrors: Int,
        val unknownEntries: List<JSONObject>,
        val credentialFailedIds: Map<String, Pair<Boolean, Boolean>>,
        /** 本次解码清除了多少个非 WebDAV 挂载误填的 /dav 路径。 */
        val clearedDavPathCount: Int = 0
    )

    /**
     * 解码一份已存储记录：enc1: 整体密文先解密，旧版明文 JSON 直接解析。
     * 整份解密/解析失败返回 null（与空列表区分）；未知类型条目不猜类型、
     * 不进挂载列表，但原文保留供保存时原样写回，绝不丢弃。
     */
    private fun decodeStored(raw: String): DecodedMounts? {
        val json = if (raw.startsWith("enc1:")) {
            TvCrypto.decryptOrNull(raw) ?: return null
        } else raw
        return parseOrNull(json)
    }

    private fun parseOrNull(raw: String): DecodedMounts? = runCatching {
        val arr = JSONArray(raw)
        val out = mutableListOf<TvMount>()
        val unknown = mutableListOf<JSONObject>()
        val credentialFailed = mutableMapOf<String, Pair<Boolean, Boolean>>()
        var credentialErrors = 0
        var clearedDavPathCount = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i)
            if (o == null) {
                // 非对象条目无法保留结构，计入未知并跳过（不崩溃）。
                continue
            }
            val type = runCatching { TvMountType.valueOf(o.optString("type", "WEBDAV")) }
                .getOrNull()
            if (type == null) {
                unknown.add(JSONObject(o.toString()))
                continue
            }
            val id = o.optString("id", UUID.randomUUID().toString().take(8))
            val passwordEnc = o.optString("passwordEnc", "")
            val tokenEnc = o.optString("tokenEnc", "")
            val password = TvCrypto.decryptOrNull(passwordEnc)
            val token = TvCrypto.decryptOrNull(tokenEnc)
            val passwordFailed = passwordEnc.isNotBlank() && password.isNullOrEmpty()
            val tokenFailed = tokenEnc.isNotBlank() && token.isNullOrEmpty()
            if (passwordFailed || tokenFailed) {
                credentialErrors++
                credentialFailed[id] = passwordFailed to tokenFailed
            }
            // 路径缺失默认空（WebDAV 待探测、媒体服务器可选）；
            // 媒体服务器存量 /dav 泄漏（路径字段或地址内嵌）加载即清除
            // 并回写，其他值（含 WebDAV 的 /dav、SMB 共享名）原样保留。
            val (cleanMount, clearedDav) = normalizeMountForSave(
                TvMount(
                    type = type,
                    serverUrl = o.optString("serverUrl", ""),
                    path = o.optString("path", "")
                )
            )
            if (clearedDav) clearedDavPathCount++
            out.add(
                TvMount(
                    id = id,
                    type = type,
                    name = o.optString("name", ""),
                    serverUrl = cleanMount.serverUrl,
                    path = cleanMount.path,
                    username = o.optString("username", ""),
                    password = password.orEmpty(),
                    token = token.orEmpty(),
                    userId = o.optString("userId", ""),
                    enabled = o.optBoolean("enabled", true),
                    lastScanMs = o.optLong("lastScanMs", 0L),
                    lastScanStatus = o.optString("lastScanStatus", ""),
                    verifyCert = o.optBoolean("verifyCert", true),
                    domain = o.optString("domain", "")
                )
            )
        }
        DecodedMounts(
            out, credentialErrors, unknown, credentialFailed,
            clearedDavPathCount
        )
    }.getOrNull()
}

/**
 * 状态文案脱敏（老板硬验收）：任何上屏状态只许挂载名 + 阶段 + 原因分类，
 * 绝不拼主机地址/账号。所有扫描/登录错误在 UI 前先过这里。
 */
internal fun tvSanitizeStatus(mount: TvMount?, raw: String): String {
    var text = raw
        .replace(Regex("""(?i)\b(?:https?|smb|content|file)://\S+"""), "")
        .replace(Regex("""\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b"""), "")
        .replace(Regex("""\s+"""), " ").trim(' ', '：', ':', '·', '-')
    if (mount != null) {
        val host = runCatching { URI(mount.serverUrl).host }.getOrNull().orEmpty()
        if (host.isNotBlank()) text = text.replace(host, "").trim()
        if (mount.username.isNotBlank()) text = text.replace(mount.username, "").trim()
    }
    return text.ifBlank { "操作失败，请稍后重试" }
}

/** 错误分类：路径/账号/认证/证书/超时/解析/网络，只给分类不给地址。 */
internal fun tvClassifyError(e: Throwable): String = when (e) {
    is javax.net.ssl.SSLHandshakeException, is javax.net.ssl.SSLException ->
        "证书校验失败，可检查证书或关闭证书校验后重试"
    is java.net.SocketTimeoutException -> "连接超时，请检查网络后重试"
    is java.net.UnknownHostException -> "地址无法解析，请检查填写的地址"
    is java.net.ConnectException -> "连接被拒绝，请检查服务是否开启与端口"
    is org.json.JSONException -> "服务器返回内容无法解析"
    else -> "连接失败，请检查网络与填写内容"
}

/** 智能粘贴解析结果：完整 URL 拆协议/地址/端口/路径/账号。 */
internal data class TvSmartPaste(
    val scheme: String, val host: String, val port: String,
    val path: String, val username: String, val password: String
)

internal fun tvParseSmartPaste(raw: String): TvSmartPaste? {
    var text = raw.trim()
    if (!text.contains("://")) return null
    // webdav:// 按 http、davs:// 按 https 拆分。
    text = when {
        text.startsWith("webdav://", true) ->
            "http://" + text.substring("webdav://".length)
        text.startsWith("davs://", true) ->
            "https://" + text.substring("davs://".length)
        else -> text
    }
    val uri = runCatching { URI(text) }.getOrNull() ?: return null
    val host = uri.host?.removeSurrounding("[", "]") ?: return null
    val userInfo = TvWebDavConfig.percentDecode(uri.userInfo.orEmpty())
    return TvSmartPaste(
        scheme = (uri.scheme ?: "http").lowercase(),
        host = host,
        port = if (uri.port > 0) uri.port.toString() else "",
        path = uri.path.orEmpty().let { if (it == "/") "" else it },
        username = userInfo.substringBefore(':'),
        password = userInfo.substringAfter(':', "")
    )
}


/** 智能粘贴本地预览（脱敏）：只显示协议/打码主机/端口/路径与凭据有无。 */
internal fun tvSmartPastePreview(p: TvSmartPaste): String {
    val h = p.host
    val maskedHost = when {
        h.length <= 2 -> "***"
        h.contains('.') -> h.take(2) + "***." + h.substringAfterLast('.')
        else -> h.take(2) + "***"
    }
    return buildString {
        append(p.scheme).append("://").append(maskedHost)
        if (p.port.isNotBlank()) append(':').append(p.port)
        append(if (p.path.isBlank()) "（根路径）" else "（含路径）")
        append(" · 用户名").append(if (p.username.isBlank()) "无" else "已填（打码）")
        append(" · 密码").append(if (p.password.isBlank()) "无" else "已填（打码）")
    }
}

/**
 * SMB 协议探测（半落地，如实标注）：无新依赖前提下只做 TCP 445 连通 +
 * SMB2 NEGOTIATE 协商报文并解析方言，证明对端真是 SMB 服务；
 * 完整 SMB2/3 会话/共享枚举/文件读取未接通，扫描绝不假装成功。
 */
object TvSmbProbe {
    suspend fun probe(mount: TvMount): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val host = runCatching {
            val u = if (mount.serverUrl.contains("://")) mount.serverUrl
            else "smb://${mount.serverUrl}"
            URI(u).host
        }.getOrNull()
        if (host.isNullOrBlank()) return@withContext false to "请填写服务器地址"
        val port = runCatching { URI(mount.serverUrl).port }.getOrNull()
            ?.takeIf { it > 0 } ?: 445
        try {
            java.net.Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress(host, port), 6000)
                socket.soTimeout = 6000
                // SMB2 NEGOTIATE：NetBIOS 会话头 + SMB2 头(64) + 结构(36) + 方言表。
                val dialects = intArrayOf(0x0202, 0x0210, 0x0300, 0x0302, 0x0311)
                val body = java.io.ByteArrayOutputStream()
                body.write(byteArrayOf(0xFE.toByte(), 'S'.code.toByte(), 'M'.code.toByte(), 'B'.code.toByte()))
                fun u16(v: Int) { body.write(v and 0xFF); body.write((v shr 8) and 0xFF) }
                fun u32(v: Int) { u16(v and 0xFFFF); u16((v shr 16) and 0xFFFF) }
                u16(64); u16(0); u32(0); u16(0); u16(1) // 结构大小/信用/状态/命令=NEGOTIATE/信用请求
                u32(0); u32(0) // 标志/下一命令
                repeat(8) { body.write(0) } // MessageId
                u32(0); u32(0) // 进程/树
                repeat(8) { body.write(0) } // SessionId
                repeat(16) { body.write(0) } // 签名
                u16(36); u16(dialects.size); u16(0) // 结构大小/方言数/安全模式(不虚报签名)
                u16(0); u32(0) // 保留/能力(不虚报 DFS/租约/加密等未实现能力)
                // ClientGuid 每请求随机（全零 GUID 会被部分服务器拒绝/误判同一客户端）。
                val guid = UUID.randomUUID()
                var guidBits = guid.mostSignificantBits
                repeat(8) { body.write((guidBits and 0xFF).toInt()); guidBits = guidBits shr 8 }
                guidBits = guid.leastSignificantBits
                repeat(8) { body.write((guidBits and 0xFF).toInt()); guidBits = guidBits shr 8 }
                u32(0) // NegotiateContextOffset
                u16(0); u16(0) // 上下文数/保留
                dialects.forEach { u16(it) }
                val payload = body.toByteArray()
                val frame = byteArrayOf(
                    0, ((payload.size shr 16) and 0xFF).toByte(),
                    ((payload.size shr 8) and 0xFF).toByte(), (payload.size and 0xFF).toByte()
                ) + payload
                socket.getOutputStream().apply { write(frame); flush() }
                val resp = ByteArray(1024)
                var read = 0
                while (read < 76) {
                    val n = socket.getInputStream().read(resp, read, resp.size - read)
                    if (n < 0) break
                    read += n
                }
                val isSmb2 = read >= 8 && resp[4] == 0xFE.toByte() &&
                    resp[5] == 'S'.code.toByte() && resp[6] == 'M'.code.toByte()
                if (!isSmb2) return@withContext false to "对端未返回 SMB 协商响应，请检查地址与端口"
                // 协商响应 DialectRevision 偏移：NetBIOS 头 4 + SMB2 头 64 +
                // 结构内 StructureSize(2)+SecurityMode(2) = resp[72]/resp[73]。
                val dialect = if (read >= 74) {
                    (resp[72].toInt() and 0xFF) or ((resp[73].toInt() and 0xFF) shl 8)
                } else 0
                val dialectText = when (dialect) {
                    0x0202 -> "SMB 2.0.2"; 0x0210 -> "SMB 2.1"; 0x0300 -> "SMB 3.0"
                    0x0302 -> "SMB 3.0.2"; 0x0311 -> "SMB 3.1.1"; 0x02FF -> "SMB 2.x"
                    else -> "SMB"
                }
                true to "已探测到 $dialectText 服务；当前版本 SMB 文件读取未接通，暂不能扫描播放"
            }
        } catch (e: Exception) {
            false to tvClassifyError(e)
        }
    }

    /**
     * 结构化探测诊断：失败归 [TvWebDavErrorKind.SMB] 种类（与 WebDAV
     * 路径/认证失败区分）；探测成功但文件读取未接通时 kind=NONE、
     * 文案明示未接通，绝不冒充可扫描。UI 批可改用本接口落状态。
     */
    suspend fun probeDiagnostic(mount: TvMount): TvWebDavDiagnostic {
        val (reachable, detail) = probe(mount)
        return if (reachable) {
            TvWebDavDiagnostic(TvWebDavErrorKind.NONE, detail)
        } else {
            TvWebDavDiagnostic(TvWebDavErrorKind.SMB, detail)
        }
    }
}

/** 影视库条目 JSON 序列化（影视库缓存与目录缓存共用，含 headers 只存密文）。 */
internal fun tvMediaItemToJson(item: TvMediaItem): JSONObject {
    val headers = JSONObject()
    item.headers.forEach { (k, v) -> headers.put(k, v) }
    val eps = JSONArray()
    item.episodes.forEach { (t, u) ->
        eps.put(JSONObject().put("t", t).put("u", u))
    }
    return JSONObject()
        .put("id", item.id).put("title", item.title)
        .put("category", item.category).put("genre", item.genre)
        .put("region", item.region).put("year", item.year)
        .put("rating", item.rating).put("subText", item.subText)
        .put("posterUrl", item.posterUrl).put("playUrl", item.playUrl)
        .put("updatedAt", item.updatedAt).put("headers", headers)
        .put("episodes", eps).put("overview", item.overview)
        .put("cast", item.cast).put("durationMs", item.durationMs)
        .put("premiereDate", item.premiereDate).put("quality", item.quality)
        .put("fileSizeBytes", item.fileSizeBytes)
        .put("sourceName", item.sourceName).put("sourceType", item.sourceType)
        .put("seasonCount", item.seasonCount)
}

internal fun tvMediaItemFromJson(o: JSONObject): TvMediaItem? {
    val headersObj = o.optJSONObject("headers")
    val headers = mutableMapOf<String, String>()
    headersObj?.keys()?.forEach { k -> headers[k] = headersObj.optString(k) }
    val epsArr = o.optJSONArray("episodes")
    val episodes = if (epsArr == null) emptyList() else
        (0 until epsArr.length()).mapNotNull { j ->
            val e = epsArr.optJSONObject(j) ?: return@mapNotNull null
            e.optString("t") to e.optString("u")
        }
    val item = TvMediaItem(
        id = o.optString("id"), title = o.optString("title"),
        category = o.optString("category"), genre = o.optString("genre"),
        region = o.optString("region"), year = o.optString("year"),
        rating = o.optString("rating"), subText = o.optString("subText"),
        posterUrl = o.optString("posterUrl"), playUrl = o.optString("playUrl"),
        updatedAt = o.optLong("updatedAt"), headers = headers,
        episodes = episodes,
        overview = o.optString("overview"), cast = o.optString("cast"),
        durationMs = o.optLong("durationMs"),
        premiereDate = o.optString("premiereDate"),
        quality = o.optString("quality"),
        fileSizeBytes = o.optLong("fileSizeBytes"),
        sourceName = o.optString("sourceName"),
        sourceType = o.optString("sourceType"),
        seasonCount = o.optInt("seasonCount")
    )
    return item.takeIf { it.id.isNotBlank() && it.title.isNotBlank() }
}

/** 影视库缓存快照：条目 + 完整性元数据（partial 不冒充完整扫描）。 */
data class TvLibraryCacheSnapshot(
    val items: List<TvMediaItem> = emptyList(),
    /** true=上次全量扫描完整成功后保存；false=扫描未完成/部分失败时保存。 */
    val complete: Boolean = false,
    val savedAtMs: Long = 0L,
    /** 最近一次完整扫描成功时刻（partial 保存不刷新此值）。 */
    val lastCompleteAtMs: Long = 0L
)

/**
 * 影视库扫描结果缓存：打开先显示上次结果，完整且新鲜时不自动重扫；
 * 扫描 partial 节流落盘（complete=false），崩溃/退出后下次显示已扫
 * 部分并后台增量续扫，不从零开始。整份 JSON（含播放 headers）经
 * TvCrypto 加密落盘；解密失败返回空不覆盖。
 */
object TvLibraryCache {
    private const val PREF = "bulusky_tv_library_cache"
    private const val KEY = "items_enc"
    private const val KEY_FP = "mount_fingerprint"
    private const val KEY_COMPLETE = "cache_complete"
    private const val KEY_SAVED_AT = "cache_saved_at"
    private const val KEY_LAST_COMPLETE = "cache_last_complete_at"

    fun fingerprint(mounts: List<TvMount>): String =
        mounts.filter { it.enabled }.joinToString(",") { mount ->
            // 指纹含地址/路径哈希（不暴露地址明文）：仅作完整性/
            // 新鲜度判定，缓存行按 mount_id 过滤读取，指纹变化
            // 不藏缓存（见 loadWindow）；换凭据旧行由撤墙先删。
            val addressHash = java.security.MessageDigest.getInstance("SHA-256")
                .digest(
                    (mount.serverUrl + "|" + mount.path)
                        .toByteArray(Charsets.UTF_8)
                ).joinToString("") { "%02x".format(it) }.take(16)
            "${mount.id}:${mount.type.name}:$addressHash"
        }

    private fun cacheFile(context: Context) =
        java.io.File(context.filesDir, "bulusky_tv_library_cache.enc")

    /** 轻量元数据（不解密条目）：(complete, lastCompleteAtMs)，指纹不符返回 (false, 0)。 */
    fun meta(context: Context, mounts: List<TvMount>): Pair<Boolean, Long> {
        val sp = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (sp.getString(KEY_FP, "") != fingerprint(mounts)) {
            return false to 0L
        }
        return sp.getBoolean(KEY_COMPLETE, false) to
            sp.getLong(KEY_LAST_COMPLETE, 0L)
    }

    /** 旧缓存清洗（v21）：推广剔除、数字标题补剧名、选集自然排序。 */
    private fun cleanLibraryItems(
        rawItems: List<TvMediaItem>
    ): List<TvMediaItem> = rawItems.mapNotNull { item ->
            if (LibraryNameRules.isPromoJunkName(item.title)) {
                null
            } else {
                var title = item.title
                if (LibraryNameRules.isNumericEpisodeTitle(title)) {
                    val segs = runCatching {
                        java.net.URI(item.playUrl).rawPath.orEmpty()
                    }.getOrDefault("")
                        .trim('/').split('/').filter { it.isNotBlank() }
                        .map { TvWebDavConfig.percentDecode(it) }
                        .dropLast(1)
                    val derived =
                        LibraryNameRules.seriesTitleFromSegments(segs)
                    if (derived.isNotBlank() &&
                        !LibraryNameRules.isNumericEpisodeTitle(derived)
                    ) {
                        title = derived
                    }
                }
                item.copy(
                    title = title,
                    episodes = item.episodes
                        .filter {
                            !LibraryNameRules.isPromoJunkName(it.first)
                        }
                        .sortedWith(
                            compareBy(LibraryNameRules.naturalComparator) {
                                it.first
                            }
                        )
                )
            }
    }

    suspend fun loadSnapshot(
        context: Context, mounts: List<TvMount>
    ): TvLibraryCacheSnapshot = withContext(Dispatchers.IO) {
        val sp = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val db = TvLibraryDb.get(context)
        val fp = fingerprint(mounts)
        val fpMatches = sp.getString(KEY_FP, "") == fp ||
            db.getMeta("fingerprint") == fp
        // SQLite 行按 mount_id 隔离、读取按启用挂载集过滤：
        // 指纹变化（新增/停用/编辑任一挂载）不得把其余挂载
        // 的缓存目录整表藏掉塌成空库——挂载报错（403 等）时
        // 必须继续显示上次缓存。指纹不符只影响完整性判定
        // （complete=false 触发后台重扫），不影响缓存可读；
        // 停用/已删挂载行被 enabledIds 过滤，不复活。
        // 换凭据/换地址的旧行已由撤墙路径先行删除，不在此复活。
        val enabledIds = mounts.filter { it.enabled }.map { it.id }
        val rawTotal = db.countByMounts(enabledIds)
        if (rawTotal > 0) {
            val paged = ArrayList<TvMediaItem>()
            // 偏移按原始行推进：解密失败行被 page 跳过时按返回
            // 数推进会重复读/提前截断。
            var offset = 0
            while (offset < rawTotal) {
                paged.addAll(db.page(offset, 1000, enabledIds))
                offset += 1000
            }
            val savedAtDb = if (fpMatches) {
                sp.getLong(KEY_SAVED_AT, 0L)
            } else 0L
            return@withContext TvLibraryCacheSnapshot(
                items = cleanLibraryItems(paged),
                complete = fpMatches && if (savedAtDb == 0L) {
                    paged.isNotEmpty()
                } else sp.getBoolean(KEY_COMPLETE, false),
                savedAtMs = savedAtDb,
                lastCompleteAtMs = if (fpMatches) {
                    sp.getLong(KEY_LAST_COMPLETE, 0L)
                } else 0L
            )
        }
        if (!fpMatches) {
            // 无 DB 缓存行且指纹不符：旧 JSON 不迁移不复活。
            return@withContext TvLibraryCacheSnapshot()
        }
        // 旧版整库加密 JSON：解密一次迁移进 SQLite（分批写入），
        // 旧文件保留作备份不删，迁移失败仍返回旧条目不丢库。
        val enc = runCatching {
            cacheFile(context).takeIf { it.isFile }?.readText(Charsets.UTF_8)
        }.getOrNull() ?: sp.getString(KEY, null)
            ?: return@withContext TvLibraryCacheSnapshot()
        val json = TvCrypto.decryptOrNull(enc)
            ?: return@withContext TvLibraryCacheSnapshot()
        val rawItems = runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { tvMediaItemFromJson(it) }
            }
        }.getOrDefault(emptyList())
        // 迁移：分批 upsert 进 SQLite；失败不影响本次返回旧条目。
        runCatching {
            rawItems.chunked(500).forEachIndexed { idx, chunk ->
                db.upsertBatch(chunk, idx * 500)
            }
            if (rawItems.isNotEmpty()) {
                db.putMeta("fingerprint", fingerprint(mounts))
            }
        }
        val items = cleanLibraryItems(rawItems)
        val savedAt = sp.getLong(KEY_SAVED_AT, 0L)
        TvLibraryCacheSnapshot(
            items = items,
            // 旧版缓存无元数据（savedAt=0）：当年只在全 SUCCESS 时保存，
            // 视为完整但时刻未知，触发一次增量检查后即有元数据。
            complete = if (savedAt == 0L) items.isNotEmpty()
                else sp.getBoolean(KEY_COMPLETE, false),
            savedAtMs = savedAt,
            lastCompleteAtMs = sp.getLong(KEY_LAST_COMPLETE, 0L)
        )
    }

    suspend fun load(
        context: Context, mounts: List<TvMount>
    ): List<TvMediaItem> = loadSnapshot(context, mounts).items

    /**
     * 墙面窗口一页：[items] 为本页清洗后条目，[nextOffset] 为下页
     * 原始行偏移（只计启用挂载行），[total] 为启用挂载原始行总数
     * （清洗/去重/受保护隐藏后可见数可少于它），[hasMore] 为真
     * 表示 DB 里还有未读行，焦点近尾时再读下一页。
     */
    data class TvLibraryWindow(
        val items: List<TvMediaItem> = emptyList(),
        val nextOffset: Int = 0,
        val total: Int = 0,
        val hasMore: Boolean = false,
        val complete: Boolean = false,
        val savedAtMs: Long = 0L,
        val lastCompleteAtMs: Long = 0L
    )

    /**
     * 窗口读：只解密本页行，整库不进内存。清洗（推广剔除等）会
     * 缩页，故循环补读原始行直到凑够 [limit] 或读尽；偏移按原始
     * 行推进，解密失败行跳过不卡死、不重复读。
     * 旧版整库 JSON 尚未迁移时先走 loadSnapshot 一次性迁移进
     * SQLite 再窗口读；迁移失败则整表返回且 hasMore=false，
     * 如实全量、不假装分页截断墙面。
     */
    suspend fun loadWindow(
        context: Context, mounts: List<TvMount>,
        offset: Int, limit: Int
    ): TvLibraryWindow = withContext(Dispatchers.IO) {
        val sp = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val db = TvLibraryDb.get(context)
        val fp = fingerprint(mounts)
        val fpMatches = sp.getString(KEY_FP, "") == fp ||
            db.getMeta("fingerprint") == fp
        val enabledIdsEarly = mounts.filter { it.enabled }.map { it.id }
        // DB 有启用挂载缓存行就直接窗口读（按 mount_id 过滤），
        // 指纹变化（新增/停用/编辑挂载、挂载报错）不得把缓存
        // 目录塌成空墙；指纹不符只标 complete=false 触发重扫。
        if (db.countByMounts(enabledIdsEarly) == 0) {
            // 无 DB 缓存行：旧 JSON 迁移（loadSnapshot 内分批落库），
            // 指纹不符时 loadSnapshot 返回空，不复活旧 JSON。
            val snap = loadSnapshot(context, mounts)
            if (db.countByMounts(enabledIdsEarly) == 0) {
                val enabledIds = mounts.filter { it.enabled }
                    .map { it.id }.toSet()
                val all = snap.items.filter {
                    it.id.removePrefix("mount:")
                        .substringBefore(':') in enabledIds
                }.sortedByDescending { it.updatedAt }
                return@withContext TvLibraryWindow(
                    items = all, nextOffset = all.size,
                    total = all.size, hasMore = false,
                    complete = snap.complete,
                    savedAtMs = snap.savedAtMs,
                    lastCompleteAtMs = snap.lastCompleteAtMs
                )
            }
        }
        val enabledIds = mounts.filter { it.enabled }.map { it.id }
        val total = db.countByMounts(enabledIds)
        val collected = ArrayList<TvMediaItem>()
        var rawOffset = offset.coerceIn(0, total)
        while (collected.size < limit && rawOffset < total) {
            val rawChunk = minOf(limit, total - rawOffset)
            val raw = db.page(rawOffset, rawChunk, enabledIds)
            rawOffset += rawChunk
            collected.addAll(cleanLibraryItems(raw))
        }
        // 指纹不符：缓存照常显示，但完整性/时刻不冒充当前
        // 挂载集的扫描结果（savedAt=0 使自动重扫不被冷却挡住，
        // 报错后横幅提示、缓存保留）。
        val savedAt = if (fpMatches) sp.getLong(KEY_SAVED_AT, 0L) else 0L
        TvLibraryWindow(
            items = collected, nextOffset = rawOffset, total = total,
            hasMore = rawOffset < total,
            complete = fpMatches && if (savedAt == 0L) total > 0
                else sp.getBoolean(KEY_COMPLETE, false),
            savedAtMs = savedAt,
            lastCompleteAtMs = if (fpMatches) {
                sp.getLong(KEY_LAST_COMPLETE, 0L)
            } else 0L
        )
    }

    /**
     * 单挂载撤墙落盘：只删该挂载行并把指纹推进到 [nextMounts]，
     * 不整表 save（窗口模式内存只有一页，整表 save 在 complete
     * 时会误删未加载行）。旧 JSON 未迁移时先按 [mountsBefore]
     * 迁移进 DB 再删；迁移失败则全量过滤保存兜底，不丢其他挂载。
     */
    suspend fun removeMount(
        context: Context, mountsBefore: List<TvMount>,
        nextMounts: List<TvMount>, mountId: String,
        complete: Boolean
    ): Unit = withContext(Dispatchers.IO) {
        val db = TvLibraryDb.get(context)
        if (db.count() == 0) {
            val snap = loadSnapshot(context, mountsBefore)
            if (db.count() == 0 && snap.items.isNotEmpty()) {
                save(
                    context, nextMounts,
                    snap.items.filter {
                        it.id.removePrefix("mount:")
                            .substringBefore(':') != mountId
                    },
                    complete = complete
                )
                return@withContext
            }
        }
        runCatching { db.deleteByMount(mountId) }
        db.putMeta("fingerprint", fingerprint(nextMounts))
        // 旧整库 JSON 必须失效：否则删空 DB（或 DB 本空而旧
        // JSON 指纹不符本不可读）后指纹推进到 nextMounts，
        // 下次 loadSnapshot 会把旧 JSON 迁移回来，已删/旧凭据
        // 挂载复活。迁移失败全量兜底分支已在上方 return。
        runCatching { cacheFile(context).delete() }
        val now = System.currentTimeMillis()
        val edit = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().remove(KEY)
            .putString(KEY_FP, fingerprint(nextMounts))
            .putBoolean(KEY_COMPLETE, complete)
            .putLong(KEY_SAVED_AT, now)
        if (complete) edit.putLong(KEY_LAST_COMPLETE, now)
        edit.apply()
    }

    /**
     * 详情相关推荐走 DB 分页扫描：逐页解密、凑够 [limit] 即停，
     * 不为详情把整库拉进内存；受保护条目未解锁不进推荐。
     * DB 无权威数据（旧 JSON 未迁移）时回退快照过滤。
     */
    suspend fun related(
        context: Context, mounts: List<TvMount>, item: TvMediaItem,
        securityUnlocked: Boolean, limit: Int = 10
    ): List<TvMediaItem> = withContext(Dispatchers.IO) {
        if (item.category.isBlank() && item.genre.isBlank()) {
            return@withContext emptyList()
        }
        fun matches(candidate: TvMediaItem): Boolean =
            candidate.id != item.id &&
                (securityUnlocked ||
                    !tvIsProtectedItem(context, candidate)) &&
                ((item.category.isNotBlank() &&
                    candidate.category == item.category) ||
                    (item.genre.isNotBlank() &&
                        candidate.genre == item.genre))
        val db = TvLibraryDb.get(context)
        val enabledIds = mounts.filter { it.enabled }.map { it.id }
        // 与 loadWindow 同口径：有启用挂载缓存行就读 DB，
        // 指纹变化不藏缓存（相关推荐不因挂载报错变空）。
        if (db.countByMounts(enabledIds) == 0) {
            return@withContext loadSnapshot(context, mounts).items
                .filter { matches(it) }.take(limit)
        }
        val total = db.countByMounts(enabledIds)
        val out = ArrayList<TvMediaItem>(limit)
        var rawOffset = 0
        while (out.size < limit && rawOffset < total) {
            val rawChunk = minOf(500, total - rawOffset)
            val raw = db.page(rawOffset, rawChunk, enabledIds)
            rawOffset += rawChunk
            cleanLibraryItems(raw).forEach { candidate ->
                if (out.size < limit && matches(candidate)) {
                    out.add(candidate)
                }
            }
        }
        out
    }

    /**
     * 保存缓存。[complete]=true 仅当全量扫描完整成功（或单挂载成功且
     * 此前已完整）；partial 保存不刷新 lastCompleteAt。完整扫描真空库
     * 清缓存；partial 空结果不覆盖旧缓存。
     */
    suspend fun save(
        context: Context,
        mounts: List<TvMount>,
        items: List<TvMediaItem>,
        complete: Boolean = true
    ): Unit = withContext(Dispatchers.IO) {
        val sp = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val db = TvLibraryDb.get(context)
        if (items.isEmpty()) {
            if (complete) {
                // 完整扫描真空库才清库；partial 空结果绝不覆盖旧库。
                runCatching { db.clearAll() }
                runCatching { cacheFile(context).delete() }
                val now = System.currentTimeMillis()
                db.putMeta("fingerprint", fingerprint(mounts))
                sp.edit().remove(KEY)
                    .putString(KEY_FP, fingerprint(mounts))
                    .putBoolean(KEY_COMPLETE, true)
                    .putLong(KEY_SAVED_AT, now)
                    .putLong(KEY_LAST_COMPLETE, now)
                    .apply()
            }
            return@withContext
        }
        // 分批 upsert（500/批事务）：不再整库 JSONArray+加密+Base64
        // 数份全量拷贝。完整扫描后删已消失条目；partial 只增不删，
        // 失败/中断绝不让库变空。
        runCatching {
            items.chunked(500).forEachIndexed { idx, chunk ->
                db.upsertBatch(chunk, idx * 500)
            }
            if (complete) db.deleteStale(items.map { it.id })
            db.putMeta("fingerprint", fingerprint(mounts))
            val now = System.currentTimeMillis()
            val edit = sp.edit().remove(KEY)
                .putString(KEY_FP, fingerprint(mounts))
                .putBoolean(KEY_COMPLETE, complete)
                .putLong(KEY_SAVED_AT, now)
            if (complete) edit.putLong(KEY_LAST_COMPLETE, now)
            edit.apply()
        }
    }

    /**
     * 扫描批次流式落库：批次到达即写 SQLite，进程被杀已写部分
     * 不丢，下次打开显示已扫部分并增量续扫。指纹不符（挂载已
     * 变更）不写，避免旧扫描污染新库。只增不删。
     */
    suspend fun upsertStreamingBatch(
        context: Context,
        mounts: List<TvMount>,
        batch: List<TvMediaItem>,
        sortBase: Int
    ): Unit = withContext(Dispatchers.IO) {
        if (batch.isEmpty()) return@withContext
        val db = TvLibraryDb.get(context)
        val fp = fingerprint(mounts)
        val existing = db.getMeta("fingerprint")
        if (existing != null && existing != fp) return@withContext
        runCatching {
            batch.chunked(250).forEachIndexed { idx, chunk ->
                db.upsertBatch(chunk, sortBase + idx * 250)
            }
            db.putMeta("fingerprint", fp)
        }
    }

    /** 扫描中途只更新元数据（批次已流式落库，不再整库序列化）。 */
    suspend fun markPartial(
        context: Context, mounts: List<TvMount>
    ): Unit = withContext(Dispatchers.IO) {
        val sp = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        // 指纹已变更（挂载改址/增删）时不推进指纹：否则旧 DB 行
        // 会被当作新挂载集的缓存墙读出。只标未完成+时刻，
        // 指纹由批次落库/终态推进。
        val edit = sp.edit()
            .putBoolean(KEY_COMPLETE, false)
            .putLong(KEY_SAVED_AT, System.currentTimeMillis())
        val existingFp = sp.getString(KEY_FP, "")
        if (existingFp.isNullOrEmpty() || existingFp == fingerprint(mounts)) {
            edit.putString(KEY_FP, fingerprint(mounts))
        }
        edit.apply()
    }

    /**
     * 同步流式落库（扫描回调线程直接调用，形成背压）：批次写
     * SQLite + seen 集，不经协程 launch 排队积压 mapped 批次。
     * 指纹不符不写。异常上抛由调用方隔离记录。
     */
    fun upsertStreamingBatchSync(
        context: Context,
        mounts: List<TvMount>,
        batch: List<TvMediaItem>,
        sortBase: Int,
        seenMountId: String? = null
    ) {
        if (batch.isEmpty()) return
        val db = TvLibraryDb.get(context)
        val fp = fingerprint(mounts)
        // 不因指纹变化丢批次：挂载集变更后指纹必变，行按
        // mount_id 隔离、窗口按启用集过滤，写后推进指纹即可。
        // 每块 upsert+seen 同事务（见 TvLibraryDb），异常上抛，
        // 调用方不得吞掉后仍按完整成功收尾删未见行。
        batch.chunked(250).forEachIndexed { idx, chunk ->
            db.upsertBatchWithSeen(
                chunk, sortBase + idx * 250, seenMountId
            )
        }
        db.putMeta("fingerprint", fp)
    }

    fun beginStreamingScan(context: Context, mountId: String): Long =
        TvLibraryDb.get(context).beginScanSeen(mountId)

    /** 单挂载流式收尾：完整成功删未见行，否则只清 seen 保旧行。 */
    fun finishStreamingMount(
        context: Context, mountId: String, success: Boolean
    ) {
        // 原子收尾：删未见+状态+scan_state 同事务。
        TvLibraryDb.get(context).finishScanAtomic(mountId, success)
    }

    /** 流式扫描终态元数据：不整表 save，只推进指纹/完整性。 */
    fun markScanMeta(
        context: Context, mounts: List<TvMount>, complete: Boolean
    ) {
        val db = TvLibraryDb.get(context)
        db.putMeta("fingerprint", fingerprint(mounts))
        val now = System.currentTimeMillis()
        val edit = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().remove(KEY)
            .putString(KEY_FP, fingerprint(mounts))
            .putBoolean(KEY_COMPLETE, complete)
            .putLong(KEY_SAVED_AT, now)
        if (complete) edit.putLong(KEY_LAST_COMPLETE, now)
        edit.apply()
    }

    /** 上次扫描落盘/收尾时刻（自动重扫冷却判定，指纹不符为 0）。 */
    fun lastSavedAtMs(context: Context, mounts: List<TvMount>): Long {
        val sp = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (sp.getString(KEY_FP, "") != fingerprint(mounts)) return 0L
        return sp.getLong(KEY_SAVED_AT, 0L)
    }

    /** DB 原始行数（启用挂载），供大库跳过全量预载判定。 */
    fun dbCount(context: Context, mounts: List<TvMount>): Int =
        TvLibraryDb.get(context).countByMounts(
            mounts.filter { it.enabled }.map { it.id }
        )
}

/**
 * 媒体库拉取状态（结构化结果）：[SUCCESS] 完整成功（含真空库）、
 * [PARTIAL] 有结果但不完整（分页中断/剧集失败/撞安全上限）、
 * [FAILED] 无结果且失败。调用方据此决定是否保留旧墙面：
 * FAILED 不得拿旧缓存冒充本次扫描成功，SUCCESS 空结果应清墙。
 */
enum class TvLibraryFetchStatus { SUCCESS, PARTIAL, FAILED }

data class TvLibraryFetchResult(
    val items: List<TvMediaItem>,
    val status: TvLibraryFetchStatus,
    /** 分类文案（不含地址/账号）；SUCCESS 时为 null。 */
    val message: String? = null,
    /** 401 自动重登后更新的挂载（含新令牌），调用方须落盘；未重登为 null。 */
    val updatedMount: TvMount? = null
)

/**
 * 媒体服务器客户端：Emby / Jellyfin 真登录分页拉取；
 * 极空间影视、绿联云影视中心、飞牛影视（8005）均走 Emby 兼容协议
 * （apiRoot 追加 /emby 前缀），飞牛原生 /v/api/v1|v2 接口仅作
 * 兼容失败后的未验证兜底尝试，绝不作为主路、绝不假装成功。
 * 令牌只加密存本机；verifyCert=false 时真跳过证书校验（用户显式开关）。
 */
object TvMediaServerClient {

    /** 应用上下文（DeviceId 持久化用）；UI 批启动时 bindContext 或传参。 */
    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedInstallUuid: String? = null

    /** 进程内兜底 UUID（未绑定 Context 时）：每进程随机，绝不写死固定值。 */
    private val processUuid: String = UUID.randomUUID().toString()

    /** 绑定应用上下文以持久化每安装 UUID；可重复调用，只保留 applicationContext。 */
    fun bindContext(context: Context) {
        appContext = context.applicationContext
    }

    private fun installUuid(): String {
        cachedInstallUuid?.let { return it }
        val ctx = appContext ?: return processUuid
        val sp = ctx.getSharedPreferences("bulusky_tv_device", Context.MODE_PRIVATE)
        val existing = sp.getString("install_uuid", null)
        val uuid = if (!existing.isNullOrBlank()) {
            existing
        } else {
            UUID.randomUUID().toString().also {
                sp.edit().putString("install_uuid", it).apply()
            }
        }
        cachedInstallUuid = uuid
        return uuid
    }

    /**
     * DeviceId：每安装持久化 UUID 与用户名哈希组合（同设备不同账号
     * 在服务端是不同会话，同一账号重装/重启不漂移），不再写死 bulusky-tv。
     */
    private fun deviceId(mount: TvMount): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(
                (installUuid() + "|" + mount.username.trim().lowercase())
                    .toByteArray(Charsets.UTF_8)
            ).joinToString("") { "%02x".format(it) }.take(32)

    /** 诊断引擎复用（同模块 internal）：服务器基础地址。 */
    internal fun base(mount: TvMount): String {
        var addr = mount.serverUrl.trim().trimEnd('/')
        if (addr.isNotEmpty() && !addr.startsWith("http://", true) &&
            !addr.startsWith("https://", true)
        ) {
            addr = "${mount.type.defaultScheme}://$addr"
        }
        return addr
    }

    /**
     * Emby 兼容根：EMBY/FEINIU/UGREEN/ZSPACE 未以 /emby 结尾则追加
     * （已带不重复）；JELLYFIN 接口在根路径，不加。
     */
    internal fun apiRoot(mount: TvMount): String {
        val root = base(mount)
        val needsEmbyPrefix = mount.type in setOf(
            TvMountType.EMBY, TvMountType.FEINIU,
            TvMountType.UGREEN, TvMountType.ZSPACE
        )
        return if (needsEmbyPrefix && root.isNotEmpty() &&
            !root.endsWith("/emby", true)
        ) {
            "$root/emby"
        } else {
            root
        }
    }

    private fun headerQuoted(value: String): String =
        value.replace("\"", "").replace("\r", "").replace("\n", "")

    /**
     * 鉴权头按类型分叉（登录/扫描/播放/海报共用同一 builder）：
     * - Jellyfin：只发 Authorization: MediaBrowser Client/Device/
     *   DeviceId/Version[/Token]，不发 X-Emby-Authorization；
     * - Emby 与兼容 NAS：Authorization: Emby [UserId/]Client/Device/
     *   DeviceId/Version，令牌另走 X-Emby-Token 头。
     */
    internal fun authHeader(
        mount: TvMount,
        token: String = mount.token
    ): Map<String, String> {
        val device = deviceId(mount)
        return if (mount.type == TvMountType.JELLYFIN) {
            val value = buildString {
                append("MediaBrowser Client=\"Bulusky\", Device=\"Android TV\"")
                append(", DeviceId=\"").append(device).append('"')
                append(", Version=\"1.0\"")
                if (token.isNotBlank()) {
                    append(", Token=\"").append(headerQuoted(token)).append('"')
                }
            }
            mapOf("Authorization" to value)
        } else {
            val value = buildString {
                append("Emby ")
                if (mount.userId.isNotBlank()) {
                    append("UserId=\"").append(headerQuoted(mount.userId))
                        .append("\", ")
                }
                append("Client=\"Bulusky\", Device=\"Android TV\"")
                append(", DeviceId=\"").append(device).append('"')
                append(", Version=\"1.0\"")
            }
            if (token.isNotBlank()) {
                mapOf("Authorization" to value, "X-Emby-Token" to token)
            } else {
                mapOf("Authorization" to value)
            }
        }
    }

    /** 播放/海报头与 API 头同一 builder，令牌口径一致。 */
    private fun playHeaders(mount: TvMount): Map<String, String> =
        authHeader(mount, mount.token)

    private class ResponseTooLargeException :
        java.io.IOException("response too large")

    private data class HttpResult(
        val code: Int,
        val body: String,
        val headers: Map<String, String> = emptyMap()
    )

    /** Retry-After 秒数（封顶 5 秒）；无头/不可解析默认 1 秒。 */
    private fun retryAfterMs(headers: Map<String, String>): Long {
        val seconds = headers["retry-after"]?.trim()?.toLongOrNull()
        return if (seconds != null && seconds > 0) {
            minOf(seconds, 5L) * 1000L
        } else {
            1000L
        }
    }

    /** HTTP 状态分类文案：区分 400/401/404/429/5xx，不含地址/账号。 */
    private fun classifyHttp(
        code: Int,
        action: String,
        authText: String = "账号或密码不正确或登录已失效（认证失败）",
        notFoundText: String = "路径不存在，请确认已开启媒体库服务"
    ): String = when {
        code == 400 -> "$action 被服务器拒绝（HTTP 400），请检查地址路径与填写内容"
        code == 401 -> "$authText（HTTP 401）"
        code == 403 -> "$action 被拒绝（HTTP 403）：可能是协议/端口错配、反向代理或权限限制，不等同登录失效"
        code == 404 -> "$notFoundText（HTTP 404）"
        code == 429 -> "$action 请求过于频繁（HTTP 429），请稍后重试"
        code in 500..599 -> "服务器内部错误（HTTP $code），请稍后重试"
        else -> "$action 失败，服务器响应异常（HTTP $code），请检查地址与端口"
    }

    /**
     * API 请求：手动重定向逐跳剥敏感头（跨 origin；http→https 同主机
     * 升级保留，https→http 降级/跨主机/跨端口剥离）、响应体限读
     * 32MB、verifyCert=false 真跳过证书校验（仅该挂载）。
     */
    private fun request(
        mount: TvMount,
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        jsonBody: JSONObject? = null
    ): HttpResult {
        var currentUrl = url
        var currentMethod = method
        var currentBody = jsonBody
        var redirects = 0
        while (true) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 15000
                requestMethod = currentMethod
                instanceFollowRedirects = false
                // 首跳全带；重定向跳跨 origin 剥凭据型头（Authorization/
                // X-Emby-Token/Cookie 等），非敏感头保留。
                val keepSensitive = redirects == 0 ||
                    PlaybackUrlSafety.isSameOrigin(url, currentUrl) ||
                    isHttpToHttpsUpgrade(url, currentUrl)
                headers.forEach { (k, v) ->
                    if (keepSensitive || !PlaybackUrlSafety.isSensitiveHeader(k)) {
                        setRequestProperty(k, v)
                    }
                }
                if (currentBody != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
                if (!mount.verifyCert && this is javax.net.ssl.HttpsURLConnection) {
                    val trustAll = arrayOf<javax.net.ssl.TrustManager>(
                        object : javax.net.ssl.X509TrustManager {
                            override fun checkClientTrusted(
                                chain: Array<out java.security.cert.X509Certificate>?,
                                authType: String?
                            ) = Unit

                            override fun checkServerTrusted(
                                chain: Array<out java.security.cert.X509Certificate>?,
                                authType: String?
                            ) = Unit

                            override fun getAcceptedIssuers() =
                                emptyArray<java.security.cert.X509Certificate>()
                        }
                    )
                    val ctx = javax.net.ssl.SSLContext.getInstance("TLS")
                    ctx.init(null, trustAll, java.security.SecureRandom())
                    sslSocketFactory = ctx.socketFactory
                    hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                }
            }
            try {
                if (currentBody != null) {
                    conn.outputStream.use {
                        it.write(currentBody.toString().toByteArray(Charsets.UTF_8))
                    }
                }
                val code = conn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (location.isNotEmpty() && redirects < MAX_REDIRECTS) {
                        val next = resolveLocation(currentUrl, location)
                        if (!PlaybackUrlSafety.isHttpUrl(next)) {
                            throw java.io.IOException("redirect to non-http blocked")
                        }
                        if (code == 303 ||
                            ((code == 301 || code == 302) && currentMethod == "POST")
                        ) {
                            currentMethod = "GET"
                            currentBody = null
                        }
                        currentUrl = next
                        redirects++
                        continue
                    }
                }
                val stream = if (code in 200..299) {
                    conn.inputStream
                } else {
                    conn.errorStream
                }
                val body = readLimited(stream)
                val responseHeaders = mutableMapOf<String, String>()
                conn.headerFields.forEach { (name, values) ->
                    if (name != null && values.isNotEmpty()) {
                        responseHeaders[name.lowercase()] = values.first()
                    }
                }
                return HttpResult(code, body, responseHeaders)
            } finally {
                conn.disconnect()
            }
        }
    }

    /** 响应体限读 32MB：超限抛 ResponseTooLargeException，不整表读入内存。 */
    private fun readLimited(stream: java.io.InputStream?): String {
        if (stream == null) return ""
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        stream.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > MAX_RESPONSE_BYTES) {
                    throw ResponseTooLargeException()
                }
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /** http→https 同主机升级（NAS 强制 HTTPS 跳转）：凭据可保留。 */
    private fun isHttpToHttpsUpgrade(from: String, to: String): Boolean {
        val a = runCatching { URI(from) }.getOrNull() ?: return false
        val b = runCatching { URI(to) }.getOrNull() ?: return false
        return a.scheme.equals("http", true) &&
            b.scheme.equals("https", true) &&
            !a.host.isNullOrBlank() &&
            a.host.equals(b.host, true)
    }

    /** 重定向 Location 解析：中文/空格未编码字符先百分号编码再 resolve。 */
    private fun resolveLocation(currentUrl: String, location: String): String {
        val encoded = buildString(location.length) {
            for (ch in location.substringBefore('#')) {
                if (ch.code > 0x7F || ch == ' ') {
                    for (b in ch.toString().toByteArray(Charsets.UTF_8)) {
                        append('%').append("%02X".format(b.toInt() and 0xFF))
                    }
                } else {
                    append(ch)
                }
            }
        }
        return URI(currentUrl).resolve(encoded).toASCIIString()
    }

    /** 服务端返回名（System/Info/Public 的 ServerName），取不到返回空，绝不用地址冒充。 */
    private fun fetchServerName(mount: TvMount, root: String): String = runCatching {
        val (code, body) = request(mount, "$root/System/Info/Public")
        if (code in 200..299) JSONObject(body).optString("ServerName").trim() else ""
    }.getOrDefault("")

    /**
     * 登录并返回更新后的挂载（含令牌/用户标识/服务端名），失败返回分类原因。
     * 飞牛默认走 8005 Emby 兼容路；兼容失败才试原生接口（未验证兜底），
     * 两路都失败时文案分开说明 404 路径/401 认证/签名被拒。
     * [context] 供 DeviceId 持久化（或先 [bindContext]）；不传也能登录，
     * 但 DeviceId 退化为进程内随机值。
     */
    suspend fun login(
        mount: TvMount,
        context: Context? = null
    ): Pair<TvMount?, String> = withContext(Dispatchers.IO) {
        if (context != null) bindContext(context)
        val root = base(mount)
        if (root.isBlank()) return@withContext null to "请输入服务器地址"
        if (mount.type == TvMountType.FEINIU) {
            val compat = loginEmbyCompat(mount)
            if (compat.first != null) return@withContext compat
            val native = loginFeiniuNative(mount, root)
            if (native.first != null) return@withContext native
            return@withContext null to
                "飞牛 Emby 兼容接口：${compat.second}；原生接口（未验证）：${native.second}"
        }
        val first = loginEmbyCompat(mount)
        if (first.first != null) return@withContext first
        // 协议/端口自检：保存配置为准（https 已确认时不擅改），失败先用
        // 公开信息接口探测常见组合，识别为媒体服务才用凭据登录；
        // 403 不再直接误报登录失效。成功则回写纠正后的地址。
        probeAlternateEndpoints(mount)?.let { return@withContext it }
        first
    }

    private fun probeAlternateEndpoints(mount: TvMount): Pair<TvMount?, String>? {
        if (mount.type !in setOf(TvMountType.EMBY, TvMountType.JELLYFIN)) return null
        val uri = runCatching { URI(base(mount)) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        val path = uri.path.orEmpty().trimEnd('/')
        val combos = listOf(
            "https" to 8920, "https" to -1, "http" to 8096, "https" to 8096
        )
        for ((scheme, port) in combos) {
            val hostPart = if (host.contains(':')) "[$host]" else host
            val candidateUrl = buildString {
                append(scheme).append("://").append(hostPart)
                if (port > 0) append(':').append(port)
                append(path)
            }
            if (candidateUrl == base(mount)) continue
            val cand = mount.copy(serverUrl = candidateUrl, token = "", userId = "")
            val root = apiRoot(cand)
            val identified = runCatching {
                val (code, body) = request(cand, "$root/System/Info/Public")
                code in 200..299 && JSONObject(body).let {
                    it.has("ServerName") || it.has("Version") || it.has("ProductName")
                }
            }.getOrDefault(false)
            if (!identified) continue
            val logged = loginEmbyCompat(cand)
            if (logged.first != null) {
                return logged.first to
                    "登录成功（已自动纠正协议/端口组合，请保存后确认）"
            }
            return null to "已识别媒体服务但认证失败，请检查账号密码（认证失败）"
        }
        return null
    }

    private fun loginEmbyCompat(mount: TvMount): Pair<TvMount?, String> {
        val root = apiRoot(mount)
        return try {
            val (code, body) = request(
                mount, "$root/Users/AuthenticateByName", "POST",
                authHeader(mount, token = ""),
                JSONObject().put("Username", mount.username).put("Pw", mount.password)
            )
            when {
                code in 200..299 -> {
                    val obj = JSONObject(body)
                    val token = obj.optString("AccessToken")
                    val userId = obj.optJSONObject("User")?.optString("Id").orEmpty()
                    if (token.isBlank() || userId.isBlank()) {
                        null to "登录响应异常，请检查服务器"
                    } else {
                        val serverName = if (mount.name.isBlank()) {
                            fetchServerName(mount, root)
                        } else {
                            ""
                        }
                        mount.copy(
                            serverUrl = base(mount), token = token, userId = userId,
                            name = mount.name.ifBlank { serverName }
                        ) to "登录成功"
                    }
                }
                else -> null to classifyHttp(
                    code, "登录",
                    authText = "账号或密码不正确（认证失败）",
                    notFoundText = "路径不存在，请确认已开启媒体库服务" +
                        "（Emby 兼容接口未开启或地址路径不对）"
                )
            }
        } catch (e: ResponseTooLargeException) {
            null to "服务器返回数据过大，已中止"
        } catch (e: Exception) {
            null to tvClassifyError(e)
        }
    }

    /**
     * 飞牛影视原生登录（未验证兜底）：/v/api/v1/user/password-login
     * 与 v2 /v/api/v2/user/loginByPassword，密码 SHA-256；签名 authx
     * 需前端常量，本实现不内嵌未知常量，无签名请求被拒时如实报
     * 签名被拒分类，未真机验证。仅兼容路失败后才尝试。
     */
    private fun loginFeiniuNative(mount: TvMount, root: String): Pair<TvMount?, String> {
        val sha256 = java.security.MessageDigest.getInstance("SHA-256")
            .digest(mount.password.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val attempts = listOf(
            "$root/v/api/v1/user/password-login" to JSONObject()
                .put("username", mount.username).put("password", mount.password)
                .put("deviceId", deviceId(mount)),
            "$root/v/api/v2/user/loginByPassword" to JSONObject()
                .put("username", mount.username).put("password", sha256)
                .put("deviceId", deviceId(mount))
        )
        var lastMsg = "飞牛影视原生登录失败，请检查账号密码"
        for ((url, body) in attempts) {
            try {
                val (code, resp) = request(mount, url, "POST", jsonBody = body)
                if (code in 200..299) {
                    val obj = runCatching { JSONObject(resp) }.getOrNull()
                    val data = obj?.optJSONObject("data") ?: obj
                    val token = listOf("token", "accessToken", "userToken", "AccessToken")
                        .firstNotNullOfOrNull { k ->
                            data?.optString(k)?.takeIf { it.isNotBlank() }
                        }.orEmpty()
                    val userId = listOf("userId", "id", "guid", "Id")
                        .firstNotNullOfOrNull { k ->
                            data?.optString(k)?.takeIf { it.isNotBlank() }
                        }.orEmpty()
                    if (token.isNotBlank()) {
                        return mount.copy(
                            serverUrl = root, token = token,
                            userId = userId.ifBlank { mount.username }
                        ) to "登录成功"
                    }
                    lastMsg = "原生登录响应异常，请检查服务器"
                } else {
                    lastMsg = classifyHttp(
                        code, "原生登录",
                        authText = "原生接口认证被拒（可能需要签名 authx，未验证）",
                        notFoundText = "原生接口路径不存在，请确认飞牛影视服务已开启"
                    )
                }
            } catch (e: ResponseTooLargeException) {
                lastMsg = "服务器返回数据过大，已中止"
            } catch (e: Exception) {
                lastMsg = tvClassifyError(e)
            }
        }
        return null to lastMsg
    }

    suspend fun fetchLibrary(
        mount: TvMount,
        context: Context? = null
    ): Pair<List<TvMediaItem>, String?> {
        val result = fetchLibraryStructured(mount, context)
        return result.items to result.message
    }

    /**
     * 分页增量拉取（旧 Pair 接口保留）：每页完成即回调已累积结果。
     * 401 自动重登一次重试，新令牌经 [onMountUpdated] 回调（调用方
     * 须落盘）并同时出现在结构化结果里；不传回调也能编译运行，
     * 但新令牌不落盘时下次扫描还会再重登。结构化状态见
     * [fetchLibraryStructured]，新调用方应改用它区分成功/部分/失败。
     */
    suspend fun fetchLibraryIncremental(
        mount: TvMount,
        onMountUpdated: (TvMount) -> Unit = {},
        context: Context? = null,
        onBatch: (List<TvMediaItem>) -> Unit
    ): Pair<List<TvMediaItem>, String?> {
        val result = fetchLibraryStructured(mount, context, onMountUpdated, onBatch)
        return result.items to result.message
    }

    /**
     * 结构化拉取：飞牛先走 Emby 兼容路，兼容整轮失败（FAILED）才试
     * 原生兜底；兼容部分成功（PARTIAL）不叠加原生结果防重复。
     * 空库是 SUCCESS 空结果，不报错、不拿旧缓存冒充。
     */
    suspend fun fetchLibraryStructured(
        mount: TvMount,
        context: Context? = null,
        onMountUpdated: (TvMount) -> Unit = {},
        onBatch: (List<TvMediaItem>) -> Unit = {}
    ): TvLibraryFetchResult = withContext(Dispatchers.IO) {
        if (context != null) bindContext(context)
        if (mount.type == TvMountType.FEINIU) {
            val compat = fetchEmbyCompat(mount, onMountUpdated, onBatch)
            if (compat.status != TvLibraryFetchStatus.FAILED) {
                return@withContext compat
            }
            val native = fetchFeiniuNative(mount, onMountUpdated, onBatch)
            if (native.status != TvLibraryFetchStatus.FAILED) {
                return@withContext native
            }
            return@withContext TvLibraryFetchResult(
                emptyList(),
                TvLibraryFetchStatus.FAILED,
                "飞牛 Emby 兼容接口：${compat.message}；" +
                    "原生接口（未验证）：${native.message}",
                native.updatedMount ?: compat.updatedMount
            )
        }
        fetchEmbyCompat(mount, onMountUpdated, onBatch)
    }

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** 扫描 URL 按类型分叉：Jellyfin camelCase /Items，Emby /Users/{id}/Items。 */
    private fun libraryPageUrl(
        mount: TvMount,
        root: String,
        startIndex: Int
    ): String = itemsPageUrl(mount, root, startIndex, EMBY_PAGE_SIZE)

    /** 同上但可指定页大小（诊断引擎小样本枚举复用，internal）。 */
    internal fun itemsPageUrl(
        mount: TvMount,
        root: String,
        startIndex: Int,
        limit: Int
    ): String = if (mount.type == TvMountType.JELLYFIN) {
        "$root/Items?userId=${encodeQuery(mount.userId)}" +
            "&recursive=true&includeItemTypes=Movie,Series" +
            "&fields=Overview,Genres,DateCreated,People,MediaSources," +
            "ProductionLocations,ChildCount" +
            "&enableImages=true&enableImageTypes=Primary,Backdrop" +
            "&startIndex=$startIndex&limit=$limit"
    } else {
        "$root/Users/${encodeQuery(mount.userId)}/Items" +
            "?Recursive=true&IncludeItemTypes=Movie,Series" +
            "&Fields=Overview,ProductionYear,CommunityRating,Genres,DateCreated," +
            "PremiereDate,People,RunTimeTicks,MediaSources,ProductionLocations,ChildCount" +
            "&EnableTotalRecordCount=true&SortBy=SortName" +
            "&StartIndex=$startIndex&Limit=$limit"
    }

    private suspend fun fetchEmbyCompat(
        mount: TvMount,
        onMountUpdated: (TvMount) -> Unit,
        onBatch: (List<TvMediaItem>) -> Unit
    ): TvLibraryFetchResult {
        var activeMount = mount
        var updatedMount: TvMount? = null
        var root = apiRoot(activeMount)
        if (root.isBlank()) {
            return TvLibraryFetchResult(
                emptyList(), TvLibraryFetchStatus.FAILED, "请输入服务器地址"
            )
        }
        // 无令牌但有账号密码时先真登录一次（登录失败分类直报，不假装空库）。
        if (activeMount.token.isBlank() || activeMount.userId.isBlank()) {
            if (activeMount.username.isBlank()) {
                return TvLibraryFetchResult(
                    emptyList(), TvLibraryFetchStatus.FAILED, "尚未登录媒体服务器"
                )
            }
            val (loggedIn, loginMsg) = loginEmbyCompat(activeMount)
            if (loggedIn == null) {
                return TvLibraryFetchResult(
                    emptyList(), TvLibraryFetchStatus.FAILED, loginMsg
                )
            }
            activeMount = loggedIn
            updatedMount = loggedIn
            onMountUpdated(loggedIn)
            root = apiRoot(activeMount)
        }
        val result = mutableListOf<TvMediaItem>()
        val notes = mutableListOf<String>()
        var episodeFailures = 0
        return try {
            val seenIds = HashSet<String>()
            var startIndex = 0
            var totalRecordCount = -1
            var incomplete = false
            var reloginAttempted = false
            var rateLimitRetried = false
            while (result.size < SAFETY_MAX_ITEMS) {
                currentCoroutineContext().ensureActive()
                val response = request(
                    activeMount,
                    libraryPageUrl(activeMount, root, startIndex),
                    headers = authHeader(activeMount)
                )
                val code = response.code
                // 429 退避重试一次（Retry-After 封顶 5 秒）。
                if (code == 429 && !rateLimitRetried) {
                    rateLimitRetried = true
                    delay(retryAfterMs(response.headers))
                    continue
                }
                // 401 自动重登一次重试本页，新令牌经回调回写落盘。
                if (code == 401 && !reloginAttempted) {
                    reloginAttempted = true
                    val (loggedIn, loginMsg) = loginEmbyCompat(activeMount)
                    if (loggedIn != null && loggedIn.token.isNotBlank()) {
                        activeMount = loggedIn
                        updatedMount = loggedIn
                        onMountUpdated(loggedIn)
                        root = apiRoot(activeMount)
                        continue
                    }
                    val message = "登录已失效，自动重新登录失败：$loginMsg"
                    return if (result.isEmpty()) {
                        TvLibraryFetchResult(
                            emptyList(), TvLibraryFetchStatus.FAILED,
                            message, updatedMount
                        )
                    } else {
                        TvLibraryFetchResult(
                            result.toList(), TvLibraryFetchStatus.PARTIAL,
                            "影视库读取不完整（已加载 ${result.size} 条）：$message",
                            updatedMount
                        )
                    }
                }
                if (code !in 200..299) {
                    val message = classifyHttp(
                        code, "读取影视库",
                        authText = "登录已失效，请重新登录（认证失败）",
                        notFoundText = "路径不存在，请确认媒体库服务已开启"
                    )
                    return if (result.isEmpty()) {
                        TvLibraryFetchResult(
                            emptyList(), TvLibraryFetchStatus.FAILED,
                            message, updatedMount
                        )
                    } else {
                        TvLibraryFetchResult(
                            result.toList(), TvLibraryFetchStatus.PARTIAL,
                            "影视库读取不完整（已加载 ${result.size} 条）：$message",
                            updatedMount
                        )
                    }
                }
                val page = JSONObject(response.body)
                totalRecordCount = page.optInt("TotalRecordCount", -1)
                val items = page.optJSONArray("Items")
                if (items == null) {
                    val message = "服务器返回内容无法解析（缺少 Items）"
                    return if (result.isEmpty()) {
                        TvLibraryFetchResult(
                            emptyList(), TvLibraryFetchStatus.FAILED,
                            message, updatedMount
                        )
                    } else {
                        TvLibraryFetchResult(
                            result.toList(), TvLibraryFetchStatus.PARTIAL,
                            "影视库读取不完整（已加载 ${result.size} 条）：$message",
                            updatedMount
                        )
                    }
                }
                // 空页终止：真空库/拉完都是成功，不报错。
                if (items.length() == 0) break
                // 剧集集数并行预取（限并发 6）：失败计数回报，不静默吞。
                val seriesIds = (0 until items.length())
                    .mapNotNull { items.optJSONObject(it) }
                    .filter {
                        it.optString("Type").equals("Series", true) &&
                            it.optString("Id").isNotBlank()
                    }
                    .map { it.optString("Id") }
                val episodesBySeries: Map<String, List<Pair<String, String>>> =
                    coroutineScope {
                        val sem = Semaphore(6)
                        seriesIds.map { sid ->
                            async(Dispatchers.IO) {
                                sem.withPermit {
                                    sid to fetchEpisodes(activeMount, root, sid)
                                }
                            }
                        }.awaitAll()
                    }.associate { (sid, episodeResult) ->
                        if (episodeResult.failed) episodeFailures++
                        sid to episodeResult.episodes
                    }
                var newIdsThisPage = 0
                val headers = playHeaders(activeMount)
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val id = item.optString("Id")
                    val name = item.optString("Name", "未命名")
                    val type = item.optString("Type")
                    if (id.isBlank() || !seenIds.add(id)) continue
                    newIdsThisPage++
                    val year = item.optInt("ProductionYear", 0).takeIf { it > 0 }
                        ?.toString().orEmpty()
                    val rating = item.optDouble("CommunityRating", 0.0)
                        .takeIf { it > 0 }
                        ?.let { String.format(java.util.Locale.US, "%.1f", it) }
                        .orEmpty()
                    val genres = item.optJSONArray("Genres")
                    val genre = (0 until (genres?.length() ?: 0))
                        .joinToString(" / ") { genres!!.optString(it) }
                    val isSeries = type.equals("Series", true)
                    val episodes = if (isSeries) {
                        episodesBySeries[id].orEmpty()
                    } else {
                        emptyList()
                    }
                    val people = item.optJSONArray("People")
                    val cast = (0 until minOf(people?.length() ?: 0, 8))
                        .mapNotNull { people!!.optJSONObject(it)?.optString("Name") }
                        .filter { it.isNotBlank() }.joinToString("、")
                    val source = item.optJSONArray("MediaSources")?.optJSONObject(0)
                    val streams = source?.optJSONArray("MediaStreams")
                    var quality = ""
                    for (j in 0 until (streams?.length() ?: 0)) {
                        val stream = streams!!.optJSONObject(j) ?: continue
                        if (stream.optString("Type").equals("Video", true)) {
                            val h = stream.optInt("Height", 0)
                            quality = when {
                                h >= 2000 -> "4K"; h >= 1000 -> "1080P"
                                h >= 700 -> "720P"; h > 0 -> "${h}P"; else -> ""
                            }
                            break
                        }
                    }
                    // 海报仅真实 ImageTags.Primary/PrimaryImageTag 存在才拼，
                    // 无图置空触发刮削兜底，绝不拼必 404 的假海报地址。
                    val primaryTag = item.optJSONObject("ImageTags")
                        ?.optString("Primary")?.takeIf { it.isNotBlank() }
                        ?: item.optString("PrimaryImageTag")
                            .takeIf { it.isNotBlank() }
                    result.add(
                        TvMediaItem(
                            id = "mount:${activeMount.id}:$id",
                            title = name,
                            // 分类只用服务端真实 Type，不猜动漫/综艺等。
                            category = when {
                                isSeries -> "电视剧"
                                type.equals("Movie", true) -> "电影"
                                else -> ""
                            },
                            genre = genre,
                            region = item.optJSONArray("ProductionLocations")
                                ?.optString(0).orEmpty(),
                            year = year,
                            rating = rating,
                            subText = when {
                                isSeries && episodes.isNotEmpty() ->
                                    "共 ${episodes.size} 集 · ${activeMount.displayName()}"
                                else -> listOf(year, activeMount.displayName())
                                    .filter { it.isNotBlank() }.joinToString(" · ")
                            },
                            posterUrl = if (primaryTag != null) {
                                "$root/Items/$id/Images/Primary" +
                                    "?tag=${encodeQuery(primaryTag)}" +
                                    "&maxWidth=420&quality=90"
                            } else {
                                ""
                            },
                            playUrl = if (isSeries) {
                                episodes.firstOrNull()?.second.orEmpty()
                            } else {
                                "$root/Videos/$id/stream?static=true"
                            },
                            updatedAt = parseServerDate(item.optString("DateCreated"))
                                ?: parseServerDate(item.optString("PremiereDate")) ?: 0L,
                            headers = headers,
                            episodes = episodes,
                            overview = item.optString("Overview").trim(),
                            cast = cast,
                            durationMs = item.optLong("RunTimeTicks", 0L) / 10_000L,
                            premiereDate = item.optString("PremiereDate").take(10),
                            quality = quality,
                            fileSizeBytes = source?.optLong("Size", 0L) ?: 0L,
                            sourceName = activeMount.displayName(),
                            sourceType = activeMount.type.label,
                            seasonCount = if (isSeries) {
                                item.optInt("ChildCount", 0)
                            } else {
                                0
                            }
                        )
                    )
                }
                onBatch(result.toList())
                startIndex += items.length()
                // 分页终止只认：空页（上方）、无新 id（无进展守卫）、
                // startIndex 达到 TotalRecordCount。不以短页终止
                // （服务端可能合法返回短页，后面还有数据）。
                if (newIdsThisPage == 0) {
                    incomplete = true
                    notes.add("服务器分页无进展，已停止继续拉取")
                    break
                }
                if (totalRecordCount >= 0 && startIndex >= totalRecordCount) break
            }
            if (result.size >= SAFETY_MAX_ITEMS) incomplete = true
            if (episodeFailures > 0) {
                incomplete = true
                notes.add("$episodeFailures 部剧集的集列表读取失败")
            }
            when {
                result.isEmpty() && !incomplete -> TvLibraryFetchResult(
                    emptyList(), TvLibraryFetchStatus.SUCCESS, null, updatedMount
                )
                incomplete -> TvLibraryFetchResult(
                    result.toList(),
                    if (result.isEmpty()) {
                        TvLibraryFetchStatus.FAILED
                    } else {
                        TvLibraryFetchStatus.PARTIAL
                    },
                    "影视库读取不完整（已加载 ${result.size} 条）" +
                        notes.joinToString("；", prefix = if (notes.isEmpty()) "" else "："),
                    updatedMount
                )
                else -> TvLibraryFetchResult(
                    result.toList(), TvLibraryFetchStatus.SUCCESS,
                    null, updatedMount
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ResponseTooLargeException) {
            if (result.isNotEmpty()) {
                TvLibraryFetchResult(
                    result.toList(), TvLibraryFetchStatus.PARTIAL,
                    "影视库读取不完整（已加载 ${result.size} 条）：服务器返回数据过大，已中止",
                    updatedMount
                )
            } else {
                TvLibraryFetchResult(
                    emptyList(), TvLibraryFetchStatus.FAILED,
                    "服务器返回数据过大，已中止", updatedMount
                )
            }
        } catch (e: Exception) {
            // 分页中途异常保留已累积结果，不清墙；明示不完整。
            if (result.isNotEmpty()) {
                TvLibraryFetchResult(
                    result.toList(), TvLibraryFetchStatus.PARTIAL,
                    "影视库读取不完整（已加载 ${result.size} 条）：${tvClassifyError(e)}",
                    updatedMount
                )
            } else {
                TvLibraryFetchResult(
                    emptyList(), TvLibraryFetchStatus.FAILED,
                    tvClassifyError(e), updatedMount
                )
            }
        }
    }

    /**
     * 飞牛影视原生列表（未验证兜底）：/v/api/v1/item/list 分页 +
     * Bearer token，字段容错解析，播放地址按猜测的
     * /v/api/v1/item/{guid}/play 构造。仅兼容路整轮失败后尝试，
     * 主路播放地址是兼容路 $apiRoot/Videos/{id}/stream?static=true。
     */
    private suspend fun fetchFeiniuNative(
        mount: TvMount,
        onMountUpdated: (TvMount) -> Unit,
        onBatch: (List<TvMediaItem>) -> Unit,
        reloginAttempted: Boolean = false
    ): TvLibraryFetchResult {
        val root = base(mount)
        if (mount.token.isBlank()) {
            return TvLibraryFetchResult(
                emptyList(), TvLibraryFetchStatus.FAILED, "尚未登录媒体服务器"
            )
        }
        val result = mutableListOf<TvMediaItem>()
        return try {
            val headers = mapOf("Authorization" to "Bearer ${mount.token}")
            val seenIds = HashSet<String>()
            var pageNum = 1
            var rateLimitRetried = false
            var incomplete = false
            while (result.size < SAFETY_MAX_ITEMS) {
                currentCoroutineContext().ensureActive()
                val body = JSONObject().put("page", pageNum).put("pageSize", PAGE_SIZE)
                    .put("type", "all")
                val response = request(
                    mount, "$root/v/api/v1/item/list", "POST", headers, body
                )
                val code = response.code
                if (code == 429 && !rateLimitRetried) {
                    rateLimitRetried = true
                    delay(retryAfterMs(response.headers))
                    continue
                }
                // 原生令牌失效：原生重登一次重试整轮，新令牌回调回写。
                if (code == 401 && !reloginAttempted && result.isEmpty()) {
                    val (loggedIn, loginMsg) = loginFeiniuNative(mount, root)
                    if (loggedIn != null && loggedIn.token.isNotBlank() &&
                        loggedIn.token != mount.token
                    ) {
                        onMountUpdated(loggedIn)
                        val retried = fetchFeiniuNative(
                            loggedIn, onMountUpdated, onBatch,
                            reloginAttempted = true
                        )
                        return retried.copy(
                            updatedMount = retried.updatedMount ?: loggedIn
                        )
                    }
                    return TvLibraryFetchResult(
                        emptyList(), TvLibraryFetchStatus.FAILED,
                        "登录已失效，自动重新登录失败：$loginMsg"
                    )
                }
                if (code !in 200..299) {
                    val message = classifyHttp(
                        code, "读取影视库",
                        authText = "登录已失效，请重新登录（认证失败）",
                        notFoundText = "路径不存在，请确认飞牛影视服务已开启"
                    )
                    return if (result.isEmpty()) {
                        TvLibraryFetchResult(
                            emptyList(), TvLibraryFetchStatus.FAILED, message
                        )
                    } else {
                        TvLibraryFetchResult(
                            result.toList(), TvLibraryFetchStatus.PARTIAL,
                            "影视库读取不完整（已加载 ${result.size} 条）：$message"
                        )
                    }
                }
                val obj = JSONObject(response.body)
                val data = obj.optJSONObject("data") ?: obj
                val list = data.optJSONArray("list") ?: data.optJSONArray("items")
                    ?: obj.optJSONArray("list")
                if (list == null || list.length() == 0) break
                var newIdsThisPage = 0
                for (i in 0 until list.length()) {
                    val item = list.optJSONObject(i) ?: continue
                    val guid = listOf("guid", "id", "itemId")
                        .firstNotNullOfOrNull { k ->
                            item.optString(k).takeIf { it.isNotBlank() }
                        } ?: continue
                    if (!seenIds.add(guid)) continue
                    newIdsThisPage++
                    val title = listOf("title", "name", "Title")
                        .firstNotNullOfOrNull { k ->
                            item.optString(k).takeIf { it.isNotBlank() }
                        } ?: "未命名"
                    val poster = listOf("poster", "posterUrl", "cover", "image")
                        .firstNotNullOfOrNull { k ->
                            item.optString(k).takeIf { it.isNotBlank() }
                        }.orEmpty()
                    val year = item.optInt("year", 0).takeIf { it > 0 }?.toString()
                        ?: item.optString("releaseDate").take(4)
                            .takeIf { it.isNotEmpty() && it.all { c -> c.isDigit() } }
                            .orEmpty()
                    val rating = item.optDouble("rating", 0.0).takeIf { it > 0 }
                        ?.let { String.format(java.util.Locale.US, "%.1f", it) }
                        .orEmpty()
                    // 分类只认服务端显式 type，不按集数猜电视剧/电影。
                    val typeRaw = item.optString("type").lowercase()
                    val category = when {
                        typeRaw.contains("tv") || typeRaw.contains("series") ||
                            typeRaw.contains("show") -> "电视剧"
                        typeRaw.contains("movie") || typeRaw.contains("film") -> "电影"
                        else -> ""
                    }
                    result.add(
                        TvMediaItem(
                            id = "mount:${mount.id}:$guid",
                            title = title,
                            category = category,
                            genre = item.optString("genre"),
                            region = item.optString("region"),
                            year = year, rating = rating,
                            subText = listOf(year, mount.displayName())
                                .filter { it.isNotBlank() }.joinToString(" · "),
                            posterUrl = when {
                                poster.isBlank() -> ""
                                poster.startsWith("http") -> poster
                                else -> root + "/" + poster.trimStart('/')
                            },
                            playUrl = "$root/v/api/v1/item/$guid/play",
                            updatedAt = 0L,
                            headers = headers,
                            overview = item.optString("overview")
                                .ifBlank { item.optString("description") },
                            durationMs = item.optLong("duration", 0L) * 1000L,
                            sourceName = mount.displayName(),
                            sourceType = mount.type.label
                        )
                    )
                }
                onBatch(result.toList())
                if (newIdsThisPage == 0) {
                    incomplete = true
                    break
                }
                pageNum++
            }
            when {
                result.isEmpty() && !incomplete -> TvLibraryFetchResult(
                    emptyList(), TvLibraryFetchStatus.SUCCESS, null
                )
                incomplete || result.size >= SAFETY_MAX_ITEMS ->
                    TvLibraryFetchResult(
                        result.toList(),
                        if (result.isEmpty()) {
                            TvLibraryFetchStatus.FAILED
                        } else {
                            TvLibraryFetchStatus.PARTIAL
                        },
                        "影视库读取不完整（已加载 ${result.size} 条），请稍后重试"
                    )
                else -> TvLibraryFetchResult(
                    result.toList(), TvLibraryFetchStatus.SUCCESS, null
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ResponseTooLargeException) {
            if (result.isNotEmpty()) {
                TvLibraryFetchResult(
                    result.toList(), TvLibraryFetchStatus.PARTIAL,
                    "影视库读取不完整（已加载 ${result.size} 条）：服务器返回数据过大，已中止"
                )
            } else {
                TvLibraryFetchResult(
                    emptyList(), TvLibraryFetchStatus.FAILED,
                    "服务器返回数据过大，已中止"
                )
            }
        } catch (e: Exception) {
            if (result.isNotEmpty()) {
                TvLibraryFetchResult(
                    result.toList(), TvLibraryFetchStatus.PARTIAL,
                    "影视库读取不完整（已加载 ${result.size} 条）：${tvClassifyError(e)}"
                )
            } else {
                TvLibraryFetchResult(
                    emptyList(), TvLibraryFetchStatus.FAILED, tvClassifyError(e)
                )
            }
        }
    }

    /** 解析 Emby/Jellyfin ISO8601 时间（可带 7 位小数/时区），失败返回 null。 */
    private fun parseServerDate(raw: String?): Long? {
        var text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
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

    private const val PAGE_SIZE = 200
    private const val EMBY_PAGE_SIZE = 500
    private const val EPISODE_PAGE_SIZE = 200
    // 仅防服务端分页死循环的安全上限（几万部远在此之下），撞限明示不完整。
    private const val SAFETY_MAX_ITEMS = 500_000
    private const val MAX_RESPONSE_BYTES = 32 * 1024 * 1024
    private const val MAX_REDIRECTS = 5

    /** 集列表结果：[failed] 区分真失败与真空（无集），失败由调用方计数回报。 */
    private data class EpisodeResult(
        val episodes: List<Pair<String, String>>,
        val failed: Boolean
    )

    /**
     * 剧集分页拉取：StartIndex/Limit 分页、isMissing=false 过滤
     * （客户端再滤 IsMissing/虚拟条目）、终止只认空页/无新 id/
     * 达到 TotalRecordCount；失败返回 failed=true 不静默吞。
     * 扫描期预取保留（限并发 6，见调用方），按需拉取需 UI 批配合。
     */
    private fun fetchEpisodes(
        mount: TvMount,
        root: String,
        seriesId: String
    ): EpisodeResult {
        val episodes = mutableListOf<Pair<String, String>>()
        val seenIds = HashSet<String>()
        var startIndex = 0
        var totalRecordCount = -1
        var rateLimitRetried = false
        try {
            while (episodes.size < SAFETY_MAX_ITEMS) {
                val url = if (mount.type == TvMountType.JELLYFIN) {
                    "$root/Shows/$seriesId/Episodes" +
                        "?userId=${encodeQuery(mount.userId)}&isMissing=false" +
                        "&fields=Overview&startIndex=$startIndex" +
                        "&limit=$EPISODE_PAGE_SIZE"
                } else {
                    "$root/Shows/$seriesId/Episodes" +
                        "?UserId=${encodeQuery(mount.userId)}&IsMissing=false" +
                        "&Fields=Overview&StartIndex=$startIndex" +
                        "&Limit=$EPISODE_PAGE_SIZE"
                }
                val response = request(mount, url, headers = authHeader(mount))
                if (response.code == 429 && !rateLimitRetried) {
                    rateLimitRetried = true
                    Thread.sleep(retryAfterMs(response.headers))
                    continue
                }
                if (response.code !in 200..299) {
                    return EpisodeResult(episodes, failed = true)
                }
                val page = JSONObject(response.body)
                totalRecordCount = page.optInt("TotalRecordCount", -1)
                val items = page.optJSONArray("Items")
                    ?: return EpisodeResult(episodes, failed = true)
                if (items.length() == 0) break
                var newIdsThisPage = 0
                for (i in 0 until items.length()) {
                    val ep = items.optJSONObject(i) ?: continue
                    val epId = ep.optString("Id")
                    if (epId.isBlank() || !seenIds.add(epId)) continue
                    newIdsThisPage++
                    if (ep.optBoolean("IsMissing", false)) continue
                    if (ep.optString("LocationType")
                            .equals("Virtual", true)
                    ) {
                        continue
                    }
                    val season = ep.optInt("ParentIndexNumber", 0)
                    val index = ep.optInt("IndexNumber", 0)
                    val name = ep.optString("Name").ifBlank {
                        when {
                            season > 0 && index > 0 -> "第${season}季 第${index}集"
                            index > 0 -> "第${index}集"
                            else -> "第 ${episodes.size + 1} 集"
                        }
                    }
                    episodes.add(
                        name to "$root/Videos/$epId/stream?static=true"
                    )
                }
                startIndex += items.length()
                if (newIdsThisPage == 0) break
                if (totalRecordCount >= 0 && startIndex >= totalRecordCount) break
            }
            return EpisodeResult(episodes, failed = false)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return EpisodeResult(episodes, failed = true)
        } catch (_: Exception) {
            return EpisodeResult(episodes, failed = true)
        }
    }
}
