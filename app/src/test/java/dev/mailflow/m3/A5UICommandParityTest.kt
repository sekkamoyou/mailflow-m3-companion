package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class A5UICommandParityTest {
    private fun account(id: String, name: String, enabled: Boolean = true) =
        json("id" to id, "name" to name, "email_address" to "$id@example.org", "enabled" to enabled)

    @Test fun mailboxShortcutOrderFollowsWebSidebarRows() {
        val accounts = listOf(account("a", "A"), account("b", "B"))
        val folders = mapOf(
            "a" to listOf(
                json("path" to "INBOX", "delimiter" to "/"),
                json("path" to "Archive", "delimiter" to "/"),
                json("path" to "Projects", "delimiter" to "/"),
                json("path" to "Projects/Sub", "delimiter" to "/"),
                json("path" to "Hidden", "delimiter" to "/"),
                json("path" to "NoSelect", "delimiter" to "/", "no_select" to true)
            ),
            "b" to listOf(json("path" to "INBOX", "delimiter" to "/"))
        )
        val prefs = json(
            "expandedAccounts" to json("a" to true, "b" to false),
            "hiddenFolders" to json("a" to JSONArray().put("Hidden")),
            "favoriteFolders" to JSONArray().put(json("accountId" to "b", "path" to "INBOX"))
        )
        val targets = mailboxShortcutTargets(
            accounts, folders, prefs, queryAccount = "", queryFolder = "INBOX",
            snoozedCount = 0, scheduled = null
        )
        assertEquals(
            listOf(
                MailQuery(),
                MailQuery("b", "INBOX"),
                MailQuery("a"),
                MailQuery("a", "Archive"),
                MailQuery("a", "INBOX"),
                MailQuery("a", "Projects"),
                MailQuery("a", "Projects/Sub"),
                MailQuery("b")
            ),
            targets.map { it.query }
        )
        assertTrue(targets.all { it.page == null })
    }

    @Test fun mailboxShortcutVisibilityTracksCountsUnifiedViewAndFavorites() {
        val accounts = listOf(account("a", "A"), account("b", "B"))
        val folders = mapOf(
            "a" to listOf(json("path" to "INBOX", "delimiter" to "/")),
            "b" to listOf(json("path" to "INBOX", "delimiter" to "/"))
        )
        val prefs = json(
            "expandedAccounts" to json("a" to false, "b" to false),
            "favoriteFolders" to JSONArray().put(json("accountId" to "a", "path" to "INBOX"))
        )
        // Unified inbox row keeps the currently displayed unified role view when clicked.
        val role = mailboxShortcutTargets(
            accounts, folders, prefs, queryAccount = "", queryFolder = "role:sent",
            snoozedCount = 2, scheduled = ScheduledCounts(1, 0)
        ).map { it.page to it.query }
        assertEquals(
            listOf(
                null to MailQuery(folder = "role:sent"),
                null to MailQuery(folder = "Snoozed"),
                Page.SCHEDULED to null,
                null to MailQuery("a", "INBOX"),
                null to MailQuery("a"),
                null to MailQuery("b")
            ),
            role
        )
        // With a single account there is no unified row; zero counts hide Snoozed/Scheduled.
        val single = mailboxShortcutTargets(
            accounts.take(1), folders, json("favoriteFolders" to JSONArray()), queryAccount = "", queryFolder = "INBOX"
        )
        assertEquals(listOf(MailQuery("a"), MailQuery("a", "INBOX")), single.map { it.query })
        // While Snoozed/Scheduled views are open they stay visible even with zero counts.
        val openSnoozed = mailboxShortcutTargets(
            accounts, folders, prefs, queryAccount = "", queryFolder = "Snoozed", snoozedCount = 0
        )
        assertTrue(openSnoozed.any { it.query == MailQuery(folder = "Snoozed") })
        val openScheduled = mailboxShortcutTargets(
            accounts, folders, prefs, queryAccount = "", queryFolder = "INBOX", page = Page.SCHEDULED
        )
        assertTrue(openScheduled.any { it.page == Page.SCHEDULED })
        // Collapsed sidebar hides favorites and folder trees but keeps unified/account rows.
        val collapsed = mailboxShortcutTargets(
            accounts, folders, prefs.with("expandedAccounts", json("a" to true)),
            queryAccount = "", queryFolder = "INBOX", sidebarCollapsed = true
        ).map { it.query }
        assertEquals(listOf(MailQuery(), MailQuery("a"), MailQuery("b")), collapsed)
    }

    @Test fun folderShortcutTreeUsesSavedOrderCollapseAndImpliedParents() {
        val folders = listOf(
            json("path" to "INBOX", "delimiter" to "/"),
            json("path" to "Archive", "delimiter" to "/"),
            json("path" to "Projects", "delimiter" to "/"),
            json("path" to "Projects/Sub", "delimiter" to "/"),
            json("path" to "Team/Mail", "delimiter" to "/"),
            json("path" to "NoSelect", "delimiter" to "/", "no_select" to true)
        )
        val prefs = json(
            "folderOrder" to json("a" to JSONArray().put("Projects")),
            "hiddenFolders" to json("a" to JSONArray().put("Archive")),
            "collapsedFolders" to JSONArray().put("a:Projects")
        )
        assertEquals(
            listOf("Projects", "INBOX", "Team", "Team/Mail"),
            visibleFolderShortcutPaths(folders, prefs, "a")
        )
        val uncollapsed = visibleFolderShortcutPaths(folders, json("folderOrder" to json("a" to JSONArray().put("Projects")), "hiddenFolders" to json()), "a")
        assertEquals(listOf("Projects", "Projects/Sub", "Archive", "INBOX", "NoSelect", "Team", "Team/Mail").filter { it != "NoSelect" }, uncollapsed)
    }

    @Test fun paletteEntriesKeepWebActionOrderAndFolderSearch() {
        val accounts = listOf(account("a", "Work"), account("b", "Home"))
        val folders = mapOf(
            "a" to listOf(
                json("path" to "INBOX", "delimiter" to "/"),
                json("path" to "Projects/Client", "delimiter" to "/")
            ),
            "b" to listOf(json("path" to "Projects/Client", "delimiter" to "/"))
        )
        val entries = paletteEntries(accounts, folders, theme = "dark", query = "")
        assertEquals(
            listOf("compose", "inbox", "settings", "themes", "theme", "theme", "theme", "account", "account"),
            entries.map { it.kind }
        )
        assertEquals(listOf("system", "light", "dark"), entries.filter { it.kind == "theme" }.map { it.payload })
        assertEquals("dark", entries.single { it.active }.payload)
        assertEquals(tr("새 메일 작성"), entries.first().label)
        assertEquals(tr("설정 열기"), entries[2].label)
        assertTrue(entries.none { it.kind == "folder" })

        val folder = paletteEntries(accounts, folders, theme = "system", query = "proj/cli")
        assertTrue(folder.any { it.kind == "folder" && it.payload == "Projects/Client" && it.accountId == "a" })
        assertTrue(folder.any { it.kind == "folder" && it.accountId == "b" })
        assertEquals("Projects · Work", folder.first { it.kind == "folder" }.detail)
        // INBOX is never offered as a folder result; only an explicit query returns folders.
        assertTrue(paletteEntries(accounts, folders, "system", "INBOX").none { it.kind == "folder" })
        val many = (1..60).associate { "a" to (1..60).map { json("path" to "Folder$it", "delimiter" to "/") } }
        assertEquals(50, paletteEntries(accounts.take(1), many, "system", "folder").count { it.kind == "folder" })
        val themes = paletteEntries(accounts, folders, "system", "테마")
        assertEquals(listOf("themes", "theme", "theme", "theme"), themes.map { it.kind })
    }

    @Test fun ctrlKDefersToUserOverrideAndShortcutOverridesResetLikeWeb() {
        val overrides = json("compose" to "ctrl+k")
        assertEquals("compose", KeySequence().resolve("ctrl+k", 100, overrides))
        assertEquals("palette", KeySequence().resolve("ctrl+k", 100, null))
        assertEquals("palette", KeySequence().resolve("ctrl+k", 100, json("archive" to JSONObject.NULL)))
        assertNull(KeySequence().resolve("e", 100, json("archive" to "")))
        val cleared = updatedShortcutOverrides(json("archive" to "x"), "archive", JSONObject.NULL)
        assertTrue(cleared.has("archive"))
        assertEquals("", cleared.str("archive"))
        assertTrue(shortcutConflicts(cleared).none { it.loser == "archive" })
        val reset = updatedShortcutOverrides(cleared, "archive", null)
        assertFalse(reset.has("archive"))
        val conflicts = shortcutConflicts(json("compose" to "x"))
        assertEquals(ShortcutConflict("x", "compose", "selectMessage"), conflicts.single())
        // Ctrl+K can be assigned; the action then wins over the palette key.
        val bound = updatedShortcutOverrides(null, "archive", "ctrl+k")
        assertEquals("archive", KeySequence().resolve("ctrl+k", 200, bound))
        assertEquals("undoAction", KeySequence().resolve("ctrl+z", 300, null))
    }

    @Test fun windowShortcutPolicyAndReplyDefaultMatchWeb() {
        assertEquals(
            setOf(
                "reply", "replyAll", "forward", "replyAllFromSelection", "toggleStar",
                "printMessage", "markUnread", "openLabelPicker", "markSpam", "moveToFolder"
            ),
            WINDOW_SHORTCUT_ACTIONS
        )
        assertFalse("archive" in WINDOW_SHORTCUT_ACTIONS)
        assertFalse("delete" in WINDOW_SHORTCUT_ACTIONS)
        assertFalse("toggleRead" in WINDOW_SHORTCUT_ACTIONS)
        assertFalse("unsubscribe" in WINDOW_SHORTCUT_ACTIONS)
        assertFalse("loadRemoteImages" in WINDOW_SHORTCUT_ACTIONS)
        assertTrue(windowShortcutBlockedWhileLoading("reply", false))
        assertTrue(windowShortcutBlockedWhileLoading("forward", false))
        assertTrue(windowShortcutBlockedWhileLoading("printMessage", false))
        assertFalse(windowShortcutBlockedWhileLoading("reply", true))
        assertFalse(windowShortcutBlockedWhileLoading("toggleStar", false))
        assertEquals("reply", shortcutReplyMode(json()))
        assertEquals("replyAll", shortcutReplyMode(json("replyDefault" to "replyAll")))
    }

    @Test fun gtdHoverOnlyClaimsTodoWatchAndArchive() {
        assertEquals("gtdTodo", gtdHoverAction("gtdTodo"))
        assertEquals("gtdWatch", gtdHoverAction("gtdWatch"))
        assertEquals("gtdDone", gtdHoverAction("archive"))
        assertNull(gtdHoverAction("gtdDelegated"))
        assertNull(gtdHoverAction("gtdReference"))
        assertNull(gtdHoverAction("gtdSomeday"))
        assertNull(gtdHoverAction("gtdDone"))
        assertNull(gtdHoverAction("toggleStar"))
    }
}
