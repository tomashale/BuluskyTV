package com.bulusky.tv.tv

import android.content.Context
import android.util.Base64
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 在线刮削补海报（v17，2026-12-30 老板定版规格）。
 *
 * 顺序：本地 NFO/同目录海报优先（扫描器已填充，本引擎只补空字段，绝不覆盖
 * 用户已有数据）→ TMDB（主源）→ 免费免密钥源兜底（TVmaze 剧集、Kitsu 动漫，
 * 接口 2026-12-30 实测可达且返回海报字段；iTunes 影视目录实测基本下线不采用）。
 *
 * TMDB 密钥：用户自填优先（设置页填写，TvCrypto 加密存本机）；内置混淆槽位
 * [BuiltInTmdbKey] 当前为空——老板尚未申请密钥，密钥绝不进仓库明文、绝不经聊天。
 * 后续注入方式二选一：① GitHub Secrets 在 CI 构建时生成混淆分段注入
 * [BuiltInTmdbKey.parts]（源码仓库仍无明文）；② 老板在电视设置页自填。
 * 槽位为空且用户未填时自动走免费源，界面明示状态，不假装有内置密钥。
 *
 * 几万部规模：后台队列限速（并发 3 + 分源速率上限 + 429 退避），边刮边上墙，
 * 已刮缓存本地离线可用（TMDB 条目按其条款 6 个月过期重刮），失败记录防重试
 * 风暴（7 天内不自动重试，可手动单片/整库重刮）。受保护/隐私内容绝不发送
 * 片名到外部接口、绝不刮削（入队前以 TvPinLockManager 同一口径过滤）。
 */
object TvMetadataScraper {
    // 播放期暂停门：播放开始置 true，刮削 worker 在批次间等待，
    // 不与播放抢网络/CPU；队列保留，退出播放后自动续刮。
    @Volatile var playbackActive: Boolean = false

    // 扫描期暂停门：与播放同口径，队列保留，扫完自动续刮。
    @Volatile var scanActive: Boolean = false

    // ------------------------------------------------------------------
    // 内置 TMDB 密钥混淆槽位（当前为空，注入方式见文件头注释）
    // ------------------------------------------------------------------
    private object BuiltInTmdbKey {
        // 混淆分段：每段为 Base64(明文分段 XOR 掩码)；为空表示未注入。
        private val parts: List<String> = emptyList()
        private const val MASK = "Bulusky"

        fun resolve(): String {
            if (parts.isEmpty()) return ""
            return runCatching {
                val mask = MASK.toByteArray(Charsets.UTF_8)
                parts.joinToString("") { part ->
                    val raw = Base64.decode(part, Base64.NO_WRAP)
                    String(
                        ByteArray(raw.size) { i ->
                            (raw[i].toInt() xor mask[i % mask.size].toInt()).toByte()
                        },
                        Charsets.UTF_8
                    )
                }
            }.getOrDefault("")
        }

        /**
         * 注入有效性：分段非空但解出垃圾（CI 注入格式漂移）时
         * 旧逻辑仍报「TMDB 内置密钥」且每条都拿垃圾密钥请求、
         * 401 后记 7 天失败。TMDB v3 密钥为 32 位十六进制、
         * v4 Read Access Token 为 JWT，其余形态判注入异常。
         */
        fun isInjected(): Boolean {
            if (parts.isEmpty()) return false
            val key = resolve()
            val isV3 = key.length == 32 &&
                key.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
            val isV4 = key.count { it == '.' } == 2 && key.length > 60 &&
                key.all { it.isLetterOrDigit() || it in "-_." }
            return isV3 || isV4
        }

        /** 分段已注入但解码形态不合法（与未注入区分展示）。 */
        fun isMalformed(): Boolean = parts.isNotEmpty() && !isInjected()
    }

    data class ScrapeResult(
        val posterUrl: String = "",
        val overview: String = "",
        val rating: String = "",
        val year: String = "",
        val genre: String = "",
        val source: String = "",
        val scrapedAtMs: Long = 0L
    )

    private data class Request(
        val itemId: String,
        val title: String,
        val year: String,
        val isSeries: Boolean,
        val isAnime: Boolean,
        val force: Boolean,
        // 类型是否有真实依据（集数/分类）；不确定时 TMDB 双类型都试，
        // 旧逻辑无分类剧集按电影搜，整类无匹配。
        val typeCertain: Boolean = true,
        // 瞬时失败（超时/429/5xx）本会话已重试次数，上限后停
        // 本会话、绝不记 7 天失败。
        val transientAttempts: Int = 0
    ) {
        val cacheKey: String get() = cacheKeyOf(title, year, isSeries)
    }

    /**
     * 刮削失败分类：只有 NO_MATCH（真搜过、无可信匹配）才记
     * 7 天失败；TRANSIENT（超时/DNS/429/5xx/冷却中）与 AUTH
     * （401/403 密钥被拒）绝不记失败——旧逻辑全部记 7 天，
     * 一次网络抖动/限流就毒化整批（0 成功、失败 37 形态）。
     */
    private enum class ScrapeFailureKind {
        NONE, NO_MATCH, TRANSIENT, AUTH, NO_SOURCE
    }

    private data class SourceOutcome(
        val result: ScrapeResult? = null,
        val kind: ScrapeFailureKind = ScrapeFailureKind.NO_MATCH,
        val detail: String = ""
    )

