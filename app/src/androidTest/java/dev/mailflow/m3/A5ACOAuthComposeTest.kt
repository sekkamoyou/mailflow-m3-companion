package dev.mailflow.m3

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class A5ACOAuthComposeTest {
    @get:Rule val ui = createComposeRule()

    private data class Call(val method: String, val path: String, val body: JSONObject?)

    private class TestApi(
        private val workRedirect: Boolean,
        private val deviceResponse: () -> Any = { error("device flow should not start") }
    ) : MailApi {
        override val demo = false
        val calls = mutableListOf<Call>()
        override suspend fun request(
            method: String, path: String, body: JSONObject?, idempotencyKey: String?
        ): Any {
            calls.add(Call(method, path, body))
            return when {
                method == "GET" && path == "/integrations/status" -> json(
                    "google" to json("signIn" to false),
                    "microsoft" to json(
                        "personalAccounts" to true, "workAccounts" to true,
                        "personalVia" to "own", "personalRedirect" to false,
                        "workRedirect" to workRedirect
                    )
                )
                method == "POST" && path == "/oauth/microsoft/device" -> deviceResponse()
                else -> error("Unexpected API call $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download $path")
    }

    private val accountId = "2947ae1d-d743-4233-8557-d991dfdf101f"

    private fun confidentialMicrosoftAccount() = json(
        "id" to accountId, "name" to "Work", "email_address" to "me@contoso.com",
        "oauth_provider" to "microsoft", "oauth_public_client" to false
    )

    @Test
    fun microsoftRepairWaitsForRedirectCapabilityBeforeChoosingBrowserFlow() {
        val api = TestApi(workRedirect = true)
        ui.setContent {
            MaterialTheme {
                AccountSignInAgainScreen(api, confidentialMicrosoftAccount(), IntegrationCaps(), {}, {})
            }
        }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("Microsoft로 계속")).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(api.calls.any { it.method == "GET" && it.path == "/integrations/status" })
        assertTrue(api.calls.none { it.path == "/oauth/microsoft/device" })
    }

    @Test
    fun microsoftRepairUsesDeviceCodeWithAccountIdWhenRedirectUnavailable() {
        val api = TestApi(workRedirect = false, deviceResponse = {
            json(
                "userCode" to "ABCD-1234", "verificationUri" to "https://microsoft.com/devicelogin",
                "expiresIn" to 900, "interval" to 60
            )
        })
        ui.setContent {
            MaterialTheme {
                AccountSignInAgainScreen(api, confidentialMicrosoftAccount(), IntegrationCaps(), {}, {})
            }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("ABCD-1234").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(api.calls.any { it.method == "GET" && it.path == "/integrations/status" })
        val device = api.calls.last { it.method == "POST" && it.path == "/oauth/microsoft/device" }
        assertEquals(accountId, device.body!!.str("accountId"))
        assertFalse(device.body!!.has("kind"))
        val statusIndex = api.calls.indexOfFirst { it.path == "/integrations/status" }
        val deviceIndex = api.calls.indexOfFirst { it.path == "/oauth/microsoft/device" }
        assertTrue(statusIndex in 0 until deviceIndex)
        ui.onNodeWithText(tr("Microsoft에서 코드 입력")).assertExists()
        ui.onNodeWithText(tr("코드 복사")).assertExists()
    }

    @Test
    fun publicMicrosoftRepairStartsDeviceCodeWithoutCapabilityLookup() {
        val api = TestApi(workRedirect = true, deviceResponse = {
            json(
                "userCode" to "WXYZ-5678", "verificationUri" to "https://microsoft.com/devicelogin",
                "expiresIn" to 900, "interval" to 60
            )
        })
        val account = confidentialMicrosoftAccount().apply { put("oauth_public_client", true) }
        ui.setContent {
            MaterialTheme { AccountSignInAgainScreen(api, account, IntegrationCaps(), {}, {}) }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("WXYZ-5678").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(api.calls.none { it.path == "/integrations/status" })
        assertEquals(accountId, api.calls.last { it.path == "/oauth/microsoft/device" }.body!!.str("accountId"))
    }
}
