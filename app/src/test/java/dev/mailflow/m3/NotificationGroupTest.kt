package dev.mailflow.m3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class NotificationGroupTest {
    private fun id() = UUID.randomUUID().toString()
    private fun mail(id: String, folder: String = "INBOX", sender: String = "Sender", subject: String = "Subject") =
        IncomingMail(id, folder, sender, subject, "primary")
    private fun posted(id: String, channel: String = "mail-high", sender: String = "Sender", subject: String = "Subject") =
        PostedAlert(mail(id, sender = sender, subject = subject), channel)

    @Test fun trackerDeduplicatesSameIdAndMovesItToNewestFolder() {
        val first = id()
        val second = id()
        val tracker = AlertTracker(limit = 5)
        val a = tracker.remember(first, "INBOX")
        assertTrue(a.accepted)
        assertTrue(a.added)
        assertTrue(tracker.remember(second, "INBOX").added)
        val replacement = tracker.remember(first, "Projects")
        assertTrue(replacement.accepted)
        assertFalse(replacement.added)
        assertTrue(replacement.evicted.isEmpty())
        assertEquals(2, tracker.size)
        assertEquals(listOf(second, first), tracker.ids())
        assertEquals("Projects", tracker.folder(first))
        assertEquals(mapOf(second to "INBOX", first to "Projects"), tracker.reconcileFolders())
    }

    @Test fun trackerBoundsOldestAndKeepsMoreThanFiveOutstanding() {
        val tracker = AlertTracker()
        val ids = List(MAX_TRACKED_ALERTS + 5) { id() }
        val evicted = mutableListOf<String>()
        for (messageId in ids) {
            evicted += tracker.remember(messageId, "INBOX").evicted
            assertTrue(tracker.size <= MAX_TRACKED_ALERTS)
        }
        assertEquals(MAX_TRACKED_ALERTS, tracker.size)
        assertEquals(ids.take(5), evicted)
        assertEquals(ids.takeLast(MAX_TRACKED_ALERTS), tracker.ids())
        assertTrue(tracker.size > MAX_ACTIVE_ALERTS)
    }

    @Test fun adoptedCardsJoinReconciliationOnlyWhenReplayProvidesFolder() {
        val visible = id()
        val tracker = AlertTracker()
        assertTrue(tracker.adopt(visible).isEmpty())
        assertTrue(tracker.contains(visible))
        assertEquals("", tracker.folder(visible))
        assertTrue(tracker.reconcileFolders().isEmpty())
        assertTrue(tracker.setFolder(visible, "INBOX"))
        assertEquals(mapOf(visible to "INBOX"), tracker.reconcileFolders())
        assertFalse(tracker.setFolder(id(), "INBOX"))
        assertFalse(tracker.remember(visible, "x".repeat(1001)).accepted)
    }

    @Test fun summaryCountsAllTrackedBeyondFiveAndNeverUsesRemovedMetadata() {
        val removed = id()
        val current = id()
        val tracked = listOf(id(), id(), current, id(), id(), id(), id())
        val metadata = linkedMapOf(
            removed to posted(removed, "mail-high", sender = "stale sender", subject = "stale subject"),
            current to posted(current, "mail-very-low", sender = "current sender", subject = "current subject")
        )
        val summary = requireNotNull(alertSummaryContent(tracked, metadata, preview = true, fallbackChannel = "mail-normal"))
        assertEquals(7, summary.count)
        assertEquals(current, summary.latestId)
        assertEquals("current sender", summary.title)
        assertEquals(tr("새 메일 {1}개", 7), summary.text)
        assertEquals("mail-very-low", summary.channel)
        assertFalse(summary.title.contains("stale"))
        assertFalse(summary.text.contains("stale"))

        val withHigh = metadata + (tracked[1] to posted(tracked[1], "mail-high", sender = "other", subject = "other subject"))
        val highest = requireNotNull(alertSummaryContent(tracked, withHigh, preview = true, fallbackChannel = "mail-normal"))
        assertEquals("mail-high", highest.channel)
        // Newest tracked metadata wins even when the posted map contains stale entries after it.
        assertEquals("current sender", highest.title)
    }

    @Test fun summaryHidesPreviewContentAndFallsBackSafelyWhenMetadataIsGone() {
        val current = id()
        val hiddenTracked = listOf(current, id(), id())
        val metadata = mapOf(current to posted(current, sender = "private sender", subject = "private subject"))
        val hidden = requireNotNull(alertSummaryContent(hiddenTracked, metadata, preview = false, fallbackChannel = "mail-normal"))
        assertEquals(3, hidden.count)
        assertEquals(tr("새 메일"), hidden.title)
        assertEquals(tr("새 메일 {1}개", 3), hidden.text)
        assertFalse(hidden.title.contains("private"))
        assertFalse(hidden.text.contains("private"))

        val removedMetadata = mapOf(id() to posted(id(), sender = "stale", subject = "stale"))
        val generic = requireNotNull(alertSummaryContent(hiddenTracked, removedMetadata, preview = true, fallbackChannel = "mail-normal"))
        assertEquals(3, generic.count)
        assertEquals(tr("새 메일"), generic.title)
        assertEquals("", generic.latestId)
        assertEquals("mail-normal", generic.channel)
        assertFalse(generic.title.contains("stale"))
        assertFalse(generic.text.contains("stale"))

        val single = requireNotNull(alertSummaryContent(listOf(current), metadata, preview = true, fallbackChannel = "mail-normal"))
        assertEquals("private sender", single.title)
        assertEquals("private subject", single.text)
        assertEquals(current, single.latestId)
        val blank = requireNotNull(alertSummaryContent(
            listOf(current), mapOf(current to posted(current, sender = " ", subject = " ")), preview = true, fallbackChannel = "mail-normal"
        ))
        assertEquals(tr("새 메일"), blank.title)
        assertEquals(tr("제목 없음"), blank.text)
        assertNull(alertSummaryContent(emptyList(), metadata, preview = true, fallbackChannel = "mail-normal"))
    }

    @Test fun dispatchingDismissAndClearRemovesOnlyThatGroupMember() {
        val first = id()
        val second = id()
        val tracker = AlertTracker(limit = 5)
        tracker.remember(first, "INBOX")
        tracker.remember(second, "INBOX")
        assertTrue(tracker.remove(first))
        assertEquals(listOf(second), tracker.ids())
        assertNotNull(alertSummaryContent(tracker.ids(), emptyMap(), preview = false, fallbackChannel = "mail-normal"))
        tracker.clear()
        assertTrue(tracker.isEmpty())
        assertNull(alertSummaryContent(tracker.ids(), emptyMap(), preview = false, fallbackChannel = "mail-normal"))
    }

    @Test fun badgeNumberUsesAuthoritativeUnreadAndPreservesUnknownState() {
        assertEquals(7, badgeNotificationNumber(showAppBadge = true, totalUnread = 7, storedUnread = 3))
        assertEquals(0, badgeNotificationNumber(showAppBadge = true, totalUnread = 0, storedUnread = 3))
        assertEquals(0, badgeNotificationNumber(showAppBadge = true, totalUnread = -4, storedUnread = 3))
        assertEquals(3, badgeNotificationNumber(showAppBadge = true, totalUnread = null, storedUnread = 3))
        assertNull(badgeNotificationNumber(showAppBadge = true, totalUnread = null, storedUnread = null))
        assertNull(badgeNotificationNumber(showAppBadge = true, totalUnread = null, storedUnread = -1))
        assertEquals(0, badgeNotificationNumber(showAppBadge = false, totalUnread = 9, storedUnread = 3))
        assertEquals(0, badgeNotificationNumber(showAppBadge = false, totalUnread = null, storedUnread = null))
    }

    @Test fun onlyAlertChildrenAndSummaryCarryBadgeNumbers() {
        assertTrue(isBadgedAlertNotification(MAIL_ALERT_ID))
        assertTrue(isBadgedAlertNotification(MAIL_SUMMARY_ID))
        assertFalse(isBadgedAlertNotification(MONITOR_ID))
        assertFalse(isBadgedAlertNotification(ALERT_FAILED_ID))
    }
}
