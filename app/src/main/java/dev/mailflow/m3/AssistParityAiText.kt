package dev.mailflow.m3

import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

// Port of frontend-material/src/utils/aiMessageText.js (#646, #647, #872).
// The model reads what the user reads: visible text, without CSS, quoted history for built-in
// actions, and without bare tracking URLs; custom actions keep the whole message and link targets.

private val looksHtmlStart = Regex("""^\s*<(?:!doctype|html|head|body)[\s>]""", RegexOption.IGNORE_CASE)
private val looksHtmlAttribute = Regex("""<[a-z][a-z0-9]*\s[^>]*=[^>]*>""", RegexOption.IGNORE_CASE)
private val looksHtmlStyle = Regex("""<(?:style|script)[\s>]""", RegexOption.IGNORE_CASE)
private val closingTag = Regex("""</[a-z][a-z0-9]*\s*>""", RegexOption.IGNORE_CASE)

private fun looksLikeHtml(text: String): Boolean {
    val head = text.take(2048)
    if (looksHtmlStart.containsMatchIn(head)) return true
    if (looksHtmlAttribute.containsMatchIn(head)) return true
    if (looksHtmlStyle.containsMatchIn(head)) return true
    return closingTag.findAll(head).count() >= 3
}

private fun looksLikeHtmlDocument(text: String): Boolean {
    val head = text.take(2048)
    if (looksHtmlStart.containsMatchIn(head)) return true
    if (looksHtmlStyle.containsMatchIn(head)) return true
    return closingTag.findAll(head).count() >= 3
}

private val inertSelector = "script, style, head, title, noscript, template"

private val forwardMarkerRe = Regex(
    """^\s{0,8}(?:begin\s+forwarded\s+message|начало\s+пересылаемого\s+сообщения""" +
        """|[-–—_=]{4,}\s*(?:begin\s+)?(?:forwarded\s+message|пересланное\s+сообщение""" +
        """|weitergeleitete\s+nachricht|välitetty\s+viesti|mensaje\s+reenviado""" +
        """|message\s+transféré|messaggio\s+inoltrato|doorgestuurd\s+bericht""" +
        """|przekazana\s+wiadomość|mensagem\s+encaminhada))""",
    RegexOption.IGNORE_CASE
)

private val blockTags = setOf(
    "address", "article", "aside", "caption", "center", "dd", "div", "dl", "dt", "fieldset",
    "figcaption", "figure", "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6", "header",
    "li", "main", "nav", "ol", "p", "pre", "section", "table", "tbody", "td", "tfoot", "th",
    "thead", "tr", "ul"
)

private fun isQuoteWrapper(element: Element): Boolean {
    val name = element.normalName()
    if (name == "blockquote" && element.attr("type").equals("cite", ignoreCase = true)) return true
    val classes = element.attr("class")
    return "gmail_quote" in classes || "gmail_attr" in classes || "yahoo_quoted" in classes
}

private fun nodeText(node: Node, keepQuotes: Boolean): String {
    val out = StringBuilder()
    fun walk(current: Node) {
        for (child in current.childNodes()) {
            when (child) {
                is TextNode -> out.append(child.wholeText)
                is Element -> {
                    val name = child.normalName()
                    if (name == "br") {
                        out.append('\n')
                        continue
                    }
                    if (name == "a" && keepQuotes) {
                        val href = child.attr("href").trim()
                        val label = nodeText(child, keepQuotes)
                        if (label.trim().isEmpty()) continue
                        val bare = href.startsWith("mailto:") && href.removePrefix("mailto:") == label.trim()
                        out.append(
                            if (href.isNotEmpty() && href != label.trim() && !bare) "$label ($href)" else label
                        )
                        continue
                    }
                    val block = name in blockTags
                    if (block) out.append('\n')
                    walk(child)
                    if (block) out.append('\n')
                }
            }
        }
    }
    walk(node)
    return out.toString()
}

private val quoteIntroRe = Regex(
    """^\s{0,8}.{1,220}(?:wrote|schrieb|schreef|a écrit|ha scritto|escribió|escreveu""" +
        """|kirjoitti|napisał(?:a)?|написал(?:а)?|写道|작성)\s*[:：]\s*$""",
    RegexOption.IGNORE_CASE
)
private val quotedAddress = Regex("""<[^<>]+@[^<>]+>""")
private fun looksAttributed(line: String) = line.any { it.isDigit() } || quotedAddress.containsMatchIn(line)

