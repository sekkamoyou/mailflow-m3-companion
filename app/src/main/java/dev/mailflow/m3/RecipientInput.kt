package dev.mailflow.m3

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

// Port of the web 4.8.1 recipient input handling (frontend-material/src/utils/recipientInput.js).
// Recipient fields split on commas and line breaks outside quotes and angle brackets, strip
// mailto: URIs and route their cc/bcc into the fields that own them instead of leaking a Bcc
// into the field that was pasted into.

internal data class RawRecipientSplit(val parts: List<String>, val open: Boolean)

internal data class RecipientCopies(val cc: List<String> = emptyList(), val bcc: List<String> = emptyList()) {
    val isEmpty: Boolean get() = cc.isEmpty() && bcc.isEmpty()
}

internal data class RecipientList(
    val parts: List<String> = emptyList(),
    val open: Boolean = false,
    val strippedMailto: Boolean = false,
    val cc: List<String> = emptyList(),
    val bcc: List<String> = emptyList()
)

internal data class RecipientDraft(val parts: List<String>, val pending: String)

internal data class FinalRecipients(val to: List<String>, val cc: List<String>, val bcc: List<String>)

internal sealed interface RecipientPasteResult {
    val cc: List<String>
    val bcc: List<String>

    data class Chips(
        val recipients: List<String>,
        override val cc: List<String> = emptyList(),
        override val bcc: List<String> = emptyList()
    ) : RecipientPasteResult

    data class Value(
        val value: String,
        val caret: Int,
        override val cc: List<String> = emptyList(),
        override val bcc: List<String> = emptyList()
    ) : RecipientPasteResult
}

private const val MAX_MAILTO_DEPTH = 3

// `(?:mailto:\s*(?://)?)+` case-insensitively, walked manually so hostile long prefixes cannot
// make the regex engine backtrack.
private fun mailtoPrefixLength(text: String): Int {
    var index = 0
    var matched = false
    while (index + 7 <= text.length && text.regionMatches(index, "mailto:", 0, 7, ignoreCase = true)) {
        matched = true
        index += 7
        while (index < text.length && text[index].isWhitespace()) index++
        if (text.startsWith("//", index)) index += 2
    }
    return if (matched) index else -1
}

private fun startsWithMailto(text: String): Boolean = mailtoPrefixLength(text) >= 0

private fun stripMailtoPrefix(text: String): String {
    val length = mailtoPrefixLength(text)
    return if (length < 0) text else text.substring(length)
}

private fun hexDigit(ch: Char): Int = when (ch) {
    in '0'..'9' -> ch - '0'
    in 'a'..'f' -> ch - 'a' + 10
    in 'A'..'F' -> ch - 'A' + 10
    else -> -1
}

// decodeURIComponent semantics: percent escapes are strict UTF-8, literal `+` stays a plus.
private fun strictDecode(raw: String): String? {
    val out = StringBuilder(raw.length)
    var index = 0
    while (index < raw.length) {
        if (raw[index] != '%') {
            out.append(raw[index])
            index++
            continue
        }
        val bytes = ByteArrayOutputStream()
        while (index < raw.length && raw[index] == '%') {
            if (index + 2 >= raw.length) return null
            val high = hexDigit(raw[index + 1])
            val low = hexDigit(raw[index + 2])
            if (high < 0 || low < 0) return null
            bytes.write((high shl 4) or low)
            index += 3
        }
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val decoded = try {
            decoder.decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        } catch (_: Exception) {
            return null
        }
        out.append(decoded)
    }
    return out.toString()
}

internal fun safeDecodeRecipient(raw: String): String = strictDecode(raw) ?: raw

private fun stripTrailingFragment(str: String): String {
    val hash = str.indexOf('#')
    if (hash < 0) return str
    val at = str.indexOf('@')
    return if (at >= 0 && hash > at) str.substring(0, hash) else str
}

// Splits a raw recipient string on commas and line breaks outside "..." and <...>. In the query
// of a bare mailto: URI a comma stays part of the URI unless whitespace or another mailto: follows
// it, so a Bcc list in a link is not split into the field the link was pasted into.
private data class RecipientScan(val committed: List<String>, val tail: String, val open: Boolean)

