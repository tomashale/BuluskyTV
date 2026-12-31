package com.bulusky.tv.tv

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.pow

/**
 * 播放记忆 + 线路健康 + 缓冲统计（借鉴 Ahuang 类直播软件的工程做法，
 * 按 Bulusky 直播+挂载范围适配；本模块可整体移除）。
 *
 * 移除方法：删除本文件，并删除 TvMainActivity.kt 中所有标注
 * `[TvPlaybackMemory]` 的钩子（实例化、选线排序、成功/失败/卡顿记录、
 * 统计浮层三行）。本模块自带独立 SharedPreferences 文件
 * `bulusky_tv_playback_memory`，不读写任何既有配置键；删除文件后
 * 残留的 prefs 文件无副作用，可由用户清除应用数据一并清掉。
 *
 * 隐私口径：频道键与线路地址一律只存 SHA-256 哈希（截断 32 hex），
 * 明文地址/账号/令牌永不落盘（与既有 route_success_json 加密口径
 * 互补：那里存地址故加密，这里只存哈希故无需加密也不可逆推地址）。
 * 所有统计只来自真实播放事件（首帧成功、播放错误、看门狗超时、
 * 缓冲中断），无样本时返回中性分/空值，绝不编造。
 *
 * 与既有机制的分工（不重复造轮子）：
 * - 上次频道：HomeCacheStore.getLastChannel/saveLastChannel（已有）；
 * - 上次成功线路/手动锁线/失败冷却：MultiSourceChannelAggregator +
 *   route_success_json（已有），本模块的 lastLineIndex 只作 UI 序号
 *   记忆与健康排序的补充，不覆盖锁线与上次成功优先逻辑；
 * - 线路测速延迟：TvRouteSpeedTester（已有，进程内缓存）；本模块的
 *   latency EWMA 记录的是真实起播耗时（会话开始到首帧 READY），
 *   跨重启保留，与测速互补；
 * - 解码：适配器已有 smart 模式下 per-channel 软解记忆
 *   （bulusky_decode 的 soft_<tvgId/台名>）；本模块的 decodeMode
 *   是用户显式偏好（smart/hardware/software），其应用钩子在
 *   Media3PlayerAdapter.playChannel 的 wantSoft 解析处，见汇报。
 */

/** 单频道播放记忆。volume/decodeMode 为空表示用户未设，不冒充已设置。 */
data class TvChannelPlaybackMemory(
    /** 上次成功播放的线路序号（routesFor 顺序内），-1 = 无记录。 */
    val lastLineIndex: Int = -1,
    /** 上次成功线路的地址哈希；线路顺序变化时优先按哈希定位。 */
    val lastLineHash: String = "",
    /** 用户显式解码偏好：smart/hardware/software，空 = 跟随全局。 */
    val decodeMode: String = "",
    /** 用户显式音量（播放器音量 0f..1f），-1f = 未设。 */
    val volume: Float = -1f,
    val lastPlayedAtMs: Long = 0L,
    val playCount: Int = 0
)

/**
 * 单线路健康记录。successEwma 为成功事件的指数加权移动平均
 * （成功=1、失败=0，alpha=[TvPlaybackMemory.EWMA_ALPHA]）；
 * latencyEwmaMs 为真实起播耗时的 EWMA，-1 = 无样本。
 */
data class TvLineHealth(
    val successEwma: Double = 0.0,
    val latencyEwmaMs: Double = -1.0,
    val successCount: Int = 0,
    val failCount: Int = 0,
    val rebufferCount: Int = 0,
    val rebufferTotalMs: Long = 0L,
    val lastSuccessAtMs: Long = 0L,
    val lastFailAtMs: Long = 0L,
    val lastSeenAtMs: Long = 0L
) {
    val samples: Int get() = successCount + failCount

    /**
     * 健康分 0..1，无样本返回中性分（未知不等于差，不排斥新线路，
     * 也不冒充好线路）。构成：可靠性 65% + 起播延迟 35%，
     * 再扣卡顿惩罚（上限 0.25）。可靠性随时间向中性衰减
     * （半衰期 7 天）：一周前的好/坏记录不永久决定今天的选线。
     */
    fun score(nowMs: Long): Double {
        if (samples == 0) return TvPlaybackMemory.NEUTRAL_SCORE
        val ageMs = (nowMs - lastSeenAtMs).coerceAtLeast(0L)
        val decay = 0.5.pow(ageMs.toDouble() / TvPlaybackMemory.DECAY_HALF_LIFE_MS)
        val reliability = TvPlaybackMemory.NEUTRAL_SCORE +
            (successEwma - TvPlaybackMemory.NEUTRAL_SCORE) * decay
        val latencyFactor = if (latencyEwmaMs < 0) {
            TvPlaybackMemory.NEUTRAL_SCORE
        } else {
            // 0ms->1，1000ms->0.5，3000ms->0.25。
            1.0 / (1.0 + latencyEwmaMs / 1000.0)
        }
        val rebufferPerSuccess = rebufferCount.toDouble() / (successCount + 1)
        val rebufferPenalty = min(0.25, rebufferPerSuccess * 0.05)
        return (0.65 * reliability + 0.35 * latencyFactor - rebufferPenalty)
            .coerceIn(0.0, 1.0)
    }
}

