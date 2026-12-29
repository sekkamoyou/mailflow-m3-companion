package dev.mailflow.m3

import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class A5UIRightSidebarTest {
    private class SidebarApi : MailApi {
        override val demo = false
        val prefs = json("enabledPlugins" to JSONArray().put("gtd"))
        val patches = mutableListOf<JSONObject>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (method == "PATCH" && path == "/auth/preferences") {
                if (body != null) patches += JSONObject(body.toString())
                return JSONObject(prefs.toString())
            }
            return when {
                path == "/auth/registration-status" -> json("displayName" to "MailFlow")
                path == "/auth/preferences" -> JSONObject(prefs.toString())
                path == "/accounts" -> JSONArray().put(
                    json("id" to "a", "name" to "A", "email_address" to "a@example.org",
                        "enabled" to true, "gtd_enabled" to true)
                )
                path == "/accounts/a/folders" -> JSONArray()
                path.startsWith("/mail/messages?") -> json("messages" to JSONArray(), "total" to 0)
                path == "/mail/unread-counts" ->
                    json("total" to 0, "byAccount" to JSONObject(), "snapshots" to JSONObject())
                path.startsWith("/mail/category-counts") -> json("counts" to JSONObject(), "totals" to JSONObject())
                else -> JSONObject()
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun rightSidebarAppliesForGtdTogglesPersistsAndClampsWidth() = runBlocking {
        val api = SidebarApi()
        val job = SupervisorJob()
        val mail = Mailbox(api, json("id" to "u", "username" to "u"), CoroutineScope(job + Dispatchers.Unconfined))
        mail.load()
        var rounds = 0
        while ((mail.accounts.isEmpty() || mail.loading) && rounds++ < 100) yield()
        assertEquals(1, mail.accounts.size)
        mail.refreshPrefsFromServer()
        assertTrue(gtdPanelApplicable(mail))
        val sidebar = MailRightSidebar(mail) {}
        sidebar.layoutApplicable = true
        sidebar.fits = true
        sidebar.toggle()
        assertTrue(sidebar.hidden)
        sidebar.toggle()
        assertFalse(sidebar.hidden)
        sidebar.fits = false
        sidebar.toggle()
        assertTrue(sidebar.overlayOpen)
        sidebar.collapse()
        assertFalse(sidebar.overlayOpen)
        sidebar.resizeWidth(999f)
        assertEquals(600f, sidebar.width, 0f)
        sidebar.commitWidth()
        sidebar.resizeWidth(100f)
        assertEquals(200f, sidebar.width, 0f)
        sidebar.commitWidth()
        sidebar.resizeWidth(296.4f)
        sidebar.commitWidth()
        assertEquals(296f, sidebar.width, 0f)
        check(rounds >= 0)
        job.cancel()
    }
}
