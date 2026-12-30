package dev.mailflow.m3

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Base64OutputStream
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

data class ComposeSeed(
    val mode: String = "new",
    val message: JSONObject? = null,
    val body: JSONObject? = null,
    val to: String = "",
    val accountId: String = "",
    val defaultSender: String = "",
    val subject: String = "",
    val text: String = "",
    val files: List<MailFile> = emptyList(),
    val cc: String = "",
    val bcc: String = "",
    val externallyShared: Boolean = false,
    val lastUsedAccountId: String = "",
    val mailtoLink: Boolean = false,
    val restore: ComposeRestore? = null
) {
    // Retained with this editor only. Never write message content into an Activity state Bundle.
    internal var session by mutableStateOf<ComposerSession?>(null)
    internal var recovered by mutableStateOf<ComposeSeed?>(null)
    internal var checkedReplyDraft = false
    internal var openAiReply = false
}

// Everything an undo of a new schedule needs to reopen the composer as an ordinary unsaved
// message: the form as it was sent, its thread headers, and the seed metadata the payload reads.
class ComposeRestore internal constructor(
    internal val form: MailForm,
    internal val inReplyTo: String = "",
    internal val references: String = "",
    internal val logicalMode: String = "new",
    internal val sourceMessage: JSONObject? = null,
    internal val sourceBody: JSONObject? = null,
    internal val externallyShared: Boolean = false,
    internal val mailtoLink: Boolean = false,
    internal val lastUsedAccountId: String = ""
) {
    internal fun restoredSeed(files: List<MailFile>): ComposeSeed {
        val next = if (files == form.files) this else ComposeRestore(
            form.copy(files = files), inReplyTo, references, logicalMode, sourceMessage, sourceBody,
            externallyShared, mailtoLink, lastUsedAccountId
        )
        return ComposeSeed(
            mode = logicalMode, message = sourceMessage, body = sourceBody,
            to = next.form.to, accountId = next.form.sender?.id.orEmpty(),
            defaultSender = next.form.sender?.selector.orEmpty(),
            subject = next.form.subject, text = next.form.text, files = files,
            cc = next.form.cc, bcc = next.form.bcc,
            externallyShared = externallyShared, lastUsedAccountId = lastUsedAccountId,
            mailtoLink = mailtoLink, restore = next
        )
    }
}

// The thread headers the send payload for this composer would carry, kept so an undone schedule
// reopens as a regular draft and still sends as the reply/forward it was.
internal fun composeThreadHeaders(seed: ComposeSeed): Pair<String, String> {
    val m = seed.message ?: return "" to ""
    return when {
        seed.mode == "scheduled" -> {
            val spec = m.optJSONObject("spec")
            spec?.str("inReplyTo").orEmpty() to spec?.str("references").orEmpty()
        }
        seed.mode == "draft" -> m.str("in_reply_to") to m.str("thread_references")
        seed.mode == "reply" || seed.mode == "replyAll" -> {
            val messageId = m.str("message_id")
            if (messageId.isBlank()) "" to "" else {
                val refs = m.str("thread_references").ifBlank { m.str("in_reply_to") }
                messageId to (refs + " " + messageId).trim()
            }
        }
        else -> "" to ""
    }
}

internal fun captureComposeRestore(source: ComposeSeed, form: MailForm): ComposeRestore {
    val headers = source.restore?.let { it.inReplyTo to it.references } ?: composeThreadHeaders(source)
    val logicalMode = when {
        form.reply?.all == true -> "replyAll"
        form.reply != null -> "reply"
        source.mode == "forward" || source.restore?.logicalMode == "forward" -> "forward"
        else -> "new"
    }
    val keepSource = logicalMode == "reply" || logicalMode == "replyAll" || logicalMode == "forward"
    return ComposeRestore(
        form = form,
        inReplyTo = headers.first,
        references = headers.second,
        logicalMode = logicalMode,
        sourceMessage = source.message.takeIf { keepSource },
        sourceBody = source.body.takeIf { keepSource },
        externallyShared = source.externallyShared,
        mailtoLink = source.mailtoLink || source.session?.mailtoBccConfirm == true,
        lastUsedAccountId = source.lastUsedAccountId
    )
}

// Undo records can contain deleted text and images. They belong only to an unlocked
// in-memory editor, never to a draft payload, a Bundle or the lock recovery envelope.
internal fun Mailbox.clearComposerHistory() {
    fun clear(seed: ComposeSeed) {
        seed.session?.cursor?.clearHistory()
        seed.recovered?.session?.cursor?.clearHistory()
    }
    composing?.let(::clear)
    editors.forEach(::clear)
}

internal class ComposerSession(val initial: MailForm) {
    val cursor = ComposeCursor()
    // A link can add hidden recipients before the user minimizes, rotates or locks the editor.
    var mailtoBccConfirm by mutableStateOf(false)
    var form by mutableStateOf(initial)
    var saved by mutableStateOf(initial)
    var savedCopy by mutableStateOf<JSONObject?>(null)
    var autosaving by mutableStateOf(false)
    var autosaveError by mutableStateOf("")
    var lastEditAt = System.nanoTime()
    var lastSaveAt = lastEditAt
    val draftParts = mutableMapOf<String, String>()
    var uncertainSave by mutableStateOf(false)
    var deferredNames by mutableStateOf(false)
    val dirty get() = form != saved
    var busy by mutableStateOf(false)
    var discarding by mutableStateOf(false)
    var error by mutableStateOf("")
    var completed by mutableStateOf("")
    var deliveryWarning by mutableStateOf("")
    var sendAt by mutableStateOf<Instant?>(null)
        private set
    private var sendKey: String? = null
    val key: String get() = sendKey ?: UUID.randomUUID().toString().also { sendKey = it }
    var sendPhase by mutableStateOf(SendPhase.IDLE)
    var pendingDeliveryId by mutableStateOf("")
    var pendingSubmit by mutableStateOf<PendingComposerSend?>(null)
    internal var autosaveJob: Job? = null
    internal var sendNoticeJob: Job? = null

    internal fun clearSendKey() { sendKey = null }
    var undoRemaining by mutableIntStateOf(0)
        private set
    private var undoRequest: CompletableDeferred<Unit>? = null

