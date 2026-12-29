package dev.mailflow.m3

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class A5ACAccountsComposeTest {
    @get:Rule val ui = createComposeRule()

    private data class Call(val method: String, val path: String, val body: JSONObject?)

    private class TestApi(private val responder: (String, String, JSONObject?) -> Any) : MailApi {
        override val demo = false
        val calls = mutableListOf<Call>()
        override suspend fun request(
            method: String, path: String, body: JSONObject?, idempotencyKey: String?
        ): Any {
            calls.add(Call(method, path, body))
            return responder(method, path, body)
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download $path")
    }

    private fun account(
        id: String = "a1", name: String = "Office", email: String = "office@example.org",
        extra: JSONObject = JSONObject()
    ) = json(
        "id" to id, "name" to name, "email_address" to email,
        "imap_host" to "imap.example.org", "imap_port" to 993,
        "auth_user" to email, "smtp_host" to "smtp.example.org", "smtp_port" to 587,
        "smtp_tls" to "STARTTLS", "color" to "#6366f1", "icon" to "",
        "enabled" to true, "categorization_enabled" to false, "antispam_enabled" to false,
        "signature_enabled" to true, "include_in_unified_inbox" to true,
        "notifications_enabled" to true, "signature" to "", "sender_name" to ""
    ).also { row -> extra.keys().forEach { row.put(it, extra.get(it)) } }

    private fun writes(api: TestApi) =
        api.calls.filter { it.method in setOf("POST", "PUT", "PATCH", "DELETE") }

    private fun baseResponder(
        admin: Boolean = false,
        googleSignIn: Boolean = false,
        personalMicrosoft: Boolean = false,
        accounts: List<JSONObject> = emptyList()
    ): (String, String, JSONObject?) -> Any = { method, path, body ->
        when {
            method == "GET" && path == "/integrations/status" -> json(
                "google" to json("signIn" to googleSignIn),
                "microsoft" to json(
                    "personalAccounts" to personalMicrosoft,
                    "workAccounts" to false,
                    "personalVia" to if (personalMicrosoft) "shared" else JSONObject.NULL,
                    "personalRedirect" to false, "workRedirect" to false
                )
            )
            method == "GET" && path == "/auth/me" -> json("user" to json("isAdmin" to admin))
            method == "GET" && path == "/auth/preferences" -> json("categorizationEnabled" to false)
            method == "GET" && path == "/admin/settings" ->
                json("settings" to json("allow_insecure_tls" to "false"))
            method == "GET" && path.endsWith("/aliases") -> JSONArray()
            method == "POST" && path == "/oauth/microsoft/device" -> json(
                "userCode" to "ABCD-1234", "verificationUri" to "https://microsoft.com/devicelogin",
                "expiresIn" to 900, "interval" to 60
            )
            method == "PUT" && path.startsWith("/accounts/") -> body ?: JSONObject()
            method == "PATCH" && path == "/accounts/order" -> json("ok" to true)
            method == "GET" && path == "/accounts" -> JSONArray(accounts)
            else -> error("Unexpected API call $method $path")
        }
    }

    @Test fun settingsAddEntryOpensChooserWithoutNetworkWrites() {
        val api = TestApi(baseResponder())
        ui.setContent {
            CompositionLocalProvider(LocalSettingsEntry provides "accounts-add") {
                MaterialTheme { AccountsScreen(api, listOf(account()), {}, {}) }
            }
        }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("이메일 계정 추가")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("이메일 계정 추가")).assertIsDisplayed()
        assertTrue(writes(api).isEmpty())
        ui.onNodeWithContentDescription(tr("뒤로")).performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(tr("이메일 계정 추가")).fetchSemanticsNodes().isEmpty() &&
                ui.onAllNodesWithText(tr("이메일 계정")).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(writes(api).isEmpty())
    }

    @Test fun settingsColorEntryOpensAccountEditorScrolledToColorWithoutWrites() {
        val api = TestApi(baseResponder())
        ui.setContent {
            CompositionLocalProvider(LocalSettingsEntry provides "accounts-color") {
                MaterialTheme { AccountsScreen(api, listOf(account()), {}, {}) }
            }
        }
        val colorField = hasSetTextAction() and hasText("계정 색상 (#RRGGBB)")
        ui.waitUntil(10000) { ui.onAllNodes(colorField).fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(10000) {
            runCatching { ui.onNode(colorField).assertIsDisplayed(); true }.getOrDefault(false)
        }
        assertTrue(writes(api).isEmpty())
    }

    @Test fun settingsSignatureEntryAsksWhichAccountThenOpensEditorTarget() {
        val office = account("a1", "Office", "office@example.org")
        val home = account("a2", "Home", "home@example.org")
        val api = TestApi(baseResponder())
        ui.setContent {
            CompositionLocalProvider(LocalSettingsEntry provides "accounts-signature") {
                MaterialTheme { AccountsScreen(api, listOf(office, home), {}, {}) }
            }
        }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("계정 선택")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasText("Home") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("계정 수정")).fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodesWithText("home@example.org").fetchSemanticsNodes().isNotEmpty()
        }
        ui.waitUntil(10000) {
            runCatching { ui.onNodeWithText(tr("서명 자동 추가")).assertIsDisplayed(); true }
                .getOrDefault(false)
        }
        assertTrue(writes(api).isEmpty())
    }

    @Test fun settingsAliasEntryOpensAliasesForOnlyAccountWithoutWrites() {
        val api = TestApi { method, path, body ->
            if (method == "GET" && path == "/accounts/a1/aliases") {
                JSONArray().put(json("id" to "al1", "name" to "Support", "email" to "support@example.org",
                    "reply_to" to "", "signature" to ""))
            } else baseResponder()(method, path, body)
        }
        ui.setContent {
            CompositionLocalProvider(LocalSettingsEntry provides "accounts-alias") {
                MaterialTheme { AccountsScreen(api, listOf(account()), {}, {}) }
            }
        }
        ui.waitUntil(10000) {
            api.calls.any { it.method == "GET" && it.path == "/accounts/a1/aliases" } &&
                ui.onAllNodesWithText("Support").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Support").assertIsDisplayed()
        assertTrue(writes(api).isEmpty())
    }

    @Test fun accountEditorPasswordRevealIsIndependentForImapAndSmtp() {
        val api = TestApi(baseResponder())
        ui.setContent { MaterialTheme { AccountsScreen(api, listOf(account()), {}, {}) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Office").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Office").performClick()
        ui.waitUntil(10000) {
            ui.onAllNodesWithContentDescription(tr("비밀번호 보기")).fetchSemanticsNodes().size == 2
        }
        ui.onNode(hasSetTextAction() and hasText("비밀번호 또는 앱 비밀번호")).performScrollTo()
        ui.waitUntil(5000) {
            runCatching {
                ui.onAllNodesWithContentDescription(tr("비밀번호 보기"))[0].assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        ui.onAllNodesWithContentDescription(tr("비밀번호 보기"))[0]
            .performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(10000) {
            ui.onAllNodesWithContentDescription(tr("비밀번호 숨기기")).fetchSemanticsNodes().size == 1 &&
                ui.onAllNodesWithContentDescription(tr("비밀번호 보기")).fetchSemanticsNodes().size == 1
        }
    }

    @Test fun accountEditorPaletteChoiceSavesOnlyColor() {
        val api = TestApi(baseResponder())
        ui.setContent { MaterialTheme { AccountsScreen(api, listOf(account()), {}, {}) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Office").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Office").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText(tr("계정 수정")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("보라색").performScrollTo().performClick()
        ui.onNodeWithText(tr("저장")).performClick()
        ui.waitUntil(10000) {
            api.calls.any { it.method == "PUT" && it.path == "/accounts/a1" }
        }
        val body = api.calls.last { it.method == "PUT" && it.path == "/accounts/a1" }.body!!
        assertEquals(setOf("color"), body.keys().asSequence().toSet())
        assertEquals("#8B5CF6", body.getString("color"))
    }

    @Test fun accountReorderMenuSendsTheWholeNewOrder() {
        val api = TestApi(baseResponder())
        val first = account("a1", "Office", "office@example.org")
        val second = account("a2", "Home", "home@example.org")
        ui.setContent { MaterialTheme { AccountsScreen(api, listOf(first, second), {}, {}) } }
        ui.waitUntil(10000) {
            ui.onAllNodesWithContentDescription(tr("{1} 더보기", "Office")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription(tr("{1} 더보기", "Office")).performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("아래로 이동")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("아래로 이동")).performClick()
        ui.waitUntil(10000) {
            api.calls.any { it.method == "PATCH" && it.path == "/accounts/order" }
        }
        val ids = api.calls.last { it.path == "/accounts/order" }.body!!.getJSONArray("ids")
        assertEquals(listOf("a2", "a1"), (0 until ids.length()).map { ids.getString(it) })
    }

    @Test fun accountErrorCalloutShowsDetailsAndAdminShortcut() {
        val broken = account("a1", "Broken", "me@outlook.com", json(
            "oauth_provider" to "microsoft", "sync_error" to "invalid_client",
            "sync_error_code" to "oauth_app_config"
        ))
        val api = TestApi(baseResponder(admin = true))
        var opened = 0
        ui.setContent {
            MaterialTheme { AccountsScreen(api, listOf(broken), {}, {}, onOpenIntegrations = { opened++ }) }
        }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("이메일 제공자 설정 열기")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("세부 정보")).performScrollTo().performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("invalid_client").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("이메일 제공자 설정 열기")).performScrollTo().performClick()
        ui.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun accountChooserDetectsOutlookAndGmailRoutesWithoutSaving() {
        val api = TestApi(baseResponder(personalMicrosoft = true))
        ui.setContent { MaterialTheme { AccountsScreen(api, listOf(account()), {}, {}) } }
        ui.waitUntil(10000) { ui.onAllNodesWithContentDescription(tr("계정 추가")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(tr("계정 추가")).performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText(tr("이메일 계정 추가")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextInput("me@outlook.com")
        ui.onNodeWithText(tr("계속")).performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("ABCD-1234").fetchSemanticsNodes().isNotEmpty() }
        val device = api.calls.last { it.method == "POST" && it.path == "/oauth/microsoft/device" }
        assertEquals("personal", device.body!!.str("kind"))
        assertEquals(false, device.body!!.has("accountId"))
        ui.onNodeWithContentDescription(tr("뒤로")).performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText(tr("이메일 계정 추가")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextReplacement("me@gmail.com")
        ui.onNodeWithText(tr("계속")).performClick()
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("이메일 계정 추가")).fetchSemanticsNodes().isEmpty() &&
                ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().any {
                    it.config[SemanticsProperties.EditableText].text == "imap.gmail.com"
                }
        }
        ui.onNodeWithText(tr("앱 비밀번호 만들기")).performScrollTo().assertIsDisplayed()
        assertTrue(api.calls.none { it.method == "POST" && it.path == "/accounts" })
    }
}
