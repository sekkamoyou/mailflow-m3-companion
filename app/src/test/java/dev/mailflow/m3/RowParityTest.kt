package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RowParityTest {
    private fun row(id: String, extra: JSONObject.() -> Unit = {}) =
        json("id" to id, "account_id" to "a", "folder" to "INBOX", "from_email" to "sender@example.invalid").apply(extra)

    private fun rows(count: Int) = (0 until count).map { row("r$it") }

    @Test fun hoverActionSetSanitizesToCanonicalOrderAndDefaults() {
        assertEquals(listOf("markRead", "star", "delete", "move"), hoverActionSet(JSONObject()))
        assertEquals(emptyList<String>(), hoverActionSet(json("hoverActionSet" to JSONArray())))
        assertEquals(listOf("markRead", "star", "move"),
            sanitizeHoverActionSet(listOf("move", "unknown", "star", "markRead", "star")))
        assertEquals(listOf("archive", "snooze", "delete"),
            sanitizeHoverActionSet(JSONArray().put("delete").put("bogus").put("snooze").put("archive")))
        // Web sanitizeHoverActionSet(null) yields [] because Array.isArray(null) is false;
        // missing/corrupt stored prefs fall back to the default set in hoverActionSet().
        assertEquals(emptyList<String>(), sanitizeHoverActionSet(null))
        assertEquals(DEFAULT_HOVER_ACTION_KEYS, hoverActionSet(json("hoverActionSet" to "bogus")))
        assertEquals(listOf("star"), hoverActionSet(json("hoverActionSet" to JSONArray().put("star"))))
        assertTrue(hoverQuickActionsEnabled(JSONObject()))
        assertFalse(hoverQuickActionsEnabled(json("hoverQuickActions" to false)))
        assertTrue(hoverActionLabel("markRead").isNotBlank())
        assertTrue(hoverActionLabel("move").isNotBlank())
    }

    @Test fun swipeDefaultsAndValuesMatchWeb() {
        val defaults = rowSwipeActions(JSONObject())
        assertEquals("archive", defaults.left)
        assertEquals("markRead", defaults.right)
        val custom = rowSwipeActions(json("swipeActions" to json("left" to "star", "right" to "disabled")))
        assertEquals("star", custom.left)
        assertEquals("disabled", custom.right)
        val partial = rowSwipeActions(json("swipeActions" to json("left" to "reply")))
        assertEquals("reply", partial.left)
        assertEquals("markRead", partial.right)
        val blank = rowSwipeActions(json("swipeActions" to json("left" to "", "right" to "")))
        assertEquals("archive", blank.left)
        assertEquals("markRead", blank.right)

        val unread = row("u") { put("is_read", false) }
        assertTrue(rowUnread(unread, false))
        assertFalse(rowUnread(unread.put("unread_count", 0), true))
        assertTrue(rowUnread(unread.put("unread_count", 2), true))
        val threadNoCount = row("t") { put("is_read", true) }
        assertFalse(rowUnread(threadNoCount, true))

        val unstarred = row("s")
        assertFalse(rowStarred(unstarred))
        assertTrue(rowStarToggle(unstarred))
        val others = row("o") { put("others_starred", true) }
        assertTrue(rowStarred(others))
        assertFalse(rowStarToggle(others))
        val starred = row("x") { put("is_starred", true) }
        assertTrue(rowStarred(starred))
        assertFalse(rowStarToggle(starred))
    }

    @Test fun senderLabelUsesFromFieldsIncludingSentAndDrafts() {
        val named = row("1") {
            put("from_name", "Design Team")
            put("from_email", "design@example.invalid")
            put("to_addresses", JSONArray().put(json("name" to "Someone Else", "email" to "x@example.invalid")))
            put("folder", "Sent")
        }
        assertEquals("Design Team", rowSenderLabel(named))
        assertEquals("design@example.invalid", rowSenderLabel(named.put("from_name", "")))
        assertTrue(rowSenderLabel(row("2") { put("from_email", "") }).isNotBlank())
        val display = row("3") { put("snippet", "server snippet") }
        assertEquals("server snippet", rowDisplaySnippet(display, "cached"))
        assertEquals("cached", rowDisplaySnippet(display.put("snippet", ""), "cached"))
        assertEquals("", rowDisplaySnippet(display, null))
    }

    @Test fun selectionToggleRespectsLimitAndKeepsMode() {
        val list = rows(4)
        val first = rowSelectionToggle(list, emptySet(), "r1", -1)
        assertEquals(setOf("r1"), first.selection)
        assertEquals(1, first.anchorIndex)
        assertTrue(first.mode)
        assertFalse(first.rejected)
        val second = rowSelectionToggle(list, first.selection, "r3", first.anchorIndex)
        assertEquals(setOf("r1", "r3"), second.selection)
        assertEquals(3, second.anchorIndex)
        val removed = rowSelectionToggle(list, second.selection, "r1", second.anchorIndex)
        assertEquals(setOf("r3"), removed.selection)
        assertTrue(removed.mode)
        val empty = rowSelectionToggle(list, removed.selection, "r3", removed.anchorIndex)
        assertTrue(empty.selection.isEmpty())
        assertTrue(empty.mode)

        val huge = rows(505)
        val all = rowSelectionAll(huge)
        assertEquals(500, all.size)
        assertFalse("r500" in all)
        assertTrue("r499" in all)
        val full = rowSelectionToggle(huge, all, "r500", 0)
        assertTrue(full.rejected)
        assertEquals(all, full.selection)
        val stillCanRemove = rowSelectionToggle(huge, all, "r0", 0)
        assertFalse(stillCanRemove.rejected)
        assertEquals(499, stillCanRemove.selection.size)
    }

    @Test fun rangeAndModifierSelectionMatchWeb() {
        val list = rows(6)
        val base = rowSelectionToggle(list, emptySet(), "r1", -1)
        val range = rowSelectionRange(list, base.selection, "r4", base.anchorIndex)
        assertEquals(setOf("r1", "r2", "r3", "r4"), range.selection)
        assertEquals(4, range.anchorIndex)
        val backwards = rowSelectionRange(list, setOf("r5"), "r2", 4)
        assertEquals(setOf("r5", "r2", "r3", "r4"), backwards.selection)
        assertEquals(2, backwards.anchorIndex)
        val missingAnchor = rowSelectionRange(list, emptySet(), "r3", -1)
        assertEquals(setOf("r3"), missingAnchor.selection)
        val missingClicked = rowSelectionRange(list, setOf("r1"), "missing", 2)
        assertEquals(setOf("r1"), missingClicked.selection)

        val ctrl = rowSelectionModifier(list, "r3", openId = "r0", shift = false)
        assertEquals(setOf("r0", "r3"), ctrl.selection)
        assertEquals(3, ctrl.anchorIndex)
        assertTrue(ctrl.mode)
        val shift = rowSelectionModifier(list, "r3", openId = "r0", shift = true)
        assertEquals(setOf("r0", "r1", "r2", "r3"), shift.selection)
        val shiftUp = rowSelectionModifier(list, "r1", openId = "r4", shift = true)
        assertEquals(setOf("r1", "r2", "r3", "r4"), shiftUp.selection)
        val noOpen = rowSelectionModifier(list, "r2", openId = null, shift = false)
        assertEquals(setOf("r2"), noOpen.selection)
        val noOpenShift = rowSelectionModifier(list, "r2", openId = null, shift = true)
        assertEquals(setOf("r2"), noOpenShift.selection)
        val same = rowSelectionModifier(list, "r2", openId = "r2", shift = false)
        assertEquals(setOf("r2"), same.selection)
        val invalid = rowSelectionModifier(list, "missing", openId = "r0", shift = false)
        assertTrue(invalid.selection.isEmpty())

        val big = rows(510)
        val capped = rowSelectionModifier(big, "r508", openId = "r0", shift = true)
        assertEquals(500, capped.selection.size)
        assertTrue(capped.rejected)
        val rangeCapped = rowSelectionRange(big, emptySet(), "r508", 0)
        assertEquals(500, rangeCapped.selection.size)
        assertTrue(rangeCapped.rejected)
    }

    @Test fun prefetchEligibilityMatchesProviderPolicy() {
        val gmail = json("id" to "g", "oauth_provider" to "google")
        val gmailHost = json("id" to "gh", "imap_host" to "imap.gmail.com")
        val yahoo = json("id" to "y", "imap_host" to "imap.mail.yahoo.com")
        val purely = json("id" to "p", "imap_host" to "imap.purelymail.com")
        val generic = json("id" to "a", "imap_host" to "imap.example.org")
        val message = row("m") { put("account_id", "g") }

        assertEquals(RowPrefetchTarget("g", PREFETCH_PER_MINUTE_GMAIL),
            describeRowPrefetch(message, gmail, false, false, false))
        assertEquals(PREFETCH_PER_MINUTE_GMAIL, describeRowPrefetch(message, gmailHost, false, false, false)?.perMinute)
        assertEquals(PREFETCH_PER_MINUTE, describeRowPrefetch(message, generic, false, false, false)?.perMinute)
        assertNull(describeRowPrefetch(message, yahoo, false, false, false))
        assertNull(describeRowPrefetch(message, purely, false, false, false))
        assertNull(describeRowPrefetch(message, generic, isDraft = true, isOpen = false, bodyCached = false))
        assertNull(describeRowPrefetch(message, generic, isDraft = false, isOpen = true, bodyCached = false))
        assertNull(describeRowPrefetch(message, generic, isDraft = false, isOpen = false, bodyCached = true))
        assertNull(describeRowPrefetch(row("") { }, generic, false, false, false))
    }

    @Test fun prefetchBudgetTokensPausesAndNeverOutcomes() {
        var now = 0L
        val budget = PrefetchBudget({ now })
        assertTrue(budget.take("g", PREFETCH_PER_MINUTE_GMAIL))
        assertTrue(budget.take("g", PREFETCH_PER_MINUTE_GMAIL))
        assertTrue(budget.take("g", PREFETCH_PER_MINUTE_GMAIL))
        assertFalse(budget.take("g", PREFETCH_PER_MINUTE_GMAIL))
        now = 30_000L
        assertTrue(budget.take("g", PREFETCH_PER_MINUTE_GMAIL))
        now = 60_000L
        assertTrue(budget.take("g", PREFETCH_PER_MINUTE_GMAIL))
        assertTrue(budget.take("g", PREFETCH_PER_MINUTE_GMAIL))
        assertTrue(budget.take("g", PREFETCH_PER_MINUTE_GMAIL))
        assertFalse(budget.take("g", PREFETCH_PER_MINUTE_GMAIL)) // burst capped at 3 despite elapsed refill

        now = 100_000L
        budget.note("g", "throttled")
        assertEquals(now + PREFETCH_PAUSE_MS, budget.pausedUntil("g"))
        assertFalse(budget.take("g"))
        now = budget.pausedUntil("g") + 1
        assertTrue(budget.take("g"))
        budget.note("g", "throttled")
        assertEquals(now + PREFETCH_PAUSE_MS * 2, budget.pausedUntil("g"))
        now = budget.pausedUntil("g") + 1
        assertTrue(budget.take("g"))
        budget.note("g", "throttled")
        assertEquals(now + PREFETCH_PAUSE_MS * 4, budget.pausedUntil("g"))
        now = budget.pausedUntil("g") + 1
        assertTrue(budget.take("g"))
        budget.note("g", "ok")
        budget.note("g", "throttled")
        assertEquals(now + PREFETCH_PAUSE_MS, budget.pausedUntil("g"))

        budget.note("d", "declined")
        assertEquals(now + PREFETCH_DECLINED_PAUSE_MS, budget.pausedUntil("d"))
        budget.note("n", "never")
        assertTrue(budget.never("n"))
        assertFalse(budget.take("n"))
        now += 10_000_000L
        assertFalse(budget.take("n"))
        budget.clear()
        assertFalse(budget.never("n"))
        assertEquals(0L, budget.pausedUntil("d"))
        assertTrue(budget.take("n"))
    }

    @Test fun bodyCacheIsBoundedLruAndDropsEmptyBodies() {
        val cache = RowBodyCache(limit = 2, maxChars = 1000)
        cache.put("", json("html" to "<p/>"))
        cache.put("empty", json("html" to "", "text" to ""))
        assertEquals(0, cache.size())
        cache.put("a", json("html" to "<p>a</p>", "text" to "a", "darkCss" to "x"))
        assertEquals(10L, prefetchBodySize(json("html" to "<p>a</p>", "text" to "a", "darkCss" to "x")))
        cache.put("b", json("text" to "b"))
        cache.get("a")
        cache.put("c", json("text" to "c"))
        assertEquals(2, cache.size())
        assertTrue(cache.has("a"))
        assertTrue(cache.has("c"))
        assertFalse(cache.has("b"))
        assertNotNull(cache.get("c"))
        cache.remove("a")
        assertEquals(1, cache.size())
        cache.put("big", json("text" to "x".repeat(2000)))
        assertTrue(cache.has("big"))
        assertTrue(cache.size() <= 1)
        cache.clear()
        assertEquals(0, cache.size())
        assertEquals(0L, cache.chars())
    }
}
