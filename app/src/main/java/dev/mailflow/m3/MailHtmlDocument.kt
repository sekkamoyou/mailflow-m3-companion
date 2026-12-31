package dev.mailflow.m3

import androidx.compose.ui.graphics.Color
import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

// A desktop statement can be more than four times the width of a split reader.
internal const val MIN_MAIL_SCALE = 0.1f
private const val SCALE_WRAPPER = "mf-scale-wrapper"
private data class MailStyleSheet(val media: String, val css: String)

private val hexColor = Regex("#[0-9a-fA-F]{6}")
private val droppedTags = setOf(
    "script", "noscript", "template", "iframe", "frame", "frameset", "object", "embed",
    "applet", "input", "button", "select", "option", "optgroup", "textarea",
    "base", "meta", "link", "title", "head", "html", "body", "canvas", "audio", "video",
    "source", "track", "portal", "dialog"
)
private val allowedAttributes = setOf(
    "style", "class", "id", "align", "valign", "width", "height", "bgcolor", "color",
    "border", "cellpadding", "cellspacing", "colspan", "rowspan", "nowrap", "dir", "lang",
    "background", "href", "name", "target", "title", "rel", "alt", "src", "srcset", "sizes",
    "loading", "decoding", "summary", "abbr", "axis", "headers", "scope", "type", "start",
    "value", "face", "size", "hidden", "role"
)
private val externalStylePattern = Regex(
    """(?i)(?:https?:)?//|data:|@import|expression\s*\(|javascript:"""
)
private val importPattern = Regex("""(?i)@import\b[^;{}]*(?:;|$)""")
private val urlFunctionPattern = Regex("""(?i)url\s*\(""")
private val cdataOpen = Regex("""^\s*(?://\s*)?<!\[CDATA\[""", RegexOption.IGNORE_CASE)
private val cdataClose = Regex("""(?://\s*)?\]\]>\s*$""")
private val htmlCommentOpen = Regex("""^\s*<!--\s*""")
private val htmlCommentClose = Regex("""\s*-->\s*$""")
private val srcsetDescriptor = Regex("""(?:\d+(?:\.\d+)?[wx])(?:\s+\d+(?:\.\d+)?[wx])?""")
private val closingStyleTag = Regex("(?i)</style")
private val styleTagPattern = Regex("(?i)<(/?)style")

/**
 * Builds the complete, isolated document handed to the Android email WebView.
 *
 * The input is normally sanitized by the server, but it is still an untrusted message body:
 * scripts, forms, frames, embedded documents, event handlers and every remote resource are
 * removed here as well. The base URL is supplied by the host WebView
 * (https://mail.invalid/); relative proxy image paths are the only image URLs allowed to leave it.
 */
