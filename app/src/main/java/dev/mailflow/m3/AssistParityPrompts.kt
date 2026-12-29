package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

// Prompt builders ported from frontend-material/src/components/ComposeModal.jsx (#202/#633/#647)
// and frontend-material/src/utils/aiSenderNote.js / aiText.js.

private val signatureBlockTags = setOf(
    "p", "div", "li", "tr", "table", "ul", "ol", "blockquote", "pre", "h1", "h2", "h3", "h4", "h5", "h6"
)
private val whitespaceRuns = Regex("""\s+""")
private val threeOrMoreNewlines = Regex("""\n{3,}""")

internal fun signatureText(html: String?): String {
    if (html.isNullOrBlank()) return ""
    val body = Jsoup.parse(html).body()
    val out = StringBuilder()
    fun atLineStart() = out.isEmpty() || out.last() == '\n'
    fun newline() {
        while (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1)
        if (!atLineStart()) out.append('\n')
    }
    fun space() {
        if (!atLineStart() && out.last() != ' ') out.append(' ')
    }
    fun walk(node: Node) {
        for (child in node.childNodes()) {
            when (child) {
                is TextNode -> {
                    val text = whitespaceRuns.replace(child.wholeText, " ")
                    out.append(if (atLineStart() || out.lastOrNull() == ' ') text.trimStart() else text)
                }
                is Element -> {
                    val name = child.normalName()
                    when {
                        name == "br" -> {
                            while (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1)
                            out.append('\n')
                        }
                        name == "img" -> {
                            space()
                            out.append("[image]")
                        }
                        name == "style" || name == "script" -> {}
                        else -> {
                            val block = name in signatureBlockTags
                            if (block) newline()
                            walk(child)
                            if (block) newline() else if (name == "td" || name == "th") space()
                        }
                    }
                }
            }
        }
    }
    walk(body)
    return out.toString().split('\n').joinToString("\n") { it.trim() }
        .replace(threeOrMoreNewlines, "\n\n").trim().take(1000).trim()
}

internal fun aiSenderNote(name: String = "", signature: String = "", rewriting: Boolean = false): String {
    val sender = name.trim()
    val sig = signature.trim()
    val lines = mutableListOf<String>()
    if (sender.isNotEmpty()) lines += "The email is from $sender."
    if (sig.isNotEmpty()) {
        lines += "The sender's signature is added automatically below the text you return:"
        lines += "\"\"\""
        lines += sig
        lines += "\"\"\""
    }
    if (rewriting) {
        lines += "Keep the closing line, and any name after it, if the email has them, but do not add a closing line, sign-off, name or contact details that it does not have."
        lines += "Keep any text in square brackets that the email has, such as [TBD], as it is."
    } else if (sig.isNotEmpty()) {
        lines += "Do not end the text with a signature, the sender's name or contact details, and if the signature already begins with a closing line (such as \"Thank you,\"), do not add another one."
    } else if (sender.isNotEmpty()) {
        lines += "No signature is added, so sign the email off as $sender."
    } else {
        lines += "No signature is added and the sender's name is not known, so end with a brief closing line and no name."
    }
    lines += "Never use a placeholder such as [Your Name] or [Your Title] for the sender's name or sign-off."
    return lines.joinToString("\n")
}

// Keeps the model's plain-text suggestion as text: markup it emits is escaped, not interpreted.
internal fun aiTextToHtml(text: String?): String {
    val escaped = (text ?: "").replace(Regex("""\r\n?"""), "\n")
        .split('\n').joinToString("\n") { it.trimEnd() }.trim()
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    return escaped.split(Regex("""\n{2,}"""))
        .joinToString("<p></p>") { paragraph -> "<p>${paragraph.replace("\n", "<br>")}</p>" }
}

internal data class ComposePrompt(val system: String, val user: String)

internal fun composeActionPrompt(
    action: String, body: String, subject: String = "", to: String = ""
): ComposePrompt? = when (action) {
    "draft" -> ComposePrompt(
        "You are a professional email writing assistant. Write a complete, well-structured email based on the provided subject and recipient context. Return only the email body text. Use plain text with no markdown or HTML. Use double newlines between paragraphs.",
        "Subject: ${subject.ifEmpty { "(none)" }}\nTo: ${to.ifEmpty { "(none)" }}\n\nWrite a complete professional email."
    )
    "improve" -> ComposePrompt(
        "You are a professional email writing assistant. Improve the following email for clarity, tone, and professionalism. Return only the improved email body text. Use plain text with no markdown or HTML.",
        body.trim().ifEmpty { "(empty)" }
    )
    "shorten" -> ComposePrompt(
        "You are a professional email writing assistant. Shorten the following email while preserving all key information. Return only the shortened email body text. Use plain text with no markdown or HTML.",
        body.trim().ifEmpty { "(empty)" }
    )
    "grammar" -> ComposePrompt(
        "You are a professional email writing assistant. Fix the grammar, spelling, and punctuation in the following email without changing its meaning. Return only the corrected text. Use plain text with no markdown or HTML.",
        body.trim().ifEmpty { "(empty)" }
    )
    else -> null
}

internal data class ComposePayload(val payload: JSONObject, val userText: String)

// Exact writing-assistant message shape from ComposeModal: system (with sender/signature note)
// and the user text, with purpose compose. The caller checks userText.length against the limit.
internal fun composePayload(
    action: String, body: String, subject: String = "", to: String = "",
    senderName: String = "", signature: String = ""
): ComposePayload {
    val prompt = requireNotNull(composeActionPrompt(action, body, subject, to)) { "Unknown compose action" }
    val system = prompt.system + "\n\n" + aiSenderNote(senderName, signature, rewriting = action != "draft")
    val messages = JSONArray()
        .put(json("role" to "system", "content" to system))
        .put(json("role" to "user", "content" to prompt.user))
    return ComposePayload(json("purpose" to "compose", "messages" to messages), prompt.user)
}

// Existing direct-instruction flow (and the detailed/translate chips) still lets the user send
// their own instruction with the draft quoted as untrusted material.
internal fun customComposePayload(instruction: String, body: String): Pair<JSONObject, AiTruncated?> =
    aiPayloadWithTruncation(
        "compose",
        instruction.trim() + "\n" + tr("작성한 메일 본문만 출력하세요."),
        body
    )

internal fun aiErrorMessage(error: Throwable): String {
    if (error is ApiError) {
        when (error.details.str("code")) {
            "ai_user_disabled" -> return tr("관리자가 이 계정에서 AI를 사용할 수 없도록 설정했습니다.")
            "ai_feature_disabled" -> return if (error.details.str("feature") == "summarize")
                tr("관리자가 메일 요약 및 AI 액션을 껐습니다.")
            else tr("관리자가 AI 작성 도우미를 껐습니다.")
        }
    }
    return error.userMessage()
}

internal fun writingLanguageLabel(languageCode: String): String =
    java.util.Locale.forLanguageTag(languageTag(languageCode)).getDisplayName(AppLanguage.locale)

// Kept for parity tests: the JSON chat body for one-off direct questions.
internal fun chatRequestPayload(turns: List<ChatTurn>, input: String): JSONObject = chatPayload(turns, input)
