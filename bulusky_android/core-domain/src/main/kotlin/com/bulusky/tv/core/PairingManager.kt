package com.bulusky.tv.core

import java.security.MessageDigest
import java.security.SecureRandom

sealed class PairResult {
    data class Success(val token: String) : PairResult()
    data class InvalidCode(val remainingAttempts: Int) : PairResult()
    data class Locked(val retryAfterSeconds: Long) : PairResult()
}

class PairingManager(
    private val maxFailures: Int = 5,
    private val lockDurationMs: Long = 5 * 60 * 1000L,
    private val codeTtlMs: Long = 5 * 60 * 1000L,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val random = SecureRandom()
    private var currentCode: String = generateSixDigits()
    private var codeExpiresAt: Long = clock() + codeTtlMs
    private var failedAttempts: Int = 0
    private var lockedUntil: Long = 0L
    // 已配对 token 带过期时间（默认 30 天），过期自动失效，不再永不过期。
    private val validTokens = LinkedHashMap<String, Long>()

    @Synchronized
    fun getActiveCode(): Pair<String, Long> {
        val now = clock()
        if (now >= codeExpiresAt) {
            currentCode = generateSixDigits()
            codeExpiresAt = now + codeTtlMs
        }
        val remainingSec = ((codeExpiresAt - now) / 1000L).coerceAtLeast(0L)
        return currentCode to remainingSec
    }

    /**
     * 立即轮换出新配对码并返回（网页导入入口先选中、再生成新二维码时调用，
     * 使二维码快照配对码与电视屏幕显示码一致且有效期重新计时）。
     * 旧码随即失效；已配对 token 不受影响。
     */
    @Synchronized
    fun rotateCode(ttlMs: Long = codeTtlMs): Pair<String, Long> {
        currentCode = generateSixDigits()
        codeExpiresAt = clock() + ttlMs
        return currentCode to (ttlMs / 1000L)
    }

    /**
     * 把当前配对码有效期延到指定时刻（只延不缩），返回当前码与剩余秒数。
     * verifyAndPair 成功后服务端用此把新码对齐网页导入会话/同步令牌过期，
     * 保证屏幕码与二维码内 pairing 在整个会话内一致且可校验。
     */
    @Synchronized
    fun extendCurrentCodeUntil(expiresAtMs: Long): Pair<String, Long> {
        val now = clock()
        if (expiresAtMs > codeExpiresAt) codeExpiresAt = expiresAtMs
        return currentCode to ((codeExpiresAt - now) / 1000L).coerceAtLeast(0L)
    }

    @Synchronized
    fun verifyAndPair(inputCode: String): PairResult {
        val now = clock()
        if (now < lockedUntil) {
            val retrySec = ((lockedUntil - now + 999L) / 1000L).coerceAtLeast(1L)
            return PairResult.Locked(retrySec)
        }
        if (now >= codeExpiresAt) {
            currentCode = generateSixDigits()
            codeExpiresAt = now + codeTtlMs
        }
        val clean = inputCode.trim()
        val matched = clean.length == currentCode.length &&
            MessageDigest.isEqual(clean.toByteArray(Charsets.UTF_8), currentCode.toByteArray(Charsets.UTF_8))

        if (!matched) {
            failedAttempts++
            if (failedAttempts >= maxFailures) {
                lockedUntil = now + lockDurationMs
                failedAttempts = 0
                return PairResult.Locked(lockDurationMs / 1000L)
            }
            return PairResult.InvalidCode((maxFailures - failedAttempts).coerceAtLeast(0))
        }

        failedAttempts = 0
        currentCode = generateSixDigits()
        codeExpiresAt = now + codeTtlMs
        val token = generateToken()
        pruneExpiredTokens(now)
        validTokens[token] = now + TOKEN_TTL_MS
        if (validTokens.size > 16) {
            validTokens.remove(validTokens.keys.first())
        }
        return PairResult.Success(token)
    }

    @Synchronized
    fun isBearerAuthorized(authorizationHeader: String?): Boolean {
        if (authorizationHeader.isNullOrBlank()) return false
        if (!authorizationHeader.startsWith("Bearer ", ignoreCase = true)) return false
        val token = authorizationHeader.substring(7).trim()
        if (token.isEmpty()) return false
        val now = clock()
        pruneExpiredTokens(now)
        val tokenBytes = token.toByteArray(Charsets.UTF_8)
        return validTokens.keys.any { saved ->
            val savedBytes = saved.toByteArray(Charsets.UTF_8)
            savedBytes.size == tokenBytes.size && MessageDigest.isEqual(savedBytes, tokenBytes)
        }
    }

    /** 撤销某个已配对 token，撤销后立即失效。 */
    @Synchronized
    fun revokeToken(token: String) {
        validTokens.remove(token.trim())
    }

    private fun pruneExpiredTokens(now: Long) {
        val it = validTokens.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value <= now) it.remove()
        }
    }

    private fun generateSixDigits(): String = "%06d".format(random.nextInt(1_000_000))

    private fun generateToken(): String {
        val bytes = ByteArray(24).also { random.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }
    companion object {
        const val TOKEN_TTL_MS: Long = 30L * 24 * 60 * 60 * 1000
    }
}
