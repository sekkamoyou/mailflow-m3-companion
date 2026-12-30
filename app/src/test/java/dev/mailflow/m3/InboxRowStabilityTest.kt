package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class InboxRowStabilityTest {
    private val older = json("id" to "one", "thread_id" to "group", "date" to "2026-01-01T00:00:00Z")
    private val newer = json("id" to "two", "thread_id" to "group", "date" to "2026-01-01T02:00:00Z")
    private val other = json("id" to "three", "thread_id" to "other")

    @Test fun updatedRepresentativeKeepsItsKeyAndCannotProduceDuplicateRows() {
        val list = listOf(older, other, newer, newer)
        assertEquals(inboxRowKey(older, true), inboxRowKey(newer, true))
        assertEquals(listOf(other, newer), distinctInboxRows(list, true))
        assertEquals(listOf(older, other, newer), distinctInboxRows(list, false))
        assertNotEquals(inboxRowKey(older, false), inboxRowKey(newer, false))
    }

    @Test fun unreadRefreshKeepsActiveRowInPlaceOfAnotherRepresentative() {
        val list = listOf(other, newer)
        assertEquals(listOf(other, older), keepOpenUnreadRow(list, older, true))
        assertEquals(listOf(older, other, newer), keepOpenUnreadRow(list, older, false))
        assertSame(list, keepOpenUnreadRow(list, null, true))
    }
}
