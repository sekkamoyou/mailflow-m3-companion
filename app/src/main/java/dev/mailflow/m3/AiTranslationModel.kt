package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.TextNode
import java.security.MessageDigest
import java.text.Normalizer

// Keep this protocol identical to frontend-material/src/utils/bodyTranslation.js.
// JSON.stringify does not escape slashes (Android's JSONObject.quote does).
private const val HEX = "0123456789abcdef"

private fun jsQuote(value: String): String = buildString {
    append('"')
    value.forEachIndexed { index, c ->
        when (c) {
            '"', '\\' -> append('\\').append(c)
            '\t' -> append("\\t")
            '\r' -> append("\\r")
            '\n' -> append("\\n")
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            else -> if (c.code < 32 ||
                c.isHighSurrogate() && value.getOrNull(index + 1)?.isLowSurrogate() != true ||
                c.isLowSurrogate() && value.getOrNull(index - 1)?.isHighSurrogate() != true) {
                append("\\u").append(c.code.toString(16).padStart(4, '0'))
            } else append(c)
        }
    }
    append('"')
}

private fun List<String>.jsArray() = joinToString(",", "[", "]", transform = ::jsQuote)

internal fun translationFingerprint(html: Boolean, subject: String?, segments: List<String>): String {
    val key = if (subject == null) "[1,$html,${segments.jsArray()}]"
        else "[2,$html,${jsQuote(subject)},${segments.jsArray()}]"
    return buildString {
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).forEach {
            append(HEX[(it.toInt() and 255) ushr 4]).append(HEX[it.toInt() and 15])
        }
    }
}

private fun jsSpace(c: Char) = c in '\t'..'\r' || c == '\ufeff' || Character.isSpaceChar(c)
private val breaks = Regex("""\r\n|[\r\n]|https?://[^\s\p{Z}\uFEFF<>"']+""", RegexOption.IGNORE_CASE)
private val letter = Regex("""\p{L}""")
private val immutableTags = setOf("script", "style", "textarea", "xmp", "iframe", "noembed", "noframes",
    "plaintext", "noscript", "svg", "math", "template")

private data class Replacement(val index: Int, val start: Int, val end: Int)
private class TranslatableText(val original: String, segments: MutableList<String>) {
    private val offsets = mutableListOf<Replacement>()

    init {
        fun split(from: Int, until: Int) {
            var start = from
            while (start < until) {
                var end = until
                if (until - start > 2000) {
                    end = start + 2000
                    val scan = (end - 1 downTo start + 1800)
                    end = scan.firstOrNull { original[it] in ".!?。！？" }?.plus(1)
                        ?: scan.firstOrNull { original[it] == ' ' } ?: end
                    if (original[end - 1].isHighSurrogate()) end--
                }
                val part = original.substring(start, end)
                if (letter.containsMatchIn(part)) {
                    val value = part.trim(::jsSpace)
                    val offset = start + part.indexOf(value)
                    offsets += Replacement(segments.size, offset, offset + value.length)
                    segments += value
                }
                start = end
            }
        }
        var pos = 0
        for (match in breaks.findAll(original)) {
            split(pos, match.range.first)
            pos = match.range.last + 1
        }
        split(pos, original.length)
    }

    fun render(translated: List<String>) = buildString {
        var pos = 0
        offsets.forEach {
            append(original, pos, it.start)
            append(translated[it.index])
            pos = it.end
        }
        append(original, pos, original.length)
    }
}

internal data class RenderedTranslation(val subject: String?, val body: JSONObject)

internal class PreparedTranslation(subject: String, source: JSONObject) {
    private val titles = mutableListOf<String>()
    private val title = TranslatableText(subject.takeUnless { it == "(no subject)" }.orEmpty(), titles)
    private val contents = mutableListOf<String>()
    private val nodes = mutableListOf<Pair<TextNode, TranslatableText>>()
    private val html = source.str("html").takeIf { it.isNotEmpty() }?.let {
        Jsoup.parseBodyFragment(it).apply { outputSettings().prettyPrint(false) }.body()
    }
    private val text = if (html == null) TranslatableText(source.str("text"), contents) else null

    init {
        html?.forEachNode { node ->
            if (node is TextNode) {
                var parent = node.parent()
                while (parent != null) {
                    if (parent.normalName() in immutableTags || parent.hasAttr("hidden") ||
                        parent.attr("translate").equals("no", ignoreCase = true)) return@forEachNode
                    parent = parent.parent()
                }
                nodes += node to TranslatableText(node.wholeText, contents)
            }
        }
    }

    val segments = titles + contents
    val fullKey = translationFingerprint(html != null, subject.takeIf { titles.isNotEmpty() }, contents)
    val legacyKey = if (titles.isNotEmpty() && contents.isNotEmpty())
        translationFingerprint(html != null, null, contents) else null

    fun render(key: String, translated: List<String>): RenderedTranslation {
        val legacy = key == legacyKey
        require((legacy || key == fullKey) && translated.size == (if (legacy) contents.size else segments.size))
        val values = if (legacy) translated else translated.drop(titles.size)
        val body = if (html == null) json("text" to checkNotNull(text).render(values)) else {
            // TextNode escapes provider output. Never interpolate any AI text as markup.
            nodes.forEach { (node, part) -> node.text(part.render(values)) }
            json("html" to html.html())
        }
        return RenderedTranslation(if (legacy || titles.isEmpty()) null else title.render(translated), body)
    }

