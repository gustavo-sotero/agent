package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.vault.LocalVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalVaultTest {
    private lateinit var settings: SettingsStore
    private lateinit var vault: LocalVault

    @Before fun setUp() {
        settings = SettingsStore(ApplicationProvider.getApplicationContext()); settings.resetAll()
        vault = LocalVault(settings) { 1_700_000_000_000L }
    }

    @Test fun metadataNeverContainsSecretAndCardDataIsRefused() {
        val secret = "canary-secret-xyz"
        val m = vault.put("Bank login", "https://bank.example.com/login", "login", secret).getOrThrow()
        assertEquals("https://bank.example.com", m.origin)
        val listed = vault.list().toString()
        assertFalse(listed.contains(secret))
        assertTrue(vault.put("Card", "https://shop.example.com", "card", "4111").isFailure)
        assertTrue(vault.put("Bad", "javascript:alert(1)", "login", "x").isFailure)
    }

    @Test fun fillRequiresExactHostAndFirstUseConsent() {
        val secret = "canary-secret-123"
        val m = vault.put("Mail", "https://mail.example.com", "login", secret).getOrThrow()
        assertNull("substring host never matches", vault.secretForFill(m.id, "https://evil-mail.example.com.attacker.test", true))
        assertNull("suffix attack never matches", vault.secretForFill(m.id, "https://notmail.example.com", true))
        assertNull("first use needs explicit consent", vault.secretForFill(m.id, "https://mail.example.com", confirmed = false))
        assertEquals(secret, vault.secretForFill(m.id, "https://mail.example.com", confirmed = true))
        assertTrue(vault.hasConsent("https://mail.example.com/path"))
        assertEquals(secret, vault.secretForFill(m.id, "https://MAIL.example.com/", confirmed = false))
        // Origin includes the scheme and non-default port, and consent is per exact origin.
        assertNull("other scheme never matches", vault.secretForFill(m.id, "http://mail.example.com", confirmed = true))
        assertNull("other port never matches", vault.secretForFill(m.id, "https://mail.example.com:8443", confirmed = true))
        assertFalse("consent is not shared with http", vault.hasConsent("http://mail.example.com"))
        val p = vault.put("Port", "https://mail.example.com:8443", "login", "port-secret").getOrThrow()
        assertEquals("https://mail.example.com:8443", p.origin)
        assertNull("port mismatch never matches", vault.secretForFill(p.id, "https://mail.example.com", confirmed = true))
        assertFalse("other port has its own consent", vault.hasConsent("https://mail.example.com:8443"))
        assertEquals("port-secret", vault.secretForFill(p.id, "https://mail.example.com:8443", confirmed = true))
        assertTrue(vault.hasConsent("https://mail.example.com:8443"))
        assertFalse("consent is per exact origin", vault.hasConsent("https://mail.example.com:9443"))
        assertEquals("https://mail.example.com", LocalVault.originOf("HTTPS://MAIL.EXAMPLE.COM.:443/login?q=1"))
        assertNull("userinfo is refused", LocalVault.originOf("https://user:pass@mail.example.com"))
    }

    @Test fun totpIsBornOnPhoneAndRevokeDeletesEverything() {
        val m = vault.put("TOTP", "https://login.example.com", "totp", "JBSWY3DPEHPK3PXP").getOrThrow()
        val code = vault.totp(m.id)
        assertNotNull(code); assertEquals(6, code!!.length)
        // Dynamic truncation masks the sign bit (RFC 4226): codes stay six digits across counters.
        for (period in 0 until 200) {
            val c = vault.totp(m.id, 30_000L * period)
            assertNotNull(c); assertTrue("counter $period produced $c", c!!.matches(Regex("\\d{6}")))
        }
        val rfc = vault.put("RFC", "https://login.example.com", "totp", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ").getOrThrow()
        assertEquals("287082", vault.totp(rfc.id, 59_000L))
        assertEquals(code, vault.totp(m.id, 1_700_000_005_000L))
        assertTrue(vault.totp(m.id, 1_700_000_030_000L) != code || vault.totp(m.id, 1_700_000_031_000L) != code)
        assertTrue(vault.revoke(m.id))
        assertNull(vault.secretForFill(m.id, "https://login.example.com", true))
        assertTrue(vault.revoke(rfc.id))
        assertTrue(vault.list().isEmpty())
    }
}
