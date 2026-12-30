package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream
import java.time.Instant

class ComposeOverlayTest {
    @get:Rule val ui = createComposeRule()

    @Test fun foldingAndMaximizingKeepOneEditorAndNeverReleaseItsSession() {
        var mounted = 0
        var released = 0
        var backgroundClicks = 0
        var modal = true
        var narrow by mutableStateOf(false)
        ui.setContent {
            // Scale the real window rather than clipping it to a few hundred pixels.
            // IME and status-bar insets are still measured in real display pixels.
            val scale = LocalWindowInfo.current.containerSize.width.coerceAtLeast(1) / 900f
            CompositionLocalProvider(LocalDensity provides Density(scale, 1f)) {
                MaterialExpressiveTheme {
                    var windowed by remember { mutableStateOf(true) }
                    Box(Modifier.width(if (narrow) 390.dp else 900.dp).fillMaxHeight()) {
                        Button({ backgroundClicks++ }, Modifier.align(Alignment.TopStart).statusBarsPadding()) { Text("Inbox") }
                        ComposeWindowHost(windowed, { windowed = it }, onModalChange = { modal = it }) { _, _, toggle ->
                            DisposableEffect(Unit) {
                                mounted++
                                onDispose { released++ }
                            }
                            var value by remember { mutableStateOf("Before") }
                            Column {
                                if (toggle != null) Button(toggle) { Text("Toggle") }
                                OutlinedTextField(value, { value = it })
                            }
                        }
                    }
                }
            }
        }
        ui.runOnIdle { assertFalse(modal) }
        ui.onNodeWithText("Inbox").performTouchInput { click() }
        ui.runOnIdle { assertEquals(1, backgroundClicks) }
        ui.onNodeWithText("Before").performTextReplacement("After")
        ui.onNodeWithText("Toggle").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("작성창 크기 조절").assertDoesNotExist()
        ui.runOnIdle { assertTrue(modal) }
        ui.onNodeWithText("Toggle").assertIsDisplayed().performClick()
        ui.runOnIdle { assertFalse(modal); narrow = true }
        ui.onNodeWithText("Toggle").assertDoesNotExist()
        ui.onNodeWithText("After").assertExists()
        ui.runOnIdle { assertTrue(modal); narrow = false }
        ui.onNodeWithContentDescription("작성창 크기 조절").assertExists()
        ui.onNodeWithText("After").assertExists()
        ui.runOnIdle {
            assertFalse(modal)
            assertEquals(1, mounted)
            assertEquals(0, released)
        }
    }

