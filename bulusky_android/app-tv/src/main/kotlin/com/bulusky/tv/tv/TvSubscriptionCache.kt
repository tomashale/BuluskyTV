package com.bulusky.tv.tv

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 订阅缓存可观测性与元数据（规格补齐，不引入 Room 重写）：
 * 现有等价持久化 = 加密订阅表 + HomeCacheStore 频道快照（原子解析、
 * 单源失败保旧、空表守卫已具备）。本文件补：ScanTrace 阶段日志、
 * 分类状态、缓存元数据（指纹/解析版本/完整性）、同源互斥。
 * 日志只含 runId/源 id/阶段/计数，绝不含订阅地址与凭据。
 */
enum class TvCategoryStatus { PARSED, MISSING_IN_SOURCE, PARSE_FAILED, RELATION_MISSING }

enum class TvScanStage {
    SUBSCRIPTION_REQUESTED, CACHE_LOOKUP_STARTED, CACHE_LOOKUP_COMPLETED,
    CACHE_HIT, CACHE_MISS, DOWNLOAD_STARTED, DOWNLOAD_COMPLETED,
    PARSE_STARTED, PARSE_COMPLETED, DB_TRANSACTION_STARTED,
    DB_TRANSACTION_COMMITTED, PAGE_DATA_OBSERVED, SCAN_CANCELLED, SCAN_FAILED
}

object TvScanTrace {
    private val seq = AtomicLong(0)
    fun newRunId(): Long = seq.incrementAndGet()
    fun log(
        runId: Long, subscriptionId: String, trigger: String,
        stage: TvScanStage, channelCount: Int = -1
    ) {
        Log.i(
            "BuluskyScan",
            "trace runId=$runId sub=${subscriptionId.take(8)} " +
                "trigger=$trigger stage=$stage channels=$channelCount " +
                "ts=${System.currentTimeMillis()}"
        )
    }
}

object TvSubscriptionCacheMeta {
    /** 解析规则版本：分类/字段映射变更时递增，旧缓存触发重解析。 */
    // v3：修复 M3U 被 CSV 嗅探劫持（台名/分组全丢）；旧版毒快照
    // 靠版本号失效在启动时静默重拉重解析，不等订阅间隔到期。
    const val PARSER_VERSION = 3
    const val CACHE_VERSION = 1
    private const val PREF = "bulusky_sub_cache_meta"
    private const val KEY = "meta_json"

    data class Meta(
        val subscriptionId: String,
        val sourceFingerprint: String,
        val parserVersion: Int,
        val channelCount: Int,
        val categoryCount: Int,
        val etag: String?,
        val lastModifiedMs: Long,
        val lastSuccessfulSyncMs: Long,
        val cacheVersion: Int,
        val isComplete: Boolean
    )

    /** 源指纹只存哈希，地址本身不落此表。 */
    fun fingerprint(url: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(url.trim().lowercase().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(32)

    fun load(context: Context): Map<String, Meta> = runCatching {
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return emptyMap()
        val root = JSONObject(raw)
        root.keys().asSequence().associateWith { id ->
            val o = root.getJSONObject(id)
            Meta(
                id, o.optString("fp"), o.optInt("pv"), o.optInt("ch"),
                o.optInt("cat"), o.optString("etag").ifBlank { null },
                o.optLong("lm"), o.optLong("sync"), o.optInt("cv"),
                o.optBoolean("complete")
            )
        }
    }.getOrDefault(emptyMap())

    /**
     * 与频道快照同批提交：调用方先写快照、再 commit 本表；
     * commit 失败返回 false，缓存判读按不完整处理（下次重拉），
     * 不把半成品当有效缓存。presentIds 之外的旧元数据剪除。
     */
    fun commit(
        context: Context, metas: List<Meta>, presentIds: Set<String>
    ): Boolean {
        val merged = load(context).filterKeys { it in presentIds }.toMutableMap()
        metas.forEach { merged[it.subscriptionId] = it }
        val root = JSONObject()
        merged.values.forEach { m ->
            root.put(m.subscriptionId, JSONObject()
                .put("fp", m.sourceFingerprint).put("pv", m.parserVersion)
                .put("ch", m.channelCount).put("cat", m.categoryCount)
                .put("etag", m.etag ?: "").put("lm", m.lastModifiedMs)
                .put("sync", m.lastSuccessfulSyncMs)
                .put("cv", m.cacheVersion).put("complete", m.isComplete))
        }
        return context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString(KEY, root.toString()).commit()
    }

    /** ensureSubscriptionLoaded 判读：完整+指纹一致+解析版本当前才命中。 */
    fun isUsable(meta: Meta?, url: String): Boolean =
        meta != null && meta.isComplete && meta.channelCount > 0 &&
            meta.parserVersion == PARSER_VERSION &&
            meta.cacheVersion == CACHE_VERSION &&
            meta.sourceFingerprint == fingerprint(url)
}

/** 同订阅互斥（进程内单进程为主）：全量/单源/管理拉取不并发同源。 */
object TvSubscriptionLocks {
    private val locks = ConcurrentHashMap<String, ReentrantLock>()
    fun <T> withLock(subscriptionId: String, block: () -> T): T {
        val lock = locks.computeIfAbsent(subscriptionId) { ReentrantLock() }
        return lock.withLock(block)
    }
    fun prune(activeIds: Set<String>) {
        locks.keys.retainAll(activeIds)
    }
}
