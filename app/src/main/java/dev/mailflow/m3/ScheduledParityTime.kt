package dev.mailflow.m3

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs

// Send later's clock (#543): presets and custom dates are worked out in this device's own IANA
// zone and wall clock. The server checks the result against its own clock (routes/scheduled.js
// checkSendAt) and is the authority; these limits only keep the picker honest.
internal const val SCHEDULE_MIN_AHEAD_MS = 60_000L
internal const val SCHEDULE_MAX_AHEAD_MS = 366L * 86_400_000L
internal const val SCHEDULE_MORNING_HOUR = 8
internal const val SCHEDULE_AFTERNOON_HOUR = 13
internal const val SCHEDULE_EVENING_HOUR = 18
internal const val SCHEDULE_LATER_TODAY_UNTIL_HOUR = 16
internal const val SCHEDULE_HOLD_RENEW_MS = 5 * 60_000L
internal const val SCHEDULE_DUE_MARGIN_MS = 60_000L
internal const val SCHEDULE_SEND_NOW_DELAY_MS = 10_000L
internal const val SCHEDULE_CREATE_UNDO_MS = 10_000L
internal const val SCHEDULED_HIGHLIGHT_MS = 4_000L

internal enum class SendTimeProblem { INVALID, PAST, TOO_SOON, TOO_FAR }

internal data class SchedulePreset(val id: String, val label: String, val at: Instant)

internal data class StoredZoneTime(val time: String, val zone: String)

internal fun localDayAt(now: Instant, zone: ZoneId, days: Long, hour: Int, minute: Int = 0): Instant =
    now.atZone(zone).toLocalDate().plusDays(days).atTime(hour, minute).atZone(zone).toInstant()

internal fun scheduleTimeProblem(at: Instant?, now: Instant): SendTimeProblem? {
    if (at == null) return SendTimeProblem.INVALID
    val ahead = at.toEpochMilli() - now.toEpochMilli()
    if (ahead <= 0) return SendTimeProblem.PAST
    if (ahead < SCHEDULE_MIN_AHEAD_MS) return SendTimeProblem.TOO_SOON
    if (ahead > SCHEDULE_MAX_AHEAD_MS) return SendTimeProblem.TOO_FAR
    return null
}

internal fun sendTimeProblemText(problem: SendTimeProblem): String = when (problem) {
    SendTimeProblem.INVALID -> tr("날짜와 시간을 입력하세요.")
    SendTimeProblem.PAST -> tr("이미 지난 시간입니다.")
    SendTimeProblem.TOO_SOON -> tr("지금부터 최소 1분 이후의 시간을 선택하세요.")
    SendTimeProblem.TOO_FAR -> tr("앞으로 366일 이내의 시간을 선택하세요.")
}

// Soonest first: later today at 18:00 before 16:00, tomorrow morning 08:00 and afternoon 13:00,
// and next Monday morning 08:00 (left out on Sunday, when it is tomorrow morning).
internal fun schedulePresets(now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<SchedulePreset> {
    val local = now.atZone(zone)
    val jsDay = local.dayOfWeek.value % 7
    return buildList {
        if (local.hour < SCHEDULE_LATER_TODAY_UNTIL_HOUR) {
            add(SchedulePreset("laterToday", tr("오늘 늦게"),
                localDayAt(now, zone, 0, SCHEDULE_EVENING_HOUR)))
        }
        add(SchedulePreset("tomorrowMorning", tr("내일 오전"),
            localDayAt(now, zone, 1, SCHEDULE_MORNING_HOUR)))
        add(SchedulePreset("tomorrowAfternoon", tr("내일 오후"),
            localDayAt(now, zone, 1, SCHEDULE_AFTERNOON_HOUR)))
        if (jsDay != 0) {
            val offset = ((8 - jsDay) % 7).let { if (it == 0) 7 else it }
            add(SchedulePreset("mondayMorning", tr("월요일 오전"),
                localDayAt(now, zone, offset.toLong(), SCHEDULE_MORNING_HOUR)))
        }
    }
}

internal fun defaultCustomSchedule(now: Instant, zone: ZoneId = ZoneId.systemDefault()): Instant =
    localDayAt(now, zone, 1, SCHEDULE_MORNING_HOUR)

internal fun scheduleDateBounds(now: Instant, zone: ZoneId = ZoneId.systemDefault()): Pair<LocalDate, LocalDate> {
    val today = now.atZone(zone).toLocalDate()
    val last = now.plusMillis(SCHEDULE_MAX_AHEAD_MS).atZone(zone).toLocalDate()
    return today to last
}

private val scheduleDatePattern = DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT)
private val scheduleTimePattern = Regex("""^(\d{2}):(\d{2})(?::\d{2}(?:\.\d+)?)?$""")

