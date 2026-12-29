package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class M3AdminHomeFlowTest {
    @get:Rule val ui = createComposeRule()

    private class TestApi : MailApi {
        override val demo = false
        val requests = mutableListOf<String>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            requests.add("$method $path")
            return when {
                path == "/admin/business-notice" -> json("show" to false)
                path == "/admin/settings" -> json("settings" to json("backup_include_mail" to false))
                else -> error("Unexpected API request: $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun adminHomeSearchFiltersRoutesAndOpensTheSelectedPage() {
        val api = TestApi()
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "me", "isAdmin" to true), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { AdminScreen(mail) {} }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("사용자").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextInput("백업")
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("백업 및 복원").fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodesWithText("사용자").fetchSemanticsNodes().isEmpty()
        }
        ui.onNodeWithText("백업 및 복원").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("백업 만들기").fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle { assertTrue(api.requests.any { it == "GET /admin/settings" }) }
    }

    @Test fun adminHomeSearchShowsNoResultsMessage() {
        val api = TestApi()
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "me", "isAdmin" to true), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { AdminScreen(mail) {} }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("사용자").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextInput("zzz-no-route")
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("‘zzz-no-route’과(와) 일치하는 설정이 없습니다.").fetchSemanticsNodes().isNotEmpty()
        }
    }
}
