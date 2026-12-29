package dev.mailflow.m3

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class A5SCParityTest {
    private class FakeApi(var handler: suspend (String, String, JSONObject?) -> Any) : MailApi {
        override val demo = false
        val calls = mutableListOf<Triple<String, String, JSONObject?>>()
        val log = mutableListOf<String>()
        var downloader: suspend (String, OutputStream) -> Unit = { path, _ -> error("unexpected download $path") }
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls += Triple(method, path, body?.let { JSONObject(it.toString()) })
            log += "$method $path"
            return handler(method, path, body)
        }
        override suspend fun download(path: String, output: OutputStream) {
            log += "DOWNLOAD $path"
            downloader(path, output)
        }
    }

    private class DummyApi : MailApi {
        override val demo = true
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any =
            error("unused $method $path")
        override suspend fun download(path: String, output: OutputStream) = error("unused $path")
    }

    private fun row(status: String = "scheduled", id: String = "m1", extra: JSONObject.() -> Unit = {}): JSONObject =
        json("id" to id, "accountId" to "acct", "status" to status, "sendAt" to "2026-10-26T07:00:00Z",
            "timeZone" to "Europe/Berlin", "version" to 3, "attempts" to 0, "sentLate" to false,
            "summary" to json("subject" to "Q4 numbers",
                "to" to JSONArray().put("Alice <alice@example.invalid>"),
                "ccCount" to 0, "bccCount" to 0, "snippet" to "Here", "attachmentCount" to 0),
            "result" to JSONObject.NULL).apply(extra)

    @Test fun scheduledEditHoldNeverReleasesDueMessageAsScheduledOnUnload() = runBlocking {
        val api = FakeApi { _, path, _ ->
            if (path.endsWith("/hold")) json("editToken" to "tok", "version" to 3, "statusBefore" to "scheduled")
            else json("status" to "scheduled")
        }
        val due = ScheduledEditHold("m1", 3, api = api, isDue = { true })
        assertTrue(due.start().ok)
        api.log.clear()
        due.release(unloading = true)
        assertFalse(due.isHeld())
        assertTrue("due message must not be released as scheduled", api.log.none { it.endsWith("/release") })

        val notDue = ScheduledEditHold("m2", 3, api = api, isDue = { false })
        assertTrue(notDue.start().ok)
        api.calls.clear()
        notDue.release(unloading = true)
        val release = api.calls.single { it.second.endsWith("/release") }
        assertEquals("tok", release.third?.str("editToken"))
        assertFalse(release.third?.has("keepPaused") == true)
    }

    @Test fun scheduledEditHoldKeepsRequestedPauseForUnloadAfterFailedHandBack() = runBlocking {
        var failRelease = true
        val api = FakeApi { _, path, _ ->
            when {
                path.endsWith("/hold") -> json("editToken" to "tok", "version" to 3, "statusBefore" to "scheduled")
                path.endsWith("/release") && failRelease -> throw ApiError(500, json("error" to "down"))
                else -> json("status" to "paused")
            }
        }
        val hold = ScheduledEditHold("m1", 3, api = api, isDue = { false })
        assertTrue(hold.start().ok)
        try {
            hold.handBack(keepPaused = true)
            fail("expected handBack failure")
        } catch (_: Exception) {
        }
        assertTrue(hold.isHeld())

        failRelease = false
        api.calls.clear()
        hold.release(unloading = true)
        val release = api.calls.single { it.second.endsWith("/release") }
        assertTrue("the requested keepPaused must survive the failed hand-back",
            release.third?.optBoolean("keepPaused") == true)
        assertFalse(hold.isHeld())
    }

    @Test fun scheduledFormRestoresAttachmentSizeMetadataForEditing() {
        val account = json("id" to "acct", "email_address" to "me@example.org")
        val options = senders(listOf(account))
        fun detail(size: Any?): JSONObject = row(extra = {
            put("summary", json("attachmentCount" to 1))
            put("attachments", JSONArray().put(json("index" to 2, "filename" to "report.pdf",
                "contentType" to "application/pdf").apply { if (size != null) put("size", size) }))
            put("spec", json("to" to JSONArray().put("a@example.org"), "cc" to JSONArray(), "bcc" to JSONArray(),
                "subject" to "Hi", "body" to "Body", "bodyIsHtml" to false,
                "quotedBody" to "", "quotedBodyHtml" to "", "signature" to "", "priority" to "normal"))
        })
        val sized = scheduledForm(detail(4321L), options).files.single()
        assertEquals(2, sized.scheduledIndex)
        assertEquals(4321L, checkNotNull(sized.size))
        assertNull(scheduledForm(detail(null), options).files.single().size)
    }

    @Test fun scheduledRowKeyboardActivatesPrimaryAndOpensActionMenu() {
        val scheduled = row()
        assertEquals(ScheduledRowCommand.ACTIVATE, scheduledRowCommand("Enter", row = scheduled))
        assertEquals(ScheduledRowCommand.ACTIVATE, scheduledRowCommand("Spacebar", row = scheduled))
        assertNull(scheduledRowCommand("Enter", repeat = true, row = scheduled))
        assertNull(scheduledRowCommand("Spacebar", repeat = true, row = scheduled))
        assertNull(scheduledRowCommand("Enter", row = row(status = "sending")))
        assertNull(scheduledRowCommand("Enter", row = row(status = "cancelled")))
        val sent = row(status = "sent", extra = {
            put("result", json("sentFolder" to "Sent", "messageId" to "<m@x>"))
        })
        assertEquals(ScheduledRowCommand.ACTIVATE, scheduledRowCommand("Enter", row = sent))

        assertEquals(ScheduledRowCommand.MENU, scheduledRowCommand("ContextMenu", row = scheduled))
        assertEquals(ScheduledRowCommand.MENU, scheduledRowCommand("F10", shift = true, row = scheduled))
        assertNull(scheduledRowCommand("F10", row = scheduled))
        assertNull(scheduledRowCommand("ContextMenu", repeat = true, row = scheduled))
        assertNull(scheduledRowCommand("ContextMenu", row = row(status = "sending")))
        assertNull(scheduledRowCommand("ContextMenu", ctrl = true, row = scheduled))

        assertTrue(scheduledUndoShortcut("z", ctrl = true))
        assertTrue(scheduledUndoShortcut("Z", meta = true))
        assertFalse(scheduledUndoShortcut("z"))
        assertFalse(scheduledUndoShortcut("z", ctrl = true, shift = true))
        assertFalse(scheduledUndoShortcut("z", ctrl = true, alt = true))
        assertFalse(scheduledUndoShortcut("z", ctrl = true, repeat = true))
    }

    @Test fun scheduledRowSummaryAccountAttachmentAndAccessibleLabelMatchWeb() {
        val summary = json("subject" to "Q4 numbers",
            "to" to JSONArray().put("Alice <alice@example.invalid>"),
            "ccCount" to 1, "bccCount" to 0, "snippet" to "Line one", "attachmentCount" to 2)
        val paused = row(status = "paused", extra = {
            put("summary", summary)
            put("pauseReason", "user")
        })
        assertEquals("Q4 numbers", scheduledSummarySubject(paused))
        assertEquals("Line one", scheduledSummarySnippet(paused))
        assertEquals(2, scheduledAttachmentCount(paused))
        assertEquals("Work", scheduledAccountLabel(paused, listOf(
            json("id" to "acct", "name" to "Work", "email_address" to "work@example.org"))))
        assertEquals("work@example.org", scheduledAccountLabel(paused, listOf(
            json("id" to "acct", "name" to "", "email_address" to "work@example.org"))))
        assertEquals("", scheduledAccountLabel(paused, emptyList()))
        val label = scheduledRowLabel(paused, "Mon 8:00 AM", summary, tr("직접 일시 중지했습니다."), Locale.US)
        assertTrue(label.contains(tr("받는 사람 {1} 외 {2}명", "Alice", 1)))
        assertTrue(label.contains(tr("제목 {1}", "Q4 numbers")))
        assertTrue(label.contains(tr("일시 중지됨")))
        val sentNoSummary = row(status = "sent", extra = { put("summary", JSONObject.NULL) })
        assertEquals(tr("보낸 메시지"), scheduledSummarySubject(sentNoSummary))
        assertEquals("", scheduledSummarySnippet(sentNoSummary))
        assertEquals(0, scheduledAttachmentCount(sentNoSummary))
    }

    @Test fun failedSendNowUndoKeepsTheLocalSendingWindowGuard() {
        val guards = mutableMapOf("m1" to 123L)
        applyScheduledSendNowUndo(guards, "m1", undone = false)
        assertEquals(123L, guards["m1"])
        applyScheduledSendNowUndo(guards, "other", undone = true)
        assertEquals(123L, guards["m1"])
        applyScheduledSendNowUndo(guards, "m1", undone = true)
        assertNull(guards["m1"])
    }

    @Test fun scheduledPayloadUsesTheSameOneMinuteAnd366DayEdgesAsThePickerAndServer() {
        val account = json("id" to "acct", "email_address" to "me@example.org")
        val form = ComposeSeed(to = "recipient@example.org").initialForm(senders(listOf(account)), JSONArray())
        val session = ComposerSession(form)
        val base = Instant.parse("2026-10-24T10:00:00Z")
        session.schedule(base.plusSeconds(60))
        val exact = session.scheduledPayload(json(), now = base)
        assertEquals("2026-10-24T10:01:00Z", exact.str("sendAt"))
        assertTrue(exact.str("clientKey").isNotBlank())
        assertTrue(exact.str("timeZone").isNotBlank())
        assertThrows(IllegalArgumentException::class.java) {
            session.schedule(base.plusSeconds(59))
            session.scheduledPayload(json(), now = base)
        }
        assertThrows(IllegalArgumentException::class.java) {
            session.schedule(base)
            session.scheduledPayload(json(), now = base)
        }
        session.schedule(base.plusMillis(SCHEDULE_MAX_AHEAD_MS))
        assertEquals(base.plusMillis(SCHEDULE_MAX_AHEAD_MS).toString(),
            session.scheduledPayload(json(), now = base).str("sendAt"))
        session.schedule(base.plusMillis(SCHEDULE_MAX_AHEAD_MS + 1))
        assertThrows(IllegalArgumentException::class.java) { session.scheduledPayload(json(), now = base) }
    }

    @Test fun undoScheduledCreationRetriesRecoveryAndReopenOnceLikeWeb() = runBlocking {
        val account = json("id" to "acct", "email_address" to "me@example.org")
        val options = senders(listOf(account))
        val seed = ComposeSeed("new", accountId = "acct")
        val form = seed.initialForm(options, JSONArray()).copy(
            sender = options.first(), to = "recipient@example.org", subject = "Report",
            document = MailDocument("Body"),
            files = listOf(MailFile("report.pdf", "application/pdf", part = "1", size = 5L))
        )
        val restore = captureComposeRestore(seed, form)
        var downloads = 0
        val api = FakeApi { _, path, _ ->
            when (path) {
                "/mail/scheduled/m1/cancel" -> json("status" to "cancelled")
                "/mail/scheduled/m1" -> json("id" to "m1", "status" to "cancelled",
                    "attachments" to JSONArray().put(json("index" to 0, "filename" to "report.pdf",
                        "contentType" to "application/pdf", "size" to 5)))
                else -> error("unexpected request $path")
            }
        }.apply {
            downloader = { path, out ->
                downloads++
                if (downloads == 1) throw java.io.IOException("transient download failure")
                out.write("hello".toByteArray())
            }
        }
        var opened: ComposeSeed? = null
        val result = undoScheduledCreation(api, "m1", restore) { opened = it }
        assertTrue(result.restored)
        assertTrue(result.cancelled)
        assertNotNull(opened)
        assertEquals("hello", String(java.util.Base64.getDecoder().decode(
            opened!!.initialForm(options, JSONArray()).files.single().data!!)))
        assertEquals(1, api.log.count { it == "POST /mail/scheduled/m1/cancel" })
        assertEquals(2, api.log.count { it == "GET /mail/scheduled/m1" })
        assertEquals(2, api.log.count { it == "DOWNLOAD /mail/scheduled/m1/attachments/0" })
        assertTrue(api.log.none { it.contains("/restore") || it.contains("/hold") || it.contains("/send") })

        val plainSeed = ComposeSeed("new", accountId = "acct")
        val plainForm = plainSeed.initialForm(options, JSONArray()).copy(
            sender = options.first(), to = "recipient@example.org", subject = "Reopen", document = MailDocument("Again")
        )
        val plainRestore = captureComposeRestore(plainSeed, plainForm)
        var reopenCalls = 0
        val reopenApi = FakeApi { _, path, _ ->
            when (path) {
                "/mail/scheduled/m2/cancel" -> json("status" to "cancelled")
                else -> error("unexpected request $path")
            }
        }
        val reopened = undoScheduledCreation(reopenApi, "m2", plainRestore) {
            reopenCalls++
            if (reopenCalls == 1) throw java.io.IOException("transient reopen failure")
        }
        assertTrue(reopened.restored)
        assertEquals(2, reopenCalls)
        assertEquals(1, reopenApi.log.count { it == "POST /mail/scheduled/m2/cancel" })
    }

    @Test fun pausedNoticeOffersViewAndOpensTheScheduledRow() = runBlocking {
        ScheduledNavigation.clear()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val mail = Mailbox(DummyApi(), json("id" to "u"), scope)
        try {
            val id = "22222222-2222-4222-8222-222222222222"
            val notice = scope.launch { showScheduledPausedNotice(mail, id, "Quarterly report") }
            withTimeout(2_000) {
                while (mail.snackbar.currentSnackbarData == null) delay(10)
            }
            val data = checkNotNull(mail.snackbar.currentSnackbarData)
            assertTrue(data.visuals.message.contains(tr("일시 중지했습니다. 보낼 때 예약됨에서 다시 시작하세요.")))
            assertTrue(data.visuals.message.contains("Quarterly report"))
            assertEquals(tr("보기"), data.visuals.actionLabel)
            data.performAction()
            withTimeout(2_000) { notice.join() }
            assertEquals(Page.SCHEDULED, mail.page)
            assertEquals(id, ScheduledNavigation.pendingHighlight)
        } finally {
            ScheduledNavigation.clear()
            scope.cancel()
        }
    }

    @Test fun composerShortcutsAndScheduledCreationNoticeMatchWebEntryPoints() {
        assertEquals(ComposerShortcut.SCHEDULE,
            composerShortcut(ctrl = true, meta = false, shift = true, alt = false, enter = true, f10 = false, dialogOpen = false))
        assertEquals(ComposerShortcut.SEND,
            composerShortcut(ctrl = false, meta = true, shift = false, alt = false, enter = true, f10 = false, dialogOpen = false))
        assertNull(composerShortcut(ctrl = true, meta = true, shift = true, alt = false, enter = true, f10 = false, dialogOpen = false))
        assertNull(composerShortcut(ctrl = true, meta = false, shift = true, alt = false, enter = true, f10 = false, dialogOpen = true))
        assertEquals(ComposerShortcut.FORMAT_TOOLBAR,
            composerShortcut(ctrl = false, meta = false, shift = false, alt = true, enter = false, f10 = true, dialogOpen = false))

        val now = Instant.parse("2026-10-24T10:00:00Z")
        val notice = scheduledCreationNotice("22222222-2222-4222-8222-222222222222", now.plusSeconds(3600), "",
            now = now, zone = ZoneId.of("UTC"), locale = Locale.US)
        assertTrue(notice.title.contains("11:00"))
        assertEquals(tr("(제목 없음)"), notice.body)
        assertTrue(notice.undoAvailable(notice.expiresAt - 1))
        assertFalse(notice.undoAvailable(notice.expiresAt))
        assertEquals(3, notice.secondsLeft(notice.expiresAt - 2500))

        ScheduledNavigation.clear()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val mail = Mailbox(DummyApi(), json("id" to "u"), scope)
        try {
            val id = "22222222-2222-4222-8222-222222222222"
            openScheduledMessage(mail, id)
            assertEquals(Page.SCHEDULED, mail.page)
            assertEquals(id, ScheduledNavigation.pendingHighlight)
            ScheduledNavigation.consume(id)
            assertNull(ScheduledNavigation.pendingHighlight)

            assertTrue(handleScheduledLink(mail, "https://mail.example/?scheduled=$id"))
            assertEquals(id, ScheduledNavigation.pendingHighlight)
            assertFalse(handleScheduledLink(mail, "https://mail.example/?scheduled=../../etc"))
            assertEquals(id, ScheduledNavigation.pendingHighlight)

            openScheduledMessage(mail, "not-an-id")
            assertEquals(Page.SCHEDULED, mail.page)
            assertNull(ScheduledNavigation.pendingHighlight)
        } finally {
            ScheduledNavigation.clear()
            scope.cancel()
        }
    }
}