    private const val PREF = "bulusky_scrape"
    private const val KEY_ENABLED = "scrape_enabled"
    private const val KEY_USER_KEY_ENC = "tmdb_user_key_enc"
    private const val CACHE_FILE = "bulusky_scrape_cache.json"
    private const val FAIL_RETRY_MS = 7L * 24 * 3600 * 1000
    private const val TMDB_CACHE_TTL_MS = 180L * 24 * 3600 * 1000 // TMDB 条款缓存上限 6 个月
    private const val CONCURRENCY = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val queue = ArrayDeque<Request>()
    private val queuedKeys = HashSet<String>()
    private val attemptedNoSource = HashSet<String>()
    private var workerJob: Job? = null
    private var appContext: Context? = null

    private val results = HashMap<String, ScrapeResult>()
    private val failures = HashMap<String, Long>() // cacheKey -> 最近失败时间
    private var cacheLoaded = false
    @Volatile private var diskLoaded = false
    private var dirtySinceSave = 0
    private var lastSaveMs = 0L

    @Volatile var scrapedCount: Int = 0
        private set
    @Volatile var failedCount: Int = 0
        private set
    @Volatile var lastError: String = ""
        private set
    // 本会话分类计数（状态文案区分无匹配/瞬时，不与历史失败混报）。
    @Volatile private var sessionNoMatchCount: Int = 0
    @Volatile private var sessionTransientCount: Int = 0
    // TMDB 鉴权熔断：401/403 后本会话不再逐条拿坏密钥请求，
    // 改密钥/整库重刮时解除。
    @Volatile private var tmdbAuthFailed: Boolean = false

    /** 结果更新回调（IO 线程）：参数为受影响 itemId 集合，空集表示请重新入队。 */
    @Volatile var onResultsUpdated: ((Set<String>) -> Unit)? = null

    // 分源限速：上次请求时刻 + 最小间隔（尊重接口限流）。
    private val rateMutex = Mutex()
    private val lastRequestMs = HashMap<String, Long>()
    private val cooldownUntilMs = HashMap<String, Long>()

