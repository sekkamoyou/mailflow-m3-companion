package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ContactsTest {
    @Test fun derivesNameWhenCreatingWithoutExplicitDisplayName() {
        val empty = ContactFields(JSONObject())
        val payload = empty.copy(firstName = "Sam", lastName = "Kim").payload(empty)
        assertEquals("Sam Kim", payload.str("displayName"))
        assertEquals("Kim", payload.str("lastName"))
    }

    @Test fun cardDavUpdateDoesNotOverwriteStoredPasswordOrHost() {
        val form = CardDavFields("https://contacts.example.org", "sam", "60", "merge")
        val patch = form.payload("", connected = true, allowHttp = false)
        assertEquals(2, patch.length())
        assertEquals("merge", patch.str("dupMode"))
        assertFalse(patch.has("password"))
        assertFalse(patch.has("serverUrl"))
        assertThrows(IllegalArgumentException::class.java) { form.copy(interval = "5").payload("", true, false) }
        assertThrows(IllegalArgumentException::class.java) { form.copy(server = "http://host").payload("pass", false, false) }
        assertThrows(IllegalArgumentException::class.java) { form.copy(server = "https://a:b@host").payload("pass", false, true) }
        assertEquals("pass", form.payload("pass", false, false).str("password"))
    }
    private val original = ContactFields(json(
        "display_name" to "Sam", "primary_email" to "sam@example.org",
        "emails" to JSONArray()
            .put(json("value" to "sam@example.org", "type" to "work", "primary" to true))
            .put(json("value" to "sam2@example.org", "type" to "home", "primary" to false)),
        "organization" to "Office"
    ))

    @Test fun onlyChangedFieldsArePatched() {
        val request = original.copy(name = "New").payload(original)
        assertEquals(1, request.length())
        assertEquals("New", request.getString("displayName"))
    }

    @Test fun removingFirstEmailPreservesSecondaryMetadataWithoutMutatingSource() {
        val request = original.copy(emails = original.emails.drop(1)).payload(original)
        val item = request.getJSONArray("emails").getJSONObject(0)
        assertEquals("sam2@example.org", item.getString("value"))
        assertEquals("home", item.getString("type"))
        assertTrue(item.getBoolean("primary"))
        assertFalse(original.emails[1].source!!.getBoolean("primary"))
    }

    @Test fun newEmailOnlyContactAndInvalidInput() {
        val empty = ContactFields(JSONObject())
        val valid = empty.copy(emails = listOf(ContactEntry("sam@example.org")))
        val item = valid.payload(empty).getJSONArray("emails").getJSONObject(0)
        assertEquals("sam@example.org", item.getString("value"))
        assertTrue(item.getBoolean("primary"))
        assertThrows(IllegalArgumentException::class.java) { empty.payload(empty) }
        assertThrows(IllegalArgumentException::class.java) {
            empty.copy(emails = listOf(ContactEntry("sam@example.org,second@example.org"))).payload(empty)
        }
    }
}
