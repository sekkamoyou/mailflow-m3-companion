package dev.mailflow.m3

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

// Composer-facing helpers for scheduled send (#543, design 2.2 and 2.3): the edit hold and its
// lease, the composer's data for a scheduled message, the create key, undo of a new schedule and
// undo of Send now.

internal data class ScheduledComposeMeta(
    val isReply: Boolean = false,
    val isReplyAll: Boolean = false,
    val isForward: Boolean = false,
    val threadId: String = "",
    val originalFrom: String = "",
    val allRecipients: List<String> = emptyList()
)

internal fun escapeScheduledPlain(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private fun JSONObject.stringList(key: String): List<String> {
    val value = opt(key) ?: return emptyList()
    if (value is JSONArray) return (0 until value.length()).mapNotNull { value.optString(it).takeIf(String::isNotBlank) }
    if (value is String && value.isNotBlank()) return listOf(value)
    return emptyList()
}

internal fun scheduledComposeMeta(row: JSONObject): ScheduledComposeMeta {
    val compose = row.optJSONObject("spec")?.optJSONObject("compose") ?: return ScheduledComposeMeta()
    return ScheduledComposeMeta(
        isReply = compose.optBoolean("isReply"),
        isReplyAll = compose.optBoolean("isReplyAll"),
        isForward = compose.optBoolean("isForward"),
        threadId = compose.str("threadId"),
        originalFrom = compose.str("originalFrom"),
        allRecipients = compose.stringList("allRecipients")
    )
}

internal fun scheduledComposeContextJson(meta: ScheduledComposeMeta): JSONObject? {
    val context = JSONObject()
    if (meta.isReply) context.put("isReply", true)
    if (meta.isReplyAll) context.put("isReplyAll", true)
    if (meta.isForward) context.put("isForward", true)
    if (meta.threadId.isNotBlank()) context.put("threadId", meta.threadId)
    if (meta.originalFrom.isNotBlank()) context.put("originalFrom", meta.originalFrom)
    if (meta.allRecipients.isNotEmpty()) context.put("allRecipients", JSONArray(meta.allRecipients))
    return context.takeIf { it.length() > 0 }
}

internal fun scheduledComposeMode(row: JSONObject): String {
    val meta = scheduledComposeMeta(row)
    return when {
        meta.isForward -> "forward"
        meta.isReply && meta.isReplyAll -> "replyAll"
        meta.isReply -> "reply"
        else -> "scheduled"
    }
}

internal fun scheduledReplyAllRecipients(row: JSONObject): List<String> = scheduledComposeMeta(row).allRecipients

// What the scheduled message was when its composer first made it, for a new create or a reply:
// hooks in ComposerModel/Composer pass this in the create/update payload's `compose` field.
// Reply-all candidates come from the same resolver as the composer, so own addresses and the
// reply target are not later added to Cc when a scheduled reply is switched to Reply All.
internal fun scheduledComposeContextFor(
    mode: String,
    source: JSONObject?,
    account: JSONObject? = null,
    folders: Map<String, List<JSONObject>> = emptyMap()
): JSONObject? {
    if (mode == "forward") return JSONObject().put("isForward", true)
    if (!mode.startsWith("reply")) return null
    val ctx = JSONObject().put("isReply", true)
    if (mode == "replyAll") ctx.put("isReplyAll", true)
    if (source != null) {
        val threadId = source.str("thread_id")
        if (threadId.isNotBlank()) ctx.put("threadId", threadId)
        val recipients = resolveReplyRecipients(source, account, folders)
        val originalFrom = recipients.originalFrom.joinToString(", ")
        if (originalFrom.isNotBlank()) ctx.put("originalFrom", originalFrom)
        if (recipients.allRecipients.isNotEmpty()) ctx.put("allRecipients", JSONArray(recipients.allRecipients))
    }
    return ctx
}

// The composer's data for editing a message, from GET /api/mail/scheduled/:id: the spec's fields
// as a reopened message has them, what the composer was (spec.compose), and `scheduled`.
internal fun composeDataFromScheduled(detail: JSONObject): JSONObject {
    val spec = detail.optJSONObject("spec") ?: JSONObject()
    val data = JSONObject()
    val compose = spec.optJSONObject("compose")
    if (compose != null) {
        for (key in listOf("isReply", "isReplyAll", "isForward", "threadId", "originalFrom", "allRecipients")) {
            if (compose.has(key) && !compose.isNull(key)) data.put(key, compose.get(key))
        }
    }
    data.put("accountId", detail.str("accountId"))
    if (spec.str("aliasId").isNotBlank()) data.put("aliasId", spec.str("aliasId"))
    data.put("to", spec.optJSONArray("to") ?: JSONArray())
    data.put("cc", spec.optJSONArray("cc") ?: JSONArray())
    data.put("bcc", spec.optJSONArray("bcc") ?: JSONArray())
    data.put("subject", spec.str("subject"))
    data.put("body", spec.str("body"))
    if (spec.str("quotedBody").isNotBlank()) data.put("quotedBody", spec.str("quotedBody"))
    if (spec.str("quotedBodyHtml").isNotBlank()) data.put("quotedBodyHtml", spec.str("quotedBodyHtml"))
    val signature = spec.str("signature")
    data.put("signature", if (spec.optBoolean("plaintextEmail")) escapeScheduledPlain(signature) else signature)
    if (spec.str("priority").isNotBlank() && spec.str("priority") != "normal") data.put("priority", spec.str("priority"))
    if (spec.str("inReplyTo").isNotBlank()) data.put("inReplyTo", spec.str("inReplyTo"))
    if (spec.str("references").isNotBlank()) data.put("references", spec.str("references"))
    val attachments = JSONArray()
    detail.optJSONArray("attachments")?.objects()?.forEach { file ->
        attachments.put(json(
            "index" to file.optInt("index", -1), "filename" to file.str("filename"),
            "size" to file.optLong("size"), "contentType" to file.str("contentType"), "kind" to file.str("kind")
        ))
    }
    data.put("scheduled", json(
        "id" to detail.str("id"), "version" to detail.optInt("version"),
        "sendAt" to detail.str("sendAt"), "timeZone" to if (detail.isNull("timeZone")) JSONObject.NULL else detail.str("timeZone").ifBlank { null },
        "attachments" to attachments
    ))
    return data
}

// Drafts carry at most 5 attachments and 15 MB; a scheduled message moved to Drafts is held to
// that limit (SC-052), since Drafts keep attachments in the message itself.
internal const val SCHEDULED_DRAFT_MAX_FILES = 5
internal const val SCHEDULED_DRAFT_MAX_BYTES = 15L * 1024 * 1024

internal fun scheduledDraftAttachmentProblem(fileCount: Int, totalBytes: Long): String? = when {
    fileCount > SCHEDULED_DRAFT_MAX_FILES -> tr("임시 메일은 파일을 5개까지 첨부할 수 있습니다.")
    totalBytes > SCHEDULED_DRAFT_MAX_BYTES -> tr("임시 메일은 15MB, 보낼 메일은 25MB까지 첨부할 수 있습니다.")
    else -> null
}

internal data class ScheduledHoldStart(
    val ok: Boolean,
    val version: Int? = null,
    val statusBefore: String? = null,
    val stale: Boolean = false,
    val closed: Boolean = false,
    val error: Throwable? = null
)

// The edit hold of one scheduled message while the composer has it open (mirrors
// createEditHold in utils/scheduledCompose.js): start() takes/renews the hold or takes it over,
// renew()/check() renew it and notice a takeover, delete or send elsewhere, handBack() releases
// and waits for the server, release() gives it back without waiting, settle() ends it after a
// save/unschedule.
internal class ScheduledEditHold(
    private val id: String,
    private val version: Int,
    initialToken: String? = null,
    private val api: MailApi,
    private val isDue: () -> Boolean = { false },
    private val onLost: (Throwable) -> Unit = {}
) {
    private val path = "/mail/scheduled/${encode(id)}"
    private val mutex = Mutex()
    private var token: String? = initialToken
    private var state = "starting"
    private var before: String? = null
    private var closing = false
    private var releasingPaused = false
    private var finalSent = false

    // Hold requests and the scheduled save they protect share one lock: a check triggered by a
    // websocket event cannot overlap a save or renew, and a cancelled check cannot leave one behind.
    suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }

    fun token(): String? = token
    fun isHeld(): Boolean = state == "held"
    fun statusBefore(): String? = before

    private fun conflictError(): ApiError =
        ApiError(409, json("error" to "This message was changed elsewhere. Open it again.", "code" to "version_conflict"))

    private suspend fun lose(error: Throwable, release: Boolean) {
        if (state != "held" && state != "starting") return
        state = "lost"
        if (release) {
            val held = token
            if (held != null) {
                val keepPaused = before == "scheduled" && isDue()
                withContext(NonCancellable) {
                    runCatching {
                        api.request("POST", "$path/release", if (keepPaused) json("editToken" to held, "keepPaused" to true)
                        else json("editToken" to held))
                    }
                }
            }
        }
        onLost(error)
    }

    suspend fun start(takeover: Boolean = false): ScheduledHoldStart =
        mutex.withLock { startLocked(takeover) }

    private suspend fun startLocked(takeover: Boolean): ScheduledHoldStart {
        if (state == "lost") state = "starting"
        val body = when {
            takeover -> json("takeover" to true)
            token != null -> json("editToken" to token)
            else -> JSONObject()
        }
        return try {
            val r = api.request("POST", "$path/hold", body) as JSONObject
            val nextToken = r.str("editToken")
            token = nextToken
            before = r.str("statusBefore").ifBlank { null }
            if (state == "done") {
                withContext(NonCancellable) {
                    runCatching { api.request("POST", "$path/release", json("editToken" to nextToken)) }
                }
                return ScheduledHoldStart(false, closed = true)
            }
            val actualVersion = r.optInt("version", -1)
            if (actualVersion != version) {
                state = "held"
                val error = conflictError()
                lose(error, release = true)
                return ScheduledHoldStart(false, stale = true, error = error)
            }
            state = "held"
            ScheduledHoldStart(true, actualVersion, before)
        } catch (e: CancellationException) {
            if (state != "done") state = "lost"
            throw e
        } catch (e: Exception) {
            if (state != "done") state = "lost"
            ScheduledHoldStart(false, error = e)
        }
    }

    // Renews now; returns whether the hold is still ours. Offline or server errors keep the lease
    // (25 more minutes) so a later renewal can try again; a 404/409 or a newer version loses it.
    suspend fun renew(): Boolean = mutex.withLock { renewLocked() }

    private suspend fun renewLocked(): Boolean {
        if (state != "held") return false
        val current = token ?: return false
        return try {
            val r = api.request("POST", "$path/hold", json("editToken" to current)) as JSONObject
            if (state != "held") return false
            if (r.optInt("version", -1) != version) {
                lose(conflictError(), release = true)
                false
            } else true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (state != "held") return false
            val failure = scheduledApiFailure(e)
            if (failure != null && failure.status in setOf(404, 409)) {
                val details = if (e is ApiError) JSONObject(e.details.toString()) else JSONObject()
                if (details.str("code").isBlank()) details.put("code", "hold_lost")
                if (!details.has("status") && failure.state.isNotBlank()) details.put("status", failure.state)
                lose(ApiError(failure.status, details), release = false)
                false
            } else true
        }
    }

    suspend fun check(): Boolean = renew()

    fun markLost() {
        if (state == "held") state = "lost"
    }

    fun settle() {
        state = "done"
    }

    // Releases and waits for the server. Only a release the server accepted ends the hold: a
    // failure on the way leaves it held so the user can try again; a 404/409 means it was gone.
    suspend fun handBack(keepPaused: Boolean = false) =
        mutex.withLock { handBackLocked(keepPaused) }

    private suspend fun handBackLocked(keepPaused: Boolean) {
        if (state != "held") throw ApiError(409, json("error" to "hold_lost", "code" to "hold_lost"))
        val current = token ?: throw ApiError(409, json("error" to "hold_lost", "code" to "hold_lost"))
        state = "releasing"
        releasingPaused = keepPaused
        try {
            api.request("POST", "$path/release",
                if (keepPaused) json("editToken" to current, "keepPaused" to true) else json("editToken" to current))
            state = "done"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failure = scheduledApiFailure(e)
            if (failure != null && failure.status in setOf(404, 409)) state = "lost"
            else if (state == "releasing" && !closing) state = "held"
            else {
                state = "done"
                val paused = keepPaused || (before == "scheduled" && isDue())
                finalRelease(current, paused)
            }
            throw e
        }
    }

    private suspend fun finalRelease(releaseToken: String, paused: Boolean) {
        if (finalSent) return
        finalSent = true
        withContext(NonCancellable) {
            runCatching {
                api.request("POST", "$path/release",
                    if (paused) json("editToken" to releaseToken, "keepPaused" to true) else json("editToken" to releaseToken))
            }
        }
    }

    suspend fun release(unloading: Boolean = false) =
        mutex.withLock { releaseLocked(unloading) }

    private suspend fun releaseLocked(unloading: Boolean) {
        if (state == "releasing") {
            closing = true
            val held = token
            if (unloading && held != null) {
                val paused = releasingPaused || (before == "scheduled" && isDue())
                finalRelease(held, paused)
            }
            return
        }
        val held = state == "held"
        state = "done"
        val current = token
        if (!held || current == null) return
        val due = before == "scheduled" && isDue()
        // A scheduled message that fell due while open must never be released as scheduled on
        // unload: it would go out unconfirmed. Without an explicit paused hand-back, leave the
        // hold to lapse (the server pauses it as edit_abandoned), as the web composer does.
        if (unloading && due && !releasingPaused) return
        val keepPaused = unloading && (releasingPaused || due)
        withContext(NonCancellable) {
            runCatching {
                api.request("POST", "$path/release",
                    if (keepPaused) json("editToken" to current, "keepPaused" to true)
                    else json("editToken" to current))
            }
        }
    }
}

