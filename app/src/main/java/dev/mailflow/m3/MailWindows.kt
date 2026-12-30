package dev.mailflow.m3

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.roundToInt

internal const val DETACHED_WINDOW_MIN_WIDTH = 380f
internal const val DETACHED_WINDOW_MIN_HEIGHT = 280f
internal const val DETACHED_WINDOW_MAX_WIDTH = 660f
internal const val DETACHED_WINDOW_MAX_HEIGHT = 740f

internal data class DetachedWindowRect(val x: Float, val y: Float, val width: Float, val height: Float)

internal enum class WindowReadAction { NONE, IMMEDIATE, DELAY }

internal fun detachedWindowCascadeOffset(index: Int): Float = (((index % 6) + 6) % 6) * 28f

internal fun detachedWindowDefaultSize(availableWidth: Float, availableHeight: Float): Pair<Float, Float> =
    minOf(DETACHED_WINDOW_MAX_WIDTH, maxOf(360f, availableWidth - 80f)) to
        minOf(DETACHED_WINDOW_MAX_HEIGHT, maxOf(280f, availableHeight - 80f))

// Web store.openMessageWindow / FloatingWindow: centered with a cascade, clamped to the
// viewport, resizable down to 380x280 and never larger than the viewport.
internal fun detachedWindowGeometry(
    autoBounds: Boolean, cascadeIndex: Int, maximized: Boolean,
    availableWidth: Float, availableHeight: Float,
    storedX: Float, storedY: Float, storedWidth: Float, storedHeight: Float
): DetachedWindowRect {
    val maxW = availableWidth.coerceAtLeast(0f)
    val maxH = availableHeight.coerceAtLeast(0f)
    if (maximized) return DetachedWindowRect(0f, 0f, maxW, maxH)
    val minW = minOf(DETACHED_WINDOW_MIN_WIDTH, maxW)
    val minH = minOf(DETACHED_WINDOW_MIN_HEIGHT, maxH)
    if (autoBounds) {
        val (rawW, rawH) = detachedWindowDefaultSize(maxW, maxH)
        val w = rawW.coerceIn(minW, maxW)
        val h = rawH.coerceIn(minH, maxH)
        val cascade = detachedWindowCascadeOffset(cascadeIndex)
        val rawX = maxOf(12f, minOf(maxW - w - 12f, ((maxW - w) / 2f - 80f + cascade).roundToInt().toFloat()))
        val rawY = maxOf(12f, minOf(maxH - h - 12f, 72f + cascade))
        return DetachedWindowRect(
            x = rawX.coerceIn(0f, (maxW - w).coerceAtLeast(0f)),
            y = rawY.coerceIn(0f, (maxH - h).coerceAtLeast(0f)),
            width = w, height = h
        )
    }
    val w = storedWidth.coerceIn(minW, maxW)
    val h = storedHeight.coerceIn(minH, maxH)
    return DetachedWindowRect(
        x = storedX.coerceIn(0f, (maxW - w).coerceAtLeast(0f)),
        y = storedY.coerceIn(0f, (maxH - h).coerceAtLeast(0f)),
        width = w, height = h
    )
}

// Web markMessageReadOnOpen: manual leaves it unread; delay waits the configured time;
// read rows with no unread thread siblings are left alone.
internal fun windowReadAction(prefs: JSONObject, row: JSONObject, threadRow: Boolean): WindowReadAction {
    val behavior = prefs.str("markReadBehavior").ifBlank { "immediate" }
    if (behavior == "manual") return WindowReadAction.NONE
    val read = row.optBoolean("is_read")
    val unread = row.optInt("unread_count", if (read) 0 else 1)
    val othersUnread = threadRow && unread > if (read) 0 else 1
    if (read && !othersUnread) return WindowReadAction.NONE
    return if (behavior == "delay") WindowReadAction.DELAY else WindowReadAction.IMMEDIATE
}

// While a detached body is still loading (or failed) the window's message actions that
// need the body stay disabled: reply, reply all, forward, reply-all-from-selection and print.
internal fun windowShortcutBlockedWhileLoading(name: String, bodyAvailable: Boolean): Boolean =
    !bodyAvailable && name in setOf(
        "reply", "replyAll", "forward", "replyAllFromSelection", "printMessage"
    )

/** The body is already available from the reader. Never put a window's content in saved state. */
internal class ReadingWindow(message: JSONObject, initialBody: JSONObject?) {
    companion object {
        private var cascadeCounter = 0
        private fun nextCascade(): Float = (cascadeCounter++ % 6) * 28f
    }

