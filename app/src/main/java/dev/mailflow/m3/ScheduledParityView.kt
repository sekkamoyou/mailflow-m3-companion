package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

// The Scheduled view's model (#543): what GET /api/mail/scheduled returns, put in the view's
// sections, with what each message is doing and why, the actions its state allows
// (routes/scheduled.js), and what a change between two lists is worth telling the user.

internal val SCHEDULED_ATTENTION_STATUSES = setOf("failed", "paused", "uncertain")

internal enum class ScheduledAction {
    EDIT, RESCHEDULE, SEND_NOW, RESUME, SEND_ANYWAY, MARK_SENT, CANCEL, RESTORE, DELETE, VIEW_SENT, REMOVE
}

internal enum class ScheduledTone { INFO, ALERT, DONE }

internal enum class ScheduledNoticeKind { SENT, ATTENTION }

internal data class RecipientSummary(val names: List<String>, val more: Int)

internal data class ScheduledSentNote(val key: String, val tone: ScheduledTone, val text: String)

internal data class ScheduledGroups(
    val attention: List<JSONObject>, val upcoming: List<JSONObject>,
    val sent: List<JSONObject>, val deleted: List<JSONObject>
) {
    val ordered get() = attention + upcoming + sent + deleted
    val total get() = attention.size + upcoming.size + sent.size + deleted.size
}

internal data class ScheduledCounts(val pending: Int, val attention: Int)

internal data class ScheduledNotice(val kind: ScheduledNoticeKind, val row: JSONObject, val summary: JSONObject?)

internal data class ScheduledToast(
    val title: String, val body: String, val alert: Boolean, val actionLabel: String, val openSentCopy: Boolean
)

private fun Instant?.millisOrMax(): Long = this?.toEpochMilli() ?: Long.MAX_VALUE

private fun parseInstant(value: String?): Instant? = runCatching { Instant.parse(value.orEmpty()) }.getOrNull()

private fun JSONObject.instantOrNull(key: String): Instant? = parseInstant(str(key))

internal fun isRestorable(row: JSONObject?, now: Long = System.currentTimeMillis()): Boolean {
    if (row == null || row.str("status") != "cancelled") return false
    val until = row.instantOrNull("restoreUntil") ?: return false
    return until.toEpochMilli() > now
}

// Deleted messages still in their restore window, last deleted first.
private fun byRestoreUntil(a: JSONObject, b: JSONObject): Int {
    val diff = b.instantOrNull("restoreUntil").millisOrMax().compareTo(a.instantOrNull("restoreUntil").millisOrMax())
    return if (diff != 0) diff else b.str("id").compareTo(a.str("id"))
}

private fun bySendAt(a: JSONObject, b: JSONObject): Int {
    val diff = a.instantOrNull("sendAt").millisOrMax().compareTo(b.instantOrNull("sendAt").millisOrMax())
    return if (diff != 0) diff else a.str("id").compareTo(b.str("id"))
}

private fun bySentAt(a: JSONObject, b: JSONObject): Int {
    val diff = b.instantOrNull("sentAt").millisOrMax().compareTo(a.instantOrNull("sentAt").millisOrMax())
    return if (diff != 0) diff else a.str("id").compareTo(b.str("id"))
}

// The sections, in the order the view shows them: Needs attention, Scheduled (scheduled, being
// edited or being sent), soonest first, the recently sent ones, newest first, and the deleted
// ones still in their restore window, the last deleted first.
internal fun groupScheduled(messages: List<JSONObject>, now: Long = System.currentTimeMillis()): ScheduledGroups {
    val attention = mutableListOf<JSONObject>()
    val upcoming = mutableListOf<JSONObject>()
    val sent = mutableListOf<JSONObject>()
    val deleted = mutableListOf<JSONObject>()
    for (row in messages) {
        when {
            row.str("status") in SCHEDULED_ATTENTION_STATUSES -> attention += row
            row.str("status") == "sent" -> sent += row
            row.str("status") == "cancelled" -> if (isRestorable(row, now)) deleted += row
            else -> upcoming += row
        }
    }
    attention.sortWith(Comparator(::bySendAt))
    upcoming.sortWith(Comparator(::bySendAt))
    sent.sortWith(Comparator(::bySentAt))
    deleted.sortWith(Comparator(::byRestoreUntil))
    return ScheduledGroups(attention, upcoming, sent, deleted)
}

