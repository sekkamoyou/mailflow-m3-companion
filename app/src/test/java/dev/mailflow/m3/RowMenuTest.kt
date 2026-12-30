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

    @Test fun compactMenuStaysAtLeftAndCentersWithinAsymmetricInsets() {
        val bounds = IntRect(24, 60, 366, 790)
        val size = IntSize(340, 600)
        for (anchor in listOf(IntOffset(360, 780), IntOffset(44, 83))) {
            assertEquals(IntOffset(24, 125), rowMenuPosition(anchor, bounds, size, mobile = true))
        }
    }

    @Test fun pointerMenuFlipsAtEdgesAndClampsOnResize() {
        val bounds = IntRect(12, 40, 990, 710)
        val size = IntSize(320, 300)
        assertEquals(IntOffset(32, 54), rowMenuPosition(IntOffset(32, 54), bounds, size, false))
        assertEquals(IntOffset(660, 400), rowMenuPosition(IntOffset(980, 700), bounds, size, false))
        assertEquals(IntOffset(670, 410), rowMenuPosition(IntOffset(1200, 900), bounds, size, false))
        assertEquals(IntOffset(12, 40), rowMenuPosition(IntOffset.Zero, bounds, size, false))
    }

    @Test fun wideTouchScreenCanOpenOverflowWithoutAPointer() {
        assertTrue(rowsMatchMenuVisible(mobile = false, selectionMode = false, touch = true))
        assertFalse(rowsMatchMenuVisible(mobile = false, selectionMode = false, touch = false))
        assertFalse(rowsMatchMenuVisible(mobile = false, selectionMode = true, touch = true))
    }
}
