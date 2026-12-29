package dev.mailflow.m3

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

// CO-128: the composer kept across the PIN lock screen (server /auth/compose-stash contract).
// Only an opaque token is kept on disk; the draft snapshot lives encrypted on the server
// while locked and is read back once after an authenticated unlock.

internal const val LOCK_DRAFT_VERSION = 1
internal const val LOCK_DRAFT_MAX_ATTACHMENT_BYTES = 25 * 1024 * 1024
internal const val LOCK_DRAFT_MAX_REQUEST_BYTES = 34 * 1024 * 1024
internal val LOCK_DRAFT_MAX_BASE64_CHARS = ((LOCK_DRAFT_MAX_ATTACHMENT_BYTES + 2) / 3) * 4
internal val LOCK_DRAFT_TOKEN_RE = Regex("^[A-Za-z0-9_-]{16,64}$")
internal val LOCK_DRAFT_MODES = setOf("new", "reply", "replyAll", "forward", "draft")
private val LOCK_DRAFT_LOGICAL_MODES = setOf("new", "reply", "replyAll", "forward")
private val LOCK_DRAFT_PRIORITIES = setOf("normal", "high", "low")
internal val LOCK_DRAFT_RETRY_MS = longArrayOf(2000, 5000, 15000, 30000, 60000)

internal class LockDraftRefused(message: String) : Exception(message)

internal sealed class LockDraftUploadResult {
    object Stored : LockDraftUploadResult()
    object Refused : LockDraftUploadResult()
    object Retry : LockDraftUploadResult()
}

internal sealed class LockDraftFetchResult {
    data class Found(val data: JSONObject) : LockDraftFetchResult()
    object NotFound : LockDraftFetchResult()
    object Locked : LockDraftFetchResult()
    object Retry : LockDraftFetchResult()
    object Invalid : LockDraftFetchResult()
}

internal sealed class LockDraftRestoreResult {
    data class Restored(val seed: ComposeSeed) : LockDraftRestoreResult()
    object None : LockDraftRestoreResult()
    object Lost : LockDraftRestoreResult()
    object StillLocked : LockDraftRestoreResult()
    object Retry : LockDraftRestoreResult()
}

private fun sha256Hex(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}

internal fun lockDraftOwner(origin: String, userId: String, sessionCookie: String?): String? {
    val cleanOrigin = origin.trim()
    val cleanUser = userId.trim()
    val cookie = sessionCookie?.trim().orEmpty()
    if (cleanOrigin.isEmpty() || cleanUser.isEmpty() || cookie.isEmpty()) return null
    return "$cleanOrigin\n$cleanUser\n${sha256Hex(cookie)}"
}

