package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class A5ADParityTest {
    @Test fun userEditorNormalizesWhitespaceAndCaseBeforeMarkingDirty() {
        val user = json("id" to "u1", "username" to "reader", "recoveryEmail" to "r@example.org",
            "isAdmin" to false, "aiEnabled" to true)
        assertFalse(adminUserDirty(user, " Reader ", " R@EXAMPLE.ORG ", false, true))
        assertTrue(adminUserDirty(user, "reader2", "r@example.org", false, true))
        assertTrue(adminUserDirty(user, "reader", "", false, true))
        assertTrue(adminUserDirty(user, "reader", "r@example.org", true, true))
        assertTrue(adminUserDirty(user, "reader", "r@example.org", false, false))
    }

    @Test fun userEditorMapsKnownServerErrorsToLocalizedMessages() {
        assertEquals(tr("이미 사용 중인 사용자 이름입니다."),
            adminUserErrorText(ApiError(409, json("error" to "Username already taken"))))
        assertEquals(tr("올바른 이메일 주소가 아닙니다."),
            adminUserErrorText(ApiError(400, json("error" to "Invalid email address"))))
        assertEquals(tr("비밀번호는 UTF-8 기준 72바이트 이하여야 합니다."),
            adminUserErrorText(ApiError(400, json("error" to "Password must be at most 72 bytes"))))
        assertEquals(tr("이 계정의 유일한 로그인 방법입니다. 비밀번호 로그인을 켠 상태에서 먼저 비밀번호를 설정하세요."),
            adminUserErrorText(ApiError(400, json(
                "error" to "This is the user's only way to sign in. Set a password for them first, with password sign-in turned on."))))
        assertEquals("network down", adminUserErrorText(IllegalStateException("network down")))
    }

    @Test fun appDisplayNameTrimsFallsBackAndRejectsLongOrControlNames() {
        assertEquals("MailFlow M3", adminAppDisplayName("   "))
        assertEquals("Studio Mail", adminAppDisplayName("  Studio Mail  "))
        assertEquals("가".repeat(60), adminAppDisplayName("가".repeat(60)))
        assertThrows(IllegalArgumentException::class.java) { adminAppDisplayName("가".repeat(61)) }
        assertThrows(IllegalArgumentException::class.java) { adminAppDisplayName("bad\u0007name") }
    }

    @Test fun oidcAppUrlMismatchWarnsForMalformedStoredAppUrl() {
        assertTrue(oidcAppUrlMismatch("not a url", "https://mail.example.org"))
        assertTrue(oidcAppUrlMismatch("https://other.example.org", "https://mail.example.org"))
        assertFalse(oidcAppUrlMismatch("https://mail.example.org/path", "https://mail.example.org"))
        assertFalse(oidcAppUrlMismatch(" ", "https://mail.example.org"))
    }

    @Test fun smtpInitialFormNormalizesStoredPortNumbersAndDefaults() {
        val fresh = smtpInitialForm(null)
        assertEquals("587", fresh.str("port"))
        assertEquals("STARTTLS", fresh.str("tls"))
        assertEquals("MailFlow", fresh.str("fromName"))
        val stored = smtpInitialForm(json("host" to "smtp.example.org", "port" to 465, "tls" to "SSL",
            "user" to "mailer", "fromName" to "Studio"))
        assertEquals("465", stored.str("port"))
        assertEquals("SSL", stored.str("tls"))
        assertEquals("smtp.example.org", stored.str("host"))
        assertEquals("Studio", stored.str("fromName"))
        assertEquals(stored.toString(), smtpInitialForm(stored).toString())
    }

    @Test fun backupRestartRulesMatchPollingAndUnknownOutcomeHandling() {
        assertFalse(backupHealthPollReady(1, false))
        assertFalse(backupHealthPollReady(7, false))
        assertTrue(backupHealthPollReady(8, false))
        assertTrue(backupHealthPollReady(1, true))
        assertEquals(tr("서버가 응답합니다. 복원 결과를 확인하고 필요하면 다시 로그인하세요."),
            backupRestartStatus(unknown = true, sawDown = false))
        assertEquals(tr("서버가 다시 시작됐습니다. 다시 로그인하세요."),
            backupRestartStatus(unknown = true, sawDown = true))
        assertEquals(tr("서버가 다시 시작됐습니다. 다시 로그인하세요."),
            backupRestartStatus(unknown = false, sawDown = false))
        assertEquals(tr("복원이 완료됐을 수 있지만 서버가 응답하지 않습니다. 서버를 확인하고 다시 로그인하세요."),
            backupTimeoutMessage(unknown = true))
        assertEquals(tr("복원한 서버가 응답하지 않습니다. 서버를 확인하고 다시 로그인하세요."),
            backupTimeoutMessage(unknown = false))
    }

    @Test fun diagnosticAccountReferenceMatchesBackendSha256Prefix() {
        val salt = "0123456789abcdef"
        val id = "account-1"
        val expected = MessageDigest.getInstance("SHA-256")
            .digest("$salt:$id".toByteArray(Charsets.UTF_8))
            .take(4).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val ref = diagnosticAccountRef(salt, id)
        assertEquals(expected, ref)
        assertEquals(8, ref.length)
        assertTrue(ref.matches(Regex("[0-9a-f]{8}")))
    }

    @Test fun aiFormNormalizesBaseUrlValidatesModelsAndKeepsFeatureSwitches() {
        val form = AdminAiForm(
            enabled = true, provider = "api-key", url = " https://ai.example.org/v1/ ", model = "model",
            chatModel = "gpt-5.6-luna", compose = true, summarize = true, newUsers = true,
            tasks = JSONObject(), headers = emptyList()
        )
        val payload = form.payload()
        assertEquals("https://ai.example.org/v1", payload.getJSONObject("apiKeyConfig").str("baseUrl"))
        assertFalse(payload.getJSONObject("apiKeyConfig").has("apiKey"))
        assertTrue(payload.getJSONObject("features").getBoolean("compose"))
        assertTrue(payload.getJSONObject("features").getBoolean("summarize"))
        assertFalse(form.copy(summarize = false).payload().getJSONObject("features").getBoolean("summarize"))
        assertThrows(IllegalArgumentException::class.java) { form.copy(model = "  ").payload() }
        assertThrows(IllegalArgumentException::class.java) { form.copy(url = "http://").payload() }
        assertThrows(IllegalArgumentException::class.java) { form.copy(provider = "chatgpt", chatModel = " ").payload() }
        assertFalse(form.copy(enabled = false, url = "", model = "").payload().getBoolean("enabled"))
        assertEquals("gpt-5.6-luna", AdminAiForm.read(json("config" to json("provider" to "chatgpt"))).chatModel)
    }

    @Test fun diagnosticsReportIncludesServerBuildIdsAndRedactsKeysAndValues() {
        val server = json(
            "versions" to json("backend" to "1.2.3-m3", "gitSha" to "abcdef1234567890"),
            "warnings" to JSONArray().put("token mfat_secret"),
            "config" to json("secret@example.org" to "value", "safe" to "ok"),
            "scheduledSend" to json("pending" to 1),
            "unsupported" to "drop"
        )
        val report = diagnosticsReport(server, "0.5.0", 36)
        assertFalse(report.has("unsupported"))
        assertEquals("0.5.0", report.getJSONObject("versions").str("app"))
        assertEquals("1.2.3-m3", report.getJSONObject("versions").str("backend"))
        assertEquals("abcdef1", report.getJSONObject("versions").str("backendSha"))
        assertEquals(1, report.getJSONObject("scheduledSend").getInt("pending"))
        assertFalse(report.has("secret@example.org"))
        assertTrue(report.getJSONObject("scrub").getInt("hitsRedacted") >= 2)
        assertFalse(report.toString().contains("mfat_secret"))
        assertFalse(report.toString().contains("secret@example.org"))
    }
}
