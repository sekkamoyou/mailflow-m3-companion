package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PushPayloadTest {
    private val first = "11111111-1111-4111-8111-111111111111"
    private val second = "22222222-2222-4222-8222-222222222222"
    private val third = "33333333-3333-4333-8333-333333333333"

    private fun decode(text: String, decrypted: Boolean = true): PushPayload? =
        parsePushPayload(text.toByteArray(Charsets.UTF_8), decrypted)

    @Test fun rejectsUnencryptedEmptyOversizedAndMalformedContent() {
        assertNull(decode("""{"type":"mailflow_test","nonce":"$first"}""", decrypted = false))
        assertNull(parsePushPayload(ByteArray(0), true))
        assertNull(decode("   "))
        assertNull(parsePushPayload(("x".repeat(4097)).toByteArray(), true))
        assertNull(parsePushPayload(byteArrayOf(0xC3.toByte()), true))
        assertNull(decode("not json"))
        assertNull(decode("""{"type":"mailflow_test","nonce":"$first"} trailing"""))
        assertNull(decode("""["$first"]"""))
        assertNull(decode("""{'type':'mailflow_test','nonce':'$first'}"""))
        assertNull(decode("""{"type":"mailflow_test","nonce":"$first",}"""))
        assertNull(decode("""{"type":"mailflow_test","nonce":"$first"}//x"""))
        assertNull(decode("[".repeat(40) + "]".repeat(40)))
    }

    @Test fun parsesNewAndroidMailPayloadWithOrderedIdsAndEmptyRows() {
        val payload = decode(
            """{"type":"mailflow_android","ids":["$second","$first"],"unreadCount":7,"incomplete":true}"""
        ) as PushPayload.NewMail
        assertEquals(listOf(second, first), payload.ids)
        assertTrue(payload.rows.isEmpty())
        assertEquals(7, payload.unreadCount)
        assertTrue(payload.incomplete)

        val minimal = decode("""{"type":"mailflow_android","ids":["$first"]}""") as PushPayload.NewMail
        assertEquals(listOf(first), minimal.ids)
        assertTrue(minimal.rows.isEmpty())
        assertNull(minimal.unreadCount)
        assertFalse(minimal.incomplete)
    }

    @Test fun rejectsMalformedAndroidNewMailPayloads() {
        assertNull(decode("""{"type":"mailflow_android"}"""))
        assertNull(decode("""{"type":"mailflow_android","ids":[]}"""))
        assertNull(decode("""{"type":"mailflow_android","ids":"$first"}"""))
        assertNull(decode("""{"type":"mailflow_android","ids":["not-a-uuid"]}"""))
        assertNull(decode("""{"type":"mailflow_android","ids":["$first","$first"]}"""))
        assertNull(decode("""{"type":"mailflow_android","ids":["$first"],"unreadCount":-1}"""))
        assertNull(decode("""{"type":"mailflow_android","ids":["$first"],"unreadCount":1.5}"""))
        assertNull(decode("""{"type":"mailflow_android","ids":["$first"],"unreadCount":"3"}"""))
        assertNull(decode("""{"type":"mailflow_android","ids":["$first"],"unreadCount":null}"""))
        assertNull(decode("""{"type":"mailflow_android","ids":["$first"],"unreadCount":999999999999999999}"""))
        assertNull(decode("""{"type":"mailflow_android","ids":["$first"],"incomplete":"yes"}"""))
        assertNull(decode("""{"type":"mailflow_android","ids":["$first"],"incomplete":null}"""))
        assertNull(decode("""{"type":"unknown","ids":["$first"]}"""))
        assertNull(decode("""{"type":7,"ids":["$first"]}"""))
        assertNull(decode("""{"type":null}"""))

        val tooMany = JSONObject()
            .put("type", "mailflow_android")
            .put("ids", JSONArray(List(51) { uuidAt(it) }))
        assertNull(decode(tooMany.toString()))
        val max = JSONObject()
            .put("type", "mailflow_android")
            .put("ids", JSONArray(List(50) { uuidAt(it) }))
        assertEquals(50, (decode(max.toString()) as PushPayload.NewMail).ids.size)
    }

    @Test fun parsesReadScheduledAndTestPushesAndRejectsMalformedOnes() {
        val read = decode("""{"type":"mailflow_read","readMessageIds":["$first","$second"]}""") as PushPayload.Read
        assertEquals(listOf(first, second), read.ids)
        val scheduled = decode("""{"type":"mailflow_scheduled","scheduledId":"$first","url":"https://evil.example/"}""") as PushPayload.Scheduled
        assertEquals(first, scheduled.id)
        val test = decode("""{"type":"mailflow_test","nonce":"$first"}""") as PushPayload.Test
        assertEquals(first, test.nonce)

        assertNull(decode("""{"type":"mailflow_read"}"""))
        assertNull(decode("""{"type":"mailflow_read","readMessageIds":[]}"""))
        assertNull(decode("""{"type":"mailflow_read","readMessageIds":["bad"]}"""))
        assertNull(decode("""{"type":"mailflow_read","readMessageIds":["$first","$first"]}"""))
        assertNull(decode("""{"type":"mailflow_read","readMessageIds":"$first"}"""))
        assertNull(decode("""{"type":"mailflow_scheduled"}"""))
        assertNull(decode("""{"type":"mailflow_scheduled","scheduledId":"one"}"""))
        assertNull(decode("""{"type":"mailflow_scheduled","scheduledId":7}"""))
        assertNull(decode("""{"type":"mailflow_test"}"""))
        assertNull(decode("""{"type":"mailflow_test","nonce":"not-a-uuid"}"""))
    }

    @Test fun legacyScheduledRequiresTagAndMatchingRelativeUrl() {
        val payload = decode(
            """{"title":"Scheduled","body":"Not sent","icon":"/icon-512.png","badge":"/badge-96.png","tag":"scheduled-$first","url":"/?scheduled=$first"}"""
        ) as PushPayload.Scheduled
        assertEquals(first, payload.id)

        assertNull(decode("""{"tag":"scheduled-$first","url":"https://example.com/?scheduled=$first"}"""))
        assertNull(decode("""{"tag":"scheduled-$first","url":"/?scheduled=$second"}"""))
        assertNull(decode("""{"tag":"scheduled-$first","url":"/?scheduled=$first&x=1"}"""))
        assertNull(decode("""{"tag":"scheduled-$first","url":"?scheduled=$first"}"""))
        assertNull(decode("""{"tag":"scheduled-$first"}"""))
        assertNull(decode("""{"tag":"scheduled-one","url":"/?scheduled=one"}"""))
        assertNull(decode("""{"tag":7,"url":"/?scheduled=$first"}"""))
    }

    @Test fun legacySingleMailAppliesSummaryOnlyWhenComplete() {
        val payload = decode(
            """{"title":"Ann","body":"Hi","icon":"/icon-512.png","badge":"/badge-96.png","url":"/?m=$first","messageId":"$first","unreadCount":3}"""
        ) as PushPayload.NewMail
        assertEquals(listOf(first), payload.ids)
        assertEquals(
            listOf(IncomingMail(first, "INBOX", "Ann", "Hi", null)),
            payload.rows
        )
        assertEquals(3, payload.unreadCount)
        assertFalse(payload.incomplete)

        val withFolder = decode(
            """{"title":"Ann","body":"Hi","messageId":"$first","messages":[{"id":"$first","folder":"Receipts"}]}"""
        ) as PushPayload.NewMail
        assertEquals("Receipts", withFolder.rows.single().folder)

        val incomplete = decode(
            """{"title":"Ann","body":"Hi","messageId":"$first","url":"/?m=$first","incomplete":true}"""
        ) as PushPayload.NewMail
        assertEquals(listOf(first), incomplete.ids)
        assertTrue(incomplete.rows.isEmpty())
        assertTrue(incomplete.incomplete)
    }

    @Test fun legacyMultiMailDoesNotMisapplySummaryTitleOrBody() {
        val payload = decode(
            """{"title":"Bob","body":"2 new messages","url":"/?m=$second","messageIds":["$first","$second"],"messages":[{"id":"$first","folder":"INBOX"},{"id":"$second","folder":"Receipts"}],"unreadCount":4}"""
        ) as PushPayload.NewMail
        assertEquals(listOf(first, second), payload.ids)
        assertEquals(
            listOf(
                IncomingMail(first, "INBOX", "", "", null),
                IncomingMail(second, "Receipts", "", "", null)
            ),
            payload.rows
        )
        assertEquals(4, payload.unreadCount)
        assertFalse(payload.incomplete)

        val onlyMessages = decode(
            """{"title":"Bob","body":"2 new messages","messages":[{"id":"$first","folder":"INBOX"},{"id":"$second","folder":"Receipts"}]}"""
        ) as PushPayload.NewMail
        assertEquals(listOf(first, second), onlyMessages.ids)
        assertEquals(payload.rows, onlyMessages.rows)

        val clipped = decode(
            """{"title":"Bob","body":"2 new messages","messageIds":["$first","$second"],"messages":[{"id":"$second","folder":"INBOX"}]}"""
        ) as PushPayload.NewMail
        assertEquals(listOf(first, second), clipped.ids)
        assertTrue(clipped.rows.isEmpty())
        assertTrue(clipped.incomplete)
    }

    @Test fun legacySingleFromMessagesCanUseSummaryFields() {
        val payload = decode(
            """{"title":"Ann","body":"Hi","messages":[{"id":"$first","folder":"INBOX"}]}"""
        ) as PushPayload.NewMail
        assertEquals(listOf(first), payload.ids)
        assertEquals(listOf(IncomingMail(first, "INBOX", "Ann", "Hi", null)), payload.rows)
        assertFalse(payload.incomplete)
    }

    @Test fun legacyNewMailIgnoresExternalUrlsAndUnknownExtraFields() {
        val payload = decode(
            """{"title":"Ann","body":"Hi","url":"https://evil.example/?m=$first","messageId":"$first","avatar":"https://evil.example/a.png"}"""
        ) as PushPayload.NewMail
        assertEquals(listOf(first), payload.ids)
        assertEquals(listOf(IncomingMail(first, "INBOX", "Ann", "Hi", null)), payload.rows)
    }

    @Test fun rejectsMalformedLegacyNewMailPayloads() {
        assertNull(decode("""{}"""))
        assertNull(decode("""{"title":"Ann","body":"Hi"}"""))
        assertNull(decode("""{"messageId":"bad"}"""))
        assertNull(decode("""{"messageId":7}"""))
        assertNull(decode("""{"messageIds":[]}"""))
        assertNull(decode("""{"messageIds":["bad"]}"""))
        assertNull(decode("""{"messageIds":["$first","$first"]}"""))
        assertNull(decode("""{"messages":[]}"""))
        assertNull(decode("""{"messages":"$first"}"""))
        assertNull(decode("""{"messages":[{"id":"$first","folder":""}]}"""))
        assertNull(decode("""{"messages":[{"id":"$first"}]}"""))
        assertNull(decode("""{"messages":[{"id":"$first","folder":"${"x".repeat(1001)}"}]}"""))
        assertNull(decode("""{"messages":[{"id":"$first","folder":"INBOX"},{"id":"$first","folder":"INBOX"}]}"""))
        assertNull(decode("""{"messageId":"$first","messageIds":["$first","$second"]}"""))
        assertNull(decode("""{"messageId":"$first","messages":[{"id":"$second","folder":"INBOX"}]}"""))
        assertNull(decode("""{"messageIds":["$first"],"messages":[{"id":"$second","folder":"INBOX"}]}"""))
        assertNull(decode("""{"title":7,"messageId":"$first"}"""))
        assertNull(decode("""{"body":null,"messageId":"$first"}"""))
        assertNull(decode("""{"messageId":"$first","unreadCount":-1}"""))
        assertNull(decode("""{"messageId":"$first","incomplete":"no"}"""))

        val tooMany = JSONObject()
            .put("messages", JSONArray(List(51) { JSONObject().put("id", uuidAt(it)).put("folder", "INBOX") }))
        assertNull(decode(tooMany.toString()))
    }

    @Test fun pushDetailRowsReturnsRequestedOrderAndNormalizesFields() {
        val response = JSONObject().put(
            "messages",
            JSONArray()
                .put(JSONObject()
                    .put("id", third)
                    .put("folder", "Receipts")
                    .put("fromName", "")
                    .put("fromEmail", "bob@example.com")
                    .put("subject", "Bill")
                    .put("category", "newsletter"))
                .put(JSONObject()
                    .put("id", first)
                    .put("folder", "INBOX")
                    .put("fromName", "Ann")
                    .put("fromEmail", "ann@example.com")
                    .put("subject", "Hi")
                    .put("category", JSONObject.NULL))
        )
        val rows = pushDetailRows(listOf(first, second, third), response)
        assertEquals(
            listOf(
                IncomingMail(first, "INBOX", "Ann", "Hi", null),
                IncomingMail(third, "Receipts", "bob@example.com", "Bill", "newsletter")
            ),
            rows
        )

        val blankCategory = JSONObject().put(
            "messages",
            JSONArray().put(JSONObject()
                .put("id", first)
                .put("folder", "INBOX")
                .put("fromName", "Ann")
                .put("fromEmail", "ann@example.com")
                .put("subject", "Hi")
                .put("category", " "))
        )
        assertEquals("primary", pushDetailRows(listOf(first), blankCategory)!!.single().category)

        val subset = pushDetailRows(listOf(first, second), JSONObject().put("messages", JSONArray()))
        assertTrue(subset!!.isEmpty())
        assertTrue(pushDetailRows(emptyList(), JSONObject().put("messages", JSONArray()))!!.isEmpty())
    }

    @Test fun pushDetailRowsRejectsUnexpectedIdsMalformedRowsAndBadRequests() {
        fun oneRow(id: String = first, folder: String = "INBOX") = JSONObject().put(
            "messages",
            JSONArray().put(JSONObject()
                .put("id", id)
                .put("folder", folder)
                .put("fromName", "Ann")
                .put("fromEmail", "ann@example.com")
                .put("subject", "Hi")
                .put("category", "primary"))
        )

        assertEquals(1, pushDetailRows(listOf(first), oneRow())!!.size)
        assertNull(pushDetailRows(listOf(second), oneRow()))
        assertNull(pushDetailRows(listOf("bad"), oneRow()))
        assertNull(pushDetailRows(listOf(first, first), oneRow()))
        assertNull(pushDetailRows(listOf(first), JSONObject()))
        assertNull(pushDetailRows(listOf(first), JSONObject().put("messages", JSONObject.NULL)))
        assertNull(pushDetailRows(listOf(first), JSONObject().put("messages", "nope")))
        assertNull(pushDetailRows(listOf(first), JSONObject().put("messages", JSONArray().put("nope"))))
        assertNull(pushDetailRows(listOf(first), oneRow(folder = "")))
        assertNull(pushDetailRows(listOf(first), oneRow(folder = "x".repeat(1001))))

        val duplicate = JSONObject().put(
            "messages",
            JSONArray()
                .put(oneRow().getJSONArray("messages").getJSONObject(0))
                .put(oneRow().getJSONArray("messages").getJSONObject(0))
        )
        assertNull(pushDetailRows(listOf(first, second), duplicate))

        val tooManyRows = JSONObject().put(
            "messages",
            JSONArray()
                .put(oneRow(first).getJSONArray("messages").getJSONObject(0))
                .put(oneRow(second).getJSONArray("messages").getJSONObject(0))
        )
        assertNull(pushDetailRows(listOf(first), tooManyRows))

        val badType = JSONObject().put(
            "messages",
            JSONArray().put(JSONObject()
                .put("id", first)
                .put("folder", "INBOX")
                .put("fromName", 7)
                .put("fromEmail", "ann@example.com")
                .put("subject", "Hi")
                .put("category", "primary"))
        )
        assertNull(pushDetailRows(listOf(first), badType))

        val badCategory = JSONObject().put(
            "messages",
            JSONArray().put(JSONObject()
                .put("id", first)
                .put("folder", "INBOX")
                .put("fromName", "Ann")
                .put("fromEmail", "ann@example.com")
                .put("subject", "Hi")
                .put("category", 2))
        )
        assertNull(pushDetailRows(listOf(first), badCategory))
    }

    private fun uuidAt(index: Int): String =
        "00000000-0000-4000-8000-${index.toString().padStart(12, '0')}"
}
