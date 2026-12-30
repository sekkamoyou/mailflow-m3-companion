package dev.mailflow.m3

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.OutputStream

class SendQueueTest {
    private fun account() = json(
        "id" to "a", "name" to "Studio", "sender_name" to "Support",
        "email_address" to "me@studio.example", "signature_enabled" to false,
        "aliases" to JSONArray()
            .put(json("id" to "al1", "name" to "Alias Team", "email" to "alias@studio.example"))
            .put(json("id" to "al2", "email" to "plain@studio.example"))
    )

    private val options get() = senders(listOf(account()))

    private fun baseForm() =
        ComposeSeed(to = "alice@example.invalid").initialForm(options, JSONArray())

    private class FakeApi(
        val handler: suspend (String, String, JSONObject?) -> Any
    ) : MailApi {
        override val demo = false
        val log = mutableListOf<String>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            log.add("$method $path")
            return handler(method, path, body)
        }
        override suspend fun download(path: String, output: OutputStream) = error("unexpected download")
    }

    @Test fun senderLabelsIncludeAliasNameAndFallbackAddress() {
        val senders = options
        assertEquals("Support <me@studio.example>", senders[0].label)
        assertEquals("Alias Team <alias@studio.example>", senders[1].label)
        assertEquals("plain@studio.example", senders[2].label)
        assertEquals("al1", senders[1].aliasId)
    }

    @Test fun reconcilePendingSendRetriesTransientStatusWithoutNewSend() = runBlocking {
        var gets = 0
        val api = FakeApi { method, path, _ ->
            assertEquals("GET", method)
            assertEquals("/mail/send/p1", path)
            gets++
            when (gets) {
                1 -> throw IOException("offline")
                2 -> json("status" to "pending")
                else -> json("status" to "sent", "result" to json("ok" to true, "messageId" to "<m@x>"))
            }
        }
        val session = ComposerSession(baseForm())
        val outcome = session.reconcilePendingSend(api,
            json("pending" to true, "pendingId" to "p1", "remainingMs" to 0),
            pollMs = 1, maxWaitMs = 2_000)
        assertEquals(SendPhase.SENT, outcome.phase)
        assertEquals("<m@x>", outcome.result?.str("messageId"))
        assertFalse(outcome.resetKey)
        assertEquals(3, gets)
        assertEquals(listOf("GET /mail/send/p1", "GET /mail/send/p1", "GET /mail/send/p1"), api.log)
        assertTrue(api.log.none { it.startsWith("POST ") })
        assertFalse(session.isDeliveryPending)
    }

    @Test fun failedDeliveryResetsKeyWhileUnknownKeepsItForReconcile() = runBlocking {
        val failedApi = FakeApi { _, _, _ ->
            json("status" to "failed", "error" to "Mail server refused")
        }
        val session = ComposerSession(baseForm())
        val oldKey = session.key
        val pending = json("pending" to true, "pendingId" to "p1", "remainingMs" to 0)
        val failure = runCatching { session.awaitDelivery(failedApi, pending) }
        assertTrue(failure.isFailure)
        assertEquals("Mail server refused", failure.exceptionOrNull()?.message)
        assertNotEquals(oldKey, session.key)

        val unknownApi = FakeApi { _, _, _ -> json("status" to "unknown") }
        val unknownSession = ComposerSession(baseForm())
        val unknownKey = unknownSession.key
        val unknown = runCatching { unknownSession.awaitDelivery(unknownApi, pending) }
        assertTrue(unknown.isFailure)
        assertEquals(unknownKey, unknownSession.key)
        assertFalse(unknownSession.isDeliveryPending)
    }

    @Test fun timeoutKeepsKeyAndReportsUnknownWithoutAnotherSubmission() = runBlocking {
        val api = FakeApi { _, _, _ -> json("status" to "pending") }
        val session = ComposerSession(baseForm())
        val key = session.key
        val outcome = session.reconcilePendingSend(api,
            json("pending" to true, "pendingId" to "p2", "remainingMs" to 0),
            pollMs = 1, maxWaitMs = 5)
        assertEquals(SendPhase.UNKNOWN, outcome.phase)
        assertFalse(outcome.resetKey)
        assertTrue(outcome.error.isNotBlank())
        assertEquals(key, session.key)
        assertTrue(api.log.all { it == "GET /mail/send/p2" })
    }

    @Test fun cancelledPendingClearsKeyAndAllowsFreshRetry() = runBlocking {
        val api = FakeApi { _, path, _ ->
            if (path.endsWith("/cancel")) json("cancelled" to true) else error("unexpected")
        }
        val session = ComposerSession(baseForm())
        val key = session.key
        val response = json("pending" to true, "pendingId" to "p3", "remainingMs" to 10_000)
        val job = async {
            session.reconcilePendingSend(api, response, pollMs = 1, maxWaitMs = 2_000)
        }
        yield()
        assertEquals(10, session.undoRemaining)
        session.undo()
        val outcome = job.await()
        assertEquals(SendPhase.CANCELLED, outcome.phase)
        assertTrue(outcome.resetKey)
        assertEquals(listOf("POST /mail/send/p3/cancel"), api.log)
        assertEquals(0, session.undoRemaining)
        assertNotEquals(key, session.key)
    }

    @Test fun autosaveSkipsBlockedDraftAndSavedAttachmentsAndKeepsUnsavedWarning() {
        val base = baseForm()
        val draftSeed = ComposeSeed("draft",
            json("id" to "d", "uid" to 1, "folder" to "Drafts", "account_id" to "a"),
            json("text" to "body"))
        val withPart = base.copy(files = listOf(MailFile("report.pdf", "application/pdf", part = "1")))
        val blocked = ComposerSession(withPart)
        blocked.edit(withPart.copy(subject = "Edited"))
        blocked.lastSaveAt = 0
        blocked.lastEditAt = 0
        val now = 60_000_000_000L
        assertTrue(draftOverwriteBlocked(draftSeed, blocked.form))
        assertFalse(blocked.canAutosaveNow(draftSeed, dialogOpen = false, now = now, minimizing = true))
        assertNotNull(blocked.unsavedFilesWarning(draftSeed))
        assertNotNull(composerSwitchBlockMessage(draftSeed, blocked))

        val localForm = base.copy(files = listOf(MailFile("note.txt", "text/plain")))
        val auto = ComposerSession(base)
        auto.edit(localForm)
        auto.lastSaveAt = 0
        auto.lastEditAt = 0
        assertTrue(auto.canAutosaveNow(ComposeSeed(), dialogOpen = false, now = now, minimizing = true))
        // Simulate the body-only autosave result: files stay out of saved baseline and remain dirty.
        auto.savedCopy = json("uid" to 5, "folder" to "Drafts", "account_id" to "a")
        auto.saved = localForm.copy(files = emptyList())
        assertTrue(auto.dirty)
        assertNotNull(auto.unsavedFilesWarning(ComposeSeed()))
        assertTrue(auto.canAutosaveNow(ComposeSeed(), dialogOpen = false, now = now, minimizing = true))

        val savedWithFiles = ComposerSession(localForm)
        savedWithFiles.edit(localForm.copy(subject = "Changed"))
        savedWithFiles.lastSaveAt = 0
        savedWithFiles.lastEditAt = 0
        assertFalse(savedWithFiles.canAutosaveNow(ComposeSeed(), dialogOpen = false, now = now, minimizing = true))
        assertFalse(savedWithFiles.canAutosaveNow(ComposeSeed(), dialogOpen = true, now = now, minimizing = true))
        assertNotNull(savedWithFiles.minimizeBlockMessage(ComposeSeed()))
    }

    @Test fun editorRetainsHistoryOnlyInItsOwnSessionAndClearsItWithoutChangingTheDraft() {
        val form = baseForm().copy(document = MailDocument("after"))
        val session = ComposerSession(form)
        val seed = ComposeSeed().also { it.session = session }
        session.cursor.record(MailDocument("before"))
        session.cursor.place(4)
        assertSame(session.cursor, seed.session?.cursor)
        assertTrue(session.cursor.canUndo)
        assertFalse(ComposerSession(form).cursor.canUndo)
        assertEquals("before", session.cursor.restore(form.document, true).text)
        assertTrue(session.cursor.canRedo)
        session.cursor.clearHistory()
        assertFalse(session.cursor.canUndo)
        assertFalse(session.cursor.canRedo)
        assertEquals(0, session.cursor.selection.start)
        assertEquals(form, session.form)
    }

    @Test fun scheduledTimeOnlyChangeBlocksSwitchIncludingSendNowAndInvalidOriginal() {
        val at = java.time.Instant.parse("2026-10-26T07:00:00Z")
        val seed = ComposeSeed("scheduled", json("sendAt" to at.toString()))
        val session = ComposerSession(baseForm())
        session.schedule(at)
        assertNull(session.minimizeBlockMessage(seed))
        session.schedule(at.plusSeconds(60))
        assertFalse(session.dirty)
        assertNotNull(composerSwitchBlockMessage(seed, session))
        session.schedule(null)
        assertNotNull(session.minimizeBlockMessage(seed))
        session.schedule(at)
        assertNull(session.minimizeBlockMessage(seed))
        assertNotNull(session.minimizeBlockMessage(seed.copy(message = json("sendAt" to "broken"))))
    }

    @Test fun minimizeAllowsPendingDeliveryButBlocksUnsavedFilesScheduledEditAndQueuedSend() {
        val base = baseForm()
        val withFiles = base.copy(files = listOf(MailFile("note.txt", "text/plain")))
        val session = ComposerSession(base)
        session.edit(withFiles)
        assertNotNull(session.minimizeBlockMessage(ComposeSeed()))
        session.sendPhase = SendPhase.PENDING
        assertNull(session.minimizeBlockMessage(ComposeSeed()))
        session.sendPhase = SendPhase.DELIVERING
        assertNull(session.minimizeBlockMessage(ComposeSeed()))

        val queued = ComposerSession(base)
        queued.edit(base.copy(subject = "Changed"))
        queued.pendingSubmit = PendingComposerSend(save = false)
        assertNotNull(queued.minimizeBlockMessage(ComposeSeed()))
        assertFalse(queued.canAutosaveNow(ComposeSeed(), dialogOpen = false, now = 60_000_000_000L))

        val scheduledSeed = ComposeSeed("scheduled",
            json("id" to "m1", "sendAt" to "2026-10-26T07:00:00Z", "spec" to json("to" to JSONArray())))
        val scheduled = ComposerSession(base)
        scheduled.edit(base.copy(subject = "Changed"))
        assertNotNull(scheduled.minimizeBlockMessage(scheduledSeed))
    }
}
