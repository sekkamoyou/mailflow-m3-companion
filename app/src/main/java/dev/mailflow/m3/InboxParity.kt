package dev.mailflow.m3

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

// Pure helpers and shared local state for the inbox/list/search parity work. Names are prefixed
// with `inbox` so they do not collide with helpers owned by the mutation/layout workers.

internal val INBOX_PAGE_SIZES = listOf(25, 50, 100, 200)
internal const val INBOX_MIN_PAGE_SIZE = 10
internal const val INBOX_MAX_PAGE_SIZE = 200

internal fun inboxPageSize(prefs: JSONObject): Int =
    prefs.optInt("pageSize", PAGE_SIZE).coerceIn(INBOX_MIN_PAGE_SIZE, INBOX_MAX_PAGE_SIZE)

internal fun inboxPageSizeOptions(): Map<String, String> =
    INBOX_PAGE_SIZES.associate { it.toString() to tr("{1}개", it) }

// Web MailApp retries the first accounts request on every error except 401, with this backoff.
internal val ACCOUNTS_RETRY_MS = longArrayOf(2000L, 5000L, 15000L, 30000L, 60000L)

internal fun accountsRetryDelay(attempt: Int): Long =
    ACCOUNTS_RETRY_MS[attempt.coerceIn(0, ACCOUNTS_RETRY_MS.lastIndex)]

internal fun isRetryableAccountLoad(error: Throwable): Boolean =
    !(error is ApiError && error.status == 401)

internal suspend fun <T> retryAccountLoad(
    wait: suspend (Long) -> Unit = { delay(it) },
    load: suspend () -> T
): T {
    var attempt = 0
    while (true) {
        try {
            return load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isRetryableAccountLoad(e)) throw e
            wait(accountsRetryDelay(attempt++))
        }
    }
}

internal suspend fun loadAccountsWithRetry(api: MailApi): List<JSONObject> =
    retryAccountLoad { (api.request("GET", "/accounts") as JSONArray).objects() }

// ── Search ──────────────────────────────────────────────────────────────────

internal fun MailQuery.forInboxSearch(value: String, all: Boolean): MailQuery {
    val term = value.trim().take(500)
    return copy(search = term, inFolder = canScope && !all, unread = unread)
}

internal fun Mailbox.inboxSearch(value: String, all: Boolean) {
    val term = value.trim().take(500)
    if (term.isEmpty()) return
    val ref = (api as? HttpMailApi)?.let { messageReference(it.origin, term) }
    if (ref == null) {
        navigate(query.forInboxSearch(term, all))
        return
    }
    scope.launch {
        try {
            val row = api.request("GET", "/mail/resolve-message?ref=${encode(ref)}") as JSONObject
            navigate(MailQuery(row.str("account_id"), row.str("folder")))
            open(row)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            show(e.userMessage())
        }
    }
}

internal const val INBOX_LOCAL_PREFS = "inbox-parity"
internal const val INBOX_SEARCH_ALL_KEY = "searchAllFolders"

internal fun inboxSearchScopePreferences(context: Context) =
    context.getSharedPreferences(INBOX_LOCAL_PREFS, Context.MODE_PRIVATE)

internal fun inboxSavedSearchAllFolders(context: Context): Boolean =
    inboxSearchScopePreferences(context).getBoolean(INBOX_SEARCH_ALL_KEY, false)

internal fun inboxSetSearchAllFolders(context: Context, value: Boolean) {
    inboxSearchScopePreferences(context).edit { putBoolean(INBOX_SEARCH_ALL_KEY, value) }
}

private val inboxSearchOperator = Regex(
    """(-?)\b(from|to|subject|has|is|after|before|in):("((?:\\.|[^"\\])*)"|(\S+))""",
    RegexOption.IGNORE_CASE
)

internal fun queryNamesSearchFolder(query: String): Boolean =
    inboxSearchOperator.findAll(query).any { match ->
        match.groupValues[2].equals("in", ignoreCase = true) &&
            match.groupValues[4].ifEmpty { match.groupValues[5] }.trim().isNotEmpty()
    }

