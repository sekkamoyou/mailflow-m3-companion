package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class M3ReaderModelTest {
    @Test fun swipeRequiresHalfOfTheActualReaderPaneInEitherDirection() {
        for (direction in listOf(1f, -1f)) {
            assertEquals(false, m3ReaderSwipeAccepted(199f * direction, 400))
            assertEquals(true, m3ReaderSwipeAccepted(200f * direction, 400))
            assertEquals(false, m3ReaderSwipeAccepted(200f * direction, 401))
            assertEquals(true, m3ReaderSwipeAccepted(201f * direction, 401))
        }
        assertEquals(false, m3ReaderSwipeAccepted(1f, 0))
    }

    private fun row(
        id: String,
        account: String = "a",
        thread: String = "",
        messageId: String = "",
        date: String = "2026-01-02T03:04:05Z",
        subject: String = "Subject $id"
    ) = json(
        "id" to id, "account_id" to account, "thread_id" to thread,
        "message_id" to messageId, "date" to date, "subject" to subject
    )

    @Test fun replySplitFollowsDefaultAndOffersTheOtherMode() {
        val replyDefault = m3ReaderReplyChoices(false)
        assertEquals("reply", replyDefault.first.mode)
        assertEquals(tr("답장"), replyDefault.first.label)
        assertEquals("replyAll", replyDefault.second.mode)
        assertEquals(tr("전체 답장"), replyDefault.second.label)

        val allDefault = m3ReaderReplyChoices(true)
        assertEquals("replyAll", allDefault.first.mode)
        assertEquals(tr("전체 답장"), allDefault.first.label)
        assertEquals("reply", allDefault.second.mode)
        assertEquals(tr("답장"), allDefault.second.label)
    }

    @Test fun headerSubjectUsesResolvedValueAndSafeFallback() {
        val message = json("subject" to "  Quarterly\nreport  ")
        assertEquals("Quarterly report", m3ReaderHeaderSubject(message))
        assertEquals("Resolved subject", m3ReaderHeaderSubject(message, " Resolved\t subject "))
        assertEquals(tr("(제목 없음)"), m3ReaderHeaderSubject(json("subject" to "(no subject)")))
        assertEquals(tr("(제목 없음)"), m3ReaderHeaderSubject(JSONObject()))
    }

    @Test fun backBarNeighborsUseRowOrThread() {
        val first = row("1", thread = "<t@example.org>")
        val second = row("2", thread = "<t@example.org>")
        val third = row("3")
        val list = listOf(first, second, third)
        assertEquals(null to second, m3ReaderNeighbors(list, first))
        assertEquals(first to third, m3ReaderNeighbors(list, second))
        assertEquals(null to second, m3ReaderNeighbors(list, row("other", thread = "<t@example.org>")))
        assertEquals(null to null, m3ReaderNeighbors(list, row("other", account = "b", thread = "<t@example.org>")))
        assertEquals(second to null, m3ReaderNeighbors(list, third))
        assertEquals(null to null, m3ReaderNeighbors(list, row("missing")))
    }

    @Test fun shortcutSlotsFitAtMostFourFortyEightDpActions() {
        assertEquals(4, m3ReaderShortcutSlots(211))
        assertEquals(3, m3ReaderShortcutSlots(160))
        assertEquals(0, m3ReaderShortcutSlots(0))
        assertEquals(2, m3ReaderShortcutSlots(120, max = 2))
        assertEquals(0, m3ReaderShortcutSlots(-10))
    }

    @Test fun conversationRowsSortChronologicallyAndDedupeWithinAccount() {
        val older = row("old", date = "2026-01-02T01:00:00Z", messageId = "<m1@example.org>")
        val newer = row("new", date = "2026-01-02T03:00:00Z", messageId = "<m2@example.org>")
        val duplicate = row("dup", date = "2026-01-02T02:00:00Z", messageId = "<m1@example.org>")
        val otherAccount = row("other", account = "b", date = "2026-01-02T02:00:00Z", messageId = "<m1@example.org>")
        val ordered = readerConversationRows(listOf(newer, duplicate, otherAccount, older))
        assertEquals(listOf("old", "other", "new"), ordered.map { it.id })
    }

    @Test fun conversationRowsDropBlankIdentityAndKeepStableEqualDates() {
        val noIdentity = JSONObject()
        val a = row("a", date = "2026-01-02T03:04:05Z")
        val b = row("b", date = "2026-01-02T03:04:05Z")
        val ordered = readerConversationRows(listOf(b, noIdentity, a))
        assertEquals(listOf("b", "a"), ordered.map { it.id })
        assertNull(readerConversationRows(listOf(noIdentity)).firstOrNull())
    }
}
