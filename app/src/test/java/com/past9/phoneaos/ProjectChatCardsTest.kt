package com.past9.phoneaos

import com.past9.phoneaos.remote.CardReplyResult
import com.past9.phoneaos.remote.RemoteIds
import com.past9.phoneaos.remote.RemoteRows
import com.past9.phoneaos.ui.screens.Approval
import com.past9.phoneaos.ui.screens.ProjectChatMessage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A project page carries its cards, and every card's answer travels by its typed kind, never by its display text. */
class ProjectChatCardsTest {
    private fun approvalRow(id: String) = JSONObject().put("id", id).put("kind", "approval").put("text", "Send it")
        .put("createdAt", 1_800_000_000_000L)
        .put("meta", JSONObject().put("summary", "Send it").put("details", "To the team").put("decision", "").toString())

    @Test fun projectApprovalsDecideAndQuestionsAnswer() {
        assertEquals(RemoteRows.CardReply("chat.decide", "approve"), RemoteRows.replyCall("approval", "Approve"))
        assertEquals(RemoteRows.CardReply("chat.decide", "decline"), RemoteRows.replyCall("approval", "Not now"))
        assertEquals(RemoteRows.CardReply("chat.answer", "Blue"), RemoteRows.replyCall("question", " Blue "))
    }

    @Test fun aFailedProjectReplyKeepsTheCardActionable() {
        val raw = approvalRow("a1")
        val message = ProjectChatMessage(raw, RemoteRows.chat(raw, RemoteIds()))
        val result = CardReplyResult.Failed("offline")
        assertTrue(Approval.of(message.item).pending)
        assertTrue(result is CardReplyResult.Failed)
        assertEquals("a1", JSONObject(message.item.meta).getString("rid"))
    }

    @Test fun aDecidedApprovalIsNotPendingAnyMore() {
        val raw = approvalRow("a2").put("meta", JSONObject().put("summary", "Send it").put("decision", "approve").toString())
        val item = RemoteRows.chat(raw, RemoteIds())
        assertTrue(!Approval.of(item).pending)
        assertEquals("Approve", Approval.of(item).answer)
    }
}
