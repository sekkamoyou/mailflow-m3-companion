package dev.mailflow.m3

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CommandParityStage2Test {
    @Test fun keySequenceHonorsWebTimeoutPrefixesAndConflictWinner() {
        val sequence = KeySequence()
        assertEquals("pending", sequence.resolve("g", 1000, null))
        assertEquals("goInbox", sequence.resolve("i", 2000, null))

        assertEquals("pending", sequence.resolve("g", 3000, null))
        assertEquals("loadRemoteImages", sequence.resolve("i", 4001, null))

        assertEquals("pending", sequence.resolve("g", 5000, null))
        assertNull(sequence.resolve("escape", 5100, null))
        assertEquals("loadRemoteImages", sequence.resolve("i", 5200, null))

        assertEquals("openLabelPicker", sequence.resolve("ctrl+l", 6000, null))
        assertEquals("palette", sequence.resolve("ctrl+k", 6100, null))
        assertEquals("archive", sequence.resolve("e", 6200, null))
        assertEquals("gtdDone", sequence.resolve("shift+e", 6300, null))

        val overrides = JSONObject().put("compose", "x")
        assertEquals("selectMessage", sequence.resolve("x", 7000, overrides))
        val conflicts = shortcutConflicts(overrides)
        assertEquals(1, conflicts.size)
        assertEquals("x", conflicts.single().key)
        assertEquals("compose", conflicts.single().loser)
        assertEquals("selectMessage", conflicts.single().winner)
    }

    @Test fun shortcutBindingAndValidationMatchRecordedKeys() {
        assertEquals("c", shortcutBinding(false, false, false, "c"))
        assertEquals("shift+e", shortcutBinding(false, true, false, "E"))
        assertEquals("ctrl+shift+u", shortcutBinding(true, true, false, "u"))
        assertEquals("alt+p", shortcutBinding(false, false, true, "p"))
        assertEquals("?", shortcutBinding(false, true, false, "?"))
        assertEquals("#", shortcutBinding(false, true, false, "#"))
        assertEquals("!", shortcutBinding(false, true, false, "!"))
        assertTrue(validShortcutBinding(""))
        assertTrue(validShortcutBinding("c"))
        assertTrue(validShortcutBinding("gi"))
        assertTrue(validShortcutBinding("ctrl+Enter"))
        assertTrue(validShortcutBinding("ctrl+shift+u"))
        assertTrue(validShortcutBinding("F12"))
        assertFalse(validShortcutBinding("hello"))
        assertFalse(validShortcutBinding("ctrl+"))
        assertFalse(validShortcutBinding("ctrl+alt+shift+ab"))
        assertEquals("ctrl+shift+enter", canonicalShortcutBinding("Shift+Ctrl+Enter"))
        assertNull(canonicalShortcutBinding("ctrl+"))
    }

    @Test fun messageNavigationWrapsAndUnselectedPrevStartsAtEnd() {
        assertEquals(0, adjacentMessageIndex(5, -1, 1))
        assertEquals(4, adjacentMessageIndex(5, -1, -1))
        assertEquals(0, adjacentMessageIndex(5, 4, 1))
        assertEquals(4, adjacentMessageIndex(5, 0, -1))
        assertEquals(2, adjacentMessageIndex(5, 1, 1))
        assertEquals(1, adjacentMessageIndex(5, 2, -1))
        assertNull(adjacentMessageIndex(0, 0, 1))
    }

    @Test fun rightSidebarWidthClampsLikeWebAndFitsAgainstReader() {
        assertEquals(296f, clampRightSidebarWidth(Float.NaN), 0f)
        assertEquals(296f, clampRightSidebarWidth(Float.POSITIVE_INFINITY), 0f)
        assertEquals(200f, clampRightSidebarWidth(20f), 0f)
        assertEquals(200f, clampRightSidebarWidth(0f), 0f)
        assertEquals(600f, clampRightSidebarWidth(900f), 0f)
        assertEquals(450f, clampRightSidebarWidth(450.4f), 0f)
        assertTrue(rightSidebarFits(1020f, 296f))
        // Web: available - rightSidebarWidth - 2 >= 320 (618 - 296 - 2 == 320 fits).
        assertTrue(rightSidebarFits(618f, 296f))
        assertFalse(rightSidebarFits(617f, 296f))
        assertFalse(rightSidebarFits(400f, 296f))
    }

    @Test fun paletteFoldersAndQueryMatchWeb() {
        val accounts = listOf(
            json("id" to "a", "name" to "Work"),
            json("id" to "b", "name" to "Home")
        )
        val folders = mapOf(
            "a" to listOf(
                json("path" to "Projects.Client", "delimiter" to "."),
                json("path" to "NoSelect", "no_select" to true),
                json("path" to "Sent", "special_use" to "\\Sent", "name" to "Sent")
            ),
            "b" to listOf(json("path" to "Projects.Client", "delimiter" to "/"))
        )
        val rows = paletteFolders(accounts, folders)
        assertEquals(listOf("Projects.Client", "Sent", "Projects.Client"), rows.map { it.path })
        val client = rows.first()
        assertEquals("Client", client.name)
        assertEquals("Projects", client.where)
        assertEquals("Work", client.account)
        assertTrue(matchesPaletteQuery(client.search, "proj/cli"))
        assertTrue(matchesPaletteQuery(client.search, "WORK client"))
        assertFalse(matchesPaletteQuery(client.search, "home"))
        assertFalse(matchesPaletteQuery(client.search, ""))
        val alone = paletteFolders(accounts.take(1), folders)
        assertEquals("", alone.first().account)
        assertFalse(alone.first().search.contains("work"))
        assertFalse(alone.first().search.contains("home"))
        val sent = rows[1]
        assertEquals(folderName("role:sent"), sent.name)
    }

    @Test fun labelPickerFiltersSystemFoldersAndAllowsCustomTargets() {
        val account = json("id" to "a", "enabled" to true,
            "folder_mappings" to json("sent" to "MySent", "drafts" to "Drafts"))
        val folders = listOf(
            json("path" to "INBOX", "name" to "Inbox", "special_use" to "\\Inbox"),
            json("path" to "Drafts", "name" to "Drafts", "special_use" to "\\Drafts"),
            json("path" to "MySent", "name" to "MySent"),
            json("path" to "Archive", "name" to "Archive", "special_use" to "\\Archive"),
            json("path" to "Spam", "name" to "Junk"),
            json("path" to "Labels/Keep", "name" to "Keep"),
            json("path" to "NoSelect", "name" to "NoSelect", "no_select" to true),
            json("path" to "Work", "name" to "Work"),
            json("path" to "Reference")
        )
        val options = labelPickerOptions(folders, account, "Labels/Keep")
        assertEquals(listOf("Work", "Reference"), options.map { it.path })
        assertEquals("Reference", options.last().label)
        assertEquals(emptyList<LabelChoice>(), labelPickerOptions(folders, account.with("enabled", false), "INBOX"))
        assertEquals(emptyList<LabelChoice>(), labelPickerOptions(folders, null, "INBOX"))
    }

    private class RecordingApi(private val reply: (String, String, JSONObject?) -> Any) : MailApi {
        override val demo = false
        val calls = mutableListOf<Triple<String, String, JSONObject?>>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add(Triple(method, path, body))
            return reply(method, path, body)
        }
        override suspend fun download(path: String, output: java.io.OutputStream) = error("unused")
    }

    @Test fun copyChoiceExpandsThreadWithoutDuplicatesOrOtherAccounts() = runBlocking {
        val message = json("id" to "m1", "account_id" to "a", "folder" to "INBOX",
            "thread_id" to "t1", "message_count" to 2, "message_id" to "mid1")
        val thread = listOf(
            message,
            json("id" to "m2", "account_id" to "a", "folder" to "Archive", "message_id" to "mid2"),
            json("id" to "m3", "account_id" to "a", "folder" to "Archive", "message_id" to "mid2"),
            json("id" to "m4", "account_id" to "b", "folder" to "INBOX", "message_id" to "mid4"),
            json("id" to "m5", "account_id" to "a", "folder" to "Labels", "message_id" to "mid5"),
            json("id" to "m6", "account_id" to "a", "folder" to "INBOX", "message_id" to "mid6")
        )
        val api = RecordingApi { method, path, _ ->
            if (method == "GET" && path.startsWith("/mail/thread?id=t1&folder=INBOX")) {
                json("messages" to JSONArray(thread))
            } else JSONObject().put("ok", true)
        }
        assertEquals(3, copyLabelChoice(api, message, "Labels"))
        assertEquals("GET", api.calls.first().first)
        assertTrue(api.calls.first().second.startsWith("/mail/thread?id=t1&folder=INBOX"))
        assertEquals(listOf("m1", "m2", "m6"), api.calls.drop(1).map { it.second.substringAfter("/mail/messages/").substringBefore("/copy") })
        assertTrue(api.calls.drop(1).all { it.second.endsWith("/copy") && it.third?.str("folder") == "Labels" })
    }

    @Test fun copyChoiceHandlesSingleMessagesAndAlreadyInFolder() = runBlocking {
        val single = json("id" to "m1", "account_id" to "a", "folder" to "INBOX",
            "thread_id" to "t1", "message_count" to 1)
        val api = RecordingApi { _, _, _ -> JSONObject().put("ok", true) }
        assertEquals(1, copyLabelChoice(api, single, "Labels"))
        assertEquals(1, api.calls.size)
        assertEquals("/mail/messages/m1/copy", api.calls.single().second)

        val same = json("id" to "m1", "account_id" to "a", "folder" to "Todo",
            "thread_id" to "t1", "message_count" to 2)
        val sameApi = RecordingApi { _, path, _ ->
            if (path.startsWith("/mail/thread")) json("messages" to JSONArray(listOf(same)))
            else JSONObject().put("ok", true)
        }
        try {
            copyLabelChoice(sameApi, same, "Todo")
            fail("expected already-in-folder error")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().isNotEmpty())
        }
        assertEquals(1, sameApi.calls.size)
        assertTrue(sameApi.calls.none { it.second.endsWith("/copy") })
    }

    @Test fun visibleMailboxShortcutOrderMatchesDrawerIncludingScheduled() {
        val accounts = listOf(
            json("id" to "a", "name" to "A", "enabled" to true),
            json("id" to "b", "name" to "B", "enabled" to false)
        )
        val folders = mapOf(
            "a" to listOf(
                json("path" to "INBOX", "delimiter" to "/"),
                json("path" to "Work/Sub", "delimiter" to "/")
            ),
            "b" to listOf(json("path" to "Hidden", "delimiter" to "/"))
        )
        val prefs = json(
            "expandedAccounts" to json("a" to true),
            "favoriteFolders" to JSONArray(listOf(json("accountId" to "a", "path" to "Favorites", "label" to "Fav")))
        )
        // Web Sidebar.jsx rows for this fixture: Favorites, account header, then the expanded
        // folder tree (INBOX plus implied Work/Work/Sub). A single enabled account has no
        // unified inbox row and zero snoozed/scheduled counts hide those rows.
        val targets = mailboxShortcutTargets(accounts, folders, prefs, "a")
        assertEquals(5, targets.size)
        assertEquals(MailQuery("a", "Favorites"), targets[0].query)
        assertEquals(MailQuery("a"), targets[1].query)
        assertEquals(MailQuery("a", "INBOX"), targets[2].query)
        assertEquals(MailQuery("a", "Work"), targets[3].query)
        assertEquals(MailQuery("a", "Work/Sub"), targets[4].query)
        val collapsed = mailboxShortcutTargets(accounts, folders, prefs.with("expandedAccounts", json("a" to false)), "a")
        assertEquals(2, collapsed.size)
        assertEquals(MailQuery("a", "Favorites"), collapsed[0].query)
        assertEquals(MailQuery("a"), collapsed[1].query)
        assertTrue(collapsed.none { it.query?.folder == "Work/Sub" })
        val withStates = mailboxShortcutTargets(
            accounts, folders, prefs, "a", snoozedCount = 1, scheduled = ScheduledCounts(2, 0)
        )
        assertEquals(7, withStates.size)
        assertEquals(MailQuery(folder = "Snoozed"), withStates[0].query)
        assertEquals(Page.SCHEDULED, withStates[1].page)
        assertEquals(MailQuery("a", "Favorites"), withStates[2].query)
        assertEquals(MailQuery("a"), withStates[3].query)
        assertEquals(MailQuery("a", "Work"), withStates[5].query)
        assertEquals(MailQuery("a", "Work/Sub"), withStates[6].query)
    }
}
