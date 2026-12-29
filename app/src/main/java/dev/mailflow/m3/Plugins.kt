@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal class ToolTask(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
    private var job: Job? = null

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        job = scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.userMessage() }
            finally { busy = false }
        }
    }

    fun cancel() = job?.cancel()
}

@Composable
internal fun rememberToolTask(): ToolTask {
    val scope = rememberCoroutineScope()
    return remember(scope) { ToolTask(scope) }
}

@Composable
internal fun ToolProgress(task: ToolTask) {
    if (task.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (task.error.isNotBlank()) Text(task.error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun ToolSheet(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )) {
        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            BarIcon(Icons.Outlined.Close, tr("닫기"), action = close)
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
internal fun ToolInfo(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun ToolLink(label: String, icon: ImageVector, detail: String? = null, open: () -> Unit) {
    ListItem(onClick = open, content = { Text(label) },
        supportingContent = detail?.let { { Text(it) } },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null) })
}

@Composable
internal fun ToolChoice(title: String, value: String, entries: Map<String, String>, change: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        ListItem(content = { Text(title) }, supportingContent = { Text(entries[value] ?: value) },
            trailingContent = { Icon(Icons.Outlined.ArrowDropDown, null) },
            onClick = { expanded = true })
        DropdownMenu(expanded, { expanded = false }) {
            entries.forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name) }, trailingIcon = {
                    if (id == value) Icon(Icons.Outlined.Check, null)
                }, onClick = { expanded = false; change(id) })
            }
        }
    }
}

internal fun Mailbox.pluginActive(id: String): Boolean {
    val list = prefs.optJSONArray("enabledPlugins") ?: return false
    return (0 until list.length()).any { list.optString(it) == id }
}

@Composable
fun PluginsScreen(mail: Mailbox, back: () -> Unit) {
    val entry = LocalSettingsEntry.current
    var destination by rememberSaveable {
        mutableStateOf(when (entry) {
            "plugins-gtd" -> if (mail.pluginActive("gtd")) "gtd_settings" else ""
            "plugins-todoist" -> "todoist"
            else -> ""
        })
    }
    val close = { destination = "" }
    when (destination) {
        "gtd" -> return GtdScreen(mail, close)
        "gtd_settings" -> return GtdSettings(mail, close)
        "templates" -> return TemplatesScreen(mail, close)
        "ai" -> return AiScreen(mail, close)
        "todoist" -> return TodoistSettings(mail, close)
    }
    val task = rememberToolTask()
    var plugins by remember { mutableStateOf(emptyList<JSONObject>()) }
    fun load() {
        task.run { plugins = (mail.api.request("GET", "/plugins") as JSONArray).objects() }
    }
    LaunchedEffect(mail) { load() }
    Scaffold(topBar = {
        DirectoryBar(tr("플러그인 및 연동"), back) { BarIcon(Icons.Outlined.Refresh, tr("새로고침"), !task.busy) { load() } }
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
                ToolProgress(task)
                Text(if (mail.api.demo) tr("체험 모드의 설정은 이 기기의 메모리에서만 변경됩니다.")
                    else tr("내 계정에서 사용할 플러그인을 선택하세요."),
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                plugins.forEach { item ->
                    val checked = item.optBoolean("activated")
                    val title = when (item.id) {
                        "gtd" -> tr("업무 정리 (GTD)")
                        "templates" -> tr("메일 템플릿")
                        else -> item.str("name")
                    }
                    ListItem(content = { Text(title) },
                        supportingContent = { Text(item.str("name") + " · " + item.str("version")) },
                        leadingContent = { Icon(Icons.Outlined.Extension, null) },
                        trailingContent = { Switch(checked, null, enabled = !task.busy) },
                        modifier = Modifier.toggleable(checked, !task.busy, Role.Switch) { activate ->
                            task.run {
                                val result = mail.api.request("PATCH", "/plugins/${encode(item.id)}",
                                    json("activated" to activate)) as JSONObject
                                plugins = plugins.map {
                                    if (it.id == item.id) it.with("activated", result.getBoolean("activated")) else it
                                }
                                mail.load()
                            }
                        })
                    if (checked && item.id in setOf("gtd", "templates")) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically) {
                            FilledTonalButton({ destination = item.id }, enabled = !task.busy) { Text(tr("{1} 열기", title)) }
                            if (item.id == "gtd") {
                                OutlinedButton({ destination = "gtd_settings" }, enabled = !task.busy) { Text(tr("GTD 설정")) }
                            }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                ToolLink(tr("AI 도우미"), Icons.Outlined.AutoAwesome, tr("대화 및 메일 작업 관리")) { destination = "ai" }
                ToolLink("Todoist", Icons.Outlined.TaskAlt, tr("메일을 할 일로 등록")) { destination = "todoist" }
            }
        }
    }
}

@Composable
fun MessageTools(mail: Mailbox, row: JSONObject, body: JSONObject, close: () -> Unit) {
    var selected by remember(row.id) { mutableStateOf("") }
    when (selected) {
        "ai" -> return AiMessageSheet(mail, row, body, close)
        "todoist" -> return TodoistTask(mail, row, close)
        "gtd" -> return GtdActions(mail, row, close = close)
    }
    val gtd = mail.pluginActive("gtd") && mail.accounts.any { it.id == row.str("account_id") && it.optBoolean("gtd_enabled") }
    ToolSheet(tr("메일 도구"), close) {
        if (gtd) ToolLink(tr("업무 정리 (GTD)"), Icons.Outlined.Checklist) { selected = "gtd" }
        if (mail.api.demo) ToolInfo(tr("AI 도우미와 외부 서비스 연동은 로그인 후 사용할 수 있습니다."))
        else {
            ToolLink(tr("AI 도우미"), Icons.Outlined.AutoAwesome, tr("요약, 번역, 답장, 분류 및 맞춤 작업")) { selected = "ai" }
            ToolLink(tr("Todoist에 추가"), Icons.Outlined.TaskAlt) { selected = "todoist" }
        }
        if (!gtd) ToolLink(tr("업무 정리 설정"), Icons.Outlined.Checklist, tr("GTD를 켜고 사용할 계정을 선택하세요.")) {
            close()
            mail.page = Page.GTD
        }
        ToolLink(tr("플러그인 및 연동"), Icons.Outlined.Extension) { close(); mail.page = Page.PLUGINS }
    }
}
