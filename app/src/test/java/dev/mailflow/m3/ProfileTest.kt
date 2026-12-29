package dev.mailflow.m3

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ProfileTest {
    @Test fun passwordLengthCheckedInUtf8Bytes() {
        assertEquals("가".repeat(24), passwordChange("old", "가".repeat(24), "가".repeat(24)).str("newPassword"))
        assertThrows(IllegalArgumentException::class.java) { passwordChange("old", "가".repeat(25), "가".repeat(25)) }
        assertThrows(IllegalArgumentException::class.java) { passwordChange("old", "short", "short") }
        assertThrows(IllegalArgumentException::class.java) { passwordChange("old", "longvalue", "different") }
    }

    @Test fun reauthOnlyUsesRequestedCredential() {
        assertEquals("pass", identityConfirmation("password", "pass").str("password"))
        assertFalse(identityConfirmation("totp", "001234").has("password"))
        assertEquals("001234", identityConfirmation("totp", "001234").str("totpCode"))
        for (mode in listOf("oidc", "totpSetup", "unknown", "")) {
            assertThrows(IllegalStateException::class.java) { identityConfirmation(mode, "123456") }
        }
    }

    @Test fun tokenRespectsServerExpiryAndScopePolicy() {
        val policy = json("enabled" to true, "reauth" to "totp", "expiryChoices" to JSONArray(listOf(7, 30)))
        fun issue(scope: Set<String>, days: Int) = tokenRequest(policy, "Reader", scope, days, "123456")
        val body = issue(setOf("read", "attachments"), 7)
        assertEquals(2, body.getJSONArray("scopes").length())
        assertEquals(7, body.getInt("expiresInDays"))
        assertEquals("123456", body.str("totpCode"))
        assertThrows(IllegalArgumentException::class.java) { issue(setOf("read"), 365) }
        assertThrows(IllegalArgumentException::class.java) { issue(emptySet(), 7) }
        assertThrows(IllegalArgumentException::class.java) { issue(setOf("send"), 7) }
        policy.put("enabled", false)
        assertThrows(IllegalArgumentException::class.java) { issue(setOf("read"), 7) }
    }
}
