package dev.mailflow.m3

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.luminance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
private fun ReaderDragPreview(mail: Mailbox, row: JSONObject, forward: Boolean, modifier: Modifier = Modifier) {
    SwipeDragPreview(mail, row, forward, modifier)
}

@Composable
fun Reader(mail: Mailbox, message: JSONObject) {
    val context = LocalContext.current
    var find by remember(message.id) { mutableStateOf(false) }
    val darkDefault = mail.prefs.optBoolean("darkEmailBodies", true)
    val darkState = rememberSaveable(message.id, darkDefault) { mutableStateOf(darkDefault) }
    var findCommand by remember { mutableIntStateOf(0) }
    var unsubscribe by remember(message.id) { mutableStateOf(false) }
    var tools by remember(message.id) { mutableStateOf(false) }
    var assistantAccess by remember(message.id, mail) { mutableStateOf<JSONObject?>(null) }
    var translated by remember(message.id) { mutableStateOf<String?>(null) }
    var translatedLatest by remember(message.id) { mutableStateOf<String?>(null) }
    var resolvedSubject by remember(message.id) { mutableStateOf(message.str("subject")) }
    fun resolve(value: String) {
        resolvedSubject = value
        mail.applyResolvedSubject(message.id, value)
    }
    DisposableEffect(find) {
        mail.findingText = find
        onDispose { mail.findingText = false }
    }
    var term by remember(message.id) { mutableStateOf("") }
    var drag by remember(message.id) { mutableFloatStateOf(0f) }
    val active = mail.current?.id == message.id
    val body = mail.body.takeIf { active }
    LaunchedEffect(active, body, message.id) {
        if (active && body != null) ReaderSelectionStore.remember(context, mail, message.id)
    }
    val darkRefused = remember(message.id, body, darkState.value) { mutableStateOf(false) }
    val draft = mail.isDraft(message)
    val view = mail.messages
    val (previous, next) = remember(message.id, view) { m3ReaderNeighbors(view, message) }
    val swipePrevious by rememberUpdatedState(previous)
    val swipeNext by rememberUpdatedState(next)
    val dragTarget = if (drag == 0f) null else if (drag < 0) next else previous
    BackHandler(find) { find = false; term = "" }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().pointerInput(message.id) {
        var distance = 0f
        fun finish(cancelled: Boolean) {
            drag = 0f
            if (m3ReaderSwipeCommit(distance, size.width, cancelled)) {
                (if (distance < 0) swipeNext else swipePrevious)?.let { mail.open(it) }
            }
            distance = 0f
        }
        // The detector consumes its own first over-slop event. A child taking the
        // gesture cancels the detector, including when a wide table starts scrolling.
        detectHorizontalDragGestures(
            onDragStart = { distance = 0f; drag = 0f },
            onDragEnd = { finish(false) },
            onDragCancel = { finish(true) }
        ) { _, delta ->
            distance += delta
            drag = distance
        }
    }) {
        M3ReaderBackBar(
            subject = m3ReaderHeaderSubject(message, translatedLatest ?: translated ?: resolvedSubject),
            hasPrev = previous != null,
            hasNext = next != null,
            onBack = mail::closeMessage,
            onPrev = { previous?.let { mail.open(it) } },
            onNext = { next?.let { mail.open(it) } }
        )
        if (find) {
            TextField(term, { term = it }, Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
                        event.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                    findCommand += if (event.isShiftPressed) -1 else 1
                    true
                } else false
            }, singleLine = true,
                placeholder = { Text(tr("본문에서 찾기")) },
                leadingIcon = { BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, tr("검색 종료")) { find = false; term = "" } },
                trailingIcon = { BarIcon(Icons.Outlined.Clear, tr("지우기")) { term = "" } })
        } else MessageActions(mail, listOf(message), reader = true,
            aiReply = body != null && aiReplyAvailable(assistantAccess, mail.prefs.optBoolean("plaintextEmail")),
            onSearch = { find = true }, onTools = { tools = true },
            readerExtras = readerActions(mail, message, body, assistantAccess, darkState, darkRefused.value, ::resolve))
        if (body != null && !find && canShowUnsubscribeNotice(message, mail.unsubscribedLocally)) {
            Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("이 메일링 리스트의 구독을 취소할 수 있습니다."), Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall)
                    TextButton({ unsubscribe = true }) { Text(tr("구독 취소")) }
                }
            }
        }
        Surface(Modifier.weight(1f).fillMaxWidth(), color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.extraLarge) {
            Column {
                val draftStatus = mail.readerDraftStatus(message)
                if (replyDraftVisible(message, mail.readerQueryFor(message).folder, draftStatus)) {
                    val retry = !draftStatus?.error.isNullOrBlank()
                    OutlinedButton(
                        onClick = { mail.replyDraft(message) },
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp)
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = if (retry) tr("답장 초안 다시 찾기") else tr("답장 초안 열기")
                            }
                    ) {
                        Icon(Icons.Outlined.Drafts, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("답장 초안"))
                    }
                }
                when {
                    body != null -> MessageContent(mail.api, message, body, { mail.openMailtoTarget(it) }, Modifier.weight(1f),
                        thread = { Conversation(mail, message, assistantAccess) { translatedLatest = it } },
                        onTranslatedTitle = { translated = it },
                        onAssistantAccess = { assistantAccess = it },
                        search = term, mail = mail, findCommand = findCommand,
                        onRetryBody = { mail.open(message) },
                        readerDarkState = darkState, onDarkRefused = { darkRefused.value = it }, onSubjectResolved = ::resolve)
                    mail.bodyError.isNotBlank() -> StatusPanel(Icons.Outlined.CloudOff, tr("본문을 불러올 수 없습니다"),
                        mail.bodyError, tr("다시 시도")) { mail.open(message) }
                    else -> LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        }
    }
    dragTarget?.let { target ->
        ReaderDragPreview(mail, target, drag < 0,
            Modifier.align(if (drag < 0) Alignment.CenterEnd else Alignment.CenterStart))
    }
    }
    if (unsubscribe) Unsubscribe(mail, message) { unsubscribe = false }
    if (tools && body != null) MessageTools(mail, message, body) { tools = false }
}

