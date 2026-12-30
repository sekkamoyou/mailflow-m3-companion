@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private data class ScheduledAsk(
    val row: JSONObject,
    val action: ScheduledAction,
    val time: Instant? = null,
    val takeover: Boolean = false,
    val confirmKind: ScheduleConfirmKind? = null,
    val title: String,
    val body: String,
    val goLabel: String,
    val danger: Boolean = false
)

private data class ScheduledSnack(
    val id: Long = System.nanoTime(),
    val text: String,
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
    val alert: Boolean = false,
    val until: Long? = null,
    val undoFor: String? = null
)

private var snackIds = 0L
private fun nextSnackId(): Long = ++snackIds

private fun scheduleDateText(date: LocalDate, locale: Locale): String =
    if (locale.language == "ko") "${date.year}년 ${date.monthValue}월 ${date.dayOfMonth}일"
    else date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))

private fun scheduledFlatIndex(groups: ScheduledGroups, id: String, moreSent: Boolean): Int {
    var index = 0
    val sections = listOf(groups.attention, groups.upcoming, groups.sent, groups.deleted)
    for ((position, list) in sections.withIndex()) {
        if (list.isEmpty()) continue
        index++
        for (row in list) {
            if (row.str("id") == id) return index
            index++
        }
        if (position == 2 && moreSent) index++
    }
    return -1
}

// Presets and custom date/time, in this device's zone. The server re-checks the chosen instant
// against its own clock (routes/scheduled.js checkSendAt) and carries serverNow when it refuses.
@Composable
fun SchedulePicker(close: () -> Unit, title: String? = null, choose: (Instant) -> Unit) {
    ComposeSchedulePicker(close, title, anchored = false, choose = choose)
}

internal class ScheduleEditActions(val sendNow: () -> Unit, val saveDraft: () -> Unit)

@Composable
internal fun ComposeSchedulePicker(
    close: () -> Unit,
    title: String? = null,
    anchored: Boolean,
    editActions: ScheduleEditActions? = null,
    choose: (Instant) -> Unit
) {
    val zone = remember { ZoneId.systemDefault() }
    val locale = AppLanguage.locale
    val now = remember { Instant.now() }
    val presets = remember(now, zone) { schedulePresets(now, zone) }
    var custom by remember { mutableStateOf(false) }
    var showTimes by remember { mutableStateOf(editActions == null) }
    var dateDialog by remember { mutableStateOf(false) }
    val defaultCustom = remember(now, zone) { defaultCustomSchedule(now, zone) }
    val defaultLocal = remember(defaultCustom, zone) { defaultCustom.atZone(zone) }
    var date by remember { mutableStateOf(defaultLocal.toLocalDate()) }
    val timeState = rememberTimePickerState(initialHour = defaultLocal.hour, initialMinute = defaultLocal.minute, is24Hour = true)
    val bounds = remember(now, zone) { scheduleDateBounds(now, zone) }
    val chosen = if (custom) resolveScheduleCustom(date, timeState.hour, timeState.minute, zone) else null
    val problem = if (custom) scheduleTimeProblem(chosen, Instant.now()) else null
    val useSheet = useScheduleSheet()
    val pickerTitle = title?.takeIf { it.isNotBlank() } ?: tr("나중에 보내기")

    fun submit() {
        val at = chosen
        if (at != null && problem == null) {
            custom = false
            choose(at)
        }
    }

    fun guardKeys(event: androidx.compose.ui.input.key.KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        if (!isComposerSendShortcut(event.nativeKeyEvent) && !isScheduleSendShortcut(event.nativeKeyEvent)) return false
        if (custom && !event.nativeKeyEvent.isShiftPressed) submit()
        return true
    }

    val fields: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ListItem(
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .clickable(role = Role.Button) { dateDialog = true },
                headlineContent = {
                    Text(tr("날짜"), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                },
                supportingContent = {
                    Text(scheduleDateText(date, locale), style = MaterialTheme.typography.bodyLarge)
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent)
            )
            Text(tr("시간"), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp))
            TimeInput(state = timeState)
            val status = if (problem != null) sendTimeProblemText(problem)
            else chosen?.let { tr("{1}에 보냄", formatSendAt(it, zone, locale, Instant.now())) }.orEmpty()
            Text(status, style = MaterialTheme.typography.bodyMedium,
                color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp))
            Text(tr("시간대: {1}", zone.id), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp))
        }
    }

    if (anchored) {
        DropdownMenu(
            expanded = true,
            onDismissRequest = close,
            modifier = Modifier.width(320.dp).onPreviewKeyEvent(::guardKeys)
        ) {
            if (editActions != null && !showTimes && !custom) {
                DropdownMenuItem(text = { Text(tr("지금 보내기")) }, onClick = editActions.sendNow)
                DropdownMenuItem(text = { Text(tr("예약 시간 변경")) }, onClick = { showTimes = true })
                HorizontalDivider()
                DropdownMenuItem(text = { Text(tr("임시 저장")) }, onClick = editActions.saveDraft)
            } else if (!custom) {
                if (editActions != null) {
                    DropdownMenuItem(
                        text = { Text(tr("뒤로")) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ArrowBack, null) },
                        onClick = { showTimes = false }
                    )
                }
                Text(if (editActions == null) pickerTitle else tr("예약 시간 변경"),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelLarge)
                for (preset in presets) {
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(preset.label)
                                Text(formatSendAt(preset.at, zone, locale, now),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        },
                        leadingIcon = { Icon(Icons.Outlined.Schedule, null) },
                        onClick = { choose(preset.at) }
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(tr("날짜 및 시간 선택")) },
                    leadingIcon = { Icon(Icons.Outlined.CalendarMonth, null) },
                    onClick = { custom = true }
                )
            } else {
                DropdownMenuItem(
                    text = { Text(tr("뒤로")) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ArrowBack, null) },
                    onClick = { custom = false }
                )
                fields()
                Button(
                    onClick = { submit() },
                    enabled = problem == null && chosen != null,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                ) { Text(title ?: tr("예약 전송")) }
            }
        }
    } else if (useSheet || editActions != null) {
        M3SchedulePickerSheet(
            title = if (editActions == null) pickerTitle else tr("예약 메일 수정"),
            onDismiss = close,
            modifier = Modifier.onPreviewKeyEvent(::guardKeys)
        ) {
            if (!custom) {
                if (editActions != null) {
                    M3ScheduleSheetRow(label = tr("지금 보내기"), onClick = editActions.sendNow)
                    Text(tr("예약 시간 변경"), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.labelLarge)
                }
                for (preset in presets) {
                    M3ScheduleSheetRow(
                        label = preset.label,
                        icon = Icons.Outlined.Schedule,
                        detail = formatSendAt(preset.at, zone, locale, now),
                        onClick = { choose(preset.at) }
                    )
                }
                M3ScheduleSheetRow(
                    label = tr("날짜 및 시간 선택"),
                    icon = Icons.Outlined.CalendarMonth,
                    onClick = { custom = true }
                )
                if (editActions != null) {
                    M3ScheduleSheetRow(label = tr("임시 저장"), onClick = editActions.saveDraft)
                }
            } else {
                M3ScheduleSheetRow(
                    label = tr("뒤로"),
                    icon = Icons.AutoMirrored.Outlined.ArrowBack,
                    onClick = { custom = false }
                )
                fields()
                Button(
                    onClick = { submit() },
                    enabled = problem == null && chosen != null,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp)
                ) { Text(title ?: tr("예약 전송")) }
            }
            M3ScheduleSheetRow(label = tr("취소"), onClick = close)
        }
    } else if (!custom) {
        AlertDialog(
            modifier = Modifier.onPreviewKeyEvent(::guardKeys),
            onDismissRequest = close,
            title = { Text(pickerTitle) },
            text = {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    for (preset in presets) {
                        ListItem(
                            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { choose(preset.at) },
                            headlineContent = {
                                Text(preset.label, style = MaterialTheme.typography.bodyLarge)
                            },
                            supportingContent = {
                                Text(formatSendAt(preset.at, zone, locale, now), style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                        )
                    }
                    ListItem(
                        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { custom = true },
                        headlineContent = { Text(tr("날짜 및 시간 선택")) },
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
            modifier = Modifier.onPreviewKeyEvent(::guardKeys),
            onDismissRequest = { custom = false },
            title = { Text(tr("날짜 및 시간 선택")) },
            text = {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                ) { fields() }
            },
            confirmButton = {
                TextButton({ submit() }, enabled = problem == null) { Text(title ?: tr("예약 전송")) }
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
                    pickerState.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    dateDialog = false
                }, enabled = pickerState.selectedDateMillis != null) { Text(tr("적용")) }
            },
            dismissButton = { TextButton({ dateDialog = false }) { Text(tr("취소")) } }
        ) {
            DatePicker(pickerState, modifier = Modifier.verticalScroll(rememberScrollState()))
        }
    }
}

