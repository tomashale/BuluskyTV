package com.bulusky.tv.tv

import android.content.Context
import com.bulusky.tv.core.SecurityUtils

object AdultGateHelper {
    private const val PREFS_NAME = "bulusky_sec"
    private const val KEY_HASH = "adult_pwd_hash"

    fun hasPassword(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return !prefs.getString(KEY_HASH, null).isNullOrBlank()
    }

    fun verifyOrSet(context: Context, input: String): Pair<Boolean, String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedHash = prefs.getString(KEY_HASH, null)
        return if (savedHash.isNullOrBlank()) {
            if (input.length >= 4) {
                prefs.edit().putString(KEY_HASH, SecurityUtils.hashPassword(input)).apply()
                true to ""
            } else {
                false to "首次设置密码至少需要 4 位"
            }
        } else {
            val ok = SecurityUtils.verifyPassword(input, savedHash)
            if (ok) true to "" else false to "密码错误，请重试"
        }
    }
}
