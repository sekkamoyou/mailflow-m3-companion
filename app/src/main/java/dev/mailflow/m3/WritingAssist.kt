package dev.mailflow.m3

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.NumberFormat
import java.util.UUID

data class WritingAssistContext(
    val subject: String? = null,
    val to: String? = null,
    val senderName: String? = null,
    val signatureHtml: String? = null,
    val signatureEnabled: Boolean? = null,
    val plaintextEmail: Boolean? = null,
    val replyMessage: JSONObject? = null,
    val replyBody: JSONObject? = null,
    val replyBodyText: String? = null,
    val startInReply: Boolean = false
)

internal val translationLanguages get() = (languageNames.keys + "ja").associateWith {
    java.util.Locale.forLanguageTag(languageTag(it)).getDisplayName(AppLanguage.locale)
}

private val composeModes = listOf("draft", "improve", "shorten", "grammar", "elaborate", "translate", "custom")

private fun composeModeLabel(mode: String, instruction: String): String = when (mode) {
    "reply" -> tr("AI로 답장")
    "draft" -> tr("초안 작성")
    "improve" -> tr("다듬기")
    "shorten" -> tr("간결하게")
    "grammar" -> tr("문법 수정")
    "elaborate" -> tr("자세하게")
    "translate" -> tr("번역")
    else -> instruction.trim().take(40).ifBlank { tr("AI 작성 도우미") }
}

private val numberFormat get() = NumberFormat.getIntegerInstance(AppLanguage.locale)

private fun tooLongComposeMessage(length: Int): String =
    tr("이 초안은 {1}자로, AI가 받을 수 있는 {2}자를 넘습니다. 내용을 줄이거나 인용된 텍스트를 지운 뒤 다시 시도하세요.",
        numberFormat.format(length), numberFormat.format(AI_MESSAGE_MAX_CHARS))

