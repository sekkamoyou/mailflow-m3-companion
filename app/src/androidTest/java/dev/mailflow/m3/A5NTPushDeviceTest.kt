package dev.mailflow.m3

import android.content.Intent
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class A5NTPushDeviceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun notificationTapAcceptsReplyOnlyForCurrentSessionAndValidMessageId() {
        val prefs = app.alerts
        val storedSession = prefs.getString("session", null)
        val previousTap = MailNotifications.tapped
        val slot = UUID.randomUUID().toString()
        val otherSlot = UUID.randomUUID().toString()
        val id = UUID.randomUUID().toString()
        try {
            MailNotifications.tapped = null
            prefs.edit { putString("session", slot) }

            fun tap(session: String, messageId: String, reply: Boolean = true) =
                Intent(OPEN_ALERT).putExtra("session", session).putExtra("id", messageId).putExtra("reply", reply)

            val reply = tap(slot, id)
            MailNotifications.accept(app, reply)
            assertEquals(AlertTap(slot, id, reply = true), MailNotifications.tapped)
            assertNull(reply.getStringExtra("session"))
            assertNull(reply.getStringExtra("id"))

            MailNotifications.tapped = null
            MailNotifications.accept(app, tap(otherSlot, id))
            assertNull(MailNotifications.tapped)
            MailNotifications.accept(app, tap(slot, "not-a-message-id"))
            assertNull(MailNotifications.tapped)
            MailNotifications.accept(app, Intent(Intent.ACTION_VIEW).putExtra("session", slot).putExtra("id", id))
            assertNull(MailNotifications.tapped)
        } finally {
            MailNotifications.tapped = previousTap
            prefs.edit {
                if (storedSession == null) remove("session") else putString("session", storedSession)
            }
        }
    }
}
