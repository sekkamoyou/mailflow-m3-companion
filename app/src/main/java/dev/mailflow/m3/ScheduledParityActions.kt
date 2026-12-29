package dev.mailflow.m3

import android.content.Intent
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.time.Instant
import java.time.ZoneId

// Action payloads, row keys and navigation for Scheduled (#543).

internal const val SCHEDULED_REFRESH_DEBOUNCE_MS = 300L
internal const val SCHEDULED_REFRESH_MAX_WAIT_MS = 2_000L
internal const val SCHEDULED_SENT_COPY_WAIT_MS = 30_000L

private val scheduledUuidPattern =
    Regex("""^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$""", RegexOption.IGNORE_CASE)

internal fun isScheduledId(value: String?): Boolean = !value.isNullOrBlank() && scheduledUuidPattern.matches(value)

// The id a notification link names (/?scheduled=<id>), when it is one.
internal fun scheduledLinkId(url: String?): String? {
    if (url.isNullOrBlank()) return null
    return try {
        val uri = URI(url)
        val query = uri.rawQuery ?: return null
        val value = query.split('&').firstNotNullOfOrNull { part ->
            val index = part.indexOf('=')
            if (index <= 0) null else {
                val key = URLDecoder.decode(part.substring(0, index), "UTF-8")
                if (key == "scheduled") URLDecoder.decode(part.substring(index + 1), "UTF-8") else null
            }
        }
        value?.takeIf(::isScheduledId)
    } catch (_: Exception) {
        null
    }
}

internal fun scheduledIntentId(intent: Intent?): String? {
    if (intent == null) return null
    val direct = intent.getStringExtra("scheduled")?.takeIf(::isScheduledId)
    if (direct != null) return direct
    return scheduledLinkId(intent.dataString)
}

internal fun scheduledFeedDelay(
    firstAt: Long, now: Long, delayMs: Long = SCHEDULED_REFRESH_DEBOUNCE_MS, maxWaitMs: Long = SCHEDULED_REFRESH_MAX_WAIT_MS
): Long = maxOf(0L, minOf(delayMs, firstAt + maxWaitMs - now))

// A pending highlight requested by a notification link or a toast's Open, observed by
// ScheduledScreen. External hooks call openScheduledMessage(mail, id).
internal object ScheduledNavigation {
    var pendingHighlight by mutableStateOf<String?>(null)
        private set

    fun request(id: String?) {
        pendingHighlight = id?.takeIf(::isScheduledId)
    }

    fun consume(id: String) {
        if (pendingHighlight == id) pendingHighlight = null
    }

    fun clear() {
        pendingHighlight = null
    }
}

// Mirrors the web keepPaused() notice after a due-while-held message is handed back paused:
// title "Paused. To send, resume from Scheduled." with the subject, and View opens that row.
internal suspend fun showScheduledPausedNotice(mail: Mailbox, id: String, subject: String) {
    val text = listOf(
        tr("일시 중지했습니다. 보낼 때 예약됨에서 다시 시작하세요."),
        subject.ifBlank { tr("(제목 없음)") }
    ).joinToString(" · ")
    mail.snackbar.currentSnackbarData?.dismiss()
    val action = mail.snackbar.showSnackbar(text, actionLabel = tr("보기"), duration = SnackbarDuration.Long)
    if (action == SnackbarResult.ActionPerformed) openScheduledMessage(mail, id)
}

internal fun openScheduledMessage(mail: Mailbox, id: String? = null) {
    ScheduledNavigation.request(id)
    mail.page = Page.SCHEDULED
}

internal fun Mailbox.openScheduled(id: String? = null) = openScheduledMessage(this, id)

internal fun handleScheduledLink(mail: Mailbox, url: String?): Boolean {
    val id = scheduledLinkId(url) ?: return false
    openScheduledMessage(mail, id)
    return true
}

internal fun scheduledSidebarCounts(mail: Mailbox): ScheduledCounts? = scheduledCountsFromServer(mail.counts)

internal fun scheduledPendingLabel(count: Int): String = tr("보내기 대기 중: {1}", count)
internal fun scheduledAttentionLabel(count: Int): String = tr("확인 필요: {1}", count)

