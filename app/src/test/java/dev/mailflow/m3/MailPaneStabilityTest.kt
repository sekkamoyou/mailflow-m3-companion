package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class MailPaneStabilityTest {
    @Test fun stackedPanesShareTheSpaceLeftByTheKeyboard() {
        fun range(height: Float) = mailListWidthRange(height, true, false, false, 0f)
        assertEquals(260f..468f, range(800f))
        assertEquals(260f, range(592f).start, .001f)
        for (height in listOf(480f, 312f, 228f, 100f)) {
            val sizes = range(height)
            assertTrue(sizes.start > 0)
            assertTrue(sizes.endInclusive < height / 2)
            assertEquals(sizes.start, sizes.endInclusive, .001f)
        }
        assertEquals(0f..0f, range(0f))
    }

    @Test fun separatingHingeTakesPriorityAcrossThePinnedSidebarBoundary() {
        for (width in listOf(1199f, 1200f, 1340f)) {
            val vertical = paneBoundary(Split.SIDE, 660, 680, 0, 1f, width)
            assertNotNull(vertical)
            val ordinary = shellMetrics(width, 840f, null)
            assertEquals(width >= 1200f, ordinary.fixedLeft)
            assertEquals(ShellMetrics(false, false, false), shellMetrics(width, 840f, vertical))
        }
    }
}
