package dev.mailflow.m3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchMatchFieldTest {
    @Test fun mobileSearchFieldMatchesWebToolbarDimensionsAndOutline() {
        val spec = InboxMobileSearchMatchSpec
        assertEquals(64, spec.rowHeightDp)
        assertEquals(48, spec.fieldHeightDp)
        assertEquals(8, spec.horizontalPaddingDp)
        assertEquals(4, spec.itemGapDp)
        assertEquals(2, spec.outlineWidthDp)
        assertEquals(24, spec.cornerRadiusDp)
        assertEquals(16, spec.fieldTextPaddingDp)
    }

    @Test fun clearAndProgressFollowInputAndPendingState() {
        assertFalse(searchMatchShowsClear(""))
        assertTrue(searchMatchShowsClear("촬영"))
        assertFalse(searchMatchShowsProgress(false))
        assertTrue(searchMatchShowsProgress(true))
        assertFalse(searchMatchShowsHints(recentCount = 0, canScope = false))
        assertTrue(searchMatchShowsHints(recentCount = 0, canScope = true))
        assertTrue(searchMatchShowsHints(recentCount = 2, canScope = false))
    }

    @Test fun escapeIgnoresImeComposition() {
        assertFalse(searchMatchEscapeDismisses(isComposing = true))
        assertTrue(searchMatchEscapeDismisses(isComposing = false))
    }

    @Test fun mobileSubmitKeepsSearchFieldOpenWhileDesktopCollapses() {
        assertTrue(searchMatchKeepsOpenOnCommit(desktop = false))
        assertFalse(searchMatchKeepsOpenOnCommit(desktop = true))
    }
}
