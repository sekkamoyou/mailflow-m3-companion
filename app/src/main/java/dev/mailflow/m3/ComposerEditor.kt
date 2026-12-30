package dev.mailflow.m3

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.outlined.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

internal class ComposeCursor {
    var selection by mutableStateOf(TextRange.Zero)
    var typing by mutableStateOf<Set<Format>?>(null)
    var typingValues by mutableStateOf<Map<Format, String>>(emptyMap())
    var defaultValues by mutableStateOf<Map<Format, String>>(emptyMap())
    var composition by mutableStateOf<TextRange?>(null)
    var focusAfterObject by mutableStateOf<Int?>(null)
    private val previous = mutableStateListOf<MailDocument>()
    private val next = mutableStateListOf<MailDocument>()
    private var lastTyping = 0L
    val canUndo get() = previous.isNotEmpty()
    val canRedo get() = next.isNotEmpty()

    fun clearHistory() {
        previous.clear()
        next.clear()
        lastTyping = 0L
        defaultValues = emptyMap()
        place(0)
    }

    fun record(document: MailDocument, typing: Boolean = false) {
        val now = System.nanoTime()
        if (!typing || now - lastTyping > 750_000_000L || previous.isEmpty()) {
            previous.add(document)
            if (previous.size > 24) previous.removeAt(0)
        }
        lastTyping = if (typing) now else 0L
        next.clear()
    }

    fun restore(current: MailDocument, undo: Boolean): MailDocument {
        val stack = if (undo) previous else next
        if (stack.isEmpty()) return current
        val target = stack.removeAt(stack.lastIndex)
        (if (undo) next else previous).add(current)
        place(selection.end.coerceAtMost(target.text.length))
        lastTyping = 0L
        return target
    }

    fun place(pos: Int) {
        selection = TextRange(pos)
        typing = null
        typingValues = emptyMap()
        composition = null
        focusAfterObject = null
    }

    fun insert(body: MailDocument, part: MailDocument): MailDocument {
        val start = selection.min.coerceAtMost(body.text.length)
        val end = selection.max.coerceAtMost(body.text.length)
        place(start + part.text.length)
        if (part.marks.any { it.embedded }) focusAfterObject = selection.end
        return body.replace(start, end, part)
    }
}

internal fun MailDocument.visual(
    color: Color,
    quoteBackground: Color = color.copy(alpha = 0.08f),
    quoteText: Color? = null
) = buildAnnotatedString {
    append(this@visual.text)
    for (quote in quoteLines(this@visual.text)) {
        val start = quote.start.coerceIn(0, length)
        val end = quote.end.coerceIn(start, length)
        val markerEnd = quote.markerEnd.coerceIn(start, length)
        val contentStart = quote.contentStart.coerceIn(start, end)
        if (end > start) addStyle(SpanStyle(background = quoteBackground), start, end)
        if (contentStart < end) addStyle(
            SpanStyle(fontStyle = FontStyle.Italic, color = quoteText ?: Color.Unspecified),
            contentStart, end
        )
        if (markerEnd > start) addStyle(
            SpanStyle(color = color, fontWeight = FontWeight.Bold, background = quoteBackground),
            start, markerEnd
        )
    }
    for (mark in marks) {
        if (mark.end > length || mark.end < mark.start) continue
        val style = when (mark.kind) {
            Format.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
            Format.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
            Format.UNDERLINE -> SpanStyle(textDecoration = TextDecoration.Underline)
            Format.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            Format.CODE -> SpanStyle(fontFamily = FontFamily.Monospace, background = Color(0x1F888888))
            Format.CODEBLOCK -> SpanStyle(fontFamily = FontFamily.Monospace, background = Color(0x14888888))
            Format.HEADING -> SpanStyle(fontWeight = FontWeight.Bold, fontSize = when (mark.value) {
                "1" -> 24.sp; "2" -> 21.sp; "3" -> 18.sp; "4" -> 16.sp; else -> 15.sp
            })
            Format.RULE -> SpanStyle(color = color)
            Format.LINK -> SpanStyle(color = color, textDecoration = TextDecoration.Underline)
            Format.IMAGE, Format.TABLE -> SpanStyle(color = color, fontWeight = FontWeight.Bold)
            Format.COLOR -> SpanStyle(color = parseHexColor(mark.value) ?: color)
            Format.HIGHLIGHT -> SpanStyle(color = Color.Black, background = parseHexColor(mark.value) ?: Color.Yellow)
            Format.SIZE -> SpanStyle(fontSize = (mark.value.dropLast(2).toIntOrNull() ?: 16).sp)
            Format.FONT -> SpanStyle(fontFamily = composeFontFamily(mark.value))
            Format.ALIGN -> {
                val alignment = when (mark.value) {
                    "right" -> TextAlign.Right
                    "center" -> TextAlign.Center
                    "justify" -> TextAlign.Justify
                    else -> TextAlign.Left
                }
                addStyle(ParagraphStyle(textAlign = alignment), mark.start.coerceAtLeast(0), mark.end.coerceAtMost(length))
                continue
            }
            Format.DIRECTION -> {
                directionTextDirection(mark.value)?.let { direction ->
                    addStyle(ParagraphStyle(textDirection = direction), mark.start.coerceAtLeast(0), mark.end.coerceAtMost(length))
                }
                continue
            }
        }
        if (mark.end > mark.start) addStyle(style, mark.start.coerceAtLeast(0), mark.end.coerceAtMost(length))
    }
}

internal fun parseHexColor(value: String): Color? {
    val raw = value.trim().removePrefix("#")
    if (raw.length != 6 || raw.any { it !in "0123456789abcdefABCDEF" }) return null
    return raw.toLongOrNull(16)?.let { Color(it or 0xFF000000L) }
}

