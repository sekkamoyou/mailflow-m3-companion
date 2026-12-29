package dev.mailflow.m3

import androidx.compose.ui.text.style.TextDirection

// Web editor parity: block direction is independent from text alignment and is stored as a
// line-level mark. Only the three HTML dir values are accepted; anything else is ignored.
internal val DIRECTION_VALUES = setOf("ltr", "rtl", "auto")
private val directionListMarker = Regex("""^( *)((?:•|\d{1,4}\.) )""")

internal fun normalizeDirection(raw: String?): String? {
    val value = raw?.trim()?.lowercase().orEmpty()
    return value.takeIf { it in DIRECTION_VALUES }
}

internal fun directionTextDirection(value: String): TextDirection? = when (normalizeDirection(value)) {
    "ltr" -> TextDirection.Ltr
    "rtl" -> TextDirection.Rtl
    "auto" -> TextDirection.Content
    else -> null
}

internal fun MailDocument.directionAt(offset: Int): String {
    val at = offset.coerceIn(0, text.length)
    val (lineStart, lineEnd) = lineBounds(at)
    val mark = marks.firstOrNull { mark ->
        mark.kind == Format.DIRECTION && if (lineStart == lineEnd) {
            mark.start == lineStart && mark.end == lineEnd
        } else {
            mark.start < lineEnd && mark.end > lineStart
        }
    }
    return normalizeDirection(mark?.value).orEmpty()
}

private data class DirectionLine(val start: Int, val end: Int)

private fun MailDocument.directionLines(): List<DirectionLine> {
    val result = ArrayList<DirectionLine>()
    var start = 0
    while (start <= text.length) {
        val newline = text.indexOf('\n', start)
        val end = if (newline < 0) text.length else newline
        result.add(DirectionLine(start, end))
        if (newline < 0) break
        start = newline + 1
    }
    return result
}

private fun DirectionLine.listKind(text: String): String? {
    val match = directionListMarker.find(text.substring(start, end)) ?: return null
    return match.groupValues[1].length.toString() + (if (match.groupValues[2].firstOrNull()?.isDigit() == true) "ol" else "ul")
}

// setTextDirection parity: choosing ltr/rtl replaces the direction for every touched block.
// Selecting inside a list applies to the whole contiguous list, so its markers move as one.
internal fun MailDocument.setDirection(start: Int, end: Int, value: String): MailDocument {
    val dir = if (value.isEmpty()) "" else normalizeDirection(value) ?: return this
    val from = start.coerceIn(0, text.length)
    val to = end.coerceIn(from, text.length)
    val lines = directionLines()
    val lastProbe = if (to > from) to - 1 else from
    val firstStart = lineBounds(from).first
    val lastStart = lineBounds(lastProbe).first
    var first = lines.indexOfFirst { it.start == firstStart }
    var last = lines.indexOfFirst { it.start == lastStart }
    // A contiguous selection can only expand at its two ends. Scanning the entire list
    // for each selected item made long pasted lists quadratic.
    lines[first].listKind(text)?.let { kind ->
        while (first > 0 && lines[first - 1].listKind(text) == kind) first--
    }
    lines[last].listKind(text)?.let { kind ->
        while (last < lines.lastIndex && lines[last + 1].listKind(text) == kind) last++
    }

    val left = lines[first].start
    val right = lines[last].end
    val (previous, retained) = marks.partition { mark ->
        mark.kind == Format.DIRECTION && if (mark.start == mark.end) mark.start in left..right
        else mark.start < right && mark.end > left
    }
    val replacement = if (dir.isEmpty()) emptyList() else (first..last).map { index ->
        Mark(lines[index].start, lines[index].end, Format.DIRECTION, dir)
    }
    if (previous == replacement) return this
    return copy(marks = retained + replacement, source = null)
}

// Web behavior: pressing Enter at a directioned paragraph starts the next paragraph with the
// same direction. typed() passes the inserted text and its start offset after the edit.
internal fun MailDocument.carryDirectionAfterNewlines(
    insertedAt: Int, inserted: String, direction: String
): MailDocument {
    val dir = normalizeDirection(direction) ?: return this
    if ('\n' !in inserted) return this
    val extra = mutableListOf<Mark>()
    var index = inserted.indexOf('\n')
    while (index >= 0) {
        val lineStart = insertedAt + index + 1
        if (lineStart <= text.length) {
            val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
            val hasDirection = marks.any { it.kind == Format.DIRECTION && if (lineStart == lineEnd) {
                it.start == lineStart && it.end == lineEnd
            } else {
                it.start < lineEnd && it.end > lineStart
            } }
            if (!hasDirection) extra.add(Mark(lineStart, lineEnd, Format.DIRECTION, dir))
        }
        index = inserted.indexOf('\n', index + 1)
    }
    if (extra.isEmpty()) return this
    return copy(marks = marks + extra, source = null)
}
