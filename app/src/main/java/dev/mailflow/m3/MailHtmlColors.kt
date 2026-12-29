package dev.mailflow.m3

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import org.jsoup.nodes.Element
import kotlin.math.roundToInt

// Static, script-free counterpart of the web darkBody/darkRecolor pass for the isolated
// WebView. The WebView never runs sender scripts, so colors cannot be read from computed
// styles; instead literal inline colors/attributes and simple stylesheet declarations are
// mapped the same way: light backgrounds mirror into the dark range, text is lightened only
// as far as needed to stay readable, and text that was invisible on its own background stays
// invisible.
private const val DARK_PIVOT = 0.5f
private const val DARK_MIN_TEXT = 4.5f
private const val DARK_MAX_TEXT = 15f
private const val DARK_HIDDEN_CONTRAST = 1.5f

private data class DarkBackgrounds(val light: Color, val dark: Color)

internal fun rgbToHsl(color: Color): FloatArray {
    val r = color.red
    val g = color.green
    val b = color.blue
    val maximum = maxOf(r, g, b)
    val minimum = minOf(r, g, b)
    val l = (maximum + minimum) / 2f
    val d = maximum - minimum
    if (d == 0f) return floatArrayOf(0f, 0f, l)
    val s = if (l > 0.5f) d / (2f - maximum - minimum) else d / (maximum + minimum)
    val h = when (maximum) {
        r -> ((g - b) / d + if (g < b) 6f else 0f) / 6f
        g -> ((b - r) / d + 2f) / 6f
        else -> ((r - g) / d + 4f) / 6f
    }
    return floatArrayOf(h, s, l)
}

private fun hueToRgb(p: Float, q: Float, rawT: Float): Float {
    val t = if (rawT < 0f) rawT + 1f else if (rawT > 1f) rawT - 1f else rawT
    return when {
        t < 1f / 6f -> p + (q - p) * 6f * t
        t < 1f / 2f -> q
        t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
        else -> p
    }
}

internal fun hslToRgb(h: Float, s: Float, l: Float, alpha: Float = 1f): Color {
    if (s <= 0f) return Color(l, l, l, alpha)
    val q = if (l < 0.5f) l * (1f + s) else l + s - l * s
    val p = 2f * l - q
    return Color(
        hueToRgb(p, q, h + 1f / 3f),
        hueToRgb(p, q, h),
        hueToRgb(p, q, h - 1f / 3f),
        alpha
    )
}

