package dev.mailflow.m3

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class A5AUAuthParityTest {
    @Test fun profileSettingsEntriesMapToTheirPageAndKeepGuards() {
        assertEquals(ProfilePage.DETAILS, profileEntryPage("profile-edit", demo = false, hasPassword = true))
        assertEquals(ProfilePage.PASSWORD, profileEntryPage("profile-password", demo = false, hasPassword = true))
        assertEquals(ProfilePage.RECOVERY, profileEntryPage("profile-recovery", demo = false, hasPassword = false))
        assertEquals(ProfilePage.TWO_FACTOR, profileEntryPage("profile-2fa", demo = false, hasPassword = true))
        assertEquals(ProfilePage.IDENTITIES, profileEntryPage("profile-identities", demo = false, hasPassword = true))
        assertEquals(ProfilePage.TOKENS, profileEntryPage("profile-tokens", demo = false, hasPassword = true))
        assertNull(profileEntryPage("profile-password", demo = false, hasPassword = false))
        for (entry in listOf("profile-edit", "profile-password", "profile-recovery", "profile-2fa",
            "profile-identities", "profile-tokens")) {
            assertNull(entry, profileEntryPage(entry, demo = true, hasPassword = true))
        }
        assertNull(profileEntryPage("profile", demo = false, hasPassword = true))
        assertNull(profileEntryPage("", demo = false, hasPassword = true))
    }

    @Test fun recoverySaveNeedsAChangedAddressAndTheRequestedConfirmation() {
        assertTrue(recoveryChangeReady("password", emailChanged = true, "secret"))
        assertFalse(recoveryChangeReady("password", emailChanged = false, "secret"))
        assertFalse(recoveryChangeReady("password", emailChanged = true, ""))
        assertTrue(recoveryChangeReady("totp", emailChanged = true, "001234"))
        assertFalse(recoveryChangeReady("totp", emailChanged = true, "12345"))
        assertFalse(recoveryChangeReady("totp", emailChanged = true, "12345a"))
        assertFalse(recoveryChangeReady("oidc", emailChanged = true, "123456"))
        assertFalse(recoveryChangeReady("", emailChanged = true, "secret"))
    }

    @Test fun recoveryPayloadClearsTheAddressWithNullAndUsesOnlyTheRequestedCredential() {
        val removed = recoveryEmailPayload("   ", "password", "secret")
        assertTrue(removed.isNull("email"))
        assertEquals("secret", removed.str("password"))
        assertFalse(removed.has("totpCode"))
        val changed = recoveryEmailPayload(" new@example.org ", "totp", "001234")
        assertEquals("new@example.org", changed.str("email"))
        assertEquals("001234", changed.str("totpCode"))
        assertFalse(changed.has("password"))
        assertThrows(IllegalArgumentException::class.java) { recoveryEmailPayload("a@example.org", "password", "") }
        assertThrows(IllegalArgumentException::class.java) { recoveryEmailPayload("a@example.org", "totp", "12345") }
    }

    @Test fun tokenFormEnforcesNameScopesExpiryAndConfirmationBeforeSubmit() {
        val policy = json(
            "enabled" to true, "reauth" to "password",
            "expiryChoices" to JSONArray(listOf(7, 30, 90))
        )
        assertTrue(tokenFormReady(policy, "  MCP server ", setOf("read"), 90, "pw"))
        assertFalse(tokenFormReady(policy, "   ", setOf("read"), 90, "pw"))
        assertFalse(tokenFormReady(policy, "a".repeat(61), setOf("read"), 90, "pw"))
        assertFalse(tokenFormReady(policy, "tab\tname", setOf("read"), 90, "pw"))
        assertFalse(tokenFormReady(policy, "MCP", emptySet(), 90, "pw"))
        assertFalse(tokenFormReady(policy, "MCP", setOf("send"), 90, "pw"))
        assertFalse(tokenFormReady(policy, "MCP", setOf("organize"), 90, "pw"))
        assertTrue(tokenFormReady(policy, "MCP", setOf("read", "organize"), 7, "pw"))
        assertFalse(tokenFormReady(policy, "MCP", setOf("read"), 365, "pw"))
        assertFalse(tokenFormReady(policy, "MCP", setOf("read"), 90, ""))

        policy.put("reauth", "totp")
        assertTrue(tokenFormReady(policy, "MCP", setOf("read"), 30, "001234"))
        assertFalse(tokenFormReady(policy, "MCP", setOf("read"), 30, "12345"))
        assertFalse(tokenFormReady(policy, "MCP", setOf("read"), 30, "12345a"))

        policy.put("reauth", "oidc")
        assertFalse(tokenFormReady(policy, "MCP", setOf("read"), 30, "123456"))
        policy.put("enabled", false)
        policy.put("reauth", "password")
        assertFalse(tokenFormReady(policy, "MCP", setOf("read"), 30, "pw"))
    }

    @Test fun passwordAndTokenErrorsKeepTheWebRecoveryBehavior() {
        assertEquals("비밀번호가 올바르지 않습니다. 다시 시도하세요.",
            passwordChangeErrorText(ApiError(403, json("error" to "Current password is incorrect", "code" to "wrong_password"))))
        assertEquals("너무 많은 시도가 있었습니다. 잠시 후 다시 시도하세요.",
            passwordChangeErrorText(ApiError(429, json("error" to "Too many attempts"))))
        assertNull(passwordChangeErrorText(ApiError(500, json("error" to "Failed"))))
        assertNull(passwordChangeErrorText(ApiError(400, json("error" to "weak", "code" to "weak_password"))))
        assertTrue(tokenRevokeGone(ApiError(404, json("error" to "API token not found"))))
        assertFalse(tokenRevokeGone(ApiError(403, json("error" to "Forbidden"))))
        assertFalse(tokenRevokeGone(ApiError(500, json("error" to "Failed"))))
    }

    @Test fun emailOtpHintIsHiddenWhenTheFirstSendFailedOrNoAddressIsKnown() {
        assertEquals("인증 코드가 m***@example.org(으)로 전송되었습니다.",
            emailOtpSentDescription("m***@example.org", failed = false))
        assertNull(emailOtpSentDescription("m***@example.org", failed = true))
        assertNull(emailOtpSentDescription("", failed = false))
    }
}
