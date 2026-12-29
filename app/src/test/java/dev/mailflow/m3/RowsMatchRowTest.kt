package dev.mailflow.m3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class RowsMatchRowTest {
    @Test fun mobileBreakpointAndNarrowLayoutFollowWebMessageList() {
        assertTrue(rowsMatchMobile(390))
        assertTrue(rowsMatchMobile(839))
        assertFalse(rowsMatchMobile(840))
        assertFalse(rowsMatchMobile(1152))

        assertTrue(rowsMatchNarrowLayout("focused"))
        assertFalse(rowsMatchNarrowLayout("compact"))
        assertFalse(rowsMatchNarrowLayout("comfortable"))
        assertFalse(rowsMatchNarrowLayout("vertical"))
        assertFalse(rowsMatchNarrowLayout("bogus"))
    }

    @Test fun avatarVisibilityFollowsMobileNarrowAndSelectionRules() {
        assertTrue(rowsMatchAvatarVisible(mobile = false, narrow = false, showMobileAvatars = false, selectionMode = false))
        assertFalse(rowsMatchAvatarVisible(mobile = false, narrow = true, showMobileAvatars = true, selectionMode = false))
        assertTrue(rowsMatchAvatarVisible(mobile = true, narrow = false, showMobileAvatars = true, selectionMode = false))
        assertFalse(rowsMatchAvatarVisible(mobile = true, narrow = false, showMobileAvatars = false, selectionMode = false))
        assertTrue(rowsMatchAvatarVisible(mobile = true, narrow = false, showMobileAvatars = false, selectionMode = true))
        assertTrue(rowsMatchAvatarVisible(mobile = false, narrow = true, showMobileAvatars = false, selectionMode = true))
    }

    @Test fun rowPaddingAndMenuMatchWebLayoutPresets() {
        assertEquals(10, rowsMatchRowPaddingY("comfortable"))
        assertEquals(8, rowsMatchRowPaddingY("compact"))
        assertEquals(8, rowsMatchRowPaddingY("focused"))
        assertEquals(13, rowsMatchRowPaddingY("wide"))
        assertEquals(13, rowsMatchRowPaddingY("list"))
        assertEquals(9, rowsMatchRowPaddingY("vertical"))
        assertEquals(10, rowsMatchRowPaddingY("unknown"))

        assertEquals(16, rowsMatchRowPaddingEnd("comfortable"))
        assertEquals(12, rowsMatchRowPaddingEnd("compact"))
        assertEquals(10, rowsMatchRowPaddingEnd("focused"))
        assertEquals(16, rowsMatchRowPaddingEnd("wide"))
        assertEquals(20, rowsMatchRowPaddingEnd("list"))
        assertEquals(14, rowsMatchRowPaddingEnd("vertical"))
        assertEquals(16, rowsMatchRowPaddingEnd("unknown"))

        assertEquals(24, rowsMatchRowPaddingStart(showAvatar = true))
        assertEquals(40, rowsMatchRowPaddingStart(showAvatar = false))

        assertTrue(rowsMatchMenuVisible(mobile = true, selectionMode = false))
        assertFalse(rowsMatchMenuVisible(mobile = true, selectionMode = true))
        assertFalse(rowsMatchMenuVisible(mobile = false, selectionMode = false))
        assertEquals(40, ROWS_MATCH_INLINE_TARGET)
        assertEquals(48, ROWS_MATCH_AVATAR_SIZE)
    }

    @Test fun snoozeTimeUsesWebRowTimeShapes() {
        val now = Instant.parse("2026-12-29T09:00:00Z")
        val zone = ZoneId.of("UTC")
        val today = rowsMatchSnoozeUntil("2026-12-29T14:30:00Z", clock = "24", locale = Locale.KOREAN, now = now, zone = zone)
        assertEquals("14:30", today)

        val tomorrow = rowsMatchSnoozeUntil("2026-12-30T14:30:00Z", clock = "24", locale = Locale.KOREAN, now = now, zone = zone)
        assertTrue(tomorrow.contains("14:30"))

        val far = rowsMatchSnoozeUntil("2027-01-10T14:30:00Z", clock = "24", locale = Locale.KOREAN, now = now, zone = zone)
        assertTrue(far.contains("1월 10일"))
        assertTrue(far.contains("14:30"))

        assertEquals("", rowsMatchSnoozeUntil("not-a-date", now = now, zone = zone))
    }
}
