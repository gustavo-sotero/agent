package com.past9.phoneaos

import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.Completion
import com.past9.phoneaos.agent.KeyCheckResult
import com.past9.phoneaos.agent.LlmProvider
import com.past9.phoneaos.agent.ModelCatalog
import com.past9.phoneaos.agent.Msg
import com.past9.phoneaos.agent.ProviderCheckError
import com.past9.phoneaos.agent.ProviderException
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.checkProviderKey
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.ProviderConfig
import com.past9.phoneaos.data.ProviderConfigProblem
import com.past9.phoneaos.data.ProviderTransportProblem
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.data.providerTransportProblem
import com.past9.phoneaos.data.validate
import kotlinx.coroutines.runBlocking
import okio.ByteString
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The provider draft is validated before anything is written, the key check never touches settings, the model list is
 * authoritative, and one commit moves the key, provider, URL, model and mode together — or leaves the working setup
 * exactly as it was.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProviderConfigTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun store(): SettingsStore = SettingsStore(context = ctx, prefsOverride = ctx.getSharedPreferences("provider_test_settings", 0), secretsOverride = ctx.getSharedPreferences("provider_test_secrets", 0))

    private fun fakeProvider(calls: MutableList<String>, retired: String = "gemini-retired", default: String = "gemini-flash-latest") = object : LlmProvider {
        override val name = "fake"
        override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int): Completion {
            calls += model
            if (model == retired) throw ProviderException("gone", 404)
            if (model == "rejected") throw ProviderException("no", 401)
            return Completion(Msg.user("OK"), "end_turn")
        }
    }

    @Test fun keyLengthBoundaryIsEleven() {
        assertEquals(ProviderConfigProblem.KEY_TOO_SHORT, ProviderConfig(Provider.OPENAI, "1234567890").validate())
        assertNull(ProviderConfig(Provider.OPENAI, "12345678901").validate())
    }

    @Test fun customNeedsAnAddressAndAModel() {
        assertEquals(ProviderConfigProblem.BASE_URL_REQUIRED, ProviderConfig(Provider.CUSTOM, "12345678901", "", "", false).validate())
        assertEquals(ProviderConfigProblem.BASE_URL_REQUIRED, ProviderConfig(Provider.CUSTOM, "12345678901", " ", "m", false).validate())
        assertEquals(ProviderConfigProblem.MODEL_REQUIRED, ProviderConfig(Provider.CUSTOM, "12345678901", "https://box.example/v1", "", false).validate())
        assertNull(ProviderConfig(Provider.CUSTOM, "12345678901", "https://box.example/v1", "m", false).validate())
    }

    @Test fun plainHttpNeedsOptInExceptLoopback() {
        assertEquals(ProviderTransportProblem.NEEDS_OPT_IN, providerTransportProblem("http://box.example/v1", false))
        assertNull(providerTransportProblem("http://box.example/v1", true))
        assertNull(providerTransportProblem("http://127.0.0.1:1234/v1", false))
        assertNull(providerTransportProblem("http://localhost:1234/v1", false))
        assertEquals(ProviderTransportProblem.NOT_HTTPS, providerTransportProblem("box.example/v1", false))
        assertEquals(ProviderConfigProblem.HTTP_OPT_IN_REQUIRED,
            ProviderConfig(Provider.CUSTOM, "12345678901", "http://box.example/v1", "m", false).validate())
    }

    @Test fun invalidCommitLeavesThePreviousConfigurationUntouched() {
        val store = store()
        store.commitProviderConfig(ProviderConfig(Provider.OPENAI, "12345678901", model = "gpt-5"), "gpt-5")
        val before = store.state.value
        val bad = ProviderConfig(Provider.CUSTOM, "12345678901", "", "", false)
        assertEquals(ProviderConfigProblem.BASE_URL_REQUIRED, bad.validate())
        assertThrows(IllegalArgumentException::class.java) { store.commitProviderConfig(bad, "") }
        assertEquals(before, store.state.value)
    }

    @Test fun retiredModelReturnsTheTestedDefaultWithoutWritingSettings() = runBlocking {
        val store = store()
        store.commitProviderConfig(ProviderConfig(Provider.GEMINI, "12345678901", model = "old-model"), "old-model")
        val calls = mutableListOf<String>()
        val result = checkProviderKey(
            ProviderConfig(Provider.GEMINI, "12345678901", model = "gemini-retired"),
            { _, _, _, _ -> fakeProvider(calls) },
            message = { error, detail -> "$error:$detail" },
        )
        assertEquals(KeyCheckResult.Success("gemini-flash-latest"), result)
        assertEquals(listOf("gemini-retired", "gemini-flash-latest"), calls)
        assertEquals("old-model", store.state.value.model)
    }

    @Test fun rejectedKeyIsNotARejectionOfTheSavedConfiguration() = runBlocking {
        val result = checkProviderKey(
            ProviderConfig(Provider.OPENAI, "12345678901", model = "rejected"),
            { _, _, _, _ -> fakeProvider(mutableListOf()) },
            message = { error, detail -> "$error:$detail" },
        )
        assertTrue(result is KeyCheckResult.Failure)
        assertEquals(ProviderCheckError.REJECTED, (result as KeyCheckResult.Failure).error)
    }

    @Test fun sameProviderKeyRotationCommitsTheNewKeyAndModelTogether() {
        val store = store()
        store.commitProviderConfig(ProviderConfig(Provider.OPENAI, "old-key-12345", model = "old"), "old")
        store.commitProviderConfig(ProviderConfig(Provider.OPENAI, "new-key-12345", model = "new"), "new")
        assertEquals("new-key-12345", store.apiKey(Provider.OPENAI))
        assertEquals("new", store.state.value.model)
        assertEquals(PowerMode.API_KEY, store.state.value.mode)
    }

    @Test fun aFailedPlainCommitRestoresTheOldKeyAndConfiguration() {
        val prefs = ctx.getSharedPreferences("provider_fail_settings", 0)
        val secrets = ctx.getSharedPreferences("provider_fail_secrets", 0)
        val good = SettingsStore(context = ctx, prefsOverride = prefs, secretsOverride = secrets)
        good.commitProviderConfig(ProviderConfig(Provider.OPENAI, "old-key-12345", model = "old"), "old")
        val failing = SettingsStore(context = ctx, prefsOverride = FailingPlainPrefs(prefs), secretsOverride = secrets)
        assertThrows(IllegalStateException::class.java) {
            failing.commitProviderConfig(ProviderConfig(Provider.OPENAI, "new-key-12345", model = "new"), "new")
        }
        assertEquals("old-key-12345", failing.apiKey(Provider.OPENAI))
        assertEquals("old", failing.state.value.model)
        assertEquals(Provider.OPENAI, failing.state.value.provider)
        assertEquals(PowerMode.API_KEY, failing.state.value.mode)
    }

    @Test fun modelListFailureThrowsAndEmptyStaysEmpty() = runBlocking {
        val server = MockWebServer(); server.start()
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":"boom"}"""))
        val thrown = runCatching { ModelCatalog.forKey(ctx, Provider.OPENAI, "12345678901", server.url("/v1").toString(), false) }.exceptionOrNull()
        assertTrue(thrown is ProviderException)
        server.enqueue(MockResponse().setBody("""{"data":[]}"""))
        assertTrue(ModelCatalog.forKey(ctx, Provider.OPENAI, "12345678901", server.url("/v1").toString(), false).isEmpty())
        server.shutdown()
    }

    @Test fun modelListEnrichesOnlySuccessfulProviderRows() = runBlocking {
        val server = MockWebServer(); server.start()
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"box/one"}]}"""))
        val rows = ModelCatalog.forKey(ctx, Provider.OPENAI, "12345678901", server.url("/v1").toString(), false)
        assertEquals(listOf("box/one"), rows.map { it.id })
        server.shutdown()
    }

    /** A plain-preferences wrapper whose editor never writes: the failure a half-finished commit must undo. */
    private class FailingPlainPrefs(private val real: SharedPreferences) : SharedPreferences by real {
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val e = real.edit()
            override fun putString(key: String?, value: String?) = apply { e.putString(key, value) }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { e.putStringSet(key, values) }
            override fun putInt(key: String?, value: Int) = apply { e.putInt(key, value) }
            override fun putLong(key: String?, value: Long) = apply { e.putLong(key, value) }
            override fun putFloat(key: String?, value: Float) = apply { e.putFloat(key, value) }
            override fun putBoolean(key: String?, value: Boolean) = apply { e.putBoolean(key, value) }
            override fun remove(key: String?) = apply { e.remove(key) }
            override fun clear() = apply { e.clear() }
            override fun commit(): Boolean = false
            override fun apply() {}
        }
    }
}
