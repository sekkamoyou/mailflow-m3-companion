package dev.mailflow.m3

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class ScheduledParityModelTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val utc = ZoneId.of("UTC")

    private fun row(extra: Map<String, Any?> = emptyMap(), id: String = "a", status: String = "scheduled"): JSONObject {
        val base = json(
            "id" to id, "accountId" to "acct", "status" to status, "sendAt" to "2026-10-26T07:00:00.000Z",
            "timeZone" to "Europe/Berlin", "version" to 1, "attempts" to 0, "sentLate" to false,
            "restoreUntil" to null, "sentAt" to null, "pauseReason" to null, "failureCode" to null, "failureDetail" to null,
            "summary" to json(
                "subject" to "Q4 numbers",
                "to" to JSONArray().put("Alice <alice@example.invalid>").put("bob@example.invalid"),
                "ccCount" to 0, "bccCount" to 0, "snippet" to "Here", "attachmentCount" to 0
            ),
            "result" to null
        )
        for ((key, value) in extra) base.put(key, value ?: JSONObject.NULL)
        return base
    }

    private class FakeApi(override val demo: Boolean = false) : MailApi {
        val calls = mutableListOf<Triple<String, String, JSONObject?>>()
        var handler: (String, String, JSONObject?) -> Any = { _, _, _ -> JSONObject() }
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add(Triple(method, path, body))
            return handler(method, path, body)
        }
        override suspend fun download(path: String, output: OutputStream) = error("unexpected download")
    }

    @Test fun presetsAndCustomTimesFollowLocalWallClockAndDst() {
        val now = Instant.parse("2026-10-24T18:00:00Z")
        val presets = schedulePresets(now, berlin)
        assertEquals(listOf("tomorrowMorning", "tomorrowAfternoon", "mondayMorning"), presets.map { it.id })
        assertEquals("2026-10-25T07:00:00Z", presets[0].at.toString())
        assertEquals("2026-10-25T12:00:00Z", presets[1].at.toString())
        assertEquals("2026-10-26T07:00:00Z", presets[2].at.toString())

        val sunday = schedulePresets(Instant.parse("2026-10-25T17:00:00Z"), berlin)
        assertEquals(listOf("tomorrowMorning", "tomorrowAfternoon"), sunday.map { it.id })

        val before16 = schedulePresets(Instant.parse("2026-10-27T14:59:00Z"), berlin)
        assertEquals(listOf("laterToday", "tomorrowMorning", "tomorrowAfternoon", "mondayMorning"), before16.map { it.id })
        assertEquals("2026-10-27T17:00:00Z", before16[0].at.toString())
        assertEquals(listOf("tomorrowMorning", "tomorrowAfternoon", "mondayMorning"),
            schedulePresets(Instant.parse("2026-10-27T15:00:00Z"), berlin).map { it.id })
        assertEquals("2026-11-02T07:00:00Z",
            schedulePresets(Instant.parse("2026-10-26T09:00:00Z"), berlin).first { it.id == "mondayMorning" }.at.toString())

        val la = ZoneId.of("America/Los_Angeles")
        val evening = Instant.parse("2026-10-25T04:30:00Z")
        assertEquals("2026-10-25T15:00:00Z", schedulePresets(evening, la).first().at.toString())
        assertEquals(LocalDate.of(2026, 10, 24), scheduleDateBounds(evening, la).first)

        assertEquals("2026-03-29T01:30:00Z", resolveScheduleCustom("2026-03-29", "02:30", berlin).toString())
        assertNull(resolveScheduleCustom("2026-02-30", "08:00", berlin))
        assertNull(resolveScheduleCustom("2026-10-28", "24:00", berlin))
        assertNull(resolveScheduleCustom("", "08:00", berlin))
        val default = defaultCustomSchedule(now, berlin)
        assertEquals("2026-10-25T08:00", localDateTimeValue(default.atZone(berlin)))
        assertEquals(default, resolveScheduleLocalDateTime(localDateTimeValue(default.atZone(berlin)), berlin))
    }

    @Test fun timeLimitsFormattingAndClockSkew() {
        val now = Instant.parse("2026-10-24T10:00:00Z")
        assertEquals(SendTimeProblem.PAST, scheduleTimeProblem(now.minusSeconds(1), now))
        assertEquals(SendTimeProblem.TOO_SOON, scheduleTimeProblem(now.plusSeconds(59), now))
        assertNull(scheduleTimeProblem(now.plusSeconds(60), now))
        assertNull(scheduleTimeProblem(now.plusMillis(SCHEDULE_MAX_AHEAD_MS), now))
        assertEquals(SendTimeProblem.TOO_FAR, scheduleTimeProblem(now.plusMillis(SCHEDULE_MAX_AHEAD_MS + 1), now))
        assertEquals(SendTimeProblem.INVALID, scheduleTimeProblem(null, now))

        assertEquals("Sun, Oct 25, 8:00 AM",
            formatSendAt(Instant.parse("2026-10-25T07:00:00Z"), berlin, Locale.US, now))
        assertEquals("Mon, Jan 4, 2027, 8:00 AM",
            formatSendAt(Instant.parse("2027-01-04T07:00:00Z"), berlin, Locale.US, now))
        assertEquals(300_000L, clockSkewMs("2026-10-24T10:05:00Z", now))
        assertEquals(-180_000L, clockSkewMs("2026-10-24T09:57:00Z", now))
        assertNull(clockSkewMs("2026-10-24T10:00:30Z", now))
        assertNull(clockSkewMs("nope", now))

        val err = ApiError(400, json("error" to "Too soon", "code" to "too_soon", "serverNow" to "2026-10-24T10:07:00Z"))
        val text = scheduleErrorText(err, now, utc, Locale.US)
        assertTrue(text.contains(tr("지금부터 최소 1분 이후의 시간을 선택하세요.")))
        assertTrue(text.contains("7"))
        val noSkew = ApiError(400, json("error" to "Too soon", "code" to "too_soon", "serverNow" to "2026-10-24T10:00:20Z"))
        assertEquals(tr("지금부터 최소 1분 이후의 시간을 선택하세요."), scheduleErrorText(noSkew, now, utc, Locale.US))

        val conflict = ApiError(409, json("error" to "x", "code" to "version_conflict"))
        assertEquals(tr("이 메시지가 다른 곳에서 변경되었습니다. 최신 버전을 보려면 닫고 예약됨에서 다시 여세요."),
            scheduleErrorText(conflict, now, utc, Locale.US))
        assertEquals(tr("이 메시지는 다른 창에서 열려 있습니다."),
            scheduledActionErrorText(ApiError(409, json("error" to "x", "code" to "held_elsewhere")), now, utc, Locale.US))
        assertEquals(tr("이미 보냈습니다."),
            scheduledActionErrorText(ApiError(409, json("error" to "sent", "status" to "sent")), now, utc, Locale.US))
        assertEquals(tr("이 예약 메시지는 더 이상 없습니다."),
            scheduledActionErrorText(ApiError(404, json("error" to "missing")), now, utc, Locale.US))
        assertEquals(tr("예약할 수 있는 메시지 수가 이미 가득 찼습니다. 먼저 일부를 보내거나 삭제하세요."),
            scheduleErrorText(ApiError(422, json("error" to "x", "code" to "too_many")), now, utc, Locale.US))
    }

    @Test fun groupingActionsReasonsNotesAndNoticesMatchTheWeb() {
        val list = listOf(
            row(mapOf("sendAt" to "2026-10-28T07:00:00Z"), "s2"),
            row(mapOf("sentAt" to "2026-10-20T07:00:00Z"), "sent-old", "sent"),
            row(mapOf("sendAt" to "2026-10-27T07:00:00Z"), "f", "failed"),
            row(mapOf("sendAt" to "2026-10-25T07:00:00Z"), "e", "editing"),
            row(mapOf("sendAt" to "2026-10-21T07:00:00Z"), "u", "uncertain"),
            row(mapOf("sentAt" to "2026-10-23T07:00:00Z"), "sent-new", "sent"),
            row(mapOf("sendAt" to "2026-10-22T07:00:00Z"), "p", "paused"),
            row(mapOf("sendAt" to "2026-10-24T07:00:00Z"), "x", "sending"),
            row(emptyMap(), "c", "cancelled"),
            row(mapOf("restoreUntil" to "2026-10-27T09:05:00Z"), "d1", "cancelled"),
            row(mapOf("restoreUntil" to "2026-10-27T09:08:00Z"), "d2", "cancelled"),
            row(mapOf("restoreUntil" to "2026-10-27T08:59:00Z"), "gone", "cancelled")
        )
        val now = Instant.parse("2026-10-27T09:00:00Z").toEpochMilli()
        val groups = groupScheduled(list, now)
        assertEquals(listOf("d2", "d1"), groups.deleted.map { it.str("id") })
        assertEquals(Instant.parse("2026-10-27T09:05:00Z").toEpochMilli(), nextRestoreEnd(list, now))
        assertNull(nextRestoreEnd(listOf(row()), now))
        assertEquals(listOf("u", "p", "f"), groups.attention.map { it.str("id") })
        assertEquals(listOf("x", "e", "s2"), groups.upcoming.map { it.str("id") })
        assertEquals(listOf("sent-new", "sent-old"), groups.sent.map { it.str("id") })

        assertEquals(listOf(ScheduledAction.EDIT, ScheduledAction.RESCHEDULE, ScheduledAction.SEND_NOW,
            ScheduledAction.CANCEL, ScheduledAction.DELETE), scheduledRowActions(row()))
        assertEquals(listOf(ScheduledAction.EDIT, ScheduledAction.RESCHEDULE, ScheduledAction.CANCEL, ScheduledAction.DELETE),
            scheduledRowActions(row(mapOf("sendingNow" to true))))
        assertEquals(listOf(ScheduledAction.EDIT, ScheduledAction.CANCEL, ScheduledAction.DELETE),
            scheduledRowActions(row(status = "editing")))
        assertTrue(scheduledRowActions(row(status = "sending")).isEmpty())
        assertEquals(listOf(ScheduledAction.EDIT, ScheduledAction.RESUME, ScheduledAction.RESCHEDULE,
            ScheduledAction.SEND_NOW, ScheduledAction.CANCEL, ScheduledAction.DELETE), scheduledRowActions(row(status = "paused")))
        assertEquals(listOf(ScheduledAction.SEND_ANYWAY, ScheduledAction.MARK_SENT, ScheduledAction.EDIT,
            ScheduledAction.RESCHEDULE, ScheduledAction.CANCEL, ScheduledAction.DELETE), scheduledRowActions(row(status = "uncertain")))
        val sent = row(mapOf("result" to json("sentFolder" to "Sent", "messageId" to "<m@x>")), "s", "sent")
        assertEquals(listOf(ScheduledAction.VIEW_SENT, ScheduledAction.REMOVE), scheduledRowActions(sent))
        assertEquals(ScheduledAction.VIEW_SENT, scheduledPrimaryAction(sent))
        assertEquals(listOf(ScheduledAction.RESTORE, ScheduledAction.DELETE), scheduledRowActions(row(status = "cancelled")))
        assertEquals(listOf(ScheduledAction.RESTORE), scheduledHoverActions(row(status = "cancelled")))
        assertEquals(tr("다시 시도"), scheduledActionLabel(ScheduledAction.RESUME, row(status = "failed")))
        assertEquals(tr("다시 시작"), scheduledActionLabel(ScheduledAction.RESUME, row(status = "paused")))

        assertEquals("scheduled.chip.deleted", scheduledChipKey(row(status = "cancelled")))
        assertEquals("scheduled.reason.deleted", scheduledReasonKey(row(status = "cancelled")))
        assertNull(scheduledChipKey(row()))
        assertNull(scheduledReasonKey(row()))
        assertEquals("scheduled.chip.sentLate", scheduledChipKey(row(mapOf("sentLate" to true), status = "sent")))
        assertEquals("scheduled.chip.retrying", scheduledChipKey(row(mapOf("attempts" to 1, "failureCode" to "transient"))))
        assertEquals("scheduled.reason.retrying", scheduledReasonKey(row(mapOf("attempts" to 1, "failureCode" to "transient"))))
        assertEquals("scheduled.reason.smtpRejected", scheduledReasonKey(row(mapOf("failureCode" to "smtp_rejected"), status = "failed")))
        assertEquals("compose.smtpAuthDisabled", scheduledReasonKey(row(mapOf("failureCode" to "smtp_auth_disabled"), status = "failed")))
        assertEquals("scheduled.reason.editAbandoned", scheduledReasonKey(row(mapOf("pauseReason" to "edit_abandoned"), status = "paused")))
        assertEquals("scheduled.reason.uncertain", scheduledReasonKey(row(status = "uncertain")))

        val example = row()
        val summary = example.getJSONObject("summary")
        assertEquals("Alice A.", scheduledAddressName("\"Alice A.\" <alice@x>"))
        assertEquals("bob@x", scheduledAddressName("<bob@x>"))
        assertEquals(RecipientSummary(listOf("Alice", "bob@example.invalid"), 0), recipientsOf(summary))

        val notes = scheduledSentNotes(row(mapOf(
            "sentAt" to "2026-10-26T10:42:00Z", "sentLate" to true,
            "result" to json(
                "sentFolder" to null, "messageId" to "<m@x>", "sentCopySaved" to false,
                "sentCopyReason" to "no_sent_folder", "rejected" to JSONArray().put("x@y"),
                "deferred" to JSONArray().put("d@y").put("e@y"), "lateReason" to "offline"
            )
        ), "s", "sent"), Instant.parse("2026-10-26T12:00:00Z"), utc, Locale.US)
        assertEquals(listOf("late", "rejected", "deferred", "copy"), notes.map { it.key })
        assertTrue(notes[0].text.contains("10:42"))
        assertEquals(tr("사본이 저장되지 않음: 계정에 보낸 편지함이 없습니다."), notes[3].text)
        val marked = scheduledSentNotes(row(mapOf("result" to json("sentFolder" to null, "messageId" to null,
            "sentCopySaved" to null, "rejected" to JSONArray(), "deferred" to JSONArray())), "s", "sent"),
            Instant.parse("2026-10-26T12:00:00Z"), utc, Locale.US)
        assertEquals(tr("보냄으로 표시했습니다."), marked.single().text)

        val old = row()
        val sentNoSummary = row(mapOf("summary" to null, "result" to json("messageId" to "<m@x>")), "a", "sent")
        assertEquals("Q4 numbers", mergeScheduledRows(listOf(old), listOf(sentNoSummary)).single().getJSONObject("summary").str("subject"))

        val before = listOf(row(status = "scheduled"), row(status = "editing", id = "c"), row(status = "uncertain", id = "f"))
        val after = listOf(row(status = "sent", id = "a"), row(mapOf("pauseReason" to "edit_abandoned"), "c", "paused"),
            row(status = "sent", id = "f"))
        val notices = changeNotices(before, after)
        assertEquals(listOf(ScheduledNoticeKind.SENT to "a", ScheduledNoticeKind.ATTENTION to "c"), notices.map { it.kind to it.row.str("id") })
        assertTrue(changeNotices(null, after).isEmpty())
        val toast = scheduledNoticeToast(notices[0])
        assertEquals(tr("예약 메시지를 보냈습니다"), toast.title)
        assertEquals(tr("열기"), scheduledNoticeToast(notices[1]).actionLabel)

        assertEquals(ScheduledCounts(2, 1), scheduledCountsFromServer(json("scheduled" to json("pending" to 2, "attention" to 1))))
        assertNull(scheduledCountsFromServer(JSONObject()))
        assertEquals("22222222-2222-4222-8222-222222222222",
            scheduledLinkId("/?scheduled=22222222-2222-4222-8222-222222222222"))
        assertNull(scheduledLinkId("/?scheduled=../../etc"))
        assertNull(scheduledLinkId("/?m=abc"))
        assertNull(scheduledLinkId("http://[bad"))
    }

    @Test fun composeDataAndFormPreserveFieldsAttachmentsAndComposeContext() {
        val detail = json(
            "id" to "id1", "accountId" to "acct", "version" to 4, "sendAt" to "2026-10-26T07:00:00Z",
            "timeZone" to "Europe/Berlin", "status" to "scheduled",
            "spec" to json(
                "messageId" to "<m@x>", "aliasId" to "al1",
                "to" to JSONArray().put("Bob <b@x>"), "cc" to JSONArray().put("c@x"), "bcc" to JSONArray(),
                "subject" to "Re: Q4", "body" to "<p>Hi</p>", "bodyIsHtml" to true,
                "quotedBody" to "> old", "quotedBodyHtml" to "<blockquote>old</blockquote>",
                "signature" to "Maria <maria@x.com>\nR&D", "plaintextEmail" to true,
                "inReplyTo" to "<orig@x>", "references" to "<orig@x>", "priority" to "high",
                "compose" to json("isReply" to true, "isReplyAll" to true, "threadId" to "t1",
                    "originalFrom" to "Bob <b@x>", "allRecipients" to JSONArray().put("b@x"))
            ),
            "attachments" to JSONArray().put(json("index" to 0, "filename" to "q4.pdf", "size" to 10,
                "contentType" to "application/pdf", "kind" to "upload"))
        )
        val data = composeDataFromScheduled(detail)
        assertEquals(true, data.optBoolean("isReply"))
        assertEquals(true, data.optBoolean("isReplyAll"))
        assertEquals("t1", data.str("threadId"))
        assertEquals(JSONArray().put("b@x").toString(), data.getJSONArray("allRecipients").toString())
        assertEquals("acct", data.str("accountId"))
        assertEquals("al1", data.str("aliasId"))
        assertEquals("Bob <b@x>", data.getJSONArray("to").getString(0))
        assertEquals("Maria &lt;maria@x.com&gt;\nR&amp;D", data.str("signature"))
        assertEquals("high", data.str("priority"))
        assertEquals("q4.pdf", data.getJSONObject("scheduled").getJSONArray("attachments").getJSONObject(0).str("filename"))
        assertEquals(4, data.getJSONObject("scheduled").getInt("version"))

        val meta = scheduledComposeMeta(detail)
        assertEquals("replyAll", scheduledComposeMode(detail))
        assertEquals(listOf("b@x"), scheduledReplyAllRecipients(detail))
        assertEquals(scheduledComposeContextJson(meta)!!.optBoolean("isReplyAll"), true)
        val replyAll = scheduledComposeContextFor("replyAll", json("thread_id" to "t1", "from_email" to "bob@x",
            "from_name" to "Bob", "to_addresses" to JSONArray().put("me@x"), "cc_addresses" to JSONArray().put("c@x")))!!
        assertEquals("t1", replyAll.str("threadId"))
        assertEquals("Bob <bob@x>", replyAll.str("originalFrom"))
        assertTrue(scheduledComposeContextFor("new", null) == null)

        val accounts = listOf(json("id" to "acct", "email_address" to "me@example.org"))
        val options = senders(accounts)
        val formRow = json(
            "accountId" to "acct", "status" to "scheduled",
            "summary" to json("attachmentCount" to 1),
            "attachments" to JSONArray().put(json("index" to 1, "filename" to "logo.png", "contentType" to "image/png")),
            "spec" to json(
                "to" to JSONArray().put("recipient@example.org"), "cc" to JSONArray(), "bcc" to JSONArray(),
                "subject" to "Hello", "body" to "Hi", "bodyIsHtml" to false,
                "quotedBody" to "> old", "signature" to "Maria <maria@x.com>\nR&D", "plaintextEmail" to true,
                "priority" to "high", "inReplyTo" to "<orig@x>", "references" to "<orig@x>"
            )
        )
        val form = scheduledForm(formRow, options)
        assertEquals(1, form.files.single().scheduledIndex)
        assertEquals("Maria &lt;maria@x.com&gt;\nR&amp;D", form.editedSignature)
        assertTrue(form.signature)
        assertEquals("high", form.priority)
        assertEquals("recipient@example.org", form.to)
        assertTrue(form.quote != null)
        assertThrows(IllegalArgumentException::class.java) {
            scheduledForm(JSONObject(formRow.toString()).put("attachments", JSONArray()), options)
        }
    }

    @Test fun updatePayloadKeepsComposeContextAndRejectsTimesOutsideLimits() {
        val row = row(mapOf(
            "editToken" to "tok", "version" to 3, "statusBefore" to "scheduled",
            "spec" to json("compose" to json("isReply" to true, "threadId" to "t1"))
        ))
        val now = Instant.now()
        val data = JSONObject().put("to", JSONArray().put("a@b.c"))
        val updated = editedSchedulePayload(row, data, now.plusSeconds(3600), confirmed = true)
        assertEquals("tok", updated.str("editToken"))
        assertEquals(3, updated.getInt("version"))
        assertEquals(true, updated.getBoolean("confirm"))
        assertTrue(updated.has("compose"))
        assertEquals("t1", updated.getJSONObject("compose").str("threadId"))
        assertFalse(updated.has("sendNow"))
        val nowPayload = editedSchedulePayload(row, JSONObject(), null, confirmed = false)
        assertEquals(true, nowPayload.getBoolean("sendNow"))
        assertFalse(nowPayload.has("sendAt"))
        val uncertainRow = row(mapOf("editToken" to "tok", "version" to 3, "statusBefore" to "uncertain"))
        assertThrows(IllegalArgumentException::class.java) {
            editedSchedulePayload(uncertainRow, JSONObject(), now.plusSeconds(3600), confirmed = false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            editedSchedulePayload(row, JSONObject(), now.plusSeconds(10), confirmed = false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            editedSchedulePayload(row, JSONObject(), now.plusMillis(SCHEDULE_MAX_AHEAD_MS + 60_000), confirmed = false)
        }
        val resumed = scheduledResumePayload(true)
        assertEquals(true, resumed.getBoolean("confirm"))
        val resched = scheduledReschedulePayload(now.plusSeconds(3600), confirmed = true)
        assertEquals(true, resched.getBoolean("confirm"))
        assertThrows(IllegalArgumentException::class.java) { scheduledReschedulePayload(now.plusSeconds(5)) }
        assertEquals(tr("임시 메일은 파일을 5개까지 첨부할 수 있습니다."), scheduledDraftAttachmentProblem(6, 0))
        assertEquals(tr("임시 메일은 15MB, 보낼 메일은 25MB까지 첨부할 수 있습니다."), scheduledDraftAttachmentProblem(1, 16L * 1024 * 1024))
        assertNull(scheduledDraftAttachmentProblem(5, 15L * 1024 * 1024))
        val forwardRow = row(mapOf(
            "editToken" to "tok", "version" to 3, "statusBefore" to "scheduled",
            "spec" to json("compose" to json("isForward" to true))
        ))
        val forwardUpdated = editedSchedulePayload(forwardRow, JSONObject(), now.plusSeconds(3600), confirmed = false)
        assertEquals(true, forwardUpdated.getJSONObject("compose").getBoolean("isForward"))
        assertFalse(forwardUpdated.getJSONObject("compose").has("isReply"))
        val emptyForm = MailForm(null, "", "", "", "", MailDocument("Body"), emptyList(), false)
        assertNull(scheduledDraftSaveWarning(emptyForm))
        assertEquals(tr("첨부파일은 임시보관함에 저장되지 않습니다. 본문만 저장할까요?"),
            scheduledDraftSaveWarning(emptyForm.copy(files = listOf(MailFile("brief.pdf", "application/pdf")))))
    }

    @Test fun confirmationsAndErrorsCarryTheRightWording() {
        assertEquals(ScheduleConfirmKind.UNCERTAIN, scheduleConfirmKind(
            ApiError(409, json("error" to "x", "code" to "confirm_uncertain"))))
        assertEquals(ScheduleConfirmKind.RESTORED, scheduleConfirmKind(
            ApiError(409, json("error" to "x", "code" to "confirm_restored"))))
        assertNull(scheduleConfirmKind(ApiError(409, json("error" to "x", "code" to "held_elsewhere"))))
        assertEquals(ScheduleConfirmKind.UNCERTAIN, scheduledConfirmationFor(row(status = "uncertain")))
        assertEquals(ScheduleConfirmKind.UNCERTAIN, scheduledConfirmationFor(row(mapOf("statusBefore" to "uncertain"))))
        assertEquals(ScheduleConfirmKind.RESTORED, scheduledConfirmationFor(row(mapOf("pauseReason" to "restored"))))
        assertNull(scheduledConfirmationFor(row()))
        assertTrue(needsSendConfirmation(row(mapOf("pauseReason" to "restored"))))
        assertEquals(tr("이미 전달되었을 수 있습니다"), scheduleConfirmTitle(ScheduleConfirmKind.UNCERTAIN))
        assertEquals(tr("백업 복원으로 일시 중지됨"), scheduleConfirmTitle(ScheduleConfirmKind.RESTORED))
        assertEquals(tr("그래도 보내기"), scheduleConfirmGo(ScheduleConfirmKind.UNCERTAIN, sendNow = true))
        assertEquals(tr("그래도 예약"), scheduleConfirmGo(ScheduleConfirmKind.UNCERTAIN, sendNow = false))
        assertEquals(tr("여기서 보내기"), scheduleConfirmGo(ScheduleConfirmKind.RESTORED, sendNow = true))
        assertTrue(scheduleConfirmBody(ScheduleConfirmKind.UNCERTAIN).isNotBlank())
        assertTrue(scheduleWarning(row(status = "uncertain")).isNotBlank())
        assertEquals("", scheduleWarning(row()))
    }

    @Test fun editHoldRenewsTakesOverAndReleasesSafely() {
        runBlocking {
        val api = FakeApi()
        var holdToken = "tok-1"
        var holdVersion = 3
        api.handler = { method, path, body ->
            when {
                path.endsWith("/hold") -> json("editToken" to (body?.str("editToken")?.takeIf { it.isNotBlank() } ?: holdToken),
                    "editLeaseUntil" to "2026-10-26T08:00:00Z", "version" to holdVersion, "statusBefore" to "scheduled")
                path.endsWith("/release") -> json("status" to "scheduled")
                else -> JSONObject()
            }
        }
        val lost = mutableListOf<Throwable>()
        val hold = ScheduledEditHold("m1", 3, api = api, onLost = { lost.add(it) })
        val started = hold.start()
        assertTrue(started.ok)
        assertTrue(hold.isHeld())
        assertEquals("tok-1", hold.token())
        assertTrue(hold.renew())
        holdVersion = 4
        assertFalse(hold.renew())
        assertFalse(hold.isHeld())
        assertEquals("version_conflict", scheduledApiFailure(lost.single())?.code)
        assertTrue(api.calls.any { it.second.endsWith("/release") })

        val api2 = FakeApi()
        api2.handler = { _, path, body ->
            when {
                path.endsWith("/hold") -> json("editToken" to (body?.str("editToken") ?: "tok-2"), "version" to 2, "statusBefore" to "scheduled")
                path.endsWith("/release") -> json("status" to "scheduled")
                else -> JSONObject()
            }
        }
        val hold2 = ScheduledEditHold("m2", 2, api = api2)
        assertTrue(hold2.start(takeover = true).ok)
        assertEquals(true, api2.calls.first().third?.optBoolean("takeover"))
        hold2.settle()
        assertFalse(hold2.isHeld())
        hold2.release()
        assertTrue(api2.calls.none { it.second.endsWith("/release") })

        val api3 = FakeApi()
        var failRelease = true
        api3.handler = { _, path, _ ->
            when {
                path.endsWith("/hold") -> json("editToken" to "tok-3", "version" to 5, "statusBefore" to "scheduled")
                path.endsWith("/release") && failRelease -> throw ApiError(500, json("error" to "down"))
                else -> json("status" to "scheduled")
            }
        }
        val hold3 = ScheduledEditHold("m3", 5, api = api3)
        assertTrue(hold3.start().ok)
        try { hold3.handBack(keepPaused = true); fail("expected failure") } catch (_: Exception) {}
        assertTrue(hold3.isHeld())
        failRelease = false
        hold3.handBack(keepPaused = true)
        assertFalse(hold3.isHeld())
            }
    }

    @Test fun undoCreationAndSendNowUseServerTokensAndReportOutcomes() {
        runBlocking {
        val account = json("id" to "acct", "email_address" to "me@example.test",
            "aliases" to JSONArray())
        val options = senders(listOf(account))
        val seed = ComposeSeed("new", accountId = "acct")
        val form = seed.initialForm(options, JSONArray()).copy(
            sender = options.first(), to = "alice@example.invalid", subject = "Q4 numbers",
            document = MailDocument("Here")
        )
        val restore = captureComposeRestore(seed, form)
        val api = FakeApi()
        api.handler = { _, path, _ ->
            when (path) {
                "/mail/scheduled/id-1/cancel" -> json("status" to "cancelled")
                else -> error("unexpected request $path")
            }
        }
        var reopened: ComposeSeed? = null
        val result = undoScheduledCreation(api, "id-1", restore) { reopened = it }
        assertTrue(result.restored)
        assertTrue(result.cancelled)
        assertEquals("new", reopened?.mode)
        assertEquals(listOf("/mail/scheduled/id-1/cancel"), api.calls.map { it.second })
        assertTrue(api.calls.none { it.second.endsWith("/restore") || it.second.endsWith("/hold") ||
            it.second.endsWith("/send") || it.second.endsWith("/release") })
        val reopenedSeed = reopened!!
        val reopenedForm = reopenedSeed.initialForm(options, JSONArray())
        assertEquals("Q4 numbers", reopenedForm.subject)
        assertEquals("Here", reopenedForm.text)
        assertEquals("alice@example.invalid", reopenedForm.to)
        assertFalse(reopenedForm.payload(reopenedSeed, save = true).has("draft"))

        val refused = FakeApi()
        refused.handler = { _, _, _ -> throw ApiError(404, json("error" to "gone")) }
        val failed = undoScheduledCreation(refused, "missing", restore)
        assertFalse(failed.restored)
        assertFalse(failed.cancelled)
        assertEquals(listOf("/mail/scheduled/missing/cancel"), refused.calls.map { it.second })
        assertTrue(failed.message!!.isNotBlank())

        val undoApi = FakeApi()
        undoApi.handler = { _, _, _ -> json("status" to "paused", "pauseReason" to "user") }
        val undone = undoScheduledSendNow(undoApi, "id-1", "token", "Subject", Instant.parse("2026-10-26T07:00:00Z"), utc)
        assertTrue(undone.ok)
        assertEquals(tr("일시 중지했습니다. 보낼 때 예약됨에서 다시 시작하세요."), undone.title)
        assertEquals("Subject", undone.body)

        val lateApi = FakeApi()
        lateApi.handler = { _, _, _ -> throw ApiError(409, json("error" to "Too late", "code" to "undo_expired")) }
        val late = undoScheduledSendNow(lateApi, "id-1", "token", "Subject")
        assertFalse(late.ok)
        assertEquals(tr("지금 보내기를 취소하지 못했습니다"), late.title)
        assertEquals(tr("실행 취소하기에 너무 늦었습니다. 메시지가 나가는 중입니다."), late.body)
            }
    }

    @Test fun rowKeysAndClientKeyAndTracker() {
        assertEquals(ScheduledRowCommand.NEXT, scheduledRowCommand("j", row = row()))
        assertEquals(ScheduledRowCommand.PREVIOUS, scheduledRowCommand("ArrowUp", row = row()))
        assertEquals(ScheduledRowCommand.RESCHEDULE, scheduledRowCommand("r", row = row()))
        assertEquals(ScheduledRowCommand.SEND_NOW, scheduledRowCommand("s", row = row()))
        assertEquals(ScheduledRowCommand.CANCEL, scheduledRowCommand("Delete", row = row()))
        assertNull(scheduledRowCommand("Delete", repeat = true, row = row()))
        assertNull(scheduledRowCommand("s", row = row(mapOf("sendingNow" to true))))
        assertNull(scheduledRowCommand("r", ctrl = true, row = row()))
        assertNull(scheduledRowCommand("Delete", row = row(status = "sending")))
        assertNull(scheduledRowCommand("x", row = row()))
        assertTrue(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
            .matches(scheduleCreateClientKey()))

        val tracker = ScheduledNoticeTracker()
        val first = tracker.update(listOf(row(status = "sending", id = "a")))
        assertTrue(first.isEmpty())
        val second = tracker.update(listOf(row(status = "sent", id = "a")))
        assertEquals(1, second.size)
        assertEquals(ScheduledNoticeKind.SENT, second.single().kind)
        tracker.reset()
        assertTrue(tracker.update(listOf(row(status = "sent", id = "a"))).isEmpty())
    }
}
