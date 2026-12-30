package dev.mailflow.m3

import org.json.JSONObject

internal data class MailPage(
    val rows: List<JSONObject>, val start: Int, val total: Int?, val more: Boolean
)

// Search API caps one response at 200 rows; list responses can fill a larger refresh window.
internal fun inboxFetchCap(searching: Boolean): Int = if (searching) INBOX_MAX_PAGE_SIZE else 500

// Search has no total and caps each request at 200. A page looks ahead by one row
// to avoid offering an empty next page. Refreshing infinite lists keeps their full loaded range.
internal suspend fun loadMailRange(start: Int, size: Int, cap: Int, paged: Boolean,
                                   fetch: suspend (offset: Int, limit: Int) -> JSONObject): MailPage {
    require(start >= 0 && size > 0 && cap > 0)
    val maxCap = cap.coerceAtMost(if (paged) INBOX_MAX_PAGE_SIZE else 500).coerceAtLeast(1)
    var position = start
    val needed = size + if (paged) 1 else 0
    while (true) {
        val rows = mutableListOf<JSONObject>()
        var total: Int? = null
        while (rows.size < needed) {
            val limit = minOf(maxCap, needed - rows.size)
            val data = fetch(position + rows.size, limit)
            val batch = data.getJSONArray("messages").objects()
            total = data.optInt("total", -1).takeIf { it >= 0 }
            rows.addAll(batch)
            if (batch.size < limit) break
        }
        if (paged && position > 0 && rows.isEmpty()) {
            // A deletion can empty the page while it is on screen.
            position = if (total != null) minOf((position - size).coerceAtLeast(0),
                (total - 1).coerceAtLeast(0) / size * size) else (position - size).coerceAtLeast(0)
            continue
        }
        val next = if (paged) rows.size > size else rows.size >= size && (total == null || position + rows.size < total)
        return MailPage(rows.take(size), position, total, next)
    }
}

internal fun sampleSearchTerms(text: String): List<String> = buildList {
    val word = StringBuilder()
    var quoted = false
    var escape = false
    fun flush() {
        if (word.isNotEmpty()) add(word.toString())
        word.clear()
    }
    for (c in text) when {
        escape -> { word.append(c); escape = false }
        quoted && c == '\\' -> escape = true
        c == '"' -> quoted = !quoted
        c.isWhitespace() && !quoted -> flush()
        else -> word.append(c)
    }
    flush()
}

// Threaded lists can receive a new representative while a thread is expanded.
// Match the web list key, including its single-message search and snooze behavior.
internal fun inboxRowKey(row: JSONObject, threaded: Boolean): String {
    val thread = row.str("thread_id")
    return if (threaded && thread.isNotBlank()) "conversation:$thread" else "message:${row.id}"
}

internal fun distinctInboxRows(rows: List<JSONObject>, threaded: Boolean): List<JSONObject> {
    if (!threaded) return rows.distinctBy { it.id }
    val keep = mutableMapOf<String, Int>()
    rows.forEachIndexed { index, row ->
        val key = inboxRowKey(row, true)
        val held = keep[key]
        if (held == null || newerInboxCopy(row, rows[held])) keep[key] = index
    }
    if (keep.size == rows.size) return rows
    return rows.filterIndexed { index, row -> keep[inboxRowKey(row, true)] == index }
}

private fun newerInboxCopy(candidate: JSONObject, previous: JSONObject): Boolean = try {
    java.time.Instant.parse(candidate.str("date")).isAfter(java.time.Instant.parse(previous.str("date")))
} catch (_: java.time.format.DateTimeParseException) {
    false
}

internal fun keepOpenUnreadRow(
    rows: List<JSONObject>, active: JSONObject?, threaded: Boolean
): List<JSONObject> {
    if (active == null || rows.any { it.id == active.id }) return rows
    val key = inboxRowKey(active, threaded)
    val at = rows.indexOfFirst { inboxRowKey(it, threaded) == key }
    return rows.toMutableList().apply {
        if (at < 0) add(0, active) else set(at, active)
    }
}