@Composable
fun WritingAssist(
    mail: Mailbox,
    original: String,
    close: () -> Unit,
    context: WritingAssistContext = WritingAssistContext(),
    applyText: (String) -> Unit
) {
    rememberAttachedAiHistory(mail)
    LaunchedEffect(mail, mail.prefs.optJSONArray("aiActions") != null) { ensureAssistantActions(mail) }
    val task = rememberToolTask()
    var mode by remember { mutableStateOf(if (context.startInReply) "reply" else "custom") }
    var instruction by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var done by remember { mutableStateOf(false) }
    var replyPartial by remember { mutableStateOf<ReplyPartial?>(null) }
    var replyReading by remember { mutableStateOf(false) }
    val seed = mail.composing
    val isReplyContext = seed?.mode?.startsWith("reply") == true && seed.message != null
    val plaintext = context.plaintextEmail ?: mail.prefs.optBoolean("plaintextEmail")
    val subject = context.subject ?: seed?.subject ?: seed?.message?.str("subject").orEmpty()
    val to = context.to ?: seed?.to.orEmpty()
    val replyMessage = context.replyMessage ?: seed?.message?.takeIf { isReplyContext }
    val replyBody = context.replyBody ?: seed?.body?.takeIf { isReplyContext }
    val accountId = seed?.accountId?.ifBlank { replyMessage?.str("account_id").orEmpty() }.orEmpty().ifBlank { replyMessage?.str("account_id").orEmpty() }
    val account = mail.accounts.firstOrNull { it.id == accountId } ?: mail.accounts.firstOrNull { it.id == replyMessage?.str("account_id") }
    val senderName = context.senderName
        ?: account?.str("sender_name").orEmpty().ifBlank { account?.str("name").orEmpty() }
    val signatureHtml = context.signatureHtml ?: account?.str("signature").orEmpty()
    val signatureEnabled = context.signatureEnabled ?: account?.optBoolean("signature_enabled", true) ?: true
    val signature = if (signatureEnabled && signatureHtml.isNotBlank()) signatureText(signatureHtml) else ""
    val hasSignatureForReply = replyHasSignature(signatureHtml, signatureEnabled)
    val quotedBody = context.replyBodyText
        ?: replyBody?.str("text").orEmpty().ifBlank {
            replyBody?.let { aiMessageText(it, full = false, subject = subject) }.orEmpty()
        }
    var replyConversation by remember(replyMessage?.str("id"), subject) {
        mutableStateOf<ReplyConversation?>(null)
    }

    ToolSheet(tr("AI 작성 도우미"), close) {
        val status = aiAccess(mail) ?: return@ToolSheet
        if (!status.optBoolean("enabled", false)) return@ToolSheet
        if (!status.permitsAi("compose")) {
            ToolInfo(tr("관리자가 AI 작성 기능을 사용 중지했습니다."))
            return@ToolSheet
        }
        AiHistoryButton(mail.aiHistory, "", tr("본문에 적용")) { applyText(it); close() }
        ToolInfo(tr("실행 시 작성 중인 내용과 요청이 AI 제공업체에 전달됩니다. 결과를 확인한 후 본문에 적용하세요."))
        val replyAvailable = isReplyContext && aiReplyAvailable(status, plaintext)
        if (mode == "reply" && !replyAvailable) {
            ToolInfo(tr("관리자가 메일 요약 및 작업을 사용 중지했습니다."))
            return@ToolSheet
        }
        fun chooseMode(next: String) {
            if (mode == next) return
            // The sheet owns one local request (unlike pinned message runs), so switching action
            // cancels the old stream instead of letting it paint under the new mode.
            if (task.busy) task.cancel()
            mode = next
            result = ""
            done = false
            task.error = ""
            replyPartial = null
            replyReading = false
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (replyAvailable) {
                FilterChip(mode == "reply", { chooseMode("reply") }, { Text(tr("AI로 답장")) })
            }
            composeModes.forEach { option ->
                FilterChip(mode == option, { chooseMode(option) }, {
                    Text(composeModeLabel(option, if (option == "custom") instruction else ""))
                })
            }
        }
        if (mode == "custom" || mode == "reply") {
            OutlinedTextField(
                instruction,
                { if (mode == "reply") instruction = it.take(MAX_INSTRUCTION_CHARS) else instruction = it.take(2000) },
                Modifier.fillMaxWidth(),
                singleLine = mode == "reply",
                maxLines = if (mode == "reply") 1 else 4,
                label = { Text(if (mode == "reply") tr("답장에 담을 내용 (선택)") else tr("어떻게 작성할까요?")) },
                keyboardOptions = if (mode == "reply") KeyboardOptions(imeAction = ImeAction.Send)
                else KeyboardOptions.Default,
                keyboardActions = if (mode == "reply") KeyboardActions(onSend = {
                    if (!task.busy && replyAvailable) {
                        result = ""; done = false; replyPartial = null; task.error = ""
                        val historyEpoch = mail.aiHistory.currentEpoch()
                        task.run {
                            runWritingReply(mail, replyMessage ?: return@run, quotedBody, subject,
                                senderName, hasSignatureForReply, instruction,
                                mail.accounts, replyConversation, { replyConversation = it },
                                { replyReading = it }, { replyPartial = it },
                                { result = it }, { answer ->
                                    mail.aiHistory.rememberResultIfCurrent(historyEpoch, AiRecord("", UUID.randomUUID().toString(),
                                        tr("답장 · {1}", (subject.ifBlank { instruction }).take(60)), answer))
                                    done = true
                                })
                        }
                    }
                }) else KeyboardActions.Default
            )
        }
        if (mode != "custom" && mode != "reply") {
            // Keep the optional extra instruction available for web actions too.
            OutlinedTextField(instruction, { instruction = it.take(2000) }, Modifier.fillMaxWidth(), minLines = 2,
                label = { Text(tr("추가 지시 (선택)")) })
        }
        val usingBody = mode in setOf("improve", "shorten", "grammar", "elaborate", "translate", "custom")
        val bodyTooLong = usingBody && original.length > AI_MESSAGE_MAX_CHARS
        var draftTooLong = false
        if (mode == "draft") {
            val candidate = composeActionPrompt("draft", original, subject, to)?.user
            draftTooLong = (candidate?.length ?: 0) > AI_MESSAGE_MAX_CHARS
        }
        if (bodyTooLong) {
            Text(tooLongComposeMessage(original.length), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        } else if (draftTooLong) {
            val length = composeActionPrompt("draft", original, subject, to)?.user?.length ?: 0
            Text(tooLongComposeMessage(length), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        if (mode == "reply" && replyReading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(tr("대화를 읽는 중…"), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        replyPartial?.let { partial ->
            if (mode == "reply" && task.error.isBlank()) {
                Text(
                    if (partial.tooLong) tr("대화의 최근 부분을 바탕으로 했습니다. 나머지는 AI에 보내기에 너무 깁니다.")
                    else tr("대화의 최근 메시지 {1}개를 바탕으로 했습니다. 이전 메시지는 제외되었습니다.", partial.read),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        val canRun = when (mode) {
            "custom" -> instruction.isNotBlank() && !bodyTooLong
            "reply" -> replyAvailable
            "draft" -> !draftTooLong
            else -> !bodyTooLong
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (task.busy) {
                OutlinedButton({
                    task.cancel()
                    result = ""; done = false; replyReading = false; replyPartial = null
                }) { Text(tr("중지")) }
            } else {
                Button(onClick = {
                    result = ""; done = false; task.error = ""; replyPartial = null; replyReading = false
                    val title = composeModeLabel(mode, instruction)
                    val historyEpoch = mail.aiHistory.currentEpoch()
                    task.run {
                        try {
                            if (mode == "reply") {
                                runWritingReply(mail, replyMessage ?: return@run, quotedBody, subject,
                                    senderName, hasSignatureForReply, instruction,
                                    mail.accounts, replyConversation, { replyConversation = it },
                                    { replyReading = it }, { replyPartial = it },
                                    { result = it }, { answer ->
                                        mail.aiHistory.rememberResultIfCurrent(historyEpoch, AiRecord("", UUID.randomUUID().toString(),
                                            tr("답장 · {1}", (subject.ifBlank { instruction }).take(60)), answer))
                                        done = true
                                    })
                            } else {
                                val payload: JSONObject = when (mode) {
                                    "draft", "improve", "shorten", "grammar" -> {
                                        val built = composePayload(mode, original, subject, to, senderName, signature)
                                        if (built.userText.length > AI_MESSAGE_MAX_CHARS) error(tooLongComposeMessage(built.userText.length))
                                        built.payload.withComposeInstruction(instruction)
                                    }
                                    "elaborate", "translate" -> {
                                        val prompt = instruction.ifBlank {
                                            if (mode == "elaborate") tr("새로운 정보를 지어내지 말고 내용을 자세히 풀어 쓰세요.")
                                            else tr("한국어로 번역하세요.")
                                        }
                                        customComposePayload(prompt, original).first
                                    }
                                    else -> customComposePayload(instruction, original).first
                                }
                                val answer = mail.api.chat(payload) { result = it }
                                check(answer.isNotBlank()) { tr("빈 응답을 받았습니다.") }
                                result = answer
                                mail.aiHistory.rememberResultIfCurrent(historyEpoch, AiRecord("", UUID.randomUUID().toString(),
                                    tr("작성 · {1}", (instruction.ifBlank { title }).take(60)), answer))
                                done = true
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            replyReading = false
                            throw IllegalArgumentException(aiErrorMessage(e))
                        }
                    }
                }, enabled = canRun) {
                    Text(if (result.isNotBlank() || done) tr("다시 실행") else tr("AI 실행"))
                }
            }
        }
        if (task.busy || task.error.isNotBlank() || result.isNotBlank() || done) {
            AiResultBox(
                title = composeModeLabel(mode, instruction),
                status = when {
                    task.error.isNotBlank() -> "error"
                    task.busy -> "loading"
                    else -> "done"
                },
                text = result,
                error = task.error,
                canRegenerate = false,
                applyLabel = if (done && result.isNotBlank()) tr("본문에 적용") else null,
                onApply = { applyText(result); close() },
                onDismiss = {
                    if (task.busy) {
                        task.cancel(); result = ""; done = false; replyReading = false; replyPartial = null
                    } else {
                        result = ""; done = false; task.error = ""
                    }
                }
            )
        }
    }
}

private suspend fun runWritingReply(
    mail: Mailbox,
    message: JSONObject,
    quotedBody: String,
    subject: String,
    senderName: String,
    hasSignature: Boolean,
    instruction: String,
    accounts: List<JSONObject>,
    cached: ReplyConversation?,
    updateConversation: (ReplyConversation) -> Unit,
    updateReading: (Boolean) -> Unit,
    updatePartial: (ReplyPartial?) -> Unit,
    updateText: (String) -> Unit,
    onSuccess: (String) -> Unit
) {
    val conversation = cached ?: run {
        updateReading(true)
        try {
            val loaded = loadReplyConversation(
                ReplySource(
                    threadId = message.str("thread_id"),
                    inReplyTo = message.str("message_id"),
                    accountId = message.str("account_id"),
                    quotedBody = quotedBody,
                    originalFrom = listOf(replyAddressOf(message)),
                    subject = subject,
                    accounts = accounts
                ),
                ReplyApiDeps(mail.api)
            )
            if (loaded.messages.isNotEmpty()) updateConversation(loaded)
            loaded
        } finally {
            updateReading(false)
        }
    }
    val prompt = buildReplyPrompt(
        conversation.messages,
        conversation.leftOut,
        instruction,
        subject,
        senderName,
        hasSignature
    )
    updatePartial(prompt.partial)
    val answer = mail.api.chat(prompt.payload) { updateText(it) }
    check(answer.isNotBlank()) { tr("빈 응답을 받았습니다.") }
    updateText(answer)
    onSuccess(answer)
}

internal fun canClassifyMessage(status: JSONObject?, row: JSONObject, prefs: JSONObject, account: JSONObject?): Boolean =
    status?.permitsAi("summarize") == true && row.id.isNotBlank() && row.str("category").isBlank() &&
        (prefs.optBoolean("categorizationEnabled") ||
            account?.let { it.id == row.str("account_id") && it.optBoolean("categorization_enabled") } == true)

private suspend fun classifyMessage(mail: Mailbox, row: JSONObject) {
    val result = mail.api.request("POST", "/categories/ai-classify/${encode(row.id)}") as JSONObject
    mail.applyAiCategory(row, result.str("category"))
}

@Composable
internal fun AiClassifyNotice(mail: Mailbox, message: JSONObject) {
    val task = rememberToolTask()
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.small) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(tr("제목, 발신 주소, 미리보기를 AI 제공업체에 전송합니다. 응답에 따라 이 메일의 분류가 변경됩니다."),
                style = MaterialTheme.typography.bodySmall)
            ToolProgress(task)
            OutlinedButton({
                task.run {
                    try { classifyMessage(mail, message) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { throw IllegalArgumentException(aiErrorMessage(e)) }
                }
            }, enabled = !task.busy) { Text(tr("AI 분류 적용")) }
        }
    }
}

internal fun aiMessageSheetChoiceIds(
    canClassify: Boolean,
    replyAllowed: Boolean,
    custom: List<AssistantAction>
): List<String> = buildList {
    add("summarize")
    add("translate")
    if (replyAllowed) add("reply")
    if (canClassify) add("classify")
    add("action")
    custom.forEach { add("custom-${it.id}") }
}

@Composable
internal fun AiMessageSheet(mail: Mailbox, row: JSONObject, body: JSONObject, close: () -> Unit) {
    rememberAttachedAiHistory(mail)
    LaunchedEffect(mail, mail.prefs.optJSONArray("aiActions") != null) { ensureAssistantActions(mail) }
    val custom = assistantActions(mail.prefs)
    val subject = row.str("subject")
    val plaintext = mail.prefs.optBoolean("plaintextEmail")
    var kind by remember { mutableStateOf("summarize") }
    var language by remember { mutableStateOf(AppLanguage.code) }
    var instruction by remember { mutableStateOf("") }
    var texts by remember(body) { mutableStateOf<Pair<String, String>?>(null) }
    var localError by remember { mutableStateOf("") }
    var replyPartial by remember(row.id) { mutableStateOf<ReplyPartial?>(null) }
    var replyReading by remember(row.id) { mutableStateOf(false) }
    var replyConversation by remember(row.id, subject) { mutableStateOf<ReplyConversation?>(null) }
    val classifyTask = rememberToolTask()
    LaunchedEffect(body, subject) {
        texts = withContext(Dispatchers.Default) {
            aiMessageText(body, full = true, subject = subject) to
                aiMessageText(body, full = false, subject = subject)
        }
    }
    val history = mail.aiHistory
    val doneIds = history.records.filter { it.messageId == row.id }.map { it.actionId }.toSet()

    ToolSheet(tr("AI 메일 도구"), close) {
        val status = aiAccess(mail) ?: return@ToolSheet
        if (!status.optBoolean("enabled", false)) return@ToolSheet
        if (!status.permitsAi("summarize")) {
            ToolInfo(tr("관리자가 메일 요약 및 작업을 사용 중지했습니다."))
            return@ToolSheet
        }
        fun reply(answer: String) {
            mail.composing = aiReplyComposeSeed(mail.prefs, row, body, answer)
            close()
        }
        val replyAllowed = aiReplyAvailable(status, plaintext)
        AiHistoryButton(history, row.id, if (replyAllowed) tr("답장 작성 화면 열기") else null) { answer -> reply(answer) }
        TextButton({ close(); requestAiActions(mail) }) { Text(tr("작업 관리…")) }

        // Action chooser, with a dot for actions that already have a saved result (AI-021).
        // Classification follows the reader banner conditions (uncategorized + categorization on).
        val folderAccount = mail.accounts.firstOrNull { it.id == row.str("account_id") }
        val choices = linkedMapOf<String, String>()
        aiMessageSheetChoiceIds(
            canClassifyMessage(status, row, mail.prefs, folderAccount), replyAllowed, custom
        ).forEach { key ->
            val label = when (key) {
                "summarize" -> tr("요약")
                "translate" -> tr("번역")
                "reply" -> tr("답장 초안")
                "classify" -> tr("자동 분류")
                "action" -> tr("직접 입력")
                else -> custom.find { "custom-${it.id}" == key }?.label ?: key
            }
            val doneKey = if (key == "translate") "translate-$language" else key
            choices[key] = label + if (doneKey in doneIds) " ●" else ""
        }
        ToolChoice(tr("메일 작업"), kind, choices) {
            kind = it; instruction = ""; localError = ""; replyPartial = null
        }

        val action = custom.find { "custom-${it.id}" == kind }
        val actionId = when (kind) {
            "translate" -> "translate-$language"
            "reply" -> "reply"
            "classify" -> "classify"
            "summarize" -> "summarize"
            "action" -> "action"
            else -> if (action != null) "custom-${action.id}" else kind
        }
        val activeRun = history.runStates[keyOf(row.id, actionId)]
        val hasResult = history.find(row.id, actionId) != null

        fun startAction(actionId: String, title: String, purpose: String, prompt: String, original: String) {
            try {
                val (payload, truncated) = aiPayloadWithTruncation(purpose, prompt, original)
                localError = ""
                history.startRun(
                    mail.scope, row.id, actionId, title, truncated,
                    instruction = if (actionId == "action") prompt else ""
                ) { update ->
                    mail.api.chat(payload, update)
                }
            } catch (e: Exception) {
                localError = aiErrorMessage(e)
            }
        }

        // Pinned results for this message, streaming included (AI-022/023/029/030).
        val regenerate: (String) -> Unit = { requested ->
            val source = texts
            when {
                requested == "summarize" && source != null -> startAction(
                    "summarize", "${tr("요약")} · ${subject.take(100)}", "summarize",
                    summarizePromptForLocale(AppLanguage.code), source.second
                )
                requested == "reply" && replyAllowed -> launchReplyAction(
                    mail, history, row, quotedBodyForSheet(body), subject, instruction,
                    replyConversation, { replyConversation = it }, { replyReading = it },
                    { replyPartial = it }
                )
                requested == "action" && source != null && instruction.isNotBlank() -> startAction(
                    "action", "${tr("직접 입력")} · ${subject.take(100)}", "action", instruction, source.first
                )
                requested.startsWith("translate-") && source != null -> {
                    val lang = requested.removePrefix("translate-")
                    val langName = translationLanguages[lang] ?: lang
                    startAction(requested, "${tr("{1} 번역", langName)} · ${subject.take(100)}", "translate",
                        tr("메일을 {1}로 번역하고 번역문만 출력하세요.", langName), source.second)
                }
                requested.startsWith("custom-") -> {
                    val found = custom.find { "custom-${it.id}" == requested }
                    if (found != null && source != null) {
                        val original = if (found.id == "seed-translate-en") source.second else source.first
                        startAction(requested, "${found.label} · ${subject.take(100)}", "action", found.prompt, original)
                    }
                }
            }
        }
        AssistParityPinnedResults(
            mail, row.id,
            actionAvailable = { id ->
                id == "summarize" || id == "reply" || id == "action" || id.startsWith("translate-") ||
                    custom.any { "custom-${it.id}" == id }
            },
            onRegenerate = { requested -> regenerate(requested) },
            onApplyReply = { answer -> reply(answer) },
            applyReplyLabel = if (replyAllowed) tr("답장 작성 화면 열기") else null
        )

        if (kind == "classify") {
            ToolInfo(tr("제목, 발신 주소, 미리보기를 AI 제공업체에 전송합니다. 응답에 따라 이 메일의 분류가 변경됩니다."))
            ToolProgress(classifyTask)
            Button({
                classifyTask.run {
                    try {
                        classifyMessage(mail, row)
                        close()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { throw IllegalArgumentException(aiErrorMessage(e)) }
                }
            }, enabled = !classifyTask.busy) { Text(tr("AI 분류 적용")) }
            return@ToolSheet
        }
        val computed = texts
        if (computed == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return@ToolSheet }
        val wholeText = computed.first
        val newestText = computed.second
        if (wholeText.isBlank() && newestText.isBlank()) {
            ToolInfo(tr("메일에서 처리할 텍스트를 찾을 수 없습니다.")); return@ToolSheet
        }
        if (kind == "translate") ToolChoice(tr("번역 언어"), language, translationLanguages) { language = it }
        if (kind == "reply" || kind == "action") {
            OutlinedTextField(
                instruction,
                { instruction = it.take(if (kind == "reply") MAX_INSTRUCTION_CHARS else 2000) },
                Modifier.fillMaxWidth(),
                singleLine = kind == "reply",
                minLines = if (kind == "reply") 1 else 2,
                label = { Text(if (kind == "reply") tr("답장에 담을 내용 (선택)") else tr("AI 지시문")) },
                keyboardOptions = if (kind == "reply") KeyboardOptions(imeAction = ImeAction.Send)
                else KeyboardOptions.Default,
                keyboardActions = if (kind == "reply") KeyboardActions(onSend = {
                    if (!classifyTask.busy && activeRun?.loading != true && replyAllowed) {
                        launchReplyAction(mail, history, row, quotedBodyForSheet(body), subject, instruction,
                            replyConversation, { replyConversation = it }, { replyReading = it }, { replyPartial = it })
                    }
                }) else KeyboardActions.Default
            )
        }
        if (action != null) ToolInfo(action.prompt)
        if (kind == "reply" && replyReading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(tr("대화를 읽는 중…"), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (kind == "reply" && activeRun?.failed != true && localError.isBlank()) {
            replyPartial?.let { partial ->
                Text(
                    if (partial.tooLong) tr("대화의 최근 부분을 바탕으로 했습니다. 나머지는 AI에 보내기에 너무 깁니다.")
                    else tr("대화의 최근 메시지 {1}개를 바탕으로 했습니다. 이전 메시지는 제외되었습니다.", partial.read),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        ToolInfo(tr("실행 시 메일 본문과 지시문이 AI 제공업체에 전달됩니다. 결과를 확인한 후 사용하세요."))
        if (localError.isNotBlank()) Text(localError, color = MaterialTheme.colorScheme.error)
        val label = when {
            kind == "summarize" -> tr("요약")
            kind == "translate" -> tr("{1} 번역", translationLanguages[language] ?: language)
            kind == "reply" -> tr("답장 초안")
            kind == "action" -> tr("직접 입력")
            else -> action?.label ?: kind
        }
        val title = "$label · ${subject.take(100)}"
        val ready = when (kind) {
            "reply" -> replyAllowed
            "action" -> instruction.isNotBlank()
            "custom-missing" -> false
            else -> if (action != null) true else kind in setOf("summarize", "translate")
        } && !(kind == "custom" && action == null)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (activeRun?.loading == true) {
                OutlinedButton({ history.dismissResult(row.id, actionId) }) { Text(tr("중지")) }
            } else if (m3AssistantKeepsRunButton(kind, hasResult)) {
                Button(onClick = {
                    when (kind) {
                        "summarize" -> startAction("summarize", title, "summarize",
                            summarizePromptForLocale(AppLanguage.code), newestText)
                        "translate" -> {
                            val langName = translationLanguages[language] ?: language
                            startAction(actionId, title, "translate",
                                tr("메일을 {1}로 번역하고 번역문만 출력하세요.", langName), newestText)
                        }
                        "reply" -> launchReplyAction(mail, history, row, quotedBodyForSheet(body), subject,
                            instruction, replyConversation, { replyConversation = it }, { replyReading = it },
                            { replyPartial = it })
                        "action" -> startAction("action", title, "action", instruction, wholeText)
                        else -> if (action != null) {
                            val original = if (action.id == "seed-translate-en") newestText else wholeText
                            startAction(actionId, title, "action", action.prompt, original)
                        }
                    }
                }, enabled = ready && activeRun?.loading != true) {
                    Text(if (hasResult) tr("재생성") else tr("AI 실행"))
                }
            }
        }
    }
}

internal fun aiReplyComposeSeed(
    prefs: JSONObject, row: JSONObject, body: JSONObject, answer: String
): ComposeSeed {
    val mode = if (prefs.str("replyDefault") == "replyAll") "replyAll" else "reply"
    return ComposeSeed(
        mode = mode, message = row, body = body, text = answer, accountId = row.str("account_id")
    )
}

private fun quotedBodyForSheet(body: JSONObject): String =
    body.str("text").ifBlank { aiMessageText(body, full = false) }

private fun launchReplyAction(
    mail: Mailbox,
    history: AiHistory,
    row: JSONObject,
    quotedBody: String,
    subject: String,
    instruction: String,
    cached: ReplyConversation?,
    updateConversation: (ReplyConversation) -> Unit,
    updateReading: (Boolean) -> Unit,
    updatePartial: (ReplyPartial?) -> Unit
) {
    updatePartial(null)
    val sender = replySenderInfo(mail.accounts, row)
    val senderName = sender.name
    val hasSignature = replyHasSignature(sender.signatureHtml, sender.signatureEnabled)
    val title = "${tr("답장 초안")} · ${subject.take(100)}"
    history.startRun(
        mail.scope, row.id, "reply", title, instruction = instruction
    ) { update ->
        try {
            val conversation = cached ?: run {
                updateReading(true)
                try {
                    val loaded = loadReplyConversation(
                        ReplySource(
                            threadId = row.str("thread_id"),
                            inReplyTo = row.str("message_id"),
                            accountId = row.str("account_id"),
                            quotedBody = quotedBody,
                            originalFrom = listOf(replyAddressOf(row)),
                            subject = subject,
                            accounts = mail.accounts
                        ),
                        ReplyApiDeps(mail.api)
                    )
                    if (loaded.messages.isNotEmpty()) updateConversation(loaded)
                    loaded
                } finally {
                    updateReading(false)
                }
            }
            val prompt = buildReplyPrompt(conversation.messages, conversation.leftOut, instruction, subject,
                senderName, hasSignature)
            updatePartial(prompt.partial)
            mail.api.chat(prompt.payload) { update(it) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw IllegalArgumentException(aiErrorMessage(e)) }
    }
}
