package dev.mailflow.m3

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

// ── Pointer tracking for desktop click modifiers, right-click and double-click ──────────────

@Stable
internal class RowPointer {
    var mouse by mutableStateOf(false)
    var shift = false
    var ctrl = false
    var meta = false
    /** True after a real pointer move over this row; hover prefetch ignores rows merely scrolled under a parked pointer. */
    var moved = false
    val modified get() = shift || ctrl || meta
}

@Composable
internal fun Modifier.rowPointerInput(pointer: RowPointer, onSecondary: () -> Unit): Modifier {
    val latestSecondary by rememberUpdatedState(onSecondary)
    return pointerInput(pointer) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull() ?: continue
                val mouse = change.type == PointerType.Mouse
                if (pointer.mouse != mouse) pointer.mouse = mouse
                if (event.type == PointerEventType.Move) pointer.moved = true
                if (event.type == PointerEventType.Press) {
                    pointer.shift = event.keyboardModifiers.isShiftPressed
                    pointer.ctrl = event.keyboardModifiers.isCtrlPressed
                    pointer.meta = event.keyboardModifiers.isMetaPressed
                    if (event.buttons.isSecondaryPressed) {
                        event.changes.forEach { it.consume() }
                        latestSecondary()
                    }
                }
            }
        }
    }
}

// ── Settings for hover quick actions (IN-053/054) ──────────────────────────

@Composable
internal fun RowListSettings(mail: Mailbox) {
    val prefs = mail.prefs
    val enabled = !mail.updatingPrefs
    val hover = hoverQuickActionsEnabled(prefs)
    val selected = hoverActionSet(prefs)
    Column(Modifier.fillMaxWidth()) {
        ListItem(
            modifier = Modifier.clickable(enabled = enabled) {
                mail.savePrefs(json("hoverQuickActions" to !hover))
            },
            supportingContent = {
                Text(
                    if (hover) tr("포인터가 메시지 행 위에 있으면 빠른 작업 아이콘이 메시지 행에 표시됩니다.")
                    else tr("상황에 맞는 메뉴나 단축키를 사용할 때까지 빠른 작업을 숨김 상태로 유지합니다.")
                )
            },
            trailingContent = { Switch(hover, onCheckedChange = null, enabled = enabled) }
        ) { Text(tr("호버 시 빠른 작업")) }
        if (hover) {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                HOVER_ACTION_KEYS.forEach { key ->
                    val on = key in selected
                    FilterChip(on, {
                        if (mail.updatingPrefs) return@FilterChip
                        val next = if (on) selected - key else selected + key
                        val array = JSONArray()
                        sanitizeHoverActionSet(next).forEach { array.put(it) }
                        mail.savePrefs(json("hoverActionSet" to array))
                    }, { Text(hoverActionLabel(key)) }, enabled = enabled)
                }
            }
        }
    }
}

