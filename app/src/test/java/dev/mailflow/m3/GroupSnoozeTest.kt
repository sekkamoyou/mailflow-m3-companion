package dev.mailflow.m3

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStream
import java.time.Instant

class GroupSnoozeTest {
    private val accounts = listOf(
        json("id" to "a", "email_address" to "me@a.invalid", "enabled" to true),
        json("id" to "b", "email_address" to "me@b.invalid", "enabled" to true)
    )

    private fun row(
        id: String,
        account: String = "a",
        folder: String = "INBOX",
        date: Long = 1,
        messageId: String = "<$id@x>",
        draft: Boolean = false
    ) = json(
        "id" to id, "account_id" to account, "folder" to folder,
        "message_id" to messageId, "date" to Instant.ofEpochSecond(1_700_000_000L + date).toString(),
        "from_email" to "friend@a.invalid", "is_draft" to draft
    )

    private class RecordingApi(private val handler: suspend (String, String) -> Any) : MailApi {
        override val demo = true
        val calls = mutableListOf<Pair<String, String>>()
        val snoozes = mutableListOf<Pair<String, JSONObject>>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add(method to path)
            if (method == "POST") snoozes.add(path to (body ?: JSONObject()))
            return handler(method, path)
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun companionsKeepSameAccountFolderNonDraftsAndNewestRows() {
        val rows = listOf(
            row("old", date = 1),
            row("old", date = 1),
            row("copy", date = 2, messageId = "<old@x>"),
            row("newer", date = 3),
            row("draft", date = 4, draft = true),
            row("draft-folder", folder = "Drafts", date = 4),
            row("work", folder = "Work", date = 5),
            row("foreign", account = "b", date = 5),
            row("anchor", date = 6)
        )
        val anchor = rows.last()
        val companions = snoozeCompanions(rows, anchor, accounts, emptyMap())
        assertEquals(listOf("old", "newer"), companions.map { it.id })
        assertFalse(companions.any { it.id == "draft" || it.id == "draft-folder" || it.id == "work" || it.id == "foreign" })
    }

    @Test fun companionsAreCappedToNewestFiveHundred() {
        val rows = (0 until 600).map { row("c$it", date = it.toLong()) } + row("anchor", date = 1000)
        val companions = snoozeCompanions(rows, rows.last(), accounts, emptyMap())
        assertEquals(500, companions.size)
        assertEquals("c100", companions.first().id)
        assertEquals("c599", companions.last().id)
        assertTrue(companions.none { it.id == "anchor" })
    }

    @Test fun anchorMustStillMatchConversationRow() {
        val listed = row("anchor")
        val matches = listOf(row("other"), listed)
        assertNotNull(snoozeAnchor(matches, listed, accounts, emptyMap()))
        assertNull(snoozeAnchor(matches, listed.with("account_id", "b"), accounts, emptyMap()))
        assertNull(snoozeAnchor(matches, listed.with("folder", "Work"), accounts, emptyMap()))
        assertNull(snoozeAnchor(listOf(row("anchor", draft = true)), listed, accounts, emptyMap()))
        assertNull(snoozeAnchor(emptyList(), listed, accounts, emptyMap()))
    }

    @Test fun groupedListSnoozeFetchesFreshThreadAndSendsOptionalWithInOneCall() = runBlocking {
        val anchor = row("head", date = 10)
        val thread = listOf(
            row("old1", date = 1, messageId = "<m1@x>"),
            row("old1", date = 1, messageId = "<m1@x>"),
            row("old2", date = 2, messageId = "<m2@x>"),
            row("copy", date = 2, messageId = "<m2@x>"),
            row("draft", date = 3, draft = true),
            row("work", folder = "Work", date = 4),
            row("foreign", account = "b", date = 4),
            anchor
        )
        val api = RecordingApi { method, path ->
            if (method == "GET") {
                assertEquals("/mail/thread?id=${encode("<thread/1@x>")}&folder=INBOX&unified=true", path)
                json("messages" to JSONArray(thread))
            } else JSONObject()
        }
        val until = Instant.now().plusSeconds(3600)
        snoozeListRow(api, anchor.with("thread_id", "<thread/1@x>"), until, true, accounts, emptyMap(), true)
        assertEquals(2, api.calls.size)
        assertEquals("GET" to "/mail/thread?id=${encode("<thread/1@x>")}&folder=INBOX&unified=true", api.calls[0])
        val (path, body) = api.snoozes.single()
        assertEquals("/mail/messages/head/snooze", path)
        assertEquals(until.toString(), body.getString("until"))
        val with = body.getJSONArray("with")
        assertEquals(listOf("old1", "old2"), (0 until with.length()).map { with.getString(it) })
    }

