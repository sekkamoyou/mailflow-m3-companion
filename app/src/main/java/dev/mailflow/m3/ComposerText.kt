package dev.mailflow.m3

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist
import java.net.URI
import java.net.URLDecoder

internal enum class Format {
    BOLD, ITALIC, UNDERLINE, STRIKE, LINK, IMAGE, TABLE, COLOR, HIGHLIGHT, SIZE, FONT, ALIGN,
    HEADING, CODE, CODEBLOCK, RULE, DIRECTION
}

internal val BLOCK_FORMATS = setOf(Format.ALIGN, Format.HEADING, Format.CODEBLOCK, Format.DIRECTION)

internal data class Mark(
    val start: Int, val end: Int, val kind: Format, val value: String = "",
    val imageWidth: Int? = null, val imageAlt: String = tr("이미지")
) {
    val embedded get() = kind == Format.IMAGE || kind == Format.TABLE
}

internal fun clipboardTable(raw: String): List<List<String>>? {
    if (raw.isBlank() || raw.length > 100_000) return null
    val rows = raw.trimEnd('\n', '\r').lineSequence().take(11).map { it.split('\t', limit = 11) }.toList()
    if (rows.size > 10 || rows.any { it.size > 10 }) return null
    return rows
}

internal fun safeMailLink(value: String): Boolean {
    if (value.length !in 1..4096 || value.any { it.isWhitespace() || it.isISOControl() }) return false
    val url = runCatching { URI(value) }.getOrNull() ?: return false
    return when (url.scheme?.lowercase()) {
        "https", "http" -> !url.host.isNullOrBlank() && url.userInfo == null
        "mailto" -> '?' !in url.schemeSpecificPart && url.fragment == null && url.schemeSpecificPart.matches(directoryAddress)
        else -> false
    }
}

// Reopening the quote editor must not add another leading blank line on every save.
internal fun editedQuoteText(text: String): String {
    val body = text.trimStart('\n')
    return if (body.isBlank()) "" else "\n\n$body"
}

// Rich compose applies the web aiTextToHtml conversion; plain-text mode keeps the existing
// plain document (its line structure is still lost, as before).
internal fun applyAiResult(text: String, plaintext: Boolean): MailDocument =
    if (plaintext) MailDocument(text) else MailDocument.fromHtml(aiTextToHtml(text))

// Web behavior: a link without a scheme gets https://, while unsafe or malformed links fail.
internal fun normalizeMailLink(raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty() || value.length > 4096) return null
    val lower = value.lowercase()
    val candidate = when {
        lower.startsWith("mailto:") -> value
        lower.startsWith("https://") || lower.startsWith("http://") -> value
        value.contains(':') && !value.startsWith("//") -> value
        else -> "https://$value"
    }
    return candidate.takeIf(::safeMailLink)
}