internal fun allFolderSearchSkips(folder: JSONObject?, path: String): Boolean {
    if (folder?.str("special_use")?.trim().equals("\\Trash", ignoreCase = true)) return true
    val name = folder?.str("name")?.takeIf { it.isNotBlank() } ?: path
    val lower = name.lowercase()
    return "trash" in lower || "deleted" in lower
}

internal fun inboxShowsSearchScopeNote(query: MailQuery, folder: JSONObject?): Boolean =
    query.search.isNotBlank() && query.inFolder && query.canScope &&
        !queryNamesSearchFolder(query.search)

internal fun inboxOffersAllFolders(query: MailQuery, folder: JSONObject?): Boolean =
    inboxShowsSearchScopeNote(query, folder) && !allFolderSearchSkips(folder, query.folder)

internal fun inboxFolderRow(folders: List<JSONObject>, path: String): JSONObject? =
    folders.firstOrNull { it.str("path") == path }

internal fun inboxPrefPaths(prefs: JSONObject, key: String, accountId: String): List<String> {
    val array = prefs.optJSONObject(key)?.optJSONArray(accountId) ?: return emptyList()
    return (0 until array.length())
        .mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
        .distinct()
}

internal fun inboxSearchScopeLabel(folder: JSONObject?, path: String): String {
    val name = folder?.str("name").orEmpty()
    return if (name.isNotBlank()) name else folderName(path)
}

internal data class InboxSearchHint(val token: String, val label: String, val insert: String = token)

internal fun inboxSearchHints(): List<InboxSearchHint> = listOf(
    InboxSearchHint("from:", tr("보낸 사람")),
    InboxSearchHint("to:", tr("받는 사람")),
    InboxSearchHint("subject:", tr("제목")),
    InboxSearchHint("has:attachment", tr("첨부파일 있음")),
    InboxSearchHint("is:unread", tr("읽지 않은 것만")),
    InboxSearchHint("is:starred", tr("별표만 표시됨")),
    InboxSearchHint("after:YYYY-MM-DD", tr("이후 날짜"), "after:"),
    InboxSearchHint("before:YYYY-MM-DD", tr("날짜 이전"), "before:"),
    InboxSearchHint("in:all", tr("모든 폴더 검색")),
    InboxSearchHint("-from:", tr("제외(접두사 -)")),
    InboxSearchHint("\"\"", tr("따옴표 구문"))
)

// ── Folder tree order, roles and counts ────────────────────────────────────

internal fun inboxFolderDelimiter(folders: List<JSONObject>): String =
    folders.firstOrNull { it.str("delimiter").isNotBlank() }?.str("delimiter") ?: "/"

internal fun inboxFolderParent(path: String, delimiter: String): String? {
    val index = if (delimiter.isEmpty()) -1 else path.lastIndexOf(delimiter)
    return if (index > 0) path.substring(0, index) else null
}

internal fun inboxFolderRoleForRow(row: JSONObject, account: JSONObject?): String? {
    val path = row.str("path")
    if (path.isBlank()) return null
    if (path.equals("INBOX", ignoreCase = true)) return "inbox"
    val special = row.str("special_use").trim().removePrefix("\\").lowercase()
    when (special) {
        "inbox" -> return "inbox"
        "sent" -> return "sent"
        "drafts", "draft" -> return "drafts"
        "trash" -> return "trash"
        "junk", "spam" -> return "spam"
        "archive" -> return "archive"
    }
    val mapping = account?.optJSONObject("folder_mappings")
    if (mapping != null) {
        for (key in listOf("sent", "drafts", "trash", "spam", "archive")) {
            if (mapping.str(key) == path) return key
        }
    }
    val clean = path.lowercase()
        .removePrefix("[gmail]/")
        .removePrefix("[google mail]/")
    return when (clean) {
        "drafts", "draft", "role:drafts" -> "drafts"
        "sent", "sent items", "sent messages", "sent mail", "role:sent" -> "sent"
        "trash", "deleted items", "deleted messages", "bin" -> "trash"
        "spam", "junk", "junk e-mail", "junk email", "junk mail", "bulk mail" -> "spam"
        "archive", "archives", "role:archive" -> "archive"
        else -> null
    }
}