private fun scanRecipients(text: String): RecipientScan {
    val parts = ArrayList<String>()
    var start = 0
    var inQuote = false
    var inAngle = false
    var queryChecked = false
    var inMailtoQuery = false
    for ((index, ch) in text.withIndex()) {
        when {
            ch == '"' && !inAngle -> inQuote = !inQuote
            ch == '<' && !inQuote -> inAngle = true
            ch == '>' && !inQuote -> inAngle = false
            inQuote || inAngle -> continue
            ch == '?' && !queryChecked -> {
                queryChecked = true
                inMailtoQuery = startsWithMailto(text.substring(start, index).trimStart())
            }
            ch == ',' || ch == '\r' || ch == '\n' -> {
                // Delay committing a comma at the end of a partially typed query. The next
                // character may still be part of the Bcc list, not another visible recipient.
                if (ch == ',' && inMailtoQuery && (index == text.lastIndex ||
                    (!text[index + 1].isWhitespace() &&
                        !text.regionMatches(index + 1, "mailto:", 0, 7, ignoreCase = true)))) continue
                text.substring(start, index).trim().takeIf(String::isNotEmpty)?.let(parts::add)
                start = index + 1
                inMailtoQuery = false
                queryChecked = false
            }
        }
    }
    return RecipientScan(parts, text.substring(start).trimStart(), inQuote || inAngle)
}

internal fun splitRawRecipients(text: String?): RawRecipientSplit {
    val scan = scanRecipients(text.orEmpty())
    val tail = scan.tail.trimEnd()
    return RawRecipientSplit(if (tail.isEmpty()) scan.committed else scan.committed + tail, scan.open)
}

internal fun splitRecipientDraft(text: String): RecipientDraft {
    val scan = scanRecipients(text)
    return RecipientDraft(scan.committed, scan.tail)
}

// `,(?:[^,<]*<)?\s*mailto:` case-insensitively, linear on every input.
private fun hasSecondMailtoAfterComma(text: String): Boolean {
    var start = 0
    while (true) {
        val comma = text.indexOf(',', start)
        if (comma < 0) return false
        var end = comma + 1
        while (end < text.length && text[end] != ',' && text[end] != '<') end++
        var probe = if (end < text.length && text[end] == '<') end + 1 else comma + 1
        while (probe < text.length && text[probe].isWhitespace()) probe++
        if (text.regionMatches(probe, "mailto:", 0, 7, ignoreCase = true)) return true
        start = comma + 1
    }
}

private data class NamedMailto(val name: String, val uri: String)

private fun matchNamedMailto(part: String): NamedMailto? {
    if (!part.endsWith(">")) return null
    val lt = part.lastIndexOf('<')
    if (lt <= 0) return null
    val uri = part.substring(lt + 1, part.length - 1).trim()
    val name = part.substring(0, lt).trim()
    if (name.isEmpty() || !uri.startsWith("mailto:", ignoreCase = true)) return null
    return NamedMailto(name, uri)
}

private val ANGLE_MAILTO = Regex("<\\s*(mailto:[^>]*)>", RegexOption.IGNORE_CASE)

private fun isBareAddress(text: String): Boolean {
    if (text.isEmpty()) return false
    val at = text.indexOf('@')
    if (at <= 0 || at == text.length - 1 || text.indexOf('@', at + 1) >= 0) return false
    for (ch in text) {
        if (ch.isWhitespace() || ch in ",<>\"?&=%#") return false
    }
    return true
}

private fun looksLikeRecipient(part: String): Boolean {
    if (isBareAddress(part)) return true
    if (!part.endsWith(">")) return false
    val lt = part.lastIndexOf('<')
    return lt >= 0 && isBareAddress(part.substring(lt + 1, part.length - 1).trim())
}

// A mailto URI followed by another recipient: `mailto:a?subject=Hi, Bob <b@x.com>`. Plain words
// after the comma stay part of the subject and are dropped with it.
private fun recipientAfterMailto(text: String): Boolean {
    var inQuote = false
    var inAngle = false
    var start = -1
    for (index in text.indices) {
        val ch = text[index]
        when {
            ch == '"' && !inAngle -> inQuote = !inQuote
            ch == '<' && !inQuote -> inAngle = true
            ch == '>' && !inQuote -> inAngle = false
            ch == ',' && !inQuote && !inAngle -> {
                if (start >= 0 && looksLikeRecipient(text.substring(start, index).trim())) return true
                start = if (index + 1 < text.length && text[index + 1].isWhitespace()) index + 1 else -1
            }
        }
    }
    return start >= 0 && looksLikeRecipient(text.substring(start).trim())
}

private class CopyBucket {
    val cc = ArrayList<String>()
    val bcc = ArrayList<String>()
}

