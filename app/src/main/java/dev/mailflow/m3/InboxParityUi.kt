@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

// ── Drag state shared by the fixed folder pane and message list ─────────────

internal data class InboxDropTarget(
    val accountId: String, val path: String, val rect: Rect, val favorite: Boolean = false
)

@Stable
internal class InboxDragController {
    var rows by mutableStateOf<List<JSONObject>>(emptyList())
        private set
    var pointer by mutableStateOf(Offset.Unspecified)
        private set
    var active by mutableStateOf(false)
        private set
    private val targets = mutableStateMapOf<Triple<String, String, Boolean>, InboxDropTarget>()

    val hovered: InboxDropTarget?
        get() = if (!active || pointer == Offset.Unspecified) null
        else targets.values.lastOrNull { it.rect.contains(pointer) }

    fun start(rows: List<JSONObject>, position: Offset) {
        if (rows.isEmpty()) return
        this.rows = rows
        pointer = position
        active = true
    }

    fun move(position: Offset) {
        if (active) pointer = position
    }

    fun register(accountId: String, path: String, rect: Rect, favorite: Boolean = false) {
        val key = Triple(accountId, path, favorite)
        if (targets[key]?.rect != rect) targets[key] = InboxDropTarget(accountId, path, rect, favorite)
    }

    fun unregister(accountId: String, path: String, favorite: Boolean = false) {
        targets.remove(Triple(accountId, path, favorite))
    }

    fun end() {
        active = false
        rows = emptyList()
        pointer = Offset.Unspecified
    }
}

@Composable
internal fun InboxMessageDragHandle(
    mail: Mailbox, row: JSONObject, controller: InboxDragController, modifier: Modifier = Modifier
) {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val dragging = if (mail.selection.isNotEmpty() && row.id in mail.selection) {
        mail.messages.filter { it.id in mail.selection }
    } else listOf(row)
    val latestRows by rememberUpdatedState(dragging)
    val latestMail by rememberUpdatedState(mail)
    Box(
        modifier.size(28.dp).onGloballyPositioned { coordinates = it }
            .pointerInput(row.id, mail.selection) {
                detectDragGestures(
                    onDragStart = { offset ->
                        val root = coordinates?.localToRoot(offset) ?: offset
                        controller.start(latestRows, root)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        controller.move(coordinates?.localToRoot(change.position) ?: change.position)
                    },
                    onDragEnd = {
                        val target = controller.hovered
                        val rows = controller.rows
                        controller.end()
                        if (target != null && rows.isNotEmpty()) {
                            inboxDropMessages(latestMail, rows, target.accountId, target.path)
                        }
                    },
                    onDragCancel = { controller.end() }
                )
            }
            .semantics { contentDescription = tr("끌어서 폴더로 이동") },
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Outlined.DragIndicator, null, Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .65f))
    }
}

