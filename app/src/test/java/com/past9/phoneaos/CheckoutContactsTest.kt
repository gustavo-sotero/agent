package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.checkout.CheckoutContact
import com.past9.phoneaos.checkout.CheckoutContacts
import com.past9.phoneaos.data.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckoutContactsTest {
    private lateinit var ctx: Context
    private lateinit var settings: SettingsStore
    private val canary = "4111111111111111"

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(ctx)
        settings.resetAll()
    }

    @Test fun saveLoadAndClearRoundTripThroughEncryptedStorage() {
        val contact = CheckoutContact(
            name = "Ana Silva", email = "ana@example.test", phone = "+55 11 99999-0000",
            addressLine1 = "Rua A, 10", addressLine2 = "Apto 2", city = "São Paulo",
            state = "SP", postalCode = "01000-000", country = "BR",
        )
        val saved = CheckoutContacts.save(settings, contact)
        assertEquals(contact, saved)
        // A new SettingsStore, as after process death, reads the same encrypted document.
        val reloaded = CheckoutContacts.load(SettingsStore(ctx))
        assertEquals(contact, reloaded)
        assertEquals(contact, CheckoutContact.fromSettings(SettingsStore(ctx)))

        val rawSecret = settings.secret(CheckoutContacts.SECRET_KEY).orEmpty()
        assertTrue(rawSecret.contains("Ana Silva"))
        assertFalse("contact JSON must not live in plain settings extras", settings.extra(CheckoutContacts.SECRET_KEY).orEmpty().contains("Ana Silva"))
        val plain = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).all.values.joinToString(" ")
        assertFalse(plain.contains("Ana Silva"))
        assertFalse(plain.contains("ana@example.test"))
        assertFalse(plain.contains("Rua A"))

        CheckoutContacts.clear(settings)
        assertNull(settings.secret(CheckoutContacts.SECRET_KEY))
        val cleared = CheckoutContacts.load(SettingsStore(ctx))
        assertEquals("", cleared.name)
        assertEquals("", cleared.email)
        assertEquals("", cleared.phone)
        assertEquals("", cleared.addressLine1)
        assertFalse(CheckoutContacts.load(settings).safeValues().isNotEmpty())
    }

    @Test fun cardLikeValuesAndUnknownCardFieldsAreNeverStoredAndNoCardFieldsExist() {
        val withCardLike = CheckoutContact(
            name = "Ana $canary", email = canary, phone = "+55 11 99999-0000",
            city = "São Paulo", addressLine1 = "Rua A, 10",
        )
        val saved = CheckoutContacts.save(settings, withCardLike)
        assertEquals("", saved.name)
        assertEquals("", saved.email)
        assertEquals("+55 11 99999-0000", saved.phone)
        assertEquals("São Paulo", saved.city)
        val raw = settings.secret(CheckoutContacts.SECRET_KEY).orEmpty()
        assertFalse(raw.contains(canary))
        assertFalse(raw.contains("pan", ignoreCase = true))
        assertFalse(raw.contains("cvv", ignoreCase = true))
        assertFalse(raw.contains("cvc", ignoreCase = true))
        // Only the allowlisted non-card fields exist in the encrypted document.
        val keys = org.json.JSONObject(raw).keys().asSequence().toSet()
        assertEquals(CheckoutContact.FIELDS.toSet(), keys)
        val other = CheckoutContact(name = "Ana", email = canary, phone = "+55 11 99999-0000", addressLine1 = "Rua A, 10", city = "São Paulo")
        assertEquals(setOf(CheckoutContact.NAME, CheckoutContact.PHONE, CheckoutContact.ADDRESS_LINE1, CheckoutContact.CITY), other.safeValues().keys)
    }

    @Test fun legacyPlainExtrasStillLoadButOldSecretFieldKeysAreNeverRead() {
        settings.setUserName("Ana")
        settings.setExtra("checkout_contact_email", "ana@example.test")
        settings.setExtra("checkout_address_line1", "Rua A, 10")
        settings.setExtra("checkout_city", "São Paulo")
        settings.setSecret("checkout_contact_phone", "+55 11 99999-0000")
        val contact = CheckoutContacts.load(settings)
        assertEquals("Ana", contact.name)
        assertEquals("ana@example.test", contact.email)
        assertEquals("Rua A, 10", contact.addressLine1)
        assertEquals("São Paulo", contact.city)
        assertEquals("old secret field key is never read", "", contact.phone)

        CheckoutContacts.clear(settings)
        assertEquals("", CheckoutContacts.load(settings).email)
        assertNull(settings.extra("checkout_contact_email"))
        assertEquals("", CheckoutContact.fromSettings(settings).email)
    }
}
