package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.WeakHashMap

private val aiStartActions = java.util.Collections.synchronizedMap(WeakHashMap<Mailbox, Boolean>())

// Direct jump from a message's AI tools to the custom-action manager (web: message.manageAiActions).
internal fun requestAiActions(mail: Mailbox) {
    aiStartActions[mail] = true
    mail.page = Page.AI
}

@Composable
internal fun aiAccess(mail: Mailbox): JSONObject? {
    val task = rememberToolTask()
    var status by remember(mail) { mutableStateOf<JSONObject?>(null) }
    fun load() {
        task.run {
            status = try {
                mail.api.request("GET", "/ai/status") as JSONObject
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { throw IllegalArgumentException(aiErrorMessage(e)) }
        }
    }
    LaunchedEffect(mail) { if (!mail.api.demo) load() }
    ToolProgress(task)
    if (mail.api.demo) ToolInfo(tr("AI 도우미는 서버에 로그인한 뒤 사용할 수 있습니다."))
    else if (task.error.isNotEmpty()) TextButton(::load) { Text(tr("다시 확인")) }
    else if (status?.optBoolean("enabled") == false) ToolInfo(tr("이 계정은 AI를 사용할 수 없습니다. 서버 설정과 사용 권한을 확인하세요."))
    return status
}

@Composable
fun AiScreen(mail: Mailbox, back: () -> Unit) {
    rememberAttachedAiHistory(mail)
    LaunchedEffect(mail, mail.prefs.optJSONArray("aiActions") != null) { ensureAssistantActions(mail) }
    val task = rememberToolTask()
    var actions by remember(mail) { mutableStateOf(aiStartActions.remove(mail) == true) }
    var input by remember { mutableStateOf("") }
    var partial by remember { mutableStateOf("") }
    var history by remember { mutableStateOf(emptyList<ChatTurn>()) }
    val scroll = rememberLazyListState()
    LaunchedEffect(history.size, partial.isNotEmpty()) {
        if (history.isNotEmpty() || partial.isNotEmpty()) scroll.scrollToItem(history.size)
    }
    Scaffold(topBar = {
        DirectoryBar(tr("AI 도우미"), back) {
            AiHistoryButton(mail.aiHistory)
            if (!actions) BarIcon(Icons.Outlined.RestartAlt, tr("새 대화"), !task.busy && history.isNotEmpty()) {
                history = emptyList(); input = ""; partial = ""; task.error = ""
            }
        }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 760.dp).fillMaxSize().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) ai@ {
                val status = aiAccess(mail)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!actions, { actions = false }, { Text(tr("대화")) })
                    FilterChip(actions, { actions = true }, { Text(tr("맞춤 작업")) }, enabled = !task.busy)
                }
                if (actions) {
                    // Action definitions stay editable even while AI is off or summaries are disabled;
                    // only running them is gated by permissions (AI-002).
                    if (status == null || !status.optBoolean("enabled", false)) {
                        ToolInfo(tr("관리자가 AI를 활성화하지 않았으므로 활성화될 때까지 이러한 작업은 실행되지 않습니다."))
                    } else if (!status.permitsAi("action")) {
                        ToolInfo(tr("관리자가 메일 요약 및 작업을 사용 중지했습니다."))
                    } else if (mail.api.demo) {
                        ToolInfo(tr("체험 모드에서는 맞춤 작업을 서버에 저장하지 않습니다."))
                    }
                    ActionSettings(mail)
                } else if (status == null) {
                    return@ai
                } else if (!status.optBoolean("enabled", false)) {
                    return@ai
                } else if (!status.permitsAi("compose")) {
                    ToolInfo(tr("관리자가 AI 작성 도우미를 사용 중지했습니다."))
                } else if (mail.api.demo) {
                    ToolInfo(tr("AI 도우미는 서버에 로그인한 뒤 사용할 수 있습니다."))
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        item {
                            ToolInfo(tr("보낸 질문과 대화 내용은 서버의 AI 제공업체에 전달됩니다. 이 화면을 닫으면 대화가 사라집니다."))
                        }
                        items(history) { turn ->
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Surface(Modifier.align(Alignment.End), shape = MaterialTheme.shapes.extraLarge,
                                    color = MaterialTheme.colorScheme.secondaryContainer) {
                                    SelectionContainer { Text(turn.user, Modifier.padding(16.dp)) }
                                }
                                AiMarkdownText(turn.answer)
                            }
                        }
                        if (partial.isNotEmpty()) item { AiMarkdownText(partial) }
                    }
                    ToolProgress(task)
                    OutlinedTextField(input, { input = it.take(32000) },
                        Modifier.fillMaxWidth().padding(bottom = 16.dp), maxLines = 5,
                        readOnly = task.busy, label = { Text(tr("AI에 물어보기")) }, shape = MaterialTheme.shapes.extraLarge,
                        trailingIcon = {
                            if (task.busy) BarIcon(Icons.Outlined.Stop, tr("응답 중지")) { task.cancel(); partial = "" }
                            else BarIcon(Icons.AutoMirrored.Outlined.Send, tr("질문 보내기"), input.isNotBlank()) {
                                val question = input
                                partial = ""
                                task.run {
                                    val answer = try {
                                        mail.api.chat(chatPayload(history, question)) { partial = it }
                                    } catch (e: CancellationException) { throw e }
                                    catch (e: Exception) { throw IllegalArgumentException(aiErrorMessage(e)) }
                                    check(answer.isNotBlank()) { tr("빈 응답을 받았습니다.") }
                                    history = (history + ChatTurn(question, answer)).takeLast(40)
                                    input = ""
                                    partial = ""
                                }
                            }
                        })
                }
            }
        }
    }
}

