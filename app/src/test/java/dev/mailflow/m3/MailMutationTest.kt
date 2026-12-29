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

class MailMutationTest {
    private val accountA = json("id" to "a", "email_address" to "me@a.invalid", "enabled" to true,
        "folder_mappings" to json("sent" to "Sent", "spam" to "Junk Mail", "drafts" to "Drafts"))
    private val accountB = json("id" to "b", "email_address" to "me@b.invalid", "enabled" to true)

    private fun folder(path: String, name: String = path, special: String = "", delimiter: String = "/") =
        json("path" to path, "name" to name, "delimiter" to delimiter, "special_use" to special)

    private fun row(id: String, folder: String = "INBOX", account: String = "a", extra: JSONObject.() -> Unit = {}) =
        json("id" to id, "account_id" to account, "folder" to folder, "from_email" to "friend@example.invalid",
            "thread_id" to "<t@example.invalid>", "message_count" to 2).apply(extra)

    private class FakeApi(private val handler: suspend (String, String, JSONObject?) -> Any) : MailApi {
        override val demo = false
        val calls = mutableListOf<Triple<String, String, JSONObject?>>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add(Triple(method, path, body))
            return handler(method, path, body ?: JSONObject())
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun spamFoldersUseMappingSpecialUseAndNames() {
        assertEquals(setOf("Junk Mail"), spamFolderPaths(accountA, null))
        assertNull(spamFolderPaths(accountB, null))
        val special = listOf(folder("Safety", "Whatever", "\\Junk"))
        assertEquals(setOf("Safety"), spamFolderPaths(accountB, special))
        val names = listOf(folder("INBOX"), folder("Posteingang"), folder("Spamverdacht"), folder("Newsletter"))
        assertEquals(setOf("Spamverdacht"), spamFolderPaths(accountB, names))
        val demo = listOf(folder("INBOX", "받은편지함"), folder("Spam", "스팸함"))
        assertEquals(setOf("Spam"), spamFolderPaths(accountB, demo))
        assertEquals(emptySet<String>(), spamFolderPaths(accountB, listOf(folder("INBOX"))))
    }

    @Test fun selectionSpamDetectsMixedMissingPendingAndHam() {
        val spamRow = row("s", "Junk Mail")
        val inboxRow = row("i")
        val otherSpam = row("o", "Spam", "b")
        val otherInbox = row("p", "INBOX", "b")
        val aSpam = mapOf("a" to setOf("Junk Mail"), "b" to setOf("Spam"))
        val aNone = mapOf("a" to emptySet<String>(), "b" to setOf("Spam"))
        val mixed = selectionSpamAction(listOf(spamRow, inboxRow)) { aSpam[it] }
        assertEquals(SelectionSpam("spam", false, false), mixed)
        assertEquals(SelectionSpam("ham", true, false), selectionSpamAction(listOf(spamRow, otherSpam)) { aSpam[it] })
        assertEquals(SelectionSpam("spam", false, true), selectionSpamAction(listOf(inboxRow)) { null })
        assertEquals(SelectionSpam("spam", false, false), selectionSpamAction(listOf(inboxRow)) { aNone[it] })
        assertEquals(SelectionSpam("spam", true, false), selectionSpamAction(listOf(inboxRow, otherInbox)) { aSpam[it] })
    }

    @Test fun copyFoldersExcludeSystemMappedAndSourceFolders() {
        val user = folder("Projects", "Projects")
        val mapped = folder("Junk Mail", "Junk")
        val special = folder("All", "All Mail", "\\All")
        val named = folder("Spam", "Spam")
        val hidden = folder("Hidden", "Hidden").apply { put("no_select", true) }
        assertTrue(canCopyFolder(user, accountA, "INBOX"))
        assertFalse(canCopyFolder(user, accountA, "Projects"))
        assertFalse(canCopyFolder(mapped, accountA, "INBOX"))
        assertFalse(canCopyFolder(special, accountA, "INBOX"))
        assertFalse(canCopyFolder(named, accountA, "INBOX"))
        assertFalse(canCopyFolder(hidden, accountA, "INBOX"))
        assertFalse(canCopyFolder(user, JSONObject(accountA.toString()).apply { put("enabled", false) }, "INBOX"))
    }