// When the next deleted message's restore window closes, so the view can drop it then.
internal fun nextRestoreEnd(messages: List<JSONObject>, now: Long = System.currentTimeMillis()): Long? =
    messages.filter { isRestorable(it, now) }.mapNotNull { it.instantOrNull("restoreUntil")?.toEpochMilli() }
        .minOrNull()

// A message the sender tried and will try again (a retry is `scheduled` with the last failure kept).
internal fun isScheduledRetrying(row: JSONObject?): Boolean = row != null && row.str("status") == "scheduled" &&
    row.optInt("attempts") > 0 && row.str("failureCode").isNotBlank()

// What the user can do with a message, in the order the menu lists them, as routes/scheduled.js
// allows them.
internal fun scheduledRowActions(row: JSONObject): List<ScheduledAction> = when (row.str("status")) {
    "scheduled" -> buildList {
        add(ScheduledAction.EDIT); add(ScheduledAction.RESCHEDULE)
        if (!row.optBoolean("sendingNow")) add(ScheduledAction.SEND_NOW)
        add(ScheduledAction.CANCEL); add(ScheduledAction.DELETE)
    }
    "editing" -> listOf(ScheduledAction.EDIT, ScheduledAction.CANCEL, ScheduledAction.DELETE)
    "paused", "failed" -> listOf(
        ScheduledAction.EDIT, ScheduledAction.RESUME, ScheduledAction.RESCHEDULE,
        ScheduledAction.SEND_NOW, ScheduledAction.CANCEL, ScheduledAction.DELETE
    )
    "uncertain" -> listOf(
        ScheduledAction.SEND_ANYWAY, ScheduledAction.MARK_SENT, ScheduledAction.EDIT,
        ScheduledAction.RESCHEDULE, ScheduledAction.CANCEL, ScheduledAction.DELETE
    )
    "sent" -> buildList {
        val result = row.optJSONObject("result")
        if (result != null && result.str("sentFolder").isNotBlank() && result.str("messageId").isNotBlank()) {
            add(ScheduledAction.VIEW_SENT)
        }
        add(ScheduledAction.REMOVE)
    }
    "cancelled" -> listOf(ScheduledAction.RESTORE, ScheduledAction.DELETE)
    "sending" -> emptyList()
    else -> emptyList()
}

internal fun scheduledHoverActions(row: JSONObject): List<ScheduledAction> {
    val all = scheduledRowActions(row)
    if (row.str("status") == "cancelled") return listOf(ScheduledAction.RESTORE)
    val lead = listOf(ScheduledAction.SEND_ANYWAY, ScheduledAction.RESUME, ScheduledAction.SEND_NOW)
        .firstOrNull { it in all }
    return listOfNotNull(ScheduledAction.EDIT, ScheduledAction.RESCHEDULE, lead, ScheduledAction.CANCEL)
        .filter { it in all }
}

// What a click (or Enter, or a tap on a phone) does: edit, or for a sent message open its copy.
internal fun scheduledPrimaryAction(row: JSONObject): ScheduledAction? {
    val all = scheduledRowActions(row)
    return if (ScheduledAction.EDIT in all) ScheduledAction.EDIT
    else if (ScheduledAction.VIEW_SENT in all) ScheduledAction.VIEW_SENT else null
}

internal fun scheduledEditTakesOver(row: JSONObject): Boolean = row.str("status") == "editing"

