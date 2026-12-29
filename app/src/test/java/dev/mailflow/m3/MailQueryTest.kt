package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class MailQueryTest {
    @Test fun shortcutOverridesAndSequencesExpire() {
        val keys = KeySequence()
        val overrides = json("compose" to "ctrl+n", "archive" to "")
        assertNull(keys.resolve("c", 0, overrides))
        assertNull(keys.resolve("e", 1, overrides))
        assertEquals("compose", keys.resolve("ctrl+n", 2, overrides))
        assertEquals("pending", keys.resolve("g", 3, overrides))
        assertEquals("goInbox", keys.resolve("i", 12, overrides))
        assertEquals("pending", keys.resolve("g", 16, overrides))
        assertEquals("loadRemoteImages", keys.resolve("i", 1100, overrides))
        assertEquals("palette", keys.resolve("ctrl+k", 1200, overrides))
    }

    @Test fun folderOrderKeepsOtherFoldersAndSkipsSearch() {
        val sorted = MailQuery(sort = "from", ascending = true, starredFirst = true)
        val prefs = sorted.orderPreferences(json())
        val other = MailQuery(account = "id", folder = "Archive", ascending = true)
        val both = other.orderPreferences(prefs)
        assertEquals(sorted, MailQuery().withOrder(both))
        assertEquals(other, other.copy(ascending = false).withOrder(both))
        assertEquals("date", MailQuery(search = "query").withOrder(both).sort)
        assertEquals(other, other.copy(ascending = false).withOrder(MailQuery().orderPreferences(both)))
        assertEquals(1, prefs.getJSONObject("listSort").length())
    }

    @Test fun onlyLinksFromTheCurrentServerResolveToMail() {
        val origin = "https://mail.example.org:8443"
        val ref = "<a+/b&c@test.invalid>"
        val row = json("id" to "one", "message_id" to ref)
        val link = messageLink(origin, row)
        assertEquals(ref, messageReference(origin, link))
        assertEquals("one", messageReference(origin, messageLink(origin, json("id" to "one"))))
        assertNull(messageReference(origin, link.replace(":8443", "")))
        assertNull(messageReference(origin, link.replace("mail.example.org", "mail.example.org.other")))
        assertNull(messageReference(origin, link.replace("https", "http")))
        assertNull(messageReference(origin, "$link&m=two"))
        assertNull(messageReference(origin, "from:name@example.org"))
    }

    @Test fun conversationPreferenceOverridesLegacyFlagAndExcludesSearch() {
        assertEquals("off", conversationMode(json("threadedView" to true, "conversationMode" to "off")))
        assertEquals("list", conversationMode(json("threadedView" to true)))
        assertEquals("pane", conversationMode(json("conversationMode" to "pane")))
        assertTrue(MailQuery().path(0, threaded = true, pane = true).contains("threaded=true&threadScope=all"))
        assertFalse(MailQuery(search = "hello").path(0, threaded = true, pane = true).contains("thread"))
        assertFalse(MailQuery(folder = "Snoozed").path(0, threaded = true, pane = true).contains("thread"))
    }

    @Test fun originRejectsCredentialsPathsAndInsecureServers() {
        assertEquals("https://mail.example.org:8443", serverOrigin("mail.example.org:8443/api/"))
        assertEquals("http://10.0.2.2:3000", serverOrigin("http://10.0.2.2:3000", true))
        listOf("", "https://a:b@mail.example", "https://example.org/?secret=token",
            "https://example.org/apps/mail", "https://example.org/#inbox", "http://localhost",
            "http://10.0.2.2", "http://mail.example.org", "file:///tmp/test").forEach {
            assertThrows(IllegalArgumentException::class.java) { serverOrigin(it, debug = false) }
        }
        assertThrows(IllegalArgumentException::class.java) { serverOrigin("http://10.0.2.2.example.com", true) }
    }

    @Test fun searchAndListHaveDifferentUnreadParameters() {
        val view = MailQuery(account = "one", folder = "A&B / 회사", unread = true, category = "primary")
        assertEquals("/mail/messages?limit=50&offset=50&accountId=one&folder=A%26B%20%2F%20%ED%9A%8C%EC%82%AC&unreadOnly=true&sort=date&dir=desc",
            view.path(50))
        assertEquals("/search?limit=50&offset=0&accountId=one&q=from%3Aa%2Bb%40example.org%20is%3Aunread",
            view.copy(search = "from:a+b@example.org").path(0))
        assertTrue(MailQuery(folder = "role:sent").path(0).contains("folder=role%3Asent"))
        assertFalse(MailQuery().path(0).contains("accountId"))
    }

    @Test fun separateAppearanceOnlyUpdatesMobileProfile() {
        val config = json("mode" to "separate", "mobile" to json("theme" to "dark", "colorPalette" to "teal"),
            "shared" to json("theme" to "light"))
        val appearance = Appearance.parse(config)
        assertEquals("teal", appearance.palette)
        assertEquals("dark", appearance.theme)
        val op = appearance.operation("owner", json("theme" to "system")).getJSONObject("materialAppearance")
        assertEquals("owner", op.getString("ownerId"))
        assertEquals("mobile", op.getString("target"))
        assertFalse(op.has("mode"))
        assertEquals("shared", appearance.operation("owner").getJSONObject("materialAppearance").getString("mode"))
    }
}