    fun undo() { undoRequest?.complete(Unit) }

    internal suspend fun awaitUndo(remainingMs: Long): Boolean {
        val request = CompletableDeferred<Unit>()
        undoRequest = request
        var remaining = remainingMs.coerceIn(0, 30_000)
        try {
            while (remaining > 0 && !request.isCompleted) {
                undoRemaining = ((remaining + 999) / 1000).toInt()
                val interval = minOf(remaining, 1000L)
                withTimeoutOrNull(interval) { request.await() }
                remaining -= interval
            }
        } finally {
            undoRequest = null
            undoRemaining = 0
        }
        return request.isCompleted
    }

    suspend fun finishScheduledEdit(api: MailApi, row: JSONObject, result: JSONObject) {
        check(result.str("status") == "scheduled") { tr("예약 메일함에서 전송 상태를 확인하세요.") }
        if (sendAt != null) {
            completed = tr("예약을 변경했습니다.")
            return
        }
        val deadline = runCatching { Instant.parse(result.str("undoUntil")).toEpochMilli() }.getOrNull()
        if (deadline != null && result.str("undoToken").isNotBlank() && awaitUndo(deadline - System.currentTimeMillis())) {
            try {
                api.request("POST", "${row.schedulePath}/send-now/undo", json("undoToken" to result.str("undoToken")))
                completed = tr("지금 보내기를 취소했습니다. 예약 메일함에서 확인하세요.")
                return
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                // PUT already committed and released the hold. Retrying it can duplicate a send.
                deliveryWarning = tr("전송 취소를 확인하지 못했습니다. 예약 메일함과 보낸편지함을 확인하세요.")
            }
        }
        completed = tr("전송을 요청했습니다.")
    }

    // The server owns the send. An elapsed countdown alone does not mean it was delivered.
    // Reconciling is retried with the same key on transient status failures; an explicit
    // failure/cancel releases the key for a fresh retry, while an unknown outcome keeps it so a
    // retry reconciles rather than duplicating.
    suspend fun awaitDelivery(api: MailApi, response: JSONObject): JSONObject? {
        val outcome = reconcilePendingSend(api, response)
        return when (outcome.phase) {
            SendPhase.SENT -> outcome.result
            SendPhase.CANCELLED -> {
                clearSendKey()
                null
            }
            SendPhase.FAILED, SendPhase.UNKNOWN -> {
                if (outcome.resetKey) clearSendKey()
                error(outcome.error.ifBlank { tr("전송 상태를 확인할 수 없습니다.") })
            }
            else -> outcome.result
        }
    }

    fun edit(value: MailForm) {
        if (busy || completed.isNotEmpty() || value == form) return
        form = value
        lastEditAt = System.nanoTime()
        sendKey = null
        if (!isDeliveryPending) sendPhase = SendPhase.IDLE
        error = ""
        autosaveError = ""
    }

    fun schedule(whenToSend: Instant?) {
        if (busy || sendAt == whenToSend) return
        sendAt = whenToSend
        sendKey = null
        error = ""
    }

    fun scheduledPayload(
        data: JSONObject, mode: String = "new", source: JSONObject? = null, now: Instant = Instant.now()
    ): JSONObject {
        val time = checkNotNull(sendAt)
        val problem = scheduleTimeProblem(time, now)
        require(problem == null) { sendTimeProblemText(problem ?: SendTimeProblem.INVALID) }
        data.put("clientKey", key).put("sendAt", time.toString()).put("timeZone", ZoneId.systemDefault().id)
        scheduledComposeContextFor(mode, source)?.let { data.put("compose", it) }
        return data
    }

    fun recordResult(result: JSONObject, save: Boolean, demo: Boolean) {
        if (save) {
            check(result.has("folder") || result.optBoolean("ok")) { tr("임시 저장 결과를 확인할 수 없습니다.") }
            completed = if (demo) tr("데모 임시보관함에 저장됨") else tr("임시 저장됨")
            return
        }
        if (sendAt != null) {
            check(result.id.isNotBlank()) { tr("예약 메일함에서 전송 상태를 확인하세요.") }
            completed = if (demo) tr("데모 예약 메일함에 저장됨 · 실제 발송 안 됨")
                else if (result.str("status") == "scheduled") tr("전송을 예약했습니다.")
                else tr("이미 처리된 요청입니다. 예약 메일함을 확인하세요.")
            return
        }
        check(result.optBoolean("ok") || result.has("messageId")) { tr("보낸편지함에서 전송 결과를 확인하세요.") }
        // Partial delivery is final: warn persistently instead of offering to send to everyone again.
        val rejected = result.optJSONArray("rejected")
        deliveryWarning = listOfNotNull(
            if (rejected != null && rejected.length() > 0) {
                tr("전송이 거부된 주소\n") + (0 until rejected.length()).joinToString(", ") { rejected.optString(it) }
            } else null,
            if (!result.optBoolean("sentCopySaved", true)) tr("보낸편지함에 사본을 저장하지 못했습니다.") else null
        ).joinToString("\n\n")
        completed = when {
            demo -> tr("데모 보낸편지함에 저장됨 · 실제 발송 안 됨")
            result.optBoolean("pending") -> tr("서버에서 전송 대기 중")
            deliveryWarning.isNotBlank() -> tr("전송 요청 처리됨")
            else -> tr("메시지가 전송되었습니다")
        }
    }
}

internal data class Sender(
    val account: JSONObject,
    val address: String,
    val aliasId: String = ""
) {
    val id get() = account.str("id")
    val selector get() = if (aliasId.isEmpty()) "account:$id" else "alias:$aliasId:$id"
    val name: String get() {
        val alias = account.optJSONArray("aliases")?.objects()?.find { it.id == aliasId }
        return if (alias != null) alias.str("name")
        else account.str("sender_name").ifBlank { account.str("name") }
    }
    // Mirrors the web From options: "Name <address>", falling back to the bare address.
    val label: String get() = name.trim().let { if (it.isBlank()) address else "$it <$address>" }
    val signatureHtml: String get() {
        val alias = account.optJSONArray("aliases")?.objects()?.find { it.id == aliasId }
        return if (alias != null && !alias.isNull("signature")) alias.str("signature") else account.str("signature")
    }
    val hasSignature get() = signatureHtml.isNotBlank()
}

