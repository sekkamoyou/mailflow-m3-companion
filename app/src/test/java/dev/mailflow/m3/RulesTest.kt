package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RulesTest {
    private val sample = RuleForm(name = "Delivery", actions = mapOf("mark_read" to "", "notify" to ""),
        conditions = listOf(RuleCondition("header", "regex", "^foo", "X-List"),
            RuleCondition("read_status", value = "unread"), RuleCondition("has_attachment")),
        logic = "OR", stopProcessing = true)

    @Test fun shapePreservesBackendConditionTypes() {
        val payload = sample.payload()
        assertTrue(payload.isNull("accountId"))
        assertEquals("OR", payload.str("conditionLogic"))
        assertTrue(payload.getBoolean("stopProcessing"))
        val conditions = payload.getJSONArray("conditions").objects()
        assertEquals("X-List", conditions[0].str("headerName"))
        assertEquals("regex", conditions[0].str("operator"))
        assertFalse(conditions[1].has("operator"))
        assertEquals("unread", conditions[1].str("value"))
        assertEquals(1, conditions[2].length())
        assertTrue(payload.getJSONArray("actions").objects().none { it.has("value") })
    }

    @Test fun emptyHeadersAndConditionsAreRejected() {
        listOf(RuleCondition(), RuleCondition("header", value = "text"),
            RuleCondition("read_status", value = "invalid"), RuleCondition("unknown", value = "x")).forEach {
            assertThrows(IllegalArgumentException::class.java) { it.payload() }
        }
        assertThrows(IllegalArgumentException::class.java) { sample.copy(conditions = emptyList()).payload() }
        assertThrows(IllegalArgumentException::class.java) { sample.copy(actions = emptyMap()).payload() }
    }

    @Test fun changingAccountsCannotReuseMoveTargetAndDestinationsAreExclusive() {
        val move = sample.copy(account = "one", actions = mapOf("move" to "team", "star" to ""))
        assertEquals("one", move.payload().str("accountId"))
        assertFalse(move.changeAccount("two").actions.containsKey("move"))
        assertFalse(move.toggleAction("archive", true).actions.containsKey("move"))
        assertEquals(setOf("star", "delete"), move.toggleAction("delete", true).actions.keys)
        assertThrows(IllegalArgumentException::class.java) { move.copy(account = "").payload() }
        assertThrows(IllegalArgumentException::class.java) { move.copy(actions = mapOf("move" to "team", "archive" to "")).payload() }
    }

    @Test fun forwardingAndLabelsCannotSupplyInvalidValues() {
        fun action(key: String, value: String) = sample.copy(actions = mapOf(key to value)).payload()
        listOf("a@test.com,b@other.com", "a@test.com\nBcc: x@test.com", "missing.host", "x@host").forEach {
            assertThrows(IllegalArgumentException::class.java) { action("forward", it) }
        }
        listOf("Inbox", "INbox/child", "a/*", "a/b/", "a//b", "a/..", "a%bc", "a\\b", "x".repeat(101)).forEach {
            assertThrows(IllegalArgumentException::class.java) { action("apply_label", it) }
        }
        assertEquals("team/2026", action("apply_label", " team/2026 ").getJSONArray("actions").getJSONObject(0).str("value"))
        assertThrows(IllegalArgumentException::class.java) { action("set_category", "none") }
    }

    @Test fun sampleRulesCanBeEditedReorderedAndRemoved() {
        val api = RuleSample()
        val first = api.request("POST", "/rules", sample.payload()) as JSONObject
        assertEquals(sample.copy(id = first.id), RuleForm(first))
        val changed = RuleForm(first).copy(enabled = false, name = "Delivery 2")
        val saved = api.request("PUT", "/rules/${first.id}", changed.payload()) as JSONObject
        assertEquals(changed, RuleForm(saved))
        val second = api.request("POST", "/rules", sample.payload()) as JSONObject
        api.request("PATCH", "/rules/reorder", json("ids" to JSONArray(listOf(second.id, first.id))))
        fun ids() = (api.request("GET", "/rules", JSONObject()) as JSONArray).objects().map { it.id }
        assertEquals(listOf(second.id, first.id), ids())
        api.request("DELETE", "/rules/${second.id}", JSONObject())
        assertEquals(listOf(first.id), ids())
    }

    @Test fun domainRulesDoNotOverrideExplicitSenderOrOtherFolders() {
        fun message(id: String, from: String, folder: String = "INBOX") = json(
            "id" to id, "from_email" to from, "folder" to folder, "category" to "primary")
        val rows = listOf(
            message("1", "Team@Studio.invalid"), message("2", "letter@studio.invalid"),
            message("3", "letter@otherstudio.invalid"), message("4", "letter@studio.invalid", "Sent")
        )
        val sample = RuleSample(rows)
        fun assign(scope: String, category: String) {
            sample.request("POST", "/rules/sender-category", json("messageId" to "1", "name" to "sample",
                "scope" to scope, "category" to category))
        }
        assign("sender", "promotion")
        assign("domain", "newsletter")
        assertEquals(listOf("promotion", "newsletter", "primary", "primary"), rows.map { it.str("category") })
        assign("sender", "social")
        assertEquals("social", rows.first().str("category"))
        val rules = (sample.request("GET", "/rules", JSONObject()) as JSONArray).objects()
        assertEquals(2, rules.size)
        assertEquals("@studio.invalid", RuleForm(rules.first()).conditions.single().value)
        assertThrows(IllegalArgumentException::class.java) { ruleSenderValue(json("from_email" to "invalid"), "sender") }
    }

    @Test fun sieveValidatesNamesIncludingUnicodeLengthAndNullableOverrides() {
        assertEquals("필터", sieveName(" 필터 ", emptySet()))
        assertEquals(256, sieveName("🍊".repeat(128), emptySet()).length)
        assertThrows(IllegalArgumentException::class.java) { sieveName("🍊".repeat(129), emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { sieveName("existing", setOf("existing")) }
        assertThrows(IllegalArgumentException::class.java) { sieveName("test\r\nname", emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { sieveSettings("host", "65536") }
        assertThrows(IllegalArgumentException::class.java) { sieveSettings("https://host", "4190") }
        val defaults = sieveSettings("", "")
        assertTrue(defaults.isNull("host"))
        assertTrue(defaults.isNull("port"))
        assertEquals(4190, sieveSettings("filter.example.com", "4190").getInt("port"))
    }

    @Test fun sampleSievePreservesEncodedNameAndActivationAfterRename() {
        val api = RuleSample()
        val base = "/sieve/studio"
        val name = "사용자 + &"
        val script = """require ["fileinto"]; fileinto "Archive";"""
        api.request("PUT", "$base/script", json("name" to name, "content" to script, "activate" to true))
        val result = api.request("GET", "$base/script?name=${encode(name)}", JSONObject()) as JSONObject
        assertEquals(script, result.str("content"))
        val list = api.request("POST", "$base/rename", json("from" to name, "to" to "renamed")) as JSONObject
        assertTrue(list.getJSONArray("scripts").getJSONObject(0).optBoolean("active"))
        api.request("POST", "$base/active", json("name" to null))
        val removed = api.request("DELETE", "$base/script?name=renamed", JSONObject()) as JSONObject
        assertEquals(0, removed.getJSONArray("scripts").length())
    }
}
