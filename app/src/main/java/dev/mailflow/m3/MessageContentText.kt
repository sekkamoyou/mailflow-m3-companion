package dev.mailflow.m3

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.net.URI

private val hidden = Regex("""[\p{Cc}\p{Cf}]""")

// Only offer navigation to a web page or a validated mailto target. A mailto link keeps its
// query (subject/body/cc/bcc) so the composer can prefill it, but only after the shared mailto
// parser has rejected malformed encoding, control characters and header-injection attempts.
// Never dispatch arbitrary Android intents.
internal fun readerLink(source: String): String? {
    val trimmed = source.trim()
    if (trimmed.length > 16_384 || hidden.containsMatchIn(trimmed) || '\\' in trimmed) return null
    val normalized = if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
    val uri = runCatching { URI(normalized) }.getOrNull() ?: return null
    return when (uri.scheme?.lowercase()) {
        "mailto" -> trimmed.takeIf { parseMailtoDraft(it) != null }
        "http", "https" -> uri.toASCIIString()
            .takeIf { normalized.length <= 8192 && !uri.host.isNullOrBlank() && uri.userInfo == null }
        else -> null
    }
}

internal fun readerLinkAt(text: AnnotatedString, offset: Int): String? {
    if (text.isEmpty()) return null
    val position = offset.coerceIn(0, text.length - 1)
    val annotation = text.getLinkAnnotations(position, position + 1).firstOrNull()?.item as? LinkAnnotation.Clickable
        ?: return null
    val target = annotation.tag
    return target.takeIf { readerLink(it) != null }
}

internal fun readerFilename(raw: String): String = raw
    .substringAfterLast('/').substringAfterLast('\\').replace(hidden, "")
    .trimEnd { it.isWhitespace() || it == '.' }.takeLast(80)
    .trimStart { it.isWhitespace() || it == '.' }.ifBlank { "attachment" }

internal sealed interface ReaderBlock
internal data class ReaderCell(val start: Int, val end: Int, val column: Int, val span: Int,
                               val header: Boolean, val alignment: TextAlign,
                               val direction: TextDirection? = null)
internal data class ReaderTableRow(val group: Int, val columns: Int, val cells: List<ReaderCell>)
internal data class ReaderText(
    val value: AnnotatedString, val alignment: TextAlign = TextAlign.Start, val table: ReaderTableRow? = null,
    val direction: TextDirection? = null
) : ReaderBlock
internal class ReaderImage(val source: String, val alt: String, val width: Int?, val link: String?) : ReaderBlock

private val messageId = Regex("[0-9a-fA-F-]{36}")
private val proxyParams = Regex("""[a-zA-Z0-9%._~-]{1,24576}(?:&w=\d{1,4})?""")
private val rasterData = Regex("data:image/(?:jpe?g|png|gif|webp|avif|bmp);base64", RegexOption.IGNORE_CASE)

// The server's /image endpoint revalidates that this reference occurs in this user's message.
// Do not follow sender URLs, absolute proxy URLs, arbitrary API paths or redirections.
internal fun readerImageSource(source: String, id: String, allowProxy: Boolean): String? {
    if (source.startsWith("data:", true)) {
        val separator = source.indexOf(',')
        return source.takeIf {
            source.length <= 8_000_000 && separator in 1..32 && separator < source.lastIndex &&
                rasterData.matches(source.substring(0, separator)) &&
                (separator + 1 until source.length).all { index ->
                    val ch = source[index]
                    ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "+/= \n\r\t"
                }
        }
    }
    if (!allowProxy || !messageId.matches(id)) return null
    val prefix = "/api/mail/messages/$id/image?u="
    return source.takeIf { source.startsWith(prefix) && proxyParams.matches(source.removePrefix(prefix)) }?.removePrefix("/api")
}

