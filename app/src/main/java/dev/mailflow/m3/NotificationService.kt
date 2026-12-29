package dev.mailflow.m3

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import org.json.JSONArray
import org.json.JSONObject

private const val ACTION_FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
private const val SUMMARY_TAG = "summary"
private const val FAILED_TAG_PREFIX = "action-failed"
private const val DELETE_ALERT = "dev.mailflow.m3.DELETE_ALERT"
private const val DELETE_SUMMARY = "dev.mailflow.m3.DELETE_SUMMARY"
private const val MAX_FOLDER_CHARS = 1000
internal const val MAX_ACTIVE_ALERTS = 5
internal const val MAX_TRACKED_ALERTS = 100

internal data class PostedAlert(val item: IncomingMail, val channel: String)

internal data class AlertUpsert(val accepted: Boolean, val added: Boolean, val evicted: List<String>)

internal class AlertTracker(private val limit: Int = MAX_TRACKED_ALERTS) {
    // Ordered oldest to newest. Only opaque message IDs and their folder paths stay here.
    private val folders = linkedMapOf<String, String>()

    val size get() = folders.size
    fun isEmpty() = folders.isEmpty()
    fun ids(): List<String> = folders.keys.toList()
    fun contains(id: String) = folders.containsKey(id)
    fun folder(id: String): String? = folders[id]

    // Entries without a folder are visible cards adopted after a process restart; they can be
    // shown and counted, and can join reconciliation once the server replay supplies a folder.
    fun reconcileFolders(): Map<String, String> = LinkedHashMap(folders.filterValues { it.isNotEmpty() })

    fun remember(id: String, folder: String): AlertUpsert {
        if (limit <= 0 || !validNotificationId(id) || folder.length > MAX_FOLDER_CHARS) {
            return AlertUpsert(false, false, emptyList())
        }
        val existed = folders.remove(id) != null
        folders[id] = folder
        return AlertUpsert(true, !existed, trimToLimit())
    }

    fun adopt(id: String): List<String> {
        if (limit <= 0 || !validNotificationId(id) || folders.containsKey(id)) return emptyList()
        folders[id] = ""
        return trimToLimit()
    }

    fun setFolder(id: String, folder: String): Boolean {
        if (!folders.containsKey(id) || folder.isEmpty() || folder.length > MAX_FOLDER_CHARS) return false
        folders[id] = folder
        return true
    }

    fun remove(id: String): Boolean = folders.remove(id) != null

    fun clear() = folders.clear()

    private fun trimToLimit(): List<String> {
        val evicted = mutableListOf<String>()
        while (folders.size > limit) {
            val oldest = folders.keys.first()
            folders.remove(oldest)
            evicted += oldest
        }
        return evicted
    }
}

internal fun latestTrackedAlert(trackedIds: List<String>, posted: Map<String, PostedAlert>): PostedAlert? =
    trackedIds.asReversed().firstNotNullOfOrNull { id ->
        posted[id]?.takeIf { it.item.id == id }
    }

internal fun alertSummaryChannel(
    trackedIds: Collection<String>,
    posted: Map<String, PostedAlert>,
    fallback: String
): String {
    val tracked = trackedIds.toSet()
    return posted.entries.asSequence()
        .filter { (id, alert) -> id in tracked && alert.item.id == id && alert.channel.startsWith(ALERT_PREFIX) }
        .map { it.value.channel }
        .minByOrNull { priorityRank(it.removePrefix(ALERT_PREFIX)) }
        ?: fallback
}

private fun priorityRank(priority: String): Int = when (priority) {
    "high" -> 0
    "normal" -> 1
    "low" -> 2
    "very-low" -> 3
    else -> 4
}

internal data class AlertSummaryContent(
    val count: Int,
    val latestId: String,
    val title: String,
    val text: String,
    val channel: String
)