internal fun htmlText(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    .replace("\"", "&quot;").replace("'", "&#39;")

internal const val MAX_SOURCE_HTML_LENGTH = 2_000_000

internal data class MailHtmlValidation(
    val document: MailDocument? = null,
    val error: String = "",
    val sanitized: Boolean = false,
    val warning: String = ""
)

// Source mode always validates and sanitizes before the HTML can be applied. Raw source text
// never becomes MailDocument.source directly; only composeDom/fromHtml output does.
internal fun validateMailHtmlSource(raw: String): MailHtmlValidation {
    if (raw.length > MAX_SOURCE_HTML_LENGTH) {
        return MailHtmlValidation(error = tr("HTML이 너무 깁니다. 2MB 이하로 줄이세요."))
    }
    val rawDoc = runCatching { Jsoup.parseBodyFragment(raw) }.getOrNull()
        ?: return MailHtmlValidation(error = tr("HTML을 해석하지 못했습니다."))
    val dangerous = rawDoc.select("script,style,noscript,iframe,object,svg,template,[hidden]").isNotEmpty() ||
        rawDoc.select("[style]").any { element ->
            val style = element.attr("style").lowercase().replace(" ", "")
            "display:none" in style || "visibility:hidden" in style
        } ||
        rawDoc.select("a[href]").any { !safeMailLink(it.attr("href")) } ||
        rawDoc.select("img[src]").any { image ->
            val value = image.attr("src")
            !(dataImage.containsMatchIn(value) || (value.startsWith("https://", true) && safeMailLink(value)) ||
                imageProxy.matches(value))
        }
    val parsed = try { MailDocument.fromHtml(raw) }
    catch (e: Exception) {
        return MailHtmlValidation(error = e.userMessage().ifBlank { tr("HTML을 적용할 수 없습니다.") })
    }
    val sanitized = dangerous || parsed.removedContent
    return MailHtmlValidation(
        document = parsed,
        sanitized = sanitized,
        warning = if (sanitized) tr("안전하지 않거나 지원하지 않는 내용은 제거되고 정리된 HTML로 적용됩니다.") else ""
    )
}

internal data class QuoteLine(val start: Int, val end: Int, val markerEnd: Int, val contentStart: Int)

// Ranges of lines rendered as quotes ("> "), shared by the editor visual style and tests.
// Text itself is never rewritten; styling is applied as spans over the original offsets.
internal fun quoteLines(text: String): List<QuoteLine> {
    if (text.isEmpty()) return emptyList()
    val result = mutableListOf<QuoteLine>()
    var lineStart = 0
    while (lineStart <= text.length) {
        val newline = text.indexOf('\n', lineStart)
        val lineEnd = if (newline < 0) text.length else newline
        if (lineStart + 2 <= lineEnd && text[lineStart] == '>' && text[lineStart + 1] == ' ') {
            result.add(QuoteLine(lineStart, lineEnd, lineStart + 1, lineStart + 2))
        }
        if (newline < 0) break
        lineStart = newline + 1
    }
    return result
}

internal data class DraftContent(val html: String, val signature: String? = null, val quote: MailQuote? = null)

internal fun draftContent(raw: String): DraftContent {
    if (!raw.contains("data-mailflow-signature", true)) return DraftContent(raw)
    val body = Jsoup.parseBodyFragment(raw).apply { outputSettings().prettyPrint(false) }.body()
    val signature = body.select("div[data-mailflow-signature]").singleOrNull() ?: return DraftContent(raw)
    if (signature.parent() !== body) return DraftContent(raw)
    val html = composeDom(signature.html()).html()
    // Only lift the exact reply shape this composer emits. A user-authored blockquote
    // elsewhere in a draft belongs to the editable body.
    val suffix = body.childNodes().drop(signature.siblingIndex() + 1)
    val elements = suffix.filterNot { it is TextNode && it.isBlank }.filterIsInstance<Element>()
    val quote = if (suffix.none { it is TextNode && !it.isBlank } &&
        elements.map { it.normalName() } == listOf("br", "br", "div", "blockquote")) {
        val heading = elements[2].wholeText()
        val plain = elements[3].wholeText()
        val rendered = composeDom(suffix.joinToString("") { it.outerHtml() }).html()
        suffix.forEach { it.remove() }
        MailQuote("\n\n$heading\n" + plain.prependIndent("> "), rendered)
    } else null
    signature.remove()
    return DraftContent(body.html(), html, quote)
}

internal fun separateSignature(raw: String): Pair<String, String?> =
    draftContent(raw).let { it.html + (it.quote?.html ?: "") to it.signature }

private val imageProxy = Regex("""(?:https?://[^/\s]+)?/api/mail/messages/[0-9a-f-]{36}/image\?u=([a-z0-9%._~-]*)(?:&w=\d+)?""", RegexOption.IGNORE_CASE)
private val dataImage = Regex("""^data:image/(png|jpeg|gif|webp);base64,""", RegexOption.IGNORE_CASE)
private val supported = Safelist.relaxed()
    .addTags("s", "del", "u", "center", "font", "hr")
    .addAttributes(":all", "style", "dir")
    .addAttributes("img", "width", "height", "alt")
    .addAttributes("table", "cellspacing", "cellpadding", "border")
    .addProtocols("img", "src", "data")
    .addProtocols("a", "href", "mailto")

private val approvedStyles = mapOf(
    "color" to Regex("#[0-9a-f]{6}"),
    "background-color" to Regex("#[0-9a-f]{6}"),
    "font-family" to Regex("""[a-z0-9, "'()_-]{1,120}"""),
    "font-size" to Regex("(?:[89]|[1-6][0-9]|7[0-2])(?:px|pt)"),
    "text-align" to Regex("left|center|right|justify"),
    "font-weight" to Regex("bold|[1-9]00"),
    "font-style" to Regex("italic"),
    "text-decoration" to Regex("underline|line-through|underline line-through"),
    "border-collapse" to Regex("collapse|separate"),
    "border" to Regex("[1-9]px (solid|dotted|dashed) #[0-9a-f]{3,6}"),
    "padding" to Regex("[0-9]{1,2}px( [0-9]{1,2}px){0,3}"),
    "vertical-align" to Regex("top|middle|bottom|baseline"),
    "width" to Regex("([1-9][0-9]{0,3}px|[1-9][0-9]?%|100%)"),
    "max-width" to Regex("100%")
)
private val rgbColor = Regex("""^rgba?\(\s*(\d{1,3})\s*,\s*(\d{1,3})\s*,\s*(\d{1,3})(?:\s*,\s*(\d*\.?\d+))?\s*\)$""")

internal fun normalizeCssColor(raw: String): String? {
    val value = raw.lowercase().replace(Regex("""!\s*important"""), "").trim()
    val hex = Regex("""^#([0-9a-f]{3}|[0-9a-f]{6})$""").matchEntire(value)
    if (hex != null) {
        val digits = hex.groupValues[1]
        return if (digits.length == 3) "#" + digits.map { "$it$it" }.joinToString("") else "#$digits"
    }
    val rgb = rgbColor.matchEntire(value) ?: return null
    val parts = (1..3).map { rgb.groupValues[it].toIntOrNull() ?: return null }
    if (parts.any { it !in 0..255 }) return null
    val alpha = rgb.groupValues[4].takeIf(String::isNotEmpty)?.toDoubleOrNull()
    if (alpha != null && alpha <= 0.0) return null
    return "#%02x%02x%02x".format(parts[0], parts[1], parts[2])
}

private fun styles(element: Element): Map<String, String> {
    if (!element.hasAttr("style")) return emptyMap()
    val result = linkedMapOf<String, String>()
    element.attr("style").lowercase().split(';').forEach { declaration ->
        val key = declaration.substringBefore(':').trim()
        val rawValue = declaration.substringAfter(':').trim()
        val value = rawValue.replace(Regex("""!\s*important"""), "").trim()
        when (key) {
            "color" -> normalizeCssColor(value)?.let { result["color"] = it }
            "background-color", "background" -> normalizeCssColor(value)?.let { result["background-color"] = it }
            else -> if (approvedStyles[key]?.matches(value) == true) result[key] = value
        }
    }
    return result
}

// Parse without fetching URLs. Remove script/style subtrees, undo only recognized proxy URLs,
// and keep the safe HTML for an unchanged draft, even when native editing cannot represent it all.
internal fun composeDom(html: String): Element {
    val source = Jsoup.parseBodyFragment(html)
    source.select("script,style,noscript,iframe,object,svg,template,[hidden]").remove()
    source.allElements.toList().forEach { e ->
        val style = e.attr("style").lowercase().replace(" ", "")
        if ("display:none" in style || "visibility:hidden" in style) {
            e.remove()
            return@forEach
        }
        if (style.isNotBlank()) {
            val allowed = styles(e)
            if (allowed.isEmpty()) e.removeAttr("style")
            else e.attr("style", allowed.entries.joinToString(";") { "${it.key}:${it.value}" })
        }
        if (e.hasAttr("dir")) {
            val direction = normalizeDirection(e.attr("dir"))
            if (direction == null) e.removeAttr("dir") else e.attr("dir", direction)
        }
        if (e.normalName() == "img") {
            val ref = e.attr("src")
            val proxied = imageProxy.matchEntire(ref)
            val original = if (proxied == null) ref else runCatching {
                URLDecoder.decode(proxied.groupValues[1], "UTF-8")
            }.getOrNull().orEmpty()
            if (dataImage.containsMatchIn(original) || (original.startsWith("https://", true) && safeMailLink(original))) {
                e.attr("src", original)
            } else {
                e.replaceWith(TextNode(e.attr("alt").ifBlank { "[이미지]" }))
            }
        } else if (e.normalName() == "a" && !safeMailLink(e.attr("href"))) e.unwrap()
    }
    val safe = Cleaner(supported).clean(source)
    safe.outputSettings(Document.OutputSettings().prettyPrint(false))
    return safe.body()
}

internal data class MailDocument(
    val text: String = "",
    val marks: List<Mark> = emptyList(),
    val source: String? = null,
    val simplified: Boolean = false,
    val removedContent: Boolean = false
) {
    val needsReview get() = removedContent || (simplified && source == null)
    val embeds get() = marks.filter { it.embedded }.sortedBy { it.start }
    val rich: Boolean get() = source != null || marks.isNotEmpty() || text.lineSequence().any {
        marker.containsMatchIn(it) || it.startsWith("> ") || it == "---"
    }

    fun portion(start: Int, end: Int): MailDocument {
        if (start == 0 && end == text.length) return this
        return MailDocument(text.substring(start, end), marks.mapNotNull {
            if (it.end <= start || it.start >= end || it.embedded) null
            else it.copy(start = it.start.coerceAtLeast(start) - start, end = it.end.coerceAtMost(end) - start)
        })
    }

    fun slice(start: Int, end: Int): MailDocument {
        val from = start.coerceIn(0, text.length)
        val to = end.coerceIn(from, text.length)
        if (from == 0 && to == text.length) return this
        return MailDocument(text.substring(from, to), marks.mapNotNull { m ->
            when {
                m.embedded -> if (m.start >= from && m.end <= to) m.copy(start = m.start - from, end = m.end - from) else null
                m.end <= from || m.start >= to -> null
                else -> m.copy(start = m.start.coerceAtLeast(from) - from, end = m.end.coerceAtMost(to) - from)
            }
        }, simplified = simplified && marks.isEmpty(), removedContent = removedContent)
    }

    fun editEmbed(mark: Mark, updated: Mark?): MailDocument {
        require(mark.embedded && mark in marks && (updated == null ||
            updated.kind == mark.kind && mark.start == updated.start && mark.end == updated.end))
        if (updated == mark) return this
        if (source != null) {
            // Patch just the affected node, preserving surrounding quotes, paragraphs,
            // signatures, linked images and other styling on a reopened draft.
            val body = composeDom(source)
            val nodes = body.select("img,table").filter { it.parents().none { p -> p.normalName() == "table" } }
            val target = nodes.getOrNull(embeds.indexOf(mark))
            if (target != null && target.normalName() == if (mark.kind == Format.IMAGE) "img" else "table") {
                when {
                    updated == null -> target.remove()
                    mark.kind == Format.IMAGE -> {
                        if (updated.imageWidth != mark.imageWidth) {
                            target.removeAttr("height").removeAttr("width")
                            val style = styles(target) - "width"
                            target.removeAttr("style")
                            if (style.isNotEmpty()) target.attr("style", style.entries.joinToString(";") { "${it.key}:${it.value}" })
                            updated.imageWidth?.let { target.attr("width", it.toString()) }
                        }
                        target.attr("alt", updated.imageAlt)
                    }
                    else -> target.replaceWith(requireNotNull(composeDom(updated.value).selectFirst("table")))
                }
                return fromHtml(body.html()).copy(removedContent = removedContent)
            }
        }
        if (updated == null) return replace(mark.start, mark.end, MailDocument())
        return copy(source = null, marks = marks.map { if (it == mark) updated else it })
    }

    fun active(start: Int, end: Int): Set<Format> = marks.filter {
        it.start <= start && it.end >= end && (start != end || start > it.start ||
            it.kind == Format.DIRECTION && it.start == start && it.end == end)
    }.mapTo(mutableSetOf()) { it.kind }

    fun clearMark(kind: Format, start: Int, end: Int): MailDocument {
        if (start > end) return this
        if (start == end) {
            if (marks.none { it.kind == kind && it.start == start && it.end == start }) return this
            return copy(marks = marks.filterNot { it.kind == kind && it.start == start && it.end == start }, source = null)
        }
        if (marks.none { it.kind == kind && it.end > start && it.start < end }) return this
        val next = marks.flatMap { m ->
            if (m.kind != kind || m.end <= start || m.start >= end) listOf(m)
            else listOfNotNull(if (m.start < start) m.copy(end = start) else null,
                if (m.end > end) m.copy(start = end) else null)
        }
        return copy(marks = next, source = null)
    }

    fun toggle(kind: Format, start: Int, end: Int, value: String = ""): MailDocument {
        if (start == end) return this
        val remove = kind in active(start, end) && value.isEmpty()
        if (remove) return clearMark(kind, start, end)
        val next = marks.flatMap { m ->
            if (m.kind != kind || m.end <= start || m.start >= end) listOf(m)
            else listOfNotNull(if (m.start < start) m.copy(end = start) else null,
                if (m.end > end) m.copy(start = end) else null)
        }.toMutableList()
        next.add(Mark(start, end, kind, value))
        return copy(marks = next, source = null)
    }

    fun replace(start: Int, end: Int, replacement: MailDocument): MailDocument {
        if (start == 0 && end == text.length) return replacement.copy(simplified = simplified || replacement.simplified,
            removedContent = removedContent || replacement.removedContent)
        val delta = replacement.text.length - (end - start)
        val next = mutableListOf<Mark>()
        for (m in marks) {
            when {
                m.end <= start && !(m.start == m.end && m.start == start && replacement.text.isNotEmpty()) -> next.add(m)
                m.start >= end && m.start != m.end -> next.add(m.copy(start = m.start + delta, end = m.end + delta))
                m.kind == Format.IMAGE || m.kind == Format.TABLE -> Unit
                m.kind == Format.RULE -> if (m.start >= start) next.add(m.copy(start = m.start + delta, end = m.end + delta)) else Unit
                m.start == m.end && m.start == start -> Unit
                else -> {
                    if (m.start < start) next.add(m.copy(end = start))
                    if (m.end > end) next.add(m.copy(start = end + delta, end = m.end + delta))
                }
            }
        }
        next.addAll(replacement.marks.map { it.copy(start = it.start + start, end = it.end + start) })
        // Adjacent runs must coalesce so typing continuously doesn't grow one span per character.
        val merged = mutableListOf<Mark>()
        for (m in next.sortedWith(compareBy<Mark> { it.kind }.thenBy { it.start })) {
            val prev = merged.lastOrNull()
            if (prev != null && m.kind != Format.IMAGE && m.kind != Format.TABLE && m.kind != Format.RULE &&
                prev.kind != Format.RULE && m.kind == prev.kind && m.start <= prev.end && prev.value == m.value)
                merged[merged.lastIndex] = prev.copy(end = maxOf(prev.end, m.end))
            else merged.add(m)
        }
        return MailDocument(text.replaceRange(start, end, replacement.text), merged,
            simplified = simplified || replacement.simplified, removedContent = removedContent || replacement.removedContent)
    }

    fun typed(next: String, cursor: Int, formats: Set<Format>?, pending: Map<Format, String> = emptyMap()): MailDocument {
        if (text == next) return this
        var start = 0
        while (start < minOf(text.length, next.length, cursor) && next[start] == text[start]) start++
        var oldEnd = text.length
        var newEnd = next.length
        while (oldEnd > start && newEnd > start && text[oldEnd - 1] == next[newEnd - 1]) { oldEnd--; newEnd-- }
        val added = next.substring(start, newEnd)
        val carriedDirection = if ('\n' in added && marks.any { it.kind == Format.DIRECTION }) {
            directionAt(start.coerceIn(0, text.length))
        } else ""
        if (marks.isEmpty() && formats.isNullOrEmpty() && pending.isEmpty()) {
            val plain = MailDocument(next)
            return applyTypedRules(plain, start + added.length, added)
        }
        val active = formats ?: active(start, oldEnd)
        val hasNewline = added.any { it == '\n' }
        val spans = if (added.isEmpty()) emptyList() else active.mapNotNull { kind ->
            when (kind) {
                Format.IMAGE, Format.TABLE, Format.RULE -> null
                Format.LINK, Format.COLOR, Format.HIGHLIGHT, Format.FONT, Format.SIZE -> {
                    val found = marks.find {
                        when (kind) {
                            Format.LINK -> it.kind == kind && start > it.start && start < it.end
                            else -> it.kind == kind && start in it.start..it.end
                        }
                    }
                    val value = pending[kind] ?: found?.value ?: return@mapNotNull null
                    if (kind == Format.LINK && !safeMailLink(value)) null else Mark(0, added.length, kind, value)
                }
                Format.HEADING, Format.ALIGN, Format.CODEBLOCK, Format.DIRECTION -> {
                    if (kind != Format.CODEBLOCK && hasNewline) null
                    else {
                        val found = marks.find { it.kind == kind && start in it.start..it.end }
                        found?.copy(start = 0, end = added.length)
                            ?: pending[kind]?.let { Mark(0, added.length, kind, it) }
                    }
                }
                else -> Mark(0, added.length, kind)
            }
        }
        val base = replace(start, oldEnd, MailDocument(added, spans))
        var result = if (added.isNotEmpty()) applyTypedRules(base, start + added.length, added) else base
        if (carriedDirection.isNotEmpty() && '\n' in added) {
            result = result.carryDirectionAfterNewlines(start, added, carriedDirection)
        }
        return result
    }

    private fun applyTypedRules(doc: MailDocument, caret: Int, added: String): MailDocument {
        var out = doc
        val at = caret.coerceIn(0, out.text.length)
        if (added.isNotEmpty()) {
            val onLastChar = (added.lastOrNull() == '\n' || added.lastOrNull() == ' ' || added.lastOrNull() == '\t')
            val lineStart = if (at == 0) 0 else out.text.lastIndexOf('\n', (at - 1).coerceAtLeast(0)).let {
                if (it < 0) 0 else it + 1
            }
            val lineEnd = out.text.indexOf('\n', at.coerceAtMost(out.text.length)).let { if (it < 0) out.text.length else it }
            val line = out.text.substring(lineStart, lineEnd)
            // Markdown horizontal rule: convert only the line just typed, keeping its width so
            // the IME caret stays after the rule.
            if (added.endsWith("-") && line == "---") {
                return out.replace(lineStart, lineStart + 3, MailDocument("───", listOf(Mark(0, 3, Format.RULE))))
            }
            if (onLastChar) {
                val boundary = if (added.lastOrNull() == '\n') at - 1 else at
                if (boundary > 0) {
                    val prefixStart = out.text.lastIndexOf('\n', boundary - 1).let { if (it < 0) 0 else it + 1 }
                    val before = out.text.substring(prefixStart, boundary).trimEnd()
                    val match = autoUrlAtEnd.find(before)
                    if (match != null) {
                        var token = match.value.trimEnd('.', ',', ';', ':', '!', '?', '\u2026')
                        while (token.endsWith(")") && token.count { it == ')' } > token.count { it == '(' }) token = token.dropLast(1)
                        val href = if (token.startsWith("www.", true)) "https://$token" else token
                        if (token.length >= 4 && safeMailLink(href)) {
                            val urlStart = prefixStart + match.range.first
                            val urlEnd = urlStart + token.length
                            val blocked = out.marks.any { (it.kind == Format.CODE || it.kind == Format.CODEBLOCK) && it.start < urlEnd && it.end > urlStart }
                            if (!blocked) out = out.clearMark(Format.LINK, urlStart, urlEnd).toggle(Format.LINK, urlStart, urlEnd, href)
                        }
                    }
                }
            }
        }
        return out
    }

    fun list(start: Int, end: Int, ordered: Boolean): MailDocument {
        val lineStart = text.lastIndexOf('\n', start - 1) + 1
        val lineEnd = text.indexOf('\n', maxOf(start, end - 1)).let { if (it < 0) text.length else it }
        val lines = text.substring(lineStart, lineEnd).split('\n')
        val remove = lines.all { line ->
            val match = marker.find(line) ?: return@all false
            match.groupValues[2].startsWith("•") != ordered
        }
        var result = this
        var pos = lineEnd
        for (index in lines.indices.reversed()) {
            val line = lines[index]
            pos -= line.length
            val match = marker.find(line)
            val old = match?.value.orEmpty()
            val indent = match?.groupValues?.get(1).orEmpty()
            val prefix = if (remove) "" else indent + if (ordered) "${index + 1}. " else "• "
            if (prefix != old) result = result.replace(pos, pos + old.length, MailDocument(prefix))
            pos--
        }
        return result
    }

    fun indent(start: Int, end: Int, delta: Int): MailDocument {
        if (delta == 0) return this
        val lineStart = text.lastIndexOf('\n', start - 1) + 1
        val lineEnd = text.indexOf('\n', maxOf(start, end - 1)).let { if (it < 0) text.length else it }
        val lines = text.substring(lineStart, lineEnd).split('\n')
        var result = this
        var pos = lineEnd
        for (line in lines.asReversed()) {
            pos -= line.length
            val match = marker.find(line) ?: continue
            val oldIndent = match.groupValues[1]
            val level = (oldIndent.length / 2 + delta).coerceIn(0, MAX_LIST_DEPTH)
            val next = "  ".repeat(level)
            if (next != oldIndent) result = result.replace(pos, pos + oldIndent.length, MailDocument(next))
            pos--
        }
        return result
    }

    fun quote(start: Int, end: Int): MailDocument {
        val lineStart = text.lastIndexOf('\n', start - 1) + 1
        val lineEnd = text.indexOf('\n', maxOf(start, end - 1)).let { if (it < 0) text.length else it }
        val lines = text.substring(lineStart, lineEnd).split('\n')
        val remove = lines.all { it.startsWith("> ") }
        var result = this
        var pos = lineEnd
        for (line in lines.asReversed()) {
            pos -= line.length
            if (remove) {
                if (line.startsWith("> ")) result = result.replace(pos, pos + 2, MailDocument(""))
            } else if (!line.startsWith("> ")) {
                result = result.replace(pos, pos, MailDocument("> "))
            }
            pos--
        }
        return result
    }

    // Toggles a line-level format on every line touched by the selection.
    fun block(kind: Format, start: Int, end: Int, value: String = ""): MailDocument {
        if (kind == Format.DIRECTION) return setDirection(start, end, value)
        val from = start.coerceIn(0, text.length)
        val to = end.coerceIn(from, text.length)
        val lineStart = text.lastIndexOf('\n', from - 1) + 1
        val lastProbe = if (to > from) to - 1 else to
        val lineEnd = text.indexOf('\n', lastProbe.coerceAtMost(text.length)).let { if (it < 0) text.length else it }
        val overlapping = marks.filter { m ->
            m.kind == kind && if (lineStart == lineEnd) m.start == lineStart && m.end == lineStart
            else m.end > lineStart && m.start < lineEnd
        }
        val remove = overlapping.isNotEmpty() && (value.isEmpty() || overlapping.any { it.value == value } ||
            (kind == Format.ALIGN && value == "left"))
        val cleared = if (lineStart == lineEnd) {
            copy(marks = marks.filterNot { it.kind == kind && it.start == lineStart && it.end == lineStart }, source = null)
        } else clearMark(kind, lineStart, lineEnd)
        if (remove) return cleared
        val added = if (lineStart == lineEnd) cleared.copy(marks = cleared.marks + Mark(lineStart, lineStart, kind, value), source = null)
        else cleared.copy(marks = cleared.marks.filterNot { it.kind == kind && it.start == lineStart && it.end == lineEnd } +
            Mark(lineStart, lineEnd, kind, value), source = null)
        return added
    }

    fun setBlock(kind: Format, start: Int, end: Int, value: String): MailDocument {
        val from = start.coerceIn(0, text.length)
        val to = end.coerceIn(from, text.length)
        val lineStart = text.lastIndexOf('\n', from - 1) + 1
        val lastProbe = if (to > from) to - 1 else to
        val lineEnd = text.indexOf('\n', lastProbe.coerceAtMost(text.length)).let { if (it < 0) text.length else it }
        val cleared = if (lineStart == lineEnd) {
            copy(marks = marks.filterNot { it.kind == kind && it.start == lineStart && it.end == lineStart }, source = null)
        } else clearMark(kind, lineStart, lineEnd)
        if (value.isEmpty()) return cleared
        return cleared.copy(marks = cleared.marks + Mark(lineStart, lineEnd, kind, value), source = null)
    }

    fun toHtml(): String {
        source?.let { return it }
        val out = StringBuilder()
        val starts = marks.groupBy { it.start }
        val ends = marks.groupBy { it.end }
        val active = mutableSetOf<Mark>()
        val lines = text.split('\n')
        data class Line(
            val raw: String, val html: String, val listIndent: Int?, val ordered: Boolean,
            val heading: String?, val align: String?, val quote: Boolean, val code: Boolean, val rule: Boolean,
            val direction: String?
        )
        val infos = ArrayList<Line>()
        var offset = 0
        for (raw in lines) {
            val end = offset + raw.length
            val match = marker.find(raw)
            val quotePrefix = match == null && raw.startsWith("> ")
            val prefixLength = (match?.value?.length ?: 0) + if (quotePrefix) 2 else 0
            val heading = marks.find { it.kind == Format.HEADING && it.start < end && it.end > offset }?.value
            val align = marks.find { it.kind == Format.ALIGN && it.start < end && it.end > offset }?.value
            val direction = normalizeDirection(marks.find { mark ->
                mark.kind == Format.DIRECTION && if (end > offset) mark.start < end && mark.end > offset
                else mark.start == offset && mark.end == offset
            }?.value)
            val quote = quotePrefix
            val code = marks.any { it.kind == Format.CODEBLOCK && it.start < end && it.end > offset }
            val rule = marks.any { it.kind == Format.RULE && it.start <= offset && it.end >= end && it.start < end }
            val html = StringBuilder()
            if (end > offset + prefixLength && !code && !rule) {
                var runStart = offset + prefixLength
                for (p in offset..end) {
                    if (p == end || p in starts || p in ends) {
                        if (p > runStart) {
                            html.append(styled(text.substring(runStart, p), active))
                            runStart = p
                        }
                        ends[p]?.forEach { active.remove(it) }
                        starts[p]?.forEach { active.add(it) }
                    }
                }
            } else {
                for (p in offset..end) {
                    if (p == end || p in starts || p in ends) {
                        ends[p]?.forEach { active.remove(it) }
                        starts[p]?.forEach { active.add(it) }
                    }
                }
            }
            infos.add(Line(raw, html.toString(), match?.groupValues?.get(1)?.length?.div(2) ?: if (match != null) 0 else null,
                match?.groupValues?.get(2)?.firstOrNull()?.isDigit() == true, heading, align, quote, code, rule, direction))
            offset = end + 1
        }
        var i = 0
        while (i < infos.size) {
            val line = infos[i]
            if (line.rule) { out.append("<hr>"); i++; continue }
            if (line.code) {
                val block = StringBuilder()
                while (i < infos.size && infos[i].code) {
                    if (block.isNotEmpty()) block.append('\n')
                    block.append(htmlText(infos[i].raw))
                    i++
                }
                out.append("<pre><code>$block</code></pre>")
                continue
            }
            if (line.listIndent != null) {
                data class Item(val depth: Int, val ordered: Boolean, val html: String, val direction: String?)
                val items = mutableListOf<Item>()
                while (i < infos.size && infos[i].listIndent != null) {
                    val row = infos[i]
                    val wrapped = if (row.align != null) "<div style=\"text-align:${htmlText(row.align)}\">${row.html}</div>" else row.html
                    items.add(Item(row.listIndent ?: 0, row.ordered, wrapped, row.direction))
                    i++
                }
                fun render(start: Int, depth: Int, ordered: Boolean): Pair<String, Int> {
                    val tag = if (ordered) "ol" else "ul"
                    var probe = start
                    var listDirection: String? = null
                    while (probe < items.size && items[probe].depth == depth && items[probe].ordered == ordered) {
                        if (listDirection == null) listDirection = items[probe].direction
                        probe++
                        while (probe < items.size && items[probe].depth > depth) probe++
                    }
                    val dirAttr = listDirection?.let { " dir=\"$it\"" }.orEmpty()
                    val sb = StringBuilder("<$tag$dirAttr>")
                    var index = start
                    while (index < items.size && items[index].depth == depth && items[index].ordered == ordered) {
                        sb.append("<li>").append(items[index].html)
                        index++
                        while (index < items.size && items[index].depth > depth) {
                            val (child, next) = render(index, items[index].depth, items[index].ordered)
                            sb.append(child)
                            index = next
                        }
                        sb.append("</li>")
                    }
                    sb.append("</$tag>")
                    return sb.toString() to index
                }
                var listIndex = 0
                while (listIndex < items.size) {
                    val (html, next) = render(listIndex, items[listIndex].depth, items[listIndex].ordered)
                    out.append(html)
                    listIndex = next
                }
                continue
            }
            if (line.quote) {
                val parts = mutableListOf<String>()
                while (i < infos.size && infos[i].quote && !infos[i].rule && !infos[i].code && infos[i].listIndent == null) {
                    val row = infos[i]
                    parts.add(if (row.raw == "> ") "" else row.html)
                    i++
                }
                out.append("<blockquote>").append(parts.joinToString("<br>")).append("</blockquote>")
                continue
            }
            if (line.heading != null) {
                val level = line.heading.toIntOrNull()?.coerceIn(1, 6) ?: 1
                val align = line.align?.let { " style=\"text-align:${htmlText(it)}\"" }.orEmpty()
                val direction = line.direction?.let { " dir=\"$it\"" }.orEmpty()
                out.append("<h$level$align$direction>").append(line.html).append("</h$level>")
                i++
                continue
            }
            if (line.direction != null) {
                val align = line.align?.let { " style=\"text-align:${htmlText(it)}\"" }.orEmpty()
                out.append("<p$align dir=\"${line.direction}\">").append(line.html).append("</p>")
            } else {
                if (line.align != null) out.append("<div style=\"text-align:${htmlText(line.align)}\">")
                out.append(line.html)
                if (line.align != null) out.append("</div>")
            }
            if (i < infos.lastIndex && line.align == null && line.direction == null) out.append("<br>")
            i++
        }
        return out.toString()
    }

    private fun styled(content: String, active: Set<Mark>): String {
        var value = htmlText(content)
        active.find { it.kind == Format.IMAGE }?.let { mark ->
            val width = mark.imageWidth?.takeIf { it in 1..4096 }?.let { " width=\"$it\"" }.orEmpty()
            val image = "<img src=\"${htmlText(mark.value)}\"$width alt=\"${htmlText(mark.imageAlt)}\">"
            val link = active.find { it.kind == Format.LINK && safeMailLink(it.value) }
            return if (link != null) "<a href=\"${htmlText(link.value)}\">$image</a>" else image
        }
        active.find { it.kind == Format.TABLE }?.let { return it.value }
        for (m in active.distinctBy { it.kind }) {
            value = when (m.kind) {
                Format.BOLD -> "<strong>$value</strong>"
                Format.ITALIC -> "<em>$value</em>"
                Format.UNDERLINE -> "<u>$value</u>"
                Format.STRIKE -> "<s>$value</s>"
                Format.CODE -> "<code>$value</code>"
                Format.LINK -> if (safeMailLink(m.value)) "<a href=\"${htmlText(m.value)}\">$value</a>" else value
                Format.COLOR -> "<span style=\"color:${htmlText(m.value)}\">$value</span>"
                Format.HIGHLIGHT -> "<span style=\"background-color:${htmlText(m.value)}\">$value</span>"
                Format.SIZE -> "<span style=\"font-size:${htmlText(m.value)}\">$value</span>"
                Format.FONT -> "<span style=\"font-family:${htmlText(m.value)}\">$value</span>"
                Format.IMAGE, Format.TABLE, Format.ALIGN, Format.HEADING, Format.CODEBLOCK, Format.RULE,
                Format.DIRECTION -> value
            }
        }
        return value
    }

    companion object {
        private const val MAX_LIST_DEPTH = 8
        private val marker = Regex("""^( *)((?:•|\d{1,4}\.) )""")
        private val autoUrlAtEnd = Regex("""(?i)(?:https?://|mailto:|www\.)[^\s<>"']+$""")
        private val imageTag = Regex("""<img\b""", RegexOption.IGNORE_CASE)
        private val listTags = setOf("ul", "ol")
        private val headingTags = mapOf("h1" to "1", "h2" to "2", "h3" to "3", "h4" to "4", "h5" to "5", "h6" to "6")
        fun image(src: String, width: Int? = null) = MailDocument("▣", listOf(Mark(0, 1, Format.IMAGE, src, width)))

        fun fromHtml(html: String): MailDocument {
            if (html.isBlank()) return MailDocument()
            val root = composeDom(html)
            val text = StringBuilder()
            val spans = mutableListOf<Mark>()
            fun line() { if (text.isNotEmpty() && text.last() != '\n') text.append('\n') }
            fun read(node: Node, depth: Int, inheritedDirection: String? = null) {
                require(depth < 256) { tr("편집할 수 없는 중첩 구조입니다. 원본을 확인하세요.") }
                if (node is TextNode) text.append(node.wholeText)
                if (node !is Element) return
                val tag = node.normalName()
                val activeDirection = normalizeDirection(node.attr("dir")) ?: inheritedDirection
                if (tag == "br") { text.append('\n'); return }
                if (tag == "hr") {
                    line(); val start = text.length; text.append("───"); spans.add(Mark(start, text.length, Format.RULE)); line(); return
                }
                if (tag == "pre") {
                    val raw = node.wholeText()
                    if (raw.isNotEmpty()) {
                        line(); val start = text.length; text.append(raw)
                        spans.add(Mark(start, text.length, Format.CODEBLOCK)); line()
                    }
                    return
                }
                if (tag == "img") {
                    val width = (node.attr("width").toIntOrNull() ?: styles(node)["width"]?.removeSuffix("px")?.toIntOrNull())
                        ?.takeIf { it in 1..4096 }
                    spans.add(Mark(text.length, text.length + 1, Format.IMAGE, node.attr("src"), width, node.attr("alt")))
                    text.append("▣")
                    return
                }
                if (tag == "table") {
                    spans.add(Mark(text.length, text.length + 1, Format.TABLE, node.outerHtml()))
                    text.append("▦")
                    return
                }
                if (node.isBlock) line()
                if (tag == "blockquote") {
                    val start = text.length
                    node.childNodes().forEach { read(it, depth + 1, activeDirection) }
                    var end = text.length
                    var trailingNewline = false
                    if (end > start && text[end - 1] == '\n') { end--; trailingNewline = true }
                    val content = text.substring(start, end)
                    if (content.isNotEmpty()) {
                        val rawLines = content.split('\n')
                        val prefixed = rawLines.joinToString("\n") { "> $it" }
                        val lineStarts = mutableListOf<Int>()
                        var acc = 0
                        for (entry in rawLines) { lineStarts.add(acc); acc += entry.length + 1 }
                        fun map(relative: Int): Int = relative.coerceIn(0, content.length) + 2 * lineStarts.count { it <= relative }
                        text.setLength(start)
                        text.append(prefixed)
                        if (trailingNewline) text.append('\n')
                        for (index in spans.indices) {
                            val m = spans[index]
                            if (m.start >= start) {
                                val s = start + map(m.start - start)
                                val e = start + map(m.end - start)
                                spans[index] = m.copy(start = s, end = e)
                            }
                        }
                    }
                    if (node.isBlock) line()
                    return
                }
                val itemLineStart = if (tag == "li") text.length else -1
                if (tag == "li") {
                    val index = node.elementSiblingIndex() + 1
                    val listDepth = node.parents().count { it.normalName() in listTags }
                    text.append("  ".repeat((listDepth - 1).coerceIn(0, MAX_LIST_DEPTH)))
                    text.append(if (node.parent()?.normalName() == "ol") "$index. " else "• ")
                }
                val start = text.length
                node.childNodes().forEach { read(it, depth + 1, activeDirection) }
                val kind = when (tag) {
                    "b", "strong", "th" -> Format.BOLD
                    "i", "em" -> Format.ITALIC
                    "u" -> Format.UNDERLINE
                    "s", "del", "strike" -> Format.STRIKE
                    "a" -> Format.LINK
                    "code" -> Format.CODE
                    "h1", "h2", "h3", "h4", "h5", "h6" -> Format.HEADING
                    else -> null
                }
                if (kind != null && start < text.length) {
                    val value = when (tag) {
                        "h1", "h2", "h3", "h4", "h5", "h6" -> tag.drop(1)
                        "a" -> node.attr("href")
                        else -> ""
                    }
                    spans.add(Mark(start, text.length, kind, value))
                }
                if (start < text.length) styles(node).forEach { (name, value) ->
                    val style = when (name) {
                        "color" -> Format.COLOR
                        "background-color" -> Format.HIGHLIGHT
                        "font-size" -> Format.SIZE
                        "font-family" -> Format.FONT
                        "text-align" -> Format.ALIGN
                        "font-weight" -> if (value == "bold" || (value.toIntOrNull() ?: 0) >= 600) Format.BOLD else null
                        "font-style" -> Format.ITALIC
                        "text-decoration" -> if (value == "underline") Format.UNDERLINE else Format.STRIKE
                        else -> null
                    }
                    if (style != null) spans.add(Mark(start, text.length, style, value))
                }
                if (start < text.length && activeDirection != null) {
                    val blockDirection = tag == "p" || tag in headingTags ||
                        (tag == "div" && node.children().none { it.isBlock })
                    if (blockDirection) spans.add(Mark(start, text.length, Format.DIRECTION, activeDirection))
                }
                if (tag == "li" && itemLineStart >= 0) {
                    val lineEnd = text.indexOf('\n', itemLineStart).let { if (it < 0) text.length else it }
                    val listDirection = activeDirection ?: spans.find {
                        it.kind == Format.DIRECTION && it.start >= start && it.end <= text.length
                    }?.value
                    if (listDirection != null) {
                        spans.removeAll { it.kind == Format.DIRECTION && it.start < lineEnd && it.end > itemLineStart }
                        spans.add(Mark(itemLineStart, lineEnd, Format.DIRECTION, listDirection))
                    }
                }
                if (node.isBlock) line()
            }
            root.childNodes().forEach { read(it, 0, normalizeDirection(root.attr("dir"))) }
            val result = text.toString().removeSuffix("\n")
            return MailDocument(result, spans.mapNotNull { m -> if (m.start < result.length) m.copy(end = minOf(result.length, m.end)) else null },
                root.html(), simplified = root.selectFirst("table") != null,
                removedContent = imageTag.findAll(html).count() > root.select("img").size)
        }
    }
}
internal data class MailQuote(val text: String, val html: String) {
    companion object {
        fun from(heading: String, plain: String, html: String, reply: Boolean): MailQuote? {
            if (plain.isBlank() && html.isBlank()) return null
            val parsed = if (html.isBlank()) null else MailDocument.fromHtml(html)
            val original = plain.ifBlank { parsed?.text.orEmpty() }
            val text = "\n\n$heading\n" + if (reply) original.prependIndent("> ") else original
            val body = parsed?.toHtml()?.takeIf { it.isNotBlank() } ?: htmlText(original).replace("\n", "<br>")
            val intro = htmlText(heading).replace("\n", "<br>")
            return MailQuote(text, "<br><br><div>$intro</div><blockquote>$body</blockquote>")
        }
    }
}