private val webLink = Regex("""(?i)\b(?:https?://|mailto:)[^\s<>"']+""")
private val whitespace = Regex("[\\n\\r\\t ]+")
private val ignoredTags = setOf("script", "style", "noscript", "iframe", "template", "object", "embed", "svg", "canvas", "form")
private val directionAwareTextLimit = 50_000
private fun Element.invisible(css: Map<String, String> = literalStyle()) = hasAttr("hidden") ||
    css["display"] == "none" || css["visibility"] == "hidden" || css["mso-hide"] == "all"

// Bounded first-strong-character scan for dir=auto, following the browser rule of ignoring
// nested elements that declare their own dir and non-rendered containers.
private fun autoDirection(root: Element): TextDirection? {
    var chars = 0
    var nodes = 0
    fun scan(element: Element, depth: Int): TextDirection? {
        if (depth > 80) return null
        for (child in element.childNodes()) {
            if (++nodes > 10_000) return null
            when (child) {
                is TextNode -> {
                    val text = child.wholeText
                    var index = 0
                    while (index < text.length && chars < directionAwareTextLimit) {
                        val codePoint = text.codePointAt(index)
                        chars++
                        when (Character.getDirectionality(codePoint)) {
                            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return TextDirection.Ltr
                            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return TextDirection.Rtl
                        }
                        index += Character.charCount(codePoint)
                    }
                    if (chars >= directionAwareTextLimit) return null
                }
                is Element -> {
                    val tag = child.normalName()
                    if (tag in ignoredTags || tag == "bdi") continue
                    if (directionAttribute(child) != null) continue
                    scan(child, depth + 1)?.let { return it }
                }
            }
        }
        return null
    }
    return scan(root, 0)
}
private const val BLOCK_LENGTH = 4096
internal const val READER_MAX_TEXT = 500_000
private const val MAX_TEXT = READER_MAX_TEXT
private const val MAX_IMAGES = 60
private const val MAX_TABLE_ROWS = 1000
private const val MAX_TABLE_CELLS = 4000
private const val MAX_TABLE_COLUMNS = 24
private const val MAX_CSS = 262_144
private const val MAX_CSS_RULES = 256

private data class CssPart(val tag: String?, val id: String?, val classes: List<String>)
private data class CssRule(val parts: List<CssPart>, val order: Int, val specificity: Int,
                           val declarations: Map<String, String>)

private fun parseCssPart(raw: String): CssPart? {
    val token = raw.trim()
    if (token.isEmpty() || token.length > 80) return null
    var index = 0
    val tag = StringBuilder()
    while (index < token.length && token[index] != '.' && token[index] != '#') {
        val c = token[index]
        if (!(c.isLetterOrDigit() || c == '-')) return null
        tag.append(c)
        index++
    }
    val classes = mutableListOf<String>()
    var id: String? = null
    while (index < token.length) {
        val marker = token[index]
        if (marker != '.' && marker != '#') return null
        index++
        val name = StringBuilder()
        while (index < token.length && token[index] != '.' && token[index] != '#') {
            val c = token[index]
            if (!(c.isLetterOrDigit() || c == '-' || c == '_')) return null
            name.append(c)
            index++
        }
        if (name.isEmpty()) return null
        if (marker == '.') classes.add(name.toString().lowercase())
        else if (id == null) id = name.toString()
        else return null
    }
    if (classes.size > 4) return null
    val tagName = tag.toString().lowercase().takeIf { it.isNotEmpty() }
    if (tagName != null && !Regex("[a-z][a-z0-9-]*").matches(tagName)) return null
    if (tagName == null && id == null && classes.isEmpty()) return null
    return CssPart(tagName, id, classes)
}

private fun parseCssSelector(raw: String): List<CssPart>? {
    val selector = raw.trim()
    if (selector.isEmpty() || selector.length > 120) return null
    if (selector.any { it in "[\\]:>+~*()'\",@" }) return null
    val tokens = selector.split(Regex("\\s+"))
    if (tokens.size !in 1..4) return null
    return tokens.map { parseCssPart(it) ?: return null }
}

