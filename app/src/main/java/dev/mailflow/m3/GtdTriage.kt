package dev.mailflow.m3

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

// Pure display/triage helpers and the small shared controller state for the GTD surfaces.
// Kept separate from GtdScreen so the desktop panel, inbox tabs and the full-screen GTD view
// all agree on waiting merge, aging, counts, selection and row actions.

internal val gtdStateOrder = listOf("todo", "watch", "delegated", "reference", "someday")
internal val gtdDisplayOrder = listOf("todo", "waiting", "reference", "someday")
internal const val GTD_STALE_DAYS = 14

internal fun gtdParseInstant(date: String?): Instant? {
    val value = date?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching { Instant.parse(value) }.getOrNull()
        ?: runCatching { LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant() }.getOrNull()
}

internal fun gtdSortMillis(date: String?): Long = gtdParseInstant(date)?.toEpochMilli() ?: Long.MIN_VALUE

internal fun gtdAgingDays(date: String?, now: Long = System.currentTimeMillis()): Int? {
    val instant = gtdParseInstant(date) ?: return null
    val elapsed = (now - instant.toEpochMilli()).coerceAtLeast(0L)
    return (elapsed / 86_400_000L).toInt()
}

internal fun gtdAgingLabel(days: Int): String = "⏱ ${days}d"

internal fun gtdSectionLabel(key: String): String =
    if (key == "waiting") tr("대기 중") else gtdNames[key] ?: key

internal fun gtdSectionState(key: String): String = if (key == "waiting") "watch" else key

internal data class GtdDisplayRow(
    val message: JSONObject,
    val section: String,
    val states: List<String>,
    val kind: String,
    val agingDate: String,
    val unread: Boolean,
    val sender: String
)

internal data class GtdDisplaySection(
    val key: String,
    val label: String,
    val total: Int,
    val unread: Int,
    val rows: List<GtdDisplayRow>
)

internal data class GtdPreview(
    val rows: List<GtdDisplayRow>,
    val limit: Int,
    val available: Int,
    val total: Int,
    val expandable: Boolean,
    val bounded: Boolean
)

private fun JSONObject.sectionThreads(): List<JSONObject> =
    optJSONArray("threads")?.objects().orEmpty()

private fun JSONObject.sectionCount(key: String): Int = optInt(key).coerceAtLeast(0)

private fun gtdThreadIdentity(row: JSONObject): String =
    row.str("message_id").ifBlank { row.id }

private fun gtdSender(row: JSONObject): String =
    row.str("from_name").ifBlank { row.str("from_email") }

