package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

internal const val BULK_LIMIT = 500
internal const val UNDO_TIMEOUT_MS = 10_000L

internal class PartialMutationException(
    val failedIds: Set<String>,
    cause: Throwable
) : Exception(cause.message, cause)

private val spamNamePattern = Regex(
    """(spam|junk|bulk|indesiderata|spamverdacht|courrier\s*ind|posta\s*indesiderata)""",
    RegexOption.IGNORE_CASE
)

private val copySystemNames = setOf(
    "inbox", "sent", "drafts", "trash", "spam", "junk", "archive", "all mail", "starred", "important"
)
private val copySystemUses = setOf("inbox", "sent", "drafts", "trash", "junk", "archive", "all", "flagged")

internal fun folderRoleOf(row: JSONObject, accounts: List<JSONObject>, folders: Map<String, List<JSONObject>>): String {
    val id = row.str("account_id")
    val path = row.str("folder")
    val mapping = accounts.find { it.id == id }?.optJSONObject("folder_mappings")
    val special = folders[id]?.find { it.str("path") == path }?.str("special_use")?.removePrefix("\\")?.lowercase()
    val role = listOf("drafts", "trash", "spam", "junk", "sent", "archive").find { mapping?.str(it) == path }
        ?: special?.takeIf { it.isNotEmpty() }
        ?: path.lowercase().removePrefix("[gmail]/").removePrefix("[google mail]/")
    return when (role) {
        "deleted items", "deleted messages", "deleted", "bin" -> "trash"
        "junk", "junk email", "junk e-mail", "junk mail", "bulk mail" -> "spam"
        "sent items", "sent messages", "sent mail" -> "sent"
        "draft" -> "drafts"
        "archives" -> "archive"
        else -> role
    }
}

internal fun folderKind(path: String, specialUse: String, mapping: JSONObject?): String {
    val special = specialUse.removePrefix("\\").lowercase()
    when {
        "sent" in special -> return "sent"
        "trash" in special || "deleted" in special -> return "trash"
        "draft" in special -> return "draft"
        "spam" in special || "junk" in special -> return "spam"
    }
    for (role in listOf("sent" to "sent", "trash" to "trash", "drafts" to "draft", "spam" to "spam")) {
        if (mapping?.str(role.first) == path) return role.second
    }
    val lower = path.lowercase().removePrefix("[gmail]/").removePrefix("[google mail]/")
    return when (lower) {
        "sent", "sent items", "sent mail", "sent messages" -> "sent"
        "trash", "deleted items", "deleted messages", "bin" -> "trash"
        "drafts", "draft" -> "draft"
        "spam", "junk", "junk e-mail", "junk email", "junk mail", "bulk mail" -> "spam"
        else -> "folder"
    }
}

internal fun folderParentLabel(folder: JSONObject): String {
    val path = folder.str("path")
    val delimiter = folder.str("delimiter").ifBlank { "/" }
    val index = path.lastIndexOf(delimiter)
    if (index <= 0) return ""
    return path.substring(0, index).split(delimiter).filter { it.isNotEmpty() }.joinToString(" / ")
}

// A folder is spam-like when the account maps it as spam, the server marks it \Junk, or its
// name/path matches the same multilingual pattern the server uses. Null means the folder list
// has not loaded yet, which callers must treat as pending rather than "not spam".
internal fun spamFolderPaths(account: JSONObject?, folders: List<JSONObject>?): Set<String>? {
    val mapped = account?.optJSONObject("folder_mappings")?.str("spam").orEmpty()
    if (mapped.isNotBlank()) return setOf(mapped)
    if (folders == null) return null
    return folders.filter { folder ->
        val special = folder.str("special_use").trim()
        special.equals("\\Junk", ignoreCase = true) ||
            spamNamePattern.containsMatchIn(folder.str("name").ifBlank { folder.str("path").substringAfterLast('/') }) ||
            spamNamePattern.containsMatchIn(folder.str("path").substringAfterLast('/'))
    }.map { it.str("path") }.filter { it.isNotBlank() }.toSet()
}

