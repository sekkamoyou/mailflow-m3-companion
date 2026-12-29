package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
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
    val entry = LocalSettingsEntry.current
    val startActions = remember(mail, entry) { aiStartActions.remove(mail) == true || entry == "ai-actions" }
    val startHistory = remember(mail, entry) { entry == "ai-history" }
    var actions by remember(mail, entry) { mutableStateOf(startActions) }
    var input by remember { mutableStateOf("") }
    var partial by remember { mutableStateOf("") }
    var history by remember { mutableStateOf(emptyList<ChatTurn>()) }
    val scroll = rememberLazyListState()
    LaunchedEffect(history.size, partial.isNotEmpty()) {
        if (history.isNotEmpty() || partial.isNotEmpty()) {
            val last = history.size + if (partial.isNotEmpty()) 1 else 0
            scroll.scrollToItem(last)
        }
    }
    Scaffold(topBar = {
        DirectoryBar(tr("AI 도우미"), back) {
            AiHistoryButton(mail.aiHistory, initiallyOpen = startHistory)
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
                    when {
                        mail.api.demo ->
                            ToolInfo(tr("체험 모드에서는 맞춤 작업을 서버에 저장하지 않습니다."))
                        status == null -> Unit // aiAccess already shows progress, a retry or the access error.
                        !status.optBoolean("enabled", false) ->
                            ToolInfo(tr("관리자가 AI를 활성화하지 않았으므로 활성화될 때까지 이러한 작업은 실행되지 않습니다."))
                        !status.permitsAi("action") ->
                            ToolInfo(tr("관리자가 메일 요약 및 작업을 사용 중지했습니다."))
                    }
                    M3AssistantActionsTab(mail)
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
                                    try {
                                        val answer = mail.api.chat(chatPayload(history, question)) { partial = it }
                                        if (answer.isBlank()) throw IllegalArgumentException(tr("빈 응답을 받았습니다."))
                                        history = (history + ChatTurn(question, answer)).takeLast(40)
                                        input = ""
                                        partial = ""
                                    } catch (e: CancellationException) {
                                        partial = ""
                                        throw e
                                    } catch (e: Exception) {
                                        partial = ""
                                        throw IllegalArgumentException(aiErrorMessage(e))
                                    }
                                }
                            }
                        })
                }
            }
        }
    }
}
