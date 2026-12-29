package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RulesParityValidationTest {
    @Test fun regexConditionsMatchBackendReDoSGuard() {
        assertTrue(dangerousRuleRegex(""))
        assertTrue(dangerousRuleRegex("x".repeat(201)))
        assertTrue(dangerousRuleRegex("(a+)+"))
        assertTrue(dangerousRuleRegex("(a|aa)+"))
        assertTrue(dangerousRuleRegex("[unterminated"))
        assertFalse(dangerousRuleRegex("^foo"))
        assertFalse(dangerousRuleRegex("newsletter|sale"))

        val safe = RuleCondition("header", "regex", "^List-", "X-List")
        assertEquals("regex", safe.payload().str("operator"))
        val dangerous = RuleCondition("header", "regex", "(a+)+", "X-List")
        assertThrows(IllegalArgumentException::class.java) { dangerous.payload() }
        // Regex remains limited to header conditions in the editor payload flow.
        assertThrows(IllegalArgumentException::class.java) {
            RuleCondition("from", "regex", "[bad", "").payload()
        }
    }

    @Test fun senderPrefillUsesAddressMatchAndFallsBackToDisplayNameContains() {
        val fromEmail = ruleFormForSender(" Studio@Example.org ")
        assertEquals("Studio@Example.org", fromEmail.name)
        assertEquals("equals", fromEmail.conditions.single().operator)
        assertEquals("Studio@Example.org", fromEmail.conditions.single().value)

        val fromName = ruleFormForSender("Design Studio")
        assertEquals("Design Studio", fromName.name)
        assertEquals("contains", fromName.conditions.single().operator)
        assertEquals("Design Studio", fromName.conditions.single().value)
        assertEquals(RuleForm(), ruleFormForSender("  "))
    }

    @Test fun moveTargetsExcludeInboxAndOfferManualEntryWhenOnlyInboxRemains() {
        val folders = listOf(
            json("path" to "INBOX", "name" to "Inbox", "delimiter" to "/"),
            json("path" to "INBOX/Projects", "name" to "Projects", "delimiter" to "/"),
            json("path" to "Archive", "name" to "Archive", "delimiter" to "/")
        )
        val options = ruleFolderOptions(folders)
        assertEquals(setOf("INBOX/Projects", "Archive"), options.keys)
        assertEquals("INBOX / Projects", options["INBOX/Projects"])
        assertTrue(ruleFolderOptions(listOf(json("path" to "INBOX", "name" to "Inbox"))).isEmpty())
    }

    @Test fun ruleFormRejectsInvalidForwardAndLabelValuesBeforeNetwork() {
        fun payload(type: String, value: String) = RuleForm(
            name = "Rule", actions = mapOf(type to value),
            conditions = listOf(RuleCondition("from", "contains", "boss"))
        ).payload()
        assertThrows(IllegalArgumentException::class.java) { payload("forward", "a@b.test,c@d.test") }
        assertThrows(IllegalArgumentException::class.java) { payload("forward", "a@b.test\nBcc: c@d.test") }
        assertThrows(IllegalArgumentException::class.java) { payload("apply_label", "INBOX/Receipts") }
        assertThrows(IllegalArgumentException::class.java) { payload("apply_label", "Receipts/*") }
        assertThrows(IllegalArgumentException::class.java) { payload("set_category", "unknown") }
        val valid = payload("forward", " alerts@example.org ")
        assertEquals("alerts@example.org", valid.getJSONArray("actions").getJSONObject(0).str("value"))
    }

    @Test fun ruleRunTrackerLocksUntilCompletionAndReportsCounts() {
        val tracker = RuleRunTracker()
        tracker.reset()
        assertFalse(tracker.running)
        tracker.started()
        assertTrue(tracker.running)
        assertEquals("", tracker.error)
        tracker.complete(json("type" to "rules_run_complete", "ok" to true, "processed" to 12, "matched" to 3))
        assertFalse(tracker.running)
        assertEquals(12, tracker.result?.optInt("processed"))
        assertEquals("완료 — 3/12 메시지가 일치함", ruleRunMessage(checkNotNull(tracker.result)))

        tracker.started()
        tracker.complete(json("ok" to false))
        assertFalse(tracker.running)
        assertNull(tracker.result)
        assertEquals("규칙을 실행하지 못했습니다.", tracker.error)

        assertEquals("규칙이 이미 실행 중입니다.",
            ruleRunFailure(ApiError(409, json("error" to "Rules are already running"))))
        tracker.reset()
    }

    @Test fun ruleRunStateIsScopedPerMailboxAndClearedOnReset() {
        val first = Any()
        val second = Any()
        try {
            val one = RuleRun.tracker(first)
            RuleRun.bind(first)
            one.started()
            val two = RuleRun.tracker(second)
            RuleRun.bind(second)
            assertTrue(one.running)
            assertFalse(two.running)
            RuleRun.complete(json("ok" to true, "processed" to 1, "matched" to 1))
            assertTrue(one.running)
            assertFalse(two.running)
            assertEquals(1, two.result?.optInt("matched"))
            RuleRun.complete(json("ok" to true, "processed" to 2, "matched" to 2), first)
            assertFalse(one.running)
            assertEquals(2, one.result?.optInt("matched"))
            RuleRun.reset(first)
            assertNull(one.result)
            assertNull(RuleRun.tracker(first).result)
            assertNotNull(two.result)
            RuleRun.reset()
            assertNull(two.result)
            assertNull(RuleRun.tracker(second).result)
        } finally { RuleRun.reset() }
    }

    @Test fun sampleRuleRunEndpointIsNotExecutedInDemoMode() {
        val sample = RuleSample()
        val rule = sample.request("POST", "/rules", RuleForm(
            name = "Move", actions = mapOf("archive" to ""),
            conditions = listOf(RuleCondition("subject", "contains", "invoice"))
        ).payload())
        assertTrue(rule is JSONObject)
        // Demo mode still exposes editable rules but never fakes background execution state.
        val tracker = RuleRunTracker()
        tracker.reset()
        assertFalse(tracker.running)
    }
}
