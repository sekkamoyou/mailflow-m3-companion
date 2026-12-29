package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class A5ADFlowsTest {
    @get:Rule val ui = createComposeRule()

    private fun confirmDialog(label: String) =
        ui.onNode(hasText(label) and hasAnyAncestor(isDialog()) and hasClickAction())

    private class OidcApi : MailApi {
        override val demo = false
        val calls = mutableListOf<String>()
        var deleted = false
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add("$method $path")
            return when {
                method == "GET" && path == "/admin/oidc" -> json(
                    "redirectBase" to "https://mail.example.org",
                    "providers" to JSONArray().apply {
                        if (!deleted) put(json(
                            "id" to "p1", "name" to "Work SSO", "slug" to "work",
                            "issuer_url" to "https://id.example.org", "client_id" to "client",
                            "scopes" to "openid email profile", "provisioning_mode" to "login_existing_only",
                            "allowed_domains" to "", "enabled" to true, "require_email_verified" to true,
                            "allow_insecure" to false, "admin_group_claim" to "", "admin_group_value" to "",
                            "rp_initiated_logout" to false, "idp_enforces_mfa" to false,
                            "login_match_claim" to "email"
                        ))
                    }
                )
                method == "DELETE" && path == "/admin/oidc/p1" -> {
                    deleted = true
                    json("ok" to true)
                }
                else -> error("Unexpected API request: $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun oidcProviderListDeletesAfterConfirmationAndReloads() {
        val api = OidcApi()
        ui.setContent { MaterialExpressiveTheme { AdminProviders(api) {} } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Work SSO").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("삭제").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("제공업체 삭제").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("취소").performClick()
        ui.runOnIdle { assertTrue(api.calls.none { it.startsWith("DELETE") }) }

        ui.onNodeWithText("삭제").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("제공업체 삭제").fetchSemanticsNodes().isNotEmpty() }
        confirmDialog("제공업체 삭제").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("Work SSO").fetchSemanticsNodes().isEmpty() }
        ui.runOnIdle {
            assertEquals(1, api.calls.count { it == "DELETE /admin/oidc/p1" })
            assertTrue(api.calls.count { it == "GET /admin/oidc" } >= 2)
        }
    }

    private class UsersApi : MailApi {
        override val demo = false
        val calls = mutableListOf<String>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add("$method $path")
            return when {
                method == "GET" && path.startsWith("/admin/users?") -> json(
                    "total" to 1,
                    "users" to JSONArray().put(json(
                        "id" to "u1", "username" to "reader", "isAdmin" to false,
                        "totpEnabled" to true, "aiEnabled" to true, "avatar" to "",
                        "recoveryEmail" to "r@example.org", "created_at" to "2025-01-02T03:04:05Z",
                        "lastSeenAt" to ""
                    ))
                )
                method == "GET" && path == "/admin/users/u1/identities" -> json(
                    "identities" to JSONArray().put(json(
                        "id" to "i1", "provider_name" to "Work SSO",
                        "email" to "reader@example.org", "last_used_at" to ""
                    ))
                )
                else -> error("Unexpected API request: $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun userEditorShowsTargetContextAndNormalizesNoOpEdit() {
        val api = UsersApi()
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "me", "isAdmin" to true), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { AdminUsers(mail) {} }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("reader").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("reader").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("reader 편집").fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Work SSO").fetchSemanticsNodes().isNotEmpty() }

        ui.onNodeWithText("MailFlow에 로그인할 때 사용합니다.").assertExists()
        ui.onNodeWithText("\"비밀번호를 잊으셨나요?\" 링크를 받습니다. 비워 두면 삭제됩니다.").assertExists()
        ui.onNodeWithText("비워 두면 현재 비밀번호가 유지됩니다. 새 비밀번호를 저장하면 모든 기기에서 로그아웃됩니다. 해당 사용자의 API 토큰도 함께 삭제됩니다.").assertExists()
        ui.onNodeWithText("비밀번호 로그인이 켜져 있는 동안 새 비밀번호를 설정하면 아래의 SSO 계정 연결도 해제됩니다.").assertExists()
        ui.onNodeWithText("이 사용자가 로그인에 사용할 수 있는 로그인 제공자 계정입니다. 사용자가 모르는 계정은 연결을 해제하세요. 모든 기기에서 로그아웃도 됩니다.").assertExists()

        val username = ui.onNode(hasSetTextAction() and hasText("사용자 이름"))
        username.performTextReplacement(" Reader ")
        ui.waitForIdle()
        ui.onNodeWithText("변경 사항 저장").assertDoesNotExist()

        username.performTextReplacement(" Writer ")
        ui.waitForIdle()
        ui.onNodeWithText("변경 사항 저장").assertIsEnabled()
        ui.onNodeWithText("reader 편집").assertExists()
    }

    private class PolicyApi : MailApi {
        override val demo = false
        var failOidc = true
        val calls = mutableListOf<String>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add("$method $path")
            return when {
                method == "GET" && path == "/admin/settings" -> json(
                    "settings" to json(
                        "app_display_name" to "MailFlow M3", "registration_open" to "true",
                        "internal_auth_disabled" to "true", "api_tokens_enabled" to "true",
                        "auth_max_attempts" to "10", "auth_window_minutes" to "15",
                        "mfa_enforcement" to "off", "mfa_device_trust" to "30d",
                        "allow_private_hosts" to "false", "allow_nonstandard_ports" to "false",
                        "allow_insecure_tls" to "false", "custom_css" to ""
                    )
                )
                method == "GET" && path == "/admin/oidc" -> {
                    if (failOidc) throw ApiError(503, json("error" to "provider list unavailable"))
                    json("providers" to JSONArray().put(json("id" to "p1", "enabled" to true)))
                }
                else -> error("Unexpected API request: $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun policyProviderFailureBlocksMfaEditingUntilRetrySucceeds() {
        val api = PolicyApi()
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "me", "isAdmin" to true), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { AdminPolicy(mail) {} }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("provider list unavailable").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("모든 사용자에게 필수").assertDoesNotExist()
        ui.runOnIdle { api.failOidc = false }
        ui.onNodeWithText("다시 시도").performClick()
        val locked = tr("비밀번호 로그인이 꺼져 있고 활성화된 통합 로그인 제공자가 있으면 2단계 인증 정책을 적용하지 않습니다. 사용자는 통합 로그인 제공업체가 관리하는 2단계 인증을 사용합니다.")
        ui.waitUntil(10000) { ui.onAllNodesWithText(locked).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("모든 사용자에게 필수").assertDoesNotExist()
        ui.runOnIdle { assertTrue(api.calls.count { it == "GET /admin/oidc" } >= 2) }
    }

    private class AiApi(val provider: String, val connected: Boolean) : MailApi {
        override val demo = false
        val calls = mutableListOf<String>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add("$method $path")
            return when {
                method == "GET" && path == "/admin/ai" -> json(
                    "newUsersEnabled" to true,
                    "config" to json(
                        "enabled" to true, "provider" to provider,
                        "apiKeyConfig" to json(
                            "baseUrl" to "https://api.example.org/v1", "model" to "model",
                            "apiKey" to ADMIN_KEEP_SECRET, "extraHeaders" to JSONArray()
                        ),
                        "chatgptConfig" to json("model" to "gpt-5.6-luna"),
                        "features" to json("compose" to true, "summarize" to true)
                    )
                )
                method == "GET" && path == "/admin/ai/codex/status" -> if (connected) {
                    json("connected" to true, "state" to "connected", "accountLabel" to "a***@example.org")
                } else {
                    json("connected" to false, "state" to "disconnected", "reconnectRequired" to false)
                }
                method == "POST" && path == "/admin/ai/test" -> json("ok" to true)
                else -> error("Unexpected API request: $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun aiTestButtonPostsOnlyForSavedApiKeyProvider() {
        val api = AiApi("api-key", connected = false)
        ui.setContent { MaterialExpressiveTheme { AdminAi(api) {} } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("저장된 모델 테스트").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("저장된 모델 테스트").performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("연결 테스트").fetchSemanticsNodes().isNotEmpty() }
        confirmDialog("연결 테스트").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("AI 제공업체가 응답했습니다.").fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle { assertEquals(1, api.calls.count { it == "POST /admin/ai/test" }) }
    }

    @Test fun aiTestButtonFollowsChatGptConnectionState() {
        val disconnected = AiApi("chatgpt", connected = false)
        ui.setContent { MaterialExpressiveTheme { AdminAi(disconnected) {} } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("연결 상태: 연결 안 됨").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("저장된 모델 테스트").assertDoesNotExist()
    }

    @Test fun chatGptConnectedShowsTestButton() {
        val connected = AiApi("chatgpt", connected = true)
        ui.setContent { MaterialExpressiveTheme { AdminAi(connected) {} } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("저장된 모델 테스트").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("저장된 모델 테스트").performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("연결 테스트").fetchSemanticsNodes().isNotEmpty() }
        confirmDialog("연결 테스트").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("AI 제공업체가 응답했습니다.").fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle { assertEquals(1, connected.calls.count { it == "POST /admin/ai/test" }) }
    }

    private class SmtpApi : MailApi {
        override val demo = false
        val calls = mutableListOf<String>()
        val bodies = mutableListOf<JSONObject>()
        var saved: JSONObject? = null
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add("$method $path")
            return when {
                method == "GET" && path == "/admin/system-email" -> json("config" to saved)
                method == "POST" && path == "/admin/system-email" -> {
                    val payload = checkNotNull(body)
                    bodies.add(JSONObject(payload.toString()))
                    saved = json(
                        "host" to payload.str("host"), "port" to payload.getInt("port"),
                        "tls" to payload.str("tls"), "user" to payload.str("user"),
                        "pass" to if (payload.str("pass").isNotEmpty()) ADMIN_KEEP_SECRET else "",
                        "fromName" to payload.str("fromName"), "fromEmail" to payload.str("fromEmail")
                    )
                    json("ok" to true)
                }
                method == "POST" && path == "/admin/system-email/test" -> json("ok" to true)
                method == "DELETE" && path == "/admin/system-email" -> {
                    saved = null
                    json("ok" to true)
                }
                else -> error("Unexpected API request: $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun smtpSaveTestAndDeleteUseStoredConfigurationWithConfirmation() {
        val api = SmtpApi()
        ui.setContent { MaterialExpressiveTheme { AdminSmtp(api) {} } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("STARTTLS (587)").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction() and hasText("SMTP 호스트")).performTextInput("smtp.example.org")
        ui.onNode(hasSetTextAction() and hasText("사용자 이름")).performTextInput("mailer")
        ui.onNodeWithText("저장").performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("SMTP 설정 저장").fetchSemanticsNodes().isNotEmpty() }
        confirmDialog("SMTP 설정 저장").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("저장된 설정으로 연결 테스트").fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle {
            val payload = api.bodies.single()
            assertEquals("smtp.example.org", payload.str("host"))
            assertEquals(587, payload.getInt("port"))
            assertEquals("STARTTLS", payload.str("tls"))
            assertEquals("mailer", payload.str("user"))
            assertEquals("", payload.str("pass"))
            assertEquals("MailFlow", payload.str("fromName"))
        }

        ui.onNodeWithText("저장된 설정으로 연결 테스트").performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("연결 테스트").fetchSemanticsNodes().isNotEmpty() }
        confirmDialog("연결 테스트").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("SMTP 연결을 확인했습니다.").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("SMTP 설정 삭제").performScrollTo().performClick()
        val deleteInDialog = hasText("SMTP 설정 삭제") and hasAnyAncestor(isDialog()) and hasClickAction()
        ui.waitUntil(5000) { ui.onAllNodes(deleteInDialog).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(deleteInDialog).performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("저장된 설정으로 연결 테스트").fetchSemanticsNodes().isEmpty() }
        ui.runOnIdle {
            assertEquals(1, api.calls.count { it == "POST /admin/system-email/test" })
            assertEquals(1, api.calls.count { it == "DELETE /admin/system-email" })
        }
    }

    @Test fun adminAboutShowsPublicVersionsBuildsAndInfoLinks() {
        val api = object : MailApi {
            override val demo = false
            val calls = mutableListOf<String>()
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                calls.add("$method $path")
                return if (method == "GET" && path == "/version") {
                    json("version" to "1.2.3-m3", "sha" to "abcdef1234567890")
                } else {
                    error("Unexpected API request: $method $path")
                }
            }
            override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
        }
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "me", "isAdmin" to true), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { AdminAbout(mail, {}, {}) }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("v1.2.3-m3").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("v1.2.3-m3").assertExists()
        assertTrue(ui.onAllNodesWithText("abcdef1").fetchSemanticsNodes().isNotEmpty())
        ui.onNodeWithText("클라이언트 버전").assertExists()
        ui.onNodeWithText("클라이언트 빌드").assertExists()
        assertTrue(ui.onAllNodesWithText(BuildConfig.VERSION_NAME).fetchSemanticsNodes().isNotEmpty())
        ui.onNodeWithText("mailflow.sh").assertExists()
        ui.onNodeWithText("AGPL-3.0").assertExists()
        ui.onNodeWithText("프런트엔드 소스").assertExists()
        ui.onNodeWithText("백엔드 소스").assertExists()
        ui.onNodeWithText("Ko-fi").assertExists()
        ui.onNodeWithText("GitHub Sponsors").assertExists()
        ui.onNodeWithText("비즈니스 라이선스").assertExists()
        ui.onNodeWithText("진단 보고서 생성").performScrollTo().assertIsDisplayed()
        ui.runOnIdle { assertTrue(api.calls.all { it == "GET /version" }) }
    }

    private class NoticeApi : MailApi {
        override val demo = false
        val calls = mutableListOf<String>()
        val choices = mutableListOf<String>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add("$method $path")
            return when {
                method == "GET" && path == "/admin/business-notice" -> json("show" to true)
                method == "POST" && path == "/admin/business-notice" -> {
                    choices.add(body?.str("choice").orEmpty())
                    json("ok" to true)
                }
                else -> error("Unexpected API request: $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun businessNoticePostsEachChoiceAndHidesAfterSuccess() {
        val apiState = mutableStateOf(NoticeApi())
        ui.setContent {
            val api = apiState.value
            val scope = rememberCoroutineScope()
            val mail = remember(api) { Mailbox(api, json("id" to "me", "isAdmin" to true), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { AdminScreen(mail) {} }
        }
        val cases = listOf("이미 보유" to "licensed", "개인용" to "not_business", "나중에" to "later")
        cases.forEachIndexed { index, (label, choice) ->
            ui.waitUntil(10000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            val api = apiState.value
            ui.onNodeWithText(label).performScrollTo().performClick()
            ui.waitUntil(5000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isEmpty() }
            ui.runOnIdle {
                assertEquals(listOf(choice), api.choices)
                assertTrue(api.calls.any { it == "GET /admin/business-notice" })
                assertFalse(api.calls.any { it == "POST /admin/business-notice" && api.choices.isEmpty() })
            }
            if (index < cases.lastIndex) ui.runOnIdle { apiState.value = NoticeApi() }
        }
    }
}