// Web folderDisplayName: a role folder keeps its translated label even when the IMAP server
// names it in another language; user folders keep the server's name (or the path leaf).
internal fun inboxFolderDisplayName(row: JSONObject?, account: JSONObject?, fallbackPath: String): String {
    if (row != null) {
        val role = inboxFolderRoleForRow(row, account)
        val semantic = when (role) {
            "inbox" -> folderName("INBOX")
            "sent" -> folderName("role:sent")
            "drafts" -> folderName("role:drafts")
            "trash" -> folderName("trash")
            "spam" -> folderName("spam")
            "archive" -> folderName("role:archive")
            else -> ""
        }
        if (semantic.isNotBlank()) return semantic
        val name = row.str("name").trim()
        if (name.isNotBlank()) return name
        val delimiter = row.str("delimiter").ifBlank { "/" }
        val leaf = row.str("path").substringAfterLast(delimiter)
        if (leaf.isNotBlank()) return folderName(leaf)
    }
    return folderName(fallbackPath)
}

internal fun inboxFolderMatchesQuery(folder: JSONObject, query: String): Boolean {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return false
    return q in folder.str("name").lowercase() || q in folder.str("path").lowercase()
}

internal data class InboxFolderSearchHit(
    val accountId: String, val accountName: String, val account: JSONObject?, val folder: JSONObject
)

private val inboxFolderSearchOperator = Regex(
    """(?:^|\s)-?(?:from|to|subject|has|is|cc|bcc|in|after|before):""", RegexOption.IGNORE_CASE
)

// Web MessageList folder matches: plain searches also list matching folders from loaded accounts.
internal fun inboxFolderSearchResults(
    query: String, accounts: List<JSONObject>, folders: Map<String, List<JSONObject>>
): List<InboxFolderSearchHit> {
    val q = query.trim()
    if (q.isEmpty() || inboxFolderSearchOperator.containsMatchIn(q)) return emptyList()
    val result = mutableListOf<InboxFolderSearchHit>()
    for (account in accounts) {
        if (!account.optBoolean("enabled", true)) continue
        for (folder in folders[account.id].orEmpty()) {
            if (!inboxFolderMatchesQuery(folder, q)) continue
            result.add(
                InboxFolderSearchHit(
                    account.id,
                    account.str("name").ifBlank { account.str("email_address") },
                    account, folder
                )
            )
        }
    }
    return result
}

internal data class InboxAccountUnread(val text: String, val count: Int, val stale: Boolean)

internal fun inboxAccountUnreadBadge(counts: JSONObject, accountId: String): InboxAccountUnread? {
    val snapshot = counts.optJSONObject("snapshots")?.optJSONObject(accountId)
    if (snapshot != null && !snapshot.optBoolean("known", true)) return null
    val value = inboxJsonInt(counts.optJSONObject("byAccount") ?: JSONObject(), accountId) ?: return null
    if (value <= 0) return null
    val stale = snapshot?.optBoolean("stale", false) == true
    val shown = if (value > 999) "999+" else value.toString()
    return InboxAccountUnread((if (stale) "~" else "") + shown, value, stale)
}

internal enum class InboxEmptyAction { NONE, CLEAR_SEARCH, SHOW_ALL, COMPOSE, ACCOUNTS }

internal data class InboxEmptyMessage(
    val title: String, val detail: String, val action: String = "",
    val actionKind: InboxEmptyAction = InboxEmptyAction.NONE, val category: String? = null
)

