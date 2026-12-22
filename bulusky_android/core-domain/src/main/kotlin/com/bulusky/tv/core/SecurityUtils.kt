package com.bulusky.tv.core

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object SecurityUtils {
    private const val ITERATIONS = 120_000
    private const val KEY_LENGTH_BITS = 256
    private val random = SecureRandom()

    fun hashPassword(password: String): String {
        require(password.isNotEmpty()) { "Password must not be empty." }
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_LENGTH_BITS)
        val hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return "pbkdf2_sha256\$$ITERATIONS\$${salt.toHex()}\$${hash.toHex()}"
    }

    fun verifyPassword(password: String, storedHash: String?): Boolean {
        if (password.isEmpty() || storedHash.isNullOrBlank()) return false
        val parts = storedHash.split("$")
        if (parts.size != 4 || parts[0] != "pbkdf2_sha256") return false
        val iterations = parts[1].toIntOrNull() ?: return false
        val salt = parts[2].hexToBytes() ?: return false
        val expected = parts[3].hexToBytes() ?: return false
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, expected.size * 8)
        val actual = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return MessageDigest.isEqual(actual, expected)
    }

    fun redactUrl(rawUrl: String): String {
        if (rawUrl.isBlank()) return ""
        return rawUrl
            .replace(Regex("://[^@/\\s]+@"), "://***:***@")
            .replace(Regex("(/(?:live|movie|series)/)[^/]+/[^/]+/", RegexOption.IGNORE_CASE), "$1***/***/")
            .replace(Regex("(?i)(password|pass|pwd|token|auth|key|sig|username|user)=[^&\\s]+"), "$1=***")
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.hexToBytes(): ByteArray? {
        if (length % 2 != 0) return null
        return runCatching {
            chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }.getOrNull()
    }
}
