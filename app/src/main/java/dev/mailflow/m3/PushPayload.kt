package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

internal sealed interface PushPayload {
    data class NewMail(
        val ids: List<String>,
        val rows: List<IncomingMail>,
        val unreadCount: Int?,
        val incomplete: Boolean,
        val legacyFolders: Map<String, String>? = null
    ) : PushPayload

    data class Read(val ids: List<String>) : PushPayload
    data class Scheduled(val id: String) : PushPayload
    data class Test(val nonce: String) : PushPayload
}

private const val MAX_PUSH_BYTES = 4096
private const val MAX_PUSH_IDS = 50
private const val MAX_PUSH_FOLDER_CHARS = 1000
private const val MAX_JSON_DEPTH = 32

internal fun parsePushPayload(content: ByteArray, decrypted: Boolean): PushPayload? {
    if (!decrypted || content.isEmpty() || content.size > MAX_PUSH_BYTES) return null
    val text = decodeUtf8(content) ?: return null
    if (!StrictJson(text).valid()) return null
    val json = parseObject(text) ?: return null
    return try {
        if (json.has("type")) {
            when (json.requiredString("type")) {
                "mailflow_android" -> parseAndroidMail(json)
                "mailflow_read" -> parseRead(json)
                "mailflow_scheduled" -> parseScheduled(json)
                "mailflow_test" -> parseTest(json)
                else -> null
            }
        } else {
            parseLegacy(json)
        }
    } catch (_: MalformedPush) {
        null
    }
}

internal fun pushDetailRows(ids: List<String>, response: JSONObject): List<IncomingMail>? {
    if (ids.size > MAX_PUSH_IDS) return null
    val canonical = ArrayList<String>(ids.size)
    val positions = HashMap<String, Int>(ids.size)
    for ((position, id) in ids.withIndex()) {
        if (!validNotificationId(id)) return null
        val key = id.lowercase()
        if (positions.put(key, position) != null) return null
        canonical.add(id)
    }
    return try {
        val messages = response.opt("messages") as? JSONArray ?: malformed()
        if (messages.length() > ids.size) malformed()
        val result = arrayOfNulls<IncomingMail>(ids.size)
        val seen = HashSet<String>()
        for (index in 0 until messages.length()) {
            val row = messages.opt(index) as? JSONObject ?: malformed()
            val id = row.requiredString("id")
            if (!validNotificationId(id)) malformed()
            val key = id.lowercase()
            val position = positions[key] ?: malformed()
            if (!seen.add(key)) malformed()
            val folder = row.requiredString("folder")
            if (folder.isEmpty() || folder.length > MAX_PUSH_FOLDER_CHARS) malformed()
            val fromName = row.nullableString("fromName").orEmpty()
            val fromEmail = row.nullableString("fromEmail").orEmpty()
            val subject = row.nullableString("subject").orEmpty()
            val category = row.nullableString("category")?.let { if (it.isBlank()) "primary" else it }
            result[position] = IncomingMail(
                id = canonical[position],
                folder = folder,
                sender = fromName.ifBlank { fromEmail }.take(160),
                subject = subject.take(320),
                category = category
            )
        }
        result.filterNotNull()
    } catch (_: MalformedPush) {
        null
    }
}

private class MalformedPush : Exception()

private fun malformed(): Nothing = throw MalformedPush()

private fun decodeUtf8(bytes: ByteArray): String? = try {
    Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString()
} catch (_: CharacterCodingException) {
    null
}

private fun parseObject(text: String): JSONObject? = try {
    val tokener = JSONTokener(text)
    val value = tokener.nextValue()
    if (value is JSONObject && tokener.nextClean() == '\u0000') value else null
} catch (_: Throwable) {
    null
}

private fun JSONObject.requiredString(key: String): String {
    if (!has(key) || isNull(key)) malformed()
    return opt(key) as? String ?: malformed()
}

private fun JSONObject.nullableString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return opt(key) as? String ?: malformed()
}

private fun JSONObject.optionalString(key: String): String? {
    if (!has(key)) return null
    if (isNull(key)) malformed()
    return opt(key) as? String ?: malformed()
}

private fun JSONObject.optionalBoolean(key: String): Boolean {
    if (!has(key)) return false
    if (isNull(key)) malformed()
    return opt(key) as? Boolean ?: malformed()
}

