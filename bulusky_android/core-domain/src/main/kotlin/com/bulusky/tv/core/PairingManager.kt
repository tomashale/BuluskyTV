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
    private val validTokens = LinkedHashSet<String>()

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
        validTokens.add(token)
        if (validTokens.size > 16) {
            validTokens.remove(validTokens.first())
        }
        return PairResult.Success(token)
    }

    @Synchronized
    fun isBearerAuthorized(authorizationHeader: String?): Boolean {
        if (authorizationHeader.isNullOrBlank()) return false
        if (!authorizationHeader.startsWith("Bearer ", ignoreCase = true)) return false
        val token = authorizationHeader.substring(7).trim()
        if (token.isEmpty()) return false
        val tokenBytes = token.toByteArray(Charsets.UTF_8)
        return validTokens.any { saved ->
            val savedBytes = saved.toByteArray(Charsets.UTF_8)
            savedBytes.size == tokenBytes.size && MessageDigest.isEqual(savedBytes, tokenBytes)
        }
    }

    private fun generateSixDigits(): String = "%06d".format(random.nextInt(1_000_000))

    private fun generateToken(): String {
        val bytes = ByteArray(24).also { random.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }
}