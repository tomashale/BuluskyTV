package com.bulusky.tv.tv

import com.bulusky.tv.core.PlaybackUrlSafety
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 线路测速选最快线（老板批准新增，2026-12-30）。
 *
 * 单连接 IPTV 账号风险控制（硬约束）：
 * - 并发上限 3，单线连接+读取超时各约 1.8 秒，探测总时长有界；
 * - 先 HEAD，源站不支持（405/501）或 HEAD 失败时才用小范围 Range GET
 *   （bytes=0-8191）测首字节，读到首字节/少量数据立即断开，绝不下载整流；
 * - 每条探测连接 finally disconnect + Connection: close，探测完不占连接；
 * - 调用方负责排除正在播放的线路（不重复探测当前流，避免抢单连接）；
 * - 探测请求带该线路自定义 User-Agent/Referer 等请求头（与真实播放一致），
 *   重定向手动跟随最多 3 跳且每跳做 URL 安全校验。
 *
 * 结果缓存 TTL 30 分钟；订阅更新由调用方 [invalidate] 对应线路、
 * [retainOnly] 清理已删除线路。测速失败只记录失败结果参与排序降级，
 * 不写死线路计数（死线路剔除只认真实播放失败，避免双重计数）。
 */
object TvRouteSpeedTester {

    const val TTL_MILLIS: Long = 30L * 60L * 1000L
    private const val MAX_CONCURRENCY = 3
    private const val TIMEOUT_MS = 1800
    private const val MAX_REDIRECTS = 3
    private const val MAX_PROBE_BYTES = 8192

    data class Result(
        val url: String,
        /** 首字节响应毫秒；null = 测速失败（超时/拒绝/网络错误）。 */
        val latencyMs: Long?,
        val measuredAtMillis: Long
    ) {
        val ok: Boolean get() = latencyMs != null
        fun isFresh(now: Long = System.currentTimeMillis()): Boolean =
            now - measuredAtMillis in 0 until TTL_MILLIS

        /** 界面文案：只显示真实测得值，没测/过期显示未测速，不编造。 */
        fun label(now: Long = System.currentTimeMillis()): String = when {
            !isFresh(now) -> "未测速"
            latencyMs == null -> "测速失败"
            latencyMs < 300L -> "快 ${latencyMs}ms"
            latencyMs < 900L -> "中 ${latencyMs}ms"
            else -> "慢 ${latencyMs}ms"
        }
    }

    private val cache = ConcurrentHashMap<String, Result>()

    fun cached(url: String): Result? = cache[url]?.takeIf { it.isFresh() }

    fun invalidate(urls: Collection<String>) {
        urls.forEach { cache.remove(it) }
    }

    /** 订阅更新/频道表发布后清理已不存在线路的测速缓存。 */
    fun retainOnly(urls: Set<String>) {
        cache.keys.retainAll(urls)
    }

    /**
     * 并行探测 [routes]（url to headers），跳过 [excludeUrl]（正在播放）
     * 与已有新鲜缓存的线路。返回本轮全部新鲜结果（含缓存命中）。
     * 协程取消时在途探测连接靠短超时收尾，不再发起新探测。
     */
    suspend fun probeAll(
        routes: List<Pair<String, Map<String, String>>>,
        excludeUrl: String? = null
    ): List<Result> = coroutineScope {
        val distinct = routes.distinctBy { it.first }
            // 只探测 http(s) 线路；rtmp/udp 等协议无法用 HTTP 测速，
            // 不探测也不标失败（界面显示未测速，排序按原顺序）。
            .filter { it.first != excludeUrl && PlaybackUrlSafety.isHttpUrl(it.first) }
        val semaphore = Semaphore(MAX_CONCURRENCY)
        distinct.map { (url, headers) ->
            async(Dispatchers.IO) {
                cached(url) ?: semaphore.withPermit {
                    // 排队期间可能已被另一轮探测填入缓存，避免重复探测。
                    cached(url) ?: probeOne(url, headers).also { cache[url] = it }
                }
            }
        }.awaitAll()
    }

    private suspend fun probeOne(url: String, headers: Map<String, String>): Result {
        val startedAt = System.currentTimeMillis()
        val latency = withContext(Dispatchers.IO) {
            // HEAD 优先：不占流数据；不支持再 Range GET 测首字节。
            probeRequest(url, headers, head = true)
                ?: probeRequest(url, headers, head = false)
        }
        return Result(url = url, latencyMs = latency, measuredAtMillis = startedAt)
    }

    /**
     * 单次探测请求：返回首字节毫秒，失败返回 null。
     * 重定向手动跟随（每跳校验），连接在 finally 断开。
     */
    private fun probeRequest(
        startUrl: String,
        headers: Map<String, String>,
        head: Boolean
    ): Long? {
        var current = startUrl
        var redirects = 0
        val startNanos = System.nanoTime()
        while (true) {
            if (!PlaybackUrlSafety.isHttpUrl(current)) return null
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    instanceFollowRedirects = false
                    useCaches = false
                    requestMethod = if (head) "HEAD" else "GET"
                    setRequestProperty("Connection", "close")
                    if (!head) setRequestProperty("Range", "bytes=0-${MAX_PROBE_BYTES - 1}")
                    // 线路自定义头（UA/Referer 等）与真实播放一致；
                    // Host/Content-Length/Range 等由连接层管理，不透传覆盖。
                    headers.forEach { (k, v) ->
                        if (k.isNotBlank() && v.isNotBlank() &&
                            !k.equals("Host", true) &&
                            !k.equals("Content-Length", true) &&
                            !k.equals("Range", true) &&
                            !k.equals("Connection", true)
                        ) {
                            setRequestProperty(k, v)
                        }
                    }
                    if (getRequestProperty("User-Agent").isNullOrBlank()) {
                        setRequestProperty("User-Agent", "BuluskyTV/1.0 (Android)")
                    }
                }
                val code = conn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (location.isEmpty() || redirects >= MAX_REDIRECTS) return null
                    current = URL(URL(current), location).toString()
                    redirects++
                    continue
                }
                if (head) {
                    // HEAD 成功即测得响应；405/501 表示不支持，交 Range GET。
                    if (code in 200..299) return elapsedMs(startNanos)
                    return null
                }
                if (code !in 200..299) return null
                // Range GET：读到首字节即停并断开，不下载整流。
                val first = conn.inputStream.use { input ->
                    val buffer = ByteArray(1024)
                    input.read(buffer)
                }
                return if (first > 0) elapsedMs(startNanos) else null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return null
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
    }

    private fun elapsedMs(startNanos: Long): Long =
        ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
}