    @Test fun moveOptionsShowsParentPathAndFolderKind() {
        val folders = listOf(
            folder("INBOX", "Inbox"), folder("Personal/Insurance", "Insurance"),
            folder("Work/Insurance", "Insurance"), folder("Sent", "Sent", "\\Sent"),
            folder("Junk Mail", "Junk", "\\Junk"), folder("Trash", "Bin", "\\Trash")
        )
        val options = moveOptions(folders, JSONObject(), "a", setOf("INBOX"), "", accountA)
        val insurance = options.filter { it.label == "Insurance" }
        assertEquals(listOf("Personal", "Work"), insurance.map { it.parent })
        assertEquals("sent", options.first { it.path == "Sent" }.kind)
        assertEquals("spam", options.first { it.path == "Junk Mail" }.kind)
        assertEquals("trash", options.first { it.path == "Trash" }.kind)
        assertEquals("folder", options.first { it.path == "Personal/Insurance" }.kind)

        val copy = moveOptions(folders, JSONObject(), "a", setOf("INBOX"), "", accountA) {
            canCopyFolder(it, accountA, "INBOX")
        }
        assertTrue(copy.none { it.path in setOf("Sent", "Junk Mail", "Trash", "INBOX") })
        assertTrue(copy.any { it.path == "Personal/Insurance" })
    }

    @Test fun keepDraftsApartNeverFallsBackWhenAnchorIsMissing() {
        val rows = listOf(row("d", "Drafts").put("is_draft", true), row("t", "Trash"),
            row("n"), row("b", account = "b"))
        assertTrue(keepDraftsApart(rows, "missing", listOf(accountA, accountB), emptyMap()).isEmpty())
        val oneAccount = listOf(row("d", "Drafts").put("is_draft", true), row("t", "Trash"), row("n"))
        assertEquals(listOf("n"), keepDraftsApart(oneAccount, "n", listOf(accountA), emptyMap()).map { it.id })
        assertEquals(listOf("d"), keepDraftsApart(oneAccount, "d", listOf(accountA), emptyMap()).map { it.id })
        assertEquals(listOf("t", "n"), keepDraftsApart(oneAccount, "t", listOf(accountA), emptyMap()).map { it.id })
    }

    @Test fun identicalThreadsOnTwoAccountsAndDraftsTrashAreScopedBeforeDestructiveOps() = runBlocking {
        val anchor = row("a1", "INBOX", "a", extra = { put("message_id", "<m1@x>") })
        val threadRows = listOf(
            row("a1", "INBOX", "a", extra = { put("message_id", "<m1@x>") }),
            row("a2", "INBOX", "a", extra = { put("message_id", "<m2@x>") }),
            row("ad", "Drafts", "a", extra = { put("is_draft", true); put("message_id", "<md@x>") }),
            row("at", "Trash", "a", extra = { put("in_trash", true); put("message_id", "<mt@x>") }),
            row("b1", "INBOX", "b", extra = { put("message_id", "<m1@x>") }),
            row("bd", "Drafts", "b", extra = { put("is_draft", true); put("message_id", "<mbd@x>") })
        )
        val api = FakeApi { method, path, _ ->
            assertEquals("GET", method)
            assertTrue(path.startsWith("/mail/thread?id=${encode("<t@example.invalid>")}"))
            json("messages" to JSONArray(threadRows))
        }
        val accounts = listOf(accountA, accountB)
        val folders = mapOf("a" to listOf(folder("INBOX"), folder("Drafts"), folder("Trash")),
            "b" to listOf(folder("INBOX"), folder("Drafts")))
        val scope = ArchiveScope(account = "a", folder = "INBOX")
        val flags = mapOf("a1" to true)

        val deleted = collectThreadTargets(api, listOf(anchor), flags, unified = false,
            accounts = accounts, folders = folders, mode = "delete", scope = scope)
        assertEquals(listOf("a1", "a2"), deleted.map { it.id })

        val moved = collectThreadTargets(api, listOf(anchor), flags, unified = true,
            accounts = accounts, folders = folders, mode = "move", scope = scope, targetFolder = "Archive")
        assertEquals(listOf("a1", "a2"), moved.map { it.id })

        val archived = collectThreadTargets(api, listOf(anchor), flags, unified = true,
            accounts = accounts, folders = folders, mode = "archive", scope = ArchiveScope("", "INBOX"))
        assertEquals(listOf("a1", "a2", "b1"), archived.map { it.id })

        val unifiedDelete = collectThreadTargets(api, listOf(anchor), flags, unified = true,
            accounts = accounts, folders = folders, mode = "delete", scope = scope)
        assertEquals(listOf("a1", "a2", "b1"), unifiedDelete.map { it.id })
        assertTrue(api.calls.all { it.second.contains("unified=true") || it.second.contains("unified=false") })
    }

