package com.bulusky.tv.tv

import android.content.Context
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 海报预加载窗口（模块化，可整文件移除）：
 * 只预加载「当前可见 + 下一行」，绝不整库预加载（挂载可达几万部）。
 * 扫描中 / 预览播放中 / 浮层打开时暂停并取消在途预加载，
 * 不与扫描、播放抢带宽与解码；失败只跳过该张，
 * 绝不清墙、绝不清扫描结果/缓存（失败不清空）。
 *
 * 内存上限：解码位图进 TvWebDavScanner 既有 8MB LruCache，
 * 本模块另设预加载字节预算与并发上限——可见卡海报由卡片自身
 * 加载（预加载命中缓存近乎零成本），字节预算只约束「下一行」
 * 新增解码，避免把可见海报挤出缓存。
 */

/** 下一行预加载估算字节预算（低于 8MB 海报 LruCache，给可见卡留位）。 */
internal const val TV_POSTER_PRELOAD_BUDGET_BYTES: Long = 6L * 1024L * 1024L

/** 单张卡海报解码估算：420 宽、2:3、ARGB_8888 的上限估算。 */
internal const val TV_POSTER_ESTIMATED_BYTES: Long = 420L * 630L * 4L

/** 预加载并发上限：低堆盒子不与扫描/预览抢解码线程。 */
internal const val TV_POSTER_PRELOAD_CONCURRENCY: Int = 2

/** 预加载窗口硬上限（可见 + 下一行再多也不超此数）。 */
internal const val TV_POSTER_PRELOAD_MAX_ITEMS: Int = 30

/**
 * 纯函数窗口计算：[visibleIndices] 为网格当前可见下标，
 * 返回可见下标 + 紧随其后的下一整行下标（按 [columns] 对齐行尾），
 * 截断到 [itemCount] 与 [maxItems]。无可见项返回空——
 * 宁可不预加载，也不猜窗口整库拉图。
 */
internal fun tvPosterPreloadIndices(
    visibleIndices: List<Int>,
    itemCount: Int,
    columns: Int,
    maxItems: Int = TV_POSTER_PRELOAD_MAX_ITEMS
): List<Int> {
    if (visibleIndices.isEmpty() || itemCount <= 0 || columns <= 0) {
        return emptyList()
    }
    val first = visibleIndices.min().coerceIn(0, itemCount - 1)
    val last = visibleIndices.max().coerceIn(first, itemCount - 1)
    // 下一行行尾（exclusive）：最后一可见行再加一整行。
    val windowEnd = minOf(itemCount, (last / columns + 2) * columns)
    if (windowEnd <= first) return emptyList()
    return (first until windowEnd).take(maxItems.coerceAtLeast(0))
}

internal object TvPosterPreloader {
    private val semaphore = Semaphore(TV_POSTER_PRELOAD_CONCURRENCY)

    // 已成功预加载的条目 id（有界，防几万部滚动时无界增长）。
    // 只记 id 不记地址/凭据；海报变更后卡片自身加载不受影响，
    // 预加载只是优化，跳过一张不算失败。
    private val recentSuccess = LinkedHashSet<String>()
    private const val RECENT_SUCCESS_CAP = 160

    @Synchronized
    private fun alreadyPreloaded(id: String): Boolean = id in recentSuccess

    @Synchronized
    private fun markPreloaded(id: String) {
        recentSuccess.add(id)
        while (recentSuccess.size > RECENT_SUCCESS_CAP) {
            val oldest = recentSuccess.iterator().next()
            recentSuccess.remove(oldest)
        }
    }

    /**
     * 预加载一窗海报，返回成功张数。
     * [isPaused] 在每张开始前复查：扫描/播放开始即停剩余项
     * （已解码的留在既有缓存里，不回滚、不清缓存）。
     * 单张失败只跳过，不影响墙面与扫描缓存。
     */
    suspend fun preloadWindow(
        context: Context,
        items: List<TvMediaItem>,
        visibleIndices: List<Int>,
        columns: Int,
        isPaused: () -> Boolean,
        configFor: (TvMediaItem) -> TvWebDavConfig
    ): Int {
        if (isPaused()) return 0
        val indices = tvPosterPreloadIndices(
            visibleIndices, items.size, columns
        )
        if (indices.isEmpty()) return 0
        val visibleSet = visibleIndices.toSet()
        var nextRowBudget = TV_POSTER_PRELOAD_BUDGET_BYTES
        val targets = mutableListOf<TvMediaItem>()
        for (index in indices) {
            val item = items.getOrNull(index) ?: continue
            if (item.posterUrl.isBlank()) continue
            if (alreadyPreloaded(item.id)) continue
            if (index !in visibleSet) {
                // 下一行新增解码受字节预算约束，超预算即停加。
                if (nextRowBudget < TV_POSTER_ESTIMATED_BYTES) break
                nextRowBudget -= TV_POSTER_ESTIMATED_BYTES
            }
            targets.add(item)
        }
        if (targets.isEmpty()) return 0
        return coroutineScope {
            targets.map { item ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        if (isPaused()) return@withPermit 0
                        try {
                            val bmp = TvWebDavScanner.loadPosterBitmap(
                                context, item.posterUrl,
                                configFor(item), item.headers
                            )
                            if (bmp != null) {
                                markPreloaded(item.id)
                                1
                            } else {
                                0
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // 单张海报失败不清空、不报错上墙。
                            0
                        }
                    }
                }
            }.awaitAll().sum()
        }
    }
}

private data class TvPosterPreloadSnapshot(
    val visibleIndices: List<Int>,
    val paused: Boolean,
    val itemCount: Int,
    val firstItemId: String
)

/**
 * 网格侧接线：监听可见下标，停稳 250ms 后预加载可见 + 下一行；
 * 窗口变化或进入暂停（扫描/预览播放/浮层）立即取消在途预加载。
 * 焦点快速移动时不逐格拉图。
 */
@Composable
internal fun TvPosterPreloadEffect(
    items: List<TvMediaItem>,
    gridState: LazyGridState,
    columns: Int,
    paused: Boolean,
    configFor: (TvMediaItem) -> TvWebDavConfig
) {
    val context = LocalContext.current
    val itemsState by rememberUpdatedState(items)
    val pausedState by rememberUpdatedState(paused)
    val configForState by rememberUpdatedState(configFor)
    LaunchedEffect(gridState, columns) {
        var job: Job? = null
        snapshotFlow {
            TvPosterPreloadSnapshot(
                visibleIndices = gridState.layoutInfo.visibleItemsInfo
                    .map { it.index },
                paused = pausedState,
                itemCount = itemsState.size,
                firstItemId = itemsState.firstOrNull()?.id.orEmpty()
            )
        }.collect { snapshot ->
            job?.cancel()
            job = null
            if (!snapshot.paused && snapshot.visibleIndices.isNotEmpty()) {
                job = launch {
                    delay(250L)
                    TvPosterPreloader.preloadWindow(
                        context = context,
                        items = itemsState,
                        visibleIndices = snapshot.visibleIndices,
                        columns = columns,
                        isPaused = { pausedState },
                        configFor = { configForState(it) }
                    )
                }
            }
        }
    }
}
