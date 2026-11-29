package com.past9.phoneaos

import com.past9.phoneaos.connections.PendingAuth
import com.past9.phoneaos.connections.PendingAuthStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The short PendingAuth contract: expiry and HTTPS validity are decided in one place. */
class PendingAuthTest {
    @Test fun expiredPendingAuthCannotResume() {
        val now = 1_800_000_000_000L
        val p = PendingAuth("ca_1", "gmail", "https://connect.example/oauth", now, now + PendingAuthStore.TTL_MS)
        assertEquals("https://connect.example/oauth", PendingAuthStore({ null }, {}).resumeUrl(p, now + PendingAuthStore.TTL_MS - 1))
        assertNull(PendingAuthStore({ null }, {}).resumeUrl(p, now + PendingAuthStore.TTL_MS))
        assertNull(PendingAuthStore({ null }, {}).resumeUrl(p.copy(redirectUrl = "http://insecure.example/x"), now))
    }
}