internal fun inboxEmptyMessage(
    view: MailQuery, hasEnabledAccounts: Boolean, categorized: Boolean
): InboxEmptyMessage {
    if (view.search.isNotBlank()) return InboxEmptyMessage(
        tr("검색 결과가 없습니다."),
        tr("‘{1}’에 대한 검색 결과가 없습니다.", view.search),
        tr("검색어 지우기"), InboxEmptyAction.CLEAR_SEARCH
    )
    if (view.unread) return InboxEmptyMessage(
        tr("모두 확인했습니다"),
        tr("여기에 읽지 않은 메시지가 없습니다."),
        tr("모두 표시"), InboxEmptyAction.SHOW_ALL
    )
    if (!hasEnabledAccounts) return InboxEmptyMessage(
        tr("이메일 계정을 연결하세요"),
        tr("계정을 연결하면 이곳에서 메일을 주고받을 수 있습니다."),
        tr("이메일 계정"), InboxEmptyAction.ACCOUNTS
    )
    if (view.folder == "Snoozed") return InboxEmptyMessage(
        tr("다시 알림 대기 중인 메일 없음"),
        tr("다시 알림으로 미룬 메일은 돌아올 때까지 여기에서 기다립니다.")
    )
    if (view.folder == "INBOX" && categorized && view.category in categories) {
        return InboxEmptyMessage("", "", category = view.category)
    }
    if (view.folder == "INBOX") return InboxEmptyMessage(
        tr("편지함이 비어 있습니다"),
        tr("아래로 당겨 새 메일을 확인하세요."),
        tr("메일 쓰기"), InboxEmptyAction.COMPOSE
    )
    return InboxEmptyMessage(tr("비어 있습니다"), tr("이 폴더에 메시지가 없습니다"))
}

internal fun inboxHeadingTitle(mail: Mailbox, view: MailQuery): String {
    if (view.search.isNotBlank() || view.account.isEmpty() || view.folder.startsWith("role:")) return view.title
    val account = mail.accounts.find { it.id == view.account }
    val row = inboxFolderRow(mail.folders[view.account].orEmpty(), view.folder) ?: return view.title
    if (inboxFolderRoleForRow(row, account) == null) return view.title
    return inboxFolderDisplayName(row, account, view.folder)
}

internal fun inboxFavoriteKey(favorite: JSONObject): String =
    favorite.str("accountId") + "\u0000" + favorite.str("path")

internal fun inboxFavoriteWithLabel(favorite: JSONObject, label: String): JSONObject {
    val copy = JSONObject(favorite.toString())
    val clean = label.trim()
    if (clean.isEmpty()) copy.remove("label") else copy.put("label", clean)
    return copy
}

internal fun inboxReorderFavorites(
    favorites: List<JSONObject>, draggedKey: String, insertIndex: Int
): List<JSONObject>? {
    val dragged = favorites.firstOrNull { inboxFavoriteKey(it) == draggedKey } ?: return null
    val others = favorites.filterNot { inboxFavoriteKey(it) == draggedKey }
    val index = insertIndex.coerceIn(0, others.size)
    val next = others.toMutableList().also { it.add(index, dragged) }
    return if (next.map(::inboxFavoriteKey) == favorites.map(::inboxFavoriteKey)) null else next
}

internal fun inboxMoveFolderBy(
    folders: List<JSONObject>, saved: List<String>, path: String, delta: Int
): List<String>? {
    if (delta == 0) return null
    val delimiter = inboxFolderDelimiter(folders)
    val current = inboxNormalizeFolderOrder(folders, saved)
    val parent = inboxFolderParent(path, delimiter)
    val siblings = current.filter { inboxFolderParent(it, delimiter) == parent }
    val index = siblings.indexOf(path)
    if (index < 0) return null
    val target = siblings.getOrNull(index + delta) ?: return null
    return inboxReorderFolderPaths(folders, saved, path, target, after = delta > 0)
}

internal fun inboxJsonInt(row: JSONObject, vararg keys: String): Int? {
    for (key in keys) {
        if (!row.has(key) || row.isNull(key)) continue
        val raw = row.opt(key)
        val value = when (raw) {
            is Number -> raw.toInt()
            is String -> raw.trim().toIntOrNull()
            else -> null
        }
        if (value != null) return value
    }
    return null
}

internal fun inboxCountsKnown(row: JSONObject): Boolean =
    !row.has("counts_known") || row.isNull("counts_known") || row.optBoolean("counts_known", true)

internal data class InboxSubtreeCount(val count: Int, val known: Boolean, val stale: Boolean)

