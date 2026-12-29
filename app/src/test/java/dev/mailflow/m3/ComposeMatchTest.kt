package dev.mailflow.m3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Regression checks for the compact ComposeModal match established against web-compose.png.
class ComposeMatchTest {
    @Test fun headerSwapsSecondaryActionsForOverflowAtTheWebBreakpoint() {
        assertTrue(m3ComposeHeaderShowsOverflow(320f))
        assertTrue(m3ComposeHeaderShowsOverflow(360f))
        assertFalse(m3ComposeHeaderShowsQuickActions(360f))
        assertTrue(m3ComposeHeaderShowsOverflow(Float.NaN))

        assertFalse(m3ComposeHeaderShowsOverflow(380f))
        assertFalse(m3ComposeHeaderShowsOverflow(390f))
        assertTrue(m3ComposeHeaderShowsQuickActions(390f))
        assertTrue(m3ComposeHeaderShowsClock(390f))
        assertFalse(m3ComposeHeaderShowsClock(360f))
    }

    @Test fun headerKeepsWebPaddingAndSendLabelRules() {
        assertEquals(16f, m3ComposeHeaderPaddingDp(320f), 0f)
        assertEquals(24f, m3ComposeHeaderPaddingDp(360f), 0f)
        assertEquals(24f, m3ComposeHeaderPaddingDp(390f), 0f)
        assertEquals(24f, m3ComposeHeaderPaddingDp(Float.NaN), 0f)

        assertFalse(m3ComposeHeaderShowsSendText(320f))
        assertFalse(m3ComposeHeaderShowsSendText(359.9f))
        assertTrue(m3ComposeHeaderShowsSendText(360f))
        assertTrue(m3ComposeHeaderShowsSendText(390f))
    }

    @Test fun compactFieldAndToolbarMeasurementsMatchTheWebLayout() {
        assertEquals(56, M3_COMPOSE_HEADER_HEIGHT_DP)
        assertEquals(48, M3_COMPOSE_FIELD_HEIGHT_DP)
        assertEquals(64, M3_COMPOSE_FIELD_LABEL_WIDTH_DP)
        assertEquals(48, M3_COMPOSE_TOOLBAR_HEIGHT_DP)
        assertEquals(64f, m3ComposeFieldLabelWidthDp(), 0f)

        // Primary row: B, I, attach, link, table and plus; attach stays outside the formatting keys.
        assertTrue(m3ComposeToolbarIsCompact(390f))
        assertEquals(setOf("bold", "italic", "link", "table"),
            m3ComposeVisibleToolKeys(compact = true, showMore = false))
        val expanded = m3ComposeVisibleToolKeys(compact = true, showMore = true)
        assertTrue(expanded.contains("underline"))
        assertTrue(expanded.contains("image"))
        assertFalse(expanded.contains("attach"))
    }

    @Test fun sendRequiresAtLeastOneRecipientToken() {
        assertFalse(m3ComposeHasRecipients(""))
        assertFalse(m3ComposeHasRecipients("   "))
        assertTrue(m3ComposeHasRecipients("suin@example.com"))
        assertTrue(m3ComposeHasRecipients("Ann <ann@example.com>, Bob <bob@example.com>"))
        assertTrue(m3ComposeHasRecipients("mailto:ann@example.com?cc=copy@example.com"))
    }
}