internal data class SelectionSpam(val action: String, val enabled: Boolean, val pending: Boolean)

internal fun selectionSpamAction(messages: List<JSONObject>, pathsFor: (String) -> Set<String>?): SelectionSpam {
    if (messages.isEmpty()) return SelectionSpam("spam", false, false)
    var inSpam = 0
    var pending = false
    var missingFolder = false
    for (message in messages) {
        val paths = pathsFor(message.str("account_id"))
        if (paths == null) {
            pending = true
            continue
        }
        if (message.str("folder") in paths) inSpam += 1
        else if (paths.isEmpty()) missingFolder = true
    }
    if (inSpam == messages.size) return SelectionSpam("ham", true, false)
    return SelectionSpam("spam", inSpam == 0 && !pending && !missingFolder, pending)
}

internal fun Mailbox.spamPaths(accountId: String): Set<String>? =
    spamFolderPaths(accounts.find { it.id == accountId }, folders[accountId])

internal fun Mailbox.selectionSpam(rows: List<JSONObject>): SelectionSpam =
    selectionSpamAction(rows) { spamPaths(it) }

internal fun Mailbox.isSpamRow(row: JSONObject): Boolean =
    spamPaths(row.str("account_id"))?.contains(row.str("folder")) == true

internal fun canCopyFolder(folder: JSONObject, account: JSONObject?, sourceFolder: String): Boolean {
    if (account == null || !account.optBoolean("enabled", true)) return false
    val path = folder.str("path")
    if (path.isBlank() || path == sourceFolder || folder.optBoolean("no_select")) return false
    val use = folder.str("special_use").replace("\\", "").lowercase()
    if (use in copySystemUses) return false
    if (folder.str("name").lowercase() in copySystemNames) return false
    val mapping = account.optJSONObject("folder_mappings")
    if (mapping != null && mapping.keys().asSequence().any { mapping.str(it) == path }) return false
    return true
}

internal fun Mailbox.isThreadRow(row: JSONObject): Boolean =
    threaded && row.str("thread_id").isNotBlank() && row.optInt("message_count") > 1

internal fun Mailbox.isThreadRowSnapshot(row: JSONObject, threadedView: Boolean): Boolean =
    threadedView && row.str("thread_id").isNotBlank() && row.optInt("message_count") > 1

internal suspend fun MailApi.threadMessages(row: JSONObject, unified: Boolean): List<JSONObject> {
    val data = request("GET", "/mail/thread?id=${encode(row.str("thread_id"))}&unified=$unified") as JSONObject
    return data.getJSONArray("messages").objects().distinctBy { it.id }
}

internal suspend fun MailApi.threadMembers(
    row: JSONObject,
    isThread: Boolean,
    unified: Boolean,
    accountId: String?
): List<JSONObject> {
    if (!isThread) return listOf(row)
    val all = this.threadMessages(row, unified)
    val scoped = if (accountId.isNullOrEmpty()) all else all.filter { it.str("account_id") == accountId }
    if (all.none { it.id == row.id } || scoped.none { it.id == row.id }) return listOf(row)
    return scoped
}

internal fun isBinned(message: JSONObject, accounts: List<JSONObject>, folders: Map<String, List<JSONObject>>): Boolean {
    if (message.str("folder").isBlank()) return false
    val role = folderRoleOf(message, accounts, folders)
    return role == "trash" || role == "spam" ||
        Regex("""^(?:\[gmail\]/|\[google mail\]/)?(?:trash|bin|deleted items|deleted messages|spam|junk|junk e-?mail|junk mail|bulk mail)$""", RegexOption.IGNORE_CASE)
            .matches(message.str("folder"))
}

