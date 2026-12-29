package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderChromeMatchTest {
    @Test fun webMobileToolbarWidthLeavesRoomForThreeOrFourShortcuts() {
        assertEquals(8, M3_READER_TOOLBAR_PADDING_DP)
        assertEquals(98, M3_READER_SPLIT_WIDTH_DP)
        assertEquals(194, M3_READER_FIXED_TOOLBAR_DP)
        assertEquals(180, m3ReaderToolbarAvailableDp(390f))
        assertEquals(202, m3ReaderToolbarAvailableDp(412f))
        assertEquals(150, m3ReaderToolbarAvailableDp(360f))
        assertEquals(0, m3ReaderToolbarAvailableDp(180f))
        assertEquals(3, m3ReaderShortcutSlots(m3ReaderToolbarAvailableDp(390f), 48, 4))
        assertEquals(4, m3ReaderShortcutSlots(m3ReaderToolbarAvailableDp(412f), 48, 4))
    }

    @Test fun consumedHorizontalBodyScrollNeverCommitsReaderSwipe() {
        assertTrue(m3ReaderSwipeCommit(200f, 400, consumed = false))
        assertTrue(m3ReaderSwipeCommit(-200f, 400, consumed = false))
        assertFalse(m3ReaderSwipeCommit(250f, 400, consumed = true))
        assertFalse(m3ReaderSwipeCommit(-250f, 400, consumed = true))
        assertFalse(m3ReaderSwipeCommit(199f, 400, consumed = false))
    }

    @Test fun conversationCardBodyHeightGrowsWithBodyAndCapsLongBodies() {
        val short = JSONObject().put("text", "Hello")
        val long = JSONObject().put("text", List(120) { "Paragraph line $it with enough words to wrap" }.joinToString("\n"))
        val shortHeight = m3ConversationBodyHeightDp(short, 800)
        val longHeight = m3ConversationBodyHeightDp(long, 800)
        assertTrue(shortHeight >= 280)
        assertTrue(longHeight > shortHeight)
        assertEquals(560, longHeight)
        val htmlBody = JSONObject().put("html", "<p>" + "word ".repeat(400) + "</p>")
        assertTrue(m3ConversationBodyHeightDp(htmlBody, 800) > shortHeight)
    }
}
