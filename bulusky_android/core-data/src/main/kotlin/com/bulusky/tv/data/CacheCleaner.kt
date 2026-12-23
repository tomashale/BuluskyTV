package com.bulusky.tv.data

import android.content.Context
import java.io.File

/**
 * Bulusky TV 安卓端（Mobile / TV）自动清理缓存工具类
 * 仅操作 context.cacheDir，不触碰 filesDir、数据库或 PIN 密码锁配置。
 */
object CacheCleaner {
    const val MAX_BYTES_MOBILE = 150L * 1024 * 1024 // 150 MB
    const val MAX_BYTES_TV = 100L * 1024 * 1024     // 100 MB
    const val TTL_MILLIS = 48L * 3600 * 1000        // 48 小时

    data class CleanResult(
        val removedFiles: Int,
        val freedBytes: Long,
        val remainingBytes: Long,
    )

    fun getCacheSizeBytes(context: Context): Long =
        collectFiles(context.cacheDir).sumOf { it.length() }

    fun autoClean(
        context: Context,
        isTv: Boolean = false,
        maxBytes: Long = if (isTv) MAX_BYTES_TV else MAX_BYTES_MOBILE,
        ttlMillis: Long = TTL_MILLIS,
    ): CleanResult {
        val now = System.currentTimeMillis()
        val files = collectFiles(context.cacheDir)
        var removed = 0
        var freed = 0L
        val remaining = mutableListOf<File>()

        for (file in files) {
            val size = file.length()
            if (ttlMillis > 0 && (now - file.lastModified()) > ttlMillis) {
                if (file.delete()) {
                    removed++
                    freed += size
                    continue
                }
            }
            remaining.add(file)
        }

        var total = remaining.sumOf { it.length() }
        val target = (maxBytes * 0.85).toLong()
        if (total > maxBytes) {
            remaining.sortBy { it.lastModified() }
            for (file in remaining) {
                if (total <= target) break
                val size = file.length()
                if (file.delete()) {
                    total -= size
                    removed++
                    freed += size
                }
            }
        }
        return CleanResult(removed, freed, total.coerceAtLeast(0L))
    }

    fun clearAll(context: Context): CleanResult =
        autoClean(context, maxBytes = 0L, ttlMillis = 0L)

    private fun collectFiles(dir: File?): List<File> {
        if (dir == null || !dir.exists()) return emptyList()
        val result = mutableListOf<File>()
        dir.walkTopDown().forEach { if (it.isFile) result.add(it) }
        return result
    }
}
