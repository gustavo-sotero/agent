package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.server.ServerLink

/**
 * Rev 2 personal-server tools. Registered only when a server is configured; every tool also refuses with
 * server_not_configured if called through a stale route. Local equivalents keep working without a server.
 */
object ServerRev2Tools {
    fun all(link: ServerLink, libraryQueue: com.past9.phoneaos.library.LibraryUploadQueue? = null,
            scheduleLibraryUpload: () -> Unit = {},
            onWatchTopicForgotten: (String) -> Unit = {},
            watchEvidence: com.past9.phoneaos.server.WatchEvidenceSync? = null): List<Tool> {
        if (!link.configured) return emptyList()
        val route = ServerRoute(link)
        return listOf(
            MailIdentityGetTool(route), MailIdentitySetTool(route), MailThreadListTool(route), MailThreadGetTool(route),
            MailReplyDraftTool(route), MailInboxTool(route), MailSendTool(route, link),
            LibrarySaveTool(route, libraryQueue, scheduleLibraryUpload), LibrarySearchTool(route), LibraryGetTool(route), LibraryShareTool(route), LibraryDeleteTool(route),
            WatchTopicCreateTool(route), WatchTopicListTool(route), WatchTopicPauseTool(route), WatchTopicDeleteTool(route, onWatchTopicForgotten),
            WatchTopicEvidenceTool(route, watchEvidence?.let { sync -> { id -> sync.cached(id) } }),
            ReceiptListTool(route), ReceiptGetTool(route), SubscriptionListTool(route), SubscriptionUpdateTool(route),
            SubscriptionCancelTool(route), SubscriptionDisputeTool(route),
            ObligationListTool(route), ObligationAckTool(route), ObligationSnoozeTool(route),
        )
    }

    fun advanced(link: ServerLink, local: com.past9.phoneaos.vault.LocalVault,
                 gate: com.past9.phoneaos.vaultgate.BiometricGate = com.past9.phoneaos.vaultgate.BiometricGate.Unavailable): List<Tool> {
        if (!link.configured) return emptyList()
        val route = ServerRoute(link)
        val out = mutableListOf<Tool>()
        if (link.flag("connections")) {
            out += listOf(
                ConnectionListTool(route), ConnectionBeginTool(route), ConnectionRevokeTool(route),
                McpClientListTool(route), McpClientAddTool(route), McpClientRemoveTool(route),
                McpTokenCreateTool(route), McpTokenListTool(route), McpTokenRevokeTool(route),
            )
        }
        if (link.flag("meetings")) {
            out += listOf(MeetingBriefPrepareTool(route), MeetingNotesUploadTool(route), MeetingGetTool(route), MeetingFollowupDraftTool(route))
        }
        if (link.flag("rooms")) {
            out += listOf(
                RoomCreateTool(route), RoomListTool(route), RoomGetTool(route), RoomAgentAddTool(route), RoomAgentUpdateTool(route),
                RoomMessageSendTool(route), RoomTaskAssignTool(route), RoomControlTool(route, "pause"), RoomControlTool(route, "resume"), RoomControlTool(route, "cancel"),
            )
        }
        // Vault is covered by its own server surface, not by the optional family flags.
        out += listOf(VaultItemListTool(route, local), VaultFillTool(route, local, gate), VaultTotpTool(route, local, gate), VaultPaymentRequestTool(route, gate))
        if (link.flag("remote_browser")) out += RemoteBrowserToolSet.all(com.past9.phoneaos.server.RemoteBrowserBackend.shared(link))
        return out
    }

    /** Every tool name for AppKnowledge/coverage and Settings explanations. */
    val names: List<String> = listOf(
        "mail_identity_get", "mail_identity_set", "mail_thread_list", "mail_thread_get", "mail_reply_draft", "mail_inbox", "mail_send",
        "library_save", "library_search", "library_get", "library_share", "library_delete",
        "watch_topic_create", "watch_topic_list", "watch_topic_pause", "watch_topic_delete", "watch_topic_evidence",
        "receipt_list", "receipt_get", "subscription_list", "subscription_update", "subscription_cancel", "subscription_dispute", "obligation_list", "obligation_ack", "obligation_snooze",
    )
}
