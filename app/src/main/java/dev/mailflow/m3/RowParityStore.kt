package dev.mailflow.m3

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.WeakHashMap

// Per-mailbox row presentation state lives outside Mailbox.kt so row selection mode, last-viewed
// highlight, focus return, snippet overlays and the prefetch budget survive row recomposition
// without editing the Mailbox owner's file.
internal class RowParityState {
    var selectionMode by mutableStateOf(false)
    var emptySelectionIntent by mutableStateOf(false)
    var anchorIndex by mutableIntStateOf(-1)
    var lastViewedId by mutableStateOf<String?>(null)
    var focusReturnId by mutableStateOf<String?>(null)
    val snippets = mutableStateMapOf<String, String>()
    val budget = PrefetchBudget()
    val bodyCache = RowBodyCache()
    val prefetchMutex = Mutex()
    val previewAttempted = mutableSetOf<String>()
}

private val states = WeakHashMap<Mailbox, RowParityState>()
private val statesLock = Any()

internal fun rowState(mail: Mailbox): RowParityState = synchronized(statesLock) {
    states.getOrPut(mail) { RowParityState() }
}

// ── Selection mode (MA-011..019) ───────────────────────────────────────────

internal fun Mailbox.rowSelectionActive(): Boolean {
    val state = rowState(this)
    return selection.isNotEmpty() || (state.selectionMode && state.emptySelectionIntent)
}

internal fun Mailbox.startRowSelection() {
    val state = rowState(this)
    state.selectionMode = true
    state.emptySelectionIntent = selection.isEmpty()
    state.anchorIndex = -1
}

internal fun Mailbox.endRowSelection() {
    val state = rowState(this)
    selection = emptySet()
    state.selectionMode = false
    state.emptySelectionIntent = false
    state.anchorIndex = -1
}

internal fun Mailbox.selectAllRows(rows: List<JSONObject> = messages) {
    val state = rowState(this)
    selection = rowSelectionAll(rows)
    state.selectionMode = true
    state.emptySelectionIntent = false
    state.anchorIndex = -1
}

internal fun Mailbox.deselectAllRows() {
    val state = rowState(this)
    selection = emptySet()
    state.selectionMode = true
    state.emptySelectionIntent = true
    state.anchorIndex = -1
}

internal fun Mailbox.selectOnlyRow(row: JSONObject) {
    val state = rowState(this)
    selection = setOf(row.id)
    state.selectionMode = true
    state.emptySelectionIntent = false
    state.anchorIndex = rowIndexOf(messages, row.id)
}

internal fun Mailbox.toggleRowSelection(row: JSONObject, range: Boolean = false, rows: List<JSONObject> = messages) {
    val state = rowState(this)
    val result = if (range) rowSelectionRange(rows, selection, row.id, state.anchorIndex)
        else rowSelectionToggle(rows, selection, row.id, state.anchorIndex)
    if (result.rejected) show(tr("한 번에 최대 500개까지 선택할 수 있습니다."))
    selection = result.selection
    state.anchorIndex = result.anchorIndex
    state.selectionMode = true
    state.emptySelectionIntent = result.selection.isEmpty()
}

internal fun Mailbox.modifierRowSelection(row: JSONObject, shift: Boolean, rows: List<JSONObject> = messages) {
    val state = rowState(this)
    val result = rowSelectionModifier(rows, row.id, current?.id, shift)
    if (result.rejected) show(tr("한 번에 최대 500개까지 선택할 수 있습니다."))
    selection = result.selection
    state.anchorIndex = result.anchorIndex
    state.selectionMode = true
    state.emptySelectionIntent = result.selection.isEmpty()
}

internal fun Mailbox.syncRowSelectionState() {
    val state = rowState(this)
    if (selection.isEmpty() && state.selectionMode && !state.emptySelectionIntent) {
        state.selectionMode = false
        state.anchorIndex = -1
    }
}

internal fun Mailbox.resetRowParityForQuery() {
    val state = rowState(this)
    state.selectionMode = false
    state.emptySelectionIntent = false
    state.anchorIndex = -1
}

internal fun Mailbox.markRowViewed(id: String, focusReturn: String = id) {
    val state = rowState(this)
    state.lastViewedId = id
    state.focusReturnId = focusReturn
}

internal fun Mailbox.lastViewedRowId(): String? = rowState(this).lastViewedId
internal fun Mailbox.rowFocusReturnId(): String? = rowState(this).focusReturnId
internal fun Mailbox.clearRowFocusReturn() { rowState(this).focusReturnId = null }

internal fun Mailbox.rowSnippet(row: JSONObject): String =
    rowDisplaySnippet(row, rowState(this).snippets[row.id])

// ── Row open/compose/detach operations (CO-040/047/048, UI-030) ────────────

internal fun Mailbox.openRow(row: JSONObject) {
    if (query.search.isNotBlank()) recentSearches = inboxCommitRecentSearch(recentSearches, query.search)
    markRowViewed(row.id)
    open(row)
}

internal fun Mailbox.openInlineRow(row: JSONObject, parentId: String = "") {
    val head = parentId.ifBlank {
        messages.firstOrNull { it.id == row.id }?.id
            ?: messages.firstOrNull { it.str("thread_id").isNotBlank() && it.str("thread_id") == row.str("thread_id") }?.id
            ?: row.id
    }
    markRowViewed(row.id, focusReturn = head)
    open(row)
}