internal fun localDateValue(time: ZonedDateTime): String = time.toLocalDate().toString()
internal fun localTimeValue(time: ZonedDateTime): String = "%02d:%02d".format(time.hour, time.minute)
internal fun localDateTimeValue(time: ZonedDateTime): String = "${localDateValue(time)}T${localTimeValue(time)}"

// A date ("2026-10-28") and a time ("08:00") from the picker, as a local instant; null when either
// is missing or not a real date (Feb 30 does not roll over into March).
internal fun resolveScheduleCustom(date: String?, time: String?, zone: ZoneId): Instant? {
    val day = runCatching { LocalDate.parse(date.orEmpty(), scheduleDatePattern) }.getOrNull() ?: return null
    val tm = scheduleTimePattern.matchEntire(time.orEmpty()) ?: return null
    val hour = tm.groupValues[1].toInt()
    val minute = tm.groupValues[2].toInt()
    if (hour > 23 || minute > 59) return null
    return resolveScheduleCustom(day, hour, minute, zone)
}

internal fun resolveScheduleCustom(date: LocalDate, hour: Int, minute: Int, zone: ZoneId): Instant? {
    if (hour !in 0..23 || minute !in 0..59) return null
    return date.atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant()
}

internal fun resolveScheduleLocalDateTime(value: String?, zone: ZoneId): Instant? {
    val parts = value.orEmpty().split('T')
    if (parts.size != 2) return null
    return resolveScheduleCustom(parts[0], parts[1], zone)
}

private fun clockPattern(locale: Locale, clock: String): String = when (clock) {
    "24" -> "HH:mm"
    else -> if (locale.language == "ko") "a h:mm" else "h:mm a"
}

internal fun formatScheduleTime(
    value: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = AppLanguage.locale, clock: String = ""
): String = DateTimeFormatter.ofPattern(clockPattern(locale, clock), locale).withZone(zone).format(value)

// "Sun, Oct 25, 8:00 AM" in MailFlow's language and the device's zone, with the year when it is
// not this year's.
internal fun formatSendAt(
    value: Instant?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = AppLanguage.locale,
    now: Instant = Instant.now(), clock: String = ""
): String {
    if (value == null) return ""
    val date = value.atZone(zone)
    val year = if (date.year != now.atZone(zone).year) if (locale.language == "ko") "yyyy년 " else "yyyy" else ""
    if (locale.language == "ko") {
        val monthDay = DateTimeFormatter.ofPattern("M월 d일 (E)", locale).format(date)
        val day = if (year.isEmpty()) monthDay else "${DateTimeFormatter.ofPattern("yyyy년 ", locale).format(date)}$monthDay"
        return "$day ${formatScheduleTime(value, zone, locale, clock)}"
    }
    val day = DateTimeFormatter.ofPattern("EEE, MMM d", locale).format(date)
    val withYear = if (year.isEmpty()) day else "$day, ${DateTimeFormatter.ofPattern("yyyy", locale).format(date)}"
    return "$withYear, ${formatScheduleTime(value, zone, locale, clock)}"
}

internal fun formatSendAt(value: String?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = AppLanguage.locale,
                          now: Instant = Instant.now(), clock: String = ""): String =
    formatSendAt(runCatching { Instant.parse(value.orEmpty()) }.getOrNull(), zone, locale, now, clock)

