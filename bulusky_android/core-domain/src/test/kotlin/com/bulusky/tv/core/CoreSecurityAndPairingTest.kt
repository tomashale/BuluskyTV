package com.bulusky.tv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreSecurityAndPairingTest {

    @Test
    fun pbkdf2HashAndVerifySuccess() {
        val hash = SecurityUtils.hashPassword("2580")
        assertTrue(hash.startsWith("pbkdf2_sha256$120000$"))
        assertTrue(SecurityUtils.verifyPassword("2580", hash))
        assertFalse(SecurityUtils.verifyPassword("0000", hash))
    }

    @Test
    fun pbkdf2UsesRandomSalt() {
        val h1 = SecurityUtils.hashPassword("1234")
        val h2 = SecurityUtils.hashPassword("1234")
        assertNotEquals(h1, h2)
        assertTrue(SecurityUtils.verifyPassword("1234", h1))
        assertTrue(SecurityUtils.verifyPassword("1234", h2))
    }

    @Test
    fun verifyRejectsMalformedOrEmptyHash() {
        assertFalse(SecurityUtils.verifyPassword("", "pbkdf2_sha256$120000$aa$bb"))
        assertFalse(SecurityUtils.verifyPassword("1234", null))
        assertFalse(SecurityUtils.verifyPassword("1234", "md5$1234"))
    }

    @Test
    fun redactUrlMasksCredentialsAndTokens() {
        val raw = "http://alice:secret@iptv.example.com/live/user1/pass2/101.ts?token=abc123&password=xyz"
        val safe = SecurityUtils.redactUrl(raw)
        assertFalse(safe.contains("alice"))
        assertFalse(safe.contains("secret"))
        assertFalse(safe.contains("abc123"))
        assertFalse(safe.contains("xyz"))
        assertTrue(safe.contains("://***:***@"))
    }

    @Test
    fun pairingSuccessIssuesValidBearerToken() {
        var now = 1_000_000L
        val mgr = PairingManager(clock = { now })
        val (code, ttl) = mgr.getActiveCode()
        assertEquals(6, code.length)
        assertTrue(ttl > 0)

        val res = mgr.verifyAndPair(code)
        assertTrue(res is PairResult.Success)
        val token = (res as PairResult.Success).token
        assertTrue(mgr.isBearerAuthorized("Bearer $token"))
        assertFalse(mgr.isBearerAuthorized("Bearer invalid_token"))
        assertFalse(mgr.isBearerAuthorized(null))
    }

    @Test
    fun pairingLocksOutAfterFiveFailures() {
        var now = 1_000_000L
        val mgr = PairingManager(maxFailures = 5, lockDurationMs = 60_000L, clock = { now })
        val (code, _) = mgr.getActiveCode()
        val wrong = if (code == "000000") "999999" else "000000"

        for (i in 1..4) {
            val r = mgr.verifyAndPair(wrong)
            assertTrue(r is PairResult.InvalidCode)
            assertEquals(5 - i, (r as PairResult.InvalidCode).remainingAttempts)
        }
        val locked = mgr.verifyAndPair(wrong)
        assertTrue(locked is PairResult.Locked)

        // Even correct code is rejected during lockout
        val stillLocked = mgr.verifyAndPair(code)
        assertTrue(stillLocked is PairResult.Locked)

        // Unlocks after lockDurationMs
        now += 61_000L
        val (newCode, _) = mgr.getActiveCode()
        assertTrue(mgr.verifyAndPair(newCode) is PairResult.Success)
    }
}