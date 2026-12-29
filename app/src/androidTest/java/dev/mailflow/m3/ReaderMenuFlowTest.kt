package dev.mailflow.m3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReaderMenuFlowTest {
    @get:Rule val ui = createComposeRule()
    private val requests = CopyOnWriteArrayList<String>()
    private lateinit var mail: Mailbox

    private fun mount() {
        val sample = SampleMailbox()
        val api = object : MailApi by sample {
            override val demo = false
            override val supportsReaderAi = true
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                requests.add("$method $path")
                if (path == "/todoist/status") return json("connected" to true)
                if (path == "/ai/status") return json("enabled" to true, "features" to json("summarize" to false))
                if (path.endsWith("/headers")) return json("subject" to "Resolved subject", "headers" to "Subject: Resolved subject")
                if (path.contains("/translation?")) return json()
                return sample.request(method, path, body, idempotencyKey)
            }
        }
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { mail.load() }
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.width(340.dp)) { mail.current?.let { Reader(mail, it) } }
            }
        }
        ui.waitUntil(7000) { mail.messages.size > 1 }
        ui.runOnIdle { mail.open(mail.messages.first()) }
        ui.waitUntil(7000) { mail.body != null && ui.onNodeWithContentDescription("더보기").isDisplayed() }
    }

    @Test fun headerResolutionUpdatesListAndMenuFollowsReaderPermissions() {
        mount()
        ui.onNodeWithContentDescription("더보기").performClick()
        ui.onNodeWithText("Todoist에 추가").assertExists()
        ui.onNodeWithText("원본 저장 (.eml)").assertExists()
        ui.onNodeWithText("요약").assertDoesNotExist()
        ui.onNodeWithText("밝은 본문").performScrollTo().performClick()
        ui.onNodeWithContentDescription("더보기").performClick()
        ui.onNodeWithText("어두운 본문").assertExists()
        ui.onNodeWithText("메일 헤더").performScrollTo().performClick()
        ui.waitUntil(7000) { mail.current?.subject == "Resolved subject" }
        ui.runOnIdle {
            assertEquals("Resolved subject", mail.messages.first().subject)
            assertEquals(1, requests.count { it.endsWith("/headers") })
            assertFalse(requests.any { it.startsWith("POST /ai") || it.startsWith("POST /todoist") })
        }
    }

    @Test fun horizontalGestureOpensAdjacentMessageOnce() {
        mount()
        val target = mail.messages[1].id
        ui.onNodeWithContentDescription("더보기").performTouchInput {
            swipe(center, center.copy(x = center.x - 280.dp.toPx()), 460L)
        }
        ui.waitUntil(4000) { mail.current?.id == target }
        ui.runOnIdle { assertEquals(target, mail.current?.id) }
    }
}
