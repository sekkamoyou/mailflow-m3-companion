@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@Composable
internal fun TodoistSettings(mail: Mailbox, back: () -> Unit) {
    var connected by remember { mutableStateOf<Boolean?>(null) }
    var token by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val task = rememberToolTask()
    fun refresh() {
        if (mail.api.demo) return
        task.run {
            connected = (mail.api.request("GET", "/todoist/status") as JSONObject).getBoolean("connected")
        }
    }
    fun connect() {
        val value = token.trim()
        if (task.busy || value.isEmpty()) return
        task.run {
            mail.api.request("POST", "/todoist/connect", json("token" to value))
            token = ""
            connected = true
        }
    }
    LaunchedEffect(mail) { refresh() }
    Scaffold(topBar = {
        DirectoryBar("Todoist", back) { BarIcon(Icons.Outlined.Refresh, tr("연결 상태 확인"), !task.busy) { refresh() } }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
            .verticalScroll(rememberScrollState()).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                ToolProgress(task)
                if (mail.api.demo) {
                    Text(tr("Todoist 연결"), style = MaterialTheme.typography.titleLarge)
                    ToolInfo(tr("외부 서비스 연동은 서버 로그인 후 사용할 수 있습니다."))
                } else when (connected) {
                    null -> {
                        if (task.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else if (task.error.isNotBlank()) TextButton(::refresh) { Text(tr("다시 시도")) }
                        else Text(tr("연결 상태 확인 중…"), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    true -> {
                        Text(tr("Todoist 연결됨"), style = MaterialTheme.typography.titleLarge)
                        ToolInfo(tr("상태: 연결됨"))
                        ToolInfo(tr("메일을 열고 메일 도구에서 ‘Todoist에 추가’를 선택하세요."))
                        OutlinedButton({ confirm = true }, enabled = !task.busy) { Text(tr("연결 해제")) }
                    }
                    false -> {
                        Text(tr("Todoist 연결"), style = MaterialTheme.typography.titleLarge)
                        ToolInfo(tr("Todoist의 개인 API 토큰을 입력하세요. MailFlow 서버가 Todoist에서 토큰을 확인한 뒤 암호화하여 저장합니다."))
                        ToolInfo(tr("Todoist 설정 → 통합 → 개발자에서 토큰을 찾으세요"))
                        OutlinedTextField(
                            token,
                            { token = it },
                            Modifier.fillMaxWidth(),
                            enabled = !task.busy,
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            label = { Text(tr("개인 API 토큰")) },
                            placeholder = { Text(tr("Todoist API 토큰을 붙여넣으세요")) },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { connect() })
                        )
                        Button({ connect() }, enabled = !task.busy && token.isNotBlank()) {
                            Text(if (task.busy) tr("연결 중...") else tr("연결"))
                        }
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(tr("Todoist 연결을 해제할까요?")) },
        text = { Text(tr("MailFlow 서버의 연결 정보가 삭제됩니다. Todoist에 등록한 작업은 유지됩니다.")) },
        confirmButton = { TextButton({
            confirm = false
            task.run {
                mail.api.request("DELETE", "/todoist/disconnect")
                connected = false
            }
        }) { Text(tr("연결 해제")) } },
        dismissButton = { TextButton({ confirm = false }) { Text(tr("취소")) } })
}

internal fun todoistDateToMillis(date: String): Long? =
    runCatching { LocalDate.parse(date.trim()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()

internal fun todoistMillisToDate(millis: Long?): String =
    millis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() }.orEmpty()

internal fun todoistPayload(
    title: String, note: String, project: String, labels: Set<String>, priority: Int, due: String,
    origin: String?, reference: String
): JSONObject {
    require(title.isNotBlank()) { tr("할 일 제목을 입력하세요.") }
    require(priority in 1..4)
    val link = if (origin != null && reference.isNotBlank())
        tr("[MailFlow에서 보기]({1})", "$origin/?m=${encode(reference)}") else ""
    val description = listOf(note.trim(), link).filter { it.isNotEmpty() }.joinToString("\n\n")
    val payload = json("content" to title.trim())
    if (priority > 1) payload.put("priority", priority)
    if (description.isNotEmpty()) payload.put("description", description)
    if (project.isNotBlank()) payload.put("project_id", project)
    if (labels.isNotEmpty()) payload.put("labels", JSONArray(labels))
    if (due.isNotBlank()) {
        val date = runCatching { LocalDate.parse(due.trim()) }.getOrNull()
        requireNotNull(date) { tr("마감일을 YYYY-MM-DD 형식으로 입력하세요.") }
        payload.put("due_date", date.toString())
    }
    return payload
}

@Composable
internal fun TodoistTask(mail: Mailbox, row: JSONObject, close: () -> Unit) {
    val task = rememberToolTask()
    var title by remember(row.id) { mutableStateOf(row.str("subject")) }
    var note by remember(row.id) { mutableStateOf("") }
    var due by remember(row.id) { mutableStateOf("") }
    var priority by remember(row.id) { mutableStateOf("1") }
    var project by remember(row.id) { mutableStateOf("") }
    var labels by remember(row.id) { mutableStateOf(emptySet<String>()) }
    var projects by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var available by remember { mutableStateOf(emptyList<String>()) }
    var connected by remember { mutableStateOf<Boolean?>(null) }
    var added by remember { mutableStateOf<String?>(null) }
    var addedUrl by remember { mutableStateOf("") }
    var addedTitle by remember { mutableStateOf("") }
    var showDatePicker by remember { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current

    fun load() {
        if (task.busy) return
        if (mail.api.demo) {
            connected = false
            return
        }
        task.run {
            connected = (mail.api.request("GET", "/todoist/status") as JSONObject).getBoolean("connected")
            if (connected != true) return@run
            projects = (mail.api.request("GET", "/todoist/projects") as JSONArray).objects()
                .associate { it.id to it.str("name") }
            available = (mail.api.request("GET", "/todoist/labels") as JSONArray).objects().map { it.str("name") }
        }
    }

    fun create() {
        if (task.busy || title.isBlank()) return
        task.run {
            val origin = (mail.api as? HttpMailApi)?.origin
            val payload = todoistPayload(
                title, note, project, labels, priority.toInt(), due, origin,
                row.str("message_id").ifBlank { row.id }
            )
            val result = mail.api.request("POST", "/todoist/tasks", payload) as JSONObject
            val id = result.str("id")
            added = id
            addedUrl = result.str("url").ifBlank { "https://app.todoist.com/app/task/${encode(id)}" }
            addedTitle = title.trim()
        }
    }

    LaunchedEffect(mail, row.id) { load() }

    if (showDatePicker) {
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = todoistDateToMillis(due))
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton({
                    val picked = todoistMillisToDate(pickerState.selectedDateMillis)
                    if (picked.isNotEmpty()) due = picked
                    showDatePicker = false
                }, enabled = pickerState.selectedDateMillis != null) { Text(tr("적용")) }
            },
            dismissButton = { TextButton({ showDatePicker = false }) { Text(tr("취소")) } }
        ) {
            DatePicker(state = pickerState, modifier = Modifier.verticalScroll(rememberScrollState()))
        }
    }

    ToolSheet(tr("Todoist에 추가"), close) {
        ToolProgress(task)
        if (added != null) {
            Text(tr("Todoist에서 생성된 작업"), style = MaterialTheme.typography.titleMedium)
            if (addedTitle.isNotBlank()) ToolInfo(addedTitle)
            Button({
                if (addedUrl.isNotBlank()) {
                    runCatching { uriHandler.openUri(addedUrl) }
                        .onFailure { task.error = tr("Todoist를 열 수 없습니다.") }
                }
            }, enabled = addedUrl.isNotBlank()) { Text(tr("Todoist에서 열기")) }
            OutlinedButton({ close() }) { Text(tr("닫기")) }
            return@ToolSheet
        }
        if (connected == false) {
            ToolInfo(if (mail.api.demo) tr("외부 서비스 연동은 서버 로그인 후 사용할 수 있습니다.")
            else tr("플러그인 및 연동에서 Todoist를 먼저 연결하세요."))
            if (!mail.api.demo) {
                OutlinedButton({
                    close()
                    mail.page = Page.PLUGINS
                }) { Text(tr("연결 설정으로 이동")) }
            }
            return@ToolSheet
        }
        if (connected == null && task.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (task.error.isNotBlank()) {
            TextButton(::load) { Text(tr("목록 다시 불러오기")) }
        }
        if (connected != true) return@ToolSheet
        ToolInfo(tr("입력한 제목과 설명, 선택한 항목만 Todoist로 전송합니다."))
        OutlinedTextField(
            title,
            { title = it },
            Modifier.fillMaxWidth(),
            label = { Text(tr("작업 제목")) },
            placeholder = { Text(tr("무엇을 해야 합니까?")) },
            singleLine = true,
            enabled = !task.busy,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { create() })
        )
        OutlinedTextField(
            note,
            { note = it },
            Modifier.fillMaxWidth(),
            label = { Text(tr("설명")) },
            placeholder = { Text(tr("선택적 메모...")) },
            minLines = 2,
            enabled = !task.busy
        )
        ToolChoice(tr("프로젝트"), project, linkedMapOf("" to tr("받은편지함")) + projects) { project = it }
        ToolChoice(tr("우선순위"), priority,
            linkedMapOf("4" to tr("긴급"), "3" to tr("높음"), "2" to tr("보통"), "1" to tr("우선순위 없음"))) {
            priority = it
        }
        OutlinedTextField(
            due,
            { due = it.take(10) },
            Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !task.busy,
            label = { Text(tr("마감일 (선택)")) },
            placeholder = { Text("YYYY-MM-DD") },
            trailingIcon = {
                Row {
                    if (due.isNotBlank()) {
                        IconButton({ due = "" }, enabled = !task.busy) {
                            Icon(Icons.Outlined.Clear, tr("지우기"))
                        }
                    }
                    IconButton({ showDatePicker = true }, enabled = !task.busy) {
                        Icon(Icons.Outlined.Schedule, tr("날짜 선택"))
                    }
                }
            }
        )
        if (available.isNotEmpty()) {
            Text(tr("라벨"), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                available.forEach { name ->
                    FilterChip(name in labels, {
                        labels = if (name in labels) labels - name else labels + name
                    }, { Text(name) }, enabled = !task.busy)
                }
            }
        }
        ToolInfo(tr("서버 주소와 메일 식별자가 포함된 링크가 설명에 자동으로 추가됩니다."))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton({ close() }, enabled = !task.busy) { Text(tr("취소")) }
            Button({ create() }, enabled = !task.busy && title.isNotBlank()) {
                Text(if (task.busy) tr("만드는 중...") else tr("작업 만들기"))
            }
        }
    }
}