/**
 * 播放记忆与线路健康存储。全部方法线程安全；落盘走单线程后台
 * 执行器合并写入（apply 异步刷盘），不阻塞主线程序列化。
 * 加载失败（JSON 损坏）时拒绝保存，绝不用空表覆盖原数据。
 */
class TvPlaybackMemory(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val channels = mutableMapOf<String, TvChannelPlaybackMemory>()
    private val lines = mutableMapOf<String, TvLineHealth>()
    private var loadFailed = false
    private var savePending = false
    private val saveExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tv-playback-memory").apply { isDaemon = true }
    }

    init {
        synchronized(lock) {
            loadFailed = !loadLocked(KEY_CHANNELS) { obj ->
                obj.keys().forEach { k ->
                    val o = obj.optJSONObject(k) ?: return@forEach
                    channels[k] = TvChannelPlaybackMemory(
                        lastLineIndex = o.optInt("li", -1),
                        lastLineHash = o.optString("lh", ""),
                        decodeMode = o.optString("dm", ""),
                        volume = o.optDouble("vol", -1.0).toFloat(),
                        lastPlayedAtMs = o.optLong("at", 0L),
                        playCount = o.optInt("pc", 0)
                    )
                }
            } || !loadLocked(KEY_LINES) { obj ->
                obj.keys().forEach { k ->
                    val o = obj.optJSONObject(k) ?: return@forEach
                    lines[k] = TvLineHealth(
                        successEwma = o.optDouble("se", 0.0),
                        latencyEwmaMs = o.optDouble("le", -1.0),
                        successCount = o.optInt("sc", 0),
                        failCount = o.optInt("fc", 0),
                        rebufferCount = o.optInt("rc", 0),
                        rebufferTotalMs = o.optLong("rm", 0L),
                        lastSuccessAtMs = o.optLong("sa", 0L),
                        lastFailAtMs = o.optLong("fa", 0L),
                        lastSeenAtMs = o.optLong("ls", 0L)
                    )
                }
            }
        }
    }

    /** 原始键不存在视为空表（成功）；存在但解析失败返回 false。 */
    private fun loadLocked(key: String, fill: (JSONObject) -> Unit): Boolean {
        val raw = prefs.getString(key, null) ?: return true
        if (raw.isBlank()) return true
        return runCatching { fill(JSONObject(raw)) }.isSuccess
    }

    // ---- 频道记忆 ----

    fun channelMemory(channelKey: String): TvChannelPlaybackMemory? =
        synchronized(lock) { channels[hashOf(channelKey)] }

    /** 首帧成功后记录：上次线路序号+哈希、播放次数、最近播放时间。 */
    fun recordChannelPlayed(
        channelKey: String,
        lineIndex: Int,
        lineUrl: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        synchronized(lock) {
            val key = hashOf(channelKey)
            val prev = channels[key] ?: TvChannelPlaybackMemory()
            channels[key] = prev.copy(
                lastLineIndex = lineIndex,
                lastLineHash = hashOf(lineUrl),
                lastPlayedAtMs = nowMs,
                playCount = prev.playCount + 1
            )
            pruneLocked()
            scheduleSaveLocked()
        }
    }

    /**
     * 解析上次线路在当前线路表中的序号：先按地址哈希定位
     * （订阅刷新后顺序变了仍找得到），哈希未命中再用序号兜底
     * （序号在界内才用）；无记录返回 -1。
     */
    fun resolveLastLineIndex(channelKey: String, lineUrls: List<String>): Int {
        val mem = channelMemory(channelKey) ?: return -1
        if (mem.lastLineHash.isNotBlank()) {
            val byHash = lineUrls.indexOfFirst { hashOf(it) == mem.lastLineHash }
            if (byHash >= 0) return byHash
        }
        return if (mem.lastLineIndex in lineUrls.indices) mem.lastLineIndex else -1
    }

    /** 显式解码偏好；传空串清除（回跟随全局）。非法值忽略。 */
    fun setChannelDecodeMode(channelKey: String, mode: String) {
        if (mode.isNotEmpty() && mode !in DECODE_MODES) return
        synchronized(lock) {
            val key = hashOf(channelKey)
            val prev = channels[key] ?: TvChannelPlaybackMemory()
            if (prev.decodeMode == mode) return
            channels[key] = prev.copy(decodeMode = mode)
            pruneLocked()
            scheduleSaveLocked()
        }
    }

    fun channelDecodeMode(channelKey: String): String? =
        channelMemory(channelKey)?.decodeMode?.ifBlank { null }

    /** 频道显式偏好优先，否则全局模式（原样返回，不改写全局设置）。 */
    fun effectiveDecodeMode(channelKey: String, globalMode: String): String =
        channelDecodeMode(channelKey) ?: globalMode

    /** 显式音量 0f..1f；传负数清除。当前无 UI 钩子，见汇报。 */
    fun setChannelVolume(channelKey: String, volume: Float) {
        synchronized(lock) {
            val key = hashOf(channelKey)
            val prev = channels[key] ?: TvChannelPlaybackMemory()
            val v = if (volume < 0f) -1f else volume.coerceIn(0f, 1f)
            if (prev.volume == v) return
            channels[key] = prev.copy(volume = v)
            pruneLocked()
            scheduleSaveLocked()
        }
    }

    fun channelVolume(channelKey: String): Float? =
        channelMemory(channelKey)?.volume?.takeIf { it >= 0f }

    // ---- 线路健康 ----

    fun lineHealth(lineUrl: String): TvLineHealth? =
        synchronized(lock) { lines[hashOf(lineUrl)] }

    /** 健康分；无记录返回中性分。 */
    fun lineScore(lineUrl: String, nowMs: Long = System.currentTimeMillis()): Double =
        lineHealth(lineUrl)?.score(nowMs) ?: NEUTRAL_SCORE

    /**
     * 首帧成功事件。[startupLatencyMs] 为真实起播耗时
     * （会话开始到首帧），null/负数表示未测到，不进延迟 EWMA。
     * 同一会话只应调用一次（由缓冲收集器的 FIRST_READY 事件门控），
     * 卡顿恢复的 READY 不重复记成功，避免刷高可靠性。
     */
    fun recordLineSuccess(
        lineUrl: String,
        startupLatencyMs: Long?,
        nowMs: Long = System.currentTimeMillis()
    ) {
        synchronized(lock) {
            val key = hashOf(lineUrl)
            val prev = lines[key] ?: TvLineHealth()
            val latency = if (startupLatencyMs != null && startupLatencyMs >= 0) {
                if (prev.latencyEwmaMs < 0) startupLatencyMs.toDouble()
                else prev.latencyEwmaMs * (1 - EWMA_ALPHA) +
                    startupLatencyMs * EWMA_ALPHA
            } else {
                prev.latencyEwmaMs
            }
            lines[key] = prev.copy(
                successEwma = if (prev.samples == 0) 1.0
                    else prev.successEwma * (1 - EWMA_ALPHA) + EWMA_ALPHA,
                latencyEwmaMs = latency,
                successCount = prev.successCount + 1,
                lastSuccessAtMs = nowMs,
                lastSeenAtMs = nowMs
            )
            pruneLocked()
            scheduleSaveLocked()
        }
    }

    /** 线路失败事件（播放错误/首帧超时/持续卡顿，与既有死线路计数同门控）。 */
    fun recordLineFailure(
        lineUrl: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        synchronized(lock) {
            val key = hashOf(lineUrl)
            val prev = lines[key] ?: TvLineHealth()
            lines[key] = prev.copy(
                successEwma = if (prev.samples == 0) 0.0
                    else prev.successEwma * (1 - EWMA_ALPHA),
                failCount = prev.failCount + 1,
                lastFailAtMs = nowMs,
                lastSeenAtMs = nowMs
            )
            pruneLocked()
            scheduleSaveLocked()
        }
    }

    /** 一次缓冲中断结束（时长为真实测量值）。 */
    fun recordLineRebuffer(
        lineUrl: String,
        durationMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ) = recordLineRebufferByHash(hashOf(lineUrl), durationMs, nowMs)

    /** 同上，按地址哈希记录（会话已切换、只剩哈希时用）。 */
    fun recordLineRebufferByHash(
        lineHash: String,
        durationMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (lineHash.isBlank() || durationMs <= 0L) return
        synchronized(lock) {
            val prev = lines[lineHash] ?: TvLineHealth()
            lines[lineHash] = prev.copy(
                rebufferCount = prev.rebufferCount + 1,
                rebufferTotalMs = prev.rebufferTotalMs + durationMs,
                lastSeenAtMs = nowMs
            )
            pruneLocked()
            scheduleSaveLocked()
        }
    }

    /**
     * 按健康分降序排列线路序号（稳定排序：同分保持原顺序）。
     * 未知线路为中性分，排在已知好线路之后、已知差线路之前。
     */
    fun orderLineIndices(
        lineUrls: List<String>,
        nowMs: Long = System.currentTimeMillis()
    ): List<Int> = lineUrls.indices.sortedByDescending { lineScore(lineUrls[it], nowMs) }

    /**
     * 把健康分折进既有排序键（越小越优先，如测速毫秒/分桶键）：
     * 好线路（分→1）键值 ×0.6 提前，差线路（分→0）×1.6 延后，
     * 中性 ×1.1。分桶量级（已测速 < 未测 500k < 测速失败 1M）
     * 不被健康分跨桶翻转，只在桶内与相邻量级内调整。
     */
    fun healthAdjustedRank(
        baseRank: Long,
        lineUrl: String,
        nowMs: Long = System.currentTimeMillis()
    ): Long = (baseRank * (1.6 - lineScore(lineUrl, nowMs))).toLong()

    /** 清空全部记忆与健康记录（设置页「清除」类入口可用）。 */
    fun clearAll() {
        synchronized(lock) {
            channels.clear()
            lines.clear()
            loadFailed = false
            scheduleSaveLocked()
        }
    }

    fun lineHash(lineUrl: String): String = hashOf(lineUrl)

    // ---- 内部 ----

    /** 容量上限按最近使用淘汰，防几万频道/线路无限膨胀。 */
    private fun pruneLocked() {
        if (channels.size > MAX_CHANNELS) {
            channels.entries
                .sortedBy { it.value.lastPlayedAtMs }
                .take(channels.size - MAX_CHANNELS)
                .forEach { channels.remove(it.key) }
        }
        if (lines.size > MAX_LINES) {
            lines.entries
                .sortedBy { it.value.lastSeenAtMs }
                .take(lines.size - MAX_LINES)
                .forEach { lines.remove(it.key) }
        }
    }

    private fun scheduleSaveLocked() {
        if (loadFailed || savePending) return
        savePending = true
        saveExecutor.execute {
            val (channelsJson, linesJson) = synchronized(lock) {
                savePending = false
                serializeChannelsLocked() to serializeLinesLocked()
            }
            prefs.edit()
                .putString(KEY_CHANNELS, channelsJson)
                .putString(KEY_LINES, linesJson)
                .apply()
        }
    }

    private fun serializeChannelsLocked(): String {
        val obj = JSONObject()
        channels.forEach { (k, v) ->
            obj.put(k, JSONObject()
                .put("li", v.lastLineIndex)
                .put("lh", v.lastLineHash)
                .put("dm", v.decodeMode)
                .put("vol", v.volume.toDouble())
                .put("at", v.lastPlayedAtMs)
                .put("pc", v.playCount))
        }
        return obj.toString()
    }

    private fun serializeLinesLocked(): String {
        val obj = JSONObject()
        lines.forEach { (k, v) ->
            obj.put(k, JSONObject()
                .put("se", v.successEwma)
                .put("le", v.latencyEwmaMs)
                .put("sc", v.successCount)
                .put("fc", v.failCount)
                .put("rc", v.rebufferCount)
                .put("rm", v.rebufferTotalMs)
                .put("sa", v.lastSuccessAtMs)
                .put("fa", v.lastFailAtMs)
                .put("ls", v.lastSeenAtMs))
        }
        return obj.toString()
    }

    companion object {
        const val PREFS_NAME = "bulusky_tv_playback_memory"
        const val NEUTRAL_SCORE = 0.5
        const val EWMA_ALPHA = 0.3
        const val DECAY_HALF_LIFE_MS = 7L * 24 * 3600 * 1000
        private const val KEY_CHANNELS = "channels_json"
        private const val KEY_LINES = "lines_json"
        private const val MAX_CHANNELS = 800
        private const val MAX_LINES = 1500
        private val DECODE_MODES = setOf("smart", "hardware", "software")

        /** SHA-256 截断哈希：只作键用，不可逆推原地址/频道键。 */
        fun hashOf(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(32)
        }
    }
}

