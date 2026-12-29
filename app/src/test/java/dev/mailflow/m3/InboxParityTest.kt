package dev.mailflow.m3

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class InboxParityTest {
    @Test fun initialAccountsRetryBacksOffAndStopsOn401() = runBlocking {
        val waits = mutableListOf<Long>()
        var attempts = 0
        val result = retryAccountLoad(wait = { waits.add(it) }) {
            attempts++
            if (attempts < 3) throw IOException("offline")
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(3, attempts)
        assertEquals(listOf(2000L, 5000L), waits)
        assertEquals(60000L, accountsRetryDelay(99))
        assertFalse(isRetryableAccountLoad(ApiError(401, JSONObject())))
        assertTrue(isRetryableAccountLoad(ApiError(503, JSONObject())))
        var thrown = false
        try {
            retryAccountLoad { throw ApiError(401, JSONObject()) }
        } catch (_: ApiError) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test fun searchPreservesUnreadAndScopeAndKeepsOperatorHelp() {
        val scoped = MailQuery(account = "a", folder = "Team", unread = true, category = "promotion")
        val next = scoped.forInboxSearch("from:a \"invoice\"", all = false)
        assertEquals("from:a \"invoice\"", next.search)
        assertEquals("Team", next.folder)
        assertTrue(next.unread)
        assertTrue(next.inFolder)
        assertTrue(next.path(0).contains("q=from%3Aa%20%22invoice%22%20is%3Aunread"))
        assertFalse(scoped.forInboxSearch("x", all = true).inFolder)
        assertFalse(MailQuery(search = "old").forInboxSearch("new", all = false).inFolder)
        assertTrue(queryNamesSearchFolder("in:all invoice"))
        assertTrue(queryNamesSearchFolder("subject:\"x\" in:\"Team\" -from:a"))
        assertFalse(queryNamesSearchFolder("from:in:box"))
        val inbox = json("path" to "INBOX", "name" to "Inbox")
        val trash = json("path" to "Bin", "name" to "Deleted Items", "special_use" to "\\Trash")
        assertTrue(allFolderSearchSkips(trash, "Bin"))
        assertFalse(allFolderSearchSkips(inbox, "INBOX"))
        val noteQuery = MailQuery(account = "a", folder = "Team", search = "hello", inFolder = true)
        assertTrue(inboxShowsSearchScopeNote(noteQuery, json("path" to "Team")))
        assertTrue(inboxOffersAllFolders(noteQuery, json("path" to "Team")))
        val trashQuery = MailQuery(account = "a", folder = "Bin", search = "hello", inFolder = true)
        assertTrue(inboxShowsSearchScopeNote(trashQuery, trash))
        assertFalse(inboxOffersAllFolders(trashQuery, trash))
        assertFalse(inboxShowsSearchScopeNote(noteQuery.copy(search = "in:all hello"), null))
        val hints = inboxSearchHints()
        assertTrue(hints.any { it.token == "-from:" })
        assertTrue(hints.any { it.token == "\"\"" })
        assertEquals("after:", hints.first { it.token.startsWith("after:") }.insert)
    }

    @Test fun folderTreeRollsUpFoldedUnreadShowsDraftsTotalAndRevealsHidden() {
        val rows = listOf(
            json("path" to "INBOX", "delimiter" to "/", "unread_count" to 2, "total_count" to 10),
            json("path" to "Team", "delimiter" to "/", "unread_count" to 1, "total_count" to 3),
            json("path" to "Team/Sub", "delimiter" to "/", "unread_count" to 4, "total_count" to 5),
            json("path" to "Team/Hidden", "delimiter" to "/", "unread_count" to 7, "total_count" to 8),
            json("path" to "Drafts", "delimiter" to "/", "unread_count" to 0, "total_count" to 6),
            json("path" to "Other", "delimiter" to "/", "unread_count" to 1, "total_count" to 1)
        )
        val hidden = setOf("Team/Hidden")
        val collapsed = json("collapsedFolders" to JSONArray().put("a:Team"))
        val folded = drawerFolders(rows, "a", collapsed, null, hidden, false)
        val team = folded.first { it.path == "Team" }
        assertFalse(team.open)
        assertEquals(5, team.unread) // 1 own + 4 in visible Sub; hidden 7 excluded
        assertEquals("5", team.badge)
        assertTrue(folded.none { it.path == "Team/Hidden" || it.path == "Team/Sub" })
        val drafts = folded.first { it.path == "Drafts" }
        assertTrue(drafts.draft)
        assertEquals("6", drafts.badge)
        assertTrue(drafts.badgeDescription.contains("6"))
        assertEquals("1", folded.first { it.path == "Other" }.badge)
        assertTrue(folded.none { it.path == "INBOX" })

        val opened = drawerFolders(rows, "a", json(), null, hidden, false)
        val openTeam = opened.first { it.path == "Team" }
        assertTrue(openTeam.open)
        assertEquals("1", openTeam.badge)
        val sub = opened.first { it.path == "Team/Sub" }
        assertEquals(1, sub.level)
        assertEquals("4", sub.badge)
        assertTrue(opened.none { it.path == "Team/Hidden" })

        val revealing = drawerFolders(rows, "a", json(), null, hidden, true)
        val hiddenRow = revealing.first { it.path == "Team/Hidden" }
        assertTrue(hiddenRow.hidden)
        assertEquals("7", hiddenRow.badge)

        val stale = rows.map { if (it.str("path") == "Other") it.put("counts_stale", true) else it }
        assertEquals("~1", drawerFolders(stale, "a", json(), null, hidden, false).first { it.path == "Other" }.badge)
    }

    @Test fun folderOrderDragOnlyReordersSiblingsAndPersistsDisplayOrder() {
        val rows = listOf("A", "A/One", "A/Two", "B").map { json("path" to it, "delimiter" to "/") }
        assertEquals(listOf("A", "A/One", "A/Two", "B"), inboxNormalizeFolderOrder(rows, emptyList()))
        assertEquals(
            listOf("A", "A/Two", "A/One", "B"),
            inboxReorderFolderPaths(rows, emptyList(), "A/One", "A/Two", after = true)
        )
        assertNull(inboxReorderFolderPaths(rows, emptyList(), "A/One", "A/Two", after = false))
        assertNull(inboxReorderFolderPaths(rows, emptyList(), "A/One", "B", after = true))
        assertNull(inboxReorderFolderPaths(rows, emptyList(), "A", "A", after = false))
        assertTrue(inboxFolderDropAfter(60f, 0f, 100f))
        assertFalse(inboxFolderDropAfter(40f, 0f, 100f))
        val prefs = json("folderOrder" to json("a" to JSONArray(listOf("A/Two", "A/One"))))
        val order = drawerFolders(rows, "a", prefs).map { it.path }
        assertTrue(order.indexOf("A/Two") < order.indexOf("A/One"))
        val collapsedPrefs = json(
            "folderOrder" to json("a" to JSONArray(listOf("A/Two", "A/One"))),
            "collapsedFolders" to JSONArray().put("a:A")
        )
        val collapsed = drawerFolders(
            listOf(
                json("path" to "A", "delimiter" to "/", "unread_count" to 1),
                json("path" to "A/One", "delimiter" to "/", "unread_count" to 2),
                json("path" to "A/Two", "delimiter" to "/", "unread_count" to 3)
            ),
            "a", collapsedPrefs
        )
        // Folded rollup is independent of folderOrder.
        assertEquals(6, collapsed.first { it.path == "A" }.unread)
    }

    @Test fun categoryDefaultsToPrimaryAndResetsOutsideInbox() {
        val root = MailQuery()
        val normalized = inboxNormalizedCategory(root, categorized = true)
        assertEquals("primary", normalized.category)
        assertEquals("primary", inboxCategorySelection(normalized, categorized = true))
        assertTrue(inboxAtRoot(normalized, categorized = true))
        val newsletter = MailQuery(category = "newsletter")
        assertEquals(newsletter, inboxNormalizedCategory(newsletter, categorized = true))
        assertEquals("newsletter", inboxCategorySelection(newsletter, categorized = true))
        val archive = MailQuery(folder = "Archive", category = "primary")
        assertEquals("", inboxNormalizedCategory(archive, categorized = true).category)
        assertEquals("", inboxCategorySelection(MailQuery(folder = "Archive"), categorized = true))
        assertEquals("", inboxNormalizedCategory(MailQuery(category = "primary"), categorized = false).category)
        val search = MailQuery(search = "x", category = "")
        assertEquals("", inboxNormalizedCategory(search, categorized = true).category)
        assertEquals("", inboxCategorySelection(search, categorized = true))
        assertFalse(inboxAtRoot(MailQuery(account = "a"), categorized = true))
        assertTrue(inboxAtRoot(MailQuery(), categorized = false))
    }

    @Test fun headerCountSeparatesServerStaleEstimateAndUnknown() {
        val accounts = listOf(json("id" to "a", "enabled" to true), json("id" to "b", "enabled" to true))
        val folders = mapOf(
            "a" to listOf(
                json("path" to "Sent", "special_use" to "\\Sent", "total_count" to 4, "unread_count" to 1),
                json("path" to "Team", "total_count" to 8, "unread_count" to 2)
            ),
            "b" to listOf(
                json("path" to "Sent", "special_use" to "\\Sent", "total_count" to 6, "unread_count" to 0)
            )
        )
        val counts = json(
            "total" to 15, "byAccount" to json("a" to 10, "b" to 5),
            "snapshots" to json(
                "a" to json("known" to true, "totalCount" to 10, "stale" to false),
                "b" to json("known" to true, "totalCount" to 5, "stale" to false)
            )
        )
        val unified = inboxHeaderCount(MailQuery(), accounts, folders, counts, 15, false)!!
        assertEquals("15", unified.text)
        assertFalse(unified.stale)
        assertFalse(unified.estimated)
        assertTrue(unified.description.contains("15"))

        val staleCounts = counts.with("snapshots",
            json("a" to json("known" to true, "totalCount" to 10),
                "b" to json("known" to true, "totalCount" to 5, "stale" to true)))
        val stale = inboxHeaderCount(MailQuery(), accounts, folders, staleCounts, 15, false)!!
        assertEquals("~15", stale.text)
        assertTrue(stale.stale)

        val unknownCounts = counts.with("snapshots",
            json("a" to json("known" to true, "totalCount" to 10),
                "b" to json("known" to false)))
        val unknown = inboxHeaderCount(MailQuery(), accounts, folders, unknownCounts, 15, false)!!
        assertEquals("—", unknown.text)
        assertTrue(unknown.unknown)

        val filtered = inboxHeaderCount(
            MailQuery(folder = "INBOX", unread = true, category = "primary"),
            accounts, folders, counts, 3, categorized = true
        )!!
        assertEquals("3", filtered.text)
        assertTrue(filtered.estimated)
        assertFalse(filtered.stale)
        val pendingFiltered = inboxHeaderCount(
            MailQuery(folder = "INBOX", unread = true), accounts, folders, counts, null, false
        )!!
        assertEquals("—", pendingFiltered.text)
        assertTrue(pendingFiltered.estimated && pendingFiltered.unknown)

        val role = inboxHeaderCount(
            MailQuery(folder = "role:sent"), accounts, folders, counts, 10, false
        )!!
        assertEquals("10", role.text)
        assertFalse(role.estimated)
        val staleFolders = mapOf(
            "a" to folders.getValue("a"),
            "b" to listOf(json("path" to "Sent", "special_use" to "\\Sent",
                "total_count" to 6, "counts_stale" to true))
        )
        assertEquals("~10", inboxHeaderCount(MailQuery(folder = "role:sent"), accounts, staleFolders, counts, 10, false)!!.text)
        val hiddenFolders = mapOf(
            "a" to folders.getValue("a"),
            "b" to listOf(json("path" to "Sent", "special_use" to "\\Sent",
                "total_count" to 6, "counts_known" to false))
        )
        assertEquals("—", inboxHeaderCount(MailQuery(folder = "role:sent"), accounts, hiddenFolders, counts, 10, false)!!.text)

        val team = inboxHeaderCount(MailQuery(account = "a", folder = "Team"), accounts, folders, counts, 2, false)!!
        assertEquals("8", team.text)
        assertFalse(team.estimated)
        val missing = inboxHeaderCount(MailQuery(account = "a", folder = "Missing"), accounts, folders, counts, 0, false)!!
        assertEquals("—", missing.text)
        assertNull(inboxHeaderCount(MailQuery(search = "invoice"), accounts, folders, counts, 1, false))
    }

    @Test fun accountAlertsMirrorServerErrorCodesAndActions() {
        val google = json("sync_error" to "expired", "sync_error_code" to "oauth_reauth", "oauth_provider" to "google")
        val googleAlert = inboxAccountAlert(google)!!
        assertEquals("signIn", googleAlert.kind)
        assertEquals(listOf("signIn"), googleAlert.actions)
        val password = json("sync_error" to "expired", "sync_error_code" to "oauth_reauth")
        assertEquals(listOf("retry"), inboxAccountAlert(password)!!.actions)
        val personal = inboxAccountAlert(json("sync_error" to "off", "sync_error_code" to "ms_imap_disabled_personal"))!!
        assertEquals("imapOffPersonal", personal.kind)
        assertTrue("openOutlook" in personal.actions && "retry" in personal.actions)
        assertEquals(listOf("retry"), inboxAccountAlert(json("sync_error" to "x", "sync_error_code" to "ms_imap_disabled_work"))!!.actions)
        assertEquals(listOf("retry", "admin"), inboxAccountAlert(json("sync_error" to "x", "sync_error_code" to "oauth_app_config"))!!.actions)
        assertEquals(listOf("edit", "retry"), inboxAccountAlert(json("sync_error" to "x", "sync_error_code" to "auth_failed"))!!.actions)
        val unknown = inboxAccountAlert(json("sync_error" to "boom", "sync_error_code" to "something_new"))!!
        assertEquals("connection", unknown.kind)
        assertEquals(listOf("retry"), unknown.actions)
        assertNull(inboxAccountAlert(json("sync_error" to "")))
    }

    @Test fun mailDropPlanFiltersOtherAccountsAndTargetFolder() {
        val one = json("id" to "1", "account_id" to "a", "folder" to "INBOX")
        val already = json("id" to "2", "account_id" to "a", "folder" to "Archive")
        val other = json("id" to "3", "account_id" to "b", "folder" to "INBOX")
        val plan = inboxMovePlan(listOf(one, already, other), "a", "Archive")
        assertEquals(listOf("1"), plan.ids)
        assertTrue(plan.otherAccount)
        assertEquals(1, plan.alreadyThere)
        val done = inboxMovePlan(listOf(already), "a", "Archive")
        assertEquals(emptyList<String>(), done.ids)
        assertFalse(done.otherAccount)
        assertEquals(1, done.alreadyThere)
        val cross = inboxMovePlan(listOf(other), "a", "Archive")
        assertTrue(cross.ids.isEmpty())
        assertTrue(cross.otherAccount)
    }

    @Test fun scrollKeysPageSizesAndRoleFallback() {
        val q = MailQuery(account = "a", folder = "INBOX", search = "query", category = "primary", unread = true)
        assertEquals(inboxOriginKey(q, 0), inboxOriginKey(q.copy(search = ""), 0))
        assertNotEquals(inboxListKey(q, 0), inboxListKey(q, 50))
        assertNotEquals(inboxListKey(q, 0), inboxListKey(q.copy(unread = false), 0))
        assertNotEquals(inboxListKey(q, 0), inboxListKey(q.copy(category = "newsletter"), 0))
        assertEquals(200, inboxPageSize(json("pageSize" to 200)))
        assertEquals(200, inboxPageSize(json("pageSize" to 500)))
        assertEquals(10, inboxPageSize(json("pageSize" to 5)))
        assertEquals(PAGE_SIZE, inboxPageSize(json()))
        assertTrue(INBOX_PAGE_SIZES.contains(200))
        assertEquals(INBOX_PAGE_SIZES.map { it.toString() }.toSet(), inboxPageSizeOptions().keys)
        assertEquals(200, inboxFetchCap(true))
        assertEquals(500, inboxFetchCap(false))
        assertEquals("drafts", inboxFolderRoleForRow(json("path" to "Drafts"), null))
        assertEquals("drafts", inboxFolderRoleForRow(json("path" to "Any", "special_use" to "\\Drafts"), null))
        assertEquals("trash", inboxFolderRoleForRow(json("path" to "Bin"),
            json("folder_mappings" to json("trash" to "Bin"))))
        assertEquals("sent", inboxFolderRoleForRow(json("path" to "[Gmail]/Sent Mail"), null))
    }
}