internal fun mailHtmlDocument(
    html: String,
    id: String,
    allowProxy: Boolean,
    dark: Boolean,
    darkCss: String,
    lightOnly: Boolean,
    background: String,
    ink: String,
    link: String
): String {
    if (html.length > 8_000_000) throw IllegalArgumentException("mail HTML too large")
    val source = Jsoup.parseBodyFragment(html)
    source.outputSettings(Document.OutputSettings().prettyPrint(false).charset(Charsets.UTF_8))
    val body = source.body()
    val styles = mutableListOf<MailStyleSheet>()
    val children = body.childNodes().toList()
    for (child in children) {
        when (child) {
            is Element -> sanitizeElement(child, 0, id, allowProxy, styles)
            is Comment -> child.remove()
            is TextNode -> Unit
            else -> child.remove()
        }
    }

    val effectiveDark = dark && !lightOnly
    val darkBackground = safeColor(background, "#0f0f11")
    val darkInk = safeColor(ink, "#e8e8f0")
    val darkLink = safeColor(link, "#8b7cf8")
    val active = if (effectiveDark) "" else " media=\"not all\""
    val lightMedia = if (effectiveDark) " media=\"not all\"" else ""

    val senderCss = if (!lightOnly && !closingStyleTag.containsMatchIn(darkCss)) {
        sealStyleText(sanitizeCss(unwrapXhtmlStyle(darkCss), id, allowProxy))
    } else ""

    // Without the sender's own dark design, recolor literal inline/stylesheet colors the
    // same way the web recolors computed colors. This keeps dark bodies readable without
    // running scripts in the isolated WebView.
    val recolor = effectiveDark && senderCss.isBlank()
    val darkSurface = parseReaderColor(darkBackground) ?: Color(0xff0f0f11)
    if (recolor) recolorHtmlForDark(body, darkSurface)
    normalizeLinkTitles(body)
    val content = body.html()
    val emailStyles = styles.joinToString("") { sheet ->
        val css = if (recolor) recolorCssForDark(sheet.css, darkSurface, darkSurface) else sheet.css
        val element = Element("style")
        if (sheet.media.isNotBlank()) element.attr("media", sheet.media)
        element.appendChild(org.jsoup.nodes.DataNode(sealStyleText(css)))
        element.outerHtml()
    }

    val csp = listOf(
        "default-src 'none'",
        "script-src 'none'",
        "object-src 'none'",
        "frame-src 'none'",
        "child-src 'none'",
        "form-action 'none'",
        "base-uri 'none'",
        "connect-src 'none'",
        "style-src 'unsafe-inline'",
        "img-src 'self' https://mail.invalid data:",
        "font-src data:",
        "media-src data:"
    ).joinToString("; ")

    return buildString {
        append("<!DOCTYPE html><html translate=\"yes\"><head><meta charset=\"utf-8\">")
        append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,minimum-scale=$MIN_MAIL_SCALE\">")
        append("<meta name=\"color-scheme\" content=\"")
        append(if (effectiveDark) "dark" else "only light")
        append("\"><meta http-equiv=\"Content-Security-Policy\" content=\"")
        append(csp)
        append("\"></head><body><div id=\"$SCALE_WRAPPER\">")
        append(content)
        append(emailStyles)
        append("</div>")
        append(frameBaseCss())
        append("<style id=\"mf-frame-light\"").append(lightMedia).append(">")
        append(
            "body { background-color: #ffffff !important; color-scheme: light; color: #1a1a1a; }\n" +
                "a { color: #6366f1; }\n" +
                "blockquote { border-left: 3px solid #ddd; margin: 0; padding-left: 12px; color: #555; }"
        )
        append("</style>")
        append("<style id=\"mf-frame-dark\"").append(active).append(">")
        append(
            "body { background-color: $darkBackground; color-scheme: dark; color: $darkInk; }\n" +
                "a { color: $darkLink; }\n" +
                "blockquote { border-left: 3px solid #2a2a35; margin: 0; padding-left: 12px; color: #9a9ab0; }"
        )
        append("</style>")
        append("<style id=\"mf-sender-dark\"").append(active).append(">")
        append(senderCss)
        append("</style></body></html>")
    }
}

private fun safeColor(value: String, fallback: String): String {
    val trimmed = value.trim()
    return if (hexColor.matches(trimmed)) trimmed else fallback
}

private fun frameBaseCss(): String = """<style>
/* Injected AFTER email HTML so our rules win the source-order tiebreak. */
html, body { height: auto !important; min-height: 0 !important; width: 100%; }
html { overflow-x: auto; overflow-y: visible; }
body { margin: 0 !important; padding: 0 !important;
       overflow: visible !important;
       font-family: -apple-system, Arial, sans-serif;
       font-size: 14px; line-height: 1.6;
       word-wrap: break-word; overflow-wrap: break-word; }
img { max-width: 100% !important; height: auto !important; }
video { max-width: 100% !important; height: auto !important; }
#mf-scale-wrapper { width: 100%; max-width: 100%; overflow-wrap: anywhere; }
#mf-scale-wrapper table, #mf-scale-wrapper div, #mf-scale-wrapper center,
#mf-scale-wrapper section, #mf-scale-wrapper article {
  max-width: 100% !important;
}
/* A clipped wrapper must include the minimum width of its children so WebView
   measures the whole table. Fluid layouts can still wrap to the pane width. */
#mf-scale-wrapper div, #mf-scale-wrapper center,
#mf-scale-wrapper section, #mf-scale-wrapper article {
  min-width: min-content;
}
td, th { min-width: 0 !important; }
td { word-break: break-word; }
th { overflow-wrap: normal; word-break: normal; }
pre, code { overflow-x: auto; white-space: pre-wrap; word-break: break-all; }
</style>"""