internal fun senders(accounts: List<JSONObject>) = accounts.filter { it.optBoolean("enabled", true) }
    .flatMap { account ->
        listOf(Sender(account, account.str("email_address"))) +
            account.optJSONArray("aliases")?.objects().orEmpty().map {
                Sender(account, it.str("email"), it.str("id"))
            }
    }

private val namedMailbox = Regex("""(?:"[^"<>@\p{Cc}\p{Cf}]*"\s*|[^",;<>@:\p{Cc}\p{Cf}]*)<([^<>]+)>""")

// Delimiters inside display names belong to the same address. Never split values
// received as single addresses from IMAP, contacts or a saved schedule.
internal fun recipientParts(text: String): List<String> {
    val result = mutableListOf<String>()
    var quoted = false
    var angle = false
    var first = 0
    for ((index, ch) in text.withIndex()) {
        when (ch) {
            '"' -> if (!angle) quoted = !quoted
            '<' -> if (!quoted) angle = true
            '>' -> if (!quoted) angle = false
            ',', ';' -> if (!angle && !quoted) {
                result.add(text.substring(first, index).trim())
                first = index + 1
            }
        }
    }
    result.add(text.substring(first))
    return result
}

internal fun recipientEmail(token: String): String? {
    if (token.any { it.isISOControl() }) return null
    val raw = token.trim()
    val bare = namedMailbox.matchEntire(raw)?.groupValues?.get(1) ?: raw
    return bare.takeIf { it.matches(directoryAddress) && '"' !in it && ':' !in it }
}

internal fun JSONArray.addresses() = (0 until length()).mapNotNull { i ->
    val item = optJSONObject(i)
    val email = if (item == null) optString(i) else item.str("email").ifBlank { item.str("address") }
    email.trim().takeIf { it.isNotEmpty() }
}

// Address strings in recipient fields keep display names, quoting names that contain delimiters.
internal fun formatRecipient(name: String, email: String): String {
    val clean = name.replace(Regex("[\\r\\n\\u0000]+"), " ").trim()
    val address = email.trim()
    if (clean.isEmpty()) return address
    val display = if (clean.any { it in "\",;<>" } || clean.any { it == '@' || it == ':' }) {
        "\"" + clean.replace("\"", "") + "\""
    } else clean
    return "$display <$address>"
}

internal fun contactRecipient(contact: JSONObject): String {
    val email = contact.str("email").ifBlank { contact.str("address") }.trim()
    return formatRecipient(contact.str("name").ifBlank { contact.str("display_name") }, email)
}

internal fun JSONArray.addressList(): List<String> = (0 until length()).mapNotNull { i ->
    val item = optJSONObject(i)
    if (item == null) optString(i).trim().takeIf { it.isNotEmpty() }
    else {
        val email = item.str("email").ifBlank { item.str("address") }.trim()
        if (email.isEmpty()) null else formatRecipient(item.str("name"), email)
    }
}

private val deliveryAddresses = Regex("""<(?:[^<>]+)>""")
internal fun JSONObject.addressesField(key: String): List<String> = optJSONArray(key)?.addressList()
    ?: optString(key).let { raw ->
        if (raw.isBlank()) emptyList() else runCatching { JSONArray(raw).addressList() }.getOrNull().orEmpty()
    }

private fun JSONObject.emails(key: String) = addressesField(key)
internal fun JSONObject.headerAddresses(key: String): List<String> = optJSONArray(key)?.let { array ->
    (0 until array.length()).mapNotNull { i ->
        val item = array.optJSONObject(i)
        if (item == null) array.optString(i).trim().takeIf { it.isNotEmpty() }
        else {
            val email = item.str("email").ifBlank { item.str("address") }.trim()
            if (email.isEmpty()) null
            else {
                val name = item.str("name").replace(Regex("[\\r\\n]+"), " ").trim()
                if (name.isEmpty()) email else "$name <$email>"
            }
        }
    }
}.orEmpty()

private fun String.splitRecipients() = recipientParts(this).map { it.trim() }.filter { it.isNotEmpty() }
private fun List<String>.asField() = distinctBy { it.lowercase() }.joinToString(", ")
private fun List<String>.joinRecipients() = joinToString(", ")

internal fun chipEmail(chip: String): String {
    val match = deliveryAddresses.find(chip)
    return (match?.value?.substring(1, match.value.length - 1) ?: chip).trim()
}

internal data class RecipientField(val chips: List<String>, val pending: String)

internal fun chipList(value: String): List<String> =
    recipientParts(value).map { it.trim() }.filter { it.isNotEmpty() }

internal fun recipientField(value: String): RecipientField {
    val parts = recipientParts(value)
    if (parts.isEmpty()) return RecipientField(emptyList(), "")
    val last = parts.last().trimStart()
    // A single trailing delimiter is canonical once chips exist; keep the current token editable.
    val chips = parts.dropLast(1).map { it.trim() }.filter { it.isNotEmpty() }
    return RecipientField(chips, if (last.isBlank()) "" else last)
}

internal fun recipientFieldValue(chips: List<String>, pending: String): String =
    (chips + listOfNotNull(pending.trim().takeIf { it.isNotEmpty() })).joinToString(", ")

internal data class AutoLists(val cc: List<String> = emptyList(), val bcc: List<String> = emptyList())

internal data class AutoRecipientState(
    val enabled: Boolean = false,
    val accountId: String = "",
    val lists: AutoLists = AutoLists(),
    val placedCc: Set<String> = emptySet(),
    val placedBcc: Set<String> = emptySet(),
    val present: Set<String> = emptySet(),
    val suppressed: Set<String> = emptySet()
)

internal fun bareAddress(chip: String): String = chipEmail(chip).lowercase()

internal fun autoListsOf(account: JSONObject?): AutoLists {
    fun list(key: String) = account?.optJSONArray(key)?.let { array ->
        (0 until array.length()).mapNotNull { i -> (array.opt(i) as? String)?.trim()?.takeIf { it.isNotEmpty() } }
    }.orEmpty()
    return AutoLists(list("auto_cc_addresses"), list("auto_bcc_addresses"))
}