internal fun composeFontFamily(value: String): FontFamily {
    val lower = value.lowercase()
    return when {
        "mono" in lower || "courier" in lower || "consolas" in lower -> FontFamily.Monospace
        "serif" in lower && "sans-serif" !in lower -> FontFamily.Serif
        "garamond" in lower || "georgia" in lower || "palatino" in lower || "times" in lower -> FontFamily.Serif
        "cursive" in lower -> FontFamily.Cursive
        else -> FontFamily.SansSerif
    }
}

internal val COMPOSE_FONT_CHOICES = listOf(
    "" to "기본",
    "Arial, Helvetica, sans-serif" to "Arial",
    "Calibri, Candara, \"Segoe UI\", sans-serif" to "Calibri",
    "\"Helvetica Neue\", Helvetica, Arial, sans-serif" to "Helvetica Neue",
    "Optima, Candara, \"Noto Sans\", sans-serif" to "Optima",
    "\"Segoe UI\", system-ui, sans-serif" to "Segoe UI",
    "Tahoma, Geneva, sans-serif" to "Tahoma",
    "\"Trebuchet MS\", Helvetica, sans-serif" to "Trebuchet MS",
    "Verdana, Geneva, sans-serif" to "Verdana",
    "Garamond, \"Times New Roman\", serif" to "Garamond",
    "Georgia, serif" to "Georgia",
    "\"Palatino Linotype\", \"Book Antiqua\", Palatino, serif" to "Palatino",
    "\"Times New Roman\", Times, serif" to "Times New Roman",
    "Consolas, \"Courier New\", monospace" to "Consolas",
    "\"Courier New\", Courier, monospace" to "Courier New",
    "\"Comic Sans MS\", \"Comic Sans\", cursive" to "Comic Sans MS",
    "Impact, Haettenschweiler, \"Arial Narrow Bold\", sans-serif" to "Impact"
)
internal val COMPOSE_FONT_SIZES = listOf("10px", "11px", "12px", "13px", "14px", "16px", "18px", "20px", "24px", "28px", "36px")
private val TEXT_COLORS = listOf(
    "#000000", "#444444", "#888888", "#ffffff", "#e03131", "#f76707", "#f59f00",
    "#2f9e44", "#1971c2", "#7048e8", "#c2255c"
)
private val HIGHLIGHT_COLORS = listOf(
    "#ffd43b", "#ffa94d", "#ff8787", "#f783ac", "#da77f2", "#748ffc",
    "#ffd8e4", "#38d9a9", "#69db7c", "#a9e34b"
)