@Composable
fun ScheduledScreen(mail: Mailbox, back: () -> Unit) {
    val zone = remember { ZoneId.systemDefault() }
    val locale = AppLanguage.locale
    val clock = mail.prefs.str("timeFormat")
    val api = mail.api
    val scope = mail.scope
    var rows by remember { mutableStateOf(emptyList<JSONObject>()) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    var now by remember { mutableStateOf(Instant.now()) }
    var moreSent by remember { mutableStateOf(false) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var highlight by remember { mutableStateOf<String?>(null) }
    var timingRow by remember { mutableStateOf<JSONObject?>(null) }
    var ask by remember { mutableStateOf<ScheduledAsk?>(null) }
    var preview by remember { mutableStateOf<JSONObject?>(null) }
    var snack by remember { mutableStateOf<ScheduledSnack?>(null) }
    var menuId by remember { mutableStateOf<String?>(null) }
    val sentNowUntil = remember { mutableStateMapOf<String, Long>() }
    val tracker = remember { ScheduledNoticeTracker() }
    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    var lookupAttempted by remember { mutableStateOf<String?>(null) }

    val groups = remember(rows, now) { groupScheduled(rows, now.toEpochMilli()) }
    val sections = remember(groups, now) {
        listOf(
            "attention" to groups.attention,
            "upcoming" to groups.upcoming,
            "sent" to groups.sent,
            "deleted" to groups.deleted
        )
    }
    val ordered = groups.ordered
    val activeRow = ordered.firstOrNull { it.str("id") == selectedId } ?: ordered.firstOrNull()

    fun showSnack(value: ScheduledSnack) {
        snack = value
    }

    fun info(text: String, alert: Boolean = false) {
        showSnack(ScheduledSnack(id = nextSnackId(), text = text, alert = alert, until = System.currentTimeMillis() + (if (alert) 8000 else 5000)))
    }

    fun supersede(id: String) {
        if (snack?.undoFor == id) snack = null
    }

    fun scrollTo(id: String) {
        val index = scheduledFlatIndex(groupScheduled(rows, now.toEpochMilli()), id, moreSent)
        if (index >= 0) scope.launch { runCatching { listState.animateScrollToItem(index) } }
    }

    fun toggleMenu(row: JSONObject, open: Boolean) {
        menuId = if (open) row.str("id") else null
    }

    fun localAsk(row: JSONObject, action: ScheduledAction, title: String, body: String, go: String, danger: Boolean = false, takeover: Boolean = false) {
        ask = ScheduledAsk(row = row, action = action, takeover = takeover, title = title, body = body, goLabel = go, danger = danger)
    }

    suspend fun restoreFromUndo(row: JSONObject, subject: String) {
        try {
            val result = api.request("POST", "${row.schedulePath}/restore", JSONObject()) as JSONObject
            val title = scheduledCancelResultMessage(result.str("status"), result.str("sendAt"), result.str("pauseReason"), Instant.now(), zone)
            info(listOf(title, subject).filter { it.isNotBlank() }.joinToString(" · "))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failure = scheduledApiFailure(e)
            val text = if (failure != null && (failure.status == 404 || (failure.status == 409 && failure.state == "cancelled")))
                tr("더 이상 복원할 수 없습니다.")
            else scheduledActionErrorText(e, Instant.now(), zone, locale, clock)
            info(tr("복원할 수 없었습니다") + " · " + text, alert = true)
        } finally {
            now = Instant.now()
            generation++
        }
    }


    fun runAction(row: JSONObject, action: ScheduledAction, time: Instant? = null, confirmed: Boolean = false, takeover: Boolean = false) {
        if (busyId != null) return
        val id = row.str("id")
        if (action == ScheduledAction.SEND_NOW && (row.optBoolean("sendingNow") || (sentNowUntil[id] ?: 0L) > System.currentTimeMillis())) return
        val subject = scheduledSummarySubject(row)
        val startedAt = System.currentTimeMillis()
        busyId = id
        scope.launch {
            try {
                if (action == ScheduledAction.VIEW_SENT) {
                    val opened = openScheduledSentCopy(mail, row)
                    if (!opened) info(tr("보낸 편지함에서 메시지를 찾을 수 없습니다."), alert = true)
                    return@launch
                }
                if (action == ScheduledAction.EDIT) {
                    val seed = holdSchedule(api, id, takeover || scheduledEditTakesOver(row))
                    if (mail.page == Page.SCHEDULED && mail.composing == null) mail.composing = seed
                    else {
                        seed.message?.let { releaseSchedule(api, it) }
                        info(tr("이미 작성 중인 메일이 있습니다. 먼저 닫아 주세요."))
                    }
                    return@launch
                }
                val result: JSONObject? = when (action) {
                    ScheduledAction.RESCHEDULE -> api.request("PATCH", row.schedulePath,
                        scheduledReschedulePayload(checkNotNull(time), confirmed, Instant.now(), zone)) as JSONObject
                    ScheduledAction.SEND_NOW -> api.request("POST", "${row.schedulePath}/send-now", scheduledSendNowPayload(confirmed)) as JSONObject
                    ScheduledAction.RESUME -> api.request("POST", "${row.schedulePath}/resume", scheduledResumePayload(confirmed)) as JSONObject
                    ScheduledAction.SEND_ANYWAY -> api.request("POST", "${row.schedulePath}/send-anyway", json("confirm" to true)) as JSONObject
                    ScheduledAction.MARK_SENT -> api.request("POST", "${row.schedulePath}/mark-sent", JSONObject()) as JSONObject
                    ScheduledAction.CANCEL -> api.request("POST", "${row.schedulePath}/cancel", JSONObject()) as JSONObject
                    ScheduledAction.RESTORE -> api.request("POST", "${row.schedulePath}/restore", JSONObject()) as JSONObject
                    ScheduledAction.DELETE, ScheduledAction.REMOVE -> { api.request("DELETE", row.schedulePath); null }
                    else -> null
                }
                supersede(id)
                when (action) {
                    ScheduledAction.RESCHEDULE -> {
                        val at = result?.str("sendAt").orEmpty().ifBlank { time?.toString().orEmpty() }
                        showSnack(ScheduledSnack(id = nextSnackId(),
                            text = listOf(tr("{1}에 예약됨", formatSendAt(at, zone, locale, Instant.now(), clock)), subject).joinToString(" · "),
                            until = System.currentTimeMillis() + 5000))
                    }
                    ScheduledAction.SEND_NOW -> {
                        localSentNowSet(sentNowUntil, id, startedAt)
                        val token = result?.str("undoToken").orEmpty()
                        val until = startedAt + SCHEDULE_SEND_NOW_DELAY_MS
                        if (token.isNotBlank() && result?.str("undoUntil").orEmpty().isNotBlank() && until > System.currentTimeMillis()) {
                            snack = ScheduledSnack(
                                id = nextSnackId(), text = "\"${subject.ifBlank { tr("(제목 없음)") }}\" ${tr("보내는 중…")}",
                                actionLabel = tr("실행 취소"), undoFor = id, until = until,
                                action = {
                                    scope.launch {
                                        val undo = undoScheduledSendNow(api, id, token, subject, Instant.now(), zone)
                                        applyScheduledSendNowUndo(sentNowUntil, id, undo.ok)
                                        showSnack(ScheduledSnack(id = nextSnackId(),
                                            text = listOf(undo.title, undo.body).filter { it.isNotBlank() }.joinToString(" · "), alert = !undo.ok,
                                            until = System.currentTimeMillis() + (if (undo.ok) 5000 else 8000)))
                                        generation++
                                    }
                                }
                            )
                        } else info(listOf(tr("지금 보내는 중입니다."), subject).filter { it.isNotBlank() }.joinToString(" · "))
                    }
                    ScheduledAction.RESUME -> info(listOf(tr("다시 시작했습니다. 지금 보내는 중입니다."), subject).filter { it.isNotBlank() }.joinToString(" · "))
                    ScheduledAction.SEND_ANYWAY -> info(listOf(tr("지금 보내는 중입니다."), subject).filter { it.isNotBlank() }.joinToString(" · "))
                    ScheduledAction.MARK_SENT -> info(listOf(tr("보냄으로 표시함"), subject).filter { it.isNotBlank() }.joinToString(" · "))
                    ScheduledAction.CANCEL -> {
                        val until = System.currentTimeMillis() + SCHEDULE_CREATE_UNDO_MS
                        snack = ScheduledSnack(
                            id = nextSnackId(), text = listOf(tr("예약 메시지를 삭제했습니다"), subject).filter { it.isNotBlank() }.joinToString(" · "),
                            actionLabel = tr("실행 취소"), undoFor = id, until = until,
                            action = {
                                scope.launch { restoreFromUndo(row, subject) }
                            }
                        )
                    }
                    ScheduledAction.RESTORE -> {
                        val title = result?.let {
                            scheduledCancelResultMessage(it.str("status"), it.str("sendAt"), it.str("pauseReason"), Instant.now(), zone)
                        } ?: tr("복원했습니다")
                        info(listOf(title, subject).filter { it.isNotBlank() }.joinToString(" · "))
                    }
                    ScheduledAction.DELETE -> info(listOf(tr("영구 삭제했습니다"), subject).filter { it.isNotBlank() }.joinToString(" · "))
                    ScheduledAction.REMOVE -> info(listOf(tr("목록에서 제거했습니다"), subject).filter { it.isNotBlank() }.joinToString(" · "))
                    else -> Unit
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val failure = scheduledApiFailure(e)
                val kind = if (!confirmed) scheduleConfirmKind(e) else null
                when {
                    action == ScheduledAction.EDIT && failure?.code == "held_elsewhere" && !takeover -> {
                        localAsk(row, action, tr("이 메시지는 다른 창에서 열려 있습니다."),
                            tr("대신 여기서 편집하면 다른 창에서는 더 이상 저장할 수 없습니다."), tr("여기서 수정"), takeover = true)
                    }
                    kind != null -> {
                        ask = ScheduledAsk(
                            row = row, action = action, time = time, takeover = takeover, confirmKind = kind,
                            title = scheduleConfirmTitle(kind),
                            body = scheduleConfirmBody(kind),
                            goLabel = scheduleConfirmGo(kind, sendNow = action == ScheduledAction.SEND_NOW || action == ScheduledAction.RESUME),
                            danger = kind == ScheduleConfirmKind.UNCERTAIN && action == ScheduledAction.SEND_NOW
                        )
                    }
                    else -> {
                        val failureInfo = failure
                        val text = when {
                            action == ScheduledAction.RESTORE && failureInfo != null &&
                                (failureInfo.status == 404 || (failureInfo.status == 409 && failureInfo.state == "cancelled")) ->
                                tr("더 이상 복원할 수 없습니다.")
                            action == ScheduledAction.RESTORE -> tr("복원할 수 없었습니다") + " · " +
                                scheduledActionErrorText(e, Instant.now(), zone, locale, clock)
                            else -> scheduledActionErrorText(e, Instant.now(), zone, locale, clock)
                        }
                        info(listOf(subject, text).filter { it.isNotBlank() }.joinToString(" · "), alert = true)
                    }
                }
            } finally {
                busyId = null
                now = Instant.now()
                generation++
            }
        }
    }


    fun handleAction(row: JSONObject, action: ScheduledAction) {
        when (action) {
            ScheduledAction.VIEW_SENT -> {
                mail.scope.launch {
                    if (!openScheduledSentCopy(mail, row)) info(tr("보낸 편지함에서 메시지를 찾을 수 없습니다."), alert = true)
                }
            }
            ScheduledAction.EDIT -> if (scheduledEditTakesOver(row)) {
                localAsk(row, action, tr("여기서 수정"), tr("기존 편집 화면에서는 더 이상 저장할 수 없습니다."), tr("여기서 수정"), takeover = true)
            } else runAction(row, action)
            ScheduledAction.RESCHEDULE -> timingRow = row
            ScheduledAction.CANCEL -> ask = ScheduledAsk(row, action, title = tr("예약 메시지를 삭제할까요?"),
                body = tr("예약을 취소합니다. 삭제한 메일은 10분 동안 복원할 수 있습니다."), goLabel = tr("삭제"), danger = true)
            ScheduledAction.DELETE -> ask = ScheduledAsk(row, action, title = tr("영구 삭제할까요?"),
                body = tr("보내지 않으며 복원할 수 없습니다."), goLabel = tr("영구 삭제"), danger = true)
            ScheduledAction.REMOVE -> ask = ScheduledAsk(row, action, title = tr("목록에서 제거할까요?"),
                body = tr("목록에서 이 기록을 영구 삭제합니다."), goLabel = tr("목록에서 제거"), danger = true)
            ScheduledAction.RESTORE -> ask = ScheduledAsk(row, action, title = tr("복원할까요?"),
                body = tr("기존 전송 시간에 맞춰 메일이 발송될 수 있습니다."), goLabel = tr("복원"))
            ScheduledAction.MARK_SENT -> ask = ScheduledAsk(row, action, title = tr("보냄으로 표시할까요?"),
                body = tr("보낸 편지함에서 찾았을 때 사용하세요. MailFlow는 내용을 삭제하고 절대 보내지 않습니다."), goLabel = tr("보냄으로 표시"))
            ScheduledAction.SEND_ANYWAY -> ask = ScheduledAsk(row, action, title = tr("다시 보낼까요?"),
                body = tr("이미 전달되었을 수 있습니다. 보내는 도중 MailFlow가 멈췄습니다. 먼저 보낸 편지함을 확인하세요. 이미 보내졌다면 받는 사람이 두 번 받게 됩니다."),
                goLabel = tr("그래도 보내기"), danger = true)
            ScheduledAction.SEND_NOW, ScheduledAction.RESUME -> runAction(row, action)
        }
    }

    fun openPreview(row: JSONObject) {
        if (busyId != null) return
        busyId = row.str("id")
        scope.launch {
            try {
                preview = api.request("GET", row.schedulePath) as JSONObject
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                info(listOf(scheduledSummarySubject(row), scheduledActionErrorText(e, Instant.now(), zone, locale, clock))
                    .filter { it.isNotBlank() }.joinToString(" · "), alert = true)
            } finally {
                busyId = null
            }
        }
    }

    LaunchedEffect(generation, mail.scheduleRevision) {
        loading = true
        try {
            val response = api.request("GET", "/mail/scheduled") as JSONObject
            val fetched = response.optJSONArray("messages")?.objects().orEmpty()
            val next = if (api.demo) scheduledCopyRaw(fetched) else mergeScheduledRows(rows, fetched)
            val notices = tracker.update(next)
            rows = next
            moreSent = response.optBoolean("moreSent")
            loaded = true
            error = ""
            val change = notices.lastOrNull { it.kind == ScheduledNoticeKind.ATTENTION } ?: notices.lastOrNull()
            if (change != null) {
                val toast = scheduledNoticeToast(change)
                snack = ScheduledSnack(
                    id = nextSnackId(),
                    text = listOf(toast.title, toast.body).filter { it.isNotBlank() }.joinToString(" · "),
                    alert = toast.alert, actionLabel = toast.actionLabel,
                    until = if (toast.alert) null else System.currentTimeMillis() + 5000,
                    action = {
                        if (toast.openSentCopy) mail.scope.launch {
                            val target = rows.firstOrNull { it.str("id") == change.row.str("id") }
                            if (target != null) launchScheduledSentCopy(mail, target) {
                                info(tr("보낸 편지함에서 메시지를 찾을 수 없습니다."), alert = true)
                            }
                        } else {
                            selectedId = change.row.str("id")
                            highlight = change.row.str("id")
                            scrollTo(change.row.str("id"))
                        }
                    }
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!loaded) error = scheduledActionErrorText(e, Instant.now(), zone, locale, clock)
            else info(tr("예약된 메시지를 불러올 수 없습니다.") + " · " + scheduledActionErrorText(e, Instant.now(), zone, locale, clock), alert = true)
        } finally {
            loading = false
        }
    }

    LaunchedEffect(rows, now) {
        val end = nextRestoreEnd(rows, now.toEpochMilli())
        val waitMs = when {
            end == null -> 30_000L
            else -> (end - System.currentTimeMillis() + 50L).coerceIn(50L, 30_000L)
        }
        delay(waitMs)
        now = Instant.now()
    }

    LaunchedEffect(snack?.id) {
        val current = snack ?: return@LaunchedEffect
        if (current.alert && current.until == null) return@LaunchedEffect
        val until = current.until
        val wait = if (until != null) until - System.currentTimeMillis() else 5000L
        if (wait > 0) delay(wait)
        if (snack?.id == current.id) snack = null
    }

    LaunchedEffect(highlight) {
        val id = highlight ?: return@LaunchedEffect
        delay(SCHEDULED_HIGHLIGHT_MS)
        if (highlight == id) highlight = null
    }

    LaunchedEffect(ordered.map { it.str("id") }) {
        if (ordered.isEmpty()) selectedId = null
        else if (ordered.none { it.str("id") == selectedId }) selectedId = ordered.first().str("id")
    }

    // A menu or reschedule picker left open for a row that leaves the list would act on a stale
    // row; close it with the row, as the web Scheduled view does.
    LaunchedEffect(ordered.map { it.str("id") }, menuId, timingRow?.str("id")) {
        val present = ordered.map { it.str("id") }.toSet()
        if (menuId != null && menuId !in present) menuId = null
        val timing = timingRow
        if (timing != null && timing.str("id") !in present) timingRow = null
    }

    LaunchedEffect(ask?.row?.str("id"), timingRow?.str("id"), preview?.str("id"), menuId) {
        if (ask == null && timingRow == null && preview == null && menuId == null) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    val pendingHighlight = ScheduledNavigation.pendingHighlight
    LaunchedEffect(pendingHighlight, loaded, loading, rows) {
        val id = pendingHighlight
        if (id == null) {
            lookupAttempted = null
            return@LaunchedEffect
        }
        if (!loaded || loading) return@LaunchedEffect
        if (rows.any { it.str("id") == id }) {
            lookupAttempted = null
            ScheduledNavigation.consume(id)
            highlight = id
            selectedId = id
            val index = scheduledFlatIndex(groupScheduled(rows, now.toEpochMilli()), id, moreSent)
            if (index >= 0) runCatching { listState.animateScrollToItem(index) }
        } else if (lookupAttempted != id) {
            lookupAttempted = id
            generation++
        } else {
            lookupAttempted = null
            ScheduledNavigation.consume(id)
            info(tr("해당 예약 메시지를 찾을 수 없습니다."))
        }
    }

    fun handleKey(event: androidx.compose.ui.input.key.KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        if (ask != null || timingRow != null || preview != null) return false
        val native = event.nativeKeyEvent
        if (event.key == Key.Z && scheduledUndoShortcut("z", native.isCtrlPressed, native.isMetaPressed,
                native.isAltPressed, native.isShiftPressed, native.repeatCount > 0)) {
            val local = snack
            val localAction = local?.action
            if (localAction != null && local?.actionLabel == tr("실행 취소")) {
                snack = null
                localAction()
                return true
            }
            val global = mail.snackbar.currentSnackbarData
            if (global != null && global.visuals.actionLabel == tr("실행 취소")) {
                global.performAction()
                return true
            }
            return false
        }
        val keyName = when (event.key) {
            Key.DirectionDown -> "ArrowDown"
            Key.DirectionUp -> "ArrowUp"
            Key.MoveHome -> "Home"
            Key.MoveEnd -> "End"
            Key.Delete -> "Delete"
            Key.J -> "j"
            Key.K -> "k"
            Key.R -> "r"
            Key.S -> "s"
            Key.Enter, Key.NumPadEnter -> "Enter"
            Key.Spacebar -> "Spacebar"
            Key.Menu -> "ContextMenu"
            Key.F10 -> "F10"
            else -> null
        } ?: return false
        val current = activeRow ?: return false
        val command = scheduledRowCommand(keyName, native.isCtrlPressed, native.isMetaPressed, native.isAltPressed,
            native.isShiftPressed, native.repeatCount > 0, current) ?: return false
        when (command) {
            ScheduledRowCommand.NEXT, ScheduledRowCommand.PREVIOUS -> {
                val at = ordered.indexOfFirst { it.str("id") == current.str("id") }
                val next = at + if (command == ScheduledRowCommand.NEXT) 1 else -1
                ordered.getOrNull(next.coerceIn(0, ordered.lastIndex))?.let {
                    selectedId = it.str("id")
                    scrollTo(it.str("id"))
                }
            }
            ScheduledRowCommand.FIRST -> ordered.firstOrNull()?.let { selectedId = it.str("id"); scrollTo(it.str("id")) }
            ScheduledRowCommand.LAST -> ordered.lastOrNull()?.let { selectedId = it.str("id"); scrollTo(it.str("id")) }
            ScheduledRowCommand.RESCHEDULE -> timingRow = current
            ScheduledRowCommand.SEND_NOW -> runAction(current, ScheduledAction.SEND_NOW)
            ScheduledRowCommand.CANCEL -> handleAction(current, ScheduledAction.CANCEL)
            ScheduledRowCommand.ACTIVATE -> scheduledPrimaryAction(current)?.let { handleAction(current, it) }
            ScheduledRowCommand.MENU -> if (scheduledRowActions(current).isNotEmpty()) menuId = current.str("id")
        }
        return true
    }

    Scaffold(
        topBar = {
            DirectoryBar(tr("예약 메일함"), back) {
                if (loaded) Text(tr("{1}개", ordered.size), Modifier.padding(end = 4.dp),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                BarIcon(Icons.Outlined.Refresh, tr("새로고침"), busyId == null && !loading) {
                    error = ""
                    now = Instant.now()
                    generation++
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.fillMaxSize()) {
                if (loading || busyId != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(error, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        TextButton({ error = ""; generation++ }) { Text(tr("다시 시도")) }
                    }
                }
                Box(Modifier.fillMaxSize()
                    .onPreviewKeyEvent(::handleKey)
                    .focusRequester(focusRequester)
                    .focusable()) {
                    when {
                        !loaded && loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        !loaded && error.isNotEmpty() -> StatusPanel(Icons.Outlined.Schedule, tr("예약된 메시지를 불러올 수 없습니다"),
                            error, tr("다시 시도")) { error = ""; generation++ }
                        loaded && ordered.isEmpty() -> StatusPanel(Icons.Outlined.Schedule, tr("예약한 메일이 없습니다"),
                            tr("메일 작성 화면에서 시계를 눌러 전송 시간을 선택하세요."))
                        else -> LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 88.dp)) {
                            for ((key, list) in sections) {
                                if (list.isEmpty()) continue
                                item(key = "section_$key") {
                                    ScheduledSectionHeader(
                                        when (key) {
                                            "attention" -> tr("확인 필요")
                                            "upcoming" -> tr("예약됨")
                                            "sent" -> tr("보냄")
                                            else -> tr("삭제됨")
                                        },
                                        if (key == "deleted") null else list.size,
                                        alert = key == "attention"
                                    )
                                }
                                items(list, key = { "row_${it.str("id")}" }) { row ->
                                    val id = row.str("id")
                                    val actions = scheduledRowActions(row).filterNot {
                                        it == ScheduledAction.SEND_NOW && (row.optBoolean("sendingNow") || (sentNowUntil[id] ?: 0L) > System.currentTimeMillis())
                                    }
                                    val summary = row.optJSONObject("summary")
                                    val reason = scheduledReason(row, now, zone, locale, clock)
                                    ScheduledRowCard(
                                        row = row,
                                        accountLabel = scheduledAccountLabel(row, mail.accounts),
                                        account = mail.accounts.firstOrNull { it.id == row.str("accountId") },
                                        timeZone = zone,
                                        clock = clock,
                                        now = now,
                                        highlighted = highlight == id,
                                        selected = id == activeRow?.str("id"),
                                        busy = busyId == id,
                                        actions = actions,
                                        menuOpen = menuId == id,
                                        onMenuChange = { open -> toggleMenu(row, open) },
                                        onPrimary = scheduledPrimaryAction(row)?.let { primary -> { handleAction(row, primary) } },
                                        onAction = { action -> handleAction(row, action) },
                                        onPreview = if (!api.demo && row.str("status") != "sent") ({ openPreview(row) }) else null
                                    )
                                    HorizontalDivider()
                                }
                            }
                            if (moreSent) item(key = "more_sent") {
                                Text(tr("이전에 보낸 메시지는 표시되지 않습니다."), Modifier.padding(16.dp),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            snack?.let { current ->
                val actionLabel = current.actionLabel?.takeIf { it.isNotBlank() }
                val actionButton: (@Composable () -> Unit)? = if (actionLabel == null) null else {
                    {
                        TextButton({
                            val action = current.action
                            snack = null
                            action?.invoke()
                        }) {
                            Text(actionLabel, color = if (current.alert) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.inversePrimary)
                        }
                    }
                }
                Snackbar(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
                    containerColor = if (current.alert) MaterialTheme.colorScheme.errorContainer else SnackbarDefaults.color,
                    contentColor = if (current.alert) MaterialTheme.colorScheme.onErrorContainer else SnackbarDefaults.contentColor,
                    action = actionButton,
                    dismissAction = if (!current.alert) null else {
                        { IconButton({ snack = null }) { Icon(Icons.Outlined.Close, tr("닫기")) } }
                    }
                ) { Text(current.text) }
            }
        }
    }

    timingRow?.let { row ->
        SchedulePicker({ timingRow = null }, title = tr("다시 예약")) { chosen ->
            timingRow = null
            val needsConfirm = needsSendConfirmation(row)
            ask = ScheduledAsk(
                row = row, action = ScheduledAction.RESCHEDULE, time = chosen,
                title = tr("다시 예약"),
                body = listOf(scheduledActionExplanation(ScheduledAction.RESCHEDULE, row),
                    if (needsConfirm) scheduleWarning(row) else null).filterNotNull().joinToString("\n"),
                goLabel = tr("다시 예약")
            )
        }
    }

    ask?.let { a ->
        val confirm = {
            val current = a
            ask = null
            when {
                current.confirmKind != null -> runAction(current.row, current.action, current.time, confirmed = true, takeover = current.takeover)
                current.action == ScheduledAction.EDIT && current.takeover -> runAction(current.row, ScheduledAction.EDIT, takeover = true)
                current.action == ScheduledAction.RESCHEDULE -> {
                    val t = current.time
                    if (t != null) runAction(current.row, ScheduledAction.RESCHEDULE, t,
                        confirmed = needsSendConfirmation(current.row))
                }
                current.action == ScheduledAction.SEND_ANYWAY -> runAction(current.row, current.action, confirmed = true)
                else -> runAction(current.row, current.action, current.time)
            }
        }
        val details: @Composable () -> Unit = {
            if (a.action != ScheduledAction.EDIT)
                Text(scheduledSummarySubject(a.row), style = MaterialTheme.typography.titleSmall)
            if (a.body.isNotBlank()) Text(a.body)
            a.time?.let {
                Text(formatSendAt(it, zone, locale, Instant.now(), clock), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
            }
        }
        if (useScheduleSheet()) {
            M3SchedulePickerSheet(a.title, onDismiss = { ask = null }) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    details()
                    Button(onClick = { confirm() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        colors = if (a.danger) ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ) else ButtonDefaults.buttonColors()
                    ) { Text(a.goLabel) }
                }
                M3ScheduleSheetRow(tr("취소"), onClick = { ask = null })
            }
        } else AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(a.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    details()
                }
            },
            confirmButton = {
                TextButton({ confirm() }, colors = ButtonDefaults.textButtonColors(
                    contentColor = if (a.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )) { Text(a.goLabel) }
            },
            dismissButton = { TextButton({ ask = null }) { Text(tr("취소")) } }
        )
    }

    preview?.let { row ->
        ScheduledPreviewDialog(mail, row, zone, clock, now) { preview = null }
    }
}

private fun localSentNowSet(map: MutableMap<String, Long>, id: String, startedAt: Long) {
    map[id] = startedAt + SCHEDULE_SEND_NOW_DELAY_MS
}

private fun scheduledCopyRaw(rows: List<JSONObject>): List<JSONObject> = rows.map { JSONObject(it.toString()) }

@Composable
private fun ScheduledSectionHeader(title: String, count: Int?, alert: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
            color = if (alert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        if (count != null) Text("$count", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val ScheduledAction.destructive: Boolean
    get() = this == ScheduledAction.DELETE || this == ScheduledAction.CANCEL || this == ScheduledAction.REMOVE

@Composable
private fun ScheduledRowCard(
    row: JSONObject, accountLabel: String, account: JSONObject?, timeZone: ZoneId, clock: String, now: Instant,
    highlighted: Boolean, selected: Boolean, busy: Boolean, actions: List<ScheduledAction>,
    menuOpen: Boolean, onMenuChange: (Boolean) -> Unit,
    onPrimary: (() -> Unit)?, onAction: (ScheduledAction) -> Unit, onPreview: (() -> Unit)?
) {
    val locale = AppLanguage.locale
    val status = row.str("status")
    val summary = row.optJSONObject("summary")
    val subject = scheduledSummarySubject(row)
    val snippet = scheduledSummarySnippet(row)
    val recipients = recipientsOf(summary)
    val toText = if (recipients.names.isEmpty()) null else if (recipients.more > 0)
        tr("받는 사람: {1} 외 {2}명", recipients.names.joinToString(", "), recipients.more)
    else tr("받는 사람: {1}", recipients.names.joinToString(", "))
    val whenText = formatScheduledTime(
        if (status == "sent") row.str("sentAt").ifBlank { row.str("sendAt") } else row.str("sendAt"),
        timeZone, locale, now, clock
    )
    val chip = scheduledChipText(row)
    val tone = scheduledChipTone(row)
    val reason = scheduledReason(row, now, timeZone, locale, clock)
    val detail = scheduledFailureDetailText(row)
    val notes = scheduledSentNotes(row, now, timeZone, locale, clock)
    val attachments = scheduledAttachmentCount(row)
    val zoneText = if (status != "sent") storedZoneTime(row.str("sendAt"), row.str("timeZone"), locale, timeZone) else null
    val meta = listOfNotNull(accountLabel.takeIf { it.isNotBlank() },
        zoneText?.let { tr("{1} ({2})", it.time, it.zone) }).joinToString(" · ")
    val label = scheduledRowLabel(row, whenText, summary, reason, locale)
    val background = when {
        highlighted -> MaterialTheme.colorScheme.secondaryContainer
        selected -> MaterialTheme.colorScheme.surfaceVariant
        else -> Color.Transparent
    }
    val toneColor = when (tone) {
        ScheduledTone.ALERT -> MaterialTheme.colorScheme.error
        ScheduledTone.DONE -> MaterialTheme.colorScheme.primary
        ScheduledTone.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val sheet = useScheduleSheet()
    fun choose(action: ScheduledAction) {
        onMenuChange(false)
        if (!busy) onAction(action)
    }
    Column(
        Modifier.fillMaxWidth().background(background)
            .combinedClickable(
                enabled = !busy && (onPrimary != null || actions.isNotEmpty()),
                onLongClickLabel = tr("추가 작업"),
                onLongClick = if (actions.isEmpty()) null else ({ onMenuChange(true) }),
                onClick = { if (onPrimary != null) onPrimary() else onMenuChange(true) }
            )
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(Modifier.semantics { contentDescription = label }, verticalAlignment = Alignment.CenterVertically) {
                    Text(toText ?: subject, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (toText != null) Text(subject, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (snippet.isNotBlank()) Text(snippet, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (chip != null || reason != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (chip != null) Surface(shape = MaterialTheme.shapes.extraSmall, color = toneColor.copy(alpha = 0.12f)) {
                            Text(chip, Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall,
                                color = toneColor, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                if (reason != null) Text(reason, style = MaterialTheme.typography.bodySmall,
                    color = if (status in SCHEDULED_ATTENTION_STATUSES) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (note in notes) Text(note.text, style = MaterialTheme.typography.bodySmall,
                    color = if (note.tone == ScheduledTone.ALERT) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (meta.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (account != null) ShellMatchAccountMark(account)
                    Text(meta, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(verticalAlignment = Alignment.Top) {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(whenText, style = MaterialTheme.typography.labelMedium,
                        color = if (tone == ScheduledTone.ALERT) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (attachments > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.AttachFile, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("$attachments", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (busy) CircularProgressIndicator(Modifier.padding(start = 4.dp).size(18.dp), strokeWidth = 2.dp)
                if (onPreview != null) {
                    IconButton(onPreview, enabled = !busy) {
                        Icon(Icons.Outlined.Visibility, tr("내용 보기"))
                    }
                }
                if (actions.isNotEmpty()) Box {
                    IconButton({ onMenuChange(true) }, enabled = !busy) {
                        Icon(Icons.Outlined.MoreVert, tr("추가 작업"))
                    }
                    if (sheet && menuOpen && !busy) {
                        M3SchedulePickerSheet(subject, onDismiss = { onMenuChange(false) }) {
                            for (action in actions) {
                                M3ScheduleSheetRow(scheduledActionLabel(action, row), danger = action.destructive) {
                                    choose(action)
                                }
                            }
                            M3ScheduleSheetRow(tr("취소"), onClick = { onMenuChange(false) })
                        }
                    } else if (!sheet) DropdownMenu(menuOpen && !busy, { onMenuChange(false) }) {
                        for (action in actions) {
                            DropdownMenuItem(text = {
                                Text(scheduledActionLabel(action, row),
                                    color = if (action.destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                            }, onClick = { choose(action) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScheduledPreviewDialog(
    mail: Mailbox, row: JSONObject, zone: ZoneId, clock: String, now: Instant, close: () -> Unit
) {
    val locale = AppLanguage.locale
    val spec = row.optJSONObject("spec")
    val previewFiles = remember(row) {
        row.optJSONArray("attachments")?.objects().orEmpty().mapNotNull { file ->
            val index = file.optInt("index", -1)
            if (index !in 0..999) null else AttachmentFile(readerFilename(file.str("filename")),
                "${row.schedulePath}/attachments/$index", file.str("contentType"), file.optLong("size").coerceAtLeast(0L))
        }
    }
    val (saving, save) = attachmentSaveAction(mail.api, previewFiles)
    val previewText by produceState("", row) {
        value = withContext(Dispatchers.Default) {
            if (spec == null) tr("표시할 내용이 없습니다.")
            else listOf(spec.str("body").let { if (spec.optBoolean("bodyIsHtml")) composeDom(it).wholeText() else it },
                spec.str("quotedBody")).joinToString("\n")
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(spec?.str("subject").orEmpty().ifBlank { tr("(제목 없음)") }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val chip = scheduledChipText(row)
                val reason = scheduledReason(row, now, zone, locale, clock)
                if (chip != null || reason != null) Text(listOfNotNull(chip, reason).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(tr("예약 시간: {1}", formatSendAt(row.str("sendAt"), zone, locale, now, clock)),
                    style = MaterialTheme.typography.labelMedium)
                if (row.str("timeZone").isNotBlank()) Text(tr("시간대: {1}", row.str("timeZone")),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (row.str("restoreUntil").isNotBlank()) Text(
                    tr("{1}까지 복원 가능", formatScheduledTime(row.str("restoreUntil"), zone, locale, now, clock)),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                scheduledFailureDetailText(row)?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                for (note in scheduledSentNotes(row, now, zone, locale, clock)) Text(note.text,
                    color = if (note.tone == ScheduledTone.ALERT) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
                if (spec != null) for ((key, label) in listOf("to" to tr("받는 사람"), "cc" to tr("참조"), "bcc" to tr("숨은참조"))) {
                    val addresses = spec.optJSONArray(key)?.addresses().orEmpty()
                    if (addresses.isNotEmpty()) Text("$label  ${addresses.joinToString()}", style = MaterialTheme.typography.labelMedium)
                }
                Text(previewText)
                if (previewFiles.isNotEmpty()) AttachmentList(mail.api, "", previewFiles, !saving, save)
            }
        },
        confirmButton = { TextButton(close) { Text(tr("닫기")) } }
    )
}