// Email stylesheets are not executed. Only simple literal declarations for known safe
// typography/layout properties are read; selector syntax stays limited to compounds and
// descendant chains. Anything exotic is skipped instead of being handed to an engine.
private fun parseReaderCss(raw: String): List<CssRule> {
    val css = raw.take(MAX_CSS).replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), " ")
    val rules = ArrayList<CssRule>()
    var index = 0
    var order = 0
    while (index < css.length && rules.size < MAX_CSS_RULES) {
        while (index < css.length && css[index].isWhitespace()) index++
        if (index >= css.length) break
        val open = css.indexOf('{', index)
        if (open < 0) break
        val prelude = css.substring(index, open).trim()
        var depth = 1
        var end = open + 1
        while (end < css.length && depth > 0) {
            when (css[end]) {
                '{' -> depth++
                '}' -> depth--
            }
            end++
        }
        if (depth != 0) break
        val body = css.substring(open + 1, end - 1)
        index = end
        if (prelude.startsWith("@") || '{' in body || body.length > 2048) continue
        val declarations = parseStyleDeclarations(body)
        if (declarations.isEmpty()) continue
        for (selector in prelude.split(',').take(16)) {
            val parts = parseCssSelector(selector) ?: continue
            val specificity = parts.sumOf { part ->
                (if (part.id != null) 100 else 0) + part.classes.size * 10 + (if (part.tag != null) 1 else 0)
            }
            rules.add(CssRule(parts, order++, specificity, declarations))
            if (rules.size >= MAX_CSS_RULES) break
        }
    }
    return rules.sortedWith(compareBy<CssRule> { it.specificity }.thenBy { it.order })
}

private fun matchesCssPart(element: Element, part: CssPart): Boolean {
    if (part.tag != null && element.normalName() != part.tag) return false
    if (part.id != null && element.id() != part.id) return false
    if (part.classes.isNotEmpty()) {
        val names = element.classNames()
        if (!part.classes.all { it in names }) return false
    }
    return true
}

private fun matchesCssRule(element: Element, rule: CssRule): Boolean {
    val parts = rule.parts
    if (!matchesCssPart(element, parts.last())) return false
    var index = parts.size - 2
    var ancestor: Element? = element.parent()
    while (index >= 0) {
        var matched = false
        while (ancestor != null) {
            if (matchesCssPart(ancestor, parts[index])) {
                matched = true
                ancestor = ancestor.parent()
                break
            }
            ancestor = ancestor.parent()
        }
        if (!matched) return false
        index--
    }
    return true
}

private data class Inline(
    val style: SpanStyle = SpanStyle(),
    val link: String? = null,
    val alignment: TextAlign = TextAlign.Start,
    val preformatted: Boolean = false,
    val direction: TextDirection? = null
)

