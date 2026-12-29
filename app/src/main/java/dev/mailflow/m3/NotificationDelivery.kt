package dev.mailflow.m3

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

private const val ACTION_FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
private const val SUMMARY_TAG = "summary"
private const val FAILED_TAG_PREFIX = "action-failed"
internal const val DELETE_ALERT = "dev.mailflow.m3.DELETE_ALERT"
internal const val DELETE_SUMMARY = "dev.mailflow.m3.DELETE_SUMMARY"
internal const val MAX_ACTIVE_ALERTS = 5
internal const val MAX_TRACKED_ALERTS = 100

internal data class PostedAlert(val item: IncomingMail, val channel: String)

internal data class AlertUpsert(val accepted: Boolean, val added: Boolean, val evicted: List<String>)

internal class AlertTracker(private val limit: Int = MAX_TRACKED_ALERTS) {
    // Ordered oldest to newest. Only opaque message IDs and their folder paths stay here.
    private val folders = linkedMapOf<String, String>()

    // True when a displayed batch was clipped by the push/event limit, so the tracked IDs
    // are only a lower bound for the new mail that arrived. Kept while confirmed IDs remain.
    var incomplete: Boolean = false
        private set

    val size get() = folders.size
    fun isEmpty() = folders.isEmpty()
    fun ids(): List<String> = folders.keys.toList()
    fun contains(id: String) = folders.containsKey(id)
    fun folder(id: String): String? = folders[id]
    // Entries without a folder are visible cards adopted after a process restart; they can be
    // shown and counted, and can join reconciliation once the server replay supplies a folder.
    fun reconcileFolders(): Map<String, String> = LinkedHashMap(folders.filterValues { it.isNotEmpty() })

