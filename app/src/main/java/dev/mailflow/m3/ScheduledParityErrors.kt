package dev.mailflow.m3

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

internal enum class ScheduleConfirmKind { UNCERTAIN, RESTORED }

internal data class ScheduledApiFailure(
    val status: Int,
    val code: String,
    val state: String,
    val serverNow: String?,
    val message: String
)

internal fun scheduledApiFailure(error: Throwable): ScheduledApiFailure? {
    if (error !is ApiError) return null
    val details: JSONObject = error.details
    return ScheduledApiFailure(
        status = error.status,
        code = details.str("code"),
        state = details.str("status"),
        serverNow = if (details.isNull("serverNow")) null else details.str("serverNow").ifBlank { null },
        message = details.str("error").ifBlank { error.message.orEmpty() }
    )
}

internal fun scheduleConfirmKind(error: Throwable): ScheduleConfirmKind? = when (scheduledApiFailure(error)?.code) {
    "confirm_uncertain" -> ScheduleConfirmKind.UNCERTAIN
    "confirm_restored" -> ScheduleConfirmKind.RESTORED
    else -> null
}

internal fun scheduledConfirmationFor(row: JSONObject): ScheduleConfirmKind? {
    val status = row.str("status")
    val before = row.str("statusBefore")
    if (status == "uncertain" || before == "uncertain") return ScheduleConfirmKind.UNCERTAIN
    if (row.str("pauseReason") == "restored") return ScheduleConfirmKind.RESTORED
    return null
}

private fun limitErrorText(failure: ScheduledApiFailure): String? = when (failure.code) {
    "too_many" -> tr("예약할 수 있는 메시지 수가 이미 가득 찼습니다. 먼저 일부를 보내거나 삭제하세요.")
    "too_much_storage" -> tr("예약된 메시지가 사용할 수 있는 공간을 모두 차지하고 있습니다. 먼저 일부를 보내거나 삭제하세요.")
    "rate_limited" -> tr("짧은 시간에 너무 많은 메시지를 예약했습니다. 1분 후에 다시 시도하세요.")
    "payload_too_large" -> tr("이 메시지는 너무 커서 예약할 수 없습니다. 본문과 삽입된 이미지가 너무 많은 공간을 차지합니다.")
    "decrypt_failed" -> tr("이 서버에서 복호화할 수 없었습니다.")
    "sending_now" -> tr("곧 보내집니다.")
    else -> null
}

// A too_soon or too_far refusal, with the server's time when this device's clock explains it.
internal fun scheduledTimeErrorText(
    failure: ScheduledApiFailure, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = AppLanguage.locale, clock: String = ""
): String? {
    val said = when (failure.code) {
        "too_soon" -> tr("지금부터 최소 1분 이후의 시간을 선택하세요.")
        "too_far" -> tr("앞으로 366일 이내의 시간을 선택하세요.")
        else -> return null
    }
    val skew = clockSkewMs(failure.serverNow, now) ?: return said
    val minutes = max(1, (abs(skew) / 60_000.0).roundToInt())
    val time = formatSendAt(failure.serverNow, zone, locale, now, clock)
    val note = if (skew > 0) {
        tr("이 기기의 시계가 서버보다 {1}분 느립니다. 서버 시간은 {2}입니다.", minutes, time)
    } else {
        tr("이 기기의 시계가 서버보다 {1}분 빠릅니다. 서버 시간은 {2}입니다.", minutes, time)
    }
    return "$said $note"
}

// What to tell the user about a refused schedule or save, in their language: limits, a lost hold,
// a newer version, and a too_soon or too_far with the server's time.
internal fun scheduleErrorText(
    error: Throwable, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = AppLanguage.locale, clock: String = ""
): String {
    val failure = scheduledApiFailure(error)
    if (failure == null) return error.userMessage()
    limitErrorText(failure)?.let { return it }
    return when (failure.code) {
        "hold_lost" -> when {
            failure.status == 404 || failure.state == "cancelled" ->
                tr("이 메시지는 다른 곳에서 삭제되어 여기서 더 이상 저장할 수 없습니다. 작성한 내용은 복사할 수 있도록 그대로 남아 있습니다.")
            failure.state == "sending" || failure.state == "sent" ->
                tr("이 메시지는 다른 창에서 보내져 여기서 더 이상 저장할 수 없습니다. 작성한 내용은 복사할 수 있도록 그대로 남아 있습니다.")
            else -> tr("이 메시지가 다른 창에서 열려 여기서는 더 이상 저장할 수 없습니다. 복사할 수 있도록 작성한 내용은 여기에 남아 있습니다.")
        }
        "held_elsewhere" -> tr("이 메시지는 다른 창에서 열려 있습니다.")
        "version_conflict" -> tr("이 메시지가 다른 곳에서 변경되었습니다. 최신 버전을 보려면 닫고 예약됨에서 다시 여세요.")
        "too_soon", "too_far" -> scheduledTimeErrorText(failure, now, zone, locale, clock)!!
        else -> failure.message.ifBlank { tr("메시지를 예약하지 못했습니다.") }
    }
}

