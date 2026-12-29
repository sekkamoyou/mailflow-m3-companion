package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class InboxCategoryCountTest {
    @Test fun missingTotalsDoNotClaimAnEmptyInbox() {
        val data = json("counts" to json("primary" to 1))
        assertNull(inboxCategoryCount(data, "primary").totalLabel)
        assertNull(otherCategoriesHaveMail(data, "primary"))
        data.put("totals", JSONObject())
        assertEquals(false, otherCategoriesHaveMail(data, "primary"))
        data.put("totals", json("primary" to 4))
        assertEquals("0", inboxCategoryCount(data, "social").totalLabel)
        assertEquals(true, otherCategoriesHaveMail(data, "social"))
        assertEquals(false, otherCategoriesHaveMail(data, "primary"))
    }

    @Test fun badgeAndTotalHaveIndependentLimits() {
        assertEquals("9999", InboxCategoryCount(9999, 0).totalLabel)
        assertEquals("9999+", InboxCategoryCount(10000, 1).totalLabel)
        assertEquals("", InboxCategoryCount(127, 0).badge)
        assertEquals("99", InboxCategoryCount(127, 99).badge)
        assertEquals("99+", InboxCategoryCount(127, 100).badge)
    }
}