@Composable
private fun ActionSettings(mail: Mailbox) {
    val actions = assistantActions(mail.prefs)
    var selected by remember { mutableStateOf<AssistantAction?>(null) }
    val enabled = !mail.updatingPrefs
    fun save(next: List<AssistantAction>) {
        val clean = next.take(AI_ACTIONS_MAX).map {
            it.copy(
                label = it.label.trim().take(AI_ACTION_LABEL_MAX),
                prompt = it.prompt.trim().take(AI_ACTION_PROMPT_MAX)
            )
        }
        mail.savePrefs(json("aiActions" to JSONArray(clean.map { it.jsonValue() })))
        selected = null
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item { ToolInfo(tr("메일 도구에서 실행할 작업입니다. 맞춤 작업은 인용문을 포함한 본문을 읽을 수 있습니다.")) }
        items(actions, key = { it.id }) { action ->
            ListItem(content = { Text(action.label) }, supportingContent = { Text(action.prompt, maxLines = 3) },
                trailingContent = { BarIcon(Icons.Outlined.Edit, tr("{1} 수정", action.label), enabled) { selected = action } })
        }
        item {
            Column(Modifier.fillMaxWidth()) {
                FilledTonalButton({ selected = AssistantAction("", "", "") },
                    enabled = enabled && actions.size < AI_ACTIONS_MAX) {
                    Icon(Icons.Outlined.Add, null)
                    Text(tr("작업 추가"))
                }
                Text(
                    tr("{1} / {2} 작업", actions.size, AI_ACTIONS_MAX),
                    Modifier.padding(start = 4.dp, top = 4.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
    selected?.let { action ->
        var name by remember(action) { mutableStateOf(action.label) }
        var prompt by remember(action) { mutableStateOf(action.prompt) }
        var deleting by remember(action) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(if (deleting) tr("작업을 삭제할까요?") else tr("맞춤 작업")) },
            text = {
                if (deleting) Text(action.label)
                else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it.take(AI_ACTION_LABEL_MAX) }, label = { Text(tr("작업 이름")) }, singleLine = true)
                    OutlinedTextField(prompt, { prompt = it.take(AI_ACTION_PROMPT_MAX) }, label = { Text(tr("AI 지시문")) }, minLines = 3)
                    if (action.id.isNotEmpty()) TextButton({ deleting = true }) { Text(tr("삭제"), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton({
                    val next = action.copy(label = name.trim(), prompt = prompt.trim())
                    save(when {
                        deleting -> actions - action
                        action.id.isBlank() -> actions + next.copy(id = UUID.randomUUID().toString())
                        else -> actions.map { if (it.id == action.id) next else it }
                    })
                }, enabled = enabled && (deleting || (name.isNotBlank() && prompt.isNotBlank() && (action.id.isNotBlank() || actions.size < AI_ACTIONS_MAX)))) {
                    Text(if (deleting) tr("삭제") else tr("저장"))
                }
            },
            dismissButton = { TextButton({ selected = null }) { Text(tr("취소")) } })
    }
}
