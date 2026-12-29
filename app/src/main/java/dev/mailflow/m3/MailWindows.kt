package dev.mailflow.m3

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

/** The body is already available from the reader. Never put a window's content in saved state. */
internal class ReadingWindow(message: JSONObject, val body: JSONObject) {
    var message by mutableStateOf(message)
    var minimized by mutableStateOf(false)
    var maximized by mutableStateOf(false)
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)
    var width by mutableFloatStateOf(510f)
    var height by mutableFloatStateOf(640f)
}

@Composable
internal fun MailWorkspace(mail: Mailbox, onLock: () -> Unit, onLogout: () -> Unit) {
    val sidebar = remember(mail) {
        MailRightSidebar(mail) { onCollapse ->
            GtdDesktopPanel(
                mail,
                Modifier.fillMaxSize(),
                hooks = GtdPanelHooks(
                    onOpenInbox = { mail.navigate(MailQuery()) },
                    onOpenFullList = { _ -> mail.page = Page.GTD },
                    onCollapse = onCollapse
                )
            )
        }
    }
    val gtdHover = remember(mail) { GtdHoverState() }
    val shelf = mail.editors.isNotEmpty() || mail.windows.any { it.minimized }
    CompositionLocalProvider(LocalRightSidebar provides sidebar, LocalGtdHover provides gtdHover) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                if (shelf) Row(Modifier.fillMaxWidth().displayCutoutPadding().horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    mail.editors.forEach { seed ->
                        val title = (seed.recovered ?: seed).session?.form?.subject.orEmpty().ifBlank { tr("새 메일") }
                        InputChip(false, { mail.restoreEditor(seed) }, {
                            Text(title, Modifier.widthIn(max = 188.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }, leadingIcon = { Icon(Icons.Outlined.Edit, tr("계속 작성"), Modifier.size(18.dp)) })
                    }
                    mail.windows.filter { it.minimized }.forEach { win ->
                        InputChip(
                            selected = false,
                            onClick = { mail.bringForward(win) },
                            label = {
                                Text(win.message.subject, Modifier.widthIn(max = 168.dp), maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                            },
                            leadingIcon = { Icon(Icons.Outlined.Drafts, tr("메일 열기"), Modifier.size(18.dp)) },
                            trailingIcon = {
                                IconButton({ mail.windows.remove(win) }, Modifier.size(28.dp)) {
                                    Icon(Icons.Outlined.Close, tr("닫기"), Modifier.size(16.dp))
                                }
                            }
                        )
                    }
                }
                Box(Modifier.weight(1f)) { MailScreen(mail, onLock, onLogout) }
            }
            val open = mail.windows.filterNot { it.minimized }
            val front = open.lastOrNull()
            BackHandler(front != null) { if (front != null) mail.windows.remove(front) }
            if (front != null) BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                val desktop = maxWidth >= 700.dp && maxHeight >= 420.dp
                val visible = if (desktop) open else listOf(front)
                visible.forEach { win ->
                    key(win) {
                        ReadingFrame(mail, win, maxWidth.value, maxHeight.value, desktop, front === win)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadingFrame(mail: Mailbox, win: ReadingWindow, availableWidth: Float, availableHeight: Float,
                         desktop: Boolean, active: Boolean) {
    val density = LocalDensity.current.density
    val full = win.maximized || !desktop
    val w = if (full) availableWidth else win.width.coerceIn(348f, availableWidth)
    val h = if (full) availableHeight else win.height.coerceIn(360f, availableHeight)
    val x = if (full) 0f else win.x.coerceIn(0f, availableWidth - w)
    val y = if (full) 0f else win.y.coerceIn(0f, availableHeight - h)
    val latestWidth by rememberUpdatedState(w)
    val latestHeight by rememberUpdatedState(h)
    val latestX by rememberUpdatedState(x)
    val latestY by rememberUpdatedState(y)
    val msg = win.message
    val draft = mail.isDraft(msg)
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    Surface(Modifier.offset(x.dp, y.dp).size(w.dp, h.dp)
        .pointerInput(win) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.any { it.pressed && !it.previousPressed }) mail.bringForward(win)
                }
            }
        },
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = if (active) 8.dp else 1.dp,
        shape = if (full) androidx.compose.ui.graphics.RectangleShape else MaterialTheme.shapes.extraLarge) {
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 48.dp).pointerInput(full, availableWidth, availableHeight) {
                    if (!full) detectDragGestures { change, delta ->
                        change.consume()
                        win.x = (latestX + delta.x / density).coerceIn(0f, availableWidth - latestWidth)
                        win.y = (latestY + delta.y / density).coerceIn(0f, availableHeight - latestHeight)
                    }
                }, verticalAlignment = Alignment.CenterVertically) {
                    if (!full) Icon(Icons.Outlined.DragIndicator, null)
                    Text(msg.subject, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                BarIcon(Icons.Outlined.Remove, tr("최소화")) { win.minimized = true }
                if (desktop) BarIcon(if (full) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen,
                    if (full) tr("축소") else tr("확대")) { win.maximized = !win.maximized }
                BarIcon(Icons.Outlined.Close, tr("닫기")) { mail.windows.remove(win) }
            }
            Surface(Modifier.weight(1f).fillMaxWidth(), shape = MaterialTheme.shapes.large) {
                MessageContent(mail.api, msg, win.body, { mail.compose(to = it) },
                    onStar = { mail.flag(listOf(msg), "star", !msg.starred) }, mail = mail,
                    onSubjectResolved = { mail.applyResolvedSubject(win.message.id, it) })
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (draft) {
                    BarIcon(Icons.Outlined.Edit, tr("임시 메일 편집")) { mail.compose("draft", source = msg, content = win.body) }
                } else {
                    BarIcon(Icons.AutoMirrored.Outlined.Reply, tr("답장")) { mail.compose("reply", source = msg, content = win.body) }
                    BarIcon(Icons.AutoMirrored.Outlined.ReplyAll, tr("전체 답장")) { mail.compose("replyAll", source = msg, content = win.body) }
                    BarIcon(Icons.AutoMirrored.Outlined.Forward, tr("전달")) { mail.compose("forward", source = msg, content = win.body) }
                }
                BarIcon(Icons.Outlined.Archive, tr("보관"), !mail.mutating) {
                    mail.windows.remove(win)
                    mail.change(listOf(msg), "archive")
                }
                Box {
                    BarIcon(Icons.Outlined.MoreVert, tr("메일 정리"), !mail.mutating) { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text(tr("이동")) }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.DriveFileMove, null) },
                            onClick = { menu = false; dialog = "move" })
                        DropdownMenuItem(text = { Text(tr("삭제")) }, leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                            onClick = { menu = false; dialog = "delete" })
                        val junk = msg.str("folder").lowercase() in setOf("junk", "spam", "junk e-mail")
                        DropdownMenuItem(text = { Text(if (junk) tr("스팸 해제") else tr("스팸 신고")) },
                            leadingIcon = { Icon(Icons.Outlined.Report, null) },
                            onClick = { menu = false; dialog = if (junk) "ham" else "spam" })
                        DropdownMenuItem(text = { Text(tr("태그 관리")) }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Label, null) },
                            onClick = { menu = false; dialog = "tags" })
                        if (msg.str("list_unsubscribe").isNotBlank()) {
                            DropdownMenuItem(text = { Text(tr("구독 취소")) }, leadingIcon = { Icon(Icons.Outlined.Unsubscribe, null) },
                                onClick = { menu = false; dialog = "unsubscribe" })
                        }
                        DropdownMenuItem(text = { Text(if (msg.read) tr("안 읽음으로 표시") else tr("읽음으로 표시")) },
                            leadingIcon = { Icon(if (msg.read) Icons.Outlined.MarkEmailUnread else Icons.Outlined.MarkEmailRead, null) },
                            onClick = {
                                menu = false
                                mail.flag(listOf(msg), "read", !msg.read)
                            })
                    }
                }
                BarIcon(Icons.AutoMirrored.Outlined.OpenInNew, tr("메일 열기")) {
                    mail.windows.remove(win)
                    mail.open(msg)
                }
                Spacer(Modifier.weight(1f))
                if (!full) Icon(Icons.Outlined.OpenInFull, tr("크기 조절"),
                    Modifier.size(48.dp).pointerInput(availableWidth, availableHeight) {
                        detectDragGestures { change, delta ->
                            change.consume()
                            win.width = (latestWidth + delta.x / density).coerceIn(348f, availableWidth - latestX)
                            win.height = (latestHeight + delta.y / density).coerceIn(360f, availableHeight - latestY)
                        }
                    }.padding(14.dp))
            }
        }
    }
    when (dialog) {
        "delete", "spam", "ham" -> WindowActionConfirm(mail, win, listOf(msg), dialog) { dialog = "" }
        "move" -> MailFolderDialog(mail, listOf(msg), "move", { dialog = "" }) { path ->
            mail.windows.remove(win)
            mail.change(listOf(msg), "move", path)
            dialog = ""
        }
        "tags", "unsubscribe" -> MailActionDialog(mail, listOf(msg), dialog) { dialog = "" }
    }
}