internal fun scheduledActionLabel(action: ScheduledAction, row: JSONObject): String = when (action) {
    ScheduledAction.EDIT -> if (scheduledEditTakesOver(row)) tr("여기서 수정") else tr("편집")
    ScheduledAction.RESCHEDULE -> tr("다시 예약")
    ScheduledAction.SEND_NOW -> tr("지금 보내기")
    ScheduledAction.RESUME -> if (row.str("status") == "failed") tr("다시 시도") else tr("다시 시작")
    ScheduledAction.SEND_ANYWAY -> tr("그래도 보내기")
    ScheduledAction.MARK_SENT -> tr("보냄으로 표시")
    ScheduledAction.CANCEL -> tr("삭제")
    ScheduledAction.RESTORE -> tr("복원")
    ScheduledAction.DELETE -> tr("영구 삭제")
    ScheduledAction.VIEW_SENT -> tr("보낸 편지함에서 보기")
    ScheduledAction.REMOVE -> tr("목록에서 제거")
}

internal fun scheduledActionExplanation(action: ScheduledAction, row: JSONObject): String = when (action) {
    ScheduledAction.EDIT -> if (scheduledEditTakesOver(row)) tr("기존 편집 화면에서는 더 이상 저장할 수 없습니다.")
        else tr("수정 중에는 서버가 전송을 보류합니다.")
    ScheduledAction.RESCHEDULE -> tr("새 전송 시간으로 예약합니다.")
    ScheduledAction.SEND_NOW -> tr("기존 예약 시간 대신 지금 메일을 전송합니다.")
    ScheduledAction.RESUME -> tr("이 메일을 지금 전송 대기열에 넣습니다.")
    ScheduledAction.SEND_ANYWAY -> tr("다시 전송하면 같은 메일이 두 번 도착할 수 있습니다.")
    ScheduledAction.MARK_SENT -> tr("실제로 발송된 것을 확인한 경우에만 선택하세요. 저장된 본문과 첨부파일이 삭제됩니다.")
    ScheduledAction.CANCEL -> tr("예약을 취소합니다. 삭제한 메일은 10분 동안 복원할 수 있습니다.")
    ScheduledAction.RESTORE -> tr("기존 전송 시간에 맞춰 메일이 발송될 수 있습니다.")
    ScheduledAction.DELETE -> tr("본문과 첨부파일을 삭제하며 복원할 수 없습니다.")
    ScheduledAction.REMOVE -> tr("목록에서 이 기록을 영구 삭제합니다.")
    ScheduledAction.VIEW_SENT -> ""
}

internal fun scheduledChipKey(row: JSONObject): String? = when (row.str("status")) {
    "sending" -> "scheduled.chip.sending"
    "editing" -> "scheduled.chip.editing"
    "failed" -> "scheduled.chip.failed"
    "paused" -> "scheduled.chip.paused"
    "uncertain" -> "scheduled.chip.uncertain"
    "sent" -> if (row.optBoolean("sentLate")) "scheduled.chip.sentLate" else "scheduled.chip.sent"
    "cancelled" -> "scheduled.chip.deleted"
    else -> if (isScheduledRetrying(row)) "scheduled.chip.retrying" else null
}

internal fun scheduledChipText(row: JSONObject): String? = when (scheduledChipKey(row)) {
    "scheduled.chip.sending" -> tr("보내는 중")
    "scheduled.chip.editing" -> tr("편집 중")
    "scheduled.chip.failed" -> tr("실패")
    "scheduled.chip.paused" -> tr("일시 중지됨")
    "scheduled.chip.uncertain" -> tr("전송 확인 필요")
    "scheduled.chip.sent" -> tr("보냄")
    "scheduled.chip.sentLate" -> tr("늦게 보냄")
    "scheduled.chip.deleted" -> tr("삭제됨")
    "scheduled.chip.retrying" -> tr("다시 시도 중")
    else -> null
}

