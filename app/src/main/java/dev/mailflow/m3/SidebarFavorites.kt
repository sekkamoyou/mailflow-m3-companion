package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject

// The sidebar hides disabled accounts. PATCH replaces the entire array, so mutate the
// original entries by account and path, including when the same path exists twice.
internal fun Mailbox.allSidebarFavorites(): List<JSONObject> =
    (pendingPrefs?.optJSONArray("favoriteFolders") ?: prefs.optJSONArray("favoriteFolders"))
        ?.objects().orEmpty()

internal fun Mailbox.editSidebarFavorites(change: (List<JSONObject>) -> List<JSONObject>?) {
    if (updatingPrefs) return
    val latest = allSidebarFavorites()
    val next = change(latest) ?: return
    if (next != latest) savePrefs(json("favoriteFolders" to JSONArray(next)))
}

internal fun sidebarToggleFavorite(
    all: List<JSONObject>, accountId: String, path: String, add: Boolean
): List<JSONObject> {
    fun matches(item: JSONObject) = item.str("accountId") == accountId && item.str("path") == path
    if (!add) return all.filterNot(::matches)
    return if (all.any(::matches)) all else all + json("accountId" to accountId, "path" to path)
}

internal fun sidebarMoveFavorite(
    all: List<JSONObject>, visibleKeys: List<String>, dragged: String, index: Int
): List<JSONObject>? {
    val target = visibleKeys.getOrNull(index) ?: return null
    if (target == dragged || dragged !in visibleKeys) return null
    val from = all.indexOfFirst { inboxFavoriteKey(it) == dragged }
    val to = all.indexOfFirst { inboxFavoriteKey(it) == target }
    if (from < 0 || to < 0) return null
    return all.toMutableList().apply { add(to, removeAt(from)) }
}
