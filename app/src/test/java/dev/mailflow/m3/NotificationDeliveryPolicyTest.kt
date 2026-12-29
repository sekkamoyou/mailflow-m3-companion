package dev.mailflow.m3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class NotificationDeliveryPolicyTest {
    private val id = UUID.randomUUID().toString()
    private val second = UUID.randomUUID().toString()

    private fun gate(
        slot: String = "slot",
        storedSlot: String? = "slot",
        owner: String? = "https://mail.example\nuser-1",
        notificationsEnabled: Boolean = true,
        permissionGranted: Boolean = true,
        owned: Boolean = true,
        active: Boolean = true,
        apiOrigin: String? = "https://mail.example",
        requireActive: Boolean = true
    ) = pushGate(
        slot, storedSlot, owner, notificationsEnabled,
        permissionGranted, owned, active, apiOrigin, requireActive
    )

    @Test fun pushGateRequiresEveryActiveSafetyCondition() {
        assertEquals(PushGateResult.ALLOWED, gate())
        assertEquals(PushGateResult.WRONG_SLOT, gate(storedSlot = null))
        assertEquals(PushGateResult.WRONG_SLOT, gate(storedSlot = "other"))
        assertEquals(PushGateResult.WRONG_SLOT, gate(slot = " "))
        assertEquals(PushGateResult.NO_OWNER, gate(owner = null))
        assertEquals(PushGateResult.NO_OWNER, gate(owner = " "))
        assertEquals(PushGateResult.OWNER_MISMATCH, gate(apiOrigin = "https://other.example"))
        assertEquals(PushGateResult.NOTIFICATIONS_DISABLED, gate(notificationsEnabled = false))
        assertEquals(PushGateResult.PERMISSION_MISSING, gate(permissionGranted = false))
        assertEquals(PushGateResult.NOT_OWNED, gate(owned = false))
        assertEquals(PushGateResult.NOT_ACTIVE, gate(active = false))
        // The fire-and-forget callers that do not carry an API origin still validate owner/slot.
        assertEquals(PushGateResult.ALLOWED, gate(apiOrigin = null))
        // Notification action receivers stay usable in direct fallback while the slot is owned.
        assertEquals(PushGateResult.ALLOWED, gate(active = false, requireActive = false))
        assertEquals(PushGateResult.NOT_OWNED, gate(owned = false, active = false, requireActive = false))
    }

    @Test fun onlyExplicitReadAndArchiveActionsRequireAnUnlockedDevice() {
        assertTrue(pushActionUnlocked(false))
        assertFalse(pushActionUnlocked(true))
    }

    @Test fun pushOwnerMatchesOnlyTheSessionOrigin() {
        assertTrue(pushOwnerMatches("https://mail.example\nuser-1", "https://mail.example"))
        assertFalse(pushOwnerMatches("https://other.example\nuser-1", "https://mail.example"))
        assertFalse(pushOwnerMatches("https://mail.example", "https://mail.example/"))
        assertFalse(pushOwnerMatches(null, "https://mail.example"))
        assertFalse(pushOwnerMatches("https://mail.example\nuser-1", " "))
    }

    @Test fun pushRowsSanitizeIdsFoldersAndDuplicates() {
        val longFolder = "x".repeat(MAX_FOLDER_CHARS + 1)
        val rows = listOf(
            IncomingMail("not-an-id", "INBOX", "bad", "id", "primary"),
            IncomingMail(id, "", "sender", "subject", null),
            IncomingMail(second, longFolder, "sender", "subject", "primary"),
            IncomingMail(id, "Projects", "duplicate", "subject", "primary"),
            IncomingMail(second, "Projects", "valid", "subject", "social")
        )
        val safe = sanitizePushRows(rows)
        assertEquals(listOf(IncomingMail(id, "INBOX", "sender", "subject", null), rows.last()), safe)
    }

    @Test fun pushIdsAreValidAndDeduplicatedInOrder() {
        assertEquals(listOf(id, second), validPushIds(listOf(id, "bad", second, id, "../logout")))
        assertTrue(validPushIds(emptyList()).isEmpty())
    }

    @Test fun pushCountsAndReconcileDecisionsAreBounded() {
        assertEquals(5, pushTotalCount(3, 5))
        assertEquals(9, pushTotalCount(9, 5))
        assertEquals(0, pushTotalCount(-3, -1))
        assertTrue(shouldReconcilePush(hasRows = true, hasUnread = false, incomplete = false))
        assertTrue(shouldReconcilePush(hasRows = false, hasUnread = true, incomplete = false))
        assertTrue(shouldReconcilePush(hasRows = false, hasUnread = false, incomplete = true))
        assertFalse(shouldReconcilePush(hasRows = false, hasUnread = false, incomplete = false))
    }

    @Test fun pushActionReceiverOnlyAcceptsKnownScopedAndValidActions() {
        val read = parsePushAction(READ_ALERT, "slot", id)
        assertEquals(PushActionRequest(READ_ALERT, "slot", id), read)
        assertEquals(PushActionRequest(ARCHIVE_ALERT, "slot", id), parsePushAction(ARCHIVE_ALERT, "slot", id))
        assertEquals(PushActionRequest(DELETE_ALERT, "slot", id), parsePushAction(DELETE_ALERT, "slot", id))
        assertEquals(
            PushActionRequest(DELETE_SUMMARY, "slot", ""),
            parsePushAction(DELETE_SUMMARY, "slot", "ignored")
        )
        assertEquals(
            PushActionRequest(RECONCILE_ALERTS, "slot", ""),
            parsePushAction(RECONCILE_ALERTS, "slot", null)
        )
        assertNull(parsePushAction(null, "slot", id))
        assertNull(parsePushAction("dev.mailflow.m3.OTHER", "slot", id))
        assertNull(parsePushAction(READ_ALERT, null, id))
        assertNull(parsePushAction(READ_ALERT, " ", id))
        assertNull(parsePushAction(READ_ALERT, "slot", "not-an-id"))
        assertNull(parsePushAction(ARCHIVE_ALERT, "slot", null))
        assertNull(parsePushAction(DELETE_ALERT, "slot", "../id"))
    }
}