// Expands one mailto: URI. `?to=` values are parsed by hand because URL/query helpers turn a
// literal `+` into a space and would corrupt plus-addressed mailboxes.
private fun expandMailtoUri(uri: String, depth: Int = 0, copies: CopyBucket? = null): List<String> {
    val trimmed = uri.trim()
    val rest = stripMailtoPrefix(trimmed)
    if (rest.isEmpty()) return emptyList()
    val queryIndex = rest.indexOf('?')
    val pathRaw = if (queryIndex >= 0) rest.substring(0, queryIndex) else rest
    val queryRaw = if (queryIndex >= 0) rest.substring(queryIndex + 1).substringBefore('#') else ""
    val out = ArrayList<String>()
    val decodedPath = safeDecodeRecipient(stripTrailingFragment(pathRaw)).trim()
    if (decodedPath.isNotEmpty()) out.addAll(splitRawRecipients(decodedPath).parts)
    if (queryRaw.isNotEmpty()) {
        for (pair in queryRaw.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            if (eq < 0) continue
            val key = safeDecodeRecipient(pair.substring(0, eq)).trim().lowercase()
            if (key != "to" && key != "cc" && key != "bcc") continue
            if (key != "to" && copies == null) continue
            val value = safeDecodeRecipient(pair.substring(eq + 1)).trim()
            if (value.isEmpty()) continue
            if (key == "to") {
                out.addAll(splitRawRecipients(value).parts)
            } else {
                val destination = if (key == "cc") copies!!.cc else copies!!.bcc
                destination.addAll(splitRawRecipients(value).parts.filter { !startsWithMailto(it) })
            }
        }
    }
    val result = ArrayList<String>()
    for (item in out) {
        if (startsWithMailto(item) && item != trimmed) {
            if (depth < MAX_MAILTO_DEPTH) result.addAll(expandMailtoUri(item, depth + 1, copies))
        } else result.add(item)
    }
    return result
}

internal fun parseRecipientList(text: String?): RecipientList {
    if (text.isNullOrEmpty()) return RecipientList()
    val copies = CopyBucket()
    val trimmed = text.trim()
    if (startsWithMailto(trimmed) && '\r' !in trimmed && '\n' !in trimmed &&
        !hasSecondMailtoAfterComma(trimmed.substring("mailto:".length)) &&
        !recipientAfterMailto(trimmed)
    ) {
        return RecipientList(expandMailtoUri(trimmed, 0, copies), false, true, copies.cc, copies.bcc)
    }
    val (rawParts, open) = splitRawRecipients(text)
    val parts = ArrayList<String>()
    var strippedMailto = false
    for (part in rawParts) {
        if (startsWithMailto(part)) {
            strippedMailto = true
            parts.addAll(expandMailtoUri(part, 0, copies))
            continue
        }
        val angle = ANGLE_MAILTO.matchEntire(part)
        if (angle != null) {
            strippedMailto = true
            parts.addAll(expandMailtoUri(angle.groupValues[1], 0, copies))
            continue
        }
        val named = matchNamedMailto(part)
        if (named != null) {
            strippedMailto = true
            val expanded = expandMailtoUri(named.uri, 0, copies)
            if (expanded.size == 1 && '<' !in expanded[0] && '>' !in expanded[0]) {
                parts.add("${named.name} <${expanded[0]}>")
            } else parts.addAll(expanded)
            continue
        }
        parts.add(part)
    }
    return RecipientList(parts, open, strippedMailto, copies.cc, copies.bcc)
}

internal fun isUnfinishedMailto(text: String?): Boolean {
    if (text.isNullOrEmpty()) return false
    val trimmed = text.trim()
    if (!startsWithMailto(trimmed)) return false
    val parsed = parseRecipientList(trimmed)
    return parsed.parts.isEmpty() && parsed.cc.isEmpty() && parsed.bcc.isEmpty()
}

private fun isUnfinishedMailtoPart(part: String): Boolean {
    val trimmed = part.trim()
    if (startsWithMailto(trimmed)) {
        val parsed = parseRecipientList(trimmed)
        return parsed.parts.isEmpty() && parsed.cc.isEmpty() && parsed.bcc.isEmpty()
    }
    val angle = ANGLE_MAILTO.matchEntire(trimmed)
    val named = matchNamedMailto(trimmed)
    val uri = when {
        angle != null -> angle.groupValues[1]
        named != null -> named.uri
        else -> return false
    }
    val parsed = parseRecipientList(uri)
    return parsed.parts.isEmpty() && parsed.cc.isEmpty() && parsed.bcc.isEmpty()
}

// A field can hold a finished list plus an unfinished `mailto:` token. Returning that token lets
// send/save reject it instead of silently dropping it.
internal fun unfinishedMailtoToken(text: String?): String? {
    if (text.isNullOrBlank()) return null
    if (isUnfinishedMailto(text)) return text.trim()
    for (part in splitRawRecipients(text).parts) {
        if (isUnfinishedMailtoPart(part)) return part
    }
    return null
}

internal fun readPastedRecipientText(plain: String?, uriList: String?): String {
    if (!plain.isNullOrEmpty()) return plain
    if (uriList.isNullOrEmpty()) return ""
    return uriList.split(Regex("\\r?\\n"))
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .joinToString(", ")
}

