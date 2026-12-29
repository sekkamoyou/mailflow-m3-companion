package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class A5UILayoutWindowTest {
    @Test fun layoutPresetsUseWebListWidthsAndReserves() {
        assertEquals(210f, mailListIdealWidth("focused", 1000f), 0f)
        assertEquals(300f, mailListIdealWidth("compact", 1000f), 0f)
        assertEquals(560f, mailListIdealWidth("wide", 1000f), 0f)
        assertEquals(360f, mailListIdealWidth("comfortable", 1000f), 0f)
        assertEquals(420f, mailListIdealWidth("vertical", 1000f), 0f)
        assertEquals(360f, mailListIdealWidth("bogus", 1000f), 0f)
        assertEquals(180f..679f, mailListWidthRange(1000f, false, false, false, 0f))
        assertEquals(180f..382f, mailListWidthRange(1000f, false, true, false, 296f))
        assertEquals(180f..631f, mailListWidthRange(1000f, false, true, true, 296f))
        assertEquals(180f..180f, mailListWidthRange(400f, false, false, false, 0f))
        assertEquals(260f..(1000f - 332f), mailListWidthRange(1000f, true, false, false, 0f))
        assertEquals(278f, rightSidebarResizeMax(1000f, 400f), 0f)
        assertEquals(200f, rightSidebarResizeMax(700f, 400f), 0f)
        assertEquals(600f, rightSidebarResizeMax(1400f, 200f), 0f)
    }

    @Test fun detachedWindowGeometryMatchesWebDefaultPositionAndClamps() {
        assertEquals(660f to 720f, detachedWindowDefaultSize(1280f, 800f))
        assertEquals(620f to 340f, detachedWindowDefaultSize(700f, 420f))
        val wide = detachedWindowGeometry(
            autoBounds = true, cascadeIndex = 0, maximized = false,
            availableWidth = 1400f, availableHeight = 900f,
            storedX = 0f, storedY = 0f, storedWidth = 0f, storedHeight = 0f
        )
        assertEquals(DetachedWindowRect(290f, 72f, 660f, 740f), wide)
        val small = detachedWindowGeometry(
            autoBounds = true, cascadeIndex = 2, maximized = false,
            availableWidth = 1280f, availableHeight = 800f,
            storedX = 0f, storedY = 0f, storedWidth = 0f, storedHeight = 0f
        )
        assertEquals(660f, small.width, 0f)
        assertEquals(720f, small.height, 0f)
        assertEquals(286f, small.x, 0f)
        assertEquals(68f, small.y, 0f)
        assertTrue(small.x + small.width <= 1280f)
        assertTrue(small.y + small.height <= 800f)
        assertEquals(
            DetachedWindowRect(0f, 0f, 1280f, 800f),
            detachedWindowGeometry(true, 0, true, 1280f, 800f, 0f, 0f, 0f, 0f)
        )
        val clamped = detachedWindowGeometry(
            autoBounds = false, cascadeIndex = 0, maximized = false,
            availableWidth = 1000f, availableHeight = 700f,
            storedX = 900f, storedY = -50f, storedWidth = 100f, storedHeight = 999f
        )
        assertEquals(DetachedWindowRect(620f, 0f, 380f, 700f), clamped)
        assertEquals(28f, detachedWindowCascadeOffset(1), 0f)
        assertEquals(0f, detachedWindowCascadeOffset(6), 0f)
    }

    @Test fun detachedWindowReadPolicyMatchesWeb() {
        val unread = json("is_read" to false, "unread_count" to 1)
        val read = json("is_read" to true, "unread_count" to 0)
        val threadRead = json("is_read" to true, "unread_count" to 2)
        assertEquals(WindowReadAction.IMMEDIATE, windowReadAction(json(), unread, false))
        assertEquals(WindowReadAction.NONE, windowReadAction(json("markReadBehavior" to "manual"), unread, false))
        assertEquals(WindowReadAction.DELAY, windowReadAction(json("markReadBehavior" to "delay"), unread, false))
        assertEquals(WindowReadAction.NONE, windowReadAction(json(), read, false))
        assertEquals(WindowReadAction.NONE, windowReadAction(json(), read, true))
        assertEquals(WindowReadAction.IMMEDIATE, windowReadAction(json(), threadRead, true))
    }
}