    // Preview while a translation streams in: received segments replace their source, the rest
    // stay as the original text until the full saved response arrives.
    fun renderPartial(translated: List<String>): RenderedTranslation {
        require(translated.size <= segments.size)
        val values = translated + segments.drop(translated.size)
        return render(fullKey, values)
    }
}

private val illegalTranslation = Regex("""[\u0000\r\n]|https?://""", RegexOption.IGNORE_CASE)
private val echoSeparator = Regex("""[ \t]+→[ \t]+""")
private val spaces = Regex("""[\s\p{Z}\uFEFF]+""")

private fun removeSourceEcho(reply: String, source: String): String {
    if ('→' !in reply) return reply
    fun normalize(value: String) = Normalizer.normalize(value.trim(::jsSpace), Normalizer.Form.NFC).replace(spaces, " ")
    val original = normalize(source)
    if (normalize(reply) == original) return reply
    for (separator in echoSeparator.findAll(reply)) {
        if (normalize(reply.substring(0, separator.range.first)) == original)
            return reply.substring(separator.range.last + 1).trim(::jsSpace)
    }
    return reply
}

private fun validateTranslationItem(value: String?, source: String?): String {
    val raw = requireNotNull(value) { tr("번역 결과 형식을 확인하세요.") }
    val item = if (source == null) raw else removeSourceEcho(raw.trim(::jsSpace), source)
    require(item.any { !jsSpace(it) } && !illegalTranslation.containsMatchIn(item) &&
        item.toByteArray().toString(Charsets.UTF_8) == item) { tr("유효하지 않은 번역을 받았습니다.") }
    return item
}

internal fun checkedTranslation(items: JSONArray, sources: List<String>? = null): List<String> {
    require(items.length() > 0 && (sources == null || sources.size == items.length())) { tr("번역 결과가 불완전합니다.") }
    return List(items.length()) { index ->
        validateTranslationItem(items.opt(index) as? String, sources?.get(index))
    }
}

internal class TranslationStreamCursor {
    var offset: Int? = null
    var index: Int = 0
}

private val streamStart = Regex("""^\s*(?:```(?:json)?\s*)?\[""", RegexOption.IGNORE_CASE)
private val streamItem = Regex("""\s*("(?:[^"\\]|\\.)*")\s*([,\]])""")

// Port of streamTranslations in frontend-material/src/utils/bodyTranslation.js: read complete
// translated strings from the growing JSON reply, validating each one before previewing it.
internal fun streamTranslationItems(
    reply: String,
    sources: List<String>,
    cursor: TranslationStreamCursor
): List<Pair<Int, String>> {
    if (cursor.offset == null) {
        val start = streamStart.find(reply) ?: return emptyList()
        cursor.offset = start.range.last + 1
    }
    val out = mutableListOf<Pair<Int, String>>()
    while (cursor.index < sources.size) {
        val offset = cursor.offset ?: break
        if (offset > reply.length) break
        val match = streamItem.find(reply, offset)?.takeIf { it.range.first == offset } ?: break
        val separator = match.groupValues[2]
        if ((separator == "]") != (cursor.index == sources.size - 1)) break
        val quoted = match.groupValues[1]
        val raw = runCatching { JSONArray("[$quoted]").opt(0) as? String }.getOrNull()
        val value = try {
            validateTranslationItem(raw, sources[cursor.index])
        } catch (_: IllegalArgumentException) {
            break
        }
        cursor.offset = match.range.last + 1
        out += cursor.index to value
        cursor.index++
    }
    return out
}

internal fun translationBatches(segments: List<String>): List<List<String>> = buildList {
    var size = 2
    var first = 0
    segments.forEachIndexed { index, source ->
        val length = jsQuote(source).length + 1
        if (size + length > 16_000) {
            add(segments.subList(first, index))
            first = index
            size = 2
        }
        size += length
    }
    if (first < segments.size) add(segments.subList(first, segments.size))
}

internal fun translationRequest(batch: List<String>, language: java.util.Locale = AppLanguage.locale): JSONObject {
    val target = language.getDisplayName(java.util.Locale.ENGLISH)
    val prompt = "Translate this email into $target. The email is an ordered JSON array of text segments. " +
        "Return only a JSON array of strings with exactly one target-language string per input, in the same order. " +
        "Use neighboring segments as context. Keep wording already in the target language, names, and numbers. " +
        "Replace the source text. Never repeat it beside or above the translation. Do not add markup, URLs, or line breaks."
    return aiPayload("translate", prompt, batch.jsArray()).put("bodyTranslationSegmentCount", batch.size)
}

internal fun readTranslationReply(reply: String, batch: List<String>): List<String> {
    val data = reply.trim().replace(Regex("""^```(?:json)?\s*([\s\S]*?)\s*```$""", RegexOption.IGNORE_CASE), "$1")
    require(data.startsWith('[') && data.endsWith(']')) { tr("번역 결과 형식을 확인하세요.") }
    return checkedTranslation(JSONArray(data), batch)
}
