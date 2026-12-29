package dev.mailflow.m3

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.json.JSONObject
import java.util.UUID

internal const val OPEN_ALERT = "dev.mailflow.m3.OPEN_ALERT"
internal const val STOP_ALERTS = "dev.mailflow.m3.STOP_ALERTS"
internal const val START_ALERTS = "dev.mailflow.m3.START_ALERTS"
internal const val RECONCILE_ALERTS = "dev.mailflow.m3.RECONCILE_ALERTS"
internal const val READ_ALERT = "dev.mailflow.m3.READ_ALERT"
internal const val ARCHIVE_ALERT = "dev.mailflow.m3.ARCHIVE_ALERT"
internal const val MAIL_ALERT_ID = 206
internal const val MONITOR_ID = 207
internal const val MAIL_SUMMARY_ID = 208
internal const val ALERT_FAILED_ID = 209
internal const val ALERT_GROUP = "dev.mailflow.m3.MAIL_ALERTS"

internal val Context.alerts: SharedPreferences
    get() = getSharedPreferences("mail-alerts", Context.MODE_PRIVATE)
internal val Context.notifications: NotificationManager
    get() = requireNotNull(getSystemService(NotificationManager::class.java))

private val alertNotificationIds = setOf(MAIL_ALERT_ID, MAIL_SUMMARY_ID, ALERT_FAILED_ID, PUSH_INFO_ID)

internal fun Context.clearMailAlerts() {
    notifications.activeNotifications.filter { it.id in alertNotificationIds }.forEach {
        notifications.cancel(it.tag, it.id)
    }
}

internal fun canOpenAlert(page: Page, editing: Boolean, scheduled: Boolean): Boolean =
    !editing && (page == Page.MAIL || (page == Page.SCHEDULED && scheduled))

internal data class AlertTap(val session: String, val id: String, val reply: Boolean = false, val scheduled: Boolean = false)
internal data class ForegroundAlert(val owner: String, val announcement: MailAnnouncement)

object MailNotifications {
    internal var tapped by mutableStateOf<AlertTap?>(null)
    internal var connection by mutableStateOf("")
    internal var recoveryStatus by mutableStateOf("")
    internal var startError by mutableStateOf("")

    // In-memory only: the activity is foreground and unlocked. A service reads this to
    // suppress an OS notification while the in-app snackbar handles the same event.
    @Volatile internal var foregroundOwner: String? = null
    internal val announcements = mutableStateListOf<ForegroundAlert>()
    private val ledgerLock = Any()

    internal fun owner(mail: Mailbox) = (mail.api as? HttpMailApi)?.let { "${it.origin}\n${mail.user.id}" }

    fun accept(context: Context, intent: Intent?) {
        if (intent?.action != OPEN_ALERT) return
        val session = intent.getStringExtra("session") ?: return
        val id = intent.getStringExtra("id") ?: return
        intent.removeExtra("session")
        intent.removeExtra("id")
        if (session == context.alerts.getString("session", null) && validNotificationId(id)) {
            tapped = AlertTap(session, id, intent.getBooleanExtra("reply", false), intent.getBooleanExtra("scheduled", false))
        }
    }

    internal fun enterForeground(owner: String?) {
        if (foregroundOwner != owner) announcements.clear()
        foregroundOwner = owner
    }

    // Local opt-in is scoped to this signed-in user. Lock keeps the choice but
    // invalidates every previously issued PendingIntent until a successful unlock.
    fun pause(context: Context) = stopActive(context, clearOwner = false)

    // Turning notifications off in settings keeps device-only display preferences
    // (sender/subject preview, photos, recovery) like the web's local settings.
    fun disable(context: Context) = stopActive(context, clearOwner = true)

    private fun stopActive(context: Context, clearOwner: Boolean) {
        PushTransport.stop(context, clearOwner)
        leaveForeground(null)
        tapped = null
        connection = ""
        recoveryStatus = ""
        startError = ""
        context.alerts.edit {
            if (clearOwner) remove("owner")
            remove("session")
            remove("replayId")
            remove("received")
        }
        context.notifications.cancel(MONITOR_ID)
        context.stopService(Intent(context, NotificationService::class.java))
        context.clearMailAlerts()
    }

    fun clear(context: Context) {
        disable(context)
        context.alerts.edit { clear() }
    }

    internal fun leaveForeground(owner: String?) {
        if (owner != null && foregroundOwner != null && foregroundOwner != owner) return
        foregroundOwner = null
        announcements.clear()
        NotificationSoundPlayer.stop()
    }

    internal fun isForeground(context: Context): Boolean {
        val owner = foregroundOwner ?: return false
        if (context.alerts.getString("owner", null) != owner) return false
        return context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false
    }