@Composable
private fun Conversation(mail: Mailbox, message: JSONObject, assistantAccess: JSONObject?, latestTitle: (String?) -> Unit) {
    val sourceRows = mail.conversation
    val rows = remember(sourceRows) { readerConversationRows(sourceRows) }
    if (rows.size < 2) return
    val titles = remember(rows.map { it.id }) { mutableStateMapOf<String, String>() }
    val latest = titles[rows.last().id]
    DisposableEffect(latest) {
        latestTitle(latest)
        onDispose { latestTitle(null) }
    }
    val context = LocalContext.current
    val screenHeightDp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp().value.toInt() }
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var openBodies by remember(rows.map { it.id }) { mutableStateOf(setOf<String>()) }
    var loadingBodies by remember(rows.map { it.id }) { mutableStateOf(setOf<String>()) }
    var bodyErrors by remember(rows.map { it.id }) { mutableStateOf(emptyMap<String, String>()) }
    var aiRow by remember(rows.map { it.id }) { mutableStateOf<Pair<JSONObject, JSONObject>?>(null) }
    var todoistRow by remember(rows.map { it.id }) { mutableStateOf<JSONObject?>(null) }
    fun bodyFor(row: JSONObject): JSONObject? =
        mail.cachedReaderBody(row.id) ?: mail.body?.takeIf { mail.current?.id == row.id }

    fun loadBody(row: JSONObject, onLoaded: (JSONObject) -> Unit) {
        val cached = bodyFor(row)
        if (cached != null) { onLoaded(cached); return }
        if (row.id in loadingBodies) return
        loadingBodies = loadingBodies + row.id
        bodyErrors = bodyErrors - row.id
        scope.launch {
            try {
                val fetched = fetchMessageBodyWithRetry(mail.api, row.id)
                mail.cacheReaderBody(row.id, fetched)
                onLoaded(fetched)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                bodyErrors = bodyErrors + (row.id to e.userMessage())
            } finally {
                loadingBodies = loadingBodies - row.id
            }
        }
    }

    fun toggleBody(row: JSONObject) {
        if (row.id in openBodies) { openBodies = openBodies - row.id; return }
        if (openBodies.size >= 4) {
            mail.show(tr("한 번에 최대 4개 대화 본문을 펼칠 수 있습니다."))
            return
        }
        if (row.id in loadingBodies) return
        val cached = bodyFor(row)
        if (cached != null) { openBodies = openBodies + row.id; return }
        loadingBodies = loadingBodies + row.id
        bodyErrors = bodyErrors - row.id
        scope.launch {
            try {
                val fetched = fetchMessageBodyWithRetry(mail.api, row.id)
                mail.cacheReaderBody(row.id, fetched)
                openBodies = openBodies + row.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                bodyErrors = bodyErrors + (row.id to e.userMessage())
            } finally {
                loadingBodies = loadingBodies - row.id
            }
        }
    }

    fun composeRow(row: JSONObject, mode: String) {
        loadBody(row) { body -> mail.compose(mode, source = row, content = body) }
    }

    fun printRow(row: JSONObject) {
        loadBody(row) { body ->
            runCatching { printMail(context, row, body, mail.api) }
                .onFailure { mail.show(tr("인쇄 서비스를 열 수 없습니다.")) }
        }
    }

    TextButton({ expanded = !expanded }) {
        Icon(Icons.Outlined.Forum, null)
        Text(tr("대화 {1}개", rows.size), Modifier.padding(start = 8.dp))
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
    }
    AnimatedVisibility(expanded) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            rows.forEach { row ->
                val body = bodyFor(row)
                val open = row.id in openBodies && body != null
                val starred = row.starred || row.optBoolean("others_starred")
                val loading = row.id in loadingBodies
                val selected = row.id == message.id
                val account = mail.accounts.firstOrNull { it.id == row.str("account_id") }
                val accountFolders = mail.folders[row.str("account_id")].orEmpty()
                val folderLabels = remember(row, accountFolders, account) {
                    readerFolderLabels(row, accountFolders, account)
                }
                val categoryLabel = remember(row.str("category")) { readerCategoryLabel(row) }
                Surface(
                    modifier = Modifier.fillMaxWidth().border(
                        1.dp,
                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        MaterialTheme.shapes.medium
                    ),
                    shape = MaterialTheme.shapes.medium,
                    color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).clickable { mail.open(row, inThread = true) }) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(rowSenderLabel(row), Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = if (row.read) FontWeight.Normal else FontWeight.SemiBold,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(messageDate(row.str("date"), clock = mail.prefs.str("timeFormat")),
                                        Modifier.padding(start = 8.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                }
                                if (open && row.str("subject").isNotBlank()) {
                                    Text(titles[row.id] ?: row.subject, style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(row.str("snippet"), maxLines = if (open) 1 else 2,
                                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                                if (open && (folderLabels.isNotEmpty() || categoryLabel != null)) {
                                    FlowRow(Modifier.padding(top = 2.dp),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        folderLabels.forEach { M3ReaderChip(it) }
                                        categoryLabel?.let {
                                            M3ReaderChip(it, containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer)
                                        }
                                    }
                                }
                            }
                            if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            BarIcon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                if (open) tr("본문 접기") else tr("본문 펼치기")) { toggleBody(row) }
                        }
                        TagLabels(mail.tags[row.id])
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (!mail.isDraft(row)) {
                                TextButton({ composeRow(row, "reply") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) { Text(tr("답장")) }
                                TextButton({ composeRow(row, "replyAll") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) { Text(tr("전체 답장")) }
                                if (aiReplyAvailable(assistantAccess, mail.prefs.optBoolean("plaintextEmail"))) {
                                    TextButton({
                                        loadBody(row) { loaded ->
                                            if (mail.current?.id == message.id && mail.composing == null) {
                                                mail.composeAiReply(row, loaded)
                                            }
                                        }
                                    }, enabled = !loading) { Text(tr("AI로 답장")) }
                                }
                                TextButton({ composeRow(row, "forward") }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) { Text(tr("전달")) }
                            }
                            TextButton({ mail.flag(listOf(row), "read", !row.read) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                                Text(if (row.read) tr("안 읽음으로 표시") else tr("읽음으로 표시"))
                            }
                            BarIcon(if (starred) Icons.Filled.Star else Icons.Outlined.StarOutline,
                                if (starred) tr("별표 삭제") else tr("별표 추가")) {
                                mail.flag(listOf(row), "star", !starred)
                            }
                            BarIcon(Icons.Outlined.Print, tr("메일 인쇄")) { printRow(row) }
                            BarIcon(Icons.Outlined.AutoAwesome, tr("AI 도구")) {
                                loadBody(row) { loaded -> aiRow = row to loaded }
                            }
                            if (!mail.api.demo) {
                                BarIcon(Icons.Outlined.TaskAlt, tr("Todoist에 추가")) {
                                    todoistRow = row
                                }
                            }
                        }
                        bodyErrors[row.id]?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        if (open) {
                            val cardBodyHeight = remember(body, screenHeightDp) {
                                m3ConversationBodyHeightDp(body, screenHeightDp).dp
                            }
                            Surface(Modifier.fillMaxWidth().height(cardBodyHeight), shape = MaterialTheme.shapes.small) {
                                MessageContent(mail.api, row, body, { mail.openMailtoTarget(it) }, Modifier.fillMaxSize(),
                                    mail = mail, showHeaderTags = false,
                                    onTranslatedTitle = { title ->
                                        if (title == null) titles.remove(row.id) else titles[row.id] = title
                                    },
                                    onRetryBody = { mail.open(row) },
                                    onSubjectResolved = { mail.applyResolvedSubject(row.id, it) })
                            }
                        }
                    }
                }
            }
        }
    }
    aiRow?.let { (row, body) ->
        AiMessageSheet(mail, row, body) { aiRow = null }
    }
    todoistRow?.let { row ->
        TodoistTask(mail, row) { todoistRow = null }
    }
}

