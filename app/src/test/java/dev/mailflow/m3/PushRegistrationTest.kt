package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.UUID

class PushRegistrationTest {
    private fun fixture(size: Int) = Base64.getUrlEncoder().withoutPadding().encodeToString(
        ByteArray(size) { if (it == 0) 4 else it.toByte() }
    )
    private val key = fixture(65)
    private val auth = fixture(16)
    private val endpoint = "https://fcm.googleapis.com/fcm/send/test"

    @Test fun transientRegistrationRetriesAreBounded() {
        assertEquals(2000L, pushRetryDelay(0))
        assertEquals(8000L, pushRetryDelay(1))
        assertNull(pushRetryDelay(2))
    }

    @Test fun acceptsUnpaddedWebPushKeysAndMaintainsLegacyWireFormat() {
        assertEquals(PushCapability(key, false), pushCapability(json("publicKey" to key)))
        assertEquals(PushCapability(key, true), pushCapability(json("publicKey" to "$key=", "androidPush" to 1)))
        assertNull(pushCapability(json("publicKey" to "not-a-vapid-key")))
        val old = requireNotNull(pushSubscription(endpoint, key, auth, true, false))
        assertEquals(setOf("keys", "endpoint"), old.keys().asSequence().toSet())
        assertEquals(endpoint, old.getString("endpoint"))
        assertEquals(key, old.getJSONObject("keys").getString("p256dh"))
        assertEquals(auth, old.getJSONObject("keys").getString("auth"))
        assertTrue(pushSubscription(endpoint, key, auth, true, true)!!.getBoolean("android"))
    }

    @Test fun rejectsMissingSecretsAndMisdirectedRegistrations() {
        assertNull(pushSubscription(endpoint, null, auth, true, true))
        assertNull(pushSubscription(endpoint, key, fixture(15), true, true))
        assertNull(pushSubscription(endpoint, key, null, true, true))
        assertNull(pushSubscription(endpoint, fixture(64), auth, true, true))
        for (bad in listOf("http://example.org/abc", "https://u:p@example.org/path", "https://example.org/#x",
                "https://example.org/a b", "https://example.org/" + "x".repeat(2048))) {
            assertFalse(validPushUrl(bad, false))
        }
        assertFalse(validPushUrl("https://fcm.googleapis.com.example.org/fcm/send/wrong", true))
        assertFalse(validPushUrl("https://fcm.googleapis.com/fcm/send/", true))
        assertTrue(validPushUrl("https://ntfy.example.org/topic?up=1", false))
    }

    @Test fun explicitDistributorAndDirectChoicesNeverSwitchToGoogleImplicitly() {
        val choices = setOf("phone", "other")
        assertEquals("phone", choosePushProvider(choices, "", "phone"))
        assertEquals("other", choosePushProvider(choices, "other", "phone"))
        assertNull(choosePushProvider(choices, "uninstalled", "phone"))
        assertNull(choosePushProvider(choices, "", "third"))
        assertEquals(PushState.DIRECT, pushRoute(PushMode.DIRECT, true))
        assertEquals(PushState.FALLBACK, pushRoute(PushMode.AUTO, false))
        assertEquals(PushState.ERROR, pushRoute(PushMode.PUSH, false))
        assertEquals(PushState.READY, pushRoute(PushMode.AUTO, true))
    }

    @Test fun receiptIncludesAllVisibleCardsAndCanBeCleared() {
        val receipt = UUID.randomUUID().toString()
        val ids = List(5) { UUID.randomUUID().toString() }
        val group = pushReceipt(endpoint, receipt, ids)
        assertEquals(5, group.getJSONArray("messageIds").length())
        val clear = pushReceipt(endpoint, receipt, emptyList())
        assertEquals(receipt, clear.getString("notificationId"))
        assertEquals(0, clear.getJSONArray("messageIds").length())
        assertThrows(IllegalArgumentException::class.java) { pushReceipt(endpoint, receipt, ids + ids) }
    }
}