    // Shared dedupe ring used by both the foreground socket and the background service.
    // Only opaque message UUIDs are stored; sender and subject never touch disk here.
    internal fun freshRows(context: Context, rows: List<IncomingMail>): List<IncomingMail> {
        synchronized(ledgerLock) {
            return NotificationHistory(context.alerts.getString("received", null)).fresh(rows)
        }
    }

    internal fun rememberSeen(context: Context, ids: Collection<String>) {
        if (ids.isEmpty()) return
        synchronized(ledgerLock) {
            val history = NotificationHistory(context.alerts.getString("received", null))
            val next = history.remember(ids)
            context.alerts.edit { putString("received", next) }
        }
    }

    internal fun deliverForeground(owner: String?, announcement: MailAnnouncement) {
        if (owner == null || foregroundOwner != owner) return
        if (announcements.size >= 8) announcements.removeAt(0)
        announcements.add(ForegroundAlert(owner, announcement))
    }

    internal fun consumeForeground(alert: ForegroundAlert) {
        announcements.remove(alert)
    }

    // Ask the already opted-in service to reconcile cards and refresh the badge. Never
    // starts a service without a local opt-in session. Call only while the app is visible.
    internal fun requestReconcile(context: Context) {
        val session = context.alerts.getString("session", null) ?: return
        if (context.alerts.getString("owner", null) == null) return
        if (PushTransport.active(context, session)) {
            PushDelivery.reconcile(context, session)
            return
        }
        if (!PushTransport.direct(context)) return
        runCatching {
            context.startService(
                Intent(context, NotificationService::class.java)
                    .setAction(RECONCILE_ALERTS)
                    .putExtra("session", session)
            )
        }
    }

    internal fun start(context: Context, mail: Mailbox, enable: Boolean = false) {
        startError = ""
        val owner = owner(mail) ?: return
        val prefs = context.alerts
        val previous = prefs.getString("owner", null)
        if (previous != null && previous != owner) clear(context)
        if (previous != owner && !enable) return
        PushTransport.rememberChoice(context, previouslyEnabled = previous == owner)
        if (!context.notifications.areNotificationsEnabled()) {
            pause(context)
            return
        }
        prefs.edit {
            putString("owner", owner)
            if (!prefs.contains("session")) putString("session", UUID.randomUUID().toString())
            if (prefs.getBoolean("recover", true)) {
                if (!prefs.contains("replayId")) putString("replayId", UUID.randomUUID().toString())
            } else remove("replayId")
            if (mail.prefs.has("showMobileAvatars")) putBoolean("avatarAllowed", mail.prefs.optBoolean("showMobileAvatars"))
            if (mail.prefs.has("showAppBadge")) putBoolean("badge", showAppBadge(mail.prefs))
            mail.prefs.optJSONObject("pushPriorities")?.let {
                putString("priorities", normalizedPushPrioritiesObject(it).toString())
            }
        }
        val slot = prefs.getString("session", null) ?: return
        PushTransport.resume(context.applicationContext, mail, slot)
    }

    internal fun startDirect(context: Context, slot: String) {
        if (!PushTransport.owns(context, slot) || !PushTransport.direct(context)) return
        try {
            context.startForegroundService(
                Intent(context, NotificationService::class.java)
                    .setAction(START_ALERTS)
                    .putExtra("session", slot)
            )
        } catch (_: IllegalStateException) {
            val message = tr("앱을 다시 열어 알림을 연결하세요.")
            connection = message
            startError = message
        } catch (_: SecurityException) {
            val message = tr("기기 설정에서 알림 권한을 확인하세요.")
            connection = message
            startError = message
        }
    }
}

// Mirrors useWebSocket's NOTIFICATION_RECONCILE_EVENTS: a read, move, delete or sync on
// this or another device may make a posted card stale even when the total unread count
// happens not to change (for example one read and one arrival in the same batch).
private val foregroundReconcileEvents = setOf(
    "message_flags", "flags_synced", "folder_updated", "folder_counts", "folder_emptied", "sync_complete"
)
internal fun foregroundNeedsReconcile(type: String): Boolean = type in foregroundReconcileEvents

private suspend fun handleForegroundEvent(context: Context, owner: String?, event: JSONObject) {
    if (owner == null || MailNotifications.foregroundOwner != owner) return
    if (context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false) return
    val rows = incomingMail(event)
    val fresh = MailNotifications.freshRows(context, rows)
    if (fresh.isEmpty()) return
    val count = event.optInt("alertCount", event.optInt("count", fresh.size))
    val announcement = foregroundAnnouncement(fresh, count) ?: return
    MailNotifications.rememberSeen(context, fresh.map { it.id })
    MailNotifications.deliverForeground(owner, announcement)
}