/** Reconstruct readable text and raster images only. No DOM or CSS is executed. */
private class BodyParser(
    private val id: String,
    private val allowProxy: Boolean,
    private val linkColor: Color,
    private val surface: Color,
    private val ink: Color,
    private val onLink: (String) -> Unit,
    private val rules: List<CssRule> = emptyList()
) {
    val blocks = mutableListOf<ReaderBlock>()
    private var current = AnnotatedString.Builder()
    private var breakCount = 0
    private var lastWasSpace = true
    private var imageCount = 0
    private var length = 0
    private var nodes = 0
    private var alignment = TextAlign.Start
    private var direction: TextDirection? = null
    private var tableId = 0
    private var tableLimited = false
    private var imagesLimited = false
    private var unsupportedVisuals = false

    private fun styleOf(element: Element): Map<String, String> {
        if (rules.isEmpty()) return element.literalStyle()
        val merged = LinkedHashMap<String, String>()
        for (rule in rules) if (matchesCssRule(element, rule)) merged.putAll(rule.declarations)
        merged.putAll(element.literalStyle())
        return merged
    }

    private fun hidden(element: Element): Boolean = element.invisible(styleOf(element))

    private fun flush() {
        if (current.length > 0) blocks.add(ReaderText(current.toAnnotatedString(), alignment, direction = direction))
        current = AnnotatedString.Builder()
        breakCount = 0
        lastWasSpace = true
    }

    private fun append(text: String, inline: Inline) {
        if (text.isEmpty() || length >= MAX_TEXT) return
        if (inline.alignment != alignment || inline.direction != direction) {
            flush()
            alignment = inline.alignment
            direction = inline.direction
        }
        if (current.length > 0 && breakCount > 0) {
            current.append(if (breakCount == 1) "\n" else "\n\n")
            lastWasSpace = true
        }
        breakCount = 0
        var cursor = if (lastWasSpace && !inline.preformatted && text.startsWith(' ')) 1 else 0
        while (cursor < text.length && length < MAX_TEXT) {
            if (current.length >= BLOCK_LENGTH) flush()
            val start = current.length
            var end = minOf(text.length, cursor + BLOCK_LENGTH - start, cursor + MAX_TEXT - length)
            if (end < text.length && text[end - 1].isHighSurrogate()) end++
            current.append(text.substring(cursor, end))
            current.addStyle(inline.style, start, current.length)
            inline.link?.let { target ->
                val background = inline.style.background.takeIf { it.isSpecified } ?: surface
                val links = TextLinkStyles(SpanStyle(color = contrastColor(linkColor, background),
                    textDecoration = TextDecoration.Underline))
                current.addLink(LinkAnnotation.Clickable(target, links) { onLink(target) }, start, current.length)
            }
            length += end - cursor
            cursor = end
            lastWasSpace = text[cursor - 1].isWhitespace()
        }
    }

    fun visit(node: Node, inline: Inline = Inline(), depth: Int = 0, itemNumber: Int? = null) {
        if (depth > 80 || ++nodes > 50000 || length >= MAX_TEXT) return
        if (node is TextNode) {
            val text = node.wholeText
            append(if (inline.preformatted) text else whitespace.replace(text, " "), inline)
            return
        }
        if (node !is Element) return
        val tag = node.normalName()
        if (tag == "svg") {
            unsupportedVisuals = true
            val label = node.attr("aria-label").trim().ifBlank {
                node.selectFirst("title")?.text()?.trim().orEmpty()
            }.ifBlank { node.text().trim() }.take(240)
            if (label.isNotBlank()) append(label, inline) else append(tr("[SVG 이미지]"), inline)
            return
        }
        if (tag in ignoredTags) return
        val css = styleOf(node)
        if (node.invisible(css)) return
        if (css["background-image"] != null ||
            css["background"]?.let { "url(" in it.lowercase() || "gradient(" in it.lowercase() } == true ||
            css["position"]?.lowercase() in setOf("fixed", "absolute")) {
            unsupportedVisuals = true
        }
        if (tag == "img") {
            val alt = node.attr("alt").take(240)
            val src = readerImageSource(node.attr("src"), id, allowProxy)
            if (src == null || imageCount >= MAX_IMAGES) {
                if (src != null) imagesLimited = true
                if (alt.isNotBlank()) append(alt, inline)
                else if (src != null) append(tr("[이미지]"), inline)
            } else {
                imageCount++
                flush()
                blocks.add(ReaderImage(src, alt, node.attr("width").toIntOrNull()?.takeIf { it in 1..4000 }, inline.link))
            }
            return
        }
        if (tag == "br") {
            breakCount = (breakCount + 1).coerceAtMost(2)
            return
        }
        val line = when (tag) {
            "p", "blockquote", "h1", "h2", "h3" -> 2
            "div", "li", "tr", "pre", "h4", "h5", "h6", "hr", "center", "table", "caption" -> 1
            else -> 0
        }
        breakCount = maxOf(line, breakCount)
        val nested = inline.copy(
            style = htmlStyle(node, inline.style, css, surface, ink),
            alignment = node.alignment(css, inline.alignment),
            link = if (tag == "a") readerLink(node.attr("href")) else inline.link,
            preformatted = inline.preformatted || tag == "pre" || css["white-space"] in setOf("pre", "pre-wrap"),
            direction = resolveElementDirection(node, css, inline.direction, ::autoDirection)
        )
        if (tag == "li") append(if (itemNumber == null) "• " else "$itemNumber. ", nested)
        if (tag == "blockquote") append("› ", nested)
        if (tag == "table" && table(node, nested, depth)) return
        var number = if (tag == "ol") node.attr("start").toIntOrNull() ?: 1 else 0
        for (child in node.childNodes()) {
            if (tag == "ol" && child is Element && child.normalName() == "li") {
                number = child.attr("value").toIntOrNull() ?: number
                visit(child, nested, depth + 1, number++)
            } else visit(child, nested, depth + 1)
        }
        if (tag == "td" || tag == "th") append("  ", inline)
        breakCount = maxOf(line, breakCount)
    }

    // Marketing emails use nested presentation tables for page layout. Keep these in reading
    // order, including their images. Data tables get a synchronized, lazy row for each <tr>.
    private fun table(node: Element, inline: Inline, depth: Int): Boolean {
        if (node.attr("role").lowercase() in setOf("presentation", "none")) return false
        if (node.children().any { it.selectFirst("img,table") != null }) { tableLimited = true; return false }
        val rows = node.children().filterNot { hidden(it) }.flatMap { section ->
            when (section.normalName()) {
                "thead", "tbody", "tfoot" -> section.children().filter { it.normalName() == "tr" && !hidden(it) }
                "tr" -> listOf(section)
                else -> emptyList()
            }
        }
        if (rows.isEmpty()) return false
        if (rows.size > MAX_TABLE_ROWS) { tableLimited = true; return false }
        val occupiedUntil = IntArray(MAX_TABLE_COLUMNS)
        var columns = 0
        var cells = 0
        val grid = rows.mapIndexed { index, row ->
            var column = 0
            row.children().filter { it.normalName() in setOf("td", "th") && !hidden(it) }.map { cell ->
                val span = cell.attr("colspan").toIntOrNull()?.coerceAtLeast(1) ?: 1
                val height = cell.attr("rowspan").toIntOrNull()?.coerceIn(1, rows.size) ?: 1
                while (column < occupiedUntil.size && occupiedUntil[column] > index) column++
                if (span > occupiedUntil.size - column || ++cells > MAX_TABLE_CELLS) { tableLimited = true; return false }
                val first = column
                repeat(span) {
                    if (occupiedUntil[column] > index) return false
                    occupiedUntil[column++] = index + height
                }
                columns = maxOf(columns, column)
                cell to ReaderCell(0, 0, first, span, cell.normalName() == "th", TextAlign.Start)
            }
        }
        if (columns < 2 || rows.size == 1 && grid.first().none { it.second.header }) return false
        val group = ++tableId
        node.children().firstOrNull { it.normalName() == "caption" }?.let { visit(it, inline, depth + 1) }
        flush()
        for ((index, row) in rows.withIndex()) {
            if (length >= MAX_TEXT || nodes > 50000) break
            val css = styleOf(row)
            val rowStyle = inline.copy(style = htmlStyle(row, inline.style, css, surface, ink),
                alignment = row.alignment(css, inline.alignment),
                direction = resolveElementDirection(row, css, inline.direction, ::autoDirection))
            val line = AnnotatedString.Builder()
            val ranges = mutableListOf<ReaderCell>()
            val start = blocks.size
            for ((cell, placement) in grid[index]) {
                val before = blocks.size
                val cellCss = styleOf(cell)
                val layout = cell.alignment(cellCss, rowStyle.alignment)
                val cellDirection = resolveElementDirection(cell, cellCss, rowStyle.direction, ::autoDirection)
                val style = rowStyle.copy(style = htmlStyle(cell, rowStyle.style, cellCss, surface, ink),
                    alignment = layout, direction = cellDirection)
                for (child in cell.childNodes()) visit(child, style, depth + 2)
                flush()
                if (line.length > BLOCK_LENGTH) continue
                if (ranges.isNotEmpty()) line.append('\t')
                val from = line.length
                for (block in blocks.subList(before, blocks.size)) {
                    if (block !is ReaderText) continue
                    if (line.length != from) line.append('\n')
                    line.append(block.value)
                    if (line.length > BLOCK_LENGTH) break
                }
                ranges.add(placement.copy(start = from, end = line.length, alignment = layout,
                    direction = cellDirection))
            }
            // A huge cell stays as several normal paragraphs and keeps the text/bitmap quotas.
            if (line.length <= BLOCK_LENGTH && ranges.isNotEmpty()) {
                blocks.subList(start, blocks.size).clear()
                blocks.add(ReaderText(line.toAnnotatedString(), direction = rowStyle.direction,
                    table = ReaderTableRow(group, columns, ranges)))
            } else if (line.length > BLOCK_LENGTH) {
                tableLimited = true
            }
        }
        return true
    }

    fun plain(text: String) {
        val inline = Inline(preformatted = true)
        var last = 0
        for (match in webLink.findAll(text.take(MAX_TEXT))) {
            val target = match.value.trimEnd('.', ',', ')', ']')
            append(text.substring(last, match.range.first), inline)
            append(target, inline.copy(link = readerLink(target)))
            last = match.range.first + target.length
        }
        if (last < text.length) append(text.substring(last), inline)
    }

    fun finish() {
        flush()
        if (nodes > 50000 || length >= MAX_TEXT) {
            blocks.add(ReaderText(AnnotatedString(tr("긴 메일의 일부만 표시됩니다. 전체 내용은 원본을 저장해 확인하세요."))))
        }
        if (tableLimited) blocks.add(ReaderText(AnnotatedString(tr("표가 너무 크거나 복잡해 일부 표가 문단으로 표시됩니다."))))
        if (imagesLimited) blocks.add(ReaderText(AnnotatedString(tr("이미지가 많아 처음 {1}개까지만 표시됩니다.", MAX_IMAGES))))
        if (unsupportedVisuals) {
            blocks.add(ReaderText(AnnotatedString(
                tr("일부 배경 이미지와 CSS 효과는 보안상 원본 그대로 표시되지 않습니다. 원문을 저장해 확인하세요."))))
        }
    }
}

