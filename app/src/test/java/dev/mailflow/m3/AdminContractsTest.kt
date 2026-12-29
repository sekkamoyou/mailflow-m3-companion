package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AdminContractsTest {
    private val admin = json(
        "id" to "my-id", "username" to "admin", "recoveryEmail" to "admin@example.org",
        "isAdmin" to true, "aiEnabled" to false
    )

    @Test fun changesOnlyIncludeFieldsTheAdminEdited() {
        val changes = userChanges(admin, "my-id", " ADMIN ", "  ADMIN@example.org", true, true)
        assertEquals(1, changes.length())
        assertTrue(changes.getBoolean("aiEnabled"))
        val clear = userChanges(admin, "my-id", "admin", "", true, false)
        assertTrue(clear.has("recoveryEmail"))
        assertEquals("", clear.str("recoveryEmail"))
    }

    @Test fun blockSelfDemotionAndInvalidRecoveryData() {
        assertThrows(IllegalArgumentException::class.java) { userChanges(admin, "my-id", "admin", "", false, false) }
        assertThrows(IllegalArgumentException::class.java) { userChanges(admin, "other", "bad\nname", "", false, false) }
        assertThrows(IllegalArgumentException::class.java) { userChanges(admin, "other", "admin", "no-domain", false, false) }
        assertFalse(userChanges(admin, "other", "admin", "", false, true).getBoolean("isAdmin"))
    }

    @Test fun passwordMatchesAndHasAtMost72Utf8Bytes() {
        val valid = "한".repeat(24)
        assertTrue(adminPasswordValid(valid, valid))
        assertFalse(adminPasswordValid(valid + "x", valid + "x"))
        assertFalse(adminPasswordValid("short", "short"))
        assertFalse(adminPasswordValid("long enough", "different"))
    }

    @Test fun bothRateLimitsAreCheckedBeforePatching() {
        assertThrows(IllegalArgumentException::class.java) { loginRatePatch("1", "1441") }
        assertThrows(IllegalArgumentException::class.java) { loginRatePatch("01extra", "1") }
        assertThrows(IllegalArgumentException::class.java) { loginRatePatch("0", "1") }
        val limits = loginRatePatch("100", "1440")
        assertEquals(1440, limits.getInt("auth_window_minutes"))
        assertEquals(100, limits.getInt("auth_max_attempts"))
    }

    private val provider = json(
        "id" to "one", "name" to "Work login", "slug" to "work",
        "issuer_url" to "https://login.example.org", "client_id" to "test-id",
        "allowed_domains" to "example.org", "enabled" to false, "private_field" to "unrelated"
    )

    @Test fun providerChangesPreserveSecretsAndDoNotRepeatDisable() {
        val edit = oidcFields(provider).with("allowed_domains", "")
        val patch = oidcPayload(provider, edit, "")
        assertEquals(1, patch.length())
        assertTrue(patch.has("allowed_domains") && patch.isNull("allowed_domains"))
        assertFalse(patch.has("enabled"))
        assertFalse(patch.has("client_secret"))
        val generated = oidcPayload(JSONObject(), edit, "new-key")
        assertEquals("new-key", generated.getString("client_secret"))
        assertFalse(generated.has("private_field"))
        assertEquals("login_existing_only", generated.getString("provisioning_mode"))
        assertTrue(generated.getBoolean("require_email_verified"))
    }

    @Test fun rejectInvalidProvidersBeforeSubmission() {
        val fields = oidcFields(provider)
        assertThrows(IllegalArgumentException::class.java) { oidcPayload(JSONObject(), fields, ADMIN_KEEP_SECRET) }
        assertThrows(IllegalArgumentException::class.java) { oidcPayload(provider, fields.with("slug", "a/b"), "") }
        assertThrows(IllegalArgumentException::class.java) {
            oidcPayload(provider, fields.with("issuer_url", "http://login.example.org"), "")
        }
        assertFalse(serverUrl("https://token@example.org"))
        assertFalse(serverUrl("file:///local", allowHttp = true))
        assertTrue(serverUrl("https://login.example.org/tenant"))
    }

    @Test fun credentialsArePreservedAcrossSmtpAndOAuthEdits() {
        val masked = json("clientSecret" to ADMIN_KEEP_SECRET)
        val google = oauthCredentials("google", masked, "client-id", "", "", "", envRedirect = true)
        assertEquals(ADMIN_KEEP_SECRET, google.str("clientSecret"))
        assertFalse(google.has("tenantId"))
        assertThrows(IllegalArgumentException::class.java) {
            oauthCredentials("google", masked, "client-id", "", "", "", envRedirect = false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            oauthCredentials("microsoft", null, "client-id", "", "", "", envRedirect = false)
        }
        val smtp = json("host" to "relay.example.org", "port" to 587, "user" to "studio", "pass" to ADMIN_KEEP_SECRET)
        assertEquals(ADMIN_KEEP_SECRET, smtpPayload(smtp, "").str("pass"))
        assertEquals("different", smtpPayload(smtp, "different").str("pass"))
        assertThrows(IllegalArgumentException::class.java) { smtpPayload(smtp.with("port", "0"), "secret") }
    }

    @Test fun aiEditsPreserveTaskChoicesAndNeverSubmitUnmodifiedSecrets() {
        val config = json(
            "provider" to "api-key", "enabled" to true,
            "features" to json("compose" to false),
            "apiKeyConfig" to json(
                "model" to "general", "baseUrl" to "https://ai.example.org/v1/", "apiKey" to ADMIN_KEEP_SECRET,
                "taskModels" to json("translate" to json("model" to "translator", "reasoningEffort" to "low")),
                "extraHeaders" to JSONArray().put(json("name" to "X-Example", "value" to ADMIN_KEEP_SECRET))
            )
        )
        val form = AdminAiForm.read(json("config" to config, "newUsersEnabled" to false))
        val save = form.payload()
        val output = save.getJSONObject("apiKeyConfig")
        assertFalse(save.getBoolean("newUsersEnabled"))
        assertFalse(save.getJSONObject("features").getBoolean("compose"))
        assertFalse(output.has("apiKey"))
        assertEquals("translator", output.getJSONObject("taskModels").getJSONObject("translate").str("model"))
        assertEquals(ADMIN_KEEP_SECRET, output.getJSONArray("extraHeaders").getJSONObject(0).str("value"))
        assertThrows(IllegalArgumentException::class.java) {
            form.copy(headers = listOf(form.headers.single().copy(key = "New-Header"))).payload()
        }
    }

    @Test fun reportOnlyExportsExpectedSectionsAndRedactsNestedPii() {
        val server = json(
            "unsafe" to "private", "accounts" to JSONArray().put(json("ref" to "4df612ab", "host" to "127.0.0.1")),
            "warnings" to JSONArray().put("name@example.org").put("mfat_secret").put("Bearer token"),
            "scrub" to json("hitsRedacted" to 2, "fieldsDropped" to 1)
        )
        val report = diagnosticsReport(server, "0.1.0", 37)
        assertFalse(report.has("unsafe"))
        assertEquals("4df612ab", report.getJSONArray("accounts").getJSONObject(0).str("ref"))
        assertFalse(report.toString().contains("name@example.org"))
        assertEquals(6, report.getJSONObject("scrub").getInt("hitsRedacted"))
        assertEquals(1, report.getJSONObject("scrub").getInt("fieldsDropped"))
        assertFalse(report.getJSONObject("meta").str("reportId").isEmpty())
    }
}
