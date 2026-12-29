package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class AdjustGtParityTest {
    private val folders = mapOf(
        "todo" to "Todo", "watch" to "Watch", "delegated" to "Delegated",
        "reference" to "Ref", "someday" to "Someday"
    )

    @Test fun movePickerChoicesExcludeCurrentAndMatchingSourceFolders() {
        assertEquals(listOf("todo", "delegated", "reference", "someday"),
            gtdMovePickerChoices(folders, listOf("watch"), ""))
        assertEquals(listOf("todo", "delegated", "reference", "someday"),
            gtdMovePickerChoices(folders, listOf("WATCH"), ""))
        assertEquals(listOf("todo", "reference", "someday"),
            gtdMovePickerChoices(folders, listOf("Watch", "Delegated"), ""))
        assertEquals(listOf("todo"), gtdMovePickerChoices(folders, listOf("watch"), gtdNames.getValue("todo")))
        assertEquals(listOf("delegated"), gtdMovePickerChoices(folders, listOf("watch"), "deleg"))
        assertTrue(gtdMovePickerChoices(folders + ("todo" to ""), listOf("watch"), "").none { it == "todo" })
        assertTrue(gtdMovePickerChoices(folders, listOf("watch"), "없는검색어").isEmpty())
    }

    @Test fun pickerTargetsFilterAccountAndBulkTargetsDeduplicateByMessageId() {
        val rows = listOf(
            json("id" to "1", "account_id" to "a"),
            json("id" to "1", "account_id" to "a"),
            json("id" to "2", "account_id" to "b"),
            json("id" to "3", "account_id" to "a"),
            json("id" to " ", "account_id" to "a")
        )
        val targets = gtdBulkTargets(gtdPickerTargets(rows, "a"))
        assertEquals(listOf("1", "3"), targets.map { it.id })
        assertEquals(listOf("2"), gtdBulkTargets(gtdPickerTargets(rows, "b")).map { it.id })
    }

    @Test fun threadPickerUsesNewestAccountMessageAndExcludesItsStateFolder() {
        val rows = listOf(
            json("id" to "old", "account_id" to "a", "folder" to "INBOX", "date" to "2026-01-01T00:00:00Z"),
            json("id" to "new", "account_id" to "a", "folder" to "Watch", "date" to "2026-01-03T00:00:00Z"),
            json("id" to "other", "account_id" to "b", "folder" to "INBOX", "date" to "2026-01-05T00:00:00Z")
        )
        val target = gtdThreadClassifyTarget(rows, "a")
        assertEquals("new", target?.id)
        assertEquals(listOf("todo", "delegated", "reference", "someday"),
            gtdMovePickerChoices(folders, listOf(target!!.str("folder")), ""))
        assertTrue(gtdPickerTargets(listOf(target), "b").isEmpty())
    }

    @Test fun bulkNoticeAndUndoGateFollowPartialAndIrreversibleResults() {
        val state = gtdNames.getValue("todo")
        val all = GtdBulkResult(2, 2, listOf(json("uid" to 1), json("uid" to 2)), false)
        assertEquals(tr("{1}개를 {2}(으)로 지정함", 2, state), gtdBulkNotice(all, state))
        assertTrue(gtdBulkUndoable(all))

        val partial = GtdBulkResult(2, 3, listOf(json("uid" to 1), json("uid" to 2)), false)
        assertEquals(tr("{1}개 중 {2}개를 {3}(으)로 지정함", 3, 2, state), gtdBulkNotice(partial, state))
        assertTrue("partial successes remain undoable without irreversible changes", gtdBulkUndoable(partial))

        val irreversible = GtdBulkResult(2, 2, listOf(json("uid" to 3)), true)
        assertFalse(gtdBulkUndoable(irreversible))
        assertFalse(gtdBulkUndoable(GtdBulkResult(1, 1, emptyList(), false)))

        assertNull(gtdBulkNotice(GtdBulkResult(0, 2, emptyList(), false), state))
        assertNull(gtdBulkNotice(GtdBulkResult(0, 0, emptyList(), false), state))
    }
}
