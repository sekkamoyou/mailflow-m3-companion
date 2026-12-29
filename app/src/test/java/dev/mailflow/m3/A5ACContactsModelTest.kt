package dev.mailflow.m3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class A5ACContactsModelTest {
    @Test fun contactEntryTypesNormalizeLegacyServerNamesForEditing() {
        assertEquals("mobile", contactEntryType("cell", email = false))
        assertEquals("mobile", contactEntryType("iphone", email = false))
        assertEquals("mobile", contactEntryType("", email = false))
        assertEquals("mobile", contactEntryType("MOBILE", email = false))
        assertEquals("fax", contactEntryType("fax", email = false))
        assertEquals("work", contactEntryType("WORK", email = false))
        assertEquals("home", contactEntryType("home", email = false))
        assertEquals("other", contactEntryType("pager", email = false))
        assertEquals("other", contactEntryType("", email = true))
        assertEquals("other", contactEntryType("cell", email = true))
        assertEquals("work", contactEntryType("work", email = true))
    }

    @Test fun newContactPayloadCarriesMultipleTypedEmailsAndPhones() {
        val empty = ContactFields(org.json.JSONObject())
        val form = empty.copy(
            firstName = "Sam",
            lastName = "Kim",
            emails = listOf(
                ContactEntry("sam@example.org", type = "work"),
                ContactEntry("sam.home@example.org", type = "home")
            ),
            phones = listOf(
                ContactEntry("+1 555 0100", type = "mobile"),
                ContactEntry("+1 555 0101", type = "fax")
            ),
            notes = "Met at conference"
        )
        val payload = form.payload(empty)
        assertEquals("Sam Kim", payload.str("displayName"))
        assertEquals("Sam", payload.str("firstName"))
        assertEquals("Kim", payload.str("lastName"))
        assertEquals("Met at conference", payload.str("notes"))
        val emails = payload.getJSONArray("emails")
        assertEquals(2, emails.length())
        assertTrue(emails.getJSONObject(0).getBoolean("primary"))
        assertEquals("work", emails.getJSONObject(0).getString("type"))
        assertFalse(emails.getJSONObject(1).getBoolean("primary"))
        assertEquals("home", emails.getJSONObject(1).getString("type"))
        val phones = payload.getJSONArray("phones")
        assertEquals(2, phones.length())
        assertEquals("mobile", phones.getJSONObject(0).getString("type"))
        assertEquals("fax", phones.getJSONObject(1).getString("type"))
    }

    @Test fun editingAutoSavedContactPatchesOnlyChangedFields() {
        val contact = org.json.JSONObject(
            """{"id":"c1","display_name":"Sam","is_auto":true,
            "emails":[{"value":"sam@example.org","type":"work","primary":true}],
            "phones":[],"notes":"Old"}"""
        )
        val original = ContactFields(contact)
        val payload = original.copy(notes = "New").payload(original)
        assertEquals(setOf("notes"), payload.keys().asSequence().toSet())
        assertEquals("New", payload.str("notes"))
        val emails = original.emails
        assertEquals(1, emails.size)
        assertEquals("work", (emails[0].source as? org.json.JSONObject)?.str("type"))
    }

    @Test fun cardDavConnectedFieldsIgnoreStaleServerAndUser() {
        val status = org.json.JSONObject(
            """{"connected":true,"serverUrl":"https://dav.example.org","username":"sam",
            "dupMode":"merge","intervalMin":30,"lastError":null}"""
        )
        val fields = CardDavFields(status)
        assertEquals("https://dav.example.org", fields.server)
        assertEquals("sam", fields.user)
        assertEquals("30", fields.interval)
        assertEquals("merge", fields.duplicates)
        val patch = fields.copy(interval = "45", duplicates = "skip")
            .payload("new-secret", connected = true, allowHttp = false)
        assertEquals(3, patch.length())
        assertEquals("skip", patch.str("dupMode"))
        assertEquals(45, patch.getInt("intervalMin"))
        assertEquals("new-secret", patch.str("password"))
    }

    @Test fun contactEntryArraysKeepBlankRowsOutOfPayload() {
        val empty = ContactFields(org.json.JSONObject())
        val form = empty.copy(
            emails = listOf(ContactEntry("a@example.org"), ContactEntry("   ")),
            phones = listOf(ContactEntry("+1 555"), ContactEntry("  "))
        )
        val payload = form.payload(empty)
        assertEquals(1, payload.getJSONArray("emails").length())
        assertEquals(1, payload.getJSONArray("phones").length())
    }
}
