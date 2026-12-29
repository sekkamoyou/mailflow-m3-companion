package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class A5MAThreadCommitTest {
    private fun row(id: String, folder: String = "INBOX", account: String = "a") =
        json("id" to id, "account_id" to account, "folder" to folder,
            "from_email" to "friend@example.invalid", "thread_id" to "<t@example.invalid>")

    @Test fun conversationActionsCommitLateThreadCopiesLikeWeb() {
        val approved = listOf(row("a1"), row("a2", "Sent"))
        val live = approved + row("late")
        for (action in listOf("archive", "delete", "move", "spam")) {
            assertEquals(action, live.map { it.id }, threadCommitTargets(approved, live, action).map { it.id })
        }
    }

    @Test fun emptyReReadKeepsConfirmedTargetsAndSnoozeNeverWidens() {
        val approved = listOf(row("a1"))
        val live = listOf(row("a2"))
        assertEquals(listOf("a1"), threadCommitTargets(approved, emptyList(), "delete").map { it.id })
        assertEquals(listOf("a1"), threadCommitTargets(approved, live, "snooze").map { it.id })
        assertEquals(listOf("a2"), threadCommitTargets(approved, live, "archive").map { it.id })
        assertEquals(emptyList<String>(), threadCommitTargets(emptyList(), emptyList(), "move").map { it.id })
    }
}