/** 一次播放会话的缓冲统计快照（全部为真实测量，无样本为 -1/0）。 */
data class TvBufferStats(
    /** 当前会话线路地址哈希（空 = 无会话）。 */
    val sessionLineHash: String = "",
    val sessionStartedAtMs: Long = 0L,
    /** 起播耗时：会话开始到首帧 READY，-1 = 尚未出首帧。 */
    val startupMs: Long = -1L,
    val readySeen: Boolean = false,
    /** 首帧之后进入 BUFFERING 的次数（含用户 seek 引起的缓冲）。 */
    val rebufferCount: Int = 0,
    val rebufferTotalMs: Long = 0L,
    val rebufferLongestMs: Long = 0L,
    val lastRebufferMs: Long = 0L,
    /** 当前正在进行的缓冲中断起始时刻，0 = 未在缓冲。 */
    val bufferingSinceMs: Long = 0L,
    /** 预加载余量（bufferedPosition - position）EWMA，-1 = 无样本。 */
    val bufferedAheadEwmaMs: Double = -1.0,
    val bufferedAheadMinMs: Long = -1L
) {
    /** 当前未结束的缓冲中断已持续时长（调用方传当前时刻）。 */
    fun openRebufferMs(nowMs: Long): Long =
        if (bufferingSinceMs > 0L) (nowMs - bufferingSinceMs).coerceAtLeast(0L) else 0L

    /**
     * 缓冲档位建议（只建议、不自动切换——切档会重建播放器，
     * 必须由用户在设置里决定）：本会话卡顿证据强且当前不是
     * 「流畅」时建议升档；其余情况返回 null，不编造建议。
     */
    fun suggestedBufferMode(currentMode: String): String? =
        if (currentMode != "流畅" &&
            (rebufferCount >= 3 || rebufferTotalMs >= 15_000L)
        ) {
            "流畅"
        } else {
            null
        }
}