// Summary metadata comes only from tracked messages that still have a live child card.
// Removed or replaced messages can never leave their sender, subject or channel behind.
internal fun alertSummaryContent(
    trackedIds: List<String>,
    posted: Map<String, PostedAlert>,
    preview: Boolean,
    fallbackChannel: String
): AlertSummaryContent? {
    if (trackedIds.isEmpty()) return null
    val latest = latestTrackedAlert(trackedIds, posted)
    val title = if (preview && latest != null) latest.item.sender.ifBlank { tr("새 메일") } else tr("새 메일")
    val text = when {
        trackedIds.size > 1 -> tr("새 메일 {1}개", trackedIds.size)
        preview && latest != null -> latest.item.subject.ifBlank { tr("제목 없음") }
        else -> tr("MailFlow에서 메일을 확인하세요.")
    }
    return AlertSummaryContent(
        count = trackedIds.size,
        latestId = latest?.item?.id.orEmpty(),
        title = title,
        text = text,
        channel = alertSummaryChannel(trackedIds, posted, fallbackChannel)
    )
}

internal enum class ArchiveFailureKind { NO_ARCHIVE_FOLDER, SERVER }

internal fun archiveFailureKind(outcome: AlertArchiveResult): ArchiveFailureKind? = when (outcome) {
    AlertArchiveResult.ARCHIVED -> null
    AlertArchiveResult.NO_ARCHIVE_FOLDER -> ArchiveFailureKind.NO_ARCHIVE_FOLDER
    AlertArchiveResult.OPEN -> ArchiveFailureKind.SERVER
}

internal fun archiveFailureTitle(): String = tr("메일을 보관하지 못했습니다")

internal fun archiveFailureText(kind: ArchiveFailureKind): String = when (kind) {
    ArchiveFailureKind.NO_ARCHIVE_FOLDER ->
        tr("이 계정에는 보관함이 없습니다. 보관함을 만든 뒤 다시 시도하거나 알림을 눌러 메일을 여세요.")
    ArchiveFailureKind.SERVER ->
        tr("서버가 보관을 확인하지 못했습니다. 잠시 후 다시 시도하거나 알림을 눌러 메일을 여세요.")
}

internal fun archiveFailureRetryLabel(): String = tr("다시 시도")

internal fun archiveFailurePublicText(): String = tr("보관하지 못했습니다. 앱에서 다시 시도하세요.")

