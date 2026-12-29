package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject

internal data class MailFolderRow(
    val path: String, val title: String, val level: Int, val hasChildren: Boolean,
    val open: Boolean, val unread: Int,
    val badge: String = "", val badgeDescription: String = "",
    val draft: Boolean = false, val hidden: Boolean = false, val stale: Boolean = false,
    val role: String = ""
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
                val rolledUp = if (!opened && hasChildren) subtree(path, root = true) else null
                val badge = inboxFolderBadgeFor(source, account, rolledUp)
                val ownUnread = own(path)
                val count = if (rolledUp != null) rolledUp.count else ownUnread.count
                add(
                    MailFolderRow(
                        path = path, title = inboxFolderDisplayName(source, account, path), level = level,
                        hasChildren = hasChildren, open = opened, unread = count,
                        badge = badge.text, badgeDescription = badge.description,
                        draft = badge.draft, hidden = path in hiddenExisting, stale = badge.stale,
                        role = inboxFolderRoleForRow(source, account).orEmpty()
                    )
                )
                if (opened) append(path, level + 1)
            }
        }
        append("", 0)
    }
}

private val INBOX_ROOT_SPECIAL_USES = setOf("\\archive", "\\drafts", "\\inbox", "\\junk", "\\sent", "\\trash")

// Same pre-order as web Sidebar.jsx / Ctrl+1..9 visibleMailboxShortcutTargets, including INBOX
// in its sorted tree position and implied ancestor folders. `showHidden` reveals hidden rows only
// in the temporary "show hidden folders" mode; their normal shortcut order still omits them.
internal fun inboxOrderedFolderPaths(
    folders: List<JSONObject>, prefs: JSONObject, accountId: String, includeHidden: Boolean = false
): List<String> {
    if (folders.isEmpty()) return emptyList()
    val delimiter = folders.firstOrNull { it.str("delimiter").isNotBlank() }?.str("delimiter") ?: "/"
    val map = linkedMapOf<String, JSONObject>()
    folders.forEach { folder ->
        val path = folder.str("path")
        if (path.isNotBlank()) map[path] = JSONObject(folder.toString())
    }
    for (folder in folders) {
        val path = folder.str("path")
        if (path.isBlank()) continue
        val parts = path.split(delimiter).filter { it.isNotEmpty() }
        for (depth in 1 until parts.size) {
            val ancestor = parts.take(depth).joinToString(delimiter)
            if (ancestor !in map) {
                map[ancestor] = json("path" to ancestor, "name" to parts[depth - 1], "delimiter" to delimiter)
            }
        }
    }
    val children = map.keys.associateWith { mutableListOf<String>() }.toMutableMap()
    val roots = mutableListOf<String>()
    for (path in map.keys.sorted()) {
        val folder = map.getValue(path)
        val parent = inboxFolderParent(path, delimiter) ?: ""
        val rootSpecial = folder.str("special_use").lowercase() in INBOX_ROOT_SPECIAL_USES
        if (!rootSpecial && parent.isNotEmpty() && parent != path && parent in map) {
            children.getValue(parent).add(path)
        } else {
            roots.add(path)
        }
    }
    val orderArray = prefs.optJSONObject("folderOrder")?.optJSONArray(accountId)
    val rank = orderArray?.let { array ->
        (0 until array.length()).map { array.optString(it) }.withIndex().associate { it.value to it.index }
    }.orEmpty()
    fun sorted(paths: List<String>): List<String> =
        paths.sortedWith(compareBy({ rank[it] ?: Int.MAX_VALUE }, { it }))
    val collapsed = prefs.optJSONArray("collapsedFolders")?.let { array ->
        (0 until array.length()).map { array.optString(it) }.toSet()
    }.orEmpty()
    val present = map.keys
    val hidden = if (includeHidden) emptySet() else inboxPrefPaths(prefs, "hiddenFolders", accountId)
        .filterTo(mutableSetOf()) { it in present }
    val out = mutableListOf<String>()
    fun visit(path: String) {
        if (path in hidden) return
        val folder = map.getValue(path)
        if (!folder.optBoolean("no_select")) out += path
        if ("$accountId:$path" !in collapsed) sorted(children.getValue(path)).forEach(::visit)
    }
    sorted(roots).forEach(::visit)
    return out
}