internal fun readerBlocks(
    html: String, plain: String, snippet: String, id: String, allowProxy: Boolean, linkColor: Color,
    surface: Color = Color.White, ink: Color = Color.Black,
    onLink: (String) -> Unit
): List<ReaderBlock> {
    val htmlTooLarge = html.isNotBlank() && (html.length > 8_000_000 || html.count { it == '<' } > 50000)
    if (html.isNotBlank() && !htmlTooLarge) {
        try {
            val document = Jsoup.parseBodyFragment(html)
            val cssText = buildString {
                for (style in document.select("style")) {
                    if (length >= MAX_CSS) break
                    append(style.data().take(MAX_CSS - length))
                    append('\n')
                }
            }
            val rules = if (cssText.isBlank()) emptyList() else parseReaderCss(cssText)
            val parser = BodyParser(id, allowProxy, linkColor, surface, ink, onLink, rules)
            parser.visit(document.body())
            parser.finish()
            if (parser.blocks.isNotEmpty()) return parser.blocks
        } catch (_: IllegalArgumentException) {
            // Fall back to the plain text supplied with malformed HTML.
        }
    }
    val fallback = BodyParser(id, false, linkColor, surface, ink, onLink)
    fallback.plain(plain.ifBlank { snippet }.ifBlank { tr("표시할 내용이 없습니다.") })
    if (plain.isBlank() && (snippet.isNotBlank() || html.isNotBlank())) {
        fallback.plain(tr("\n\n전체 내용은 보낸 사람 정보에서 원본을 저장해 확인하세요."))
    }
    fallback.finish()
    if (htmlTooLarge) {
        fallback.blocks.add(ReaderText(AnnotatedString(
            tr("HTML 본문이 너무 커서 텍스트만 표시합니다. 전체 내용은 원본을 저장해 확인하세요."))))
    }
    return fallback.blocks
}

