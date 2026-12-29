package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import java.io.OutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RulesFlowTest {
    @get:Rule val ui = createComposeRule()

    private class Fixture : MailApi {
        val writes = mutableListOf<Pair<String, JSONObject?>>()
        override val demo = false
        private val sample = RuleSample()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (method != "GET") writes.add("$method $path" to body)
            if (path == "/webhooks") {
                return json("available" to true, "format" to "ntfy", "enabled" to true,
                    "urlConfigured" to true, "tokenConfigured" to true, "linkAvailable" to true)
            }
            return sample.request(method, path, body ?: JSONObject())
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun senderRuleRequiresConfirmationBeforeEnablingAutomaticDeletion() {
        val api = Fixture()
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "test"), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { RulesScreen(mail, {}, "studio@example.invalid") }
        }
        ui.onNodeWithText("삭제").performScrollTo().performClick()
        ui.onNodeWithText("저장").performClick()
        ui.onNodeWithText("규칙을 저장할까요?").assertIsDisplayed()
        ui.onNodeWithText("취소").performClick()
        ui.runOnIdle { assertTrue(api.writes.isEmpty()) }
        ui.onNodeWithText("저장").performClick()
        ui.onNode(hasText("저장") and hasAnyAncestor(isDialog())).performClick()
        ui.runOnIdle {
            val (path, rule) = api.writes.single()
            assertEquals("POST /rules", path)
            assertEquals("studio@example.invalid", checkNotNull(rule).getJSONArray("conditions").getJSONObject(0).str("value"))
            assertEquals("delete", rule.getJSONArray("actions").getJSONObject(0).str("type"))
        }
    }

    @Test fun webhookChangesKeepSavedSecretsAndNeverSendTestNotificationsAutomatically() {
        val api = Fixture()
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(api, json("id" to "test"), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { WebhooksScreen(mail) {} }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("메일 제목").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("메일 제목").performScrollTo().performClick()
        ui.onNodeWithText("변경 사항 저장").performScrollTo().performClick()
        ui.onNodeWithText("웹훅 설정을 저장할까요?").assertIsDisplayed()
        ui.runOnIdle { assertTrue(api.writes.isEmpty()) }
        ui.onNodeWithText("저장").performClick()
        ui.runOnIdle {
            val (path, body) = api.writes.single()
            assertEquals("PUT /webhooks", path)
            assertTrue(checkNotNull(body).getBoolean("includeSubject"))
            assertFalse(body.has("url"))
            assertFalse(body.has("token"))
        }
    }
}
