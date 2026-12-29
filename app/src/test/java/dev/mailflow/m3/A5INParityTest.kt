package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class A5INParityTest {
    @Test fun folderDisplayNamesUseRolesAndServerNames() {
        val account = json("id" to "a", "folder_mappings" to json("trash" to "Bin"))
        assertEquals(folderName("trash"),
            inboxFolderDisplayName(json("path" to "Papierkorb", "name" to "Papierkorb", "special_use" to "\\Trash"), account, "Papierkorb"))
        assertEquals(folderName("role:sent"),
            inboxFolderDisplayName(json("path" to "Gesendet", "name" to "Gesendet", "special_use" to "\\Sent"), account, "Gesendet"))
        assertEquals(folderName("trash"),
            inboxFolderDisplayName(json("path" to "Bin", "name" to "Bin"), account, "Bin"))
        assertEquals("Projekte",
            inboxFolderDisplayName(json("path" to "INBOX/Projekte", "name" to "Projekte", "delimiter" to "/"), account, "INBOX/Projekte"))
        assertEquals("Leaf",
            inboxFolderDisplayName(json("path" to "Parent/Leaf", "name" to "", "delimiter" to "/"), account, "Parent/Leaf"))
        assertEquals(folderName("INBOX"), inboxFolderDisplayName(null, account, "INBOX"))
    }

    @Test fun plainSearchMatchesFoldersFromLoadedEnabledAccounts() {
        val accounts = listOf(
            json("id" to "a", "name" to "Work", "enabled" to true),
            json("id" to "b", "name" to "", "email_address" to "off@example.invalid", "enabled" to false)
        )
        val folders = mapOf(
            "a" to listOf(
                json("path" to "INBOX", "name" to "Inbox"),
                json("path" to "Projects", "name" to "Projects 2026"),
                json("path" to "Team/Finance", "name" to "Finance")
            ),
            "b" to listOf(json("path" to "Projects", "name" to "Projects"))
        )
        val byName = inboxFolderSearchResults("proj", accounts, folders)
        assertEquals(1, byName.size)
        assertEquals("a", byName.single().accountId)
        assertEquals("Work", byName.single().accountName)
        assertEquals("Projects", byName.single().folder.str("path"))

        val byPath = inboxFolderSearchResults("FIN", accounts, folders)
        assertEquals("Team/Finance", byPath.single().folder.str("path"))

        assertTrue(inboxFolderSearchResults("   ", accounts, folders).isEmpty())
        assertTrue(inboxFolderSearchResults("from:proj", accounts, folders).isEmpty())
        assertTrue(inboxFolderSearchResults("in:projects", accounts, folders).isEmpty())
        assertTrue(inboxFolderSearchResults("-has:attachment", accounts, folders).isEmpty())
    }

    @Test fun accountUnreadBadgeMarksStaleUnknownAndClamps() {
        val known = json("byAccount" to json("a" to 4),
            "snapshots" to json("a" to json("known" to true, "stale" to false)))
        assertEquals(InboxAccountUnread("4", 4, false), inboxAccountUnreadBadge(known, "a"))

        val stale = json("byAccount" to json("a" to 4),
            "snapshots" to json("a" to json("known" to true, "stale" to true)))
        assertEquals(InboxAccountUnread("~4", 4, true), inboxAccountUnreadBadge(stale, "a"))

        val unknown = json("byAccount" to json("a" to 4),
            "snapshots" to json("a" to json("known" to false)))
        assertNull(inboxAccountUnreadBadge(unknown, "a"))
        assertNull(inboxAccountUnreadBadge(json("byAccount" to json("a" to 0)), "a"))
        assertNull(inboxAccountUnreadBadge(JSONObject(), "a"))
        assertEquals("999+", inboxAccountUnreadBadge(
            json("byAccount" to json("a" to 1500)), "a"
        )?.text)
    }

    @Test fun folderMoveKeepsSiblingOrderAndRejectsBoundaries() {
        val rows = listOf("A", "A/One", "A/Two", "B").map { json("path" to it, "delimiter" to "/") }
        assertEquals(
            listOf("B", "A", "A/One", "A/Two"),
            inboxMoveFolderBy(rows, emptyList(), "B", -1)
        )
        val down = inboxMoveFolderBy(rows, emptyList(), "A", 1)!!
        assertTrue(down.indexOf("B") < down.indexOf("A"))
        assertEquals(
            listOf("A", "A/Two", "A/One", "B"),
            inboxMoveFolderBy(rows, emptyList(), "A/One", 1)
        )
        assertNull(inboxMoveFolderBy(rows, emptyList(), "A", -1))
        assertNull(inboxMoveFolderBy(rows, emptyList(), "B", 1))
        assertNull(inboxMoveFolderBy(rows, emptyList(), "A/One", -1))
        assertNull(inboxMoveFolderBy(rows, emptyList(), "missing", 1))

        val saved = listOf("A/Two", "A/One")
        val fromSaved = inboxMoveFolderBy(rows, saved, "A/One", -1)!!
        assertEquals(listOf("A/One", "A/Two", "A", "B"), fromSaved)
    }

    @Test fun emptyMessagesChooseSearchUnreadAccountSnoozedCategoryAndFolderStates() {
        val search = inboxEmptyMessage(MailQuery(search = "invoice"), hasEnabledAccounts = true, categorized = true)
        assertEquals(tr("검색 결과가 없습니다."), search.title)
        assertEquals(tr("검색어 지우기"), search.action)
        assertEquals(InboxEmptyAction.CLEAR_SEARCH, search.actionKind)
        assertTrue(search.detail.contains("invoice"))

        val unread = inboxEmptyMessage(MailQuery(unread = true), hasEnabledAccounts = true, categorized = false)
        assertEquals(InboxEmptyAction.SHOW_ALL, unread.actionKind)
        assertEquals(tr("모두 표시"), unread.action)

        val noAccounts = inboxEmptyMessage(MailQuery(), hasEnabledAccounts = false, categorized = false)
        assertEquals(InboxEmptyAction.ACCOUNTS, noAccounts.actionKind)
        assertEquals(tr("이메일 계정"), noAccounts.action)

        val snoozed = inboxEmptyMessage(MailQuery(folder = "Snoozed"), hasEnabledAccounts = true, categorized = false)
        assertEquals(tr("다시 알림 대기 중인 메일 없음"), snoozed.title)
        assertEquals(InboxEmptyAction.NONE, snoozed.actionKind)

        val category = inboxEmptyMessage(
            MailQuery(folder = "INBOX", category = "primary"), hasEnabledAccounts = true, categorized = true
        )
        assertEquals("primary", category.category)
        assertEquals("", category.title)

        val inbox = inboxEmptyMessage(MailQuery(), hasEnabledAccounts = true, categorized = false)
        assertEquals(tr("편지함이 비어 있습니다"), inbox.title)
        assertEquals(InboxEmptyAction.COMPOSE, inbox.actionKind)
        assertEquals(tr("메일 쓰기"), inbox.action)

        val folder = inboxEmptyMessage(
            MailQuery(account = "a", folder = "Projects"), hasEnabledAccounts = true, categorized = false
        )
        assertEquals(tr("비어 있습니다"), folder.title)
        assertEquals(tr("이 폴더에 메시지가 없습니다"), folder.detail)
        assertEquals(InboxEmptyAction.NONE, folder.actionKind)

        // Search takes precedence over the unread filter, like the web empty state.
        val both = inboxEmptyMessage(MailQuery(search = "x", unread = true), hasEnabledAccounts = true, categorized = false)
        assertEquals(InboxEmptyAction.CLEAR_SEARCH, both.actionKind)
    }

    @Test fun favoriteReorderAndInlineLabelHelpersKeepOtherFields() {
        val a = json("accountId" to "a", "path" to "Projects", "label" to " Alpha ")
        val b = json("accountId" to "a", "path" to "Sent")
        val c = json("accountId" to "b", "path" to "Team", "extra" to "keep")
        val favorites = listOf(a, b, c)
        val reordered = inboxReorderFavorites(favorites, inboxFavoriteKey(a), 1)!!
        assertEquals(listOf(inboxFavoriteKey(b), inboxFavoriteKey(a), inboxFavoriteKey(c)),
            reordered.map(::inboxFavoriteKey))
        assertEquals(listOf(inboxFavoriteKey(c), inboxFavoriteKey(a), inboxFavoriteKey(b)),
            inboxReorderFavorites(favorites, inboxFavoriteKey(c), 0)!!.map(::inboxFavoriteKey))
        assertNull(inboxReorderFavorites(favorites, inboxFavoriteKey(a), 0))
        assertNull(inboxReorderFavorites(favorites, "missing", 1))
        assertNotEquals(inboxFavoriteKey(a), inboxFavoriteKey(b))

        val renamed = inboxFavoriteWithLabel(c, "  Team Mail  ")
        assertEquals("Team Mail", renamed.str("label"))
        assertEquals("keep", renamed.str("extra"))
        assertEquals("b", renamed.str("accountId"))
        val cleared = inboxFavoriteWithLabel(renamed, "   ")
        assertFalse(cleared.has("label"))
        assertEquals("keep", cleared.str("extra"))
        assertEquals("Team", cleared.str("path"))
    }

    @Test fun listLayoutRightSidebarRequiresDesktopWithoutHinge() {
        assertTrue(inboxListSidebarApplicable("list", desktop = true, sidebarApplicable = true))
        assertFalse(inboxListSidebarApplicable("list", desktop = false, sidebarApplicable = true))
        assertFalse(inboxListSidebarApplicable("comfortable", desktop = true, sidebarApplicable = true))
        assertFalse(inboxListSidebarApplicable("list", desktop = true, sidebarApplicable = false))
        assertTrue(shellMetrics(1400f, 900f, null).desktop)
        assertFalse(shellMetrics(390f, 800f, null).desktop)
        val folded = shellMetrics(1400f, 900f, PaneBoundary(Split.SIDE, 700f, 16f))
        assertFalse(folded.desktop)
        assertFalse(inboxListSidebarApplicable("list", folded.desktop, true))
    }

    @Test fun sidebarRowsMatchShortcutOrderIncludingInboxAndImpliedFolders() {
        val accounts = listOf(
            json("id" to "a", "name" to "A", "enabled" to true),
            json("id" to "b", "name" to "B", "enabled" to true)
        )
        val folders = mapOf(
            "a" to listOf(
                json("path" to "INBOX", "name" to "Inbox", "delimiter" to "/"),
                json("path" to "Archive", "name" to "Archive", "delimiter" to "/"),
                json("path" to "Projects/Sub", "name" to "Sub", "delimiter" to "/"),
                json("path" to "Hidden", "name" to "Hidden", "delimiter" to "/")
            ),
            "b" to listOf(json("path" to "INBOX", "name" to "Inbox", "delimiter" to "/"))
        )
        val prefs = json(
            "expandedAccounts" to json("a" to true, "b" to false),
            "hiddenFolders" to json("a" to org.json.JSONArray().put("Hidden")),
            "favoriteFolders" to org.json.JSONArray().put(
                json("accountId" to "b", "path" to "INBOX", "label" to "Fav")
            ),
            "folderOrder" to json("a" to org.json.JSONArray().put("Projects"))
        )
        val expected = mailboxShortcutTargets(
            accounts, folders, prefs, queryAccount = "", queryFolder = "INBOX",
            snoozedCount = 2, scheduled = ScheduledCounts(1, 0)
        )
        val actual = buildList {
            add(VisibleMailbox(query = MailQuery()))
            add(VisibleMailbox(query = MailQuery(folder = "Snoozed")))
            add(VisibleMailbox(page = Page.SCHEDULED))
            add(VisibleMailbox(query = MailQuery("b", "INBOX")))
            for (account in accounts) {
                val id = account.id
                add(VisibleMailbox(query = MailQuery(id)))
                if (unifiedAccountOpen(prefs, id, "", false)) {
                    val hidden = inboxPrefPaths(prefs, "hiddenFolders", id).toSet()
                    for (row in drawerSidebarRows(folders[id].orEmpty(), id, prefs, account, hidden, false)) {
                        add(VisibleMailbox(query = MailQuery(id, row.path)))
                    }
                }
            }
        }
        assertEquals(expected, actual)
        val ordered = drawerSidebarRows(
            folders.getValue("a"), "a", prefs, accounts[0],
            setOf("Hidden"), showHidden = false
        ).map { it.path }
        assertEquals(listOf("Projects", "Projects/Sub", "Archive", "INBOX"), ordered)
        assertEquals(
            listOf("a" to 0, "a" to 1, "a" to 0, "a" to 0),
            drawerSidebarRows(folders.getValue("a"), "a", prefs, accounts[0], setOf("Hidden"), false)
                .map { "a" to it.level }
        )
        assertEquals(
            inboxOrderedFolderPaths(folders.getValue("a"), prefs, "a"),
            visibleFolderShortcutPaths(folders.getValue("a"), prefs, "a")
        )
    }

    @Test fun folderSearchOperatorDetectionMatchesOperatorPrefixes() {
        assertTrue(queryNamesSearchFolder("in:projects"))
        assertFalse(queryNamesSearchFolder("projects in:"))
        val results = inboxFolderSearchResults(
            "subject:hello", listOf(json("id" to "a", "enabled" to true)),
            mapOf("a" to listOf(json("path" to "hello", "name" to "hello")))
        )
        assertTrue(results.isEmpty())
    }

}
