@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.mailflow.m3

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.animation.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream

internal fun initial(name: String): String =
    if (name.isBlank()) "?" else name.take(name.offsetByCodePoints(0, 1)).uppercase()

private fun thumbnail(bytes: ByteArray): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth !in 1..8192 || options.outHeight !in 1..8192) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outHeight, options.outWidth) / options.inSampleSize > 192) options.inSampleSize *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}

@Composable
internal fun rememberProfilePhoto(data: String): ImageBitmap? {
    val photo by produceState<ImageBitmap?>(null, data) {
        value = if (data.isBlank() || data.length > 4_000_000) null else withContext(Dispatchers.Default) {
            runCatching { thumbnail(Base64.decode(data.substringAfter(','), Base64.DEFAULT))?.asImageBitmap() }.getOrNull()
        }
    }
    return photo
}

private suspend fun Mailbox.picture(path: String): Bitmap? {
    pictures.get(path)?.let { return it }
    return withContext(Dispatchers.IO) {
        try {
            val stream = object : ByteArrayOutputStream() {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    require(size() + len <= 2_097_152)
                    super.write(b, off, len)
                }
            }
            api.download(path, stream)
            thumbnail(stream.toByteArray())?.also { pictures.put(path, it) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }
}

@Composable
fun MailAvatar(mail: Mailbox, row: JSONObject, name: String, selected: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val email = row.str("from_email").lowercase()
    val gravatar = mail.prefs.optBoolean("gravatarAvatars")
    val favicons = mail.prefs.optBoolean("senderFavicons")
    val photo by produceState<ImageBitmap?>(null, email, gravatar, favicons, row.optBoolean("has_contact_photo")) {
        value = null
        if (mail.api.demo || !email.matches(directoryAddress) || name != row.sender) return@produceState
        val domain = email.substringAfter('@')
        val src = buildList {
            if (row.optBoolean("has_contact_photo")) add("/contacts/photo?email=${encode(email)}")
            if (gravatar) add("/contacts/gravatar?email=${encode(email)}")
            if (favicons && domain.matches(Regex("""[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z]{2,63}"""))) {
                add("/sender-favicons/${encode(domain)}")
            }
        }
        value = src.firstNotNullOfOrNull { mail.picture(it) }?.asImageBitmap()
    }
    val palette = when ((email.ifBlank { name }.hashCode() and Int.MAX_VALUE) % 6) {
        0 -> colors.tertiaryContainer to colors.onTertiaryContainer
        1 -> colors.primary to colors.onPrimary
        2 -> colors.secondaryContainer to colors.onSecondaryContainer
        3 -> colors.tertiary to colors.onTertiary
        4 -> colors.secondary to colors.onSecondary
        else -> colors.primaryContainer to colors.onPrimaryContainer
    }
    val motion = MaterialTheme.motionScheme
    AnimatedContent(selected, transitionSpec = {
        (fadeIn(motion.fastEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), .55f)) togetherWith
            (fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), .55f))
    }, label = "Sender selection") { marked ->
        Surface(Modifier.size(40.dp), color = if (marked) colors.primary else palette.first,
            shape = if (marked) MaterialShapes.Cookie12Sided.toShape() else CircleShape) {
            Box(contentAlignment = Alignment.Center) {
                val image = photo
                when {
                    marked -> Icon(Icons.Outlined.Check, null, tint = colors.onPrimary)
                    image != null -> Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else -> Text(initial(name), style = MaterialTheme.typography.titleMedium, color = palette.second)
                }
            }
        }
    }
}

internal val swipeLabels get() = linkedMapOf(
    "star" to tr("별표 전환"), "archive" to tr("보관"), "delete" to tr("삭제"), "markRead" to tr("읽음 전환"),
    "reply" to tr("답장"), "replyAll" to tr("전체 답장"), "snooze" to tr("다시 알림"), "disabled" to tr("사용 안 함")
)