internal fun inboxFolderOwnUnread(row: JSONObject): InboxSubtreeCount {
    val value = inboxJsonInt(row, "unread_count", "server_unread_count", "cached_unread_count")
        ?: return InboxSubtreeCount(0, false, true)
    if (!inboxCountsKnown(row)) return InboxSubtreeCount(0, false, true)
    val count = value.coerceAtLeast(0)
    return InboxSubtreeCount(count, true, row.optBoolean("counts_stale", false))
}

internal data class InboxFolderBadge(
    val text: String, val count: Int, val known: Boolean, val stale: Boolean,
    val draft: Boolean, val description: String
)

internal fun inboxFolderBadgeFor(
    row: JSONObject, account: JSONObject?, rolledUp: InboxSubtreeCount? = null
): InboxFolderBadge {
    if (rolledUp != null) {
        if (!rolledUp.known || rolledUp.count <= 0) {
            return InboxFolderBadge("", 0, rolledUp.known, rolledUp.stale || !rolledUp.known, false, "")
        }
        val text = (if (rolledUp.stale) "~" else "") + rolledUp.count
        return InboxFolderBadge(
            text, rolledUp.count, true, rolledUp.stale, false,
            if (rolledUp.stale) tr("하위 폴더 포함 오래된 안 읽음 {1}", rolledUp.count)
            else tr("하위 폴더 포함 안 읽음 {1}", rolledUp.count)
        )
    }
    if (!inboxCountsKnown(row)) return InboxFolderBadge("", 0, false, true, false, "")
    val stale = row.optBoolean("counts_stale", false)
    if (inboxFolderRoleForRow(row, account) == "drafts") {
        val total = inboxJsonInt(row, "total_count", "server_total_count", "cached_total_count")
        if (total == null || total <= 0) return InboxFolderBadge("", 0, true, stale, true, "")
        val text = (if (stale) "~" else "") + total
        return InboxFolderBadge(text, total, true, stale, true, tr("임시보관함: {1}", total))
    }
    val unread = inboxJsonInt(row, "unread_count", "server_unread_count", "cached_unread_count")
    if (unread == null || unread <= 0) return InboxFolderBadge("", 0, unread != null, stale, false, "")
    val text = (if (stale) "~" else "") + unread
    return InboxFolderBadge(
        text, unread, true, stale, false,
        if (stale) tr("오래된 안 읽음 {1}", unread) else tr("안 읽음 {1}", unread)
    )
}

private fun inboxOrderPaths(folders: List<JSONObject>): List<String> {
    val delimiter = inboxFolderDelimiter(folders)
    val paths = linkedSetOf<String>()
    for (row in folders) {
        val path = row.str("path")
        if (path.isBlank()) continue
        paths.add(path)
        var parent = inboxFolderParent(path, delimiter)
        while (parent != null && parent.isNotEmpty()) {
            paths.add(parent)
            parent = inboxFolderParent(parent, delimiter)
        }
    }
    return paths.toList()
}

internal fun inboxNormalizeFolderOrder(folders: List<JSONObject>, saved: List<String>): List<String> {
    val known = inboxOrderPaths(folders)
    val knownSet = known.toSet()
    val ranked = saved.filter { it.isNotBlank() && it in knownSet }.distinct()
    return ranked + known.filter { it !in ranked }
}

internal fun inboxReorderFolderPaths(
    folders: List<JSONObject>,
    saved: List<String>,
    draggedPath: String,
    targetPath: String,
    after: Boolean
): List<String>? {
    val delimiter = inboxFolderDelimiter(folders)
    val current = inboxNormalizeFolderOrder(folders, saved)
    val known = current.toSet()
    if (draggedPath == targetPath || draggedPath !in known || targetPath !in known) return null
    if (inboxFolderParent(draggedPath, delimiter) != inboxFolderParent(targetPath, delimiter)) return null
    val next = current.filter { it != draggedPath }.toMutableList()
    val index = next.indexOf(targetPath)
    if (index < 0) return null
    next.add(index + if (after) 1 else 0, draggedPath)
    return if (next == current) null else next
}

internal fun inboxFolderDropAfter(dragY: Float, top: Float, bottom: Float): Boolean =
    dragY >= top + (bottom - top) / 2f

// ── Category defaults and list sort summary ────────────────────────────────