@Composable
fun NotificationBinding(mail: Mailbox) {
    if (mail.api.demo) return
    val context = LocalContext.current.applicationContext
    val owner = remember(mail) { MailNotifications.owner(mail) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LifecycleResumeEffect(mail) {
        MailNotifications.start(context, mail)
        MailNotifications.requestReconcile(context)
        onPauseOrDispose { }
    }
    val pushReady = PushTransport.state == PushState.READY
    val replay = if (pushReady) context.alerts.getString("replayId", null) else null
    LaunchedEffect(mail, lifecycleOwner, owner, pushReady, replay) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            MailNotifications.enterForeground(owner)
            try {
                val api = mail.api as? HttpMailApi ?: return@repeatOnLifecycle
                var backoff = 2000L
                while (isActive) {
                    try {
                        api.rawEvents(replay) { replay != context.alerts.getString("replayId", null) }.collect { event ->
                            val type = event.str("type")
                            when (type) {
                                "connected" -> {
                                    backoff = 2000L
                                    // A reconnect or return to the foreground can miss read/move events.
                                    MailNotifications.requestReconcile(context)
                                }
                                "new_messages" -> handleForegroundEvent(context, owner, event)
                                "android_alerts" -> if (replay != null && replay == context.alerts.getString("replayId", null)) {
                                    val slot = context.alerts.getString("session", null) ?: return@collect
                                    if (!PushTransport.active(context, slot)) return@collect
                                    notificationReplay(event)?.let { recovered ->
                                        PushDelivery.read(context, slot, recovered.outdated.toList())
                                        val missed = MailNotifications.freshRows(context, recovered.current)
                                        // Track every replay-confirmed ID: build only the newest five
                                        // child cards, but keep the rest in the group summary count.
                                        if (missed.isNotEmpty()) PushDelivery.show(context, api, slot,
                                            missed, missed.size, null, false)
                                    }
                                }
                                else -> if (foregroundNeedsReconcile(type)) MailNotifications.requestReconcile(context)
                            }
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Reconnect with backoff below. */ }
                    if (!isActive) break
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(30_000L)
                }
            } finally {
                MailNotifications.leaveForeground(owner)
            }
        }
    }
    val priorityMap = mail.prefs.optJSONObject("pushPriorities")?.let { normalizedPushPrioritiesObject(it).toString() }
    val avatars = mail.prefs.optBoolean("showMobileAvatars", true)
    val badge = showAppBadge(mail.prefs)
    val totalUnread = if (mail.counts.has("total")) mail.counts.optInt("total", -1).takeIf { it >= 0 } else null
    LaunchedEffect(priorityMap, avatars, badge, totalUnread) {
        if (mail.prefs.length() > 0) {
            val sameOwner = context.alerts.getString("owner", null) == owner
            if (sameOwner) {
                val hideAvatars = !avatars && context.alerts.getBoolean("avatarAllowed", true)
                context.alerts.edit {
                    if (priorityMap != null) putString("priorities", priorityMap)
                    putBoolean("avatarAllowed", avatars)
                    putBoolean("badge", badge)
                }
                if (hideAvatars) context.clearMailAlerts()
            }
            NotificationBadge.sync(context, totalUnread, badge)
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                MailNotifications.requestReconcile(context)
            }
        }
    }
    val nextAlert = MailNotifications.announcements.firstOrNull()
    val snackbarBusy = mail.snackbar.currentSnackbarData != null
    val soundPref = mail.prefs.str("notificationSound")
    LaunchedEffect(nextAlert, snackbarBusy, owner, soundPref) {
        if (nextAlert == null || snackbarBusy) return@LaunchedEffect
        MailNotifications.consumeForeground(nextAlert)
        if (nextAlert.owner != owner || MailNotifications.foregroundOwner != owner) return@LaunchedEffect
        if (context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false) return@LaunchedEffect
        NotificationSoundPlayer.play(context, soundPref)
        mail.show(announcementText(nextAlert.announcement))
    }
    val tap = MailNotifications.tapped ?: return
    LaunchedEffect(tap, mail.composing, mail.page, mail.accounts) {
        if (tap.session != context.alerts.getString("session", null)) return@LaunchedEffect
        if (!canOpenAlert(mail.page, mail.composing != null, tap.scheduled && isScheduledId(tap.id))) {
            mail.show(tr("편지함으로 돌아가면 알림의 메일이 열립니다."))
            return@LaunchedEffect
        }
        if (mail.accounts.isEmpty()) return@LaunchedEffect
        try {
            if (tap.scheduled && isScheduledId(tap.id)) {
                if (MailNotifications.tapped == tap) MailNotifications.tapped = null
                openScheduledMessage(mail, tap.id)
                return@LaunchedEffect
            }
            val row = mail.api.request("GET", "/mail/messages/${encode(tap.id)}") as JSONObject
            val account = row.str("account_id")
            if (mail.accounts.any { it.id == account } && row.id == tap.id) {
                mail.navigate(MailQuery(account = account, folder = row.str("folder").ifBlank { "INBOX" }))
                mail.open(row, reply = if (tap.reply) "reply" else null)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { mail.show(e.userMessage()) }
        if (MailNotifications.tapped == tap) MailNotifications.tapped = null
    }
}