private fun JSONObject.unreadCount(): Int? {
    if (!has("unreadCount")) return null
    if (isNull("unreadCount")) malformed()
    val count = when (val value = opt("unreadCount")) {
        is Int -> value.toLong()
        is Long -> value
        else -> malformed()
    }
    if (count < 0 || count > Int.MAX_VALUE) malformed()
    return count.toInt()
}

private fun JSONObject.requiredArray(key: String): JSONArray {
    if (!has(key) || isNull(key)) malformed()
    return opt(key) as? JSONArray ?: malformed()
}

private fun JSONObject.optionalArray(key: String): JSONArray? {
    if (!has(key)) return null
    if (isNull(key)) malformed()
    return opt(key) as? JSONArray ?: malformed()
}

private fun uuidList(array: JSONArray): List<String> {
    if (array.length() == 0 || array.length() > MAX_PUSH_IDS) malformed()
    val result = ArrayList<String>(array.length())
    val seen = HashSet<String>()
    for (index in 0 until array.length()) {
        val id = array.opt(index) as? String ?: malformed()
        if (!validNotificationId(id) || !seen.add(id.lowercase())) malformed()
        result.add(id)
    }
    return result
}

private fun parseAndroidMail(json: JSONObject): PushPayload.NewMail =
    PushPayload.NewMail(
        ids = uuidList(json.requiredArray("ids")),
        rows = emptyList(),
        unreadCount = json.unreadCount(),
        incomplete = json.optionalBoolean("incomplete")
    )

private fun parseRead(json: JSONObject): PushPayload.Read =
    PushPayload.Read(uuidList(json.requiredArray("readMessageIds")))

private fun parseScheduled(json: JSONObject): PushPayload.Scheduled {
    val id = json.requiredString("scheduledId")
    if (!validNotificationId(id)) malformed()
    return PushPayload.Scheduled(id)
}

private fun parseTest(json: JSONObject): PushPayload.Test {
    val nonce = json.requiredString("nonce")
    if (!validNotificationId(nonce)) malformed()
    return PushPayload.Test(nonce)
}

private data class PendingMail(val id: String, val folder: String)

private fun parseLegacy(json: JSONObject): PushPayload? {
    val tag = if (json.has("tag")) json.requiredString("tag") else null
    if (tag != null && tag.startsWith("scheduled-")) return parseLegacyScheduled(json, tag)

    val title = json.optionalString("title")
    val body = json.optionalString("body")
    val unread = json.unreadCount()
    var incomplete = json.optionalBoolean("incomplete")
    val pending = json.optionalArray("messages")?.let(::legacyPending)
    val messageIds = json.optionalArray("messageIds")?.let(::uuidList)
    val singleId = if (json.has("messageId")) {
        json.requiredString("messageId").also { if (!validNotificationId(it)) malformed() }
    } else {
        null
    }

    if (singleId != null) {
        if (messageIds != null && (messageIds.size != 1 || messageIds[0] != singleId)) malformed()
        if (pending != null && (pending.size != 1 || pending[0].id != singleId)) malformed()
    }

    val ids: List<String> = when {
        messageIds != null -> {
            if (pending != null) {
                val allowed = messageIds.map { it.lowercase() }.toSet()
                if (pending.any { it.id.lowercase() !in allowed }) malformed()
                if (pending.size < messageIds.size) incomplete = true
            }
            messageIds
        }
        pending != null -> pending.map { it.id }
        singleId != null -> listOf(singleId)
        else -> malformed()
    }

    val rows = when {
        incomplete -> emptyList()
        ids.size == 1 -> listOf(
            IncomingMail(
                id = ids[0],
                folder = pending?.firstOrNull()?.folder ?: "INBOX",
                sender = title.orEmpty().take(160),
                subject = body.orEmpty().take(320),
                category = null
            )
        )
        else -> pending.orEmpty().map {
            IncomingMail(it.id, it.folder, "", "", null)
        }
    }
    val references = if (rows.isEmpty()) pending?.associate { it.id to it.folder }
        ?: ids.associateWith { "INBOX" } else null
    return PushPayload.NewMail(ids, rows, unread, incomplete, references)
}

