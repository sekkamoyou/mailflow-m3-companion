package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedInboxMenuTest {
    @Test fun visibleOnlyWithTwoOrMoreActiveAccounts() {
        assertFalse(unifiedInboxVisible(0))
        assertFalse(unifiedInboxVisible(1))
        assertTrue(unifiedInboxVisible(2))
        assertTrue(unifiedInboxVisible(3))
    }

    @Test fun menuOffersFourViewsInWebOrder() {
        assertEquals(
            listOf("INBOX", "role:sent", "role:drafts", "role:archive"),
            UNIFIED_INBOX_VIEWS
        )
        assertEquals("모든 받은편지함", unifiedInboxTitle("INBOX"))
        assertEquals("모든 보낸편지함", unifiedInboxTitle("role:sent"))
        assertEquals("모든 임시 보관함", unifiedInboxTitle("role:drafts"))
        assertEquals("모든 보관함", unifiedInboxTitle("role:archive"))
        assertEquals(
            "모든 계정의 받은편지함, 보낸편지함, 임시 보관함 또는 보관함 보기",
            UNIFIED_INBOX_MENU_DESCRIPTION
        )
    }

    @Test fun selectingAViewNavigatesUnifiedQueryAndResetsOnOtherFolders() {
        for (view in UNIFIED_INBOX_VIEWS) {
            val query = unifiedInboxQuery(view)
            assertEquals("", query.account)
            assertEquals(view, query.folder)
            assertEquals(view, unifiedInboxSelectedView(query))
        }
        assertEquals("INBOX", unifiedInboxSelectedView(MailQuery(account = "a", folder = "INBOX")))
        assertEquals("INBOX", unifiedInboxSelectedView(MailQuery(account = "a", folder = "role:sent")))
        assertEquals("INBOX", unifiedInboxSelectedView(MailQuery(folder = "Snoozed")))
        assertEquals("INBOX", unifiedInboxSelectedView(MailQuery(folder = "Projects")))
        assertEquals("role:sent", unifiedInboxSelectedView(MailQuery(folder = "role:sent")))
    }

    @Test fun rowActiveOnlyForUnifiedMailView() {
        assertTrue(unifiedInboxActive(MailQuery(), Page.MAIL))
        assertTrue(unifiedInboxActive(MailQuery(folder = "role:sent"), Page.MAIL))
        assertTrue(unifiedInboxActive(MailQuery(folder = "role:archive"), Page.MAIL))
        assertFalse(unifiedInboxActive(MailQuery(account = "a"), Page.MAIL))
        assertFalse(unifiedInboxActive(MailQuery(folder = "role:drafts", account = "a"), Page.MAIL))
        assertFalse(unifiedInboxActive(MailQuery(folder = "Snoozed"), Page.MAIL))
        assertFalse(unifiedInboxActive(MailQuery(), Page.SCHEDULED))
        assertFalse(unifiedInboxActive(MailQuery(), Page.CONTACTS))
        assertFalse(unifiedInboxActive(MailQuery(), Page.SETTINGS))
    }

    @Test fun unreadBadgeOnlyOnInboxAndClampsAt999() {
        assertEquals(7, unifiedInboxBadge("INBOX", 7))
        assertEquals(0, unifiedInboxBadge("INBOX", 0))
        assertEquals(0, unifiedInboxBadge("INBOX", -1))
        assertEquals(0, unifiedInboxBadge("role:sent", 7))
        assertEquals(0, unifiedInboxBadge("role:drafts", 7))
        assertEquals(0, unifiedInboxBadge("role:archive", 7))
        assertEquals("7", unifiedInboxBadgeText(7))
        assertEquals("999+", unifiedInboxBadgeText(1000))
    }

    @Test fun singleAccountFolderSectionOpensByDefaultUnlessCollapsed() {
        val empty = JSONObject()
        assertFalse(unifiedAccountOpen(empty, "a", "", false))
        assertTrue(unifiedAccountOpen(empty, "a", "", true))
        assertTrue(unifiedAccountOpen(empty, "a", "a", false))
        assertFalse(unifiedAccountOpen(empty, "a", "b", false))
        val collapsed = json("expandedAccounts" to json("a" to false))
        assertFalse(unifiedAccountOpen(collapsed, "a", "", true))
        assertFalse(unifiedAccountOpen(collapsed, "a", "a", true))
        val opened = json("expandedAccounts" to json("a" to true))
        assertTrue(unifiedAccountOpen(opened, "a", "b", false))
    }
}
