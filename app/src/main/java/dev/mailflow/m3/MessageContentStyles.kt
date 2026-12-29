package dev.mailflow.m3

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.em
import org.jsoup.nodes.Element
import kotlin.math.roundToInt

// Accept literal values only. Links, external styles, fonts, CSS expressions and layout
// instructions never reach a browser or a network client.
private val literalColors = mapOf(
    "black" to Color.Black, "white" to Color.White, "red" to Color.Red, "blue" to Color.Blue,
    "purple" to Color(0xff800080), "green" to Color(0xff008000), "teal" to Color(0xff008080),
    "pink" to Color(0xffffc0cb), "orange" to Color(0xffffa500), "navy" to Color(0xff000080),
    "yellow" to Color.Yellow, "gray" to Color.Gray, "grey" to Color.Gray, "silver" to Color.LightGray,
    "maroon" to Color(0xff800000), "aqua" to Color.Cyan, "fuchsia" to Color.Magenta,
    "transparent" to Color.Transparent
)
private val hex = Regex("#(?:[a-f0-9]{3}|[a-f0-9]{4}|[a-f0-9]{6}|[a-f0-9]{8})")
private val rgb = Regex("""rgba?\(\s*(\d{1,3})\s*[, ]\s*(\d{1,3})\s*[, ]\s*(\d{1,3})(?:\s*[,/]\s*([\d.]+%?))?\s*\)""")
private val fontSize = Regex("""(\d{1,3}(?:\.\d{1,3})?|\.\d{1,3})(em|rem|px|pt|%)""")

internal fun parseReaderColor(value: String?): Color? {
    val literal = value?.takeIf { it.length <= 40 }?.lowercase()?.trim() ?: return null
    literalColors[literal]?.let { return it }
    if (hex.matches(literal)) {
        val digits = literal.substring(1)
        val full = if (digits.length <= 4) digits.map { "$it$it" }.joinToString("") else digits
        val red = full.substring(0, 2).toInt(16)
        val green = full.substring(2, 4).toInt(16)
        val blue = full.substring(4, 6).toInt(16)
        val alpha = if (full.length == 8) full.substring(6, 8).toInt(16) else 255
        return Color(red, green, blue, alpha)
    }
    val match = rgb.matchEntire(literal) ?: return null
    val values = match.groupValues.drop(1).take(3).map { it.toInt() }
    if (values.any { it > 255 }) return null
    val rawAlpha = match.groupValues.getOrNull(4).orEmpty()
    val alpha = when {
        rawAlpha.isEmpty() -> 1f
        rawAlpha.endsWith('%') -> rawAlpha.dropLast(1).toFloatOrNull()?.div(100f) ?: return null
        else -> rawAlpha.toFloatOrNull() ?: return null
    }.coerceIn(0f, 1f)
    return Color(values[0], values[1], values[2], (alpha * 255).roundToInt())
}

private fun parseColor(value: String?): Color? = parseReaderColor(value)

private fun sizeOf(value: String?): Float? {
    val match = fontSize.matchEntire(value ?: return null) ?: return null
    val size = match.groupValues[1].toFloat()
    return when (match.groupValues[2]) {
        "px" -> size / 16f
        "pt" -> size / 12f
        "%" -> size / 100f
        else -> size
    }.coerceIn(.8f, 1.9f)
}

