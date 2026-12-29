package dev.mailflow.m3

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class RulesParitySurfacesTest {
    @Test fun cleanupPercentageAndPlanUseValidatedSnapshots() {
        assertEquals(0, cleanupBloatPercent(0, 5))
        assertEquals(40, cleanupBloatPercent(10, 4))
        assertEquals(33, cleanupBloatPercent(3, 1))
        val previewA = json("accountId" to "acct", "fromEmail" to "A@example.org", "count" to 2,
            "ids" to JSONArray(listOf("m1", "m2")))
        val previewEmpty = json("accountId" to "acct", "fromEmail" to "empty@example.org", "count" to 0,
            "ids" to JSONArray())
        val plan = cleanupPlan("acct", listOf("a@example.org" to previewA, "empty@example.org" to previewEmpty))
        assertEquals(1, plan.size)
        assertEquals("a@example.org", plan.single().fromEmail)
        assertEquals(listOf("m1", "m2"), plan.single().ids)
        assertEquals("Alpha <a@example.org>", cleanupSenderLong(
            json("fromEmail" to "a@example.org", "fromName" to "Alpha")))
        assertEquals("b@example.org", cleanupSenderLong(
            json("fromEmail" to "b@example.org", "fromName" to "")))
        val tampered = json("accountId" to "acct", "fromEmail" to "a@example.org", "count" to 3,
            "ids" to JSONArray(listOf("m1", "m2")))
        assertThrows(IllegalArgumentException::class.java) {
            cleanupPlan("acct", listOf("a@example.org" to tampered))
        }
        // Preview must match the originally requested sender and account, not itself.
        val otherSender = json("accountId" to "acct", "fromEmail" to "b@example.org", "count" to 1,
            "ids" to JSONArray(listOf("m9")))
        assertThrows(IllegalArgumentException::class.java) {
            cleanupPlan("acct", listOf("a@example.org" to otherSender))
        }
        val otherAccount = json("accountId" to "other", "fromEmail" to "a@example.org", "count" to 1,
            "ids" to JSONArray(listOf("m9")))
        assertThrows(IllegalArgumentException::class.java) {
            cleanupPlan("acct", listOf("a@example.org" to otherAccount))
        }
        assertThrows(IllegalArgumentException::class.java) {
            cleanupPlan("acct", listOf("a@example.org" to previewA, "a@example.org" to previewA))
        }
        // Duplicate ids between two different senders must reject the combined plan entirely.
        val repeatedAcross = json("accountId" to "acct", "fromEmail" to "b@example.org", "count" to 1,
            "ids" to JSONArray(listOf("m2")))
        assertThrows(IllegalArgumentException::class.java) {
            cleanupPlan("acct", listOf("a@example.org" to previewA, "b@example.org" to repeatedAcross))
        }
        val repeatedInside = json("accountId" to "acct", "fromEmail" to "a@example.org", "count" to 2,
            "ids" to JSONArray(listOf("m1", "m1")))
        assertThrows(IllegalArgumentException::class.java) {
            cleanupPlan("acct", listOf("a@example.org" to repeatedInside))
        }
        val report = json("tier1Senders" to JSONArray(listOf(json("fromEmail" to "a@example.org"))))
        assertTrue(cleanupSelectionCurrent(report, listOf("A@example.org")))
        assertFalse(cleanupSelectionCurrent(report, listOf("b@example.org")))
        assertFalse(cleanupSelectionCurrent(null, listOf("a@example.org")))
    }

    @Test fun sieveHelpersCoverFixedReasonsExampleDefaultAccountAndShortcut() {
        assertTrue(sieveFixedReason("oauth"))
        assertTrue(sieveFixedReason("not_imap"))
        assertTrue(sieveFixedReason("no_password"))
        assertFalse(sieveFixedReason("connect"))
        assertTrue(sieveReasonText("oauth", "fallback").contains("ManageSieve"))
        assertEquals("custom server failure", sieveReasonText("unknown", "custom server failure"))
        assertTrue(SIEVE_EXAMPLE_SCRIPT.contains("require [\"fileinto\"]"))
        assertTrue(SIEVE_EXAMPLE_SCRIPT.contains("lists.example.org"))
        assertTrue(SIEVE_EXAMPLE_SCRIPT.contains("fileinto \"Lists\""))

        val accounts = listOf(
            json("id" to "oauth", "oauth_provider" to "google"),
            json("id" to "pass1", "oauth_provider" to ""),
            json("id" to "pass2")
        )
        assertEquals("pass1", sieveDefaultAccount(accounts, "oauth"))
        assertEquals("pass2", sieveDefaultAccount(accounts, "pass2"))
        assertEquals("oauth", sieveDefaultAccount(accounts.take(1), "oauth"))

        assertTrue(isSieveSaveShortcut(isKeyS = true, down = true, ctrl = true, meta = false))
        assertTrue(isSieveSaveShortcut(isKeyS = true, down = true, ctrl = false, meta = true))
        assertFalse(isSieveSaveShortcut(isKeyS = true, down = false, ctrl = true, meta = false))
        assertFalse(isSieveSaveShortcut(isKeyS = false, down = true, ctrl = true, meta = false))
    }

    @Test fun webhookExamplesAndErrorsMatchServiceResponses() {
        assertEquals("https://ntfy.example.com/topic", webhookUrlExample("ntfy"))
        assertEquals("https://gotify.example.com/message", webhookUrlExample("gotify"))
        assertNull(webhookUrlExample("generic"))
        assertTrue(webhookErrorText("", "rate_limit").contains("1분"))
        assertTrue(webhookErrorText("", "disabled").contains("비활성화"))
        assertTrue(webhookErrorText("", "unavailable").contains("일시적으로"))
        assertEquals("알림 서비스에서 HTTP 503을 반환했습니다. 주소와 인증 설정을 확인하세요.",
            webhookErrorText("Endpoint returned HTTP 503"))
        assertEquals("관리자가 웹훅을 비활성화했습니다.",
            webhookErrorText("Webhooks are disabled by the administrator"))
        assertEquals("관리자가 웹훅을 비활성화했습니다.",
            webhookErrorText(ApiError(403, json("error" to "Webhooks are disabled by the administrator"))))
        assertEquals("알림이 너무 많습니다. 1분 후 다시 시도하세요.",
            webhookErrorText(ApiError(429, json("skipped" to "rate_limit"))))
        assertTrue(webhookUrlExample("ntfy")!!.startsWith("https://"))
    }

    @Test fun spamBadgeHelpersHideManualOverridesAndShowScore() {
        assertTrue(isAutoSpamMessage(json("spam_verdict" to "spam", "spam_score_ml" to 0.98)))
        assertFalse(isAutoSpamMessage(json("spam_verdict" to "spam", "spam_user_override" to "spam")))
        assertFalse(isAutoSpamMessage(json("spam_verdict" to "spam", "spam_user_override" to "ham")))
        assertFalse(isAutoSpamMessage(json("spam_verdict" to "ham")))
        assertEquals(98, spamScorePercent(json("spam_score_ml" to 0.98)))
        assertEquals(0, spamScorePercent(json("spam_score_ml" to 0.0)))
        assertNull(spamScorePercent(json("spam_score_ml" to null)))
        assertNull(spamScorePercent(json("spam_verdict" to "spam")))
    }

    @Test fun authservUpdateAcceptsSlashAndRejectsBrackets() {
        val account = json("antispam_enabled" to true, "trusted_authserv_id" to "mx.example.com")
        val updated = spamAccountUpdate(account, true, " MX2.example.com/2 ")
        assertEquals("mx2.example.com", updated.str("trusted_authserv_id"))
        assertThrows(IllegalArgumentException::class.java) {
            spamAccountUpdate(account, true, "mx[1].example.com")
        }
        assertThrows(IllegalArgumentException::class.java) {
            spamAccountUpdate(account, true, "x".repeat(256))
        }
    }
}