    @Test fun missingOrChangedAnchorAbortsWithoutSnooze() = runBlocking {
        val original = row("head", date = 10).with("thread_id", "<t@x>")
        for (response in listOf(
            listOf(row("other")),
            listOf(row("head", folder = "Work")),
            listOf(row("head", account = "b")),
            listOf(row("head", draft = true))
        )) {
            val api = RecordingApi { _, _ -> json("messages" to JSONArray(response)) }
            var failed = false
            try {
                snoozeListRow(api, original, Instant.now().plusSeconds(3600), false, accounts, emptyMap(), true)
            } catch (_: IllegalStateException) {
                failed = true
            }
            assertTrue("expected missing anchor refusal for $response", failed)
            assertTrue("no snooze request on missing anchor", api.snoozes.isEmpty())
        }
    }

    @Test fun singleMessageSnoozeStaysOneCallWithoutWithOrThreadFetch() = runBlocking {
        val api = RecordingApi { _, _ -> JSONObject() }
        val until = Instant.now().plusSeconds(3600)
        snoozeListRow(api, row("one"), until, true, accounts, emptyMap(), false)
        assertEquals(listOf<Pair<String, String>>("POST" to "/mail/messages/one/snooze"), api.calls)
        val body = api.snoozes.single().second
        assertEquals(until.toString(), body.getString("until"))
        assertFalse(body.has("with"))
    }

    @Test fun snoozeBodyOmitsEmptyWithAndDeduplicatesIds() {
        val until = Instant.parse("2026-12-30T09:00:00Z")
        assertFalse(snoozeRequestBody(until, emptyList()).has("with"))
        val body = snoozeRequestBody(until, listOf("a", "a", "", "b"))
        val ids = body.getJSONArray("with")
        assertEquals(listOf("a", "b"), (0 until ids.length()).map { ids.getString(it) })
    }

    @Test fun pendingUnsnoozeRefreshIsBoundedAndOnlyForPendingResponses() {
        assertEquals(0, pendingUnsnoozeRefreshRounds(0))
        assertEquals(1, pendingUnsnoozeRefreshRounds(1))
        assertEquals(UNSNOOZE_PENDING_REFRESH_LIMIT, pendingUnsnoozeRefreshRounds(500))
        assertEquals(UNSNOOZE_PENDING_REFRESH_LIMIT, pendingUnsnoozeRefreshRounds(1_000))
        assertTrue(pendingUnsnoozeRefreshRounds(476) in 1..UNSNOOZE_PENDING_REFRESH_LIMIT)
        assertEquals(0, unsnoozePendingCount(null))
        assertEquals(0, unsnoozePendingCount(json("restored" to 2)))
        assertEquals(7, unsnoozePendingCount(json("restored" to 25, "pending" to 7)))
        assertEquals(0, unsnoozePendingCount(json("pending" to -1)))
    }

    @Test fun sampleSnoozeHonorsWithAndUnsnoozeReportsGroupRestore() = runBlocking {
        val api = SampleMailbox()
        val threadPath = "/mail/thread?id=${encode("<review@example.invalid>")}&folder=INBOX&unified=true"
        suspend fun threadRows() = (api.request("GET", threadPath) as JSONObject).getJSONArray("messages").objects()
        val inbox = threadRows().first { it.str("folder") == "INBOX" }
        val sent = threadRows().first { it.str("folder") == "Sent" }
        val until = Instant.now().plusSeconds(3600).toString()
        api.request("POST", "/mail/messages/${inbox.id}/snooze", json("until" to until,
            "with" to JSONArray().put(sent.id).put(sent.id)))
        val afterSnooze = threadRows()
        assertEquals("Snoozed", afterSnooze.first { it.id == inbox.id }.str("folder"))
        assertEquals(until, afterSnooze.first { it.id == inbox.id }.str("snooze_until"))
        assertEquals("Sent", afterSnooze.first { it.id == sent.id }.str("folder"))

        val resnoozed = Instant.now().plusSeconds(7200).toString()
        api.request("PATCH", "/mail/messages/${inbox.id}/snooze", json("until" to resnoozed))
        val snoozed = api.request("GET", "/mail/messages?folder=Snoozed&limit=50") as JSONObject
        val snoozedRows = snoozed.getJSONArray("messages").objects()
        assertEquals(resnoozed, snoozedRows.first { it.id == inbox.id }.str("snooze_until"))

        val unsnoozed = api.request("POST", "/mail/messages/${inbox.id}/unsnooze") as JSONObject
        assertEquals(1, unsnoozed.optInt("restored"))
        assertEquals(0, unsnoozed.optInt("pending"))
        assertEquals("INBOX", threadRows().first { it.id == inbox.id }.str("folder"))
        assertEquals("Sent", threadRows().first { it.id == sent.id }.str("folder"))
    }
}