@Composable
internal fun InboxDragOverlay(controller: InboxDragController) {
    if (!controller.active) return
    val pointer = controller.pointer
    if (pointer == Offset.Unspecified) return
    Surface(
        Modifier.offset { IntOffset((pointer.x + 16f).roundToInt(), (pointer.y + 16f).roundToInt()) }
            .widthIn(max = 220.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shadowElevation = 6.dp
    ) {
        Text(
            tr("메일 {1}개 이동", controller.rows.size),
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge
        )
    }
}

// ── Shared sidebar toggles and search folder matches ───────────────────────

@Composable
internal fun rememberInboxSearchAllFolders(): MutableState<Boolean> {
    val context = LocalContext.current
    val state = remember { mutableStateOf(inboxSavedSearchAllFolders(context)) }
    DisposableEffect(context) {
        val prefs = inboxSearchScopePreferences(context)
        state.value = prefs.getBoolean(INBOX_SEARCH_ALL_KEY, false)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { values, key ->
            if (key == null || key == INBOX_SEARCH_ALL_KEY) {
                state.value = values.getBoolean(INBOX_SEARCH_ALL_KEY, false)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return state
}

internal fun inboxApplySearchAllFolders(
    mail: Mailbox, context: android.content.Context, value: Boolean
) {
    inboxSetSearchAllFolders(context, value)
    if (mail.query.search.isNotBlank() && mail.query.canScope) {
        mail.inboxSearch(mail.query.search, value)
    }
}

@Composable
internal fun InboxFolderSearchResults(mail: Mailbox, hits: List<InboxFolderSearchHit>) {
    if (hits.isEmpty()) return
    val favorites = favoriteFolders(mail)
    Column(Modifier.fillMaxWidth()) {
        Text(
            tr("폴더"),
            Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        hits.forEach { hit ->
            val path = hit.folder.str("path")
            val label = inboxFolderDisplayName(hit.folder, hit.account, path)
            val favorite = favorites.find { it.str("accountId") == hit.accountId && it.str("path") == path }
            Row(
                Modifier.fillMaxWidth().clickable {
                    mail.navigate(MailQuery(hit.accountId, path))
                }.semantics {
                    contentDescription = tr("{1} 폴더 열기", label)
                }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    inboxFolderRowIcon(hit.folder, hit.account, false),
                    null, Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium)
                    Text(hit.accountName, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(enabled = !mail.updatingPrefs, onClick = {
                    mail.editSidebarFavorites { sidebarToggleFavorite(it, hit.accountId, path, favorite == null) }
                }, modifier = Modifier.semantics {
                    contentDescription = if (favorite != null) tr("{1} 즐겨찾기 해제", label)
                    else tr("{1} 즐겨찾기 추가", label)
                }) {
                    Icon(
                        if (favorite != null) Icons.Filled.Star else Icons.Outlined.StarOutline,
                        null,
                        tint = if (favorite != null) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        HorizontalDivider()
    }
}

private fun inboxFolderRowIcon(row: JSONObject, account: JSONObject?, open: Boolean): ImageVector =
    when (inboxFolderRoleForRow(row, account)) {
        "inbox" -> Icons.Outlined.Inbox
        "sent" -> Icons.AutoMirrored.Outlined.Send
        "drafts" -> Icons.Outlined.Edit
        "trash" -> Icons.Outlined.Delete
        "spam" -> Icons.Outlined.Report
        "archive" -> Icons.Outlined.Archive
        else -> if (open) Icons.Outlined.FolderOpen else Icons.Outlined.Folder
    }

private fun inboxRoleIcon(role: String, open: Boolean): ImageVector = when (role) {
    "inbox" -> Icons.Outlined.Inbox
    "sent" -> Icons.AutoMirrored.Outlined.Send
    "drafts" -> Icons.Outlined.Edit
    "trash" -> Icons.Outlined.Delete
    "spam" -> Icons.Outlined.Report
    "archive" -> Icons.Outlined.Archive
    else -> if (open) Icons.Outlined.FolderOpen else Icons.Outlined.Folder
}

// ── Initial load recovery (IN-001) ──────────────────────────────────────────

@Composable
internal fun InboxInitialLoadRecovery(mail: Mailbox) {
    val accountsEmpty = mail.accounts.isEmpty()
    val error = mail.error
    LaunchedEffect(accountsEmpty, error) {
        if (!accountsEmpty || error.isBlank() || !inboxRetryableInitialError(error)) return@LaunchedEffect
        var attempt = 0
        while (isActive && mail.accounts.isEmpty() && mail.error.isNotBlank() &&
            inboxRetryableInitialError(mail.error)
        ) {
            delay(accountsRetryDelay(attempt++))
            if (!isActive) break
            if (mail.accounts.isEmpty() && mail.error.isNotBlank() && inboxRetryableInitialError(mail.error)) {
                mail.load()
            }
        }
    }
}

// ── Business notice (AD-131) ────────────────────────────────────────────────

@Composable
internal fun InboxBusinessNoticeOverlay(mail: Mailbox) {
    if (!mail.user.optBoolean("isAdmin") || mail.api.demo) return
    // BusinessNotice owns both the single-flight fetch and the styled floating container,
    // so nothing (not even an empty elevated Surface) is laid out until show is true.
    BusinessNotice(mail.api, floating = true)
}

// ── Account error dialog (IN-009) ───────────────────────────────────────────

@Composable
internal fun InboxAccountErrorDialog(
    mail: Mailbox, account: JSONObject, closeDrawer: () -> Unit, close: () -> Unit
) {
    val alert = inboxAccountAlert(account) ?: return
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(tr(alert.titleKey)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(account.str("email_address"), style = MaterialTheme.typography.titleSmall)
                Text(tr(alert.bodyKey ?: "계정 연결에 문제가 있습니다."))
                if (account.str("sync_error").isNotBlank()) {
                    Text(account.str("sync_error").take(240), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if ("signIn" in alert.actions) TextButton({
                    close()
                    closeDrawer()
                    mail.sidebarAccountTarget = account.id to true
                    mail.page = Page.ACCOUNTS
                }, enabled = !busy) { Text(tr("로그인 다시 연결")) }
                if ("edit" in alert.actions) TextButton({
                    close()
                    closeDrawer()
                    mail.sidebarAccountTarget = account.id to false
                    mail.page = Page.ACCOUNTS
                }, enabled = !busy) { Text(tr("계정 설정")) }
                if ("admin" in alert.actions && mail.user.optBoolean("isAdmin")) TextButton({
                    close()
                    closeDrawer()
                    mail.page = Page.ADMIN
                }, enabled = !busy) { Text(tr("관리자 설정")) }
                if ("retry" in alert.actions) TextButton({
                    if (busy) return@TextButton
                    busy = true
                    error = ""
                    scope.launch {
                        try {
                            val message = inboxReconnectAccount(mail, account.id)
                            mail.show(message)
                            close()
                            mail.load()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.userMessage()
                        } finally {
                            busy = false
                        }
                    }
                }, enabled = !busy) { Text(tr("다시 연결")) }
            }
        },
        dismissButton = { TextButton(close, enabled = !busy) { Text(tr("닫기")) } }
    )
}

// ── Folder tree row for the drawer / fixed pane ─────────────────────────────

@Stable
internal class InboxFolderDragState {
    var dragPath by mutableStateOf<String?>(null)
        private set
    var dragY by mutableFloatStateOf(0f)
        private set
    var dropTarget by mutableStateOf<Pair<String, Boolean>?>(null)
        private set
    val bounds = mutableStateMapOf<String, Rect>()
    var visibleRows: List<MailFolderRow> = emptyList()

    fun start(path: String, y: Float) {
        dragPath = path
        dragY = y
        dropTarget = null
    }

    fun move(deltaY: Float, delimiter: String) {
        val dragged = dragPath ?: return
        dragY += deltaY
        val parent = inboxFolderParent(dragged, delimiter)
        val target = visibleRows.firstOrNull { row ->
            row.path != dragged && !row.hidden &&
                inboxFolderParent(row.path, delimiter) == parent &&
                bounds[row.path]?.let { rect -> dragY >= rect.top && dragY <= rect.bottom } == true
        }
        dropTarget = target?.let { row ->
            val rect = bounds.getValue(row.path)
            row.path to inboxFolderDropAfter(dragY, rect.top, rect.bottom)
        }
    }

    fun clear() {
        dragPath = null
        dragY = 0f
        dropTarget = null
    }
}

@Composable
private fun InboxFolderRowItem(
    mail: Mailbox,
    account: JSONObject,
    accountId: String,
    folder: JSONObject,
    row: MailFolderRow,
    selected: Boolean,
    drag: InboxFolderDragState,
    controller: InboxDragController?,
    delimiter: String,
    onDragEnd: () -> Unit,
    onNavigate: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val hovered = controller?.hovered?.let { !it.favorite && it.accountId == accountId && it.path == row.path } == true
    val endDrag by rememberUpdatedState(onDragEnd)
    val latestDelimiter by rememberUpdatedState(delimiter)
    val dropHere = drag.dropTarget?.takeIf { it.first == row.path }
    var menuAnchor by remember(row.path) { mutableStateOf<IntOffset?>(null) }
    val pointer = remember(row.path) { RowPointer() }
    DisposableEffect(controller, accountId, row.path) {
        onDispose { controller?.unregister(accountId, row.path) }
    }
    Column(
        Modifier.fillMaxWidth()
            .onGloballyPositioned { coordinates ->
                val rect = coordinates.boundsInRoot()
                drag.bounds[row.path] = rect
                controller?.register(accountId, row.path, rect)
            }
    ) {
        if (dropHere?.second == false) {
            HorizontalDivider(Modifier.padding(start = (row.level * 16 + 24).dp), color = colors.primary, thickness = 2.dp)
        }
        Box(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .padding(start = (row.level * 16).dp)
                .heightIn(min = 40.dp)
                .background(
                    when {
                        hovered -> colors.primaryContainer
                        drag.dragPath == row.path -> colors.surfaceContainerHighest
                        selected -> colors.secondaryContainer
                        else -> Color.Transparent
                    },
                    MaterialTheme.shapes.small
                )
                .rowMenuInput(pointer) { menuAnchor = pointer.anchor() }
                .combinedClickable(
                    onClick = onNavigate,
                    onClickLabel = tr("폴더로 이동"),
                    onLongClick = { menuAnchor = pointer.anchor() },
                    onLongClickLabel = tr("{1} 폴더 옵션", row.path)
                )
                .semantics { contentDescription = tr("{1} 폴더 옵션", row.path) }
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(28.dp)
                    .pointerInput(row.path) {
                        detectDragGestures(
                            onDragStart = {
                                drag.start(row.path, drag.bounds[row.path]?.center?.y ?: 0f)
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                drag.move(dragAmount.y, latestDelimiter)
                            },
                            onDragEnd = { endDrag() },
                            onDragCancel = { endDrag() }
                        )
                    }
                    .semantics { contentDescription = tr("끌어서 폴더 순서 변경") },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Outlined.DragIndicator, null, Modifier.size(16.dp),
                    tint = colors.onSurfaceVariant.copy(alpha = .55f))
            }
            if (row.hasChildren) {
                Box(
                    Modifier.size(28.dp).clickable(enabled = !mail.updatingPrefs) {
                        mail.toggleBranch(accountId, row.path)
                    }.semantics {
                        contentDescription = if (row.open) tr("하위 폴더 접기") else tr("하위 폴더 펼치기")
                    },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(if (row.open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null,
                        Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                }
            } else {
                Spacer(Modifier.width(28.dp))
            }
            Icon(
                if (row.hidden) Icons.Outlined.VisibilityOff
                else inboxRoleIcon(row.role, selected),
                null, Modifier.size(20.dp),
                tint = if (selected) colors.primary else colors.onSurfaceVariant
            )
            Spacer(Modifier.width(6.dp))
            Text(
                row.title, Modifier.weight(1f).alpha(if (row.hidden) .65f else 1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (row.hidden) colors.onSurfaceVariant else colors.onSurface
            )
            if (row.badge.isNotBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = if (row.draft) Color.Transparent else colors.secondaryContainer,
                    contentColor = if (row.draft) colors.onSurfaceVariant else colors.onSecondaryContainer,
                    border = if (row.draft) BorderStroke(1.dp, colors.outlineVariant) else null,
                    modifier = Modifier.semantics {
                        contentDescription = row.badgeDescription.ifBlank { row.badge }
                    }
                ) {
                    Text(
                        row.badge, Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (row.draft) FontWeight.Normal else FontWeight.SemiBold
                    )
                }
            }
        }
        }
        InboxFolderContextMenu(
            mail = mail, account = account, folder = folder, path = row.path, title = row.title,
            anchor = menuAnchor, onDismiss = { menuAnchor = null },
            modifier = Modifier.padding(start = (row.level * 16).dp)
        )
        if (dropHere?.second == true) {
            HorizontalDivider(Modifier.padding(start = (row.level * 16 + 24).dp), color = colors.primary, thickness = 2.dp)
        }
    }
}

@Composable
internal fun InboxFolderTree(
    mail: Mailbox,
    account: JSONObject,
    controller: InboxDragController?,
    close: () -> Unit,
    modifier: Modifier = Modifier
) {
    val id = account.id
    val allRows = mail.folders[id].orEmpty()
    val existingHidden = inboxPrefPaths(mail.prefs, "hiddenFolders", id)
        .filterTo(mutableSetOf()) { path -> allRows.any { it.str("path") == path } }
    var showHidden by rememberSaveable(id) { mutableStateOf(false) }
    val rows = drawerSidebarRows(allRows, id, mail.prefs, account, existingHidden, showHidden)
    val delimiter = inboxFolderDelimiter(allRows)
    val drag = remember(id) { InboxFolderDragState() }
    SideEffect { drag.visibleRows = rows }
    fun finishDrag() {
        val dragged = drag.dragPath
        val target = drag.dropTarget
        drag.clear()
        if (dragged != null && target != null) {
            val saved = inboxPrefPaths(mail.prefs, "folderOrder", id)
            val next = inboxReorderFolderPaths(allRows, saved, dragged, target.first, target.second)
            if (next != null) {
                val orders = mail.prefs.optJSONObject("folderOrder") ?: JSONObject()
                mail.savePrefs(json("folderOrder" to orders.with(id, JSONArray(next))))
            }
        }
    }
    Column(modifier.fillMaxWidth()) {
        rows.forEach { row ->
            key(row.path) {
                val folder = allRows.firstOrNull { it.str("path") == row.path }
                    ?: json("path" to row.path, "name" to row.title, "delimiter" to delimiter)
                InboxFolderRowItem(
                    mail = mail, account = account, accountId = id, folder = folder, row = row,
                    selected = mail.query.account == id && mail.query.folder == row.path,
                    drag = drag, controller = controller, delimiter = delimiter,
                    onDragEnd = ::finishDrag,
                    onNavigate = {
                        close()
                        mail.navigate(MailQuery(id, row.path))
                    }
                )
            }
        }
        if (existingHidden.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth()
                    .clickable { showHidden = !showHidden }
                    .padding(start = 28.dp, end = 8.dp, top = 5.dp, bottom = 5.dp)
                    .semantics {
                        contentDescription = if (showHidden) tr("숨겨진 폴더 숨기기")
                        else tr("숨긴 폴더 {1}개 표시", existingHidden.size)
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    if (showHidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, null,
                    Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (showHidden) tr("숨겨진 폴더 숨기기")
                    else tr("숨긴 폴더 {1}개", existingHidden.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun InboxCreateFolderField(mail: Mailbox, accountId: String, close: () -> Unit) {
    var name by remember(accountId) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    SidebarFolderField(
        mail, tr("새 폴더"), name, { name = it }, busy, error, !busy && name.isNotBlank(),
        onCancel = close,
        onConfirm = {
            if (!busy && name.isNotBlank()) {
                busy = true
                error = ""
                scope.launch {
                    try {
                        mail.api.request("POST", "/mail/folders", json("accountId" to accountId, "name" to name.trim()))
                        mail.getFolders(accountId)
                        mail.show(tr("폴더를 만들었습니다."))
                        close()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.userMessage()
                    } finally {
                        busy = false
                    }
                }
            }
        }
    )
}

@Composable
internal fun InboxAccountSection(
    mail: Mailbox, account: JSONObject, controller: InboxDragController?, close: () -> Unit
) {
    val id = account.id
    val open = mail.isExpanded(id)
    val alert = inboxAccountAlert(account)
    val unread = inboxAccountUnreadBadge(mail.counts, id)
    val pointer = remember(id) { RowPointer() }
    var showAlert by remember { mutableStateOf(false) }
    val buttonPointer = remember(id) { RowPointer() }
    var menuAnchor by remember(id) { mutableStateOf<IntOffset?>(null) }
    var creating by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    fun openInbox() {
        close()
        mail.getFolders(id)
        mail.navigate(MailQuery(id))
    }
    fun runAction(block: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val message = block()
                if (message.isNotBlank()) mail.show(message)
                mail.load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mail.show(e.userMessage())
            } finally {
                busy = false
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                Modifier.weight(1f)
                    .rowMenuInput(pointer, !busy) { menuAnchor = pointer.anchor() }
                    .combinedClickable(
                        enabled = !mail.updatingPrefs && !busy,
                        onLongClickLabel = tr("{1} 계정 메뉴", account.str("name")),
                        onLongClick = { menuAnchor = pointer.anchor() },
                        onClick = ::openInbox
                    )
                    .padding(vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ShellMatchAccountMark(account, 8.dp)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(account.str("name"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall)
                    if (alert == null) {
                        Text(account.str("email_address"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    } else {
                        Row(
                            Modifier.clickable { showAlert = true }.semantics {
                                contentDescription = tr("계정 연결 오류: {1}", account.str("name"))
                            },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Outlined.WarningAmber, null, Modifier.size(14.dp), tint = colors.error)
                            Spacer(Modifier.width(2.dp))
                            Text(tr(alert.labelKey), style = MaterialTheme.typography.bodySmall,
                                color = colors.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (unread != null) {
                val badgeColor = shellAccountColor(account.str("color")) ?: colors.primary
                Surface(shape = RoundedCornerShape(12.dp), color = badgeColor) {
                    Text(
                        unread.text,
                        Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                            .semantics {
                                contentDescription = if (unread.stale) tr("오래된 안 읽음 {1}", unread.count)
                                else tr("{1}개", unread.count)
                            },
                        color = Color.White, style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.width(2.dp))
            }
            if (alert != null) {
                IconButton(
                    onClick = { showAlert = true },
                    modifier = Modifier.size(32.dp).semantics {
                        contentDescription = tr("계정 연결 오류: {1}", account.str("name"))
                    }
                ) {
                    Icon(Icons.Outlined.WarningAmber, null, Modifier.size(18.dp), tint = colors.error)
                }
            }
            Box {
                IconButton(
                    onClick = { menuAnchor = buttonPointer.anchor() },
                    modifier = Modifier.size(32.dp)
                        .rowMenuInput(buttonPointer, !busy) { menuAnchor = buttonPointer.anchor() }
                        .semantics { contentDescription = tr("{1} 계정 메뉴", account.str("name")) },
                    enabled = !busy
                ) {
                    Icon(Icons.Outlined.MoreVert, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                }
                SidebarContextPopup(menuAnchor, onDismiss = { menuAnchor = null }) {
                    Text(account.str("name"), Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.titleSmall)
                    Text(account.str("email_address"), Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    @Composable fun item(label: String, icon: ImageVector, enabled: Boolean = !busy, action: () -> Unit) {
                        DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(icon, null) },
                            enabled = enabled, onClick = { menuAnchor = null; action() })
                    }
                    item(tr("새 폴더"), Icons.Outlined.Folder, enabled = !busy && !mail.updatingPrefs) {
                        if (!open) mail.toggleAccount(id)
                        creating = true
                    }
                    item(tr("모두 읽음으로 표시"), Icons.Outlined.TaskAlt) {
                        runAction {
                            mail.api.request("POST", "/mail/mark-all-read",
                                json("accountId" to id, "folder" to "INBOX"))
                            tr("모두 읽음으로 표시했습니다.")
                        }
                    }
                    if (!mail.api.demo) {
                        item(tr("지금 동기화"), Icons.Outlined.Sync) {
                            runAction {
                                mail.api.request("POST", "/mail/sync", json("accountId" to id))
                                tr("동기화를 시작했습니다.")
                            }
                        }
                        item(tr("폴더 목록 동기화"), Icons.Outlined.Folder) {
                            runAction {
                                mail.api.request("POST", "/mail/sync-folders", json("accountId" to id))
                                tr("폴더 목록을 동기화합니다.")
                            }
                        }
                    }
                    val index = mail.accounts.indexOfFirst { it.id == id }
                    if (index >= 0 && mail.accounts.size > 1) {
                        HorizontalDivider()
                        item(tr("위로 이동"), Icons.Outlined.ExpandLess, enabled = !busy && index > 0) {
                            runAction {
                                mail.api.request("PATCH", "/accounts/order",
                                    reorderAccounts(mail.accounts, index, index - 1))
                                tr("계정 순서를 변경했습니다.")
                            }
                        }
                        item(tr("아래로 이동"), Icons.Outlined.ExpandMore, enabled = !busy && index < mail.accounts.lastIndex) {
                            runAction {
                                mail.api.request("PATCH", "/accounts/order",
                                    reorderAccounts(mail.accounts, index, index + 1))
                                tr("계정 순서를 변경했습니다.")
                            }
                        }
                    }
                    HorizontalDivider()
                    item(tr("계정 설정"), Icons.Outlined.Settings) { close(); mail.page = Page.ACCOUNTS }
                    if (!mail.api.demo) {
                        if (alert?.actions?.contains("signIn") == true) item(tr("다시 로그인"), Icons.AutoMirrored.Outlined.Login) {
                            close()
                            mail.sidebarAccountTarget = id to true
                            mail.page = Page.ACCOUNTS
                        } else item(tr("다시 연결"), Icons.Outlined.Sync) {
                            runAction { inboxReconnectAccount(mail, id) }
                        }
                    }
                }
            }
            IconButton(
                onClick = { mail.toggleAccount(id) },
                modifier = Modifier.size(32.dp),
                enabled = !mail.updatingPrefs
            ) {
                Icon(Icons.Outlined.ChevronRight,
                    if (open) tr("폴더 접기") else tr("폴더 펼치기"),
                    Modifier.size(20.dp).rotate(if (open) 90f else 0f), tint = colors.onSurfaceVariant)
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (creating) InboxCreateFolderField(mail, id) { creating = false }
        if (open) {
            InboxFolderTree(mail, account, controller, close, Modifier.padding(start = 4.dp))
        }
    }
    if (showAlert && alert != null) {
        InboxAccountErrorDialog(mail, account, close) { showAlert = false }
    }
}

// ── Sidebar favorites with drag order and inline rename (IN-030/031) ────────

@Stable
private class InboxFavoriteDragState {
    var dragKey by mutableStateOf<String?>(null)
        private set
    var dragY by mutableFloatStateOf(0f)
        private set
    var startY = 0f
        private set
    val bounds = mutableStateMapOf<String, Rect>()

    fun start(key: String, y: Float) {
        dragKey = key
        dragY = y
        startY = y
    }

    fun move(delta: Float) {
        if (dragKey != null) dragY += delta
    }

    fun clear() {
        dragKey = null
        dragY = 0f
        startY = 0f
    }

    fun insertionIndex(keys: List<String>, draggedKey: String, rowHeight: Float): Int {
        val others = keys.filter { it != draggedKey }
        if (others.isNotEmpty() && others.all { bounds[it] != null }) {
            return others.count { key -> dragY > bounds.getValue(key).center.y }
        }
        val original = keys.indexOf(draggedKey).coerceAtLeast(0)
        val rows = ((dragY - startY) / rowHeight.coerceAtLeast(1f)).roundToInt()
        return (original + rows).coerceIn(0, others.size)
    }
}

@Composable
internal fun InboxFavoriteRows(
    mail: Mailbox,
    favorites: List<JSONObject>,
    activeAccounts: List<JSONObject>,
    view: MailQuery,
    close: () -> Unit,
    controller: InboxDragController? = null
) {
    if (favorites.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val keys = favorites.map(::inboxFavoriteKey)
    val owners = favorites.map { it.str("accountId") }.distinct()
    LaunchedEffect(mail, owners) {
        for (owner in owners) {
            if (owner !in mail.folders && !mail.isExpanded(owner)) mail.getFolders(owner)
        }
    }
    val drag = remember(mail) { InboxFavoriteDragState() }
    var renamingKey by rememberSaveable { mutableStateOf<String?>(null) }
    var renameValue by rememberSaveable { mutableStateOf("") }
    val renameFocus = remember { FocusRequester() }
    LaunchedEffect(renamingKey) {
        if (renamingKey != null) runCatching { renameFocus.requestFocus() }
    }
    LaunchedEffect(keys) {
        if (drag.dragKey != null && drag.dragKey !in keys) drag.clear()
    }
    fun saveLabel(favorite: JSONObject) {
        val target = inboxFavoriteKey(favorite)
        if (mail.updatingPrefs) return
        mail.editSidebarFavorites { all ->
            all.map { if (inboxFavoriteKey(it) == target) inboxFavoriteWithLabel(it, renameValue) else it }
        }
        renamingKey = null
    }
    fun moveFavorite(key: String, delta: Int) {
        val from = keys.indexOf(key)
        if (from < 0) return
        val target = (from + delta).coerceIn(0, keys.lastIndex)
        if (target == from) return
        mail.editSidebarFavorites { sidebarMoveFavorite(it, keys, key, target) }
    }
    for (favorite in favorites) {
        val accountId = favorite.str("accountId")
        val owner = activeAccounts.find { it.id == accountId } ?: continue
        key(inboxFavoriteKey(favorite)) {
            val key = inboxFavoriteKey(favorite)
            val path = favorite.str("path")
            val folderRow = mail.folders[accountId].orEmpty().firstOrNull { it.str("path") == path }
            val title = favorite.str("label").ifBlank { inboxFolderDisplayName(folderRow, owner, path) }
            val badge = folderRow?.let { inboxFolderBadgeFor(it, owner) }
            val selected = view.account == accountId && view.folder == path
            val renaming = renamingKey == key
            val showHandle = favorites.size >= 2
            val index = keys.indexOf(key)
            val handleCoordinates = remember(key) { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
            val rowHeightPx = with(LocalDensity.current) { 48.dp.toPx() }
            var menuAnchor by remember { mutableStateOf<IntOffset?>(null) }
            val pointer = remember { RowPointer() }
            val hovered = controller?.hovered?.let { it.favorite && it.accountId == accountId && it.path == path } == true
            val dropController = controller?.takeIf { folderRow != null && !renaming }
            DisposableEffect(dropController) {
                onDispose {
                    drag.bounds.remove(key)
                    dropController?.unregister(accountId, path, favorite = true)
                }
            }
            fun rename() {
                renamingKey = key
                renameValue = favorite.str("label").ifBlank { title }
            }
            Column(Modifier.fillMaxWidth().onGloballyPositioned {
                val rect = it.boundsInRoot()
                drag.bounds[key] = rect
                dropController?.register(accountId, path, rect, favorite = true)
            }) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(when {
                            hovered -> colors.primaryContainer
                            selected -> colors.secondaryContainer
                            else -> Color.Transparent
                        })
                        .then(if (renaming) Modifier else Modifier
                            .rowMenuInput(pointer) { menuAnchor = pointer.anchor() }
                            .combinedClickable(
                                onClick = { close(); mail.navigate(MailQuery(accountId, path)) },
                                onLongClick = { menuAnchor = pointer.anchor() },
                                onLongClickLabel = tr("{1} 폴더 옵션", title)
                            ))
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (showHandle && !renaming) {
                        Box(
                            Modifier.size(48.dp).pointerInput(key, keys) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    var dragging = false
                                    var accumulated = 0f
                                    var lastY = down.position.y
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) {
                                            if (dragging) {
                                                change.consume()
                                                val dragged = drag.dragKey
                                                if (dragged != null) {
                                                    val index = drag.insertionIndex(keys, dragged, rowHeightPx)
                                                    mail.editSidebarFavorites { sidebarMoveFavorite(it, keys, dragged, index) }
                                                }
                                                drag.clear()
                                            }
                                            break
                                        }
                                        val dy = change.position.y - lastY
                                        lastY = change.position.y
                                        if (!dragging) {
                                            accumulated += dy
                                            if (kotlin.math.abs(accumulated) >= viewConfiguration.touchSlop) {
                                                dragging = true
                                                val rootY = handleCoordinates[0]?.localToRoot(down.position)?.y
                                                    ?: drag.bounds[key]?.center?.y ?: 0f
                                                drag.start(key, rootY)
                                                drag.move(accumulated)
                                                change.consume()
                                            }
                                        } else {
                                            drag.move(dy)
                                            change.consume()
                                        }
                                    }
                                }
                            }.onGloballyPositioned { handleCoordinates[0] = it }.semantics {
                                contentDescription = tr("{1} 즐겨찾기 순서 변경", title)
                                customActions = buildList {
                                    if (index > 0) add(CustomAccessibilityAction(tr("위로 이동")) {
                                        moveFavorite(key, -1)
                                        true
                                    })
                                    if (index >= 0 && index < favorites.lastIndex) add(CustomAccessibilityAction(tr("아래로 이동")) {
                                        moveFavorite(key, 1)
                                        true
                                    })
                                }
                            },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Outlined.DragIndicator, null, Modifier.size(16.dp),
                                tint = colors.onSurfaceVariant.copy(alpha = .6f))
                        }
                    } else if (showHandle) {
                        Spacer(Modifier.width(48.dp))
                    }
                    Icon(Icons.Outlined.BookmarkBorder, null, Modifier.size(20.dp),
                        tint = if (selected) colors.primary else colors.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                    if (renaming) {
                        OutlinedTextField(
                            value = renameValue,
                            onValueChange = { renameValue = it },
                            modifier = Modifier.weight(1f).focusRequester(renameFocus).sidebarTyping(mail),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium,
                            placeholder = { Text(tr("즐겨찾기 이름")) },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { saveLabel(favorite) })
                        )
                        IconButton({ saveLabel(favorite) }, Modifier.size(32.dp)) {
                            Icon(Icons.Outlined.Check, tr("저장"), Modifier.size(18.dp))
                        }
                        IconButton({ renamingKey = null }, Modifier.size(32.dp)) {
                            Icon(Icons.Outlined.Close, tr("취소"), Modifier.size(18.dp))
                        }
                    } else {
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (selected) colors.onSecondaryContainer else colors.onSurface)
                        if (badge != null && badge.text.isNotBlank()) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = Color.Transparent,
                                contentColor = colors.onSurfaceVariant,
                                border = BorderStroke(1.dp, colors.outlineVariant),
                                modifier = Modifier.semantics {
                                    contentDescription = badge.description.ifBlank { badge.text }
                                }
                            ) {
                                Text(badge.text, Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    style = MaterialTheme.typography.labelSmall)
                            }
                            Spacer(Modifier.width(4.dp))
                        }
                        IconButton(::rename, Modifier.size(32.dp), enabled = !mail.updatingPrefs) {
                            Icon(Icons.Outlined.Edit, tr("{1} 즐겨찾기 이름 변경", title), Modifier.size(16.dp))
                        }
                    }
                }
                if (folderRow != null) {
                    InboxFolderContextMenu(
                        mail, owner, folderRow, path, title, menuAnchor,
                        onDismiss = { menuAnchor = null }, onFavoriteRename = ::rename
                    )
                } else {
                    // A missing folder can still be removed, but is never a target of a server action.
                    SidebarContextPopup(menuAnchor, onDismiss = { menuAnchor = null }) {
                        DropdownMenuItem(
                            text = { Text(tr("즐겨찾기 해제")) },
                            enabled = !mail.updatingPrefs,
                            onClick = {
                                menuAnchor = null
                                mail.editSidebarFavorites { sidebarToggleFavorite(it, accountId, path, false) }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun InboxDrawerBody(
    mail: Mailbox, visible: Boolean, switch: () -> Unit, lock: () -> Unit, logout: () -> Unit, close: () -> Unit
) {
    var expanded by remember(mail, visible) { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(visible && expanded) { expanded = false }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val menuHeight = maxHeight * .6f
        Column(Modifier.fillMaxSize()) {
            InboxSidebarContent(mail, close, modifier = Modifier.fillMaxWidth().weight(1f))
            HorizontalDivider()
            ShellMatchProfileRow(
                mail, onClick = { expanded = !expanded }, expanded = expanded,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
            if (expanded) {
                Column(Modifier.fillMaxWidth().heightIn(max = menuHeight).verticalScroll(rememberScrollState())) {
                    InboxUserMenu(mail, switch, lock, logout) { expanded = false; close() }
                }
            }
        }
    }
}

// ── Sidebar content shared by the drawer and fixed left pane ────────────────

@Composable
internal fun InboxSidebarContent(
    mail: Mailbox,
    close: () -> Unit,
    modifier: Modifier = Modifier,
    pinned: Boolean = false,
    controller: InboxDragController? = null
) {
    val view = mail.query
    Column(modifier.verticalScroll(rememberScrollState())
        .padding(horizontal = 12.dp, vertical = if (pinned) 0.dp else 8.dp)) {
        if (!pinned) {
            Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                MailFlowMark(Modifier.size(24.dp))
                Spacer(Modifier.width(8.dp))
                Text(mail.appearance.name.ifBlank { mail.instanceName }, Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                BarIcon(Icons.Outlined.Close, tr("닫기"), action = close)
            }
            HorizontalDivider()
            ShellMatchFab(true, tr("메일 쓰기"), { close(); mail.compose() },
                Modifier.fillMaxWidth().padding(vertical = 16.dp))
            ShellMatchNavItem(tr("연락처"), Icons.Outlined.Contacts, mail.page == Page.CONTACTS) {
                close()
                mail.page = Page.CONTACTS
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
        }
        @Composable fun item(
            label: String, icon: ImageVector, active: Boolean = false, count: Int = 0,
            badgeText: String = "", badgeDescription: String = "", action: () -> Unit
        ) {
            NavigationDrawerItem(
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                selected = active && mail.page == Page.MAIL,
                icon = { Icon(icon, null) },
                badge = {
                    val shown = badgeText.ifBlank { if (count > 0) count.toString() else "" }
                    if (shown.isNotBlank()) Text(
                        shown,
                        Modifier.semantics { if (badgeDescription.isNotBlank()) contentDescription = badgeDescription }
                    )
                },
                onClick = { close(); action() }
            )
        }
        if (pinned) {
            ShellMatchNavItem(tr("메일"), Icons.Outlined.Mail, mail.page == Page.MAIL) { mail.navigate(MailQuery()) }
            Spacer(Modifier.height(2.dp))
            ShellMatchNavItem(tr("연락처"), Icons.Outlined.Contacts, mail.page == Page.CONTACTS) { mail.page = Page.CONTACTS }
            Spacer(Modifier.height(2.dp))
            ShellMatchNavItem(tr("설정"), Icons.Outlined.Settings, mail.page == Page.SETTINGS) { mail.page = Page.SETTINGS }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
        }
        val activeAccounts = mail.accounts.filter { it.optBoolean("enabled", true) }
        if (unifiedInboxVisible(activeAccounts.size)) UnifiedInboxNavItem(
            view = unifiedInboxSelectedView(view),
            isSelected = unifiedInboxActive(view, mail.page),
            unread = mail.counts.optInt("total"),
            onSelect = { target ->
                close()
                mail.navigate(unifiedInboxQuery(target))
            }
        )
        val snoozed = mail.counts.optInt("snoozed")
        if (snoozed > 0 || (view.account.isEmpty() && view.folder == "Snoozed")) {
            item(folderName("Snoozed"), Icons.Outlined.Schedule,
                view.account.isEmpty() && view.folder == "Snoozed", snoozed) {
                mail.navigate(MailQuery(folder = "Snoozed"))
            }
        }
        val scheduled = scheduledSidebarCounts(mail)
        val pendingScheduled = scheduled?.pending ?: 0
        val attentionScheduled = scheduled?.attention ?: 0
        val scheduledDescription = listOfNotNull(
            if (attentionScheduled > 0) scheduledAttentionLabel(attentionScheduled) else null,
            if (pendingScheduled > 0) scheduledPendingLabel(pendingScheduled) else null
        ).joinToString(", ")
        val showScheduled = pendingScheduled > 0 || attentionScheduled > 0 ||
            mail.page == Page.SCHEDULED || (mail.api.demo && scheduled == null)
        if (showScheduled) NavigationDrawerItem(
            label = { Text(tr("예약 메일함"), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            selected = mail.page == Page.SCHEDULED,
            icon = { Icon(Icons.AutoMirrored.Outlined.ScheduleSend, null) },
            badge = {
                if (pendingScheduled > 0 || attentionScheduled > 0) {
                    Row(
                        Modifier.semantics { if (scheduledDescription.isNotEmpty()) contentDescription = scheduledDescription },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (attentionScheduled > 0) {
                            Badge(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ) {
                                Text(if (attentionScheduled > 99) "99+" else attentionScheduled.toString())
                            }
                        }
                        if (pendingScheduled > 0) {
                            Text(if (pendingScheduled > 99) "99+" else pendingScheduled.toString(),
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            },
            onClick = {
                close()
                mail.page = Page.SCHEDULED
            }
        )
        InboxFavoriteRows(mail, favoriteFolders(mail), activeAccounts, view, close, controller)
        activeAccounts.forEach { account ->
            key(account.id) { InboxAccountSection(mail, account, controller, close) }
        }
    }
}

// ── Left pane helpers (UI-018/019) ──────────────────────────────────────────

@Composable
internal fun InboxLeftPaneResizeHandle(
    width: Float,
    min: Float,
    max: Float,
    onWidth: (Float) -> Unit,
    onCommit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current.density
    val latestWidth by rememberUpdatedState(width)
    val latestOnWidth by rememberUpdatedState(onWidth)
    val latestCommit by rememberUpdatedState(onCommit)
    val state = rememberDraggableState { delta ->
        val next = (latestWidth.coerceIn(min, max) + delta / density).coerceIn(min, max)
        latestOnWidth(next)
    }
    Box(
        modifier.fillMaxHeight().width(13.dp)
            .draggable(state, Orientation.Horizontal, onDragStopped = { latestCommit() })
            .semantics {
                contentDescription = tr("폴더 패널 너비 조절")
                progressBarRangeInfo = ProgressBarRangeInfo(width.coerceIn(min, max), min..max)
                setProgress {
                    latestOnWidth(it.coerceIn(min, max))
                    latestCommit()
                    true
                }
                customActions = listOf(CustomAccessibilityAction(tr("기본값 복원")) {
                    latestOnWidth(300f.coerceIn(min, max))
                    latestCommit()
                    true
                })
            },
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
    }
}

@Composable
internal fun InboxCollapsedLeftRail(
    onExpand: () -> Unit, onCompose: () -> Unit, onSettings: () -> Unit, modifier: Modifier = Modifier
) {
    Surface(
        modifier.width(56.dp).fillMaxHeight(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.extraLarge
    ) {
        Column(
            Modifier.padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BarIcon(Icons.Outlined.Menu, tr("왼쪽 패널 펼치기"), action = onExpand)
            FloatingActionButton(onClick = onCompose, containerColor = MaterialTheme.colorScheme.primary) {
                Icon(Icons.Outlined.Edit, tr("새 메일"))
            }
            BarIcon(Icons.Outlined.Settings, tr("설정"), action = onSettings)
        }
    }
}

// ── Empty selection toolbar (rows.md MA-018/019) ────────────────────────────

@Composable
internal fun InboxEmptySelectionBar(mail: Mailbox) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BarIcon(Icons.Outlined.Close, tr("선택 취소")) { mail.endRowSelection() }
        Text(tr("{1}개", mail.selection.size), style = MaterialTheme.typography.titleMedium, maxLines = 1)
        Spacer(Modifier.weight(1f))
        TextButton({ mail.selectAllRows() }, enabled = mail.messages.isNotEmpty()) { Text(tr("전체 선택")) }
    }
}

// ── Search result scope note (IN-066) ───────────────────────────────────────

@Composable
internal fun InboxSearchScopeBar(mail: Mailbox) {
    val context = LocalContext.current
    val view = mail.query
    val folder = mail.folders[view.account]?.let { inboxFolderRow(it, view.folder) }
    if (!inboxShowsSearchScopeNote(view, folder)) return
    val offer = inboxOffersAllFolders(view, folder)
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            tr("\"{1}\" 폴더에서만 검색 중", inboxSearchScopeLabel(folder, view.folder)),
            Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        if (offer) {
            TextButton(onClick = {
                inboxSetSearchAllFolders(context, true)
                mail.inboxSearch(view.search, true)
            }) { Text(tr("모든 폴더 검색")) }
        }
    }
}


@Composable
internal fun InboxUserMenu(
    mail: Mailbox,
    onSwitchAccount: () -> Unit,
    onLock: () -> Unit,
    onLogout: () -> Unit,
    close: () -> Unit
) {
    val name = mail.user.str("displayName").ifBlank { mail.user.str("username") }
    val context = LocalContext.current
    val searchAll = rememberInboxSearchAllFolders()
    Column(Modifier.widthIn(min = 240.dp, max = 320.dp)) {
        Column(Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            val email = mail.user.str("email")
            if (email.isNotBlank()) Text(email, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        HorizontalDivider()
        Box(Modifier.padding(horizontal = 8.dp)) { MessageContentPrivacy(mail, showAllowlist = false) }
        DropdownMenuItem(
            text = { Text(tr("모든 폴더 검색")) },
            leadingIcon = { Icon(Icons.Outlined.Folder, null) },
            trailingIcon = { Switch(checked = searchAll.value, onCheckedChange = null) },
            onClick = {
                val next = !searchAll.value
                searchAll.value = next
                inboxApplySearchAllFolders(mail, context, next)
            }
        )
        HorizontalDivider()
        @Composable fun entry(label: String, icon: ImageVector, action: () -> Unit) {
            DropdownMenuItem(
                text = { Text(label) },
                leadingIcon = { Icon(icon, null) },
                onClick = { close(); action() }
            )
        }
        if (!mail.api.demo) entry(tr("프로필"), Icons.Outlined.Person) { mail.page = Page.PROFILE }
        entry(tr("설정"), Icons.Outlined.Settings) { mail.openSettingsTab(SettingsTabId.ACCOUNTS) }
        entry(tr("계정 전환"), Icons.Outlined.ManageAccounts, onSwitchAccount)
        var expanded by remember(mail) { mutableStateOf(false) }
        DropdownMenuItem(
            text = { Text(tr("더보기")) },
            leadingIcon = { Icon(Icons.Outlined.MoreHoriz, null) },
            trailingIcon = { Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null) },
            onClick = { expanded = !expanded }
        )
        if (expanded) {
            entry(tr("이메일 계정"), Icons.Outlined.ManageAccounts) { mail.page = Page.ACCOUNTS }
            entry(tr("폴더 관리"), Icons.Outlined.FolderOpen) { mail.page = Page.FOLDERS }
            entry(tr("메일 규칙"), Icons.AutoMirrored.Outlined.Rule) { mail.page = Page.RULES }
            entry(tr("템플릿"), Icons.Outlined.Description) { mail.page = Page.TEMPLATES }
            entry(tr("플러그인 및 연동"), Icons.Outlined.Extension) { mail.page = Page.PLUGINS }
            if (!mail.api.demo) {
                entry(tr("AI 도우미"), Icons.Outlined.AutoAwesome) { mail.page = Page.AI }
                entry(tr("알림"), Icons.Outlined.Notifications) { mail.page = Page.NOTIFICATIONS }
            }
            if (mail.pluginActive("gtd")) entry(tr("업무 정리"), Icons.Outlined.TaskAlt) { mail.page = Page.GTD }
            if (mail.user.optBoolean("isAdmin")) entry(tr("관리자"), Icons.Outlined.AdminPanelSettings) { mail.page = Page.ADMIN }
            entry(tr("명령 검색"), Icons.Outlined.Keyboard) { mail.commandMode = "palette" }
        }
        if (mail.hasPin) entry(tr("화면 잠금"), Icons.Outlined.Lock, onLock)
        entry(if (mail.api.demo) tr("체험 모드 종료") else tr("로그아웃"), Icons.AutoMirrored.Outlined.Logout, onLogout)
    }
}
