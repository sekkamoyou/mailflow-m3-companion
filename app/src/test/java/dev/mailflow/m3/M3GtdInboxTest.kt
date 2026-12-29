package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class M3GtdInboxTest {
    private val active = json("id" to "a", "enabled" to true, "gtd_enabled" to true)
    private val activeOther = json("id" to "b", "enabled" to true, "gtd_enabled" to true,
        "include_in_unified_inbox" to false)
    private val inactive = json("id" to "c", "enabled" to true, "gtd_enabled" to false)

    @Test fun visibleOnlyInInboxWithoutSearchWhenPluginAndAccountAreActive() {
        val accounts = listOf(active)
        assertTrue(inboxGtdContext(true, accounts, "a", "INBOX", "").visible)
        assertEquals("a", inboxGtdContext(true, accounts, "a", "INBOX", "").scope)
        assertEquals("", inboxGtdContext(true, accounts, "", "INBOX", "").scope)
        assertTrue(inboxGtdContext(true, accounts, "", "INBOX", "").visible)
        assertFalse(inboxGtdContext(false, accounts, "a", "INBOX", "").visible)
        assertFalse(inboxGtdContext(true, accounts, "a", "Archive", "").visible)
        assertFalse(inboxGtdContext(true, accounts, "a", "INBOX", "invoice").visible)
        assertTrue(inboxGtdContext(true, accounts, "a", "INBOX", "   ").visible)
        assertFalse(inboxGtdContext(true, accounts, "c", "INBOX", "").visible)
        assertFalse(inboxGtdContext(true, accounts, "missing", "INBOX", "").visible)
        assertFalse(inboxGtdContext(true, emptyList(), "", "INBOX", "").visible)
    }

    @Test fun unifiedContextRequiresAccountIncludedInUnifiedInbox() {
        assertFalse(inboxGtdContext(true, listOf(activeOther), "", "INBOX", "").visible)
        assertTrue(inboxGtdContext(true, listOf(activeOther, active), "", "INBOX", "").visible)
        val disabled = json("id" to "d", "enabled" to false, "gtd_enabled" to true)
        assertFalse(inboxGtdContext(true, listOf(disabled), "d", "INBOX", "").visible)
    }

    @Test fun inboxBadgeUsesUnifiedTotalOrPerAccountUnread() {
        val counts = json("total" to 120, "byAccount" to json("a" to 3, "b" to 0))
        assertEquals(120, gtdInboxAccountUnread(counts, ""))
        assertEquals(3, gtdInboxAccountUnread(counts, "a"))
        assertEquals(0, gtdInboxAccountUnread(counts, "b"))
        assertEquals(0, gtdInboxAccountUnread(counts, "unknown"))
        assertEquals("99+", gtdSectionBadge(120))
        assertEquals("99", gtdSectionBadge(99))
        assertEquals("", gtdSectionBadge(0))
    }

    @Test fun accountsKeyReflectsGtdConfigOnly() {
        val base = listOf(json("id" to "a", "gtd_enabled" to true, "email_address" to "old@example.invalid",
            "gtd_folders" to json("todo" to "Todo")))
        val renamed = listOf(json("id" to "a", "gtd_enabled" to true, "email_address" to "new@example.invalid",
            "gtd_folders" to json("todo" to "Todo")))
        assertEquals(gtdInboxAccountsKey(base), gtdInboxAccountsKey(renamed))
        assertNotEquals(gtdInboxAccountsKey(base),
            gtdInboxAccountsKey(listOf(json("id" to "a", "gtd_enabled" to true,
                "gtd_folders" to json("todo" to "Now")))))
        assertNotEquals(gtdInboxAccountsKey(base),
            gtdInboxAccountsKey(listOf(json("id" to "a", "gtd_enabled" to false,
                "gtd_folders" to json("todo" to "Todo")))))
        assertNotEquals(
            gtdInboxRequestKey("a", "k", 0, 0, 0),
            gtdInboxRequestKey("a", "k", 1, 0, 0)
        )
        assertNotEquals(
            gtdInboxRequestKey("a", "k", 0, 0, 0),
            gtdInboxRequestKey("a", "k", 0, 0, 1)
        )
        assertEquals(
            gtdInboxRequestKey("a", "k", 0, 0, 0),
            gtdInboxRequestKey("a", "k", 0, 0, 0)
        )
    }
}