internal fun scheduledChipTone(row: JSONObject): ScheduledTone = when {
    row.str("status") in SCHEDULED_ATTENTION_STATUSES -> ScheduledTone.ALERT
    row.str("status") == "sent" -> ScheduledTone.DONE
    else -> ScheduledTone.INFO
}

private val pauseReasonKeys = mapOf(
    "overdue" to "scheduled.reason.overdue",
    "restored" to "scheduled.reason.restored",
    "edit_abandoned" to "scheduled.reason.editAbandoned",
    "account_disabled" to "scheduled.reason.accountDisabled",
    "needs_reauth" to "scheduled.reason.needsReauth",
    "user" to "scheduled.reason.user",
)

private val failureReasonKeys = mapOf(
    "smtp_rejected" to "scheduled.reason.smtpRejected",
    "too_large" to "scheduled.reason.tooLarge",
    "config" to "scheduled.reason.config",
    "tls" to "scheduled.reason.tls",
    "invalid_message" to "scheduled.reason.invalidMessage",
    "alias_missing" to "scheduled.reason.aliasMissing",
    "decrypt_failed" to "scheduled.reason.decryptFailed",
    "account_missing" to "scheduled.reason.accountMissing",
    "gave_up" to "scheduled.reason.gaveUp",
    "smtp_auth_disabled" to "compose.smtpAuthDisabled",
)

internal fun scheduledReasonKey(row: JSONObject?): String? {
    if (row == null) return null
    return when (row.str("status")) {
        "uncertain" -> "scheduled.reason.uncertain"
        "paused" -> pauseReasonKeys[row.str("pauseReason")] ?: "scheduled.reason.paused"
        "failed" -> failureReasonKeys[row.str("failureCode")] ?: "scheduled.reason.failed"
        "cancelled" -> "scheduled.reason.deleted"
        else -> if (isScheduledRetrying(row)) "scheduled.reason.retrying" else null
    }
}

private fun reasonTemplate(key: String): String = when (key) {
    "scheduled.reason.overdue" -> tr("6시간 넘게 늦어져 MailFlow가 보내지 않고 보류했습니다. 지금 보내거나 새 시간을 고르세요.")
    "scheduled.reason.restored" -> tr("백업을 복원할 때 일시 중지되었습니다.")
    "scheduled.reason.editAbandoned" -> tr("보낼 시간에 편집 중이었습니다.")
    "scheduled.reason.accountDisabled" -> tr("계정이 꺼져 있습니다.")
    "scheduled.reason.needsReauth" -> tr("보내려면 계정에 다시 로그인하세요.")
    "scheduled.reason.user" -> tr("직접 일시 중지했습니다.")
    "scheduled.reason.paused" -> tr("일시 중지되어 있습니다.")
    "scheduled.reason.smtpRejected" -> tr("메일 서버가 거부했습니다.")
    "scheduled.reason.tooLarge" -> tr("메일 서버에 비해 너무 큽니다.")
    "scheduled.reason.config" -> tr("계정의 보내기 설정을 확인해야 합니다.")
    "scheduled.reason.tls" -> tr("메일 서버와의 보안 연결에 실패했습니다.")
    "scheduled.reason.invalidMessage" -> tr("메시지를 구성할 수 없었습니다.")
    "scheduled.reason.aliasMissing" -> tr("보낼 주소가 더 이상 없습니다.")
    "scheduled.reason.decryptFailed" -> tr("이 서버에서 복호화할 수 없었습니다.")
    "scheduled.reason.accountMissing" -> tr("계정이 더 이상 없습니다.")
    "scheduled.reason.gaveUp" -> tr("메일 서버 오류가 계속되어 MailFlow가 다시 시도하지 않습니다.")
    "scheduled.reason.failed" -> tr("보낼 수 없었습니다.")
    "scheduled.reason.uncertain" -> tr("보내는 도중 MailFlow가 멈췄습니다. 전달되었을 수도, 아닐 수도 있습니다. 보낸 편지함을 확인하세요.")
    "scheduled.reason.retrying" -> tr("마지막 시도가 실패했습니다. 다음 시도: {1}.")
    "scheduled.reason.deleted" -> tr("{1}까지 복원할 수 있습니다.")
    "compose.smtpAuthDisabled" -> tr("Microsoft가 이 계정에서 메일 앱(SMTP)으로 보내기를 껐습니다. 웹용 Outlook에서는 계속 보낼 수 있습니다. 회사 또는 학교 계정이라면 관리자가 다시 켤 수 있습니다.")
    else -> ""
}

