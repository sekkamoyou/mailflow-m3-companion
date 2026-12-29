package dev.mailflow.m3

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

private fun scheduledEmails(spec: JSONObject, key: String): String {
    val items = spec.optJSONArray(key) ?: JSONArray()
    val emails = items.addresses()
    require(emails.size == items.length() && emails.all { recipientEmail(it) != null }) {
        tr("예약 메일의 주소를 읽지 못했습니다. 웹에서 수신자를 확인하세요.")
    }
    return emails.joinToString(", ")
}

internal fun scheduledForm(row: JSONObject, options: List<Sender>): MailForm {
    val spec = row.getJSONObject("spec")
    val sender = options.find { it.id == row.str("accountId") && it.aliasId == spec.str("aliasId") }
    val files = row.getJSONArray("attachments").objects()
    require(files.size == row.getJSONObject("summary").getInt("attachmentCount")) {
        tr("예약 메일의 첨부파일을 모두 확인할 수 없습니다.")
    }
    val quoteText = spec.str("quotedBody")
    val quoteHtml = spec.str("quotedBodyHtml")
    val rawSignature = spec.str("signature")
    // A plain-text signature is kept as text on the server; the composer reads the field as HTML.
    val shownSignature = if (spec.optBoolean("plaintextEmail")) escapeScheduledPlain(rawSignature) else rawSignature
    return MailForm(
        sender = sender,
        to = scheduledEmails(spec, "to"),
        cc = scheduledEmails(spec, "cc"),
        bcc = scheduledEmails(spec, "bcc"),
        subject = spec.str("subject"),
        document = if (spec.optBoolean("bodyIsHtml")) MailDocument.fromHtml(spec.str("body")) else MailDocument(spec.str("body")),
        files = files.map { file ->
            val size = if (file.has("size") && !file.isNull("size")) file.optLong("size") else null
            MailFile(file.getString("filename"), file.str("contentType"),
                scheduledIndex = file.getInt("index"), size = size)
        },
        priority = spec.str("priority").ifBlank { "normal" },
        signature = rawSignature.isNotBlank(),
        editedSignature = shownSignature.takeIf { rawSignature.isNotBlank() },
        quote = if (quoteHtml.isEmpty() && quoteText.isEmpty()) null
            else MailQuote(quoteText, if (quoteHtml.isNotEmpty()) composeDom(quoteHtml).html()
                else htmlText(quoteText).replace("\n", "<br>"))
    )
}

internal val JSONObject.schedulePath: String get() = "/mail/scheduled/${encode(id)}"

internal suspend fun holdSchedule(api: MailApi, id: String, takeover: Boolean): ComposeSeed {
    val path = "/mail/scheduled/${encode(id)}"
    val hold = api.request("POST", "$path/hold", if (takeover) json("takeover" to true) else JSONObject()) as JSONObject
    val token = hold.getString("editToken")
    try {
        val row = api.request("GET", path) as JSONObject
        check(row.getInt("version") == hold.getInt("version") && row.str("status") == "editing") {
            tr("예약 내용이 변경되었습니다. 다시 여세요.")
        }
        row.put("editToken", token)
        row.put("statusBefore", hold.str("statusBefore"))
        // The composer keeps the original reply/forward context when it updates this hold.
        row.optJSONObject("spec")?.optJSONObject("compose")?.let { compose ->
            if (row.optJSONObject("compose") == null) row.put("compose", JSONObject(compose.toString()))
        }
        return ComposeSeed(mode = "scheduled", message = row, accountId = row.str("accountId"))
    } catch (e: Exception) {
        withContext(NonCancellable) {
            runCatching { api.request("POST", "$path/release", json("editToken" to token)) }
        }
        throw e
    }
}

internal fun needsSendConfirmation(row: JSONObject): Boolean = scheduledConfirmationFor(row) != null

internal fun scheduleWarning(row: JSONObject): String = when (scheduledConfirmationFor(row)) {
    ScheduleConfirmKind.UNCERTAIN ->
        tr("이미 전달되었을 수 있습니다. 중복 전송을 막으려면 먼저 보낸편지함을 확인하세요.")
    ScheduleConfirmKind.RESTORED ->
        tr("백업에서 복원한 메일입니다. 기존 서버가 이미 보냈거나 다시 보낼 수 있습니다.")
    null -> ""
}

internal fun editedSchedulePayload(row: JSONObject, data: JSONObject, time: Instant?, confirmed: Boolean): JSONObject {
    require(!needsSendConfirmation(row) || confirmed) { tr("중복 전송 가능성을 먼저 확인하세요.") }
    data.put("version", row.getInt("version")).put("editToken", row.getString("editToken"))
        .put("timeZone", ZoneId.systemDefault().id)
    if (time == null) {
        data.put("sendNow", true)
        data.remove("sendAt")
    } else {
        val now = Instant.now()
        val problem = scheduleTimeProblem(time, now)
        require(problem == null) { sendTimeProblemText(problem ?: SendTimeProblem.INVALID) }
        data.remove("sendNow")
        data.put("sendAt", time.toString())
    }
    if (confirmed) data.put("confirm", true)
    // Keep what the message originally was (reply / reply all / forward and its context), so
    // reopening it after this save still has the original kind and reply-all candidates.
    if (!data.has("compose")) {
        val compose = row.optJSONObject("spec")?.optJSONObject("compose")
            ?: row.optJSONObject("compose")
        if (compose != null) data.put("compose", JSONObject(compose.toString()))
    }
    return data
}

internal suspend fun releaseSchedule(api: MailApi, row: JSONObject) = releaseSchedule(api, row, null)

// keepPaused null picks the safe default: a message that was scheduled and has fallen due (or is
// within a minute) is paused instead of being released to go out unconfirmed.
internal suspend fun releaseSchedule(api: MailApi, row: JSONObject, keepPaused: Boolean?) {
    val paused = keepPaused ?: scheduledHoldDue(row)
    api.request("POST", "${row.schedulePath}/release",
        if (paused) json("editToken" to row.str("editToken"), "keepPaused" to true)
        else json("editToken" to row.str("editToken")))
}

internal fun scheduledComposeContext(
    meta: ScheduledComposeMeta
): JSONObject? = scheduledComposeContextJson(meta)

internal fun scheduledReplyAllCandidates(row: JSONObject): List<String> = scheduledReplyAllRecipients(row)

internal fun scheduledCreatePayloadWithContext(
    data: JSONObject, sendAt: Instant, clientKey: String, meta: ScheduledComposeMeta,
    zone: ZoneId = ZoneId.systemDefault()
): JSONObject {
    data.put("clientKey", clientKey).put("sendAt", sendAt.toString()).put("timeZone", zone.id)
    scheduledComposeContextJson(meta)?.let { data.put("compose", it) }
    return data
}

internal fun scheduledDraftUnschedulePayload(base: JSONObject, id: String, editToken: String): JSONObject =
    base.put("fromScheduled", json("id" to id, "editToken" to editToken))
