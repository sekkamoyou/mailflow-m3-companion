package dev.mailflow.m3

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ThreadActionsFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Before fun openThread() {
        val demo = ui.onNodeWithText("샘플 편지함 둘러보기")
        // On a compact screen the keyboard can leave this button below the visible form.
        ui.waitUntil(10000) { ui.onAllNodesWithText("샘플 편지함 둘러보기").fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(5000) { demo.performScrollTo().isDisplayed() }
        demo.assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        val first = ui.onNodeWithText("디자인 검토 일정")
        ui.waitUntil(10000) { first.isDisplayed() }
        first.performClick()
    }

    @Test fun explicitThreadDeletionCanBeUndoneWithoutLosingEitherFolder() {
        ui.onNodeWithContentDescription("더보기").performClick()
        ui.onNodeWithText("대화 작업").performClick()
        ui.onNode(hasText("삭제") and hasAnyAncestor(isDialog())).performClick()
        ui.onNodeWithText("대화에서 메일 2개 삭제").assertExists()
        ui.onNode(hasText("삭제") and hasAnyAncestor(isDialog())).performClick()
        val undo = ui.onNodeWithText("실행 취소")
        ui.waitUntil(5000) { undo.isDisplayed() }
        undo.performClick()
        ui.waitUntil(5000) { ui.onNodeWithText("디자인 검토 일정").isDisplayed() }
        ui.onNodeWithContentDescription("탐색 메뉴").performClick()
        ui.onNodeWithText("보낸편지함").performScrollTo().performClick()
        ui.onNodeWithText("시안 검토 요청").assertIsDisplayed()
    }

    @Test fun folderQueryFiltersDestinationsAndCancellingPreservesTheReader() {
        ui.onNodeWithContentDescription("이동").performClick()
        ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("프로")
        ui.onNode(hasText("프로젝트") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        ui.onNode(hasText("스팸함") and hasAnyAncestor(isDialog())).assertDoesNotExist()
        ui.onNodeWithText("취소").performClick()
        ui.onNodeWithContentDescription("목록으로").assertIsDisplayed()
        val subjects = ui.onAllNodesWithText("디자인 검토 일정")
        subjects.assertCountEquals(2)
        subjects[0].assertIsDisplayed()
        subjects[1].assertIsDisplayed()
    }
}
