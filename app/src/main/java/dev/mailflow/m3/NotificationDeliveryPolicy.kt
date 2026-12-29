package dev.mailflow.m3

internal const val MAX_FOLDER_CHARS = 1000

internal enum class PushGateResult {
    ALLOWED,
    WRONG_SLOT,
    NO_OWNER,
    OWNER_MISMATCH,
    NOTIFICATIONS_DISABLED,
    PERMISSION_MISSING,
    NOT_OWNED,
    NOT_ACTIVE
}

internal fun pushOwnerMatches(owner: String?, origin: String): Boolean =
    origin.isNotBlank() && owner?.substringBefore('\n') == origin

// Device keyguard is intentionally not part of this delivery gate: push cards and their
// privacy-safe public version may arrive while the screen is off. App-level lock is
// enforced by PushTransport.owns; explicit read/archive actions check the keyguard.
internal fun pushGate(
    slot: String,
    storedSlot: String?,
    owner: String?,
    notificationsEnabled: Boolean,
    permissionGranted: Boolean,
    owned: Boolean,
    active: Boolean,
    apiOrigin: String? = null,
    requireActive: Boolean = true
): PushGateResult {
    if (slot.isBlank() || storedSlot != slot) return PushGateResult.WRONG_SLOT
    if (owner.isNullOrBlank()) return PushGateResult.NO_OWNER
    if (apiOrigin != null && !pushOwnerMatches(owner, apiOrigin)) return PushGateResult.OWNER_MISMATCH
    if (!notificationsEnabled) return PushGateResult.NOTIFICATIONS_DISABLED
    if (!permissionGranted) return PushGateResult.PERMISSION_MISSING
    if (!owned) return PushGateResult.NOT_OWNED
    if (requireActive && !active) return PushGateResult.NOT_ACTIVE
    return PushGateResult.ALLOWED
}

internal fun pushActionUnlocked(deviceLocked: Boolean): Boolean = !deviceLocked

internal fun sanitizePushRows(rows: List<IncomingMail>): List<IncomingMail> =
    rows.asSequence()
        .map { if (it.folder.isBlank()) it.copy(folder = "INBOX") else it }
        .filter { validNotificationId(it.id) && it.folder.length <= MAX_FOLDER_CHARS }
        .distinctBy { it.id }
        .toList()

internal fun validPushIds(ids: List<String>): List<String> =
    ids.filter(::validNotificationId).distinct()

internal fun pushTotalCount(count: Int, rowCount: Int): Int =
    maxOf(count, rowCount).coerceAtLeast(0)

internal fun shouldReconcilePush(hasRows: Boolean, hasUnread: Boolean, incomplete: Boolean): Boolean =
    hasRows || hasUnread || incomplete

internal data class PushActionRequest(val action: String, val slot: String, val id: String)

internal fun parsePushAction(action: String?, slot: String?, id: String?): PushActionRequest? {
    if (action == null || slot.isNullOrBlank()) return null
    return when (action) {
        READ_ALERT, ARCHIVE_ALERT, DELETE_ALERT -> {
            val messageId = id ?: return null
            if (!validNotificationId(messageId)) return null
            PushActionRequest(action, slot, messageId)
        }
        DELETE_SUMMARY, RECONCILE_ALERTS -> PushActionRequest(action, slot, "")
        else -> null
    }
}
