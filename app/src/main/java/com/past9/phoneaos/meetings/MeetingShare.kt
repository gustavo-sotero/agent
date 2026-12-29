package com.past9.phoneaos.meetings

import com.past9.phoneaos.share.Prepared
import com.past9.phoneaos.share.ShareKind
import kotlinx.coroutines.flow.MutableStateFlow

/** One shared item/note waiting for the user to pick a meeting to upload it to (A7.3 share sheet hook). */
data class MeetingSharedDraft(
    val text: String? = null,
    val audioPath: String? = null,
    val audioName: String = "",
    val audioMime: String = "",
)

/**
 * Pure bridge between the share sheet and MeetingScreen. No network and no logging: ShareActivity only sets a
 * pending draft and opens Meetings; nothing is uploaded until the user checks consent and picks a meeting.
 */
object MeetingShare {
    val pending = MutableStateFlow<MeetingSharedDraft?>(null)

    /** True when the share sheet should offer "Meeting notes": server linked, meetings flag on, and audio/file/text present. */
    fun offersMeetingNotes(serverConfigured: Boolean, meetingsFlag: Boolean, items: List<Prepared>, text: String?): Boolean =
        serverConfigured && meetingsFlag && (items.any { it.kind != ShareKind.IMAGE } || !text.isNullOrBlank())

    /** Builds the draft to hand to MeetingScreen; images alone are not meeting notes. */
    fun draftFrom(items: List<Prepared>, inputText: String?, subject: String?, note: String?): MeetingSharedDraft? {
        val text = listOfNotNull(
            inputText?.trim()?.takeIf { it.isNotBlank() },
            subject?.trim()?.takeIf { it.isNotBlank() },
            note?.trim()?.takeIf { it.isNotBlank() },
        ).joinToString("\n").takeIf { it.isNotBlank() }
        val file = items.firstOrNull { it.kind != ShareKind.IMAGE }
        if (file == null) return text?.let { MeetingSharedDraft(text = it) }
        return MeetingSharedDraft(text = text, audioPath = file.path, audioName = file.name, audioMime = file.mime)
    }

    fun put(draft: MeetingSharedDraft?) { pending.value = draft }

    fun takePending(): MeetingSharedDraft? {
        val value = pending.value
        pending.value = null
        return value
    }
}
