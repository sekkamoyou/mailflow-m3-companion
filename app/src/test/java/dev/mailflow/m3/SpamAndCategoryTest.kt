package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class SpamAndCategoryTest {
    @Test fun perAccountTrustIsNotResetWhenDisablingAntispam() {
        val account = json("antispam_enabled" to true, "trusted_authserv_id" to "mx.example.com")
        val disabled = spamAccountUpdate(account, false, "")
        assertFalse(disabled.optBoolean("antispam_enabled"))
        assertFalse(disabled.has("trusted_authserv_id"))
        val cleared = spamAccountUpdate(account, true, "")
        assertTrue(cleared.has("trusted_authserv_id"))
        assertTrue(cleared.isNull("trusted_authserv_id"))
        assertEquals("mx2.example.com", spamAccountUpdate(account, true, " MX2.example.com ").str("trusted_authserv_id"))
        assertThrows(IllegalArgumentException::class.java) { spamAccountUpdate(account, true, "mx.example.com header") }
    }

    @Test fun thresholdsUseBackendRangesAndUnits() {
        assertEquals(.85, spamThresholds(85, 95).getDouble("spamThreshold"), 0.0)
        assertEquals(.95, spamThresholds(85, 95).getDouble("autoMoveThreshold"), 0.0)
        assertThrows(IllegalArgumentException::class.java) { spamThresholds(49, 99) }
        assertThrows(IllegalArgumentException::class.java) { spamThresholds(70, 69) }
    }

    @Test fun categoryListsValidateOriginsAndPreserveUrlCase() {
        val sets = setOf("developer_platforms", "social_networks")
        val url = "https://example.org/Path/Names.txt"
        assertEquals(url, categorySource("url", url, "", sets).str("value"))
        assertEquals("example.org", categorySource("manual", " EXAMPLE.org ", "", sets).str("value"))
        assertEquals("social_networks", categorySource("builtin", "social_networks", "", sets).str("value"))
        assertThrows(IllegalArgumentException::class.java) { categorySource("builtin", "other", "", sets) }
        assertThrows(IllegalArgumentException::class.java) { categorySource("manual", "no-tld", "", sets) }
        assertThrows(IllegalArgumentException::class.java) { categorySource("url", "http://example.org/file", "", sets) }
    }
}