internal fun gtdDisplaySections(sections: JSONObject?, now: Long = System.currentTimeMillis()): List<GtdDisplaySection> {
    val source = sections ?: JSONObject()
    val watch = source.optJSONObject("watch")
    val delegated = source.optJSONObject("delegated")

    // Waiting merges watch+delegated. The same Message-ID (even across accounts) is one row;
    // the newest head owns display, both kinds are kept, and aging uses the older date.
    val tagged = buildList {
        watch?.sectionThreads()?.forEach { add("watch" to it) }
        delegated?.sectionThreads()?.forEach { add("delegated" to it) }
    }.sortedByDescending { gtdSortMillis(it.second.str("date")) }

    data class Merged(
        val message: JSONObject,
        val kinds: MutableList<String>,
        var agingDate: String,
        val unread: Boolean,
        var order: Int
    )

    val merged = LinkedHashMap<String, Merged>()
    var duplicateCount = 0
    var duplicateUnread = 0
    tagged.forEach { (kind, row) ->
        val key = gtdThreadIdentity(row)
        val existing = merged[key]
        if (existing == null) {
            val date = row.str("date")
            merged[key] = Merged(row, mutableListOf(kind), date, !row.read, merged.size)
        } else {
            duplicateCount++
            if (existing.unread && !row.read) duplicateUnread++
            if (kind !in existing.kinds) existing.kinds.add(kind)
            val rowDate = row.str("date")
            if (rowDate.isNotBlank() && (existing.agingDate.isBlank() ||
                    gtdSortMillis(rowDate) < gtdSortMillis(existing.agingDate))) {
                existing.agingDate = rowDate
            }
        }
    }
    val waitingRows = merged.values.sortedBy { it.order }.map { entry ->
        val kinds = entry.kinds.sortedBy { if (it == "watch") 0 else 1 }
        GtdDisplayRow(
            message = entry.message,
            section = "waiting",
            states = kinds,
            kind = kinds.firstOrNull() ?: "watch",
            agingDate = entry.agingDate.ifBlank { entry.message.str("date") },
            unread = entry.unread,
            sender = gtdSender(entry.message)
        )
    }
    val rollup = source.optJSONObject("waiting")
    val waitingTotal = if (rollup != null && (rollup.has("total") || rollup.has("unread"))) {
        rollup.sectionCount("total").coerceAtLeast(waitingRows.size)
    } else {
        ((watch?.sectionCount("total") ?: 0) + (delegated?.sectionCount("total") ?: 0) - duplicateCount)
            .coerceAtLeast(waitingRows.size)
    }
    val waitingUnread = if (rollup != null && rollup.has("unread")) {
        rollup.sectionCount("unread")
    } else {
        ((watch?.sectionCount("unread") ?: 0) + (delegated?.sectionCount("unread") ?: 0) - duplicateUnread)
            .coerceAtLeast(0)
    }

    fun simple(key: String): GtdDisplaySection {
        val sec = source.optJSONObject(key)
        val rows = sec?.sectionThreads().orEmpty().map { row ->
            val states = listOf(key)
            GtdDisplayRow(
                message = row,
                section = key,
                states = states,
                kind = key,
                agingDate = row.str("date"),
                unread = !row.read,
                sender = gtdSender(row)
            )
        }
        val total = (sec?.sectionCount("total") ?: 0).coerceAtLeast(rows.size)
        val unread = (sec?.sectionCount("unread") ?: 0).coerceAtLeast(0)
        return GtdDisplaySection(key, gtdSectionLabel(key), total, unread, rows)
    }

    return listOf(
        simple("todo"),
        GtdDisplaySection("waiting", gtdSectionLabel("waiting"), waitingTotal, waitingUnread, waitingRows),
        simple("reference"),
        simple("someday")
    )
}

internal fun gtdSectionBadge(unread: Int): String = when {
    unread <= 0 -> ""
    unread > 99 -> "99+"
    else -> unread.toString()
}

internal fun gtdPreviewLimit(section: String): Int = when (section) {
    "reference", "someday" -> 3
    else -> 6
}

internal fun gtdPreview(section: GtdDisplaySection, expanded: Boolean): GtdPreview {
    val limit = gtdPreviewLimit(section.key)
    val rows = if (expanded) section.rows else section.rows.take(limit)
    val available = section.rows.size
    val total = maxOf(section.total, available)
    return GtdPreview(
        rows = rows,
        limit = limit,
        available = available,
        total = total,
        expandable = available > limit,
        bounded = total > available
    )
}

internal fun gtdPreviewToggleLabel(section: GtdDisplaySection, expanded: Boolean): String {
    val preview = gtdPreview(section, expanded)
    return when {
        expanded -> tr("간략히 보기") + " ↑"
        preview.bounded -> tr("{1} 중 {2} 표시", preview.total, preview.available) + " →"
        else -> tr("{1} 모두 표시", preview.total) + " →"
    }
}

// Move pickers list GTD states separately from ordinary folders and never offer the state
// whose folder is already the current folder.
internal fun gtdMovePickerStates(folderMap: Map<String, String>, currentFolder: String): List<String> {
    val current = currentFolder.trim()
    return listOf("todo", "delegated", "watch", "reference", "someday").filter { state ->
        val path = folderMap[state]?.trim().orEmpty()
        path.isNotEmpty() && !path.equals(current, ignoreCase = true)
    }
}

internal fun gtdStatesInFolders(folders: Collection<String>?, folderMap: Map<String, String>): List<String> {
    val set = folders.orEmpty().toSet()
    return gtdStateOrder.filter { folderMap[it]?.let { path -> path in set } == true }
}

internal fun gtdIsSelectedRow(
    row: JSONObject,
    selectedId: String?,
    selectedMid: String?,
    selectedAccountId: String?
): Boolean {
    val rowMid = row.str("message_id")
    if (!selectedMid.isNullOrBlank() && rowMid.isNotBlank() && rowMid == selectedMid) {
        val rowAccount = row.str("account_id")
        val differentAccount = !selectedAccountId.isNullOrBlank() && rowAccount.isNotBlank() &&
            rowAccount != selectedAccountId
        if (!differentAccount) return true
    }
    return !selectedId.isNullOrBlank() && row.id == selectedId
}