internal fun scheduledReason(
    row: JSONObject, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = AppLanguage.locale, clock: String = ""
): String? {
    val key = scheduledReasonKey(row) ?: return null
    return when (key) {
        "scheduled.reason.retrying" -> tr("마지막 시도가 실패했습니다. 다음 시도: {1}.",
            formatScheduledTime(row.str("dueAt"), zone, locale, now, clock))
        "scheduled.reason.deleted" -> tr("{1}까지 복원할 수 있습니다.",
            formatScheduledTime(row.str("restoreUntil"), zone, locale, now, clock))
        else -> reasonTemplate(key)
    }
}

// The server's reply, or MailFlow's explanation; never "try again" beside an uncertain message.
internal fun scheduledFailureDetail(row: JSONObject): String? {
    if (row.str("status") == "sent") return null
    val detail = row.str("failureDetail").trim()
    if (detail.isBlank()) return null
    if (row.str("status") == "uncertain" && Regex("try again", RegexOption.IGNORE_CASE).containsMatchIn(detail)) return null
    val reason = scheduledReasonKey(row)
    return detail.takeIf { reason != null || isScheduledRetrying(row) }
}

internal fun scheduledFailureDetailText(row: JSONObject): String? {
    val detail = scheduledFailureDetail(row) ?: return null
    return if (Regex("""^[245]\d\d[\s-]""").containsMatchIn(detail)) tr("서버 응답: {1}", detail)
    else tr("전달된 이유: {1}", detail)
}

// "Alice" from "Alice <alice@example.com>", the address when there is no name.
internal fun scheduledAddressName(value: Any?): String {
    if (value == null || value == JSONObject.NULL) return ""
    if (value is JSONObject) {
        return value.str("name").trim().ifEmpty { value.str("address").ifBlank { value.str("email") } }.trim()
    }
    if (value is JSONArray) return ""
    val text = value.toString().trim()
    val match = Regex("""^"?([^"<]*?)"?\s*<([^>]+)>$""").matchEntire(text)
    if (match != null) {
        val name = match.groupValues[1].trim()
        if (name.isNotEmpty()) return name
        return match.groupValues[2].trim()
    }
    return text
}

internal fun recipientsOf(summary: JSONObject?, max: Int = 2): RecipientSummary {
    val to = summary?.optJSONArray("to") ?: JSONArray()
    val names = (0 until to.length()).mapNotNull {
        scheduledAddressName(if (to.isNull(it)) null else to.opt(it)).takeIf { name -> name.isNotEmpty() }
    }
    val shown = names.take(max)
    val more = names.size - shown.size + (summary?.optInt("ccCount", 0) ?: 0).coerceAtLeast(0) +
        (summary?.optInt("bccCount", 0) ?: 0).coerceAtLeast(0)
    return RecipientSummary(shown, more)
}