private fun sanitizeElement(
    element: Element,
    depth: Int,
    id: String,
    allowProxy: Boolean,
    styles: MutableList<MailStyleSheet>
) {
    if (depth > 256) {
        element.remove()
        return
    }
    val tag = element.normalName()
    if (tag == "svg") {
        replaceWithSvgText(element)
        return
    }
    if (tag in droppedTags) {
        element.remove()
        return
    }
    if (tag == "style") {
        val raw = unwrapXhtmlStyle(element.data().ifBlank { element.wholeText() })
        val css = sanitizeCss(raw, id, allowProxy)
        if (css.isNotBlank()) {
            // A print-only or narrow-only stylesheet must not become unconditional.
            styles.add(MailStyleSheet(element.attr("media"), css))
        }
        element.remove()
        return
    }
    if (tag == "math") {
        val text = element.text().trim()
        if (text.isNotEmpty()) element.replaceWith(TextNode(text)) else element.remove()
        return
    }
    if (tag == "form") {
        val children = element.childNodes().toList()
        for (child in children) {
            if (child.parent() !== element) continue
            when (child) {
                is Element -> sanitizeElement(child, depth + 1, id, allowProxy, styles)
                is Comment -> child.remove()
                is TextNode -> Unit
                else -> child.remove()
            }
        }
        element.unwrap()
        return
    }

    val clean = LinkedHashMap<String, String>()
    for (attribute in element.attributes()) {
        val name = attribute.key.lowercase()
        if (name.startsWith("on") || name == "srcdoc" || name == "formaction") continue
        if (name !in allowedAttributes && !name.startsWith("aria-")) continue
        when (name) {
            "style" -> {
                val css = sanitizeCss(attribute.value, id, allowProxy)
                if (css.isNotBlank()) clean[name] = css
            }
            "background" -> {
                val safe = safeResource(attribute.value, id, allowProxy)
                if (safe != null) clean[name] = safe
            }
            "src" -> if (tag == "img") {
                val safe = safeResource(attribute.value, id, allowProxy)
                if (safe != null) clean[name] = safe
            }
            "srcset" -> if (tag == "img") {
                val safe = safeSrcset(attribute.value, id, allowProxy)
                if (safe != null) clean[name] = safe
            }
            "href" -> if (tag == "a") {
                val safe = readerLink(attribute.value)
                if (safe != null) clean[name] = safe
            }
            "rel", "target" -> Unit
            else -> clean[name] = attribute.value
        }
    }
    if (tag == "img" && "src" !in clean && "srcset" !in clean &&
        reserveBlockedImage(element, clean)) return
    val keys = element.attributes().asList().map { it.key }
    for (key in keys) element.removeAttr(key)
    for ((key, value) in clean) element.attr(key, value)
    if (tag == "a" && clean.containsKey("href")) {
        element.attr("rel", "noopener noreferrer")
        element.attr("target", "_blank")
    }

    val children = element.childNodes().toList()
    for (child in children) {
        if (child.parent() !== element) continue
        when (child) {
            is Element -> sanitizeElement(child, depth + 1, id, allowProxy, styles)
            is Comment -> child.remove()
            is TextNode -> Unit
            else -> child.remove()
        }
    }
}

// blockRemoteImages on the server sends this exact placeholder. Extract only
// bounded dimensions. Neither the SVG nor the unfiltered attributes reach Chromium.
private val blockedImageRect = Regex(
    """<svg xmlns="http://www[.]w3[.]org/2000/svg" width="([1-9][0-9]{0,3})" height="([1-9][0-9]{0,3})"><rect width="100%" height="100%" fill="#e8e8e8"/></svg>"""
)