    @Test fun missingAnchorInThreadNeverTouchesOtherMembers() = runBlocking {
        val anchor = row("gone", "INBOX", "a")
        val api = FakeApi { _, _, _ ->
            json("messages" to JSONArray(listOf(row("other", "INBOX", "a"), row("b", "INBOX", "b"))))
        }
        val flags = mapOf("gone" to true)
        val result = collectThreadTargets(api, listOf(anchor), flags, unified = false,
            accounts = listOf(accountA, accountB), folders = emptyMap(), mode = "delete",
            scope = ArchiveScope("a", "INBOX"))
        assertEquals(listOf("gone"), result.map { it.id })
        val moved = collectThreadTargets(api, listOf(anchor), flags, unified = false,
            accounts = listOf(accountA, accountB), folders = emptyMap(), mode = "move",
            scope = ArchiveScope("a", "INBOX"), targetFolder = "Archive")
        assertEquals(listOf("gone"), moved.map { it.id })
    }

    @Test fun copyTargetsUseSameAccountDedupeAndExcludeTargetFolder() = runBlocking {
        val anchor = row("a1", "INBOX", "a", extra = { put("message_count", 2); put("message_id", "<m1@x>") })
        val threadRows = listOf(
            row("a1", "INBOX", "a", extra = { put("message_id", "<m1@x>") }),
            row("a2", "Personal", "a", extra = { put("message_id", "<m1@x>") }),
            row("a3", "INBOX", "a", extra = { put("message_id", "<m3@x>") }),
            row("a4", "Projects", "a", extra = { put("message_id", "<m4@x>") }),
            row("b1", "INBOX", "b", extra = { put("message_id", "<b1@x>") })
        )
        val api = FakeApi { method, path, _ ->
            assertEquals("GET", method)
            assertEquals("/mail/thread?id=${encode("<t@example.invalid>")}&unified=false", path)
            json("messages" to JSONArray(threadRows))
        }
        val plan = copyTargets(api, anchor, "Projects")
        assertEquals(listOf("a1", "a3"), plan.targets.map { it.id })
        assertFalse(plan.alreadyThere)
    }

    @Test fun copyTargetsRejectsAlreadyInTargetFolder() = runBlocking {
        val anchor = row("a1", "INBOX", "a", extra = { put("message_count", 1) })
        val api = FakeApi { _, _, _ -> error("No thread fetch for single message") }
        val plan = copyTargets(api, anchor, "INBOX")
        assertTrue(plan.alreadyThere)
        assertTrue(plan.targets.isEmpty())
    }

    @Test fun removedRowsRestoreOnlyInSameViewAndOnlyIfOriginallyListed() {
        assertTrue(canRestoreRemovedRow(true, 0))
        assertFalse(canRestoreRemovedRow(false, 0))
        assertFalse(canRestoreRemovedRow(true, -1))
    }

    @Test fun afterRemovalFallsBackToOppositeRowAndSkipsRemovedTogether() {
        val rows = listOf(row("a"), row("b"), row("c"))
        assertEquals("b", nextRowAfterRemoval(rows, "a", setOf("a"), "next")?.id)
        assertEquals("c", nextRowAfterRemoval(rows, "b", setOf("b"), "next")?.id)
        assertEquals("a", nextRowAfterRemoval(rows, "b", setOf("b"), "previous")?.id)
        assertEquals("b", nextRowAfterRemoval(rows, "a", setOf("a"), "previous")?.id)
        assertEquals("b", nextRowAfterRemoval(rows, "c", setOf("c"), "previous")?.id)
        assertEquals("b", nextRowAfterRemoval(rows, "c", setOf("c"), "next")?.id)
        assertNull(nextRowAfterRemoval(rows, "b", setOf("b"), "list"))
        assertNull(nextRowAfterRemoval(rows, "b", setOf("b", "a", "c"), "next"))
        assertNull(nextRowAfterRemoval(rows, "missing", setOf("missing"), "next"))
    }

    @Test fun archiveTargetsHonorFolderScopeAndAccount() {
        val anchor = row("a1", "INBOX", "a")
        val members = listOf(
            row("a1", "INBOX", "a"), row("a2", "Work", "a"),
            row("a3", "Sent", "a"), row("b1", "INBOX", "b")
        )
        val inboxScope = ArchiveScope("a", "INBOX")
        assertEquals(listOf("a1"), archiveTargetRows(anchor, members, inboxScope, true,
            listOf(accountA, accountB), emptyMap()).map { it.id })
        val unifiedScope = ArchiveScope("", "INBOX")
        assertEquals(listOf("a1", "b1"), archiveTargetRows(anchor, members, unifiedScope, true,
            listOf(accountA, accountB), emptyMap()).map { it.id })
        val workScope = ArchiveScope("", "role:sent")
        assertEquals(listOf("a3"), archiveTargetRows(anchor, members, workScope, true,
            listOf(accountA, accountB), emptyMap()).map { it.id })
    }