private val quoteHeaderLineRe = Regex(
    """^\s{0,8}(?:from|sent|to|cc|bcc|subject|date|reply|sender""" +
        """|от|отправлено|кому|копия|тема|дата|ответ""" +
        """|lähettäjä|lähetetty|vastaanottaja|aihe|kopio|päiväys""" +
        """|von|an|gesendet|betreff|datum|kopie""" +
        """|de|à|envoyé|objet""" +
        """|para|enviado|asunto|fecha""" +
        """|da|inviato|oggetto""" +
        """|enviada|assunto""" +
        """|van|aan|verzonden|onderwerp""" +
        """|od|do|wysłano|temat|komu|odesláno|předmět""" +
        """|差出人|送信者|送信日時|送信|日付|宛先|件名""" +
        """|发件人|發件人|寄件者|发送时间|發送時間|寄件日期|日期|收件人|收件者|抄送|副本|主题|主題|主旨""" +
        """|보낸\s?사람|보낸\s?날짜|날짜|받는\s?사람|참조|제목""" +
        """)\s*[:：]""",
    RegexOption.IGNORE_CASE
)
private val headerFromRe = Regex(
    """^\s{0,8}(?:from|von|de|da|od|van|lähettäjä|от|差出人|送信者|发件人|發件人|寄件者|보낸\s?사람)\s*[:：]""",
    RegexOption.IGNORE_CASE
)
private val headerDateRe = Regex(
    """^\s{0,8}(?:sent|date|gesendet|datum|envoyé|enviado|inviato|wysłano|odesláno|verzonden|enviada|lähetetty|päiväys|дата|отправлено|送信日時|送信|日付|发送时间|發送時間|寄件日期|日期|보낸\s?날짜|날짜)\s*[:：]""",
    RegexOption.IGNORE_CASE
)
private val headerSubjectRe = Regex(
    """^\s{0,8}(?:subject|betreff|objet|asunto|oggetto|onderwerp|aihe|тема|temat|předmět|assunto|件名|主题|主題|主旨|제목)\s*[:：]""",
    RegexOption.IGNORE_CASE
)
private val originalMessageRe = Regex(
    """^\s*[-_=]{2,}\s*(?:original message|ursprüngliche nachricht|message d'origine""" +
        """|mensaje original|messaggio originale|oorspronkelijk bericht|wiadomość oryginalna|původní zpráva""" +
        """|исходное сообщение|alkuperäinen viesti|mensagem original|元のメッセージ|原始邮件|原始郵件|원본 메시지)\s*[-_=]{2,}\s*$""",
    RegexOption.IGNORE_CASE
)
private val replySubjectValueRe = Regex(
    """^\s*(?:re|aw|sv|vs|odp|odw|antw|r|ref|ответ|回复|答复|回覆|회신|답장)\s*[:：]""",
    RegexOption.IGNORE_CASE
)
private val forwardSubjectPrefixRe = Regex(
    """^\s*(?:fwd|fw|wg|tr|rv|i|vs|转发|轉寄|轉發|전달)\s*[:：]""",
    RegexOption.IGNORE_CASE
)
private val subjectPrefixesRe = Regex(
    """^(?:\s*(?:(?:re|aw|sv|vs|odp|odw|antw|r|ref|ответ|回复|答复|回覆|회신|답장|fwd|fw|wg|tr|rv|i|转发|轉寄|轉發|전달)(?:\[\d+\])?\s*[:：]|\[[^\]]{0,60}\]))+""",
    RegexOption.IGNORE_CASE
)
private val anyWhitespace = Regex("""\s+""")
private fun baseSubject(value: String) =
    value.replace(subjectPrefixesRe, "").replace(anyWhitespace, " ").trim().lowercase()

private fun quoteHeaderRunSubject(lines: List<String>, from: Int): String? {
    var subject: String? = null
    val kinds = mutableSetOf<String>()
    var seen = 0
    var i = from
    while (i < lines.size && seen < 12) {
        val line = lines[i]
        i++
        if (line.isBlank()) continue
        seen++
        when {
            headerFromRe.containsMatchIn(line) -> kinds += "from"
            headerDateRe.containsMatchIn(line) -> kinds += "date"
            else -> {
                val label = headerSubjectRe.find(line)
                if (label != null) {
                    kinds += "subject"
                    subject = line.substring(label.range.last + 1).trim()
                } else if (!quoteHeaderLineRe.containsMatchIn(line)) break
            }
        }
    }
    return if ("from" in kinds && "date" in kinds && "subject" in kinds) subject.orEmpty() else null
}

