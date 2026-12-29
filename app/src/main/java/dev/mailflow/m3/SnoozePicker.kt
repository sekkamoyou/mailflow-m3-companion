@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.ResolverStyle
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale

// Snooze picker matching frontend-material/src/utils/snoozeTimes.js (not Send later's presets).
internal const val SNOOZE_DEFAULT_TIME = "09:00"
internal const val SNOOZE_MORNING_HOUR = 9
internal const val SNOOZE_MAX_AHEAD_MS = 366L * 86_400_000L
private const val SNOOZE_DAY_MS = 86_400_000L

internal data class SnoozePreset(val id: String, val label: String, val at: Instant)

internal fun snoozePresets(
    now: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()
): List<SnoozePreset> {
    val local = now.atZone(zone)
    val tomorrow = local.toLocalDate().plusDays(1).atTime(SNOOZE_MORNING_HOUR, 0).atZone(zone).toInstant()
    val nextWeek = local.toLocalDate().with(TemporalAdjusters.next(WeekFields.of(locale).firstDayOfWeek))
        .atTime(SNOOZE_MORNING_HOUR, 0).atZone(zone).toInstant()
    return listOf(
        SnoozePreset("threeHours", tr("3시간 후"), local.plusHours(3).toInstant()),
        SnoozePreset("tomorrowMorning", tr("내일 오전 9시"), tomorrow),
        SnoozePreset("nextWeek", tr("다음 주 오전 9시"), nextWeek)
    )
}

internal fun snoozeMinDate(now: Instant, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
    now.atZone(zone).toLocalDate()

// Latest selectable date is one day inside the server's 366-day snooze limit.
internal fun snoozeMaxDate(now: Instant, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
    now.plusMillis(SNOOZE_MAX_AHEAD_MS - SNOOZE_DAY_MS).atZone(zone).toLocalDate()

internal fun snoozeDefaultDate(now: Instant, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
    snoozeMinDate(now, zone).plusDays(1)

private val snoozeDatePattern = DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT)
private val snoozeTimePattern = Regex("""^(\d{2}):(\d{2})(?::\d{2}(?:\.\d+)?)?$""")

internal fun snoozeCustomUntil(date: LocalDate, hour: Int, minute: Int, zone: ZoneId): Instant? {
    if (hour !in 0..23 || minute !in 0..59) return null
    return date.atTime(hour, minute).atZone(zone).toInstant()
}

internal fun snoozeCustomUntil(date: LocalDate, time: String, zone: ZoneId): Instant? {
    val match = snoozeTimePattern.matchEntire(time) ?: return null
    return snoozeCustomUntil(date, match.groupValues[1].toInt(), match.groupValues[2].toInt(), zone)
}

internal fun snoozeCustomUntil(date: String?, time: String?, zone: ZoneId): Instant? {
    val day = runCatching { LocalDate.parse(date.orEmpty(), snoozeDatePattern) }.getOrNull() ?: return null
    return snoozeCustomUntil(day, time.orEmpty(), zone)
}

internal fun snoozeTooFar(until: Instant?, now: Instant): Boolean =
    until != null && until.toEpochMilli() > now.toEpochMilli() + SNOOZE_MAX_AHEAD_MS

internal fun snoozeCustomAllowed(until: Instant?, now: Instant): Boolean =
    until != null && !snoozeTooFar(until, now)

private fun snoozeDateText(date: LocalDate, locale: Locale): String =
    if (locale.language == "ko") "${date.year}년 ${date.monthValue}월 ${date.dayOfMonth}일"
    else date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))

@Composable
fun SnoozePicker(close: () -> Unit, choose: (Instant) -> Unit) {
    val zone = remember { ZoneId.systemDefault() }
    val locale = AppLanguage.locale
    val now = remember { Instant.now() }
    // The device region can differ from the selected translation language.
    val region = android.content.res.Resources.getSystem().configuration.locales[0]
    val presets = remember(now, zone, region) { snoozePresets(now, zone, region) }
    var custom by remember { mutableStateOf(false) }
    var dateDialog by remember { mutableStateOf(false) }
    val defaultDate = remember(now, zone) { snoozeDefaultDate(now, zone) }
    var date by remember { mutableStateOf(defaultDate) }
    val timeState = rememberTimePickerState(
        initialHour = SNOOZE_MORNING_HOUR,
        initialMinute = 0,
        is24Hour = true
    )
    val bounds = remember(now, zone) { snoozeMinDate(now, zone) to snoozeMaxDate(now, zone) }
    val chosen = if (custom) snoozeCustomUntil(date, timeState.hour, timeState.minute, zone) else null
    val allowed = chosen != null && !snoozeTooFar(chosen, Instant.now())

    if (!custom) {
        AlertDialog(
            onDismissRequest = close,
            title = { Text(tr("다시 알림")) },
            text = {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    for (preset in presets) {
                        ListItem(
                            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { choose(preset.at) },
                            leadingContent = { Icon(Icons.Outlined.Schedule, null) },
                            headlineContent = { Text(preset.label, style = MaterialTheme.typography.bodyLarge) },
                            supportingContent = {
                                Text(formatSendAt(preset.at, zone, locale, now),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                        )
                    }
                    ListItem(
                        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { custom = true },
                        leadingContent = { Icon(Icons.Outlined.CalendarMonth, null) },
                        headlineContent = { Text(tr("사용자 지정 날짜·시간")) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                    )
                    Text(tr("시간대: {1}", zone.id), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                }
            },
            confirmButton = { TextButton(close) { Text(tr("취소")) } }
        )
    } else {
        AlertDialog(
            onDismissRequest = { custom = false },
            title = { Text(tr("날짜 및 시간 선택")) },
            text = {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ListItem(
                        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { dateDialog = true },
                        headlineContent = {
                            Text(tr("날짜"), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        },
                        supportingContent = {
                            Text(snoozeDateText(date, locale), style = MaterialTheme.typography.bodyLarge)
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                    )
                    Text(tr("시간"), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp))
                    TimeInput(state = timeState)
                    val status = when {
                        chosen == null -> tr("날짜와 시간을 입력하세요.")
                        snoozeTooFar(chosen, Instant.now()) -> tr("앞으로 366일 이내의 시간을 선택하세요.")
                        else -> tr("{1}에 다시 알림", formatSendAt(chosen, zone, locale, now))
                    }
                    Text(status, style = MaterialTheme.typography.bodyMedium,
                        color = if (!allowed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp))
                    Text(tr("시간대: {1}", zone.id), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp))
                }
            },
            confirmButton = {
                TextButton({
                    val at = chosen
                    if (at != null && !snoozeTooFar(at, Instant.now())) choose(at)
                }, enabled = allowed) { Text(tr("다시 알림")) }
            },
            dismissButton = { TextButton({ custom = false }) { Text(tr("뒤로")) } }
        )
    }
    if (custom && dateDialog) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = remember(bounds) {
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                        val day = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate()
                        return !day.isBefore(bounds.first) && !day.isAfter(bounds.second)
                    }
                }
            }
        )
        DatePickerDialog(
            onDismissRequest = { dateDialog = false },
            confirmButton = {
                TextButton({
                    pickerState.selectedDateMillis?.let {
                        date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                    }
                    dateDialog = false
                }, enabled = pickerState.selectedDateMillis != null) { Text(tr("적용")) }
            },
            dismissButton = { TextButton({ dateDialog = false }) { Text(tr("취소")) } }
        ) {
            DatePicker(pickerState, modifier = Modifier.verticalScroll(rememberScrollState()))
        }
    }
}
