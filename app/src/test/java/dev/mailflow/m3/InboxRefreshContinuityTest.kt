package dev.mailflow.m3

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class InboxRefreshContinuityTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val sample = SampleMailbox()
    private val row = json("id" to "1", "account_id" to "studio", "folder" to "INBOX",
        "thread_id" to "same", "is_read" to true, "subject" to "Receipt", "snippet" to "")
    private var metadata = json("id" to "1", "snippet" to "Preview",
        "folder_paths" to JSONArray().put("INBOX").put("Work"))
    private var metaGate: CompletableDeferred<Unit>? = null
    private var listGate: CompletableDeferred<Unit>? = null
    private var bodyGate: CompletableDeferred<Unit>? = null
    private var metadataRequests = 0
    private var failure = false
    private var enabled = true
    private var bodyText = "original"
    private var bodyFailure: IOException? = null
    private val api = object : MailApi by sample {
        override val demo = false
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            return when (path.substringBefore('?')) {
                "/accounts" -> JSONArray().put(json("id" to "studio", "enabled" to enabled))
                "/auth/preferences" -> json("aiActions" to JSONArray(), "markReadBehavior" to "manual")
                "/mail/messages", "/search" -> {
                    val waiting = listGate
                    val error = failure
                    // Some clients return even after cancellation. Neither success nor
                    // failure from an older query may replace the next result.
                    if (waiting != null) withContext(NonCancellable) { waiting.await() }
                    if (error) throw IOException("delayed error")
                    json("total" to 1, "messages" to JSONArray().put(JSONObject(row.toString())))
                }
                "/mail/message-metadata" -> {
                    metadataRequests++
                    val old = metadata
                    metaGate?.let { withContext(NonCancellable) { it.await() } }
                    json("messages" to JSONArray().put(old))
                }
                "/mail/messages/1/body" -> {
                    bodyGate?.await()
                    bodyFailure?.let { throw it }
                    json("text" to bodyText)
                }
                "/accounts/studio/folders" -> JSONArray()
                else -> JSONObject()
            }
        }
    }
    private val mail = Mailbox(api, sample.user, scope)

    @After fun cleanup() { scope.cancel() }

    @Test fun refreshRetainsOnlyMissingFieldsUntilTheServerReplacesThem() {
        mail.load()
        val first = mail.messages.single()
        assertEquals("Preview", first.str("snippet"))
        metaGate = CompletableDeferred()
        metadata = json("id" to "1", "snippet" to "", "folder_paths" to JSONArray().put("INBOX"))
        row.put("is_starred", true)
        mail.refresh()
        val during = mail.messages.single()
        assertTrue(during.starred)
        assertEquals("Preview", during.str("snippet"))
        assertEquals(2, during.getJSONArray("folder_paths").length())
        assertEquals(2, metadataRequests)
        metaGate!!.complete(Unit)
        val after = mail.messages.single()
        assertEquals("", after.str("snippet"))
        assertEquals(1, after.getJSONArray("folder_paths").length())
        assertEquals(2, during.getJSONArray("folder_paths").length())
        assertFalse(first.starred)
    }

    @Test fun staleMetadataCannotOverrideNewerRowsOrCrossAccountAndThreadBoundaries() {
        mail.load()
        val old = mail.messages.single()
        val variants = listOf(row.with("id", "2"), row.with("account_id", "other"), row.with("folder", "Sent"))
        for (next in variants) {
            val carried = retainInboxMetadata(listOf(next), listOf(old), setOf(next.id), true).single()
            assertFalse(carried.has("folder_paths"))
            assertTrue(carried.str("snippet").isBlank())
        }
        assertEquals("", retainInboxMetadata(listOf(row), listOf(old), setOf("1"), false).single().str("snippet"))
        val delayed = CompletableDeferred<Unit>()
        metaGate = delayed
        mail.refresh()
        row.put("snippet", "Updated").put("folder_paths", JSONArray().put("Sent"))
        mail.refresh()
        delayed.complete(Unit)
        assertEquals("Updated", mail.messages.single().str("snippet"))
        assertEquals("Sent", mail.messages.single().getJSONArray("folder_paths").getString(0))
    }

    @Test fun reselectAndSearchKeepTheCommittedListUntilResultsArrive() {
        mail.load()
        val old = mail.messages
        val view = mail.query
        listGate = CompletableDeferred()
        mail.navigate(view)
        assertSame(old, mail.messages)
        assertFalse(mail.userLoading)
        listGate!!.complete(Unit)
        val gate = CompletableDeferred<Unit>()
        listGate = gate
        val visible = mail.messages
        mail.search("first", all = true, rememberTerm = false)
        assertSame(visible, mail.messages)
        assertEquals(view, mail.query)
        assertEquals("first", mail.pendingSearch?.search)
        assertTrue(mail.recentSearches.isEmpty())
        gate.complete(Unit)
        assertNull(mail.pendingSearch)
        assertEquals("first", mail.query.search)
        listGate = CompletableDeferred()
        mail.closeSearch()
        assertEquals("first", mail.query.search)
        assertEquals(1, mail.messages.size)
        listGate!!.complete(Unit)
        assertEquals(view, mail.query)
    }

    @Test fun cancelledSearchNeverReplacesNewerResultsEvenOnLateError() {
        mail.load()
        for (error in listOf(false, true)) {
            failure = error
            val gate = CompletableDeferred<Unit>()
            listGate = gate
            mail.search("obsolete")
            listGate = null
            failure = false
            mail.search("actual")
            gate.complete(Unit)
            assertEquals("actual", mail.query.search)
            assertEquals(1, mail.messages.size)
            assertTrue(mail.error.isEmpty())
            assertFalse(mail.loading)
            mail.closeSearch()
        }
    }

    @Test fun bodyRemainsUntilRefetchedButDoesNotSurviveRevokedAccess() {
        mail.load()
        mail.open(mail.messages.single())
        val first = requireNotNull(mail.body)
        bodyGate = CompletableDeferred()
        bodyText = "replacement"
        mail.load()
        assertSame(first, mail.body)
        bodyGate!!.complete(Unit)
        assertEquals("replacement", mail.body?.str("text"))
        bodyFailure = IOException("offline")
        mail.load()
        assertEquals("replacement", mail.body?.str("text"))
        assertNotNull(mail.snackbar.currentSnackbarData)
        bodyFailure = ApiError(403, JSONObject())
        mail.load()
        assertNull(mail.body)
        assertTrue(mail.bodyError.isNotBlank())
        enabled = false
        mail.load()
        assertNull(mail.current)
    }
}
