package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountsSampleTest {
    private val sample = AccountsSample()
    private val account = json("id" to "studio", "email_address" to "studio@example.invalid")
    private val rows = mutableListOf(
        json("id" to "1", "folder" to "INBOX", "from_email" to "sender@example.invalid", "category" to "newsletter"),
        json("id" to "2", "folder" to "INBOX", "from_email" to "sender@example.invalid", "category" to "primary"),
        json("id" to "3", "folder" to "프로젝트"),
    )
    private fun request(path: String, method: String = "GET", body: JSONObject = JSONObject()) =
        sample.request(path, method, body, mapOf("fromEmail" to "sender@example.invalid"), rows, account)

    @Test fun sampleShowsChosenAliasAndNeverSavesCredentials() {
        val alias = request("/accounts/studio/aliases", "POST", json("name" to "Samples", "email" to "test@example.invalid")) as JSONObject
        val sent = JSONObject()
        sample.decorate(sent, json("aliasId" to alias.id), account)
        assertEquals("test@example.invalid", sent.str("from_email"))
        request("/accounts/studio", "PUT", json("auth_pass" to "x", "imap_host" to "example.org", "signature" to "Hello"))
        assertFalse(account.has("auth_pass"))
        assertFalse(account.has("imap_host"))
        assertEquals("Hello", account.str("signature"))
    }

    @Test fun folderPathsAndMailMoveTogether() {
        request("/mail/folders", "POST", json("name" to "Photos", "parentPath" to "프로젝트"))
        request("/mail/folders/rename", "POST", json("oldPath" to "프로젝트", "newName" to "Archive 2025"))
        val paths = (request("/accounts/studio/folders") as JSONArray).objects().map { it.str("path") }
        assertTrue("Archive 2025/Photos" in paths)
        assertEquals("Archive 2025", rows.last().str("folder"))
        request("/mail/mark-all-read", "POST", json("folder" to "INBOX"))
        assertTrue(rows.first().read)
        assertFalse(rows.last().read)
    }

    @Test fun cleanupExcludesReceiptsFromNewsletterSender() {
        val preview = request("/mail/cleanup-preview") as JSONObject
        assertEquals(listOf("1"), validatedCleanupIds(preview, "studio", "sender@example.invalid"))
    }
}
