package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class M3DirectoryModelTest {
    @Test fun materialAccountColorsAreDistinctAndAcceptedAsHex() {
        assertEquals(10, accountPalette.size)
        assertEquals(10, accountPalette.values.distinct().size)
        assertTrue(accountPalette.keys.all { Regex("#[A-F0-9]{6}").matches(it) })
    }

    @Test fun wideLayoutMatchesWebBreakpoint() {
        assertFalse(m3DirectoryWideLayout(839f))
        assertTrue(m3DirectoryWideLayout(840f))
        assertTrue(m3DirectoryWideLayout(1280f))
        assertEquals(100, M3_CONTACT_PAGE_SIZE)
        assertEquals(300L, M3_CONTACT_SEARCH_DEBOUNCE_MS)
    }

    @Test fun avatarPaletteMatchesWebHash() {
        assertEquals(0xFF6366F1, m3ContactAvatarColor(""))
        assertEquals(0xFF06B6D4, m3ContactAvatarColor("Alice"))
        assertEquals(0xFFEAB308, m3ContactAvatarColor("Bob"))
        assertEquals(0xFF8B5CF6, m3ContactAvatarColor("sam@example.org"))
        assertEquals(0xFFEC4899, m3ContactAvatarColor("이름"))
        assertEquals("sam@example.org", m3ContactAvatarSeed("", "sam@example.org"))
        assertEquals("Sam", m3ContactAvatarSeed("Sam", "sam@example.org"))
        assertEquals(10, m3ContactAvatarPalette.size)
    }

    @Test fun accountPayloadAddsCategorizationOnlyChange() {
        val account = json(
            "id" to "a1", "name" to "Home", "email_address" to "home@example.org",
            "categorization_enabled" to false, "imap_host" to "imap.example.org", "imap_port" to 993
        )
        val form = AccountFields(account)
        val request = m3AccountPayload(account, form, "", "", true)
        assertEquals(1, request.length())
        assertTrue(request.getBoolean("categorization_enabled"))
        val unchanged = assertThrows(IllegalArgumentException::class.java) {
            m3AccountPayload(account, form, "", "", false)
        }
        assertEquals(tr("변경된 내용이 없습니다."), unchanged.message)

        val nameChanged = m3AccountPayload(account, form.copy(name = "Work"), "", "", false)
        assertEquals("Work", nameChanged.str("name"))
        assertFalse(nameChanged.has("categorization_enabled"))

        val both = m3AccountPayload(account, form.copy(name = "Work"), "", "", true)
        assertEquals("Work", both.str("name"))
        assertTrue(both.getBoolean("categorization_enabled"))
        assertEquals(2, both.length())
    }

    @Test fun oauthAccountCategorizationUpdateSkipsConnectionFields() {
        val account = json(
            "id" to "a2", "name" to "Google", "email_address" to "me@gmail.com",
            "oauth_provider" to "google", "categorization_enabled" to false
        )
        val request = m3AccountPayload(account, AccountFields(account), "", "", true)
        assertEquals(1, request.length())
        assertTrue(request.getBoolean("categorization_enabled"))
    }

    @Test fun cardDavConnectPayloadValidatesSchemeCaseInsensitively() {
        val form = CardDavFields("HTTPS://contacts.example.org", "sam", "30", "skip")
        val connect = form.payload("secret", connected = false, allowHttp = false)
        assertEquals("HTTPS://contacts.example.org", connect.str("serverUrl"))
        assertEquals("sam", connect.str("username"))
        assertEquals("secret", connect.str("password"))
        assertEquals(30, connect.getInt("intervalMin"))
        assertEquals("skip", connect.str("dupMode"))
        assertEquals(5, connect.length())

        val http = CardDavFields("http://contacts.example.org", "sam", "60", "merge")
        assertThrows(IllegalArgumentException::class.java) {
            http.payload("secret", connected = false, allowHttp = false)
        }
        val allowed = http.payload("secret", connected = false, allowHttp = true)
        assertEquals("http://contacts.example.org", allowed.str("serverUrl"))
        assertEquals(60, allowed.getInt("intervalMin"))
        assertEquals(2, form.payload("", connected = true, allowHttp = false).length())
    }
}
