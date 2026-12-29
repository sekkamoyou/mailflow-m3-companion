package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SwipePreviewParityTest {
    private fun row(id: String, account: String) = json(
        "id" to id, "account_id" to account, "folder" to "INBOX",
        "subject" to "Subject $id", "from_name" to "Sender", "from_email" to "sender@example.org",
        "snippet" to "snippet $id", "date" to "2026-01-02T03:04:05Z"
    )

    @Test fun neighborTargetsSupportUnifiedAndSearchAcrossEnabledOwnedAccounts() {
        val accounts = listOf(
            json("id" to "a", "enabled" to true),
            json("id" to "b", "enabled" to true),
            json("id" to "c", "enabled" to false)
        )
        val m1 = row("m1", "a")
        val m2 = row("m2", "b")
        val m3 = row("m3", "a")
        val m4 = row("m4", "c")
        val list = listOf(m1, m2, m3, m4)
        assertEquals(listOf("m1", "m3"), swipeNeighborTargets(list, m2, accounts).map { it.id })
        assertEquals(listOf("m2"), swipeNeighborTargets(list, m1, accounts).map { it.id })
        // Disabled/other-account rows are never prefetched.
        assertEquals(listOf("m2"), swipeNeighborTargets(list, m3, accounts).map { it.id })
        assertEquals(emptyList<String>(), swipeNeighborTargets(list, row("missing", "a"), accounts).map { it.id })
        assertEquals(emptyList<String>(), swipeNeighborTargets(list, m2, emptyList()).map { it.id })
        assertEquals(listOf("m1"), swipeNeighborTargets(list, m2, accounts, max = 1).map { it.id })
    }

    @Test fun neighborTargetsDedupeAndSkipBlankIds() {
        val accounts = listOf(json("id" to "a", "enabled" to true))
        val same = row("same", "a")
        assertEquals(listOf("same"), swipeNeighborTargets(listOf(same, row("mid", "a"), same), row("mid", "a"), accounts).map { it.id })
        assertEquals(listOf("ok"), swipeNeighborTargets(
            listOf(json("id" to "", "account_id" to "a"), row("mid", "a"), row("ok", "a")),
            row("mid", "a"), accounts
        ).map { it.id })
    }

    @Test fun prefetchPathUsesPrefetchOneOnly() {
        assertEquals("/mail/messages/m-1/body?prefetch=1", swipePrefetchPath("m-1"))
        val path = swipePrefetchPath("a b")
        assertTrue(path.contains("?prefetch=1"))
        assertFalse(path.contains("remoteImages"))
        assertFalse(path.contains("original"))
    }

    @Test fun prefetchResponseRejectsDeclineAndKeepsRealBody() {
        assertNull(swipeAcceptPrefetchResponse(null))
        assertNull(swipeAcceptPrefetchResponse(JSONObject()))
        assertNull(swipeAcceptPrefetchResponse(json("html" to "", "text" to "   ")))
        val body = json("html" to "<p>ok</p>", "text" to "ok", "snippet" to "ok")
        assertEquals(body, swipeAcceptPrefetchResponse(body))
        assertEquals("only text", swipeAcceptPrefetchResponse(json("text" to "only text"))?.str("text"))
    }

    @Test fun previewTextUsesSafePlainTextOnlyAndStaysBounded() {
        val row = json("snippet" to "row snippet", "html" to "<script>bad()</script>")
        assertEquals("Body text\nsecond line",
            swipePreviewText(row, json("text" to "Body text\nsecond line", "html" to "<b>Body</b>")))
        assertEquals("body snippet", swipePreviewText(row, json("text" to "", "snippet" to "body snippet")))
        assertEquals("row snippet", swipePreviewText(row, json("html" to "<script>bad()</script>", "text" to "")))
        assertEquals("row snippet", swipePreviewText(row, null))
        assertEquals("a b c", swipePreviewText(json("snippet" to "  a\t\u0001b   c  "), null))
        val long = "x".repeat(2000)
        assertEquals(600, swipePreviewText(json("snippet" to long), null).length)
        assertEquals(5, swipePreviewText(json("snippet" to long), null, limit = 5).length)
        assertEquals(1200, swipePreviewText(json("snippet" to long), null, limit = 9999).length)
    }

    @Test fun policySnapshotChangesWithScopePolicyAccountsAndFolders() {
        val prefs = json("blockRemoteImages" to true, "showMessagePreviews" to true,
            "imageWhitelist" to json("addresses" to JSONArray(), "domains" to JSONArray()))
        val accounts = listOf(json("id" to "a", "enabled" to true, "imap_host" to "imap.example.org",
            "oauth_provider" to "", "folder_mappings" to json("drafts" to "Drafts")))
        val folders = mapOf("a" to listOf(json("path" to "Drafts", "special_use" to "\\Drafts")))
        val base = swipePolicySnapshot(prefs, accounts, folders, "user")
        assertEquals(base, swipePolicySnapshot(prefs, accounts, folders, "user"))
        assertNotEquals(base, swipePolicySnapshot(prefs.with("blockRemoteImages", false), accounts, folders, "user"))
        assertNotEquals(base, swipePolicySnapshot(prefs.with("showMessagePreviews", false), accounts, folders, "user"))
        assertNotEquals(base, swipePolicySnapshot(prefs.with("imageWhitelist",
            json("addresses" to JSONArray().put("a@example.org"), "domains" to JSONArray())), accounts, folders, "user"))
        assertNotEquals(base, swipePolicySnapshot(prefs, listOf(accounts.first().with("enabled", false)), folders, "user"))
        assertNotEquals(base, swipePolicySnapshot(prefs, listOf(accounts.first().with("imap_host", "imap.yahoo.com")), folders, "user"))
        assertNotEquals(base, swipePolicySnapshot(prefs,
            listOf(accounts.first().with("folder_mappings", json("drafts" to "OtherDrafts"))), folders, "user"))
        assertNotEquals(base, swipePolicySnapshot(prefs, accounts,
            mapOf("a" to listOf(json("path" to "Drafts", "special_use" to ""))), "user"))
        assertNotEquals(base, swipePolicySnapshot(prefs, accounts, folders, "other-user"))
    }
}
