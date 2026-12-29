package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountsOptionsTest {
    @Test fun yahooJapanUsesLocalPartUnlessMailboxExplicitlySupplied() {
        val form = AccountFields(JSONObject()).copy(name = "Test", email = "mailbox@yahoo.co.jp",
            imapHost = "imap.mail.yahoo.co.jp", smtpHost = "smtp.mail.yahoo.co.jp", smtpPort = "465")
        assertEquals("mailbox", form.payload(JSONObject(), "pass", "").str("auth_user"))
        assertEquals("name", form.copy(user = "name").payload(JSONObject(), "pass", "").str("auth_user"))
    }

    private val row = json("id" to "one", "name" to "Me", "email_address" to "me@example.org",
        "auto_bcc_addresses" to JSONArray().put("archive@example.org"), "signature" to "<p>Saved</p>",
        "folder_mappings" to json("drafts" to "Drafts", "custom" to "Saved"))

    @Test fun automaticRecipientsPreserveHiddenAddressesAndRejectAmbiguity() {
        val initial = AccountFields(row)
        val patch = initial.copy(cc = "work@example.org, WORK@example.org").payload(row, "", "")
        assertEquals(2, patch.length())
        assertEquals(1, patch.getJSONArray("auto_cc_addresses").length())
        assertEquals("archive@example.org", patch.getJSONArray("auto_bcc_addresses").getString(0))
        for (invalid in listOf("Archive@example.org", "hello", "hello@bad", "hello@a\nx.org",
            (1..11).joinToString(",") { "m$it@example.org" })) {
            assertThrows(IllegalArgumentException::class.java) { initial.copy(cc = invalid).payload(row, "", "") }
        }
    }

    @Test fun appearanceAndDeliveryTogglesNeverOverwriteASignature() {
        val patch = AccountFields(row).copy(enabled = false, notifications = false, signatureEnabled = false,
            icon = "📮", color = "#445566").payload(row, "", "")
        assertEquals(5, patch.length())
        assertFalse(patch.has("signature"))
        assertFalse(patch.has("auth_user"))
        assertFalse(patch.getBoolean("notifications_enabled"))
        assertEquals("📮", patch.getString("icon"))
    }

    @Test fun delegatedOAuthMailboxDoesNotChangeOAuthServers() {
        row.put("oauth_provider", "microsoft")
        val patch = AccountFields(row).copy(user = "team@example.org", smtpTls = "SSL", skipVerify = true)
            .payload(row, "hidden", "secret")
        assertEquals(1, patch.length())
        assertEquals("team@example.org", patch.getString("auth_user"))
    }

    @Test fun reorderIncludesAllAccountsOnce() {
        val list = listOf(row, json("id" to "two"), json("id" to "three"))
        assertEquals("""["two","three","one"]""", reorderAccounts(list, 0, 2).getJSONArray("ids").toString())
        assertThrows(IllegalArgumentException::class.java) { reorderAccounts(list + row, 0, 3) }
    }

    @Test fun aliasPayloadRejectsHeaderInjectionAndClearsOptionalFields() {
        val alias = MailAlias("Work", "work@example.org", "", "")
        assertEquals(JSONObject.NULL, alias.payload().get("reply_to"))
        assertEquals(JSONObject.NULL, alias.payload().get("signature"))
        assertThrows(IllegalArgumentException::class.java) {
            alias.copy(reply = "a@b.test\nBcc: team@example.org").payload()
        }
        assertThrows(IllegalArgumentException::class.java) { alias.copy(name = "Work\r\nOther").payload() }
    }

    @Test fun mappingsFallBackToServerWithoutOverwritingUnknownKeys() {
        val patch = folderMappingPatch(row, mapOf("drafts" to "", "trash" to "Bin")).getJSONObject("folder_mappings")
        assertFalse(patch.has("drafts"))
        assertEquals("Bin", patch.getString("trash"))
        assertEquals("Saved", patch.getString("custom"))
        assertEquals("Drafts", row.getJSONObject("folder_mappings").getString("drafts"))
    }
}
