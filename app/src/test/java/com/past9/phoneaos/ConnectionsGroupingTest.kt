package com.past9.phoneaos

import com.past9.phoneaos.tools.Connection
import com.past9.phoneaos.ui.screens.accountRows
import com.past9.phoneaos.ui.screens.duplicateGroups
import com.past9.phoneaos.ui.screens.identityOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The grouping the screen now computes once per state: one row per sign-in, copies counted, inactive left out. */
class ConnectionsGroupingTest {
    private fun c(id: String, toolkit: String, label: String, status: String = "ACTIVE") = Connection(id, toolkit, status, label)

    @Test fun copiesOfOneSignInFoldIntoOneRowAndKeepTheirCount() {
        val rows = accountRows(listOf(c("1", "gmail", "me@gmail.com"), c("2", "gmail", "me@gmail.com"), c("3", "github", "")))
        assertEquals(2, rows.size)
        val gmail = rows.first { it.first.toolkit == "gmail" }
        assertEquals("me@gmail.com", gmail.first.label)
        assertEquals(2, gmail.second)
    }

    @Test fun differentSignInsOfOneAppStaySeparate() {
        val rows = accountRows(listOf(c("1", "gmail", "a@gmail.com"), c("2", "gmail", "b@gmail.com")))
        assertEquals(2, rows.size)
        assertTrue(duplicateGroups(listOf(c("1", "gmail", "a@gmail.com"), c("2", "gmail", "b@gmail.com"))).isEmpty())
    }

    @Test fun aNonActiveAccountStaysVisibleButIsNotADuplicate() {
        val connections = listOf(c("1", "gmail", "me@gmail.com"), c("2", "gmail", "me@gmail.com", status = "INITIATED"))
        assertEquals(2, accountRows(connections).size)
        assertTrue(duplicateGroups(connections).isEmpty())
    }

    @Test fun duplicatesAreTheAccountsThatShareASignIn() {
        val groups = duplicateGroups(listOf(c("1", "gmail", "me@gmail.com"), c("2", "gmail", "me@gmail.com"), c("3", "github", "")))
        assertEquals(1, groups.size)
        assertEquals(setOf("1", "2"), groups.first().map { it.id }.toSet())
    }

    @Test fun anAppThatNamesNobodyUsesTheAppItselfAsItsIdentity() {
        assertEquals("", identityOf(c("1", "gmail", "")))
        assertEquals("", identityOf(c("1", "gmail", "Gmail")))
        assertEquals("me@gmail.com", identityOf(c("1", "gmail", "me@gmail.com")))
    }
}
