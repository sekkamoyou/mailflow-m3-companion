package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class A5NTNotificationIncompleteTest {
    private fun id() = UUID.randomUUID().toString()
    private fun posted(id: String, sender: String = "Sender", subject: String = "Subject") =
        PostedAlert(IncomingMail(id, "INBOX", sender, subject, "primary"), "mail-low")

    @Test fun clippedBatchKeepsConfirmedIdsAndStaysIncompleteUntilTheyAreGone() {
        val ids = List(3) { id() }
        val tracker = AlertTracker(limit = 5)
        ids.forEachIndexed { index, value ->
            val result = tracker.remember(value, if (index == 1) "Receipts" else "INBOX", incomplete = true)
            assertTrue(result.accepted)
        }
        assertTrue(tracker.incomplete)
        assertEquals(ids, tracker.ids())
        assertEquals(mapOf(ids[0] to "INBOX", ids[1] to "Receipts", ids[2] to "INBOX"), tracker.reconcileFolders())

        assertTrue(tracker.remove(ids[0]))
        assertTrue(tracker.incomplete)
        assertEquals(listOf(ids[1], ids[2]), tracker.ids())
        assertTrue(tracker.remove(ids[1]))
        assertTrue(tracker.incomplete)
        assertTrue(tracker.remove(ids[2]))
        assertFalse(tracker.incomplete)
        assertTrue(tracker.ids().isEmpty())

        tracker.remember(ids[0], "INBOX", incomplete = true)
        tracker.clear()
        assertTrue(tracker.ids().isEmpty())
        assertFalse(tracker.incomplete)
    }

    @Test fun incompleteSummaryShowsLowerBoundAndKeepsPreviewSafety() {
        val ids = List(3) { id() }
        val metadata = mapOf(ids.last() to posted(ids.last(), sender = "Private sender", subject = "Private subject"))
        val incomplete = requireNotNull(alertSummaryContent(
            ids, metadata, preview = true, fallbackChannel = "mail-normal", incomplete = true
        ))
        assertEquals(3, incomplete.count)
        assertTrue(incomplete.incomplete)
        assertEquals(tr("새 메일 {1}개 이상", 3), incomplete.text)
        assertEquals("Private sender", incomplete.title)
        assertEquals("mail-low", incomplete.channel)

        val hidden = requireNotNull(alertSummaryContent(
            ids, metadata, preview = false, fallbackChannel = "mail-normal", incomplete = true
        ))
        assertEquals(tr("새 메일"), hidden.title)
        assertEquals(tr("새 메일 {1}개 이상", 3), hidden.text)
        assertFalse(hidden.title.contains("Private"))
        assertFalse(hidden.text.contains("Private"))

        val exact = requireNotNull(alertSummaryContent(
            ids, metadata, preview = true, fallbackChannel = "mail-normal", incomplete = false
        ))
        assertEquals(tr("새 메일 {1}개", 3), exact.text)
        assertFalse(exact.incomplete)
    }

    @Test fun incompleteBadgeUsesKnownLowerBoundAndLeavesCompleteUnknownAlone() {
        assertNull(incompleteAlertUnread(incomplete = false, trackedCount = 5, storedUnread = null))
        assertNull(incompleteAlertUnread(incomplete = false, trackedCount = 5, storedUnread = -1))
        assertEquals(3, incompleteAlertUnread(incomplete = false, trackedCount = 5, storedUnread = 3))

        assertEquals(5, incompleteAlertUnread(incomplete = true, trackedCount = 5, storedUnread = null))
        assertEquals(5, incompleteAlertUnread(incomplete = true, trackedCount = 5, storedUnread = -1))
        assertEquals(5, incompleteAlertUnread(incomplete = true, trackedCount = 5, storedUnread = 2))
        assertEquals(7, incompleteAlertUnread(incomplete = true, trackedCount = 5, storedUnread = 7))
        assertEquals(0, incompleteAlertUnread(incomplete = true, trackedCount = 0, storedUnread = 0))
        assertNull(incompleteAlertUnread(incomplete = true, trackedCount = 0, storedUnread = null))
    }
}