private fun reserveBlockedImage(image: Element, clean: Map<String, String>): Boolean {
    val source = image.attr("src")
    val prefix = "data:image/svg+xml,"
    if (source.length > 384 || !source.startsWith(prefix)) return false
    val decoded = try {
        java.net.URLDecoder.decode(source.substring(prefix.length), "UTF-8")
    } catch (_: IllegalArgumentException) { return false }
    val rect = blockedImageRect.matchEntire(decoded) ?: return false
    val width = rect.groupValues[1].toInt()
    val height = rect.groupValues[2].toInt()
    if (height > width * 16) return false
    // Percentage padding also works on WebViews predating CSS aspect-ratio.
    val box = Element("span").attr("data-mf-placeholder", "")
    for (key in listOf("class", "id", "hidden", "title", "dir")) clean[key]?.let { box.attr(key, it) }
    val label = clean["aria-label"] ?: clean["alt"]
    if (!label.isNullOrBlank()) box.attr("role", "img").attr("aria-label", label)
    else box.attr("aria-hidden", "true")
    val originalWidth = clean["width"]?.takeIf { it.matches(Regex("[0-9]{1,3}%")) } ?: "${width}px"
    box.attr("style", "display:inline-block;width:$originalWidth;${clean["style"].orEmpty()};" +
        "max-width:100%!important;height:auto!important;background-color:#e8e8e8")
    box.appendElement("span").attr("style", "display:block;padding-top:${height * 100.0 / width}%")
    image.replaceWith(box)
    return true
}

private fun replaceWithSvgText(element: Element) {
    val clone = element.clone()
    clone.select("script, style, foreignObject").remove()
    val aria = element.attr("aria-label").trim()
    val alt = element.attr("alt").trim()
    val titleAttr = element.attr("title").trim()
    val title = clone.selectFirst("title")?.text()?.trim().orEmpty()
    val desc = clone.selectFirst("desc")?.text()?.trim().orEmpty()
    val text = clone.text().trim()
    val label = listOf(aria, alt, titleAttr, title, desc, text).firstOrNull { it.isNotEmpty() }
    if (label != null) element.replaceWith(TextNode(label)) else element.remove()
}

private fun unwrapXhtmlStyle(raw: String): String {
    var css = raw.trim()
    css = cdataOpen.replace(css, "")
    css = cdataClose.replace(css, "")
    css = htmlCommentOpen.replace(css, "")
    css = htmlCommentClose.replace(css, "")
    return css
}

private fun safeResource(source: String, id: String, allowProxy: Boolean): String? {
    if (source.isEmpty() || source.length > 8_000_000) return null
    if (source.startsWith("data:", ignoreCase = true)) {
        return readerImageSource(source, id, allowProxy)
    }
    if (!source.startsWith("/api/mail/messages/$id/image?u=")) return null
    val validated = readerImageSource(source, id, allowProxy) ?: return null
    return if (validated.startsWith("/mail/")) "/api$validated" else validated
}

private fun safeSrcset(value: String, id: String, allowProxy: Boolean): String? {
    if (value.length > 200_000) return null
    fun isSpace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000c'
    val out = mutableListOf<String>()
    var i = 0
    val n = value.length
    while (i < n) {
        while (i < n && (isSpace(value[i]) || value[i] == ',')) i++
        if (i >= n) break
        val urlStart = i
        val isData = value.regionMatches(i, "data:", 0, 5, ignoreCase = true)
        while (i < n && !isSpace(value[i]) && (isData || value[i] != ',')) i++
        var url = value.substring(urlStart, i)
        if (!isData) {
            while (url.endsWith(",")) url = url.dropLast(1)
            if (url.isEmpty()) continue
        }
        val descStart = i
        var depth = 0
        while (i < n) {
            val c = value[i]
            if (c == '(') depth++
            else if (c == ')' && depth > 0) depth--
            else if (c == ',' && depth == 0) break
            i++
        }
        val descriptor = value.substring(descStart, i).trim()
        val safe = safeResource(url, id, allowProxy)
        if (safe != null) {
            val cleanDescriptor = if (descriptor.isEmpty() || srcsetDescriptor.matches(descriptor)) descriptor else ""
            out.add(if (cleanDescriptor.isEmpty()) safe else "$safe $cleanDescriptor")
        }
        if (i < n && value[i] == ',') i++
    }
    return out.takeIf { it.isNotEmpty() }?.joinToString(", ")
}