internal data class ScheduledUndoResult(
    val restored: Boolean,
    val cancelled: Boolean,
    val seed: ComposeSeed? = null,
    val message: String? = null
)

// Undo of a new schedule (design 2.2), mirroring utils/scheduledCompose.js undoSchedule: cancel
// the message, then reopen the original form and files as an ordinary unsaved draft. Never
// restore or hold the server row: it stays cancelled, so nothing can still send after close or
// expiry. The whole sequence is tried once more on a non-refusal failure (the cancel is skipped
// once it succeeded, as the web does), while a 409/404 refusal is not retried.
// Attachment bytes are copied out of the cancelled scheduled message before reopening; if any
// cannot be recovered the row stays cancelled and the caller shows the error instead of opening
// a composer that could send an incomplete message.
internal suspend fun undoScheduledCreation(
    api: MailApi,
    id: String,
    restore: ComposeRestore? = null,
    reopen: (ComposeSeed) -> Unit = {}
): ScheduledUndoResult {
    if (restore == null) {
        return ScheduledUndoResult(false, false,
            message = tr("실행 취소할 내용을 찾지 못했습니다. 예약됨에서 확인하세요."))
    }
    val path = "/mail/scheduled/${encode(id)}"
    var cancelled = false
    var lastError: Throwable? = null
    var stage = "cancel"
    for (attempt in 0 until 2) {
        try {
            if (!cancelled) {
                stage = "cancel"
                api.request("POST", "$path/cancel")
                cancelled = true
            }
            stage = "attachments"
            val files = if (restore.form.files.isEmpty()) emptyList()
            else recoverScheduledAttachments(api, path, restore.form.files.size)
            stage = "reopen"
            val seed = restore.restoredSeed(files)
            reopen(seed)
            return ScheduledUndoResult(true, true, seed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = e
            val failure = scheduledApiFailure(e)
            if (failure != null && failure.status in setOf(409, 404)) break
        }
    }
    if (!cancelled) {
        val failure = lastError?.let { scheduledApiFailure(it) }
        val message = if (failure != null && failure.status in setOf(409, 404)) {
            tr("예약을 취소하지 못했습니다")
        } else tr("실행 취소하지 못했습니다. 예약됨에서 여세요.")
        return ScheduledUndoResult(false, false, message = message)
    }
    val message = when (stage) {
        "attachments" -> tr("예약은 취소했지만 첨부파일을 모두 복구하지 못했습니다. 예약됨에서 확인하세요.")
        "reopen" -> tr("임시로 다시 열지 못했습니다. 예약됨에서 확인하세요.")
        else -> tr("예약은 취소했지만 다시 열지 못했습니다. 예약됨에서 확인하세요.")
    }
    return ScheduledUndoResult(false, true, message = message)
}

// Existing composer attachment limit for a send (25 MB, at most 220 files). Undo downloads the
// stored bytes back into the reopened composer under the same bounds so a corrupt or hostile
// attachment list cannot allocate unbounded memory.
private const val UNDO_ATTACHMENT_MAX_BYTES = 25 * 1024 * 1024
private const val UNDO_ATTACHMENT_MAX_FILES = 220

// The scheduled message's stored attachments, read while the cancelled row is still restorable,
// as self-contained base64 MailFiles so future sends/saves never touch the scheduled row again.
// The server metadata keys are index, filename, contentType, size (as attachmentMetas returns).
private suspend fun recoverScheduledAttachments(
    api: MailApi, basePath: String, expected: Int
): List<MailFile> {
    if (expected > UNDO_ATTACHMENT_MAX_FILES) throw IllegalStateException("too many attachments")
    val detail = api.request("GET", basePath) as? JSONObject
        ?: throw IllegalStateException("scheduled detail missing")
    val metas = detail.optJSONArray("attachments")?.objects().orEmpty()
        .sortedBy { it.optInt("index", -1) }
    val indices = metas.map { it.optInt("index", -1) }
    if (indices != (0 until expected).toList()) throw IllegalStateException("attachment list mismatch")
    var remaining = UNDO_ATTACHMENT_MAX_BYTES
    return metas.map { meta ->
        val index = meta.optInt("index", -1)
        val name = meta.str("filename").ifBlank { "attachment-$index" }
        if (name.length > 200 || name.any { it < ' ' || it == '/' || it == '\\' }) {
            throw IllegalStateException("invalid attachment name")
        }
        val declared = if (meta.has("size") && !meta.isNull("size")) meta.optLong("size") else null
        if (declared != null && (declared < 0 || declared > remaining || declared > UNDO_ATTACHMENT_MAX_BYTES)) {
            throw IllegalStateException("attachment too large")
        }
        val limit = minOf(declared?.coerceAtMost(remaining.toLong())?.toInt() ?: remaining, remaining)
        val bytes = attachmentBytes(api, "$basePath/attachments/$index", limit)
        if (declared != null && declared != bytes.size.toLong()) {
            throw IllegalStateException("attachment size mismatch")
        }
        remaining -= bytes.size
        require(remaining >= 0) { "attachment total too large" }
        // Zero-byte attachments are valid on the server; keep them as empty base64 data.
        MailFile(
            name = name,
            mime = meta.str("contentType").ifBlank { "application/octet-stream" },
            size = bytes.size.toLong(),
            data = java.util.Base64.getEncoder().encodeToString(bytes)
        )
    }
}

internal data class ScheduledSendNowUndoResult(val ok: Boolean, val title: String, val body: String)

// Undo of Send now: the server puts back what Send now replaced, pauses a now-due message instead
// of sending it at once, and refuses once its window passed or another window holds it.
internal suspend fun undoScheduledSendNow(
    api: MailApi,
    id: String,
    undoToken: String,
    subject: String,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault()
): ScheduledSendNowUndoResult {
    val path = "/mail/scheduled/${encode(id)}/send-now/undo"
    return try {
        val result = api.request("POST", path, json("undoToken" to undoToken)) as JSONObject
        val status = result.str("status")
        val pauseReason = result.str("pauseReason")
        val title = when {
            status == "paused" && pauseReason == "user" -> tr("일시 중지했습니다. 보낼 때 예약됨에서 다시 시작하세요.")
            status == "scheduled" -> tr("{1}에 예약됨", formatSendAt(result.str("sendAt"), zone, now = now))
            else -> tr("보내지 않았습니다. 예약됨에 그대로 돌아왔습니다.")
        }
        ScheduledSendNowUndoResult(true, title, subject)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val failure = scheduledApiFailure(e)
        val body = when (failure?.code) {
            "held_elsewhere" -> tr("이 메시지는 다른 창에서 열려 있습니다.")
            "undo_expired" -> tr("실행 취소하기에 너무 늦었습니다. 메시지가 나가는 중입니다.")
            else -> scheduledActionErrorText(e, now, zone)
        }
        ScheduledSendNowUndoResult(false, tr("지금 보내기를 취소하지 못했습니다"), body)
    }
}
