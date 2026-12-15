package com.past9.phoneaos.ui

/** The route names later features may rely on (plan §5.4). */
object Routes {
    const val Focus = "focus"
    const val Habits = "habits"
    /** Habits with an optional detail target: "habits" still resolves with habitId -1. */
    const val HabitsPattern = "habits?habitId={habitId}"
    fun habitsWith(id: Long) = "habits?habitId=$id"
    const val Inbox = "inbox"
    const val Tasks = "tasks"
    const val Calendar = "calendar"
    const val Lists = "lists"
    const val ListDetail = "list/{id}"
    const val Approvals = "approvals"
    const val Activity = "activity"

    fun listDetail(id: Long) = "list/$id"
    const val Places = "places"
}
