package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject

// Canonical hover quick-action vocabulary shared with the web (#440). Order is render order;
// user customization only chooses membership.
internal val HOVER_ACTION_KEYS = listOf("markRead", "star", "archive", "snooze", "delete", "move")
internal val DEFAULT_HOVER_ACTION_KEYS = listOf("markRead", "star", "delete", "move")

internal fun sanitizeHoverActionSet(keys: Any?): List<String> {
    val values: List<String> = when (keys) {
        is JSONArray -> (0 until keys.length()).mapNotNull { index ->
            keys.optString(index).takeIf { it.isNotBlank() }
        }
        is Collection<*> -> keys.filterIsInstance<String>()
        is Array<*> -> keys.filterIsInstance<String>()
        else -> emptyList()
    }
    return HOVER_ACTION_KEYS.filter { it in values }
}

internal fun hoverActionSet(prefs: JSONObject): List<String> {
    if (!prefs.has("hoverActionSet") || prefs.isNull("hoverActionSet")) return DEFAULT_HOVER_ACTION_KEYS
    val raw = prefs.opt("hoverActionSet")
    return if (raw is JSONArray) sanitizeHoverActionSet(raw) else DEFAULT_HOVER_ACTION_KEYS
}

internal fun hoverQuickActionsEnabled(prefs: JSONObject): Boolean = prefs.optBoolean("hoverQuickActions", true)

internal fun hoverActionLabel(key: String): String = when (key) {
    "markRead" -> tr("읽음 상태 전환")
    "star" -> tr("별표 전환")
    "archive" -> tr("보관")
    "snooze" -> tr("다시 알림")
    "delete" -> tr("삭제")
    "move" -> tr("이동")
    else -> key
}

// ── Swipe preferences and values ───────────────────────────────────────────

internal data class RowSwipeActions(val left: String, val right: String)

internal fun rowSwipeActions(prefs: JSONObject): RowSwipeActions {
    val actions = prefs.optJSONObject("swipeActions")
    return RowSwipeActions(
        left = actions?.str("left").orEmpty().ifBlank { "archive" },
        right = actions?.str("right").orEmpty().ifBlank { "markRead" },
    )
}

internal fun rowUnread(row: JSONObject, threaded: Boolean): Boolean =
    if (threaded && row.has("unread_count")) row.optInt("unread_count") > 0 else !row.read

internal fun rowStarred(row: JSONObject): Boolean = row.starred || row.optBoolean("others_starred")

internal fun rowStarToggle(row: JSONObject): Boolean = !rowStarred(row)

// IN-056: rows always identify the sender (name, then address), matching the web list.
internal fun rowSenderLabel(row: JSONObject): String =
    row.str("from_name").ifBlank { row.str("from_email") }.ifBlank { tr("알 수 없는 발신자") }

internal fun rowDisplaySnippet(row: JSONObject, cached: String?): String =
    row.str("snippet").ifBlank { cached.orEmpty() }

// ── Selection (MA-011..019) ────────────────────────────────────────────────

internal const val ROW_SELECTION_LIMIT = 500

internal data class RowSelectionResult(
    val selection: Set<String>,
    val anchorIndex: Int,
    val mode: Boolean = true,
    val rejected: Boolean = false,
)

internal fun rowIndexOf(rows: List<JSONObject>, id: String): Int = rows.indexOfFirst { it.id == id }

internal fun rowSelectionToggle(
    rows: List<JSONObject>,
    current: Set<String>,
    clickedId: String,
    anchorIndex: Int,
    limit: Int = ROW_SELECTION_LIMIT,
): RowSelectionResult {
    if (clickedId.isBlank()) return RowSelectionResult(current, anchorIndex)
    val index = rowIndexOf(rows, clickedId)
    val nextAnchor = if (index >= 0) index else anchorIndex
    val selected = clickedId in current
    if (!selected && current.size >= limit) {
        return RowSelectionResult(current, nextAnchor, mode = true, rejected = true)
    }
    val next = if (selected) current - clickedId else current + clickedId
    return RowSelectionResult(next, nextAnchor, mode = true)
}