internal fun keepDraftsApart(
    messages: List<JSONObject>,
    anchorId: String,
    accounts: List<JSONObject>,
    folders: Map<String, List<JSONObject>>
): List<JSONObject> {
    if (messages.isEmpty()) return emptyList()
    val anchor = messages.find { it.id == anchorId } ?: return emptyList()
    if (anchor.id.isBlank()) return emptyList()
    val anchorIsDraft = anchor.optBoolean("is_draft") == true
    val anchorBinned = isBinned(anchor, accounts, folders)
    fun trashElsewhere(message: JSONObject): Boolean =
        message.optBoolean("in_trash") && !(message.str("account_id") == anchor.str("account_id") &&
            message.str("folder") == anchor.str("folder"))
    fun keep(withMark: Boolean) = messages.filter { message ->
        message.optBoolean("is_draft") == anchorIsDraft &&
            (anchorBinned || !(isBinned(message, accounts, folders) || (withMark && trashElsewhere(message))))
    }
    val kept = keep(true)
    if (kept.isNotEmpty()) return kept
    return if (keep(false).isNotEmpty()) emptyList() else messages
}

internal fun canRestoreRemovedRow(viewUnchanged: Boolean, position: Int): Boolean =
    viewUnchanged && position >= 0

internal fun nextRowAfterRemoval(
    messages: List<JSONObject>,
    currentId: String,
    removed: Set<String>,
    afterRemove: String,
    singlePane: Boolean = false
): JSONObject? {
    if (singlePane) return null
    val index = messages.indexOfFirst { it.id == currentId }
    if (index < 0) return null
    val order = when (afterRemove) {
        "next" -> listOf(index + 1, index - 1)
        "previous" -> listOf(index - 1, index + 1)
        else -> emptyList()
    }
    return order.asSequence().mapNotNull { messages.getOrNull(it) }.firstOrNull { it.id !in removed }
}

internal data class ArchiveScope(val account: String, val folder: String) {
    fun matches(row: JSONObject, accounts: List<JSONObject>, folders: Map<String, List<JSONObject>>): Boolean {
        if (account.isNotBlank() && row.str("account_id") != account) return false
        return if (folder.startsWith("role:")) {
            folderRoleOf(row, accounts, folders) == folder.removePrefix("role:")
        } else row.str("folder") == folder
    }
}

internal fun Mailbox.archiveScope(): ArchiveScope {
    val account = query.account
    val folder = if (account.isNotBlank()) query.folder
        else if (query.folder.startsWith("role:")) query.folder else "INBOX"
    return ArchiveScope(account, folder)
}

internal fun archiveTargetRows(
    anchor: JSONObject,
    members: List<JSONObject>,
    scope: ArchiveScope,
    isThread: Boolean,
    accounts: List<JSONObject>,
    folders: Map<String, List<JSONObject>>
): List<JSONObject> {
    if (!isThread) return listOf(anchor)
    val seen = mutableSetOf<String>()
    val result = mutableListOf<JSONObject>()
    for (candidate in members) {
        if (candidate.id.isBlank() || !scope.matches(candidate, accounts, folders)) continue
        if (seen.add(candidate.id)) result.add(candidate)
    }
    if (anchor.id.isNotBlank() && scope.matches(anchor, accounts, folders) && seen.add(anchor.id)) result.add(anchor)
    return result.ifEmpty { listOf(anchor) }
}

internal suspend fun collectThreadTargets(
    api: MailApi,
    rows: List<JSONObject>,
    threadFlags: Map<String, Boolean>,
    unified: Boolean,
    accounts: List<JSONObject>,
    folders: Map<String, List<JSONObject>>,
    mode: String,
    scope: ArchiveScope,
    targetFolder: String = ""
): List<JSONObject> {
    val result = LinkedHashMap<String, JSONObject>()
    for (row in rows) {
        val isThread = threadFlags[row.id] == true
        result.putIfAbsent(row.id, row)
        if (!isThread) continue
        val fetched = api.threadMessages(row, unified)
        if (fetched.none { it.id == row.id }) continue
        when (mode) {
            "delete" -> {
                // Outside the unified inbox a thread row stands for this account's copies only.
                val scoped = if (unified) fetched else fetched.filter { it.str("account_id") == row.str("account_id") }
                if (scoped.none { it.id == row.id }) continue
                keepDraftsApart(scoped, row.id, accounts, folders)
                    .forEach { if (it.id.isNotBlank()) result.putIfAbsent(it.id, it) }
            }
            "move" -> {
                // A folder path is account-specific: moving a conversation never takes another account's copies.
                val scoped = fetched.filter { it.str("account_id") == row.str("account_id") }
                if (scoped.none { it.id == row.id }) continue
                keepDraftsApart(scoped, row.id, accounts, folders)
                    .filter { it.str("account_id") == row.str("account_id") }
                    .forEach { if (it.id.isNotBlank()) result.putIfAbsent(it.id, it) }
            }
            "archive" -> {
                val scoped = if (unified) fetched else fetched.filter { it.str("account_id") == row.str("account_id") }
                if (scoped.none { it.id == row.id }) continue
                archiveTargetRows(row, scoped, scope, true, accounts, folders)
                    .forEach { if (it.id.isNotBlank()) result.putIfAbsent(it.id, it) }
            }
        }
    }
    return result.values.toList()
}

