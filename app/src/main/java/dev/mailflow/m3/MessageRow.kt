@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.mailflow.m3

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

internal fun initial(name: String): String =
    if (name.isBlank()) "?" else name.take(name.offsetByCodePoints(0, 1)).uppercase()

// Web MessageList.jsx row metrics and visibility rules. Keeping them pure makes the
// web dimensions testable without inflating the Compose row itself.
internal fun rowsMatchMobile(widthDp: Int): Boolean = widthDp < 840

internal fun rowsMatchNarrowLayout(layout: String): Boolean = mailLayout(layout) == "focused"

internal fun rowsMatchAvatarVisible(
    mobile: Boolean,
    narrow: Boolean,
    showMobileAvatars: Boolean,
    selectionMode: Boolean,
): Boolean = (!narrow && !mobile) || (mobile && showMobileAvatars) || selectionMode

internal fun rowsMatchRowPaddingY(layout: String): Int = when (mailLayout(layout)) {
    "compact", "focused" -> 8
    "wide", "list" -> 13
    "vertical" -> 9
    else -> 10
}

internal fun rowsMatchRowPaddingEnd(layout: String): Int = when (mailLayout(layout)) {
    "focused" -> 10
    "compact" -> 12
    "wide" -> 16
    "list" -> 20
    "vertical" -> 14
    else -> 16
}

internal fun rowsMatchRowPaddingStart(showAvatar: Boolean): Int = if (showAvatar) 24 else 40

internal fun rowsMatchMenuVisible(mobile: Boolean, selectionMode: Boolean): Boolean = mobile && !selectionMode

internal const val ROWS_MATCH_INLINE_TARGET = 40
internal const val ROWS_MATCH_AVATAR_SIZE = 48

