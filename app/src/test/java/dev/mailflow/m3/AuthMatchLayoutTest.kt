package dev.mailflow.m3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthMatchLayoutTest {
    @Test fun compactAuthMatchesMobileWebBreakpointAndPadding() {
        val compact = authLayoutSpec(390f)
        assertTrue(compact.compact)
        assertTrue(compact.topAligned)
        assertEquals(16, compact.outerHorizontalDp)
        assertEquals(24, compact.outerVerticalDp)
        assertEquals(24, compact.cardPaddingDp)
        assertEquals(24, authLayoutSpec(599f).cardPaddingDp)
    }

    @Test fun expandedAuthCentersFortyFourHundredFortyColumnOnFoldUnfold() {
        val expanded = authLayoutSpec(600f)
        assertFalse(expanded.compact)
        assertFalse(expanded.topAligned)
        assertEquals(24, expanded.outerHorizontalDp)
        assertEquals(24, expanded.outerVerticalDp)
        assertEquals(32, expanded.cardPaddingDp)
        assertEquals(440, AUTH_CARD_MAX_WIDTH_DP)
        assertTrue(authLayoutSpec(1152f).cardPaddingDp == 32)
    }

    @Test fun authDimensionsFollowMaterialWebCss() {
        assertEquals(48, AUTH_BRAND_GAP_DP)
        assertEquals(28, AUTH_CARD_CORNER_DP)
        assertEquals(4, AUTH_FIELD_CORNER_DP)
        assertEquals(56, AUTH_PRIMARY_HEIGHT_DP)
        assertEquals(40, AUTH_SECONDARY_HEIGHT_DP)
        assertEquals(8, AUTH_PROVIDER_CORNER_DP)
    }
}
