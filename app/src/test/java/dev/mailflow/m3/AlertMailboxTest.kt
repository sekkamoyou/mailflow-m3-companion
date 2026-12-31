package dev.mailflow.m3

import java.io.OutputStream
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AlertMailboxTest {
    private val tap = AlertTap("slot", "12345678-1234-4123-8123-123456789abc")
    private val path = "/mail/messages/${tap.id}"

    private inner class Api : MailApi {
        override val demo = false
        val calls = mutableListOf<String>()
        var conversationMode = "pane"
        val indicators = mutableListOf<JSONObject>()
        var draftAccount = ""
        var prefsAutoOpen = false
        var preferences: CompletableDeferred<Unit>? = null
        var fetch: CompletableDeferred<Unit>? = null
        val read = mutableListOf<String>()
        val incoming = json("id" to tap.id, "account_id" to "b", "folder" to "INBOX",
            "subject" to "Alert", "is_read" to true, "from_email" to "sender@example.invalid")
        val original = json("id" to "other", "account_id" to "a", "folder" to "INBOX",
            "subject" to "Other", "is_read" to true, "thread_id" to "shared")
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls += path
            return when (path.substringBefore('?')) {
                "/accounts" -> JSONArray(listOf("a", "b", "off").map {
                    json("id" to it, "enabled" to (it != "off"), "email_address" to "$it@example.invalid")
                })
                "/auth/preferences" -> {
                    preferences?.await()
                    json("categorizationEnabled" to true, "conversationMode" to conversationMode,
                        "autoOpenReplyDrafts" to prefsAutoOpen,
                        "pageSize" to "25", "scrollMode" to "paginated", "showMessagePreviews" to false)
                }
                "/mail/messages", "/search" -> {
                    val offset = path.substringAfter("offset=").substringBefore("&").toInt()
                    val size = path.substringAfter("limit=").substringBefore("&").toInt()
                    json("messages" to JSONArray((offset until minOf(offset + size, 60)).map { n ->
                        original.with("id", "old-$n").put("thread_id", "old-thread-$n")
                    }), "total" to 60)
                }
                "/mail/resolve-message", this@AlertMailboxTest.path -> {
                    fetch?.await()
                    incoming
                }
                "/mail/reply-drafts/indicators" -> {
                    indicators += requireNotNull(body)
                    val data = JSONObject()
                    if (body.getJSONArray("ids").optString(0) == tap.id && draftAccount.isNotBlank())
                        data.put(tap.id, json("exists" to true, "accountId" to draftAccount))
                    json("indicators" to data)
                }
                "${this@AlertMailboxTest.path}/reply-draft" -> json(
                    "draft" to json("id" to "draft-id", "account_id" to draftAccount, "attachments_complete" to true),
                    "body" to json("text" to "Existing reply")
                )
                "/mail/thread" -> json("messages" to JSONArray().put(incoming).put(original))
                "${this@AlertMailboxTest.path}/body", "/mail/messages/other/body" -> json("text" to "body")
                "/mail/messages/bulk-read" -> {
                    val ids = requireNotNull(body).getJSONArray("ids")
                    repeat(ids.length()) { read += ids.getString(it) }
                    json("ok" to true)
                }
                "/tags/messages" -> json(tap.id to JSONArray().put(json("id" to "tag")))
                "/accounts/a/folders", "/accounts/b/folders" -> JSONArray()
                else -> JSONObject()
            }
        }

        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    private fun withMailbox(block: suspend (Api, Mailbox) -> Unit) = runBlocking {
        val api = Api()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val mail = Mailbox(api, json("id" to "owner"), scope)
        try {
            block(api, mail)
        } finally {
            scope.cancel()
        }
    }

    @Test fun openingOutsideAScopedSearchKeepsItsPageAndEarlierCategory() = withMailbox { _, mail ->
        mail.load()
        mail.navigate(MailQuery(account = "a", unread = true, sort = "subject", ascending = true))
        mail.navigate(mail.query.copy(category = "newsletter"))
        mail.turnPage(true)
        val origin = mail.query
        assertEquals("newsletter", origin.category)
        assertEquals(25, mail.pageStart)
        mail.search("report", all = false)
        mail.turnPage(true)
        val search = mail.query
        assertTrue(search.inFolder)
        assertTrue(search.unread)
        val ids = mail.messages.map { it.id }
        mail.openAlertMessage(tap) { true }
        assertEquals(tap.id, mail.current?.id)
        assertEquals("tag", mail.tags[tap.id]?.single()?.id)
        assertEquals("body", mail.body?.str("text"))
        mail.closeMessage()
        assertEquals(search, mail.query)
        assertEquals(25, mail.pageStart)
        assertEquals(ids, mail.messages.map { it.id })
        mail.closeSearch()
        assertEquals(origin, mail.query)
        assertEquals(25, mail.pageStart)
    }

    @Test fun replyUsesTappedAccountWithoutReplacingTheOriginalFolderOrFetchingTheBody() = withMailbox { api, mail ->
        mail.load()
        mail.navigate(MailQuery(account = "a", folder = "Projects"))
        val view = mail.query
        mail.openAlertMessage(tap.copy(reply = true)) { true }
        assertEquals("reply", mail.composing?.mode)
        assertEquals(tap.id, mail.composing?.message?.id)
        assertEquals("b", mail.composing?.accountId)
        assertFalse(api.calls.any { it.startsWith("$path/body") })
        mail.composing = null
        assertNull(mail.current)
        assertEquals(view, mail.query)
    }

    @Test fun singleMessageReadAndThreadActionsStayInTheTappedAccount() = withMailbox { api, mail ->
        mail.load()
        val list = mail.query
        mail.selectOnlyRow(mail.messages.first())
        api.incoming.put("thread_id", "shared").put("message_count", 2)
            .put("unread_count", 2).put("is_read", false)
        mail.openAlertMessage(tap) { true }
        assertFalse(mail.rowSelectionActive())
        assertEquals(listOf(tap.id), api.read)
        assertEquals(listOf(tap.id), mail.conversation.map { it.id })
        assertTrue(api.calls.contains("/mail/thread?id=shared&unified=false"))
        assertEquals(MailQuery(account = "b"), mail.readerQueryFor(requireNotNull(mail.current)))
        assertEquals(list, mail.readerQueryFor(mail.messages.first()))
        mail.closeMessage()
        mail.open(api.original)
        assertEquals(list, mail.readerQueryFor(requireNotNull(mail.current)))
        assertEquals(setOf(tap.id, "other"), mail.conversation.map { it.id }.toSet())
    }

    @Test fun draftChecksUseOnlyTheAlertMessageAndNeverOverrideListIndicators() = withMailbox { api, mail ->
        mail.load()
        mail.navigate(MailQuery(account = "a", folder = "Projects"))
        api.draftAccount = "b"
        val before = api.indicators.size
        mail.openAlertMessage(tap) { true }
        val current = requireNotNull(mail.current)
        val request = api.indicators.drop(before).single()
        assertEquals("b", request.str("accountId"))
        assertFalse(request.getBoolean("threaded"))
        assertEquals(JSONArray().put(tap.id).toString(), request.getJSONArray("ids").toString())
        assertTrue(replyDraftVisible(current, mail.readerQueryFor(current).folder, mail.readerDraftStatus(current)))
        assertFalse(mail.replyDrafts.containsKey(tap.id))
        mail.replyDraft(current)
        assertTrue(api.calls.contains("$path/reply-draft?open=true&threaded=false&accountId=b"))
        assertEquals("b", mail.composing?.accountId)
        assertEquals("draft-id", mail.composing?.message?.id)
    }

    @Test fun foreignIndicatorAndOtherAccountsPrintEntriesAreExcluded() = withMailbox { api, mail ->
        api.conversationMode = "off"
        api.draftAccount = "a"
        api.prefsAutoOpen = true
        api.incoming.put("thread_id", "shared")
        mail.load()
        mail.openAlertMessage(tap) { true }
        val current = requireNotNull(mail.current)
        assertNull(mail.readerDraftStatus(current))
        assertTrue(mail.conversation.isEmpty())
        val printed = collectConversationPrintResult(mail, current, mail.body)
        assertEquals(listOf(tap.id), printed.entries.map { it.message.id })
        assertTrue(api.calls.none { it.contains("reply-draft?") || it == "/mail/messages/other/body" })
        assertNull(mail.composing)
    }

    @Test fun invalidOrDisabledAccountAndForeignMessageNeverOpen() = withMailbox { api, mail ->
        mail.load()
        val list = mail.query
        for (id in listOf("", "off", "unknown")) {
            api.incoming.put("account_id", id)
            mail.openAlertMessage(tap) { true }
            assertNull(mail.current)
        }
        api.incoming.put("account_id", "b").put("id", "wrong")
        mail.openAlertMessage(tap.copy(reply = true)) { true }
        assertNull(mail.composing)
        assertEquals(list, mail.query)
    }

    @Test fun lockRestoreReopensTheMessageWithoutSwitchingTheDefaultMailbox() = withMailbox { api, mail ->
        api.incoming.put("thread_id", "shared")
        mail.load()
        val view = mail.query
        mail.restoreSelectedMessage(tap.id)
        assertEquals(tap.id, mail.current?.id)
        assertEquals(listOf(tap.id), mail.conversation.map { it.id })
        assertTrue(api.calls.contains("/mail/resolve-message?ref=${tap.id}"))
        mail.closeMessage()
        assertEquals(view, mail.query)
    }

    @Test fun coldTapWaitsForPreferencesAndAChangedSlotDropsTheResponse() = withMailbox { api, mail ->
        coroutineScope {
            api.preferences = CompletableDeferred()
            mail.load()
            assertTrue(mail.accounts.isNotEmpty())
            var valid = true
            api.fetch = CompletableDeferred()
            val opening = launch(start = CoroutineStart.UNDISPATCHED) { mail.openAlertMessage(tap) { valid } }
            assertFalse(api.calls.contains(path))
            api.preferences!!.complete(Unit)
            yield()
            assertTrue(api.calls.contains(path))
            valid = false
            api.fetch!!.complete(Unit)
            opening.join()
            assertNull(mail.current)
            assertTrue(api.calls.none { it.startsWith("$path/body") })
            assertEquals("primary", mail.query.category)
        }
    }
}
