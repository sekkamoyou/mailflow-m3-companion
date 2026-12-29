package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class ComposeWindowTest {
    @Test fun onlyExpandedDisplaysCanUseComposeWindow() {
        assertFalse(composeWindowSupported(839f, 900f))
        assertFalse(composeWindowSupported(1200f, 559f))
        assertFalse(composeWindowSupported(412f, 915f))
        assertFalse(composeWindowSupported(Float.NaN, 900f))
        assertTrue(composeWindowSupported(840f, 560f))
        assertTrue(composeWindowSupported(1280f, 800f))
    }

    @Test fun defaultWindowCentersAndClampsToAvailableDisplay() {
        val rect = defaultComposeWindow(840f, 560f)
        assertEquals(60f, rect.x, 0.01f)
        assertEquals(16f, rect.y, 0.01f)
        assertEquals(720f, rect.width, 0.01f)
        assertEquals(528f, rect.height, 0.01f)
        assertTrue(rect.x >= 16f && rect.y >= 16f)
        assertTrue(rect.x + rect.width <= 840f - 16f + 0.01f)
        assertTrue(rect.y + rect.height <= 560f - 16f + 0.01f)
    }

    @Test fun savedSizeIsRestoredButClampedOnSmallerOrRotatedDisplays() {
        val saved = sanitizeComposeWindowSize(1200f, 900f)
        assertEquals(1200f to 900f, saved)
        val onSmall = defaultComposeWindow(700f, 500f, saved)
        assertEquals(668f, onSmall.width, 0.01f)
        assertEquals(468f, onSmall.height, 0.01f)
        assertTrue(onSmall.x >= 16f && onSmall.y >= 16f)
        assertTrue(onSmall.x + onSmall.width <= 700f - 16f + 0.01f)
        assertTrue(onSmall.y + onSmall.height <= 500f - 16f + 0.01f)

        val rotated = clampComposeWindow(ComposeWindowRect(600f, 400f, 700f, 600f), 560f, 840f)
        assertTrue(rotated.width <= 560f - 32f + 0.01f)
        assertTrue(rotated.height <= 840f - 32f + 0.01f)
        assertTrue(rotated.x >= 0f && rotated.x + rotated.width <= 560f + 0.01f)
        assertTrue(rotated.y >= 0f && rotated.y + rotated.height <= 840f + 0.01f)
    }

    @Test fun movingAndResizingStayInsideAvailableDisplayAndRespectMinimums() {
        val base = defaultComposeWindow(840f, 560f)
        val movedLeft = moveComposeWindow(base, -1000f, -1000f, 840f, 560f)
        assertEquals(16f, movedLeft.x, 0.01f)
        assertEquals(16f, movedLeft.y, 0.01f)
        assertEquals(base.width, movedLeft.width, 0.01f)
        assertEquals(base.height, movedLeft.height, 0.01f)

        val movedRight = moveComposeWindow(base, 2000f, 2000f, 840f, 560f)
        assertEquals(840f - base.width - 16f, movedRight.x, 0.01f)
        assertEquals(560f - base.height - 16f, movedRight.y, 0.01f)

        val tiny = resizeComposeWindow(base, -5000f, -5000f, 840f, 560f)
        assertEquals(COMPOSE_WINDOW_MIN_WIDTH, tiny.width, 0.01f)
        assertEquals(COMPOSE_WINDOW_MIN_HEIGHT, tiny.height, 0.01f)

        val huge = resizeComposeWindow(base, 5000f, 5000f, 840f, 560f)
        assertEquals(840f - 32f, huge.width, 0.01f)
        assertEquals(560f - 32f, huge.height, 0.01f)
        assertTrue(huge.x >= 16f && huge.y >= 16f)
        assertTrue(huge.x + huge.width <= 840f - 16f + 0.01f)
        assertTrue(huge.y + huge.height <= 560f - 16f + 0.01f)
    }

    @Test fun invalidStoredSizesAreIgnored() {
        assertNull(sanitizeComposeWindowSize(Float.NaN, 600f))
        assertNull(sanitizeComposeWindowSize(600f, Float.POSITIVE_INFINITY))
        assertNull(sanitizeComposeWindowSize(0f, 600f))
        assertNull(sanitizeComposeWindowSize(-20f, 600f))
        assertEquals(400f to 360f, sanitizeComposeWindowSize(10f, 10f))
    }

    @Test fun maximizeUsesFullAvailableSurfaceAndRestoreKeepsPreviousRect() {
        val desired = ComposeWindowRect(120f, 60f, 700f, 500f)
        val maximized = ComposeWindowRect(0f, 0f, 840f, 560f)
        assertEquals(840f, maximized.width, 0.01f)
        assertEquals(560f, maximized.height, 0.01f)
        val restored = clampComposeWindow(desired, 840f, 560f)
        assertEquals(120f, restored.x, 0.01f)
        // 500dp tall in 560dp keeps the 16dp bottom margin, so y is clamped to 560-500-16 = 44.
        assertEquals(44f, restored.y, 0.01f)
        assertEquals(700f, restored.width, 0.01f)
        assertEquals(500f, restored.height, 0.01f)
        assertEquals(16f, 560f - (restored.y + restored.height), 0.01f)
    }

    @Test fun clampWithinBoundsPreservesPosition() {
        val within = clampComposeWindow(ComposeWindowRect(120f, 100f, 700f, 500f), 900f, 900f)
        assertEquals(120f, within.x, 0.01f)
        assertEquals(100f, within.y, 0.01f)
        assertEquals(700f, within.width, 0.01f)
        assertEquals(500f, within.height, 0.01f)
    }
}