private fun hasDescendantBlockquote(node: Element): Boolean =
    node.getElementsByTag("blockquote").any { it !== node }

private fun isForwardWrapper(node: Element): Boolean {
    val lines = nodeText(node, keepQuotes = false).split('\n')
    var first = -1
    var second = -1
    for (i in lines.indices) {
        if (lines[i].trim().isEmpty()) continue
        if (first < 0) first = i else {
            second = i
            break
        }
    }
    if (first < 0) return false
    if (forwardMarkerRe.containsMatchIn(lines[first])) return true
    if (quoteIntroRe.containsMatchIn(lines[first]) && looksAttributed(lines[first])) return false
    if (quoteHeaderRunSubject(lines, first) != null) return true
    if (second >= 0 && quoteHeaderRunSubject(lines, second) != null) return true
    return node.normalName() != "blockquote" && !hasDescendantBlockquote(node)
}

private sealed interface QuoteSegment {
    data class Text(val value: String) : QuoteSegment
    data class Wrapper(val element: Element) : QuoteSegment
}

private fun cutTrailingQuoteWrappers(root: Element) {
    val segments = mutableListOf<QuoteSegment>()
    val run = StringBuilder()
    fun flush() {
        if (run.isNotEmpty()) {
            if (run.toString().trim().isNotEmpty()) segments += QuoteSegment.Text(run.toString())
            run.setLength(0)
        }
    }
    fun walk(node: Node, wrapped: Boolean) {
        for (child in node.childNodes()) {
            when (child) {
                is TextNode -> if (!wrapped) run.append(child.wholeText)
                is Element -> {
                    val name = child.normalName()
                    val breaks = name == "br" || name in blockTags
                    if (breaks && !wrapped) run.append('\n')
                    val quote = !wrapped && isQuoteWrapper(child)
                    if (quote) {
                        flush()
                        segments += QuoteSegment.Wrapper(child)
                    }
                    walk(child, wrapped || quote)
                    if (breaks && !wrapped) run.append('\n')
                }
            }
        }
    }
    walk(root, false)
    flush()
    fun real(segment: QuoteSegment): Boolean =
        segment is QuoteSegment.Text && segment.value.replace(anyWhitespace, " ").trim().isNotEmpty()
    val before = BooleanArray(segments.size)
    val after = BooleanArray(segments.size)
    var seen = false
    for (i in segments.indices) {
        before[i] = seen
        if (real(segments[i])) seen = true
    }
    seen = false
    for (i in segments.indices.reversed()) {
        after[i] = seen
        if (real(segments[i])) seen = true
    }
    for (i in segments.indices) {
        val segment = segments[i]
        if (segment is QuoteSegment.Wrapper && before[i] && !after[i] && !isForwardWrapper(segment.element)) {
            segment.element.remove()
        }
    }
}

private fun stripTagsFallback(html: String): String = Regex("<[^<>]*>").replace(html, " ")

private fun htmlToText(html: String, keepQuotes: Boolean, subject: String): String {
    return try {
        val doc = Jsoup.parse(html)
        doc.select(inertSelector).remove()
        val root = doc.body()
        if (!keepQuotes && !forwardSubjectPrefixRe.containsMatchIn(subject)) cutTrailingQuoteWrappers(root)
        nodeText(root, keepQuotes)
    } catch (_: Exception) {
        stripTagsFallback(html)
    } catch (_: StackOverflowError) {
        stripTagsFallback(html)
    }
}

private val zeroWidthFiller = Regex("""[\u00ad\u200b-\u200d\ufeff]""")
private val imagePlaceholder = Regex("""\[image:[^\]]*\]|(\[image:[^\]]*)""", RegexOption.IGNORE_CASE)
private val urlScheme = Regex("""(?:https?://|mailto:)[^\s<>()\[\]]+""", RegexOption.IGNORE_CASE)
private val bareWww = Regex("""(?<![\w@.])www\.[^\s<>()\[\]]+""", RegexOption.IGNORE_CASE)
private val emptyWrapper = Regex("""\(\s*\)|\[\s*\]|<\s*>""")
private val spaceRuns = Regex("""[ \t]+""")
private val spaceAroundNewline = Regex(""" ?\n ?""")
private val threeNewlines = Regex("""\n{3,}""")

