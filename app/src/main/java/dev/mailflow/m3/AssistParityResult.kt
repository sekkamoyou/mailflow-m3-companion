package dev.mailflow.m3

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject

// Safe, dependency-free subset of GFM for AI output. Raw HTML in model output is always text,
// never markup, and links only survive when readerLink accepts an http(s)/mailto target.

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class ListItem(val indent: Int, val marker: String, val ordered: Boolean, val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Code(val text: String) : MdBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock
    data object Rule : MdBlock
}

private data class InlineToken(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val strike: Boolean = false,
    val code: Boolean = false,
    val link: String? = null
)

private val headingRegex = Regex("""^\s{0,3}(#{1,6})\s+(.*?)\s*$""")
private val hrRegex = Regex("""^\s{0,3}([-*_])(?:\s*\1){2,}\s*$""")
private val listRegex = Regex("""^(\s*)([-*+]|\d+[.)])\s+(.*)$""")
private val taskItemRegex = Regex("""^\[([ xX])]\s+(.*)$""")
private val tableSeparatorRegex = Regex("""^\s*\|?\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)+\|?\s*$""")
private val bareEmailRegex = Regex("""[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,253}\.[A-Za-z]{2,63}""")
private const val markdownEscapable = "\\`*_{}[]()#+-.!>~"

private fun parseMarkdownBlocks(input: String): List<MdBlock> {
    val lines = input.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val blocks = mutableListOf<MdBlock>()
    val paragraph = mutableListOf<String>()
    fun flushParagraph() {
        if (paragraph.isNotEmpty()) {
            val value = paragraph.joinToString("\n").trimEnd()
            if (value.isNotBlank()) blocks += MdBlock.Paragraph(value)
            paragraph.clear()
        }
    }
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        if (line.trimStart().startsWith("```")) {
            flushParagraph()
            i++
            val code = mutableListOf<String>()
            while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                code += lines[i]
                i++
            }
            if (i < lines.size) i++
            blocks += MdBlock.Code(code.joinToString("\n"))
            continue
        }
        if (line.isBlank()) {
            flushParagraph()
            i++
            continue
        }
        val heading = headingRegex.matchEntire(line)
        if (heading != null) {
            flushParagraph()
            blocks += MdBlock.Heading(
                heading.groupValues[1].length,
                heading.groupValues[2].trim().trimEnd('#').trim()
            )
            i++
            continue
        }
        if (hrRegex.matches(line)) {
            flushParagraph()
            blocks += MdBlock.Rule
            i++
            continue
        }
        if (line.trimStart().startsWith(">")) {
            flushParagraph()
            val quote = mutableListOf<String>()
            while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                quote += lines[i].trimStart().removePrefix(">").removePrefix(" ")
                i++
            }
            blocks += MdBlock.Quote(quote.joinToString("\n"))
            continue
        }
        val item = listRegex.matchEntire(line)
        if (item != null) {
            flushParagraph()
            val marker = item.groupValues[2]
            val content = item.groupValues[3]
            val task = taskItemRegex.matchEntire(content)
            blocks += if (task != null) {
                MdBlock.ListItem(
                    indent = item.groupValues[1].length,
                    marker = if (task.groupValues[1].equals("x", ignoreCase = true)) "☑" else "☐",
                    ordered = false,
                    text = task.groupValues[2]
                )
            } else MdBlock.ListItem(
                indent = item.groupValues[1].length,
                marker = if (marker.first().isDigit()) marker else "•",
                ordered = marker.first().isDigit(),
                text = content
            )
            i++
            continue
        }
        if (line.contains('|') && i + 1 < lines.size && tableSeparatorRegex.matches(lines[i + 1])) {
            flushParagraph()
            fun cells(value: String) = value.trim().trim('|').split('|').map { it.trim() }
            val headers = cells(line)
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].isNotBlank() && lines[i].contains('|')) {
                rows += cells(lines[i])
                i++
            }
            blocks += MdBlock.Table(headers, rows)
            continue
        }
        paragraph += line
        i++
    }
    flushParagraph()
    return blocks
}

