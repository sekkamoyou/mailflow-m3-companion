package dev.mailflow.m3

import androidx.compose.material3.SnackbarDuration
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ScheduledResumeTest {
    @Test fun tappingAnAlertOnlyInterruptsSafeDestinations() {
        assertTrue(canOpenAlert(Page.MAIL, false, true))
        assertTrue(canOpenAlert(Page.SCHEDULED, false, true))
        assertFalse(canOpenAlert(Page.SCHEDULED, false, false))
        assertFalse(canOpenAlert(Page.SCHEDULED, true, true))
        assertFalse(canOpenAlert(Page.PROFILE, false, true))
        assertFalse(canOpenAlert(Page.MAIL, true, true))
    }

    @Test fun firstTransitionFromPendingSurfacesPersistentFailure() = runBlocking {
        val first = CompletableDeferred<Unit>()
        val api = object : MailApi by SampleMailbox() {
            var reads = 0
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                check(method == "GET" && path == "/mail/scheduled")
                val index = ++reads
                if (index == 1) first.await()
                return json("messages" to JSONArray().put(json("id" to "abc",
                    "status" to if (index == 1) "scheduled" else "failed", "failureCode" to "smtp_rejected")))
            }
        }
        val mail = Mailbox(api, json("id" to "test"), this)
        try {
            mail.primeScheduledFeed(json("scheduled" to json("pending" to 0)))
            yield()
            assertEquals(0, api.reads)
            repeat(2) { mail.primeScheduledFeed(json("scheduled" to json("pending" to 1))) }
            yield()
            assertEquals(1, api.reads)
            mail.scheduleScheduledFeed()
            first.complete(Unit)
            withTimeout(4000) { while (mail.snackbar.currentSnackbarData == null) delay(20) }
            assertEquals(2, api.reads)
            val notice = checkNotNull(mail.snackbar.currentSnackbarData)
            assertEquals(SnackbarDuration.Indefinite, notice.visuals.duration)
            assertTrue(notice.visuals.withDismissAction)
            notice.dismiss()
        } finally { mail.close() }
    }
}