private fun autoAddresses(fields: RecipientFieldInput): Set<String> {
    val final = finalRecipients(fields.to, fields.cc, fields.bcc)
    return (final.to + final.cc + final.bcc).map(::bareAddress).filter { it.isNotEmpty() }.toSet()
}

internal data class RecipientFieldInput(val to: String, val cc: String, val bcc: String)

private data class AddedAuto(val cc: List<String>, val bcc: List<String>, val placedCc: Set<String>, val placedBcc: Set<String>)

private fun addAutoRecipients(fields: RecipientFieldInput, lists: AutoLists, suppressed: Set<String>): AddedAuto {
    val seen = autoAddresses(fields).toMutableSet()
    val placedCc = mutableSetOf<String>()
    val placedBcc = mutableSetOf<String>()
    fun append(chips: List<String>, list: List<String>, placed: MutableSet<String>): List<String> {
        val added = mutableListOf<String>()
        for (address in list) {
            val key = bareAddress(address)
            if (key.isEmpty() || key in seen || key in suppressed) continue
            seen.add(key)
            placed.add(key)
            added.add(address)
        }
        return chips + added
    }
    return AddedAuto(
        append(fields.cc.splitRecipients(), lists.cc, placedCc),
        append(fields.bcc.splitRecipients(), lists.bcc, placedBcc), placedCc, placedBcc
    )
}

private fun presentAuto(lists: AutoLists, fields: RecipientFieldInput): Set<String> {
    val listed = (lists.cc + lists.bcc).map(::bareAddress).toSet()
    return autoAddresses(fields).filter { it in listed }.toSet()
}

private fun noteRemoved(present: Set<String>, suppressed: Set<String>, fields: RecipientFieldInput): Set<String> {
    val now = autoAddresses(fields)
    return suppressed + present.filterNot { it in now }
}

private fun withoutPlaced(chips: List<String>, placed: Set<String>): List<String> {
    val left = placed.toMutableSet()
    return chips.filter { chip ->
        val key = bareAddress(chip)
        if (key !in left || '<' in chip) true else { left.remove(key); false }
    }
}

internal data class AutoResult(val fields: RecipientFieldInput, val auto: AutoRecipientState)

private fun recompute(
    base: RecipientFieldInput, lists: AutoLists, auto: AutoRecipientState, fields: RecipientFieldInput
): AutoResult {
    val suppressed = noteRemoved(auto.present, auto.suppressed, fields)
    val added = addAutoRecipients(base, lists, suppressed)
    val nextFields = RecipientFieldInput(base.to, added.cc.joinRecipients(), added.bcc.joinRecipients())
    val nextAuto = auto.copy(enabled = true, lists = lists, placedCc = added.placedCc, placedBcc = added.placedBcc,
        present = presentAuto(lists, nextFields), suppressed = suppressed)
    return AutoResult(nextFields, nextAuto)
}

internal fun openAutoRecipients(fields: RecipientFieldInput, lists: AutoLists, accountId: String): AutoResult =
    recompute(fields, lists, AutoRecipientState(enabled = true, accountId = accountId, lists = lists), fields)

internal fun AutoRecipientState.swapAccount(fields: RecipientFieldInput, lists: AutoLists, nextAccountId: String): AutoResult {
    val base = RecipientFieldInput(fields.to,
        withoutPlaced(fields.cc.splitRecipients(), placedCc).joinRecipients(),
        withoutPlaced(fields.bcc.splitRecipients(), placedBcc).joinRecipients())
    return recompute(base, lists, copy(accountId = nextAccountId), fields)
}

internal fun AutoRecipientState.replyTypeFields(
    all: Boolean, originalTo: String, allRecipients: String, fields: RecipientFieldInput, accountId: String
): AutoResult {
    val allExtra = allRecipients.splitRecipients()
    val base = if (all) RecipientFieldInput(
        originalTo,
        if (allExtra.isNotEmpty()) allRecipients else withoutPlaced(fields.cc.splitRecipients(), placedCc).joinRecipients(),
        withoutPlaced(fields.bcc.splitRecipients(), placedBcc).joinRecipients()
    ) else RecipientFieldInput(originalTo, "", "")
    return recompute(base, lists, copy(enabled = true, accountId = accountId), fields)
}

internal data class ReplyContext(val originalTo: String, val allRecipients: String, val all: Boolean)

internal fun ownMessageRow(row: JSONObject): JSONObject {
    if (!row.has("reply_from_email")) return row
    val copy = JSONObject(row.toString())
    copy.put("from_email", row.str("reply_from_email"))
    copy.put("from_name", row.str("reply_from_name"))
    if (row.has("reply_subject")) copy.put("subject", row.str("reply_subject"))
    return copy
}

private fun addressKey(value: String): String = chipEmail(value).lowercase()

internal fun isSentCopyFolder(
    message: JSONObject, account: JSONObject?, folders: Map<String, List<JSONObject>> = emptyMap()
): Boolean {
    val path = message.str("folder")
    if (path.isBlank()) return false
    val known = setOf("inbox", "drafts", "trash", "spam", "junk", "archive")
    val explicit = message.str("folder_role").lowercase().ifBlank {
        message.str("folder_special_use").ifBlank { message.str("special_use") }.removePrefix("\\").lowercase()
    }.takeIf { it.isNotEmpty() }
    if (explicit == "sent") return true
    if (explicit != null && explicit in known) return false
    val id = message.str("account_id").ifBlank { account?.str("id").orEmpty() }
    val folder = folders[id]?.find { it.str("path") == path }
    val special = folder?.str("special_use").orEmpty().removePrefix("\\").lowercase().takeIf { it.isNotEmpty() }
    if (special == "sent") return true
    if (special != null && special in known) return false
    val mapping = account?.optJSONObject("folder_mappings")
    if (mapping?.str("sent").orEmpty() == path) return true
    if (listOf("drafts", "trash", "spam", "archive").any { mapping?.str(it) == path }) return false
    val normalized = path.lowercase().removePrefix("[gmail]/").removePrefix("[google mail]/")
    return Regex("""sent(?:\s+(?:items|mail|messages))?""").matches(normalized)
}

internal data class ReplyRecipients(
    val to: List<String>, val cc: List<String>, val originalFrom: List<String>, val allRecipients: List<String>
)