internal fun newLockDraftToken(random: SecureRandom = SecureRandom()): String {
    val bytes = ByteArray(24).also { random.nextBytes(it) }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

internal fun lockDraftEligible(seed: ComposeSeed?, session: ComposerSession?): Boolean {
    if (seed == null || session == null) return false
    if (seed.mode !in LOCK_DRAFT_MODES || seed.mode == "scheduled") return false
    if (session.busy || session.autosaving || session.completed.isNotEmpty() ||
        session.deliveryWarning.isNotBlank() || session.sendAt != null || session.undoRemaining > 0 ||
        session.isDeliveryPending || session.sendPhase != SendPhase.IDLE ||
        session.pendingSubmit != null || session.pendingDeliveryId.isNotBlank()
    ) return false
    return true
}

internal fun lockDraftRequestSize(token: String, data: JSONObject): Int =
    json("token" to token, "data" to data).toString().toByteArray(Charsets.UTF_8).size

internal fun base64DecodedSize(value: String): Long? {
    if (value.isEmpty()) return null
    return runCatching { Base64.getDecoder().decode(value).size.toLong() }.getOrNull()
}

// Held in memory only while the stash is being prepared/uploaded or after a refusal, so the
// composer can still come back locally if the server never took it. Cleared when stored.
internal class LockDraftPending(
    val token: String,
    val owner: String,
    val origin: String,
    val userId: String,
    seed: ComposeSeed,
    form: MailForm,
    savedCopy: JSONObject?,
    val dirty: Boolean,
    val uncertainSave: Boolean,
    val deferredNames: Boolean,
    draftParts: Map<String, String>
) {
    var seed: ComposeSeed? = seed
    var form: MailForm? = form
    var savedCopy: JSONObject? = savedCopy
    var draftParts: Map<String, String> = draftParts
    var data: JSONObject? = null
    var refused: Boolean = false

    fun markStored() {
        refused = false
        clear()
    }

    // A refused upload keeps the original seed as the in-memory fallback, but the serialized
    // payload and copied form parts are no longer needed.
    fun markRefused() {
        refused = true
        form = null
        savedCopy = null
        draftParts = emptyMap()
        data = null
    }

    fun clear() {
        seed = null
        form = null
        savedCopy = null
        draftParts = emptyMap()
        data = null
    }

    fun takeMemorySeed(): ComposeSeed? {
        val kept = seed
        clear()
        return kept
    }
}

internal suspend fun uploadLockDraftStash(
    api: MailApi, token: String, data: JSONObject
): LockDraftUploadResult {
    if (!LOCK_DRAFT_TOKEN_RE.matches(token)) return LockDraftUploadResult.Refused
    return try {
        val response = api.request("PUT", "/auth/compose-stash", json("token" to token, "data" to data))
        if (response is JSONObject && response.optBoolean("ok") == true) LockDraftUploadResult.Stored
        else LockDraftUploadResult.Refused
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiError) {
        if (e.status == 408 || e.status == 429 || e.status >= 500) LockDraftUploadResult.Retry
        else LockDraftUploadResult.Refused
    } catch (e: IOException) {
        LockDraftUploadResult.Retry
    } catch (e: JSONException) {
        LockDraftUploadResult.Refused
    } catch (e: Exception) {
        LockDraftUploadResult.Refused
    }
}

internal suspend fun fetchLockDraftStash(api: MailApi, token: String): LockDraftFetchResult {
    if (!LOCK_DRAFT_TOKEN_RE.matches(token)) return LockDraftFetchResult.Invalid
    return try {
        val response = api.request("GET", "/auth/compose-stash/$token")
        if (response !is JSONObject) return LockDraftFetchResult.Invalid
        val data = response.opt("data")
        if (data is JSONObject) LockDraftFetchResult.Found(data) else LockDraftFetchResult.Invalid
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiError) {
        when {
            e.status == 423 -> LockDraftFetchResult.Locked
            e.status == 404 -> LockDraftFetchResult.NotFound
            e.status == 408 || e.status == 429 || e.status >= 500 -> LockDraftFetchResult.Retry
            else -> LockDraftFetchResult.Invalid
        }
    } catch (e: IOException) {
        LockDraftFetchResult.Retry
    } catch (e: JSONException) {
        LockDraftFetchResult.Invalid
    } catch (e: Exception) {
        LockDraftFetchResult.Invalid
    }
}

// ── Snapshot serialization ─────────────────────────────────────────────────

private val seedMessageKeys = listOf(
    "id", "uid", "folder", "account_id", "message_id", "thread_id", "in_reply_to",
    "thread_references", "subject", "from_name", "from_email", "date",
    "reply_from_name", "reply_from_email", "reply_subject", "has_attachments",
    "is_draft", "folder_role", "folder_special_use"
)
private val seedBodyKeys = listOf("text", "html")
private const val LOCK_DRAFT_MAX_STRING_CHARS = LOCK_DRAFT_MAX_REQUEST_BYTES

private fun trimSeedMessage(row: JSONObject?): JSONObject? {
    if (row == null) return null
    val out = JSONObject()
    for (key in seedMessageKeys) {
        if (!row.has(key) || row.isNull(key)) continue
        when (val value = row.opt(key)) {
            is String -> out.put(key, value)
            is Number, is Boolean -> out.put(key, value)
        }
    }
    return out.takeIf { it.length() > 0 }
}

private fun trimSeedBody(body: JSONObject?): JSONObject? {
    if (body == null) return null
    val out = JSONObject()
    for (key in seedBodyKeys) {
        if (!body.has(key) || body.isNull(key)) continue
        val value = body.opt(key) as? String ?: continue
        out.put(key, value)
    }
    return out.takeIf { it.length() > 0 }
}

private fun safeAccount(account: JSONObject, aliasId: String): JSONObject {
    val out = JSONObject()
    for (key in listOf("id", "email_address", "sender_name", "name", "signature")) {
        if (!account.has(key)) continue
        when (val value = account.opt(key)) {
            is String -> out.put(key, value)
            JSONObject.NULL -> if (key == "signature") out.put(key, JSONObject.NULL)
        }
    }
    if (account.has("signature_enabled")) out.put("signature_enabled", account.optBoolean("signature_enabled", true))
    if (aliasId.isNotBlank()) {
        val alias = account.optJSONArray("aliases")?.objects()?.firstOrNull { it.str("id") == aliasId }
        if (alias != null) {
            val safeAlias = JSONObject()
            for (key in listOf("id", "name", "email")) {
                if (!alias.has(key)) continue
                when (val value = alias.opt(key)) {
                    is String -> safeAlias.put(key, value)
                    JSONObject.NULL -> safeAlias.put(key, JSONObject.NULL)
                }
            }
            if (alias.has("signature")) {
                val signature = alias.opt("signature")
                if (signature is String) safeAlias.put("signature", signature)
                else if (signature == JSONObject.NULL) safeAlias.put("signature", JSONObject.NULL)
            }
            out.put("aliases", JSONArray().put(safeAlias))
        }
    }
    return out
}

private fun encodeDocument(doc: MailDocument): JSONObject {
    val out = JSONObject()
    out.put("text", doc.text)
    val marks = JSONArray()
    for (mark in doc.marks) {
        if (mark.start < 0 || mark.end < mark.start || mark.end > doc.text.length) throw LockDraftRefused("mark")
        if (mark.imageWidth != null && mark.imageWidth <= 0) throw LockDraftRefused("imageWidth")
        if (mark.kind == Format.DIRECTION && normalizeDirection(mark.value) != mark.value) throw LockDraftRefused("direction")
        val item = JSONObject()
        item.put("start", mark.start)
        item.put("end", mark.end)
        item.put("kind", mark.kind.name)
        item.put("value", mark.value)
        mark.imageWidth?.let { item.put("imageWidth", it) }
        item.put("imageAlt", mark.imageAlt)
        marks.put(item)
    }
    out.put("marks", marks)
    doc.source?.let { out.put("source", it) }
    out.put("simplified", doc.simplified)
    out.put("removedContent", doc.removedContent)
    return out
}

private fun encodeAuto(auto: AutoRecipientState): JSONObject = JSONObject().apply {
    put("enabled", auto.enabled)
    put("accountId", auto.accountId)
    put("cc", JSONArray(auto.lists.cc))
    put("bcc", JSONArray(auto.lists.bcc))
    put("placedCc", JSONArray(auto.placedCc))
    put("placedBcc", JSONArray(auto.placedBcc))
    put("present", JSONArray(auto.present))
    put("suppressed", JSONArray(auto.suppressed))
}

private fun trimPointer(pointer: JSONObject): JSONObject {
    val uid = pointer.optLong("uid")
    val folder = pointer.str("folder")
    val account = pointer.str("account_id")
    if (uid <= 0 || folder.isBlank() || account.isBlank()) throw LockDraftRefused("draft pointer")
    return json("uid" to uid, "folder" to folder, "account_id" to account)
}

private fun encodeForm(form: MailForm, files: JSONArray): JSONObject {
    val out = JSONObject()
    form.sender?.let { sender ->
        out.put("sender", JSONObject().apply {
            put("account", safeAccount(sender.account, sender.aliasId))
            put("address", sender.address)
            put("aliasId", sender.aliasId)
        })
    }
    out.put("to", form.to)
    out.put("cc", form.cc)
    out.put("bcc", form.bcc)
    out.put("subject", form.subject)
    out.put("document", encodeDocument(form.document))
    out.put("files", files)
    out.put("signature", form.signature)
    out.put("autoCc", JSONArray(form.autoCc))
    out.put("autoBcc", JSONArray(form.autoBcc))
    out.put("priority", form.priority)
    form.quote?.let { out.put("quote", json("text" to it.text, "html" to it.html)) }
    form.editedSignature?.let { out.put("editedSignature", it) }
    out.put("auto", encodeAuto(form.auto))
    form.reply?.let { out.put("reply", json("originalTo" to it.originalTo, "allRecipients" to it.allRecipients, "all" to it.all)) }
    return out
}

internal fun encodeLockDraft(
    source: ComposeSeed,
    form: MailForm,
    savedCopy: JSONObject?,
    dirty: Boolean,
    uncertainSave: Boolean,
    deferredNames: Boolean,
    draftParts: Map<String, String>
): JSONObject {
    if (source.mode !in LOCK_DRAFT_MODES || source.mode == "scheduled") throw LockDraftRefused("mode")
    val restore = captureComposeRestore(source, form)
    var attachmentBytes = 0L
    val files = JSONArray()
    for (file in form.files) {
        if (file.data == null && file.uri != null) throw LockDraftRefused("attachment not captured")
        if (file.data == null && file.part.isBlank() && file.originalId.isBlank() && file.scheduledIndex == null) {
            throw LockDraftRefused("attachment source missing")
        }
        file.data?.let { encoded ->
            val size = base64DecodedSize(encoded) ?: throw LockDraftRefused("attachment encoding")
            if (size <= 0) throw LockDraftRefused("attachment size")
            attachmentBytes += size
            if (attachmentBytes > LOCK_DRAFT_MAX_ATTACHMENT_BYTES) throw LockDraftRefused("attachments too large")
        }
        val item = JSONObject()
        item.put("name", file.name)
        item.put("mime", file.mime)
        item.put("part", file.part)
        item.put("originalId", file.originalId)
        file.scheduledIndex?.let { item.put("scheduledIndex", it) }
        file.size?.let { item.put("size", it) }
        file.data?.let { item.put("data", it) }
        files.put(item)
    }
    val parts = JSONObject()
    for ((key, value) in draftParts) {
        val size = base64DecodedSize(value) ?: throw LockDraftRefused("draft attachment encoding")
        if (size <= 0) throw LockDraftRefused("draft attachment size")
        attachmentBytes += size
        if (attachmentBytes > LOCK_DRAFT_MAX_ATTACHMENT_BYTES) throw LockDraftRefused("attachments too large")
        parts.put(key, value)
    }
    val out = JSONObject()
    out.put("version", LOCK_DRAFT_VERSION)
    out.put("mode", source.mode)
    trimSeedMessage(source.message)?.let { out.put("message", it) }
    trimSeedBody(source.body)?.let { out.put("body", it) }
    out.put("restore", JSONObject().apply {
        put("inReplyTo", restore.inReplyTo)
        put("references", restore.references)
        put("logicalMode", restore.logicalMode.takeIf { it in LOCK_DRAFT_LOGICAL_MODES } ?: "new")
        put("externallyShared", source.externallyShared)
        put("mailtoLink", restore.mailtoLink)
        put("lastUsedAccountId", source.lastUsedAccountId)
    })
    out.put("form", encodeForm(form, files))
    savedCopy?.let { out.put("savedCopy", trimPointer(it)) }
    out.put("dirty", dirty)
    out.put("uncertainSave", uncertainSave)
    out.put("deferredNames", deferredNames)
    out.put("draftParts", parts)
    return out
}

internal suspend fun captureLockDraftPayload(
    token: String,
    source: ComposeSeed,
    form: MailForm,
    savedCopy: JSONObject?,
    dirty: Boolean,
    uncertainSave: Boolean,
    deferredNames: Boolean,
    draftParts: Map<String, String>,
    readFile: suspend (MailFile, Int) -> String?
): JSONObject? {
    if (!LOCK_DRAFT_TOKEN_RE.matches(token) || source.mode !in LOCK_DRAFT_MODES || source.mode == "scheduled") return null
    var remaining = LOCK_DRAFT_MAX_ATTACHMENT_BYTES
    val prepared = ArrayList<MailFile>(form.files.size)
    for (file in form.files) {
        val item = when {
            file.data != null -> {
                val decoded = base64DecodedSize(file.data) ?: return null
                if (decoded <= 0 || decoded > remaining) return null
                remaining -= decoded.toInt()
                file.copy(uri = null)
            }
            file.uri != null -> {
                val knownSize = file.size
                if (knownSize != null && knownSize > remaining) return null
                val encoded = try {
                    readFile(file, remaining)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: return null
                val decoded = base64DecodedSize(encoded) ?: return null
                if (decoded <= 0 || decoded > remaining) return null
                remaining -= decoded.toInt()
                file.copy(uri = null, data = encoded, size = decoded)
            }
            file.part.isNotBlank() || file.originalId.isNotBlank() || file.scheduledIndex != null -> file
            else -> return null
        }
        prepared += item
    }
    for (value in draftParts.values) {
        val decoded = base64DecodedSize(value) ?: return null
        if (decoded <= 0 || decoded > remaining) return null
        remaining -= decoded.toInt()
    }
    return try {
        val data = encodeLockDraft(
            source, form.copy(files = prepared), savedCopy, dirty, uncertainSave, deferredNames, draftParts
        )
        if (lockDraftRequestSize(token, data) > LOCK_DRAFT_MAX_REQUEST_BYTES) null else data
    } catch (_: LockDraftRefused) {
        null
    }
}

// ── Snapshot decoding / validation ─────────────────────────────────────────

private class LockDraftInvalid : Exception()

private fun JSONObject.hasValue(key: String) = has(key) && !isNull(key)

private fun JSONObject.reqStr(key: String, max: Int = LOCK_DRAFT_MAX_STRING_CHARS): String {
    if (!hasValue(key)) throw LockDraftInvalid()
    val value = opt(key) as? String ?: throw LockDraftInvalid()
    if (value.length > max) throw LockDraftInvalid()
    return value
}

private fun JSONObject.optStr(key: String, max: Int = LOCK_DRAFT_MAX_STRING_CHARS): String? =
    if (hasValue(key)) reqStr(key, max) else null

private fun JSONObject.reqBool(key: String): Boolean {
    if (!hasValue(key)) throw LockDraftInvalid()
    return opt(key) as? Boolean ?: throw LockDraftInvalid()
}

private fun JSONObject.optBool(key: String, default: Boolean = false): Boolean =
    if (hasValue(key)) reqBool(key) else default

private fun JSONObject.reqInt(key: String): Int {
    if (!hasValue(key)) throw LockDraftInvalid()
    val number = opt(key) as? Number ?: throw LockDraftInvalid()
    val double = number.toDouble()
    if (double != kotlin.math.floor(double) || double < Int.MIN_VALUE || double > Int.MAX_VALUE) throw LockDraftInvalid()
    return number.toInt()
}

private fun JSONObject.optIntValue(key: String): Int? = if (hasValue(key)) reqInt(key) else null

private fun JSONObject.reqLong(key: String): Long {
    if (!hasValue(key)) throw LockDraftInvalid()
    val number = opt(key) as? Number ?: throw LockDraftInvalid()
    return number.toLong()
}

private fun JSONObject.optLongValue(key: String): Long? = if (hasValue(key)) reqLong(key) else null

private fun JSONObject.reqObj(key: String): JSONObject {
    if (!hasValue(key)) throw LockDraftInvalid()
    return opt(key) as? JSONObject ?: throw LockDraftInvalid()
}

private fun JSONObject.optObj(key: String): JSONObject? = if (hasValue(key)) reqObj(key) else null

private fun JSONObject.reqArr(key: String): JSONArray {
    if (!hasValue(key)) throw LockDraftInvalid()
    return opt(key) as? JSONArray ?: throw LockDraftInvalid()
}

private fun JSONArray.strings(maxCount: Int, maxLength: Int = LOCK_DRAFT_MAX_STRING_CHARS): List<String> {
    if (length() > maxCount) throw LockDraftInvalid()
    return (0 until length()).map { index ->
        val value = opt(index) as? String ?: throw LockDraftInvalid()
        if (value.length > maxLength) throw LockDraftInvalid()
        value
    }
}

private fun decodeSeedObject(obj: JSONObject, keys: List<String>): JSONObject {
    val out = JSONObject()
    for (key in keys) {
        if (!obj.hasValue(key)) continue
        when (val value = obj.opt(key)) {
            is String -> {
                if (value.length > LOCK_DRAFT_MAX_STRING_CHARS) throw LockDraftInvalid()
                out.put(key, value)
            }
            is Number, is Boolean -> out.put(key, value)
            else -> throw LockDraftInvalid()
        }
    }
    return out
}

private fun decodeAccount(obj: JSONObject): JSONObject {
    val out = JSONObject()
    for (key in listOf("id", "email_address", "sender_name", "name", "signature")) {
        if (!obj.hasValue(key)) continue
        val value = obj.opt(key)
        if (key == "signature" && value == JSONObject.NULL) {
            out.put(key, JSONObject.NULL)
            continue
        }
        out.put(key, obj.reqStr(key))
    }
    val id = out.opt("id") as? String
    if (id.isNullOrBlank()) throw LockDraftInvalid()
    if (obj.hasValue("signature_enabled")) out.put("signature_enabled", obj.reqBool("signature_enabled"))
    if (obj.hasValue("aliases")) {
        val aliases = obj.reqArr("aliases")
        if (aliases.length() > 1000) throw LockDraftInvalid()
        val copy = JSONArray()
        for (index in 0 until aliases.length()) {
            val alias = aliases.opt(index) as? JSONObject ?: throw LockDraftInvalid()
            val safe = JSONObject()
            for (key in listOf("id", "name", "email")) {
                if (alias.hasValue(key)) safe.put(key, alias.reqStr(key))
            }
            if (alias.has("signature")) {
                if (alias.isNull("signature")) safe.put("signature", JSONObject.NULL)
                else safe.put("signature", alias.reqStr("signature"))
            }
            copy.put(safe)
        }
        out.put("aliases", copy)
    }
    return out
}

private fun decodeDocument(obj: JSONObject): MailDocument {
    val text = obj.reqStr("text")
    val marksArray = obj.reqArr("marks")
    if (marksArray.length() > 500_000) throw LockDraftInvalid()
    val marks = ArrayList<Mark>(marksArray.length())
    for (index in 0 until marksArray.length()) {
        val item = marksArray.opt(index) as? JSONObject ?: throw LockDraftInvalid()
        val start = item.reqInt("start")
        val end = item.reqInt("end")
        if (start < 0 || end < start || end > text.length) throw LockDraftInvalid()
        val kindName = item.reqStr("kind", 64)
        val kind = runCatching { Format.valueOf(kindName) }.getOrNull() ?: throw LockDraftInvalid()
        val value = item.reqStr("value")
        if (kind == Format.DIRECTION && normalizeDirection(value) != value) throw LockDraftInvalid()
        val imageWidth = item.optIntValue("imageWidth")
        if (imageWidth != null && imageWidth <= 0) throw LockDraftInvalid()
        val imageAlt = item.optStr("imageAlt") ?: tr("이미지")
        marks += Mark(start, end, kind, value, imageWidth, imageAlt)
    }
    val source = obj.optStr("source")
    return MailDocument(
        text = text,
        marks = marks,
        source = source,
        simplified = obj.optBool("simplified"),
        removedContent = obj.optBool("removedContent")
    )
}

private fun decodeAuto(obj: JSONObject?): AutoRecipientState {
    if (obj == null) return AutoRecipientState()
    fun set(key: String): Set<String> {
        if (!obj.hasValue(key)) return emptySet()
        return obj.reqArr(key).strings(1000).toSet()
    }
    return AutoRecipientState(
        enabled = obj.optBool("enabled"),
        accountId = obj.optStr("accountId", 1000).orEmpty(),
        lists = AutoLists(
            cc = if (obj.hasValue("cc")) obj.reqArr("cc").strings(1000) else emptyList(),
            bcc = if (obj.hasValue("bcc")) obj.reqArr("bcc").strings(1000) else emptyList()
        ),
        placedCc = set("placedCc"),
        placedBcc = set("placedBcc"),
        present = set("present"),
        suppressed = set("suppressed")
    )
}

private fun decodeFiles(obj: JSONObject): Pair<List<MailFile>, Long> {
    val array = obj.reqArr("files")
    if (array.length() > 5000) throw LockDraftInvalid()
    var total = 0L
    val files = ArrayList<MailFile>(array.length())
    for (index in 0 until array.length()) {
        val item = array.opt(index) as? JSONObject ?: throw LockDraftInvalid()
        val name = item.reqStr("name", 1000)
        if (name.isBlank() || name.any { it < ' ' || it == '\u007f' }) throw LockDraftInvalid()
        val mime = item.optStr("mime", 1000).orEmpty()
        val part = item.optStr("part", 100_000).orEmpty()
        val originalId = item.optStr("originalId", 100_000).orEmpty()
        val scheduledIndex = item.optIntValue("scheduledIndex")
        val size = item.optLongValue("size")?.also { if (it < 0) throw LockDraftInvalid() }
        val data = item.optStr("data", LOCK_DRAFT_MAX_BASE64_CHARS)
        if (data != null) {
            val decoded = base64DecodedSize(data) ?: throw LockDraftInvalid()
            if (decoded <= 0) throw LockDraftInvalid()
            total += decoded
            if (total > LOCK_DRAFT_MAX_ATTACHMENT_BYTES) throw LockDraftInvalid()
        } else if (part.isBlank() && originalId.isBlank() && scheduledIndex == null) {
            throw LockDraftInvalid()
        }
        files += MailFile(
            name = name, mime = mime, uri = null, part = part, originalId = originalId,
            scheduledIndex = scheduledIndex, size = size, data = data
        )
    }
    return files to total
}

private fun decodePointer(obj: JSONObject): JSONObject {
    val uid = obj.optLongValue("uid") ?: throw LockDraftInvalid()
    if (uid <= 0) throw LockDraftInvalid()
    val folder = obj.reqStr("folder", 100_000)
    val account = obj.reqStr("account_id", 1000)
    if (folder.isBlank() || account.isBlank()) throw LockDraftInvalid()
    return json("uid" to uid, "folder" to folder, "account_id" to account)
}

private data class DecodedForm(val form: MailForm, val attachmentBytes: Long)

private fun decodeForm(obj: JSONObject): DecodedForm {
    val sender = obj.optObj("sender")?.let { item ->
        val account = decodeAccount(item.reqObj("account"))
        val address = item.reqStr("address")
        val aliasId = item.optStr("aliasId", 1000).orEmpty()
        Sender(account, address, aliasId)
    }
    val to = obj.reqStr("to")
    val cc = obj.optStr("cc").orEmpty()
    val bcc = obj.optStr("bcc").orEmpty()
    val subject = obj.reqStr("subject")
    val document = decodeDocument(obj.reqObj("document"))
    val (files, fileBytes) = decodeFiles(obj)
    val signature = obj.reqBool("signature")
    val autoCc = if (obj.hasValue("autoCc")) obj.reqArr("autoCc").strings(1000) else emptyList()
    val autoBcc = if (obj.hasValue("autoBcc")) obj.reqArr("autoBcc").strings(1000) else emptyList()
    val priority = obj.optStr("priority", 32).orEmpty().ifEmpty { "normal" }
    if (priority !in LOCK_DRAFT_PRIORITIES) throw LockDraftInvalid()
    val quote = obj.optObj("quote")?.let { q ->
        MailQuote(q.reqStr("text"), q.reqStr("html"))
    }
    val editedSignature = obj.optStr("editedSignature")
    val auto = decodeAuto(obj.optObj("auto"))
    val reply = obj.optObj("reply")?.let { r ->
        ReplyContext(r.reqStr("originalTo"), r.reqStr("allRecipients"), r.reqBool("all"))
    }
    return DecodedForm(
        MailForm(
            sender = sender, to = to, cc = cc, bcc = bcc, subject = subject,
            document = document, files = files, signature = signature,
            autoCc = autoCc, autoBcc = autoBcc, priority = priority,
            quote = quote, editedSignature = editedSignature, auto = auto, reply = reply
        ),
        fileBytes
    )
}

internal fun decodeLockDraft(data: JSONObject): ComposeSeed? {
    return try {
        if (data.toString().toByteArray(Charsets.UTF_8).size > LOCK_DRAFT_MAX_REQUEST_BYTES) return null
        if (data.opt("version") != LOCK_DRAFT_VERSION) throw LockDraftInvalid()
        val mode = data.reqStr("mode", 32)
        if (mode !in LOCK_DRAFT_MODES || mode == "scheduled") throw LockDraftInvalid()
        val message = data.optObj("message")?.let {
            decodeSeedObject(it, seedMessageKeys).takeIf { copy -> copy.length() > 0 }
        }
        val body = data.optObj("body")?.let {
            decodeSeedObject(it, seedBodyKeys).takeIf { copy -> copy.length() > 0 }
        }
        if (mode == "draft") {
            val pointer = message ?: throw LockDraftInvalid()
            val uid = pointer.opt("uid") as? Number ?: throw LockDraftInvalid()
            if (uid.toLong() <= 0 || pointer.str("folder").isBlank() || pointer.str("account_id").isBlank()) {
                throw LockDraftInvalid()
            }
        }
        val restoreObj = data.reqObj("restore")
        val inReplyTo = restoreObj.optStr("inReplyTo").orEmpty()
        val references = restoreObj.optStr("references").orEmpty()
        val logicalMode = restoreObj.reqStr("logicalMode", 32)
        if (logicalMode !in LOCK_DRAFT_LOGICAL_MODES) throw LockDraftInvalid()
        val externallyShared = restoreObj.reqBool("externallyShared")
        val mailtoLink = restoreObj.reqBool("mailtoLink")
        val lastUsedAccountId = restoreObj.optStr("lastUsedAccountId", 1000).orEmpty()
        val decodedForm = decodeForm(data.reqObj("form"))
        val form = decodedForm.form
        val savedCopy = data.optObj("savedCopy")?.let(::decodePointer)
        val draftPartsObj = data.optObj("draftParts")
        val draftParts = mutableMapOf<String, String>()
        var attachmentBytes = decodedForm.attachmentBytes
        if (draftPartsObj != null) {
            for (key in draftPartsObj.keys()) {
                if (key.length > 100_000) throw LockDraftInvalid()
                val value = draftPartsObj.reqStr(key, LOCK_DRAFT_MAX_BASE64_CHARS)
                val decoded = base64DecodedSize(value) ?: throw LockDraftInvalid()
                if (decoded <= 0) throw LockDraftInvalid()
                attachmentBytes += decoded
                if (attachmentBytes > LOCK_DRAFT_MAX_ATTACHMENT_BYTES) throw LockDraftInvalid()
                draftParts[key] = value
            }
        }
        val dirty = data.optBool("dirty")
        val uncertainSave = data.optBool("uncertainSave")
        val deferredNames = data.optBool("deferredNames")
        val keepSource = logicalMode != "new"
        val restore = ComposeRestore(
            form = form,
            inReplyTo = inReplyTo,
            references = references,
            logicalMode = logicalMode,
            sourceMessage = if (keepSource) message else null,
            sourceBody = if (keepSource) body else null,
            externallyShared = externallyShared,
            mailtoLink = mailtoLink,
            lastUsedAccountId = lastUsedAccountId
        )
        val session = ComposerSession(form).apply {
            this.savedCopy = savedCopy
            // `saved` only feeds ComposerSession.dirty (and scheduled revert, which is never
            // restored here). Keep a distinct valid value when the composer had unsaved edits.
            saved = if (dirty) form.copy(priority = if (form.priority == "high") "normal" else "high") else form
            this.uncertainSave = uncertainSave
            this.deferredNames = deferredNames
            this.draftParts.putAll(draftParts)
        }
        val seed = ComposeSeed(
            mode = mode,
            message = message,
            body = body,
            to = form.to,
            accountId = form.sender?.id.orEmpty(),
            defaultSender = form.sender?.selector.orEmpty(),
            subject = form.subject,
            text = form.text,
            files = form.files,
            cc = form.cc,
            bcc = form.bcc,
            externallyShared = externallyShared,
            lastUsedAccountId = lastUsedAccountId,
            mailtoLink = mailtoLink,
            restore = restore
        )
        seed.session = session
        seed.checkedReplyDraft = true
        seed
    } catch (_: Exception) {
        null
    }
}