internal fun rowSelectionRange(
    rows: List<JSONObject>,
    current: Set<String>,
    clickedId: String,
    anchorIndex: Int,
    limit: Int = ROW_SELECTION_LIMIT,
): RowSelectionResult {
    val clicked = rowIndexOf(rows, clickedId)
    if (clicked < 0) return RowSelectionResult(current, anchorIndex, mode = true)
    val anchor = if (anchorIndex in rows.indices) anchorIndex else clicked
    val lo = minOf(anchor, clicked)
    val hi = maxOf(anchor, clicked)
    var next = current
    var rejected = false
    for (index in lo..hi) {
        val id = rows[index].id
        if (id.isBlank() || id in next) continue
        if (next.size >= limit) {
            rejected = true
            break
        }
        next = next + id
    }
    return RowSelectionResult(next, clicked, mode = true, rejected = rejected)
}

// Desktop modifier selection outside selection mode: Ctrl/Cmd seeds {open row, clicked};
// Shift seeds the whole range from the open row (or clicked alone when nothing is open).
internal fun rowSelectionModifier(
    rows: List<JSONObject>,
    clickedId: String,
    openId: String?,
    shift: Boolean,
    limit: Int = ROW_SELECTION_LIMIT,
): RowSelectionResult {
    val clicked = rowIndexOf(rows, clickedId)
    if (clicked < 0) return RowSelectionResult(emptySet(), -1, mode = true)
    val anchor = rows.indexOfFirst { it.id == openId }
    if (shift && anchor >= 0) {
        val lo = minOf(anchor, clicked)
        val hi = maxOf(anchor, clicked)
        val ids = mutableListOf<String>()
        for (index in lo..hi) {
            val id = rows[index].id
            if (id.isNotBlank() && id !in ids) ids.add(id)
        }
        val limited = ids.take(limit)
        return RowSelectionResult(limited.toSet(), clicked, mode = true, rejected = limited.size < ids.size)
    }
    val next = linkedSetOf<String>()
    if (anchor >= 0 && anchor != clicked) next.add(rows[anchor].id)
    next.add(clickedId)
    return RowSelectionResult(next, clicked, mode = true)
}

internal fun rowSelectionAll(rows: List<JSONObject>, limit: Int = ROW_SELECTION_LIMIT): Set<String> =
    rows.asSequence().map { it.id }.filter { it.isNotBlank() }.distinct().take(limit).toSet()

// ── Hover / visible body prefetch (IN-059/060) ─────────────────────────────

internal const val HOVER_PREFETCH_DELAY_MS = 300L
internal const val PREFETCH_BURST = 3
internal const val PREFETCH_PER_MINUTE = 8
internal const val PREFETCH_PER_MINUTE_GMAIL = 6
internal const val PREFETCH_PAUSE_MS = 5 * 60_000L
internal const val PREFETCH_PAUSE_MAX_MS = 30 * 60_000L
internal const val PREFETCH_DECLINED_PAUSE_MS = 60_000L
internal const val PREFETCH_BODY_LIMIT = 50
internal const val PREFETCH_BODY_MAX_CHARS = 40L * 1024L * 1024L

private val gmailHost = Regex("""(^|\.)(gmail|googlemail)\.com$""", RegexOption.IGNORE_CASE)
private val neverPrefetchHost = Regex("""(^|\.)(yahoo|ymail)\.com$|(^|\.)purelymail\.com$""", RegexOption.IGNORE_CASE)

internal fun isGmailPrefetchAccount(account: JSONObject?): Boolean {
    if (account == null) return false
    return account.str("oauth_provider").equals("google", true) ||
        gmailHost.containsMatchIn(account.str("imap_host").trim())
}

internal fun neverPrefetchAccount(account: JSONObject?): Boolean =
    account != null && neverPrefetchHost.containsMatchIn(account.str("imap_host").trim())

internal data class RowPrefetchTarget(val account: String, val perMinute: Int)

