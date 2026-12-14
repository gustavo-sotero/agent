package com.past9.phoneaos

import com.past9.phoneaos.remote.Mentions
import com.past9.phoneaos.remote.RemoteIds
import com.past9.phoneaos.remote.RemoteRows
import com.past9.phoneaos.ui.ComposerFailure
import com.past9.phoneaos.ui.screens.ProjectChatMessage
import com.past9.phoneaos.ui.screens.ProjectChatProblem
import com.past9.phoneaos.ui.screens.ProjectChatProblemKind
import com.past9.phoneaos.ui.screens.ProjectChatUiState
import com.past9.phoneaos.ui.screens.ProjectPage
import com.past9.phoneaos.ui.screens.projectComposerProblem
import com.past9.phoneaos.ui.screens.projectSearchMatches
import com.past9.phoneaos.ui.screens.showsListProblem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ProjectChat's recoverable states, raw paging cursor and local-only search. */
class ProjectChatStateTest {
    private fun questionRow(id: String, text: String) = JSONObject().put("id", id).put("kind", "question").put("text", text)
        .put("createdAt", 1_800_000_000_000L).put("meta", JSONObject().put("options", org.json.JSONArray(listOf("Use staging", "Use production"))).toString())

    @Test fun unlinkedAndReadFailureHaveDifferentRecovery() {
        var retries = 0
        val unlinked = ProjectChatUiState(sessionLinked = false, loading = false)
        assertNull(unlinked.problem)
        val failed = unlinked.copy(sessionLinked = true,
            problem = ProjectChatProblem(ProjectChatProblemKind.READ, retry = { retries++ }))
        assertEquals(ProjectChatProblemKind.READ, failed.problem?.kind)
        failed.problem?.retry?.invoke()
        assertEquals(1, retries)
    }

    @Test fun olderCursorUsesRawRowsEvenWhenFilteredRowsAreEmpty() {
        val page = ProjectPage(rows = emptyList(), fetched = 20, oldest = 123L, hasMore = true)
        assertEquals(123L, page.oldest)
        assertTrue(page.hasMore)
    }

    @Test fun searchStaysLocalAndSeesCardText() {
        val before = Mentions.pageWhere("pc1", 20)
        val raw = questionRow("q1", "Use staging?")
        val card = ProjectChatMessage(raw, RemoteRows.chat(raw, RemoteIds()))
        assertTrue(projectSearchMatches(card, "staging"))
        assertTrue(projectSearchMatches(card, "production"))
        assertEquals(before.toString(), Mentions.pageWhere("pc1", 20).toString())
    }

    @Test fun composerFailureUsesSharedResourceAndRetry() {
        var retries = 0
        val problem = projectComposerProblem(ComposerFailure(R.string.chat_send_failed, "offline")) { retries++ }
        assertEquals(ProjectChatProblemKind.SEND, problem.kind)
        assertEquals(R.string.chat_send_failed, problem.summaryRes)
        assertEquals("offline", problem.detail)
        problem.retry?.invoke()
        assertEquals(1, retries)
    }

    @Test fun aSendFailureIsSaidOnceBesideTheComposer() {
        val send = ProjectChatProblem(ProjectChatProblemKind.SEND, "offline")
        assertTrue(!showsListProblem(send))
        assertTrue(showsListProblem(ProjectChatProblem(ProjectChatProblemKind.READ)))
        assertTrue(!showsListProblem(null))
    }

    @Test fun aBlankSearchMatchesEverything() {
        val raw = questionRow("q1", "Use staging?")
        assertTrue(projectSearchMatches(ProjectChatMessage(raw, RemoteRows.chat(raw, RemoteIds())), "  "))
    }
}
