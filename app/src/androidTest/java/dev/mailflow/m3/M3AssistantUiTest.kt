package dev.mailflow.m3

import android.content.ClipboardManager
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test

class M3AssistantUiTest {
    @get:Rule val ui = createComposeRule()

    @Test fun actionEditorSavesDeleteImmediatelyAndPersistsOnlyCompleteDrafts() {
        val initial = listOf(AssistantAction("a1", "요약하기", "짧게 요약"))
        var saved: List<AssistantAction> = initial
        ui.setContent {
            MaterialExpressiveTheme {
                M3AssistantActionsEditor(initial = initial, onSave = { saved = it })
            }
        }
        ui.onNodeWithText("1 / 30 작업").assertIsDisplayed()

        ui.onNodeWithText("삭제").performClick()
        ui.waitForIdle()
        ui.runOnIdle { assertEquals(emptyList<AssistantAction>(), saved) }
        ui.onNodeWithText("0 / 30 작업").assertIsDisplayed()

        ui.onNodeWithText("작업 추가").performClick()
        ui.waitForIdle()
        ui.onNodeWithText("1 / 30 작업").assertIsDisplayed()
        // A blank draft stays local until both fields are complete.
        ui.runOnIdle { assertEquals(emptyList<AssistantAction>(), saved) }

        val fields = ui.onAllNodes(hasSetTextAction())
        val count = fields.fetchSemanticsNodes().size
        ui.runOnIdle { assertEquals(2, count) }
        fields[0].performTextInput("새 작업")
        fields[1].performTextInput("새 지시문")
        // Moving focus away commits the trimmed, complete list (web save-on-blur).
        fields[0].performClick()
        ui.waitForIdle()
        ui.runOnIdle {
            assertEquals(listOf("새 작업"), saved.map { it.label })
            assertEquals(listOf("새 지시문"), saved.map { it.prompt })
            assertEquals(1, saved.map { it.id }.distinct().size)
        }
        ui.onNodeWithText("새 작업").assertIsDisplayed()
    }

    @Test fun historyDetailUsesSafeMarkdownResultBoxWithCopyAndTruncation() {
        val history = AiHistory()
        history.rememberResult(
            AiRecord(
                messageId = "m1", actionId = "summarize", title = "요약",
                result = "# 제목\n\n본문 **내용**", clipped = true, shown = 5, total = 10
            )
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ui.setContent { MaterialExpressiveTheme { AiHistoryButton(history, "m1") } }
        ui.onNodeWithText("이 메일의 AI 작업 기록").performClick()
        ui.onNodeWithText("요약").performClick()
        ui.waitForIdle()

        ui.onNodeWithText("AI 결과").assertIsDisplayed()
        ui.onNodeWithText("이 이메일의 처음 50%만 사용했습니다. 나머지는 너무 길어 AI에 보내지 않았습니다.").assertIsDisplayed()
        ui.onNodeWithContentDescription("펼치기").assertIsDisplayed()
        ui.onNodeWithContentDescription("복사").performClick()
        ui.waitForIdle()

        val clip = ui.runOnIdle { context.getSystemService(ClipboardManager::class.java).primaryClip }
        assertNotNull(clip)
        assertEquals("# 제목\n\n본문 **내용**", clip!!.getItemAt(0).text.toString())
    }
}
