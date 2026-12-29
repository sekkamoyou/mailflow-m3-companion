package dev.mailflow.m3

import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class PushTransportDeviceTest {
    private val app: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun pushEndpointIsBoundToItsSlotAcrossColdReads() {
        val slot = UUID.randomUUID().toString()
        val url = "https://push.example.invalid/" + UUID.randomUUID()
        val sealed = SessionStore(app).sealPush(slot, url)
        assertFalse(sealed.contains(url))
        assertEquals(url, SessionStore(app).openPush(slot, sealed))
        assertNull(SessionStore(app).openPush("another-slot", sealed))
        assertNull(SessionStore(app).openPush(slot, sealed.dropLast(4)))
    }

    @Test fun directFallbackServiceCanBeConstructedBeforeAndroidAttachesItsContext() {
        val service = NotificationService::class.java.getDeclaredConstructor().newInstance()
        assertNull(service.onBind(null))
    }

    @Test fun onlyAnUnlockedForegroundMailboxReceivesInAppAlerts() {
        val storedOwner = app.alerts.getString("owner", null)
        val priorOwner = MailNotifications.foregroundOwner
        val owner = "https://push.example.invalid\n" + UUID.randomUUID()
        try {
            app.alerts.edit { putString("owner", owner) }
            MailNotifications.foregroundOwner = null
            assertFalse(MailNotifications.isForeground(app))
            MailNotifications.foregroundOwner = owner + "-different-user"
            assertFalse(MailNotifications.isForeground(app))
            MailNotifications.foregroundOwner = owner
            val keyguard = requireNotNull(app.getSystemService(android.app.KeyguardManager::class.java))
            assertEquals(!keyguard.isDeviceLocked, MailNotifications.isForeground(app))
        } finally {
            MailNotifications.foregroundOwner = priorOwner
            app.alerts.edit { putString("owner", storedOwner) }
        }
    }

    @Test fun scheduledPushRequiresSessionAndIsConsumedOnlyOnce() {
        val prefs = app.alerts
        val before = prefs.getString("session", null)
        val priorTap = MailNotifications.tapped
        val slot = UUID.randomUUID().toString()
        val id = UUID.randomUUID().toString()
        val intent = Intent(OPEN_ALERT).putExtra("session", slot).putExtra("id", id).putExtra("scheduled", true)
        try {
            MailNotifications.tapped = null
            MailNotifications.accept(app, Intent(intent))
            assertNull(MailNotifications.tapped)
            prefs.edit { putString("session", slot) }
            MailNotifications.accept(app, intent)
            assertEquals(AlertTap(slot, id, scheduled = true), MailNotifications.tapped)
            MailNotifications.tapped = null
            MailNotifications.accept(app, intent)
            assertNull(MailNotifications.tapped)
        } finally {
            prefs.edit { putString("session", before) }
            MailNotifications.tapped = priorTap
        }
    }
}