internal fun applyRecipientPaste(
    value: String = "",
    selectionStart: Int? = null,
    selectionEnd: Int? = null,
    pastedText: String?
): RecipientPasteResult? {
    if (pastedText.isNullOrEmpty()) return null
    val start = (selectionStart ?: value.length).coerceIn(0, value.length)
    val end = (selectionEnd ?: value.length).coerceIn(start, value.length)
    val pasted = parseRecipientList(pastedText)
    val inserted = if (pasted.strippedMailto) pasted.parts.joinToString(", ") else pastedText
    val combined = value.substring(0, start) + inserted + value.substring(end)
    val parsed = parseRecipientList(combined)
    val copies = if (pasted.strippedMailto) pasted else parsed
    if (parsed.parts.size >= 2) {
        return RecipientPasteResult.Chips(parsed.parts, copies.cc, copies.bcc)
    }
    if (parsed.strippedMailto) {
        val next = parsed.parts.firstOrNull().orEmpty()
        return RecipientPasteResult.Value(next, next.length, copies.cc, copies.bcc)
    }
    if (pasted.strippedMailto) {
        return RecipientPasteResult.Value(combined, start + inserted.length, copies.cc, copies.bcc)
    }
    return null
}

internal fun chipAddressKey(chip: String): String {
    val text = chip.trim()
    val open = text.lastIndexOf('<')
    val close = text.lastIndexOf('>')
    return (if (open >= 0 && close > open) text.substring(open + 1, close) else text).trim().lowercase()
}

internal fun withNewChips(chips: List<String>, extra: List<String>): List<String> {
    if (extra.isEmpty()) return chips
    val have = HashSet<String>()
    for (chip in chips) have.add(chipAddressKey(chip))
    val added = ArrayList<String>()
    for (chip in extra) {
        val key = chipAddressKey(chip)
        if (key.isEmpty() || !have.add(key)) continue
        added.add(chip)
    }
    return if (added.isEmpty()) chips else chips + added
}

internal fun pendingCopies(vararg inputs: String?): RecipientCopies {
    val cc = ArrayList<String>()
    val bcc = ArrayList<String>()
    for (text in inputs) {
        val parsed = parseRecipientList(text)
        cc.addAll(parsed.cc)
        bcc.addAll(parsed.bcc)
    }
    return RecipientCopies(cc, bcc)
}

// Appends only new addresses to a raw form field, keeping existing chips and any unfinished or
// invalid text exactly as typed so validation can still see it.
internal fun appendNewChips(raw: String, extra: List<String>): String {
    if (extra.isEmpty()) return raw
    val existing = parseRecipientList(raw).parts
    val merged = withNewChips(existing, extra)
    if (merged.size == existing.size) return raw
    val added = merged.drop(existing.size)
    val base = raw.trimEnd().trimEnd(',')
    return if (base.isBlank()) added.joinToString(", ") else base + ", " + added.joinToString(", ")
}

// Android also accepts semicolon-separated addresses in already-clean lists (existing behavior),
// applied only after mailto parsing so a query delimiter cannot leak across fields.
private fun expandDelimiters(tokens: List<String>): List<String> =
    tokens.flatMap { token ->
        if (';' in token) recipientParts(token).map { it.trim() }.filter { it.isNotEmpty() } else listOf(token)
    }

internal fun finalRecipients(to: String, cc: String, bcc: String): FinalRecipients {
    val toParsed = parseRecipientList(to)
    val ccParsed = parseRecipientList(cc)
    val bccParsed = parseRecipientList(bcc)
    val copies = pendingCopies(to, cc, bcc)
    return FinalRecipients(
        to = expandDelimiters(toParsed.parts),
        cc = withNewChips(expandDelimiters(ccParsed.parts), expandDelimiters(copies.cc)),
        bcc = withNewChips(expandDelimiters(bccParsed.parts), expandDelimiters(copies.bcc))
    )
}

// Cleans finished mailto: links out of form state for the UI/preflight while preserving
// unfinished mailto: tokens and invalid addresses for validation. Copies go to their own fields.
internal fun normalizedRecipientField(raw: String): String {
    if (raw.isBlank() || unfinishedMailtoToken(raw) != null) return raw
    val parsed = parseRecipientList(raw)
    if (parsed.parts.isEmpty() && (parsed.cc.isNotEmpty() || parsed.bcc.isNotEmpty())) return ""
    if (!parsed.strippedMailto) return raw
    return parsed.parts.joinToString(", ")
}

internal fun routeRecipientValues(to: String, cc: String, bcc: String): Triple<String, String, String> {
    val copies = pendingCopies(to, cc, bcc)
    val nextTo = normalizedRecipientField(to)
    var nextCc = normalizedRecipientField(cc)
    var nextBcc = normalizedRecipientField(bcc)
    if (copies.cc.isNotEmpty()) nextCc = appendNewChips(nextCc, copies.cc)
    if (copies.bcc.isNotEmpty()) nextBcc = appendNewChips(nextBcc, copies.bcc)
    return Triple(nextTo, nextCc, nextBcc)
}
