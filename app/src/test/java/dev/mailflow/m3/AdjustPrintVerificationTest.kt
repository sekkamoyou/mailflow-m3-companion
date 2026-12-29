package dev.mailflow.m3

import java.io.OutputStream
import java.net.URLDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdjustPrintVerificationTest {
    private class Api(
        private val accounts: List<JSONObject>,
        prefs: JSONObject,
        private val list: (Map<String, String>) -> JSONObject,
        private val metadata: (JSONObject) -> JSONObject = { json("messages" to JSONArray()) },
        private val thread: () -> JSONObject = { json("messages" to JSONArray()) },
        private val body: (String) -> JSONObject = { json("text" to "body") }
    ) : MailApi {
        override val demo = false
        val calls = mutableListOf<Triple<String, String, JSONObject?>>()
        private val currentPrefs = JSONObject(prefs.toString())
        private var metadataBody: JSONObject? = null

        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add(Triple(method, path, body?.let { JSONObject(it.toString()) }))
            val route = path.substringBefore('?')
            val params = path.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
            }
            return when {
                route == "/accounts" && method == "GET" -> JSONArray(accounts)
                route == "/auth/preferences" && method == "GET" -> JSONObject(currentPrefs.toString())
                route == "/auth/registration-status" -> json("displayName" to "MailFlow")
                route == "/auth/preferences" && method == "PATCH" -> JSONObject(currentPrefs.toString())
                route == "/mail/unread-counts" -> json("total" to 0, "byAccount" to JSONObject())
                route == "/mail/category-counts" -> json("counts" to JSONObject(), "totals" to JSONObject())
                route == "/tags/messages" -> JSONObject()
                route == "/mail/reply-drafts/indicators" -> json("indicators" to JSONObject())
                route == "/mail/message-metadata" && method == "POST" -> {
                    metadataBody = body ?: JSONObject()
                    metadata(metadataBody ?: JSONObject())
                }
                route == "/mail/thread" -> thread()
                route == "/mail/messages" && method == "GET" -> list(params)
                route.startsWith("/mail/messages/") && route.endsWith("/body") ->
                    body(route.removePrefix("/mail/messages/").substringBefore('/'))
                else -> JSONObject()
            }
        }

        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
        fun metadataRequests() = calls.filter { it.first == "POST" && it.second == "/mail/message-metadata" }
    }

    private fun account() = json("id" to "a", "name" to "A", "email_address" to "a@example.org", "enabled" to true)
    private fun message(id: String, subject: String, thread: String = "", snippet: String = "cached") = json(
        "id" to id, "account_id" to "a", "folder" to "INBOX", "subject" to subject,
        "from_name" to "Sender", "from_email" to "sender@example.org",
        "date" to "2026-01-02T03:04:05Z", "snippet" to snippet, "is_read" to true,
        "thread_id" to thread
    )

    @Test fun enrichMessagesFetchesFolderPathsWithCachedSnippetAndKeepsPreviewPrivacy() = runBlocking {
        val prefs = json("pageSize" to "25", "showMessagePreviews" to false, "conversationMode" to "off")
        val row = message("m-1", "Subject")
        val api = Api(listOf(account()), prefs, list = { json("messages" to JSONArray().put(row), "total" to 1) },
            metadata = {
                json("messages" to JSONArray().put(json(
                    "id" to "m-1",
                    "folder_paths" to JSONArray().put("INBOX").put("News/Recruit"),
                    "snippet" to "server preview"
                )))
            })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val mail = Mailbox(api, json("id" to "u", "username" to "u"), scope)
        mail.load()
        yield()
        yield()
        val requestIds = api.metadataRequests().first().third!!.getJSONArray("ids")
        assertEquals(listOf("m-1"), (0 until requestIds.length()).map { requestIds.getString(it) })
        val saved = mail.messages.single()
        assertEquals(listOf("INBOX", "News/Recruit"),
            saved.getJSONArray("folder_paths").let { array -> (0 until array.length()).map { array.getString(it) } })
        assertEquals("cached", saved.str("snippet"))
        scope.cancel()
    }

    @Test fun enrichMessagesMergesPreviewWhenEnabledAndMissing() = runBlocking {
        val prefs = json("pageSize" to "25", "showMessagePreviews" to true, "conversationMode" to "off")
        val row = message("m-1", "Subject", snippet = "")
        val api = Api(listOf(account()), prefs, list = { json("messages" to JSONArray().put(row), "total" to 1) },
            metadata = {
                json("messages" to JSONArray().put(json(
                    "id" to "m-1",
                    "folder_paths" to JSONArray().put("INBOX"),
                    "snippet" to "server preview"
                )))
            })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val mail = Mailbox(api, json("id" to "u", "username" to "u"), scope)
        mail.load()
        yield()
        yield()
        val saved = mail.messages.single()
        assertEquals("server preview", saved.str("snippet"))
        assertEquals("INBOX", saved.getJSONArray("folder_paths").getString(0))
        scope.cancel()
    }

    @Test fun folderLabelsUseWebRoleNamesFullParentPathsAndAllMailFilter() {
        val folders = listOf(
            json("path" to "News.Recruit", "name" to "Recruit", "delimiter" to "."),
            json("path" to "Work/Invoices", "name" to "Billing", "delimiter" to "/"),
            json("path" to "Sent Items", "name" to "Sent Items", "special_use" to "\\Sent", "delimiter" to "/"),
            json("path" to "MappedArchive", "name" to "MappedArchive", "delimiter" to "/"),
            json("path" to "[Gmail]/All Mail", "name" to "All Mail", "special_use" to "\\All", "delimiter" to "/"),
            json("path" to "Projects", "delimiter" to "/")
        )
        val account = json("folder_mappings" to json("archive" to "MappedArchive"))
        val message = json(
            "folder" to "INBOX",
            "folder_paths" to JSONArray()
                .put("INBOX")
                .put("News.Recruit")
                .put("Work/Invoices")
                .put("Sent Items")
                .put("MappedArchive")
                .put("[Gmail]/All Mail")
                .put("Projects")
        )
        assertEquals(
            listOf(
                "받은편지함", "News / Recruit", "Work / Billing", "보낸편지함",
                "보관함", "Projects"
            ),
            readerFolderLabels(message, folders, account)
        )
        val onlyAll = json("folder_paths" to JSONArray().put("[Gmail]/All Mail"))
        assertEquals(listOf("[Gmail] / All Mail"), readerFolderLabels(onlyAll, folders, account))
    }

    @Test fun conversationPrintKeepsFailedMessageWithNoticeAndReportsIt() = runBlocking {
        val prefs = json("pageSize" to "25", "showMessagePreviews" to false, "conversationMode" to "off")
        val first = message("m-1", "First", thread = "t1")
        val second = message("m-2", "Second", thread = "t1")
        val api = Api(
            listOf(account()), prefs,
            list = { json("messages" to JSONArray().put(first), "total" to 1) },
            thread = { json("messages" to JSONArray().put(first).put(second)) },
            body = { id ->
                if (id == "m-2") throw java.io.IOException("offline") else json("text" to "Body $id")
            }
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val mail = Mailbox(api, json("id" to "u", "username" to "u"), scope)
        mail.load()
        yield()
        yield()
        val currentBody = json("text" to "Body first")
        val result = collectConversationPrintResult(mail, mail.messages.single(), currentBody)
        assertEquals(listOf("m-1", "m-2"), result.entries.map { it.message.id })
        assertEquals(listOf("m-2"), result.failed.map { it.id })
        assertEquals("Body first", result.entries[0].body.str("text"))
        assertTrue(result.entries[1].body.str("text").contains("본문을 불러오지 못"))
        val notice = conversationPrintFailureNotice(result.failed)
        assertTrue(notice.contains("Second"))

        val entries = collectConversationPrintEntries(mail, mail.messages.single(), currentBody)
        assertEquals(listOf("m-1", "m-2"), entries.map { it.message.id })
        scope.cancel()
    }
}