    // ------------------------------------------------------------------
    // 设置与密钥
    // ------------------------------------------------------------------
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (!enabled) {
            synchronized(lock) { queue.clear(); queuedKeys.clear() }
            workerJob?.cancel()
            workerJob = null
        }
    }

    fun hasUserKey(context: Context): Boolean =
        userKey(context).isNotBlank()

    fun builtInKeyInjected(): Boolean = BuiltInTmdbKey.isInjected()

    /** 保存用户自填密钥（加密存本机）；空串表示清除。返回是否成功。 */
    fun saveUserKey(context: Context, raw: String): Boolean {
        val sp = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val value = raw.trim()
        if (value.isEmpty()) {
            sp.edit().remove(KEY_USER_KEY_ENC).apply()
            synchronized(lock) {
                attemptedNoSource.clear()
                failures.clear()
                failedCount = 0
            }
            tmdbAuthFailed = false
            return true
        }
        val enc = TvCrypto.encrypt(value)
        if (enc.isEmpty()) return false
        sp.edit().putString(KEY_USER_KEY_ENC, enc).apply()
        // 换密钥后旧失败记录（可能由坏密钥造成）一并解除。
        synchronized(lock) {
            attemptedNoSource.clear()
            failures.clear()
            failedCount = 0
        }
        tmdbAuthFailed = false
        return true
    }

    private fun userKey(context: Context): String {
        val enc = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_USER_KEY_ENC, null) ?: return ""
        return TvCrypto.decrypt(enc)
    }

    /** 生效密钥：用户自填覆盖内置槽位。 */
    private fun effectiveTmdbKey(context: Context): String =
        userKey(context).ifBlank {
            // 注入形态异常的内置密钥不参与请求，走免费源。
            if (BuiltInTmdbKey.isInjected()) {
                BuiltInTmdbKey.resolve()
            } else {
                ""
            }
        }

    fun statusText(context: Context): String {
        val keyState = when {
            hasUserKey(context) -> "TMDB 自填密钥"
            builtInKeyInjected() -> "TMDB 内置密钥"
            BuiltInTmdbKey.isMalformed() ->
                "TMDB 内置密钥注入异常，走免费源（剧集/动漫）"
            else -> "未填 TMDB 密钥，走免费源（剧集/动漫）"
        }
        val queued = synchronized(lock) { queue.size }
        val sessionNote = buildString {
            if (sessionNoMatchCount > 0) {
                append(" · 本次无匹配 $sessionNoMatchCount")
            }
            if (sessionTransientCount > 0) {
                append(" · 本次网络/限流 $sessionTransientCount")
            }
        }
        val base = "已刮 $scrapedCount · 队列 $queued · 失败 $failedCount" +
            "$sessionNote · $keyState"
        return if (lastError.isNotBlank()) "$base · $lastError" else base
    }

    // ------------------------------------------------------------------
    // 标题解析（与聚合口径对齐：去画质/编码/字幕标记、季集号、年份单列）
    // ------------------------------------------------------------------
    private val bracketRegex = Regex("""[\[【(（][^\]】)）]*[\]】)）]""")
    private val seasonEpisodeRegex = Regex(
        // 含中文数字季号（第二季）与独立 S01/Season 1：旧正则只
        // 去阿拉伯数字季号，「庆余年 第二季」整串送 TMDB 必无精确
        // 匹配且前缀分 78 低于门槛，整类刮削失败。
        """(?i)\bS\d{1,2}E\d{1,3}\b|\bS\d{1,2}\b|\bSeason\s*\d{1,2}\b|第\s*[0-9一二三四五六七八九十百]+\s*[季集话期]|\bEP?\d{1,3}\b"""
    )
    private val qualityRegex = Regex(
        """(?i)\b(2160p|1080p|720p|480p|4k|8k|hdr10?\+?|dolby\s*vision|dv|bluray|blu-ray|bdrip|web-?dl|webrip|hdtv|dvdrip|x26[45]|h\.?26[45]|hevc|avc|aac|dts|truehd|atmos|remux|proper|repack|extended|uncut|imax)\b"""
    )
    private val cnTagRegex = Regex(
        """(中字|中英字幕|双字|国语|粤语|台配|简繁|内封|外挂|高清|蓝光|原盘|完结|全集|更新至?\d*集?)"""
    )
    private val yearRegex = Regex("""\b(19\d{2}|20[0-2]\d)\b""")

    private val parseMemo = HashMap<String, Pair<String, String>>()

    /** 返回 (清洗片名, 年份)。年份优先取条目已有年份，否则从标题提取。 */
    fun parseTitle(rawTitle: String, knownYear: String): Pair<String, String> {
        val memoKey = "$rawTitle|$knownYear"
        synchronized(lock) { parseMemo[memoKey] }?.let { return it }
        val parsed = parseTitleUncached(rawTitle, knownYear)
        synchronized(lock) {
            if (parseMemo.size > 8192) parseMemo.clear()
            parseMemo[memoKey] = parsed
        }
        return parsed
    }

    private fun parseTitleUncached(
        rawTitle: String, knownYear: String
    ): Pair<String, String> {
        var title = rawTitle.trim()
        title = title.replace(
            Regex("""(?i)\.(mkv|mp4|avi|mov|ts|m2ts|flv|wmv|webm|rmvb|iso|strm)$"""), ""
        )
        var year = knownYear.trim().takeIf { yearRegex.matches(it) }.orEmpty()
        if (year.isEmpty()) {
            year = yearRegex.findAll(title).lastOrNull()?.value.orEmpty()
        }
        title = title.replace(bracketRegex, " ")
        title = title.replace(seasonEpisodeRegex, " ")
        title = title.replace(qualityRegex, " ")
        title = title.replace(cnTagRegex, " ")
        if (year.isNotEmpty()) title = title.replace(year, " ")
        title = title.replace(Regex("""[._\-—:：·|/\\]+"""), " ")
            .replace(Regex("""\s+"""), " ").trim()
        return title to year
    }

    private fun normalizeForMatch(raw: String): String =
        raw.lowercase().replace(Regex("""[\s\p{Punct}·：:—\-_]+"""), "")

    private fun cacheKeyOf(title: String, year: String, isSeries: Boolean): String =
        "${normalizeForMatch(title)}|$year|${if (isSeries) "tv" else "movie"}"

    // ------------------------------------------------------------------
    // 缓存（本地文件，原子落盘；只存刮削结果与失败时间，不含账号地址）
    // ------------------------------------------------------------------
    /** 缓存文件可能达几万条：首次加载走 IO 线程，不卡主线程上墙。 */
    private fun ensureCacheLoaded(context: Context) {
        val needLoad = synchronized(lock) {
            if (cacheLoaded) false else { cacheLoaded = true; true }
        }
        if (!needLoad) return
        val appCtx = context.applicationContext
        scope.launch {
            loadCacheFromDisk(appCtx)
            onResultsUpdated?.invoke(emptySet())
        }
    }

    private fun loadCacheFromDisk(context: Context) {
        synchronized(lock) {
            if (diskLoaded) return
            diskLoaded = true
            val file = File(context.filesDir, CACHE_FILE)
            if (!file.isFile) return
            runCatching {
                val root = JSONObject(file.readText(Charsets.UTF_8))
                // v1 失败记录不分分类（网络/限流/鉴权全记 7 天），
                // 一次性解除毒化记录；刮削结果保留。
                val cacheVersion = root.optInt("v", 1)
                val res = root.optJSONObject("results") ?: JSONObject()
                res.keys().forEach { k ->
                    val o = res.optJSONObject(k) ?: return@forEach
                    results[k] = ScrapeResult(
                        posterUrl = o.optString("poster"),
                        overview = o.optString("overview"),
                        rating = o.optString("rating"),
                        year = o.optString("year"),
                        genre = o.optString("genre"),
                        source = o.optString("source"),
                        scrapedAtMs = o.optLong("at")
                    )
                }
                if (cacheVersion >= 2) {
                    val fail = root.optJSONObject("failures") ?: JSONObject()
                    fail.keys().forEach { k -> failures[k] = fail.optLong(k) }
                }
                scrapedCount = results.size
                failedCount = failures.size
            }
        }
    }

    private fun saveCacheLocked(context: Context, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && dirtySinceSave < 20 && now - lastSaveMs < 10_000L) return
        dirtySinceSave = 0
        lastSaveMs = now
        runCatching {
            val res = JSONObject()
            results.forEach { (k, v) ->
                res.put(k, JSONObject().apply {
                    put("poster", v.posterUrl)
                    put("overview", v.overview)
                    put("rating", v.rating)
                    put("year", v.year)
                    put("genre", v.genre)
                    put("source", v.source)
                    put("at", v.scrapedAtMs)
                })
            }
            val fail = JSONObject()
            failures.forEach { (k, v) -> fail.put(k, v) }
            val root = JSONObject().put("v", 2)
                .put("results", res).put("failures", fail)
            val target = File(context.filesDir, CACHE_FILE)
            val tmp = File(context.filesDir, "$CACHE_FILE.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun cachedResult(key: String): ScrapeResult? {
        val hit = synchronized(lock) { results[key] } ?: return null
        // TMDB 条款：缓存不超过 6 个月，过期视为未刮（后台重刮）。
        if (hit.source == "TMDB" &&
            System.currentTimeMillis() - hit.scrapedAtMs > TMDB_CACHE_TTL_MS
        ) return null
        return hit
    }

    // ------------------------------------------------------------------
    // 入队与上墙合并
    // ------------------------------------------------------------------
    private fun isSeries(item: TvMediaItem): Boolean =
        item.episodes.size > 1 || item.seasonCount > 0 ||
            item.category.contains("电视剧") || item.category.contains("剧集") ||
            item.category.contains("动漫") || item.category.contains("综艺")

    private fun isAnime(item: TvMediaItem): Boolean =
        item.category.contains("动漫") || item.category.contains("动画") ||
            item.genre.contains("动漫") || item.genre.contains("动画") ||
            item.genre.contains("Anime", ignoreCase = true)

    /** 只补空字段：本地 NFO/同目录海报与服务端元数据永不被刮削覆盖。 */
    fun enrich(context: Context, item: TvMediaItem): TvMediaItem {
        if (item.posterUrl.isNotBlank() && item.overview.isNotBlank() &&
            item.rating.isNotBlank()
        ) return item
        ensureCacheLoaded(context)
        val (title, year) = parseTitle(item.title, item.year)
        if (title.isBlank()) return item
        val hit = cachedResult(cacheKeyOf(title, year, isSeries(item))) ?: return item
        return item.copy(
            posterUrl = item.posterUrl.ifBlank { hit.posterUrl },
            overview = item.overview.ifBlank { hit.overview },
            rating = item.rating.ifBlank { hit.rating },
            year = item.year.ifBlank { hit.year },
            genre = item.genre.ifBlank { hit.genre }
        )
    }

    /**
     * 批量入队缺海报/缺简介条目。受保护内容一律跳过（不发送片名）；
     * 已缓存、7 天内失败过的跳过；forceIds 为手动重刮（绕过缓存与失败记录）。
     */
    fun enqueue(
        context: Context,
        items: List<TvMediaItem>,
        forceIds: Set<String> = emptySet()
    ) {
        if (!isEnabled(context)) return
        ensureCacheLoaded(context)
        appContext = context.applicationContext
        val now = System.currentTimeMillis()
        var added = false
        synchronized(lock) {
            for (item in items) {
                val force = item.id in forceIds
                if (!force && item.posterUrl.isNotBlank() &&
                    item.overview.isNotBlank()
                ) continue
                // 受保护/隐私：绝不刮削、绝不外发片名（解锁状态也不例外）。
                if (TvPinLockManager.isTitleProtected(
                        context, item.title, item.category, item.genre, item.subText
                    )
                ) continue
                val (title, year) = parseTitle(item.title, item.year)
                if (title.length < 2) continue
                val typeCertain = item.episodes.size > 1 ||
                    item.seasonCount > 0 ||
                    item.category.contains("电视剧") ||
                    item.category.contains("剧集") ||
                    item.category.contains("动漫") ||
                    item.category.contains("综艺") ||
                    item.category.contains("电影")
                val req = Request(
                    item.id, title, year, isSeries(item), isAnime(item),
                    force, typeCertain = typeCertain
                )
                val key = req.cacheKey
                if (key in queuedKeys) continue
                if (!force) {
                    if (cachedResult(key) != null) continue
                    val failedAt = failures[key] ?: 0L
                    if (now - failedAt < FAIL_RETRY_MS) continue
                    if (key in attemptedNoSource) continue
                }
                queue.addLast(req)
                queuedKeys.add(key)
                added = true
            }
        }
        if (added) startWorker()
    }

    /** 整库重刮：清失败记录与无源标记，通知影视库重新入队。 */
    fun requestRescrapeAll(context: Context) {
        tmdbAuthFailed = false
        ensureCacheLoaded(context)
        synchronized(lock) {
            failures.clear()
            attemptedNoSource.clear()
            failedCount = 0
            dirtySinceSave++
            saveCacheLocked(context, force = true)
        }
        onResultsUpdated?.invoke(emptySet())
    }

    private fun startWorker() {
        synchronized(lock) {
            if (workerJob?.isActive == true) return
            workerJob = scope.launch { runWorker() }
        }
    }

    private suspend fun runWorker() {
        val context = appContext ?: return
        try {
        while (true) {
            if (!isEnabled(context)) return
            while (playbackActive || scanActive) delay(1000)
            val batch = synchronized(lock) {
                val taken = mutableListOf<Request>()
                while (taken.size < CONCURRENCY && queue.isNotEmpty()) {
                    taken.add(queue.removeFirst())
                }
                taken
            }
            if (batch.isEmpty()) {
                synchronized(lock) { saveCacheLocked(context, force = true) }
                return
            }
            val doneIds = batch.map { req ->
                scope.async { process(context, req) }
            }.awaitAll().filterNotNull().toSet()
            if (doneIds.isNotEmpty()) onResultsUpdated?.invoke(doneIds)
        }
        } finally {
            // 入队与 worker 收尾竞态：收尾瞬间入队见 worker 仍
            // active 而不启动，队列就此停摆（队列 42 不动形态）。
            // 收尾时复查队列，非空即续跑。
            synchronized(lock) {
                workerJob = null
                if (queue.isNotEmpty() && appContext != null &&
                    isEnabled(context)
                ) {
                    workerJob = scope.launch { runWorker() }
                }
            }
        }
    }

    /** 返回有新结果的 itemId；无结果/失败返回 null。 */
    private suspend fun process(context: Context, req: Request): String? {
        if (!isEnabled(context)) {
            synchronized(lock) { queuedKeys.remove(req.cacheKey) }
            return null
        }
        // IO 线程确保磁盘缓存已载入，避免重复刮已缓存条目。
        loadCacheFromDisk(context)
        if (!req.force && cachedResult(req.cacheKey) != null) {
            synchronized(lock) { queuedKeys.remove(req.cacheKey) }
            onResultsUpdated?.invoke(setOf(req.itemId))
            return null
        }
        try {
            val key = effectiveTmdbKey(context)
            val outcomes = mutableListOf<SourceOutcome>()
            var result: ScrapeResult? = null
            if (key.isNotBlank() && !tmdbAuthFailed) {
                val outcome = scrapeTmdb(key, req)
                outcomes.add(outcome)
                result = outcome.result
                if (outcome.kind == ScrapeFailureKind.AUTH) {
                    // 鉴权熔断：坏密钥不再逐条请求，本会话切免费源；
                    // 绝不把鉴权失败记成每条的 7 天无匹配。
                    tmdbAuthFailed = true
                    lastError = "TMDB 密钥被拒（${outcome.detail}），已切免费源"
                }
            } else if (key.isNotBlank() && tmdbAuthFailed) {
                outcomes.add(
                    SourceOutcome(
                        kind = ScrapeFailureKind.AUTH,
                        detail = "TMDB 鉴权已熔断"
                    )
                )
            }
            if (result == null && req.isAnime) {
                val outcome = scrapeKitsu(req)
                outcomes.add(outcome)
                result = outcome.result
            }
            if (result == null && (req.isSeries || req.isAnime)) {
                val outcome = scrapeTvMaze(req)
                outcomes.add(outcome)
                result = outcome.result
            }
            if (result != null) {
                synchronized(lock) {
                    queuedKeys.remove(req.cacheKey)
                    results[req.cacheKey] = result
                    failures.remove(req.cacheKey)
                    scrapedCount = results.size
                    failedCount = failures.size
                    lastError = ""
                    dirtySinceSave++
                    saveCacheLocked(context, force = false)
                }
                return req.itemId
            }
            // 失败分类收尾：瞬时/鉴权不记 7 天失败。
            val transient = outcomes.firstOrNull {
                it.kind == ScrapeFailureKind.TRANSIENT
            }
            val auth = outcomes.firstOrNull {
                it.kind == ScrapeFailureKind.AUTH
            }
            when {
                transient != null -> {
                    sessionTransientCount++
                    lastError = transient.detail
                    synchronized(lock) {
                        if (req.transientAttempts < 2 &&
                            isEnabled(context)
                        ) {
                            // 队尾重试（限速/冷却由分源门控制），
                            // queuedKeys 保留防重复入队。
                            queue.addLast(
                                req.copy(
                                    transientAttempts =
                                        req.transientAttempts + 1
                                )
                            )
                        } else {
                            queuedKeys.remove(req.cacheKey)
                            // 本会话停重试，下次入队/重启再试；
                            // 不写 failures，网络恢复即可刮。
                            attemptedNoSource.add(req.cacheKey)
                        }
                    }
                }
                auth != null && outcomes.none {
                    it.kind == ScrapeFailureKind.NO_MATCH
                } -> {
                    // 只有鉴权失败、无任何源真搜过：本会话跳过，
                    // 改密钥后 saveUserKey 解除，不记失败。
                    synchronized(lock) {
                        queuedKeys.remove(req.cacheKey)
                        attemptedNoSource.add(req.cacheKey)
                    }
                }
                outcomes.isNotEmpty() -> {
                    // 至少一个源真搜过且无可信匹配：记 7 天失败
                    // 防重试风暴，可手动整库重刮解除。
                    sessionNoMatchCount++
                    synchronized(lock) {
                        queuedKeys.remove(req.cacheKey)
                        failures[req.cacheKey] = System.currentTimeMillis()
                        failedCount = failures.size
                        dirtySinceSave++
                        saveCacheLocked(context, force = false)
                    }
                }
                else -> {
                    // 电影且无 TMDB 密钥：无可用源，不记失败
                    // （填密钥后自动可刮），本会话防空转。
                    synchronized(lock) {
                        queuedKeys.remove(req.cacheKey)
                        attemptedNoSource.add(req.cacheKey)
                    }
                }
            }
            return null
        } catch (e: Exception) {
            // 未预期异常按瞬时处理：不记 7 天失败。
            sessionTransientCount++
            lastError = "刮削异常（${e.javaClass.simpleName}），稍后重试"
            synchronized(lock) {
                queuedKeys.remove(req.cacheKey)
                attemptedNoSource.add(req.cacheKey)
            }
            return null
        }
    }

    // ------------------------------------------------------------------
    // 网络：分源限速 + 429 退避；只发片名与年份，不发任何账号/地址信息
    // ------------------------------------------------------------------
    private data class HttpOutcome(
        val body: String? = null,
        val kind: ScrapeFailureKind = ScrapeFailureKind.TRANSIENT,
        val detail: String = ""
    )

    /**
     * 分源限速门：等待在锁外 delay（旧逻辑在全局 rateMutex 内
     * delay，一源限速串行阻塞全部源）；429 冷却期内等待冷却
     * 结束再请求（上限 60s），旧逻辑直接放弃并被记 7 天失败。
     * 返回 false 表示冷却过长，按瞬时失败队尾重试。
     */
    private suspend fun acquireRateSlot(
        source: String,
        minIntervalMs: Long
    ): Boolean {
        while (true) {
            val waitMs = rateMutex.withLock {
                val now = System.currentTimeMillis()
                val cooldownWait = (cooldownUntilMs[source] ?: 0L) - now
                val intervalWait =
                    (lastRequestMs[source] ?: 0L) + minIntervalMs - now
                val wait = maxOf(cooldownWait, intervalWait)
                if (wait <= 0L) {
                    lastRequestMs[source] = now
                }
                wait
            }
            if (waitMs <= 0L) return true
            if (waitMs > 60_000L) return false
            delay(waitMs)
        }
    }

    private suspend fun httpGetText(
        source: String,
        minIntervalMs: Long,
        url: String,
        headers: Map<String, String> = emptyMap()
    ): HttpOutcome {
        if (!acquireRateSlot(source, minIntervalMs)) {
            return HttpOutcome(
                kind = ScrapeFailureKind.TRANSIENT,
                detail = "$source 限流冷却中，稍后重试"
            )
        }
        return withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 15000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "BuluskyTV/2.12 (Android TV)")
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                val code = conn.responseCode
                when {
                    code == 429 -> {
                        val retryAfterSec = conn.getHeaderField("Retry-After")
                            ?.toLongOrNull() ?: 30L
                        rateMutex.withLock {
                            cooldownUntilMs[source] =
                                System.currentTimeMillis() +
                                    (retryAfterSec.coerceIn(5L, 300L) * 1000L)
                        }
                        HttpOutcome(
                            kind = ScrapeFailureKind.TRANSIENT,
                            detail = "$source 限流（HTTP 429），已退避"
                        )
                    }
                    code == 401 || code == 403 -> HttpOutcome(
                        kind = ScrapeFailureKind.AUTH,
                        detail = "HTTP $code"
                    )
                    code in 500..599 || code == 408 -> HttpOutcome(
                        kind = ScrapeFailureKind.TRANSIENT,
                        detail = "$source 服务异常（HTTP $code），稍后重试"
                    )
                    code !in 200..299 -> HttpOutcome(
                        kind = ScrapeFailureKind.NO_MATCH,
                        detail = "$source 无结果（HTTP $code）"
                    )
                    else -> {
                        val body = conn.inputStream
                            .bufferedReader(Charsets.UTF_8)
                            .use { it.readText() }
                        HttpOutcome(
                            body = body,
                            kind = ScrapeFailureKind.NONE
                        )
                    }
                }
            } catch (e: Exception) {
                // 超时/DNS/TLS/重置：瞬时，绝不记无匹配。
                HttpOutcome(
                    kind = ScrapeFailureKind.TRANSIENT,
                    detail = "$source 网络异常（${e.javaClass.simpleName}），稍后重试"
                )
            } finally {
                conn?.disconnect()
            }
        }
    }

    private suspend fun httpGetJson(
        source: String,
        minIntervalMs: Long,
        url: String,
        headers: Map<String, String> = emptyMap()
    ): Pair<JSONObject?, SourceOutcome> {
        val http = httpGetText(source, minIntervalMs, url, headers)
        val body = http.body ?: return null to SourceOutcome(
            kind = http.kind, detail = http.detail
        )
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return null to SourceOutcome(
                kind = ScrapeFailureKind.TRANSIENT,
                detail = "$source 返回非 JSON，稍后重试"
            )
        return json to SourceOutcome(kind = ScrapeFailureKind.NONE)
    }

    private suspend fun httpGetJsonArray(
        source: String,
        minIntervalMs: Long,
        url: String
    ): Pair<JSONArray?, SourceOutcome> {
        val http = httpGetText(source, minIntervalMs, url)
        val body = http.body ?: return null to SourceOutcome(
            kind = http.kind, detail = http.detail
        )
        val json = runCatching { JSONArray(body) }.getOrNull()
            ?: return null to SourceOutcome(
                kind = ScrapeFailureKind.TRANSIENT,
                detail = "$source 返回非 JSON，稍后重试"
            )
        return json to SourceOutcome(kind = ScrapeFailureKind.NONE)
    }

    private fun enc(raw: String): String = URLEncoder.encode(raw, "UTF-8")

    /** 匹配置信度：标题归一化精确/包含 + 年份吻合；门槛外宁可不配。 */
    private fun matchScore(
        queryTitle: String,
        queryYear: String,
        candidateTitles: List<String>,
        candidateYear: String
    ): Int {
        val q = normalizeForMatch(queryTitle)
        var best = 0
        for (candidate in candidateTitles) {
            val c = normalizeForMatch(candidate)
            if (c.isBlank()) continue
            val score = when {
                c == q -> 100
                c.startsWith(q) || q.startsWith(c) -> 78
                c.contains(q) || q.contains(c) -> 66
                else -> 0
            }
            if (score > best) best = score
        }
        if (best == 0) return 0
        if (queryYear.isNotBlank() && candidateYear.isNotBlank()) {
            val diff = kotlin.math.abs(
                (queryYear.toIntOrNull() ?: 0) - (candidateYear.toIntOrNull() ?: 0)
            )
            best += when {
                diff == 0 -> 20
                diff == 1 -> 8
                diff > 2 -> -20
                else -> 0
            }
        }
        return best
    }

    private fun pickBest(
        scored: List<Pair<Int, ScrapeResult>>
    ): ScrapeResult? {
        // 门槛 80：精确标题年份差 >2（文件名年份口径差）得 80
        // 仍可入选（歧义检查兜底）；前缀无年份 78、包含无年份
        // 66 仍拒绝，不乱配海报。
        val sorted = scored.filter { it.first >= 80 }
            .sortedByDescending { it.first }
        if (sorted.isEmpty()) return null
        // 前两名接近且非精确命中：歧义，不乱配。
        if (sorted.size > 1 && sorted[0].first < 100 &&
            sorted[0].first - sorted[1].first < 6
        ) return null
        return sorted[0].second
    }

    // ------------------------------------------------------------------
    // TMDB（主源，zh-CN 优先；英文原名参与匹配）
    // ------------------------------------------------------------------
    private val tmdbGenreZh = mapOf(
        28 to "动作", 12 to "冒险", 16 to "动画", 35 to "喜剧", 80 to "犯罪",
        99 to "纪录", 18 to "剧情", 10751 to "家庭", 14 to "奇幻", 36 to "历史",
        27 to "恐怖", 10402 to "音乐", 9648 to "悬疑", 10749 to "爱情",
        878 to "科幻", 10770 to "电视电影", 53 to "惊悚", 10752 to "战争",
        37 to "西部", 10759 to "动作冒险", 10762 to "儿童", 10763 to "新闻",
        10764 to "真人秀", 10765 to "科幻奇幻", 10766 to "肥皂剧",
        10767 to "脱口秀", 10768 to "战争政治"
    )

    private suspend fun scrapeTmdb(
        key: String,
        req: Request
    ): SourceOutcome {
        val primaryType = if (req.isSeries) "tv" else "movie"
        val first = scrapeTmdbOnce(key, req, primaryType, useYear = true)
        if (first.result != null ||
            first.kind != ScrapeFailureKind.NO_MATCH
        ) return first
        // 年份硬过滤无结果时去年份重试：文件名年份口径差
        // （上映/首播/版本年）旧逻辑单次查询直接判无匹配。
        if (req.year.isNotBlank()) {
            val retry = scrapeTmdbOnce(
                key, req, primaryType, useYear = false
            )
            if (retry.result != null ||
                retry.kind != ScrapeFailureKind.NO_MATCH
            ) return retry
        }
        // 类型不确定（无分类、无集数依据）时另一类型也试：
        // 无 NFO 的剧集单集文件旧逻辑按电影搜整类无匹配。
        if (!req.typeCertain) {
            val otherType = if (primaryType == "tv") "movie" else "tv"
            return scrapeTmdbOnce(key, req, otherType, useYear = false)
        }
        return first
    }

    private suspend fun scrapeTmdbOnce(
        key: String,
        req: Request,
        type: String,
        useYear: Boolean
    ): SourceOutcome {
        val isSeriesType = type == "tv"
        val yearParam = when {
            !useYear || req.year.isBlank() -> ""
            isSeriesType -> "&first_air_date_year=${req.year}"
            else -> "&year=${req.year}"
        }
        // v3 api_key 与 v4 Read Access Token（JWT）都支持。
        val isToken = key.count { it == '.' } == 2 && key.length > 60
        val authParam = if (isToken) "" else "&api_key=${enc(key)}"
        val headers = if (isToken) {
            mapOf("Authorization" to "Bearer $key")
        } else emptyMap()
        val url = "https://api.themoviedb.org/3/search/$type" +
            "?query=${enc(req.title)}&language=zh-CN&include_adult=false" +
            "$yearParam$authParam"
        val (json, outcome) = httpGetJson("TMDB", 120L, url, headers)
        if (json == null) return outcome
        val arr = json.optJSONArray("results")
            ?: return SourceOutcome(
                kind = ScrapeFailureKind.NO_MATCH,
                detail = "TMDB 无结果"
            )
        val scored = mutableListOf<Pair<Int, ScrapeResult>>()
        for (i in 0 until minOf(arr.length(), 10)) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString(if (isSeriesType) "name" else "title")
            val original = o.optString(
                if (isSeriesType) "original_name" else "original_title"
            )
            val date = o.optString(
                if (isSeriesType) "first_air_date" else "release_date"
            )
            val candYear = date.take(4)
            val score = matchScore(
                req.title, req.year, listOf(name, original), candYear
            )
            if (score <= 0) continue
            val posterPath = o.optString("poster_path")
            val genreIds = o.optJSONArray("genre_ids") ?: JSONArray()
            val genres = (0 until genreIds.length())
                .mapNotNull { tmdbGenreZh[genreIds.optInt(it)] }
                .take(3).joinToString(" / ")
            val vote = o.optDouble("vote_average", 0.0)
            scored.add(
                score to ScrapeResult(
                    posterUrl = if (posterPath.isNotBlank()) {
                        "https://image.tmdb.org/t/p/w500$posterPath"
                    } else "",
                    overview = o.optString("overview"),
                    rating = if (vote > 0) "%.1f".format(vote) else "",
                    year = candYear,
                    genre = genres,
                    source = "TMDB",
                    scrapedAtMs = System.currentTimeMillis()
                )
            )
        }
        val picked = pickBest(scored)?.takeIf {
            it.posterUrl.isNotBlank() || it.overview.isNotBlank()
        }
        return if (picked != null) {
            SourceOutcome(
                result = picked, kind = ScrapeFailureKind.NONE
            )
        } else {
            SourceOutcome(
                kind = ScrapeFailureKind.NO_MATCH,
                detail = "TMDB 无可信匹配"
            )
        }
    }

    // ------------------------------------------------------------------
    // TVmaze（免费免密钥，剧集兜底；2026-12-30 实测返回 image/rating/summary）
    // ------------------------------------------------------------------
    private suspend fun scrapeTvMaze(req: Request): SourceOutcome {
        val url = "https://api.tvmaze.com/search/shows?q=${enc(req.title)}"
        val (json, outcome) = httpGetJsonArray("TVmaze", 550L, url)
        if (json == null) return outcome
        val scored = mutableListOf<Pair<Int, ScrapeResult>>()
        for (i in 0 until minOf(json.length(), 8)) {
            val show = json.optJSONObject(i)?.optJSONObject("show") ?: continue
            val name = show.optString("name")
            val premiered = show.optString("premiered")
            val score = matchScore(req.title, req.year, listOf(name), premiered.take(4))
            if (score <= 0) continue
            val image = show.optJSONObject("image")
            val poster = image?.optString("original")
                ?.ifBlank { image.optString("medium") }.orEmpty()
            val rating = show.optJSONObject("rating")?.optDouble("average", 0.0) ?: 0.0
            val genresArr = show.optJSONArray("genres") ?: JSONArray()
            val genres = (0 until genresArr.length())
                .map { genresArr.optString(it) }
                .filter { it.isNotBlank() }.take(3).joinToString(" / ")
            scored.add(
                score to ScrapeResult(
                    posterUrl = poster,
                    overview = stripHtml(show.optString("summary")),
                    rating = if (rating > 0) "%.1f".format(rating) else "",
                    year = premiered.take(4),
                    genre = genres,
                    source = "TVmaze",
                    scrapedAtMs = System.currentTimeMillis()
                )
            )
        }
        val picked = pickBest(scored)?.takeIf {
            it.posterUrl.isNotBlank() || it.overview.isNotBlank()
        }
        return if (picked != null) {
            SourceOutcome(
                result = picked, kind = ScrapeFailureKind.NONE
            )
        } else {
            SourceOutcome(
                kind = ScrapeFailureKind.NO_MATCH,
                detail = "无可信匹配"
            )
        }
    }

    // ------------------------------------------------------------------
    // Kitsu（免费免密钥，动漫兜底；2026-12-30 实测返回 posterImage/synopsis）
    // ------------------------------------------------------------------
    private suspend fun scrapeKitsu(req: Request): SourceOutcome {
        val url = "https://kitsu.io/api/edge/anime" +
            "?filter[text]=${enc(req.title)}&page[limit]=5"
        val (json, outcome) = httpGetJson("Kitsu", 350L, url)
        if (json == null) return outcome
        val data = json.optJSONArray("data") ?: return SourceOutcome(
            kind = ScrapeFailureKind.NO_MATCH, detail = "Kitsu 无结果"
        )
        val scored = mutableListOf<Pair<Int, ScrapeResult>>()
        for (i in 0 until data.length()) {
            val attrs = data.optJSONObject(i)?.optJSONObject("attributes") ?: continue
            val titles = attrs.optJSONObject("titles")
            val candidates = listOf(
                attrs.optString("canonicalTitle"),
                titles?.optString("en").orEmpty(),
                titles?.optString("en_jp").orEmpty(),
                titles?.optString("ja_jp").orEmpty()
            )
            val startDate = attrs.optString("startDate")
            val score = matchScore(req.title, req.year, candidates, startDate.take(4))
            if (score <= 0) continue
            val poster = attrs.optJSONObject("posterImage")
            val posterUrl = poster?.optString("large")
                ?.ifBlank { poster.optString("medium") }.orEmpty()
            val avg = attrs.optString("averageRating").toDoubleOrNull() ?: 0.0
            scored.add(
                score to ScrapeResult(
                    posterUrl = posterUrl,
                    overview = attrs.optString("synopsis"),
                    rating = if (avg > 0) "%.1f".format(avg / 10.0) else "",
                    year = startDate.take(4),
                    genre = "动漫",
                    source = "Kitsu",
                    scrapedAtMs = System.currentTimeMillis()
                )
            )
        }
        val picked = pickBest(scored)?.takeIf {
            it.posterUrl.isNotBlank() || it.overview.isNotBlank()
        }
        return if (picked != null) {
            SourceOutcome(
                result = picked, kind = ScrapeFailureKind.NONE
            )
        } else {
            SourceOutcome(
                kind = ScrapeFailureKind.NO_MATCH,
                detail = "无可信匹配"
            )
        }
    }

    private fun stripHtml(raw: String): String = raw
        .replace(Regex("""<[^>]+>"""), " ")
        .replace("&amp;", "&").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&nbsp;", " ")
        .replace(Regex("""\s+"""), " ").trim()
}
