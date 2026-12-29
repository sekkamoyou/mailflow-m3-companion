package dev.mailflow.m3

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class ScheduledParityTest {
    private val uuidV4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")

    private fun row(overrides: JSONObject.() -> Unit = {}): JSONObject {
        val base = JSONObject()
            .put("id", "m1").put("accountId", "acct").put("status", "scheduled")
            .put("sendAt", "2026-10-26T07:00:00Z").put("timeZone", "Europe/Berlin")
            .put("version", 3).put("attempts", 0).put("sentLate", false)
            .put("summary", JSONObject().put("subject", "Q4 numbers")
                .put("to", JSONArray().put("Alice <alice@example.invalid>"))
                .put("ccCount", 0).put("bccCount", 0).put("snippet", "Here").put("attachmentCount", 0))
            .put("result", JSONObject.NULL)
        base.apply(overrides)
        return base
    }

    private class FakeApi(var handler: suspend (String, String, JSONObject?) -> Any) : MailApi {
        override val demo = false
        val calls = mutableListOf<Triple<String, String, JSONObject?>>()
        val log = mutableListOf<String>()
        var downloader: suspend (String, OutputStream) -> Unit = { path, _ -> error("unexpected download $path") }
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add(Triple(method, path, body))
            log.add("$method $path")
            return handler(method, path, body)
        }
        override suspend fun download(path: String, output: OutputStream) {
            log.add("DOWNLOAD $path")
            downloader(path, output)
        }
    }

    @Test fun composeDataFromScheduledCarriesFieldsContextAndEscapedSignature() {
        val detail = row {
            put("version", 4).put("status", "scheduled").put("attachments", JSONArray().put(
                JSONObject().put("index", 0).put("filename", "q4.pdf").put("size", 10)
                    .put("contentType", "application/pdf").put("kind", "upload").put("extra", 1)))
            put("spec", JSONObject()
                .put("v", 1).put("messageId", "<m@x>").put("aliasId", "al1")
                .put("to", JSONArray().put("Bob <b@x>")).put("cc", JSONArray().put("c@x")).put("bcc", JSONArray())
                .put("subject", "Re: Q4").put("body", "<p>Hi</p>").put("bodyIsHtml", true)
                .put("quotedBody", "> old").put("quotedBodyHtml", "<blockquote>old</blockquote>")
                .put("signature", "").put("inReplyTo", "<orig@x>").put("references", "<orig@x>")
                .put("priority", "high")
                .put("compose", JSONObject().put("isReply", true).put("isReplyAll", false)
                    .put("threadId", "t1").put("originalFrom", "Bob <b@x>")
                    .put("allRecipients", JSONArray().put("b@x"))))
        }
        val data = composeDataFromScheduled(detail)
        assertTrue(data.getBoolean("isReply"))
        assertFalse(data.getBoolean("isReplyAll"))
        assertEquals("t1", data.str("threadId"))
        assertFalse(data.has("restored"))
        assertEquals("acct", data.str("accountId"))
        assertEquals("al1", data.str("aliasId"))
        assertEquals("Bob <b@x>", data.getJSONArray("to").getString(0))
        assertEquals("high", data.str("priority"))
        assertEquals("<orig@x>", data.str("inReplyTo"))
        assertEquals("", data.str("signature"))
        val scheduled = data.getJSONObject("scheduled")
        assertEquals("m1", scheduled.str("id"))
        assertEquals(4, scheduled.getInt("version"))
        assertEquals("Europe/Berlin", scheduled.str("timeZone"))
        assertFalse(scheduled.has("editToken"))
        val attachment = scheduled.getJSONArray("attachments").getJSONObject(0)
        assertEquals("q4.pdf", attachment.str("filename"))
        assertFalse(attachment.has("extra"))

        val plain = composeDataFromScheduled(detail.put("spec", JSONObject()
            .put("to", JSONArray()).put("subject", "Hi").put("body", "x")
            .put("plaintextEmail", true).put("signature", "Maria <maria@x.com>\nR&D")))
        assertEquals("Maria &lt;maria@x.com&gt;\nR&amp;D", plain.str("signature"))

        val html = composeDataFromScheduled(detail.put("spec", JSONObject()
            .put("to", JSONArray()).put("subject", "Hi").put("body", "x").put("signature", "<b>Maria</b>")))
        assertEquals("<b>Maria</b>", html.str("signature"))
    }

    @Test fun scheduledFormRebuildsRichFieldsAndPlaintextSignature() {
        val account = JSONObject().put("id", "acct").put("email_address", "me@studio.example")
            .put("signature", "<b>Account</b>").put("aliases", JSONArray())
        val sender = Sender(account, "me@studio.example")
        val row = row {
            put("editToken", "tok").put("version", 3)
            put("attachments", JSONArray().put(JSONObject().put("filename", "q4.pdf").put("index", 0)
                .put("contentType", "application/pdf")))
            put("summary", JSONObject().put("attachmentCount", 1))
            put("spec", JSONObject()
                .put("to", JSONArray().put("Bob <b@x>")).put("cc", JSONArray()).put("bcc", JSONArray())
                .put("subject", "Re: Q4").put("body", "Bob <b@x>\nR&D").put("bodyIsHtml", false)
                .put("quotedBody", "> old").put("quotedBodyHtml", "")
                .put("plaintextEmail", true).put("signature", "Maria <maria@x.com>\nR&D")
                .put("priority", "high").put("inReplyTo", "<orig@x>").put("references", "<orig@x>")
                .put("compose", JSONObject().put("isReply", true).put("isReplyAll", true)
                    .put("threadId", "t1").put("originalFrom", "Bob <b@x>")
                    .put("allRecipients", JSONArray().put("c@x"))))
        }
        val form = scheduledForm(row, listOf(sender))
        assertEquals("me@studio.example", form.sender?.address)
        assertEquals("Bob <b@x>", form.to)
        assertEquals("Bob <b@x>\nR&D", form.text)
        assertEquals("high", form.priority)
        assertEquals("Maria &lt;maria@x.com&gt;\nR&amp;D", form.editedSignature)
        assertTrue(form.signature)
        assertEquals(0, form.files.single().scheduledIndex)
        assertNotNull(form.quote)
        assertEquals("replyAll", scheduledComposeMode(row))
        assertEquals(ScheduledComposeMeta(true, true, false, "t1", "Bob <b@x>", listOf("c@x")),
            scheduledComposeMeta(row))
        assertEquals(listOf("c@x"), scheduledReplyAllRecipients(row))
    }

    @Test fun editedPayloadPreservesComposeContextVersionTokenAndTimeLimits() {
        val compose = JSONObject().put("isReply", true).put("isReplyAll", false)
            .put("threadId", "t1").put("originalFrom", "Bob <b@x>")
            .put("allRecipients", JSONArray().put("b@x"))
        val row = row {
            put("editToken", "tok").put("version", 3)
            put("spec", JSONObject().put("compose", compose))
        }
        val payload = JSONObject().put("to", JSONArray().put("Bob <b@x>"))
        val now = Instant.now()
        val data = editedSchedulePayload(row, payload, now.plusSeconds(3600), confirmed = false)
        assertEquals("tok", data.str("editToken"))
        assertEquals(3, data.getInt("version"))
        assertEquals("t1", data.getJSONObject("compose").str("threadId"))
        assertFalse(data.has("sendNow"))
        data.put("sendNow", false)

        val sendNow = editedSchedulePayload(row, JSONObject(), null, confirmed = false)
        assertTrue(sendNow.getBoolean("sendNow"))
        assertFalse(sendNow.has("sendAt"))

        assertThrows(IllegalArgumentException::class.java) {
            editedSchedulePayload(row, JSONObject(), now.plusSeconds(30), confirmed = false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            editedSchedulePayload(row, JSONObject(), now.plusMillis(SCHEDULE_MAX_AHEAD_MS + 60_000), confirmed = false)
        }
        val needsConfirm = row {
            put("editToken", "tok").put("version", 3).put("status", "uncertain")
            put("spec", JSONObject().put("compose", compose))
        }
        assertThrows(IllegalArgumentException::class.java) {
            editedSchedulePayload(needsConfirm, JSONObject(), now.plusSeconds(120), confirmed = false)
        }
        val confirmed = editedSchedulePayload(needsConfirm, JSONObject(), now.plusSeconds(120), confirmed = true)
        assertTrue(confirmed.getBoolean("confirm"))
        val plain = editedSchedulePayload(row, JSONObject(), now.plusSeconds(120), confirmed = false)
        assertFalse(plain.has("confirm"))
    }

    @Test fun confirmationRulesCoverUncertainRestoredAndEditing() {
        assertNull(scheduledConfirmationFor(row()))
        assertFalse(needsSendConfirmation(row()))
        assertEquals(ScheduleConfirmKind.UNCERTAIN, scheduledConfirmationFor(row { put("status", "uncertain") }))
        assertEquals(ScheduleConfirmKind.UNCERTAIN, scheduledConfirmationFor(row { put("status", "editing").put("statusBefore", "uncertain") }))
        assertEquals(ScheduleConfirmKind.RESTORED, scheduledConfirmationFor(row { put("status", "paused").put("pauseReason", "restored") }))
        assertTrue(needsSendConfirmation(row { put("status", "paused").put("pauseReason", "restored") }))
        assertTrue(scheduleWarning(row { put("status", "paused").put("pauseReason", "restored") }).isNotBlank())
        assertEquals(ScheduleConfirmKind.UNCERTAIN, scheduleConfirmKind(ApiError(409, json("error" to "ask", "code" to "confirm_uncertain"))))
        assertEquals(ScheduleConfirmKind.RESTORED, scheduleConfirmKind(ApiError(409, json("error" to "ask", "code" to "confirm_restored"))))
        assertNull(scheduleConfirmKind(IOException("boom")))
        assertTrue(scheduleConfirmTitle(ScheduleConfirmKind.UNCERTAIN).isNotBlank())
        assertTrue(scheduleConfirmBody(ScheduleConfirmKind.UNCERTAIN).isNotBlank())
        assertEquals(tr("그래도 보내기"), scheduleConfirmGo(ScheduleConfirmKind.UNCERTAIN, sendNow = true))
        assertEquals(tr("그래도 예약"), scheduleConfirmGo(ScheduleConfirmKind.UNCERTAIN, sendNow = false))
    }

    @Test fun scheduleErrorsIncludeServerClockSkewAndActionRefusals() {
        val now = Instant.parse("2026-10-24T10:00:00Z")
        val behind = ApiError(400, json("error" to "The scheduled time must be at least a minute from now.",
            "code" to "too_soon", "serverNow" to "2026-10-24T10:07:00Z"))
        val behindText = scheduleErrorText(behind, now, ZoneId.of("UTC"), Locale.US)
        assertTrue(behindText.startsWith(tr("지금부터 최소 1분 이후의 시간을 선택하세요.")))
        assertTrue(behindText.contains("7분 느립니다"))

        val ahead = ApiError(400, json("error" to "A message can be scheduled at most 366 days ahead.",
            "code" to "too_far", "serverNow" to "2026-10-24T09:50:00Z"))
        assertTrue(scheduleErrorText(ahead, now, ZoneId.of("UTC"), Locale.US).contains("10분 빠릅니다"))

        val close = ApiError(400, json("error" to "too soon", "code" to "too_soon", "serverNow" to "2026-10-24T10:00:20Z"))
        assertEquals(tr("지금부터 최소 1분 이후의 시간을 선택하세요."), scheduleErrorText(close, now))

        // Web scheduleErrorText has no 404 special case (that mapping lives in actionErrorText).
        assertEquals("x", scheduleErrorText(ApiError(404, json("error" to "x")), now))
        assertEquals(
            tr("이 메시지는 다른 곳에서 삭제되어 여기서 더 이상 저장할 수 없습니다. 작성한 내용은 복사할 수 있도록 그대로 남아 있습니다."),
            scheduleErrorText(ApiError(409, json("error" to "x", "code" to "hold_lost", "status" to "cancelled")), now)
        )
        assertEquals(tr("예약할 수 있는 메시지 수가 이미 가득 찼습니다. 먼저 일부를 보내거나 삭제하세요."),
            scheduleErrorText(ApiError(422, json("error" to "x", "code" to "too_many")), now))

        assertEquals(tr("먼저 계정에 다시 로그인한 뒤 다시 시작하세요."),
            scheduledActionErrorText(ApiError(409, json("error" to "x", "code" to "needs_reauth")), now))
        assertEquals(tr("먼저 계정을 다시 켠 뒤 다시 시작하세요."),
            scheduledActionErrorText(ApiError(409, json("error" to "x", "code" to "account_disabled")), now))
        assertEquals(tr("실행 취소하기에 너무 늦었습니다. 메시지가 나가는 중입니다."),
            scheduledActionErrorText(ApiError(409, json("error" to "x", "code" to "undo_expired")), now))
        assertEquals("집중", scheduledActionErrorText(ApiError(400, json("error" to "집중")), now))
        assertEquals(tr("지금 바로 보내는 중입니다."),
            scheduledActionErrorText(ApiError(409, json("error" to "x", "status" to "sending")), now))
        assertEquals(tr("이미 보냈습니다."),
            scheduledActionErrorText(ApiError(409, json("error" to "x", "status" to "sent")), now))
        assertEquals(tr("삭제되었습니다."),
            scheduledActionErrorText(ApiError(409, json("error" to "x", "status" to "cancelled")), now))
        assertEquals(tr("다른 창에서 편집 중입니다."),
            scheduledActionErrorText(ApiError(409, json("error" to "x", "status" to "editing")), now))
        assertEquals(tr("이 예약 메시지는 더 이상 없습니다."), scheduledActionErrorText(ApiError(404, json("error" to "x")), now))
        assertEquals("server words", scheduledActionErrorText(ApiError(400, json("error" to "server words")), now))
    }

    @Test fun requestBuildersValidateTimesAndIncludeConfirmOnlyWhenAsked() {
        val now = Instant.parse("2026-10-24T10:00:00Z")
        val zone = ZoneId.of("UTC")
        val at = now.plusSeconds(3600)
        val reschedule = scheduledReschedulePayload(at, confirmed = false, now = now, zone = zone)
        assertEquals(at.toString(), reschedule.str("sendAt"))
        assertEquals("UTC", reschedule.str("timeZone"))
        assertFalse(reschedule.has("confirm"))
        assertTrue(scheduledReschedulePayload(at, confirmed = true, now = now, zone = zone).getBoolean("confirm"))
        assertThrows(IllegalArgumentException::class.java) { scheduledReschedulePayload(now.plusSeconds(30), false, now, zone) }
        assertThrows(IllegalArgumentException::class.java) {
            scheduledReschedulePayload(now.plusMillis(SCHEDULE_MAX_AHEAD_MS + 1), false, now, zone)
        }
        assertTrue(scheduledSendNowPayload(confirmed = true).getBoolean("confirm"))
        assertEquals("tok", scheduledSendNowPayload(editToken = "tok").str("editToken"))
        assertTrue(scheduledResumePayload(confirmed = true).getBoolean("confirm"))
        assertFalse(scheduledResumePayload().has("confirm"))
        assertNull(scheduledDraftAttachmentProblem(5, SCHEDULED_DRAFT_MAX_BYTES))
        assertEquals(tr("임시 메일은 파일을 5개까지 첨부할 수 있습니다."), scheduledDraftAttachmentProblem(6, 0))
        assertEquals(tr("임시 메일은 15MB, 보낼 메일은 25MB까지 첨부할 수 있습니다."),
            scheduledDraftAttachmentProblem(1, SCHEDULED_DRAFT_MAX_BYTES + 1))
        assertEquals(tr("복원했고 일시 중지했습니다. 보낼 때 다시 시작하세요."),
            scheduledCancelResultMessage("paused", null, "user", now, zone))
        assertTrue(scheduledCancelResultMessage("scheduled", at.toString(), null, now, zone).contains("예약됨"))
    }

    @Test fun composeContextHelpersCaptureReplyForwardAndCandidates() {
        val account = JSONObject().put("id", "acct").put("email_address", "me@x")
            .put("aliases", JSONArray().put(JSONObject().put("email", "alias@x")))
        val source = JSONObject().put("thread_id", "t1").put("from_email", "bob@x")
            .put("from_name", "Bob").put("to_addresses", JSONArray().put("me@x").put("alias@x").put("bob@x"))
            .put("cc_addresses", JSONArray().put("carol@x"))
        val replyAll = scheduledComposeContextFor("replyAll", source, account)!!
        assertTrue(replyAll.getBoolean("isReply"))
        assertTrue(replyAll.getBoolean("isReplyAll"))
        assertEquals("t1", replyAll.str("threadId"))
        assertEquals("Bob <bob@x>", replyAll.str("originalFrom"))
        assertEquals(listOf("carol@x"),
            (0 until replyAll.getJSONArray("allRecipients").length()).map { replyAll.getJSONArray("allRecipients").getString(it) })
        val reply = scheduledComposeContextFor("reply", source, account)!!
        assertTrue(reply.getBoolean("isReply"))
        assertFalse(reply.has("isReplyAll"))
        assertEquals(listOf("carol@x"),
            (0 until reply.getJSONArray("allRecipients").length()).map { reply.getJSONArray("allRecipients").getString(it) })
        val forward = scheduledComposeContextFor("forward", source, account)!!
        assertEquals(true, forward.getBoolean("isForward"))
        assertFalse(forward.has("isReply"))
        assertFalse(forward.has("threadId"))
        assertFalse(forward.has("allRecipients"))
        assertNull(scheduledComposeContextFor("new", source))
        val meta = ScheduledComposeMeta(isReply = true, isReplyAll = true, threadId = "t1",
            originalFrom = "Bob <bob@x>", allRecipients = listOf("bob@x"))
        val json = scheduledComposeContextJson(meta)!!
        assertTrue(json.getBoolean("isReplyAll"))
        assertNull(scheduledComposeContextJson(ScheduledComposeMeta()))
        assertTrue(scheduleCreateClientKey().matches(uuidV4))
    }

    @Test fun editHoldRenewsNoticesLossAndReleasesSafely() {
        runBlocking {
        val calls = mutableListOf<String>()
        val api = FakeApi { method, path, body ->
            calls.add("$method $path ${body ?: ""}".trim())
            JSONObject().put("editToken", "tok-1").put("version", 3).put("statusBefore", "scheduled")
        }
        val hold = ScheduledEditHold("m1", 3, null, api)
        val started = hold.start()
        assertTrue(started.ok)
        assertEquals("tok-1", hold.token())
        assertEquals("scheduled", hold.statusBefore())
        assertTrue(hold.isHeld())
        assertTrue(calls.single().contains("/mail/scheduled/m1/hold"))

        assertTrue(hold.renew())
        assertTrue(calls.last().contains("editToken"))
        assertTrue(calls.last().contains("tok-1"))

        hold.handBack()
        assertTrue(calls.last().contains("/release"))
        assertFalse(hold.isHeld())
        assertThrows(ApiError::class.java) { runBlocking { hold.handBack() } }

        val held = ScheduledEditHold("m1", 3, "given", api)
        val startGiven = held.start()
        assertTrue(startGiven.ok)
        assertTrue(api.calls.last().third?.str("editToken") == "given")
            }
    }

    @Test fun editHoldLossesUseHoldLostVersionConflictAndKeepPaused() {
        runBlocking {
        val calls = mutableListOf<String>()
        var mode = "ok"
        val lost = mutableListOf<Throwable>()
        val api = FakeApi { method, path, body ->
            calls.add("$method $path ${body ?: ""}".trim())
            when (mode) {
                "conflict" -> JSONObject().put("editToken", "tok").put("version", 4).put("statusBefore", "scheduled")
                "gone" -> throw ApiError(409, json("error" to "gone", "code" to "hold_lost", "status" to "editing"))
                "network" -> throw IOException("offline")
                else -> JSONObject().put("editToken", "tok").put("version", 3).put("statusBefore", "scheduled")
            }
        }
        val due = ScheduledEditHold("m1", 3, null, api, isDue = { true }, onLost = { lost.add(it) })
        assertTrue(due.start().ok)
        mode = "conflict"
        assertFalse(due.renew())
        assertFalse(due.isHeld())
        assertEquals("version_conflict", scheduledApiFailure(lost.last())?.code)
        assertTrue(calls.last().contains("keepPaused"))

        val gone = ScheduledEditHold("m1", 3, null, api, onLost = { lost.add(it) })
        mode = "ok"
        assertTrue(gone.start().ok)
        mode = "gone"
        assertFalse(gone.check())
        assertFalse(gone.isHeld())
        assertEquals("hold_lost", scheduledApiFailure(lost.last())?.code)

        lost.clear()
        val offline = ScheduledEditHold("m1", 3, null, api, onLost = { lost.add(it) })
        mode = "ok"
        assertTrue(offline.start().ok)
        mode = "network"
        assertTrue(offline.renew())
        assertTrue(offline.isHeld())
        assertTrue(lost.isEmpty())
        mode = "ok"
        assertTrue(offline.check())
            }
    }

    @Test fun editHoldRequestAndExclusiveSaveAreSerialized() {
        runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        var holdCalls = 0
        val api = FakeApi { _, path, _ ->
            if (path.endsWith("/hold")) {
                holdCalls++
                order.add("hold$holdCalls")
                if (holdCalls == 2) {
                    entered.complete(Unit)
                    release.await()
                }
            }
            JSONObject().put("editToken", "tok-1").put("version", 3).put("statusBefore", "scheduled")
        }
        val hold = ScheduledEditHold("m1", 3, null, api)
        assertTrue(hold.start().ok)
        val check = launch { hold.check() }
        entered.await()
        val save = launch { hold.exclusive { order.add("save") } }
        delay(50)
        assertEquals(listOf("hold1", "hold2"), order)
        release.complete(Unit)
        check.join()
        save.join()
        assertEquals(listOf("hold1", "hold2", "save"), order)
        }
    }

    @Test fun editHoldTakeoverAndReleaseRules() {
        runBlocking {
        var first = true
        val bodies = mutableListOf<JSONObject?>()
        val released = mutableListOf<String>()
        val api = FakeApi { _, path, body ->
            bodies.add(body)
            if (path.endsWith("/release")) {
                released.add(path)
                JSONObject().put("status", "paused")
            } else if (first) {
                first = false
                throw ApiError(409, json("error" to "open elsewhere", "code" to "held_elsewhere"))
            } else JSONObject().put("editToken", "tok-9").put("version", 3).put("statusBefore", "scheduled")
        }
        val hold = ScheduledEditHold("m1", 3, null, api)
        val denied = hold.start()
        assertFalse(denied.ok)
        assertEquals("held_elsewhere", scheduledApiFailure(denied.error!!)?.code)
        val taken = hold.start(takeover = true)
        assertTrue(taken.ok)
        assertEquals("tok-9", hold.token())
        assertTrue(bodies.last()?.optBoolean("takeover") == true)
        hold.settle()
        hold.release()
        assertTrue(released.isEmpty())

        val unheld = ScheduledEditHold("m1", 3, null, api)
        assertThrows(ApiError::class.java) { runBlocking { unheld.handBack() } }
            }
    }

    @Test fun undoScheduledCreationCancelsOnlyAndReopensOriginalFormAndFiles() {
        runBlocking {
        val account = JSONObject().put("id", "acct").put("email_address", "me@studio.example")
            .put("name", "Studio").put("signature", "<b>Acct</b>")
            .put("aliases", JSONArray().put(JSONObject().put("id", "al1")
                .put("email", "alias@studio.example").put("signature", "<b>Alias</b>")))
            .put("auto_cc_addresses", JSONArray().put("auto@studio.example"))
        val options = senders(listOf(account))
        val sourceMessage = JSONObject().put("account_id", "acct")
            .put("from_email", "friend@example.invalid").put("from_name", "Friend")
            .put("subject", "Plan").put("message_id", "<orig@x>")
            .put("thread_references", "<older@x>")
            .put("to_addresses", JSONArray().put(JSONObject().put("email", "me@studio.example")))
            .put("cc_addresses", JSONArray().put(JSONObject().put("email", "extra@example.invalid")))
        val sourceBody = JSONObject().put("text", "quoted").put("html", "<p>quoted</p>").put("attachments", JSONArray())
        val seed = ComposeSeed("replyAll", sourceMessage, sourceBody, accountId = "acct")
        val initial = seed.initialForm(options, JSONArray())
        val form = initial.copy(
            sender = options.first { it.selector == "alias:al1:acct" },
            to = "Alice <alice@example.invalid>, bob@example.invalid",
            cc = "carol@example.invalid",
            bcc = "hidden@example.invalid",
            subject = "Re: Plan — final",
            document = MailDocument.fromHtml("<p>Hello <b>bold</b></p>"),
            files = listOf(
                MailFile("brief.pdf", "application/pdf", part = "1", size = 5L),
                MailFile("logo.png", "image/png", originalId = "msg-2", size = 4L)
            ),
            signature = true,
            editedSignature = "<p>Alias &amp; Team</p>",
            priority = "high",
            quote = MailQuote("quoted", "<blockquote>quoted</blockquote>"),
            reply = ReplyContext("Friend <friend@example.invalid>",
                "me@studio.example, extra@example.invalid", true)
        )
        val restore = captureComposeRestore(seed, form)
        val api = FakeApi { _, path, _ ->
            when (path) {
                "/mail/scheduled/m1/cancel" -> JSONObject().put("status", "cancelled")
                "/mail/scheduled/m1" -> JSONObject().put("id", "m1").put("status", "cancelled")
                    .put("attachments", JSONArray()
                        .put(JSONObject().put("index", 0).put("filename", "brief.pdf")
                            .put("contentType", "application/pdf").put("size", 5))
                        .put(JSONObject().put("index", 1).put("filename", "logo.png")
                            .put("contentType", "image/png").put("size", 4)))
                else -> error("unexpected request $path")
            }
        }.apply {
            downloader = { path, out ->
                when (path) {
                    "/mail/scheduled/m1/attachments/0" -> out.write("hello".toByteArray())
                    "/mail/scheduled/m1/attachments/1" -> out.write("logo".toByteArray())
                    else -> error("unexpected download $path")
                }
            }
        }
        var opened: ComposeSeed? = null
        val result = undoScheduledCreation(api, "m1", restore) { opened = it }
        assertTrue(result.restored)
        assertTrue(result.cancelled)
        assertNotNull(result.seed)
        assertEquals(opened, result.seed)
        assertEquals(listOf(
            "POST /mail/scheduled/m1/cancel",
            "GET /mail/scheduled/m1",
            "DOWNLOAD /mail/scheduled/m1/attachments/0",
            "DOWNLOAD /mail/scheduled/m1/attachments/1"
        ), api.log)
        assertTrue(api.log.none { it.contains("/restore") || it.contains("/hold") ||
            it.contains("/send") || it.contains("/release") })
        assertEquals(1, api.log.count { it.endsWith("/cancel") })

        val restoredSeed = opened!!
        assertNotNull(restoredSeed.restore)
        assertEquals("replyAll", restoredSeed.mode)
        assertEquals("<orig@x>", restoredSeed.message?.str("message_id"))
        val restored = restoredSeed.initialForm(options, JSONArray())
        assertEquals(form.sender?.selector, restored.sender?.selector)
        assertEquals("alias:al1:acct", restored.sender?.selector)
        assertEquals("alias@studio.example", restored.sender?.address)
        assertEquals(form.to, restored.to)
        assertEquals(form.cc, restored.cc)
        assertEquals(form.bcc, restored.bcc)
        assertEquals(form.subject, restored.subject)
        assertEquals(form.document, restored.document)
        assertEquals(form.quote, restored.quote)
        assertEquals(form.priority, restored.priority)
        assertEquals(form.signature, restored.signature)
        assertEquals(form.editedSignature, restored.editedSignature)
        assertEquals(form.reply, restored.reply)
        assertEquals(form.auto, restored.auto)
        assertEquals(listOf("brief.pdf", "logo.png"), restored.files.map { it.name })
        assertEquals(listOf("application/pdf", "image/png"), restored.files.map { it.mime })
        assertEquals(listOf(5L, 4L), restored.files.map { it.size })
        assertEquals("hello", String(java.util.Base64.getDecoder().decode(restored.files[0].data!!), Charsets.UTF_8))
        assertEquals("logo", String(java.util.Base64.getDecoder().decode(restored.files[1].data!!), Charsets.UTF_8))
        restored.files.forEach { assertNull(it.uri); assertEquals("", it.part); assertEquals("", it.originalId) }

        val payload = restored.payload(restoredSeed, save = false)
        assertEquals("al1", payload.str("aliasId"))
        assertEquals("<orig@x>", payload.str("inReplyTo"))
        assertEquals("<older@x> <orig@x>", payload.str("references"))
        assertEquals(form.document.toHtml(), payload.str("body"))
        assertTrue(payload.getBoolean("bodyIsHtml"))
        assertEquals("high", payload.str("priority"))
        assertEquals("quoted", payload.str("quotedBody"))
        assertEquals("<blockquote>quoted</blockquote>", payload.str("quotedBodyHtml"))
        assertEquals("<p>Alias &amp; Team</p>", payload.str("editedSignature"))
        assertFalse(payload.has("draft"))
        assertFalse(payload.has("existingUid"))
        assertFalse(payload.has("sendAt"))

        val oldSession = ComposerSession(form)
        oldSession.schedule(Instant.now().plusSeconds(3600))
        oldSession.completed = "전송을 예약했습니다."
        val oldKey = oldSession.key
        val fresh = ComposerSession(restored)
        assertNull(fresh.sendAt)
        assertEquals("", fresh.completed)
        assertNotEquals(oldKey, fresh.key)
        fresh.schedule(Instant.now().plusSeconds(3600))
        val rescheduled = fresh.scheduledPayload(restored.payload(restoredSeed, save = false),
            restoredSeed.mode, restoredSeed.message)
        assertNotEquals(oldKey, rescheduled.str("clientKey"))
        assertTrue(rescheduled.getJSONObject("compose").getBoolean("isReplyAll"))
            }
    }

    @Test fun undoScheduledCreationKeepsCancelledWhenAttachmentRecoveryFails() {
        runBlocking {
        val account = JSONObject().put("id", "acct").put("email_address", "me@studio.example")
        val options = senders(listOf(account))
        val seed = ComposeSeed("new", accountId = "acct")
        val form = seed.initialForm(options, JSONArray()).copy(
            sender = options.first(),
            to = "alice@example.invalid",
            subject = "Report",
            document = MailDocument("Body"),
            files = listOf(MailFile("report.pdf", "application/pdf", part = "1", size = 3L))
        )
        val restore = captureComposeRestore(seed, form)
        val api = FakeApi { _, path, _ ->
            when (path) {
                "/mail/scheduled/m1/cancel" -> JSONObject().put("status", "cancelled")
                "/mail/scheduled/m1" -> JSONObject().put("id", "m1").put("status", "cancelled")
                    .put("attachments", JSONArray().put(JSONObject().put("index", 0)
                        .put("filename", "report.pdf").put("contentType", "application/pdf").put("size", 3)))
                else -> error("unexpected request $path")
            }
        }.apply {
            downloader = { _, _ -> throw IOException("attachment unavailable") }
        }
        var opened: ComposeSeed? = null
        val result = undoScheduledCreation(api, "m1", restore) { opened = it }
        assertFalse(result.restored)
        assertTrue(result.cancelled)
        assertNull(opened)
        assertNull(result.seed)
        assertTrue(result.message!!.contains("첨부파일"))
        assertEquals(listOf(
            "POST /mail/scheduled/m1/cancel",
            "GET /mail/scheduled/m1",
            "DOWNLOAD /mail/scheduled/m1/attachments/0",
            "GET /mail/scheduled/m1",
            "DOWNLOAD /mail/scheduled/m1/attachments/0"
        ), api.log)
        assertTrue(api.log.none { it.contains("/restore") || it.contains("/hold") ||
            it.contains("/send") || it.contains("/release") })
            }
    }

    @Test fun undoScheduledCreationRejectsIncompleteAttachmentListAndNeverRestores() {
        runBlocking {
        val account = JSONObject().put("id", "acct").put("email_address", "me@studio.example")
        val options = senders(listOf(account))
        val seed = ComposeSeed("new", accountId = "acct")
        val form = seed.initialForm(options, JSONArray()).copy(
            sender = options.first(), to = "alice@example.invalid", subject = "Two",
            files = listOf(
                MailFile("a.txt", "text/plain", part = "1"),
                MailFile("b.txt", "text/plain", part = "2")
            )
        )
        val restore = captureComposeRestore(seed, form)
        val api = FakeApi { _, path, _ ->
            when (path) {
                "/mail/scheduled/m1/cancel" -> JSONObject().put("status", "cancelled")
                "/mail/scheduled/m1" -> JSONObject().put("id", "m1").put("status", "cancelled")
                    .put("attachments", JSONArray().put(JSONObject().put("index", 0)
                        .put("filename", "a.txt").put("contentType", "text/plain").put("size", 1)))
                else -> error("unexpected request $path")
            }
        }
        val result = undoScheduledCreation(api, "m1", restore)
        assertFalse(result.restored)
        assertTrue(result.cancelled)
        assertTrue(result.message!!.contains("첨부파일"))
        assertEquals(listOf(
            "POST /mail/scheduled/m1/cancel",
            "GET /mail/scheduled/m1",
            "GET /mail/scheduled/m1"
        ), api.log)
        assertTrue(api.log.none { it.contains("/restore") || it.contains("/hold") || it.contains("/send") })
            }
    }

    @Test fun undoScheduledCreationRetriesLostCancelAnswerWithoutRestoreOrHold() {
        runBlocking {
        val account = JSONObject().put("id", "acct").put("email_address", "me@studio.example")
        val options = senders(listOf(account))
        val seed = ComposeSeed("new", accountId = "acct")
        val form = seed.initialForm(options, JSONArray()).copy(
            sender = options.first(), to = "alice@example.invalid", subject = "Hi",
            document = MailDocument("Body")
        )
        val restore = captureComposeRestore(seed, form)
        var failFirst = true
        val api = FakeApi { _, path, _ ->
            when {
                path.endsWith("/cancel") && failFirst -> {
                    failFirst = false
                    throw IOException("lost answer")
                }
                path.endsWith("/cancel") -> JSONObject().put("status", "cancelled")
                else -> error("unexpected request $path")
            }
        }
        var opened: ComposeSeed? = null
        val result = undoScheduledCreation(api, "m1", restore) { opened = it }
        assertTrue(result.restored)
        assertTrue(result.cancelled)
        assertNotNull(opened)
        assertEquals("Body", opened!!.initialForm(options, JSONArray()).text)
        assertEquals(listOf("POST /mail/scheduled/m1/cancel", "POST /mail/scheduled/m1/cancel"), api.log)
        assertTrue(api.log.none { it.contains("/restore") || it.contains("/hold") || it.contains("/send") })
            }
    }

    @Test fun undoScheduledCreationKeepsValidZeroByteAttachment() {
        runBlocking {
        val account = JSONObject().put("id", "acct").put("email_address", "me@studio.example")
        val options = senders(listOf(account))
        val seed = ComposeSeed("new", accountId = "acct")
        val form = seed.initialForm(options, JSONArray()).copy(
            sender = options.first(), to = "alice@example.invalid", subject = "Empty",
            files = listOf(MailFile("empty.txt", "text/plain", part = "1", size = 0L))
        )
        val restore = captureComposeRestore(seed, form)
        val api = FakeApi { _, path, _ ->
            when (path) {
                "/mail/scheduled/m1/cancel" -> JSONObject().put("status", "cancelled")
                "/mail/scheduled/m1" -> JSONObject().put("id", "m1").put("status", "cancelled")
                    .put("attachments", JSONArray().put(JSONObject().put("index", 0)
                        .put("filename", "empty.txt").put("contentType", "text/plain").put("size", 0)))
                else -> error("unexpected request $path")
            }
        }.apply {
            downloader = { _, _ -> /* zero bytes */ }
        }
        var opened: ComposeSeed? = null
        val result = undoScheduledCreation(api, "m1", restore) { opened = it }
        assertTrue(result.restored)
        assertTrue(result.cancelled)
        val restored = opened!!.initialForm(options, JSONArray())
        assertEquals(0L, restored.files.single().size)
        assertEquals("", restored.files.single().data)
        assertEquals(listOf("POST /mail/scheduled/m1/cancel", "GET /mail/scheduled/m1",
            "DOWNLOAD /mail/scheduled/m1/attachments/0"), api.log)
            }
    }

    @Test fun undoScheduledCreationRejectsOversizedDeclaredAttachmentWithoutDownload() {
        runBlocking {
        val account = JSONObject().put("id", "acct").put("email_address", "me@studio.example")
        val options = senders(listOf(account))
        val seed = ComposeSeed("new", accountId = "acct")
        val form = seed.initialForm(options, JSONArray()).copy(
            sender = options.first(), to = "alice@example.invalid", subject = "Huge",
            files = listOf(MailFile("huge.bin", "application/octet-stream", part = "1"))
        )
        val restore = captureComposeRestore(seed, form)
        val api = FakeApi { _, path, _ ->
            when (path) {
                "/mail/scheduled/m1/cancel" -> JSONObject().put("status", "cancelled")
                "/mail/scheduled/m1" -> JSONObject().put("id", "m1").put("status", "cancelled")
                    .put("attachments", JSONArray().put(JSONObject().put("index", 0)
                        .put("filename", "huge.bin").put("contentType", "application/octet-stream")
                        .put("size", 26L * 1024 * 1024)))
                else -> error("unexpected request $path")
            }
        }
        val result = undoScheduledCreation(api, "m1", restore)
        assertFalse(result.restored)
        assertTrue(result.cancelled)
        assertTrue(result.message!!.contains("첨부파일"))
        assertEquals(listOf(
            "POST /mail/scheduled/m1/cancel",
            "GET /mail/scheduled/m1",
            "GET /mail/scheduled/m1"
        ), api.log)
        assertTrue(api.log.none { it.contains("/restore") || it.contains("/hold") || it.contains("/send") })
            }
    }

    @Test fun undoScheduledCreationCancelRefusalAndMissingSnapshotDoNothingElse() {
        runBlocking {
        val account = JSONObject().put("id", "acct").put("email_address", "me@studio.example")
        val options = senders(listOf(account))
        val seed = ComposeSeed("new", accountId = "acct")
        val form = seed.initialForm(options, JSONArray()).copy(
            sender = options.first(), to = "alice@example.invalid", document = MailDocument("Body")
        )
        val restore = captureComposeRestore(seed, form)
        val refused = FakeApi { _, path, _ ->
            if (path.endsWith("/cancel")) throw ApiError(409, json("error" to "This message is being sent now.", "status" to "sending"))
            else error("unexpected request $path")
        }
        val refusal = undoScheduledCreation(refused, "m1", restore)
        assertFalse(refusal.restored)
        assertFalse(refusal.cancelled)
        assertEquals(tr("예약을 취소하지 못했습니다"), refusal.message)
        assertEquals(listOf("POST /mail/scheduled/m1/cancel"), refused.log)

        val untouched = FakeApi { _, path, _ -> error("unexpected request $path") }
        val missing = undoScheduledCreation(untouched, "m1", null)
        assertFalse(missing.restored)
        assertFalse(missing.cancelled)
        assertTrue(missing.message!!.isNotBlank())
        assertTrue(untouched.log.isEmpty())
            }
    }

    @Test fun undoSendNowMapsPausedBackToScheduledAndRefusals() {
        runBlocking {
        val paused = FakeApi { _, _, _ ->
            JSONObject().put("status", "paused").put("pauseReason", "user")
        }
        val pausedResult = undoScheduledSendNow(paused, "m1", "token", "Q4 numbers")
        assertTrue(pausedResult.ok)
        assertEquals(tr("일시 중지했습니다. 보낼 때 예약됨에서 다시 시작하세요."), pausedResult.title)
        assertEquals("Q4 numbers", pausedResult.body)

        val scheduled = FakeApi { _, _, _ ->
            JSONObject().put("status", "scheduled").put("sendAt", "2026-10-26T07:00:00Z")
        }
        assertTrue(undoScheduledSendNow(scheduled, "m1", "token", "Q4").title.contains("예약됨"))

        val expired = FakeApi { _, _, _ -> throw ApiError(409, json("error" to "Too late", "code" to "undo_expired")) }
        val expiredResult = undoScheduledSendNow(expired, "m1", "token", "Q4")
        assertFalse(expiredResult.ok)
        assertEquals(tr("실행 취소하기에 너무 늦었습니다. 메시지가 나가는 중입니다."), expiredResult.body)

        val held = FakeApi { _, _, _ -> throw ApiError(409, json("error" to "open", "code" to "held_elsewhere")) }
        assertEquals(tr("이 메시지는 다른 창에서 열려 있습니다."),
            undoScheduledSendNow(held, "m1", "token", "Q4").body)
            }
    }

    @Test fun rowShortcutsMatchTheWebMappingAndIgnoreModifiers() {
        val scheduled = row()
        assertEquals(ScheduledRowCommand.NEXT, scheduledRowCommand("j", row = scheduled))
        assertEquals(ScheduledRowCommand.NEXT, scheduledRowCommand("ArrowDown", row = scheduled))
        assertEquals(ScheduledRowCommand.PREVIOUS, scheduledRowCommand("k", row = scheduled))
        assertEquals(ScheduledRowCommand.FIRST, scheduledRowCommand("Home", row = scheduled))
        assertEquals(ScheduledRowCommand.LAST, scheduledRowCommand("End", row = scheduled))
        assertEquals(ScheduledRowCommand.RESCHEDULE, scheduledRowCommand("r", row = scheduled))
        assertEquals(ScheduledRowCommand.SEND_NOW, scheduledRowCommand("s", row = scheduled))
        assertEquals(ScheduledRowCommand.CANCEL, scheduledRowCommand("Delete", row = scheduled))
        assertNull(scheduledRowCommand("r", shift = true, row = scheduled))
        assertNull(scheduledRowCommand("s", shift = true, row = scheduled))
        assertNull(scheduledRowCommand("s", repeat = true, row = scheduled))
        assertNull(scheduledRowCommand("Delete", repeat = true, row = scheduled))
        assertNull(scheduledRowCommand("r", alt = true, row = scheduled))
        assertNull(scheduledRowCommand("r", ctrl = true, row = scheduled))
        assertNull(scheduledRowCommand("s", row = row { put("sendingNow", true) }))
        assertNull(scheduledRowCommand("Delete", row = row { put("status", "sending") }))
        assertNull(scheduledRowCommand("s", row = row { put("status", "uncertain") }))
    }

    @Test fun linksDebounceAndNoticeTracker() {
        assertEquals("22222222-2222-4222-8222-222222222222",
            scheduledLinkId("/?scheduled=22222222-2222-4222-8222-222222222222"))
        assertEquals("22222222-2222-4222-8222-222222222222",
            scheduledLinkId("https://mail.example/?scheduled=22222222-2222-4222-8222-222222222222&x=1"))
        assertNull(scheduledLinkId("https://mail.example/?scheduled=../../etc"))
        assertNull(scheduledLinkId("/?m=abc"))
        assertNull(scheduledLinkId("http://[bad"))
        assertTrue(isScheduledId("22222222-4222-4222-8222-222222222222"))
        assertFalse(isScheduledId("nope"))

        assertEquals(300L, scheduledFeedDelay(1000, 1000))
        assertEquals(0L, scheduledFeedDelay(1000, 3100))
        assertEquals(300L, scheduledFeedDelay(1000, 1400))

        val tracker = ScheduledNoticeTracker()
        val before = listOf(row { put("status", "scheduled") })
        val after = listOf(row { put("status", "failed").put("failureCode", "tls") })
        assertTrue(tracker.update(before).isEmpty())
        val notices = tracker.update(after)
        assertEquals(listOf(ScheduledNoticeKind.ATTENTION), notices.map { it.kind })
        assertTrue(tracker.update(after).isEmpty())
        tracker.reset()
        assertTrue(tracker.update(after).isEmpty())
    }

    @Test fun sidebarCountsComeFromUnreadCountsPayload() {
        assertEquals(ScheduledCounts(3, 2), scheduledCountsFromServer(JSONObject().put("scheduled",
            JSONObject().put("pending", 3).put("attention", 2))))
        assertEquals(ScheduledCounts(0, 0), scheduledCountsFromServer(JSONObject().put("scheduled", JSONObject().put("pending", 0))))
        assertNull(scheduledCountsFromServer(JSONObject().put("unread", 1)))
        assertNull(scheduledCountsFromServer(null))
    }
}
