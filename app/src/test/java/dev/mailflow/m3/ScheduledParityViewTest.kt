package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class ScheduledParityViewTest {
    private fun row(overrides: Map<String, Any?> = emptyMap()): JSONObject {
        val base = JSONObject()
            .put("id", "a")
            .put("accountId", "acct")
            .put("status", "scheduled")
            .put("sendAt", "2026-10-26T07:00:00.000Z")
            .put("timeZone", "Europe/Berlin")
            .put("version", 1)
            .put("attempts", 0)
            .put("sentAt", JSONObject.NULL)
            .put("sentLate", false)
            .put("pauseReason", JSONObject.NULL)
            .put("failureCode", JSONObject.NULL)
            .put("failureDetail", JSONObject.NULL)
            .put("summary", JSONObject()
                .put("subject", "Q4 numbers")
                .put("to", JSONArray().put("Alice <alice@example.invalid>").put("bob@example.invalid"))
                .put("ccCount", 0).put("bccCount", 0).put("snippet", "Here").put("attachmentCount", 0))
            .put("result", JSONObject.NULL)
        for ((key, value) in overrides) base.put(key, value ?: JSONObject.NULL)
        return base
    }

    private fun ids(list: List<JSONObject>) = list.map { it.str("id") }

    @Test fun groupingSortsAttentionUpcomingSentAndRestorableDeleted() {
        val list = listOf(
            row(mapOf("id" to "s2", "sendAt" to "2026-10-28T07:00:00Z")),
            row(mapOf("id" to "sent-old", "status" to "sent", "sentAt" to "2026-10-20T07:00:00Z")),
            row(mapOf("id" to "f", "status" to "failed", "sendAt" to "2026-10-27T07:00:00Z")),
            row(mapOf("id" to "e", "status" to "editing", "sendAt" to "2026-10-25T07:00:00Z")),
            row(mapOf("id" to "u", "status" to "uncertain", "sendAt" to "2026-10-21T07:00:00Z")),
            row(mapOf("id" to "sent-new", "status" to "sent", "sentAt" to "2026-10-23T07:00:00Z")),
            row(mapOf("id" to "p", "status" to "paused", "sendAt" to "2026-10-22T07:00:00Z")),
            row(mapOf("id" to "x", "status" to "sending", "sendAt" to "2026-10-24T07:00:00Z")),
            row(mapOf("id" to "c", "status" to "cancelled")),
            row(mapOf("id" to "d1", "status" to "cancelled", "restoreUntil" to "2026-10-27T09:05:00Z")),
            row(mapOf("id" to "d2", "status" to "cancelled", "restoreUntil" to "2026-10-27T09:08:00Z")),
            row(mapOf("id" to "gone", "status" to "cancelled", "restoreUntil" to "2026-10-27T08:59:00Z"))
        )
        val now = Instant.parse("2026-10-27T09:00:00Z").toEpochMilli()
        val groups = groupScheduled(list, now)
        assertEquals(listOf("d2", "d1"), ids(groups.deleted))
        assertEquals(Instant.parse("2026-10-27T09:05:00Z").toEpochMilli(), nextRestoreEnd(list, now))
        assertNull(nextRestoreEnd(listOf(row()), now))
        assertEquals(listOf("u", "p", "f"), ids(groups.attention))
        assertEquals(listOf("x", "e", "s2"), ids(groups.upcoming))
        assertEquals(listOf("sent-new", "sent-old"), ids(groups.sent))
    }

    @Test fun actionsFollowTheServerStateMachine() {
        assertEquals(listOf(ScheduledAction.EDIT, ScheduledAction.RESCHEDULE, ScheduledAction.SEND_NOW,
            ScheduledAction.CANCEL, ScheduledAction.DELETE), scheduledRowActions(row()))
        assertEquals(listOf(ScheduledAction.EDIT, ScheduledAction.RESCHEDULE, ScheduledAction.CANCEL, ScheduledAction.DELETE),
            scheduledRowActions(row(mapOf("sendingNow" to true))))
        assertEquals(listOf(ScheduledAction.EDIT, ScheduledAction.CANCEL, ScheduledAction.DELETE),
            scheduledRowActions(row(mapOf("status" to "editing"))))
        assertTrue(scheduledRowActions(row(mapOf("status" to "sending"))).isEmpty())
        assertEquals(listOf(ScheduledAction.EDIT, ScheduledAction.RESUME, ScheduledAction.RESCHEDULE,
            ScheduledAction.SEND_NOW, ScheduledAction.CANCEL, ScheduledAction.DELETE),
            scheduledRowActions(row(mapOf("status" to "paused"))))
        assertEquals(listOf(ScheduledAction.EDIT, ScheduledAction.RESUME, ScheduledAction.RESCHEDULE,
            ScheduledAction.SEND_NOW, ScheduledAction.CANCEL, ScheduledAction.DELETE),
            scheduledRowActions(row(mapOf("status" to "failed"))))
        assertEquals(listOf(ScheduledAction.SEND_ANYWAY, ScheduledAction.MARK_SENT, ScheduledAction.EDIT,
            ScheduledAction.RESCHEDULE, ScheduledAction.CANCEL, ScheduledAction.DELETE),
            scheduledRowActions(row(mapOf("status" to "uncertain"))))
        val sent = row(mapOf("status" to "sent",
            "result" to JSONObject().put("sentFolder", "Sent").put("messageId", "<m@x>")))
        assertEquals(listOf(ScheduledAction.VIEW_SENT, ScheduledAction.REMOVE), scheduledRowActions(sent))
        assertEquals(ScheduledAction.VIEW_SENT, scheduledPrimaryAction(sent))
        assertEquals(listOf(ScheduledAction.REMOVE), scheduledRowActions(row(mapOf("status" to "sent",
            "result" to JSONObject().put("sentFolder", JSONObject.NULL).put("messageId", JSONObject.NULL)))))
        assertEquals(listOf(ScheduledAction.RESTORE, ScheduledAction.DELETE),
            scheduledRowActions(row(mapOf("status" to "cancelled"))))
        assertEquals(listOf(ScheduledAction.RESTORE), scheduledHoverActions(row(mapOf("status" to "cancelled"))))
        assertNull(scheduledPrimaryAction(row(mapOf("status" to "cancelled"))))
        assertNull(scheduledPrimaryAction(row(mapOf("status" to "sending"))))

        assertEquals(listOf(ScheduledAction.EDIT, ScheduledAction.RESCHEDULE, ScheduledAction.SEND_NOW, ScheduledAction.CANCEL),
            scheduledHoverActions(row()))
        assertEquals(listOf(ScheduledAction.EDIT, ScheduledAction.RESCHEDULE, ScheduledAction.RESUME, ScheduledAction.CANCEL),
            scheduledHoverActions(row(mapOf("status" to "paused"))))
        assertEquals(listOf(ScheduledAction.EDIT, ScheduledAction.RESCHEDULE, ScheduledAction.SEND_ANYWAY, ScheduledAction.CANCEL),
            scheduledHoverActions(row(mapOf("status" to "uncertain"))))

        assertEquals(tr("다시 시도"), scheduledActionLabel(ScheduledAction.RESUME, row(mapOf("status" to "failed"))))
        assertEquals(tr("다시 시작"), scheduledActionLabel(ScheduledAction.RESUME, row(mapOf("status" to "paused"))))
        assertEquals(tr("여기서 수정"), scheduledActionLabel(ScheduledAction.EDIT, row(mapOf("status" to "editing"))))
        assertEquals(tr("편집"), scheduledActionLabel(ScheduledAction.EDIT, row()))
        assertEquals(tr("삭제"), scheduledActionLabel(ScheduledAction.CANCEL, row()))
    }

    @Test fun chipsReasonsAndFailureDetailsHaveWordsForEveryCode() {
        assertEquals("scheduled.chip.deleted", scheduledChipKey(row(mapOf("status" to "cancelled"))))
        assertEquals("scheduled.reason.deleted", scheduledReasonKey(row(mapOf("status" to "cancelled"))))
        assertNull(scheduledChipKey(row()))
        assertNull(scheduledReasonKey(row()))
        assertEquals("scheduled.chip.sending", scheduledChipKey(row(mapOf("status" to "sending"))))
        assertEquals("scheduled.chip.editing", scheduledChipKey(row(mapOf("status" to "editing"))))
        assertEquals("scheduled.chip.failed", scheduledChipKey(row(mapOf("status" to "failed"))))
        assertEquals("scheduled.chip.paused", scheduledChipKey(row(mapOf("status" to "paused"))))
        assertEquals("scheduled.chip.uncertain", scheduledChipKey(row(mapOf("status" to "uncertain"))))
        assertEquals("scheduled.chip.sent", scheduledChipKey(row(mapOf("status" to "sent"))))
        assertEquals("scheduled.chip.sentLate", scheduledChipKey(row(mapOf("status" to "sent", "sentLate" to true))))
        assertEquals("scheduled.chip.retrying", scheduledChipKey(row(mapOf("attempts" to 1, "failureCode" to "transient"))))

        val pauses = mapOf(
            "overdue" to "overdue", "restored" to "restored", "edit_abandoned" to "editAbandoned",
            "account_disabled" to "accountDisabled", "needs_reauth" to "needsReauth", "user" to "user"
        )
        for ((code, key) in pauses) assertEquals("scheduled.reason.$key",
            scheduledReasonKey(row(mapOf("status" to "paused", "pauseReason" to code))))
        val failures = mapOf(
            "smtp_rejected" to "smtpRejected", "too_large" to "tooLarge", "config" to "config", "tls" to "tls",
            "invalid_message" to "invalidMessage", "alias_missing" to "aliasMissing", "decrypt_failed" to "decryptFailed",
            "account_missing" to "accountMissing", "gave_up" to "gaveUp"
        )
        for ((code, key) in failures) assertEquals("scheduled.reason.$key",
            scheduledReasonKey(row(mapOf("status" to "failed", "failureCode" to code))))
        assertEquals("compose.smtpAuthDisabled", scheduledReasonKey(row(mapOf("status" to "failed", "failureCode" to "smtp_auth_disabled"))))
        assertEquals("scheduled.reason.failed", scheduledReasonKey(row(mapOf("status" to "failed", "failureCode" to "new"))))
        assertEquals("scheduled.reason.paused", scheduledReasonKey(row(mapOf("status" to "paused", "pauseReason" to "later"))))
        assertEquals("scheduled.reason.uncertain", scheduledReasonKey(row(mapOf("status" to "uncertain"))))
        assertEquals("scheduled.reason.retrying", scheduledReasonKey(row(mapOf("attempts" to 2, "failureCode" to "smtp_temporary"))))
        val retry = scheduledReason(row(mapOf("attempts" to 2, "failureCode" to "smtp_temporary",
            "dueAt" to "2026-10-26T08:00:00Z")), Instant.parse("2026-10-26T07:00:00Z"), ZoneId.of("UTC"), Locale.US, clock = "24")!!
        assertTrue(retry.contains("08:00"))

        assertNull(scheduledFailureDetail(row(mapOf("failureDetail" to "Try again later"))))
        assertNull(scheduledFailureDetail(row(mapOf("status" to "sent", "failureDetail" to "boom"))))
        val detail = row(mapOf("status" to "failed", "failureCode" to "smtp_rejected", "failureDetail" to "550 5.1.1 User unknown"))
        assertTrue(scheduledFailureDetailText(detail)!!.contains("550 5.1.1"))
    }

    @Test fun recipientsPreferNamesAndCountHiddenCopies() {
        assertEquals("Alice A.", scheduledAddressName("\"Alice A.\" <alice@x>"))
        assertEquals("bob@x", scheduledAddressName("<bob@x>"))
        assertEquals("c@x", scheduledAddressName(JSONObject().put("name", "").put("address", "c@x")))
        val summary = JSONObject().put("to", JSONArray().put("Alice <a@x>").put("b@x").put("Carol <c@x>"))
            .put("ccCount", 1).put("bccCount", 1)
        val result = recipientsOf(summary)
        assertEquals(listOf("Alice", "b@x"), result.names)
        assertEquals(3, result.more)
        assertEquals(RecipientSummary(emptyList(), 0), recipientsOf(null))
    }

    @Test fun sentNotesReportLateRefusedDeferredAndMissingCopy() {
        val now = Instant.parse("2026-10-26T12:00:00Z")
        val utc = ZoneId.of("UTC")
        val notes = scheduledSentNotes(row(mapOf(
            "status" to "sent", "sentLate" to true, "sentAt" to "2026-10-26T10:42:00Z",
            "result" to JSONObject()
                .put("sentFolder", JSONObject.NULL).put("messageId", "<m@x>")
                .put("sentCopySaved", false).put("sentCopyReason", "no_sent_folder")
                .put("rejected", JSONArray().put("x@y"))
                .put("deferred", JSONArray().put("d@y").put("e@y"))
                .put("lateReason", "offline")
        )), now, utc, Locale.US)
        assertEquals(listOf("late", "rejected", "deferred", "copy"), notes.map { it.key })
        assertTrue(notes[0].text.contains("10:42"))
        assertTrue(notes[1].text.contains("x@y"))
        assertTrue(notes[2].text.contains("d@y, e@y"))
        assertEquals(tr("사본이 저장되지 않음: 계정에 보낸 편지함이 없습니다."), notes[3].text)

        val delayed = scheduledSentNotes(row(mapOf(
            "status" to "sent", "sentLate" to true, "sentAt" to "2026-10-26T10:00:00Z",
            "result" to JSONObject().put("messageId", "<m@x>").put("sentCopySaved", false)
                .put("sentCopyReason", "not_in_sent").put("lateReason", "retried")
                .put("rejected", JSONArray()).put("deferred", JSONArray())
        )), now, utc, Locale.US)
        assertEquals("late", delayed[0].key)
        assertEquals(tr("보낸 편지함에 사본을 저장할 수 없었습니다."), delayed[1].text)

        val clean = scheduledSentNotes(row(mapOf("status" to "sent",
            "result" to JSONObject().put("sentFolder", "Sent").put("messageId", "<m@x>")
                .put("sentCopySaved", true).put("rejected", JSONArray()).put("deferred", JSONArray()))), now, utc, Locale.US)
        assertTrue(clean.isEmpty())
        val marked = scheduledSentNotes(row(mapOf("status" to "sent",
            "result" to JSONObject().put("sentFolder", JSONObject.NULL).put("messageId", JSONObject.NULL)
                .put("sentCopySaved", JSONObject.NULL).put("rejected", JSONArray()).put("deferred", JSONArray()))), now, utc, Locale.US)
        assertEquals(listOf("marked"), marked.map { it.key })
        assertEquals(tr("보냄으로 표시했습니다."), marked[0].text)
        assertTrue(scheduledSentNotes(row(), now, utc, Locale.US).isEmpty())
    }

    @Test fun summaryIsPreservedForSentRowsAndCountsComeFromServerShape() {
        val old = row()
        val sent = row(mapOf("id" to "a", "status" to "sent", "summary" to null,
            "result" to JSONObject().put("messageId", "<m@x>")))
        val merged = mergeScheduledRows(listOf(old), listOf(sent))
        assertEquals("Q4 numbers", merged.single().getJSONObject("summary").str("subject"))

        val counts = scheduledCountsFromServer(JSONObject().put("scheduled",
            JSONObject().put("pending", 2).put("attention", 1)))
        assertEquals(ScheduledCounts(2, 1), counts)
        assertNull(scheduledCountsFromServer(JSONObject()))
        assertEquals(ScheduledCounts(1, 1), scheduledCounts(listOf(
            row(mapOf("id" to "s")), row(mapOf("id" to "f", "status" to "failed")),
            row(mapOf("id" to "c", "status" to "cancelled"))
        ), Instant.parse("2026-10-26T06:00:00Z").toEpochMilli()))
    }

    @Test fun changeNoticesTellOnlyServerCausedTransitions() {
        val before = listOf(
            row(mapOf("id" to "a", "status" to "sending")),
            row(mapOf("id" to "b", "status" to "scheduled")),
            row(mapOf("id" to "c", "status" to "editing")),
            row(mapOf("id" to "d", "status" to "editing")),
            row(mapOf("id" to "e", "status" to "scheduled")),
            row(mapOf("id" to "f", "status" to "uncertain")),
            row(mapOf("id" to "g", "status" to "scheduled"))
        )
        val after = listOf(
            row(mapOf("id" to "a", "status" to "sent", "summary" to null)),
            row(mapOf("id" to "b", "status" to "failed", "failureCode" to "smtp_rejected")),
            row(mapOf("id" to "c", "status" to "paused", "pauseReason" to "edit_abandoned")),
            row(mapOf("id" to "d", "status" to "failed")),
            row(mapOf("id" to "e", "status" to "paused", "pauseReason" to "user")),
            row(mapOf("id" to "f", "status" to "sent", "summary" to null)),
            row(mapOf("id" to "g", "status" to "scheduled")),
            row(mapOf("id" to "new", "status" to "failed"))
        )
        val notices = changeNotices(before, after)
        assertEquals(listOf(ScheduledNoticeKind.SENT to "a", ScheduledNoticeKind.ATTENTION to "b",
            ScheduledNoticeKind.ATTENTION to "c"), notices.map { it.kind to it.row.str("id") })
        assertEquals("Q4 numbers", notices[0].summary!!.str("subject"))
        assertTrue(changeNotices(null, after).isEmpty())

        val sent = scheduledNoticeToast(ScheduledNotice(ScheduledNoticeKind.SENT,
            row(mapOf("id" to "a", "status" to "sent",
                "result" to JSONObject().put("sentFolder", "Sent").put("messageId", "<m@x>"))),
            notices[0].summary))
        assertEquals(tr("예약 메시지를 보냈습니다"), sent.title)
        assertEquals("Q4 numbers", sent.body)
        assertEquals(tr("보기"), sent.actionLabel)
        assertTrue(sent.openSentCopy)

        val lost = scheduledNoticeToast(ScheduledNotice(ScheduledNoticeKind.SENT,
            row(mapOf("id" to "b", "status" to "sent", "result" to JSONObject())), null))
        assertEquals(tr("보낸 메시지"), lost.body)
        assertFalse(lost.openSentCopy)

        val attention = scheduledNoticeToast(ScheduledNotice(ScheduledNoticeKind.ATTENTION,
            row(mapOf("id" to "c", "status" to "failed", "failureCode" to "tls")), notices[0].summary))
        assertEquals("Q4 numbers", attention.title)
        assertTrue(attention.alert)
        assertEquals(tr("열기"), attention.actionLabel)
        assertTrue(attention.body.contains(tr("보내지 않음: {1}", tr("메일 서버와의 보안 연결에 실패했습니다."))))
    }

    @Test fun pushLinksOnlyAcceptUuidQueryIds() {
        assertEquals("22222222-2222-4222-8222-222222222222",
            scheduledLinkId("/?scheduled=22222222-2222-4222-8222-222222222222"))
        assertEquals("22222222-2222-4222-8222-222222222222",
            scheduledLinkId("https://mail.example/?scheduled=22222222-2222-4222-8222-222222222222&x=1"))
        assertNull(scheduledLinkId("https://mail.example/?scheduled=../../etc"))
        assertNull(scheduledLinkId("/?m=abc"))
        assertNull(scheduledLinkId("http://[bad"))
    }
}
