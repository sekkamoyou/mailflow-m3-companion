package dev.mailflow.m3

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Parcel
import androidx.core.content.edit

internal const val ALERT_PREFIX = "mail-"
internal const val CONNECTION_CHANNEL = "live-mail"
internal const val ACTION_CHANNEL = "mail-actions"

private val alertLevels = listOf(
    NotificationManager.IMPORTANCE_HIGH,
    NotificationManager.IMPORTANCE_DEFAULT,
    NotificationManager.IMPORTANCE_LOW,
    NotificationManager.IMPORTANCE_MIN
)

// Channels are only configured when first created. After that Android owns their
// sound, vibration, importance and badge settings, so the app never overwrites a user's
// per-channel changes. Priority changes select a different existing channel instead.
internal fun ensureNotificationChannels(context: Context, showBadge: Boolean = context.alerts.getBoolean("badge", true)) {
    val manager = context.notifications
    if (manager.getNotificationChannel(CONNECTION_CHANNEL) == null) {
        manager.createNotificationChannel(
            NotificationChannel(CONNECTION_CHANNEL, tr("실시간 연결"), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        )
    }
    if (manager.getNotificationChannel(ACTION_CHANNEL) == null) {
        manager.createNotificationChannel(
            NotificationChannel(ACTION_CHANNEL, tr("알림 상태"), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        )
    }
    notificationPriorities.entries.forEachIndexed { index, (key, label) ->
        val id = "$ALERT_PREFIX$key"
        if (manager.getNotificationChannel(id) == null) {
            manager.createNotificationChannel(
                NotificationChannel(id, tr("새 메일 · {1}", label), alertLevels[index])
                    .apply { setShowBadge(showBadge) }
            )
        }
    }
}

// The number to put on every active alert child and its group summary. A null result means
// the true unread total is still unknown (for example before the first server count), so an
// existing number must be left alone instead of being cleared or guessed.
internal fun badgeNotificationNumber(showAppBadge: Boolean, totalUnread: Int?, storedUnread: Int?): Int? {
    if (!showAppBadge) return 0
    val count = totalUnread?.coerceAtLeast(0) ?: storedUnread?.takeIf { it >= 0 } ?: return null
    return count
}

// Only live mail child alerts and their group summary carry the unread number. The connection
// monitor and action-failure notices are not badge carriers, and no hidden badge notification is created.
internal fun isBadgedAlertNotification(id: Int): Boolean =
    id == MAIL_ALERT_ID || id == MAIL_SUMMARY_ID

internal object NotificationBadge {
    // App-icon badges on Android are tied to visible notifications and launcher support.
    // We keep the total unread count in preferences, update the notification number on every
    // active eligible notification, and create channels with the chosen badge preference.
    // A universal standalone launcher count API does not exist without OEM-specific providers,
    // so no silent persistent badge notification is created.
    fun sync(context: Context, totalUnread: Int?, showAppBadge: Boolean) {
        val prefs = context.alerts
        val safeTotal = totalUnread?.let { if (it < 0) 0 else it }
        prefs.edit {
            if (prefs.getBoolean("badge", true) != showAppBadge) putBoolean("badge", showAppBadge)
            if (safeTotal != null && prefs.getInt("unread", -1) != safeTotal) putInt("unread", safeTotal)
        }
        ensureNotificationChannels(context, showAppBadge)
        val stored = prefs.getInt("unread", -1).takeIf { it >= 0 }
        badgeNotificationNumber(showAppBadge, safeTotal, stored)?.let { updateActive(context, it) }
    }

    private fun updateActive(context: Context, number: Int) {
        val manager = context.notifications
        val active = manager.activeNotifications.filter { isBadgedAlertNotification(it.id) }
        for (sbn in active) {
            if (sbn.notification.number == number) continue
            runCatching {
                // Copy the existing notification so lock-screen publicVersion, group and actions
                // remain exactly as posted; only the unread number changes.
                val parcel = Parcel.obtain()
                try {
                    sbn.notification.writeToParcel(parcel, 0)
                    parcel.setDataPosition(0)
                    val updated = Notification.CREATOR.createFromParcel(parcel).apply {
                        this.number = number
                        this.flags = this.flags or Notification.FLAG_ONLY_ALERT_ONCE
                    }
                    manager.notify(sbn.tag, sbn.id, updated)
                } finally {
                    parcel.recycle()
                }
            }
        }
    }
}