@Composable
internal fun MessageRow(mail: Mailbox, row: JSONObject, modifier: Modifier = Modifier) {
    if (GtdInboxDone.contains(row.id)) return
    val state = rowState(mail)
    val selected = row.id in mail.selection
    val selecting = mail.rowSelectionActive()
    val expanded = mail.expandedId == row.id
    val expandable = mail.inline(row)
    val isCurrent = mail.current?.id == row.id
    val lastViewed = !isCurrent && (state.lastViewedId == row.id ||
        (expanded && mail.inlineMessages.any { it.id == state.lastViewedId }))
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val unread = rowUnread(row, mail.threaded)
    val starred = rowStarred(row)
    val name = rowSenderLabel(row)
    val showPreviews = mail.prefs.optBoolean("showMessagePreviews", true)
    val snippet = mail.rowSnippet(row)
    val avatars = mail.prefs.optBoolean("showMobileAvatars", true)
    val swipePrefs = rowSwipeActions(mail.prefs)
    val left = swipePrefs.left
    val right = swipePrefs.right
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // A restored, already-dismissed row must never repeat a server action.
    val swipe = remember(row.id) { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled) { it * .42f } }
    var dialog by remember { mutableStateOf("") }
    var dialogRows by remember { mutableStateOf(emptyList<JSONObject>()) }
    var headersRow by remember { mutableStateOf<JSONObject?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    val pointer = remember { RowPointer() }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val configuration = LocalConfiguration.current
    val desktopPointer = pointer.mouse || configuration.touchscreen == Configuration.TOUCHSCREEN_NOTOUCH
    val gtdHover = LocalGtdHover.current
    val gtdStates = mail.gtdIndex.labels[row.id].orEmpty()
    val gtdDoneAvailable = mail.pluginActive("gtd") &&
        mail.accounts.any { it.id == row.str("account_id") && it.gtdActive && it.optBoolean("enabled", true) }
    val focusRequester = remember { FocusRequester() }
    val saveAction = attachmentSaveAction(mail.api, emptyList())

    val surface by animateColorAsState(
        when {
            selected -> colors.secondaryContainer
            isCurrent || expanded -> colors.primaryContainer
            lastViewed -> colors.surfaceContainerHigh
            else -> colors.surface
        },
        motion.fastEffectsSpec(), label = "Selection background"
    )
    val density = when (mailLayout(mail.prefs.str("layout"))) {
        "compact" -> 7.dp
        "focused" -> 8.dp
        "wide", "list" -> 13.dp
        "vertical" -> 9.dp
        else -> 11.dp
    }

    fun toggleSelect(withHaptic: Boolean = false) {
        if (withHaptic) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        mail.toggleRowSelection(row)
    }
    fun openDialog(key: String, rows: List<JSONObject>) {
        if (key == "headers") headersRow = rows.firstOrNull()
        else {
            dialogRows = rows
            dialog = key
        }
    }
    fun printRow(target: JSONObject) {
        scope.launch {
            try {
                val content = if (mail.current?.id == target.id && mail.body != null) mail.body!!
                else mail.api.request("GET", "/mail/messages/${encode(target.id)}/body") as JSONObject
                printMail(context, target, content, mail.api)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mail.show(e.userMessage())
            }
        }
    }
    fun rowClick() {
        when {
            selecting -> if (pointer.shift) mail.toggleRowSelection(row, range = true) else mail.toggleRowSelection(row)
            pointer.mouse && pointer.modified -> mail.modifierRowSelection(row, shift = pointer.shift)
            else -> mail.openRow(row)
        }
    }
    fun completeGtd() {
        if (selecting || mail.mutating) return
        val next = if (mail.current?.id == row.id)
            nextRowAfterRemoval(mail.messages, row.id, setOf(row.id), mail.prefs.str("afterRemove")) else null
        scope.launch {
            val outcome = gtdCompleteInboxRow(mail, row, next)
            mail.show(if (outcome.ok) outcome.notices.joinToString("\n") else outcome.error)
        }
    }

    LaunchedEffect(mail.query) { mail.resetRowParityForQuery() }
    LaunchedEffect(mail.selection) { mail.syncRowSelectionState() }
    LaunchedEffect(mail.current?.id) {
        val currentId = mail.current?.id
        if (currentId != null) {
            state.lastViewedId = currentId
            if (currentId == row.id) state.focusReturnId = row.id
        }
    }
    LaunchedEffect(mail.current?.id, mail.page) {
        if (mail.current == null && mail.page == Page.MAIL && state.focusReturnId == row.id) {
            runCatching { focusRequester.requestFocus() }
            mail.clearRowFocusReturn()
        }
    }
    LaunchedEffect(hovered, selecting) {
        if (!hovered) {
            pointer.moved = false
            return@LaunchedEffect
        }
        pointer.mouse = true
        if (selecting) return@LaunchedEffect
        delay(HOVER_PREFETCH_DELAY_MS)
        if (pointer.mouse && pointer.moved && !mail.rowSelectionActive()) prefetchRowBody(mail, row)
    }
    LaunchedEffect(hovered, gtdHover, gtdStates) {
        if (hovered) gtdHover?.enter(row, gtdStates) else gtdHover?.leave(row)
    }
    LaunchedEffect(showPreviews, snippet.isBlank(), selecting, isCurrent) {
        if (!showPreviews || snippet.isNotBlank() || selecting || isCurrent) return@LaunchedEffect
        delay(HOVER_PREFETCH_DELAY_MS)
        if (!mail.rowSelectionActive() && mail.current?.id != row.id) prefetchRowPreviewOnce(mail, row)
    }
    DisposableEffect(row.id, gtdHover) { onDispose { gtdHover?.leave(row) } }

    val targets = if (row.id in mail.selection && mail.selection.size > 1)
        mail.messages.filter { it.id in mail.selection } else listOf(row)

    Box(modifier.fillMaxWidth()) {
        SwipeToDismissBox(
            state = swipe, modifier = Modifier.fillMaxWidth(),
            enableDismissFromStartToEnd = right != "disabled",
            enableDismissFromEndToStart = left != "disabled",
            gesturesEnabled = !selecting && !mail.mutating,
            backgroundContent = {
                val start = swipe.dismissDirection == SwipeToDismissBoxValue.StartToEnd
                val action = if (start) right else left
                val color = when (action) {
                    "delete" -> colors.errorContainer
                    "star", "snooze" -> colors.tertiaryContainer
                    else -> colors.primaryContainer
                }
                val icon = when (action) {
                    "delete" -> Icons.Outlined.Delete
                    "star" -> Icons.Outlined.Star
                    "snooze" -> Icons.Outlined.Schedule
                    "markRead" -> if (unread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread
                    "reply" -> Icons.AutoMirrored.Outlined.Reply
                    "replyAll" -> Icons.AutoMirrored.Outlined.ReplyAll
                    else -> Icons.Outlined.Archive
                }
                val label = swipeLabels[action] ?: action
                val active = swipe.targetValue != SwipeToDismissBoxValue.Settled
                val shape = if (active) MaterialShapes.Cookie9Sided.toShape() else CircleShape
                Box(Modifier.fillMaxSize().background(color).padding(horizontal = 20.dp),
                    contentAlignment = if (start) Alignment.CenterStart else Alignment.CenterEnd) {
                    Surface(shape = shape, color = if (active) contentColorFor(color) else color) {
                        Icon(icon, label, Modifier.padding(14.dp).size(26.dp),
                            tint = if (active) color else contentColorFor(color))
                    }
                }
            },
            onDismiss = { direction ->
                haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                scope.launch { swipe.reset() }
                when (val action = if (direction == SwipeToDismissBoxValue.StartToEnd) right else left) {
                    "archive" -> mail.change(listOf(row), "archive")
                    "markRead" -> mail.flag(listOf(row), "read", unread)
                    "star" -> mail.flag(listOf(row), "star", rowStarToggle(row))
                    "delete", "snooze" -> openDialog(action, listOf(row))
                    "reply", "replyAll" -> mail.composeReplyFromList(row, action == "replyAll")
                }
            }
        ) {
            val rounded = if (selected || isCurrent || expanded) MaterialTheme.shapes.large
            else androidx.compose.ui.graphics.RectangleShape
            Box(Modifier.fillMaxWidth().clip(rounded).background(surface)) {
                Row(Modifier.fillMaxWidth()
                    .hoverable(interaction)
                    .rowPointerInput(pointer) { menuOpen = true }
                    .focusRequester(focusRequester)
                    .combinedClickable(
                        onClick = ::rowClick,
                        onClickLabel = tr("메일 열기"),
                        onDoubleClick = if (desktopPointer) ({ if (!selecting) mail.detachRow(row) }) else null,
                        onLongClick = { if (pointer.mouse && !selecting) menuOpen = true else toggleSelect(true) },
                        onLongClickLabel = tr("메일 선택")
                    )
                    .semantics { this.selected = selected; if (unread) stateDescription = tr("안 읽음") }
                    .padding(start = if (avatars || selecting) 12.dp else 20.dp, end = 4.dp, top = density, bottom = density)) {
                    if (avatars || selecting) {
                        Box(Modifier.size(48.dp).clip(CircleShape).clickable(
                            onClickLabel = if (selected) tr("선택 해제") else tr("메일 선택"),
                            onClick = {
                                if (selecting && pointer.shift) mail.toggleRowSelection(row, range = true)
                                else toggleSelect()
                            }), contentAlignment = Alignment.Center) {
                            MailAvatar(mail, row, name, selected)
                        }
                        Spacer(Modifier.width(12.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium,
                                    fontWeight = if (unread) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val count = row.optInt("message_count")
                                if (expandable) {
                                    val toggleExpand = {
                                        if (expanded) mail.collapseThread() else mail.expandThread(row)
                                    }
                                    Row(Modifier.padding(start = 4.dp).clip(MaterialTheme.shapes.small)
                                        .clickable(enabled = !selecting && !mail.mutating, onClick = toggleExpand)
                                        .semantics { contentDescription = if (expanded) tr("대화 접기") else tr("대화 펼치기") }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        if (count > 1) Text(count.toString(), style = MaterialTheme.typography.labelMedium,
                                            color = colors.primary)
                                        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                            null, Modifier.size(18.dp), tint = colors.primary)
                                    }
                                } else if (count > 1) {
                                    Text(" $count", style = MaterialTheme.typography.labelMedium,
                                        color = colors.onSurfaceVariant)
                                }
                                mail.replyDrafts[row.id]?.takeIf { replyDraftVisible(row, mail.query.folder, it) }?.let { status ->
                                    val retry = status.error.isNotBlank()
                                    Text(tr("  임시저장"), style = MaterialTheme.typography.labelMedium,
                                        color = colors.error,
                                        modifier = Modifier.clickable { mail.replyDraft(row) }.semantics {
                                            contentDescription = if (retry) tr("답장 초안 다시 찾기") else tr("답장 초안 열기")
                                        })
                                }
                            }
                            if (row.optBoolean("has_attachments")) Icon(Icons.Outlined.AttachFile, tr("첨부파일 있음"),
                                Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                            Text(messageDate(row.str("date"), clock = mail.prefs.str("timeFormat")),
                                Modifier.padding(start = 5.dp, end = 2.dp),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (unread) FontWeight.Bold else FontWeight.Normal,
                                color = if (unread) colors.primary else colors.onSurfaceVariant)
                            IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Outlined.MoreVert, tr("메일 메뉴"), Modifier.size(18.dp),
                                    tint = colors.onSurfaceVariant)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(row.subject, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis)
                                    SpamAutoBadge(row, onClick = { openDialog("explain", listOf(row)) })
                                }
                                if (showPreviews && snippet.isNotBlank()) {
                                    Text(snippet.replace('\n', ' '), style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (gtdDoneAvailable && !selecting) {
                                IconButton(onClick = ::completeGtd, enabled = !mail.mutating, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Outlined.Check, tr("완료로 표시"), Modifier.size(22.dp),
                                        tint = colors.primary)
                                }
                            }
                            IconToggleButton(starred, { mail.flag(listOf(row), "star", rowStarToggle(row)) }, enabled = !selecting) {
                                Icon(if (starred) Icons.Filled.Star else Icons.Outlined.StarOutline,
                                    if (starred) tr("별표 삭제") else tr("별표 추가"), Modifier.size(22.dp),
                                    tint = if (starred) colors.primary else colors.onSurfaceVariant)
                            }
                        }
                        if (row.str("snooze_until").isNotEmpty()) Text(tr("다시 알림 · {1}", messageDate(row.str("snooze_until"), true)),
                            style = MaterialTheme.typography.labelMedium, color = colors.tertiary)
                        GtdLabels(mail, row)
                        TagLabels(mail.tags[row.id])
                    }
                }
                if (hovered && !selecting && hoverQuickActionsEnabled(mail.prefs)) {
                    RowHoverActions(mail, row, unread, starred, onAction = { key ->
                        when (key) {
                            "markRead" -> mail.flag(listOf(row), "read", unread)
                            "star" -> mail.flag(listOf(row), "star", rowStarToggle(row))
                            "archive" -> mail.change(listOf(row), "archive")
                            "snooze" -> openDialog(if (row.snoozed) "resnooze" else "snooze", listOf(row))
                            "delete" -> openDialog("delete", listOf(row))
                            "move" -> openDialog("move", listOf(row))
                        }
                    }, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 6.dp))
                }
            }
        }
        DropdownMenu(menuOpen, { menuOpen = false }) {
            RowActionMenuItems(
                mail = mail, row = row, targets = targets, inlineCard = false, showSelect = true,
                onDialog = ::openDialog, onPrint = { printRow(row) },
                onSaveEml = {
                    val name = row.str("subject").ifBlank { tr("(제목 없음)") }.take(72)
                    saveAction.second("/mail/messages/${encode(row.id)}/raw.eml", "$name.eml")
                },
                onOpen = { mail.openRow(row) }, onDismiss = { menuOpen = false }
            )
        }
    }
    if (dialog.isNotBlank() && dialogRows.isNotEmpty()) {
        MailActionDialog(mail, dialogRows, dialog) {
            dialog = ""
            dialogRows = emptyList()
        }
    }
    headersRow?.let { RowHeadersDialog(mail, it) { headersRow = null } }
}