internal fun resolveReplyRecipients(
    message: JSONObject, account: JSONObject?, folders: Map<String, List<JSONObject>> = emptyMap()
): ReplyRecipients {
    val m = ownMessageRow(message)
    val owned = buildSet {
        account?.str("email_address")?.takeIf { it.isNotBlank() }?.let { add(addressKey(it)) }
        account?.optJSONArray("aliases")?.objects()?.forEach { alias ->
            alias.str("email").takeIf { it.isNotBlank() }?.let { add(addressKey(it)) }
        }
    }
    fun unique(list: List<String>, excluded: Set<String> = emptySet()): List<String> {
        val seen = excluded.toMutableSet()
        return list.filter { token -> val key = addressKey(token); key.isNotEmpty() && seen.add(key) }
    }
    val to = unique(m.emails("to_addresses"))
    val cc = unique(m.emails("cc_addresses"))
    fun external(list: List<String>) = list.filter { addressKey(it) !in owned }
    val source = m.str("from_email").trim()
    val from = if (source.isBlank()) emptyList() else listOf(formatRecipient(m.str("from_name"), source))
    val externalTo = external(to)
    val externalCc = external(cc)
    val replyToAll = m.emails("reply_to")
    val externalReplyTo = external(replyToAll).take(1)
    val sent = addressKey(source) in owned || isSentCopyFolder(m, account, folders)
    val targets = if (sent) {
        externalTo.ifEmpty { externalCc }.ifEmpty { externalReplyTo }.ifEmpty { to }.ifEmpty { cc }
    } else replyToAll.take(1)
    val replyTo = targets.ifEmpty { from }
    val extras = unique(externalTo + externalCc, replyTo.map(::addressKey).toSet())
    return ReplyRecipients(replyTo, extras, replyTo, extras)
}

internal fun resolveInitialSender(
    options: List<Sender>, defaultSender: String, selectedAccountId: String,
    lastUsedAccountId: String, explicitAccount: Boolean
): Sender? {
    if (options.isEmpty()) return null
    val candidates = buildList {
        if (explicitAccount && selectedAccountId.isNotBlank()) add("account:$selectedAccountId")
        if (defaultSender.isNotBlank()) add(defaultSender)
        if (selectedAccountId.isNotBlank()) add("account:$selectedAccountId")
        if (lastUsedAccountId.isNotBlank()) add("account:$lastUsedAccountId")
    }
    return candidates.firstNotNullOfOrNull { value -> options.find { it.selector == value } } ?: options.first()
}

internal enum class ComposeFocus { TO, EDITOR }

internal fun initialComposeFocus(seed: ComposeSeed): ComposeFocus =
    if (seed.mode == "reply" || seed.mode == "replyAll" ||
        seed.mode == "draft" && !seed.message?.str("in_reply_to").isNullOrBlank()) ComposeFocus.EDITOR
    else ComposeFocus.TO

internal data class MailForm(
    val sender: Sender?,
    val to: String,
    val cc: String,
    val bcc: String,
    val subject: String,
    val document: MailDocument,
    val files: List<MailFile>,
    val signature: Boolean,
    val autoCc: List<String> = emptyList(),
    val autoBcc: List<String> = emptyList(),
    val priority: String = "normal",
    val quote: MailQuote? = null,
    val editedSignature: String? = null,
    val auto: AutoRecipientState = AutoRecipientState(),
    val reply: ReplyContext? = null
) {
    val text get() = document.text
    fun from(next: Sender): MailForm {
        if (next.id == sender?.id) return copy(sender = next, editedSignature = null)
        val signatureDefault = next.account.optBoolean("signature_enabled", true)
        if (!auto.enabled) return copy(
            sender = next, signature = signatureDefault, editedSignature = null
        )
        val result = auto.swapAccount(RecipientFieldInput(to, cc, bcc), autoListsOf(next.account), next.id)
        return copy(
            sender = next, to = result.fields.to, cc = result.fields.cc, bcc = result.fields.bcc,
            auto = result.auto, autoCc = result.auto.lists.cc, autoBcc = result.auto.lists.bcc,
            signature = signatureDefault, editedSignature = null
        )
    }

    fun toggleReplyType(all: Boolean): MailForm {
        val context = reply ?: return this
        if (context.all == all) return this
        if (!auto.enabled) {
            val copies = if (all) context.allRecipients else ""
            return copy(to = context.originalTo, cc = copies, reply = context.copy(all = all))
        }
        val result = auto.replyTypeFields(all, context.originalTo, context.allRecipients,
            RecipientFieldInput(to, cc, bcc), auto.accountId)
        return copy(
            to = result.fields.to, cc = result.fields.cc, bcc = result.fields.bcc,
            auto = result.auto, autoCc = result.auto.lists.cc, autoBcc = result.auto.lists.bcc,
            reply = context.copy(all = all)
        )
    }

    fun routePendingMailto(): MailForm {
        val (nextTo, nextCc, nextBcc) = routeRecipientValues(to, cc, bcc)
        return if (nextTo == to && nextCc == cc && nextBcc == bcc) this
        else copy(to = nextTo, cc = nextCc, bcc = nextBcc)
    }

    fun resolvedRecipients(save: Boolean): FinalRecipients {
        val unfinished = unfinishedMailtoToken(to) ?: unfinishedMailtoToken(cc) ?: unfinishedMailtoToken(bcc)
        require(unfinished == null) { tr("이메일 주소를 확인하세요. {1}", unfinished.orEmpty()) }
        val final = finalRecipients(to, cc, bcc)
        require(save || final.to.isNotEmpty()) { tr("받는 사람을 입력하세요.") }
        for (address in final.to + final.cc + final.bcc) {
            require(recipientEmail(address) != null) {
                tr("이메일 주소를 확인하세요. {1}", address)
            }
        }
        return final
    }

    fun payload(
        seed: ComposeSeed, save: Boolean, savedCopy: JSONObject? = null, plaintext: Boolean = false
    ): JSONObject {
        requireNotNull(sender) { tr("보내는 계정을 선택하세요.") }
        val final = resolvedRecipients(save)
        val recipients = final.to
        val copies = final.cc
        val hidden = final.bcc
        require(subject.none { it == '\r' || it == '\n' || it == '\u0000' }) { tr("제목에 잘못된 문자가 있습니다.") }
        val data = json(
            "accountId" to sender.id, "to" to JSONArray(recipients), "cc" to JSONArray(copies),
            "bcc" to JSONArray(hidden), "subject" to subject,
            "body" to if (!plaintext && document.rich) document.toHtml() else text,
            "bodyIsHtml" to (!plaintext && document.rich)
        )
        quote?.let {
            data.put("quotedBody", it.text)
            if (!plaintext) data.put("quotedBodyHtml", it.html)
        }
        if (sender.aliasId.isNotBlank()) data.put("aliasId", sender.aliasId)
        if (!signature) data.put("editedSignature", "")
        else if (editedSignature != null) data.put(
            "editedSignature", if (plaintext) plainTextFromHtml(editedSignature) else editedSignature
        )
        if (!save) data.put("undoSeconds", 0).put("priority", priority)
        val pointer = savedCopy ?: seed.message?.takeIf { seed.mode == "draft" }
        if (pointer != null) {
            val uid = pointer.optLong("uid")
            val folder = pointer.str("folder")
            val id = pointer.str("account_id")
            require(uid > 0 && folder.isNotBlank() && id.isNotBlank()) { tr("임시 메일을 다시 여세요.") }
            if (save) {
                data.put("existingUid", uid).put("existingFolder", folder).put("existingAccountId", id)
            } else {
                data.put("draft", json("uid" to uid, "folder" to folder, "accountId" to id))
            }
        }
        seed.restore?.let { restored ->
            if (restored.inReplyTo.isNotBlank()) data.put("inReplyTo", restored.inReplyTo)
            if (restored.references.isNotBlank()) data.put("references", restored.references)
            return data
        }
        val m = seed.message ?: return data
        if (seed.mode == "scheduled") {
            val spec = m.getJSONObject("spec")
            if (spec.str("inReplyTo").isNotBlank()) data.put("inReplyTo", spec.str("inReplyTo"))
            if (spec.str("references").isNotBlank()) data.put("references", spec.str("references"))
        } else if (seed.mode == "draft") {
            if (m.str("in_reply_to").isNotBlank()) data.put("inReplyTo", m.str("in_reply_to"))
            if (m.str("thread_references").isNotBlank()) data.put("references", m.str("thread_references"))
        } else if (seed.mode.startsWith("reply") && m.str("message_id").isNotBlank()) {
            val refs = m.str("thread_references").ifBlank { m.str("in_reply_to") }
            data.put("inReplyTo", m.str("message_id"))
            data.put("references", (refs + " " + m.str("message_id")).trim())
        }
        return data
    }
}