// The lines a sent message's row adds: late, refused and deferred recipients, and its Sent copy.
// A message the user marked as sent has no outcome of its own (sentCopySaved is null).
internal fun scheduledSentNotes(
    row: JSONObject, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = AppLanguage.locale, clock: String = ""
): List<ScheduledSentNote> {
    if (row.str("status") != "sent") return emptyList()
    val result = row.optJSONObject("result") ?: return emptyList()
    val sentCopySaved: Boolean? = if (result.has("sentCopySaved") && !result.isNull("sentCopySaved")) {
        result.optBoolean("sentCopySaved")
    } else null
    val notes = mutableListOf<ScheduledSentNote>()
    if (sentCopySaved == null && result.str("messageId").isBlank()) {
        notes += ScheduledSentNote("marked", ScheduledTone.INFO, tr("보냄으로 표시했습니다."))
        return notes
    }
    if (row.optBoolean("sentLate")) {
        val scheduled = formatScheduledTime(row.str("sendAt"), zone, locale, now, clock)
        val sent = formatScheduledTime(row.str("sentAt"), zone, locale, now, clock)
        val text = if (result.str("lateReason") == "offline") {
            tr("늦게 보냄: {1}에 예약, MailFlow가 오프라인이어서 {2}에 보냄.", scheduled, sent)
        } else {
            tr("늦게 보냄: {1}에 예약, {2}에 보냄.", scheduled, sent)
        }
        notes += ScheduledSentNote("late", ScheduledTone.INFO, text)
    }
    val rejected = result.optJSONArray("rejected")?.let { array ->
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }.orEmpty()
    if (rejected.isNotEmpty()) {
        notes += ScheduledSentNote("rejected", ScheduledTone.ALERT,
            tr("메일 서버가 거부한 받는 사람: {1}", rejected.joinToString(", ")))
    }
    val deferred = result.optJSONArray("deferred")?.let { array ->
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }.orEmpty()
    if (deferred.isNotEmpty()) {
        notes += ScheduledSentNote("deferred", ScheduledTone.ALERT,
            tr("{1}에게 전달되지 않음: 상대 서버가 나중에 다시 시도하라고 했지만 MailFlow는 다시 시도하지 않습니다. 다시 보내세요.", deferred.joinToString(", ")))
    }
    if (sentCopySaved == false) {
        val text = if (result.str("sentCopyReason") == "no_sent_folder") {
            tr("사본이 저장되지 않음: 계정에 보낸 편지함이 없습니다.")
        } else tr("보낸 편지함에 사본을 저장할 수 없었습니다.")
        notes += ScheduledSentNote("copy", ScheduledTone.ALERT, text)
    }
    return notes
}

internal fun scheduledRowLabel(
    row: JSONObject, whenText: String, summary: JSONObject?, reason: String?,
    locale: Locale = AppLanguage.locale
): String {
    val recipients = recipientsOf(summary)
    val parts = mutableListOf<String>()
    parts += if (row.str("status") == "sent") tr("보냄: {1}", whenText) else tr("예약됨: {1}", whenText)
    if (recipients.names.isNotEmpty()) {
        parts += if (recipients.more > 0) {
            tr("받는 사람 {1} 외 {2}명", recipients.names.joinToString(", "), recipients.more)
        } else tr("받는 사람 {1}", recipients.names.joinToString(", "))
    }
    val subject = summary?.str("subject").orEmpty().ifBlank { tr("(제목 없음)") }
    parts += tr("제목 {1}", subject)
    val chip = scheduledChipText(row)
    if (chip != null) parts += if (reason != null) "$chip: $reason" else chip
    return parts.joinToString(", ")
}

internal fun scheduledSummarySubject(row: JSONObject): String {
    val summary = row.optJSONObject("summary")
    val subject = summary?.str("subject").orEmpty().trim()
    if (subject.isNotEmpty()) return subject
    return if (row.str("status") == "sent") tr("보낸 메시지") else tr("(제목 없음)")
}

internal fun scheduledSummarySnippet(row: JSONObject): String =
    row.optJSONObject("summary")?.str("snippet").orEmpty()

internal fun scheduledAttachmentCount(row: JSONObject): Int =
    row.optJSONObject("summary")?.optInt("attachmentCount", 0) ?: 0

internal fun scheduledAccountLabel(row: JSONObject, accounts: List<JSONObject>): String {
    val account = accounts.firstOrNull { it.str("id") == row.str("accountId") } ?: return ""
    return account.str("name").trim().ifEmpty { account.str("email_address").trim() }
}