    @Test fun unsubscribeTargetsAreRevalidatedAndOutcomesParsed() {
        assertEquals(UnsubscribeTarget.Browser("https://example.org/unsub?a=1"),
            safeUnsubscribeTarget("https://example.org/unsub?a=1"))
        assertEquals(UnsubscribeTarget.Mail("mailto:list@example.org?subject=unsub"),
            safeUnsubscribeTarget("mailto:list@example.org?subject=unsub"))
        assertNull(safeUnsubscribeTarget("http://example.org/unsub"))
        assertNull(safeUnsubscribeTarget("https://user@example.org/unsub"))
        assertNull(safeUnsubscribeTarget("https://"))
        assertNull(safeUnsubscribeTarget(""))
        assertNull(safeUnsubscribeTarget("javascript:alert(1)"))
        assertEquals("done", unsubscribeOutcome(json("type" to "one-click")).kind)
        assertEquals("open", unsubscribeOutcome(json("type" to "url", "url" to "https://e.org/u")).kind)
        assertEquals("open", unsubscribeOutcome(json("type" to "mailto", "mailto" to "mailto:a@b.org")).kind)
        assertEquals("error", unsubscribeOutcome(json("type" to "url")).kind)
        assertEquals("error", unsubscribeOutcome(JSONObject()).kind)
    }

    @Test fun unsubscribeNoticeHidesAlreadyUnsubscribedAndLocalDone() {
        val row = row("m", extra = { put("list_unsubscribe", "<https://e.org/u>") })
        assertTrue(canShowUnsubscribeNotice(row, emptySet()))
        assertFalse(canShowUnsubscribeNotice(row.apply { put("unsubscribed_at", "2026-01-01T00:00:00Z") }, emptySet()))
        assertFalse(canShowUnsubscribeNotice(row, setOf("m")))
        assertFalse(canShowUnsubscribeNotice(row("x"), emptySet()))
    }

    @Test fun autoReplyDraftEligibilityAndLookup() = runBlocking {
        val row = row("m")
        val query = MailQuery(folder = "INBOX")
        assertTrue(autoOpenReplyDraftAllowed(json("autoOpenReplyDrafts" to true), query, row))
        assertFalse(autoOpenReplyDraftAllowed(json("autoOpenReplyDrafts" to false), query, row))
        assertFalse(autoOpenReplyDraftAllowed(json("autoOpenReplyDrafts" to true), query.copy(folder = "Sent"), row))
        assertFalse(autoOpenReplyDraftAllowed(json("autoOpenReplyDrafts" to true), query.copy(search = "x"), row))
        assertFalse(autoOpenReplyDraftAllowed(json("autoOpenReplyDrafts" to true), query.copy(account = "b"), row))
        val noDraft = FakeApi { method, path, _ ->
            assertEquals("POST", method)
            assertTrue(path == "/mail/reply-drafts/indicators")
            json("indicators" to json("m" to json("exists" to false)))
        }
        assertNull(lookupAutoReplyDraft(noDraft, row, threaded = true, accountId = ""))
        val draftApi = FakeApi { method, path, body ->
            when {
                method == "POST" && path == "/mail/reply-drafts/indicators" -> {
                    assertEquals("m", body?.getJSONArray("ids")?.getString(0))
                    assertEquals(true, body?.getBoolean("threaded"))
                    json("indicators" to json("m" to json("exists" to true, "accountId" to "a")))
                }
                method == "GET" && path.startsWith("/mail/messages/m/reply-draft?") -> {
                    assertTrue(path.contains("open=true"))
                    assertTrue(path.contains("threaded=true"))
                    assertFalse(path.contains("accountId="))
                    json("draft" to json("account_id" to "a", "attachments_complete" to true,
                        "subject" to "Re: hello", "to" to JSONArray()),
                        "body" to json("text" to "quoted"))
                }
                else -> error("Unexpected $method $path")
            }
        }
        val seed = lookupAutoReplyDraft(draftApi, row, threaded = true, accountId = "")
        assertNotNull(seed)
        assertEquals("draft", seed?.mode)
        assertEquals("a", seed?.accountId)
    }

    @Test fun snoozeTargetRejectsPastAndInvalidTimes() {
        val future = Instant.now().plusSeconds(120).toString()
        assertNotNull(snoozeTarget(future))
        try {
            snoozeTarget(Instant.now().minusSeconds(120).toString())
            throw AssertionError("expected past snooze to fail")
        } catch (_: IllegalStateException) { }
        try {
            snoozeTarget("not-a-time")
            throw AssertionError("expected invalid snooze to fail")
        } catch (_: IllegalStateException) { }
    }
}
