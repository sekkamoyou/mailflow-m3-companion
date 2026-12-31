package dev.mailflow.m3

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

// ── Folder entry sync (NT-026 / web utils/folderSync.js) ───────────────────

internal const val FOLDER_SYNC_MIN_INTERVAL_MS = 30_000L
internal const val READER_PERIODIC_REFRESH_MS = 60_000L
internal const val READER_BODY_CACHE_MAX = 6

internal fun folderSyncKey(accountId: String, folder: String): String = "$accountId:$folder"

internal fun shouldSyncFolderOnEntry(
    accountId: String?, folder: String?, lastSyncedAt: Long?,
    now: Long = System.currentTimeMillis(), minIntervalMs: Long = FOLDER_SYNC_MIN_INTERVAL_MS,
    force: Boolean = false
): Boolean {
    if (accountId.isNullOrBlank()) return false
    if (folder.isNullOrBlank() || folder == "INBOX") return false
    if (force) return true
    if (lastSyncedAt == null) return true
    return now - lastSyncedAt >= minIntervalMs
}

internal fun roleViewFoldersFrom(response: JSONObject): List<JSONObject> =
    response.optJSONArray("roleFolders")?.objects().orEmpty()
        .filter { it.str("accountId").isNotBlank() && it.str("path").isNotBlank() }

// ── Body retry and bounded prefetch cache (RD-006/007/008) ─────────────────

private val transientBodyError = Regex(
    "not found|Command failed|Command canceled|timed out|ECONNRESET|socket hang up|EPIPE",
    RegexOption.IGNORE_CASE
)

internal fun isTransientBodyError(error: Throwable): Boolean {
    if (error is ApiError) return error.status == 404 || error.status >= 500
    return transientBodyError.containsMatchIn(error.message.orEmpty())
}

internal suspend fun fetchMessageBodyWithRetry(
    api: MailApi, id: String, attempts: Int = 2, delayMs: Long = 500L
): JSONObject {
    var attempt = 0
    while (true) {
        try {
            return api.request("GET", "/mail/messages/${encode(id)}/body") as JSONObject
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (attempt >= attempts || !isTransientBodyError(e)) throw e
            delay(delayMs * (1L shl attempt++))
        }
    }
}

internal fun mergeCachedReaderBody(
    current: Map<String, JSONObject>, id: String, body: JSONObject,
    maxEntries: Int = READER_BODY_CACHE_MAX
): Map<String, JSONObject> {
    if (id.isBlank()) return current
    val next = LinkedHashMap<String, JSONObject>()
    current.forEach { (key, value) -> if (key != id) next[key] = value }
    next[id] = body
    while (next.size > maxEntries.coerceAtLeast(1)) {
        next.remove(next.keys.first())
    }
    return next
}

// ── Serialized preference saves with merge and retry (UI-003) ──────────────

internal class PrefSaveQueue(
    private val scope: CoroutineScope,
    private val send: suspend (JSONObject) -> JSONObject,
    private val applied: (JSONObject, JSONObject) -> Unit,
    private val busy: (Boolean) -> Unit,
    private val failed: (Throwable) -> Unit
) {
    private var pending: JSONObject? = null
    private var job: Job? = null
    private var saving = false
    var lastError: String = ""
        private set
    val hasPending: Boolean get() = pending != null
    val isSaving: Boolean get() = saving

    fun enqueue(changes: JSONObject) {
        if (changes.length() == 0) return
        pending = merged(pending, changes)
        start()
    }

    fun retry() = start()
    fun flush() = start()

    fun cancel() {
        job?.cancel()
        job = null
        pending = null
        saving = false
        lastError = ""
        busy(false)
    }

    fun pendingHas(key: String): Boolean = pending?.has(key) == true
    fun pendingSnapshot(): JSONObject? = pending?.let { JSONObject(it.toString()) }

    private fun start() {
        if (saving || pending == null) return
        saving = true
        busy(true)
        job = scope.launch {
            try {
                while (true) {
                    val batch = pending ?: break
                    pending = null
                    try {
                        val result = send(batch)
                        lastError = ""
                        applied(batch, result)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        pending = merged(batch, pending)
                        lastError = e.userMessage()
                        failed(e)
                        break
                    }
                }
            } finally {
                job = null
                saving = false
                busy(false)
            }
        }
    }

    private fun merged(base: JSONObject?, newer: JSONObject?): JSONObject? {
        if (base == null) return newer?.let { JSONObject(it.toString()) }
        val result = JSONObject(base.toString())
        newer?.keys()?.forEach { key -> result.put(key, newer.opt(key)) }
        return result
    }
}

// ── Conversation printing (RD-075) ─────────────────────────────────────────

internal data class ConversationPrintResult(
    val entries: List<MailPrintEntry>,
    val failed: List<JSONObject>
)

internal fun conversationPrintFailureNotice(failed: List<JSONObject>): String {
    val names = failed.take(3).joinToString(", ") { message ->
        message.str("subject").ifBlank { tr("(제목 없음)") }.take(80)
    }
    val more = if (failed.size > 3) " …" else ""
    return tr("일부 메일의 본문을 불러오지 못했습니다: {1}{2}", names, more)
}

private fun failedConversationPrintBody(): JSONObject =
    json("text" to tr("이 메일의 본문을 불러오지 못해 인쇄하지 못했습니다."), "bodyUnavailable" to true)

