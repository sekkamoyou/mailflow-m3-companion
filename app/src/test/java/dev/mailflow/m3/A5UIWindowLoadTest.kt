package dev.mailflow.m3

import java.io.OutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class A5UIWindowLoadTest {
    private class BodyApi(private val body: suspend (String) -> JSONObject) : MailApi {
        override val demo = false
        val paths = mutableListOf<String>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            paths.add(path)
            return if (path.startsWith("/mail/messages/") && path.endsWith("/body")) {
                this.body(path)
            } else JSONObject()
        }
        override suspend fun download(path: String, output: OutputStream) = error("unexpected download")
    }

    private fun row() = json("id" to "m1", "account_id" to "a", "folder" to "INBOX", "subject" to "Loading test")

    private suspend fun awaitIdle(mail: Mailbox, condition: () -> Boolean) {
        var rounds = 0
        while (!condition() && rounds++ < 100) yield()
        assertTrue("condition was not reached", condition())
    }

    @Test fun openDetachedRowOpensLoadingWindowImmediatelyThenShowsBody() = runBlocking {
        val gate = CompletableDeferred<JSONObject>()
        val api = BodyApi { gate.await() }
        val job = SupervisorJob()
        val mail = Mailbox(api, json("id" to "u", "username" to "u"), CoroutineScope(job + Dispatchers.Unconfined))
        mail.openDetachedRow(row())
        assertEquals(1, mail.windows.size)
        val win = mail.windows.single()
        assertNull(win.body)
        assertTrue(win.bodyLoading)
        assertEquals("", win.bodyError)
        assertTrue(mail.windows.single().message.str("reply_from_email").isEmpty())
        // Re-opening the same message focuses the same window instead of duplicating it.
        mail.openDetachedRow(row())
        assertEquals(1, mail.windows.size)
        assertEquals(1, api.paths.count { it == "/mail/messages/m1/body" })
        gate.complete(json("text" to "Loaded body"))
        awaitIdle(mail) { win.body != null && !win.bodyLoading }
        assertEquals("Loaded body", win.body!!.str("text"))
        assertEquals("", win.bodyError)
        job.cancel()
    }

    @Test fun detachedBodyFailureKeepsWindowAndRetryRecovers() = runBlocking {
        var attempts = 0
        val api = BodyApi {
            attempts++
            if (attempts == 1) throw java.io.IOException("body failed")
            json("text" to "After retry")
        }
        val job = SupervisorJob()
        val mail = Mailbox(api, json("id" to "u", "username" to "u"), CoroutineScope(job + Dispatchers.Unconfined))
        mail.openDetachedRow(row())
        val win = mail.windows.single()
        awaitIdle(mail) { win.bodyLoading && win.bodyError.isBlank() || win.bodyError.isNotBlank() }
        awaitIdle(mail) { win.bodyError.isNotBlank() && !win.bodyLoading }
        assertNull(win.body)
        assertTrue(win.bodyError.isNotBlank())
        mail.retryDetachedBody(win)
        awaitIdle(mail) { win.body != null && !win.bodyLoading }
        assertEquals("After retry", win.body!!.str("text"))
        assertEquals("", win.bodyError)
        assertEquals(2, attempts)
        job.cancel()
    }

    @Test fun closingDetachedWindowCancelsInFlightBodyRequest() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val api = BodyApi {
            started.complete(Unit)
            awaitCancellation()
        }
        val jobScope = SupervisorJob()
        val mail = Mailbox(api, json("id" to "u", "username" to "u"), CoroutineScope(jobScope + Dispatchers.Unconfined))
        mail.openDetachedRow(row())
        val win = mail.windows.single()
        started.await()
        val job = win.bodyJob
        assertNotNull(job)
        assertTrue(win.bodyLoading)
        mail.closeDetachedWindow(win)
        assertTrue(mail.windows.isEmpty())
        assertTrue(job!!.isCancelled || job.isCompleted)
        assertNull(win.body)
        jobScope.cancel()
    }
}
