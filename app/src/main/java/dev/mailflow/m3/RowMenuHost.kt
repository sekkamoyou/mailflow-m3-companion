package dev.mailflow.m3

import android.view.KeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

// The opener can leave the LazyColumn while mail is loading. Keep the popup, dialogs,
// scroll position and Save Document launcher with the list, independent of that row.
private val LocalRowMenu = staticCompositionLocalOf<RowMenuController?> { null }

internal class RowMenuRequest(
    val row: JSONObject,
    val anchor: IntOffset,
    val inline: Boolean,
    val action: String,
    val query: MailQuery,
    val selection: Set<String>,
    val listed: Boolean,
    val checkedLocations: Map<String, Pair<String, String>>,
)

private fun checkedLocations(rows: List<JSONObject>, selected: Set<String>): Map<String, Pair<String, String>> =
    if (selected.size < 2) emptyMap() else rows.asSequence().filter { it.id in selected }
        .associate { it.id to (it.str("account_id") to it.str("folder")) }

internal class RowMenuController(val mail: Mailbox) {
    var request by mutableStateOf<RowMenuRequest?>(null)
        private set

    fun open(row: JSONObject, anchor: IntOffset, inline: Boolean, action: String) {
        if (mail.page != Page.MAIL || mail.composing != null || (inline && mail.rowSelectionActive())) return
        val rows = if (inline) mail.inlineMessages else mail.messages
        request = RowMenuRequest(row, anchor, inline, action, mail.query, mail.selection.toSet(),
            rows.any { it.id == row.id }, checkedLocations(rows, mail.selection))
    }

    fun close() { request = null }
}

@Composable
internal fun RowMenuHost(mail: Mailbox, content: @Composable () -> Unit) {
    val menu = remember(mail) { RowMenuController(mail) }
    CompositionLocalProvider(LocalRowMenu provides menu, content = content)
    ActiveRowMenu(menu)
}

@Composable
internal fun rememberRowMenu(mail: Mailbox): RowMenuController {
    val host = LocalRowMenu.current
    if (host != null && host.mail === mail) return host
    // Standalone rows in previews or isolated screens.
    val menu = remember(mail) { RowMenuController(mail) }
    ActiveRowMenu(menu)
    return menu
}

internal fun RowPointer.anchor(): IntOffset {
    val layout = coordinates?.takeIf { it.isAttached } ?: return IntOffset.Zero
    return layout.localToWindow(press ?: Offset(layout.size.width / 2f, layout.size.height / 2f)).round()
}

@Composable
internal fun Modifier.rowMenuInput(pointer: RowPointer, enabled: Boolean = true, open: () -> Unit): Modifier =
    onGloballyPositioned { pointer.coordinates = it }
        .rowPointerInput(pointer) { if (enabled) open() }
        .onPreviewKeyEvent {
            val key = it.nativeKeyEvent
            if (enabled && (key.keyCode == KeyEvent.KEYCODE_MENU ||
                    (key.keyCode == KeyEvent.KEYCODE_F10 && key.isShiftPressed))) {
                if (key.action == KeyEvent.ACTION_UP) {
                    pointer.press = null
                    open()
                }
                true
            } else false
        }

internal fun rowMenuPosition(anchor: IntOffset, bounds: IntRect, size: IntSize, mobile: Boolean): IntOffset {
    val right = (bounds.right - size.width).coerceAtLeast(bounds.left)
    val bottom = (bounds.bottom - size.height).coerceAtLeast(bounds.top)
    if (mobile) return IntOffset(bounds.left, bounds.top + (bottom - bounds.top) / 2)
    val x = if (anchor.x > right) anchor.x - size.width else anchor.x
    val y = if (anchor.y > bottom) anchor.y - size.height else anchor.y
    return IntOffset(x.coerceIn(bounds.left, right), y.coerceIn(bounds.top, bottom))
}

private class RowMenuPosition(
    val anchor: IntOffset, val safe: IntRect, val mobile: Boolean
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize
    ): IntOffset = rowMenuPosition(anchor, safe, popupContentSize, mobile)
}

@Composable
internal fun RowMenuPanel(
    anchor: IntOffset, mobile: Boolean, onBack: () -> Unit, content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val size = LocalWindowInfo.current.containerSize
    val insets = WindowInsets.safeDrawing
    val direction = LocalLayoutDirection.current
    val gap = with(density) { (if (mobile) 12.dp else 8.dp).roundToPx() }
    val safe = IntRect(insets.getLeft(density, direction) + gap, insets.getTop(density) + gap,
        size.width - insets.getRight(density, direction) - gap, size.height - insets.getBottom(density) - gap)
    val width = with(density) { minOf(if (mobile) 340.dp else 320.dp, safe.width.coerceAtLeast(1).toDp()) }
    val maxHeight = with(density) {
        val cap = if (mobile) (size.height * .8f).toInt() else size.height
        minOf(cap, safe.height).coerceAtLeast(1).toDp()
    }
    val provider = remember(anchor, safe, mobile) { RowMenuPosition(anchor, safe, mobile) }
    Popup(popupPositionProvider = provider, onDismissRequest = onBack,
        properties = PopupProperties(focusable = true)) {
        Surface(
            modifier = Modifier.width(width).heightIn(max = maxHeight).onPreviewKeyEvent {
                when (it.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                        if (it.type == KeyEventType.KeyUp) onBack()
                        true
                    }
                    else -> false
                }
            },
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shape = RoundedCornerShape(10.dp), shadowElevation = 8.dp
        ) { content() }
    }
}

