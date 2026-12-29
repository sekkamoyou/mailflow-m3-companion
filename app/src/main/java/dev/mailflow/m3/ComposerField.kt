package dev.mailflow.m3

import android.content.ClipboardManager
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The model keeps one range for selections, undo, templates and HTML export. Each native
 * input owns a contiguous text run, so an image or a table can occupy its actual position
 * in the body without putting a markup engine in the input connection.
 */
@Composable
internal fun RichField(document: MailDocument, cursor: ComposeCursor, enabled: Boolean, change: (MailDocument) -> Unit) =
    RichField(document, cursor, enabled, null, change)

@Composable
internal fun RichField(document: MailDocument, cursor: ComposeCursor, enabled: Boolean,
                       entry: FocusRequester?, change: (MailDocument) -> Unit) {
    val embeds = remember(document) { document.embeds }
    // Imported messages may contain thousands of tiny images. Keep the text editable
    // without constructing one TextField and one image decoder per object.
    if (embeds.isEmpty() || embeds.size > 100) {
        if (embeds.isNotEmpty()) Text(tr("본문에 이미지와 표가 많아 기호로 표시합니다. HTML 편집에서 수정할 수 있습니다."),
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        TextRun(document, 0, document.text.length, cursor, enabled, true, entry, change)
        return
    }
    for (position in 0..embeds.size) {
        key(position) {
            val start = embeds.getOrNull(position - 1)?.end ?: 0
            val item = embeds.getOrNull(position)
            TextRun(document, start, item?.start ?: document.text.length, cursor, enabled, false, entry.takeIf { position == 0 }, change)
            if (item != null) InlineObject(item, position + 1, enabled) { update ->
                val result = document.editEmbed(item, update)
                if (result != document) {
                    cursor.record(document)
                    cursor.place((if (update == null) item.start else item.end).coerceAtMost(result.text.length))
                    change(result)
                }
            }
        }
    }
}

@Composable
private fun TextRun(document: MailDocument, start: Int, end: Int, cursor: ComposeCursor, enabled: Boolean,
                    entireBody: Boolean, entry: FocusRequester?, change: (MailDocument) -> Unit) {
    val tint = MaterialTheme.colorScheme.primary
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestDocument = rememberUpdatedState(document)
    val latestChange = rememberUpdatedState(change)
    val quoteBackground = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
    val quoteText = MaterialTheme.colorScheme.onSurfaceVariant
    val visual = remember(document, start, end, tint, quoteBackground, quoteText) {
        document.portion(start, end).visual(tint, quoteBackground, quoteText)
    }
    val focus = entry ?: remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val selection = cursor.selection
    val owns = selection.min >= start && selection.max <= end
    fun TextRange.local() = TextRange(this.start - start, this.end - start)
    fun TextRange.global() = TextRange(this.start + start, this.end + start)
    val localSelection = if (owns) selection.local() else TextRange.Zero
    val localComposition = cursor.composition?.takeIf { it.min >= start && it.max <= end && owns }?.local()
    val desired = cursor.focusAfterObject
    LaunchedEffect(desired, start, end) {
        if (desired != null && desired in start..end && enabled) {
            cursor.focusAfterObject = null
            focus.requestFocus()
        }
    }
    fun pasteFromClipboard() {
        if (!enabled) return
        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
        val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0) ?: return
        val html = item.htmlText
        val plain = runCatching { item.coerceToText(context)?.toString() }.getOrNull()
        val uri = clipboardImageUri(context.contentResolver, clip)
        val from = cursor.selection.min.coerceIn(0, document.text.length)
        val to = cursor.selection.max.coerceIn(from, document.text.length)
        if (uri != null && !clipboardHasTableHtml(html)) {
            val snapshot = document
            scope.launch {
                try {
                    val image = withContext(Dispatchers.IO) { prepareEditorImage(context.contentResolver, uri) }
                    val latest = latestDocument.value
                    if (latest != snapshot) return@launch
                    cursor.record(latest)
                    cursor.selection = TextRange(from, to)
                    latestChange.value(cursor.insert(latest, MailDocument.image(image.src, image.width)))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // An unreadable clipboard image is ignored; the text paste path remains available.
                }
            }
            return
        }
        val fragment = pastedFragment(html, plain)
        if (fragment.text.isEmpty() && fragment.marks.isEmpty() && fragment.source == null) return
        cursor.record(document)
        cursor.selection = TextRange(from, to)
        change(cursor.insert(document, fragment))
    }
    TextField(
        value = TextFieldValue(visual, localSelection, localComposition),
        onValueChange = { value ->
            if (value.text != visual.text && enabled) {
                val next = if (entireBody) value.text else document.text.replaceRange(start, end, value.text)
                cursor.record(document, typing = true)
                change(document.typedWithCursor(next, start + minOf(localSelection.min, value.selection.min), cursor))
            } else if (localSelection != value.selection) cursor.typing = null
            if (focused || entireBody || value.text != visual.text) {
                cursor.selection = value.selection.global()
                cursor.composition = value.composition?.global()
            }
        },
        readOnly = !enabled,
        modifier = Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged {
            focused = it.isFocused
            if (it.isFocused && !owns) cursor.place(start)
        }.onPreviewKeyEvent { event ->
            if (!enabled) return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyDown && (event.isCtrlPressed || event.isMetaPressed) &&
                !event.isShiftPressed && !event.isAltPressed && event.key == Key.V) {
                pasteFromClipboard()
                true
            } else handleEditorShortcut(event, document, cursor, enabled, change)
        },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        placeholder = if (entireBody) { { Text(tr("메시지를 작성하세요…")) } } else null,
        minLines = if (entireBody) 7 else 1, maxLines = 18, colors = editorColors()
    )
}
