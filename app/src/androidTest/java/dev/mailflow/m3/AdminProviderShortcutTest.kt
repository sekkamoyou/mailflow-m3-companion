package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class AdminProviderShortcutTest {
    @get:Rule val ui = createComposeRule()

    private class TestApi : MailApi {
        override val demo = false
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any =
            when (path) {
                "/admin/business-notice" -> json("show" to false)
                "/integrations" -> json("google" to JSONObject(), "microsoft" to JSONObject())
                "/integrations/status" -> json(
                    "google" to json("configured" to false),
                    "microsoft" to json("configured" to false)
                )
                else -> error("Unexpected API request: $method $path")
            }

        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun shortcutOpensOAuthDirectlyAndBackReturnsToAdminHomeBeforeLeaving() {
        val api = TestApi()
        var consumed = 0
        var outerBack = 0
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "me", "isAdmin" to true), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            var openOAuth by remember { mutableStateOf(true) }
            MaterialExpressiveTheme {
                AdminScreen(
                    mail,
                    openOAuth = openOAuth,
                    onOAuthConsumed = {
                        consumed++
                        openOAuth = false
                    },
                    back = { outerBack++ }
                )
            }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Google").fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle { assertEquals(1, consumed) }
        ui.onNodeWithText("메일 계정 로그인").assertIsDisplayed()
        ui.onNodeWithContentDescription("뒤로").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("서버 관리").fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle { assertEquals(0, outerBack) }
        ui.onNodeWithContentDescription("뒤로").performClick()
        ui.runOnIdle { assertEquals(1, outerBack) }
    }
}
