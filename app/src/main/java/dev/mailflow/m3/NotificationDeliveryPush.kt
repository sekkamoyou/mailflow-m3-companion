package dev.mailflow.m3

import android.Manifest
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.*

private const val PUSH_ACTION_TIMEOUT_MS = 8_000L

private val pushScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
private val pushActionScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
private var pushEngine: NotificationDeliveryEngine? = null

private fun pushApplication(context: Context): Context = context.applicationContext ?: context

private fun pushLocked(context: Context): Boolean =
    context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false

private fun pushPermissionGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

private fun pushGateFor(
    context: Context,
    slot: String,
    apiOrigin: String? = null,
    requireActive: Boolean = true
): PushGateResult {
    val owner = context.alerts.getString("owner", null)
    return pushGate(
        slot = slot,
        storedSlot = context.alerts.getString("session", null),
        owner = owner,
        notificationsEnabled = context.notifications.areNotificationsEnabled(),
        permissionGranted = pushPermissionGranted(context),
        owned = PushTransport.owns(context, slot),
        active = PushTransport.active(context, slot),
        apiOrigin = apiOrigin,
        requireActive = requireActive
    )
}

private fun pushEngineFor(context: Context): NotificationDeliveryEngine {
    val app = pushApplication(context)
    val existing = pushEngine
    if (existing != null && existing.app === app) return existing
    val created = NotificationDeliveryEngine(
        app = app as android.app.Application,
        scope = pushScope,
        directService = false,
        // Push cards and their receiver actions remain owned during direct fallback, so
        // the card engine checks ownership (including fallback) while network entry
        // points such as show/reconcile still require PushTransport.active.
        activeSlot = { slot -> pushGateFor(app, slot, requireActive = false) == PushGateResult.ALLOWED },
        onCardChanged = { slot -> PushTransport.acknowledge(app, slot) }
    )
    pushEngine = created
    return created
}

private fun handlePushGateFailure(context: Context, gate: PushGateResult, pauseOnPermission: Boolean) {
    when (gate) {
        PushGateResult.PERMISSION_MISSING -> {
            pushEngineFor(context).resetTracking()
            if (pauseOnPermission) MailNotifications.pause(context)
        }
        PushGateResult.NOTIFICATIONS_DISABLED -> pushEngineFor(context).resetTracking()
        else -> Unit
    }
}

private suspend fun pushSessionMatchesLocal(context: Context, owner: String, api: HttpMailApi): Boolean {
    if (!pushOwnerMatches(owner, api.origin)) return false
    val record = withContext(Dispatchers.IO) { SessionStore(context).read() } ?: return false
    if (record.first != owner.substringBefore('\n') || record.first != api.origin) return false
    if (api.cookie != null && api.cookie != record.second) return false
    return true
}

private fun pushOwner(context: Context): String? = context.alerts.getString("owner", null)

private suspend fun readPushNow(context: Context, slot: String, ids: List<String>) {
    val valid = validPushIds(ids)
    if (valid.isEmpty()) return
    val app = pushApplication(context)
    if (!pushActionUnlocked(pushLocked(app))) return
    val gate = pushGateFor(app, slot, requireActive = false)
    if (gate != PushGateResult.ALLOWED) {
        handlePushGateFailure(app, gate, pauseOnPermission = false)
        return
    }
    val owner = pushOwner(app) ?: return
    val engine = pushEngineFor(app)
    engine.bind(slot)
    val api = PushTransport.client(app, slot) ?: return
    if (!pushOwnerMatches(owner, api.origin)) return
    engine.applyRead(api, slot, valid)
}

private suspend fun archivePushNow(context: Context, slot: String, id: String) {
    if (!validNotificationId(id)) return
    val app = pushApplication(context)
    if (!pushActionUnlocked(pushLocked(app))) return
    val gate = pushGateFor(app, slot, requireActive = false)
    if (gate != PushGateResult.ALLOWED) {
        handlePushGateFailure(app, gate, pauseOnPermission = false)
        return
    }
    val owner = pushOwner(app) ?: return
    val engine = pushEngineFor(app)
    engine.bind(slot)
    val api = PushTransport.client(app, slot) ?: return
    if (!pushOwnerMatches(owner, api.origin)) return
    if (!engine.beginArchive(slot, id)) return
    try {
        engine.applyAction(api, slot, id, read = false)
    } finally {
        engine.endArchive(slot, id)
    }
}

private suspend fun reconcilePushNow(context: Context, slot: String) {
    val app = pushApplication(context)
    val gate = pushGateFor(app, slot)
    if (gate != PushGateResult.ALLOWED) {
        handlePushGateFailure(app, gate, pauseOnPermission = false)
        return
    }
    val owner = pushOwner(app) ?: return
    val engine = pushEngineFor(app)
    engine.bind(slot)
    val api = PushTransport.client(app, slot) ?: return
    if (!pushOwnerMatches(owner, api.origin)) return
    engine.reconcile(api, slot)
}

private fun dismissPushAlert(context: Context, slot: String, id: String) {
    val app = pushApplication(context)
    if (app.alerts.getString("session", null) != slot) return
    if (app.alerts.getString("owner", null) == null || !validNotificationId(id)) return
    val engine = pushEngineFor(app)
    engine.bind(slot)
    engine.dismiss(id)
}

