package dev.mailflow.m3

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

// Web editor parity: pasted HTML arrives with the page colors the browser serialized around a
// selection. Those wrapper colors are dropped; colors the sender chose are kept.
private val pageColorMarker = Regex("""-webkit-text-(?:stroke-width|fill-color)\s*:""", RegexOption.IGNORE_CASE)
private val pageBoxPatterns = listOf(
    Regex("""(?:^|;)\s*orphans\s*:""", RegexOption.IGNORE_CASE),
    Regex("""(?:^|;)\s*widows\s*:""", RegexOption.IGNORE_CASE),
    Regex("""(?:^|;)\s*-webkit-text-stroke-width\s*:""", RegexOption.IGNORE_CASE)
)
private val recolorMark = Regex("""(?:^|;)\s*-webkit-text-fill-color\s*:[^;]*!\s*important""", RegexOption.IGNORE_CASE)
private val importantSuffix = Regex("""!\s*important\s*$""", RegexOption.IGNORE_CASE)
private val backgroundDeclaration = Regex("""^\s*background(?:-color)?\s*:""", RegexOption.IGNORE_CASE)
private val colorDeclarations = setOf("color", "background-color", "background", "-webkit-text-fill-color")

internal fun withoutPageColors(html: String): String {
    if (!pageColorMarker.containsMatchIn(html)) return html
    val document = Jsoup.parseBodyFragment(html)
    document.outputSettings().prettyPrint(false)
    val body = document.body()
    val styled = body.select("[style]")
    val recolored = styled.any { recolorMark.containsMatchIn(it.attr("style")) }
    var changed = false
    for (element in styled) {
        val style = element.attr("style")
        val declarations = style.split(';')
        val pageBox = pageBoxPatterns.all { it.containsMatchIn(style) }
        val marked = recolorMark.containsMatchIn(style)
        val kept = declarations.filter { declaration ->
            val key = declaration.substringBefore(':').trim().lowercase()
            val isColor = key in colorDeclarations
            val recoloring = recolored && (marked ||
                (importantSuffix.containsMatchIn(declaration) && backgroundDeclaration.containsMatchIn(declaration)))
            !(isColor && (pageBox || recoloring))
        }
        if (kept.size == declarations.size) continue
        val rest = kept.joinToString(";")
        if (rest.isBlank()) element.removeAttr("style") else element.attr("style", rest)
        changed = true
    }
    return if (changed) body.html() else html
}

private val pastedUrl = Regex("""(?i)(?:https?://|mailto:)[^\s<>"']+""")

internal fun linkifyPasted(document: MailDocument): MailDocument {
    if (document.text.isEmpty()) return document
    val extra = mutableListOf<Mark>()
    for (match in pastedUrl.findAll(document.text)) {
        var url = match.value.trimEnd('.', ',', ';', ':', '!', '?')
        while (url.endsWith(")") && url.count { it == ')' } > url.count { it == '(' }) url = url.dropLast(1)
        if (url.length < 4 || !safeMailLink(url)) continue
        val start = match.range.first
        val end = start + url.length
        val overlapsLink = document.marks.any { it.kind == Format.LINK && it.start < end && it.end > start }
        val overlapsCode = document.marks.any {
            (it.kind == Format.CODE || it.kind == Format.CODEBLOCK) && it.start < end && it.end > start
        }
        if (!overlapsLink && !overlapsCode) extra.add(Mark(start, end, Format.LINK, url))
    }
    if (extra.isEmpty()) return document
    return document.copy(marks = document.marks + extra, source = null)
}

internal fun pastedFragment(html: String?, plain: String?): MailDocument {
    val markup = html?.takeIf { it.isNotBlank() }?.let(::withoutPageColors)
    if (markup != null) {
        val parsed = runCatching { MailDocument.fromHtml(markup) }.getOrNull()
        if (parsed != null && (parsed.text.isNotEmpty() || parsed.embeds.isNotEmpty())) return linkifyPasted(parsed)
    }
    val text = plain.orEmpty().replace("\r\n", "\n").replace('\r', '\n')
    return linkifyPasted(MailDocument(text))
}

internal fun pasteInto(document: MailDocument, start: Int, end: Int, html: String?, plain: String?): MailDocument {
    val from = start.coerceIn(0, document.text.length)
    val to = end.coerceIn(from, document.text.length)
    val fragment = pastedFragment(html, plain)
    if (fragment.text.isEmpty() && fragment.marks.isEmpty() && fragment.source == null) return document
    return document.replace(from, to, fragment)
}

private val blockNewlines = setOf(
    "p", "div", "li", "tr", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "ul", "ol"
)

internal fun plainTextFromHtml(html: String): String {
    if (html.isBlank()) return ""
    val root = composeDom(html)
    val out = StringBuilder()
    fun walk(node: Node) {
        when (node) {
            is TextNode -> out.append(node.wholeText)
            is Element -> {
                val tag = node.normalName()
                when (tag) {
                    "br" -> out.append('\n')
                    "img" -> Unit
                    "pre" -> {
                        out.append(node.wholeText())
                        if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
                    }
                    "td", "th" -> {
                        node.childNodes().forEach(::walk)
                        out.append('\t')
                    }
                    else -> {
                        node.childNodes().forEach(::walk)
                        if (tag in blockNewlines && out.isNotEmpty() && out.last() != '\n') out.append('\n')
                    }
                }
            }
        }
    }
    root.childNodes().forEach(::walk)
    return out.toString().removeSuffix("\n").trimEnd('\t')
}

internal fun plainSnippetContent(content: MailDocument): MailDocument =
    MailDocument(plainTextFromHtml(content.toHtml()))

// Small helpers shared by the editor toolbar and keyboard shortcuts.
internal fun MailDocument.lineBounds(offset: Int): Pair<Int, Int> {
    val at = offset.coerceIn(0, text.length)
    val start = if (at == 0) 0 else text.lastIndexOf('\n', at - 1) + 1
    val next = text.indexOf('\n', at)
    return start to (if (next < 0) text.length else next)
}

internal fun MailDocument.headingLevelAt(offset: Int): String {
    val (start, end) = lineBounds(offset)
    return marks.find { it.kind == Format.HEADING && it.start < end && it.end > start }?.value.orEmpty()
}
