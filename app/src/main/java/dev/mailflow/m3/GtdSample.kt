package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** Sample GTD labels live only in this sample mailbox. Never call an external service. */
internal class GtdSample {
    private val labels = mutableMapOf<String, String>()
    private val dates = mutableMapOf<String, MutableMap<String, String>>()

    fun handles(path: String, method: String, body: JSONObject?) =
        path == "/plugins" || path.startsWith("/plugins/") || path.startsWith("/gtd/") ||
            (path.startsWith("/accounts/") && method == "PUT" &&
                (body?.has("gtd_enabled") == true || body?.has("gtd_folders") == true)) ||
            (path.startsWith("/mail/messages/") && method == "DELETE") ||
            path == "/mail/messages/bulk-read" || path == "/mail/messages/bulk-star" ||
            (path == "/block-list" && method == "POST")

    private fun stateFolder(state: String, overrides: JSONObject?): String =
        overrides?.str(state)?.takeIf { it.isNotBlank() } ?: gtdDefaults[state] ?: state

    private fun head(row: JSONObject, state: String, account: JSONObject, folder: String): JSONObject {
        val copy = JSONObject(row.toString())
        val id = copy.id
        if (copy.str("account_id").isBlank()) copy.put("account_id", account.id)
        if (copy.str("message_id").isBlank()) copy.put("message_id", "<$id@sample.invalid>")
        if (copy.str("thread_key").isBlank()) {
            copy.put("thread_key", copy.str("thread_id").ifBlank { copy.str("message_id") })
        }
        copy.put("folder", folder)
        if (copy.str("subject").isBlank()) copy.put("subject", tr("(제목 없음)"))
        if (copy.str("date").isBlank()) copy.put("date", Instant.now().toString())
        if (!copy.has("is_read")) copy.put("is_read", false)
        if (!copy.has("is_starred")) copy.put("is_starred", false)
        if (!copy.has("gist")) copy.put("gist", JSONObject.NULL)
        return copy
    }