private fun dismissPushSummary(context: Context, slot: String) {
    val app = pushApplication(context)
    if (app.alerts.getString("session", null) != slot) return
    if (app.alerts.getString("owner", null) == null) return
    val engine = pushEngineFor(app)
    engine.bind(slot)
    engine.cancelAlertGroup()
    engine.resetTracking()
}

// Cloud/unified push entry points. Parent calls these on the main thread. No call starts
// NotificationService; push cards, summaries, badges and reconciliation use the shared
// in-process engine above.
internal object PushDelivery {
    suspend fun show(
        context: Context,
        api: HttpMailApi,
        slot: String,
        rows: List<IncomingMail>,
        count: Int,
        unreadCount: Int?,
        incomplete: Boolean
    ) {
        val app = pushApplication(context)
        val gate = pushGateFor(app, slot, api.origin)
        if (gate != PushGateResult.ALLOWED) {
            handlePushGateFailure(app, gate, pauseOnPermission = true)
            return
        }
        val owner = pushOwner(app) ?: return
        val sessionMatches = pushSessionMatchesLocal(app, owner, api)
        // The suspend local-session read can race logout/login or a new account slot.
        // Never clear or bind a newer account session from a stale push.
        if (app.alerts.getString("session", null) != slot || app.alerts.getString("owner", null) != owner) return
        if (!sessionMatches) {
            pushEngineFor(app).reset()
            MailNotifications.clear(app)
            return
        }
        val recheck = pushGateFor(app, slot, api.origin)
        if (recheck != PushGateResult.ALLOWED) {
            handlePushGateFailure(app, recheck, pauseOnPermission = true)
            return
        }
        val engine = pushEngineFor(app)
        engine.bind(slot)
        val safeRows = sanitizePushRows(rows)
        val visibleRows = if (safeRows.size > MAX_ACTIVE_ALERTS) safeRows.takeLast(MAX_ACTIVE_ALERTS) else safeRows
        unreadCount?.let(engine::updateUnread)
        engine.display(
            api, slot, visibleRows,
            recovered = false,
            totalCount = pushTotalCount(count, safeRows.size),
            trackedRows = safeRows,
            incomplete = incomplete
        )
        if (shouldReconcilePush(safeRows.isNotEmpty() || count > 0, unreadCount != null, incomplete)) {
            engine.reconcile(api, slot)
        }
    }

    fun read(context: Context, slot: String, ids: List<String>) {
        val valid = validPushIds(ids)
        if (valid.isEmpty()) return
        val app = pushApplication(context)
        val gate = pushGateFor(app, slot)
        if (gate != PushGateResult.ALLOWED) {
            handlePushGateFailure(app, gate, pauseOnPermission = false)
            return
        }
        val engine = pushEngineFor(app)
        engine.bind(slot)
        // Server-confirmed read flags and replay-outdated IDs are already read or moved.
        // Dismiss locally without a bulk-read request and suppress later delayed duplicates.
        MailNotifications.rememberSeen(app, valid)
        valid.forEach(engine::dismiss)
        // The read push carries no unread total. Like the web worker's reconcileCard, ask
        // still-new once so the badge and summary reflect the server's current count.
        reconcile(app, slot)
    }

    fun reconcile(context: Context, slot: String) {
        val app = pushApplication(context)
        pushScope.launch { reconcilePushNow(app, slot) }
    }

    fun reset(context: Context) {
        pushEngine?.takeIf { it.app === pushApplication(context) }?.reset()
    }

    fun visibleIds(context: Context, slot: String): List<String> {
        val app = pushApplication(context)
        if (pushGateFor(app, slot) != PushGateResult.ALLOWED) return emptyList()
        val engine = pushEngineFor(app)
        engine.bind(slot)
        return engine.visibleCardIds()
    }
}

// Unexported notification action target for push cards. The manifest declares this receiver
// with android:exported="false". Slow work runs off the main thread with goAsync and a
// bounded deadline so BroadcastReceiver.onReceive returns promptly and the result is
// always finished.
class PushActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val request = parsePushAction(
            intent?.action,
            intent?.getStringExtra("session"),
            intent?.getStringExtra("id")
        ) ?: return
        val app = pushApplication(context)
        if (app.alerts.getString("session", null) != request.slot) return
        when (request.action) {
            DELETE_ALERT -> {
                dismissPushAlert(app, request.slot, request.id)
                return
            }
            DELETE_SUMMARY -> {
                dismissPushSummary(app, request.slot)
                return
            }
        }
        val pending = goAsync()
        pushActionScope.launch {
            val work = pushActionScope.async {
                when (request.action) {
                    READ_ALERT -> readPushNow(app, request.slot, listOf(request.id))
                    ARCHIVE_ALERT -> archivePushNow(app, request.slot, request.id)
                    RECONCILE_ALERTS -> reconcilePushNow(app, request.slot)
                    else -> Unit
                }
            }
            try {
                withTimeoutOrNull(PUSH_ACTION_TIMEOUT_MS) { work.await() }
            } catch (_: CancellationException) {
                // Deadline or process shutdown: still release the pending receiver promptly.
            } catch (_: Exception) {
                // Network errors are handled by the delivery engine where applicable.
            } finally {
                work.cancel()
                runCatching { pending.finish() }
            }
        }
    }
}
