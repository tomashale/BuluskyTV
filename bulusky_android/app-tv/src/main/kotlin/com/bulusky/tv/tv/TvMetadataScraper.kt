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

        fun isInjected(): Boolean = parts.isNotEmpty()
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
        val force: Boolean
    ) {
        val cacheKey: String get() = cacheKeyOf(title, year, isSeries)
    }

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
            synchronized(lock) { attemptedNoSource.clear() }
            return true
        }
        val enc = TvCrypto.encrypt(value)
        if (enc.isEmpty()) return false
        sp.edit().putString(KEY_USER_KEY_ENC, enc).apply()
        synchronized(lock) { attemptedNoSource.clear() }
        return true
    }

    private fun userKey(context: Context): String {
        val enc = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_USER_KEY_ENC, null) ?: return ""
        return TvCrypto.decrypt(enc)
    }

    /** 生效密钥：用户自填覆盖内置槽位。 */
    private fun effectiveTmdbKey(context: Context): String =
        userKey(context).ifBlank { BuiltInTmdbKey.resolve() }

    fun statusText(context: Context): String {
        val keyState = when {
            hasUserKey(context) -> "TMDB 自填密钥"
            builtInKeyInjected() -> "TMDB 内置密钥"
            else -> "未填 TMDB 密钥，走免费源（剧集/动漫）"
        }
        val queued = synchronized(lock) { queue.size }
        val base = "已刮 $scrapedCount · 队列 $queued · 失败 $failedCount · $keyState"
        return if (lastError.isNotBlank()) "$base · $lastError" else base
    }

    // ------------------------------------------------------------------
    // 标题解析（与聚合口径对齐：去画质/编码/字幕标记、季集号、年份单列）
    // ------------------------------------------------------------------
    private val bracketRegex = Regex("""[\[【(（][^\]】)）]*[\]】)）]""")
    private val seasonEpisodeRegex = Regex(
        """(?i)\bS\d{1,2}E\d{1,3}\b|第\s*\d+\s*[季集话]|\bEP?\d{1,3}\b"""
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
                val fail = root.optJSONObject("failures") ?: JSONObject()
                fail.keys().forEach { k -> failures[k] = fail.optLong(k) }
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
            val root = JSONObject().put("results", res).put("failures", fail)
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
                val req = Request(
                    item.id, title, year, isSeries(item), isAnime(item), force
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
            var result: ScrapeResult? = null
            var hadSource = false
            if (key.isNotBlank()) {
                hadSource = true
                result = scrapeTmdb(key, req)
            }
            if (result == null && req.isAnime) {
                hadSource = true
                result = scrapeKitsu(req)
            }
            if (result == null && req.isSeries && !req.isAnime) {
                hadSource = true
                result = scrapeTvMaze(req)
            }
            // 动漫在 TVmaze 也有收录，Kitsu 无结果时再试 TVmaze。
            if (result == null && req.isAnime) {
                result = scrapeTvMaze(req)
            }
            synchronized(lock) {
                queuedKeys.remove(req.cacheKey)
                if (result != null) {
                    results[req.cacheKey] = result
                    failures.remove(req.cacheKey)
                    scrapedCount = results.size
                    failedCount = failures.size
                    lastError = ""
                    dirtySinceSave++
                    saveCacheLocked(context, force = false)
                } else if (hadSource) {
                    failures[req.cacheKey] = System.currentTimeMillis()
                    failedCount = failures.size
                    dirtySinceSave++
                    saveCacheLocked(context, force = false)
                } else {
                    // 电影且无 TMDB 密钥：无可用源，不记失败（填密钥后自动可刮），
                    // 本会话内不再重复入队防空转。
                    attemptedNoSource.add(req.cacheKey)
                }
            }
            return if (result != null) req.itemId else null
        } catch (e: Exception) {
            synchronized(lock) {
                queuedKeys.remove(req.cacheKey)
                failures[req.cacheKey] = System.currentTimeMillis()
                failedCount = failures.size
                dirtySinceSave++
                saveCacheLocked(context, force = false)
            }
            return null
        }
    }

    // ------------------------------------------------------------------
    // 网络：分源限速 + 429 退避；只发片名与年份，不发任何账号/地址信息
    // ------------------------------------------------------------------
    private suspend fun httpGetJson(
        source: String,
        minIntervalMs: Long,
        url: String,
        headers: Map<String, String> = emptyMap()
    ): JSONObject? {
        // 限速与冷却（429 后指数退避，冷却期内直接放弃本轮走兜底/失败记录）。
        rateMutex.withLock {
            val now = System.currentTimeMillis()
            val cooldown = cooldownUntilMs[source] ?: 0L
            if (now < cooldown) return null
            val wait = (lastRequestMs[source] ?: 0L) + minIntervalMs - now
            if (wait > 0) delay(wait)
            lastRequestMs[source] = System.currentTimeMillis()
        }
        return withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 10000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "BuluskyTV/2.12 (Android TV)")
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                val code = conn.responseCode
                if (code == 429) {
                    val retryAfterSec = conn.getHeaderField("Retry-After")
                        ?.toLongOrNull() ?: 30L
                    rateMutex.withLock {
                        cooldownUntilMs[source] = System.currentTimeMillis() +
                            (retryAfterSec.coerceIn(5L, 300L) * 1000L)
                    }
                    lastError = "$source 限流，已退避"
                    return@withContext null
                }
                if (code == 401 || code == 403) {
                    if (source == "TMDB") lastError = "TMDB 密钥无效或被拒，已切免费源"
                    return@withContext null
                }
                if (code !in 200..299) return@withContext null
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                runCatching { JSONObject(body) }.getOrNull()
            } catch (e: Exception) {
                null
            } finally {
                conn?.disconnect()
            }
        }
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
                diff > 2 -> -45
                else -> 0
            }
        }
        return best
    }

    private fun pickBest(
        scored: List<Pair<Int, ScrapeResult>>
    ): ScrapeResult? {
        val sorted = scored.filter { it.first >= 85 }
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

    private suspend fun scrapeTmdb(key: String, req: Request): ScrapeResult? {
        val type = if (req.isSeries) "tv" else "movie"
        val yearParam = when {
            req.year.isBlank() -> ""
            req.isSeries -> "&first_air_date_year=${req.year}"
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
        val json = httpGetJson("TMDB", 120L, url, headers) ?: return null
        val arr = json.optJSONArray("results") ?: return null
        val scored = mutableListOf<Pair<Int, ScrapeResult>>()
        for (i in 0 until minOf(arr.length(), 10)) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString(if (req.isSeries) "name" else "title")
            val original = o.optString(
                if (req.isSeries) "original_name" else "original_title"
            )
            val date = o.optString(
                if (req.isSeries) "first_air_date" else "release_date"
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
        return pickBest(scored)?.takeIf {
            it.posterUrl.isNotBlank() || it.overview.isNotBlank()
        }
    }

    // ------------------------------------------------------------------
    // TVmaze（免费免密钥，剧集兜底；2026-12-30 实测返回 image/rating/summary）
    // ------------------------------------------------------------------
    private suspend fun scrapeTvMaze(req: Request): ScrapeResult? {
        val url = "https://api.tvmaze.com/search/shows?q=${enc(req.title)}"
        val json = httpGetJsonArray("TVmaze", 550L, url) ?: return null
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
        return pickBest(scored)?.takeIf {
            it.posterUrl.isNotBlank() || it.overview.isNotBlank()
        }
    }

    // ------------------------------------------------------------------
    // Kitsu（免费免密钥，动漫兜底；2026-12-30 实测返回 posterImage/synopsis）
    // ------------------------------------------------------------------
    private suspend fun scrapeKitsu(req: Request): ScrapeResult? {
        val url = "https://kitsu.io/api/edge/anime" +
            "?filter[text]=${enc(req.title)}&page[limit]=5"
        val json = httpGetJson("Kitsu", 350L, url) ?: return null
        val data = json.optJSONArray("data") ?: return null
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
        return pickBest(scored)?.takeIf {
            it.posterUrl.isNotBlank() || it.overview.isNotBlank()
        }
    }

    private suspend fun httpGetJsonArray(
        source: String,
        minIntervalMs: Long,
        url: String
    ): JSONArray? {
        rateMutex.withLock {
            val now = System.currentTimeMillis()
            val cooldown = cooldownUntilMs[source] ?: 0L
            if (now < cooldown) return null
            val wait = (lastRequestMs[source] ?: 0L) + minIntervalMs - now
            if (wait > 0) delay(wait)
            lastRequestMs[source] = System.currentTimeMillis()
        }
        return withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 10000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "BuluskyTV/2.12 (Android TV)")
                }
                val code = conn.responseCode
                if (code == 429) {
                    val retryAfterSec = conn.getHeaderField("Retry-After")
                        ?.toLongOrNull() ?: 30L
                    rateMutex.withLock {
                        cooldownUntilMs[source] = System.currentTimeMillis() +
                            (retryAfterSec.coerceIn(5L, 300L) * 1000L)
                    }
                    lastError = "$source 限流，已退避"
                    return@withContext null
                }
                if (code !in 200..299) return@withContext null
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                runCatching { JSONArray(body) }.getOrNull()
            } catch (e: Exception) {
                null
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun stripHtml(raw: String): String = raw
        .replace(Regex("""<[^>]+>"""), " ")
        .replace("&amp;", "&").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&nbsp;", " ")
        .replace(Regex("""\s+"""), " ").trim()
}