internal fun inboxNormalizedCategory(query: MailQuery, categorized: Boolean): MailQuery = when {
    query.search.isNotBlank() -> query
    query.folder == "INBOX" && categorized ->
        if (query.category.isBlank()) query.copy(category = "primary") else query
    query.folder != "INBOX" && query.category.isNotBlank() -> query.copy(category = "")
    !categorized && query.category.isNotBlank() -> query.copy(category = "")
    else -> query
}

internal fun inboxCategorySelection(query: MailQuery, categorized: Boolean): String =
    if (categorized && query.folder == "INBOX" && query.search.isBlank()) {
        query.category.ifBlank { "primary" }
    } else ""

internal fun inboxAtRoot(query: MailQuery, categorized: Boolean): Boolean =
    query.account.isBlank() && query.folder == "INBOX" && query.search.isBlank() && !query.unread &&
        (query.category.isBlank() || (categorized && query.category == "primary"))

internal fun inboxOrderSummary(query: MailQuery): String {
    val parts = mutableListOf<String>()
    if (query.sort != "date" || query.ascending) {
        val sort = when (query.sort) {
            "from" -> tr("보낸 사람")
            "subject" -> tr("제목")
            else -> tr("날짜")
        }
        val dir = when {
            query.sort == "date" -> if (query.ascending) tr("오래된 순") else tr("최신순")
            else -> if (query.ascending) tr("가나다순") else tr("역순")
        }
        parts.add("$sort · $dir")
    }
    if (query.starredFirst) parts.add(tr("별표 우선"))
    return parts.joinToString(" · ")
}

// ── Header count: server observation vs list estimate vs unknown/stale ──────

internal data class InboxHeaderCount(
    val text: String, val stale: Boolean, val estimated: Boolean,
    val unknown: Boolean, val description: String
)

private fun inboxServerCount(text: String, stale: Boolean): InboxHeaderCount =
    InboxHeaderCount(
        text, stale, false, false,
        if (stale) tr("오래된 서버 집계 {1}", text) else tr("서버 집계 {1}", text)
    )

private fun inboxUnknownCount(): InboxHeaderCount =
    InboxHeaderCount("—", true, false, true, tr("집계 대기"))