private fun sanitizeCss(css: String, id: String, allowProxy: Boolean): String {
    if (css.isBlank()) return ""
    var text = css
    if (text.contains("@import", ignoreCase = true)) text = importPattern.replace(text, "")
    val out = StringBuilder()
    var pos = 0
    while (true) {
        val match = urlFunctionPattern.find(text, pos) ?: break
        out.append(text, pos, match.range.first)
        var i = match.range.last + 1
        val valueStart = i
        var quote: Char? = null
        var end = -1
        while (i < text.length) {
            val c = text[i]
            if (quote != null) {
                if (c == '\\' && i + 1 < text.length) { i += 2; continue }
                if (c == quote) quote = null
            } else if (c == '"' || c == '\'') {
                quote = c
            } else if (c == ')') {
                end = i
                break
            }
            i++
        }
        if (end < 0) {
            out.append("url(data:,)")
            pos = text.length
            break
        }
        val raw = text.substring(valueStart, end).trim()
        val unquoted = if (raw.length >= 2 && (raw.first() == '"' || raw.first() == '\'') && raw.last() == raw.first()) {
            raw.substring(1, raw.length - 1).trim()
        } else raw
        val safe = if ('\\' in unquoted) null else safeResource(unquoted, id, allowProxy)
        if (safe != null) out.append("url(\"").append(safe).append("\")")
        else out.append("url(data:,)")
        pos = end + 1
    }
    out.append(text, pos, text.length)
    return sanitizeImageSets(out.toString(), id, allowProxy)
}

private fun sanitizeImageSets(css: String, id: String, allowProxy: Boolean): String {
    if (!css.contains("image-set", ignoreCase = true)) return css
    val pattern = Regex("""(?i)(?:-webkit-)?image-set\s*\(""")
    var text = css
    var from = 0
    while (true) {
        val match = pattern.find(text, from) ?: break
        var i = match.range.last + 1
        var depth = 1
        var quote: Char? = null
        while (i < text.length && depth > 0) {
            val c = text[i]
            if (quote != null) {
                if (c == '\\' && i + 1 < text.length) { i += 2; continue }
                if (c == quote) quote = null
            } else if (c == '"' || c == '\'') {
                quote = c
            } else if (c == '(') {
                depth++
            } else if (c == ')') {
                depth--
            }
            i++
        }
        if (depth != 0) break
        val end = i
        val body = text.substring(match.range.last + 1, end - 1)
        val rewritten = sanitizeQuotedStrings(body, id, allowProxy)
        if (rewritten != body) {
            text = text.substring(0, match.range.last + 1) + rewritten + text.substring(end - 1)
            from = match.range.last + 1 + rewritten.length + 1
        } else from = end
    }
    return text
}

private fun sanitizeQuotedStrings(text: String, id: String, allowProxy: Boolean): String {
    val out = StringBuilder()
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c != '"' && c != '\'') {
            out.append(c)
            i++
            continue
        }
        val quote = c
        val start = i
        i++
        while (i < text.length) {
            if (text[i] == '\\' && i + 1 < text.length) { i += 2; continue }
            if (text[i] == quote) { i++; break }
            i++
        }
        val raw = text.substring(start + 1, maxOf(start + 1, i - 1))
        val looksLikeUrl = raw.startsWith("/") || ':' in raw || externalStylePattern.containsMatchIn(raw)
        if (looksLikeUrl) {
            val safe = if ('\\' in raw) null else safeResource(raw.trim(), id, allowProxy)
            out.append(if (safe != null) "url(\"$safe\")" else "\"\"")
        } else {
            out.append(text, start, i)
        }
    }
    return out.toString()
}

private fun sealStyleText(css: String): String =
    if ('<' !in css) css else styleTagPattern.replace(css) { match ->
        "<\\${match.groupValues[1]}style"
    }