@Composable
internal fun RowHoverActions(
    mail: Mailbox,
    unread: Boolean,
    starred: Boolean,
    onDone: (() -> Unit)?,
    onAction: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val actions = hoverActionSet(mail.prefs)
    if (actions.isEmpty() && onDone == null) return
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = colors.surfaceContainer,
        tonalElevation = 0.dp,
        shadowElevation = 1.dp,
    ) {
        Row(Modifier.padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (onDone != null) {
                IconButton(onClick = onDone, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Outlined.Check, tr("완료로 표시"), Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                }
            }
            actions.forEach { key ->
                val icon: ImageVector = when (key) {
                    "markRead" -> if (unread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread
                    "star" -> if (starred) Icons.Filled.Star else Icons.Outlined.StarOutline
                    "archive" -> Icons.Outlined.Archive
                    "snooze" -> Icons.Outlined.Schedule
                    "delete" -> Icons.Outlined.Delete
                    "move" -> Icons.AutoMirrored.Outlined.DriveFileMove
                    else -> Icons.Outlined.Mail
                }
                val label = when (key) {
                    "markRead" -> if (unread) tr("읽음으로 표시") else tr("안 읽음으로 표시")
                    "star" -> if (starred) tr("별표 삭제") else tr("별표 추가")
                    "archive" -> tr("보관")
                    "snooze" -> tr("다시 알림")
                    "delete" -> tr("삭제")
                    "move" -> tr("이동")
                    else -> key
                }
                IconButton(onClick = { onAction(key) }, modifier = Modifier.size(40.dp)) {
                    Icon(icon, label, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                }
            }
        }
    }
}

// ── Header dialog for a list row (MA-009) ──────────────────────────────────

private fun rowHeaderAddresses(value: Any?): String {
    val data = when (value) {
        is JSONArray -> value
        is String -> if (value.isBlank()) JSONArray() else runCatching { JSONArray(value) }.getOrNull() ?: return value
        else -> return ""
    }
    return (0 until data.length()).mapNotNull { index ->
        val item = data.optJSONObject(index) ?: return@mapNotNull data.optString(index).takeIf { it.isNotBlank() }
        val name = item.str("name").trim()
        val email = item.str("email").ifBlank { item.str("address") }.trim()
        when {
            name.isBlank() -> email
            email.isBlank() -> name
            else -> "$name <$email>"
        }
    }.filter { it.isNotBlank() }.joinToString(", ")
}

private fun rowHeaderIdentity(name: String, email: String): String = when {
    name.isBlank() -> email
    email.isBlank() -> name
    else -> "$name <$email>"
}

private fun rowDemoRawHeaders(row: JSONObject): String {
    val from = rowHeaderIdentity(row.str("from_name"), row.str("from_email"))
    val to = rowHeaderAddresses(row.opt("to_addresses"))
    val cc = rowHeaderAddresses(row.opt("cc_addresses"))
    val replyTo = rowHeaderAddresses(row.opt("reply_to"))
    return listOfNotNull(
        "From: $from".takeIf { from.isNotBlank() },
        "To: $to".takeIf { to.isNotBlank() },
        "Cc: $cc".takeIf { cc.isNotBlank() },
        "Reply-To: $replyTo".takeIf { replyTo.isNotBlank() },
        "Subject: ${row.str("subject")}",
        "Date: ${row.str("date")}",
        "Message-ID: ${row.str("message_id")}",
    ).joinToString("\n")
}

@Composable
internal fun RowHeadersDialog(mail: Mailbox, row: JSONObject, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var raw by remember(row.id) { mutableStateOf<String?>(null) }
    var error by remember(row.id) { mutableStateOf("") }
    var dialogSubject by remember(row.id) { mutableStateOf(row.str("subject")) }
    var rawView by remember(row.id) { mutableStateOf(false) }
    val saveHeaders = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = raw
        if (uri != null && !text.isNullOrEmpty()) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val stream = checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                    stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }
                Toast.makeText(context, tr("파일을 저장했습니다."), Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                Toast.makeText(context, tr("파일을 저장하지 못했습니다."), Toast.LENGTH_SHORT).show()
            }
        }
    }
    LaunchedEffect(row.id) {
        try {
            if (mail.api.demo) {
                raw = rowDemoRawHeaders(row)
            } else {
                val response = mail.api.request("GET", "/mail/messages/${encode(row.id)}/headers") as JSONObject
                raw = response.str("headers")
                val resolved = response.str("subject").trim()
                if (resolved.isNotBlank() && resolved != "(no subject)") {
                    dialogSubject = resolved
                    if (resolved != row.str("subject")) mail.applyResolvedSubject(row.id, resolved)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage()
        }
    }
    val text = raw
    val parsedResult = remember(text) { text?.let(::parseRawHeadersResult) }
    val parsed = parsedResult?.fields.orEmpty()
    val displayTruncated = parsedResult?.truncated == true
    AlertDialog(
        onDismissRequest = close,
        title = {
            Column {
                Text(tr("메일 헤더"))
                val shown = parsed.firstOrNull { it.key.equals("Subject", true) }?.value ?: dialogSubject
                if (shown.isNotBlank()) Text(shown, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        },
        text = {
            when {
                error.isNotBlank() -> Text(error, color = MaterialTheme.colorScheme.error)
                text == null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(tr("헤더 로드 중…"), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                parsed.isNotEmpty() -> Column {
                    if (displayTruncated) {
                        Text(tr("헤더가 길어 일부 필드만 표시됩니다. 전체 헤더 보기 또는 파일로 저장으로 전체 내용을 확인하세요."),
                            Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SelectionContainer {
                        Column(Modifier.verticalScroll(rememberScrollState()).heightIn(max = 420.dp)) {
                            parsed.forEachIndexed { index, field ->
                                if (index > 0) HorizontalDivider(Modifier.padding(vertical = 6.dp))
                                Text(field.key, style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(field.value, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                            }
                        }
                    }
                }
                else -> SelectionContainer {
                    Text(text.orEmpty().ifBlank { tr("사용 가능한 헤더가 없습니다.") },
                        Modifier.verticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                }
            }
        },
        confirmButton = { TextButton(close) { Text(tr("닫기")) } },
        dismissButton = {
            val copySource = text
            if (copySource != null && copySource.isNotBlank()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({
                        val copied = copyOrSaveSensitiveText(context, copySource) {
                            saveHeaders.launch("mailflow-headers.txt")
                        }
                        if (copied && Build.VERSION.SDK_INT < 33) {
                            Toast.makeText(context, tr("헤더를 복사했습니다."), Toast.LENGTH_SHORT).show()
                        }
                    }) { Text(tr("복사")) }
                    TextButton({ saveHeaders.launch("mailflow-headers.txt") }) { Text(tr("파일로 저장")) }
                    TextButton({ rawView = true }) { Text(tr("전체 헤더 보기")) }
                }
            }
        }
    )
    if (rawView && text != null) {
        PagedTextDialog(tr("메일 헤더"), text, { rawView = false }) {
            saveHeaders.launch("mailflow-headers.txt")
        }
    }
}

// ── Per-row action menu (MA-001, CO-047/048, UI-030, RD-038/040) ─────────────

private data class RowActionItem(
    val key: String,
    val label: String,
    val icon: ImageVector,
    val danger: Boolean = false,
    val action: () -> Unit,
)

@Composable
internal fun RowActionMenuItems(
    mail: Mailbox,
    row: JSONObject,
    targets: List<JSONObject>,
    inlineCard: Boolean,
    showSelect: Boolean,
    onDialog: (String, List<JSONObject>) -> Unit,
    onPrint: () -> Unit,
    onSaveEml: () -> Unit,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    onDone: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val first = targets.firstOrNull() ?: row
    val single = targets.size == 1
    val address = row.str("reply_from_email").ifBlank { row.str("from_email") }.trim()
    val subject = row.str("reply_subject").ifBlank { row.str("subject") }.trim()
    val draft = mail.isDraft(row)
    val anyUnread = rowUnread(row, mail.threaded)
    val anyUnstar = rowStarToggle(row)
    val oneAccount = targets.all { it.str("account_id") == first.str("account_id") }
    val spam = mail.selectionSpam(targets)
    val spamPaths = mail.spamPaths(first.str("account_id"))
    val account = first.str("account_id")
    LaunchedEffect(account) {
        if (!mail.api.demo && mail.spamPaths(account) == null) mail.getFolders(account)
    }
    fun copyText(label: String, value: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
        if (Build.VERSION.SDK_INT < 33) mail.show(tr("복사했습니다."))
    }
    val groups = mutableListOf<List<RowActionItem>>()
    fun group(block: MutableList<RowActionItem>.() -> Unit) {
        val items = mutableListOf<RowActionItem>().apply(block)
        if (items.isNotEmpty()) groups.add(items)
    }

    group {
        add(RowActionItem("open", tr("열기"), Icons.Outlined.Mail) { onOpen() })
        add(RowActionItem("detach", tr("새 창에서 열기"), Icons.AutoMirrored.Outlined.OpenInNew) { mail.detachRow(row) })
        add(RowActionItem("read", if (anyUnread) tr("읽음으로 표시") else tr("안 읽음으로 표시"),
            if (anyUnread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread) {
            mail.flag(listOf(row), "read", anyUnread, preserveSelection = true)
        })
        add(RowActionItem("star", if (anyUnstar) tr("별표 추가") else tr("별표 삭제"),
            if (anyUnstar) Icons.Outlined.StarOutline else Icons.Filled.Star) {
            mail.flag(listOf(row), "star", anyUnstar, preserveSelection = true)
        })
        if (single && onDone != null) {
            add(RowActionItem("gtdDone", tr("완료로 표시"), Icons.Outlined.Check, action = onDone))
        }
        if (showSelect) add(RowActionItem("select", tr("선택"), Icons.Outlined.SelectAll) {
            mail.selectOnlyRow(row)
        })
        if (showSelect && mail.selection.isNotEmpty()) {
            add(RowActionItem("clearSelection", tr("전체 선택 취소"), Icons.Outlined.Close) {
                mail.deselectAllRows()
            })
        }
    }
    group {
        add(RowActionItem("reply", tr("답장"), Icons.AutoMirrored.Outlined.Reply) {
            mail.composeReplyFromList(row, false)
        })
        add(RowActionItem("replyAll", tr("전체 답장"), Icons.AutoMirrored.Outlined.ReplyAll) {
            mail.composeReplyFromList(row, true)
        })
        add(RowActionItem("forward", tr("전달"), Icons.AutoMirrored.Outlined.Forward) {
            mail.composeForwardFromRow(row)
        })
        add(RowActionItem("forwardAsAttachment", tr("첨부 파일로 전달"), Icons.Outlined.AttachEmail) {
            mail.composeForwardAsAttachment(row)
        })
        if (!draft) add(RowActionItem("archive", tr("보관"), Icons.Outlined.Archive) {
            mail.change(listOf(row), "archive")
        })
        if (oneAccount) add(RowActionItem("move", tr("이동"), Icons.AutoMirrored.Outlined.DriveFileMove) {
            onDialog("move", targets)
        })
        if (row.snoozed) {
            add(RowActionItem("resnooze", tr("다시 알림 변경"), Icons.Outlined.Schedule) {
                onDialog("resnooze", listOf(row))
            })
            add(RowActionItem("unsnooze", tr("다시 알림 취소"), Icons.Outlined.AlarmOff) {
                mail.change(listOf(row), "unsnooze")
            })
        } else add(RowActionItem("snooze", tr("다시 알림"), Icons.Outlined.Schedule) {
            onDialog("snooze", listOf(row))
        })
        add(RowActionItem("delete", tr("삭제"), Icons.Outlined.Delete, danger = true) {
            onDialog("delete", targets)
        })
    }
    group {
        add(RowActionItem("tags", tr("태그 관리"), Icons.AutoMirrored.Outlined.Label) {
            onDialog("tags", listOf(row))
        })
        if (row.str("thread_id").isNotBlank()) {
            add(RowActionItem("thread", tr("대화 작업"), Icons.Outlined.Forum) { onDialog("thread", listOf(row)) })
        }
        if (spam.action == "ham" && spam.enabled) {
            add(RowActionItem("ham", tr("스팸 해제"), Icons.Outlined.Report) { onDialog("ham", targets) })
        } else if (!spamPaths.isNullOrEmpty() && spam.action == "spam" && spam.enabled) {
            add(RowActionItem("spam", tr("스팸 신고"), Icons.Outlined.Report) { onDialog("spam", targets) })
        }
        if (mail.categorizedFor(row.str("account_id"))) {
            add(RowActionItem("category", tr("분류 변경"), Icons.Outlined.Category) { onDialog("category", listOf(row)) })
            add(RowActionItem("sender", tr("이 발신자 자동 분류"), Icons.Outlined.FilterAlt) { onDialog("sender", listOf(row)) })
        }
        if (address.matches(directoryAddress) && !isOwnMail(row, mail.accounts, mail.folders)) {
            add(RowActionItem("block", tr("발신자 차단"), Icons.Outlined.Block) { onDialog("block", listOf(row)) })
        }
        if (address.isNotBlank()) {
            add(RowActionItem("rule", tr("발신자 기준 규칙 만들기"), Icons.AutoMirrored.Outlined.Rule) {
                mail.ruleSender = address
                mail.page = Page.RULES
            })
        }
        if (canShowUnsubscribeNotice(row, mail.unsubscribedLocally)) {
            add(RowActionItem("unsubscribe", tr("구독 취소"), Icons.Outlined.Unsubscribe) { onDialog("unsubscribe", listOf(row)) })
        }
        if (!mail.api.demo) {
            add(RowActionItem("explain", tr("스팸 판정 정보"), Icons.Outlined.Policy) { onDialog("explain", listOf(row)) })
        }
    }
    group {
        add(RowActionItem("headers", tr("메일 헤더"), Icons.Outlined.Info) { onDialog("headers", listOf(row)) })
        add(RowActionItem("saveEml", tr("원본 저장 (.eml)"), Icons.Outlined.Download) { onSaveEml() })
        add(RowActionItem("print", tr("인쇄 및 PDF 저장"), Icons.Outlined.Print) { onPrint() })
    }
    group {
        if (subject.isNotBlank()) {
            add(RowActionItem("findSubject", tr("같은 제목의 메일 찾기"), Icons.Outlined.Search) {
                mail.endRowSelection()
                mail.navigate(relatedMail(row.str("account_id"), "subject", subject))
            })
            add(RowActionItem("copySubject", tr("제목 복사"), Icons.Outlined.ContentCopy) {
                copyText(tr("제목"), subject)
            })
        }
        if (address.isNotBlank()) {
            add(RowActionItem("findSender", tr("이 사람이 보낸 메일 찾기"), Icons.Outlined.PersonSearch) {
                mail.endRowSelection()
                mail.navigate(relatedMail(row.str("account_id"), "from", address))
            })
            add(RowActionItem("copySender", tr("보낸 사람 주소 복사"), Icons.Outlined.ContentCopy) {
                copyText(tr("보낸 사람"), address)
            })
        }
        val api = mail.api as? HttpMailApi
        if (api != null) {
            add(RowActionItem("copyLink", tr("메일 링크 복사"), Icons.Outlined.Link) {
                copyText("MailFlow", messageLink(api.origin, row))
            })
        }
        add(RowActionItem("copyFolder", tr("폴더에 복사"), Icons.Outlined.ContentCopy) {
            onDialog("copy", listOf(row))
        })
    }
    groups.forEachIndexed { index, items ->
        items.forEach { item ->
            DropdownMenuItem(
                text = {
                    Text(item.label, color = if (item.danger) MaterialTheme.colorScheme.error else LocalContentColor.current)
                },
                leadingIcon = {
                    Icon(item.icon, null, tint = if (item.danger) MaterialTheme.colorScheme.error else LocalContentColor.current)
                },
                onClick = {
                    onDismiss()
                    item.action()
                }
            )
        }
        if (index < groups.lastIndex) HorizontalDivider()
    }
}

// ── Reader conversation card with per-message tools (RD-038 hook) ───────────

@Composable
internal fun ConversationMessageCard(
    mail: Mailbox,
    row: JSONObject,
    modifier: Modifier = Modifier,
    body: JSONObject? = null,
    expanded: Boolean = true,
    onToggle: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menuOpen by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var dialogRows by remember { mutableStateOf(emptyList<JSONObject>()) }
    var headersRow by remember { mutableStateOf<JSONObject?>(null) }
    val (_, saveEml) = attachmentSaveAction(mail.api, emptyList())
    val colors = MaterialTheme.colorScheme
    val selected = mail.current?.id == row.id
    fun openDialog(key: String, rows: List<JSONObject>) {
        if (key == "headers") headersRow = rows.firstOrNull()
        else { dialogRows = rows; dialog = key }
    }
    fun printRow() {
        scope.launch {
            try {
                val content = body ?: (mail.api.request("GET", "/mail/messages/${encode(row.id)}/body") as JSONObject)
                printMail(context, row, content, mail.api)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mail.show(e.userMessage())
            }
        }
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (selected) colors.secondaryContainer else colors.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { onToggle?.invoke() ?: mail.openInlineRow(row) }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(row.sender, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall, fontWeight = if (row.read) FontWeight.Medium else FontWeight.Bold)
                Text(messageDate(row.str("date"), clock = mail.prefs.str("timeFormat")),
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            if (expanded) {
                Text(row.subject, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (mail.prefs.optBoolean("showMessagePreviews", true)) {
                    val snippet = mail.rowSnippet(row)
                    if (snippet.isNotBlank()) Text(snippet, style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ mail.composeReplyFromList(row, false) }) {
                        Icon(Icons.AutoMirrored.Outlined.Reply, tr("답장"))
                    }
                    IconButton({ mail.composeReplyFromList(row, true) }) {
                        Icon(Icons.AutoMirrored.Outlined.ReplyAll, tr("전체 답장"))
                    }
                    IconButton({ mail.composeForwardFromRow(row) }) {
                        Icon(Icons.AutoMirrored.Outlined.Forward, tr("전달"))
                    }
                    IconButton({ mail.flag(listOf(row), "read", !row.read) }) {
                        Icon(if (row.read) Icons.Outlined.MarkEmailUnread else Icons.Outlined.MarkEmailRead,
                            if (row.read) tr("안 읽음으로 표시") else tr("읽음으로 표시"))
                    }
                    IconButton({ mail.flag(listOf(row), "star", rowStarToggle(row)) }) {
                        Icon(if (rowStarred(row)) Icons.Filled.Star else Icons.Outlined.StarOutline,
                            if (rowStarred(row)) tr("별표 삭제") else tr("별표 추가"),
                            tint = if (rowStarred(row)) colors.primary else colors.onSurfaceVariant)
                    }
                    Box {
                        IconButton({ menuOpen = true }) { Icon(Icons.Outlined.MoreVert, tr("메일 메뉴")) }
                        DropdownMenu(menuOpen, { menuOpen = false }) {
                            RowActionMenuItems(mail, row, listOf(row), inlineCard = true, showSelect = false,
                                onDialog = ::openDialog, onPrint = ::printRow,
                                onSaveEml = {
                                    val name = row.str("subject").ifBlank { tr("(제목 없음)") }.take(72)
                                    saveEml("/mail/messages/${encode(row.id)}/raw.eml", "$name.eml")
                                },
                                onOpen = { mail.openInlineRow(row) }, onDismiss = { menuOpen = false })
                        }
                    }
                }
                SpamAutoBadge(row)
            }
        }
    }
    if (dialog.isNotBlank() && dialogRows.isNotEmpty()) {
        MailActionDialog(mail, dialogRows, dialog) { dialog = ""; dialogRows = emptyList() }
    }
    headersRow?.let { RowHeadersDialog(mail, it) { headersRow = null } }
}
