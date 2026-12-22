package com.bulusky.tv.data

import android.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Defensive API request signing (HMAC-SHA256) and response decryption (AES-256-GCM).
 * Keys must be injected at runtime from secure storage or backend exchange; never hardcode secrets.
 */
object ApiSecurityClient {
    private const val HMAC_ALGO = "HmacSHA256"
    private const val AES_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    data class AuthHeaders(
        val timestamp: String,
        val nonce: String,
        val signature: String
    ) {
        fun asMap(): Map<String, String> = mapOf(
            "X-Timestamp" to timestamp,
            "X-Nonce" to nonce,
            "X-Signature" to signature
        )
    }

    fun signRequest(
        method: String,
        path: String,
        hmacSecret: ByteArray
    ): AuthHeaders {
        val timestamp = (System.currentTimeMillis() / 1000L).toString()
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val canonical = "${method.uppercase()}\n$path\n$timestamp\n$nonce"

        val mac = Mac.getInstance(HMAC_ALGO).apply {
            init(SecretKeySpec(hmacSecret, HMAC_ALGO))
        }
        val sigBytes = mac.doFinal(canonical.toByteArray(Charsets.UTF_8))
        val sigHex = sigBytes.joinToString("") { "%02x".format(it) }

        return AuthHeaders(timestamp, nonce, sigHex)
    }

    fun decryptJson(
        ivBase64: String,
        dataBase64: String,
        aesKey32: ByteArray
    ): String {
        require(aesKey32.size == 32) { "AES-256 key must be exactly 32 bytes" }
        val iv = Base64.decode(ivBase64, Base64.NO_WRAP)
        val cipherBytes = Base64.decode(dataBase64, Base64.NO_WRAP)

        val cipher = Cipher.getInstance(AES_TRANSFORMATION).apply {
            init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(aesKey32, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
        }
        return String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
    }
}