internal fun findMatches(text: String, query: String, matchCase: Boolean = false): List<IntRange> = buildList {
    if (query.isBlank()) return@buildList
    var cursor = 0
    while (cursor < text.length) {
        val index = text.indexOf(query, startIndex = cursor, ignoreCase = !matchCase)
        if (index < 0) break
        add(index until index + query.length)
        cursor = index + query.length
    }
}

internal fun readerMatches(blocks: List<ReaderBlock>, query: String, matchCase: Boolean = false,
                           limit: Int = 2000): List<Pair<Int, IntRange>> {
    if (query.isBlank()) return emptyList()
    return buildList {
        blocks.forEachIndexed { index, block ->
            if (block is ReaderText && size < limit) {
                findMatches(block.value.text, query, matchCase).take(limit - size).forEach { add(index to it) }
            }
        }
    }
}

internal fun readerBodyText(blocks: List<ReaderBlock>): String =
    blocks.filterIsInstance<ReaderText>().joinToString("\n") { it.value.text }.trim()

internal data class ReaderMatch(val parts: List<Pair<Int, IntRange>>)
internal data class ReaderSearchResult(val matches: List<ReaderMatch>, val truncated: Boolean)

// Searches all readable blocks in reading order, so a query may cross paragraph boundaries.
internal fun readerSearch(
    blocks: List<ReaderBlock>, query: String, matchCase: Boolean = false, limit: Int = 2000
): ReaderSearchResult {
    if (query.isBlank() || limit <= 0) return ReaderSearchResult(emptyList(), false)
    val text = StringBuilder()
    val spans = mutableListOf<Triple<Int, Int, Int>>()
    blocks.forEachIndexed { index, block ->
        if (block !is ReaderText || block.value.isEmpty()) return@forEachIndexed
        val start = text.length
        text.append(block.value.text)
        spans.add(Triple(index, start, text.length))
    }
    val full = text.toString()
    val matches = mutableListOf<ReaderMatch>()
    var cursor = 0
    var truncated = false
    while (cursor < full.length) {
        val found = full.indexOf(query, startIndex = cursor, ignoreCase = !matchCase)
        if (found < 0) break
        if (matches.size >= limit) { truncated = true; break }
        val end = found + query.length
        val parts = spans.mapNotNull { (blockIndex, spanStart, spanEnd) ->
            val from = maxOf(found, spanStart)
            val to = minOf(end, spanEnd)
            if (from < to) blockIndex to (from - spanStart until to - spanStart) else null
        }
        if (parts.isNotEmpty()) matches.add(ReaderMatch(parts))
        cursor = found + query.length
    }
    return ReaderSearchResult(matches, truncated)
}

