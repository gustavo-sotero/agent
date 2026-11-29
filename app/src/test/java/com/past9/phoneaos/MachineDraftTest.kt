package com.past9.phoneaos

import com.past9.phoneaos.machines.Machine
import com.past9.phoneaos.machines.MachineAuth
import com.past9.phoneaos.machines.MachineAbout
import com.past9.phoneaos.machines.MachineCredentialBlob
import com.past9.phoneaos.machines.MachineDraft
import com.past9.phoneaos.machines.MachineField
import com.past9.phoneaos.machines.MachineTestResult
import com.past9.phoneaos.machines.MachineValidation
import com.past9.phoneaos.machines.MachineValidationError
import com.past9.phoneaos.machines.GeneratedKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure machine draft rules: host normalization, duplicate endpoints, auth transitions, and masking. */
class MachineDraftTest {
    private fun draft(
        id: String = "new", host: String = "server.example.com", port: Int = 22, user: String = "deploy",
        auth: MachineAuth = MachineAuth.PASSWORD, password: String? = "hunter2", key: String? = null,
        saved: Boolean = false,
    ) = MachineDraft(id, "box", host, port, user, auth, password = password, privateKey = key, savedSecretAvailable = saved)

    private fun invalid(d: MachineDraft, others: List<Machine> = emptyList()) =
        (d.validate(others) as? MachineValidation.Invalid)

    @Test fun hostNormalizationAcceptsDnsIpv4AndIpv6WithoutDnsLookup() {
        assertEquals("server.example.com", MachineDraft.normalizeHost(" Server.Example.COM. "))
        assertEquals("localhost", MachineDraft.normalizeHost("localhost"))
        assertEquals("192.168.1.20", MachineDraft.normalizeHost("192.168.1.20"))
        assertEquals("::1", MachineDraft.normalizeHost("[::1]"))
        assertEquals("2001:db8::1", MachineDraft.normalizeHost("[2001:DB8::1]"))
    }

    @Test fun invalidHostNeverTestsOrPersists() {
        for (bad in listOf("https://host/path", "host/path", "user@host", "host name", "999.1.1.1", "-bad-.com", "::1", "[zz::1]")) {
            assertNull("$bad must not normalize", MachineDraft.normalizeHost(bad))
            assertEquals(MachineValidationError.HOST_INVALID, invalid(draft(host = bad))?.reason)
        }
        assertEquals(MachineValidationError.HOST_REQUIRED, invalid(draft(host = "   "))?.reason)
    }

    @Test fun duplicateEndpointNeverTestsOrPersists() {
        val existing = Machine("b2", "Other", "server.example.com", 22, "root")
        val duplicate = draft(host = "SERVER.Example.COM.", port = 22)
        val bad = invalid(duplicate, listOf(existing))
        assertEquals(MachineField.ENDPOINT, bad?.field)
        assertEquals(MachineValidationError.ENDPOINT_DUPLICATE, bad?.reason)
        // The machine being edited is excluded from its own duplicate check.
        assertEquals(MachineValidation.Valid, draft(id = "b2", host = "server.example.com").validate(listOf(existing)))
        assertEquals(MachineValidation.Valid, draft(host = "server.example.com", port = 2222).validate(listOf(existing)))
    }

    @Test fun portMustBe1To65535AndUserIsRequired() {
        assertEquals(MachineValidationError.PORT_INVALID, invalid(draft(port = 0))?.reason)
        assertEquals(MachineValidationError.PORT_INVALID, invalid(draft(port = 65_536))?.reason)
        assertEquals(MachineValidationError.USER_REQUIRED, invalid(draft(user = "  "))?.reason)
    }

    @Test fun authSwitchWithoutReplacementSecretCannotTest() {
        // The saved-secret flag is keyed to the auth being asked for: a stale password is never a saved key.
        assertEquals(MachineValidationError.SECRET_REQUIRED, invalid(draft(auth = MachineAuth.KEY, password = null, key = null, saved = false))?.reason)
        assertEquals(MachineValidationError.SECRET_REQUIRED, invalid(draft(auth = MachineAuth.PASSWORD, password = "  ", saved = false))?.reason)
        assertEquals(MachineValidation.Valid, draft(auth = MachineAuth.KEY, password = null, key = "-----BEGIN OPENSSH PRIVATE KEY-----").validate(emptyList()))
        assertEquals(MachineValidation.Valid, draft(auth = MachineAuth.NEW_KEY, password = null).validate(emptyList()))
    }

    @Test fun savedSameAuthSecretMakesTestPossible() {
        assertEquals(MachineValidation.Valid, draft(password = null, saved = true).validate(emptyList()))
    }

    @Test fun draftToStringDoesNotContainSecrets() {
        val d = MachineDraft("id", "box", "host.example.com", 22, "u", MachineAuth.KEY,
            password = "hunter2", privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nAAA\n-----END OPENSSH PRIVATE KEY-----", passphrase = "secret-pass")
        val text = d.toString()
        listOf("hunter2", "AAA", "secret-pass").forEach { assertFalse(text, text.contains(it)) }
        assertTrue(text.contains("host.example.com"))
    }

    @Test fun secretBearingTypesMaskToString() {
        val key = GeneratedKey("-----BEGIN OPENSSH PRIVATE KEY-----\nPRIVATE", "ssh-ed25519 AAAA public")
        assertEquals("GeneratedKey(publicKey=ssh-ed25519 AAAA public)", key.toString())
        val blob = MachineCredentialBlob(1, "ptr", "m1", "hunter2", "PRIVATE", "pass")
        val text = blob.toString()
        listOf("hunter2", "PRIVATE", "pass").forEach { assertFalse(text, text.contains(it)) }
    }

    @Test fun successfulProbeBecomesTheMachineAndPinsItsKey() {
        val d = draft(host = "Server.Example.com", user = " deploy ")
        val success = MachineTestResult.Success("Linux 6.8 · 16 cores", "SHA256:seen", 1_000L, 250L)
        val m = d.toMachine(success)
        assertEquals("server.example.com", m.host)
        assertEquals("deploy", m.user)
        assertEquals("SHA256:seen", m.hostKey)
        assertEquals("Linux 6.8 · 16 cores", m.about)
        assertEquals("box", m.name)
    }

    @Test fun aboutParsesCoresAndKeepsUnknownText() {
        assertEquals(MachineAbout("Linux 6.8", 16), MachineAbout.parse("Linux 6.8 · 16 cores"))
        assertEquals(MachineAbout("Windows 11", 8), MachineAbout.parse("Windows 11 · 8 cores"))
        assertEquals(MachineAbout("something else", null), MachineAbout.parse("something else"))
    }
}
