package dev.mailflow.m3

import androidx.compose.ui.geometry.Rect
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class A5RURulesTest {
    private fun rule(id: String, name: String, account: String? = null) = json(
        "id" to id, "name" to name, "account_id" to account,
        "conditions" to JSONArray().put(json("field" to "from", "operator" to "contains", "value" to "x")),
        "actions" to JSONArray().put(json("type" to "star"))
    )

    @Test fun regexIsRejectedOnSaveUnlessTheConditionIsHeader() {
        listOf("from", "to", "subject", "body").forEach { field ->
            assertThrows(IllegalArgumentException::class.java) {
                RuleCondition(field, "regex", "^safe$", "").payload()
            }
        }
        val header = RuleCondition("header", "regex", "^List-", "X-List").payload()
        assertEquals("regex", header.str("operator"))
        assertEquals("X-List", header.str("headerName"))
        assertTrue(RuleCondition("from", "contains", "studio").payload().str("operator") == "contains")
        listOf("(a+)+", "[unterminated").forEach { pattern ->
            assertThrows(IllegalArgumentException::class.java) {
                RuleCondition("header", "regex", pattern, "X-List").payload()
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            RuleCondition("header", "regex", "^List-", "").payload()
        }
        assertThrows(IllegalArgumentException::class.java) {
            RuleCondition("header", "regex", "^List-", "X-List\r\nBcc: x").payload()
        }
    }

    @Test fun standardFieldsAndOperatorsRoundTrip() {
        listOf("from", "to", "subject", "body").forEach { field ->
            listOf("contains", "not_contains", "equals", "starts_with", "ends_with").forEach { operator ->
                val payload = RuleCondition(field, operator, "value").payload()
                assertEquals(field, payload.str("field"))
                assertEquals(operator, payload.str("operator"))
                assertEquals("value", payload.str("value"))
            }
        }
    }

    @Test fun everyRuleActionEncodesItsPayloadAndDestinationsStayExclusive() {
        fun action(type: String, value: String, account: String = "") = RuleForm(
            name = "Rule", account = account,
            conditions = listOf(RuleCondition("subject", "contains", "x")),
            actions = mapOf(type to value)
        ).payload().getJSONArray("actions").getJSONObject(0)
        listOf("mark_read", "star", "notify", "archive", "delete").forEach { type ->
            val encoded = action(type, "")
            assertEquals(type, encoded.str("type"))
            assertFalse(encoded.has("value"))
        }
        assertEquals("primary", action("set_category", "primary").str("value"))
        assertEquals("Receipts/2026", action("apply_label", "Receipts/2026").str("value"))
        assertEquals("alert@example.org", action("forward", "alert@example.org").str("value"))
        assertEquals("Team", action("move", "Team", "acct").str("value"))
        val pairs = listOf(
            mapOf("move" to "Team", "archive" to ""),
            mapOf("move" to "Team", "delete" to ""),
            mapOf("archive" to "", "delete" to "")
        )
        pairs.forEach { actions ->
            assertThrows(IllegalArgumentException::class.java) {
                RuleForm(name = "Rule", account = "acct",
                    conditions = listOf(RuleCondition("from", "contains", "x")), actions = actions).payload()
            }
        }
    }

    @Test fun webhookErrorsMapDeliveryBlockedTimeoutAndSessionReasons() {
        assertTrue(webhookErrorText("Delivery timed out").contains("시간이 초과"))
        assertTrue(webhookErrorText("Destination blocked by network policy").contains("네트워크 정책"))
        assertTrue(webhookErrorText("Delivery failed").contains("전송하지 못했습니다"))
        assertTrue(webhookErrorText("Session authentication required").contains("세션이 만료"))
        assertTrue(webhookErrorText("Admin access required").contains("관리자 권한"))
        assertTrue(webhookErrorText(ApiError(502, json("error" to "Delivery failed", "skipped" to "unavailable")))
            .contains("일시적으로"))
        assertTrue(webhookErrorText("Endpoint returned HTTP 500").contains("HTTP 500"))
    }

    @Test fun storedRulesKeepFirstDestinationAndDropMoveWithoutAccount() {
        val row = rule("r1", "Stored").put("actions", JSONArray()
            .put(json("type" to "move", "value" to "Team"))
            .put(json("type" to "archive"))
            .put(json("type" to "move", "value" to "Other"))
            .put(json("type" to "star")))
        val allAccounts = RuleForm(row)
        assertFalse(allAccounts.actions.containsKey("move"))
        assertFalse(allAccounts.actions.containsKey("archive"))
        assertEquals(setOf("star"), allAccounts.actions.keys)
        val scoped = RuleForm(row.with("account_id", "acct"))
        assertEquals(mapOf("move" to "Team", "star" to ""), scoped.actions)
        val archived = RuleForm(row.with("account_id", null).put("actions", JSONArray()
            .put(json("type" to "archive")).put(json("type" to "delete")).put(json("type" to "star"))))
        assertEquals(mapOf("archive" to "", "star" to ""), archived.actions)
    }

    @Test fun ruleReorderHelpersAndDragStateComputeBeforeAndAfterTarget() {
        assertEquals(listOf("b", "a", "c"), ruleReorderIds(listOf("a", "b", "c"), "a", "b", true))
        assertEquals(listOf("c", "a", "b"), ruleReorderIds(listOf("a", "b", "c"), "c", "a", false))
        assertNull(ruleReorderIds(listOf("a", "b"), "a", "a", false))
        assertNull(ruleReorderIds(listOf("a", "b"), "missing", "b", false))

        val rules = listOf(rule("a", "A"), rule("b", "B"), rule("c", "C"))
        assertEquals(listOf("b", "c", "a"), reorderedRules(rules, 0, 2).map { it.id })
        assertEquals(listOf("a", "b", "c"), reorderedRules(rules, 0, 0).map { it.id })
        assertEquals(listOf("a", "b", "c"), reorderedRules(rules, -1, 1).map { it.id })
        assertEquals(listOf("b", "a", "c"), ruleMovedByIds(rules, listOf("b", "a", "c")).map { it.id })

        val drag = RuleDragState()
        drag.order = listOf("a", "b", "c")
        drag.bounds["a"] = Rect(0f, 0f, 100f, 100f)
        drag.bounds["b"] = Rect(0f, 100f, 100f, 200f)
        drag.bounds["c"] = Rect(0f, 200f, 100f, 300f)
        drag.start("a", 50f)
        drag.move(10f)
        assertNull(drag.dropTarget)
        drag.move(60f)
        assertEquals("b" to false, drag.dropTarget)
        drag.move(60f)
        assertEquals("b" to true, drag.dropTarget)
        drag.move(70f)
        assertEquals("c" to false, drag.dropTarget)
        drag.clear()
        assertNull(drag.dragId)
        assertNull(drag.dropTarget)
    }

    @Test fun cleanupKeywordsHideZeroCountsAndSpamVerdictsUseUserLabels() {
        val report = json("tier2Keywords" to JSONArray(listOf(
            json("keyword" to "sale", "count" to 3),
            json("keyword" to "deal", "count" to 0)
        )))
        assertEquals(listOf("sale"), cleanupKeywords(report).map { it.str("keyword") })
        assertEquals("불확실", spamVerdictText("unsure"))
        assertEquals("불확실", spamVerdictText("uncertain"))
        assertEquals("스팸", spamVerdictText("spam"))
        assertEquals("정상 메일", spamVerdictText("ham"))
        assertEquals("판정 기록 없음", spamVerdictText(""))
        assertEquals("custom", spamVerdictText("custom"))
    }

    @Test fun sampleCoversSpamCategoryWebhookAndSieveEndpointsForDemoParity() {
        val sample = RuleSample()
        assertEquals(0.85, (sample.request("GET", "/spam/thresholds", JSONObject()) as JSONObject)
            .getDouble("spamThreshold"), 0.0)
        val updated = sample.request("PATCH", "/spam/thresholds",
            json("spamThreshold" to 0.8, "autoMoveThreshold" to 0.9)) as JSONObject
        assertEquals(0.8, updated.getDouble("spamThreshold"), 0.0)
        assertEquals(0.9, updated.getDouble("autoMoveThreshold"), 0.0)
        assertEquals(120, (sample.request("PATCH", "/spam/decay-threshold",
            json("decayThresholdDays" to 120)) as JSONObject).getInt("decayThresholdDays"))
        assertEquals(120, (sample.request("GET", "/spam/decay-threshold", JSONObject()) as JSONObject)
            .getInt("decayThresholdDays"))
        assertTrue((sample.request("POST", "/spam/retrain-now", JSONObject()) as JSONObject).optBoolean("ok"))
        assertEquals(0, (sample.request("GET", "/spam/authserv-ids?accountId=acct", JSONObject()) as JSONObject)
            .optInt("analyzed"))

        sample.request("POST", "/categories/sources",
            json("sourceType" to "manual", "value" to "example.org"))
        val sources = (sample.request("GET", "/categories/sources", JSONObject()) as JSONObject)
            .getJSONArray("sources").objects()
        val id = sources.single().id
        assertTrue((sample.request("POST", "/categories/sources/$id/refresh", JSONObject()) as JSONObject)
            .optBoolean("ok"))
        assertTrue((sample.request("POST", "/categories/recategorize/acct", JSONObject()) as JSONObject)
            .optBoolean("ok"))

        val saved = sample.request("PUT", "/webhooks", json("enabled" to true, "format" to "ntfy",
            "url" to "https://example.org/topic", "token" to "secret", "includeSender" to true)) as JSONObject
        assertTrue(saved.optBoolean("tokenConfigured"))
        assertTrue(saved.optBoolean("urlConfigured"))
        assertFalse(saved.toString().contains("secret"))
        val removed = sample.request("DELETE", "/webhooks", JSONObject()) as JSONObject
        assertFalse(removed.optBoolean("tokenConfigured"))
        assertFalse(removed.optBoolean("urlConfigured"))
        val policy = sample.request("PUT", "/webhooks/admin",
            json("enabled" to false, "allowedOrigins" to JSONArray().put("https://alerts.example.org"))) as JSONObject
        assertFalse(policy.optBoolean("enabled"))
        assertEquals(1, policy.getJSONArray("allowedOrigins").length())

        val base = "/sieve/studio"
        sample.request("PUT", "$base/script", json("name" to "main", "content" to "keep;", "activate" to true))
        val status = sample.request("GET", base, JSONObject()) as JSONObject
        assertTrue(status.optBoolean("available"))
        assertEquals("main", status.getJSONArray("scripts").getJSONObject(0).str("name"))
        assertTrue((sample.request("POST", "$base/check", json("content" to "keep;")) as JSONObject).optBoolean("ok"))
        val settings = sample.request("PUT", "$base/settings",
            json("host" to "sieve.example.org", "port" to 4190)) as JSONObject
        assertEquals("sieve.example.org", settings.getJSONObject("settings").str("host"))
    }
}
