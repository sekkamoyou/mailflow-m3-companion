package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject

internal data class MailFolderRow(
    val path: String, val title: String, val level: Int, val hasChildren: Boolean,
    val open: Boolean, val unread: Int,
    val badge: String = "", val badgeDescription: String = "",
    val draft: Boolean = false, val hidden: Boolean = false, val stale: Boolean = false
)

// `hidden` paths are hidden-folder preferences for this account (only existing paths should be
// passed). With `showHidden` false a hidden node and its subtree are omitted from the drawer.
// Folded parents roll up the unread count of their visible descendants (#536); hidden descendants
// never contribute. Drafts show their total count instead of unread (#643).
internal fun drawerFolders(
    rows: List<JSONObject>, id: String, prefs: JSONObject,
    account: JSONObject? = null,
    hidden: Set<String> = emptySet(),
    showHidden: Boolean = false
): List<MailFolderRow> {
    val paths = rows.associateBy { it.str("path") }
    val hiddenExisting = hidden.filterTo(mutableSetOf()) { it in paths }
    val closed = prefs.optJSONArray("collapsedFolders")?.let { array ->
        (0 until array.length()).map { array.optString(it) }.toSet()
    }.orEmpty()
    val orderArray = prefs.optJSONObject("folderOrder")?.optJSONArray(id)
    val ranks = orderArray?.let { array ->
        (0 until array.length()).map { array.optString(it) }.withIndex()
            .associate { it.value to it.index }
    }.orEmpty()
    val children = mutableMapOf<String, MutableList<String>>()
    for ((path, row) in paths) {
        if (path.isBlank() || path == "INBOX") continue
        val delimiter = row.str("delimiter").ifEmpty { "/" }
        var parent = path.substringBeforeLast(delimiter, "")
        while (parent.isNotEmpty() && parent !in paths) parent = parent.substringBeforeLast(delimiter, "")
        children.getOrPut(parent.takeUnless { it == "INBOX" }.orEmpty()) { mutableListOf() }.add(path)
    }
    for (list in children.values) {
        list.sortBy { ranks[it] ?: Int.MAX_VALUE } // Kotlin's sort is stable for equal ranks.
    }
    fun own(path: String): InboxSubtreeCount {
        val row = paths[path] ?: return InboxSubtreeCount(0, false, true)
        if (row.optBoolean("no_select")) return InboxSubtreeCount(0, true, false)
        return inboxFolderOwnUnread(row)
    }
    fun subtree(path: String, root: Boolean = false): InboxSubtreeCount {
        if (!root && path in hiddenExisting) return InboxSubtreeCount(0, true, false)
        val source = paths.getValue(path)
        val ownCount = own(path)
        var count = if (ownCount.known) ownCount.count else 0
        var known = ownCount.known
        var stale = ownCount.known && ownCount.count > 0 && ownCount.stale
        for (child in children[path].orEmpty()) {
            if (child in hiddenExisting) continue
            val childCount = subtree(child)
            if (childCount.known) {
                known = true
                count += childCount.count
                if (childCount.stale) stale = true
            }
        }
        return InboxSubtreeCount(count, known, stale)
    }
    return buildList {
        fun append(parent: String, level: Int) {
            for (path in children[parent].orEmpty()) {
                if (path in hiddenExisting && !showHidden) continue
                val source = paths.getValue(path)
                val opened = "$id:$path" !in closed
                val childrenPaths = children[path].orEmpty()
                val visibleChildren = childrenPaths.filter { it !in hiddenExisting || showHidden }
                val hasChildren = visibleChildren.isNotEmpty()
                val leaf = if (level == 0) path else path.substringAfterLast(source.str("delimiter").ifEmpty { "/" })
                val rolledUp = if (!opened && hasChildren) subtree(path, root = true) else null
                val badge = inboxFolderBadgeFor(source, account, rolledUp)
                val ownUnread = own(path)
                val count = if (rolledUp != null) rolledUp.count else ownUnread.count
                add(
                    MailFolderRow(
                        path = path, title = folderName(leaf), level = level,
                        hasChildren = hasChildren, open = opened, unread = count,
                        badge = badge.text, badgeDescription = badge.description,
                        draft = badge.draft, hidden = path in hiddenExisting, stale = badge.stale
                    )
                )
                if (opened) append(path, level + 1)
            }
        }
        append("", 0)
    }
}

internal fun Mailbox.isExpanded(id: String): Boolean =
    unifiedAccountOpen(prefs, id, query.account, accounts.singleOrNull { it.optBoolean("enabled", true) }?.id == id)

internal fun Mailbox.toggleAccount(id: String) {
    val open = !isExpanded(id)
    val states = JSONObject(prefs.optJSONObject("expandedAccounts")?.toString() ?: "{}")
    savePrefs(json("expandedAccounts" to states.put(id, open)))
    if (open) getFolders(id)
}

internal fun Mailbox.toggleBranch(id: String, path: String) {
    val key = "$id:$path"
    val values = prefs.optJSONArray("collapsedFolders") ?: JSONArray()
    val keys = (0 until values.length()).map { values.optString(it) }.toMutableSet()
    if (!keys.add(key)) keys.remove(key)
    savePrefs(json("collapsedFolders" to JSONArray(keys)))
}

internal fun Mailbox.visibleMailboxes(): List<MailQuery> = buildList {
    add(MailQuery())
    add(MailQuery(search = "is:starred"))
    for (folder in listOf("Snoozed", "role:sent", "role:drafts", "role:archive")) add(MailQuery(folder = folder))
    for (account in accounts.filter { it.optBoolean("enabled", true) && isExpanded(it.id) }) {
        add(MailQuery(account.id))
        for (row in drawerFolders(visibleFolders(this@visibleMailboxes, account.id), account.id, prefs, account)) {
            add(MailQuery(account.id, row.path))
        }
    }
    for (folder in favoriteFolders(this@visibleMailboxes)) add(MailQuery(folder.str("accountId"), folder.str("path")))
}