internal fun ComposeSeed.initialForm(
    options: List<Sender>,
    blindCopies: JSONArray,
    bodyData: JSONObject? = null,
    folders: Map<String, List<JSONObject>> = emptyMap(),
    plaintext: Boolean = false
): MailForm {
    restore?.let { return it.form }
    val m = ownMessageRow(message ?: JSONObject())
    if (mode == "scheduled") {
        val scheduled = scheduledForm(m, options)
        val meta = scheduledComposeMeta(m)
        if (!meta.isReply && !meta.isReplyAll) return scheduled
        val originalTo = meta.originalFrom.ifBlank { scheduled.to }
        return scheduled.copy(reply = ReplyContext(originalTo, meta.allRecipients.joinToString(", "), meta.isReplyAll))
    }
    val view = bodyData ?: body
    val draft = mode == "draft"
    val reply = mode == "reply" || mode == "replyAll"
    val forward = mode == "forward"
    val id = accountId.ifBlank { m.str("account_id") }
    val account = options.filter { it.id == id }
    val source = m.str("from_email")
    val targets = m.emails("to_addresses")
    val ccList = m.emails("cc_addresses")
    val replyData = if (reply) resolveReplyRecipients(m, account.firstOrNull()?.account, folders) else null
    val primary = replyData?.to.orEmpty()
    val extras = replyData?.cc.orEmpty()
    val explicitAccount = mode != "new" || files.any { it.originalId.isNotBlank() }
    val fallbackSender = resolveInitialSender(options, defaultSender, id, lastUsedAccountId, explicitAccount)
    val sender = when {
        draft && source.isNotBlank() -> account.find { it.address.equals(source, true) }
        draft -> if (id.isNotBlank()) account.firstOrNull() else fallbackSender
        reply -> {
            val delivered = m.addressesField("delivery_addresses")
            val aliases = account.filter { it.aliasId.isNotBlank() }
            aliases.find { alias -> delivered.any { alias.address.equals(chipEmail(it), true) } }
                ?: aliases.find { alias -> (targets + ccList + source).any { alias.address.equals(chipEmail(it), true) } }
                ?: account.firstOrNull()
                ?: resolveInitialSender(options, defaultSender, id, lastUsedAccountId, true)
        }
        forward -> account.firstOrNull() ?: resolveInitialSender(options, defaultSender, id, lastUsedAccountId, true)
        explicitAccount && id.isNotBlank() ->
            account.firstOrNull() ?: resolveInitialSender(options, defaultSender, id, lastUsedAccountId, true)
        else -> fallbackSender
    }
    val subj = subject.ifBlank { m.str("subject") }
    val date = messageDate(m.str("date"), full = true).ifBlank { m.str("date") }
    val prefix = when { reply -> "Re:"; forward -> "Fwd:"; else -> "" }
    val raw = view?.str("html").orEmpty()
    val original = view?.str("text").orEmpty()
    val draftParts = if (draft) draftContent(raw) else DraftContent(raw)
    val draftSignature = draftParts.signature
    val content = when {
        draft && raw.isNotBlank() -> MailDocument.fromHtml(draftParts.html)
        // Mirror ComposeModal's aiTextToHtml load of a plain-text draft in the rich editor;
        // plain-text mode keeps the raw textarea content as it was.
        draft && view != null -> applyAiResult(original, plaintext)
        draft -> MailDocument(original)
        else -> MailDocument(text)
    }
    val quote = if (reply || forward) {
        val heading = if (forward) {
            val clean = Regex("[\\r\\n]+")
            val fromName = m.str("from_name").replace(clean, " ").trim()
            val fromLine = if (fromName.isNotEmpty()) "$fromName <$source>" else source
            val forwardTo = m.headerAddresses("to_addresses")
            val forwardCc = m.headerAddresses("cc_addresses")
            buildString {
                append(tr("---------- 전달된 메일 ----------"))
                append("\n").append(tr("보낸 사람  {1}", fromLine))
                append("\n").append(tr("날짜  {1}", date.replace(clean, " ").trim()))
                append("\n").append(tr("제목  {1}", subj.replace(clean, " ").trim()))
                if (forwardTo.isNotEmpty()) append("\n").append(tr("받는 사람  {1}", forwardTo.joinToString(", ")))
                if (forwardCc.isNotEmpty()) append("\n").append(tr("참조  {1}", forwardCc.joinToString(", ")))
            }
        } else "$date · $source"
        MailQuote.from(heading, original, raw, reply)
    } else draftParts.quote
    val partArray = view?.optJSONArray("attachments")
    val parts = if (draft || forward) partArray?.objects().orEmpty() else emptyList()
    val inlineCount = parts.count { it.optBoolean("shownInline") }
    val canSkipInline = inlineCount > 0 && Regex("""<img\b[^>]*\bsrc\s*=\s*["']?data:image/(png|jpeg|gif|webp);base64,""",
        RegexOption.IGNORE_CASE).findAll(raw).take(inlineCount).count() == inlineCount
    if (draft || forward) {
        require(view != null && (!m.optBoolean("has_attachments") || parts.isNotEmpty()) &&
            parts.size == (partArray?.length() ?: 0) &&
            parts.all { it.str("part").isNotBlank() || it.optBoolean("shownInline") && canSkipInline })
            { tr("원본 메일과 첨부파일을 모두 읽을 수 없습니다.") }
    }
    val prefilled = externallyShared || mailtoLink
    val toAddresses = when {
        draft -> targets
        reply -> primary
        prefilled -> to.splitRecipients()
        else -> listOfNotNull(to.takeIf { it.isNotBlank() })
    }
    val copies = when {
        draft -> ccList
        reply -> if (mode == "replyAll") extras else emptyList()
        prefilled -> cc.splitRecipients()
        else -> emptyList()
    }
    val hidden = if (prefilled) bcc.splitRecipients() else blindCopies.addresses()
    // Never expand a single address supplied by an incoming message into multiple recipients.
    require((prefilled || hidden.size == blindCopies.length()) && (toAddresses + copies + hidden).all {
        recipientEmail(it) != null
    }) { tr("원본 메일의 수신자 주소를 읽을 수 없습니다.") }
    val base = MailForm(
        sender = if (draft) sender else null,
        to = toAddresses.asField(),
        cc = copies.asField(),
        bcc = hidden.asField(),
        subject = if (subj.startsWith(prefix, ignoreCase = true)) subj else "$prefix $subj",
        document = content, quote = quote,
        files = files + parts.filterNot { canSkipInline && it.optBoolean("shownInline") }.map {
            MailFile(it.str("filename").ifBlank { "attachment" }, it.str("type"), part = it.str("part"),
                size = if (it.has("size") && !it.isNull("size")) it.optLong("size").takeIf { value -> value >= 0 } else null)
        },
        // Unmarked signatures remain in the original HTML. Never append a second copy.
        signature = if (draft) !draftSignature.isNullOrBlank() else false,
        editedSignature = draftSignature?.takeIf { it.isNotBlank() },
        reply = if (reply) ReplyContext(primary.asField(), extras.asField(), mode == "replyAll") else null
    )
    if (draft || sender == null) return base
    val opened = openAutoRecipients(RecipientFieldInput(base.to, base.cc, base.bcc), autoListsOf(sender.account), sender.id)
    return base.copy(
        sender = sender,
        to = opened.fields.to, cc = opened.fields.cc, bcc = opened.fields.bcc,
        auto = opened.auto, autoCc = opened.auto.lists.cc, autoBcc = opened.auto.lists.bcc,
        signature = sender.account.optBoolean("signature_enabled", true)
    )
}

