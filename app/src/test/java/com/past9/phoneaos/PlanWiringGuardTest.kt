package com.past9.phoneaos

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Proof boundary: a source-grep guard over `MainActivity.kt`, not an executed route test. Each assertion names the one
 * line in `MainActivity` whose absence would silently break a promise the plan made; the behaviour on both sides of the
 * wire is tested elsewhere. End-to-end wiring is device-only (reliability batch 3 manual checks).
 */
class PlanWiringGuardTest {
    private val java = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
    private val main by lazy { File(java, "com/past9/phoneaos/MainActivity.kt").readText() }

    private fun line(anchor: String): String =
        main.lineSequence().firstOrNull { it.contains(anchor) } ?: error("MainActivity no longer has $anchor")

    /** Step 6: a step proposal is an instruction, so it goes to the model without the composer's attachments. */
    @Test fun aStepProposalNeverGoesThroughTheComposer() {
        val wiring = line("onStepProposal =")
        assertTrue("a step proposal must send through the runtime's quiet path: $wiring", wiring.contains("sendQuiet(src.text, src)"))
        assertFalse("a step proposal must not touch the composer's send path: $wiring", wiring.contains("composerSend"))
    }

    /** Step 15: a failed send reaches the user even after he left the chat. */
    @Test fun aFailedSendIsAnnouncedWhenTheChatIsGone() {
        val wiring = main.substringAfter("onFailed =").substringBefore("})")
        assertTrue("the failure must ask whether the chat is on screen: $wiring", wiring.contains("ChatOnScreen.showing()"))
        assertTrue("the failure must reach the notification: $wiring", wiring.contains("notifySendFailure"))
    }

    /** Step 21: the calendar's habit row opens Habits, and "Plan this day" plans the day it was asked about. */
    @Test fun theCalendarOpensHabitsAndPlansTheChosenDay() {
        assertTrue(line("onOpenHabit =").contains("Routes.habitsWith("))
        val wiring = line("onPlanDay =")
        assertTrue("the day tapped must reach the plan sheet, not today: $wiring", wiring.contains("openPlan(d)"))
    }

    /**
     * Step 21: the calendar draws only habits that are on today, keeps the marks it was handed, and a new task keeps
     * the day that was tapped. A paused habit drawn as done, or a task landing on today, is exactly the lying this
     * batch removes, and none of it is visible without a device.
     */
    @Test fun theCalendarDropsPausedHabitsAndKeepsTheDayItWasAsked() {
        // Anchored inside the calendar's own composable: Home also passes habits and marks, so a first-match search
        // could be satisfied by the wrong screen.
        val calendar = main.substringAfter("composable(Routes.Calendar").take(5000)
        assertTrue("the calendar must drop paused habits: $calendar", calendar.contains("habits = habits.filter { it.active }"))
        assertTrue("the calendar must receive the marks, or a done habit reads undone: $calendar", calendar.contains("habitMarks = habitMarks"))
        val newTask = main.substringAfter("onNewTask =").take(400)
        assertTrue("a new task must keep the tapped day: $newTask", newTask.contains("CaptureNav.ask(dueAt ="))
        assertTrue("the plan day must survive rotation", line("var planEpochDay by").contains("rememberSaveable"))
        assertTrue(
            "the plan sheet state must survive rotation: ${line("var planState by")}",
            main.substringAfter("var planState by").take(160).contains("rememberSaveable"),
        )
        val apply = main.substringAfter("fun applyPlan(").take(600)
        assertTrue("the sheet must apply the day it showed, not today: $apply", apply.contains("preview.date"))
    }

    /** Step 33: "New conversation" starts one; the project chat is the second item and opens the sheet. */
    @Test fun theNewConversationItemStartsAChatNotTheProjectSheet() {
        assertTrue(line("onNewConversation =").contains("onNewMainChat"))
        assertTrue(line("onNewMainChat =").contains("startNewChat()"))
        assertTrue(line("onNewProjectConversation =").contains("newChatSheet = true"))
    }

    /** Step 14: each Home block opens its own screen instead of a blank route or the wrong one. */
    @Test fun everyHomeBlockOpensItsOwnScreen() {
        // Bound the slice by the end of the HomeActions call rather than a brittle character count.
        val home = main.substringAfter("HomeActions(").substringBefore("), bottomPadding = listPad + navInset")
        assertTrue("inbox: $home", home.contains("Routes.Inbox"))
        assertTrue("next commitment: $home", home.contains("Routes.Calendar"))
        assertTrue("plan my day: $home", home.contains("openPlan()"))
        assertTrue("focus: $home", home.contains("Routes.Focus"))
    }

    /** Step 16: "Saved" is a fact stored on the message, not a spinner that forgets when the card is redrawn. */
    @Test fun aSavedCardIsRememberedOnTheMessage() {
        val body = main.substringAfter("onMarkSaved =").substringBefore("},")
        assertTrue("the save must be written to the message meta: $body", body.contains("\"saved\""))
    }

    /** Step 32: the conditional clipboard row is the last choice in the sheet, after recordings. */
    @Test fun theConditionalPasteRowIsTheLastChoice() {
        val chat = File(java, "com/past9/phoneaos/ui/screens/Chat.kt").readText()
        val photo = chat.indexOf("SheetChoice(\"photo\"")
        val rec = chat.indexOf("SheetChoice(\"rec\"")
        val paste = chat.indexOf("SheetChoice(\"paste\"")
        assertTrue("the attach sheet no longer starts at Photo", photo in 0 until rec)
        assertTrue("the paste row must come after recordings", rec in 0 until paste)
    }
}