// "Today 6:00 PM", "Tomorrow 8:00 AM", "Yesterday 8:00 AM", else formatSendAt.
internal fun formatScheduledTime(
    value: Instant?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = AppLanguage.locale,
    now: Instant = Instant.now(), clock: String = ""
): String {
    if (value == null) return ""
    val date = value.atZone(zone)
    val today = now.atZone(zone).toLocalDate()
    val differ = ChronoUnit.DAYS.between(today, date.toLocalDate())
    val time = formatScheduleTime(value, zone, locale, clock)
    return when (differ) {
        0L -> tr("오늘 {1}", time)
        1L -> tr("내일 {1}", time)
        -1L -> tr("어제 {1}", time)
        else -> formatSendAt(value, zone, locale, now, clock)
    }
}

internal fun formatScheduledTime(value: String?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = AppLanguage.locale,
                                 now: Instant = Instant.now(), clock: String = ""): String =
    formatScheduledTime(runCatching { Instant.parse(value.orEmpty()) }.getOrNull(), zone, locale, now, clock)

// The zone it was scheduled in, when that is not this device's and reads differently there.
internal fun storedZoneTime(
    value: Instant?, timeZone: String?, locale: Locale = AppLanguage.locale, here: ZoneId = ZoneId.systemDefault()
): StoredZoneTime? {
    if (value == null || timeZone.isNullOrBlank() || timeZone == here.id) return null
    val zone = runCatching { ZoneId.of(timeZone) }.getOrNull() ?: return null
    val pattern = if (locale.language == "ko") "E a h:mm" else "EEE h:mm a"
    val formatter = DateTimeFormatter.ofPattern(pattern, locale)
    val there = formatter.format(value.atZone(zone))
    val local = formatter.format(value.atZone(here))
    return if (there == local) null else StoredZoneTime(there, timeZone)
}

internal fun storedZoneTime(value: String?, timeZone: String?, locale: Locale = AppLanguage.locale,
                            here: ZoneId = ZoneId.systemDefault()): StoredZoneTime? =
    storedZoneTime(runCatching { Instant.parse(value.orEmpty()) }.getOrNull(), timeZone, locale, here)

// How far this device's clock is behind the server's, from the serverNow a too_soon or too_far
// answer carries; null when it is unknown or under a minute.
internal fun clockSkewMs(serverNow: String?, now: Instant): Long? {
    val server = runCatching { Instant.parse(serverNow.orEmpty()) }.getOrNull() ?: return null
    val skew = server.toEpochMilli() - now.toEpochMilli()
    return if (abs(skew) >= SCHEDULE_MIN_AHEAD_MS) skew else null
}

// What is left of Send now's window once its answer is in, counted from when the request went
// out rather than from the server's undoUntil, so a wrong clock here cannot stretch it.
internal fun sendNowUndoMs(startedAt: Long, now: Long = System.currentTimeMillis()): Long =
    maxOf(0L, minOf(SCHEDULE_SEND_NOW_DELAY_MS, SCHEDULE_SEND_NOW_DELAY_MS - (now - startedAt)))

// Whether a held message was scheduled and has fallen due (or is within the margin), so giving
// the hold back would send it without asking.
internal fun scheduledHoldDue(row: JSONObject, now: Instant = Instant.now()): Boolean {
    val before = row.str("statusBefore").ifBlank { "scheduled" }
    val at = runCatching { Instant.parse(row.str("sendAt")) }.getOrNull() ?: return false
    return before == "scheduled" && at.toEpochMilli() <= now.toEpochMilli() + SCHEDULE_DUE_MARGIN_MS
}

internal fun isScheduleSendShortcut(event: android.view.KeyEvent): Boolean =
    event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
        event.keyCode == android.view.KeyEvent.KEYCODE_ENTER &&
        (event.isCtrlPressed != event.isMetaPressed) && event.isShiftPressed && !event.isAltPressed

internal fun isComposerSendShortcut(event: android.view.KeyEvent): Boolean =
    event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
        event.keyCode == android.view.KeyEvent.KEYCODE_ENTER &&
        (event.isCtrlPressed || event.isMetaPressed) && !event.isAltPressed

internal fun scheduleCreateClientKey(): String = java.util.UUID.randomUUID().toString()

internal fun schedulePayload(
    sendAt: Instant, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()
): JSONObject {
    require(scheduleTimeProblem(sendAt, now) == null) {
        sendTimeProblemText(scheduleTimeProblem(sendAt, now) ?: SendTimeProblem.INVALID)
    }
    return json("sendAt" to sendAt.toString(), "timeZone" to zone.id)
}