private fun oklabLightness(color: Color): Float {
    fun linear(channel: Float) =
        if (channel <= 0.04045f) channel / 12.92f
        else Math.pow(((channel + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
    val r = linear(color.red)
    val g = linear(color.green)
    val b = linear(color.blue)
    val l = 0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b
    val m = 0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b
    val s = 0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b
    fun cbrt(value: Float) = Math.cbrt(value.toDouble()).toFloat()
    return 0.2104542553f * cbrt(l) + 0.7936177850f * cbrt(m) - 0.0040720468f * cbrt(s)
}

internal fun darkBackgroundOf(color: Color, darkSurface: Color): Color {
    val lightness = oklabLightness(color)
    if (lightness <= DARK_PIVOT) return color.copy(alpha = 1f)
    val fraction = ((lightness - DARK_PIVOT) / (1f - DARK_PIVOT)).coerceIn(0f, 1f)
    val hsl = rgbToHsl(color)
    val surfaceHsl = rgbToHsl(darkSurface)
    val mappedLightness = DARK_PIVOT - fraction * (DARK_PIVOT - surfaceHsl[2])
    return if (hsl[1] < 0.02f && surfaceHsl[1] < 0.2f) {
        hslToRgb(surfaceHsl[0], surfaceHsl[1], mappedLightness).copy(alpha = 1f)
    } else {
        hslToRgb(hsl[0], hsl[1] * 0.9f, mappedLightness).copy(alpha = 1f)
    }
}

internal fun darkTextFor(fg: Color, lightBg: Color, darkBg: Color): Color {
    val sentFg = if (fg.alpha < 1f) fg.compositeOver(lightBg) else fg
    val sent = contrastRatio(sentFg, lightBg)
    if (sent < DARK_HIDDEN_CONTRAST) return darkBg
    val target = sent.coerceIn(DARK_MIN_TEXT, DARK_MAX_TEXT)
    if (contrastRatio(sentFg, darkBg) >= target) return sentFg
    return contrastColor(sentFg, darkBg, target)
}

internal fun darkCssColorFor(fg: Color, darkSurface: Color): Color {
    val shown = if (fg.alpha < 1f) fg.compositeOver(darkSurface) else fg
    if (contrastRatio(shown, darkSurface) >= DARK_MIN_TEXT) return shown
    return contrastColor(shown, darkSurface, DARK_MIN_TEXT)
}

internal fun colorHex(color: Color): String {
    fun channel(value: Float) = (value * 255f).roundToInt().coerceIn(0, 255)
    return "#%06x".format((channel(color.red) shl 16) or (channel(color.green) shl 8) or channel(color.blue))
}

private fun splitCssDeclarations(style: String): List<String> {
    val parts = ArrayList<String>()
    val current = StringBuilder()
    var depth = 0
    var quote: Char? = null
    var index = 0
    while (index < style.length) {
        val c = style[index]
        if (quote != null) {
            current.append(c)
            if (c == '\\' && index + 1 < style.length) {
                current.append(style[++index])
            } else if (c == quote) {
                quote = null
            }
        } else when (c) {
            '"', '\'' -> { quote = c; current.append(c) }
            '(' -> { depth++; current.append(c) }
            ')' -> { if (depth > 0) depth--; current.append(c) }
            ';' -> if (depth == 0) {
                parts.add(current.toString())
                current.setLength(0)
            } else current.append(c)
            else -> current.append(c)
        }
        index++
    }
    if (current.isNotEmpty()) parts.add(current.toString())
    return parts
}

private data class CssDeclaration(val property: String, val value: String, val important: Boolean)

private fun parseDeclarations(style: String): List<CssDeclaration> =
    splitCssDeclarations(style).mapNotNull { part ->
        val colon = part.indexOf(':')
        if (colon <= 0) return@mapNotNull null
        val property = part.substring(0, colon).trim()
        if (property.isEmpty()) return@mapNotNull null
        val raw = part.substring(colon + 1).trim()
        val important = raw.endsWith("!important", ignoreCase = true)
        val value = (if (important) raw.dropLast(10) else raw).trim()
        CssDeclaration(property, value, important)
    }

private val leadingColor = Regex(
    """^(#[0-9a-fA-F]{3,8}|rgba?\([^)]*\)|[a-zA-Z]+)([\s\S]*)$"""
)
private val unsafeBackground = Regex("""(?i)url\s*\(|gradient\s*\(|expression\s*\(""")

private fun shorthandColor(value: String): Pair<Color, String>? {
    val match = leadingColor.matchEntire(value) ?: return null
    val token = match.groupValues[1]
    val rest = match.groupValues[2]
    if (unsafeBackground.containsMatchIn(value)) return null
    val color = parseReaderColor(token) ?: return null
    if (color.alpha <= 0f) return null
    return color to rest
}

private fun Element.literalColorAttr(name: String): Color? =
    if (!hasAttr(name)) null else parseReaderColor(attr(name))

internal fun recolorHtmlForDark(body: Element, darkSurface: Color) {
    val root = DarkBackgrounds(Color.White, darkSurface)
    for (child in body.children().toList()) recolorElementForDark(child, root, darkSurface)
}

private fun recolorElementForDark(element: Element, parent: DarkBackgrounds, darkSurface: Color) {
    val tag = element.normalName()
    if (tag in setOf("style", "script", "head", "meta", "link")) return
    var paper = parent

    val bgColorAttr = element.literalColorAttr("bgcolor")
    if (bgColorAttr != null) {
        val light = bgColorAttr.compositeOver(paper.light)
        val dark = darkBackgroundOf(light, darkSurface)
        paper = DarkBackgrounds(light, dark)
        element.attr("bgcolor", colorHex(dark))
    }

    val style = element.attr("style")
    val declarations = if (style.isBlank()) emptyList() else parseDeclarations(style)
    var styleChanged = false
    val rewritten = declarations.map { declaration ->
        val property = declaration.property.lowercase()
        val raw = declaration.value
        val replacement = when (property) {
            "background-color" -> {
                val color = parseReaderColor(raw) ?: return@map declaration
                if (color.alpha <= 0f) return@map declaration
                val light = color.compositeOver(paper.light)
                val dark = darkBackgroundOf(light, darkSurface)
                paper = DarkBackgrounds(light, dark)
                colorHex(dark)
            }
            "background" -> {
                val parsed = shorthandColor(raw) ?: return@map declaration
                val (color, rest) = parsed
                val light = color.compositeOver(paper.light)
                val dark = darkBackgroundOf(light, darkSurface)
                paper = DarkBackgrounds(light, dark)
                colorHex(dark) + rest
            }
            else -> return@map declaration
        }
        styleChanged = true
        CssDeclaration(declaration.property, replacement, declaration.important)
    }.toMutableList()

    fun textReplacement(color: Color): String {
        val shown = if (color.alpha < 1f) color.compositeOver(paper.light) else color
        val dark = darkTextFor(shown, paper.light, paper.dark)
        return colorHex(dark)
    }

    val colorAttr = element.literalColorAttr("color")
    if (colorAttr != null) {
        if (colorAttr.alpha > 0.05f) element.attr("color", textReplacement(colorAttr))
    }

    if (declarations.isNotEmpty()) {
        // Text color is resolved after all background declarations on this element, so a
        // light background in the same style block is reflected in the contrast target.
        for (index in declarations.indices) {
            val declaration = declarations[index]
            if (declaration.property.lowercase() != "color") continue
            val color = parseReaderColor(declaration.value) ?: continue
            if (color.alpha <= 0.05f) continue
            val replacement = textReplacement(color)
            rewritten[index] = CssDeclaration(declaration.property, replacement, declaration.important)
            styleChanged = true
        }
    }

    if (styleChanged) {
        element.attr("style", rewritten.joinToString("; ") { declaration ->
            "${declaration.property}: ${declaration.value}${if (declaration.important) " !important" else ""}"
        })
    }

    for (child in element.children().toList()) recolorElementForDark(child, paper, darkSurface)
}

private val cssDeclarationPattern = Regex(
    """(?i)(^|[;{])(\s*)(background-color|background|color)(\s*:\s*)([^;{}]+)"""
)

internal fun recolorCssForDark(css: String, darkSurface: Color, darkInk: Color): String =
    cssDeclarationPattern.replace(css) { match ->
        val prefix = match.groupValues[1]
        val spacing = match.groupValues[2]
        val property = match.groupValues[3]
        val colon = match.groupValues[4]
        val raw = match.groupValues[5]
        val trimmed = raw.trim()
        val important = trimmed.endsWith("!important", ignoreCase = true)
        val value = (if (important) trimmed.dropLast(10) else trimmed).trim()
        var replacement: String? = null
        when (property.lowercase()) {
            "background-color" -> {
                val color = parseReaderColor(value)
                if (color != null && color.alpha > 0f) {
                    replacement = colorHex(darkBackgroundOf(color.compositeOver(darkSurface), darkSurface))
                }
            }
            "background" -> {
                val parsed = shorthandColor(value)
                if (parsed != null) {
                    val (color, rest) = parsed
                    replacement = colorHex(darkBackgroundOf(color.compositeOver(darkSurface), darkSurface)) + rest
                }
            }
            "color" -> {
                val color = parseReaderColor(value)
                if (color != null && color.alpha > 0.05f) {
                    replacement = colorHex(darkCssColorFor(color, darkSurface))
                }
            }
        }
        if (replacement == null) {
            match.value
        } else {
            "$prefix$spacing$property$colon$replacement${if (important) " !important" else ""}"
        }
    }

// The web sets each anchor's title to the exact destination (utils/linkTitles.js) so a
// sender-supplied title or nested element cannot claim a different address. Do the same on
// the already validated anchors in the isolated document.
internal fun normalizeLinkTitles(root: Element) {
    for (anchor in root.select("a")) {
        for (nested in anchor.select("[title]")) nested.removeAttr("title")
        val href = anchor.attr("href").trim()
        if (href.isNotEmpty() && readerLink(href) != null) anchor.attr("title", href)
        else anchor.removeAttr("title")
    }
}
