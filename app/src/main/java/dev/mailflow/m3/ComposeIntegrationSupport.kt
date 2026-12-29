package dev.mailflow.m3

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

// Composer Stage 2 integration helpers shared by the composer screen and unit tests.

internal fun addMailFiles(existing: List<MailFile>, added: List<MailFile>): List<MailFile> {
    val names = existing.map { it.name }.toMutableSet()
    val result = existing.toMutableList()
    for (file in added) {
        if (!names.add(file.name)) continue
        result.add(file)
    }
    return result
}

private val writtenQuoteHeaders = listOf(
    Regex("""^On .+ wrote:\s*$"""),
    Regex("""^-{2,}\s*Forwarded message\s*-{2,}\s*$""", RegexOption.IGNORE_CASE),
    Regex("""^-{2,}\s*Original Message\s*-{2,}\s*$""", RegexOption.IGNORE_CASE)
)

// The sender's own words, without quoted mail; stays in step with utils/attachmentReminder.js.
internal fun writtenText(text: String): String {
    val kept = mutableListOf<String>()
    for (line in text.split('\n')) {
        val trimmed = line.trim()
        if (writtenQuoteHeaders.any { it.matches(trimmed) }) break
        if (trimmed.startsWith(">")) continue
        kept.add(line)
    }
    return kept.joinToString("\n")
}

internal fun writtenMailText(form: MailForm): String = writtenText(form.text)

internal fun attachmentReminderNeeded(form: MailForm): Boolean =
    form.files.isEmpty() && mentionsAttachment(writtenMailText(form))

internal fun savedDraftDeletePath(pointer: JSONObject): String? {
    val uid = pointer.optLong("uid")
    val folder = pointer.str("folder")
    val account = pointer.str("account_id")
    if (uid <= 0 || folder.isBlank() || account.isBlank()) return null
    return "/mail/draft/$uid?accountId=${encode(account)}&folder=${encode(folder)}"
}

// Deleting a draft removes the server copy; callers keep the composer open on failure.
internal suspend fun deleteSavedDraft(api: MailApi, pointer: JSONObject): Boolean {
    val path = savedDraftDeletePath(pointer) ?: return false
    api.request("DELETE", path)
    return true
}

internal data class ScheduledCreationNotice(
    val id: String,
    val sendAt: Instant,
    val title: String,
    val body: String,
    val expiresAt: Long,
    val restore: ComposeRestore? = null
) {
    fun undoAvailable(now: Long = System.currentTimeMillis()): Boolean = now < expiresAt
    fun secondsLeft(now: Long = System.currentTimeMillis()): Int =
        if (!undoAvailable(now)) 0 else ((expiresAt - now + 999) / 1000).toInt()
}

internal fun scheduledCreationTitle(
    sendAt: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = AppLanguage.locale,
    now: Instant = Instant.now(),
    clock: String = ""
): String = tr("{1}에 예약됨", formatSendAt(sendAt, zone, locale, now, clock))

internal fun scheduledCreationBody(subject: String): String = subject.ifBlank { tr("(제목 없음)") }

internal fun scheduledCreationNotice(
    id: String,
    sendAt: Instant,
    subject: String,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = AppLanguage.locale,
    clock: String = "",
    restore: ComposeRestore? = null
): ScheduledCreationNotice = ScheduledCreationNotice(
    id = id,
    sendAt = sendAt,
    title = scheduledCreationTitle(sendAt, zone, locale, now, clock),
    body = scheduledCreationBody(subject),
    expiresAt = now.toEpochMilli() + SCHEDULE_CREATE_UNDO_MS,
    restore = restore
)

internal fun scheduledDraftSaveWarning(form: MailForm): String? {
    if (form.files.isEmpty()) return null
    return tr("첨부파일은 임시보관함에 저장되지 않습니다. 본문만 저장할까요?")
}

internal fun draftOverwriteBlocked(seed: ComposeSeed, form: MailForm): Boolean =
    seed.mode == "draft" && form.files.isNotEmpty() &&
        form.files.any { it.part.isNotBlank() && it.uri == null }

internal enum class ComposerShortcut { FORMAT_TOOLBAR, SEND, SCHEDULE }

internal fun composerShortcut(
    ctrl: Boolean, meta: Boolean, shift: Boolean, alt: Boolean,
    enter: Boolean, f10: Boolean, dialogOpen: Boolean
): ComposerShortcut? {
    if (dialogOpen) return null
    if (alt && f10 && !ctrl && !meta) return ComposerShortcut.FORMAT_TOOLBAR
    if (!alt && enter && (ctrl != meta)) return if (shift) ComposerShortcut.SCHEDULE else ComposerShortcut.SEND
    return null
}

internal const val SENT_COPY_WAIT_MS = 30_000L

// Opens the delivered copy a successful send names, matching openSentMessage.js.
internal suspend fun openSentCopy(
    mail: Mailbox, accountId: String, result: JSONObject, timeoutMs: Long = SENT_COPY_WAIT_MS
): Boolean {
    val folder = result.str("sentFolder")
    val messageId = result.str("messageId")
    if (accountId.isBlank() || folder.isBlank() || messageId.isBlank()) return false
    mail.navigate(MailQuery(account = accountId, folder = folder))
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (mail.query.account != accountId || mail.query.folder != folder || mail.query.search.isNotBlank()) return false
        val row = mail.messages.firstOrNull { it.str("message_id") == messageId }
        if (row != null) {
            mail.open(row)
            return true
        }
        delay(500)
    }
    return false
}

internal fun launchSentCopy(
    mail: Mailbox, accountId: String, result: JSONObject, onMissing: () -> Unit = {}
) {
    mail.scope.launch {
        try {
            if (!openSentCopy(mail, accountId, result)) onMissing()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            onMissing()
        }
    }
}

internal fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "${bytes}B"
    bytes < 1_048_576 -> "${(bytes + 512) / 1024}KB"
    else -> String.format(Locale.US, "%.1fMB", bytes / 1_048_576.0)
}
