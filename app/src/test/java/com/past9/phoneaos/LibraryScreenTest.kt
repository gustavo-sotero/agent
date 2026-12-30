package com.past9.phoneaos

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.LibraryActions
import com.past9.phoneaos.ui.screens.LibraryOriginUsageView
import com.past9.phoneaos.ui.screens.LibraryQueueView
import com.past9.phoneaos.ui.screens.LibraryScreen
import com.past9.phoneaos.ui.screens.LibraryShareView
import com.past9.phoneaos.ui.screens.LibraryState
import com.past9.phoneaos.ui.screens.LibraryUsageView
import com.past9.phoneaos.ui.screens.parseLibraryShares
import com.past9.phoneaos.ui.screens.parseLibraryUsage
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Library app-side queues, camera/picker entries, usage/purge and share cards. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h8000dp-mdpi")
class LibraryScreenTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private fun s(id: Int, vararg args: Any): String = ctx.getString(id, *args)

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun queueCardShowsPendingFailedAndActionsIncludingCameraPicker() {
        var retried = 0; var cleared = 0; var removed: String? = null; var refreshed = 0
        var photo = 0; var picked = 0
        show {
            LibraryScreen(
                LibraryState(
                    configured = true, loading = false,
                    queue = listOf(
                        LibraryQueueView("q1", "Draft note", "upload", "text/plain", 0, false, ""),
                        LibraryQueueView("q2", "Scan", "camera", "image/jpeg", 5, true, "upload_failed"),
                    ),
                ),
                LibraryActions(
                    onRetryQueue = { retried++ }, onClearFailed = { cleared++ }, onRemoveQueue = { removed = it },
                    onRefreshQueue = { refreshed++ }, onTakePhoto = { photo++ }, onPickFile = { picked++ },
                ),
            )
        }
        rule.onNodeWithTag("library-queue").assertExists()
        rule.onNodeWithText(s(R.string.library_queue_counts, 1, 1)).assertExists()
        rule.onNodeWithTag("library-queue-item-q1", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("library-queue-item-q2", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("library-queue-error-q2", useUnmergedTree = true).assertExists()
        rule.onNodeWithText(s(R.string.library_queue_failed, "upload_failed")).assertExists()

        rule.onNodeWithTag("library-take-photo").performClick()
        rule.onNodeWithTag("library-pick-file").performClick()
        rule.onNodeWithTag("library-queue-refresh").performClick()
        rule.onNodeWithTag("library-queue-retry", useUnmergedTree = true).performClick()
        rule.onNodeWithTag("library-queue-clear-failed").performClick()
        rule.onNodeWithTag("library-queue-remove-q1").performClick()
        assertEquals(1, photo)
        assertEquals(1, picked)
        assertEquals(1, refreshed)
        assertEquals(1, retried)
        assertEquals(1, cleared)
        assertEquals("q1", removed)
    }

    @Test fun usageRetentionCardAndPurgeRequiresConfirmation() {
        var purged: String? = null; var revoked: String? = null
        val usage = LibraryUsageView(
            items = 2, bytes = 2048, quotaBytes = 5L * 1024 * 1024 * 1024,
            origins = listOf(
                LibraryOriginUsageView("camera", 1, 1024),
                LibraryOriginUsageView("upload", 1, 1024),
            ),
            shareLinkTtlSeconds = 3600,
            purgeByOrigin = true,
        )
        val shares = listOf(LibraryShareView("lsh-1", "li-1", "2026-12-20T10:00:00Z", "", 3))
        show {
            LibraryScreen(
                LibraryState(configured = true, loading = false, usage = usage, shares = shares),
                LibraryActions(onPurgeOrigin = { purged = it }, onRevokeShare = { revoked = it }),
            )
        }
        rule.onNodeWithTag("library-usage").assertExists()
        rule.onNodeWithText(s(R.string.library_usage_ttl, 3600)).assertExists()
        rule.onNodeWithText(s(R.string.library_usage_retention)).assertExists()
        rule.onNodeWithTag("library-usage-origin-camera", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("library-purge-camera", useUnmergedTree = true).performClick()
        assertTrue("purge waits for confirmation", purged == null)
        rule.onNodeWithText(s(R.string.library_purge_title)).assertExists()
        rule.onAllNodesWithText(s(R.string.library_purge_confirm)).onLast().performClick()
        assertEquals("camera", purged)

        rule.onNodeWithTag("library-share-row-lsh-1", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("library-share-revoke-lsh-1", useUnmergedTree = true).performClick()
        assertTrue("revoke waits for confirmation", revoked == null)
        rule.onNodeWithText(s(R.string.library_share_revoke_title)).assertExists()
        rule.onAllNodesWithText(s(R.string.server_revoke_confirm)).onLast().performClick()
        assertEquals("lsh-1", revoked)
    }

    @Test fun offlineScreenExplainsDisabledServerAndStillShowsLocalQueueAndCamera() {
        var photo = 0; var picked = 0
        show {
            LibraryScreen(
                LibraryState(
                    configured = false, loading = false,
                    queue = listOf(LibraryQueueView("q1", "Photo", "camera", "image/jpeg", 0, false, "")),
                ),
                LibraryActions(onTakePhoto = { photo++ }, onPickFile = { picked++ }),
            )
        }
        rule.onNodeWithTag("server-disabled").assertExists()
        rule.onNodeWithText(s(R.string.server_disabled_body)).assertExists()
        rule.onNodeWithTag("library-usage").assertDoesNotExist()
        rule.onNodeWithTag("library-queue").assertExists()
        rule.onNodeWithTag("library-queue-item-q1", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("library-take-photo").performClick()
        rule.onNodeWithTag("library-pick-file").performClick()
        assertEquals(1, photo)
        assertEquals(1, picked)
    }

    @Test fun queueCardShowsJsonKindEntriesAndKeepsRetryRemoveActions() {
        var retried = 0; var removed: String? = null
        show {
            LibraryScreen(
                LibraryState(
                    configured = false, loading = false,
                    queue = listOf(
                        LibraryQueueView("qj", "Saved note", "text", "text/plain", 1, false, "", kind = "json"),
                        LibraryQueueView("qu", "Saved URL", "url", "text/uri-list", 0, false, "", kind = "json"),
                    ),
                ),
                LibraryActions(onRetryQueue = { retried++ }, onRemoveQueue = { removed = it }),
            )
        }
        rule.onNodeWithTag("library-queue-item-qj", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("library-queue-item-qu", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Saved note").assertExists()
        rule.onNodeWithTag("library-queue-retry", useUnmergedTree = true).performClick()
        assertEquals(1, retried)
        rule.onNodeWithTag("library-queue-remove-qj", useUnmergedTree = true).performClick()
        assertEquals("qj", removed)
    }

    @Test fun parsesUsageRetentionAndShares() {
        val usageRoot = JSONObject("""{"usage":{"items":3,"bytes":4096,"quotaBytes":1024,"byOrigin":{"camera":{"items":1,"bytes":1024},"email":{"items":2,"bytes":3072}}}}""")
        val retentionRoot = JSONObject("""{"retention":{"shareLinkTtlSeconds":7200,"purgeByOrigin":true,"quotaBytes":1024},"usage":{}}""")
        val parsed = parseLibraryUsage(usageRoot, retentionRoot)
        assertEquals(3, parsed.items)
        assertEquals(4096L, parsed.bytes)
        assertEquals(2, parsed.origins.size)
        assertEquals("email", parsed.origins.first().origin)
        assertEquals(7200, parsed.shareLinkTtlSeconds)
        assertTrue(parsed.purgeByOrigin)

        val shares = parseLibraryShares(JSONObject("""{"shares":[{"id":"lsh-1","itemId":"li-1","expiresAt":"2026-12-20T10:00:00Z","revokedAt":null,"views":4}]}"""))
        assertEquals(1, shares.size)
        assertEquals("lsh-1", shares[0].id)
        assertFalse("fresh share is not revoked", shares[0].revoked)
    }
}
