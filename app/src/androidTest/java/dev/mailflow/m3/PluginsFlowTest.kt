package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class PluginsFlowTest {
    @get:Rule val ui = createComposeRule()

    @Test fun gtdToggleAndAccountActivationAreSeparate() {
        val api = SampleMailbox()
        lateinit var mail: Mailbox
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, api.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { mail.load() }
            MaterialExpressiveTheme { PluginsScreen(mail) {} }
        }
        ui.waitUntil(10000) { ui.onNodeWithText("업무 정리 (GTD)").isDisplayed() }
        ui.onNodeWithText("업무 정리 (GTD)").performClick()
        ui.waitUntil(10000) { ui.onNodeWithText("업무 정리 (GTD) 열기").isDisplayed() }
        ui.runOnIdle {
            assertTrue(mail.pluginActive("gtd"))
            assertFalse(mail.accounts.single().optBoolean("gtd_enabled"))
        }
        ui.onNodeWithText("업무 정리 (GTD) 열기").performClick()
        ui.onNodeWithText("계정 설정").performClick()
        ui.onNodeWithText("이 계정의 GTD 분류").performClick()
        ui.runOnIdle { assertTrue(mail.accounts.single().optBoolean("gtd_enabled")) }
        ui.onNodeWithContentDescription("뒤로").performClick()
        ui.waitUntil(10000) { ui.onNodeWithText("이 목록에 메일이 없습니다.").isDisplayed() }
    }

    @Test fun aiAccessCheckDoesNotSendMessageText() {
        val requests = mutableListOf<String>()
        val fake = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                requests.add("$method $path $body")
                return json("enabled" to false)
            }
            override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
        }
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember { Mailbox(fake, json("id" to "abc"), scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme {
                AiMessageSheet(mail, json("id" to "123"), json("text" to "Private email text")) {}
            }
        }
        ui.waitUntil(10000) { ui.onNodeWithText("이 계정은 AI를 사용할 수 없습니다.", substring = true).isDisplayed() }
        ui.onNodeWithText("AI 실행").assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf("GET /ai/status null"), requests) }
    }
}
