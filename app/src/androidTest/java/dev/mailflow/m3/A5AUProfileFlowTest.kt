package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.io.OutputStream

class A5AUProfileFlowTest {
    @get:Rule val ui = createComposeRule()

    private fun user(hasPassword: Boolean = true) = json(
        "id" to "user-1", "username" to "alice", "displayName" to "Alice",
        "hasPassword" to hasPassword, "totpEnabled" to false
    )

    private fun showProfile(api: MailApi, entry: String, account: JSONObject = user()) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, account, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            CompositionLocalProvider(LocalSettingsEntry provides entry) {
                MaterialExpressiveTheme { ProfileScreen(mail) {} }
            }
        }
    }

    private fun tokenRow(id: String, name: String) = json(
        "id" to id, "name" to name, "scopes" to JSONArray(listOf("read")),
        "createdAt" to "2026-01-02T03:04:05Z", "expiresAt" to "2026-04-02T03:04:05Z",
        "expired" to false
    )

    private inner class TokenApi(
        private val token: JSONObject? = null,
        private val createError: Boolean = false,
        private val deleteCode: Int = 200
    ) : MailApi {
        override val demo = false
        var deleted = false
        var gets = 0
        val requests = mutableListOf<String>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            requests += "$method $path"
            return when {
                method == "GET" && path == "/api-tokens" -> {
                    gets++
                    val tokens = JSONArray()
                    // A 404 delete means another tab already removed it; the next list omits it.
                    if (token != null && !(deleted && deleteCode == 404)) tokens.put(token)
                    json("enabled" to true, "reauth" to "password", "maxTokens" to 20,
                        "expiryChoices" to JSONArray(listOf(7, 30, 90)), "tokens" to tokens)
                }
                method == "POST" && path == "/api-tokens" -> {
                    if (createError) throw ApiError(400, json("error" to "Incorrect password", "reauth" to "password"))
                    json("token" to "mfat_${"x".repeat(43)}", "apiToken" to tokenRow("t2", "MCP"))
                }
                method == "DELETE" && path == "/api-tokens/t1" -> {
                    deleted = true
                    if (deleteCode != 200) throw ApiError(deleteCode, json("error" to "API token not found"))
                    json("ok" to true)
                }
                else -> error("Unexpected API request: $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun searchedProfileTokenEntryOpensTokenListDirectly() {
        val api = TokenApi(tokenRow("t1", "Script token"))
        showProfile(api, "profile-tokens")
        ui.waitUntil(10000) { ui.onAllNodesWithText("토큰 만들기").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(api.requests.contains("GET /api-tokens"))
        assertTrue(ui.onAllNodesWithText("개인 API 토큰").fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun passwordEntryStaysOnProfileHomeWhenAccountHasNoPassword() {
        val api = TokenApi()
        showProfile(api, "profile-password", user(hasPassword = false))
        ui.waitUntil(10000) { ui.onAllNodesWithText("프로필 및 보안").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("현재 비밀번호").assertDoesNotExist()
        ui.onNodeWithText("비밀번호 변경").assertDoesNotExist()
        assertTrue(api.requests.isEmpty())
    }

    @Test fun tokenCreateWaitsForNameAndConfirmationAndClearsRefusedPassword() {
        val api = TokenApi(createError = true)
        showProfile(api, "profile-tokens")
        ui.waitUntil(10000) { ui.onAllNodesWithText("토큰 만들기").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("토큰 만들기").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("만들기").fetchSemanticsNodes().isNotEmpty() }

        val save = ui.onNode(hasText("만들기") and hasClickAction())
        save.assertIsNotEnabled()
        val fields = ui.onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement("MCP server")
        ui.waitForIdle()
        // A name alone is not enough: the password confirmation is still required.
        save.assertIsNotEnabled()
        fields[1].performTextInput("wrong pw")
        ui.waitForIdle()
        save.assertIsEnabled().performClick()

        ui.waitUntil(10000) {
            api.requests.count { it == "POST /api-tokens" } == 1 &&
                ui.onAllNodesWithText("Incorrect password").fetchSemanticsNodes().isNotEmpty() &&
                runCatching { save.assertIsNotEnabled() }.isSuccess
        }
        assertEquals(1, api.requests.count { it == "POST /api-tokens" })
    }

    @Test fun tokenCreationRevealsPasswordAndShowsTheOneTimeSecretOnce() {
        val api = TokenApi()
        showProfile(api, "profile-tokens")
        ui.waitUntil(10000) { ui.onAllNodesWithText("토큰 만들기").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("토큰 만들기").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("만들기").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("입력 내용 표시").performScrollTo().performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription("입력 내용 숨기기").fetchSemanticsNodes().isNotEmpty()
        }
        val fields = ui.onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement("MCP server")
        fields[1].performTextInput("secret pw")
        ui.waitForIdle()
        ui.onNode(hasText("만들기") and hasClickAction()).assertIsEnabled().performClick()
        val issued = "mfat_" + "x".repeat(43)
        ui.waitUntil(10000) { ui.onAllNodesWithText(issued).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(api.requests.contains("POST /api-tokens"))
        ui.onNodeWithText("확인").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText(issued).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun revokingAnAlreadyGoneTokenReloadsTheListWithoutAnError() {
        val api = TokenApi(tokenRow("t1", "Script token"), deleteCode = 404)
        showProfile(api, "profile-tokens")
        ui.waitUntil(10000) { ui.onAllNodesWithText("Script token").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("Script token 폐기").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("폐기").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("폐기") and hasClickAction()).performClick()
        ui.waitUntil(10000) {
            api.deleted && api.gets >= 2 &&
                ui.onAllNodesWithText("발급한 토큰이 없습니다.").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(ui.onAllNodesWithText("API token not found").fetchSemanticsNodes().isEmpty())
    }

    private class RecoveryApi(private val reauth: String = "totp") : MailApi {
        override val demo = false
        var gets = 0
        val patches = mutableListOf<JSONObject>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            return when {
                method == "GET" && path == "/auth/profile/recovery-email" -> {
                    gets++
                    json("email" to "old@example.org", "reauth" to reauth)
                }
                method == "PATCH" && path == "/auth/profile/recovery-email" -> {
                    patches += JSONObject(checkNotNull(body).toString())
                    throw ApiError(400, json("error" to "Confirm with your current two-factor code", "reauth" to reauth))
                }
                else -> error("Unexpected API request: $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun recoveryPasswordConfirmationHasItsOwnRevealToggle() {
        showProfile(RecoveryApi(reauth = "password"), "profile-recovery")
        ui.waitUntil(10000) { ui.onAllNodesWithText("현재 비밀번호").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("입력 내용 표시").performScrollTo().performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription("입력 내용 숨기기").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private class IdentitiesApi : MailApi {
        override val demo = false
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (method == "GET" && path == "/auth/oidc/identities") return json(
                "identities" to JSONArray().put(json(
                    "id" to "id-1", "provider_name" to "Work SSO", "email" to "alice@example.org",
                    "issuer" to "https://id.example.org", "last_used_at" to "2026-01-02T03:04:05Z"
                ))
            )
            error("Unexpected API request: $method $path")
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun searchedIdentityEntryListsTheLinkedProviderAndEmail() {
        showProfile(IdentitiesApi(), "profile-identities")
        ui.waitUntil(10000) { ui.onAllNodesWithText("Work SSO").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(ui.onAllNodesWithText("alice@example.org").fetchSemanticsNodes().isNotEmpty())
        assertTrue(ui.onAllNodesWithText("연결된 로그인 계정").fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun refusedRecoveryChangeClearsCodeReloadsRequirementAndKeepsDraft() {
        val api = RecoveryApi()
        showProfile(api, "profile-recovery")
        ui.waitUntil(10000) { ui.onAllNodesWithText("복구 이메일").fetchSemanticsNodes().isNotEmpty() }
        val fields = ui.onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement("new@example.org")
        fields[1].performTextInput("123456")
        ui.waitForIdle()
        ui.onNode(hasText("저장") and hasClickAction()).assertIsEnabled().performClick()
        ui.waitUntil(10000) { api.patches.size == 1 && api.gets >= 2 }
        assertEquals("new@example.org", api.patches.single().str("email"))
        assertEquals("123456", api.patches.single().str("totpCode"))
        val save = ui.onNode(hasText("저장") and hasClickAction())
        ui.waitUntil(5000) { runCatching { save.assertIsNotEnabled() }.isSuccess }
        val address = ui.onAllNodes(hasSetTextAction())[0]
        assertEquals("new@example.org",
            address.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    private class SetupApi : MailApi {
        override val demo = false
        var setupCalls = 0
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (method == "GET" && path == "/totp/setup") {
                setupCalls++
                if (setupCalls == 1) throw IOException("offline")
                return json("secret" to "JBSWY3DPEHPK3PXP", "qrCode" to "data:image/png;base64,AAAA")
            }
            error("Unexpected API request: $method $path")
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    private class SessionApi : MailApi {
        override val demo = false
        var fail = true
        val patches = mutableListOf<JSONObject>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (method == "PATCH" && path == "/auth/preferences") {
                val change = JSONObject(checkNotNull(body).toString())
                patches += change
                if (fail) throw IOException("offline")
                return JSONObject(change.toString())
            }
            error("Unexpected API request: $method $path")
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun sessionDaysFromTheRealSettingsMenuShowsFailureRetryAndSaved() {
        val api = SessionApi()
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, user(), scope).apply { page = Page.SETTINGS } }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme {
                key(mail.page) {
                    WithSettingsEntry(mail, mail.page) {
                        when (mail.page) {
                            Page.SETTINGS -> SettingsScreen(mail, mail::previousPage, {})
                            Page.PROFILE -> ProfileScreen(mail, mail::previousPage)
                            else -> Unit
                        }
                    }
                }
            }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("프로필과 보안").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("프로필과 보안").performScrollTo().performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("프로필 및 보안").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("로그인 유지 기간").performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("{1}일", 14)).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText(tr("{1}일", 14)) and hasAnyAncestor(isPopup())).performClick()
        ui.waitUntil(10000) {
            api.patches.size == 1 && ui.onAllNodesWithText(tr("다시 시도")).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(14, api.patches.single().optInt("sessionDays"))
        assertTrue(ui.onAllNodesWithText(tr("저장하지 못했습니다. 변경 내용은 유지됩니다. 다시 시도하세요."))
            .fetchSemanticsNodes().isNotEmpty())
        ui.runOnIdle { api.fail = false }
        ui.onNodeWithText(tr("다시 시도")).performClick()
        ui.waitUntil(10000) {
            api.patches.size == 2 && ui.onAllNodesWithText(tr("기간을 저장했습니다."))
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(14, api.patches.last().optInt("sessionDays"))
        assertTrue(ui.onAllNodesWithText(tr("다시 시도")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun twoFactorSetupFailureCanBeRetriedInsideTheDialog() {
        val api = SetupApi()
        showProfile(api, "profile-2fa")
        ui.waitUntil(10000) { ui.onAllNodesWithText("인증 앱 연결").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("인증 앱 연결") and hasClickAction()).performClick()
        ui.waitUntil(10000) { api.setupCalls == 1 && ui.onAllNodesWithText("다시 시도").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("다시 시도").performClick()
        ui.waitUntil(10000) {
            api.setupCalls == 2 &&
                ui.onAllNodesWithText("JBSWY3DPEHPK3PXP").fetchSemanticsNodes().isNotEmpty()
        }
    }
}