data class MailFile(val name: String, val mime: String, val uri: Uri? = null, val part: String = "",
                    val originalId: String = "", val scheduledIndex: Int? = null, val size: Long? = null,
                    val data: String? = null)

internal fun ContentResolver.mailFile(uri: Uri): MailFile {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT) { tr("지원하지 않는 파일 경로입니다.") }
    var size: Long? = null
    val name = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
        if (it.moveToFirst()) {
            val sizeIndex = it.getColumnIndex(OpenableColumns.SIZE)
            if (sizeIndex >= 0 && !it.isNull(sizeIndex)) size = it.getLong(sizeIndex)
            it.getString(0)
        } else null
    }
    require(!name.isNullOrBlank() && name.length <= 200 && name.none { it < ' ' || it == '/' || it == '\\' }) {
        tr("첨부파일 이름을 확인하세요.")
    }
    return MailFile(name, getType(uri).orEmpty(), uri, size = size)
}

// Remote parts can be forwarded directly until an autosave replaces the old draft. Cache the
// downloaded data on this editing session so a later save/send never reads a deleted IMAP part.
internal suspend fun MailForm.attach(
    payload: JSONObject, save: Boolean, api: MailApi, resolver: ContentResolver,
    seed: ComposeSeed, draftParts: MutableMap<String, String>
) = withContext(Dispatchers.IO) {
    val messageId = seed.message?.id.orEmpty()
    val uploads = JSONArray()
    val forwarded = JSONArray()
    val whole = JSONArray()
    val keep = JSONArray()
    var remaining = (if (save) 15 else 25) * 1024 * 1024
    require(files.size <= if (save) 5 else 220) { tr("임시 메일은 파일을 5개까지 첨부할 수 있습니다.") }
    for (file in files) {
        if (!save && file.uri == null && file.data == null && file.part !in draftParts) {
            when {
                file.originalId.isNotEmpty() -> whole.put(file.originalId)
                file.scheduledIndex != null -> keep.put(file.scheduledIndex)
                file.part.isNotEmpty() -> forwarded.put(json("messageId" to messageId, "part" to file.part))
                else -> error(tr("파일을 읽을 수 없습니다. {1}", file.name))
            }
            continue
        }
        val encoded = file.data?.also {
            val decoded = java.util.Base64.getDecoder().decode(it).size
            remaining -= decoded
            require(remaining >= 0) { tr("첨부파일 크기가 제한을 초과했습니다.") }
        } ?: draftParts[file.part]?.also {
            remaining -= it.length * 3 / 4 - it.takeLast(2).count { c -> c == '=' }
            require(remaining >= 0) { tr("첨부파일 크기가 제한을 초과했습니다.") }
        } ?: run {
            val bytes = ByteArrayOutputStream()
            Base64OutputStream(bytes, Base64.NO_WRAP).use { encoder ->
                val limited = object : OutputStream() {
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()))
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        require(len <= remaining) { tr("임시 메일은 15MB, 보낼 메일은 25MB까지 첨부할 수 있습니다.") }
                        encoder.write(b, off, len)
                        remaining -= len
                    }
                }
                when {
                    file.uri != null -> checkNotNull(resolver.openInputStream(file.uri)) {
                        tr("파일을 열 수 없습니다.")
                    }.use { it.copyTo(limited) }
                    file.originalId.isNotEmpty() -> api.download("/mail/messages/${encode(file.originalId)}/raw.eml", limited)
                    file.scheduledIndex != null -> api.download("/mail/scheduled/${encode(messageId)}/attachments/${file.scheduledIndex}", limited)
                    else -> api.download("/mail/messages/${encode(messageId)}/attachments/${encode(file.part)}", limited)
                }
            }
            require(bytes.size() > 0) { tr("빈 파일은 첨부할 수 없습니다. {1}", file.name) }
            bytes.toString("US-ASCII").also {
                if (seed.mode == "draft" && file.part.isNotEmpty()) draftParts[file.part] = it
            }
        }
        val item = json("filename" to file.name, "contentType" to file.mime.ifBlank { "application/octet-stream" })
        item.put(if (save) "contentBase64" else "content", encoded)
        if (!save) item.put("encoding", "base64")
        uploads.put(item)
    }
    if (uploads.length() > 0) payload.put("attachments", uploads)
    if (forwarded.length() > 0) payload.put("forwardedAttachments", forwarded)
    if (whole.length() > 0) payload.put("forwardedMessages", whole)
    if (seed.mode == "scheduled" && !save) payload.put("keepAttachments", keep)
}

