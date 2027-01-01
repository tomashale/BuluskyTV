package com.bulusky.tv.tv

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/**
 * 影视库 SQLite 流式落库（框架 SQLiteOpenHelper，无新依赖）。
 *
 * 几万部时旧整库 JSON 加密缓存的峰值来自：整库 JSONArray +
 * toString + 加密 + Base64 数份全量拷贝叠加。本层改为逐行存储：
 * 扫描批次到达即分批事务写入，进程被杀已写批次不丢；读取按页
 * LIMIT/OFFSET 逐行解密，不再构造整库大字符串。
 *
 * 敏感字段口径：整条条目 JSON（含 playUrl/headers/episodes/
 * posterUrl）经 TvCrypto 逐行加密存 payload_enc，绝不明文；
 * 明文列只有 id/mount_id/title/updated_at（标题非凭据，供排序
 * 与后续分页检索）。加密失败的行跳过写入，绝不降级明文。
 */
internal class TvLibraryDb(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE items (" +
                "id TEXT PRIMARY KEY, mount_id TEXT NOT NULL, " +
                "sort_idx INTEGER NOT NULL, title TEXT NOT NULL, " +
                "updated_at INTEGER NOT NULL, payload_enc TEXT NOT NULL, " +
                "generation INTEGER NOT NULL DEFAULT 0, " +
                "last_seen_at INTEGER NOT NULL DEFAULT 0, " +
                "scan_status TEXT NOT NULL DEFAULT 'complete')"
        )
        db.execSQL("CREATE INDEX idx_items_sort ON items(sort_idx)")
        db.execSQL("CREATE INDEX idx_items_mount ON items(mount_id)")
        // 墙面窗口序与旧缓存墙一致（updated_at 倒序）；窗口读只解密
        // 本页行，排序在 SQLite 内完成，不把整库拉进内存再排。
        db.execSQL(
            "CREATE INDEX idx_items_updated " +
                "ON items(updated_at DESC, sort_idx ASC)"
        )
        db.execSQL(
            "CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE scan_state (" +
                "mount_id TEXT PRIMARY KEY, generation INTEGER NOT NULL, " +
                "status TEXT NOT NULL, updated_at INTEGER NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE scan_seen (" +
                "id TEXT PRIMARY KEY, mount_id TEXT NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        // 只加列/加表/加索引，绝不 DROP 丢库。
        if (old < 2) {
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_items_updated " +
                    "ON items(updated_at DESC, sort_idx ASC)"
            )
        }
        if (old < 4) {
            // generation/last_seen_at/scan_status：只加列不丢行；
            // 旧行 generation=0、status=complete 视为已确认缓存。
            runCatching { db.execSQL(
                "ALTER TABLE items ADD COLUMN generation " +
                    "INTEGER NOT NULL DEFAULT 0") }
            runCatching { db.execSQL(
                "ALTER TABLE items ADD COLUMN last_seen_at " +
                    "INTEGER NOT NULL DEFAULT 0") }
            runCatching { db.execSQL(
                "ALTER TABLE items ADD COLUMN scan_status " +
                    "TEXT NOT NULL DEFAULT 'complete'") }
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS scan_state (" +
                    "mount_id TEXT PRIMARY KEY, generation INTEGER NOT NULL, " +
                    "status TEXT NOT NULL, updated_at INTEGER NOT NULL)")
        }
        if (old < 3) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS scan_seen (" +
                    "id TEXT PRIMARY KEY, mount_id TEXT NOT NULL)"
            )
        }
    }

    companion object {
        private const val DB_NAME = "bulusky_tv_library.db"
        private const val DB_VERSION = 4

        @Volatile
        private var instance: TvLibraryDb? = null

        fun get(context: Context): TvLibraryDb =
            instance ?: synchronized(this) {
                instance ?: TvLibraryDb(context.applicationContext)
                    .also { instance = it }
            }
    }

    private fun mountIdOf(item: TvMediaItem): String =
        item.id.removePrefix("mount:").substringBefore(':')

    /**
     * 分批事务 upsert。[sortBase] 为本批首条 sort_idx；扫描流式
     * 写入传当前墙面规模作追加序，整表保存传顺序下标。
     * 返回实际写入行数（加密失败行跳过）。
     */
    fun upsertBatch(items: List<TvMediaItem>, sortBase: Int): Int {
        if (items.isEmpty()) return 0
        val db = writableDatabase
        var written = 0
        db.beginTransaction()
        try {
            items.forEachIndexed { i, item ->
                val enc = TvCrypto.encrypt(
                    tvMediaItemToJson(item).toString()
                )
                if (enc.isEmpty()) return@forEachIndexed
                val values = ContentValues().apply {
                    put("id", item.id)
                    put("mount_id", mountIdOf(item))
                    put("sort_idx", sortBase + i)
                    put("title", item.title)
                    put("updated_at", item.updatedAt)
                    put("payload_enc", enc)
                }
                db.insertWithOnConflict(
                    "items", null, values,
                    SQLiteDatabase.CONFLICT_REPLACE
                )
                written++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return written
    }

    /**
     * 批次 upsert 与 seen 标记同一事务：崩溃/异常不留下
     * “行已写但 seen 缺失”的中间态，完整收尾删未见行时
     * 不会误删本批刚写入的行。
     */
    fun upsertBatchWithSeen(
        items: List<TvMediaItem>, sortBase: Int, seenMountId: String?,
        generation: Long = 0L
    ): Int {
        // 单事务上限 250 行（100-300 口径）：大批次拆分，
        // 避免长事务锁库与崩溃整批丢失。
        if (items.size > 250) {
            var total = 0
            items.chunked(250).forEachIndexed { idx, chunk ->
                total += upsertBatchWithSeen(
                    chunk, sortBase + idx * 250, seenMountId, generation)
            }
            return total
        }
        if (items.isEmpty()) return 0
        val db = writableDatabase
        if (seenMountId != null) ensureSeenTable(db)
        var written = 0
        db.beginTransaction()
        try {
            items.forEachIndexed { i, item ->
                val enc = TvCrypto.encrypt(
                    tvMediaItemToJson(item).toString()
                )
                if (enc.isEmpty()) return@forEachIndexed
                val values = ContentValues().apply {
                    put("id", item.id)
                    put("mount_id", mountIdOf(item))
                    put("sort_idx", sortBase + i)
                    put("title", item.title)
                    put("updated_at", item.updatedAt)
                    put("payload_enc", enc)
                    put("generation", if (generation > 0) generation else (seenMountId?.let { scanState(it)?.first } ?: 0L))
                    put("last_seen_at", System.currentTimeMillis())
                    put("scan_status", "scanning")
                }
                db.insertWithOnConflict(
                    "items", null, values,
                    SQLiteDatabase.CONFLICT_REPLACE
                )
                if (seenMountId != null) {
                    val seen = ContentValues().apply {
                        put("id", item.id)
                        put("mount_id", seenMountId)
                    }
                    db.insertWithOnConflict(
                        "scan_seen", null, seen,
                        SQLiteDatabase.CONFLICT_IGNORE
                    )
                }
                written++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return written
    }

    fun count(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM items", null)
            .use { c -> return if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    /** 指定挂载集的行数（墙面总数口径；空集为 0，不查全表）。 */
    fun countByMounts(mountIds: Collection<String>): Int {
        if (mountIds.isEmpty()) return 0
        val placeholders = mountIds.joinToString(",") { "?" }
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM items WHERE mount_id IN ($placeholders)",
            mountIds.toTypedArray()
        ).use { c -> return if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    /**
     * 分页读取并逐行解密；解密/解析失败的行跳过，不崩整页。
     * 序与旧缓存墙一致：updated_at 倒序（同刻按写入序、id 稳定）。
     * [mountIds] 非 null 时只读该挂载集（停用/已删挂载行不进窗口，
     * offset 只计该集行，窗口推进不被无关行撑偏）。
     */
    fun page(
        offset: Int, limit: Int,
        mountIds: Collection<String>? = null
    ): List<TvMediaItem> {
        if (mountIds != null && mountIds.isEmpty()) return emptyList()
        val out = ArrayList<TvMediaItem>(limit.coerceAtMost(1024))
        val selection = mountIds?.let {
            "mount_id IN (${it.joinToString(",") { "?" }})"
        }
        readableDatabase.query(
            "items", arrayOf("payload_enc"), selection,
            mountIds?.toTypedArray(), null, null,
            "updated_at DESC, sort_idx ASC, id ASC", "$offset,$limit"
        ).use { c ->
            while (c.moveToNext()) {
                val json = TvCrypto.decryptOrNull(c.getString(0))
                    ?: continue
                val item = runCatching {
                    tvMediaItemFromJson(JSONObject(json))
                }.getOrNull() ?: continue
                out.add(item)
            }
        }
        return out
    }

    /**
     * 完整扫描后删除不在保留集的行（已删条目清墙）。
     * 保留集分片进临时表比对，不拼超长 IN 语句。
     */
    fun deleteStale(keepIds: Collection<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("CREATE TEMP TABLE keep_ids (id TEXT PRIMARY KEY)")
            keepIds.chunked(500).forEach { chunk ->
                chunk.forEach { id ->
                    db.execSQL(
                        "INSERT OR IGNORE INTO keep_ids(id) VALUES(?)",
                        arrayOf(id)
                    )
                }
            }
            db.execSQL(
                "DELETE FROM items WHERE id NOT IN " +
                    "(SELECT id FROM keep_ids)"
            )
            db.execSQL("DROP TABLE keep_ids")
            db.setTransactionSuccessful()
        } finally {
            runCatching { db.execSQL("DROP TABLE IF EXISTS keep_ids") }
            db.endTransaction()
        }
    }

    /**
     * 删除单个挂载的全部行（停用/删除/换凭据撤墙）。窗口模式下
     * 内存里只有一页，绝不能拿窗口列表整表 save 冒充全量
     * （complete 时 deleteStale 会误删未加载行）；按挂载删行
     * 不触碰其他挂载未加载行。返回删除行数。
     */
    fun deleteByMount(mountId: String): Int =
        writableDatabase.delete(
            "items", "mount_id=?", arrayOf(mountId)
        )

    fun clearAll() {
        writableDatabase.delete("items", null, null)
    }

    // 流式扫描 seen 集：批次 id 落表，完整成功后删该挂载未见行，
    // 不必把几万条目/ id 集合全驻内存做 deleteStale 比对。
    private fun ensureSeenTable(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS scan_seen (" +
                "id TEXT PRIMARY KEY, mount_id TEXT NOT NULL)"
        )
    }

    /** 开始一轮扫描：generation+1、状态 scanning，与清 seen 同事务。 */
    fun beginScanSeen(mountId: String): Long {
        val db = writableDatabase
        ensureSeenTable(db)
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS scan_state (" +
                "mount_id TEXT PRIMARY KEY, generation INTEGER NOT NULL, " +
                "status TEXT NOT NULL, updated_at INTEGER NOT NULL)")
        var generation = 1L
        db.beginTransaction()
        try {
            db.rawQuery(
                "SELECT generation FROM scan_state WHERE mount_id=?",
                arrayOf(mountId)).use { c ->
                if (c.moveToFirst()) generation = c.getLong(0) + 1
            }
            val values = ContentValues().apply {
                put("mount_id", mountId); put("generation", if (generation > 0) generation else (seenMountId?.let { scanState(it)?.first } ?: 0L))
                put("status", "scanning")
                put("updated_at", System.currentTimeMillis())
            }
            db.insertWithOnConflict(
                "scan_state", null, values,
                SQLiteDatabase.CONFLICT_REPLACE)
            db.delete("scan_seen", "mount_id=?", arrayOf(mountId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return generation
    }

    fun scanState(mountId: String): Pair<Long, String>? {
        val db = writableDatabase
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS scan_state (" +
                "mount_id TEXT PRIMARY KEY, generation INTEGER NOT NULL, " +
                "status TEXT NOT NULL, updated_at INTEGER NOT NULL)")
        db.rawQuery(
            "SELECT generation, status FROM scan_state WHERE mount_id=?",
            arrayOf(mountId)).use { c ->
            return if (c.moveToFirst()) {
                c.getLong(0) to c.getString(1)
            } else null
        }
    }

    /**
     * 原子收尾：删未见行（仅成功）+ 行状态 complete/partial +
     * scan_state 终态同一事务提交；崩溃不留半收尾。
     * 失败/取消只标 partial 并清 seen，旧行全保留。
     */
    fun finishScanAtomic(mountId: String, success: Boolean): Int {
        val db = writableDatabase
        ensureSeenTable(db)
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS scan_state (" +
                "mount_id TEXT PRIMARY KEY, generation INTEGER NOT NULL, " +
                "status TEXT NOT NULL, updated_at INTEGER NOT NULL)")
        var deleted = 0
        db.beginTransaction()
        try {
            if (success) {
                deleted = db.delete(
                    "items",
                    "mount_id=? AND id NOT IN " +
                        "(SELECT id FROM scan_seen WHERE mount_id=?)",
                    arrayOf(mountId, mountId))
            }
            val rowValues = ContentValues().apply {
                put("scan_status", if (success) "complete" else "partial")
            }
            db.update("items", rowValues, "mount_id=?", arrayOf(mountId))
            val state = ContentValues().apply {
                put("status", if (success) "complete" else "partial")
                put("updated_at", System.currentTimeMillis())
            }
            db.update("scan_state", state, "mount_id=?", arrayOf(mountId))
            db.delete("scan_seen", "mount_id=?", arrayOf(mountId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return deleted
    }

    fun markSeen(mountId: String, ids: List<String>) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        ensureSeenTable(db)
        db.beginTransaction()
        try {
            val stmt = db.compileStatement(
                "INSERT OR IGNORE INTO scan_seen(id, mount_id) VALUES(?,?)"
            )
            ids.forEach { id ->
                stmt.bindString(1, id)
                stmt.bindString(2, mountId)
                stmt.executeInsert()
                stmt.clearBindings()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** 完整成功：删该挂载本轮未见行并清 seen，返回删除行数。 */
    fun deleteUnseenByMount(mountId: String): Int {
        val db = writableDatabase
        ensureSeenTable(db)
        // 删未见行与清 seen 同一事务：中途崩溃不留下
        // seen 已清但旧行未删（或反之）的半收尾状态。
        var deleted = 0
        db.beginTransaction()
        try {
            deleted = db.delete(
                "items",
                "mount_id=? AND id NOT IN " +
                    "(SELECT id FROM scan_seen WHERE mount_id=?)",
                arrayOf(mountId, mountId)
            )
            db.delete("scan_seen", "mount_id=?", arrayOf(mountId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return deleted
    }

    fun clearScanSeen(mountId: String) {
        val db = writableDatabase
        ensureSeenTable(db)
        db.delete("scan_seen", "mount_id=?", arrayOf(mountId))
    }

    fun putMeta(key: String, value: String) {
        val values = ContentValues().apply {
            put("k", key); put("v", value)
        }
        writableDatabase.insertWithOnConflict(
            "meta", null, values, SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun getMeta(key: String): String? {
        readableDatabase.query(
            "meta", arrayOf("v"), "k=?", arrayOf(key),
            null, null, null
        ).use { c -> return if (c.moveToFirst()) c.getString(0) else null }
    }
}