internal fun gtdRowSelected(row: JSONObject, selected: JSONObject?): Boolean {
    if (selected == null) return false
    return gtdIsSelectedRow(
        row,
        selected.id,
        selected.str("message_id").ifBlank { null },
        selected.str("account_id").ifBlank { null }
    )
}

internal fun gtdPickThreadMessage(messages: List<JSONObject>, messageId: String, accountId: String?): JSONObject? {
    val list = messages.filter { it.id.isNotBlank() }
    if (list.isEmpty()) return null
    val own = if (!accountId.isNullOrBlank()) list.filter { it.str("account_id") == accountId } else emptyList()
    val pool = if (own.isNotEmpty()) own else list
    if (messageId.isNotBlank()) pool.firstOrNull { it.str("message_id") == messageId }?.let { return it }
    return pool.maxByOrNull { gtdSortMillis(it.str("date")) } ?: pool.first()
}

internal data class GtdMetadata(
    val states: List<String>,
    val dates: Map<String, String>,
    val date: String,
    val nullDates: Set<String> = emptySet()
)

internal fun gtdMetadataFor(metadata: JSONObject, id: String): GtdMetadata? {
    val row = metadata.optJSONObject("messages")?.optJSONObject(id) ?: return null
    val array = row.optJSONArray("states") ?: return null
    val states = (0 until array.length()).map { array.optString(it) }
        .filter { it in gtdNames }.distinct()
        .sortedBy { state -> gtdStateOrder.indexOf(state).let { if (it < 0) Int.MAX_VALUE else it } }
    if (states.isEmpty()) return null
    val datesObject = row.optJSONObject("dates")
    val dates = mutableMapOf<String, String>()
    val nullDates = mutableSetOf<String>()
    for (state in states) {
        if (datesObject == null || !datesObject.has(state)) continue
        val value = if (datesObject.isNull(state)) "" else datesObject.optString(state)
        if (value.isNotBlank()) dates[state] = value else nullDates.add(state)
    }
    val overall = if (row.isNull("date")) "" else row.optString("date").takeIf { it.isNotBlank() }.orEmpty()
    return GtdMetadata(states, dates, overall, nullDates)
}

internal data class GtdIndicator(
    val state: String,
    val label: String,
    val description: String,
    val stale: Boolean
)

internal fun gtdIndicators(meta: GtdMetadata?, now: Long = System.currentTimeMillis()): List<GtdIndicator> {
    if (meta == null) return emptyList()
    val present = meta.states.toSet()
    return gtdStateOrder.filter { it in present }.map { state ->
        val waiting = state == "watch" || state == "delegated"
        val date = if (state in meta.nullDates) null
            else meta.dates[state]?.takeIf { it.isNotBlank() } ?: meta.date
        val days = if (waiting) gtdAgingDays(date, now) else null
        val stale = waiting && days != null && days > GTD_STALE_DAYS
        val name = gtdNames[state] ?: state
        GtdIndicator(
            state = state,
            label = if (waiting && days != null) gtdAgingLabel(days) else name,
            description = if (waiting && days != null) {
                tr("{1}: 라벨이 있는 가장 오래된 메일의 경과 일수: {2}", name, days)
            } else name,
            stale = stale
        )
    }
}

internal fun gtdDoneNotices(result: JSONObject): List<String> = buildList {
    if (result.optBoolean("changed")) add(tr("메일 상태가 변경되어 일부 작업을 건너뛰었습니다. 목록을 다시 확인하세요."))
    if (result.optBoolean("archiveFailed")) add(tr("분류를 처리했지만 보관에 실패했습니다."))
    if (result.optBoolean("noArchiveFolder")) add(tr("보관함이 없어 메일을 이동하지 못했습니다."))
    if (result.optBoolean("threadRemains")) add(tr("대화에 처리하지 못한 메일이 남아 있습니다."))
}

internal fun gtdErrorText(error: Exception): String {
    if (error is ApiError) {
        if (error.details.optBoolean("changed")) {
            return tr("이 라벨이 서버에서 변경되어 삭제되지 않았습니다. 새로고침한 후 다시 시도하세요.")
        }
        if (error.details.optBoolean("onlyCopy") || error.details.optBoolean("only_copy") ||
            error.details.str("error").contains("only copy", ignoreCase = true)) {
            return tr("이 메시지의 유일한 사본이므로 라벨을 삭제하면 메시지도 삭제됩니다. 대신 보관하거나 이동하세요.")
        }
    }
    return error.userMessage()
}

