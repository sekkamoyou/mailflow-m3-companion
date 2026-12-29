package dev.mailflow.m3

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.net.URLDecoder

internal data class MailtoDraft(
    val to: List<String>,
    val cc: List<String>,
    val bcc: List<String>,
    val subject: String,
    val body: String
)

private fun decodeMailto(raw: String): String? = try {
    // A literal plus is part of an address (user+tag@example.org); only %XX encodes spaces.
    URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
} catch (_: IllegalArgumentException) {
    null
}

private fun mailtoRecipients(values: List<String>): List<String>? {
    if (values.sumOf { it.length.toLong() } > 32_768) return null
    val tokens = values.flatMap { recipientParts(it) }.map { it.trim() }.filter { it.isNotEmpty() }
    if (tokens.size > 100) return null
    if (tokens.any { it.length > 320 || it.any(Char::isISOControl) || recipientEmail(it) == null }) return null
    return tokens.distinctBy { it.lowercase() }
}

internal fun parseMailtoDraft(target: String): MailtoDraft? {
    if (target.length !in "mailto:".length..16_384) return null
    if (!target.startsWith("mailto:", ignoreCase = true)) return null
    if (target.any { it.isWhitespace() || it.isISOControl() } || '#' in target) return null
    val payload = target.substring("mailto:".length)
    val rawPath = payload.substringBefore('?')
    val query = payload.substringAfter('?', "")
    val toRaw = mutableListOf<String>()
    val ccRaw = mutableListOf<String>()
    val bccRaw = mutableListOf<String>()
    val subjectRaw = mutableListOf<String>()
    val bodyRaw = mutableListOf<String>()
    if (rawPath.isNotEmpty()) {
        for (part in rawPath.split(',')) {
            val decoded = decodeMailto(part) ?: return null
            if (decoded.any(Char::isISOControl)) return null
            toRaw.add(decoded)
        }
    }
    if (query.isNotEmpty()) {
        for (field in query.split('&')) {
            if (field.isEmpty()) continue
            val rawName = field.substringBefore('=').let(::decodeMailto) ?: return null
            val rawValue = field.substringAfter('=', "").let(::decodeMailto) ?: return null
            when (rawName.lowercase()) {
                "to" -> toRaw.add(rawValue)
                "cc" -> ccRaw.add(rawValue)
                "bcc" -> bccRaw.add(rawValue)
                "subject" -> subjectRaw.add(rawValue)
                "body" -> bodyRaw.add(rawValue)
            }
        }
    }
    if (subjectRaw.size > 1 || bodyRaw.size > 1) return null
    val to = mailtoRecipients(toRaw) ?: return null
    val cc = mailtoRecipients(ccRaw) ?: return null
    val bcc = mailtoRecipients(bccRaw) ?: return null
    if (to.size + cc.size + bcc.size > 100) return null
    val subject = subjectRaw.singleOrNull().orEmpty()
    if (subject.length > 998 || subject.any(Char::isISOControl)) return null
    val body = bodyRaw.singleOrNull().orEmpty()
    if (body.length > 2_000_000 || '\u0000' in body) return null
    return MailtoDraft(to, cc, bcc, subject, body)
}

internal fun mailtoComposeSeed(target: String): ComposeSeed? {
    val draft = parseMailtoDraft(target) ?: return null
    return ComposeSeed(
        to = draft.to.joinToString(", "), cc = draft.cc.joinToString(", "), bcc = draft.bcc.joinToString(", "),
        subject = draft.subject, text = draft.body, mailtoLink = true
    )
}

internal fun Mailbox.openMailtoTarget(target: String) {
    if (target.startsWith("mailto:", ignoreCase = true)) {
        val seed = mailtoComposeSeed(target) ?: run {
            show(tr("메일 주소를 확인하세요."))
            return
        }
        if (accounts.none { it.optBoolean("enabled", true) }) {
            page = Page.ACCOUNTS
            return
        }
        composing = seed.copy(defaultSender = prefs.str("defaultSender"))
    } else compose(to = target)
}

// Swipe/list reply opens without fetching the message body, so a slow or failed body request
// cannot delay or block the composer. The quote is intentionally empty.
internal fun replySeedWithoutBody(row: JSONObject, replyAll: Boolean = false, defaultSender: String = ""): ComposeSeed {
    val mode = if (replyAll) "replyAll" else "reply"
    val seed = ComposeSeed(mode, ownMessageRow(row), null, accountId = row.str("account_id"), defaultSender = defaultSender)
    seed.checkedReplyDraft = true
    return seed
}

internal fun Mailbox.composeReplyFromList(row: JSONObject, replyAll: Boolean = false): Boolean {
    if (accounts.none { it.optBoolean("enabled", true) }) {
        page = Page.ACCOUNTS
        return false
    }
    val mode = if (replyAll) "replyAll" else "reply"
    editors.firstOrNull { it.message?.id == row.id && it.mode == mode }?.let {
        restoreEditor(it)
        return true
    }
    composing = replySeedWithoutBody(row, replyAll, prefs.str("defaultSender"))
    return true
}

internal fun forwardAsAttachmentSeed(row: JSONObject, defaultSender: String = ""): ComposeSeed {
    val message = ownMessageRow(row)
    val id = row.str("id")
    require(id.isNotBlank()) { tr("메일을 찾을 수 없습니다.") }
    val clean = message.str("subject").replace(Regex("[\\r\\n]+"), " ")
    val subject = if (clean.startsWith("Fwd:")) clean else "Fwd: $clean"
    val base = clean.trim().replace('/', '_').replace('\\', '_').ifBlank { "message" }
    return ComposeSeed(
        subject = subject, accountId = row.str("account_id"), defaultSender = defaultSender,
        files = listOf(MailFile("$base.eml", "message/rfc822", originalId = id))
    )
}

internal fun Mailbox.composeForwardAsAttachment(row: JSONObject): Boolean {
    if (accounts.none { it.optBoolean("enabled", true) }) {
        page = Page.ACCOUNTS
        return false
    }
    composing = forwardAsAttachmentSeed(row, prefs.str("defaultSender"))
    return true
}

// Reading view may have fitted large inline images for display. A forward keeps the originals
// when the body response says it resized any of them; failures fall back to the shown body.
internal suspend fun ComposeSeed.forwardBodyForCompose(api: MailApi): JSONObject? {
    val existing = body
    if (mode != "forward" || existing == null || !existing.optBoolean("inlineImagesFitted")) return existing
    val id = message?.str("id").orEmpty()
    if (id.isBlank()) return existing
    return try {
        val result = api.request("GET", "/mail/messages/${encode(id)}/body?original=1") as? JSONObject
        result?.takeIf { it.has("html") || it.has("text") } ?: existing
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        existing
    }
}
