package com.bulusky.tv.tv

import android.content.Context
import com.bulusky.tv.core.SecurityUtils

object AdultGateHelper {
    private const val PREFS_NAME = "bulusky_sec"
    private const val KEY_HASH = "adult_pwd_hash"
    private const val KEY_FAILS = "adult_pwd_fails"
    private const val KEY_LOCK_UNTIL = "adult_pwd_lock_until"

    fun hasPassword(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return !prefs.getString(KEY_HASH, null).isNullOrBlank()
    }

    /** 验证路径绝不自动设密；连续错误 5 次锁定 60 秒。 */
    fun verifyOrSet(context: Context, input: String): Pair<Boolean, String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedHash = prefs.getString(KEY_HASH, null)
        if (savedHash.isNullOrBlank()) return false to "尚未设置密码"
        val now = System.currentTimeMillis()
        val lockUntil = prefs.getLong(KEY_LOCK_UNTIL, 0L)
        if (now < lockUntil) return false to "尝试次数过多，请稍后再试"
        val ok = SecurityUtils.verifyPassword(input, savedHash)
        return if (ok) {
            prefs.edit().putInt(KEY_FAILS, 0).remove(KEY_LOCK_UNTIL).apply()
            true to ""
        } else {
            val fails = prefs.getInt(KEY_FAILS, 0) + 1
            val editor = prefs.edit().putInt(KEY_FAILS, fails)
            if (fails >= 5) {
                editor.putLong(KEY_LOCK_UNTIL, now + 60_000L).putInt(KEY_FAILS, 0)
            }
            editor.apply()
            false to "密码错误，请重试"
        }
    }
}