private fun legacyPending(array: JSONArray): List<PendingMail> {
    if (array.length() == 0 || array.length() > MAX_PUSH_IDS) malformed()
    val result = ArrayList<PendingMail>(array.length())
    val seen = HashSet<String>()
    for (index in 0 until array.length()) {
        val row = array.opt(index) as? JSONObject ?: malformed()
        val id = row.requiredString("id")
        if (!validNotificationId(id) || !seen.add(id.lowercase())) malformed()
        val folder = row.requiredString("folder")
        if (folder.isEmpty() || folder.length > MAX_PUSH_FOLDER_CHARS) malformed()
        result.add(PendingMail(id, folder))
    }
    return result
}

private fun parseLegacyScheduled(json: JSONObject, tag: String): PushPayload.Scheduled {
    val id = tag.removePrefix("scheduled-")
    if (!validNotificationId(id)) malformed()
    if (json.requiredString("url") != "/?scheduled=$id") malformed()
    return PushPayload.Scheduled(id)
}

private class StrictJson(private val text: String) {
    private var index = 0

    fun valid(): Boolean {
        if (!value(0)) return false
        skipWhitespace()
        return index == text.length
    }

    private fun skipWhitespace() {
        while (index < text.length) {
            when (text[index]) {
                ' ', '\t', '\n', '\r' -> index++
                else -> return
            }
        }
    }

    private fun value(depth: Int): Boolean {
        if (depth > MAX_JSON_DEPTH) return false
        skipWhitespace()
        if (index >= text.length) return false
        return when (text[index]) {
            '{' -> objectValue(depth)
            '[' -> arrayValue(depth)
            '"' -> string()
            't' -> literal("true")
            'f' -> literal("false")
            'n' -> literal("null")
            '-', in '0'..'9' -> number()
            else -> false
        }
    }

    private fun objectValue(depth: Int): Boolean {
        index++
        skipWhitespace()
        if (index < text.length && text[index] == '}') {
            index++
            return true
        }
        while (true) {
            skipWhitespace()
            if (index >= text.length || text[index] != '"') return false
            if (!string()) return false
            skipWhitespace()
            if (index >= text.length || text[index] != ':') return false
            index++
            if (!value(depth + 1)) return false
            skipWhitespace()
            if (index >= text.length) return false
            when (text[index]) {
                ',' -> index++
                '}' -> {
                    index++
                    return true
                }
                else -> return false
            }
        }
    }

    private fun arrayValue(depth: Int): Boolean {
        index++
        skipWhitespace()
        if (index < text.length && text[index] == ']') {
            index++
            return true
        }
        while (true) {
            if (!value(depth + 1)) return false
            skipWhitespace()
            if (index >= text.length) return false
            when (text[index]) {
                ',' -> index++
                ']' -> {
                    index++
                    return true
                }
                else -> return false
            }
        }
    }

    private fun string(): Boolean {
        index++
        while (index < text.length) {
            val c = text[index++]
            when {
                c == '"' -> return true
                c == '\\' -> {
                    if (index >= text.length) return false
                    when (text[index++]) {
                        '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                        'u' -> {
                            if (index + 4 > text.length) return false
                            for (i in 0 until 4) {
                                val hex = text[index++]
                                if (hex !in '0'..'9' && hex !in 'a'..'f' && hex !in 'A'..'F') return false
                            }
                        }
                        else -> return false
                    }
                }
                c.code < 0x20 -> return false
            }
        }
        return false
    }

    private fun number(): Boolean {
        if (text[index] == '-') {
            index++
            if (index >= text.length) return false
        }
        if (text[index] == '0') {
            index++
        } else if (text[index] in '1'..'9') {
            index++
            while (index < text.length && text[index] in '0'..'9') index++
        } else {
            return false
        }
        if (index < text.length && text[index] == '.') {
            index++
            if (index >= text.length || text[index] !in '0'..'9') return false
            while (index < text.length && text[index] in '0'..'9') index++
        }
        if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
            index++
            if (index < text.length && (text[index] == '+' || text[index] == '-')) index++
            if (index >= text.length || text[index] !in '0'..'9') return false
            while (index < text.length && text[index] in '0'..'9') index++
        }
        return true
    }

    private fun literal(word: String): Boolean {
        if (!text.startsWith(word, index)) return false
        index += word.length
        return true
    }
}