// Web MessageList.jsx RowTime -> formatSnoozeUntil: time today, relative day tomorrow,
// short weekday within six days, otherwise a short calendar date.
internal fun rowsMatchSnoozeUntil(
    value: String,
    clock: String = "",
    locale: Locale = AppLanguage.locale,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val whenAt = runCatching { Instant.parse(value).atZone(zone) }.getOrNull() ?: return ""
    val nowAt = now.atZone(zone)
    val time = when {
        clock == "24" -> whenAt.format(DateTimeFormatter.ofPattern("HH:mm", locale))
        locale.language == "ko" -> whenAt.format(DateTimeFormatter.ofPattern("a h:mm", Locale.KOREAN))
        clock == "12" -> whenAt.format(DateTimeFormatter.ofPattern("h:mm a", locale))
        else -> whenAt.format(DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT).withLocale(locale))
    }
    val days = ChronoUnit.DAYS.between(nowAt.toLocalDate(), whenAt.toLocalDate())
    return when {
        whenAt.toLocalDate() == nowAt.toLocalDate() -> time
        whenAt.toLocalDate() == nowAt.toLocalDate().plusDays(1) -> tr("내일 {1}", time)
        ChronoUnit.MILLIS.between(now, whenAt.toInstant()) < 6L * 86_400_000L -> {
            val day = whenAt.format(DateTimeFormatter.ofPattern(if (locale.language == "ko") "E" else "EEE", locale))
            "$day $time"
        }
        else -> {
            val day = whenAt.format(DateTimeFormatter.ofPattern(if (locale.language == "ko") "M월 d일" else "MMM d", locale))
            "$day $time"
        }
    }
}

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
    val avatar = senderColor(email.ifBlank { name })
    val motion = MaterialTheme.motionScheme
    AnimatedContent(selected, transitionSpec = {
        (fadeIn(motion.fastEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), .55f)) togetherWith
            (fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), .55f))
    }, label = "Sender selection") { marked ->
        Surface(Modifier.size(48.dp), color = if (marked) colors.primary else avatar,
            shape = CircleShape) {
            Box(contentAlignment = Alignment.Center) {
                val image = photo
                when {
                    marked -> Icon(Icons.Outlined.Check, null, tint = colors.onPrimary)
                    image != null -> Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else -> Text(
                        initial(name),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 20.sp, lineHeight = 28.sp, letterSpacing = 0.sp
                        ),
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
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
private fun RowInlineTarget(
    onClick: () -> Unit,
    label: String,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier.padding(horizontal = 4.dp).size(width = ROWS_MATCH_INLINE_TARGET.dp, height = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.requiredSize(ROWS_MATCH_INLINE_TARGET.dp).clip(CircleShape)
                .clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center
        ) { content() }
    }
}

@Composable
private fun RowTagBadge(tag: JSONObject) {
    val parsed = normalizeTagColor(tag.str("color"))?.drop(1)?.toLongOrNull(16)
    val tint = if (parsed != null) Color(0xff000000L or parsed) else MaterialTheme.colorScheme.primary
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).background(tint, CircleShape))
            Text(tag.str("name"), Modifier.padding(start = 6.dp).widthIn(max = 160.dp), maxLines = 1,
                style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun RowClassificationChip(label: String, title: String) {
    Surface(shape = MaterialTheme.shapes.extraSmall, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Text(
            label,
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp).widthIn(max = 96.dp)
                .semantics { if (title.isNotBlank() && title != label) contentDescription = title },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun MessageRow(mail: Mailbox, row: JSONObject, modifier: Modifier = Modifier) {
    if (GtdInboxDone.contains(row.id)) return
    val state = rowState(mail)
    val selected = row.id in mail.selection
    val selecting = mail.rowSelectionActive()
    val expanded = mail.expandedId == row.id
    val expandable = mail.inline(row)
    val isCurrent = mail.current?.id == row.id
    val configuration = LocalConfiguration.current
    val mobile = rowsMatchMobile(with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp().value.toInt() })
    val lastViewed = rowsMatchLastViewed(mobile, isCurrent, expanded,
        state.lastViewedId == row.id || (expanded && mail.inlineMessages.any { it.id == state.lastViewedId }))
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val unread = rowUnread(row, mail.threaded)
    val starred = rowStarred(row)
    val name = rowSenderLabel(row)
    val showPreviews = mail.prefs.optBoolean("showMessagePreviews", true)
    val snippet = mail.rowSnippet(row)
    val mobileAvatars = mail.prefs.optBoolean("showMobileAvatars", true)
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
    val layoutKey = mailLayout(mail.prefs.str("layout"))
    val narrow = rowsMatchNarrowLayout(layoutKey)
    val showAvatar = rowsMatchAvatarVisible(mobile, narrow, mobileAvatars, selecting)
    val avatarInteractive = selecting || (!mobile && !narrow)
    val desktopPointer = pointer.mouse || configuration.touchscreen == Configuration.TOUCHSCREEN_NOTOUCH
    val gtdHover = LocalGtdHover.current
    val gtdStates = mail.gtdIndex.labels[row.id].orEmpty()
    val gtdDoneAvailable = mail.pluginActive("gtd") &&
        mail.accounts.any { it.id == row.str("account_id") && it.gtdActive && it.optBoolean("enabled", true) }
    val gtdActiveHere = gtdStates.isNotEmpty() && mail.pluginActive("gtd") &&
        mail.accounts.any { it.id == row.str("account_id") && it.gtdActive }
    val focusRequester = remember { FocusRequester() }
    val saveAction = attachmentSaveAction(mail.api, emptyList())
    val rowPadding = rowsMatchRowPaddingY(layoutKey).dp
    val startPadding = rowsMatchRowPaddingStart(showAvatar).dp
    val endPadding = rowsMatchRowPaddingEnd(layoutKey).dp
    val senderStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.sp)
    val subjectStyle = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp, letterSpacing = 0.sp)
    val previewStyle = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp, letterSpacing = 0.sp)
    val timeStyle = MaterialTheme.typography.bodySmall.copy(lineHeight = 16.sp, letterSpacing = 0.sp)
    val draftStatus = mail.replyDrafts[row.id]?.takeIf { replyDraftVisible(row, mail.query.folder, it) }
    val tags = mail.tags[row.id].orEmpty()
    val autoSpam = isAutoSpamMessage(row)
    val snoozeUntil = row.str("snooze_until")
    val snoozeFullText = if (snoozeUntil.isNotBlank()) {
        messageDate(snoozeUntil, full = true, clock = mail.prefs.str("timeFormat"))
    } else ""
    val classification = remember(
        row.id, row.str("folder_paths"), row.str("folder"), row.str("category"), row.str("account_id"),
        mail.folders, mail.accounts
    ) {
        val accountId = row.str("account_id")
        rowClassification(row, mail.folders[accountId].orEmpty(), mail.accounts.firstOrNull { it.id == accountId })
    }

    val surface by animateColorAsState(
        when {
            selected -> colors.secondaryContainer
            isCurrent || expanded -> colors.primaryContainer
            lastViewed -> colors.surfaceContainerHigh
            else -> colors.surface
        },
        motion.fastEffectsSpec(), label = "Selection background"
    )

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
        if (selecting || mail.mutating || GtdInboxDone.contains(row.id)) return
        val next = if (mail.current?.id == row.id)
            nextRowAfterRemoval(mail.messages, row.id, setOf(row.id), mail.prefs.str("afterRemove")) else null
        // Optimistic removal disposes this row before the request finishes.
        mail.scope.launch {
            val outcome = gtdCompleteInboxRow(mail, row, next)
            mail.show(if (outcome.ok) outcome.notices.joinToString("\n") else outcome.error)
        }
    }

    val onDone = if (gtdDoneAvailable && !selecting && !mail.mutating) ::completeGtd else null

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
                if (unread && !selecting) Box(
                    Modifier.padding(start = if (showAvatar) 8.dp else 16.dp, top = rowPadding + 13.dp)
                        .size(6.dp).background(colors.primary, CircleShape))
                Column(Modifier.fillMaxWidth()) {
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
                        .padding(start = startPadding, end = endPadding, top = rowPadding, bottom = rowPadding),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (showAvatar) {
                            val avatarModifier = if (avatarInteractive) {
                                Modifier.size(48.dp).clip(CircleShape).clickable(
                                    onClickLabel = if (selected) tr("선택 해제") else tr("메일 선택"),
                                    onClick = {
                                        if (selecting && pointer.shift) mail.toggleRowSelection(row, range = true)
                                        else toggleSelect()
                                    })
                            } else Modifier.size(48.dp)
                            Box(avatarModifier, contentAlignment = Alignment.Center) {
                                MailAvatar(mail, row, name, selected)
                            }
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                    Text(name, Modifier.weight(1f, fill = false), style = senderStyle,
                                        fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                                        color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val count = row.optInt("message_count")
                                    if (expandable) {
                                        val toggleExpand = {
                                            if (expanded) mail.collapseThread() else mail.expandThread(row)
                                        }
                                        Box(Modifier.padding(horizontal = 4.dp).height(32.dp), contentAlignment = Alignment.Center) {
                                            Row(Modifier.requiredHeight(40.dp).widthIn(min = 48.dp)
                                                .clip(MaterialTheme.shapes.small)
                                                .clickable(enabled = !selecting && !mail.mutating, onClick = toggleExpand)
                                                .semantics { contentDescription = if (expanded) tr("대화 접기") else tr("대화 펼치기") }
                                                .padding(horizontal = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                                    null, Modifier.size(18.dp), tint = colors.primary)
                                                if (count > 1) Text(count.toString(),
                                                    style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 0.1.sp),
                                                    fontWeight = FontWeight.Medium, color = colors.primary)
                                            }
                                        }
                                    } else if (count > 1) {
                                        Text(" $count", style = MaterialTheme.typography.labelMedium,
                                            color = colors.onSurfaceVariant)
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (row.optBoolean("has_attachments")) Icon(Icons.Outlined.AttachFile,
                                        tr("첨부파일 있음"), Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                                    if (starred) RowInlineTarget(
                                        onClick = { mail.flag(listOf(row), "star", rowStarToggle(row)) },
                                        label = tr("별표 삭제"), enabled = !selecting
                                    ) { Icon(Icons.Filled.Star, null, Modifier.size(18.dp), tint = colors.primary) }
                                    Row(
                                        Modifier.heightIn(min = 24.dp).semantics {
                                            if (snoozeFullText.isNotBlank()) {
                                                contentDescription = tr("다시 알림 · {1}", snoozeFullText)
                                            }
                                        },
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (snoozeUntil.isNotEmpty()) {
                                            Icon(Icons.Outlined.Schedule, null, Modifier.size(18.dp),
                                                tint = colors.onSurfaceVariant)
                                            Spacer(Modifier.width(3.dp))
                                            Text(rowsMatchSnoozeUntil(snoozeUntil, mail.prefs.str("timeFormat")),
                                                style = timeStyle, color = colors.onSurfaceVariant, maxLines = 1)
                                        } else {
                                            Text(messageDate(row.str("date"), clock = mail.prefs.str("timeFormat")),
                                                style = timeStyle, color = colors.onSurfaceVariant, maxLines = 1)
                                        }
                                    }
                                    if (rowsMatchMenuVisible(mobile, selecting)) RowInlineTarget(
                                        onClick = { menuOpen = true }, label = tr("메일 메뉴")
                                    ) { Icon(Icons.Outlined.MoreHoriz, null, Modifier.size(24.dp), tint = colors.onSurfaceVariant) }
                                }
                            }
                            Spacer(Modifier.height(3.dp))
                            Column(Modifier.fillMaxWidth()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(row.subject, Modifier.weight(1f), style = subjectStyle,
                                        fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (unread) colors.onSurface else colors.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (classification.labels.isNotEmpty()) {
                                        Row(
                                            Modifier.padding(start = 4.dp).widthIn(max = 180.dp),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            classification.labels.forEachIndexed { index, label ->
                                                RowClassificationChip(label, classification.titles.getOrElse(index) { label })
                                            }
                                            if (classification.overflow > 0) RowClassificationChip(
                                                "+${classification.overflow}",
                                                classification.titles.joinToString(", ")
                                            )
                                        }
                                    }
                                }
                                if (showPreviews) {
                                    Spacer(Modifier.height(3.dp))
                                    Row(Modifier.fillMaxWidth().heightIn(min = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(snippet.replace('\n', ' ').ifBlank { "\u00a0" }, Modifier.weight(1f),
                                            style = previewStyle, color = colors.onSurfaceVariant,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                            if (gtdActiveHere || tags.isNotEmpty() || draftStatus != null || autoSpam) {
                                FlowRow(
                                    Modifier.fillMaxWidth().padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    tags.forEach { RowTagBadge(it) }
                                    if (gtdActiveHere) {
                                        val meta = mail.gtdIndex.info[row.id] ?: GtdMetadata(gtdStates, emptyMap(), row.str("date"))
                                        GtdIndicatorsRow(meta)
                                    }
                                    draftStatus?.let { status ->
                                        val retry = status.error.isNotBlank()
                                        Surface(
                                            onClick = { mail.replyDraft(row) },
                                            modifier = Modifier.semantics {
                                                contentDescription = if (retry) tr("답장 초안 다시 찾기") else tr("답장 초안 열기")
                                            },
                                            shape = MaterialTheme.shapes.small,
                                            color = colors.surfaceContainer,
                                            border = BorderStroke(1.dp, colors.outlineVariant)
                                        ) {
                                            Text(tr("임시저장"), Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 16.sp, letterSpacing = 0.sp),
                                                color = colors.primary)
                                        }
                                    }
                                    if (autoSpam) SpamAutoBadge(row, onClick = { openDialog("explain", listOf(row)) })
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = colors.outlineVariant)
                }
                if (hovered && !selecting && hoverQuickActionsEnabled(mail.prefs)) {
                    RowHoverActions(mail, unread, starred, onDone = onDone, onAction = { key ->
                        when (key) {
                            "markRead" -> mail.flag(listOf(row), "read", unread)
                            "star" -> mail.flag(listOf(row), "star", rowStarToggle(row))
                            "archive" -> mail.change(listOf(row), "archive")
                            "snooze" -> openDialog(if (row.snoozed) "resnooze" else "snooze", listOf(row))
                            "delete" -> openDialog("delete", listOf(row))
                            "move" -> openDialog("move", listOf(row))
                        }
                    }, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 4.dp))
                }
            }
        }
        DropdownMenu(menuOpen, { menuOpen = false }) {
            RowActionMenuItems(
                mail = mail, row = row, targets = targets, inlineCard = false, showSelect = true, onDone = onDone,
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
    val configuration = LocalConfiguration.current
    val desktopPointer = pointer.mouse || configuration.touchscreen == Configuration.TOUCHSCREEN_NOTOUCH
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
                    onDoubleClick = if (desktopPointer) ({ if (!mail.rowSelectionActive()) mail.detachRow(row) }) else null,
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
                        Icon(Icons.Outlined.MoreHoriz, tr("메일 메뉴"), Modifier.size(18.dp),
                            tint = colors.onSurfaceVariant)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(row.subject, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    SpamAutoBadge(row, onClick = { openDialog("explain", listOf(row)) })
                }
                if (gtdStates.isNotEmpty() && mail.pluginActive("gtd") &&
                    mail.accounts.any { it.id == row.str("account_id") && it.gtdActive && it.optBoolean("enabled", true) }) {
                    GtdIndicatorsRow(mail.gtdIndex.info[row.id] ?: GtdMetadata(gtdStates, emptyMap(), row.str("date")))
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