/** 缓冲收集器事件：供调用方把真实事件记进线路健康。 */
data class TvBufferEvent(
    val kind: Kind,
    /** REBUFFER_ENDED 时为该次中断时长；其余为 0。 */
    val durationMs: Long = 0L,
    /** FIRST_READY 时为起播耗时；其余为 -1。 */
    val startupMs: Long = -1L
) {
    enum class Kind { NONE, FIRST_READY, REBUFFER_ENDED }
}

/**
 * 缓冲统计收集器：喂入播放状态变化与预加载余量样本，
 * 经 Compose 状态 [state] 暴露快照（统计浮层直接读，自动重组）。
 * 初始缓冲（首帧前）计入起播耗时，不算卡顿；首帧后的
 * BUFFERING 才计卡顿次数/时长。
 */
class TvBufferStatsCollector {

    var state by mutableStateOf(TvBufferStats())
        private set

    private val lock = Any()
    private var lastSampleAtMs = 0L

    /**
     * 开始新会话（切台/换线/点播起播时调用）。
     * 返回上一会话快照（其未结束的缓冲中断由调用方按
     * [TvBufferStats.openRebufferMs] 结算），无上一会话返回 null。
     */
    fun onSessionStart(
        lineUrl: String,
        nowMs: Long = System.currentTimeMillis()
    ): TvBufferStats? = synchronized(lock) {
        val prev = state.takeIf { it.sessionStartedAtMs > 0L }
        state = TvBufferStats(
            sessionLineHash = TvPlaybackMemory.hashOf(lineUrl),
            sessionStartedAtMs = nowMs
        )
        lastSampleAtMs = 0L
        prev
    }