internal fun archiveActionKey(slot: String, id: String): String = "$slot\n$id"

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
    private val imageRequests = Semaphore(2)
    private val pending = AlertTracker()
    private val posted = linkedMapOf<String, PostedAlert>()
    private val archiveActions = mutableSetOf<String>()
    private var reconcileJob: Job? = null
    private var reconcileAgain = false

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
                    if (validNotificationId(id)) dismiss(id)
                } else {
                    cancelAlertGroup()
                    resetTracking()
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
                resetTracking()
            }
            return START_NOT_STICKY
        }
        if (slot == null || !enabled) {
            resetTracking()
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
        val replayId = alerts.getString("replayId", null)
        if (listener?.isActive != true || session != slot || optIn != replayId) {
            if (session != slot) {
                resetTracking()
            }
            session = slot
            optIn = replayId
            adoptActiveAlerts()
            listener?.cancel()
            reconcileJob?.cancel()
            reconcileAgain = false
            MailNotifications.recoveryStatus = ""
            val text = tr("메일 서버에 연결하는 중")
            if (!enterForeground(slot, text)) return START_NOT_STICKY
            MailNotifications.connection = text
            listener = scope.launch {
                val api = authenticatedClient(slot) ?: return@launch
                listen(api, slot, replayId)
            }
        }
        if (command == READ_ALERT || command == ARCHIVE_ALERT) {
            val id = intent?.getStringExtra("id").orEmpty()
            if (suppliedSlot == slot && validNotificationId(id)) {
                val key = archiveActionKey(slot, id)
                if (command == ARCHIVE_ALERT && !archiveActions.add(key)) return START_STICKY
                scope.launch {
                    try {
                        val api = authenticatedClient(slot) ?: return@launch
                        applyAction(api, slot, id, command == READ_ALERT)
                    } finally {
                        if (command == ARCHIVE_ALERT) archiveActions.remove(key)
                    }
                }
            }
        } else if (command == RECONCILE_ALERTS && (suppliedSlot == null || suppliedSlot == slot)) {
            scope.launch {
                val api = authenticatedClient(slot) ?: return@launch
                reconcile(api, slot)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        archiveActions.clear()
        resetTracking()
        scope.cancel()
        MailNotifications.connection = ""
        runCatching { notifications.cancel(MONITOR_ID) }
        super.onDestroy()
    }

    private fun active(slot: String) = slot == session && slot == alerts.getString("session", null)

    private fun resetTracking() {
        pending.clear()
        posted.clear()
    }

    private fun cancelAlertGroup() {
        notifications.activeNotifications.forEach { sbn ->
            if (sbn.id == MAIL_ALERT_ID || sbn.id == MAIL_SUMMARY_ID) {
                runCatching { notifications.cancel(sbn.tag, sbn.id) }
            }
        }
    }

    // A surviving native child card can be counted again after a service process restart.
    // Its folder is attached when the replay frame arrives; until then it is not queried.
    private fun adoptActiveAlerts() {
        val active = notifications.activeNotifications
            .filter { it.id == MAIL_ALERT_ID && it.tag != null }
            .sortedBy { it.postTime }
        for (sbn in active) {
            val id = sbn.tag ?: continue
            if (pending.contains(id)) continue
            pending.adopt(id).forEach { evicted ->
                notifications.cancel(evicted, MAIL_ALERT_ID)
                posted.remove(evicted)
            }
        }
    }

    private fun rememberTracked(item: IncomingMail, refresh: Boolean = true): AlertUpsert {
        val change = pending.remember(item.id, item.folder)
        if (!change.accepted) return change
        for (evicted in change.evicted) {
            notifications.cancel(evicted, MAIL_ALERT_ID)
            posted.remove(evicted)
        }
        if (refresh) refreshSummary()
        return change
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(MONITOR_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(MONITOR_ID, notification)
        }
    }

    private fun failForeground(message: String) {
        resetTracking()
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
            resetTracking()
            MailNotifications.clear(this)
            return null
        }
        return HttpMailApi(record.first, record.second) {
            scope.launch {
                if (active(slot)) {
                    resetTracking()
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
                api.rawEvents(replayId) { alerts.getString("replayId", null) != replayId }.collect { event ->
                    if (!active(slot) || replayId != optIn) return@collect
                    when (event.str("type")) {
                        "connected" -> {
                            backoff = 2000L
                            status(slot, tr("새 메일 알림을 받는 중"))
                            if (replayId != null) MailNotifications.recoveryStatus = tr("서버가 복구를 지원하면 연결 시 놓친 알림을 확인합니다.")
                            reconcile(api, slot)
                        }
                        "session_check" -> {
                            resetTracking()
                            MailNotifications.pause(this@NotificationService)
                        }
                        "android_alerts" -> if (replayId != null) {
                            notificationReplay(event)?.let { resume(api, slot, it) }
                        }
                        "android_alerts_unavailable" -> if (replayId != null) {
                            MailNotifications.recoveryStatus = tr("연결이 복구됐지만 놓친 알림을 확인하지 못했습니다.")
                        }
                        "new_messages" -> {
                            val rows = incomingMail(event)
                            val count = event.optInt("alertCount", event.optInt("count", rows.size))
                            display(api, slot, rows, totalCount = count)
                            reconcile(api, slot)
                        }
                        "message_flags" -> {
                            val read = readNotificationIds(event)
                            if (read.isNotEmpty()) {
                                // A delayed duplicate of an already-read message must not post later.
                                MailNotifications.rememberSeen(this@NotificationService, read)
                                read.forEach(::dismiss)
                            }
                            reconcile(api, slot)
                        }
                        "rules_run_complete" -> {
                            val owner = ruleRunOwnerFromPrefs(alerts.getString("owner", null), api.origin)
                            if (owner != null) RuleRun.backgroundComplete(owner, event)
                            reconcile(api, slot)
                        }
                        "flags_synced", "folder_updated", "folder_emptied", "sync_complete" ->
                            reconcile(api, slot)
                    }
                }
                true
            }
            if (ended == true && active(slot)) {
                status(slot, tr("연결이 끊어졌습니다. 다시 연결하는 중"))
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }

    private fun action(slot: String, action: String, id: String = ""): PendingIntent {
        val target = Intent(this, NotificationService::class.java).setAction(action)
            .putExtra("session", slot).putExtra("id", id)
        // PendingIntent equality ignores extras. The category prevents hash collisions
        // from redirecting a mail action to a different message.
        target.addCategory("mail.$id")
        return PendingIntent.getService(this, 0, target, ACTION_FLAGS)
    }

    private fun open(slot: String, id: String = "", reply: Boolean = false): PendingIntent {
        val target = Intent(this, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .setAction(OPEN_ALERT).putExtra("session", slot).putExtra("id", id)
            .putExtra("reply", reply)
        target.addCategory("mail.$id")
        if (reply) target.addCategory("mail.reply")
        return PendingIntent.getActivity(this, 0, target, ACTION_FLAGS)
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

    private suspend fun resume(api: MailApi, slot: String, replay: NotificationReplay) {
        val visible = notifications.activeNotifications.filter { it.id == MAIL_ALERT_ID }.mapNotNull { it.tag }.toSet()
        // Reattach native cards left from before a process restart using the server's folders.
        for (row in replay.current) {
            if (row.id !in visible) continue
            if (pending.contains(row.id)) pending.setFolder(row.id, row.folder)
            else rememberTracked(row, refresh = false)
        }
        posted.keys.retainAll(visible)
        replay.outdated.forEach(::dismiss)
        val missed = MailNotifications.freshRows(this, replay.current).filterNot { it.id in visible }
        // Only the newest five get native child cards. Every eligible missed ID joins the
        // bounded group so the summary count stays accurate beyond those visible cards.
        display(
            api, slot, missed.takeLast(MAX_ACTIVE_ALERTS),
            recovered = true, totalCount = missed.size, trackedRows = missed
        )
        if (!active(slot)) return
        MailNotifications.rememberSeen(this, replay.current.map { it.id } + replay.outdated)
        MailNotifications.recoveryStatus = when {
            missed.size > MAX_ACTIVE_ALERTS ->
                tr("놓친 메일 {1}개 중 최근 5개에 알림을 표시했습니다.", missed.size)
            missed.isNotEmpty() -> tr("놓친 메일 {1}개의 알림을 복구했습니다.", missed.size)
            else -> tr("연결이 끊긴 동안 놓친 새 메일이 없습니다.")
        }
        if (missed.size > MAX_ACTIVE_ALERTS) status(slot, MailNotifications.recoveryStatus)
        refreshSummary()
    }

    private suspend fun display(
        api: MailApi,
        slot: String,
        rows: List<IncomingMail>,
        recovered: Boolean = false,
        totalCount: Int = rows.size,
        trackedRows: List<IncomingMail> = rows
    ) {
        if (rows.isEmpty() && trackedRows.isEmpty()) return
        val fresh = MailNotifications.freshRows(this, rows)
        val freshTracked = if (trackedRows === rows) fresh else MailNotifications.freshRows(this, trackedRows)
        if (fresh.isEmpty() && freshTracked.isEmpty()) return
        // While the app is visible and unlocked the snackbar and in-app sound are the
        // single delivery path. The OS notification is skipped, so the same mail is
        // not announced twice.
        if (MailNotifications.isForeground(this)) {
            if (fresh.isEmpty()) return
            val announcement = foregroundAnnouncement(fresh, maxOf(totalCount, fresh.size)) ?: return
            MailNotifications.rememberSeen(this, fresh.map { it.id })
            MailNotifications.deliverForeground(MailNotifications.foregroundOwner, announcement)
            return
        }
        val visibleIds = fresh.map { it.id }.toSet()
        var hiddenTracked = false
        for (item in freshTracked) {
            if (item.id in visibleIds) continue
            if (rememberTracked(item, refresh = false).accepted) hiddenTracked = true
        }
        if (fresh.isEmpty()) {
            if (hiddenTracked) refreshSummary()
            return
        }
        val priorities = JSONObject(alerts.getString("priorities", "{}") ?: "{}")
        for (item in fresh) {
            if (!active(slot)) return
            // Older servers omit category. No extra requests are needed with
            // uniform priority, nor when the server supplied the classification.
            val category = if (item.category == null &&
                categories.keys.map { notificationPriority(priorities, it) }.distinct().size > 1
            ) {
                try {
                    val row = api.request("GET", "/mail/messages/${item.id}") as JSONObject
                    if (row.read || row.str("folder") != item.folder) continue
                    row.str("category")
                } catch (e: CancellationException) { throw e }
                catch (e: ApiError) {
                    if (e.status == 401 || e.status == 423) return
                    if (e.status == 404) continue
                    "primary"
                } catch (_: Exception) { "primary" }
            } else item.category.orEmpty()
            if (!active(slot)) return
            val priority = notificationPriority(priorities, category)
            post(api, slot, item, "$ALERT_PREFIX$priority", quiet = recovered && item != fresh.last())
            if (!active(slot)) return
            MailNotifications.rememberSeen(this, listOf(item.id))
        }
    }

    private fun senderIcon(name: String): Bitmap {
        val colors = if (Build.VERSION.SDK_INT >= 31) dynamicLightColorScheme(this) else lightColorScheme()
        val size = (resources.displayMetrics.density * 48).toInt().coerceIn(48, 192)
        val image = createBitmap(size, size)
        val canvas = android.graphics.Canvas(image)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val center = size / 2f
        paint.color = colors.primaryContainer.toArgb()
        canvas.drawCircle(center, center, center, paint)
        paint.color = colors.onPrimaryContainer.toArgb()
        paint.textAlign = android.graphics.Paint.Align.CENTER
        paint.textSize = size * 0.46f
        canvas.drawText(initial(name.trim()), center, center - (paint.ascent() + paint.descent()) / 2, paint)
        return image
    }

    private fun showPictures() = alerts.getBoolean("preview", false) && alerts.getBoolean("images", true) &&
        alerts.getBoolean("avatarAllowed", true)

    // Reuse the server's cached notification avatars only. Never resolve a
    // sender's address locally or contact a third party to decorate an alert.
    private suspend fun senderPhoto(api: MailApi, id: String): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val image = ByteArrayOutputStream()
            api.download("/notification-avatar/android/$id", LimitedAttachmentStream(image, 256 * 1024))
            val bytes = image.toByteArray()
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
            if (info.outWidth !in 1..192 || info.outHeight !in 1..192 || info.outMimeType != "image/png") null
            else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    // Lock-screen public version never contains sender, subject or mail actions.
    private fun publicNotification(slot: String, id: String): Notification =
        NotificationCompat.Builder(this, CONNECTION_CHANNEL)
            .setSmallIcon(R.drawable.notification_mail)
            .setContentTitle(tr("새 메일"))
            .setContentText(tr("MailFlow에서 메일을 확인하세요."))
            .setContentIntent(open(slot, id))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .build()

    private fun capActiveAlerts(incoming: String) {
        val active = notifications.activeNotifications.filter { it.id == MAIL_ALERT_ID && it.tag != null }
        if (active.any { it.tag == incoming }) return
        var excess = active.size - (MAX_ACTIVE_ALERTS - 1)
        if (excess <= 0) return
        val oldest = active.sortedBy { it.postTime }
        for (sbn in oldest) {
            if (excess <= 0) break
            val tag = sbn.tag ?: continue
            notifications.cancel(tag, MAIL_ALERT_ID)
            // The card becomes hidden beyond the five visible children, but the message
            // stays in the bounded group so the summary count remains truthful.
            posted.remove(tag)
            excess--
        }
    }

    private fun refreshSummary() {
        val slot = session ?: return
        val active = notifications.activeNotifications.filter { it.id == MAIL_ALERT_ID && it.tag != null }
        val activeIds = active.mapNotNull { it.tag }.toSet()
        val visibleMetadata = posted.filterKeys { it in activeIds && pending.contains(it) }
        val priorities = JSONObject(alerts.getString("priorities", "{}") ?: "{}")
        val fallbackChannel = "$ALERT_PREFIX${notificationPriority(priorities, "primary")}"
        val summary = alertSummaryContent(
            pending.ids(), visibleMetadata, alerts.getBoolean("preview", false), fallbackChannel
        ) ?: run {
            notifications.cancel(SUMMARY_TAG, MAIL_SUMMARY_ID)
            return
        }
        val unread = alerts.getInt("unread", -1).takeIf { it >= 0 }
        val badge = appBadgeNumber(alerts.getBoolean("badge", true), unread)
        val builder = NotificationCompat.Builder(this, summary.channel)
            .setSmallIcon(R.drawable.notification_mail)
            .setContentTitle(summary.title)
            .setContentText(summary.text)
            .setContentIntent(open(slot, summary.latestId))
            .setDeleteIntent(action(slot, DELETE_SUMMARY))
            .setGroup(ALERT_GROUP)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification(slot, summary.latestId))
            .setAutoCancel(true)
            .setShowWhen(false)
            .apply { if (badge != null) setNumber(badge) }
        notifications.notify(SUMMARY_TAG, MAIL_SUMMARY_ID, builder.build())
    }

    private fun post(api: MailApi, slot: String, item: IncomingMail, channel: String, quiet: Boolean) {
        if (!active(slot)) return
        if (MailNotifications.isForeground(this)) {
            val announcement = foregroundAnnouncement(listOf(item), 1) ?: return
            MailNotifications.rememberSeen(this, listOf(item.id))
            MailNotifications.deliverForeground(MailNotifications.foregroundOwner, announcement)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            resetTracking()
            MailNotifications.pause(this)
            return
        }
        ensureNotificationChannels(this, alerts.getBoolean("badge", true))
        val id = item.id
        val change = rememberTracked(item, refresh = false)
        if (!change.accepted) return
        val updatingVisible = !change.added &&
            notifications.activeNotifications.any { it.id == MAIL_ALERT_ID && it.tag == id }
        val preview = alerts.getBoolean("preview", false)
        val unread = alerts.getInt("unread", -1).takeIf { it >= 0 }
        val badge = appBadgeNumber(alerts.getBoolean("badge", true), unread)
        val title = item.sender.ifBlank { tr("새 메일") }
        val subject = item.subject.ifBlank { tr("제목 없음") }
        val builder = NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.notification_mail)
            .setCategory(NotificationCompat.CATEGORY_EMAIL)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setGroup(ALERT_GROUP)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setPublicVersion(publicNotification(slot, id))
            .apply {
                if (preview) {
                    setLargeIcon(senderIcon(item.sender))
                    setStyle(NotificationCompat.BigTextStyle().bigText(subject))
                }
                if (quiet || updatingVisible) setSilent(true)
                if (badge != null) setNumber(badge)
            }
            .setContentTitle(if (preview) title else tr("새 메일"))
            .setContentText(if (preview) subject else tr("MailFlow에서 메일을 확인하세요."))
            .setContentIntent(open(slot, id))
            .setDeleteIntent(action(slot, DELETE_ALERT, id))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(24 * 60 * 60_000L)
            .addAction(NotificationCompat.Action.Builder(0, tr("답장"), open(slot, id, reply = true))
                .setAuthenticationRequired(true).build())
            .addAction(NotificationCompat.Action.Builder(0, tr("읽음으로 표시"), action(slot, READ_ALERT, id))
                .setAuthenticationRequired(true).build())
            .addAction(NotificationCompat.Action.Builder(0, tr("보관"), action(slot, ARCHIVE_ALERT, id))
                .setAuthenticationRequired(true).build())
        capActiveAlerts(id)
        notifications.notify(id, MAIL_ALERT_ID, builder.build())
        posted.remove(id)
        posted[id] = PostedAlert(item, channel)
        refreshSummary()
        if (showPictures()) scope.launch {
            val photo = imageRequests.withPermit {
                if (active(slot) && showPictures() && pending.contains(id)) senderPhoto(api, id) else null
            } ?: return@launch
            if (active(slot) && showPictures() && pending.contains(id) &&
                posted[id]?.item?.id == id &&
                notifications.activeNotifications.any { it.id == MAIL_ALERT_ID && it.tag == id }) {
                notifications.notify(id, MAIL_ALERT_ID, builder.setLargeIcon(photo).build())
            }
        }
    }

    private fun dismiss(id: String) {
        notifications.cancel(id, MAIL_ALERT_ID)
        notifications.cancel("$FAILED_TAG_PREFIX-$id", ALERT_FAILED_ID)
        pending.remove(id)
        posted.remove(id)
        refreshSummary()
    }

    private fun prune() {
        val visible = notifications.activeNotifications.filter { it.id == MAIL_ALERT_ID && it.tag != null }
            .mapNotNull { it.tag }.toSet()
        val vanished = posted.keys.filterNot { it in visible }
        for (id in vanished) {
            pending.remove(id)
            posted.remove(id)
        }
        posted.keys.retainAll(visible)
        val unknownGone = pending.ids().filter { pending.folder(it).isNullOrEmpty() && it !in visible }
        unknownGone.forEach { pending.remove(it) }
        val summaryAlive = notifications.activeNotifications.any { it.id == MAIL_SUMMARY_ID }
        if (!pending.isEmpty() && visible.isEmpty() && !summaryAlive) resetTracking()
        refreshSummary()
    }

    private fun updateUnread(count: Int) {
        NotificationBadge.sync(this, count.coerceAtLeast(0), alerts.getBoolean("badge", true))
        refreshSummary()
    }

    private fun reconcile(api: MailApi, slot: String) {
        if (!active(slot)) return
        if (reconcileJob?.isActive == true) {
            reconcileAgain = true
            return
        }
        reconcileJob = scope.launch {
            var first = true
            while (active(slot)) {
                reconcileAgain = false
                if (first) {
                    delay(600)
                    first = false
                }
                if (!active(slot)) return@launch
                prune()
                val query = pending.reconcileFolders()
                val request = JSONArray(query.map { (id, folder) -> json("id" to id, "folder" to folder) })
                try {
                    val response = api.request("POST", "/mail/messages/still-new", json("messages" to request)) as? JSONObject
                        ?: break
                    val outcome = stillNewOutcome(query.keys, response) ?: break
                    if (!active(slot)) return@launch
                    outcome.unreadCount?.let(::updateUnread)
                    (query.keys - outcome.stillNew).forEach(::dismiss)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Keep alerts unless the server confirms a change. */ break }
                if (!reconcileAgain) break
            }
        }
    }

    private fun postArchiveFailure(slot: String, id: String, kind: ArchiveFailureKind) {
        if (!active(slot)) return
        ensureNotificationChannels(this, alerts.getBoolean("badge", true))
        val public = NotificationCompat.Builder(this, ACTION_CHANNEL)
            .setSmallIcon(R.drawable.notification_mail)
            .setContentTitle(tr("MailFlow"))
            .setContentText(archiveFailurePublicText())
            .setContentIntent(open(slot, id))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .build()
        val retry = action(slot, ARCHIVE_ALERT, id)
        val message = archiveFailureText(kind)
        val builder = NotificationCompat.Builder(this, ACTION_CHANNEL)
            .setSmallIcon(R.drawable.notification_mail)
            .setContentTitle(archiveFailureTitle())
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(open(slot, id))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setTimeoutAfter(24 * 60 * 60_000L)
            .addAction(NotificationCompat.Action.Builder(0, archiveFailureRetryLabel(), retry)
                .setAuthenticationRequired(true).build())
        notifications.notify("$FAILED_TAG_PREFIX-$id", ALERT_FAILED_ID, builder.build())
    }

    private suspend fun applyAction(api: MailApi, slot: String, id: String, read: Boolean) {
        if (getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false) return
        if (!active(slot) || notifications.activeNotifications.none { it.tag == id && it.id == MAIL_ALERT_ID }) return
        val payload = json("ids" to JSONArray().put(id))
        try {
            if (read) {
                api.request("POST", "/mail/messages/bulk-read", payload.put("read", true))
                if (active(slot)) dismiss(id)
            } else {
                val result = api.request("POST", "/mail/messages/bulk-archive", payload) as JSONObject
                when (val failure = archiveFailureKind(alertArchiveOutcome(result, id))) {
                    null -> if (active(slot)) dismiss(id)
                    // Keep the mail card actionable for retry and report the failure separately.
                    else -> if (active(slot)) postArchiveFailure(slot, id, failure)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Network/server failures also retain the card and show a retryable, PII-free failure.
            if (!read && active(slot)) postArchiveFailure(slot, id, ArchiveFailureKind.SERVER)
        }
    }
}
