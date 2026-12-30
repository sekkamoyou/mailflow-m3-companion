package dev.mailflow.m3

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant

// Composer send queue and session-scoped pending delivery: minimize is allowed while the server
// holds a confirmed send, the session keeps its status/error/undo, and a settled send never
// closes another composer or notifies the wrong session. Delivery polling reconciles transient
// failures with the same idempotency key instead of submitting a duplicate message.

internal enum class SendPhase { IDLE, PENDING, DELIVERING, SENT, FAILED, CANCELLED, UNKNOWN }

internal data class PendingComposerSend(
    val save: Boolean,
    val closeAfter: Boolean = true,
    val includeAttachments: Boolean = true,
    val skipAttachWarning: Boolean = false,
    val confirmed: Boolean = false
)

internal data class SendOutcome(
    val phase: SendPhase,
    val result: JSONObject? = null,
    val error: String = "",
    val resetKey: Boolean = false
)

internal val ComposerSession.isDeliveryPending: Boolean
    get() = sendPhase == SendPhase.PENDING || sendPhase == SendPhase.DELIVERING

// A failed autosave stays retryable: the timer rule keeps using the last successful save time,
// so the next due tick retries instead of waiting a full interval after the failure.
internal fun ComposerSession.noteAutosaveFailure(message: String) {
    autosaveError = message
}

internal fun ComposerSession.noteAutosaveSuccess(now: Long = System.nanoTime()) {
    autosaveError = ""
    lastSaveAt = now
}

// A missing Sent copy has no message to open, so the completion snackbar must not offer View.
internal fun sentCopyOpenable(result: JSONObject?): Boolean =
    result != null && result.optBoolean("sentCopySaved", true) &&
        result.str("sentFolder").isNotBlank() && result.str("messageId").isNotBlank()

internal fun ComposerSession.deliveryStatusText(): String? = when {
    !isDeliveryPending -> null
    undoRemaining > 0 -> tr("{1}초 후 전송", undoRemaining)
    else -> tr("전송 상태를 확인하는 중입니다…")
}

// Runs one pending server-held send to a settled outcome, or returns the direct result when the
// server delivered without a hold. Same key: callers never POST /mail/send again for this task.
internal suspend fun ComposerSession.reconcilePendingSend(
    api: MailApi,
    response: JSONObject,
    pollMs: Long = 1_000L,
    maxWaitMs: Long = 60_000L
): SendOutcome {
    if (!response.optBoolean("pending")) return SendOutcome(SendPhase.SENT, result = response)
    val pendingId = response.str("pendingId")
    if (pendingId.isBlank()) {
        sendPhase = SendPhase.FAILED
        return SendOutcome(SendPhase.FAILED, error = tr("서버에서 전송 대기 정보를 받지 못했습니다."), resetKey = true)
    }
    pendingDeliveryId = pendingId
    sendPhase = SendPhase.PENDING
    val path = "/mail/send/${encode(pendingId)}"
    val interval = pollMs.coerceAtLeast(1L)
    val deadline = System.nanoTime() + maxWaitMs.coerceAtLeast(1L) * 1_000_000L
    var next: JSONObject? = null
    if (awaitUndo(response.optLong("remainingMs"))) {
        sendPhase = SendPhase.DELIVERING
        // Cancel is idempotent; a lost answer is retried, then reconciled through GET below.
        for (attempt in 0 until 2) {
            try {
                next = api.request("POST", "$path/cancel") as? JSONObject
                break
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the pending status and reconcile; the server may have cancelled anyway.
            }
        }
    } else {
        sendPhase = SendPhase.DELIVERING
    }
    while (true) {
        val check: JSONObject? = next ?: try {
            api.request("GET", path) as? JSONObject
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ApiError && e.status == 404) {
                sendPhase = SendPhase.UNKNOWN
                return SendOutcome(SendPhase.UNKNOWN,
                    error = tr("전송 여부를 확인할 수 없습니다. 다시 보내기 전에 보낸편지함을 확인하세요."))
            }
            if (System.nanoTime() >= deadline) {
                sendPhase = SendPhase.UNKNOWN
                return SendOutcome(SendPhase.UNKNOWN,
                    error = tr("전송 결과를 기다리는 중입니다. 보낸편지함을 확인하세요."))
            }
            delay(interval)
            continue
        }
        next = null
        if (check == null) {
            if (System.nanoTime() >= deadline) {
                sendPhase = SendPhase.UNKNOWN
                return SendOutcome(SendPhase.UNKNOWN,
                    error = tr("전송 결과를 기다리는 중입니다. 보낸편지함을 확인하세요."))
            }
            delay(interval)
            continue
        }
        if (check.optBoolean("cancelled") || check.str("status") == "cancelled") {
            sendPhase = SendPhase.CANCELLED
            clearSendKey()
            return SendOutcome(SendPhase.CANCELLED, resetKey = true)
        }
        when (check.str("status")) {
            "sent" -> {
                val result = check.optJSONObject("result") ?: check
                sendPhase = SendPhase.SENT
                return SendOutcome(SendPhase.SENT, result = result)
            }
            "pending", "sending" -> {
                if (System.nanoTime() >= deadline) {
                    sendPhase = SendPhase.UNKNOWN
                    return SendOutcome(SendPhase.UNKNOWN,
                        error = tr("전송 결과를 기다리는 중입니다. 보낸편지함을 확인하세요."))
                }
                delay(interval)
            }
            "failed", "lost" -> {
                sendPhase = SendPhase.FAILED
                clearSendKey()
                return SendOutcome(SendPhase.FAILED,
                    error = check.str("error").ifBlank { tr("서버에서 전송 대기가 중단되었습니다.") },
                    resetKey = true)
            }
            else -> {
                sendPhase = SendPhase.UNKNOWN
                return SendOutcome(SendPhase.UNKNOWN,
                    error = tr("전송 여부를 확인할 수 없습니다. 다시 보내기 전에 보낸편지함을 확인하세요."))
            }
        }
    }
}

