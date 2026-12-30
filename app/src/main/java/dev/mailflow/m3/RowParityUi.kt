package dev.mailflow.m3

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

// ── Pointer tracking for desktop click modifiers, right-click and double-click ──────────────

@Stable
internal class RowPointer {
    var coordinates: LayoutCoordinates? = null
    var press: Offset? = null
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
                    pointer.press = change.position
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

internal fun rowHeaderIdentity(name: String, email: String): String = when {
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

private val rowSubmenus = setOf("find", "move", "copy", "snooze", "resnooze", "category", "tags", "gtd", "headers")

private data class RowActionItem(
    val key: String,
    val label: String,
    val icon: ImageVector,
    val danger: Boolean = false,
    val action: (() -> Unit)? = null,
)

@Composable
internal fun RowActionMenuItems(
    mail: Mailbox,
    row: JSONObject,
    targets: (String) -> List<JSONObject>,
    inlineCard: Boolean,
    mobile: Boolean,
    onNavigate: (String) -> Unit,
    onPrint: () -> Unit,
    onSaveEml: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val address = row.str("from_email").trim()
    val subject = row.str("subject").trim()
    val unread = rowUnread(row, mail.threaded)
    val addStar = rowStarToggle(row)
    val account = row.str("account_id")
    val bulk = targets("move")
    val oneAccount = bulk.all { it.str("account_id") == account }
    val spam = mail.selectionSpam(bulk)
    val spamPaths = mail.spamPaths(account)
    val gtd = mail.rowGtdEnabled(row)
    val showSelect = !inlineCard
    val accounts = bulk.map { it.str("account_id") }.distinct()
    LaunchedEffect(accounts) {
        if (!mail.api.demo) accounts.filter { it.isNotBlank() && mail.spamPaths(it) == null }.forEach(mail::getFolders)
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
        add(RowActionItem("open", tr("열기"), Icons.Outlined.Mail) {
            if (inlineCard) mail.openInlineRow(row) else mail.openRow(row)
        })
        if (!mobile) add(RowActionItem("detach", tr("새 창에서 열기"), Icons.AutoMirrored.Outlined.OpenInNew) { mail.detachRow(row) })
        add(RowActionItem("read", if (unread) tr("읽음으로 표시") else tr("안 읽음으로 표시"),
            if (unread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread) {
            mail.flag(targets("read"), "read", unread, preserveSelection = true)
        })
        add(RowActionItem("star", if (addStar) tr("별표 추가") else tr("별표 삭제"),
            if (addStar) Icons.Outlined.StarOutline else Icons.Filled.Star) {
            mail.flag(targets("star"), "star", addStar, preserveSelection = true)
        })
        if (!inlineCard && gtd && !mail.rowSelectionActive() && !mail.mutating) {
            add(RowActionItem("gtdDone", tr("완료로 표시"), Icons.Outlined.Check) { mail.completeRowGtd(row) })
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
    if (account.isNotBlank() && (subject.isNotBlank() || address.isNotBlank())) group {
        add(RowActionItem("find", tr("메일 검색"), Icons.Outlined.Search))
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
        if (oneAccount) add(RowActionItem("move", tr("이동"), Icons.AutoMirrored.Outlined.DriveFileMove))
        if (!mail.isDraft(row)) add(RowActionItem("archive", tr("보관"), Icons.Outlined.Archive) {
            mail.change(targets("archive"), "archive")
        })
        if (row.snoozed) {
            add(RowActionItem("resnooze", tr("다시 알림 변경"), Icons.Outlined.Schedule))
            add(RowActionItem("unsnooze", tr("다시 알림 취소"), Icons.Outlined.AlarmOff) {
                mail.change(listOf(row), "unsnooze")
            })
        } else add(RowActionItem("snooze", tr("다시 알림"), Icons.Outlined.Schedule))
    }
    group {
        add(RowActionItem("tags", tr("태그 관리"), Icons.AutoMirrored.Outlined.Label))
        if (row.str("thread_id").isNotBlank()) {
            add(RowActionItem("thread", tr("대화 작업"), Icons.Outlined.Forum))
        }
        if (spam.action == "ham" && spam.enabled) {
            add(RowActionItem("ham", tr("스팸 해제"), Icons.Outlined.Report))
        } else if (!spamPaths.isNullOrEmpty() && spam.action == "spam" && spam.enabled) {
            add(RowActionItem("spam", tr("스팸 신고"), Icons.Outlined.Report))
        }
        if (mail.categorizedFor(account)) {
            add(RowActionItem("category", tr("분류 변경"), Icons.Outlined.Category))
        }
        if (gtd) add(RowActionItem("gtd", tr("업무 정리"), Icons.Outlined.TaskAlt))
        if (address.matches(directoryAddress) && !isOwnMail(row, mail.accounts, mail.folders)) {
            add(RowActionItem("block", tr("발신자 차단"), Icons.Outlined.Block))
        }
        if (address.isNotBlank()) {
            add(RowActionItem("rule", tr("발신자 기준 규칙 만들기"), Icons.AutoMirrored.Outlined.Rule) {
                GtdRulePrefill.remember(address, row.str("from_name"))
                mail.ruleSender = address
                mail.page = Page.RULES
            })
        }
        if (canShowUnsubscribeNotice(row, mail.unsubscribedLocally)) {
            add(RowActionItem("unsubscribe", tr("구독 취소"), Icons.Outlined.Unsubscribe))
        }
        if (!mail.api.demo) {
            add(RowActionItem("explain", tr("스팸 판정 정보"), Icons.Outlined.Policy))
        }
    }
    group {
        add(RowActionItem("headers", tr("메일 헤더"), Icons.Outlined.Info))
        add(RowActionItem("saveEml", tr("원본 저장 (.eml)"), Icons.Outlined.Download) { onSaveEml() })
        add(RowActionItem("print", tr("인쇄 및 PDF 저장"), Icons.Outlined.Print) { onPrint() })
    }
    group {
        if (subject.isNotBlank()) {
            add(RowActionItem("copySubject", tr("제목 복사"), Icons.Outlined.ContentCopy) {
                copyText(tr("제목"), subject)
            })
        }
        if (address.isNotBlank()) {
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
        add(RowActionItem("copyFolder", tr("폴더에 복사"), Icons.Outlined.ContentCopy))
    }
    group {
        add(RowActionItem("delete", tr("삭제"), Icons.Outlined.Delete, danger = true))
    }
    groups.forEachIndexed { index, items ->
        items.forEach { item ->
            val submenu = item.key in rowSubmenus
            DropdownMenuItem(
                modifier = Modifier.onPreviewKeyEvent { event ->
                    if (submenu && event.key == Key.DirectionRight) {
                        if (event.type == KeyEventType.KeyUp) onNavigate(item.key)
                        true
                    } else false
                },
                text = {
                    Text(item.label, color = if (item.danger) MaterialTheme.colorScheme.error else LocalContentColor.current)
                },
                leadingIcon = {
                    Icon(item.icon, null, tint = if (item.danger) MaterialTheme.colorScheme.error else LocalContentColor.current)
                },
                trailingIcon = if (submenu) {
                    { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null) }
                } else null,
                onClick = {
                    if (item.action == null) onNavigate(item.key)
                    else {
                        onDismiss()
                        item.action()
                    }
                }
            )
        }
        if (index < groups.lastIndex) HorizontalDivider()
    }
}

@Composable
internal fun RowSearchItems(mail: Mailbox, row: JSONObject, close: () -> Unit) {
    val address = row.str("from_email").trim()
    val subject = row.str("subject").trim()
    fun search(field: String, term: String) {
        close()
        mail.endRowSelection()
        mail.navigate(relatedMail(row.str("account_id"), field, term))
    }
    if (address.isNotBlank()) DropdownMenuItem(
        text = { Text(tr("이 사람이 보낸 메일 찾기")) },
        leadingIcon = { Icon(Icons.Outlined.PersonSearch, null) },
        onClick = { search("from", address) })
    if (subject.isNotBlank()) DropdownMenuItem(
        text = { Text(tr("같은 제목의 메일 찾기")) },
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        onClick = { search("subject", subject) })
}

internal fun Mailbox.rowGtdEnabled(row: JSONObject): Boolean =
    pluginActive("gtd") && accounts.any { it.id == row.str("account_id") && it.gtdActive }

internal fun Mailbox.completeRowGtd(row: JSONObject) {
    if (rowSelectionActive() || mutating || GtdInboxDone.contains(row.id) || !rowGtdEnabled(row)) return
    val next = if (current?.id == row.id)
        nextRowAfterRemoval(messages, row.id, setOf(row.id), prefs.str("afterRemove")) else null
    scope.launch {
        val outcome = gtdCompleteInboxRow(this@completeRowGtd, row, next)
        show(if (outcome.ok) outcome.notices.joinToString("\n") else outcome.error)
    }
}

@Composable
internal fun RowGtdItems(mail: Mailbox, row: JSONObject, close: () -> Unit) {
    val account = row.str("account_id")
    if (!mail.rowGtdEnabled(row)) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val indexed = mail.gtdIndex.labels[row.id]
    var resolved by remember(row.id) { mutableStateOf<List<String>>(emptyList()) }
    var remove by remember(row.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(row.id, indexed, mail.gtdRevision) {
        if (indexed != null) return@LaunchedEffect
        try {
            val result = mail.api.request("POST", "/gtd/metadata",
                json("accountId" to account, "messageIds" to JSONArray().put(row.id))) as JSONObject
            resolved = gtdMetadataFor(result, row.id)?.states.orEmpty()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { mail.show(gtdErrorText(e)) }
    }
    val states = indexed ?: resolved
    gtdNames.forEach { (id, title) ->
        DropdownMenuItem(text = { Text(title) }, enabled = !mail.mutating, onClick = {
            close()
            GtdOpenTracker.cancelAutoReadFor(row)
            mail.scope.launch {
                val result = gtdClassifyMany(mail, listOf(row), id)
                val notice = gtdBulkNotice(result, title)
                if (notice == null) mail.show(tr("라벨을 적용할 수 없습니다."))
                else if (!gtdBulkUndoable(result)) mail.show(notice)
                else {
                    mail.snackbar.currentSnackbarData?.dismiss()
                    val response = mail.snackbar.showSnackbar(notice, tr("실행 취소"), duration = SnackbarDuration.Long)
                    if (response == SnackbarResult.ActionPerformed && !gtdUndoMany(mail, result.undoTokens)) {
                        mail.show(tr("라벨을 실행취소할 수 없습니다."))
                    }
                }
            }
        })
    }
    if (states.isNotEmpty()) HorizontalDivider()
    states.distinct().filter { it in gtdNames }.forEach { id ->
        DropdownMenuItem(text = { Text(tr("{1}에서 제거", gtdNames.getValue(id))) },
            leadingIcon = { Icon(Icons.Outlined.Remove, null) }, enabled = !mail.mutating, onClick = { remove = id })
    }
    remove?.takeIf { it in states }?.let { id ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text(tr("분류를 해제할까요?")) },
            text = { Text(tr("해당 GTD 폴더에서 이 메일의 사본을 삭제합니다.")) },
            confirmButton = {
                TextButton({
                    close()
                    GtdOpenTracker.cancelAutoReadFor(row)
                    mail.scope.launch {
                        try {
                            val response = mail.api.request("DELETE", "/gtd/classify",
                                json("messageId" to row.id, "state" to id)) as JSONObject
                            val removed = response.optBoolean("removed")
                            if (removed && response.str("folder") == row.str("folder") && mail.current?.id == row.id) {
                                mail.closeMessage()
                            }
                            mail.refresh()
                            mail.gtdIndex.reload(mail)
                            GtdOpenTracker.revision++
                            mail.show(if (removed) tr("분류를 해제했습니다.") else tr("이미 해제된 분류입니다."))
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { mail.show(gtdErrorText(e)) }
                    }
                }, enabled = !mail.mutating) { Text(tr("확인")) }
            },
            dismissButton = { TextButton({ remove = null }) { Text(tr("취소")) } })
    }
}