// List-menu forward: fetches the body only to build the quoted forward, never opening the reader.
// A failed fetch still opens an empty-quote forward when there are no attachments to lose;
// with attachments the server body is required, so the failure is shown instead of a broken draft.
internal fun Mailbox.composeForwardFromRow(row: JSONObject) {
    if (accounts.none { it.optBoolean("enabled", true) }) {
        page = Page.ACCOUNTS
        return
    }
    editors.firstOrNull { it.message?.id == row.id && it.mode == "forward" }?.let {
        restoreEditor(it)
        return
    }
    val source = ownMessageRow(row)
    scope.launch {
        val fetched = try {
            api.request("GET", "/mail/messages/${encode(row.id)}/body") as? JSONObject
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (row.optBoolean("has_attachments")) {
                show(e.userMessage())
                return@launch
            }
            null
        }
        val content = fetched ?: JSONObject()
        if (row.optBoolean("has_attachments") && (content.optJSONArray("attachments")?.length() ?: 0) == 0) {
            show(tr("원본 메일과 첨부파일을 모두 읽을 수 없습니다."))
            return@launch
        }
        composing = ComposeSeed(
            "forward", source, content, accountId = row.str("account_id"),
            defaultSender = prefs.str("defaultSender")
        )
    }
}

// Detach a list row into an independent reading window without opening it in the main pane.
internal fun Mailbox.detachRow(row: JSONObject) {
    val id = row.id
    if (id.isBlank()) return
    val saved = windows.firstOrNull { it.message.id == id }
    if (saved != null) {
        bringForward(saved)
        return
    }
    val source = ownMessageRow(row)
    scope.launch {
        try {
            val content = api.request("GET", "/mail/messages/${encode(id)}/body") as JSONObject
            val existing = windows.firstOrNull { it.message.id == id }
            if (existing != null) {
                bringForward(existing)
            } else {
                val shift = 24f * (windows.size % 5)
                windows.add(ReadingWindow(source, content).apply { x = 32f + shift; y = 12f + shift })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            show(e.userMessage())
        }
    }
}

// ── Prefetch (IN-059/060) ──────────────────────────────────────────────────

internal fun rowPrefetchTarget(mail: Mailbox, row: JSONObject): RowPrefetchTarget? {
    val state = rowState(mail)
    val account = mail.accounts.find { it.id == row.str("account_id") }
    val draft = row.optBoolean("is_draft") ||
        folderRoleOf(row, mail.accounts, mail.folders) == "drafts" ||
        mail.isDraft(row)
    val cached = state.bodyCache.has(row.id) || mail.cachedReaderBody(row.id) != null
    return describeRowPrefetch(row, account, draft, mail.current?.id == row.id, cached)
}

internal suspend fun prefetchRowBody(mail: Mailbox, row: JSONObject): String {
    if (mail.api.demo) return "skip"
    val state = rowState(mail)
    return state.prefetchMutex.withLock {
        val target = rowPrefetchTarget(mail, row) ?: return@withLock "skip"
        if (state.bodyCache.has(row.id) || mail.cachedReaderBody(row.id) != null) return@withLock "cached"
        if (!state.budget.take(target.account, target.perMinute)) return@withLock "skip"
        val policy = swipePrefetchPolicySnapshot(mail, mail.query)
        val outcome = try {
            val result = mail.api.request("GET", "/mail/messages/${encode(row.id)}/body?prefetch=1") as? JSONObject
            if (swipePrefetchPolicySnapshot(mail, mail.query) != policy) {
                "stale"
            } else if (result != null && (result.str("html").isNotBlank() || result.str("text").isNotBlank())) {
                state.bodyCache.put(row.id, result)
                mail.cacheReaderBody(row.id, result)
                val snippet = result.str("snippet").ifBlank {
                    result.str("text").replace(Regex("\\s+"), " ").trim().take(140)
                }
                if (snippet.isNotBlank()) state.snippets[row.id] = snippet
                "ok"
            } else "declined"
        } catch (e: PrefetchDeclined) {
            e.outcome
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val status = (e as? ApiError)?.status
            if (status == 429 || status == 503 || status == 504) "throttled" else "failed"
        }
        state.budget.note(target.account, outcome, target.perMinute)
        outcome
    }
}

internal suspend fun prefetchRowPreviewOnce(mail: Mailbox, row: JSONObject): String {
    if (mail.api.demo) return "skip"
    val state = rowState(mail)
    val id = row.id
    if (id.isBlank() || id in state.previewAttempted) return "skip"
    if (rowPrefetchTarget(mail, row) == null) return "skip"
    state.previewAttempted.add(id)
    val outcome = prefetchRowBody(mail, row)
    if (outcome == "skip") state.previewAttempted.remove(id)
    return outcome
}

internal fun Mailbox.takePrefetchedRowBody(id: String): JSONObject? = rowState(this).bodyCache.get(id)

internal fun Mailbox.clearRowPrefetch() {
    val state = rowState(this)
    state.budget.clear()
    state.bodyCache.clear()
    state.snippets.clear()
    state.previewAttempted.clear()
}