// Background autosave must never upload unsaved attachments, and must not overwrite an original
// reopened draft whose attachments are still server parts (draftOverwriteBlocked).
internal fun ComposerSession.canAutosaveNow(
    seed: ComposeSeed, dialogOpen: Boolean, now: Long = System.nanoTime(), minimizing: Boolean = false
): Boolean {
    if (dialogOpen || pendingSubmit != null || draftOverwriteBlocked(seed, form)) return false
    // A draft that already carries saved attachments must not be replaced by a body-only
    // autosave while its files are still present.
    if (saved.files.isNotEmpty() && form.files.isNotEmpty()) return false
    return autosaveDue(now = now, minimizing = minimizing)
}

// A reopened draft with server-part attachments is protected from body-only overwrite; local
// unsaved files also stay dirty after an autosave and keep their warning visible.
internal fun ComposerSession.unsavedFilesWarning(seed: ComposeSeed): String? {
    if (form.files.isEmpty()) return null
    if (draftOverwriteBlocked(seed, form)) {
        return tr("첨부파일이 있는 기존 임시 메일은 자동으로 덮어쓰지 않습니다. 첨부를 포함해 저장하거나 첨부를 해제하세요.")
    }
    if (savedCopy != null && form.files != saved.files) {
        return tr("첨부파일은 자동 저장되지 않았습니다. 보내거나 직접 저장할 때까지 이 화면에 남아 있습니다.")
    }
    return null
}

internal fun scheduledTimeChanged(seed: ComposeSeed, session: ComposerSession): Boolean {
    if (seed.mode != "scheduled") return false
    val raw = seed.message?.str("sendAt") ?: return true
    val original = runCatching { Instant.parse(raw) }.getOrNull() ?: return true
    return session.sendAt != original
}

// Mirrors the web compose-switch guards: a scheduled edit with unsaved changes, a reopened draft
// whose attachments are server parts, or local files not yet saved cannot switch away silently.
internal fun composerSwitchBlockMessage(seed: ComposeSeed, session: ComposerSession): String? {
    val form = session.form
    if (seed.mode == "scheduled" && (form != session.saved || scheduledTimeChanged(seed, session))) {
        return tr("예약 메일을 수정한 뒤에는 다른 화면으로 전환할 수 없습니다. 먼저 저장하거나 변경을 취소하세요.")
    }
    if (draftOverwriteBlocked(seed, form)) {
        return tr("첨부파일이 있는 기존 임시 메일은 덮어쓸 수 없습니다. 첨부를 포함해 저장하거나 첨부를 해제하세요.")
    }
    if (form.files.isNotEmpty()) {
        return tr("첨부파일이 있는 원고는 다른 화면으로 전환할 수 없습니다. 저장하거나 첨부를 해제한 뒤 전환하세요.")
    }
    return null
}

// Pending confirmed delivery may minimize; other blocking switch cases report why to stay open.
internal fun ComposerSession.minimizeBlockMessage(seed: ComposeSeed): String? {
    if (isDeliveryPending) return null
    if (pendingSubmit != null) return tr("전송을 준비하는 중에는 최소화할 수 없습니다.")
    return composerSwitchBlockMessage(seed, this)
}

// Foreground, session-scoped status while a confirmed send runs minimized. Cancelling from the
// snackbar cancels this session's server hold, never another composer's.
internal fun ComposerSession.startMinimizedDeliveryNotice(mail: Mailbox, scope: CoroutineScope) {
    val session = this
    sendNoticeJob?.cancel()
    sendNoticeJob = scope.launch {
        val job = this.coroutineContext[Job]
        try {
            if (mail.composing != null) return@launch
            val withUndo = session.undoRemaining > 0
            val message = if (withUndo) tr("메일을 보내는 중입니다. 실행 취소할 수 있습니다.")
                else tr("메일을 보내는 중입니다.")
            val result = mail.snackbar.showSnackbar(
                message,
                actionLabel = if (withUndo) tr("실행 취소") else null,
                duration = SnackbarDuration.Long
            )
            if (result == SnackbarResult.ActionPerformed && withUndo) session.undo()
        } finally {
            if (session.sendNoticeJob === job) session.sendNoticeJob = null
        }
    }
}

internal fun ComposerSession.stopMinimizedDeliveryNotice(mail: Mailbox?) {
    val job = sendNoticeJob ?: return
    sendNoticeJob = null
    job.cancel()
    mail?.snackbar?.currentSnackbarData?.dismiss()
}

internal fun ComposerSession.detachMinimizedSeed(mail: Mailbox, seed: ComposeSeed): Boolean =
    mail.composing !== seed && mail.editors.removeAll { it === seed }

// Settled minimized sends stay in this app foreground. Another active composer blocks the
// notification so a result or failure from one session never interrupts another session.
internal fun notifyMinimizedSendResult(
    mail: Mailbox, message: String, result: JSONObject?, accountId: String
) {
    if (mail.composing != null) return
    mail.scope.launch {
        if (mail.composing != null) return@launch
        mail.snackbar.currentSnackbarData?.dismiss()
        val canView = sentCopyOpenable(result)
        val action = mail.snackbar.showSnackbar(
            message,
            actionLabel = if (canView) tr("보기") else null,
            duration = SnackbarDuration.Long
        )
        if (action == SnackbarResult.ActionPerformed && canView && accountId.isNotBlank()) {
            launchSentCopy(mail, accountId, result!!) {
                mail.show(tr("보낸 편지함에서 메시지를 찾을 수 없습니다."))
            }
        }
    }
}
