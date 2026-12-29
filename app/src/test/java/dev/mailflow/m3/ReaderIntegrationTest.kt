package dev.mailflow.m3

import java.io.OutputStream
import java.net.URLDecoder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

class ReaderIntegrationTest {
    private class FakeApi(
        private val accounts: List<JSONObject>,
        prefs: JSONObject,
        private val folders: Map<String, List<JSONObject>> = emptyMap(),
        private val resolveGate: CompletableDeferred<Unit>? = null,
        private val list: (String, Map<String, String>) -> JSONObject = { _, _ ->
            json("messages" to JSONArray(), "total" to 0)
        }
    ) : MailApi {
        override val demo = false
        var failPrefs = false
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
                route == "/accounts" && method == "GET" -> JSONArray(accounts)
                route.startsWith("/accounts/") && route.endsWith("/folders") && method == "GET" -> {
                    val list = folders[route.removePrefix("/accounts/").removeSuffix("/folders")].orEmpty()
                    JSONArray().apply { list.forEach { put(it) } }
                }
                route == "/auth/preferences" && method == "GET" -> JSONObject(currentPrefs.toString())
                route == "/auth/preferences" && method == "PATCH" -> {
                    if (failPrefs) throw java.io.IOException("offline")
                    if (body != null) body.keys().forEach { key -> currentPrefs.put(key, body.opt(key)) }
                    JSONObject(currentPrefs.toString())
                }
                route == "/auth/registration-status" -> json("displayName" to "MailFlow")
                route == "/mail/unread-counts" -> json("total" to 0, "byAccount" to JSONObject(), "snapshots" to JSONObject())
                route == "/mail/category-counts" -> json("counts" to JSONObject(), "totals" to JSONObject())
                route == "/tags/messages" -> JSONObject()
                route == "/mail/reply-drafts/indicators" -> json("indicators" to JSONObject())
                route == "/mail/message-metadata" -> json("messages" to JSONArray())
                route == "/mail/thread" -> json("messages" to JSONArray())
                route == "/mail/scheduled" -> json("messages" to JSONArray())
                route == "/mail/sync" || route == "/mail/sync-folder" || route.startsWith("/mail/messages/bulk-") ->
                    json("ok" to true, "ids" to JSONArray())
                route == "/search" || (route == "/mail/messages" && method == "GET") -> list(route, params)
                route == "/mail/resolve-message" && method == "GET" -> {
                    resolveGate?.await()
                    if (params["ref"] == "m-0") json(
                        "id" to "m-0", "account_id" to "a", "folder" to "INBOX",
                        "thread_id" to "<thread@example.org>", "subject" to "Restored",
                        "from_name" to "Sender", "from_email" to "sender@example.org",
                        "date" to "2026-01-02T03:04:05Z", "snippet" to "restored snippet",
                        "is_read" to true, "is_starred" to false
                    ) else throw ApiError(404, json("error" to "Message not found"))
                }
                route.startsWith("/mail/messages/") && route.endsWith("/body") ->
                    json("text" to "Body for ${route.removePrefix("/mail/messages/").substringBefore('/')}")
                else -> JSONObject()
            }
        }

        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
        fun posts(route: String) = calls.filter { it.first == "POST" && it.second.substringBefore('?') == route }
    }

    private fun account(id: String) = json(
        "id" to id, "name" to "Account $id", "email_address" to "$id@example.org", "enabled" to true
    )

    private fun user() = json("id" to "user-1", "username" to "user", "isAdmin" to false)

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun listResponse(
        params: Map<String, String>, total: Int, roleFolders: JSONArray? = null
    ): JSONObject {
        val offset = params["offset"]?.toIntOrNull() ?: 0
        val limit = (params["limit"]?.toIntOrNull() ?: 50).coerceAtMost(500)
        val count = limit.coerceAtMost((total - offset).coerceAtLeast(0))
        val messages = JSONArray()
        for (i in 0 until count) {
            val id = "m-${offset + i}"
            messages.put(json(
                "id" to id, "account_id" to (params["accountId"] ?: "a"),
                "folder" to (params["folder"] ?: "INBOX"), "subject" to "Subject $id",
                "from_name" to "Sender", "from_email" to "sender@example.org",
                "to_addresses" to JSONArray().put(json("name" to "Me", "email" to "me@example.org")),
                "date" to "2026-01-02T03:04:05Z", "snippet" to "snippet $id",
                "is_read" to false, "thread_id" to ""
            ))
        }
        return json("messages" to messages, "total" to total).also {
            if (roleFolders != null) it.put("roleFolders", roleFolders)
        }
    }

    @Test fun mailboxUses200PageSizeAndCategoryDefaults() = runBlocking {
        val prefs = json("pageSize" to "200", "scrollMode" to "infinite", "categorizationEnabled" to true)
        val api = FakeApi(listOf(account("a")), prefs) { _, params -> listResponse(params, total = 250) }
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        assertEquals(200, mail.pageSize)
        val firstList = api.calls.first { it.second.startsWith("/mail/messages?") }
        assertTrue(firstList.second.contains("limit=200"))
        assertEquals(200, mail.messages.size)
        assertEquals("primary", mail.query.category)
        mail.navigate(MailQuery(account = "a", folder = "Sent"))
        yield()
        assertEquals("", mail.query.category)
        mail.navigate(MailQuery(account = "a", folder = "INBOX"))
        yield()
        assertEquals("primary", mail.query.category)
        scope.cancel()
    }

    @Test fun closeSearchRestoresPageFiltersUnreadAndCategory() = runBlocking {
        val prefs = json(
            "pageSize" to "25", "scrollMode" to "paginated", "categorizationEnabled" to true,
            "showMessagePreviews" to false
        )
        val api = FakeApi(listOf(account("a")), prefs) { _, params -> listResponse(params, total = 200) }
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        mail.navigate(MailQuery(account = "a", folder = "INBOX", unread = true))
        yield()
        mail.turnPage(true)
        yield()
        assertEquals(25, mail.pageStart)
        val beforeSearch = api.calls.size
        mail.search("report", all = false)
        yield()
        assertEquals("report", mail.query.search)
        assertTrue(mail.query.unread)
        assertTrue(mail.query.inFolder)
        assertEquals("primary", mail.query.category)
        assertEquals(0, mail.pageStart)
        val searchCall = api.calls.drop(beforeSearch).first { it.second.startsWith("/search?") }
        assertTrue(searchCall.second.contains("q=report%20is%3Aunread"))
        mail.closeSearch()
        yield()
        assertTrue(mail.query.search.isBlank())
        assertTrue(mail.query.unread)
        assertEquals("primary", mail.query.category)
        assertEquals(25, mail.pageStart)
        val lastList = api.calls.last { it.second.startsWith("/mail/messages?") }
        assertTrue(lastList.second.contains("offset=25"))
        assertTrue(lastList.second.contains("limit=26"))
        assertTrue(lastList.second.contains("unreadOnly=true"))
        scope.cancel()
    }

    @Test fun folderEntrySyncRoleViewFolderLoadingAndManualSyncScopes() = runBlocking {
        val prefs = json("pageSize" to "25", "scrollMode" to "infinite", "showMessagePreviews" to false)
        val folders = mapOf(
            "a" to listOf(json("path" to "INBOX", "name" to "Inbox"), json("path" to "Sent", "name" to "Sent", "special_use" to "\\Sent")),
            "b" to listOf(json("path" to "INBOX", "name" to "Inbox"), json("path" to "Sent", "name" to "Sent", "special_use" to "\\Sent"))
        )
        val api = FakeApi(listOf(account("a"), account("b")), prefs, folders) { _, params ->
            listResponse(params, total = 1)
        }
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        mail.navigate(MailQuery(account = "a", folder = "Sent"))
        yield()
        assertEquals(1, api.posts("/mail/sync-folder").size)
        assertEquals("a", api.posts("/mail/sync-folder").single().third!!.str("accountId"))
        assertEquals("Sent", api.posts("/mail/sync-folder").single().third!!.str("folder"))
        mail.navigate(MailQuery(account = "a", folder = "INBOX"))
        yield()
        mail.navigate(MailQuery(account = "a", folder = "Sent"))
        yield()
        assertEquals("folder sync is rate limited to 30s", 1, api.posts("/mail/sync-folder").size)

        mail.refresh(sync = true)
        yield()
        assertEquals(1, api.posts("/mail/sync").size)
        assertEquals("a", api.posts("/mail/sync").single().third!!.str("accountId"))
        val folderPosts = api.posts("/mail/sync-folder")
        assertEquals(2, folderPosts.size)
        assertEquals("Sent", folderPosts.last().third!!.str("folder"))

        val roleFolders = JSONArray()
            .put(json("accountId" to "a", "path" to "Sent"))
            .put(json("accountId" to "b", "path" to "Sent"))
        val roleApi = FakeApi(listOf(account("a"), account("b")), prefs, folders) { _, params ->
            listResponse(params, total = 1, roleFolders = if (params["folder"] == "role:sent") roleFolders else null)
        }
        val roleScope = newScope()
        val roleMail = Mailbox(roleApi, user(), roleScope)
        roleMail.load()
        yield()
        roleMail.navigate(MailQuery(folder = "role:sent"))
        yield()
        assertEquals(2, roleMail.roleViewFolders.size)
        assertTrue(roleApi.calls.any { it.first == "GET" && it.second == "/accounts/a/folders" })
        assertTrue(roleApi.calls.any { it.first == "GET" && it.second == "/accounts/b/folders" })
        val roleSyncs = roleApi.posts("/mail/sync-folder")
        assertEquals(2, roleSyncs.size)
        assertEquals(setOf("a" to "Sent", "b" to "Sent"), roleSyncs.map {
            it.third!!.str("accountId") to it.third!!.str("folder")
        }.toSet())
        assertTrue(roleApi.posts("/mail/sync").isEmpty())
        scope.cancel()
        roleScope.cancel()
    }

    @Test fun resolvedSubjectUpdatesListsCurrentAndReadingWindows() = runBlocking {
        val prefs = json("pageSize" to "25", "showMessagePreviews" to false, "conversationMode" to "off")
        val api = FakeApi(listOf(account("a")), prefs) { _, params -> listResponse(params, total = 1) }
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        val row = mail.messages.single()
        mail.open(row)
        yield()
        assertEquals("Subject m-0", mail.current?.str("subject"))
        assertNotNull(mail.body)
        mail.detach(row, mail.body!!)
        yield()
        assertTrue(mail.windows.size == 1)
        mail.applyResolvedSubject("m-0", "  Resolved\r\nsubject  ")
        assertEquals("Resolved subject", mail.windows.single().message.str("subject"))
        assertEquals("Resolved subject", mail.messages.single().str("subject"))
        mail.open(mail.messages.single())
        yield()
        assertEquals("Resolved subject", mail.current?.str("subject"))
        scope.cancel()
    }

    @Test fun prefQueueSerializesMergesAndRetriesAfterFailure() = runBlocking {
        val scope = newScope()
        val gate = CompletableDeferred<Unit>()
        val calls = mutableListOf<JSONObject>()
        val applied = mutableListOf<JSONObject>()
        var failNext = false
        val queue = PrefSaveQueue(
            scope,
            send = { changes ->
                calls.add(JSONObject(changes.toString()))
                if (calls.size == 1) gate.await()
                if (failNext) {
                    failNext = false
                    throw IllegalStateException("offline")
                }
                JSONObject(changes.toString())
            },
            applied = { changes, _ -> applied.add(JSONObject(changes.toString())) },
            busy = {},
            failed = {}
        )
        queue.enqueue(json("a" to 1))
        queue.enqueue(json("b" to 2))
        queue.enqueue(json("a" to 3))
        assertTrue(queue.isSaving)
        gate.complete(Unit)
        yield()
        assertEquals(2, calls.size)
        assertEquals(1, calls[0].optInt("a"))
        assertEquals(2, calls[1].optInt("b"))
        assertEquals(3, calls[1].optInt("a"))
        assertEquals(2, applied.size)

        failNext = true
        queue.enqueue(json("c" to 4))
        assertTrue(queue.hasPending)
        assertEquals(2, applied.size)
        queue.retry()
        assertFalse(queue.hasPending)
        assertEquals(3, applied.size)
        assertEquals(4, applied.last().optInt("c"))
        scope.cancel()
    }

    @Test fun folderSyncPolicyAndRoleFolderParsingMatchWebRules() {
        val now = 1_000_000L
        assertFalse(shouldSyncFolderOnEntry(null, "Sent", null, now))
        assertFalse(shouldSyncFolderOnEntry("a", "INBOX", null, now))
        assertFalse(shouldSyncFolderOnEntry("a", "INBOX", null, now, force = true))
        assertTrue(shouldSyncFolderOnEntry("a", "Sent", null, now))
        assertFalse(shouldSyncFolderOnEntry("a", "Sent", now, now))
        assertFalse(shouldSyncFolderOnEntry("a", "Sent", now - 29_999L, now))
        assertTrue(shouldSyncFolderOnEntry("a", "Sent", now - 30_000L, now))
        assertTrue(shouldSyncFolderOnEntry("a", "Sent", now, now, force = true))
        val parsed = roleViewFoldersFrom(json("roleFolders" to JSONArray()
            .put(json("accountId" to "a", "path" to "Sent"))
            .put(json("accountId" to "", "path" to "Bad"))))
        assertEquals(1, parsed.size)
        assertEquals("a", parsed.single().str("accountId"))
        val cached = mergeCachedReaderBody(emptyMap(), "a", json("text" to "one"), 2)
        val two = mergeCachedReaderBody(cached, "b", json("text" to "two"), 2)
        val three = mergeCachedReaderBody(two, "c", json("text" to "three"), 2)
        assertEquals(setOf("b", "c"), three.keys)
    }
    @Test fun prefsSaveKeepsCurrentPageAndDoesNotSeedAiActions() = runBlocking {
        val prefs = json("pageSize" to "25", "showMessagePreviews" to false, "scrollMode" to "infinite")
        val api = FakeApi(listOf(account("a")), prefs) { _, params -> listResponse(params, total = 2) }
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        yield()
        assertTrue(
            "loading preferences must not seed AI actions before AI is enabled",
            api.calls.none { it.first == "PATCH" && it.third?.has("aiActions") == true }
        )
        mail.page = Page.SETTINGS
        val patchesBefore = api.calls.count { it.first == "PATCH" && it.second == "/auth/preferences" }
        mail.savePrefs(json("categorizationEnabled" to true))
        yield()
        yield()
        assertEquals(Page.SETTINGS, mail.page)
        assertEquals("primary", mail.query.category)
        assertEquals(
            patchesBefore + 1,
            api.calls.count { it.first == "PATCH" && it.second == "/auth/preferences" }
        )
        scope.cancel()
    }

    @Test fun prefsFailureRetainsQueueWithoutSnackbar() = runBlocking {
        val prefs = json("pageSize" to "25", "showMessagePreviews" to false, "scrollMode" to "infinite")
        val api = FakeApi(listOf(account("a")), prefs) { _, params -> listResponse(params, total = 0) }
        api.failPrefs = true
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        mail.savePrefs(json("showMessagePreviews" to true))
        yield()
        yield()
        assertTrue(mail.hasPendingPrefs)
        assertNull(mail.snackbar.currentSnackbarData)
        api.failPrefs = false
        mail.retryPrefs()
        yield()
        yield()
        assertFalse(mail.hasPendingPrefs)
        scope.cancel()
    }

    @Test fun restoreSelectedMessageUsesResolveRouteShapeAndStaleGuard() = runBlocking {
        val prefs = json("pageSize" to "25", "showMessagePreviews" to false, "conversationMode" to "off")
        val api = FakeApi(listOf(account("a")), prefs) { _, params -> listResponse(params, total = 0) }
        val scope = newScope()
        val mail = Mailbox(api, user(), scope)
        mail.load()
        yield()
        mail.restoreSelectedMessage("m-0")
        yield()
        yield()
        assertNotNull(mail.current)
        assertEquals("m-0", mail.current?.id)
        assertEquals("<thread@example.org>", mail.current?.str("thread_id"))
        assertEquals("Restored", mail.current?.str("subject"))
        assertTrue(api.calls.any { it.first == "GET" && it.second.startsWith("/mail/resolve-message?ref=m-0") })
        assertTrue(api.calls.none { it.first == "GET" && it.second == "/mail/messages/m-0" })
        scope.cancel()

        val gate = CompletableDeferred<Unit>()
        val staleApi = FakeApi(listOf(account("a")), prefs, resolveGate = gate) { _, params ->
            listResponse(params, total = 0)
        }
        val staleScope = newScope()
        val staleMail = Mailbox(staleApi, user(), staleScope)
        staleMail.load()
        yield()
        var allowed = true
        staleMail.restoreSelectedMessage("m-0") { allowed }
        allowed = false
        gate.complete(Unit)
        yield()
        yield()
        assertNull(staleMail.current)
        assertTrue(staleApi.calls.none { it.second == "/mail/messages/m-0/body" })
        staleScope.cancel()
    }


    @Test fun explicitUnreadCancelsThePendingAutomaticRead() = runBlocking {
        val api = FakeApi(listOf(account("a")), json("markReadBehavior" to "delay", "markReadDelay" to 1)) {
            _, params -> listResponse(params, 1)
        }
        val mail = Mailbox(api, user(), this)
        try {
            mail.load()
            kotlinx.coroutines.withTimeout(3000) { while (mail.messages.isEmpty()) yield() }
            mail.open(mail.messages.first())
            kotlinx.coroutines.withTimeout(3000) { while (mail.body == null) yield() }
            mail.flag(listOf(checkNotNull(mail.current)), "read", false)
            kotlinx.coroutines.delay(1250)
            assertEquals(listOf(false), api.posts("/mail/messages/bulk-read").map { it.third?.getBoolean("read") })
            assertFalse(checkNotNull(mail.current).read)
        } finally { mail.close() }
    }
}