internal suspend fun collectConversationPrintResult(
    mail: Mailbox, row: JSONObject, currentBody: JSONObject?
): ConversationPrintResult {
    val threadId = row.str("thread_id")
    val unified = mail.readerQueryFor(row).account.isBlank()
    val rows = if (threadId.isBlank()) listOf(row) else {
        val existing = mail.conversation
        val all = if (existing.isNotEmpty()) existing else {
            val data = mail.api.request("GET", "/mail/thread?id=${encode(threadId)}&unified=$unified") as JSONObject
            data.getJSONArray("messages").objects()
        }
        val scoped = if (unified) all else all.filter { it.str("account_id") == row.str("account_id") }
        (if (scoped.isEmpty()) listOf(row) else scoped).distinctBy { it.id }
    }
    val entries = mutableListOf<MailPrintEntry>()
    val failed = mutableListOf<JSONObject>()
    for (message in rows) {
        val body = when {
            message.id == row.id && currentBody != null -> currentBody
            else -> mail.cachedReaderBody(message.id) ?: try {
                fetchMessageBodyWithRetry(mail.api, message.id, attempts = 1).also {
                    mail.cacheReaderBody(message.id, it)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        if (body != null) {
            entries.add(MailPrintEntry(message, body))
        } else {
            // Never silently drop a message from the printed conversation: keep its place and
            // print an explicit unavailable notice under its headers, and report it to the UI.
            failed.add(message)
            entries.add(MailPrintEntry(message, failedConversationPrintBody()))
        }
    }
    if (entries.isEmpty() && currentBody != null) entries.add(MailPrintEntry(row, currentBody))
    return ConversationPrintResult(entries, failed)
}

internal suspend fun collectConversationPrintEntries(
    mail: Mailbox, row: JSONObject, currentBody: JSONObject?
): List<MailPrintEntry> = collectConversationPrintResult(mail, row, currentBody).entries

// ── Diagnostics event payloads (AD-116) ───────────────────────────────────

internal fun newMessagesDiagnostic(data: JSONObject): JSONObject {
    val folder = data.str("folder").ifEmpty { "INBOX" }
    return json(
        "category" to "event", "type" to "new_messages", "accountId" to data.str("accountId"),
        "isInbox" to (folder == "INBOX"), "count" to data.optInt("count"),
        "alertCount" to data.optInt("alertCount", data.optInt("count"))
    )
}

internal fun reconnectDiagnostic(): JSONObject = json("category" to "ws", "type" to "reconnect")

// ── Inbox categories and folder sync planning helpers ─────────────────────

internal fun folderSyncTargetsForView(
    view: MailQuery, roleFolders: List<JSONObject>, folderSyncedAt: Map<String, Long>,
    now: Long = System.currentTimeMillis()
): List<Pair<String, String>> {
    if (view.search.isNotBlank()) return emptyList()
    val targets: List<Pair<String, String>> = when {
        view.roleView -> roleFolders.map { it.str("accountId") to it.str("path") }
        view.account.isNotBlank() && !view.folder.startsWith("role:") -> listOf(view.account to view.folder)
        else -> emptyList()
    }
    return targets.filter { (accountId, path) ->
        shouldSyncFolderOnEntry(accountId, path, folderSyncedAt[folderSyncKey(accountId, path)], now)
    }
}

// AU-048: keep only the selected message id, scoped to the exact server origin and user id.
// `armed` is set only when this session locks, so an ordinary cold launch or manual close never
// restores a message. The host may call pending/consume only after an authenticated unlock.
internal object ReaderSelectionStore {
    private const val PREFS = "reader-selection"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    internal fun owner(mail: Mailbox): String =
        ((mail.api as? HttpMailApi)?.origin ?: "demo") + "\n" + mail.user.str("id")

    fun remember(context: Context, mail: Mailbox, messageId: String) {
        if (mail.api.demo || messageId.isBlank()) return
        prefs(context.applicationContext).edit {
            putString("owner", owner(mail))
            putString("messageId", messageId)
            putBoolean("armed", false)
        }
    }

    // Called at the moment the screen locks; an empty selection clears any earlier message.
    fun armLock(context: Context, mail: Mailbox, messageId: String) {
        if (mail.api.demo) return
        val id = messageId.trim()
        if (id.isBlank()) {
            clear(context)
            return
        }
        prefs(context.applicationContext).edit(commit = true) {
            putString("owner", owner(mail))
            putString("messageId", id)
            putBoolean("armed", true)
        }
    }

    fun pending(context: Context, mail: Mailbox): String? {
        if (mail.api.demo) return null
        val prefs = prefs(context.applicationContext)
        if (!prefs.getBoolean("armed", false)) return null
        if (prefs.getString("owner", null) != owner(mail)) return null
        return prefs.getString("messageId", null)?.takeIf { it.isNotBlank() }
    }

    // Atomic single-use read for the unlock flow: clears the slot (including another owner's
    // stale entry) before any network request so a failed/stale restore cannot be retried later.
    fun consumePending(context: Context, mail: Mailbox): String? {
        if (mail.api.demo) return null
        val prefs = prefs(context.applicationContext)
        val id = if (prefs.getBoolean("armed", false) && prefs.getString("owner", null) == owner(mail)) {
            prefs.getString("messageId", null)?.takeIf { it.isNotBlank() }
        } else null
        prefs.edit(commit = true) { clear() }
        return id
    }

    fun clear(context: Context) {
        prefs(context.applicationContext).edit(commit = true) { clear() }
    }
}
