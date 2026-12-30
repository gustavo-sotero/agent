package com.past9.phoneaos.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.past9.phoneaos.BuildConfig
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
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
import java.io.File

/**
 * Pins the optional Firebase build seam without ever contacting FCM: normal builds compile only
 * PushProvider/NoopPushProvider and keep the periodic fallback; no Firebase imports live in main.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FcmOptionalBuildTest {
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private class FakeProvider : PushProvider {
        var registered = 0
        var cleared = 0
        var wakes = 0
        var initialized = 0
        var tokenValue: String? = "fake-token"
        override fun register(context: Context) { registered++ }
        override fun clear(context: Context) { cleared++ }
        override fun onSyncWake(context: Context) { wakes++ }
        override fun initialize(context: Context): Boolean { initialized++; return true }
        override suspend fun token(context: Context): String? = tokenValue
    }

    @Before fun setUp() {
        FirebaseConfig.reset()
        PushProviderHolder.reset()
        server = MockWebServer().also { it.start() }
        settings = SettingsStore(ctx).apply { resetAll() }
    }

    @After fun tearDown() {
        FirebaseConfig.reset()
        PushProviderHolder.reset()
        server.shutdown()
        settings.resetAll()
    }

    @Test fun normalBuildWithoutPropsUsesNoopProviderAndHasNoFirebaseReferencesInMain() {
        if (!BuildConfig.FIREBASE_ENABLED) {
            assertFalse(BuildConfig.FIREBASE_ENABLED)
            assertTrue("default build must use NoopPushProvider", PushProviderHolder.provider is NoopPushProvider)
            assertFalse("noop provider is not configured", FirebaseConfig.configured)
            val noop = PushProviderHolder.provider
            noop.register(ctx)
            noop.clear(ctx)
            noop.onSyncWake(ctx)
            assertFalse(noop.initialize(ctx))
            assertNull(runBlocking { noop.token(ctx) })
        } else {
            assertFalse("with all four properties the provider is not Noop", PushProviderHolder.provider is NoopPushProvider)
        }

        val mainRoot = listOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
        assertNotNull("main source root must be locatable", mainRoot)
        val forbidden = listOf("com.google.firebase", "FirebaseMessaging", "FirebaseApp", "FirebaseOptions")
        mainRoot!!.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            val text = f.readText()
            forbidden.forEach { token ->
                assertFalse("${f.path} must not reference $token", text.contains(token))
            }
        }
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.isFile }
        val manifestText = manifest.readText()
        assertFalse("main manifest must not declare PushWakeService", manifestText.contains("PushWakeService"))
        assertFalse("main manifest must not declare FCM intent action", manifestText.contains("com.google.firebase.MESSAGING_EVENT"))
        val firebaseManifest = listOf(File("src/firebase/AndroidManifest.xml"), File("app/src/firebase/AndroidManifest.xml")).first { it.isFile }
        assertTrue(firebaseManifest.readText().contains("PushWakeService"))
    }

    @Test fun providerLifecycleHooksAndFallbackRemainFunctional() {
        val fake = FakeProvider()
        PushProviderHolder.provider = fake
        FirebaseConfig.testOverride = true
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "me@example.test", "tok")

        var calls = 0
        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":true}"""))
        assertTrue(runBlocking { PushRegistration.refresh(ctx, ServerLink(settings), fetchToken = { calls++; "fake-token" }) })
        assertEquals(1, calls)
        assertEquals("refresh asks the provider to register", 1, fake.registered)
        assertEquals("fake-token", PushRegistration.lastSent(ctx))

        PushWakeHandler.onWake(ctx)
        assertEquals(1, fake.wakes)

        server.enqueue(MockResponse().setBody("""{"ok":true,"updated":true,"hasToken":false}"""))
        ServerLink(settings).signOut(ctx)
        server.takeRequest() // push token clear request
        assertEquals("sign-out asks the provider to clear", 1, fake.cleared)
        assertNull(PushTokenStore(settings).token)
        assertNull(PushRegistration.lastSent(ctx))

        // Without FCM configured (normal build or failed init), the periodic fallback is scheduled while signed in.
        runCatching { WorkManager.initialize(ctx, Configuration.Builder().build()) }
        FirebaseConfig.testOverride = false
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "me@example.test", "tok")
        CommandWakeWork.cancelFallback(ctx)
        PushWakeHandler.ensureFallback(ctx)
        val manager = WorkManager.getInstance(ctx)
        fun enqueued() = manager.getWorkInfosForUniqueWork(CommandWakeWork.FALLBACK).get().any { it.state == WorkInfo.State.ENQUEUED }
        assertTrue("fallback must be scheduled while signed in without Firebase", enqueued())
        assertTrue(CommandWakeWork.shouldRunFallback(ctx))
        ServerLink(settings).signOut()
        assertFalse("sign-out cancels fallback", enqueued())
    }

    @Test fun firebaseConfigFailsClosedWhenBuildDisabledOrInitFails() {
        FirebaseConfig.reset()
        if (!BuildConfig.FIREBASE_ENABLED) {
            assertFalse(FirebaseConfig.initialize(ctx))
            assertFalse(FirebaseConfig.configured)
            assertFalse(FirebaseConfig.initialized)
        }
        FirebaseConfig.testOverride = true
        FirebaseConfig.testInitialize = { error("boom") }
        assertFalse(FirebaseConfig.initialize(ctx))
        assertFalse(FirebaseConfig.configured)
        assertFalse(FirebaseConfig.initialized)
    }
}