internal fun inboxHeaderCount(
    query: MailQuery,
    accounts: List<JSONObject>,
    folders: Map<String, List<JSONObject>>,
    counts: JSONObject,
    listTotal: Int?,
    categorized: Boolean
): InboxHeaderCount? {
    if (query.search.isNotBlank()) return null
    val filtered = query.unread ||
        (categorized && query.folder == "INBOX" && query.category.isNotBlank())
    if (filtered) {
        val total = listTotal
        return if (total == null) InboxHeaderCount("—", false, true, true, tr("목록 집계를 불러오는 중"))
        else InboxHeaderCount(total.toString(), false, true, false, tr("현재 필터의 목록 집계 {1}", total))
    }
    if (query.folder == "Snoozed") {
        val total = listTotal
        return if (total == null) InboxHeaderCount("—", false, true, true, tr("목록 집계를 불러오는 중"))
        else InboxHeaderCount(total.toString(), false, true, false, tr("목록 집계 {1}", total))
    }
    val enabled = accounts.filter { it.optBoolean("enabled", true) }
    if (query.account.isBlank() && query.folder.startsWith("role:")) {
        val role = query.folder.removePrefix("role:")
        val samples = mutableListOf<JSONObject>()
        for (account in enabled) {
            folders[account.id].orEmpty().filterTo(samples) {
                !it.optBoolean("no_select") && inboxFolderRoleForRow(it, account) == role
            }
        }
        if (samples.isEmpty()) return inboxUnknownCount()
        var total = 0
        var stale = false
        for (row in samples) {
            val value = inboxJsonInt(row, "total_count", "server_total_count", "cached_total_count")
            if (!inboxCountsKnown(row) || value == null) return inboxUnknownCount()
            total += value
            if (row.optBoolean("counts_stale")) stale = true
        }
        return inboxServerCount((if (stale) "~" else "") + total, stale)
    }
    if (query.account.isBlank()) {
        val snapshots = counts.optJSONObject("snapshots")
        val included = enabled.filter { it.optBoolean("include_in_unified_inbox", true) }
        if (included.isEmpty()) return inboxUnknownCount()
        var total = 0
        var stale = false
        for (account in included) {
            val snapshot = snapshots?.optJSONObject(account.id)
            val known = snapshot?.optBoolean("known", false) == true
            val value = snapshot?.let { inboxJsonInt(it, "totalCount", "total_count") }
            if (!known || value == null) return inboxUnknownCount()
            total += value
            if (snapshot.optBoolean("stale", false)) stale = true
        }
        return inboxServerCount((if (stale) "~" else "") + total, stale)
    }
    val accountId = query.account
    if (query.folder == "INBOX") {
        val snapshot = counts.optJSONObject("snapshots")?.optJSONObject(accountId)
        if (snapshot != null) {
            val known = snapshot.optBoolean("known", false)
            val value = inboxJsonInt(snapshot, "totalCount", "total_count")
            if (!known || value == null) return inboxUnknownCount()
            val stale = snapshot.optBoolean("stale", false)
            return inboxServerCount((if (stale) "~" else "") + value, stale)
        }
        val folder = inboxFolderRow(folders[accountId].orEmpty(), "INBOX")
            ?: return inboxUnknownCount()
        val value = inboxJsonInt(folder, "total_count", "server_total_count", "cached_total_count")
        if (!inboxCountsKnown(folder) || value == null) return inboxUnknownCount()
        val stale = folder.optBoolean("counts_stale", false)
        return inboxServerCount((if (stale) "~" else "") + value, stale)
    }
    val folder = inboxFolderRow(folders[accountId].orEmpty(), query.folder)
        ?: return inboxUnknownCount()
    val value = inboxJsonInt(folder, "total_count", "server_total_count", "cached_total_count")
    if (!inboxCountsKnown(folder) || value == null) return inboxUnknownCount()
    val stale = folder.optBoolean("counts_stale", false)
    return inboxServerCount((if (stale) "~" else "") + value, stale)
}

// ── Account errors and drag move ────────────────────────────────────────────

internal data class InboxAccountAlert(
    val code: String, val kind: String, val labelKey: String, val titleKey: String,
    val bodyKey: String?, val actions: List<String>
)

internal fun inboxAccountAlert(account: JSONObject): InboxAccountAlert? {
    if (account.str("sync_error").isEmpty()) return null
    val code = account.str("sync_error_code")
    val provider = account.str("oauth_provider")
    val canSignIn = provider == "google" || provider == "microsoft"
    return when (code) {
        "ms_imap_disabled_personal" -> InboxAccountAlert(
            code, "imapOffPersonal", "Outlook에서 IMAP 켜기",
            "Outlook 개인 계정의 IMAP이 꺼져 있습니다.",
            "Outlook 웹 메일 설정에서 IMAP을 켠 뒤 다시 연결하세요.",
            listOf("openOutlook", "retry")
        )
        "ms_imap_disabled_work" -> InboxAccountAlert(
            code, "imapOffWork", "관리자가 IMAP을 켜야 합니다",
            "조직에서 IMAP 사용이 꺼져 있습니다.",
            "조직 관리자에게 Outlook 계정의 IMAP 사용을 요청하세요.",
            listOf("retry")
        )
        "oauth_reauth" -> InboxAccountAlert(
            code, "signIn",
            if (canSignIn) "다시 로그인" else "연결할 수 없음",
            if (provider == "google") "Google 계정에 다시 로그인하세요." else "메일 계정에 다시 로그인하세요.",
            "메일 서버가 로그인을 다시 요구합니다. 계정을 다시 연결하세요.",
            if (canSignIn) listOf("signIn") else listOf("retry")
        )
        "oauth_app_config" -> InboxAccountAlert(
            code, "appConfig", "연결할 수 없음",
            "메일 앱 설정을 확인해야 합니다.",
            "관리자가 OAuth 앱 설정을 고친 뒤 다시 시도하세요.",
            listOf("retry", "admin")
        )
        "auth_failed" -> InboxAccountAlert(
            code, "authFailed", "연결할 수 없음",
            "메일 서버 인증에 실패했습니다.",
            "계정 설정에서 로그인 정보를 확인한 뒤 다시 시도하세요.",
            listOf("edit", "retry")
        )
        else -> InboxAccountAlert(
            code, "connection", "연결할 수 없음",
            "메일 서버에 연결할 수 없습니다.",
            "네트워크와 서버 상태를 확인한 뒤 다시 시도하세요.",
            listOf("retry")
        )
    }
}