// Sidebar rendering rows in the same order as Ctrl+1..9: INBOX is a row in the folder tree and
// missing parent paths are synthesized like web buildFolderTree; badges/collapse state stay from
// drawerFolders.
internal fun drawerSidebarRows(
    folders: List<JSONObject>, id: String, prefs: JSONObject, account: JSONObject?,
    hidden: Set<String>, showHidden: Boolean
): List<MailFolderRow> {
    if (folders.isEmpty()) return emptyList()
    val delimiter = inboxFolderDelimiter(folders)
    val nodes = linkedMapOf<String, JSONObject>()
    folders.forEach { folder ->
        val path = folder.str("path")
        if (path.isNotBlank()) nodes[path] = JSONObject(folder.toString())
    }
    for (folder in folders) {
        val path = folder.str("path")
        if (path.isBlank()) continue
        val parts = path.split(delimiter).filter { it.isNotEmpty() }
        for (depth in 1 until parts.size) {
            val ancestor = parts.take(depth).joinToString(delimiter)
            if (ancestor !in nodes) {
                nodes[ancestor] = json("path" to ancestor, "name" to parts[depth - 1], "delimiter" to delimiter)
            }
        }
    }
    val existingHidden = hidden.filterTo(mutableSetOf()) { it in nodes }
    val paths = inboxOrderedFolderPaths(folders, prefs, id, includeHidden = showHidden)
    val orderedSet = paths.toSet()
    val base = drawerFolders(folders, id, prefs, account, existingHidden, showHidden).associateBy { it.path }
    fun rootSpecial(source: JSONObject) = source.str("special_use").lowercase() in INBOX_ROOT_SPECIAL_USES
    fun parentPath(path: String): String? {
        val source = nodes[path] ?: return null
        if (rootSpecial(source)) return null
        return inboxFolderParent(path, delimiter)?.takeIf { it in nodes }
    }
    val children = nodes.keys.associateWith { mutableListOf<String>() }
    for (path in nodes.keys) parentPath(path)?.let { children.getValue(it).add(path) }
    val collapsed = prefs.optJSONArray("collapsedFolders")?.let { array ->
        (0 until array.length()).map { array.optString(it) }.toSet()
    }.orEmpty()
    return paths.map { path ->
        val source = nodes.getValue(path)
        val baseRow = base[path]
        val hasChildren = children[path].orEmpty().any { showHidden || it !in existingHidden }
        val open = hasChildren && "$id:$path" !in collapsed
        var level = 0
        var parent = parentPath(path)
        val seen = mutableSetOf<String>()
        while (parent != null && parent in orderedSet && seen.add(parent)) {
            level++
            parent = parentPath(parent)
        }
        val title = inboxFolderDisplayName(source, account, path)
        val role = inboxFolderRoleForRow(source, account).orEmpty()
        if (baseRow != null) {
            baseRow.copy(
                title = title, level = level, hasChildren = hasChildren, open = open,
                hidden = path in existingHidden, role = role
            )
        } else {
            var badge = inboxFolderBadgeFor(source, account)
            if (!open && hasChildren) {
                var sum = 0
                var known = true
                var stale = false
                fun collect(node: String) {
                    val nodeSource = nodes.getValue(node)
                    val hasOwnCount = nodeSource.has("unread_count") ||
                        nodeSource.has("server_unread_count") || nodeSource.has("cached_unread_count")
                    if (hasOwnCount) {
                        val own = inboxFolderOwnUnread(nodeSource)
                        if (own.known) {
                            sum += own.count
                            if (own.count > 0 && own.stale) stale = true
                        } else if (!nodeSource.optBoolean("no_select")) {
                            known = false
                        }
                    }
                    children[node].orEmpty().filter { showHidden || it !in existingHidden }.forEach(::collect)
                }
                collect(path)
                badge = if (!known) InboxFolderBadge("", 0, false, true, false, "")
                else if (sum <= 0) InboxFolderBadge("", 0, true, stale, false, "")
                else InboxFolderBadge(
                    (if (stale) "~" else "") + sum, sum, true, stale, false,
                    if (stale) tr("하위 폴더 포함 오래된 안 읽음 {1}", sum)
                    else tr("하위 폴더 포함 안 읽음 {1}", sum)
                )
            }
            MailFolderRow(
                path = path, title = title, level = level, hasChildren = hasChildren,
                open = open, unread = badge.count, badge = badge.text,
                badgeDescription = badge.description, draft = badge.draft,
                hidden = path in existingHidden, stale = badge.stale, role = role
            )
        }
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
