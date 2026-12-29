package dev.mailflow.m3

import java.io.OutputStream
import java.net.URLDecoder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftInboxIntegrationTest {
    private class FakeApi(
        private val accounts: List<JSONObject>,
        prefs: JSONObject,
        private val folders: Map<String, List<JSONObject>> = emptyMap(),
        private val list: suspend (String, Map<String, String>) -> JSONObject = { _, _ ->
            json("messages" to JSONArray(), "total" to 0)
        },
        private val indicators: suspend (JSONObject) -> JSONObject = {
            json("indicators" to JSONObject())
        },
        private val replyDraft: suspend (String, String) -> JSONObject = { _, _ ->
            json("draft" to JSONObject.NULL)
        },
        body: suspend (String, Map<String, String>) -> JSONObject = { id, _ ->
            json("text" to "Body $id")
        },
        private val bcc: suspend (String) -> JSONObject = { json("bcc" to JSONArray()) },
        private val thread: suspend (Map<String, String>) -> JSONObject = { json("messages" to JSONArray()) },
        private val tags: suspend (List<String>) -> JSONObject = { JSONObject() }
    ) : MailApi {
        private val bodyHandler = body
        override val demo = false
        val calls = mutableListOf<Triple<String, String, JSONObject?>>()
        private val currentPrefs = JSONObject(prefs.toString())

        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add(Triple(method, path, body?.let { JSONObject(it.toString()) }))
            val route = path.substringBefore('?')
            val params = path.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate {
                val key = it.substringBefore('=')
                val value = it.substringAfter('=', "")
                URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8")
            }
            return when {
                route == "/accounts" && method == "GET" -> JSONArray().apply { accounts.forEach { put(it) } }
                route.startsWith("/accounts/") && route.endsWith("/folders") && method == "GET" -> {
                    val id = route.removePrefix("/accounts/").removeSuffix("/folders")
                    JSONArray().apply { folders[id].orEmpty().forEach { put(it) } }
                }
                route == "/auth/preferences" && method == "GET" -> JSONObject(currentPrefs.toString())
                route == "/auth/preferences" && method == "PATCH" -> {
                    if (body != null) body.keys().forEach { key -> currentPrefs.put(key, body.opt(key)) }
                    JSONObject(currentPrefs.toString())
                }
                route == "/auth/registration-status" -> json("displayName" to "MailFlow")
                route == "/mail/unread-counts" -> json("total" to 0, "byAccount" to JSONObject(), "snapshots" to JSONObject())
                route == "/mail/category-counts" -> json("counts" to JSONObject(), "totals" to JSONObject())
                route == "/mail/reply-drafts/indicators" && method == "POST" -> indicators(body ?: JSONObject())
                route == "/mail/reply-drafts/indicators" -> json("indicators" to JSONObject())
                route == "/mail/message-metadata" -> json("messages" to JSONArray())
                route == "/mail/scheduled" -> json("messages" to JSONArray())
                route == "/mail/sync" || route == "/mail/sync-folder" || route.startsWith("/mail/messages/bulk-") ->
                    json("ok" to true, "ids" to JSONArray())
                route == "/mail/messages" && method == "GET" || route == "/search" -> list(route, params)
                route == "/mail/thread" -> thread(params)
                route == "/tags/messages" -> tags(params["ids"].orEmpty().split(',').filter { it.isNotBlank() })
                route.startsWith("/mail/messages/") && route.endsWith("/reply-draft") -> {
                    val id = route.removePrefix("/mail/messages/").removeSuffix("/reply-draft")
                    replyDraft(id, path)
                }
                route.startsWith("/mail/messages/") && route.endsWith("/body") -> {
                    val id = route.removePrefix("/mail/messages/").removeSuffix("/body")
                    bodyHandler(id, params)
                }
                route.startsWith("/mail/messages/") && route.endsWith("/bcc") -> {
                    bcc(route.removePrefix("/mail/messages/").removeSuffix("/bcc"))
                }
                else -> JSONObject()
            }
        }

        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    private fun account(id: String) = json(
        "id" to id, "name" to "Account $id", "email_address" to "$id@example.org",
        "enabled" to true, "folder_mappings" to json("drafts" to "Drafts")
    )

    private fun user() = json("id" to "u1", "username" to "user", "isAdmin" to false)

    private fun row(
        id: String, account: String = "a", folder: String = "INBOX", extra: JSONObject.() -> Unit = {}
    ) = json(
        "id" to id, "account_id" to account, "folder" to folder, "subject" to "Subject $id",
        "from_name" to "Sender", "from_email" to "sender@example.org",
        "to_addresses" to JSONArray().put(json("name" to "Me", "email" to "a@example.org")),
        "date" to "2026-01-02T03:04:05Z", "snippet" to "snippet $id",
        "is_read" to true, "is_starred" to false, "message_count" to 1
    ).apply(extra)

    private fun listResponse(rows: List<JSONObject>, total: Int = rows.size) =
        json("messages" to JSONArray().apply { rows.forEach { put(it) } }, "total" to total)

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Test fun inboxSearchIndicatorsRespectSelectedAccountAndThreadScope() = runBlocking {
        val prefs = json(
            "pageSize" to "25", "scrollMode" to "infinite", "showMessagePreviews" to false,
            "conversationMode" to "list", "categorizationEnabled" to false
        )
        val m1 = row("m1", "a")
        val m2 = row("m2", "b")
        val m3 = row("m3", "a", "Sent")
        val requests = mutableListOf<JSONObject>()
        val api = FakeApi(
            listOf(account("a"), account("b")), prefs,
            list = { route, _ ->
                if (route == "/search") listResponse(listOf(m1, m2)) else listResponse(listOf(m1, m2, m3))
            },
            indicators = { body ->
                synchronized(requests) { requests.add(JSONObject(body.toString())) }
                val indicators = JSONObject()
                val ids = body.getJSONArray("ids")
                for (i in 0 until ids.length()) indicators.put(ids.getString(i), json("exists" to true))
                json("indicators" to indicators)
            }
        )
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        val first = requests.last()
        assertEquals(setOf("m1", "m2"), first.getJSONArray("ids").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() })
        assertEquals(true, first.getBoolean("threaded"))
        assertFalse(first.has("accountId"))

        mail.navigate(MailQuery(account = "a", folder = "INBOX", search = "report"))
        yield()
        val search = requests.last()
        assertEquals(listOf("m1"), search.getJSONArray("ids").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertEquals("a", search.getString("accountId"))
        assertEquals(false, search.getBoolean("threaded"))
        assertEquals(true, mail.replyDrafts["m1"]?.exists)
        assertNull(mail.replyDrafts["m2"])
        scope.cancel()

        assertEquals(listOf(100, 1), replyDraftIndicatorBatches((0..100).map { "id-$it" }).map { it.size })
    }

    @Test fun staleIndicatorResponseAfterLeavingFolderIsDiscarded() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val prefs = json("pageSize" to "25", "scrollMode" to "infinite", "showMessagePreviews" to false)
        val inbox = row("old", "a")
        val api = FakeApi(
            listOf(account("a")), prefs,
            list = { _, params -> if (params["folder"] == "INBOX") listResponse(listOf(inbox)) else listResponse(emptyList()) },
            indicators = {
                gate.await()
                json("indicators" to json("old" to json("exists" to true)))
            }
        )
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        assertTrue(api.calls.any { it.second == "/mail/reply-drafts/indicators" })
        mail.navigate(MailQuery(account = "a", folder = "Sent"))
        yield()
        gate.complete(Unit)
        repeat(4) { yield() }
        assertTrue("stale indicators from the previous folder must not survive", mail.replyDrafts.isEmpty())
        scope.cancel()
    }

    @Test fun indicatorVisibilityRequiresInboxContextAndHidesOutsideInbox() {
        val inbox = row("m1")
        val sent = row("m2", folder = "Sent")
        val exists = ReplyDraftStatus(exists = true)
        val error = ReplyDraftStatus(error = "offline")
        assertTrue(replyDraftVisible(inbox, "INBOX", exists))
        assertTrue(replyDraftVisible(inbox, "inbox", error))
        assertFalse(replyDraftVisible(sent, "INBOX", exists))
        assertFalse(replyDraftVisible(inbox, "Sent", exists))
        assertFalse(replyDraftVisible(inbox, "INBOX", ReplyDraftStatus(exists = false)))
        assertFalse(replyDraftVisible(inbox, "INBOX", null))
        assertTrue(replyDraftIndicatorEligible(inbox, MailQuery(account = "a", folder = "INBOX", search = "x")))
        assertFalse(replyDraftIndicatorEligible(inbox, MailQuery(account = "b", folder = "INBOX")))
        assertFalse(replyDraftIndicatorEligible(sent, MailQuery(folder = "INBOX")))
    }

    @Test fun manualReplyDraftUsesSelectedAccountScopeAndPreservesPendingComposer() = runBlocking {
        val prefs = json(
            "pageSize" to "25", "scrollMode" to "infinite", "showMessagePreviews" to false,
            "conversationMode" to "list", "autoOpenReplyDrafts" to false
        )
        val draft = json(
            "id" to "draft-1", "account_id" to "a", "folder" to "Drafts", "uid" to 7,
            "message_id" to "<draft-1@example.org>", "subject" to "Re: hi",
            "attachments_complete" to true, "in_reply_to" to "<m1@example.org>"
        )
        var draftPath = ""
        val api = FakeApi(
            listOf(account("a"), account("b")), prefs,
            list = { _, _ -> listResponse(emptyList()) },
            replyDraft = { _, path ->
                draftPath = path
                json("draft" to draft, "body" to json("text" to "Saved reply", "attachments" to JSONArray()))
            }
        )
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        mail.navigate(MailQuery(account = "a", folder = "INBOX"))
        yield()
        val old = ComposeSeed(subject = "Existing", text = "Keep me")
        val form = old.initialForm(emptyList(), JSONArray())
        val session = ComposerSession(form)
        session.edit(form.copy(subject = "Edited existing"))
        old.session = session
        mail.composing = old

        mail.replyDraft(row("m1", "b"))
        yield()
        assertTrue(draftPath.contains("open=true"))
        assertTrue(draftPath.contains("threaded=true"))
        assertTrue(draftPath.contains("accountId=a"))
        assertEquals("draft", mail.composing?.mode)
        assertEquals("Saved reply", mail.composing?.body?.str("text"))
        assertTrue("pending composer must be preserved", mail.editors.any { it === old })
        assertEquals("Edited existing", old.session?.form?.subject)
        assertTrue(old.session?.dirty == true)
        scope.cancel()
    }

    @Test fun manualReplyDraftRejectsIncompleteAttachmentsAndStaleSelection() = runBlocking {
        val prefs = json(
            "pageSize" to "25", "scrollMode" to "infinite", "showMessagePreviews" to false,
            "conversationMode" to "off", "autoOpenReplyDrafts" to false
        )
        val gate = CompletableDeferred<Unit>()
        val draft = json(
            "id" to "draft-1", "account_id" to "a", "folder" to "Drafts", "uid" to 7,
            "message_id" to "<draft-1@example.org>", "attachments_complete" to true
        )
        val api = FakeApi(
            listOf(account("a")), prefs,
            list = { _, _ -> listResponse(emptyList()) },
            replyDraft = { _, _ ->
                gate.await()
                json("draft" to draft, "body" to json("text" to "Saved reply", "attachments" to JSONArray()))
            }
        )
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        mail.navigate(MailQuery(account = "a", folder = "INBOX"))
        yield()
        val first = row("m1", "a")
        val second = row("m2", "a")
        mail.open(first)
        repeat(3) { yield() }
        assertEquals("m1", mail.current?.id)
        mail.replyDraft(first)
        yield()
        mail.open(second)
        repeat(3) { yield() }
        assertEquals("m2", mail.current?.id)
        gate.complete(Unit)
        repeat(4) { yield() }
        assertNull("stale reply draft response must not open a composer", mail.composing)

        val incompleteApi = FakeApi(
            listOf(account("a")), prefs,
            list = { _, _ -> listResponse(emptyList()) },
            replyDraft = { _, _ ->
                json("draft" to json(
                    "id" to "draft-2", "account_id" to "a", "folder" to "Drafts", "uid" to 8,
                    "attachments_complete" to false
                ), "body" to json("text" to "bad"))
            }
        )
        val mail2 = Mailbox(incompleteApi, user(), scope)
        mail2.navigate(MailQuery(account = "a", folder = "INBOX"))
        yield()
        mail2.replyDraft(row("m1", "a"))
        repeat(3) { yield() }
        assertNull(mail2.composing)
        scope.cancel()
    }

    @Test fun autoOpenWaitsForIndicatorAndRespectsManualComposerAndSearchScope() = runBlocking {
        val prefs = json(
            "pageSize" to "25", "scrollMode" to "infinite", "showMessagePreviews" to false,
            "conversationMode" to "off", "autoOpenReplyDrafts" to true
        )
        val original = row("m1", "a")
        val draft = json(
            "id" to "draft-1", "account_id" to "a", "folder" to "Drafts", "uid" to 7,
            "message_id" to "<draft-1@example.org>", "attachments_complete" to true
        )
        val draftPaths = mutableListOf<String>()
        val api = FakeApi(
            listOf(account("a")), prefs,
            list = { route, _ ->
                if (route == "/search") listResponse(listOf(original)) else listResponse(listOf(original))
            },
            indicators = { body ->
                val ids = body.getJSONArray("ids")
                val map = JSONObject()
                for (i in 0 until ids.length()) map.put(ids.getString(i), json("exists" to true))
                json("indicators" to map)
            },
            replyDraft = { id, path ->
                draftPaths.add("$id:$path")
                json("draft" to draft, "body" to json("text" to "Saved reply", "attachments" to JSONArray()))
            }
        )
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        assertEquals(true, mail.replyDrafts["m1"]?.exists)
        mail.navigate(MailQuery(account = "a", folder = "INBOX"))
        yield()
        assertEquals(true, mail.replyDrafts["m1"]?.exists)
        mail.open(original)
        delay(450)
        yield()
        assertEquals("draft", mail.composing?.mode)
        assertTrue(draftPaths.single().contains("open=true"))
        assertTrue(draftPaths.single().contains("threaded=false"))
        assertTrue(draftPaths.single().contains("accountId=a"))
        scope.cancel()

        // Search results still auto-open in the inbox view.
        val searchScope = newScope()
        val searchPaths = mutableListOf<String>()
        val searchApi = FakeApi(
            listOf(account("a")), prefs,
            list = { _, _ -> listResponse(listOf(original)) },
            indicators = { body ->
                val ids = body.getJSONArray("ids")
                val map = JSONObject()
                for (i in 0 until ids.length()) map.put(ids.getString(i), json("exists" to true))
                json("indicators" to map)
            },
            replyDraft = { id, path ->
                searchPaths.add("$id:$path")
                json("draft" to draft, "body" to json("text" to "Saved reply", "attachments" to JSONArray()))
            }
        )
        val searchMail = Mailbox(searchApi, user(), searchScope)
        searchMail.load()
        yield()
        searchMail.navigate(MailQuery(account = "a", folder = "INBOX", search = "report"))
        yield()
        searchMail.open(original)
        delay(450)
        yield()
        assertEquals("draft", searchMail.composing?.mode)
        assertTrue(searchPaths.single().contains("threaded=false"))
        searchScope.cancel()

        // A manual composer blocks automatic opening.
        val blockedScope = newScope()
        val blocked = Mailbox(api, user(), blockedScope)
        blocked.load()
        yield()
        blocked.composing = ComposeSeed(subject = "Manual")
        blocked.open(original)
        delay(450)
        yield()
        assertEquals("Manual", blocked.composing?.subject)
        blockedScope.cancel()
    }

    @Test fun tappingDraftInDraftsOpensComposerButSearchKeepsReaderEditButton() = runBlocking {
        val prefs = json(
            "pageSize" to "25", "scrollMode" to "infinite", "showMessagePreviews" to false,
            "conversationMode" to "off", "autoOpenReplyDrafts" to false
        )
        val draft = row("draft-1", "a", "Drafts", extra = {
            put("uid", 11)
            put("subject", "Draft subject")
        })
        val bodyCalls = mutableListOf<String>()
        val bccCalls = mutableListOf<String>()
        val api = FakeApi(
            listOf(account("a")), prefs,
            folders = mapOf("a" to listOf(json("path" to "Drafts", "special_use" to "\\Drafts"))),
            list = { route, params ->
                if (route == "/search") listResponse(listOf(draft)) else listResponse(listOf(draft))
            },
            body = { id, params ->
                bodyCalls.add("$id:${params["remoteImages"].orEmpty()}")
                json("text" to "Draft body", "attachments" to JSONArray(), "bccAddresses" to JSONArray())
            },
            bcc = { id ->
                bccCalls.add(id)
                json("bcc" to JSONArray().put(json("name" to "Hidden", "email" to "hidden@example.org")))
            }
        )
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        mail.navigate(MailQuery(account = "a", folder = "Drafts"))
        yield()
        assertTrue(mail.hasDraftInDraftsFolder(draft))
        mail.open(draft)
        repeat(4) { yield() }
        assertEquals("draft", mail.composing?.mode)
        assertEquals("draft-1", mail.composing?.message?.str("id"))
        assertEquals("Draft body", mail.composing?.body?.str("text"))
        assertTrue(bodyCalls.any { it == "draft-1:1" })
        assertTrue(bccCalls.any { it == "draft-1" })
        assertEquals("hidden@example.org", mail.composing?.message?.getJSONArray("bcc_addresses")?.optJSONObject(0)?.str("email"))

        // Access through search opens the reader so its explicit edit action stays available.
        mail.composing = null
        mail.navigate(MailQuery(account = "a", folder = "INBOX", search = "Draft"))
        yield()
        assertFalse(mail.hasDraftInDraftsFolder(draft))
        mail.open(draft)
        repeat(4) { yield() }
        assertNull(mail.composing)
        assertEquals("draft-1", mail.current?.id)
        assertTrue(mail.isDraft(draft))
        scope.cancel()
    }

    @Test fun draftBccFailureFallsBackToReadOnlyReader() = runBlocking {
        val prefs = json(
            "pageSize" to "25", "scrollMode" to "infinite", "showMessagePreviews" to false,
            "conversationMode" to "off"
        )
        val draft = row("draft-1", "a", "Drafts", extra = { put("uid", 11) })
        val api = FakeApi(
            listOf(account("a")), prefs,
            folders = mapOf("a" to listOf(json("path" to "Drafts", "special_use" to "\\Drafts"))),
            list = { _, _ -> listResponse(listOf(draft)) },
            body = { _, _ -> json("text" to "Draft body", "attachments" to JSONArray()) },
            bcc = { error("bcc unavailable") }
        )
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        mail.navigate(MailQuery(account = "a", folder = "Drafts"))
        yield()
        mail.open(draft)
        repeat(5) { yield() }
        assertNull(mail.composing)
        assertEquals("draft-1", mail.current?.id)
        assertTrue(mail.isDraft(draft))
        scope.cancel()
    }

    @Test fun closingSearchRestoresPreviouslyLoadedNonPaginatedRange() = runBlocking {
        val prefs = json(
            "pageSize" to "25", "scrollMode" to "infinite", "showMessagePreviews" to false,
            "categorizationEnabled" to false
        )
        val listCalls = mutableListOf<String>()
        val api = FakeApi(
            listOf(account("a")), prefs,
            list = { route, params ->
                listCalls.add("$route|${params.entries.joinToString("&") { "${it.key}=${it.value}" }}")
                if (route == "/search") {
                    listResponse(listOf(row("result-1", "a")), total = 1)
                } else {
                    val offset = params["offset"]?.toIntOrNull() ?: 0
                    val limit = (params["limit"]?.toIntOrNull() ?: 25).coerceAtMost(500)
                    val count = limit.coerceAtMost((200 - offset).coerceAtLeast(0))
                    val rows = (0 until count).map { row("m-${offset + it}", "a") }
                    listResponse(rows, total = 200)
                }
            }
        )
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        assertEquals(25, mail.messages.size)
        mail.refresh(append = true)
        yield()
        assertEquals(50, mail.messages.size)
        mail.search("report")
        yield()
        assertEquals("report", mail.query.search)
        mail.closeSearch()
        yield()
        assertTrue(mail.query.search.isBlank())
        assertEquals(50, mail.messages.size)
        val restored = listCalls.last { it.startsWith("/mail/messages|") }
        assertTrue(restored, restored.contains("limit=50") && restored.contains("offset=0"))
        scope.cancel()
    }

    @Test fun refreshTagsIncludesExpandedConversationAndInlineThreadRows() = runBlocking {
        val prefs = json(
            "pageSize" to "25", "scrollMode" to "infinite", "showMessagePreviews" to false,
            "conversationMode" to "pane"
        )
        val root = row("head", "a", extra = {
            put("thread_id", "<t@example.org>")
            put("message_count", 2)
        })
        val child = row("child", "a", extra = { put("thread_id", "<t@example.org>") })
        val tagRequests = mutableListOf<List<String>>()
        val api = FakeApi(
            listOf(account("a")), prefs,
            list = { _, _ -> listResponse(listOf(root)) },
            body = { id, _ -> json("text" to "Body $id") },
            thread = { json("messages" to JSONArray().put(root).put(child)) },
            tags = { ids ->
                tagRequests.add(ids)
                JSONObject().apply {
                    ids.forEach { id -> put(id, JSONArray().put(json("name" to "Tag $id", "color" to "#3B82F6"))) }
                }
            }
        )
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        mail.open(root)
        repeat(5) { yield() }
        assertEquals(2, mail.conversation.size)
        assertTrue(tagRequests.any { it.containsAll(listOf("head", "child")) })
        assertNotNull(mail.tags["child"])
        scope.cancel()

        val inlinePrefs = json(
            "pageSize" to "25", "scrollMode" to "infinite", "showMessagePreviews" to false,
            "conversationMode" to "list"
        )
        val inlineTagRequests = mutableListOf<List<String>>()
        val inlineApi = FakeApi(
            listOf(account("a")), inlinePrefs,
            list = { _, _ -> listResponse(listOf(root)) },
            thread = { json("messages" to JSONArray().put(root).put(child)) },
            tags = { ids ->
                inlineTagRequests.add(ids)
                JSONObject().apply {
                    ids.forEach { id -> put(id, JSONArray().put(json("name" to "Tag $id", "color" to "#3B82F6"))) }
                }
            }
        )
        val inlineScope = newScope()
        val inlineMail = Mailbox(inlineApi, user(), inlineScope)
        inlineMail.load()
        yield()
        inlineMail.expandThread(root)
        repeat(4) { yield() }
        assertEquals(listOf("head", "child"), inlineMail.inlineMessages.map { it.id })
        assertTrue(inlineTagRequests.any { it.containsAll(listOf("head", "child")) })
        assertNotNull(inlineMail.tags["child"])
        inlineScope.cancel()
    }

    @Test fun singlePaneReturnsAfterRemovalWhileSplitKeepsNeighborBehavior() {
        val rows = listOf(row("a"), row("b"), row("c"))
        assertEquals("b", nextRowAfterRemoval(rows, "a", setOf("a"), "next")?.id)
        assertNull(nextRowAfterRemoval(rows, "a", setOf("a"), "next", singlePane = true))
        assertNull(nextRowAfterRemoval(rows, "b", setOf("b"), "previous", singlePane = true))
        assertNull(nextRowAfterRemoval(rows, "b", setOf("b"), "list"))
        val scope = newScope()
        val mail = Mailbox(FakeApi(emptyList(), JSONObject()), user(), scope)
        assertFalse(mail.isSinglePaneNow())
        mail.markSinglePane(true)
        assertTrue(mail.isSinglePaneNow())
        mail.markSinglePane(false)
        assertFalse(mail.isSinglePaneNow())
        scope.cancel()
    }
}
