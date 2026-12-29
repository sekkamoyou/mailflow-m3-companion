package dev.mailflow.m3

import androidx.compose.ui.graphics.Color
import org.junit.Assert.*
import org.junit.Test

class ShellMatchUiTest {
    @Test fun desktopBreakpointsFollowWebMaterialShell() {
        assertEquals(ShellMetrics(false, false, false), shellMetrics(839f, 800f, null))
        assertEquals(ShellMetrics(true, false, true), shellMetrics(840f, 480f, null))
        assertEquals(ShellMetrics(true, false, true), shellMetrics(1199f, 900f, null))
        assertEquals(ShellMetrics(true, true, false), shellMetrics(1200f, 480f, null))
        assertEquals(ShellMetrics(false, false, false), shellMetrics(1300f, 479f, null))
    }

    @Test fun separatingFoldTakesPrecedenceOverDesktopWidth() {
        val fold = PaneBoundary(Split.SIDE, 400f, 8f)
        assertEquals(ShellMetrics(false, false, false), shellMetrics(1340f, 880f, fold))
    }

    @Test fun headerBrandColumnTracksPinnedSidebarWidth() {
        assertEquals(280f, shellHeaderBrandWidth(true, false, 240f, 400f), 0f)
        assertEquals(320f, shellHeaderBrandWidth(true, false, 320f, 400f), 0f)
        assertEquals(80f, shellHeaderBrandWidth(true, true, 320f, 400f), 0f)
        assertEquals(80f, shellHeaderBrandWidth(false, false, 320f, 400f), 0f)
    }

    @Test fun accountMarkColorMatchesWebHexContract() {
        assertEquals(Color(0xff6750a4), shellAccountColor("#6750a4"))
        assertEquals(Color(0xff146c2e), shellAccountColor(" #146C2E "))
        assertNull(shellAccountColor("6750a4"))
        assertNull(shellAccountColor("#gggggg"))
        assertNull(shellAccountColor("#1234567"))
    }
}