// What the server answers when it would not change a message, as the user is told it.
internal fun scheduledActionErrorText(
    error: Throwable, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = AppLanguage.locale, clock: String = ""
): String {
    val failure = scheduledApiFailure(error)
    if (failure == null) return error.userMessage()
    limitErrorText(failure)?.let { return it }
    when (failure.code) {
        "needs_reauth" -> return tr("먼저 계정에 다시 로그인한 뒤 다시 시작하세요.")
        "account_disabled" -> return tr("먼저 계정을 다시 켠 뒤 다시 시작하세요.")
        "held_elsewhere" -> return tr("이 메시지는 다른 창에서 열려 있습니다.")
        "undo_expired" -> return tr("실행 취소하기에 너무 늦었습니다. 메시지가 나가는 중입니다.")
        "too_soon", "too_far", "version_conflict" -> return scheduleErrorText(error, now, zone, locale, clock)
        "confirm_uncertain" -> return tr("이미 전달되었을 수 있습니다. 먼저 보낸편지함을 확인하세요.")
        "confirm_restored" -> return tr("백업을 복원할 때 일시 중지되었습니다. 이전 서버가 아직 실행 중이면 그쪽에서도 보낼 수 있습니다.")
    }
    if (failure.status == 404) return tr("이 예약 메시지는 더 이상 없습니다.")
    if (failure.status == 409) {
        when (failure.state) {
            "sending" -> return tr("지금 바로 보내는 중입니다.")
            "sent" -> return tr("이미 보냈습니다.")
            "cancelled" -> return tr("삭제되었습니다.")
            "editing" -> return tr("다른 창에서 편집 중입니다.")
        }
    }
    return failure.message.ifBlank { tr("예약 메시지를 변경할 수 없었습니다.") }
}

internal fun scheduleConfirmTitle(kind: ScheduleConfirmKind, sendNow: Boolean = false): String = when (kind) {
    ScheduleConfirmKind.UNCERTAIN -> tr("이미 전달되었을 수 있습니다")
    ScheduleConfirmKind.RESTORED -> tr("백업 복원으로 일시 중지됨")
}

internal fun scheduleConfirmBody(kind: ScheduleConfirmKind): String = when (kind) {
    ScheduleConfirmKind.UNCERTAIN -> tr("보내는 도중 MailFlow가 멈췄습니다. 먼저 보낸 편지함을 확인하세요. 그래도 다시 보낼까요?")
    ScheduleConfirmKind.RESTORED -> tr("백업을 복원할 때 일시 중지되었습니다. 이전 서버가 아직 실행 중이면 그쪽에서도 보낼 수 있습니다. 여기서 보낼까요?")
}

internal fun scheduleConfirmGo(kind: ScheduleConfirmKind, sendNow: Boolean = true): String = when (kind) {
    ScheduleConfirmKind.UNCERTAIN -> if (sendNow) tr("그래도 보내기") else tr("그래도 예약")
    ScheduleConfirmKind.RESTORED -> if (sendNow) tr("여기서 보내기") else tr("그래도 예약")
}

internal fun scheduledSendNowPayload(confirmed: Boolean = false, editToken: String? = null): JSONObject {
    val data = JSONObject()
    if (confirmed) data.put("confirm", true)
    if (!editToken.isNullOrBlank()) data.put("editToken", editToken)
    return data
}

internal fun scheduledResumePayload(confirmed: Boolean = false): JSONObject {
    val data = JSONObject()
    if (confirmed) data.put("confirm", true)
    return data
}

internal fun scheduledCancelResultMessage(status: String, sendAt: String?, pauseReason: String?, now: Instant, zone: ZoneId): String =
    when {
        status == "paused" && pauseReason == "user" ->
            tr("복원했고 일시 중지했습니다. 보낼 때 다시 시작하세요.")
        status == "scheduled" && !sendAt.isNullOrBlank() ->
            tr("{1}에 예약됨", formatSendAt(sendAt, zone))
        status == "scheduled" -> tr("복원했습니다")
        else -> tr("복원했습니다")
    }