internal suspend fun inboxReconnectAccount(mail: Mailbox, id: String): String {
    val result = mail.api.request("POST", "/accounts/${encode(id)}/reconnect?wait=1") as JSONObject
    return when (result.str("connection")) {
        "connected" -> tr("메일 서버에 연결했습니다.")
        "failed" -> result.str("error").ifBlank { tr("메일 서버에 연결하지 못했습니다.") }
        else -> tr("서버에 연결하는 중입니다.")
    }
}

internal data class InboxMovePlan(
    val rows: List<JSONObject>, val otherAccount: Boolean, val alreadyThere: Int
) {
    val ids: List<String> get() = rows.map { it.id }
}

internal fun inboxMovePlan(
    rows: List<JSONObject>, targetAccountId: String, targetFolder: String
): InboxMovePlan {
    val other = rows.any { it.str("account_id") != targetAccountId }
    val eligible = rows.filter {
        it.str("account_id") == targetAccountId && it.str("folder") != targetFolder
    }
    val already = rows.count {
        it.str("account_id") == targetAccountId && it.str("folder") == targetFolder
    }
    return InboxMovePlan(eligible, other, already)
}

internal fun inboxDropMessages(
    mail: Mailbox, rows: List<JSONObject>, targetAccountId: String, targetFolder: String
): Boolean {
    val plan = inboxMovePlan(rows, targetAccountId, targetFolder)
    if (plan.otherAccount) mail.show(tr("다른 계정의 메일은 함께 이동할 수 없습니다."))
    if (plan.rows.isEmpty()) {
        if (!plan.otherAccount && plan.alreadyThere > 0) mail.show(tr("이미 이 폴더에 있는 메일입니다."))
        return false
    }
    mail.change(plan.rows, "move", targetFolder)
    return true
}

// ── Scroll position keys ────────────────────────────────────────────────────

internal data class InboxScrollPosition(val index: Int, val offset: Int)

internal fun inboxListKey(query: MailQuery, pageStart: Int = 0): String =
    listOf(
        query.account, query.folder, query.unread.toString(), query.category, query.sort,
        query.ascending.toString(), query.starredFirst.toString(), query.inFolder.toString(),
        pageStart
    ).joinToString("|")

internal fun inboxOriginKey(query: MailQuery, pageStart: Int = 0): String =
    inboxListKey(query.copy(search = ""), pageStart)

internal fun inboxRetryableInitialError(message: String): Boolean {
    if (message.isBlank()) return false
    val authMessages = setOf(
        tr("다시 로그인하세요."),
        tr("로그인 세션이 만료되었습니다. 다시 로그인하세요."),
        tr("사용자 이름 또는 비밀번호가 올바르지 않습니다.")
    )
    if (message in authMessages) return false
    val lower = message.lowercase()
    return "401" !in lower && "로그인" !in message
}

// ── Single-pane after-remove policy shared with the reader owner ─────────────
// MailScreen feeds the layout mode; the reader owner's Mailbox.advanceAfterRemoval should check
// `if (isSinglePaneNow()) { closeMessage(); return }` before nextRowAfterRemoval. Weak keys avoid
// retaining a closed or logged-out mailbox.
private val singlePaneModes = java.util.WeakHashMap<Mailbox, Boolean>()
private val singlePaneLock = Any()

internal fun Mailbox.markSinglePane(value: Boolean) {
    synchronized(singlePaneLock) {
        if (value) singlePaneModes[this] = true else singlePaneModes.remove(this)
    }
}

internal fun Mailbox.isSinglePaneNow(): Boolean =
    synchronized(singlePaneLock) { singlePaneModes[this] == true }
