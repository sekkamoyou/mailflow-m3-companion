package dev.mailflow.m3

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class GtdModelTest {
    @Test fun batchesOnlyIncludeAuthenticatedActiveAccountsOncePerMessage() {
        val accounts = listOf(json("id" to "a", "gtd_enabled" to true), json("id" to "b", "gtd_enabled" to true),
            json("id" to "off", "gtd_enabled" to true, "enabled" to false), json("id" to "inactive"))
        val visible = (0..100).map { json("account_id" to "a", "id" to "id-$it") } +
            listOf("unknown", "off", "inactive", "b", "b").map { json("account_id" to it, "id" to "id-$it") }
        val batches = gtdBatches(accounts, visible)
        assertEquals(listOf("a", "a", "b"), batches.map { it.account })
        assertEquals(listOf(100, 1, 1), batches.map { it.ids.size })
        assertEquals("id-b", batches.last().payload().getJSONArray("messageIds").getString(0))
        assertTrue(gtdBatches(emptyList(), visible).isEmpty())
    }

    @Test fun reservedNamesTraversalAndCollidingPathsAreRefused() {
        for (value in listOf("INBOX", "[Gmail]/Trash", "x/../Sent", "Watch", "x".repeat(256))) {
            assertThrows(IllegalArgumentException::class.java) { folderOverrides(mapOf("todo" to value)) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            folderOverrides(mapOf("todo" to "보낸편지함"), setOf("보낸편지함"))
        }
        assertEquals(0, folderOverrides(gtdDefaults).length())
        assertEquals("Work/Todo", folderOverrides(mapOf("todo" to " Work/Todo ")).str("todo"))
    }

    @Test fun waitingSectionsArePerAccountAndCompletionOnlyRemovesRepresentedStates() {
        val row = json("id" to "one", "account_id" to "a", "message_id" to "header", "date" to "2026-10-01")
        val newest = row.with("id", "two").put("date", "2026-10-03")
        val other = row.with("account_id", "b")
        val sections = json("watch" to json("threads" to JSONArray(listOf(row, other))),
            "delegated" to json("threads" to JSONArray().put(newest)))
        val heads = gtdHeads(sections, "waiting")
        assertEquals(2, heads.size)
        assertEquals("two", heads.first().message.id)
        assertEquals(listOf("watch", "delegated"), heads.first().states)
        assertEquals(listOf("watch"), heads.last().states)
        assertTrue(gtdDoneResult(json("archiveFailed" to true)).contains("실패"))
    }

    @Test fun sampleSupportsActivateClassifyUndoAndDoneWithoutExternalMail() {
        val sample = GtdSample()
        val row = json("id" to "one", "folder" to "INBOX", "is_read" to false)
        val account = json("id" to "studio")
        val prefs = json()
        fun request(path: String, data: org.json.JSONObject) = sample.request(path, "POST", data, listOf(row), account, prefs) as org.json.JSONObject
        request("/plugins/gtd", json("activated" to true))
        assertTrue(prefs.getJSONArray("enabledPlugins").toString().contains("gtd"))
        request("/accounts/studio", json("gtd_enabled" to true))
        val token = request("/gtd/classify", json("messageId" to row.id, "state" to "watch")).getJSONObject("undoToken")
        assertEquals(listOf("watch"), gtdMetadataStates(request("/gtd/metadata", json()), row.id))
        request("/gtd/classify/undo", token)
        assertTrue(gtdMetadataStates(request("/gtd/metadata", json()), row.id).isEmpty())
        request("/gtd/done", json("id" to row.id))
        assertTrue(row.read)
        assertEquals("Archive", row.str("folder"))
    }
}