private fun parseInline(
    input: String,
    bold: Boolean = false,
    italic: Boolean = false,
    strike: Boolean = false,
    link: String? = null,
    depth: Int = 0
): List<InlineToken> {
    if (depth > 4) return listOf(InlineToken(input, bold, italic, strike, false, link))
    val out = mutableListOf<InlineToken>()
    val text = StringBuilder()
    fun flush() {
        if (text.isNotEmpty()) {
            out += InlineToken(text.toString(), bold, italic, strike, false, link)
            text.setLength(0)
        }
    }
    var i = 0
    while (i < input.length) {
        val c = input[i]
        if (c == '\\' && i + 1 < input.length && input[i + 1] in markdownEscapable) {
            text.append(input[i + 1])
            i += 2
            continue
        }
        if (c == '`') {
            val end = input.indexOf('`', i + 1)
            if (end > i + 1) {
                flush()
                out += InlineToken(input.substring(i + 1, end), bold, italic, strike, true, link)
                i = end + 1
                continue
            }
        }
        if (c == '*' && input.startsWith("***", i)) {
            val end = input.indexOf("***", i + 3)
            if (end > i + 2) {
                flush()
                out += parseInline(input.substring(i + 3, end), true, true, strike, link, depth + 1)
                i = end + 3
                continue
            }
        }
        if (c == '_' && input.startsWith("___", i) && (i == 0 || !input[i - 1].isLetterOrDigit())) {
            val end = input.indexOf("___", i + 3)
            if (end > i + 2 && (end + 3 >= input.length || !input[end + 3].isLetterOrDigit())) {
                flush()
                out += parseInline(input.substring(i + 3, end), true, true, strike, link, depth + 1)
                i = end + 3
                continue
            }
        }
        if (c == '*' && input.startsWith("**", i)) {
            val end = input.indexOf("**", i + 2)
            if (end > i + 1) {
                flush()
                out += parseInline(input.substring(i + 2, end), true, italic, strike, link, depth + 1)
                i = end + 2
                continue
            }
        }
        if (c == '_' && input.startsWith("__", i)) {
            val end = input.indexOf("__", i + 2)
            if (end > i + 1) {
                flush()
                out += parseInline(input.substring(i + 2, end), true, italic, strike, link, depth + 1)
                i = end + 2
                continue
            }
        }
        if (c == '~' && input.startsWith("~~", i)) {
            val end = input.indexOf("~~", i + 2)
            if (end > i + 1) {
                flush()
                out += parseInline(input.substring(i + 2, end), bold, italic, true, link, depth + 1)
                i = end + 2
                continue
            }
        }
        if (c == '*') {
            val end = input.indexOf('*', i + 1)
            if (end > i + 1) {
                flush()
                out += parseInline(input.substring(i + 1, end), bold, true, strike, link, depth + 1)
                i = end + 1
                continue
            }
        }
        if (c == '_' && (i == 0 || !input[i - 1].isLetterOrDigit()) &&
            i + 1 < input.length && !input[i + 1].isWhitespace()
        ) {
            val end = input.indexOf('_', i + 1)
            if (end > i + 1 && (end + 1 >= input.length || !input[end + 1].isLetterOrDigit())) {
                flush()
                out += parseInline(input.substring(i + 1, end), bold, true, strike, link, depth + 1)
                i = end + 1
                continue
            }
        }
        if (c == '[') {
            val closeLabel = input.indexOf(']', i + 1)
            if (closeLabel > i && closeLabel + 1 < input.length && input[closeLabel + 1] == '(') {
                val closeUrl = input.indexOf(')', closeLabel + 2)
                if (closeUrl > closeLabel + 2) {
                    val rawUrl = input.substring(closeLabel + 2, closeUrl).trim().substringBefore(' ')
                    if (rawUrl.isNotBlank()) {
                        flush()
                        val safe = readerLink(rawUrl)
                        val label = input.substring(i + 1, closeLabel)
                        out += parseInline(label, bold, italic, strike, safe, depth + 1)
                        i = closeUrl + 1
                        continue
                    }
                }
            }
        }
        if (c == '<') {
            val end = input.indexOf('>', i + 1)
            if (end > i + 1) {
                val raw = input.substring(i + 1, end)
                val target = if (raw.startsWith("http://") || raw.startsWith("https://") || raw.startsWith("mailto:")) raw
                    else if (bareEmailRegex.matches(raw)) "mailto:$raw" else null
                if (target != null) {
                    val safe = readerLink(target)
                    if (safe != null) {
                        flush()
                        out += InlineToken(raw, bold, italic, strike, false, safe)
                        i = end + 1
                        continue
                    }
                }
            }
        }
        if (link == null && c.isLetterOrDigit() &&
            (i == 0 || input[i - 1] !in "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789._%+-")
        ) {
            val email = bareEmailRegex.matchAt(input, i)?.value
            if (email != null) {
                val after = i + email.length
                if (after >= input.length || !input[after].isLetterOrDigit()) {
                    val safe = readerLink("mailto:$email")
                    if (safe != null) {
                        flush()
                        out += InlineToken(email, bold, italic, strike, false, safe)
                        i = after
                        continue
                    }
                }
            }
        }
        if (link == null && (c == 'h' || c == 'H') && (i == 0 || !input[i - 1].isLetterOrDigit()) &&
            (input.startsWith("https://", i, true) || input.startsWith("http://", i, true))
        ) {
            var end = i
            while (end < input.length && !input[end].isWhitespace() && input[end] !in "<>\"'") end++
            var raw = input.substring(i, end)
            while (raw.isNotEmpty() && raw.last() in ".,;:!?") raw = raw.dropLast(1)
            while (raw.endsWith(")") && raw.count { it == '(' } < raw.count { it == ')' }) raw = raw.dropLast(1)
            val safe = raw.takeIf { it.length > 8 }?.let(::readerLink)
            if (safe != null) {
                flush()
                out += InlineToken(raw, bold, italic, strike, false, safe)
                i += raw.length
                continue
            }
        }
        text.append(c)
        i++
    }
    flush()
    return out
}