internal object ComposeStylePrefs {
    private const val FILE = "compose_style"
    const val FAMILY = "mailflow_compose_font_family"
    const val SIZE = "mailflow_compose_font_size"
    const val DEFAULT_SIZE = "14px"
    fun family(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(FAMILY, "").orEmpty()
    fun size(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(SIZE, DEFAULT_SIZE).orEmpty().ifBlank { DEFAULT_SIZE }
    fun save(context: Context, family: String? = null, size: String? = null) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit {
            if (family != null) {
                if (family.isBlank()) remove(FAMILY) else putString(FAMILY, family)
            }
            if (size != null) putString(SIZE, size)
        }
    }
}

private data class M3FormatTool(
    val key: String,
    val icon: ImageVector,
    val label: String,
    val canClick: Boolean = true,
    val selected: Boolean? = null,
    val action: () -> Unit
)

@Composable
internal fun FormattingBar(
    document: MailDocument,
    cursor: ComposeCursor,
    enabled: Boolean,
    onChange: (MailDocument) -> Unit,
    focusToolbar: Int = 0,
    plainText: Boolean = false,
    maxGifBytes: Int = EDITOR_GIF_BYTES,
    maxImageBytes: Long = 5L * 1024 * 1024,
    applyRememberedStyle: Boolean = false,
    rememberStyle: Boolean = true,
    templatePicker: (@Composable ((String) -> Unit, () -> Unit) -> Unit)? = null,
    sourceActions: (@Composable ((String) -> Unit) -> Unit)? = null,
    compactHeader: Boolean = false,
    onAttach: (() -> Unit)? = null,
    signatureControl: (@Composable () -> Unit)? = null,
    sourceState: MutableState<Boolean>? = null,
    composeMoreActions: (@Composable () -> Unit)? = null
) {
    if (plainText) return
    val context = LocalContext.current
    val resolver = context.applicationContext.contentResolver
    val scope = rememberCoroutineScope()
    var savedFamily by remember { mutableStateOf(ComposeStylePrefs.family(context)) }
    var savedSize by remember { mutableStateOf(ComposeStylePrefs.size(context)) }
    if (applyRememberedStyle) {
        val blank = document.text.isEmpty() && document.marks.isEmpty() && document.source == null
        LaunchedEffect(blank) {
            if (blank && cursor.typing == null && cursor.defaultValues.isEmpty()) {
                val values = mutableMapOf<Format, String>()
                values[Format.SIZE] = savedSize.ifBlank { ComposeStylePrefs.DEFAULT_SIZE }
                if (savedFamily.isNotBlank()) values[Format.FONT] = savedFamily
                cursor.defaultValues = values
            }
        }
    }
    fun change(value: MailDocument) {
        cursor.record(document)
        onChange(value)
    }
    var savedRange by remember { mutableStateOf<TextRange?>(null) }
    val range = savedRange ?: cursor.selection
    val start = range.min.coerceAtMost(document.text.length)
    val end = range.max.coerceAtMost(document.text.length)
    fun release() {
        cursor.selection = TextRange(start, end)
        savedRange = null
    }
    val active = cursor.typing ?: document.active(start, end)
    val lineBounds = document.lineBounds(start)
    val lineStart = lineBounds.first
    val lineEnd = document.lineBounds(if (end > start) end - 1 else end).second
    fun lineMarkValue(kind: Format): String =
        cursor.typingValues[kind] ?: document.marks.find { it.kind == kind && it.start < maxOf(lineEnd, lineStart + 1) && it.end > lineStart }
            ?.value.orEmpty()
    val currentHeading = lineMarkValue(Format.HEADING)
    val currentAlign = lineMarkValue(Format.ALIGN)
    val currentDirection = document.directionAt(start)
    val quoteActive = document.text.substring(lineStart, lineEnd).split('\n').any { it.startsWith("> ") }
    val codeBlockActive = document.marks.any { it.kind == Format.CODEBLOCK && it.end > lineStart && it.start < maxOf(lineEnd, lineStart + 1) }

    var link by remember { mutableStateOf<String?>(null) }
    var styles by remember { mutableStateOf(false) }
    var styleAnchor by remember { mutableStateOf("styles") }
    var table by remember { mutableStateOf(false) }
    var tablePick by remember { mutableStateOf(false) }
    val localSource = remember { mutableStateOf(false) }
    var source by (sourceState ?: localSource)
    var emoji by remember { mutableStateOf(false) }
    var headingMenu by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var imageError by remember { mutableStateOf("") }
    var focusedKey by remember { mutableStateOf<String?>(null) }
    val focusers = remember { mutableMapOf<String, FocusRequester>() }
    fun focuser(key: String): FocusRequester = focusers.getOrPut(key) { FocusRequester() }
    val latestDocument by rememberUpdatedState(document)
    val latestChange by rememberUpdatedState(::change)
    val canChange by rememberUpdatedState(enabled)

    fun importImage(uri: android.net.Uri, point: TextRange) {
        if (!canChange) return
        scope.launch {
            loading = true
            imageError = ""
            try {
                val image = withContext(Dispatchers.IO) {
                    prepareEditorImage(resolver, uri, maxWidth = 800, maxBytes = maxImageBytes, maxGifBytes = maxGifBytes)
                }
                if (canChange) {
                    val base = latestDocument
                    if (base == document) cursor.selection = point
                    cursor.record(base)
                    val next = cursor.insert(base, MailDocument.image(image.src, image.width))
                    latestChange(next)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                imageError = e.userMessage()
            } finally {
                loading = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        release()
        if (uri == null || !enabled) return@rememberLauncherForActivityResult
        importImage(uri, cursor.selection)
    }

    fun toggle(kind: Format) {
        // Selection and the toolbar click can arrive before the next composition.
        val current = savedRange ?: cursor.selection
        val from = current.min.coerceIn(0, document.text.length)
        val to = current.max.coerceIn(from, document.text.length)
        if (from != to) {
            change(document.toggle(kind, from, to))
            return
        }
        val marks = cursor.typing ?: document.active(from, to)
        val next = if (kind in marks) marks - kind else marks + kind
        cursor.typing = next
        cursor.typingValues = cursor.typingValues.filterKeys { it in next }
    }

    fun applyInlineStyle(kind: Format, value: String) {
        release()
        if (start == end) {
            if (value.isEmpty()) {
                if (lineStart < lineEnd) change(document.clearMark(kind, lineStart, lineEnd))
                else {
                    cursor.typing = active - kind
                    cursor.typingValues = cursor.typingValues - kind
                }
            } else if (lineStart < lineEnd) {
                val cleared = document.clearMark(kind, lineStart, lineEnd)
                change(cleared.copy(marks = cleared.marks + Mark(lineStart, lineEnd, kind, value), source = null))
            } else {
                cursor.typing = active + kind
                cursor.typingValues = cursor.typingValues + (kind to value)
            }
        } else {
            val next = if (value.isEmpty()) document.clearMark(kind, start, end)
            else {
                val cleared = document.clearMark(kind, start, end)
                if (value.isNotEmpty()) cleared.copy(marks = cleared.marks + Mark(start, end, kind, value), source = null) else cleared
            }
            change(next)
        }
        if (rememberStyle) {
            if (kind == Format.FONT) {
                savedFamily = value
                ComposeStylePrefs.save(context, family = value)
            } else if (kind == Format.SIZE) {
                savedSize = value
                ComposeStylePrefs.save(context, size = value)
            }
        }
        styles = false
    }
    fun applyBlock(kind: Format, value: String = "") {
        release()
        change(document.block(kind, start, end, value))
        styles = false
    }
    fun applyDirection(value: String) {
        release()
        val next = document.setDirection(start, end, value)
        if (next != document) change(next)
    }
    fun toggleQuote() {
        release()
        val next = document.quote(start, end)
        if (next == document) return
        val delta = next.text.length - document.text.length
        cursor.place((end + delta).coerceIn(0, next.text.length))
        change(next)
    }
    fun toggleCodeBlock() {
        release()
        change(document.block(Format.CODEBLOCK, start, end))
    }
    fun insertTablePreset(rows: Int, columns: Int) {
        release()
        val part = MailDocument("▦", listOf(Mark(0, 1, Format.TABLE, newTableMarkup(rows, columns))))
        change(cursor.insert(document, part))
        tablePick = false
        table = false
    }
    fun insertRule() {
        release()
        val at = end.coerceIn(0, document.text.length)
        val before = if (at > 0 && document.text[at - 1] != '\n') "\n" else ""
        val part = MailDocument("$before———", listOf(Mark(before.length, before.length + 3, Format.RULE)))
        change(cursor.insert(document, part))
    }
    fun indent(delta: Int) {
        release()
        val next = document.indent(start, end, delta)
        if (next == document) return
        val shift = next.text.length - document.text.length
        cursor.place((end + shift).coerceIn(0, next.text.length))
        change(next)
    }
    fun pasteClipboard() {
        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
        val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        if (item == null) {
            imageError = tr("클립보드에 삽입할 내용이 없습니다.")
            return
        }
        val html = item.htmlText
        val text = runCatching { item.coerceToText(context)?.toString() }.getOrNull().orEmpty()
        val uri = clipboardImageUri(resolver, clip)
        if (uri != null && !clipboardHasTableHtml(html)) {
            val point = TextRange(start, end)
            val target = uri
            cursor.selection = point
            importImage(target, point)
            return
        }
        val fragment = pastedFragment(html, text)
        if (fragment.text.isEmpty() && fragment.embeds.isEmpty() && fragment.source == null) {
            imageError = tr("클립보드에 삽입할 내용이 없습니다.")
            return
        }
        release()
        change(cursor.insert(document, fragment))
    }
    fun returnToBody() {
        release()
        val pos = cursor.selection.end.coerceIn(0, document.text.length)
        cursor.selection = TextRange(pos)
        cursor.focusAfterObject = pos
    }

    val focusOrder = listOf(
        "bold", "italic", "underline", "strike", "styles", "heading", "ltr", "rtl", "quote", "code", "codeblock", "rule",
        "link", "emoji", "image", "paste", "table", "source",
        "bullet", "ordered", "outdent", "indent", "clear", "undo", "redo"
    )
    fun canUse(key: String): Boolean = when (key) {
        "undo" -> enabled && cursor.canUndo
        "redo" -> enabled && cursor.canRedo
        "image", "paste" -> enabled && !loading
        else -> enabled
    }
    fun focusKey(key: String): Boolean {
        val requester = focusers[key] ?: return false
        return runCatching { requester.requestFocus() }.getOrDefault(false)
    }
    LaunchedEffect(focusToolbar) {
        if (focusToolbar > 0) focusOrder.firstOrNull(::canUse)?.let(::focusKey)
    }
    fun toolbarKeys(compact: Boolean, showMore: Boolean): List<String> {
        val visible = m3ComposeVisibleToolKeys(compact, showMore)
        return focusOrder.filter { it in visible && canUse(it) && focusers.containsKey(it) }
    }
    fun handleToolbarKey(event: KeyEvent, compact: Boolean, showMore: Boolean): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        val keys = toolbarKeys(compact, showMore)
        if (event.isAltPressed && event.key == Key.F10) {
            keys.firstOrNull()?.let(::focusKey)
            return true
        }
        return when (event.key) {
            Key.DirectionRight, Key.DirectionLeft -> {
                if (keys.isEmpty()) return false
                val current = keys.indexOf(focusedKey)
                val next = if (event.key == Key.DirectionRight)
                    if (current < 0) 0 else (current + 1) % keys.size
                else if (current < 0) keys.lastIndex else (current - 1 + keys.size) % keys.size
                focusKey(keys[next])
                true
            }
            Key.MoveHome -> { keys.firstOrNull()?.let(::focusKey); true }
            Key.MoveEnd -> { keys.lastOrNull()?.let(::focusKey); true }
            Key.Escape -> { returnToBody(); true }
            else -> false
        }
    }

    @Composable
    fun ToolPopup(key: String) {
        if (key == "table" && tablePick) {
            DropdownMenu(expanded = true, onDismissRequest = { release(); tablePick = false }) {
                for ((rows, columns) in COMPOSE_TABLE_PRESETS) {
                    DropdownMenuItem(
                        text = { Text("${rows}×${columns}") },
                        onClick = { insertTablePreset(rows, columns) }
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(tr("직접 지정")) },
                    onClick = { release(); tablePick = false; table = true }
                )
            }
        }
        if (styles && key == styleAnchor) {
            val currentFamily = cursor.typingValues[Format.FONT]
                ?: document.marks.find { it.kind == Format.FONT && it.start <= start && it.end >= end }?.value
                ?: if (document.text.isEmpty() && document.marks.isEmpty()) (savedFamily.ifBlank { "" }) else ""
            val currentSize = cursor.typingValues[Format.SIZE]
                ?: document.marks.find { it.kind == Format.SIZE && it.start <= start && it.end >= end }?.value
                ?: if (document.text.isEmpty() && document.marks.isEmpty()) savedSize else ComposeStylePrefs.DEFAULT_SIZE
            val activeColor = cursor.typingValues[Format.COLOR]
                ?: document.marks.find { it.kind == Format.COLOR && it.start <= start && it.end >= end }?.value.orEmpty()
            val activeHighlight = cursor.typingValues[Format.HIGHLIGHT]
                ?: document.marks.find { it.kind == Format.HIGHLIGHT && it.start <= start && it.end >= end }?.value.orEmpty()
            StyleOptions(
                line = start == end, active = active, currentFamily = currentFamily, currentSize = currentSize,
                activeColor = activeColor, activeHighlight = activeHighlight, currentAlign = currentAlign,
                currentHeading = currentHeading, quoteActive = quoteActive, codeBlockActive = codeBlockActive,
                dismiss = { release(); styles = false },
                chooseFont = { applyInlineStyle(Format.FONT, it) },
                chooseSize = { applyInlineStyle(Format.SIZE, it) },
                chooseColor = { applyInlineStyle(Format.COLOR, it) },
                chooseHighlight = { applyInlineStyle(Format.HIGHLIGHT, it) },
                clearHighlight = {
                    release()
                    if (start == end) change(document.clearMark(Format.HIGHLIGHT, lineStart, lineEnd))
                    else change(document.clearMark(Format.HIGHLIGHT, start, end))
                    styles = false
                },
                chooseAlign = { applyBlock(Format.ALIGN, it) },
                chooseHeading = { applyBlock(Format.HEADING, it) },
                chooseQuote = { toggleQuote(); styles = false },
                chooseCodeBlock = { toggleCodeBlock(); styles = false }
            )
        }
        if (key == "link") link?.let { value ->
            val existing = document.marks.find { it.kind == Format.LINK && it.start <= start && end <= it.end }
            val first = if (existing != null && start == end) existing.start else start
            val last = if (existing != null && start == end) existing.end else end
            val normalized = normalizeMailLink(value)
            ComposeFormattingPopup(
                onDismissRequest = { release(); link = null },
                title = { Text(tr("링크")) },
                text = {
                    Column {
                        OutlinedTextField(value, { link = it }, singleLine = true, label = { Text(tr("링크 주소")) })
                        if (value.isNotBlank() && normalized == null) Text(tr("지원하지 않는 링크 주소입니다."),
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        if (existing != null) TextButton({
                            release()
                            change(document.clearMark(Format.LINK, existing.start, existing.end))
                            link = null
                        }) { Text(tr("링크 삭제")) }
                    }
                },
                confirmButton = {
                    TextButton({
                        val href = normalized ?: return@TextButton
                        release()
                        if (first == last) {
                            change(cursor.insert(document, MailDocument(href, listOf(Mark(0, href.length, Format.LINK, href)))))
                        } else {
                            val cleared = document.clearMark(Format.LINK, first, last)
                            change(cleared.copy(marks = cleared.marks + Mark(first, last, Format.LINK, href), source = null))
                        }
                        link = null
                    }, enabled = normalized != null) { Text(tr("적용")) }
                },
                dismissButton = { TextButton({ release(); link = null }) { Text(tr("취소")) } })
        }
    }

    @Composable
    fun ToolIcon(key: String, icon: ImageVector, label: String, canClick: Boolean = enabled, selected: Boolean? = null, action: () -> Unit) {
        val modifier = Modifier.focusRequester(focuser(key)).onFocusChanged { if (it.isFocused) focusedKey = key }
        Box {
            if (selected != null) {
                IconToggleButton(checked = selected, onCheckedChange = { if (canClick) action() }, enabled = canClick, modifier = modifier) {
                    Icon(icon, label)
                }
            } else {
                IconButton(onClick = { if (canClick) action() }, enabled = canClick, modifier = modifier) { Icon(icon, label) }
            }
            ToolPopup(key)
        }
    }

    var showMore by remember { mutableStateOf(false) }
    val tools = listOf(
        M3FormatTool("bold", Icons.Outlined.FormatBold, tr("굵게"), selected = Format.BOLD in active) {
            toggle(Format.BOLD)
        },
        M3FormatTool("italic", Icons.Outlined.FormatItalic, tr("기울임"), selected = Format.ITALIC in active) {
            toggle(Format.ITALIC)
        },
        M3FormatTool("underline", Icons.Outlined.FormatUnderlined, tr("밑줄"), selected = Format.UNDERLINE in active) {
            toggle(Format.UNDERLINE)
        },
        M3FormatTool("strike", Icons.Outlined.StrikethroughS, tr("취소선"), selected = Format.STRIKE in active) {
            toggle(Format.STRIKE)
        },
        M3FormatTool("styles", Icons.Outlined.FormatColorText, tr("글꼴 및 정렬")) {
            savedRange = cursor.selection; styleAnchor = "styles"; styles = true
        },
        M3FormatTool("heading", Icons.Outlined.Title, tr("문단 스타일")) {
            savedRange = cursor.selection; styleAnchor = "heading"; styles = true
        },
        M3FormatTool("ltr", Icons.Outlined.FormatTextdirectionLToR, tr("왼쪽에서 오른쪽으로"), selected = currentDirection == "ltr") {
            applyDirection("ltr")
        },
        M3FormatTool("rtl", Icons.Outlined.FormatTextdirectionRToL, tr("오른쪽에서 왼쪽으로"), selected = currentDirection == "rtl") {
            applyDirection("rtl")
        },
        M3FormatTool("quote", Icons.Outlined.FormatQuote, tr("인용"), selected = quoteActive) { toggleQuote() },
        M3FormatTool("code", Icons.Outlined.Code, tr("인라인 코드"), selected = Format.CODE in active) {
            toggle(Format.CODE)
        },
        M3FormatTool("codeblock", Icons.Outlined.Terminal, tr("코드 블록"), selected = codeBlockActive) { toggleCodeBlock() },
        M3FormatTool("rule", Icons.Outlined.HorizontalRule, tr("수평 구분선")) { insertRule() },
        M3FormatTool("link", Icons.Outlined.Link, tr("링크 삽입"), selected = Format.LINK in active) {
            savedRange = cursor.selection
            link = document.marks.find { it.kind == Format.LINK && it.start <= start && end <= it.end }?.value
                ?: document.marks.find { it.kind == Format.LINK && start in it.start..it.end }?.value
                ?: "https://"
        },
        M3FormatTool("emoji", Icons.Outlined.EmojiEmotions, tr("이모지")) {
            savedRange = cursor.selection; emoji = true
        },
        M3FormatTool("image", Icons.Outlined.Image, tr("본문 이미지 삽입"), canClick = enabled && !loading) {
            savedRange = cursor.selection
            picker.launch("image/*")
        },
        M3FormatTool("paste", Icons.Outlined.ContentPaste, tr("클립보드에서 붙여넣기"), canClick = enabled && !loading) {
            pasteClipboard()
        },
        M3FormatTool("table", Icons.Outlined.TableChart, tr("표 삽입")) {
            savedRange = cursor.selection; tablePick = true
        },
        M3FormatTool("source", Icons.Outlined.Source, tr("HTML 편집"), selected = source) {
            savedRange = cursor.selection; source = true
        },
        M3FormatTool("bullet", Icons.AutoMirrored.Outlined.FormatListBulleted, tr("글머리 기호")) {
            val next = document.list(start, end, false)
            cursor.place((end + next.text.length - document.text.length).coerceIn(0, next.text.length))
            change(next)
        },
        M3FormatTool("ordered", Icons.Outlined.FormatListNumbered, tr("번호 목록")) {
            val next = document.list(start, end, true)
            cursor.place((end + next.text.length - document.text.length).coerceIn(0, next.text.length))
            change(next)
        },
        M3FormatTool("outdent", Icons.AutoMirrored.Outlined.FormatIndentDecrease, tr("내어쓰기")) { indent(-1) },
        M3FormatTool("indent", Icons.AutoMirrored.Outlined.FormatIndentIncrease, tr("들여쓰기")) { indent(1) },
        M3FormatTool("clear", Icons.Outlined.FormatClear, tr("서식 지우기")) {
            if (start == end) {
                cursor.typing = emptySet()
                cursor.typingValues = emptyMap()
            } else {
                val part = MailDocument(document.text.substring(start, end),
                    document.marks.filter { (it.kind == Format.IMAGE || it.kind == Format.TABLE) && it.start >= start && it.end <= end }
                        .map { it.copy(start = it.start - start, end = it.end - start) })
                change(document.replace(start, end, part))
            }
        },
        M3FormatTool("undo", Icons.AutoMirrored.Outlined.Undo, tr("실행 취소"), canClick = enabled && cursor.canUndo) {
            onChange(cursor.restore(document, true))
        },
        M3FormatTool("redo", Icons.AutoMirrored.Outlined.Redo, tr("다시 실행"), canClick = enabled && cursor.canRedo) {
            onChange(cursor.restore(document, false))
        }
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compactToolbar = m3ComposeToolbarIsCompact(maxWidth.value, compactHeader)
        if (compactHeader && compactToolbar && onAttach != null) {
            val toolByKey = tools.associateBy { it.key }
            @Composable fun CompactTool(key: String, modifier: Modifier = Modifier) {
                val tool = toolByKey[key] ?: return
                Box {
                    M3ComposeToolButton(
                        tool.label, enabled = tool.canClick, selected = tool.selected,
                        modifier = modifier.focusRequester(focuser(key)).onFocusChanged { if (it.isFocused) focusedKey = key },
                        onClick = tool.action
                    ) {
                        Icon(tool.icon, null, Modifier.size(24.dp))
                    }
                    ToolPopup(key)
                }
            }
            Column(Modifier.fillMaxWidth()) {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (imageError.isNotBlank()) Text(imageError, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                Row(
                    Modifier.fillMaxWidth().height(48.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)
                        .semantics { contentDescription = tr("서식") }
                        .onPreviewKeyEvent { handleToolbarKey(it, compactToolbar, showMore) },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    M3ComposeToolButton(
                        tr("굵게"), enabled = enabled, selected = Format.BOLD in active,
                        modifier = Modifier.focusRequester(focuser("bold")).onFocusChanged { if (it.isFocused) focusedKey = "bold" },
                        onClick = { toolByKey["bold"]?.action?.invoke() }
                    ) { Text("B", fontWeight = FontWeight.Bold, fontSize = 14.sp) }
                    M3ComposeToolButton(
                        tr("기울임"), enabled = enabled, selected = Format.ITALIC in active,
                        modifier = Modifier.focusRequester(focuser("italic")).onFocusChanged { if (it.isFocused) focusedKey = "italic" },
                        onClick = { toolByKey["italic"]?.action?.invoke() }
                    ) { Text("I", fontStyle = FontStyle.Italic, fontWeight = FontWeight.Medium, fontSize = 14.sp) }
                    M3ComposeToolButton(tr("파일 첨부"), enabled = enabled, onClick = onAttach) {
                        Icon(Icons.Outlined.AttachFile, null, Modifier.size(24.dp))
                    }
                    CompactTool("link")
                    CompactTool("table")
                    M3ComposeToolButton(tr("추가 서식 도구"), enabled = enabled, selected = showMore,
                        onClick = {
                            showMore = !showMore
                            savedRange = null
                        }
                    ) { Icon(Icons.Outlined.Add, null, Modifier.size(24.dp)) }
                }
                HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
                if (showMore) {
                    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                        composeMoreActions?.invoke()
                        CompactTool("underline")
                        CompactTool("strike")
                        signatureControl?.invoke()
                        CompactTool("styles")
                        CompactTool("ltr")
                        CompactTool("rtl")
                        CompactTool("bullet")
                        CompactTool("ordered")
                        CompactTool("emoji")
                        CompactTool("image")
                        CompactTool("source")
                        CompactTool("quote")
                        CompactTool("code")
                        CompactTool("codeblock")
                        CompactTool("rule")
                        CompactTool("paste")
                        CompactTool("outdent")
                        CompactTool("indent")
                        CompactTool("clear")
                        CompactTool("undo")
                        CompactTool("redo")
                        CompactTool("heading")
                    }
                    HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        } else Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            if (onAttach != null) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    M3ComposeToolButton(tr("파일 첨부"), enabled = enabled, onClick = onAttach) {
                        Icon(Icons.Outlined.AttachFile, null, Modifier.size(24.dp))
                    }
                    signatureControl?.invoke()
                    composeMoreActions?.invoke()
                }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (imageError.isNotBlank()) Text(imageError, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            HorizontalFloatingToolbar(
                expanded = true,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    .onPreviewKeyEvent { handleToolbarKey(it, compactToolbar, showMore) }
            ) {
                Column {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        if (compactToolbar) {
                            for (tool in tools.filter { it.key in M3_COMPOSE_PRIMARY_TOOLS }) {
                                ToolIcon(tool.key, tool.icon, tool.label, canClick = tool.canClick,
                                    selected = tool.selected, action = tool.action)
                            }
                            ToolIcon("more", Icons.Outlined.Add, tr("추가 서식 도구"), selected = showMore) {
                                showMore = !showMore
                            }
                        } else {
                            for (tool in tools) {
                                ToolIcon(tool.key, tool.icon, tool.label, canClick = tool.canClick,
                                    selected = tool.selected, action = tool.action)
                            }
                        }
                    }
                    if (compactToolbar && showMore) {
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            for (tool in tools.filter { it.key !in M3_COMPOSE_PRIMARY_TOOLS }) {
                                ToolIcon(tool.key, tool.icon, tool.label, canClick = tool.canClick,
                                    selected = tool.selected, action = tool.action)
                            }
                        }
                    }
                }
            }
        }
    }
    if (source) HtmlSource(document, templatePicker, sourceActions, { release(); source = false }) {
        savedRange = null
        cursor.place(it.text.length)
        change(it)
        source = false
    }
    if (table) TableEditor(remember { ComposerTable.blank() }, { release(); table = false }) {
        release()
        val part = MailDocument("▦", listOf(Mark(0, 1, Format.TABLE, it)))
        change(cursor.insert(document, part))
        table = false
    }
    if (emoji) {
        EmojiPickerDialog(onDismiss = { release(); emoji = false }) { symbol ->
            release()
            change(cursor.insert(document, MailDocument(symbol)))
            emoji = false
        }
    }
}

// Keep keyboard, selection and dismissal local to the toolbar that opened the popup.
// DropdownMenu supplies the single scroll container even on a short landscape screen.
@Composable
private fun ComposeFormattingPopup(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null
) {
    DropdownMenu(expanded = true, onDismissRequest = onDismissRequest, modifier = Modifier.width(320.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ProvideTextStyle(MaterialTheme.typography.titleSmall, title)
            text()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                dismissButton?.invoke()
                confirmButton()
            }
        }
    }
}

@Composable
private fun StyleOptions(
    line: Boolean, active: Set<Format>, currentFamily: String, currentSize: String,
    activeColor: String, activeHighlight: String, currentAlign: String, currentHeading: String,
    quoteActive: Boolean, codeBlockActive: Boolean,
    dismiss: () -> Unit,
    chooseFont: (String) -> Unit, chooseSize: (String) -> Unit,
    chooseColor: (String) -> Unit, chooseHighlight: (String) -> Unit, clearHighlight: () -> Unit,
    chooseAlign: (String) -> Unit, chooseHeading: (String) -> Unit,
    chooseQuote: () -> Unit, chooseCodeBlock: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var customTarget by remember { mutableStateOf<Format?>(null) }
    @Composable fun section(name: String) {
        Text(name, style = MaterialTheme.typography.labelLarge, color = colors.primary, modifier = Modifier.padding(top = 6.dp))
    }
    ComposeFormattingPopup(onDismissRequest = dismiss, title = { Text(if (line) tr("현재 줄 서식") else tr("선택 영역 서식")) },
        text = {
            Column {
                section(tr("문단 스타일"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val headingChoices = listOf("" to tr("본문")) + (1..6).map { it.toString() to tr("제목 {1}", it) }
                    for ((value, label) in headingChoices) {
                        FilterChip(currentHeading == value, { chooseHeading(value) }, { Text(label) })
                    }
                    FilterChip(quoteActive, { chooseQuote() }, { Text(tr("인용")) })
                    FilterChip(codeBlockActive, { chooseCodeBlock() }, { Text(tr("코드 블록")) })
                }
                section(tr("글꼴"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((value, label) in COMPOSE_FONT_CHOICES) {
                        FilterChip(currentFamily == value, { chooseFont(value) }, { Text(if (value.isEmpty()) tr(label) else label) })
                    }
                }
                section(tr("글자 크기"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (size in COMPOSE_FONT_SIZES) {
                        FilterChip(currentSize == size, { chooseSize(size) }, { Text(size.removeSuffix("px")) })
                    }
                }
                section(tr("글자 색상"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (hex in TEXT_COLORS) {
                        IconButton(onClick = { chooseColor(hex) }, modifier = Modifier.size(38.dp)) {
                            Box(Modifier.size(24.dp).background(parseHexColor(hex) ?: Color.Black, CircleShape)
                                .border(if (activeColor == hex) 2.dp else 1.dp, if (activeColor == hex) colors.primary else colors.outlineVariant, CircleShape))
                        }
                    }
                    AssistChip({ customTarget = Format.COLOR }, { Text(tr("직접 지정")) })
                    AssistChip({ chooseColor("") }, { Text(tr("색상 없음")) })
                }
                section(tr("형광펜"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (hex in HIGHLIGHT_COLORS) {
                        IconButton(onClick = { chooseHighlight(hex) }, modifier = Modifier.size(38.dp)) {
                            Box(Modifier.size(24.dp).background(parseHexColor(hex) ?: Color.Yellow, CircleShape)
                                .border(if (activeHighlight == hex) 2.dp else 1.dp, if (activeHighlight == hex) colors.primary else colors.outlineVariant, CircleShape))
                        }
                    }
                    AssistChip({ customTarget = Format.HIGHLIGHT }, { Text(tr("직접 지정")) })
                    AssistChip({ clearHighlight() }, { Text(tr("형광펜 없음")) })
                }
                section(tr("문단 정렬"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((value, label) in listOf("left" to tr("왼쪽"), "center" to tr("가운데"),
                        "right" to tr("오른쪽"), "justify" to tr("양쪽"))) {
                        FilterChip((currentAlign.ifEmpty { "left" }) == value, { chooseAlign(value) }, { Text(label) })
                    }
                }
            }
        }, confirmButton = { TextButton(dismiss) { Text(tr("닫기")) } })
    customTarget?.let { target ->
        CustomColorDialog(
            initial = if (target == Format.HIGHLIGHT) activeHighlight else activeColor,
            dismiss = { customTarget = null }
        ) { hex ->
            customTarget = null
            if (target == Format.HIGHLIGHT) chooseHighlight(hex) else chooseColor(hex)
        }
    }
}

@Composable
private fun CustomColorDialog(initial: String, dismiss: () -> Unit, pick: (String) -> Unit) {
    val parsed = parseHexColor(initial) ?: Color(0xFF000000)
    var red by remember { mutableIntStateOf((parsed.red * 255).roundToInt()) }
    var green by remember { mutableIntStateOf((parsed.green * 255).roundToInt()) }
    var blue by remember { mutableIntStateOf((parsed.blue * 255).roundToInt()) }
    fun hex(r: Int, g: Int, b: Int) = String.format(Locale.US, "#%02x%02x%02x", r, g, b)
    var hexText by remember { mutableStateOf(hex(red, green, blue)) }
    val redState = remember { SliderState(red.toFloat(), 0, 0f..255f) }
    val greenState = remember { SliderState(green.toFloat(), 0, 0f..255f) }
    val blueState = remember { SliderState(blue.toFloat(), 0, 0f..255f) }
    LaunchedEffect(red) { redState.value = red.toFloat() }
    LaunchedEffect(green) { greenState.value = green.toFloat() }
    LaunchedEffect(blue) { blueState.value = blue.toFloat() }
    val validHex = parseHexColor(hexText) != null
    AlertDialog(onDismissRequest = dismiss, title = { Text(tr("색상 직접 지정")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(40.dp).background(parseHexColor(hexText) ?: Color.Black, CircleShape).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
                    OutlinedTextField(hexText, { input ->
                        val filtered = "#" + input.removePrefix("#").filter { it in "0123456789abcdefABCDEF" }.take(6)
                        hexText = filtered
                        parseHexColor(filtered)?.let { color ->
                            red = (color.red * 255).roundToInt(); green = (color.green * 255).roundToInt(); blue = (color.blue * 255).roundToInt()
                        }
                    }, singleLine = true, isError = !validHex, label = { Text(tr("색상 코드")) })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("R", Modifier.width(18.dp)); Slider(state = redState, onValueChange = { redState.value = it; red = it.roundToInt(); hexText = hex(red, green, blue) }, modifier = Modifier.weight(1f))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("G", Modifier.width(18.dp)); Slider(state = greenState, onValueChange = { greenState.value = it; green = it.roundToInt(); hexText = hex(red, green, blue) }, modifier = Modifier.weight(1f))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("B", Modifier.width(18.dp)); Slider(state = blueState, onValueChange = { blueState.value = it; blue = it.roundToInt(); hexText = hex(red, green, blue) }, modifier = Modifier.weight(1f))
                }
            }
        }, confirmButton = { TextButton({ pick(hexText.lowercase()) }, enabled = validHex) { Text(tr("적용")) } },
        dismissButton = { TextButton(dismiss) { Text(tr("취소")) } })
}

@Composable
private fun HtmlSource(
    document: MailDocument,
    templatePicker: (@Composable ((String) -> Unit, () -> Unit) -> Unit)?,
    sourceActions: (@Composable ((String) -> Unit) -> Unit)?,
    dismiss: () -> Unit,
    apply: (MailDocument) -> Unit
) {
    val original = remember { document.toHtml() }
    var field by remember { mutableStateOf(TextFieldValue(original)) }
    var discard by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var validated by remember { mutableStateOf<Pair<String, MailHtmlValidation>?>(null) }
    val scope = rememberCoroutineScope()
    fun setField(updated: TextFieldValue) {
        val cap = MAX_SOURCE_HTML_LENGTH
        field = if (updated.text.length <= cap) updated else TextFieldValue(
            updated.text.take(cap),
            TextRange(updated.selection.start.coerceAtMost(cap), updated.selection.end.coerceAtMost(cap))
        )
        error = ""
    }
    fun insert(fragment: String) {
        val current = field
        val raw = current.text
        val s = current.selection.min.coerceIn(0, raw.length)
        val e = current.selection.max.coerceIn(s, raw.length)
        val next = raw.replaceRange(s, e, fragment)
        setField(TextFieldValue(next, TextRange((s + fragment.length).coerceAtMost(MAX_SOURCE_HTML_LENGTH))))
    }
    LaunchedEffect(field.text) {
        val raw = field.text
        if (raw.length > MAX_SOURCE_HTML_LENGTH) {
            validated = raw to MailHtmlValidation(error = tr("HTML이 너무 깁니다. 2MB 이하로 줄이세요."))
            return@LaunchedEffect
        }
        delay(250)
        val result = withContext(Dispatchers.Default) { validateMailHtmlSource(raw) }
        if (field.text == raw) validated = raw to result
    }
    fun applySource() {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                val raw = field.text
                val result = validated?.takeIf { it.first == raw }?.second
                    ?: withContext(Dispatchers.Default) { validateMailHtmlSource(raw) }
                val parsed = result.document
                if (parsed == null) {
                    validated = raw to result
                    error = result.error.ifBlank { tr("HTML을 적용할 수 없습니다.") }
                    return@launch
                }
                if (field.text != raw) return@launch
                apply(parsed)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.userMessage() }
            finally { busy = false }
        }
    }
    fun closeSource() {
        if (busy || picking) return
        if (field.text == original) dismiss() else discard = true
    }
    Dialog(
        onDismissRequest = ::closeSource,
        properties = DialogProperties(
            usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            dismissOnBackPress = !busy, dismissOnClickOutside = false
        )
    ) {
        Surface(Modifier.safeDrawingPadding().imePadding().padding(16.dp).widthIn(max = 760.dp).fillMaxSize(),
            shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BarIcon(Icons.AutoMirrored.Outlined.ArrowBack, tr("뒤로"), !busy) { closeSource() }
                    Text(tr("HTML 편집"), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp)) {
                    Text(tr("지원하지 않는 태그와 스크립트는 제거됩니다."), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (templatePicker != null) TextButton({ picking = true }, enabled = !busy) { Text(tr("템플릿 삽입")) }
                        if (sourceActions != null) sourceActions { fragment -> insert(fragment) }
                    }
                    val current = validated?.takeIf { it.first == field.text }?.second
                    when {
                        current == null -> Text(tr("HTML을 확인하는 중…"), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        current.error.isNotBlank() -> Text(current.error, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                        current.sanitized -> Text(current.warning, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                        else -> Text(tr("유효한 HTML입니다."), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary)
                    }
                    if (error.isNotBlank()) Text(error, Modifier.padding(top = 4.dp),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = field,
                        onValueChange = { setField(it) },
                        modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        enabled = !busy
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(::closeSource, enabled = !busy) { Text(tr("취소")) }
                    Button({ applySource() }, enabled = !busy) { Text(tr("적용")) }
                }
            }
        }
    }
    if (discard) AlertDialog(
        onDismissRequest = { discard = false },
        title = { Text(tr("수정한 내용을 버릴까요?")) },
        confirmButton = { TextButton(dismiss) { Text(tr("변경 버리기")) } },
        dismissButton = { TextButton({ discard = false }) { Text(tr("계속 작성")) } }
    )
    if (picking && templatePicker != null) {
        templatePicker({ fragment -> insert(fragment); picking = false }, { picking = false })
    }
}