@Composable
internal fun InlineMessage(mail: Mailbox, row: JSONObject, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val state = rowState(mail)
    val selected = mail.current?.id == row.id
    val lastViewed = !selected && mail.current == null && state.lastViewedId == row.id
    val unread = !row.read
    val starred = rowStarred(row)
    val showPreviews = mail.prefs.optBoolean("showMessagePreviews", true)
    val snippet = mail.rowSnippet(row)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var dialog by remember { mutableStateOf("") }
    var dialogRows by remember { mutableStateOf(emptyList<JSONObject>()) }
    var headersRow by remember { mutableStateOf<JSONObject?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    val pointer = remember { RowPointer() }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val gtdHover = LocalGtdHover.current
    val gtdStates = mail.gtdIndex.labels[row.id].orEmpty()
    val saveAction = attachmentSaveAction(mail.api, emptyList())

    fun openDialog(key: String, rows: List<JSONObject>) {
        if (key == "headers") headersRow = rows.firstOrNull()
        else {
            dialogRows = rows
            dialog = key
        }
    }
    fun printRow() {
        scope.launch {
            try {
                val content = if (mail.current?.id == row.id && mail.body != null) mail.body!!
                else mail.api.request("GET", "/mail/messages/${encode(row.id)}/body") as JSONObject
                printMail(context, row, content, mail.api)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mail.show(e.userMessage())
            }
        }
    }
    LaunchedEffect(hovered, gtdHover, gtdStates) {
        if (hovered) gtdHover?.enter(row, gtdStates) else gtdHover?.leave(row)
    }
    DisposableEffect(row.id, gtdHover) { onDispose { gtdHover?.leave(row) } }

    Box(modifier.padding(start = 24.dp, end = 8.dp, top = 3.dp).fillMaxWidth()) {
        Surface(
            modifier = Modifier.fillMaxWidth()
                .hoverable(interaction)
                .rowPointerInput(pointer) { menuOpen = true }
                .clip(MaterialTheme.shapes.medium)
                .combinedClickable(
                    onClick = { if (!mail.rowSelectionActive()) mail.openInlineRow(row) },
                    onClickLabel = tr("메일 열기"),
                    onLongClick = { menuOpen = true },
                    onLongClickLabel = tr("메일 메뉴")
                )
                .semantics { if (unread) stateDescription = tr("안 읽음") },
            color = when {
                selected -> colors.secondaryContainer
                lastViewed -> colors.surfaceContainerHigh
                else -> colors.surfaceContainerLow
            },
            shape = MaterialTheme.shapes.medium
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(row.sender, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (row.read) FontWeight.Medium else FontWeight.Bold)
                    Text(messageDate(row.str("date"), clock = mail.prefs.str("timeFormat")),
                        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    IconToggleButton(starred, { mail.flag(listOf(row), "star", rowStarToggle(row)) },
                        modifier = Modifier.size(36.dp)) {
                        Icon(if (starred) Icons.Filled.Star else Icons.Outlined.StarOutline,
                            if (starred) tr("별표 삭제") else tr("별표 추가"), Modifier.size(18.dp),
                            tint = if (starred) colors.primary else colors.onSurfaceVariant)
                    }
                    IconButton({ menuOpen = true }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Outlined.MoreVert, tr("메일 메뉴"), Modifier.size(18.dp),
                            tint = colors.onSurfaceVariant)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(row.subject, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    SpamAutoBadge(row, onClick = { openDialog("explain", listOf(row)) })
                }
                if (showPreviews && snippet.isNotBlank()) {
                    Text(snippet.replace('\n', ' '), style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
                }
                TagLabels(mail.tags[row.id])
                mail.replyDrafts[row.id]?.takeIf { replyDraftVisible(row, mail.query.folder, it) }?.let { status ->
                    val retry = status.error.isNotBlank()
                    Text(tr("임시저장"), style = MaterialTheme.typography.labelSmall,
                        color = colors.error,
                        modifier = Modifier.clickable { mail.replyDraft(row) }.semantics {
                            contentDescription = if (retry) tr("답장 초안 다시 찾기") else tr("답장 초안 열기")
                        })
                }
            }
        }
        DropdownMenu(menuOpen, { menuOpen = false }) {
            RowActionMenuItems(
                mail = mail, row = row, targets = listOf(row), inlineCard = true, showSelect = false,
                onDialog = ::openDialog, onPrint = { printRow() },
                onSaveEml = {
                    val name = row.str("subject").ifBlank { tr("(제목 없음)") }.take(72)
                    saveAction.second("/mail/messages/${encode(row.id)}/raw.eml", "$name.eml")
                },
                onOpen = { mail.openInlineRow(row) }, onDismiss = { menuOpen = false }
            )
        }
    }
    if (dialog.isNotBlank() && dialogRows.isNotEmpty()) {
        MailActionDialog(mail, dialogRows, dialog) {
            dialog = ""
            dialogRows = emptyList()
        }
    }
    headersRow?.let { RowHeadersDialog(mail, it) { headersRow = null } }
}
