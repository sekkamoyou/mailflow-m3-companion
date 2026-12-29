package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

/** The sample server only edits in-memory settings. It cannot contact external services. */
internal class RuleSample(private val rows: List<JSONObject> = emptyList()) {
    private var sequence = 0
    private val rules = mutableListOf<JSONObject>()
    private val sources = mutableListOf<JSONObject>()
    private val blocked = mutableListOf<JSONObject>()
    private val spam = json("masterEnabled" to false, "trainingRecords" to 0, "maturity" to "insufficient",
        "decayThresholdDays" to 90)
    private var webhook = json("available" to true, "format" to "generic", "linkAvailable" to true)
    private var active: String? = null
    private val scripts = linkedMapOf<String, String>()

    fun handles(path: String) = path.substringBefore('?').split('/').getOrNull(1) in
        setOf("rules", "spam", "block-list", "categories", "sieve", "webhooks")

    fun request(method: String, path: String, data: JSONObject): Any {
        val route = path.substringBefore('?')
        val id = route.substringAfterLast('/')
        val ok = json("ok" to true)
        when {
            route == "/rules" && method == "GET" -> return JSONArray(rules)
            route == "/rules/sender-category" -> return classifySender(data)
            route == "/rules/reorder" -> {
                val order = data.getJSONArray("ids")
                val indices = (0 until order.length()).map { order.getString(it) }
                rules.sortBy { indices.indexOf(it.id) }
                return ok
            }
            route.startsWith("/rules") && method == "DELETE" -> rules.removeAll { it.id == id }
            route.startsWith("/rules") && data.has("conditions") -> {
                val row = data.with("id", if (method == "POST") (++sequence).toString() else id)
                    .put("account_id", data.opt("accountId")).put("condition_logic", data.str("conditionLogic"))
                    .put("stop_processing", data.optBoolean("stopProcessing"))
                if (method == "POST") rules.add(row) else rules[rules.indexOfFirst { it.id == id }] = row
                return row
            }
            route == "/block-list" && method == "GET" -> return JSONArray(blocked)
            route == "/block-list" -> {
                val email = data.str("emailAddress")
                if (blocked.none { it.str("email_address") == email }) {
                    blocked.add(json("id" to (++sequence).toString(), "email_address" to email))
                }
            }
            route.startsWith("/block-list/") -> blocked.removeAll { it.id == id }
            route == "/spam/status" || route == "/spam/decay-threshold" && method == "GET" -> return JSONObject(spam.toString())
            route == "/spam/enable" -> spam.put("masterEnabled", data.getBoolean("enabled"))
            route == "/spam/thresholds" -> return json("spamThreshold" to .85, "autoMoveThreshold" to .95)
            route == "/spam/decay-threshold" -> spam.put("decayThresholdDays", data.optInt("decayThresholdDays"))
            route == "/spam/deletions" -> return JSONArray()
            route == "/spam/explain" -> return json("verdict" to "ham", "method" to "rules", "rulesScore" to 0)
            route == "/categories/sources" && method == "GET" -> return json("sources" to JSONArray(sources),
                "builtinSets" to JSONArray(listOf("social_networks", "developer_platforms")))
            route == "/categories/sources" -> {
                val source = sources.find { it.str("value") == data.str("value") }
                if (source != null) source.put("enabled", true)
                else sources.add(data.with("id", (++sequence).toString()).put("source_type", data.str("sourceType")).put("enabled", true))
            }
            route.startsWith("/categories/sources/") && method == "DELETE" -> sources.removeAll { it.id == id }
            route.startsWith("/categories/sources/") && method == "PATCH" ->
                sources.find { it.id == id }?.put("enabled", data.optBoolean("enabled"))
            route == "/webhooks" -> {
                if (method != "GET") {
                    webhook = json("available" to true, "linkAvailable" to true, "enabled" to data.optBoolean("enabled"),
                        "format" to data.str("format").ifBlank { "generic" }, "includeSubject" to data.optBoolean("includeSubject"),
                        "includeSender" to data.optBoolean("includeSender"), "includeLink" to data.optBoolean("includeLink"),
                        "urlConfigured" to (method != "DELETE" && (data.has("url") || webhook.optBoolean("urlConfigured"))))
                }
                return webhook
            }
            route.startsWith("/sieve/") -> {
                val name = data.str("name").ifEmpty { URLDecoder.decode(path.substringAfter("?name=", ""), "UTF-8") }
                when (id) {
                    "active" -> active = name.ifBlank { null }
                    "rename" -> {
                        val from = data.str("from")
                        val to = data.str("to")
                        scripts[to] = scripts.remove(from).orEmpty()
                        if (active == from) active = to
                    }
                    "script" -> when (method) {
                        "GET" -> return json("name" to name, "content" to scripts[name].orEmpty())
                        "DELETE" -> scripts.remove(name)
                        "PUT" -> {
                            scripts[name] = data.str("content")
                            if (data.optBoolean("activate")) active = name
                        }
                    }
                }
                return ok.put("available", true).put("settings", JSONObject())
                    .put("scripts", JSONArray(scripts.keys.map { json("name" to it, "active" to (it == active)) }))
            }
            else -> error(tr("체험 모드에서는 서버 작업을 실행할 수 없습니다."))
        }
        return ok
    }

    private fun classifySender(data: JSONObject): JSONObject {
        val source = rows.first { it.id == data.str("messageId") }
        val domain = data.str("scope") == "domain"
        val value = ruleSenderValue(source, data.str("scope"))
        val operator = if (domain) "ends_with" else "equals"
        val condition = RuleCondition("from", operator, value)
        val category = data.str("category")
        val exactRules = rules.map { RuleForm(it) }.filter { rule ->
            rule.account.isEmpty() && rule.actions.keys == setOf("set_category") &&
                rule.conditions.singleOrNull()?.field == "from"
        }
        val existing = exactRules.find { it.conditions.single() == condition }
        val rule = RuleForm(name = data.str("name"), conditions = listOf(condition), actions = mapOf("set_category" to category))
        val saved = if (existing != null) request("PUT", "/rules/${existing.id}", rule.payload())
            else request("POST", "/rules", rule.payload())
        if (existing == null && domain) rules.add(0, rules.removeAt(rules.lastIndex))
        val matches = rows.filter { row ->
            val email = row.str("from_email").lowercase()
            row.str("folder") == "INBOX" && if (domain) email.endsWith(value) &&
                exactRules.none { it.enabled && it.conditions.single() == RuleCondition("from", "equals", email) }
            else email == value
        }
        matches.forEach { it.put("category", category) }
        return json("ok" to true, "ruleId" to (saved as JSONObject).id, "updated" to matches.size, "value" to value)
    }
}
