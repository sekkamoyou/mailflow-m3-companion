package dev.mailflow.m3

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*

private const val SERVICE_ACTION_FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

/**
 * Opt-in, user-visible notification transport for self-hosted installations.
 * Actions, optional sender images and outstanding notifications can use REST.
 * Never poll the inbox or continually renew an idle session to keep the service up.
 */
class NotificationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listener: Job? = null
    private var session: String? = null
    private var optIn: String? = null
    // Android attaches the application only after constructing the service.
    private val delivery by lazy {
        NotificationDeliveryEngine(
            app = application,
            scope = scope,
            directService = true,
            activeSlot = ::active,
            onCardChanged = { slot -> PushTransport.acknowledge(this, slot) }
        )
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannels(this, alerts.getBoolean("badge", true))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val command = intent?.action
        val suppliedSlot = intent?.getStringExtra("session")
        val slot = alerts.getString("session", null)
        if (command == DELETE_ALERT || command == DELETE_SUMMARY) {
            if (slot != null && suppliedSlot == slot) {
                if (command == DELETE_ALERT) {
                    val id = intent?.getStringExtra("id").orEmpty()
                    if (validNotificationId(id)) delivery.dismiss(id)
                } else {
                    delivery.cancelAlertGroup()
                    delivery.resetTracking()
                }
            }
            if (slot != null && listener?.isActive == true) return START_STICKY
            if (listener?.isActive != true) stopSelf()
            return START_NOT_STICKY
        }
        val enabled = notifications.areNotificationsEnabled()
        if (command == STOP_ALERTS) {
            if (slot != null && (suppliedSlot == null || suppliedSlot == slot)) {
                MailNotifications.clear(this)
                delivery.resetTracking()
                PushDelivery.reset(this)
            }
            return START_NOT_STICKY
        }
        if (slot == null || !enabled) {
            delivery.resetTracking()
            if (command == START_ALERTS) {
                if (enterForeground(slot ?: "", tr("알림을 연결할 수 없습니다."))) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            } else stopSelf()
            return START_NOT_STICKY
        }
        if ((command == START_ALERTS || command in setOf(READ_ALERT, ARCHIVE_ALERT, RECONCILE_ALERTS)) &&
            suppliedSlot != null && suppliedSlot != slot
        ) return START_NOT_STICKY
        ensureNotificationChannels(this, alerts.getBoolean("badge", true))
        // Cloud/unified push owns delivery in push mode. The direct service must never
        // start or keep a WebSocket beside it; leave existing cards for push adoption.
        if (!PushTransport.direct(this) || PushTransport.active(this, slot)) {
            listener?.cancel()
            listener = null
            delivery.cancelReconcile()
            if (command == START_ALERTS) {
                runCatching { startForegroundCompat(statusNotification(slot, tr("새 메일 알림을 받는 중"))) }
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                runCatching { notifications.cancel(MONITOR_ID) }
            } else {
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            }
            stopSelf()
            return START_NOT_STICKY
        }
        val replayId = alerts.getString("replayId", null)
        if (listener?.isActive != true || session != slot || optIn != replayId) {
            if (session != slot) {
                delivery.resetTracking()
            }
            session = slot
            optIn = replayId
            delivery.bind(slot)
            listener?.cancel()
            listener = null
            delivery.cancelReconcile()
            MailNotifications.recoveryStatus = ""
            val text = tr("메일 서버에 연결하는 중")
            if (!enterForeground(slot, text)) return START_NOT_STICKY
            MailNotifications.connection = text
            listener = scope.launch {
                val api = authenticatedClient(slot) ?: run {
                    if (PushTransport.active(this@NotificationService, slot)) {
                        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                        stopSelf()
                    }
                    return@launch
                }
                listen(api, slot, replayId)
            }
        }
        if (command == READ_ALERT || command == ARCHIVE_ALERT) {
            val id = intent?.getStringExtra("id").orEmpty()
            if (suppliedSlot == slot && validNotificationId(id)) {
                if (command == ARCHIVE_ALERT && !delivery.beginArchive(slot, id)) return START_STICKY
                scope.launch {
                    try {
                        val api = authenticatedClient(slot) ?: return@launch
                        delivery.applyAction(api, slot, id, command == READ_ALERT)
                    } finally {
                        if (command == ARCHIVE_ALERT) delivery.endArchive(slot, id)
                    }
                }
            }
        } else if (command == RECONCILE_ALERTS && (suppliedSlot == null || suppliedSlot == slot)) {
            scope.launch {
                val api = authenticatedClient(slot) ?: return@launch
                delivery.reconcile(api, slot)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        delivery.release()
        scope.cancel()
        MailNotifications.connection = ""
        runCatching { notifications.cancel(MONITOR_ID) }
        super.onDestroy()
    }

    private fun active(slot: String) = slot == session && slot == alerts.getString("session", null) &&
        PushTransport.direct(this) && !PushTransport.active(this, slot)

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(MONITOR_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(MONITOR_ID, notification)
        }
    }

    private fun failForeground(message: String) {
        delivery.resetTracking()
        MailNotifications.pause(this)
        MailNotifications.connection = message
        stopSelf()
    }

    // Every path that promotes the service to foreground catches platform restrictions
    // (missing specialUse type, background-start limits, revoked permission) instead of
    // crashing the app process; the user is told to reopen the app or fix permission.
    private fun enterForeground(slot: String, text: String): Boolean {
        return try {
            startForegroundCompat(statusNotification(slot, text))
            true
        } catch (_: SecurityException) {
            failForeground(tr("기기 설정에서 알림 권한을 확인하세요."))
            false
        } catch (_: RuntimeException) {
            failForeground(tr("앱을 다시 열어 알림을 연결하세요."))
            false
        }
    }

    private suspend fun authenticatedClient(slot: String): HttpMailApi? {
        val record = withContext(Dispatchers.IO) { SessionStore(this@NotificationService).read() }
        if (!active(slot)) return null
        if (record == null || alerts.getString("owner", null)?.substringBefore('\n') != record.first) {
            delivery.resetTracking()
            MailNotifications.clear(this)
            return null
        }
        return HttpMailApi(record.first, record.second) {
            scope.launch {
                if (active(slot)) {
                    delivery.resetTracking()
                    MailNotifications.pause(this@NotificationService)
                }
            }
        }
    }

    private suspend fun listen(api: HttpMailApi, slot: String, replayId: String?) {
        var backoff = 2000L
        while (active(slot)) {
            // Upgrade authentication checks the server session afresh. A connected
            // WebSocket by itself would continue past the HTTP session's expiry.
            val ended = withTimeoutOrNull(15 * 60_000L) {
                api.rawEvents(replayId, optedOut = {
                    PushTransport.active(this@NotificationService, slot) ||
                        alerts.getString("replayId", null) != replayId
                }).collect { event ->
                    if (!active(slot) || replayId != optIn) return@collect
                    when (event.str("type")) {
                        "connected" -> {
                            backoff = 2000L
                            status(slot, tr("새 메일 알림을 받는 중"))
                            if (replayId != null) MailNotifications.recoveryStatus = tr("서버가 복구를 지원하면 연결 시 놓친 알림을 확인합니다.")
                            delivery.reconcile(api, slot)
                        }
                        "session_check" -> {
                            delivery.resetTracking()
                            MailNotifications.pause(this@NotificationService)
                        }
                        "android_alerts" -> if (replayId != null) {
                            notificationReplay(event)?.let { replay ->
                                delivery.resume(api, slot, replay) { statusSlot, text ->
                                    status(statusSlot, text)
                                }
                            }
                        }
                        "android_alerts_unavailable" -> if (replayId != null) {
                            MailNotifications.recoveryStatus = tr("연결이 복구됐지만 놓친 알림을 확인하지 못했습니다.")
                        }
                        "new_messages" -> {
                            val rows = incomingMail(event)
                            val count = event.optInt("alertCount", event.optInt("count", rows.size))
                            delivery.display(api, slot, rows, totalCount = count)
                            delivery.reconcile(api, slot)
                        }
                        "message_flags" -> {
                            val read = readNotificationIds(event)
                            if (read.isNotEmpty()) {
                                // A delayed duplicate of an already-read message must not post later.
                                MailNotifications.rememberSeen(this@NotificationService, read)
                                read.forEach(delivery::dismiss)
                            }
                            delivery.reconcile(api, slot)
                        }
                        "rules_run_complete" -> {
                            val owner = ruleRunOwnerFromPrefs(alerts.getString("owner", null), api.origin)
                            if (owner != null) RuleRun.backgroundComplete(owner, event)
                            delivery.reconcile(api, slot)
                        }
                        "flags_synced", "folder_updated", "folder_emptied", "sync_complete" ->
                            delivery.reconcile(api, slot)
                    }
                }
                true
            }
            if (!active(slot)) break
            if (ended == true) {
                status(slot, tr("연결이 끊어졌습니다. 다시 연결하는 중"))
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
        if (PushTransport.active(this, slot)) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            runCatching { notifications.cancel(MONITOR_ID) }
            stopSelf()
        }
    }

    private fun action(slot: String, action: String, id: String = ""): PendingIntent {
        val target = Intent(this, NotificationService::class.java).setAction(action)
            .putExtra("session", slot).putExtra("id", id)
        target.addCategory("mail.$id")
        return PendingIntent.getService(this, 0, target, SERVICE_ACTION_FLAGS)
    }

    private fun open(slot: String, id: String = "", reply: Boolean = false): PendingIntent {
        val target = Intent(this, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .setAction(OPEN_ALERT).putExtra("session", slot).putExtra("id", id)
            .putExtra("reply", reply)
        target.addCategory("mail.$id")
        if (reply) target.addCategory("mail.reply")
        return PendingIntent.getActivity(this, 0, target, SERVICE_ACTION_FLAGS)
    }

    private fun statusNotification(slot: String, text: String): Notification =
        NotificationCompat.Builder(this, CONNECTION_CHANNEL)
            .setContentTitle("MailFlow M3").setContentText(text)
            .setSmallIcon(R.drawable.notification_mail)
            .setContentIntent(open(slot))
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, tr("알림 끄기"), action(slot, STOP_ALERTS))
            .build()

    private fun status(slot: String, text: String) {
        if (MailNotifications.connection == text) return
        MailNotifications.connection = text
        if (!enterForeground(slot, text)) return
    }
}
