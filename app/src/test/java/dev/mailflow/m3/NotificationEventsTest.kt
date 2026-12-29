package dev.mailflow.m3

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class NotificationEventsTest {
    private val id = "ced8c4bc-7ddd-477b-aaf2-449f310db86c"
    private val account = "738d503d-3532-4927-84b2-482c5a38fe72"
    private val message = json("id" to id, "fromName" to "홍길동", "subject" to "회의", "folder" to "INBOX")
    private val event = json("type" to "new_messages", "folder" to "INBOX", "accountId" to account,
        "messages" to JSONArray().put(message), "count" to 1)

    @Test fun mutedAccountAndSilencedMessagesStaySilentEvenWhenListChanged() {
        val muted = event.with("alertCount", 0).put("alertMessages", JSONArray())
        assertTrue(incomingMail(muted).isEmpty())
        assertTrue(incomingMail(event.with("alertMessages", JSONArray())).isEmpty())
        assertTrue(incomingMail(event.with("alertCount", 0)).isEmpty())
        assertTrue(incomingMail(event.with("folder", "Archive")).isEmpty())
    }

    @Test fun explicitNotifyRulesCanAlertForMailFiledOutsideInbox() {
        val filed = message.with("folder", "Projects").put("category", "social")
        val alerts = event.with("count", 0).put("messages", JSONArray())
            .put("alertCount", 1).put("alertMessages", JSONArray().put(filed))
        assertEquals(listOf(IncomingMail(id, "Projects", "홍길동", "회의", "social")), incomingMail(alerts))
    }

    @Test fun legacyServersAndExplicitPrimaryClassificationAreDistinguished() {
        assertNull(incomingMail(event).single().category)
        val primary = event.with("messages", JSONArray().put(message.with("category", org.json.JSONObject.NULL)))
        assertEquals("primary", incomingMail(primary).single().category)
        val priorities = json("primary" to "normal", "newsletter" to "very-low", "social" to "invalid")
        assertEquals("normal", notificationPriority(priorities, ""))
        assertEquals("very-low", notificationPriority(priorities, "newsletter"))
        assertEquals("high", notificationPriority(priorities, "social"))
        assertEquals("high", notificationPriority(priorities, "unknown"))
    }

    @Test fun invalidOrReadEventsDoNotLaunchActions() {
        val alerts = JSONArray().put(message.with("id", "../auth/logout"))
            .put(message.with("isRead", true)).put(message.with("is_read", true))
        assertTrue(incomingMail(event.with("messages", alerts)).isEmpty())
        assertFalse(validNotificationId("not-an-id"))
        assertTrue(validNotificationId(id))
    }

    @Test fun dismissOnlyConfirmedReadFlags() {
        val changes = JSONArray().put(json("id" to id, "is_read" to true))
            .put(json("id" to account, "is_read" to false)).put(json("id" to "bad", "is_read" to true))
        val event = json("type" to "message_flags", "changes" to changes)
        assertEquals(setOf(id), readNotificationIds(event))
        assertTrue(readNotificationIds(event.with("type", "other")).isEmpty())
    }

    @Test fun resumingKeepsOnlyUnseenEligibleMessagesAndClosesHandledOnes() {
        val read = "ac9ad292-def9-4417-b60e-cea6eaa84537"
        val missed = "0723667c-83ce-4d90-9c67-a4ca46083d57"
        val replay = requireNotNull(notificationReplay(json("type" to "android_alerts",
            "tracked" to JSONArray(listOf(id, read, missed)),
            "messages" to JSONArray(listOf(message, message.with("id", missed).put("folder", "근무"))))))
        assertEquals(setOf(read), replay.outdated)
        val history = NotificationHistory(null)
        val saved = history.remember(listOf(id))
        val afterRestart = NotificationHistory(saved)
        assertEquals(listOf(missed), afterRestart.fresh(replay.current).map { it.id })
        assertEquals("근무", afterRestart.fresh(replay.current).single().folder)
        afterRestart.remember(listOf(missed))
        assertTrue(afterRestart.fresh(replay.current).isEmpty())
        assertTrue(afterRestart.fresh(incomingMail(event)).isEmpty())
        assertEquals(id, saved)
        assertEquals(2, NotificationHistory(null).fresh(replay.current).size)
    }

    @Test fun aReplayCannotWithdrawOrShowMailIfTheSnapshotIsInconsistent() {
        val frame = json("type" to "android_alerts", "tracked" to JSONArray(listOf(id)))
        assertNull(notificationReplay(frame))
        assertNull(notificationReplay(event))
        assertNull(notificationReplay(frame.with("messages", JSONArray(listOf(message.with("id", account))))))
        assertNull(notificationReplay(frame.with("messages", JSONArray(List(101) { message }))))
        val invalid = frame.with("messages", JSONArray(listOf(message.with("is_read", true))))
        assertTrue(requireNotNull(notificationReplay(invalid)).current.isEmpty())
    }

    @Test fun historyContainsOnlyRecentOpaqueIds() {
        val history = NotificationHistory("not-mail,$id")
        val ids = List(205) { java.util.UUID.randomUUID().toString() }
        val state = history.remember(ids + listOf("../api", ids.last()))
        assertEquals(ids.takeLast(200), state.split(','))
        assertEquals(1, history.fresh(incomingMail(event)).size)
    }
}