    /** 结束当前会话，返回最终快照（未结束的缓冲中断一并结算进总数）。 */
    fun onSessionEnd(nowMs: Long = System.currentTimeMillis()): TvBufferStats =
        synchronized(lock) {
            val open = state.openRebufferMs(nowMs)
            if (open > 0L) {
                state = state.copy(
                    rebufferTotalMs = state.rebufferTotalMs + open,
                    rebufferLongestMs = maxOf(state.rebufferLongestMs, open),
                    lastRebufferMs = open,
                    bufferingSinceMs = 0L
                )
            }
            state
        }

    /**
     * 喂入 Player 状态变化。重复状态不重复计数；
     * BUFFERING->READY 且已出过首帧记一次卡顿结束；
     * 首次 READY 记起播耗时。
     */
    fun onPlaybackStateChanged(
        playbackState: Int,
        nowMs: Long = System.currentTimeMillis()
    ): TvBufferEvent = synchronized(lock) {
        val s = state
        if (s.sessionStartedAtMs == 0L) return TvBufferEvent(TvBufferEvent.Kind.NONE)
        when (playbackState) {
            Player.STATE_BUFFERING -> {
                if (s.readySeen && s.bufferingSinceMs == 0L) {
                    state = s.copy(
                        rebufferCount = s.rebufferCount + 1,
                        bufferingSinceMs = nowMs
                    )
                }
                TvBufferEvent(TvBufferEvent.Kind.NONE)
            }
            Player.STATE_READY -> when {
                !s.readySeen -> {
                    val startup = (nowMs - s.sessionStartedAtMs).coerceAtLeast(0L)
                    state = s.copy(
                        readySeen = true,
                        startupMs = startup,
                        bufferingSinceMs = 0L
                    )
                    TvBufferEvent(TvBufferEvent.Kind.FIRST_READY, startupMs = startup)
                }
                s.bufferingSinceMs > 0L -> {
                    val duration = (nowMs - s.bufferingSinceMs).coerceAtLeast(0L)
                    state = s.copy(
                        rebufferTotalMs = s.rebufferTotalMs + duration,
                        rebufferLongestMs = maxOf(s.rebufferLongestMs, duration),
                        lastRebufferMs = duration,
                        bufferingSinceMs = 0L
                    )
                    TvBufferEvent(TvBufferEvent.Kind.REBUFFER_ENDED, durationMs = duration)
                }
                else -> TvBufferEvent(TvBufferEvent.Kind.NONE)
            }
            Player.STATE_ENDED, Player.STATE_IDLE -> {
                // 播放结束/释放：未结束的缓冲中断结算后清零计时，
                // 计数保留供统计浮层展示本会话结果。
                val open = s.openRebufferMs(nowMs)
                if (open > 0L) {
                    state = s.copy(
                        rebufferTotalMs = s.rebufferTotalMs + open,
                        rebufferLongestMs = maxOf(s.rebufferLongestMs, open),
                        lastRebufferMs = open,
                        bufferingSinceMs = 0L
                    )
                }
                TvBufferEvent(TvBufferEvent.Kind.NONE)
            }
            else -> TvBufferEvent(TvBufferEvent.Kind.NONE)
        }
    }

    /**
     * 预加载余量样本（bufferedPosition - currentPosition，毫秒）。
     * 内部节流：1 秒内且变化小于 250ms 的样本不更新状态，
     * 防轮询（500ms）造成无谓重组。
     */
    fun onBufferSample(
        bufferedAheadMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ) {
        synchronized(lock) {
            val s = state
            if (s.sessionStartedAtMs == 0L) return
            val ahead = bufferedAheadMs.coerceAtLeast(0L)
            val prevEwma = s.bufferedAheadEwmaMs
            if (prevEwma >= 0 && nowMs - lastSampleAtMs < 1000L &&
                kotlin.math.abs(ahead - prevEwma) < 250.0
            ) {
                return
            }
            lastSampleAtMs = nowMs
            state = s.copy(
                bufferedAheadEwmaMs = if (prevEwma < 0) ahead.toDouble()
                    else prevEwma * 0.7 + ahead * 0.3,
                bufferedAheadMinMs = if (s.bufferedAheadMinMs < 0) ahead
                    else min(s.bufferedAheadMinMs, ahead)
            )
        }
    }
}
