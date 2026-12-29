package dev.mailflow.m3

import androidx.compose.ui.graphics.Color
import org.junit.Assert.*
import org.junit.Test

class M3ShellTest {
    @Test fun foldUsesWindowInsetsAndScaledDensity() {
        assertEquals(PaneBoundary(Split.SIDE, 350f, 8f),
            paneBoundary(Split.SIDE, 720, 736, 20, 2f, 710f))
        assertEquals(PaneBoundary(Split.STACKED, 300f, 0f),
            paneBoundary(Split.STACKED, 980, 980, 80, 3f, 605f))
        assertNull(paneBoundary(Split.SIDE, 450, 451, 0, 2f, 740f))
        assertNull(paneBoundary(Split.STACKED, 810, 821, 80, 2f, 510f))
        assertNull(paneBoundary(Split.SIDE, 728, 717, 40, 2f, 800f))
    }

    @Test fun paletteAndSenderIdentitiesMatchTheMaterialFrontend() {
        assertEquals(Color(0xff6750a4), mailFlowPurple(false).primary)
        assertEquals(Color(0xffd0bcff), mailFlowPurple(true).primary)
        assertEquals(Color(0xfffef7ff), mailFlowPurple(false).surface)
        assertEquals(Color(0xff141218), mailFlowPurple(true).surface)
        assertEquals(Color(0xffea580c), senderColor(" DESIGN@EXAMPLE.INVALID "))
        assertEquals(Color(0xff16a34a), senderColor("jisu@example.invalid"))
    }

    @Test fun unreadHeaderUsesMailboxScopeAndOmitsSearch() {
        val counts = json("total" to 19, "byAccount" to json("a" to 9))
        val folders = mapOf(
            "a" to listOf(json("path" to "Archive", "unread_count" to 5)),
            "b" to listOf(json("path" to "All", "unread_count" to 2)))
        val roles = listOf(json("accountId" to "a", "path" to "Archive"), json("accountId" to "b", "path" to "All"))
        fun count(view: MailQuery) = mobileUnread(view, counts, folders, roles)
        assertEquals(19, count(MailQuery()))
        assertEquals(9, count(MailQuery(account = "a")))
        assertEquals(5, count(MailQuery("a", "Archive")))
        assertEquals(7, count(MailQuery(folder = "role:archive")))
        assertEquals(0, count(MailQuery(search = "has:attachment")))
        assertEquals(0, count(MailQuery(folder = "Snoozed")))
    }
}
