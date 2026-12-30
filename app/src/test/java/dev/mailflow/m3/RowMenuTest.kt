package dev.mailflow.m3

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class RowMenuTest {
    @Test fun onlySpecificActionsOnACheckedMessageIncludeOtherCheckedRows() {
        val rows = listOf("a", "b", "c").map { json("id" to it) }
        val selection = setOf("a", "c")
        for (action in listOf("read", "star", "archive", "category", "copy", "snooze", "thread", "tags")) {
            assertEquals(action, listOf(rows.last()), rowMenuTargets(rows.last(), rows, selection, action))
        }
        for (action in listOf("move", "delete", "spam", "ham")) {
            assertEquals(action, listOf(rows.first(), rows.last()), rowMenuTargets(rows.last(), rows, selection, action))
            assertEquals(action, listOf(rows[1]), rowMenuTargets(rows[1], rows, selection, action))
            assertEquals(action, listOf(rows.first()), rowMenuTargets(rows.first(), rows, emptySet(), action))
        }
    }
}
