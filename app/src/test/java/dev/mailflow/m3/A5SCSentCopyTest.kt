package dev.mailflow.m3

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream

class A5SCSentCopyTest {
    private class ListApi(private val list: () -> List<JSONObject>) : MailApi {
        override val demo = false
        val paths = mutableListOf<String>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            paths += "$method $path"
            val route = path.substringBefore('?')
            return when {
                route == "/mail/messages" && method == "GET" -> {
                    val rows = list()
                    json("messages" to JSONArray().apply { rows.forEach { put(it) } }, "total" to rows.size)
                }
                route == "/mail/message-metadata" -> json("messages" to JSONArray())
                route == "/mail/category-counts" -> json("counts" to JSONObject(), "totals" to JSONObject())
                route == "/mail/unread-counts" -> json("total" to 0, "byAccount" to JSONObject(),
                    "snapshots" to JSONObject(), "complete" to true)
                route == "/tags/messages" -> JSONObject()
                else -> JSONObject()
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("unexpected download $path")
    }

    private fun message(id: String, account: String, folder: String, messageId: String) = json(
        "id" to id, "account_id" to account, "folder" to folder, "message_id" to messageId,
        "subject" to "Subject $id", "from_name" to "Sender", "from_email" to "sender@example.org",
        "to_addresses" to JSONArray(), "date" to "2026-01-02T03:04:05Z", "snippet" to "snippet",
        "is_read" to true, "is_starred" to false, "message_count" to 1
    )

    @Test fun sentCopyWaitOpensTheCopyAndStopsWhenAnotherMessageIsOpened() = runBlocking {
        val account = "acct"
        val folder = "Sent"
        val messageId = "<copy@example.org>"
        val copy = message("copy", account, folder, messageId)
        val other = message("other", account, folder, "<other@example.org>")
        var call = 0
        val api = ListApi {
            call++
            if (call == 1) listOf(other) else listOf(other, copy)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val mail = Mailbox(api, json("id" to "u"), scope)
        try {
            var opened = true
            val wait = launch {
                opened = openScheduledSentCopy(mail, row(account, folder, messageId), timeoutMs = 1500)
            }
            delay(100)
            mail.open(other)
            mail.refresh()
            assertEquals("other", mail.current?.str("id"))
            wait.join()
            assertFalse("opening another message must end the Sent-copy wait", opened)
            assertEquals("other", mail.current?.str("id"))
        } finally {
            mail.close()
            scope.cancel()
        }
    }

    @Test fun sentCopyWaitOpensTheListedCopyInSent() = runBlocking {
        val account = "acct"
        val folder = "Sent"
        val messageId = "<copy@example.org>"
        val copy = message("copy", account, folder, messageId)
        val api = ListApi { listOf(copy) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val mail = Mailbox(api, json("id" to "u"), scope)
        try {
            val opened = openScheduledSentCopy(mail, row(account, folder, messageId), timeoutMs = 500)
            assertTrue(opened)
            assertEquals("copy", mail.current?.str("id"))
            assertEquals(account, mail.query.account)
            assertEquals(folder, mail.query.folder)
        } finally {
            mail.close()
            scope.cancel()
        }
    }

    private fun row(account: String, folder: String, messageId: String) = json(
        "id" to "m1", "accountId" to account, "status" to "sent",
        "result" to json("sentFolder" to folder, "messageId" to messageId)
    )
}