internal fun cleanForAi(
    text: String,
    keepLinks: Boolean = false,
    keepSpacing: Boolean = false
): String {
    var out = zeroWidthFiller.replace(text, "")
    out = imagePlaceholder.replace(out) { it.groupValues[1] }
    if (!keepLinks) {
        out = urlScheme.replace(out, "")
        out = bareWww.replace(out, "")
        out = emptyWrapper.replace(out, " ")
    }
    if (!keepSpacing) out = spaceRuns.replace(out, " ")
    return threeNewlines.replace(spaceAroundNewline.replace(out, "\n"), "\n\n").trim()
}

internal fun stripQuotedHistory(text: String, subject: String = ""): String {
    val lines = text.split('\n')
    fun isQuoteLine(line: String) = Regex("""^\s{0,8}>""").containsMatchIn(line) ||
        (quoteIntroRe.containsMatchIn(line) && looksAttributed(line))
    var lastOwn = -1
    for (i in lines.indices.reversed()) {
        val line = lines[i]
        if (line.isBlank() || isQuoteLine(line)) continue
        lastOwn = i
        break
    }
    val envelopeForward = forwardSubjectPrefixRe.containsMatchIn(subject)
    var sawContent = false
    for (i in lines.indices) {
        val line = lines[i]
        if (line.isBlank()) continue
        if (isQuoteLine(line)) {
            if (sawContent && i > lastOwn) return lines.subList(0, i).joinToString("\n")
        } else if (forwardMarkerRe.containsMatchIn(line)) {
            return text
        } else if (quoteHeaderLineRe.containsMatchIn(line)) {
            val runSubject = quoteHeaderRunSubject(lines, i)
            if (runSubject == null) continue
            val quotesThread = if (subject.isNotEmpty()) {
                replySubjectValueRe.containsMatchIn(subject) &&
                    baseSubject(runSubject) == baseSubject(subject)
            } else replySubjectValueRe.containsMatchIn(runSubject)
            if (envelopeForward || !quotesThread) return text
            if (sawContent) {
                var end = i
                var above = end - 1
                while (above >= 0 && lines[above].isBlank()) above--
                if (above >= 0 && originalMessageRe.matches(lines[above])) end = above
                return lines.subList(0, end).joinToString("\n")
            }
        } else {
            sawContent = true
        }
    }
    return text
}

internal fun aiMessageText(body: JSONObject?, full: Boolean = false, subject: String = ""): String {
    if (body == null) return ""
    val text = (body.opt("text") as? String).orEmpty()
    val html = (body.opt("html") as? String).orEmpty()
    fun finish(value: String, spacing: Boolean): String {
        val cleaned = cleanForAi(value, keepLinks = full, keepSpacing = spacing)
        return if (full) cleaned else stripQuotedHistory(cleaned, subject)
    }
    if (text.isNotEmpty() && !looksLikeHtml(text)) return finish(text, true)
    if (html.isNotEmpty() || (text.isNotEmpty() && looksLikeHtmlDocument(text))) {
        return finish(htmlToText(html.ifEmpty { text }, full, subject), false)
    }
    if (text.isNotEmpty()) return finish(text, true)
    return ""
}

internal fun cutPoint(text: String, end: Int): Int {
    val limit = end.coerceIn(0, text.length)
    if (limit == 0) return 0
    val floor = kotlin.math.floor(limit * 0.9).toInt()
    val para = if (limit >= 2) text.lastIndexOf("\n\n", limit - 2) else -1
    if (para >= floor && para >= 0) return para
    for (i in limit - 1 downTo floor) {
        if (text[i] in ".!?\n\u3002\uff01\uff1f") return i + 1
    }
    val space = text.lastIndexOf(' ', limit - 1)
    return if (space >= floor && space >= 0) space else limit
}

internal data class AiTruncated(val shown: Int, val total: Int) {
    val percent: Int get() = if (total <= 0) 0 else maxOf(1, (100L * shown / total).toInt())
}

internal fun aiActionReadsWholeMessage(action: AssistantAction?): Boolean =
    action != null && action.id != "seed-translate-en" &&
        action.id !in setOf("summarize", "translate", "reply", "action", "classify")
