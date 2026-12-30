package com.bulusky.tv.data

import com.bulusky.tv.core.PlaybackUrlSafety
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * 订阅文本拉取（GitHub 镜像容错）与合并频道多线路聚合。
 *
 * 拉取安全（第十四节第 4/6 项）：
 * - 只拉 http/https；重定向手动跟随（最多 5 跳），每一跳目标都做 URL 安全
 *   校验，跳到 file:// 等非 http(s) 或带控制字符即中止；
 * - 响应体按 Content-Length 核对完整性，半截下载判失败（整次刷新失败，
 *   调用方保留旧频道表），不把残缺文本交给解析层；
 * - 错误信息只含 HTTP 状态码/异常类型，绝不回显订阅地址（可能带令牌）。
 */
object GithubMirrorFetcher {
    private const val MAX_REDIRECTS = 5
    private const val MAX_BODY_BYTES = 64 * 1024 * 1024

    fun buildCandidateUrls(url: String, mirrorPrefixes: List<String>): List<String> {
        val result = mutableListOf(url)
        val isGithub = url.startsWith("https://raw.githubusercontent.com/") ||
            url.startsWith("https://github.com/")
        if (isGithub) {
            for (rawPrefix in mirrorPrefixes) {
                val p = rawPrefix.trim().let { if (it.isNotEmpty() && !it.endsWith("/")) "$it/" else it }
                if (p.isNotEmpty() && PlaybackUrlSafety.isHttpUrl(p)) {
                    val candidate = p + url
                    if (candidate !in result) result.add(candidate)
                }
            }
        }
        return result
    }

    fun fetchTextWithMirrors(
        url: String,
        mirrorPrefixes: List<String> = emptyList(),
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 15_000
    ): Pair<String, String> {
        if (!PlaybackUrlSafety.isHttpUrl(url)) {
            throw IllegalArgumentException("订阅地址不合法，已拒绝拉取")
        }
        val errors = mutableListOf<String>()
        for ((index, candidate) in buildCandidateUrls(url, mirrorPrefixes).withIndex()) {
            runCatching {
                fetchTextFollowingRedirects(candidate, connectTimeoutMs, readTimeoutMs)
            }.onSuccess { body ->
                return body to candidate
            }.onFailure { err ->
                // 只记录候选序号与失败类型，不回显地址（镜像候选内嵌原订阅地址）。
                errors.add("候选${index + 1}: ${err.message ?: err.javaClass.simpleName}")
            }
        }
        throw IllegalStateException("订阅拉取失败（${errors.joinToString("；")}），已保留原频道列表")
    }

    private fun fetchTextFollowingRedirects(
        startUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): String {
        var current = startUrl
        var redirects = 0
        while (true) {
            if (!PlaybackUrlSafety.isHttpUrl(current)) {
                throw IllegalStateException("重定向目标不合法，已中止")
            }
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "BuluskyTV/1.0 (Android)")
                setRequestProperty("Accept-Encoding", "gzip")
            }
            try {
                val code = conn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (location.isEmpty() || redirects >= MAX_REDIRECTS) {
                        throw IllegalStateException("重定向次数过多或目标缺失")
                    }
                    current = URL(URL(current), location).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                val declaredLength = conn.contentLengthLong
                val isGzip = conn.contentEncoding?.contains("gzip", true) == true
                val rawStream = if (isGzip) GZIPInputStream(conn.inputStream) else conn.inputStream
                val bytes = rawStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        if (out.size() > MAX_BODY_BYTES) {
                            throw IllegalStateException("订阅内容过大，已中止")
                        }
                    }
                    out.toByteArray()
                }
                if (declaredLength > 0 && !isGzip && bytes.size.toLong() < declaredLength) {
                    throw IllegalStateException("订阅下载不完整，已保留原频道列表")
                }
                val charset = conn.contentType
                    ?.substringAfter("charset=", "")
                    ?.trim()?.trim('"')
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { runCatching { charset(it) }.getOrNull() }
                    ?: Charsets.UTF_8
                return String(bytes, charset)
            } finally {
                conn.disconnect()
            }
        }
    }
}

data class FailoverSource(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val priority: Int = 100,
    var latencyMs: Long = Long.MAX_VALUE,
    var failedRecently: Boolean = false,
    // 追加字段（带默认值，既有构造兼容）：最近一次失败时刻（epoch ms），
    // failedRecently 据此过期，不再永不过期。0 = 未记录失败时刻。
    var failedAtMillis: Long = 0L
)

