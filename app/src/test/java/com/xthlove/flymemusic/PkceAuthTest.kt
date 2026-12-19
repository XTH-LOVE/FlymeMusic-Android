package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.PkceAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 登录深链 PKCE/state 绑定纯逻辑测试（防 Login CSRF）。 */
class PkceAuthTest {

    @Test
    fun challengeIsRfc7636Vector() {
        // RFC 7636 附录 B 示例向量
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            PkceAuth.challengeOf(verifier),
        )
    }

    @Test
    fun verifierAndStateAreRandomAndUrlSafe() {
        val a = PkceAuth.newVerifier()
        val b = PkceAuth.newVerifier()
        assertNotEquals(a, b)
        assertTrue(a.length in 43..128)
        assertTrue(a.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        val state = PkceAuth.newState()
        assertTrue(state.length >= 32)
        assertTrue(state.all { it.isLetterOrDigit() || it == '-' || it == '_' })
    }

    @Test
    fun pendingExpiresAfterTtl() {
        val now = 1_000_000_000L
        assertTrue(PkceAuth.pendingValid(now, "a@b.com", now))
        assertTrue(
            PkceAuth.pendingValid(
                now, "a@b.com", now + PkceAuth.PENDING_TTL_MS,
            ),
        )
        assertFalse(
            PkceAuth.pendingValid(
                now, "a@b.com", now + PkceAuth.PENDING_TTL_MS + 1,
            ),
        )
        assertFalse(PkceAuth.pendingValid(now, "", now))
        assertFalse(PkceAuth.pendingValid(now + 1000, "a@b.com", now))
    }
}
