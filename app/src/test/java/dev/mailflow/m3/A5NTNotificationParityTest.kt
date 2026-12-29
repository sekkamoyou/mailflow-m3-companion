package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class A5NTNotificationParityTest {
    @Test fun settingsSearchEntriesMapToOneNotificationSectionAnchorEach() {
        val expected = mapOf(
            "notifications-realtime" to "realtime",
            "notifications-preview" to "preview",
            "notifications-avatars" to "avatars",
            "notifications-recovery" to "recovery",
            "notifications-android" to "android",
            "notifications-accounts" to "accounts",
            "notifications-priorities" to "priorities",
            "notifications-sound" to "sound"
        )
        assertEquals(expected.size, expected.values.toSet().size)
        expected.forEach { (entry, anchor) ->
            assertEquals(anchor, notificationSettingsAnchor(entry))
        }
        assertNull(notificationSettingsAnchor(""))
        assertNull(notificationSettingsAnchor("notifications"))
        assertNull(notificationSettingsAnchor("notifications-unknown"))
        assertNull(notificationSettingsAnchor("theme"))

        val index = settingsIndex(isAdmin = true, isDemo = false)
        expected.keys.forEach { id ->
            val entry = index.single { it.id == id }
            assertEquals(SettingsDestination.Page(Page.NOTIFICATIONS), entry.destination)
            assertEquals(SettingsTabId.NOTIFICATIONS, entry.tab)
            assertTrue(entry.demoHidden)
        }
    }

    @Test fun foregroundReconcileEventsMatchWebSocketNotificationReconcileSet() {
        val expected = setOf(
            "message_flags", "flags_synced", "folder_updated",
            "folder_counts", "folder_emptied", "sync_complete"
        )
        expected.forEach { assertTrue(it, foregroundNeedsReconcile(it)) }
        for (type in listOf("connected", "new_messages", "android_alerts", "drafts_changed",
                "snooze_wakeup", "material_appearance_updated", "rules_run_complete", "")) {
            assertFalse(type, foregroundNeedsReconcile(type))
        }
    }
}