internal data class CopyPlan(val targets: List<JSONObject>, val alreadyThere: Boolean)

internal suspend fun copyTargets(api: MailApi, row: JSONObject, targetFolder: String): CopyPlan {
    val threadId = row.str("thread_id")
    if (threadId.isBlank() || (row.has("message_count") && row.optInt("message_count") <= 1)) {
        if (row.str("folder") == targetFolder) return CopyPlan(emptyList(), true)
        return CopyPlan(listOf(row), false)
    }
    val data = api.request("GET", "/mail/thread?id=${encode(threadId)}&unified=false") as JSONObject
    val all = data.getJSONArray("messages").objects()
    if (all.none { it.id == row.id }) {
        if (row.str("folder") == targetFolder) return CopyPlan(emptyList(), true)
        return CopyPlan(listOf(row), false)
    }
    val seen = mutableSetOf<String>()
    val targets = all.filter { candidate ->
        if (candidate.id.isBlank()) return@filter false
        if (candidate.str("account_id") != row.str("account_id") || candidate.str("folder") == targetFolder) return@filter false
        val key = candidate.str("message_id").ifBlank { candidate.id }
        key.isNotBlank() && seen.add(key)
    }
    if (targets.isNotEmpty()) return CopyPlan(targets, false)
    if (row.str("folder") == targetFolder) return CopyPlan(emptyList(), true)
    return CopyPlan(listOf(row), false)
}

internal data class UnsubscribeOutcome(val kind: String, val target: String = "")

internal fun unsubscribeOutcome(result: JSONObject): UnsubscribeOutcome = when (result.str("type")) {
    "one-click" -> UnsubscribeOutcome("done")
    "url" -> result.str("url").takeIf { it.isNotBlank() }?.let { UnsubscribeOutcome("open", it) }
        ?: UnsubscribeOutcome("error")
    "mailto" -> result.str("mailto").takeIf { it.isNotBlank() }?.let { UnsubscribeOutcome("open", it) }
        ?: UnsubscribeOutcome("error")
    else -> UnsubscribeOutcome("error")
}

internal sealed interface UnsubscribeTarget {
    data class Browser(val url: String) : UnsubscribeTarget
    data class Mail(val mailto: String) : UnsubscribeTarget
}

// Revalidate at the moment the external app is opened: only an HTTPS link or a mailto that
// passes the reader's link checks is allowed.
internal fun safeUnsubscribeTarget(raw: String): UnsubscribeTarget? {
    val value = raw.trim()
    if (value.isEmpty()) return null
    val checked = readerLink(value) ?: return null
    return when {
        value.startsWith("https://", ignoreCase = true) && checked.startsWith("https://", ignoreCase = true) ->
            UnsubscribeTarget.Browser(checked)
        value.startsWith("mailto:", ignoreCase = true) -> UnsubscribeTarget.Mail(value)
        else -> null
    }
}

internal fun canShowUnsubscribeNotice(row: JSONObject, doneIds: Set<String>): Boolean =
    row.str("list_unsubscribe").isNotBlank() && row.str("unsubscribed_at").isBlank() && row.id !in doneIds