    val cascade: Float = nextCascade()
    var message by mutableStateOf(message)
    var body by mutableStateOf<JSONObject?>(initialBody)
    var bodyLoading by mutableStateOf(false)
    var bodyError by mutableStateOf("")
    internal var bodyRequest by mutableIntStateOf(0)
    internal var bodyJob: Job? = null
    var minimized by mutableStateOf(false)
    var maximized by mutableStateOf(false)
    var autoBounds by mutableStateOf(true)
    internal var readMarked = false
    internal var readJob: Job? = null
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)
    var width by mutableFloatStateOf(DETACHED_WINDOW_MAX_WIDTH)
    var height by mutableFloatStateOf(DETACHED_WINDOW_MAX_HEIGHT)
}

// Opens a detached window immediately with a loading state and fetches the body without
// disturbing the main list selection. Re-opening an existing message focuses that window.
fun Mailbox.openDetachedRow(row: JSONObject) {
    val id = row.id
    if (id.isBlank()) return
    val existing = windows.firstOrNull { it.message.id == id }
    if (existing != null) {
        bringForward(existing)
        return
    }
    val source = ownMessageRow(row)
    val win = ReadingWindow(source, null)
    windows.add(win)
    loadDetachedBody(win)
}

internal fun Mailbox.loadDetachedBody(win: ReadingWindow) {
    val id = win.message.id
    if (id.isBlank()) {
        win.bodyError = tr("본문을 불러올 수 없습니다")
        return
    }
    val token = ++win.bodyRequest
    win.bodyJob?.cancel()
    win.bodyLoading = true
    win.bodyError = ""
    win.bodyJob = scope.launch {
        try {
            val content = api.request("GET", "/mail/messages/${encode(id)}/body") as? JSONObject
                ?: error(tr("본문을 불러올 수 없습니다"))
            if (win.bodyRequest != token) return@launch
            win.body = content
            win.bodyError = ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (win.bodyRequest == token) {
                win.bodyError = e.userMessage().ifBlank { tr("본문을 불러올 수 없습니다") }
            }
        } finally {
            if (win.bodyRequest == token) win.bodyLoading = false
        }
    }
}

internal fun Mailbox.retryDetachedBody(win: ReadingWindow) = loadDetachedBody(win)

internal fun Mailbox.closeDetachedWindow(win: ReadingWindow) {
    win.bodyRequest++
    win.bodyJob?.cancel()
    win.bodyJob = null
    win.bodyLoading = false
    win.readJob?.cancel()
    win.readJob = null
    windows.remove(win)
}

