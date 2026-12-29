package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class A5ACAccountsModelTest {
    @Test fun prefilledAccountStartsWithWebDefaultPaletteColor() {
        for (provider in MailProvider.values()) {
            val row = prefilledAccount("me@example.org", provider)
            assertEquals(provider.name, "#6366f1", row.str("color"))
        }
        val gmail = prefilledAccount("me@gmail.com", MailProvider.GMAIL)
        assertEquals("imap.gmail.com", gmail.str("imap_host"))
        assertEquals("smtp.gmail.com", gmail.str("smtp_host"))
        assertEquals("993", gmail.str("imap_port"))
        assertEquals("587", gmail.str("smtp_port"))
        assertEquals("STARTTLS", gmail.str("smtp_tls"))
        val other = prefilledAccount("me@example.org", MailProvider.OTHER)
        assertFalse(other.has("imap_host"))
        assertEquals("me@example.org", other.str("auth_user"))
    }

    @Test fun settingsSearchEntriesMapToAccountEditorTargets() {
        val expected = mapOf(
            "accounts-signature" to AccountEditorTarget.SIGNATURE,
            "accounts-auto-cc" to AccountEditorTarget.AUTO_CC,
            "accounts-auto-bcc" to AccountEditorTarget.AUTO_BCC,
            "accounts-imap" to AccountEditorTarget.IMAP,
            "accounts-smtp" to AccountEditorTarget.SMTP,
            "accounts-color" to AccountEditorTarget.COLOR
        )
        assertEquals(expected.size, AccountEditorTarget.entries.size)
        for ((entry, target) in expected) {
            assertEquals(target, AccountEditorTarget.fromEntry(entry))
            assertEquals(entry, target.entryId)
        }
        assertNull(AccountEditorTarget.fromEntry("accounts-add"))
        assertNull(AccountEditorTarget.fromEntry("accounts-alias"))
        assertNull(AccountEditorTarget.fromEntry("accounts-oauth"))
    }

    @Test fun browserReconnectOutcomeKeepsAccountEmailForRetryAndSuccess() {
        val connected = browserReconnectOutcome(
            json("connection" to "connected"), "google", "acct-1", "me@gmail.com"
        )
        assertEquals("me@gmail.com", connected.email)
        assertEquals("", connected.retryAccountId)
        assertNotNull(connected.notice)
        assertFalse(connected.notice!!.failed)
        assertTrue(connected.notice!!.message.contains("me@gmail.com"))

        val failed = browserReconnectOutcome(
            json("connection" to "failed", "code" to "ms_imap_disabled_work", "error" to "IMAP off"),
            "microsoft", "acct-2", "me@contoso.com"
        )
        assertEquals("me@contoso.com", failed.email)
        assertEquals("acct-2", failed.retryAccountId)
        assertTrue(failed.notice!!.failed)
        assertTrue(failed.notice!!.message.contains("me@contoso.com"))
    }

    @Test fun signInAgainChoosesBrowserOnlyForGoogleOrRedirectedConfidentialMicrosoft() {
        assertTrue(signInAgainUsesBrowser("google", oauthPublicClient = true, microsoftWorkRedirect = false))
        assertTrue(signInAgainUsesBrowser("google", oauthPublicClient = false, microsoftWorkRedirect = false))
        assertTrue(signInAgainUsesBrowser("microsoft", oauthPublicClient = false, microsoftWorkRedirect = true))
        assertFalse(signInAgainUsesBrowser("microsoft", oauthPublicClient = true, microsoftWorkRedirect = true))
        assertFalse(signInAgainUsesBrowser("microsoft", oauthPublicClient = false, microsoftWorkRedirect = false))
    }

    @Test fun delegatedMailboxChangeOnlySendsMailbox() {
        val account = json(
            "id" to "a1", "name" to "Work", "email_address" to "me@outlook.com",
            "oauth_provider" to "microsoft", "auth_user" to "shared@example.org",
            "imap_host" to "outlook.office365.com", "smtp_host" to "smtp.office365.com"
        )
        val reset = AccountFields(account).copy(user = "").payload(account, "", "")
        assertEquals(JSONObject().apply { put("auth_user", "me@outlook.com") }.toString(), reset.toString())
    }
}