// UTF-16-safe paging for reading and saving text without changing the bounded renderer quota.
internal fun readerTextChunks(text: String, maxChars: Int = 20_000): List<String> {
    if (text.isEmpty()) return emptyList()
    require(maxChars >= 2)
    val chunks = mutableListOf<String>()
    var start = 0
    while (start < text.length) {
        var end = minOf(text.length, start + maxChars)
        if (end < text.length && text[end - 1].isHighSurrogate()) end--
        if (end <= start) end = minOf(text.length, start + maxChars)
        chunks.add(text.substring(start, end))
        start = end
    }
    return chunks
}

// Returns true when a span in the reconstructed body is below the unreadable line. The caller
// can then show the message in its original light colors instead of dark.
internal fun readerContrastIssue(blocks: List<ReaderBlock>, surface: Color, ink: Color): Boolean {
    fun ratio(foreground: Color, background: Color): Float {
        val a = foreground.luminance()
        val b = background.luminance()
        return (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
    }
    for (block in blocks) {
        if (block !is ReaderText) continue
        for (range in block.value.spanStyles) {
            val style = range.item
            val bg = if (style.background.isSpecified) style.background else surface
            val fg = if (style.color.isSpecified) style.color else ink
            if (ratio(fg, bg) < 3f) return true
        }
    }
    return false
}