// A failed refresh keeps the summary seen for a message the server has since cleared (a sent copy
// has its content deleted), as the web store does, so the row still says what was sent.
internal fun mergeScheduledRows(previous: List<JSONObject>, next: List<JSONObject>): List<JSONObject> {
    val old = previous.associateBy { it.str("id") }
    return next.map { row ->
        if (row.optJSONObject("summary") != null) return@map row
        val summary = old[row.str("id")]?.optJSONObject("summary") ?: return@map row
        JSONObject(row.toString()).put("summary", JSONObject(summary.toString()))
    }
}

internal fun scheduledCounts(rows: List<JSONObject>, now: Long = System.currentTimeMillis()): ScheduledCounts {
    var pending = 0
    var attention = 0
    for (row in rows) when (row.str("status")) {
        in SCHEDULED_ATTENTION_STATUSES -> attention++
        "scheduled", "editing", "sending" -> pending++
        "cancelled" -> if (isRestorable(row, now)) pending++
    }
    return ScheduledCounts(pending, attention)
}

// The server's scheduled count from GET /mail/unread-counts: { scheduled: { pending, attention } }.
internal fun scheduledCountsFromServer(counts: JSONObject?): ScheduledCounts? {
    val scheduled = counts?.optJSONObject("scheduled") ?: return null
    if (!scheduled.has("pending")) return null
    val pending = scheduled.optInt("pending", 0)
    val attention = scheduled.optInt("attention", 0)
    return ScheduledCounts(pending.coerceAtLeast(0), attention.coerceAtLeast(0))
}

// What to tell the user about the changes between two lists: a message the sender sent, or one
// that came to need the user from scheduled, sending or an abandoned edit.
internal fun changeNotices(previous: List<JSONObject>?, next: List<JSONObject>?): List<ScheduledNotice> {
    if (previous == null || next == null) return emptyList()
    val before = previous.associateBy { it.str("id") }
    val notices = mutableListOf<ScheduledNotice>()
    for (row in next) {
        val was = before[row.str("id")] ?: continue
        if (was.str("status") == row.str("status")) continue
        val summary = row.optJSONObject("summary") ?: was.optJSONObject("summary")
        if (row.str("status") == "sent" && was.str("status") != "uncertain") {
            notices += ScheduledNotice(ScheduledNoticeKind.SENT, row, summary)
        } else if (row.str("status") in SCHEDULED_ATTENTION_STATUSES &&
            !(row.str("status") == "paused" && row.str("pauseReason") == "user") &&
            (was.str("status") in setOf("scheduled", "sending") ||
                (was.str("status") == "editing" && row.str("pauseReason") == "edit_abandoned"))
        ) {
            notices += ScheduledNotice(ScheduledNoticeKind.ATTENTION, row, summary)
        }
    }
    return notices
}

// The in-app notice for a change: a sent message with View (its copy in Sent, else Scheduled), and
// a message that needs the user, with the reason and Open.
internal fun scheduledNoticeToast(notice: ScheduledNotice): ScheduledToast {
    val row = notice.row
    val subject = notice.summary?.str("subject").orEmpty().ifBlank { tr("(제목 없음)") }
    if (notice.kind == ScheduledNoticeKind.SENT) {
        val result = row.optJSONObject("result")
        val hasCopy = result != null && result.str("sentFolder").isNotBlank() && result.str("messageId").isNotBlank()
        return ScheduledToast(
            title = tr("예약 메시지를 보냈습니다"),
            body = if (notice.summary != null) subject else tr("보낸 메시지"),
            alert = false, actionLabel = tr("보기"), openSentCopy = hasCopy
        )
    }
    val reason = scheduledReason(row) ?: tr("보낼 수 없었습니다.")
    return ScheduledToast(
        title = subject, body = tr("보내지 않음: {1}", reason), alert = true,
        actionLabel = tr("열기"), openSentCopy = false
    )
}
