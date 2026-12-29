package dev.mailflow.m3

import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class A5GTModelTest {
    private class ScriptApi(
        private val handler: suspend (String, String, JSONObject?) -> Any
    ) : MailApi {
        override val demo = true
        val calls = mutableListOf<Triple<String, String, JSONObject?>>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add(Triple(method, path, body?.let { JSONObject(it.toString()) }))
            return handler(method, path, body)
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    private fun emptyListResponse() = json("messages" to JSONArray(), "total" to 0)

    private suspend fun withMail(api: MailApi, block: suspend (Mailbox) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val mail = Mailbox(api, json("id" to "u"), scope)
        try {
            block(mail)
        } finally {
            mail.close()
            scope.cancel()
        }
    }

    @Test fun rowMetadataIsLimitedToInboxAndSearchLikeWeb() {
        assertTrue(gtdRowMetadataVisible("INBOX", ""))
        assertTrue(gtdRowMetadataVisible("Sent", "invoice"))
        assertTrue(gtdRowMetadataVisible("Archive", "  from:boss "))
        assertFalse(gtdRowMetadataVisible("INBOX", "", activeGtdTab = true))
        assertFalse(gtdRowMetadataVisible("Sent", ""))
        assertFalse(gtdRowMetadataVisible("Archive", "   "))
    }

    @Test fun headerIndicatorShowsStateNameWhileRowKeepsAgingLabel() {
        val now = gtdParseInstant("2026-12-20T00:00:00Z")!!.toEpochMilli()
        val meta = GtdMetadata(
            states = listOf("watch", "todo"),
            dates = mapOf("watch" to "2026-12-01T00:00:00Z"),
            date = "2026-12-01T00:00:00Z"
        )
        val watch = gtdIndicators(meta, now).first { it.state == "watch" }
        assertEquals("⏱ 19d", watch.label)
        assertTrue(watch.stale)
        assertEquals("⏱ 19d", gtdIndicatorText(watch, ageLabels = true))
        assertEquals(gtdNames.getValue("watch"), gtdIndicatorText(watch, ageLabels = false))
        val todo = gtdIndicators(meta, now).first { it.state == "todo" }
        assertEquals(gtdNames.getValue("todo"), gtdIndicatorText(todo, ageLabels = false))
    }

    @Test fun explicitNullStateDateDoesNotBorrowOverallDate() {
        val now = gtdParseInstant("2026-12-20T00:00:00Z")!!.toEpochMilli()
        val meta = gtdMetadataFor(json("messages" to json("id1" to json(
            "states" to JSONArray(listOf("watch")),
            "dates" to json("watch" to JSONObject.NULL),
            "date" to "2026-12-01T00:00:00Z"
        ))), "id1")!!
        assertTrue("watch" in meta.nullDates)
        val indicator = gtdIndicators(meta, now).single()
        assertEquals(gtdNames.getValue("watch"), indicator.label)
        assertFalse(indicator.stale)

        val missing = gtdMetadataFor(json("messages" to json("id1" to json(
            "states" to JSONArray(listOf("watch")),
            "dates" to JSONObject(),
            "date" to "2026-12-01T00:00:00Z"
        ))), "id1")!!
        assertTrue(missing.nullDates.isEmpty())
        assertEquals("⏱ 19d", gtdIndicators(missing, now).single().label)
    }

    @Test fun folderSavePayloadLeavesServerResetsToServerResponseAndGuardsDuplicates() {
        val long = "x".repeat(256)
        val payload = gtdSaveFolderOverrides(mapOf(
            "todo" to long,
            "watch" to "Work/../Watch",
            "someday" to "   "
        ))
        assertEquals(long, payload.str("todo"))
        assertEquals("Work/../Watch", payload.str("watch"))
        assertFalse(payload.has("someday"))
        assertThrows(IllegalArgumentException::class.java) {
            gtdSaveFolderOverrides(mapOf("todo" to long, "watch" to "Todo"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            gtdSaveFolderOverrides(mapOf("todo" to "INBOX"))
        }
        val response = json(
            "gtd_folders" to json("reference" to "Ref"),
            "gtd_folders_rejected" to JSONArray(listOf("todo", "watch"))
        )
        val rejected = gtdRejectedFoldersFromResponse(response)
        assertEquals(listOf("todo", "watch"), rejected)
        assertEquals(
            tr("일부 폴더 이름이 잘못되어 기본값({1})으로 재설정되었습니다.",
                tr("할 일") + ", " + tr("지켜보기")),
            gtdRejectedFoldersMessage(rejected)
        )
        assertEquals(listOf("todo"), gtdRejectedFoldersFromResponse(json("gtd_folders_rejected" to JSONArray().put("todo"))))
        assertTrue(gtdRejectedFoldersFromResponse(json()).isEmpty())
    }

    @Test fun petHoverSequenceStaysInItsSpriteRow() {
        assertEquals(5, gtdPetHoverCount(cols = 8, start = 32, count = 5, frames = 72))
        assertEquals(4, gtdPetHoverCount(cols = 8, start = 12, count = 60, frames = 72))
        assertEquals(1, gtdPetHoverCount(cols = 8, start = 0, count = 0, frames = 72))
        assertEquals(2, gtdPetHoverCount(cols = 8, start = 70, count = 10, frames = 72))
        assertEquals(1, gtdPetHoverCount(cols = 8, start = 71, count = 10, frames = 72))
    }

    @Test fun movedGtdRowRecoversThroughThreadWithAccountScope() = runBlocking {
        val own = json("id" to "copy-own", "account_id" to "a", "message_id" to "<shared@x>",
            "date" to "2026-12-02T00:00:00Z")
        val older = json("id" to "copy-old", "account_id" to "a", "message_id" to "<shared@y>",
            "date" to "2026-12-01T00:00:00Z")
        val otherAccount = json("id" to "copy-other", "account_id" to "b", "message_id" to "<shared@x>",
            "date" to "2026-12-03T00:00:00Z")
        val api = ScriptApi { method, path, _ ->
            when {
                method == "GET" && path == "/mail/messages/stale" ->
                    throw ApiError(404, json("error" to "Message not found"))
                path.startsWith("/mail/thread") ->
                    json("messages" to JSONArray(listOf(older, otherAccount, own)))
                else -> error("unexpected $method $path")
            }
        }
        val row = json("id" to "stale", "account_id" to "a", "message_id" to "<shared@x>",
            "thread_key" to "<thread@x>")
        var misses = 0
        val found = gtdResolveMessage(api, row, onMiss = { misses++ })
        assertEquals("copy-own", found?.id)
        assertEquals(1, misses)
        assertTrue(api.calls.any { it.second.startsWith("/mail/thread?id=") })

        val missingOwn = row.with("account_id", "c")
        assertNull(gtdResolveMessage(api, missingOwn, singleAccountView = true))
    }

    @Test fun gtdShortcutBindingsCoverAllFiveStatesAndDone() {
        val bindings = commands
            .filter { it.group == tr("GTD") }
            .associate { it.name to it.binding }
        assertEquals("t", bindings["gtdTodo"])
        assertEquals("w", bindings["gtdWatch"])
        assertEquals("d", bindings["gtdDelegated"])
        assertEquals("v", bindings["gtdReference"])
        assertEquals("b", bindings["gtdSomeday"])
        assertEquals("shift+e", bindings["gtdDone"])
    }

    @Test fun sampleClassifiesEachOfTheFiveStates() {
        val sample = GtdSample()
        val row = json("id" to "one", "folder" to "INBOX", "is_read" to false)
        val account = json("id" to "studio")
        val prefs = json()
        sample.request("/plugins/gtd", "PATCH", json("activated" to true), listOf(row), account, prefs)
        sample.request("/accounts/studio", "PUT", json("gtd_enabled" to true), listOf(row), account, prefs)
        for ((index, state) in listOf("todo", "watch", "delegated", "someday", "reference").withIndex()) {
            val id = "row-$index"
            val target = row.with("id", id)
            sample.request("/gtd/classify", "POST", json("messageId" to id, "state" to state), listOf(target), account, prefs)
            val after = sample.request("/gtd/metadata", "POST",
                json("accountId" to "studio", "messageIds" to JSONArray().put(id)),
                listOf(target), account, prefs) as JSONObject
            assertEquals(listOf(state), gtdMetadataStates(after, id))
        }
    }

    @Test fun gtdResolveMessagePropagatesAuthAndLockErrors() = runBlocking {
        val api = ScriptApi { _, _, _ -> throw ApiError(401, json("error" to "Not authenticated")) }
        val row = json("id" to "id1", "account_id" to "a", "message_id" to "<m@x>")
        try {
            gtdResolveMessage(api, row)
            fail("expected 401")
        } catch (e: ApiError) {
            assertEquals(401, e.status)
        }
    }

    @Test fun bulkClassifyRunsSequentiallyDeduplicatesAndKeepsUndoTokens() = runBlocking {
        val api = ScriptApi { method, path, body ->
            when {
                path == "/gtd/classify" && method == "POST" -> when (body?.str("messageId")) {
                    "a" -> json("applied" to true, "undoToken" to json("messageId" to "a", "state" to "todo", "folder" to "Todo", "uid" to 1))
                    "b" -> json("applied" to false)
                    "c" -> throw ApiError(500, json("error" to "boom"))
                    "d" -> json("applied" to true, "switched" to true, "undoToken" to JSONObject.NULL)
                    else -> error("unexpected id")
                }
                method == "POST" && path.startsWith("/gtd/metadata") -> json("messages" to JSONObject())
                else -> emptyListResponse()
            }
        }
        val rows = listOf(
            json("id" to "a", "account_id" to "x"),
            json("id" to "a", "account_id" to "x"),
            json("id" to "b", "account_id" to "x"),
            json("id" to "c", "account_id" to "x"),
            json("id" to "d", "account_id" to "x"),
            json("id" to "", "account_id" to "x")
        )
        withMail(api) { mail ->
            val result = gtdClassifyMany(mail, rows, "todo")
            val ids = api.calls.filter { it.second == "/gtd/classify" }.map { it.third!!.str("messageId") }
            assertEquals(listOf("a", "b", "c", "d"), ids)
            assertEquals(4, result.total)
            assertEquals(3, result.tagged)
            assertTrue("switched items stay irreversible", result.irreversible)
            assertEquals(1, result.undoTokens.size)
            assertEquals("a", result.undoTokens.single().str("messageId"))
            yield()
        }
    }

    @Test fun bulkUndoRunsInReverseAndReportsFailures() = runBlocking {
        val order = mutableListOf<Int>()
        val api = ScriptApi { method, path, body ->
            when {
                path == "/gtd/classify/undo" && method == "POST" -> {
                    val uid = body?.optInt("uid") ?: 0
                    order.add(uid)
                    if (uid == 2) throw ApiError(409, json("error" to "changed", "changed" to true))
                    json("removed" to true)
                }
                method == "POST" && path.startsWith("/gtd/metadata") -> json("messages" to JSONObject())
                else -> emptyListResponse()
            }
        }
        val tokens = listOf(json("uid" to 1), json("uid" to 2), json("uid" to 3))
        withMail(api) { mail ->
            val ok = gtdUndoMany(mail, tokens)
            assertFalse(ok)
            assertEquals(listOf(3, 2, 1), order)
            yield()
        }
    }

    @Test fun inboxDonePostsAllStatesOptimisticallyAndReportsArchiveNotices() = runBlocking {
        var doneBody: JSONObject? = null
        val api = ScriptApi { method, path, body ->
            when {
                path == "/gtd/done" && method == "POST" -> {
                    doneBody = body?.let { JSONObject(it.toString()) }
                    json("archiveFailed" to true, "threadRemains" to true)
                }
                method == "GET" && path.startsWith("/mail/messages?") ->
                    json("messages" to JSONArray().put(json("id" to "r2", "account_id" to "a",
                        "folder" to "INBOX", "snippet" to "Still selected")), "total" to 1)
                else -> emptyListResponse()
            }
        }
        val row = json("id" to "r1", "account_id" to "a")
        withMail(api) { mail ->
            mail.selection = setOf("r1", "r2")
            val outcome = gtdCompleteInboxRow(mail, row)
            assertTrue(outcome.ok)
            assertEquals("r1", doneBody?.str("id"))
            assertFalse(doneBody!!.has("states"))
            assertEquals(2, outcome.notices.size)
            assertTrue(GtdInboxDone.contains("r1"))
            assertEquals(setOf("r2"), mail.selection)
            yield()
        }
        GtdInboxDone.clear("r1")
    }

    @Test fun inboxDoneFailureClearsPendingAndSurfacesOnlyCopyReason() = runBlocking {
        val api = ScriptApi { method, path, _ ->
            when {
                path == "/gtd/done" && method == "POST" ->
                    throw ApiError(409, json("error" to "only copy", "onlyCopy" to true))
                else -> emptyListResponse()
            }
        }
        val row = json("id" to "r2", "account_id" to "a")
        withMail(api) { mail ->
            val outcome = gtdCompleteInboxRow(mail, row)
            assertFalse(outcome.ok)
            assertEquals(gtdErrorText(ApiError(409, json("onlyCopy" to true))), outcome.error)
            assertFalse(GtdInboxDone.contains("r2"))
            yield()
        }
    }

    @Test fun gtdUnreadOnlyTouchesTheHeadCopy() = runBlocking {
        val api = ScriptApi { method, path, _ ->
            when {
                method == "GET" && path.startsWith("/mail/thread") -> error("mark unread must not fetch the thread")
                method == "POST" && path == "/mail/messages/bulk-read" -> json("ok" to true)
                else -> emptyListResponse()
            }
        }
        val row = json("id" to "head", "account_id" to "a", "message_id" to "<m@x>", "thread_key" to "<t@x>")
        withMail(api) { mail ->
            val count = gtdSetThreadRead(mail, row, false)
            assertEquals(1, count)
            val bulk = api.calls.first { it.second == "/mail/messages/bulk-read" }.third!!
            assertEquals("head", bulk.getJSONArray("ids").getString(0))
            assertEquals(1, bulk.getJSONArray("ids").length())
            assertFalse(bulk.getBoolean("read"))
            yield()
        }
    }

    @Test fun gtdOpenTrackerScopesStateAndAutoReadsThreadImmediately() = runBlocking {
        val row = json("id" to "copy1", "account_id" to "a", "message_id" to "<m@x>", "thread_key" to "<t@x>")
        val otherCopy = json("id" to "other", "account_id" to "a", "message_id" to "<m@x>")
        GtdOpenTracker.remember(row, listOf("watch", "delegated"))
        assertEquals(listOf("watch", "delegated"), GtdOpenTracker.scopeStatesFor(otherCopy))
        assertNull(GtdOpenTracker.scopeStatesFor(json("id" to "other", "account_id" to "b", "message_id" to "<m@x>")))
        assertTrue(GtdOpenTracker.selected(row, null))

        var bulk: JSONObject? = null
        val api = ScriptApi { method, path, body ->
            when {
                method == "GET" && path.startsWith("/mail/thread?id=") ->
                    json("messages" to JSONArray(listOf(
                        json("id" to "copy1", "message_id" to "<m@x>"),
                        json("id" to "copy2", "message_id" to "<m@x>")
                    )))
                method == "POST" && path == "/mail/messages/bulk-read" -> {
                    bulk = body?.let { JSONObject(it.toString()) }
                    json("ok" to true)
                }
                else -> emptyListResponse()
            }
        }
        withMail(api) { mail ->
            GtdOpenTracker.schedule(mail, row)
            assertEquals(listOf("copy1", "copy2"),
                bulk!!.getJSONArray("ids").let { a -> (0 until a.length()).map { a.getString(it) } })
            assertTrue(bulk!!.getBoolean("read"))
            yield()
        }
        GtdOpenTracker.cancelAutoRead()
    }
}
