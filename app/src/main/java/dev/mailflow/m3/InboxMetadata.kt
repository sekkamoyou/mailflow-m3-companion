package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject

// Decide what to fetch from the wire rows, before filling in any cached values.
internal fun missingInboxMetadata(rows: List<JSONObject>, previews: Boolean): Set<String> =
    rows.asSequence().filter { row ->
        row.id.isNotBlank() && (row.optJSONArray("folder_paths") == null ||
            (previews && row.str("snippet").isBlank()))
    }.map { it.id }.take(500).toCollection(linkedSetOf())

// Keep only display fields belonging to the exact same message. A thread can
// acquire a new representative, and its previous sender's preview must not leak.
internal fun retainInboxMetadata(
    incoming: List<JSONObject>, previous: List<JSONObject>, missing: Set<String>, previews: Boolean
): List<JSONObject> {
    if (previous.isEmpty() || missing.isEmpty()) return incoming
    val byId = previous.associateBy { it.id }
    return incoming.map { row ->
        val old = byId[row.id]
        if (row.id !in missing || old == null || row === old ||
            old.str("account_id") != row.str("account_id") || old.str("folder") != row.str("folder")
        ) return@map row
        val paths = old.optJSONArray("folder_paths")?.takeIf { row.optJSONArray("folder_paths") == null }
        val snippet = old.str("snippet").takeIf { previews && it.isNotBlank() && row.str("snippet").isBlank() }
        withDisplayFields(row, snippet, paths)
    }
}

// An explicit empty result clears the old value. Never mutate a JSONObject that
// Compose is still displaying, including when only the folder labels changed.
internal fun applyInboxMetadata(row: JSONObject, meta: JSONObject?, previews: Boolean): JSONObject {
    if (meta == null) return row
    val snippet = (meta.opt("snippet") as? String)?.takeIf { previews }
    return withDisplayFields(row, snippet, meta.optJSONArray("folder_paths"))
}

private fun withDisplayFields(row: JSONObject, snippet: String?, paths: JSONArray?): JSONObject {
    val newText = snippet != null && snippet != row.str("snippet")
    val newPaths = paths != null && paths.toString() != row.optJSONArray("folder_paths")?.toString()
    if (!newText && !newPaths) return row
    return JSONObject(row.toString()).apply {
        if (newText) put("snippet", snippet)
        if (newPaths) put("folder_paths", paths)
    }
}
