package dev.mailflow.m3

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class PushInboxTest {
    private val ids = List(2) { UUID.randomUUID().toString() }

    @Test fun onlyServerConfirmedMailMayUseALegacyPreview() = runBlocking<Unit> {
        val rows = ids.map { IncomingMail(it, "Receipts", "Test", "Preview", null) }
        val payload = PushPayload.NewMail(ids, rows, 4, false)
        val api = object : MailApi by SampleMailbox() {
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                assertEquals("/mail/messages/still-new", path)
                assertEquals("Receipts", body!!.getJSONArray("messages").getJSONObject(0).getString("folder"))
                return json("messages" to JSONArray().put(json("id" to ids.last())))
            }
        }
        assertEquals(listOf(rows.last()), resolvePushRows(api, payload))
    }

    @Test fun clippedLegacyGroupsUseOnlyExplicitlyConfirmedReferences() = runBlocking<Unit> {
        val input = json("messageIds" to JSONArray(ids), "title" to "Do not show",
            "messages" to JSONArray().put(json("id" to ids.last(), "folder" to "Receipts")))
        val mail = parsePushPayload(input.toString().toByteArray(), true) as PushPayload.NewMail
        assertTrue(mail.incomplete)
        val api = object : MailApi by SampleMailbox() {
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                assertEquals("/mail/messages/still-new", path)
                val refs = body!!.getJSONArray("messages")
                assertEquals(1, refs.length())
                assertEquals("Receipts", refs.getJSONObject(0).getString("folder"))
                return json("messages" to refs)
            }
        }
        val row = requireNotNull(resolvePushRows(api, mail)).single()
        assertEquals(ids.last(), row.id)
        assertEquals("", row.sender)
        assertEquals("", row.subject)
    }

    @Test fun nativeMessagesFetchDetailsWithoutFollowingPushLinks() = runBlocking<Unit> {
        val payload = PushPayload.NewMail(ids, emptyList(), 4, false)
        val api = object : MailApi by SampleMailbox() {
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                assertEquals("POST", method)
                assertEquals("/auth/push/android-details", path)
                assertEquals(JSONArray(ids).toString(), body!!.getJSONArray("ids").toString())
                return json("messages" to JSONArray().put(json("id" to ids[0], "folder" to "INBOX",
                    "subject" to "Loaded privately", "fromName" to "Sender", "category" to "social")))
            }
        }
        val rows = requireNotNull(resolvePushRows(api, payload))
        assertEquals(1,rows.size)
        assertEquals("Loaded privately", rows.single().subject)
        assertEquals("social", rows.single().category)
    }
}