    @Test fun desktopPriorityAndScheduleAreAnchoredMenusAndKeepTheDraft() {
        val api = SampleMailbox()
        val seed = ComposeSeed(to = "to@example.invalid", subject = "Stay here")
        val accounts = listOf(json("id" to "studio", "email_address" to "studio@example.invalid"))
        ui.setContent {
            // Scale the real window rather than clipping it to a few hundred pixels.
            // IME and status-bar insets are still measured in real display pixels.
            val scale = LocalWindowInfo.current.containerSize.width.coerceAtLeast(1) / 900f
            CompositionLocalProvider(LocalDensity provides Density(scale, 1f)) {
                MaterialExpressiveTheme {
                    Box(Modifier.fillMaxSize()) {
                        ComposeWindowHost(true, {}) { windowed, canWindow, toggle ->
                            ComposerScreen(api, accounts, seed, {}, {}, windowed = windowed,
                                canWindow = canWindow, onToggleWindow = toggle)
                        }
                    }
                }
            }
        }
        ui.waitUntil(5000) { ui.onAllNodesWithText("Stay here").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("중요도").performClick()
        ui.onNode(hasText("높음") and hasAnyAncestor(isPopup())).performClick()
        ui.runOnIdle { assertEquals("high", seed.session?.form?.priority) }
        ui.waitUntil(5000) { ui.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithContentDescription("전송 예약").assertIsEnabled().assertIsDisplayed().performClick()
        val preset = hasText("내일 오전") and hasAnyAncestor(isPopup())
        ui.waitUntil(5000) { ui.onAllNodes(preset).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(preset).performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("Stay here").assertExists()
        ui.runOnIdle { assertNotNull(seed.session?.sendAt) }
    }

    @Test fun editingScheduledMessageAcrossWindowModesDoesNotReleaseOrReacquireTheHold() {
        var narrow by mutableStateOf(false)
        var holds = 0
        var releases = 0
        val api = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                check(method == "POST")
                return when (path) {
                    "/mail/scheduled/s1/hold" -> {
                        holds++
                        json("editToken" to "lease", "version" to 1, "statusBefore" to "scheduled")
                    }
                    "/mail/scheduled/s1/release" -> {
                        releases++
                        json("status" to "scheduled")
                    }
                    else -> error("unexpected $path")
                }
            }
            override suspend fun download(path: String, output: OutputStream) = error("unexpected download")
        }
        val account = json("id" to "acct", "email_address" to "me@example.invalid", "enabled" to true)
        val seed = ComposeSeed("scheduled", json(
            "id" to "s1", "version" to 1, "accountId" to "acct", "editToken" to "lease",
            "status" to "scheduled", "sendAt" to Instant.now().plusSeconds(7200).toString(),
            "summary" to json("attachmentCount" to 0, "subject" to "Subject"),
            "attachments" to JSONArray(),
            "spec" to json("to" to JSONArray().put("other@example.invalid"), "subject" to "Subject",
                "body" to "Keep body", "bodyIsHtml" to false, "priority" to "normal")
        ), accountId = "acct")
        ui.setContent {
            val owner = rememberCoroutineScope()
            var windowed by remember { mutableStateOf(true) }
            // Scale the real window rather than clipping it to a few hundred pixels.
            // IME and status-bar insets are still measured in real display pixels.
            val scale = LocalWindowInfo.current.containerSize.width.coerceAtLeast(1) / 900f
            CompositionLocalProvider(LocalDensity provides Density(scale, 1f)) {
                MaterialExpressiveTheme {
                    Box(Modifier.width(if (narrow) 390.dp else 900.dp).fillMaxHeight()) {
                        ComposeWindowHost(windowed, { windowed = it }) { desktop, canWindow, toggle ->
                            ComposerScreen(api, listOf(account), seed, {}, {}, workScope = owner,
                                windowed = desktop, canWindow = canWindow, onToggleWindow = toggle)
                        }
                    }
                }
            }
        }
        ui.waitUntil(5000) { ui.onAllNodes(hasText("Subject") and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("Subject") and hasSetTextAction()).performTextReplacement("Edited")
        val priorHolds = ui.runOnIdle { holds }
        assertTrue(priorHolds > 0)
        ui.onNodeWithContentDescription("최대화").performClick()
        ui.onNodeWithContentDescription("이전 크기로 복원").performClick()
        ui.runOnIdle { narrow = true }
        ui.onNodeWithContentDescription("최대화").assertDoesNotExist()
        ui.onNodeWithText("Edited").assertExists()
        ui.runOnIdle { narrow = false }
        ui.onNodeWithContentDescription("최대화").assertExists()
        ui.onNodeWithText("Edited").assertExists()
        val originalTime = ui.runOnIdle { seed.session?.sendAt }
        assertNotNull(originalTime)
        ui.onNodeWithContentDescription("전송 예약").assertIsEnabled().performClick()
        ui.onNode(hasText("지금 보내기") and hasAnyAncestor(isPopup())).performClick()
        ui.onNode(hasText("메일을 보낼까요?") and hasAnyAncestor(isDialog())).assertExists()
        ui.onNode(hasText("취소") and hasAnyAncestor(isDialog())).performClick()
        ui.runOnIdle { assertEquals(originalTime, seed.session?.sendAt) }
        ui.runOnIdle {
            assertEquals(priorHolds, holds)
            assertEquals(0, releases)
        }
    }

    @Test fun htmlCancelAsksBeforeDroppingUnappliedChanges() {
        val seed = ComposeSeed(text = "Keep")
        val api = SampleMailbox()
        val account = json("id" to "acct", "email_address" to "me@example.invalid")
        ui.setContent {
            MaterialExpressiveTheme {
                Column(Modifier.width(360.dp)) { ComposerScreen(api, listOf(account), seed, {}, {}) }
            }
        }
        ui.waitUntil(5000) { ui.onAllNodesWithText("Keep").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("추가 서식 도구").performClick()
        ui.onNodeWithContentDescription("HTML 편집").performSemanticsAction(SemanticsActions.OnClick)
        val source = hasSetTextAction() and hasAnyAncestor(isDialog())
        ui.onNode(source).performTextReplacement("<p>Changed</p>")
        ui.onNodeWithText("취소").performClick()
        ui.onNodeWithText("계속 작성").performClick()
        ui.onNode(source).assertTextContains("<p>Changed</p>")
        ui.onNodeWithText("취소").performClick()
        ui.onNodeWithText("변경 버리기").performClick()
        ui.onNode(source).assertDoesNotExist()
        ui.onNodeWithText("Keep").assertExists()
    }
}
