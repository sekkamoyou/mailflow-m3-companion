package dev.mailflow.m3

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream
import java.time.Instant

class ThreadActionsTest {
    private val accounts = listOf(
        json("id" to "a", "email_address" to "me@demo.invalid",
            "aliases" to JSONArray().put(json("email" to "alias@demo.invalid")),
            "folder_mappings" to json("sent" to "My mail", "spam" to "Unwanted", "drafts" to "Unsent")),
        json("id" to "b", "email_address" to "work@demo.invalid"),
        json("id" to "excluded", "include_in_unified_inbox" to false)
    )
    private val one = ThreadScope("<issue/42@demo.invalid>", "new", "a", "INBOX", false)
    private val all = one.copy(account = "", unified = true)
    private fun row(id: String, folder: String = "INBOX", account: String = "a", from: String = "friend@demo.invalid") =
        json("id" to id, "folder" to folder, "account_id" to account, "from_email" to from)
    private val rows = listOf(
        row("old"), row("sent", "My mail"), row("draft", "Unsent"), row("draft2").put("is_draft", true),
        row("spam", "Unwanted"), row("trash", "INBOX.Custom").put("in_trash", true), row("new"),
        row("second", account = "b"), row("hidden", account = "excluded")
    )

    @Test fun scopeUsesOnlyTheRequestedAccountsAndKeepsDraftsAndTrashApart() {
        assertEquals(listOf("old", "new"), one.targets(rows, "archive", accounts).map { it.id })
        assertEquals(listOf("old", "sent", "new"), one.targets(rows, "delete", accounts).map { it.id })
        assertEquals(listOf("old", "sent", "new", "second"), all.targets(rows, "move", accounts).map { it.id })
        assertEquals(listOf("draft", "draft2"), one.copy(anchor = "draft").targets(rows, "delete", accounts).map { it.id })
        assertEquals(listOf("trash"), one.copy(anchor = "trash").targets(rows, "delete", accounts).map { it.id })
        assertTrue(one.copy(anchor = "second").targets(rows, "move", accounts).isEmpty())
        assertTrue(one.copy(anchor = "missing").targets(rows, "delete", accounts).isEmpty())
        assertEquals("sent", one.copy(folder = "role:sent").targets(rows, "archive", accounts).single().id)
    }

    @Test fun specialUseFlagsAreHonoredWhenNamesAreCustom() {
        val folders = mapOf("a" to listOf(json("path" to "Safety", "special_use" to "\\Trash"),
            json("path" to "Pending", "special_use" to "\\Drafts")))
        val more = rows + listOf(row("trashed", "Safety"), row("unsent", "Pending"))
        assertEquals(listOf("old", "sent", "new"), one.targets(more, "delete", accounts, folders).map { it.id })
    }

    @Test fun spamLeavesTheUsersAccountsAliasesAndSentCopiesAlone() {
        val extra = rows + listOf(row("own", from = "ME@demo.invalid"), row("alias", from = "alias@demo.invalid"),
            row("other", from = "work@demo.invalid"), row("unknown", from = ""))
        assertEquals(listOf("old", "new"), one.targets(extra, "spam", accounts).map { it.id })
        assertEquals(listOf("old", "new"), one.targets(rows, "snooze", accounts).map { it.id })
        assertEquals("second", all.targets(rows, "snooze", accounts).single().id)
    }

    @Test fun snoozeSendsOnlyTheNewestInboxOwnersCompanionsAndRechecksChanges() = runBlocking {
        val until = Instant.now().plusSeconds(3600).toString()
        val sent = mutableListOf<Pair<String, JSONObject>>()
        val api = object : MailApi {
            override val demo = true
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                assertEquals("POST", method)
                sent.add(path to requireNotNull(body))
                return JSONObject()
            }
            override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
        }
        val more = rows + (1..502).map { row("m$it", account = "b") } + row("sent2", "My mail")
        val targets = all.targets(more, "snooze", accounts)
        assertEquals(501, targets.size)
        assertTrue(targets.all { it.str("account_id") == "b" })
        assertFalse(sameThreadTargets(targets, all.targets(more + row("late"), "snooze", accounts)))
        assertTrue(one.copy(anchor = "draft").targets(rows, "snooze", accounts).isEmpty())
        snoozeConversation(api, targets, until)
        val (path, body) = sent.single()
        assertEquals("/mail/messages/m502/snooze", path)
        assertEquals(until, body.getString("until"))
        val ids = body.getJSONArray("with")
        assertEquals(500, ids.length())
        assertEquals((2..501).map { "m$it" }, (0 until ids.length()).map { ids.getString(it) })
        snoozeConversation(api, all.targets(rows, "snooze", accounts), until)
        assertFalse(sent.last().second.has("with"))
    }

    @Test fun staleOrBroaderTargetsMustNeverCommitWithoutConfirmation() {
        val before = one.targets(rows, "move", accounts)
        assertTrue(sameThreadTargets(before, before.reversed()))
        assertFalse(sameThreadTargets(before, before.drop(1)))
        assertFalse(sameThreadTargets(before, before + row("late")))
        assertFalse(sameThreadTargets(before, before.dropLast(1) + row("new", "Trash")))
        assertFalse(sameThreadTargets(before, before.dropLast(1) + row("new", account = "b")))
        assertFalse(sameThreadTargets(emptyList(), emptyList()))
    }

    @Test fun threadLookupEncodesSlashesAndDeduplicatesIds() = runBlocking {
        val api = object : MailApi {
            override val demo = true
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                assertEquals("GET", method)
                assertEquals("/mail/thread?id=%3Cissue%2F42%40demo.invalid%3E&unified=true", path)
                return json("messages" to JSONArray().put(row("new")).put(row("new")))
            }
            override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
        }
        assertEquals("new", all.read(api).single().id)
    }

    @Test fun relatedMailEscapesOperatorsAndPreservesAccount() {
        val result = relatedMail("a", "subject", "Report \"is:starred\" \\ review")
        assertEquals("a", result.account)
        assertEquals("in:all subject:\"Report \\\"is:starred\\\" \\\\ review\"", result.search)
    }

    @Test fun movePickerKeepsAccountScopedFavoritesAndDeduplicatesRecentDestinations() {
        var prefs = json("favoriteFolders" to JSONArray().put(json("accountId" to "a", "path" to "F", "label" to "Project"))
            .put(json("accountId" to "b", "path" to "B", "label" to "Foreign")))
        for (i in 1..6) prefs = prefs.with("recentFolders", recentFolderPatch(prefs, "a", "Folder$i").getJSONArray("recentFolders"))
        prefs = prefs.with("recentFolders", recentFolderPatch(prefs, "a", "Folder4").getJSONArray("recentFolders"))
        val recent = prefs.getJSONArray("recentFolders").objects()
        assertEquals(5, recent.size)
        assertEquals("Folder4", recent.first().str("path"))
        val folders = listOf("INBOX", "F", "B", "Folder4", "Folder6").map { json("path" to it) } +
            json("path" to "Parent", "no_select" to true)
        val options = moveOptions(folders, prefs, "a", setOf("INBOX"), "")
        assertEquals(listOf("Folder4", "Folder6", "F", "B"), options.map { it.path })
        assertEquals("B", options.last().label)
        assertEquals("F", moveOptions(folders, prefs, "a", emptySet(), "proj").single().path)
    }
}
