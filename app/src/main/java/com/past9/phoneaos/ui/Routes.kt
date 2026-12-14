package com.past9.phoneaos.ui

/** The route names later features may rely on (plan §5.4). */
object Routes {
    const val Focus = "focus"
    const val Habits = "habits"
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