private fun htmlEscape(value: String): String = value
    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

private fun inlineHtml(tokens: List<InlineToken>): String = buildString {
    for (token in tokens) {
        var html = htmlEscape(token.text).replace("\n", "<br>")
        if (token.code) html = "<code>$html</code>"
        if (token.bold) html = "<strong>$html</strong>"
        if (token.italic) html = "<em>$html</em>"
        if (token.strike) html = "<del>$html</del>"
        if (token.link != null) {
            html = "<a href=\"${htmlEscape(token.link)}\" target=\"_blank\" rel=\"noopener noreferrer\">$html</a>"
        }
        append(html)
    }
}

private fun blockHtml(block: MdBlock): String = when (block) {
    is MdBlock.Heading -> {
        val l = block.level.coerceIn(1, 6)
        "<h$l>${inlineHtml(parseInline(block.text))}</h$l>"
    }
    is MdBlock.Paragraph -> "<p>${inlineHtml(parseInline(block.text))}</p>"
    is MdBlock.Quote -> "<blockquote><p>${inlineHtml(parseInline(block.text))}</p></blockquote>"
    is MdBlock.Code -> "<pre><code>${htmlEscape(block.text)}</code></pre>"
    is MdBlock.Rule -> "<hr>"
    is MdBlock.Table -> buildString {
        append("<table><thead><tr>")
        block.headers.forEach { append("<th>${inlineHtml(parseInline(it))}</th>") }
        append("</tr></thead>")
        if (block.rows.isNotEmpty()) {
            append("<tbody>")
            block.rows.forEach { row ->
                append("<tr>")
                row.forEach { append("<td>${inlineHtml(parseInline(it))}</td>") }
                append("</tr>")
            }
            append("</tbody>")
        }
        append("</table>")
    }
    is MdBlock.ListItem -> "<p>${htmlEscape(block.marker)} ${inlineHtml(parseInline(block.text))}</p>"
}

// Sanitized HTML for rich-text clipboard alongside the plain markdown source.
internal fun markdownHtml(text: String): String {
    val blocks = parseMarkdownBlocks(text)
    if (blocks.isEmpty()) return ""
    val out = StringBuilder()
    var index = 0
    while (index < blocks.size) {
        val block = blocks[index]
        if (block is MdBlock.ListItem) {
            val ordered = block.ordered
            val tag = if (ordered) "ol" else "ul"
            out.append("<$tag>")
            while (index < blocks.size && blocks[index] is MdBlock.ListItem && (blocks[index] as MdBlock.ListItem).ordered == ordered) {
                val item = blocks[index] as MdBlock.ListItem
                val task = if (item.marker == "☑" || item.marker == "☐") item.marker else ""
                out.append("<li>${if (task.isEmpty()) "" else "$task "}${inlineHtml(parseInline(item.text))}</li>")
                index++
            }
            out.append("</$tag>")
            continue
        }
        out.append(blockHtml(block))
        index++
    }
    return out.toString()
}