@Composable
fun SelectionBar(mail: Mailbox) {
    val rows = mail.messages.filter { it.id in mail.selection }
    if (rows.isNotEmpty()) MessageActions(mail, rows, reader = false)
}

private data class Action(
    val icon: ImageVector, val label: String, val enabled: Boolean = true, val key: String = "", val run: () -> Unit
)

@Composable
private fun readerActions(
    mail: Mailbox, row: JSONObject, body: JSONObject?, access: JSONObject?,
    dark: MutableState<Boolean>, refused: Boolean, onResolved: (String) -> Unit
): List<Action> {
    val (saving, save) = attachmentSaveAction(mail.api, emptyList())
    var headers by remember(row.id) { mutableStateOf(false) }
    var todoist by remember(row.id) { mutableStateOf(false) }
    val connected by produceState(false, mail) {
        if (!mail.api.demo) try {
            value = (mail.api.request("GET", "/todoist/status") as JSONObject).optBoolean("connected")
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { value = false } // The full integration settings remain available.
    }
    if (headers) HeaderDialog(mail.api, row, onResolved) { headers = false }
    if (todoist) TodoistTask(mail, row) { todoist = false }
    val darkTheme = MaterialTheme.colorScheme.surface.luminance() < .35f
    return buildList {
        if (connected) add(Action(Icons.Outlined.TaskAlt, tr("Todoist에 추가"), key = "todoist") { todoist = true })
        add(Action(Icons.Outlined.Source, tr("메일 헤더"), key = "headers") { headers = true })
        if (darkTheme && body != null && !body.optBoolean("lightOnly")) {
            add(Action(if (dark.value) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                when {
                    refused -> tr("텍스트를 읽기 어렵게 만들지 않고는 이 이메일을 어둡게 표시할 수 없습니다")
                    dark.value -> tr("밝은 본문")
                    else -> tr("어두운 본문")
                }, enabled = !refused, key = "dark") { dark.value = !dark.value })
        }
        add(Action(Icons.Outlined.Download, tr("원본 저장 (.eml)"), !saving, "eml") {
            save("/mail/messages/${encode(row.id)}/raw.eml", "${row.subject.take(72)}.eml")
        })
        if (body != null && access?.permitsAi("summarize") == true) {
            fun label(id: String, name: String) =
                if (mail.aiHistory.find(row.id, id) != null) "$name ●" else name
            add(Action(Icons.Outlined.AutoAwesome, label("summarize", tr("요약"))) { runReaderAction(mail, row, body, null) })
            assistantActions(mail.prefs).forEach { action ->
                add(Action(Icons.Outlined.AutoAwesome, label("custom-${action.id}", action.label)) { runReaderAction(mail, row, body, action) })
            }
            add(Action(Icons.Outlined.Settings, tr("작업 관리…")) { requestAiActions(mail) })
        }
    }
}

private fun runReaderAction(mail: Mailbox, row: JSONObject, body: JSONObject, action: AssistantAction?) {
    if (mail.current?.id != row.id || mail.body !== body) return
    val id = if (action == null) "summarize" else "custom-${action.id}"
    val title = "${action?.label ?: tr("요약")} · ${row.subject.take(100)}"
    val purpose = if (action == null) "summarize" else "action"
    val prompt = action?.prompt ?: summarizePromptForLocale(AppLanguage.code)
    mail.scope.launch {
        try {
            val full = action != null && action.id != "seed-translate-en"
            val text = withContext(Dispatchers.Default) { aiMessageText(body, full, row.subject) }
            if (text.isBlank()) {
                mail.show(tr("메일에서 처리할 텍스트를 찾을 수 없습니다."))
                return@launch
            }
            val (payload, truncated) = aiPayloadWithTruncation(purpose, prompt, text)
            mail.aiHistory.startRun(mail.scope, row.id, id, title, truncated) { update ->
                mail.api.chat(payload, update)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { mail.show(aiErrorMessage(e)) }
    }
}

@Composable
private fun MessageActions(
    mail: Mailbox, rows: List<JSONObject>, reader: Boolean, aiReply: Boolean = false, onSearch: () -> Unit = {},
    onTools: (() -> Unit)? = null, readerExtras: List<Action> = emptyList()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val first = rows.first()
    val oneAccount = rows.all { it.str("account_id") == first.str("account_id") }
    val star = rows.any { !it.starred && !it.optBoolean("others_starred") }
    val read = rows.any { !it.read }
    val spam = mail.selectionSpam(rows)
    val missingFolders = rows.map { it.str("account_id") }.distinct().filter { mail.spamPaths(it) == null }
    LaunchedEffect(missingFolders.joinToString(","), rows.size) {
        missingFolders.forEach { id -> if (mail.spamPaths(id) == null) mail.getFolders(id) }
    }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    val draft = reader && mail.isDraft(first)
    val address = first.str("reply_from_email").ifBlank { first.str("from_email") }.trim()
    val subject = first.str("reply_subject").ifBlank { first.str("subject") }.trim()
    fun copyText(label: String, value: String) {
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(label, value))
        if (android.os.Build.VERSION.SDK_INT < 33) mail.show(tr("복사했습니다."))
    }
    val actions = buildList {
        if (!draft) add(Action(Icons.Outlined.Archive, tr("보관"), key = "archive") { mail.change(rows, "archive") })
        add(Action(Icons.Outlined.Delete, tr("삭제"), key = "delete") { dialog = "delete" })
        add(Action(if (read) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread,
            if (read) tr("읽음으로 표시") else tr("안 읽음으로 표시"), key = "read") {
            mail.flag(rows, "read", read)
            if (!read && reader) mail.closeMessage()
        })
        if (oneAccount) add(Action(Icons.AutoMirrored.Outlined.DriveFileMove, tr("이동"), key = "move") { dialog = "move" })
        if (!reader) add(Action(if (star) Icons.Outlined.StarOutline else Icons.Filled.Star,
            if (star) tr("별표 추가") else tr("별표 삭제"), key = "star") {
            mail.flag(rows, "star", star)
        })
        if (rows.size > 1) {
            add(Action(Icons.Outlined.Report, if (spam.action == "ham") tr("스팸 해제") else tr("스팸 신고"), spam.enabled) {
                dialog = spam.action
            })
        }
        if (rows.size == 1) {
            add(Action(Icons.AutoMirrored.Outlined.Label, tr("태그 관리")) { dialog = "tags" })
            if (first.str("thread_id").isNotBlank()) add(Action(Icons.Outlined.Forum, tr("대화 작업")) { dialog = "thread" })
            if (reader) add(Action(if (star) Icons.Outlined.StarOutline else Icons.Filled.Star,
                if (star) tr("별표 추가") else tr("별표 삭제"), key = "star") {
                mail.flag(rows, "star", star)
            })
            if (reader && !draft && aiReply) add(Action(Icons.Outlined.AutoAwesome, tr("AI로 답장"), key = "aiReply") {
                mail.body?.let { mail.composeAiReply(first, it) }
            })
            if (reader && !draft) add(Action(Icons.AutoMirrored.Outlined.Forward, tr("전달"), key = "forward") {
                mail.compose("forward", source = first, content = mail.body)
            })
            if (reader) onTools?.let { toolsAction ->
                add(Action(Icons.Outlined.AutoAwesome, tr("메일 도구"), key = "tools", run = toolsAction))
            }
            if (!draft) add(Action(Icons.Outlined.AttachEmail, tr("첨부파일로 전달")) {
                mail.composeForwardAsAttachment(first)
            })
            if (reader) add(Action(Icons.Outlined.FindInPage, tr("본문에서 찾기"), true, run = onSearch))
            if (reader) mail.body?.let { body ->
                add(Action(Icons.AutoMirrored.Outlined.OpenInNew, tr("새 창에서 열기")) { mail.detach(first, body) })
                add(Action(Icons.Outlined.Print, tr("인쇄 및 PDF 저장"), key = "print") {
                    runCatching { printMail(context, first, body, mail.api) }.onFailure { mail.show(tr("인쇄 서비스를 열 수 없습니다.")) }
                })
                if (first.str("thread_id").isNotBlank()) add(Action(Icons.Outlined.Print, tr("대화 전체 인쇄")) {
                    scope.launch {
                        try {
                            val result = collectConversationPrintResult(mail, first, body)
                            if (result.entries.isNotEmpty()) printConversation(context, result.entries, mail.api)
                            if (result.failed.isNotEmpty()) mail.show(conversationPrintFailureNotice(result.failed))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            mail.show(e.userMessage())
                        }
                    }
                })
                add(Action(Icons.Outlined.Share, tr("메일 본문 공유")) {
                    runCatching { shareMail(context, first, body) }.onFailure { mail.show(tr("공유 창을 열 수 없습니다.")) }
                })
            }
            if (mail.api is HttpMailApi) add(Action(Icons.Outlined.Link, tr("메일 링크 복사")) {
                copyText("MailFlow", messageLink(mail.api.origin, first))
            })
            if (subject.isNotBlank()) {
                add(Action(Icons.Outlined.ContentCopy, tr("제목 복사")) { copyText(tr("제목"), subject) })
                add(Action(Icons.Outlined.Search, tr("같은 제목의 메일 찾기")) {
                    mail.navigate(relatedMail(first.str("account_id"), "subject", subject))
                })
            }
            if (address.isNotBlank()) {
                add(Action(Icons.Outlined.ContentCopy, tr("보낸 사람 주소 복사")) { copyText(tr("보낸 사람"), address) })
                add(Action(Icons.Outlined.PersonSearch, tr("이 사람이 보낸 메일 찾기")) {
                    mail.navigate(relatedMail(first.str("account_id"), "from", address))
                })
            }
            if (first.snoozed) {
                add(Action(Icons.Outlined.AlarmOff, tr("다시 알림 취소")) { mail.change(rows, "unsnooze") })
                add(Action(Icons.Outlined.Schedule, tr("다시 알림 변경")) { dialog = "resnooze" })
            } else add(Action(Icons.Outlined.Schedule, tr("다시 알림")) { dialog = "snooze" })
            add(Action(Icons.Outlined.ContentCopy, tr("폴더에 복사")) { dialog = "copy" })
            if (mail.categorized) {
                add(Action(Icons.Outlined.Category, tr("분류 변경")) { dialog = "category" })
                add(Action(Icons.Outlined.FilterAlt, tr("이 발신자 자동 분류")) { dialog = "sender" })
            }
            if (address.matches(directoryAddress) && !isOwnMail(first, mail.accounts, mail.folders)) {
                add(Action(Icons.Outlined.Block, tr("발신자 차단")) { dialog = "block" })
            }
            val ruleFrom = address.ifBlank { first.str("from_name").trim() }
            if (ruleFrom.isNotBlank()) {
                add(Action(Icons.AutoMirrored.Outlined.Rule, tr("발신자 기준 규칙 만들기")) {
                    mail.ruleSender = ruleFrom
                    mail.page = Page.RULES
                })
            }
            if (canShowUnsubscribeNotice(first, mail.unsubscribedLocally)) add(Action(Icons.Outlined.Unsubscribe, tr("구독 취소")) { dialog = "unsubscribe" })
            if (spam.action == "ham") {
                add(Action(Icons.Outlined.Report, tr("스팸 해제"), key = "ham") { dialog = "ham" })
            } else if (!mail.spamPaths(first.str("account_id")).isNullOrEmpty()) {
                add(Action(Icons.Outlined.Report, tr("스팸 신고"), key = "spam") { dialog = "spam" })
            }
            if (!mail.api.demo) add(Action(Icons.Outlined.Policy, tr("스팸 판정 정보")) { dialog = "explain" })
            if (reader) {
                val i = mail.messages.indexOfFirst { it.id == first.id }
                if (i > 0) add(Action(Icons.Outlined.KeyboardArrowUp, tr("이전 메일")) { mail.messages.getOrNull(i - 1)?.let { mail.open(it) } })
                if (i >= 0 && i < mail.messages.lastIndex)
                    add(Action(Icons.Outlined.KeyboardArrowDown, tr("다음 메일")) { mail.messages.getOrNull(i + 1)?.let { mail.open(it) } })
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (reader) {
            val primary = m3ReaderReplyChoices(mail.prefs.str("replyDefault") == "replyAll")
            val shortcutKeys = if (draft) listOf("move", "star", "delete") else if (aiReply && maxWidth >= 840.dp) listOf("aiReply") + M3_READER_SHORTCUT_KEYS
                else M3_READER_SHORTCUT_KEYS
            val shortcutActions = shortcutKeys.mapNotNull { key -> actions.firstOrNull { it.key == key } }
            // Web mobile toolbar: reply split (2 x 48dp + 2dp gap) or draft edit button, archive,
            // shortcuts at a 48dp pitch, then More. State remains surface with an outline-variant
            // divider, matching the 0.10.0 reader toolbar.
            val availableDp = if (draft) (maxWidth.value - 176f).toInt().coerceAtLeast(0)
                else m3ReaderToolbarAvailableDp(maxWidth.value)
            val slots = m3ReaderShortcutSlots(availableDp, M3_READER_TOOLBAR_SLOT_DP, shortcutActions.size)
            val shown = shortcutActions.take(slots)
            val shownKeys = shown.map { it.key }.toSet() + "archive"
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(64.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (draft) {
                    FilledTonalButton(
                        onClick = { mail.compose("draft") },
                        enabled = !mail.mutating,
                        modifier = Modifier.heightIn(min = 40.dp).widthIn(max = 168.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Outlined.Edit, tr("임시 메일 편집"))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("임시 메일 편집"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    M3ReaderSplitButton(primary.first, primary.second, enabled = !mail.mutating) { mode ->
                        mail.compose(mode, source = first, content = mail.body)
                    }
                    actions.firstOrNull { it.key == "archive" }?.let { archive ->
                        BarIcon(archive.icon, archive.label, !mail.mutating && archive.enabled, archive.run)
                    }
                }
                shown.forEach { action ->
                    BarIcon(action.icon, action.label, !mail.mutating && action.enabled, action.run)
                }
                Spacer(Modifier.weight(1f))
                Box {
                    BarIcon(Icons.Outlined.MoreHoriz, tr("더보기"), !mail.mutating) { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        (actions + readerExtras).filterNot { it.key in shownKeys }
                            .sortedBy { readerMenuRank(it.key) }.forEach { action ->
                            DropdownMenuItem(text = { Text(action.label) }, leadingIcon = { Icon(action.icon, null) },
                                enabled = action.enabled, onClick = { menu = false; action.run() })
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        } else {
            val available = maxWidth - 136.dp
            val visible = (available.value.toInt() / 48 - 1).coerceIn(0, 4)
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).heightIn(min = 64.dp),
                verticalAlignment = Alignment.CenterVertically) {
                BarIcon(Icons.Outlined.Close, tr("선택 취소")) { mail.selection = emptySet() }
                Text(tr("{1}개", rows.size), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Spacer(Modifier.weight(1f))
                actions.take(visible).forEach { action ->
                    BarIcon(action.icon, action.label, !mail.mutating && action.enabled, action.run)
                }
                Box {
                    BarIcon(Icons.Outlined.MoreVert, tr("더보기"), !mail.mutating) { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text(tr("전체 선택")) }, leadingIcon = { Icon(Icons.Outlined.SelectAll, null) },
                            onClick = { menu = false; mail.selection = mail.messages.take(500).map { it.id }.toSet() })
                        actions.drop(visible).forEach { action ->
                            DropdownMenuItem(text = { Text(action.label) }, leadingIcon = { Icon(action.icon, null) },
                                enabled = action.enabled, onClick = { menu = false; action.run() })
                        }
                    }
                }
            }
        }
    }
    if (mail.mutating && reader) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (dialog.isNotBlank()) MailActionDialog(mail, rows, dialog, fromReader = reader) { dialog = "" }
}

@Composable
fun MailActionDialog(mail: Mailbox, rows: List<JSONObject>, dialog: String, fromReader: Boolean = false, close: () -> Unit) {
    val first = rows.first()
    when (dialog) {
        "tags" -> TagDialog(mail, first.id, close)
        "block" -> BlockSenderDialog(mail, first.str("reply_from_email").ifBlank { first.str("from_email") }.trim(), close)
        "thread" -> key(first.id) { ThreadActionDialog(mail, first, close) }
        "sender" -> CategorySenderRule(mail, first, close)
        "explain" -> SpamExplanation(mail, first.id, close)
        "unsubscribe" -> Unsubscribe(mail, first, close)
        "snooze", "resnooze" -> SnoozePicker(close) {
            if (first.snoozed) mail.change(rows, "resnooze", it.toString())
            else mail.snooze(first, it.toString(), fromReader = fromReader)
            close()
        }
        "delete", "spam", "ham" -> {
            val label = when (dialog) { "delete" -> tr("삭제"); "ham" -> tr("스팸 해제"); else -> tr("스팸 신고") }
            AlertDialog(onDismissRequest = close,
                title = { Text(tr("메일 {1}개를 {2}할까요?", rows.size, label)) },
                text = { Text(if (dialog == "delete") tr("휴지통에 있거나 휴지통이 없는 계정의 메일은 영구 삭제될 수 있습니다.")
                    else first.subject) },
                confirmButton = { TextButton({ mail.change(rows, dialog); close() }) { Text(label) } },
                dismissButton = { TextButton(close) { Text(tr("취소")) } })
        }
        "move", "copy" -> MailFolderDialog(mail, rows, dialog, close) { path ->
            mail.change(rows, dialog, path)
            close()
        }
        "category" -> {
            AlertDialog(onDismissRequest = close,
                title = { Text(tr("분류 변경")) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        categories.forEach { (key, title) ->
                            Text(title, Modifier.fillMaxWidth().clickable {
                                mail.change(rows, dialog, key)
                                close()
                            }.padding(vertical = 16.dp), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                },
                confirmButton = { TextButton(close) { Text(tr("취소")) } })
        }
    }
}

@Composable
private fun Unsubscribe(mail: Mailbox, row: JSONObject, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = { if (!busy) close() },
        title = { Text(if (target.isBlank()) tr("구독을 취소할까요?") else tr("외부 앱에서 계속할까요?")) },
        text = { Text(target.ifBlank { row.str("from_email") }) },
        dismissButton = { TextButton(close, enabled = !busy) { Text(tr("닫기")) } },
        confirmButton = {
            TextButton({
                scope.launch {
                    busy = true
                    try {
                        if (target.isNotBlank()) {
                            val safe = safeUnsubscribeTarget(target) ?: error(tr("구독 취소에 실패했습니다."))
                            val opened = runCatching {
                                when (safe) {
                                    is UnsubscribeTarget.Browser -> openMailBrowser(context, safe.url)
                                    is UnsubscribeTarget.Mail -> context.startActivity(Intent(Intent.ACTION_SENDTO, safe.mailto.toUri()))
                                }
                            }.isSuccess
                            if (!opened) { mail.show(tr("외부 앱을 열 수 없습니다.")); return@launch }
                            mail.show(if (safe is UnsubscribeTarget.Mail) tr("메일 앱에서 구독 취소 메시지를 열었습니다. 보내면 완료됩니다.")
                                else tr("구독 취소 페이지를 열었습니다. 그곳에서 확인해 주세요."))
                            close()
                        } else {
                            val response = mail.api.request("POST", "/mail/messages/${encode(row.id)}/unsubscribe") as JSONObject
                            val outcome = unsubscribeOutcome(response)
                            when (outcome.kind) {
                                "done" -> { mail.showUnsubscribed(row); close() }
                                "open" -> {
                                    val safe = safeUnsubscribeTarget(outcome.target)
                                    if (safe == null) { mail.show(tr("구독 취소에 실패했습니다.")); close() }
                                    else target = outcome.target
                                }
                                else -> { mail.show(tr("구독 취소에 실패했습니다.")); close() }
                            }
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { mail.show(e.userMessage()); close() }
                    finally { busy = false }
                }
            }, enabled = !busy) { Text(if (target.isEmpty()) tr("구독 취소") else tr("열기")) }
        })
}