internal fun describeRowPrefetch(
    row: JSONObject,
    account: JSONObject?,
    isDraft: Boolean,
    isOpen: Boolean,
    bodyCached: Boolean,
): RowPrefetchTarget? {
    val id = row.id
    if (id.isBlank() || isOpen || bodyCached || isDraft || row.optBoolean("is_draft")) return null
    if (neverPrefetchAccount(account)) return null
    return RowPrefetchTarget(
        account = row.str("account_id").ifBlank { "default" },
        perMinute = if (isGmailPrefetchAccount(account)) PREFETCH_PER_MINUTE_GMAIL else PREFETCH_PER_MINUTE,
    )
}

internal class PrefetchBudget(
    private val now: () -> Long = System::currentTimeMillis,
    private val burst: Int = PREFETCH_BURST,
) {
    private data class AccountState(
        var tokens: Double,
        var at: Long,
        var pausedUntil: Long = 0,
        var pause: Long = 0,
        var never: Boolean = false,
    )

    private val accounts = mutableMapOf<String, AccountState>()

    private fun state(key: String, perMinute: Int): AccountState {
        val t = now()
        val existing = accounts[key]
        if (existing == null) {
            val fresh = AccountState(tokens = burst.toDouble(), at = t)
            accounts[key] = fresh
            return fresh
        }
        val elapsed = (t - existing.at).coerceAtLeast(0)
        existing.tokens = minOf(burst.toDouble(), existing.tokens + elapsed * perMinute / 60_000.0)
        existing.at = t
        return existing
    }

    fun take(key: String, perMinute: Int = PREFETCH_PER_MINUTE): Boolean {
        val s = state(key, perMinute)
        if (s.never || now() < s.pausedUntil || s.tokens < 1.0) return false
        s.tokens -= 1.0
        return true
    }

    fun note(key: String, outcome: String, perMinute: Int = PREFETCH_PER_MINUTE) {
        val s = state(key, perMinute)
        when (outcome) {
            "ok" -> s.pause = 0
            "never" -> s.never = true
            "throttled" -> {
                s.pause = if (s.pause > 0) minOf(PREFETCH_PAUSE_MAX_MS, s.pause * 2) else PREFETCH_PAUSE_MS
                s.pausedUntil = now() + s.pause
            }
            "declined" -> s.pausedUntil = maxOf(s.pausedUntil, now() + PREFETCH_DECLINED_PAUSE_MS)
        }
    }

    fun pausedUntil(key: String): Long = accounts[key]?.pausedUntil ?: 0L
    fun never(key: String): Boolean = accounts[key]?.never == true
    fun clear() = accounts.clear()
}

internal fun prefetchBodySize(body: JSONObject): Long =
    body.str("html").length.toLong() + body.str("text").length.toLong() + body.str("darkCss").length.toLong()

internal class RowBodyCache(
    private val limit: Int = PREFETCH_BODY_LIMIT,
    private val maxChars: Long = PREFETCH_BODY_MAX_CHARS,
) {
    private val entries = LinkedHashMap<String, JSONObject>(16, 0.75f, true)
    private var chars = 0L

    fun has(id: String): Boolean = entries.containsKey(id)
    fun size(): Int = entries.size
    fun chars(): Long = chars

    fun get(id: String): JSONObject? {
        val body = entries[id] ?: return null
        entries[id] = body // accessOrder touch
        return body
    }

    fun put(id: String, body: JSONObject) {
        if (id.isBlank() || (body.str("html").isBlank() && body.str("text").isBlank())) return
        remove(id)
        entries[id] = body
        chars += prefetchBodySize(body)
        while (entries.size > limit || (chars > maxChars && entries.size > 1)) {
            val oldest = entries.keys.firstOrNull() ?: break
            remove(oldest)
        }
    }

    fun remove(id: String) {
        val body = entries.remove(id) ?: return
        chars = (chars - prefetchBodySize(body)).coerceAtLeast(0)
    }

    fun clear() {
        entries.clear()
        chars = 0
    }
}