// Opens the Sent copy a completed scheduled message names, waiting for the list to have it as the
// web's openSentMessage does. Returns false if the folder changed underneath or it did not appear.
internal suspend fun openScheduledSentCopy(
    mail: Mailbox, row: JSONObject, timeoutMs: Long = SCHEDULED_SENT_COPY_WAIT_MS
): Boolean {
    val result = row.optJSONObject("result") ?: return false
    val folder = result.str("sentFolder")
    val messageId = result.str("messageId")
    val account = row.str("accountId")
    if (folder.isBlank() || messageId.isBlank() || account.isBlank()) return false
    mail.navigate(MailQuery(account = account, folder = folder))
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (mail.query.account != account || mail.query.folder != folder || mail.query.search.isNotBlank() ||
            mail.current != null) return false
        val copy = mail.messages.firstOrNull { it.str("message_id") == messageId }
        if (copy != null) {
            mail.open(copy)
            return true
        }
        delay(500)
    }
    return false
}

internal fun launchScheduledSentCopy(mail: Mailbox, row: JSONObject, onMissing: () -> Unit = {}) {
    mail.scope.launch {
        try {
            if (!openScheduledSentCopy(mail, row)) onMissing()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onMissing()
        }
    }
}

// The pure debounce/change tracker for hooks outside this screen (Mailbox's websocket and
// sidebar). update(next) returns the transitions that arrived from the server.
internal class ScheduledNoticeTracker {
    private var previous: List<JSONObject>? = null

    fun reset() {
        previous = null
    }

    fun update(next: List<JSONObject>): List<ScheduledNotice> {
        val old = previous
        previous = scheduledCopy(next)
        return changeNotices(old, next)
    }

    fun remembered(): List<JSONObject>? = previous
}

internal fun scheduledCopy(rows: List<JSONObject>): List<JSONObject> = rows.map { JSONObject(it.toString()) }

internal fun scheduledReschedulePayload(
    time: Instant, confirmed: Boolean = false, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()
): JSONObject {
    val problem = scheduleTimeProblem(time, now)
    require(problem == null) { sendTimeProblemText(problem ?: SendTimeProblem.INVALID) }
    val body = json("sendAt" to time.toString(), "timeZone" to zone.id)
    if (confirmed) body.put("confirm", true)
    return body
}

// Keys handled by a focused row in Scheduled (J/K/arrows move, Enter/Space activate, R
// reschedule, S send now, Delete cancel, ContextMenu/Shift+F10 open the actions menu). Modifier
// keys and held-key repeats are ignored for destructive keys.
internal enum class ScheduledRowCommand { PREVIOUS, NEXT, FIRST, LAST, RESCHEDULE, SEND_NOW, CANCEL, ACTIVATE, MENU }

internal fun scheduledRowCommand(
    key: String, ctrl: Boolean = false, meta: Boolean = false, alt: Boolean = false,
    shift: Boolean = false, repeat: Boolean = false, row: JSONObject
): ScheduledRowCommand? {
    if (ctrl || meta || alt) return null
    val allowed = scheduledRowActions(row)
    return when {
        key == "ArrowDown" || key == "j" -> ScheduledRowCommand.NEXT
        key == "ArrowUp" || key == "k" -> ScheduledRowCommand.PREVIOUS
        key == "Home" -> ScheduledRowCommand.FIRST
        key == "End" -> ScheduledRowCommand.LAST
        (key == "Enter" || key == "Spacebar" || key == "Space") && !repeat &&
            scheduledPrimaryAction(row) != null -> ScheduledRowCommand.ACTIVATE
        (key == "ContextMenu" || (key == "F10" && shift)) && !repeat && allowed.isNotEmpty() ->
            ScheduledRowCommand.MENU
        key == "Delete" && repeat && ScheduledAction.CANCEL in allowed -> null
        key == "Delete" && ScheduledAction.CANCEL in allowed -> ScheduledRowCommand.CANCEL
        key == "r" && !shift && ScheduledAction.RESCHEDULE in allowed -> ScheduledRowCommand.RESCHEDULE
        key == "s" && !shift && ScheduledAction.SEND_NOW in allowed && !repeat && !row.optBoolean("sendingNow") ->
            ScheduledRowCommand.SEND_NOW
        else -> null
    }
}

// Ctrl/Cmd+Z in the Scheduled view runs the newest undo offered there, as the web shortcut bus.
internal fun scheduledUndoShortcut(
    key: String, ctrl: Boolean = false, meta: Boolean = false, alt: Boolean = false,
    shift: Boolean = false, repeat: Boolean = false
): Boolean = !alt && !shift && !repeat && (ctrl || meta) && key.equals("z", ignoreCase = true)

// The local Send now window stays closed until its Undo succeeds; a failed Undo leaves the
// message's own sending window protected, as the web list keeps its sentNowRef entry.
internal fun applyScheduledSendNowUndo(guards: MutableMap<String, Long>, id: String, undone: Boolean) {
    if (undone) guards.remove(id)
}
