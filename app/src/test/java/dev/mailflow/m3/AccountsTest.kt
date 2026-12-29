package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountsTest {
    private val existing = json(
        "id" to "1", "name" to "Home", "email_address" to "home@example.org",
        "auth_user" to "in", "smtp_auth_user" to "out", "smtp_port" to 587,
        "smtp_tls" to "STARTTLS", "signature" to "<b>Home</b>"
    )

    @Test fun creationDefaultsLoginToAddressAndUsesNumericPorts() {
        val form = AccountFields(JSONObject()).copy(
            name = "Home", email = "home@example.org", imapHost = "imap.example.org",
            smtpHost = "smtp.example.org", smtpPort = "465"
        )
        val request = form.payload(JSONObject(), " p ", "")
        assertEquals("home@example.org", request.getString("auth_user"))
        assertEquals(" p ", request.getString("auth_pass"))
        assertEquals(993, request.get("imap_port"))
        assertEquals(465, request.get("smtp_port"))
        assertEquals("SSL", request.getString("smtp_tls"))
        assertFalse(request.has("smtp_auth_pass"))
        assertThrows(IllegalArgumentException::class.java) { form.payload(JSONObject(), "", "") }
        assertThrows(IllegalArgumentException::class.java) {
            form.copy(smtpPort = "65536").payload(JSONObject(), "pass", "")
        }
    }

    @Test fun cosmeticEditLeavesCredentialsAndUnrelatedFieldsAlone() {
        val request = AccountFields(existing).copy(name = "Work").payload(existing, "", "")
        assertEquals(1, request.length())
        assertEquals("Work", request.getString("name"))
    }

    @Test fun explicitlyClearingSeparateLoginClearsBothFields() {
        val request = AccountFields(existing).copy(smtpUser = "").payload(existing, "", "")
        assertEquals(JSONObject.NULL, request.get("smtp_auth_user"))
        assertEquals(JSONObject.NULL, request.get("smtp_auth_pass"))
        assertFalse(request.has("auth_pass"))
    }

    @Test fun oauthUpdatesExcludeConnectionFields() {
        existing.put("oauth_provider", "google")
        val form = AccountFields(existing).copy(unified = false, imapHost = "other.example.org")
        val request = form.payload(existing, "impossible", "impossible")
        assertEquals(1, request.length())
        assertFalse(request.getBoolean("include_in_unified_inbox"))
    }
}