internal fun markdownAnnotated(text: String, linkColor: Color = Color.Unspecified): AnnotatedString = buildAnnotatedString {
    val blocks = parseMarkdownBlocks(text)
    fun appendTokens(tokens: List<InlineToken>) {
        for (token in tokens) {
            val start = length
            append(token.text)
            val decoration = when {
                token.link != null -> TextDecoration.Underline
                token.strike -> TextDecoration.LineThrough
                else -> null
            }
            val color = if (token.link != null) linkColor else Color.Unspecified
            addStyle(
                SpanStyle(
                    fontWeight = if (token.bold) FontWeight.Bold else null,
                    fontStyle = if (token.italic) FontStyle.Italic else null,
                    fontFamily = if (token.code) FontFamily.Monospace else null,
                    textDecoration = decoration,
                    color = color
                ),
                start,
                length
            )
            token.link?.let { target ->
                addLink(
                    LinkAnnotation.Url(
                        target,
                        TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
                    ),
                    start,
                    length
                )
            }
        }
    }
    blocks.forEachIndexed { blockIndex, block ->
        if (blockIndex > 0) {
            val separator = if (block is MdBlock.ListItem && blocks[blockIndex - 1] is MdBlock.ListItem) "\n" else "\n\n"
            append(separator)
        }
        when (block) {
            is MdBlock.Heading -> {
                val start = length
                appendTokens(parseInline(block.text))
                addStyle(
                    SpanStyle(fontWeight = FontWeight.Bold, fontSize = when (block.level) {
                        1 -> 18.sp
                        2 -> 16.sp
                        else -> 14.sp
                    }),
                    start,
                    length
                )
            }
            is MdBlock.Paragraph -> appendTokens(parseInline(block.text))
            is MdBlock.ListItem -> {
                append("  ".repeat((block.indent / 2).coerceAtMost(4)))
                append(block.marker)
                append(' ')
                appendTokens(parseInline(block.text))
            }
            is MdBlock.Quote -> {
                val lines = block.text.split('\n')
                lines.forEachIndexed { index, line ->
                    if (index > 0) append('\n')
                    append("▎ ")
                    appendTokens(parseInline(line))
                }
            }
            is MdBlock.Code -> {
                val start = length
                append(block.text)
                addStyle(SpanStyle(fontFamily = FontFamily.Monospace), start, length)
            }
            is MdBlock.Rule -> append("────────")
            is MdBlock.Table -> {
                val start = length
                append(block.headers.joinToString(" | "))
                addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, length)
                block.rows.forEach { row ->
                    append('\n')
                    append(row.joinToString(" | "))
                }
            }
        }
    }
}