@Composable
private fun ActiveRowMenu(menu: RowMenuController) {
    val mail = menu.mail
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (_, save) = attachmentSaveAction(mail.api, emptyList())
    val request = menu.request ?: return
    val rows = if (request.inline) mail.inlineMessages else mail.messages
    val current = rows.firstOrNull { it.id == request.row.id }
    val row = current ?: request.row
    if (mail.page != Page.MAIL || mail.composing != null || request.query != mail.query ||
        request.selection != mail.selection || (request.inline && mail.rowSelectionActive()) ||
        request.checkedLocations != checkedLocations(rows, mail.selection) ||
        (request.listed && current == null) || row.str("account_id") != request.row.str("account_id") ||
        row.str("folder") != request.row.str("folder")) {
        SideEffect { if (menu.request === request) menu.close() }
        return
    }
    key(request) {
        var view by remember { mutableStateOf(request.action) }
        val scroll = rememberScrollState()
        val mobile = rowsMatchMobile(with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp().value.toInt() })
        fun back() {
            if (request.action.isNotEmpty() || view.isEmpty()) menu.close()
            else view = if (view == "sender") "category" else ""
        }
        fun targets(action: String) = rowMenuTargets(row, rows, request.selection, action)
        fun printRow() {
            scope.launch {
                try {
                    val body = mail.body?.takeIf { mail.current?.id == row.id }
                        ?: mail.api.request("GET", "/mail/messages/${encode(row.id)}/body") as JSONObject
                    printMail(context, row, body, mail.api)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { mail.show(e.userMessage()) }
            }
        }
        when (view) {
            "", "category", "find", "gtd" -> RowMenuPanel(request.anchor, mobile, ::back) {
                Column(Modifier.verticalScroll(if (view.isEmpty()) scroll else rememberScrollState())
                    .onPreviewKeyEvent { event ->
                        if (view.isNotEmpty() && event.key == Key.DirectionLeft) {
                            if (event.type == KeyEventType.KeyUp) back()
                            true
                        } else false
                    }.padding(vertical = 4.dp)) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Text(row.subject, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Text(rowHeaderIdentity(row.str("from_name"), row.str("from_email")),
                            style = MaterialTheme.typography.labelSmall, maxLines = 1,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, overflow = TextOverflow.Ellipsis)
                    }
                    HorizontalDivider()
                    if (view.isEmpty()) {
                        RowActionMenuItems(mail, row, ::targets, request.inline, mobile,
                            onNavigate = { view = it }, onPrint = ::printRow, onSaveEml = {
                                save("/mail/messages/${encode(row.id)}/raw.eml", "${row.subject.take(72)}.eml")
                            }, onDismiss = menu::close)
                    } else {
                        DropdownMenuItem(text = { Text(tr("뒤로")) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ArrowBack, null) }, onClick = ::back)
                        HorizontalDivider()
                        when (view) {
                            "find" -> RowSearchItems(mail, row, menu::close)
                            "category" -> {
                                categories.forEach { (id, name) ->
                                    DropdownMenuItem(text = { Text(name) }, onClick = {
                                        menu.close()
                                        mail.change(listOf(row), "category", id)
                                    })
                                }
                                if (row.str("from_email").matches(directoryAddress)) {
                                    HorizontalDivider()
                                    DropdownMenuItem(text = { Text(tr("이 발신자 자동 분류")) }, onClick = { view = "sender" })
                                }
                            }
                            "gtd" -> RowGtdItems(mail, row, menu::close)
                        }
                    }
                }
            }
            "headers" -> RowHeadersDialog(mail, row, ::back)
            "tags" -> TagDialog(mail, row.id, ::back)
            // Row commands act on the displayed sender. Reader actions may use reply_from_email.
            "sender" -> CategorySenderRule(mail, row.with("reply_from_email", ""), ::back)
            "block" -> BlockSenderDialog(mail, row.str("from_email").trim(), menu::close)
            "snooze", "resnooze" -> SnoozePicker(::back) { instant ->
                menu.close()
                if (row.snoozed) mail.change(listOf(row), "resnooze", instant.toString())
                else mail.snooze(row, instant.toString(), fromReader = false)
            }
            "move", "copy" -> {
                val selected = targets(view)
                MailFolderDialog(mail, selected, view, ::back, onGtdClassified = menu::close) { path ->
                    menu.close()
                    mail.change(selected, view, path)
                }
            }
            else -> MailActionDialog(mail, targets(view), view, close = menu::close)
        }
    }
}