@Composable
internal fun MailWorkspace(mail: Mailbox, onLock: () -> Unit, onLogout: () -> Unit) {
    val gtdHover = remember(mail) { GtdHoverState() }
    val gtdSidebarHover = remember(mail) { GtdHoverState() }
    val sidebar = remember(mail) {
        MailRightSidebar(mail) { onCollapse ->
            CompositionLocalProvider(LocalGtdHover provides gtdSidebarHover) {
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
    }
    val editorShelf = mail.editors.isNotEmpty()
    val minimizedWindows = mail.windows.filter { it.minimized }
    CompositionLocalProvider(
        LocalRightSidebar provides sidebar,
        LocalGtdHover provides gtdHover,
        LocalGtdSidebarHover provides gtdSidebarHover
    ) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().statusBarsPadding()) {
                RowMenuHost(mail) { MailScreen(mail, onLock, onLogout) }
                if (editorShelf) Row(Modifier.align(Alignment.BottomEnd).navigationBarsPadding()
                    .padding(end = 12.dp, start = 12.dp, bottom = if (minimizedWindows.isEmpty()) 0.dp else 56.dp)
                    .displayCutoutPadding().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    mail.editors.forEach { seed ->
                        val title = (seed.recovered ?: seed).session?.form?.subject.orEmpty().ifBlank { tr("새 메일") }
                        InputChip(false, { mail.restoreEditor(seed) }, {
                            Text(title, Modifier.widthIn(max = 188.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }, leadingIcon = { Icon(Icons.Outlined.Edit, tr("계속 작성"), Modifier.size(18.dp)) })
                    }
                }
            }
            if (minimizedWindows.isNotEmpty()) {
                Row(
                    Modifier.align(Alignment.BottomStart).padding(12.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    minimizedWindows.forEach { win -> key(win) { MinimizedWindowChip(mail, win) } }
                }
            }
            val open = mail.windows.filterNot { it.minimized }
            val front = open.lastOrNull()
            BackHandler(front != null) { if (front != null) mail.closeDetachedWindow(front) }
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
private fun MinimizedWindowChip(mail: Mailbox, win: ReadingWindow) {
    val colors = MaterialTheme.colorScheme
    val accent = shellAccountColor(win.message.str("account_color")) ?: colors.primary
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = colors.surfaceContainerHigh,
        contentColor = colors.onSurface,
        tonalElevation = 2.dp,
        shadowElevation = 2.dp
    ) {
        Row(
            Modifier.heightIn(min = 34.dp).clickable { mail.bringForward(win) }
                .padding(start = 10.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(Modifier.size(8.dp).background(accent, CircleShape))
            Text(
                win.message.str("subject").trim().ifBlank { tr("(제목 없음)") },
                Modifier.widthIn(max = 180.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium
            )
            IconButton({ mail.closeDetachedWindow(win) }, Modifier.size(28.dp)) {
                Icon(Icons.Outlined.Close, tr("닫기"), Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun DetachedBodyLoading() {
    Column(
        Modifier.fillMaxSize().padding(24.dp).semantics { contentDescription = tr("불러오는 중…") },
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        listOf(.62f, .88f, .75f, .5f, .82f, .68f, .9f, .58f).forEach { fraction ->
            Box(
                Modifier.fillMaxWidth(fraction).height(13.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(4.dp))
            )
        }
    }
}

@Composable
private fun ReadingFrame(mail: Mailbox, win: ReadingWindow, availableWidth: Float, availableHeight: Float,
                         desktop: Boolean, active: Boolean) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val full = win.maximized || !desktop
    val rect = detachedWindowGeometry(
        win.autoBounds, win.cascade.toInt() / 28, full,
        availableWidth, availableHeight, win.x, win.y, win.width, win.height
    )
    val w = rect.width
    val h = rect.height
    val x = rect.x
    val y = rect.y
    val latestWidth by rememberUpdatedState(w)
    val latestHeight by rememberUpdatedState(h)
    val latestX by rememberUpdatedState(x)
    val latestY by rememberUpdatedState(y)
    val msg = win.message
    val draft = mail.isDraft(msg)
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    val loadedBody = win.body
    val bodyReady = loadedBody != null
    DisposableEffect(win) {
        onDispose {
            if (win !in mail.windows) {
                win.bodyRequest++
                win.bodyJob?.cancel()
                win.bodyJob = null
                win.readJob?.cancel()
                win.readJob = null
            }
        }
    }
    LaunchedEffect(win) {
        if (!win.readMarked) {
            win.readMarked = true
            when (windowReadAction(mail.prefs, win.message, mail.isThreadRow(win.message))) {
                WindowReadAction.IMMEDIATE -> mail.flag(listOf(win.message), "read", true, automatic = true)
                WindowReadAction.DELAY -> {
                    win.readJob?.cancel()
                    win.readJob = mail.scope.launch {
                        delay(mail.prefs.optInt("markReadDelay", 1).coerceIn(1, 10) * 1000L)
                        val current = win.message
                        if (win in mail.windows && !current.optBoolean("is_read")) {
                            mail.flag(listOf(current), "read", true, automatic = true)
                        }
                    }
                }
                WindowReadAction.NONE -> {}
            }
        }
    }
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
                    if (!full) detectDragGestures(
                        onDragStart = {
                            win.autoBounds = false
                            win.x = latestX
                            win.y = latestY
                        }
                    ) { change, delta ->
                        change.consume()
                        win.x = (win.x + delta.x / density).coerceIn(0f, (availableWidth - latestWidth).coerceAtLeast(0f))
                        win.y = (win.y + delta.y / density).coerceIn(0f, (availableHeight - latestHeight).coerceAtLeast(0f))
                    }
                }, verticalAlignment = Alignment.CenterVertically) {
                    if (!full) Icon(Icons.Outlined.DragIndicator, null)
                    Text(msg.str("subject").trim().ifBlank { tr("(제목 없음)") },
                        style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                BarIcon(Icons.Outlined.Remove, tr("최소화")) { win.minimized = true }
                if (desktop) BarIcon(if (full) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen,
                    if (full) tr("축소") else tr("확대")) { win.maximized = !win.maximized }
                BarIcon(Icons.Outlined.Close, tr("닫기")) { mail.closeDetachedWindow(win) }
            }
            Surface(Modifier.weight(1f).fillMaxWidth(), shape = MaterialTheme.shapes.large) {
                if (loadedBody == null) {
                    if (win.bodyError.isNotBlank()) {
                        StatusPanel(
                            Icons.Outlined.CloudOff,
                            tr("본문을 불러올 수 없습니다"),
                            win.bodyError,
                            tr("다시 시도")
                        ) { mail.retryDetachedBody(win) }
                    } else {
                        DetachedBodyLoading()
                    }
                } else {
                    MessageContent(mail.api, msg, loadedBody, { mail.compose(to = it) },
                        onStar = { mail.flag(listOf(msg), "star", !msg.starred) }, mail = mail,
                        onSubjectResolved = { mail.applyResolvedSubject(win.message.id, it) })
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (draft) {
                    BarIcon(Icons.Outlined.Edit, tr("임시 메일 편집"), bodyReady) {
                        loadedBody?.let { mail.compose("draft", source = msg, content = it) }
                    }
                } else {
                    BarIcon(Icons.AutoMirrored.Outlined.Reply, tr("답장"), bodyReady) {
                        loadedBody?.let { mail.compose("reply", source = msg, content = it) }
                    }
                    BarIcon(Icons.AutoMirrored.Outlined.ReplyAll, tr("전체 답장"), bodyReady) {
                        loadedBody?.let { mail.compose("replyAll", source = msg, content = it) }
                    }
                    BarIcon(Icons.AutoMirrored.Outlined.Forward, tr("전달"), bodyReady) {
                        loadedBody?.let { mail.compose("forward", source = msg, content = it) }
                    }
                }
                BarIcon(Icons.Outlined.Archive, tr("보관"), !mail.mutating) {
                    mail.closeDetachedWindow(win)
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
                        DropdownMenuItem(
                            text = { Text(tr("메일 인쇄")) },
                            leadingIcon = { Icon(Icons.Outlined.Print, null) },
                            enabled = bodyReady,
                            onClick = {
                                menu = false
                                loadedBody?.let { body ->
                                    runCatching { printMail(context, msg, body, mail.api) }
                                        .onFailure { mail.show(tr("인쇄 서비스를 열 수 없습니다.")) }
                                }
                            }
                        )
                        DropdownMenuItem(text = { Text(if (msg.read) tr("안 읽음으로 표시") else tr("읽음으로 표시")) },
                            leadingIcon = { Icon(if (msg.read) Icons.Outlined.MarkEmailUnread else Icons.Outlined.MarkEmailRead, null) },
                            onClick = {
                                menu = false
                                if (msg.read) {
                                    win.readJob?.cancel()
                                    win.readJob = null
                                }
                                mail.flag(listOf(msg), "read", !msg.read)
                            })
                    }
                }
                BarIcon(Icons.AutoMirrored.Outlined.OpenInNew, tr("메일 열기")) {
                    mail.closeDetachedWindow(win)
                    mail.open(msg)
                }
                Spacer(Modifier.weight(1f))
                if (!full) Icon(Icons.Outlined.OpenInFull, tr("크기 조절"),
                    Modifier.size(48.dp).pointerInput(availableWidth, availableHeight) {
                        detectDragGestures(
                            onDragStart = {
                                win.autoBounds = false
                                win.x = latestX
                                win.y = latestY
                                win.width = latestWidth
                                win.height = latestHeight
                            }
                        ) { change, delta ->
                            change.consume()
                            val maxW = (availableWidth - win.x - 4f).coerceAtLeast(0f)
                            val minW = minOf(DETACHED_WINDOW_MIN_WIDTH, maxW)
                            val maxH = (availableHeight - win.y - 4f).coerceAtLeast(0f)
                            val minH = minOf(DETACHED_WINDOW_MIN_HEIGHT, maxH)
                            win.width = (win.width + delta.x / density).coerceIn(minW, maxW)
                            win.height = (win.height + delta.y / density).coerceIn(minH, maxH)
                        }
                    }.padding(14.dp))
            }
        }
    }
    when (dialog) {
        "delete", "spam", "ham" -> WindowActionConfirm(mail, win, listOf(msg), dialog) { dialog = "" }
        "move" -> MailFolderDialog(mail, listOf(msg), "move", { dialog = "" }) { path ->
            mail.closeDetachedWindow(win)
            mail.change(listOf(msg), "move", path)
            dialog = ""
        }
        "tags", "unsubscribe" -> MailActionDialog(mail, listOf(msg), dialog) { dialog = "" }
    }
}
