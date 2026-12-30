package com.past9.phoneaos.triggers

/**
 * Internal maintenance jobs and UX helpers. Code-only registry: none is a TriggerRow, user routine or agent tool,
 * and none shows a routine notification or counts against a user routine quota.
 */
enum class InternalHelper(
    val id: String,
    val workName: String?,
    val gatedByUxHelpers: Boolean,
    val userVisible: Boolean = false,
    val agentVisible: Boolean = false,
) {
    INBOX_TRIAGE("inbox_triage", "inbox_triage", false),
    REPLANNER("plan_watch", "plan_watch", false),
    MORNING_SUMMARY("morning_summary", "morning_summary", false),
    RESUME_STRIP("resume_strip", null, true),
    QUIET_CLEANUP("quiet_cleanup", "ux_helpers", true),
    IDLE_COMPACTION("idle_compaction", null, true),
    DRAFT_CLEANUP("draft_cleanup", null, true);

    companion object {
        val routineKinds = setOf("routine", "at", "daily", "weekly", "interval", "email", "notification")
        fun isRunnableRoutineKind(kind: String): Boolean = kind in routineKinds
        fun byId(id: String): InternalHelper? = entries.firstOrNull { it.id == id }
    }
}
