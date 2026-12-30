package dev.mailflow.m3

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.*
import org.junit.Test

class SidebarFavoritesTest {
    private val a = json("accountId" to "a", "path" to "Sent", "label" to "Alpha")
    private val hidden = json("accountId" to "disabled", "path" to "Sent", "label" to "Hidden")
    private val b = json("accountId" to "b", "path" to "Sent", "label" to "Beta")
    private val all = listOf(a, hidden, b)
    private val visible = listOf(a, b).map(::inboxFavoriteKey)

    @Test fun moveResolvesVisibleTargetAgainstFullArrayWithoutChangingOtherAccounts() {
        assertEquals(listOf(hidden, b, a), sidebarMoveFavorite(all, visible, visible.first(), 1))
        assertEquals(listOf(b, a, hidden), sidebarMoveFavorite(all, visible, visible.last(), 0))
        assertNull(sidebarMoveFavorite(listOf(a, hidden), visible, visible.first(), 1))
        assertNull(sidebarMoveFavorite(all, visible, inboxFavoriteKey(hidden), 0))
        assertEquals("Hidden", hidden.str("label"))
    }

    @Test fun addAndRemoveAreIdempotentAndScopedToTheWholeKey() {
        assertEquals(listOf(hidden, b), sidebarToggleFavorite(all, "a", "Sent", false))
        assertSame(all, sidebarToggleFavorite(all, "b", "Sent", true))
        val added = sidebarToggleFavorite(all, "b", "Bills", true)
        assertEquals(all, added.take(3))
        assertEquals("Bills", added.last().str("path"))
        assertEquals(all, sidebarToggleFavorite(added, "b", "Bills", false))
    }

    @Test fun favoriteAndTreeDropTargetsDoNotOverwriteEachOther() {
        val drag = InboxDragController()
        drag.register("a", "Sent", Rect(0f, 0f, 100f, 48f), favorite = true)
        drag.register("a", "Sent", Rect(0f, 60f, 100f, 108f))
        drag.start(listOf(a), Offset(4f, 4f))
        assertTrue(drag.hovered!!.favorite)
        drag.move(Offset(4f, 80f))
        assertFalse(drag.hovered!!.favorite)
        drag.unregister("a", "Sent")
        assertNull(drag.hovered)
        drag.move(Offset(4f, 4f))
        assertTrue(drag.hovered!!.favorite)
        drag.unregister("a", "Sent", favorite = true)
        assertNull(drag.hovered)
    }
}
