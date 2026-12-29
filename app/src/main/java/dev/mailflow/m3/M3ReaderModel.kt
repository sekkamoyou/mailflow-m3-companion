package dev.mailflow.m3

import java.time.Instant
import org.json.JSONObject

// Reader screen parity helpers (M3 0.10.0 web reference: MessagePane / MessageSenderCard /
// ConversationPane). Pure model code so it can be unit tested without Compose.

internal data class M3ReplyChoice(val mode: String, val label: String)

// Web ReplySplitButton: the main button follows the reader's default reply mode and the split
// menu offers the other one.
internal fun m3ReaderReplyChoices(defaultReplyAll: Boolean): Pair<M3ReplyChoice, M3ReplyChoice> {
    val reply = M3ReplyChoice("reply", tr("답장"))
    val replyAll = M3ReplyChoice("replyAll", tr("전체 답장"))
    return if (defaultReplyAll) replyAll to reply else reply to replyAll
}

// The mobile back bar shows the same resolved subject as the sender card, with a safe fallback.
internal fun m3ReaderHeaderSubject(message: JSONObject, resolved: String? = null): String {
    val source = resolved?.takeIf { it.isNotBlank() } ?: message.str("subject")
    val cleaned = source.replace(Regex("""[ \r\n\t]+"""), " ").trim()
    return cleaned.takeUnless { it.isBlank() || it == "(no subject)" } ?: tr("(제목 없음)")
}

// Matches Reader's swipe target: the row itself, or the row representing the same thread.
// Web adjacentRow uses the list row; Android keeps the thread-aware lookup of the reading pane.
internal fun m3ReaderNeighbors(
    messages: List<JSONObject>, current: JSONObject
): Pair<JSONObject?, JSONObject?> {
    // In ungrouped lists several rows may belong to one thread. Prefer the
    // exact message, falling back only for a child of a collapsed thread.
    val account = current.str("account_id")
    val thread = current.str("thread_id")
    val exact = messages.indexOfFirst { it.id == current.id && it.str("account_id") == account }
    val index = if (exact >= 0) exact else messages.indexOfFirst {
        thread.isNotBlank() && it.str("thread_id") == thread && it.str("account_id") == account
    }
    if (index < 0) return null to null
    return messages.getOrNull(index - 1) to messages.getOrNull(index + 1)
}

// Web MessageTools fills the phone toolbar with as many mobile actions as fit before sending the
// rest to More. Every action slot is a 48dp touch target.
internal const val M3_READER_TOOLBAR_SLOT_DP = 48
internal val M3_READER_SHORTCUT_KEYS = listOf("forward", "move", "star", "delete")

internal fun m3ReaderShortcutSlots(availableDp: Int, slotDp: Int = M3_READER_TOOLBAR_SLOT_DP, max: Int = 4): Int =
    if (availableDp <= 0 || slotDp <= 0) 0 else (availableDp / slotDp).coerceIn(0, max.coerceAtLeast(0))

private fun readerConversationTime(message: JSONObject): Long =
    runCatching { Instant.parse(message.str("date")).toEpochMilli() }.getOrNull() ?: 0L

// Web normalizeConversation: chronological order, deduplicated by message identity within an
// account (the same email delivered to two accounts stays as two cards).
internal fun readerConversationRows(messages: List<JSONObject>): List<JSONObject> {
    val seen = mutableSetOf<String>()
    return messages.withIndex()
        .sortedWith(compareBy({ readerConversationTime(it.value) }, { it.index }))
        .mapNotNull { (_, message) ->
            val identity = message.str("message_id").ifBlank { message.id }
            if (identity.isBlank()) return@mapNotNull null
            val key = identity + "\u0000" + message.str("account_id")
            if (!seen.add(key)) null else message
        }
}

internal fun m3ReaderSwipeAccepted(distance: Float, paneWidth: Int): Boolean =
    paneWidth > 0 && distance.isFinite() && kotlin.math.abs(distance) >= paneWidth / 2f

// Web mobile reader toolbar geometry: 8dp side padding, the 48+2+48 reply split, archive and More.
// The shortcut buttons fill the space between the fixed archive button and More at a 48dp pitch.
internal const val M3_READER_TOOLBAR_PADDING_DP = 8
internal const val M3_READER_SPLIT_WIDTH_DP = 98
internal const val M3_READER_FIXED_TOOLBAR_DP = 194

internal fun m3ReaderToolbarAvailableDp(widthDp: Float): Int =
    (widthDp - M3_READER_TOOLBAR_PADDING_DP * 2f - M3_READER_FIXED_TOOLBAR_DP).toInt().coerceAtLeast(0)

// A horizontal scroll inside the message body consumes the drag before the reader sees it.
internal fun m3ReaderSwipeCommit(distance: Float, paneWidth: Int, consumed: Boolean): Boolean =
    !consumed && m3ReaderSwipeAccepted(distance, paneWidth)

// Conversation cards have no fixed 320dp window. Estimate the room needed for the card body,
// growing with the message and capping at 70% of the screen so long bodies scroll inside the card.
internal fun m3ConversationBodyHeightDp(body: JSONObject, screenHeightDp: Int): Int {
    val text = body.str("text").ifBlank {
        body.str("html").replace(Regex("""<[^>]*>"""), " ")
    }
    val lines = text.split('\n').sumOf { line ->
        if (line.isBlank()) 1 else (line.length + 59) / 60
    }.coerceAtLeast(1)
    val estimated = 280 + lines * 26
    val cap = (screenHeightDp.coerceAtLeast(320) * 0.7f).toInt().coerceAtLeast(280)
    return estimated.coerceIn(280, cap)
}

// Order of the shared actions in MessageActions.jsx. Keep Android-specific tools after these.
private val readerMenuOrder = listOf("read", "aiReply", "forward", "move", "star", "spam", "ham",
    "todoist", "headers", "print", "dark", "eml", "delete")

internal fun readerMenuRank(key: String): Int =
    readerMenuOrder.indexOf(key).takeIf { it >= 0 } ?: readerMenuOrder.size