    fun remember(id: String, folder: String, incomplete: Boolean = false): AlertUpsert {
        if (limit <= 0 || !validNotificationId(id) || folder.length > MAX_FOLDER_CHARS) {
            return AlertUpsert(false, false, emptyList())
        }
        val existed = folders.remove(id) != null
        folders[id] = folder
        if (incomplete) this.incomplete = true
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

    fun remove(id: String): Boolean {
        val removed = folders.remove(id) != null
        if (folders.isEmpty()) incomplete = false
        return removed
    }

    fun clear() {
        folders.clear()
        incomplete = false
    }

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
    val channel: String,
    val incomplete: Boolean = false
)

// Summary metadata comes only from tracked messages that still have a live child card.
// Removed or replaced messages can never leave their sender, subject or channel behind.
internal fun alertSummaryContent(
    trackedIds: List<String>,
    posted: Map<String, PostedAlert>,
    preview: Boolean,
    fallbackChannel: String,
    incomplete: Boolean = false
): AlertSummaryContent? {
    if (trackedIds.isEmpty()) return null
    val latest = latestTrackedAlert(trackedIds, posted)
    val title = if (preview && latest != null) latest.item.sender.ifBlank { tr("새 메일") } else tr("새 메일")
    val text = when {
        incomplete -> tr("새 메일 {1}개 이상", trackedIds.size)
        trackedIds.size > 1 -> tr("새 메일 {1}개", trackedIds.size)
        preview && latest != null -> latest.item.subject.ifBlank { tr("제목 없음") }
        else -> tr("MailFlow에서 메일을 확인하세요.")
    }
    return AlertSummaryContent(
        count = trackedIds.size,
        latestId = latest?.item?.id.orEmpty(),
        title = title,
        text = text,
        channel = alertSummaryChannel(trackedIds, posted, fallbackChannel),
        incomplete = incomplete
    )
}

// A clipped alert batch only proves a lower bound for new mail. Use the server's stored
// unread total when it is available and at least the confirmed count, but never invent a
// number when neither a count nor a clipped batch exists.
internal fun incompleteAlertUnread(incomplete: Boolean, trackedCount: Int, storedUnread: Int?): Int? {
    val stored = storedUnread?.takeIf { it >= 0 }
    if (!incomplete) return stored
    val lowerBound = trackedCount.coerceAtLeast(0)
    return maxOf(stored ?: 0, lowerBound).takeIf { it > 0 || stored != null }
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
 * Main-thread card/summary delivery state shared by the direct WebSocket service and the
 * push receiver path. Push and direct delivery each own an instance, so neither can post,
 * dismiss or reconcile the other transport's in-flight work by accident.
 */
internal class NotificationDeliveryEngine(
    val app: Application,
    private val scope: CoroutineScope,
    private val directService: Boolean,
    private val activeSlot: (String) -> Boolean,
    private val onCardChanged: (String) -> Unit = {}
) {
    private val imageRequests = Semaphore(2)
    private val pending = AlertTracker()
    private val posted = linkedMapOf<String, PostedAlert>()
    private val archiveActions = mutableSetOf<String>()
    private var reconcileJob: Job? = null
    private var reconcileAgain = false

    var session: String? = null
        private set

    fun bind(slot: String) {
        if (session != slot) {
            cancelReconcile()
            resetTracking()
        }
        session = slot
        adoptActiveAlerts()
    }

    fun resetTracking() {
        pending.clear()
        posted.clear()
    }

    fun reset() {
        cancelReconcile()
        archiveActions.clear()
        session = null
        resetTracking()
    }

    fun release() {
        cancelReconcile()
        archiveActions.clear()
        resetTracking()
    }

    fun cancelReconcile() {
        reconcileJob?.cancel()
        reconcileJob = null
        reconcileAgain = false
    }

    fun beginArchive(slot: String, id: String): Boolean = archiveActions.add(archiveActionKey(slot, id))

    fun endArchive(slot: String, id: String) {
        archiveActions.remove(archiveActionKey(slot, id))
    }

    fun visibleCardIds(): List<String> =
        app.notifications.activeNotifications
            .filter { it.id == MAIL_ALERT_ID && it.tag != null && validNotificationId(it.tag) }
            .sortedBy { it.postTime }
            .mapNotNull { it.tag }

    fun cancelAlertGroup() {
        var canceled = false
        app.notifications.activeNotifications.forEach { sbn ->
            if (sbn.id == MAIL_ALERT_ID || sbn.id == MAIL_SUMMARY_ID) {
                runCatching { app.notifications.cancel(sbn.tag, sbn.id) }
                canceled = true
            }
        }
        if (canceled) notifyCardChanged()
    }

    // A surviving native child card can be counted again after a process restart.
    // Its folder is attached when the server replay or a later frame arrives; until then
    // it is not queried.
    private fun adoptActiveAlerts() {
        val active = app.notifications.activeNotifications
            .filter { it.id == MAIL_ALERT_ID && it.tag != null }
            .sortedBy { it.postTime }
        for (sbn in active) {
            val id = sbn.tag ?: continue
            if (pending.contains(id)) continue
            pending.adopt(id).forEach { evicted ->
                app.notifications.cancel(evicted, MAIL_ALERT_ID)
                posted.remove(evicted)
            }
        }
    }

    private fun rememberTracked(item: IncomingMail, refresh: Boolean = true, incomplete: Boolean = false): AlertUpsert {
        val change = pending.remember(item.id, item.folder, incomplete)
        if (!change.accepted) return change
        for (evicted in change.evicted) {
            app.notifications.cancel(evicted, MAIL_ALERT_ID)
            posted.remove(evicted)
        }
        if (refresh) refreshSummary()
        return change
    }

    private fun notifyCardChanged(slot: String? = session) {
        if (slot == null) return
        runCatching { onCardChanged(slot) }
    }

    private fun action(slot: String, action: String, id: String = ""): PendingIntent {
        val target = Intent(
            app,
            if (directService) NotificationService::class.java else PushActionReceiver::class.java
        ).setAction(action)
            .putExtra("session", slot).putExtra("id", id)
        // PendingIntent equality ignores extras. The category prevents hash collisions
        // from redirecting a mail action to a different message.
        target.addCategory("mail.$id")
        return if (directService) {
            PendingIntent.getService(app, 0, target, ACTION_FLAGS)
        } else {
            PendingIntent.getBroadcast(app, 0, target, ACTION_FLAGS)
        }
    }

    private fun open(slot: String, id: String = "", reply: Boolean = false): PendingIntent {
        val target = Intent(app, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .setAction(OPEN_ALERT).putExtra("session", slot).putExtra("id", id)
            .putExtra("reply", reply)
        target.addCategory("mail.$id")
        if (reply) target.addCategory("mail.reply")
        return PendingIntent.getActivity(app, 0, target, ACTION_FLAGS)
    }

    suspend fun resume(
        api: MailApi,
        slot: String,
        replay: NotificationReplay,
        onStatus: (String, String) -> Unit = { _, _ -> }
    ) {
        val visible = app.notifications.activeNotifications
            .filter { it.id == MAIL_ALERT_ID }.mapNotNull { it.tag }.toSet()
        // Reattach native cards left from before a process restart using the server's folders.
        for (row in replay.current) {
            if (row.id !in visible) continue
            if (pending.contains(row.id)) pending.setFolder(row.id, row.folder)
            else rememberTracked(row, refresh = false)
        }
        posted.keys.retainAll(visible)
        replay.outdated.forEach(::dismiss)
        val missed = MailNotifications.freshRows(app, replay.current).filterNot { it.id in visible }
        // Only the newest five get native child cards. Every eligible missed ID joins the
        // bounded group so the summary count stays accurate beyond those visible cards.
        display(
            api, slot, missed.takeLast(MAX_ACTIVE_ALERTS),
            recovered = true, totalCount = missed.size, trackedRows = missed
        )
        if (!activeSlot(slot)) return
        MailNotifications.rememberSeen(app, replay.current.map { it.id } + replay.outdated)
        MailNotifications.recoveryStatus = when {
            missed.size > MAX_ACTIVE_ALERTS ->
                tr("놓친 메일 {1}개 중 최근 5개에 알림을 표시했습니다.", missed.size)
            missed.isNotEmpty() -> tr("놓친 메일 {1}개의 알림을 복구했습니다.", missed.size)
            else -> tr("연결이 끊긴 동안 놓친 새 메일이 없습니다.")
        }
        if (missed.size > MAX_ACTIVE_ALERTS) onStatus(slot, MailNotifications.recoveryStatus)
        refreshSummary()
    }

    suspend fun display(
        api: MailApi,
        slot: String,
        rows: List<IncomingMail>,
        recovered: Boolean = false,
        totalCount: Int = rows.size,
        trackedRows: List<IncomingMail> = rows,
        incomplete: Boolean = false
    ) {
        if (rows.isEmpty() && trackedRows.isEmpty()) return
        val fresh = MailNotifications.freshRows(app, rows)
        val freshTracked = if (trackedRows === rows) fresh else MailNotifications.freshRows(app, trackedRows)
        if (fresh.isEmpty() && freshTracked.isEmpty()) return
        // While the app is visible and unlocked the snackbar and in-app sound are the
        // single delivery path. The OS notification is skipped, so the same mail is
        // not announced twice.
        if (MailNotifications.isForeground(app)) {
            if (fresh.isEmpty()) return
            val announcement = foregroundAnnouncement(fresh, maxOf(totalCount, fresh.size)) ?: return
            MailNotifications.rememberSeen(app, fresh.map { it.id })
            MailNotifications.deliverForeground(MailNotifications.foregroundOwner, announcement)
            return
        }
        // The push payload may mark a clipped batch, or a websocket alert may carry more
        // alerts (alertCount) than the newest five rows it includes. Keep tracking the
        // confirmed rows and tell the summary/badge that the count is only a lower bound.
        val clipped = incomplete || totalCount > trackedRows.size
        val visibleIds = fresh.map { it.id }.toSet()
        var hiddenTracked = false
        for (item in freshTracked) {
            if (item.id in visibleIds) continue
            if (rememberTracked(item, refresh = false, incomplete = clipped).accepted) hiddenTracked = true
        }
        if (fresh.isEmpty()) {
            if (hiddenTracked) refreshSummary()
            return
        }
        val priorities = JSONObject(app.alerts.getString("priorities", "{}") ?: "{}")
        for (item in fresh) {
            if (!activeSlot(slot)) return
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
            if (!activeSlot(slot)) return
            val priority = notificationPriority(priorities, category)
            post(api, slot, item, "$ALERT_PREFIX$priority", quiet = recovered && item != fresh.last(), incomplete = clipped)
            if (!activeSlot(slot)) return
            MailNotifications.rememberSeen(app, listOf(item.id))
        }
    }

    private fun senderIcon(name: String): Bitmap {
        val colors = if (Build.VERSION.SDK_INT >= 31) dynamicLightColorScheme(app) else lightColorScheme()
        val size = (app.resources.displayMetrics.density * 48).toInt().coerceIn(48, 192)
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

    private fun showPictures() = app.alerts.getBoolean("preview", false) &&
        app.alerts.getBoolean("images", true) && app.alerts.getBoolean("avatarAllowed", true)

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
        NotificationCompat.Builder(app, CONNECTION_CHANNEL)
            .setSmallIcon(R.drawable.notification_mail)
            .setContentTitle(tr("새 메일"))
            .setContentText(tr("MailFlow에서 메일을 확인하세요."))
            .setContentIntent(open(slot, id))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .build()

    private fun capActiveAlerts(incoming: String) {
        val active = app.notifications.activeNotifications.filter { it.id == MAIL_ALERT_ID && it.tag != null }
        if (active.any { it.tag == incoming }) return
        var excess = active.size - (MAX_ACTIVE_ALERTS - 1)
        if (excess <= 0) return
        val oldest = active.sortedBy { it.postTime }
        for (sbn in oldest) {
            if (excess <= 0) break
            val tag = sbn.tag ?: continue
            app.notifications.cancel(tag, MAIL_ALERT_ID)
            // The card becomes hidden beyond the five visible children, but the message
            // stays in the bounded group so the summary count remains truthful.
            posted.remove(tag)
            excess--
        }
    }

    private fun refreshSummary() {
        val slot = session ?: return
        val active = app.notifications.activeNotifications.filter { it.id == MAIL_ALERT_ID && it.tag != null }
        val activeIds = active.mapNotNull { it.tag }.toSet()
        val visibleMetadata = posted.filterKeys { it in activeIds && pending.contains(it) }
        val priorities = JSONObject(app.alerts.getString("priorities", "{}") ?: "{}")
        val fallbackChannel = "$ALERT_PREFIX${notificationPriority(priorities, "primary")}"
        val summary = alertSummaryContent(
            pending.ids(), visibleMetadata, app.alerts.getBoolean("preview", false), fallbackChannel,
            incomplete = pending.incomplete
        ) ?: run {
            app.notifications.cancel(SUMMARY_TAG, MAIL_SUMMARY_ID)
            return
        }
        val stored = app.alerts.getInt("unread", -1).takeIf { it >= 0 }
        val unread = incompleteAlertUnread(pending.incomplete, pending.size, stored)
        val badge = appBadgeNumber(app.alerts.getBoolean("badge", true), unread)
        val builder = NotificationCompat.Builder(app, summary.channel)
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
        app.notifications.notify(SUMMARY_TAG, MAIL_SUMMARY_ID, builder.build())
    }

    private fun post(api: MailApi, slot: String, item: IncomingMail, channel: String, quiet: Boolean, incomplete: Boolean = false) {
        if (!activeSlot(slot)) return
        if (MailNotifications.isForeground(app)) {
            val announcement = foregroundAnnouncement(listOf(item), 1) ?: return
            MailNotifications.rememberSeen(app, listOf(item.id))
            MailNotifications.deliverForeground(MailNotifications.foregroundOwner, announcement)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            resetTracking()
            MailNotifications.pause(app)
            return
        }
        ensureNotificationChannels(app, app.alerts.getBoolean("badge", true))
        val id = item.id
        val change = rememberTracked(item, refresh = false, incomplete = incomplete)
        if (!change.accepted) return
        val updatingVisible = !change.added &&
            app.notifications.activeNotifications.any { it.id == MAIL_ALERT_ID && it.tag == id }
        val preview = app.alerts.getBoolean("preview", false)
        val stored = app.alerts.getInt("unread", -1).takeIf { it >= 0 }
        val unread = incompleteAlertUnread(pending.incomplete, pending.size, stored)
        val badge = appBadgeNumber(app.alerts.getBoolean("badge", true), unread)
        val title = item.sender.ifBlank { tr("새 메일") }
        val subject = item.subject.ifBlank { tr("제목 없음") }
        val builder = NotificationCompat.Builder(app, channel)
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
        app.notifications.notify(id, MAIL_ALERT_ID, builder.build())
        posted.remove(id)
        posted[id] = PostedAlert(item, channel)
        refreshSummary()
        notifyCardChanged(slot)
        if (showPictures()) scope.launch {
            val photo = imageRequests.withPermit {
                if (activeSlot(slot) && showPictures() && pending.contains(id)) senderPhoto(api, id) else null
            } ?: return@launch
            if (activeSlot(slot) && showPictures() && pending.contains(id) &&
                posted[id]?.item?.id == id &&
                app.notifications.activeNotifications.any { it.id == MAIL_ALERT_ID && it.tag == id }) {
                app.notifications.notify(id, MAIL_ALERT_ID, builder.setLargeIcon(photo).build())
            }
        }
    }

    fun dismiss(id: String) {
        app.notifications.cancel(id, MAIL_ALERT_ID)
        app.notifications.cancel("$FAILED_TAG_PREFIX-$id", ALERT_FAILED_ID)
        pending.remove(id)
        posted.remove(id)
        refreshSummary()
        notifyCardChanged()
    }

    private fun prune() {
        val visible = app.notifications.activeNotifications
            .filter { it.id == MAIL_ALERT_ID && it.tag != null }
            .mapNotNull { it.tag }.toSet()
        val vanished = posted.keys.filterNot { it in visible }
        for (id in vanished) {
            pending.remove(id)
            posted.remove(id)
        }
        posted.keys.retainAll(visible)
        val unknownGone = pending.ids().filter { pending.folder(it).isNullOrEmpty() && it !in visible }
        unknownGone.forEach { pending.remove(it) }
        val summaryAlive = app.notifications.activeNotifications.any { it.id == MAIL_SUMMARY_ID }
        if (!pending.isEmpty() && visible.isEmpty() && !summaryAlive) resetTracking()
        refreshSummary()
        if (vanished.isNotEmpty() || unknownGone.isNotEmpty()) notifyCardChanged()
    }

    fun updateUnread(count: Int) {
        NotificationBadge.sync(app, count.coerceAtLeast(0), app.alerts.getBoolean("badge", true))
        refreshSummary()
    }

    fun reconcile(api: MailApi, slot: String) {
        if (!activeSlot(slot)) return
        if (reconcileJob?.isActive == true) {
            reconcileAgain = true
            return
        }
        reconcileJob = scope.launch {
            var first = true
            while (activeSlot(slot)) {
                reconcileAgain = false
                if (first) {
                    delay(600)
                    first = false
                }
                if (!activeSlot(slot)) return@launch
                prune()
                val query = pending.reconcileFolders()
                val request = JSONArray(query.map { (id, folder) -> json("id" to id, "folder" to folder) })
                try {
                    val response = api.request("POST", "/mail/messages/still-new", json("messages" to request)) as? JSONObject
                        ?: break
                    val outcome = stillNewOutcome(query.keys, response) ?: break
                    if (!activeSlot(slot)) return@launch
                    outcome.unreadCount?.let(::updateUnread)
                    (query.keys - outcome.stillNew).forEach(::dismiss)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Keep alerts unless the server confirms a change. */ break }
                if (!reconcileAgain) break
            }
        }
    }

    private fun postArchiveFailure(slot: String, id: String, kind: ArchiveFailureKind) {
        if (!activeSlot(slot)) return
        ensureNotificationChannels(app, app.alerts.getBoolean("badge", true))
        val public = NotificationCompat.Builder(app, ACTION_CHANNEL)
            .setSmallIcon(R.drawable.notification_mail)
            .setContentTitle(tr("MailFlow"))
            .setContentText(archiveFailurePublicText())
            .setContentIntent(open(slot, id))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .build()
        val retry = action(slot, ARCHIVE_ALERT, id)
        val message = archiveFailureText(kind)
        val builder = NotificationCompat.Builder(app, ACTION_CHANNEL)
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
        app.notifications.notify("$FAILED_TAG_PREFIX-$id", ALERT_FAILED_ID, builder.build())
    }

    suspend fun applyRead(api: MailApi, slot: String, ids: List<String>) {
        if (app.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false) return
        if (!activeSlot(slot)) return
        val visible = ids.filter(::validNotificationId).distinct().filter { id ->
            app.notifications.activeNotifications.any { it.tag == id && it.id == MAIL_ALERT_ID }
        }
        if (visible.isEmpty()) return
        val payload = json("ids" to JSONArray(visible), "read" to true)
        try {
            api.request("POST", "/mail/messages/bulk-read", payload)
            if (activeSlot(slot)) visible.forEach(::dismiss)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Read failures retain the actionable card.
        }
    }

    suspend fun applyAction(api: MailApi, slot: String, id: String, read: Boolean) {
        if (app.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false) return
        if (!activeSlot(slot) || app.notifications.activeNotifications.none { it.tag == id && it.id == MAIL_ALERT_ID }) return
        val payload = json("ids" to JSONArray().put(id))
        try {
            if (read) {
                api.request("POST", "/mail/messages/bulk-read", payload.put("read", true))
                if (activeSlot(slot)) dismiss(id)
            } else {
                val result = api.request("POST", "/mail/messages/bulk-archive", payload) as JSONObject
                when (val failure = archiveFailureKind(alertArchiveOutcome(result, id))) {
                    null -> if (activeSlot(slot)) dismiss(id)
                    // Keep the mail card actionable for retry and report the failure separately.
                    else -> if (activeSlot(slot)) postArchiveFailure(slot, id, failure)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Network/server failures also retain the card and show a retryable, PII-free failure.
            if (!read && activeSlot(slot)) postArchiveFailure(slot, id, ArchiveFailureKind.SERVER)
        }
    }
}