suspend fun openReplyDraft(api: MailApi, row: JSONObject, threaded: Boolean = false): ComposeSeed? {
    if (api.demo || !row.str("folder").equals("INBOX", true)) return null
    val path = "/mail/messages/${encode(row.id)}/reply-draft?open=true&threaded=$threaded&accountId=${encode(row.str("account_id"))}"
    val result = api.request("GET", path) as JSONObject
    val draft = result.optJSONObject("draft") ?: return null
    require(draft.optBoolean("attachments_complete")) { tr("첨부파일을 확인할 수 없습니다. 임시보관함에서 열어 주세요.") }
    return ComposeSeed("draft", draft, result.getJSONObject("body"), accountId = draft.str("account_id"))
}

private val attachmentWords = Regex(
    """첨부|동봉|별첨|附件|添付|прикреп|вложени|załącz|příloh|přilož|\b(attach(ment|ed|ing|ments)?|enclosed|see attached|find attached|please find|an(hang|bei|gehängt)|anlage|pièces? jointes?|ci-joint|adjunt\p{L}*|anex\p{L}*|allegat\p{L}*)\b""",
    RegexOption.IGNORE_CASE
)

internal fun mentionsAttachment(text: String) = attachmentWords.containsMatchIn(text)

internal fun ComposerSession.autosaveDue(now: Long = System.nanoTime(), minimizing: Boolean = false): Boolean {
    if (busy || discarding || autosaving || uncertainSave || !dirty || form.sender == null || completed.isNotEmpty()) return false
    if (form.document.needsReview) return false
    val sinceSave = (now - lastSaveAt) / 1_000_000
    val sinceEdit = (now - lastEditAt) / 1_000_000
    return minimizing || sinceSave >= 30000 || sinceSave >= 15000 && sinceEdit >= 5000
}

internal suspend fun ComposerSession.saveDraft(
    seed: ComposeSeed, api: MailApi, resolver: ContentResolver, snapshot: MailForm,
    includeAttachments: Boolean = false,
    scheduledToken: String = seed.message?.takeIf { seed.mode == "scheduled" }?.str("editToken").orEmpty(),
    plaintext: Boolean = false
): JSONObject {
    if (!includeAttachments && (draftOverwriteBlocked(seed, snapshot) ||
            (seed.mode != "scheduled" && saved.files.isNotEmpty() && snapshot.files.isNotEmpty()))) {
        error(tr("첨부파일이 있는 기존 임시 메일은 본문만 저장할 수 없습니다. 첨부를 포함해 저장하거나 첨부를 해제하세요."))
    }
    val data = withContext(Dispatchers.Default) { snapshot.payload(seed, true, savedCopy, plaintext) }
    if (includeAttachments) snapshot.attach(data, true, api, resolver, seed, draftParts)
    val scheduled = seed.message?.takeIf { seed.mode == "scheduled" }
    if (scheduled != null) data.put("fromScheduled", json("id" to scheduled.id, "editToken" to scheduledToken))
    val response = try {
        api.request("POST", "/mail/draft", data) as JSONObject
    } catch (ex: Exception) {
        if (ex !is ApiError || ex.status >= 500) uncertainSave = true
        throw ex
    }
    val uid = response.optLong("uid")
    val folder = response.str("folder")
    uncertainSave = uid <= 0 || folder.isBlank()
    if (uncertainSave) {
        savedCopy = null
        error(tr("저장된 임시 메일의 위치를 확인하지 못했습니다. 임시보관함을 확인하세요."))
    }
    savedCopy = json("uid" to uid, "folder" to folder, "account_id" to data.str("accountId"))
    saved = if (includeAttachments) snapshot else snapshot.copy(files = emptyList())
    lastSaveAt = System.nanoTime()
    if (scheduled != null && !response.optBoolean("scheduledRemoved")) {
        deliveryWarning = tr("임시 메일을 저장했지만 기존 예약이 남아 있습니다. 예약 메일함에서 확인하세요.")
    }
    return response
}