    fun request(path: String, method: String, data: JSONObject, rows: List<JSONObject>, account: JSONObject, prefs: JSONObject): Any {
        val active = prefs.optJSONArray("enabledPlugins") ?: JSONArray().put("templates")
        val ids = (0 until active.length()).map { active.optString(it) }.toMutableSet()
        val state = data.str("state")
        val id = data.str("messageId").ifBlank { data.id }
        val ok = json("ok" to true)
        val route = path.substringBefore('?')
        return when {
            route == "/plugins" -> JSONArray(listOf("gtd", "templates").map {
                json("id" to it, "name" to if (it == "gtd") "Getting Things Done" else "Templates",
                    "version" to "1.0.0", "activated" to (it in ids))
            })
            route.startsWith("/plugins/") -> {
                val plugin = route.substringAfterLast('/')
                if (data.optBoolean("activated")) ids.add(plugin) else ids.remove(plugin)
                prefs.put("enabledPlugins", JSONArray(ids))
                data
            }
            route.startsWith("/accounts/") -> {
                listOf("gtd_enabled", "gtd_folders").filter { data.has(it) }.forEach { account.put(it, data.get(it)) }
                account
            }
            route == "/gtd/folders/ensure" -> {
                val overrides = data.optJSONObject("folders")
                val seen = mutableSetOf<String>()
                val results = JSONArray()
                gtdDefaults.keys.forEach { key ->
                    val folder = stateFolder(key, overrides)
                    if (seen.add(folder)) {
                        results.put(json("folder" to folder, "path" to folder, "created" to false))
                    }
                }
                json("results" to results)
            }
            route == "/gtd/metadata" -> {
                val requested = data.optJSONArray("messageIds")?.let { array ->
                    (0 until array.length()).map { array.optString(it) }.toSet()
                }
                val items = JSONObject()
                labels.forEach { (key, value) ->
                    if (requested != null && key !in requested) return@forEach
                    val row = rows.firstOrNull { it.id == key }
                    val date = dates[key]?.get(value)?.takeIf { it.isNotBlank() }
                        ?: row?.str("date")?.takeIf { it.isNotBlank() }
                        ?: Instant.now().toString()
                    items.put(key, json(
                        "states" to JSONArray().put(value),
                        "dates" to json(value to date),
                        "date" to date
                    ))
                }
                json("messages" to items)
            }
            route == "/gtd/sections" -> {
                val scope = path.substringAfter("accountId=", "").substringBefore("&").takeIf { it.isNotBlank() }
                val overrides = account.optJSONObject("gtd_folders")
                val sections = JSONObject()
                fun visible(row: JSONObject): Boolean =
                    scope == null || row.str("account_id").ifBlank { account.id } == scope
                gtdNames.keys.forEach { key ->
                    val folder = stateFolder(key, overrides)
                    val heads = rows.filter { labels[it.id] == key && visible(it) }
                        .map { head(it, key, account, folder) }
                    sections.put(key, json(
                        "threads" to JSONArray(heads),
                        "total" to heads.size,
                        "unread" to heads.count { !it.read }
                    ))
                }
                val waiting = rows.filter { labels[it.id] in setOf("watch", "delegated") && visible(it) }
                    .map { head(it, labels[it.id] ?: "watch", account, stateFolder(labels[it.id] ?: "watch", overrides)) }
                sections.put("waiting", json(
                    "total" to waiting.size,
                    "unread" to waiting.count { !it.read }
                ))
                json("sections" to sections)
            }
            route == "/gtd/classify" && method == "POST" -> {
                val old = labels[id]
                val folder = stateFolder(state, account.optJSONObject("gtd_folders"))
                if (old == null) {
                    labels[id] = state
                    dates.getOrPut(id) { mutableMapOf() }[state] = Instant.now().toString()
                    ok.put("applied", true).put("folder", folder).put("undoToken", json("messageId" to id, "state" to state))
                } else if (old == state) {
                    ok.put("applied", false).put("folder", folder)
                } else {
                    labels[id] = state
                    dates.getOrPut(id) { mutableMapOf() }[state] = Instant.now().toString()
                    ok.put("applied", true).put("switched", true).put("sourceRemoved", false).put("folder", folder)
                }
            }
            route == "/gtd/classify/undo" -> {
                val removed = labels[id] == state && labels.remove(id) == state
                if (removed) dates[id]?.remove(state)
                ok.put("removed", removed).put("folder", stateFolder(state, account.optJSONObject("gtd_folders")))
            }
            route == "/gtd/classify" && method == "DELETE" -> {
                val removed = labels[id] == state && labels.remove(id) == state
                if (removed) dates[id]?.remove(state)
                ok.put("removed", removed).put("folder", stateFolder(state, account.optJSONObject("gtd_folders")))
            }
            route == "/gtd/done" -> {
                val current = labels[id]
                val wanted = when (val value = data.opt("states")) {
                    is JSONArray -> (0 until value.length()).map { value.optString(it) }
                    is String -> if (value == "all") emptyList() else listOf(value)
                    else -> null
                }
                if (wanted == null || wanted.isEmpty() || current == null || current in wanted) {
                    labels.remove(id)
                    dates.remove(id)
                }
                rows.firstOrNull { it.id == id }?.put("is_read", true)?.put("folder", "Archive")
                ok
            }
            route == "/mail/messages/bulk-read" -> {
                val selected = data.optJSONArray("ids")?.let { array -> (0 until array.length()).map { array.optString(it) }.toSet() }.orEmpty()
                val read = data.optBoolean("read")
                rows.filter { it.id in selected }.forEach { it.put("is_read", read) }
                ok
            }
            route == "/mail/messages/bulk-star" -> {
                val selected = data.optJSONArray("ids")?.let { array -> (0 until array.length()).map { array.optString(it) }.toSet() }.orEmpty()
                val starred = data.optBoolean("starred")
                rows.filter { it.id in selected }.forEach { it.put("is_starred", starred) }
                ok
            }
            route.startsWith("/mail/messages/") && method == "DELETE" -> {
                val messageId = route.substringAfter("/mail/messages/")
                rows.firstOrNull { it.id == messageId }?.put("folder", "Trash")
                labels.remove(messageId)
                dates.remove(messageId)
                ok
            }
            route == "/block-list" && method == "POST" -> ok.put("id", "blocked")
            else -> ok.put("removed", labels.remove(id, state))
        }
    }
}
