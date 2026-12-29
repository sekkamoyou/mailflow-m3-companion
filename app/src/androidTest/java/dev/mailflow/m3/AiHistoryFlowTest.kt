package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AiHistoryFlowTest {
    @get:Rule val ui = createComposeRule()

    @Test fun historyStaysInSessionAndRequiresConfirmationToClearAll() {
        val first = AiHistory()
        first.rememberResult(AiRecord("message", "summarize", "요약", "이전 결과"))
        first.rememberResult(AiRecord("message", "summarize", "요약", "새 결과"))
        first.rememberResult(AiRecord("", "edit1", "작성", "새 본문"))
        assertEquals(2, first.records.size)
        assertTrue(AiHistory().records.isEmpty())
        ui.setContent { MaterialExpressiveTheme { AiHistoryButton(first) } }
        ui.onNodeWithContentDescription("AI 작업 기록").performClick()
        ui.onNodeWithText("이전 결과").assertDoesNotExist()
        ui.onNodeWithText("새 결과").assertIsDisplayed()
        ui.onNodeWithContentDescription("작성 기록 삭제").performClick()
        ui.runOnIdle { assertEquals("새 결과", first.records.single().result) }
        ui.onNodeWithText("전체 삭제").performClick()
        ui.onNodeWithText("취소").performClick()
        ui.onNodeWithText("새 결과").assertIsDisplayed()
        ui.onNodeWithText("전체 삭제").performClick()
        ui.onNodeWithText("전체 삭제").performClick()
        ui.runOnIdle { assertTrue(first.records.isEmpty()) }
    }
}
