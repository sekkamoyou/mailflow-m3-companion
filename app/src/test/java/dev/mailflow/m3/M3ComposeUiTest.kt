package dev.mailflow.m3

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class M3ComposeUiTest {
    @Test fun narrowPhoneHeaderMovesSecondaryActionsToOverflow() {
        assertFalse(m3ComposeHeaderShowsQuickActions(320f))
        assertFalse(m3ComposeHeaderShowsQuickActions(379.9f))
        assertTrue(m3ComposeHeaderShowsQuickActions(380f))
        assertTrue(m3ComposeHeaderShowsQuickActions(840f))
        assertFalse(m3ComposeHeaderShowsQuickActions(Float.NaN))

        assertFalse(m3ComposeShowsSendLabel(320f))
        assertFalse(m3ComposeShowsSendLabel(419f))
        assertTrue(m3ComposeShowsSendLabel(420f))

        assertTrue(m3ComposeUsesReplyTabs(360f, windowed = false))
        assertFalse(m3ComposeUsesReplyTabs(360f, windowed = true))
        assertTrue(m3ComposeUsesReplyTabs(600f, windowed = false))
        assertTrue(m3ComposeUsesReplyTabs(839f, windowed = false))
        assertFalse(m3ComposeUsesReplyTabs(840f, windowed = false))
        assertFalse(m3ComposeUsesReplyTabs(540f, windowed = true))
    }

    @Test fun ccAndBccOpenIndividuallyAndStayOpen() {
        var copies = M3ComposeCopies()
        assertEquals(listOf(M3CopyField.CC, M3CopyField.BCC), copies.menuItems)
        copies = copies.open(M3CopyField.BCC)
        assertFalse(copies.showCc)
        assertTrue(copies.showBcc)
        assertEquals(listOf(M3CopyField.CC), copies.menuItems)
        copies = copies.reveal(cc = true, bcc = false)
        assertTrue(copies.showCc)
        assertTrue(copies.showBcc)
        assertTrue(copies.menuItems.isEmpty())
        // Seeded Cc/Bcc fields start visible without being reopened by a sender switch.
        val seeded = M3ComposeCopies(showCc = true, showBcc = true).reveal(cc = false, bcc = false)
        assertTrue(seeded.showCc && seeded.showBcc)
    }

    @Test fun senderMenuGroupsAliasesUnderTheirAccountWithNameAndAddress() {
        val account = json(
            "id" to "studio", "name" to "Studio", "email_address" to "me@studio.example",
            "sender_name" to "Me", "aliases" to JSONArray().put(json("id" to "sales", "name" to "Sales", "email" to "sales@studio.example"))
                .put(json("id" to "support", "name" to "Support", "email" to "support@studio.example"))
        )
        val plain = json("id" to "personal", "email_address" to "me@personal.example")
        val options = senders(listOf(account, plain))
        val groups = groupComposeSenders(options)
        assertEquals(listOf("studio", "personal"), groups.map { it.account.id })
        assertEquals(3, groups.first().choices.size)
        assertEquals("me@studio.example", groups.first().choices[0].address)
        assertEquals("Me <me@studio.example>", groups.first().choices[0].label)
        assertEquals("Sales <sales@studio.example>", groups.first().choices[1].label)
        assertEquals("sales", groups.first().choices[1].aliasId)
        assertEquals("Studio", m3ComposeSenderHeading(groups.first()))
        assertNull(m3ComposeSenderHeading(groups[1]))
    }

    @Test fun compactFormattingToolbarKeepsPrimaryToolsAndRevealsTheRest() {
        assertTrue(m3ComposeToolbarIsCompact(360f))
        assertTrue(m3ComposeToolbarIsCompact(599f))
        assertFalse(m3ComposeToolbarIsCompact(600f, composeHeader = false))
        assertTrue(m3ComposeToolbarIsCompact(600f))
        assertTrue(m3ComposeToolbarIsCompact(1119f))
        assertFalse(m3ComposeToolbarIsCompact(1120f))
        assertTrue(m3ComposeToolbarIsCompact(Float.NaN))

        val collapsed = m3ComposeVisibleToolKeys(compact = true, showMore = false)
        assertEquals(setOf("bold", "italic", "link", "table"), collapsed)
        val expanded = m3ComposeVisibleToolKeys(compact = true, showMore = true)
        assertTrue(expanded.containsAll(collapsed))
        assertTrue("underline" in expanded)
        assertTrue("undo" in expanded)
        assertTrue("redo" in expanded)
        val wide = m3ComposeVisibleToolKeys(compact = false, showMore = false)
        assertEquals(expanded, wide)
    }
}