internal fun gtdRejectedFoldersMessage(states: List<String>): String {
    val names = states.distinct().filter { it in gtdNames }.map { gtdNames.getValue(it) }
    return tr("일부 폴더 이름이 잘못되어 기본값({1})으로 재설정되었습니다.", names.joinToString(", "))
}

internal fun gtdCreateFoldersMessage(results: List<JSONObject>): String {
    val created = results.count { it.optBoolean("created") }
    val existing = results.count { !it.optBoolean("created") && it.str("error").isBlank() }
    val failed = results.filter { it.str("error").isNotBlank() }
    return tr("폴더 {1}개 확인 · {2}개 생성 · {3}개 기존", results.size, created, existing) +
        failed.joinToString("") { "\n${it.str("folder")} · ${it.str("error")}" }
}

internal fun gtdScopeFor(accounts: List<JSONObject>, queryAccount: String): String {
    if (queryAccount.isBlank()) return ""
    return if (accounts.any { it.id == queryAccount && it.optBoolean("enabled", true) && it.gtdActive }) queryAccount else ""
}

internal fun gtdActiveForContext(accounts: List<JSONObject>, accountScope: String): Boolean {
    val enabled = accounts.filter { it.optBoolean("enabled", true) && it.gtdActive }
    if (enabled.isEmpty()) return false
    if (accountScope.isBlank()) return enabled.any { it.optBoolean("include_in_unified_inbox", true) }
    return enabled.any { it.id == accountScope }
}

internal fun gtdCollapsedDefaults(): JSONObject = json("someday" to true)

internal fun gtdCollapsedParse(raw: String?): JSONObject {
    if (raw.isNullOrBlank()) return gtdCollapsedDefaults()
    val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return gtdCollapsedDefaults()
    val out = JSONObject()
    for (key in gtdSections.keys) {
        if (parsed.has(key)) out.put(key, parsed.optBoolean(key))
    }
    return out
}

internal fun gtdCollapsedToggle(current: JSONObject, key: String): JSONObject {
    val next = JSONObject(current.toString())
    next.put(key, !current.optBoolean(key))
    return next
}

internal object GtdRulePrefill {
    private var fromEmail = ""
    private var fromName = ""

    fun remember(fromEmail: String, fromName: String) {
        this.fromEmail = fromEmail.trim()
        this.fromName = fromName.trim()
    }

    fun nameFor(email: String): String =
        if (email.trim().isNotEmpty() && email.trim().equals(fromEmail, ignoreCase = true)) fromName else ""
}

internal object GtdOpenTracker {
    var revision by mutableIntStateOf(0)

    private var rowId = ""
    private var messageId = ""
    private var accountId = ""
    private var states: List<String> = emptyList()
    private var pending: Job? = null
    private var pendingIdentity = ""

    fun remember(row: JSONObject, states: List<String>) {
        rowId = row.id
        messageId = row.str("message_id")
        accountId = row.str("account_id")
        this.states = states.distinct()
    }

    fun cancelAutoRead() {
        pending?.cancel()
        pending = null
        pendingIdentity = ""
    }

    fun cancelAutoReadFor(row: JSONObject) {
        val identity = gtdIdentity(row)
        if (pendingIdentity.isNotEmpty() && pendingIdentity == identity) cancelAutoRead()
    }

    fun scopeStatesFor(row: JSONObject): List<String>? {
        if (states.isEmpty()) return null
        val sameId = row.id == rowId
        val sameMid = messageId.isNotBlank() && row.str("message_id") == messageId &&
            (accountId.isBlank() || row.str("account_id").isBlank() || row.str("account_id") == accountId)
        return if (sameId || sameMid) states else null
    }

    fun selected(row: JSONObject, current: JSONObject?): Boolean {
        if (current != null) return gtdRowSelected(row, current)
        if (row.id == rowId) return true
        return messageId.isNotBlank() && row.str("message_id") == messageId &&
            (accountId.isBlank() || row.str("account_id") == accountId)
    }