internal fun autoOpenReplyDraftAllowed(
    prefs: JSONObject, query: MailQuery, row: JSONObject, webScope: Boolean = false
): Boolean =
    prefs.optBoolean("autoOpenReplyDrafts") && query.folder.equals("INBOX", ignoreCase = true) &&
        (webScope || query.search.isBlank()) &&
        row.str("folder").equals("INBOX", ignoreCase = true) &&
        (query.account.isBlank() || query.account == row.str("account_id"))

// ── Reply draft indicators and saved-draft opening (CO-130..133) ───────────

internal data class ReplyDraftStatus(
    val exists: Boolean = false,
    val error: String = "",
    val accountId: String = "",
    val source: String = "cached",
    val stale: Boolean = false
)

internal fun replyDraftIndicatorEligible(row: JSONObject, query: MailQuery): Boolean =
    query.folder.equals("INBOX", ignoreCase = true) &&
        row.str("folder").equals("INBOX", ignoreCase = true) &&
        (query.account.isBlank() || row.str("account_id") == query.account)

internal fun replyDraftVisible(row: JSONObject, folder: String, status: ReplyDraftStatus?): Boolean =
    folder.equals("INBOX", ignoreCase = true) &&
        row.str("folder").equals("INBOX", ignoreCase = true) &&
        status != null && (status.exists || status.error.isNotBlank())

internal fun replyDraftIndicatorIds(
    messages: List<JSONObject>, current: JSONObject?, query: MailQuery
): List<String> {
    val ids = LinkedHashSet<String>()
    if (!query.folder.equals("INBOX", ignoreCase = true)) return emptyList()
    for (row in messages) if (replyDraftIndicatorEligible(row, query) && row.id.isNotBlank()) ids.add(row.id)
    if (current != null && replyDraftIndicatorEligible(current, query) && current.id.isNotBlank()) ids.add(current.id)
    return ids.toList()
}

internal fun replyDraftIndicatorBatches(ids: List<String>): List<List<String>> =
    ids.filter { it.isNotBlank() }.distinct().chunked(100)

internal fun replyDraftIndicatorPayload(
    ids: List<String>, threaded: Boolean, accountId: String
): JSONObject {
    val array = JSONArray()
    ids.forEach { array.put(it) }
    val payload = json("ids" to array, "threaded" to threaded)
    if (accountId.isNotBlank()) payload.put("accountId", accountId)
    return payload
}

internal fun replyDraftOpenPath(rowId: String, threaded: Boolean, accountId: String): String =
    "/mail/messages/${encode(rowId)}/reply-draft?open=true&threaded=$threaded" +
        if (accountId.isNotBlank()) "&accountId=${encode(accountId)}" else ""

internal fun replyDraftIdentity(draft: JSONObject): String =
    JSONArray().put(draft.str("account_id")).put(draft.str("folder"))
        .put(draft.opt("uid")?.toString().orEmpty())
        .put(draft.str("message_id")).put(draft.str("uid_validity")).toString()

internal fun composeSeedDraftIdentity(seed: ComposeSeed?): String? {
    if (seed == null || seed.mode != "draft") return null
    val base = seed.message ?: return null
    val copy = seed.session?.savedCopy
    val identity = JSONObject()
    identity.put("account_id", copy?.str("account_id")?.ifBlank { null } ?: base.str("account_id"))
    identity.put("folder", copy?.str("folder")?.ifBlank { null } ?: base.str("folder"))
    identity.put("uid", copy?.optLong("uid")?.takeIf { it > 0 }?.toString() ?: base.opt("uid")?.toString().orEmpty())
    identity.put("message_id", base.str("message_id"))
    identity.put("uid_validity", base.str("uid_validity"))
    return replyDraftIdentity(identity)
}

internal fun replyDraftMatchesSeed(seed: ComposeSeed?, draft: JSONObject): Boolean =
    seed != null && composeSeedDraftIdentity(seed) == replyDraftIdentity(draft)