/**
 * 合并频道多线路聚合 + 线路记忆（第十四节第 19 项）：
 * - [markSuccess] 记住上次成功线路；[setManualLock] 手动锁线优先于记忆；
 * - [failoverSequence] 给出试线顺序：优先线路第一，失败后从第一条开始
 *   依次试其余线路；
 * - 订阅刷新 [reset] 后重新 [register]，记忆/锁定指向的线路若已被删除
 *   自动失效（[pruneStaleMemory] 或取顺序时校验），不指向不存在的线路。
 *
 * 持久化由调用方负责：用 [lastSuccessfulUrl]/[manualLockUrl] 读出落盘，
 * 启动/刷新后用 [restoreMemory] 注入。全部方法线程安全。
 */
class MultiSourceChannelAggregator(
    /** 失败标记冷却期：过期后线路重新可被选中（默认 5 分钟）。 */
    private val failureCooldownMillis: Long = 5L * 60L * 1000L
) {
    private val sourcesByKey = linkedMapOf<String, MutableList<FailoverSource>>()
    private val lastSuccessfulByKey = mutableMapOf<String, String>()
    private val manualLockByKey = mutableMapOf<String, String>()

    /** 失败标记是否仍在冷却期内；过期顺带清标记，状态自愈。 */
    private fun isFailedRecently(source: FailoverSource, now: Long): Boolean {
        if (!source.failedRecently) return false
        val failedAt = source.failedAtMillis
        if (failedAt > 0L && now - failedAt >= failureCooldownMillis) {
            source.failedRecently = false
            source.failedAtMillis = 0L
            return false
        }
        return true
    }

    private fun keyFor(tvgId: String?, name: String): String {
        val id = tvgId?.trim()?.lowercase().orEmpty()
        return if (id.isNotEmpty()) id else EnhancedEpgEngine.normalizeChannelKey(name)
    }

    @Synchronized
    fun register(tvgId: String?, name: String, source: FailoverSource) {
        if (!PlaybackUrlSafety.isPlayableStreamUrl(source.url)) return
        val list = sourcesByKey.getOrPut(keyFor(tvgId, name)) { mutableListOf() }
        val existing = list.firstOrNull { it.url == source.url }
        if (existing == null) {
            // 外部预置失败标记但没给时刻：以注册时刻起算冷却，避免永不过期。
            if (source.failedRecently && source.failedAtMillis <= 0L) {
                source.failedAtMillis = System.currentTimeMillis()
            }
            list.add(source)
        } else {
            val idx = list.indexOf(existing)
            list[idx] = source.copy(
                latencyMs = existing.latencyMs,
                failedRecently = existing.failedRecently,
                failedAtMillis = existing.failedAtMillis
            )
        }
    }

    @Synchronized
    fun markFailed(tvgId: String?, name: String, url: String) {
        sourcesByKey[keyFor(tvgId, name)]
            ?.firstOrNull { it.url == url }
            ?.apply {
                failedRecently = true
                failedAtMillis = System.currentTimeMillis()
            }
    }

    /** 播放成功：复位失败标记并记住该线路为上次成功线路。 */
    @Synchronized
    fun markSuccess(tvgId: String?, name: String, url: String) {
        val key = keyFor(tvgId, name)
        sourcesByKey[key]?.firstOrNull { it.url == url }?.apply {
            failedRecently = false
            failedAtMillis = 0L
        }
        if (sourcesByKey[key]?.any { it.url == url } == true) {
            lastSuccessfulByKey[key] = url
        }
    }

    /** 手动锁线（url 为 null 解锁）；锁定的线路不存在时不生效。 */
    @Synchronized
    fun setManualLock(tvgId: String?, name: String, url: String?) {
        val key = keyFor(tvgId, name)
        if (url == null) {
            manualLockByKey.remove(key)
        } else if (sourcesByKey[key]?.any { it.url == url } == true) {
            manualLockByKey[key] = url
        }
    }

    @Synchronized
    fun lastSuccessfulUrl(tvgId: String?, name: String): String? {
        val key = keyFor(tvgId, name)
        val url = lastSuccessfulByKey[key] ?: return null
        if (sourcesByKey[key]?.none { it.url == url } == true) {
            lastSuccessfulByKey.remove(key)
            return null
        }
        return url
    }

    @Synchronized
    fun manualLockUrl(tvgId: String?, name: String): String? {
        val key = keyFor(tvgId, name)
        val url = manualLockByKey[key] ?: return null
        if (sourcesByKey[key]?.none { it.url == url } == true) {
            manualLockByKey.remove(key)
            return null
        }
        return url
    }

    /** 启动/刷新后注入持久化的线路记忆与手动锁定（线路不存在时自动失效）。 */
    @Synchronized
    fun restoreMemory(
        tvgId: String?,
        name: String,
        lastSuccessfulUrl: String?,
        manualLockUrl: String?
    ) {
        val key = keyFor(tvgId, name)
        if (lastSuccessfulUrl.isNullOrBlank()) {
            lastSuccessfulByKey.remove(key)
        } else {
            lastSuccessfulByKey[key] = lastSuccessfulUrl
        }
        if (manualLockUrl.isNullOrBlank()) {
            manualLockByKey.remove(key)
        } else {
            manualLockByKey[key] = manualLockUrl
        }
    }

    /**
     * 订阅刷新时重建线路表：清空旧线路与失败标记，随后重新 register。
     * 线路记忆/手动锁定保留，待新线路注册完后由 [pruneStaleMemory]
     * 或取用时校验失效（被删线路的记忆自动清除）。
     */
    @Synchronized
    fun reset() {
        sourcesByKey.clear()
    }

    /** 刷新注册完成后调用：清除指向已删除频道/线路的记忆与锁定。 */
    @Synchronized
    fun pruneStaleMemory() {
        val staleSuccess = lastSuccessfulByKey.filter { (key, url) ->
            sourcesByKey[key]?.none { it.url == url } != false
        }.keys
        staleSuccess.forEach { lastSuccessfulByKey.remove(it) }
        val staleLock = manualLockByKey.filter { (key, url) ->
            sourcesByKey[key]?.none { it.url == url } != false
        }.keys
        staleLock.forEach { manualLockByKey.remove(it) }
    }

    /**
     * 试线顺序：手动锁 > 上次成功 优先第一，其余按注册（订阅）顺序
     * 从第一条开始依次排列。手动锁定时只返回锁定线路（不自动换线）。
     */
    @Synchronized
    fun failoverSequence(tvgId: String?, name: String): List<FailoverSource> {
        val key = keyFor(tvgId, name)
        val list = sourcesByKey[key].orEmpty()
        if (list.isEmpty()) return emptyList()
        manualLockUrl(tvgId, name)?.let { locked ->
            return list.filter { it.url == locked }
        }
        val preferred = lastSuccessfulUrl(tvgId, name)
        if (preferred == null) return list.toList()
        return list.filter { it.url == preferred } + list.filter { it.url != preferred }
    }

    /**
     * 当前线路失败后的下一条：按试线顺序取第一条本轮未失败、且不在失败
     * 冷却期内的线路。全部候选都在冷却期内时兜底选失败最早的那条重试
     * （冷却已是软标记，不能把所有线路永久跳过导致无线可播）；本轮
     * [failedUrls] 内的线路始终不重复选，全部试完返回 null。
     */
    @Synchronized
    fun nextAfterFailure(
        tvgId: String?,
        name: String,
        failedUrls: Set<String>
    ): FailoverSource? {
        val now = System.currentTimeMillis()
        val candidates = failoverSequence(tvgId, name)
            .filter { it.url !in failedUrls }
        return candidates.firstOrNull { !isFailedRecently(it, now) }
            ?: candidates.minByOrNull { it.failedAtMillis }
    }

    /** 线路是否在播放失败冷却期内（测速选线跳过冷却线路时查询）。 */
    @Synchronized
    fun isInFailureCooldown(tvgId: String?, name: String, url: String): Boolean {
        val source = sourcesByKey[keyFor(tvgId, name)]
            ?.firstOrNull { it.url == url } ?: return false
        return isFailedRecently(source, System.currentTimeMillis())
    }

    @Synchronized
    fun nextBackup(tvgId: String?, name: String, currentUrl: String): FailoverSource? {
        if (manualLockUrl(tvgId, name) != null) return null
        return nextAfterFailure(tvgId, name, setOf(currentUrl))
    }
}
