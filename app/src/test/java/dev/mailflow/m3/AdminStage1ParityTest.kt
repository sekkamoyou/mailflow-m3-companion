package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class AdminStage1ParityTest {
    @Test fun companionSourceLinksKeepTheAppAndServerRepositoriesDistinct() {
        val companion = "https://github.com/sekkamoyou/mailflow-m3-companion"
        assertEquals(companion, COMPANION_SOURCE_URL)
        assertEquals("$companion/blob/main/LICENSE", mailflowLicenseUrl(""))
        val server = "https://github.com/sekkamoyou/mailflow-m3/"
        assertTrue(MAILFLOW_FRONTEND_SOURCE_URL.startsWith(server))
        assertTrue(MAILFLOW_BACKEND_SOURCE_URL.startsWith(server))
    }

    @Test fun ssoOnlyMfaGuardRequiresDisabledPasswordLoginAndEnabledProvider() {
        val disabled = json("internal_auth_disabled" to "true")
        val providerOn = JSONArray().put(json("id" to "p1", "enabled" to true))
        val providerOff = JSONArray().put(json("id" to "p1", "enabled" to false))
        assertTrue(ssoOnlyMfaLocked(disabled, providerOn))
        assertFalse(ssoOnlyMfaLocked(disabled, providerOff))
        assertFalse(ssoOnlyMfaLocked(disabled, JSONArray()))
        assertFalse(ssoOnlyMfaLocked(disabled, null))
        assertFalse(ssoOnlyMfaLocked(json("internal_auth_disabled" to "false"), providerOn))
        assertTrue(settingBool(disabled, "internal_auth_disabled"))
        assertFalse(settingBool(json("internal_auth_disabled" to "false"), "internal_auth_disabled"))
    }

    @Test fun smtpAllowsPasswordlessNewConfigAndKeepsStoredPassword() {
        val newForm = json("host" to " relay.example.org ", "port" to "25", "tls" to "none",
            "user" to " studio ", "fromEmail" to "", "fromName" to " MailFlow ")
        val blank = smtpPayload(newForm, "")
        assertEquals("relay.example.org", blank.str("host"))
        assertEquals("studio", blank.str("user"))
        assertEquals("", blank.str("pass"))
        assertEquals(25, blank.getInt("port"))
        assertEquals("MailFlow", blank.str("fromName"))

        val existing = newForm.with("pass", ADMIN_KEEP_SECRET)
        assertEquals(ADMIN_KEEP_SECRET, smtpPayload(existing, "").str("pass"))
        assertEquals("new-secret", smtpPayload(existing, "new-secret").str("pass"))
        assertThrows(IllegalArgumentException::class.java) { smtpPayload(newForm.with("host", " "), "") }
        assertThrows(IllegalArgumentException::class.java) { smtpPayload(newForm.with("user", ""), "") }
        assertThrows(IllegalArgumentException::class.java) { smtpPayload(newForm.with("port", "70000"), "") }
        assertThrows(IllegalArgumentException::class.java) { smtpPayload(newForm.with("fromEmail", "not-an-address"), "") }
    }

    @Test fun oidcTemplatesCoverAllProvidersAndPrefillDefaults() {
        val templates = adminOidcTemplates
        assertEquals(12, templates.size)
        assertEquals(listOf("pocketid", "authentik", "authelia", "keycloak", "zitadel", "kanidm",
            "dex", "casdoor", "google", "entra", "gitlab", "custom"), templates.map { it.id })
        val authelia = templates.first { it.id == "authelia" }
        assertEquals("openid email profile groups", authelia.scopes)
        val keycloak = oidcTemplateRow(templates.first { it.id == "keycloak" })
        assertEquals("Keycloak", keycloak.str("name"))
        assertEquals("keycloak", keycloak.str("slug"))
        assertEquals("https://keycloak.example.com/realms/your-realm", keycloak.str("issuer_url"))
        assertEquals("login_existing_only", keycloak.str("provisioning_mode"))
        assertEquals("email", keycloak.str("login_match_claim"))
        assertTrue(keycloak.optBoolean("enabled"))
        assertTrue(keycloak.optBoolean("require_email_verified"))
        val custom = oidcTemplateRow(templates.first { it.id == "custom" })
        assertEquals("", custom.str("name"))
        assertEquals("", custom.str("slug"))
        assertEquals("", custom.str("issuer_url"))
        assertEquals("openid email profile", custom.str("scopes"))
        assertEquals(listOf("email", "preferred_username", "upn"), OIDC_MATCH_CLAIM_SUGGESTIONS)
    }

    @Test fun oidcCallbackUrisAndOAuthStatusLabelsMatchWeb() {
        assertEquals("https://mail.example.org/auth/oidc/work/callback",
            adminOidcCallbackUri("https://mail.example.org/", "work"))
        assertEquals("https://mail.example.org/auth/oidc/<slug>/callback",
            adminOidcCallbackUri("https://mail.example.org", "<slug>"))
        assertEquals("", adminOidcCallbackUri("", "work"))
        assertEquals("", adminOidcCallbackUri("https://mail.example.org", ""))
        assertEquals("https://mail.example.org/oauth/google/callback",
            oauthCallbackUri("https://mail.example.org/", "google"))
        assertEquals("", oauthCallbackUri("", "microsoft"))
        assertEquals(tr("자체 앱 사용 중"), microsoftPersonalStatusLabel(json("personalVia" to "own")))
        assertEquals(tr("MailFlow 공유 앱 사용 중"), microsoftPersonalStatusLabel(json("personalVia" to "shared")))
        assertEquals(tr("사용 안 함"), microsoftPersonalStatusLabel(json("personalVia" to JSONObject.NULL)))
        assertEquals(tr("설정 안 됨"), microsoftWorkStatusLabel(json("workAccounts" to false)))
        assertEquals(tr("자체 앱 사용 중"), microsoftWorkStatusLabel(json("workAccounts" to true)))
    }

    @Test fun authEventLabelsTranslateSsoAndTokenEvents() {
        assertEquals(tr("통합 로그인"), adminEventLabel("sso_login"))
        assertEquals(tr("API 토큰 생성"), adminEventLabel("api_token_created"))
        assertEquals(tr("API 토큰 폐기"), adminEventLabel("api_token_revoked"))
        assertEquals(tr("비밀번호 변경"), adminEventLabel("password_changed"))
        assertEquals(tr("통합 로그인 연결 해제"), adminEventLabel("identity_unlinked"))
        assertEquals("unknown_event", adminEventLabel("unknown_event"))
    }

    @Test fun userAndIdentityActivityTextsHandleRecentAndMissingValues() {
        val now = Instant.parse("2026-01-10T12:00:00Z")
        assertEquals(tr("방금 전"), adminRelativeTime("2026-01-10T11:59:30Z", now))
        assertEquals(tr("{1}분 전", 5), adminRelativeTime("2026-01-10T11:55:00Z", now))
        assertEquals(tr("{1}시간 전", 2), adminRelativeTime("2026-01-10T10:00:00Z", now))
        assertEquals(tr("접속 이력 없음"), adminLastSeenText("", now))
        assertTrue(adminLastSeenText("2026-01-10T11:55:00Z", now).contains(tr("{1}분 전", 5)))
        assertEquals(tr("아직 로그인에 사용하지 않음"), adminIdentityUsageText("", now))
        assertTrue(adminIdentityUsageText("2026-01-09T12:00:00Z", now).contains(tr("{1}일 전", 1)))
    }

    @Test fun inviteGroupingAndLinksFollowExpiryAndUsage() {
        val now = Instant.parse("2026-01-10T00:00:00Z")
        val pending = json("email" to "new@example.org", "token" to "tok-1",
            "used_at" to JSONObject.NULL, "expires_at" to "2026-01-17T00:00:00Z")
        val used = json("email" to "old@example.org", "used_at" to "2026-01-09T00:00:00Z",
            "expires_at" to "2026-01-17T00:00:00Z")
        val expired = json("email" to "gone@example.org", "expires_at" to "2026-01-09T00:00:00Z")
        assertTrue(adminInviteIsPending(pending, now))
        assertFalse(adminInviteIsPending(used, now))
        assertFalse(adminInviteIsPending(expired, now))
        assertFalse(adminInviteIsPending(json("email" to "bad", "expires_at" to "not-a-date"), now))
        assertEquals("https://mail.example.org/register?invite=tok-1",
            adminInviteLink("https://mail.example.org/", "tok-1"))
    }

    @Test fun codexConnectionStateDistinguishesAllStatuses() {
        assertEquals(CodexConnectionState.CONNECTED,
            codexConnectionState(json("connected" to true, "accountLabel" to "a***@example.org"), ""))
        assertEquals(CodexConnectionState.PENDING,
            codexConnectionState(json("connected" to false, "device" to json("flowId" to "f")), ""))
        assertEquals(CodexConnectionState.PENDING,
            codexConnectionState(json("connected" to false, "state" to "pending"), ""))
        assertEquals(CodexConnectionState.RECONNECT_REQUIRED,
            codexConnectionState(json("connected" to false, "reconnectRequired" to true), ""))
        assertEquals(CodexConnectionState.RECONNECT_REQUIRED,
            codexConnectionState(json("connected" to false, "state" to "reconnect_required"), ""))
        assertEquals(CodexConnectionState.RECONNECT_REQUIRED, codexConnectionState(null, "failed"))
        assertEquals(CodexConnectionState.EXPIRED,
            codexConnectionState(json("connected" to false, "state" to "disconnected"), "expired"))
        assertEquals(CodexConnectionState.CANCELLED,
            codexConnectionState(json("connected" to false, "state" to "disconnected"), "cancelled"))
        assertEquals(CodexConnectionState.DISCONNECTED,
            codexConnectionState(json("connected" to false, "state" to "disconnected"), ""))
    }

    @Test fun aboutVersionAndBuildHelpersMatchWebFormatting() {
        assertEquals("v0.9.1-m3", backendVersionLabel("0.9.1"))
        assertEquals("v0.9.1-m3", backendVersionLabel("0.9.1-m3"))
        assertEquals("—", backendVersionLabel("dev"))
        assertEquals("—", backendVersionLabel(null))
        assertEquals("abcdef1", shortBuildId("abcdef1234567890"))
        assertEquals("—", shortBuildId("dev"))
        assertEquals("—", shortBuildId("abc"))
        assertEquals("—", shortBuildId(null))
        assertEquals("https://mail.example.org/licenses/AGPL-3.0.txt",
            mailflowLicenseUrl("https://mail.example.org/"))
        assertEquals(MAILFLOW_LICENSE_FALLBACK_URL, mailflowLicenseUrl(""))
        assertEquals("https://developers.openai.com/api/docs/models", ADMIN_OPENAI_MODELS_URL)
        assertTrue(adminClockTime(0L).isNotBlank())
    }
}
