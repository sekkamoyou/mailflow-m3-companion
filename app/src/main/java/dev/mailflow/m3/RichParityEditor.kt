package dev.mailflow.m3

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

internal enum class EditorCommand {
    BOLD, ITALIC, UNDERLINE, STRIKE, INLINE_CODE, CODE_BLOCK, HEADING, ALIGN_JUSTIFY, LIST_INDENT, LIST_OUTDENT
}

internal data class EditorShortcut(val command: EditorCommand, val value: String = "")

internal data class ShortcutResult(
    val document: MailDocument,
    val typing: Set<Format>? = null,
    val selectionStart: Int? = null,
    val selectionEnd: Int? = null
)

internal fun editorShortcut(key: String, ctrl: Boolean, meta: Boolean, shift: Boolean, alt: Boolean): EditorShortcut? {
    val mod = ctrl || meta
    val name = key.lowercase()
    if (mod && alt && !shift) {
        if (name in listOf("0", "1", "2", "3", "4", "5", "6")) {
            return EditorShortcut(EditorCommand.HEADING, if (name == "0") "" else name)
        }
        if (name == "c") return EditorShortcut(EditorCommand.CODE_BLOCK)
    }
    if (mod && shift && !alt) {
        if (name == "j") return EditorShortcut(EditorCommand.ALIGN_JUSTIFY)
        if (name == "s" || name == "x") return EditorShortcut(EditorCommand.STRIKE)
    }
    if (mod && !alt && !shift) {
        return when (name) {
            "b" -> EditorShortcut(EditorCommand.BOLD)
            "i" -> EditorShortcut(EditorCommand.ITALIC)
            "u" -> EditorShortcut(EditorCommand.UNDERLINE)
            "e" -> EditorShortcut(EditorCommand.INLINE_CODE)
            else -> null
        }
    }
    if (!mod && !alt && name == "tab") return EditorShortcut(if (shift) EditorCommand.LIST_OUTDENT else EditorCommand.LIST_INDENT)
    return null
}

private val listLine = Regex("""^ *(?:•|\d{1,4}\.) """)

internal fun MailDocument.hasListAt(start: Int, end: Int): Boolean {
    val from = start.coerceIn(0, text.length)
    val to = end.coerceIn(from, text.length)
    val lineStart = text.lastIndexOf('\n', from - 1) + 1
    val lineEnd = text.indexOf('\n', (if (to > from) to - 1 else to).coerceIn(0, text.length)).let { if (it < 0) text.length else it }
    return text.substring(lineStart, lineEnd).split('\n').any { listLine.containsMatchIn(it) }
}

internal fun applyEditorShortcut(
    document: MailDocument, start: Int, end: Int, shortcut: EditorShortcut, typing: Set<Format>? = null
): ShortcutResult? {
    val from = start.coerceIn(0, document.text.length)
    val to = end.coerceIn(from, document.text.length)
    fun inline(kind: Format): ShortcutResult {
        if (from == to) {
            val current = typing ?: document.active(from, to)
            val next = if (kind in current) current - kind else current + kind
            return ShortcutResult(document, typing = next)
        }
        return ShortcutResult(document.toggle(kind, from, to))
    }
    fun block(kind: Format, value: String): ShortcutResult =
        ShortcutResult(document.block(kind, from, to, value))
    return when (shortcut.command) {
        EditorCommand.BOLD -> inline(Format.BOLD)
        EditorCommand.ITALIC -> inline(Format.ITALIC)
        EditorCommand.UNDERLINE -> inline(Format.UNDERLINE)
        EditorCommand.STRIKE -> inline(Format.STRIKE)
        EditorCommand.INLINE_CODE -> inline(Format.CODE)
        EditorCommand.CODE_BLOCK -> block(Format.CODEBLOCK, "")
        EditorCommand.HEADING -> block(Format.HEADING, shortcut.value)
        EditorCommand.ALIGN_JUSTIFY -> block(Format.ALIGN, if (document.active(from, to).contains(Format.ALIGN) &&
            document.marks.any { it.kind == Format.ALIGN && it.value == "justify" && it.start <= from && it.end >= to }) "" else "justify")
        EditorCommand.LIST_INDENT, EditorCommand.LIST_OUTDENT -> {
            if (!document.hasListAt(from, to)) return null
            val delta = if (shortcut.command == EditorCommand.LIST_INDENT) 1 else -1
            val next = document.indent(from, to, delta)
            val shift = next.text.length - document.text.length
            ShortcutResult(next, selectionStart = (from + shift).coerceIn(0, next.text.length),
                selectionEnd = (to + shift).coerceIn(0, next.text.length))
        }
    }
}

private fun keyName(event: KeyEvent): String? = when (event.key) {
    Key.B -> "b"
    Key.I -> "i"
    Key.U -> "u"
    Key.E -> "e"
    Key.C -> "c"
    Key.J -> "j"
    Key.S -> "s"
    Key.X -> "x"
    Key.Zero -> "0"
    Key.One -> "1"
    Key.Two -> "2"
    Key.Three -> "3"
    Key.Four -> "4"
    Key.Five -> "5"
    Key.Six -> "6"
    Key.Tab -> "tab"
    else -> null
}

// Hook for ComposerField.TextRun: add Modifier.onPreviewKeyEvent { handleEditorShortcut(...) }.
internal fun handleEditorShortcut(
    event: KeyEvent, document: MailDocument, cursor: ComposeCursor, enabled: Boolean, change: (MailDocument) -> Unit
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    if (!enabled) return false
    val name = keyName(event) ?: return false
    val shortcut = editorShortcut(name, event.isCtrlPressed, event.isMetaPressed, event.isShiftPressed, event.isAltPressed) ?: return false
    val start = cursor.selection.min.coerceIn(0, document.text.length)
    val end = cursor.selection.max.coerceIn(start, document.text.length)
    val result = applyEditorShortcut(document, start, end, shortcut, cursor.typing) ?: return false
    if (result.typing != null) {
        cursor.typing = result.typing
        cursor.typingValues = cursor.typingValues.filterKeys { it in result.typing }
        return true
    }
    if (result.document != document) {
        cursor.record(document)
        cursor.typing = null
        cursor.typingValues = emptyMap()
        val selectionStart = (result.selectionStart ?: start).coerceIn(0, result.document.text.length)
        val selectionEnd = (result.selectionEnd ?: end).coerceIn(selectionStart, result.document.text.length)
        cursor.selection = androidx.compose.ui.text.TextRange(selectionStart, selectionEnd)
        change(result.document)
    }
    return true
}

internal fun MailDocument.typedWithCursor(next: String, changeStart: Int, cursor: ComposeCursor): MailDocument {
    val formats = cursor.typing
    val pending = if (formats != null) cursor.typingValues else cursor.defaultValues
    val result = typed(next, changeStart, formats, pending)
    if (formats == null && cursor.defaultValues.isNotEmpty() && result.text != text) cursor.defaultValues = emptyMap()
    return result
}