@Composable
internal fun AiMarkdownText(text: String, modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    SelectionContainer(modifier) {
        Text(markdownAnnotated(text, primary), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun AiResultBox(
    title: String,
    status: String,
    text: String,
    modifier: Modifier = Modifier,
    error: String = "",
    truncated: AiTruncated? = null,
    canRegenerate: Boolean = false,
    onRegenerate: (() -> Unit)? = null,
    applyLabel: String? = null,
    onApply: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val loading = status == "loading"
    val failed = status == "error"
    var expanded by remember(text) { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    fun copyResult() {
        val clip = runCatching {
            ClipData.newHtmlText(tr("AI 결과"), text, markdownHtml(text)).also { data ->
                data.description.extras?.putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }.getOrElse { ClipData.newPlainText(tr("AI 결과"), text) }
        val success = runCatching {
            checkNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
        }.isSuccess
        if (success) {
            copied = true
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, tr("복사했습니다."), Toast.LENGTH_SHORT).show()
        } else if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(context, tr("복사하지 못했습니다"), Toast.LENGTH_SHORT).show()
        }
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1
                )
                if (loading && text.isNotEmpty()) {
                    Text(tr("생성 중…"), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!loading && !failed && canRegenerate && onRegenerate != null) {
                    BarIcon(Icons.Outlined.Refresh, tr("재생성")) { onRegenerate() }
                }
                if (!loading && !failed && text.isNotEmpty()) {
                    BarIcon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                        if (copied) tr("복사됨") else tr("복사")) { copyResult() }
                    BarIcon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        if (expanded) tr("접기") else tr("펼치기")) { expanded = !expanded }
                }
                if (onDismiss != null) {
                    BarIcon(if (loading) Icons.Outlined.Stop else Icons.Outlined.Close,
                        if (loading) tr("중지") else tr("결과 닫기")) { onDismiss() }
                }
            }
            when {
                loading && text.isEmpty() -> Text(tr("생성 중…"), style = MaterialTheme.typography.bodySmall,
                    fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                failed -> Text(
                    if (error.isBlank()) tr("AI 요청에 실패했습니다.") else tr("AI 오류: {1}", error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                else -> {
                    val primary = MaterialTheme.colorScheme.primary
                    val bodyModifier = if (expanded) Modifier.fillMaxWidth()
                    else Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(scroll)
                    SelectionContainer(modifier = bodyModifier) {
                        Text(markdownAnnotated(text, primary), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (!failed && truncated != null && truncated.total > 0) {
                Text(
                    tr("이 이메일의 처음 {1}%만 사용했습니다. 나머지는 너무 길어 AI에 보내지 않았습니다.", truncated.percent),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!loading && !failed && text.isNotBlank() && applyLabel != null && onApply != null) {
                FilledTonalButton(onClick = onApply) { Text(applyLabel) }
            }
        }
    }
}

internal data class StoredAiActionRequest(
    val actionId: String,
    val title: String,
    val purpose: String,
    val prompt: String,
    val original: String
)

internal fun aiPinnedActionAvailable(prefs: JSONObject, actionId: String): Boolean = when {
    actionId == "summarize" || actionId == "reply" || actionId == "action" -> true
    actionId.startsWith("translate-") -> actionId.removePrefix("translate-").isNotBlank()
    actionId.startsWith("custom-") -> assistantActions(prefs).any { "custom-${it.id}" == actionId }
    else -> false
}

// Rebuilds the request for a saved pinned result (reader result box Regenerate), following the
// same full/newest text split and current action definitions as the web useAiActions hook.
internal fun storedAiActionRequest(
    prefs: JSONObject,
    actionId: String,
    subject: String,
    body: JSONObject,
    instruction: String = ""
): StoredAiActionRequest? {
    val titleSubject = subject.take(100)
    return when {
        actionId == "summarize" -> {
            val text = aiMessageText(body, full = false, subject = subject)
            text.takeIf { it.isNotBlank() }?.let {
                StoredAiActionRequest(actionId, "${tr("요약")} · $titleSubject", "summarize",
                    summarizePromptForLocale(AppLanguage.code), it)
            }
        }
        actionId.startsWith("translate-") -> {
            val language = actionId.removePrefix("translate-")
            val languageName = translationLanguages[language] ?: language
            val text = aiMessageText(body, full = false, subject = subject)
            text.takeIf { it.isNotBlank() && language.isNotBlank() }?.let {
                StoredAiActionRequest(actionId, "${tr("{1} 번역", languageName)} · $titleSubject", "translate",
                    tr("메일을 {1}로 번역하고 번역문만 출력하세요.", languageName), it)
            }
        }
        actionId == "action" -> {
            val text = aiMessageText(body, full = true, subject = subject)
            text.takeIf { it.isNotBlank() && instruction.isNotBlank() }?.let {
                StoredAiActionRequest(actionId, "${tr("직접 입력")} · $titleSubject", "action",
                    instruction.trim(), it)
            }
        }
        actionId.startsWith("custom-") -> {
            val action = assistantActions(prefs).find { "custom-${it.id}" == actionId }
            val text = action?.let {
                aiMessageText(body, full = aiActionReadsWholeMessage(it), subject = subject)
            }.orEmpty()
            if (action == null || text.isBlank()) null else StoredAiActionRequest(
                actionId, "${action.label} · $titleSubject", "action", action.prompt, text
            )
        }
        else -> null
    }
}

private fun patchStoredActionRegeneration(mail: Mailbox, record: AiRecord) {
    val row = mail.current?.takeIf { it.id == record.messageId }
        ?: mail.conversation.firstOrNull { it.id == record.messageId }
        ?: mail.inlineMessages.firstOrNull { it.id == record.messageId }
        ?: mail.messages.firstOrNull { it.id == record.messageId }
        ?: mail.windows.firstOrNull { it.message.id == record.messageId }?.message
    val body = when {
        mail.current?.id == record.messageId -> mail.body ?: mail.cachedReaderBody(record.messageId)
        else -> mail.cachedReaderBody(record.messageId)
            ?: mail.windows.firstOrNull { it.message.id == record.messageId }?.body
    }
    val subject = row?.str("subject").orEmpty()
    if (row == null || body == null) {
        mail.show(tr("메일에서 처리할 텍스트를 찾을 수 없습니다."))
        return
    }
    if (record.actionId == "reply") {
        val sender = replySenderInfo(mail.accounts, row)
        val hasSignature = replyHasSignature(sender.signatureHtml, sender.signatureEnabled)
        val quoted = body.str("text").ifBlank { aiMessageText(body, full = false, subject = subject) }
        val title = record.title.ifBlank { "${tr("답장 초안")} · ${subject.take(100)}" }
        mail.aiHistory.startRun(
            mail.scope, record.messageId, record.actionId, title, instruction = record.instruction
        ) { update ->
            try {
                val conversation = loadReplyConversation(
                    ReplySource(
                        threadId = row.str("thread_id"), inReplyTo = row.str("message_id"),
                        accountId = row.str("account_id"), quotedBody = quoted,
                        originalFrom = listOf(replyAddressOf(row)), subject = subject, accounts = mail.accounts
                    ),
                    ReplyApiDeps(mail.api)
                )
                val prompt = buildReplyPrompt(
                    conversation.messages, conversation.leftOut, record.instruction, subject,
                    sender.name, hasSignature
                )
                mail.api.chat(prompt.payload, update)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { throw IllegalArgumentException(aiErrorMessage(e)) }
        }
        return
    }
    val request = storedAiActionRequest(mail.prefs, record.actionId, subject, body, record.instruction)
    if (request == null) {
        mail.show(tr("메일에서 처리할 텍스트를 찾을 수 없습니다."))
        return
    }
    val prepared = try {
        val (payload, truncated) = aiPayloadWithTruncation(request.purpose, request.prompt, request.original)
        payload to truncated
    } catch (e: Exception) {
        mail.show(aiErrorMessage(e))
        return
    }
    mail.aiHistory.startRun(
        mail.scope, record.messageId, record.actionId, request.title, prepared.second,
        instruction = record.instruction
    ) { update ->
        mail.api.chat(prepared.first, update)
    }
}

@Composable
internal fun AssistParityPinnedResults(
    mail: Mailbox,
    messageId: String,
    modifier: Modifier = Modifier,
    actionAvailable: ((String) -> Boolean)? = null,
    onRegenerate: ((String) -> Unit)? = null,
    onApplyReply: ((String) -> Unit)? = null,
    applyReplyLabel: String? = null
) {
    if (messageId.isBlank()) return
    val history = mail.aiHistory
    val runs = history.runStates.values.filter { it.messageId == messageId }
    val runKeys = runs.map { it.key }.toSet()
    val records = history.records.filter { it.messageId == messageId && keyOf(it.messageId, it.actionId) !in runKeys }
    if (runs.isEmpty() && records.isEmpty()) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        records.forEach { record ->
            val available = actionAvailable?.invoke(record.actionId)
                ?: aiPinnedActionAvailable(mail.prefs, record.actionId)
            val canRegenerate = available && (record.actionId != "action" || record.instruction.isNotBlank())
            val regenerateAction: (() -> Unit)? = if (!canRegenerate) null
                else if (onRegenerate != null) ({ onRegenerate(record.actionId) })
                else ({ patchStoredActionRegeneration(mail, record) })
            AiResultBox(
                title = record.title.ifBlank { record.actionId },
                status = "done",
                text = record.result,
                truncated = record.truncated,
                canRegenerate = canRegenerate,
                onRegenerate = regenerateAction,
                applyLabel = if (record.actionId == "reply") applyReplyLabel else null,
                onApply = if (record.actionId == "reply" && onApplyReply != null) {
                    { onApplyReply(record.result) }
                } else null,
                onDismiss = { mail.aiHistory.dismissResult(record.messageId, record.actionId) }
            )
        }
        runs.forEach { run ->
            AiResultBox(
                title = run.label,
                status = if (run.failed) "error" else "loading",
                text = run.text,
                error = run.error,
                truncated = run.truncated,
                canRegenerate = false,
                onDismiss = { mail.aiHistory.dismissResult(run.messageId, run.actionId) }
            )
        }
    }
}