    internal fun schedule(mail: Mailbox, row: JSONObject) {
        val behavior = mail.prefs.str("markReadBehavior").ifBlank { "immediate" }
        if (row.read || behavior == "manual") return
        cancelAutoRead()
        val identity = gtdIdentity(row)
        val waitMs = if (behavior == "delay") {
            mail.prefs.optInt("markReadDelay", 1).coerceIn(1, 10) * 1000L
        } else 0L
        pendingIdentity = identity
        pending = mail.scope.launch {
            try {
                if (waitMs > 0) delay(waitMs)
                gtdSetThreadRead(mail, row, true)
                mail.gtdIndex.reload(mail)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best effort, matching the web GTD auto-read path.
            } finally {
                if (pendingIdentity == identity) {
                    pending = null
                    pendingIdentity = ""
                }
            }
        }
    }
}

private fun gtdIdentity(row: JSONObject): String = row.str("message_id").ifBlank { row.id }

internal suspend fun gtdThreadReadIds(api: MailApi, row: JSONObject, read: Boolean): List<String> {
    if (!read) return listOf(row.id)
    val key = row.str("thread_key").ifBlank { row.str("thread_id") }
    if (key.isBlank()) return listOf(row.id)
    return try {
        val result = api.request("GET", "/mail/thread?id=${encode(key)}") as JSONObject
        val ids = result.optJSONArray("messages")?.objects().orEmpty().map { it.id }.filter { it.isNotBlank() }
        ids.ifEmpty { listOf(row.id) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        listOf(row.id)
    }
}

internal suspend fun gtdSetThreadRead(mail: Mailbox, row: JSONObject, read: Boolean): Int {
    val ids = gtdThreadReadIds(mail.api, row, read)
    mail.api.request("POST", "/mail/messages/bulk-read",
        json("ids" to JSONArray(ids), "read" to read))
    GtdOpenTracker.revision++
    return ids.size
}

internal suspend fun gtdLoadSections(api: MailApi, accountScope: String, limit: Int = 50): JSONObject {
    val scope = if (accountScope.isBlank()) "" else "&accountId=${encode(accountScope)}"
    val response = api.request("GET", "/gtd/sections?limit=${limit.coerceIn(1, 50)}$scope") as JSONObject
    return response.optJSONObject("sections") ?: JSONObject()
}

internal suspend fun gtdResolveMessage(
    api: MailApi,
    row: JSONObject,
    onMiss: () -> Unit = {},
    singleAccountView: Boolean = false
): JSONObject? {
    if (row.id.isNotBlank()) {
        try {
            return api.request("GET", "/mail/messages/${encode(row.id)}") as JSONObject
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            if (e.status == 401 || e.status == 423) throw e
        } catch (_: Exception) {
            // Fall through to the thread/message-id recovery below.
        }
    }
    onMiss()
    val key = row.str("thread_key").ifBlank { row.str("thread_id") }
    if (key.isNotBlank()) {
        try {
            val result = api.request("GET", "/mail/thread?id=${encode(key)}") as JSONObject
            val messages = result.optJSONArray("messages")?.objects().orEmpty()
            val message = gtdPickThreadMessage(messages, row.str("message_id"), row.str("account_id").ifBlank { null })
            if (message != null) {
                if (singleAccountView && row.str("account_id").isNotBlank() &&
                    message.str("account_id") != row.str("account_id")) return null
                return message
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            if (e.status == 401 || e.status == 423) throw e
        } catch (_: Exception) {
            // Empty result; the caller shows the retry message.
        }
    }
    return null
}

internal suspend fun gtdOpenGtdRow(
    mail: Mailbox,
    row: JSONObject,
    states: List<String>,
    scopeAccount: String
): Boolean = gtdOpenRowFromSurface(mail, row, states, scopeAccount)

internal suspend fun gtdOpenRowFromSurface(
    mail: Mailbox,
    row: JSONObject,
    states: List<String>,
    scopeAccount: String,
    onOpen: ((JSONObject) -> Unit)? = null
): Boolean {
    GtdOpenTracker.cancelAutoRead()
    GtdOpenTracker.remember(row, states)
    val message = gtdResolveMessage(
        mail.api, row,
        onMiss = { GtdOpenTracker.revision++ },
        singleAccountView = scopeAccount.isNotBlank()
    )
    if (message == null) {
        mail.show(tr("메일을 찾을 수 없습니다. 목록을 새로고침했습니다."))
        return false
    }
    GtdOpenTracker.remember(message, states)
    if (onOpen != null) onOpen(message) else {
        mail.page = Page.MAIL
        mail.open(message)
    }
    GtdOpenTracker.schedule(mail, row)
    return true
}

internal data class GtdBulkResult(
    val tagged: Int,
    val total: Int,
    val undoTokens: List<JSONObject>,
    val irreversible: Boolean
)

internal fun gtdBulkTargets(rows: List<JSONObject>): List<JSONObject> {
    val seen = mutableSetOf<String>()
    return rows.filter { row -> row.id.isNotBlank() && seen.add(row.id) }
}

internal suspend fun gtdClassifyMany(
    mail: Mailbox,
    rows: List<JSONObject>,
    state: String,
    onProgress: (Int, Int) -> Unit = { _, _ -> }
): GtdBulkResult {
    val targets = gtdBulkTargets(rows)
    if (targets.isEmpty()) return GtdBulkResult(0, 0, emptyList(), false)
    val tokens = mutableListOf<JSONObject>()
    var tagged = 0
    var irreversible = false
    var done = 0
    for (row in targets) {
        try {
            val result = mail.api.request("POST", "/gtd/classify",
                json("messageId" to row.id, "state" to state)) as JSONObject
            tagged++
            val token = result.optJSONObject("undoToken")
            if (result.optBoolean("applied") && token != null) {
                tokens.add(token)
            } else if (result.optBoolean("applied") || result.optBoolean("switched")) {
                irreversible = true
            }
            if (result.optBoolean("sourceRemoved") && mail.current?.id == row.id) mail.closeMessage()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // One failed item must not stop the rest of the selection.
        }
        done++
        onProgress(done, targets.size)
    }
    mail.refresh()
    mail.gtdIndex.reload(mail)
    GtdOpenTracker.revision++
    return GtdBulkResult(tagged, targets.size, tokens, irreversible)
}

internal suspend fun gtdUndoMany(mail: Mailbox, tokens: List<JSONObject>): Boolean {
    var failed = false
    for (token in tokens.reversed()) {
        try {
            mail.api.request("POST", "/gtd/classify/undo", token)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    mail.refresh()
    mail.gtdIndex.reload(mail)
    GtdOpenTracker.revision++
    return !failed
}

internal fun gtdThreadClassifyTarget(rows: List<JSONObject>, accountId: String): JSONObject? {
    val candidates = rows.filter { it.id.isNotBlank() && (accountId.isBlank() || it.str("account_id") == accountId) }
    return candidates.maxByOrNull { gtdSortMillis(it.str("date")) }
}

internal data class GtdDoneOutcome(
    val ok: Boolean,
    val notices: List<String> = emptyList(),
    val error: String = ""
)

// Optimistically hides a row while its inbox GTD completion request is in flight.
internal object GtdInboxDone {
    var pending by mutableStateOf(emptySet<String>())
        private set

    fun mark(id: String) { pending = pending + id }
    fun clear(id: String) { pending = pending - id }
    fun contains(id: String): Boolean = id in pending
}

internal suspend fun gtdCompleteInboxRow(
    mail: Mailbox,
    row: JSONObject,
    next: JSONObject? = null
): GtdDoneOutcome {
    GtdOpenTracker.cancelAutoReadFor(row)
    GtdInboxDone.mark(row.id)
    mail.selection = mail.selection - row.id
    if (next != null && !mail.isSinglePaneNow()) {
        mail.selection = emptySet()
        mail.open(next)
    } else if (mail.current?.id == row.id) {
        mail.closeMessage()
    }
    return try {
        val result = mail.api.request("POST", "/gtd/done", json("id" to row.id)) as JSONObject
        mail.refresh()
        mail.gtdIndex.reload(mail)
        GtdOpenTracker.revision++
        mail.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                // Keep the existing optimistic interval, but never uncover a stale
                // row just because a slow (or superseding) inbox refresh is pending.
                delay(1200)
                snapshotFlow { mail.loading }.first { !it }
            } finally {
                GtdInboxDone.clear(row.id)
            }
        }
        val notices = gtdDoneNotices(result).ifEmpty { listOf(tr("완료했습니다.")) }
        GtdDoneOutcome(true, notices)
    } catch (e: CancellationException) {
        GtdInboxDone.clear(row.id)
        throw e
    } catch (e: Exception) {
        GtdInboxDone.clear(row.id)
        mail.refresh()
        GtdOpenTracker.revision++
        GtdDoneOutcome(false, error = gtdErrorText(e))
    }
}

internal fun gtdClassifyErrorMessage(error: Exception): String = gtdErrorText(error)