internal fun composeSeedHasPendingData(seed: ComposeSeed): Boolean {
    val session = seed.session
    if (session != null) return session.dirty || seed.files.isNotEmpty()
    return seed.to.isNotBlank() || seed.cc.isNotBlank() || seed.bcc.isNotBlank() ||
        seed.subject.isNotBlank() || seed.text.isNotBlank() || seed.files.isNotEmpty() ||
        seed.mode == "draft" || seed.restore != null
}

internal suspend fun fetchReplyDraft(
    api: MailApi,
    row: JSONObject,
    threaded: Boolean,
    accountId: String
): ComposeSeed? {
    if (api.demo || !row.str("folder").equals("INBOX", ignoreCase = true)) return null
    val result = api.request("GET", replyDraftOpenPath(row.id, threaded, accountId)) as JSONObject
    val draft = result.optJSONObject("draft") ?: return null
    require(draft.optBoolean("attachments_complete")) {
        tr("첨부파일을 확인할 수 없습니다. 임시보관함에서 열어 주세요.")
    }
    return ComposeSeed("draft", draft, result.getJSONObject("body"), accountId = draft.str("account_id"))
}

internal suspend fun lookupAutoReplyDraft(
    api: MailApi,
    row: JSONObject,
    threaded: Boolean,
    accountId: String
): ComposeSeed? {
    if (api.demo) return null
    val indicators = json("ids" to JSONArray().put(row.id), "threaded" to threaded)
    if (accountId.isNotBlank()) indicators.put("accountId", accountId)
    val data = api.request("POST", "/mail/reply-drafts/indicators", indicators) as JSONObject
    val exists = data.optJSONObject("indicators")?.optJSONObject(row.id)?.optBoolean("exists") == true
    if (!exists) return null
    return fetchReplyDraft(api, row, threaded, accountId)
}

internal fun snoozeTarget(target: String): Instant {
    val until = runCatching { Instant.parse(target) }.getOrNull()
        ?: error(tr("다시 알림 시간을 확인하세요."))
    check(until.isAfter(Instant.now())) { tr("다시 알림 시간이 지났습니다.") }
    return until
}

internal suspend fun bulkRequest(
    api: MailApi,
    ids: List<String>,
    action: String,
    target: String = ""
): JSONObject {
    val key = when (action) {
        "delete" -> "deleted"
        "move" -> "moved"
        "archive" -> "archived"
        else -> error(tr("지원하지 않는 메일 작업입니다."))
    }
    val all = mutableListOf<String>()
    var noArchive = 0
    for (batch in ids.chunked(BULK_LIMIT)) {
        val payload = json("ids" to JSONArray(batch))
        if (action == "move") payload.put("folder", target)
        val result = api.request("POST", "/mail/messages/bulk-$action", payload) as JSONObject
        all.addAll(result.optJSONArray(key)?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it).takeIf { id -> id.isNotBlank() } }
        }.orEmpty())
        noArchive += result.optJSONArray("noArchiveFolder")?.length() ?: 0
    }
    return json("ids" to JSONArray(all), "noArchiveFolder" to noArchive)
}

internal suspend fun singleOrBulkDelete(api: MailApi, rows: List<JSONObject>, targets: List<JSONObject>, single: Boolean) {
    if (single && targets.size == 1) {
        api.request("DELETE", "/mail/messages/${encode(targets[0].id)}")
        return
    }
    val ids = targets.map { it.id }.filter { it.isNotBlank() }.distinct()
    if (ids.isEmpty()) return
    val result = bulkRequest(api, ids, "delete")
    val deleted = result.optJSONArray("ids")?.let { array -> (0 until array.length()).map { array.getString(it) } }.orEmpty().toSet()
    val missing = ids.filter { it !in deleted }
    if (missing.isNotEmpty()) {
        val visibleFailed = rows.filter { it.id in missing }.map { it.id }.toSet()
        throw PartialMutationException(visibleFailed, IllegalStateException(
            tr("선택한 메일 {1}개 중 {2}개를 처리했습니다.", ids.size, deleted.size)
        ))
    }
}