internal fun contrastRatio(foreground: Color, background: Color): Float {
    val a = foreground.copy(alpha = 1f).luminance()
    val b = background.copy(alpha = 1f).luminance()
    return (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
}

internal fun contrastColor(foreground: Color, background: Color, minimum: Float = 4.5f): Color {
    val base = background.compositeOver(Color.Black)
    val fg = foreground.compositeOver(base)
    fun contrast(c: Color): Float {
        val text = c.luminance()
        val back = base.luminance()
        return (maxOf(text, back) + .05f) / (minOf(text, back) + .05f)
    }
    if (contrast(fg) >= minimum) return fg
    val white = Color.White
    val black = Color.Black
    val target = if (contrast(white) >= contrast(black)) white else black
    for (step in 1..40) {
        val color = lerp(fg, target, step / 40f)
        if (contrast(color) >= minimum) return color
    }
    return target
}

internal fun parseStyleDeclarations(style: String): Map<String, String> {
    if (style.isBlank()) return emptyMap()
    val source = style.take(4096)
    val result = LinkedHashMap<String, String>()
    for (rule in source.split(';')) {
        if (result.size >= 64) break
        val name = rule.substringBefore(':').trim().lowercase()
        val value = rule.substringAfter(':', "").trim().removeSuffix("!important").trim()
        if (name.isNotEmpty() && value.isNotEmpty() && name.length <= 48 && value.length <= 512) {
            result[name] = value
        }
    }
    return result
}

internal fun Element.literalStyle(): Map<String, String> =
    if (!hasAttr("style")) emptyMap() else parseStyleDeclarations(attr("style"))

internal fun Element.alignment(style: Map<String, String>, fallback: TextAlign): TextAlign =
    when (style["text-align"] ?: attr("align").lowercase()) {
        "left" -> TextAlign.Left
        "right" -> TextAlign.Right
        "center" -> TextAlign.Center
        "justify" -> TextAlign.Justify
        "end" -> TextAlign.End
        "start" -> TextAlign.Start
        else -> if (normalName() == "center") TextAlign.Center else fallback
    }

internal fun directionAttribute(element: Element): String? =
    element.attr("dir").trim().lowercase().takeIf { it == "ltr" || it == "rtl" || it == "auto" }

internal fun parseCssDirection(css: Map<String, String>): TextDirection? =
    when (css["direction"]?.trim()?.lowercase()) {
        "ltr" -> TextDirection.Ltr
        "rtl" -> TextDirection.Rtl
        else -> null
    }

// CSS direction wins over the HTML dir attribute, as it does in a browser. Invalid values are
// ignored; dir=auto resolves from the element's first strong character and falls back to the
// inherited direction when it has none.
internal fun resolveElementDirection(
    element: Element, css: Map<String, String>, inherited: TextDirection?,
    autoDirection: (Element) -> TextDirection?
): TextDirection? {
    parseCssDirection(css)?.let { return it }
    return when (directionAttribute(element)) {
        "ltr" -> TextDirection.Ltr
        "rtl" -> TextDirection.Rtl
        "auto" -> autoDirection(element) ?: inherited
        else -> inherited
    }
}

internal fun TextStyle.withReaderDirection(direction: TextDirection?): TextStyle {
    val resolved = direction ?: return this
    return copy(textDirection = resolved)
}

internal fun htmlStyle(
    node: Element, parent: SpanStyle, css: Map<String, String>, surface: Color, ink: Color
): SpanStyle {
    val tag = node.normalName()
    var style = when (tag) {
        "b", "strong", "th" -> parent.copy(fontWeight = FontWeight.Bold)
        "h1", "h2", "h3", "h4", "h5", "h6" -> parent.copy(fontWeight = FontWeight.Bold,
            fontSize = when (tag) { "h1" -> 1.4.em; "h2" -> 1.24.em; else -> 1.08.em })
        "em", "i" -> parent.copy(fontStyle = FontStyle.Italic)
        "u", "ins" -> parent.copy(textDecoration = TextDecoration.Underline)
        "s", "strike", "del" -> parent.copy(textDecoration = TextDecoration.LineThrough)
        "code", "pre", "tt", "kbd", "samp" -> parent.copy(fontFamily = FontFamily.Monospace)
        "sup" -> parent.copy(fontSize = .8.em, baselineShift = BaselineShift.Superscript)
        "sub" -> parent.copy(fontSize = .8.em, baselineShift = BaselineShift.Subscript)
        "small" -> parent.copy(fontSize = .85.em)
        else -> parent
    }
    val weight = css["font-weight"]
    if (weight != null) style = when {
        weight == "bold" || weight == "bolder" -> style.copy(fontWeight = FontWeight.Bold)
        weight == "normal" -> style.copy(fontWeight = FontWeight.Normal)
        else -> weight.toIntOrNull()?.takeIf { it in 1..1000 }?.let { style.copy(fontWeight = FontWeight(it)) } ?: style
    }
    if (css["font-style"] == "italic") style = style.copy(fontStyle = FontStyle.Italic)
    if (css["font-style"] == "normal") style = style.copy(fontStyle = FontStyle.Normal)
    val decoration = css["text-decoration-line"] ?: css["text-decoration"]
    if (decoration != null) {
        val lines = buildList {
            if ("underline" in decoration) add(TextDecoration.Underline)
            if ("line-through" in decoration) add(TextDecoration.LineThrough)
        }
        if (lines.isNotEmpty()) style = style.copy(textDecoration = TextDecoration.combine(lines))
    }
    val family = css["font-family"] ?: if (tag == "font") node.attr("face").lowercase() else null
    if (family != null) style = style.copy(fontFamily = when {
        "mono" in family || "courier" in family || "consolas" in family -> FontFamily.Monospace
        "sans" in family || "arial" in family || "helvetica" in family -> FontFamily.SansSerif
        "serif" in family || "times" in family || "georgia" in family -> FontFamily.Serif
        else -> style.fontFamily
    })
    val size = sizeOf(css["font-size"]) ?: if (tag == "font") node.attr("size").toIntOrNull()?.let {
        listOf(.8f, .9f, 1f, 1.13f, 1.38f, 1.6f, 1.9f).getOrNull(it - 1)
    } else null
    if (size != null) style = style.copy(fontSize = size.em)
    val fg = parseColor(css["color"] ?: node.attr("color"))
    val bg = parseColor(css["background-color"] ?: css["background"] ?: node.attr("bgcolor"))
        ?: if (tag == "mark") Color(0xfffff59d) else null
    if (fg != null || bg != null) {
        val opaqueBg = bg?.compositeOver(surface)
        val background = when {
            opaqueBg == null -> style.background
            surface.luminance() < .3f && opaqueBg.luminance() > .35f -> lerp(surface, opaqueBg, .28f)
            else -> opaqueBg
        }
        val contrastBg = if (background.isSpecified) background else surface
        val rawText = fg ?: if (style.color.isSpecified) style.color else ink
        val text = if (rawText.alpha < 1f) rawText.compositeOver(contrastBg) else rawText
        val sentBg = bg?.compositeOver(surface) ?: if (style.background.isSpecified) style.background else surface
        val target = contrastRatio(text, sentBg).coerceIn(4.5f, 15f)
        style = style.copy(
            color = contrastColor(text, contrastBg, target),
            background = background
        )
    }
    return style
}
