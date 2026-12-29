package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class PrefetchHintTest {
    @Test fun onlySpeculativeBodyRequestsHonorServerHints() {
        val path = swipePrefetchPath("message")
        assertNull(prefetchDecline("GET", "/mail/messages/message/body", "never"))
        assertNull(prefetchDecline("POST", path, "never"))
        assertNull(prefetchDecline("GET", "/mail/messages/message/body?original=1", "repair"))
        assertEquals("declined", prefetchDecline("GET", path, "later"))
        assertEquals("declined", prefetchDecline("GET", path, null))
        assertEquals("declined", prefetchDecline("GET", path, "unexpected"))
    }

    @Test fun repairSkipsOneMessageAndNeverStopsOnlyItsOwnAccount() {
        var time = 1000L
        val budget = PrefetchBudget(now = { time })
        val path = swipePrefetchPath("message")
        budget.note("a", checkNotNull(prefetchDecline("GET", path, "repair")))
        assertTrue(budget.take("a"))
        budget.note("a", checkNotNull(prefetchDecline("GET", path, "never")))
        assertFalse(budget.take("a"))
        time += 600000L
        assertFalse(budget.take("a"))
        assertTrue(budget.take("b"))
    }
}
