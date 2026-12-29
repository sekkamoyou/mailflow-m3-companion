package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class AiTranslationFlowTest {
    @get:Rule val ui = createComposeRule()

    @Test fun savedTranslationIsReadableWithoutNewGenerationPermissions() {
        val methods = mutableListOf<String>()
        val api = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                if (path == "/ai/status") return json("enabled" to false)
                val key = "c31b8465895ef723861cb87849415e8b764628fb5f694c4f1827d7beb888439d"
                assertEquals("/mail/messages/one/translation?language=ko&source=$key", path)
                methods += method
                return json("translation" to json("translated" to (body?.getBoolean("translated") ?: true),
                    "segments" to JSONArray(listOf("안녕 😺", "영어", "시험"))))
            }
            override suspend fun download(path: String, output: OutputStream) = error("No image fetching")
        }
        lateinit var state: AiTranslationState
        val original = json("text" to " English / 한글\r\nhttps://example.org/a   Test  ")
        ui.setContent {
            val task = rememberToolTask()
            state = remember { AiTranslationState(api, json("id" to "one", "subject" to "안녕 / Hello 😺"), original, false, task) }
            LaunchedEffect(state) { state.lookup() }
            MaterialExpressiveTheme { AiTranslationControls(state) }
        }
        ui.waitUntil(10000) { ui.onNodeWithText("원문 보기").isDisplayed() }
        ui.onNodeWithText("다시 번역").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals("안녕 😺", state.subject)
            assertEquals(" 영어\r\nhttps://example.org/a   시험  ", state.body.str("text"))
        }
        ui.onNodeWithText("원문 보기").performClick()
        ui.waitUntil(10000) { ui.onNodeWithText("번역문 보기").isDisplayed() }
        ui.runOnIdle {
            assertSame(original, state.body)
            assertNull(state.subject)
        }
        ui.onNodeWithText("번역문 보기").performClick()
        ui.waitUntil(10000) { ui.onNodeWithText("원문 보기").isDisplayed() }
        ui.runOnIdle { assertEquals(listOf("GET", "PATCH", "PATCH"), methods) }
    }
}
