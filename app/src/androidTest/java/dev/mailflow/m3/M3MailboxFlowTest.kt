package dev.mailflow.m3

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class M3MailboxFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun text(value: String) = ui.onNodeWithText(value)
    private fun button(value: String) = ui.onNodeWithContentDescription(value)

    @Before fun sample() {
        ui.waitUntil(10000) { ui.onAllNodesWithText("샘플 편지함 둘러보기").fetchSemanticsNodes().isNotEmpty() }
        // Keep the visibility check, but avoid a coordinate tap during activity/IME transitions.
        val demo = text("샘플 편지함 둘러보기")
        ui.waitUntil(5000) { demo.performScrollTo().isDisplayed() }
        demo.assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(10000) { text("디자인 검토 일정").isDisplayed() }
    }

    @Test fun liveSearchRetainsRowActionsAndDoesNotRequireSubmit() {
        button("메일 검색").performClick()
        ui.onNode(hasSetTextAction() and hasContentDescription("메일 검색")).performTextInput("촬영")
        ui.waitUntil(5000) {
            text("촬영 장소와 준비물").isDisplayed() && ui.onAllNodesWithText("디자인 검토 일정")
                .fetchSemanticsNodes().isEmpty()
        }
        button("별표 삭제").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("별표 삭제").fetchSemanticsNodes().isEmpty() }
        button("메일 메뉴").performClick()
        ui.onNode(hasText("별표 추가") and hasAnyAncestor(isPopup())).performScrollTo().performClick()
        ui.waitUntil(5000) { button("별표 삭제").isDisplayed() }
        text("촬영 장소와 준비물").performTouchInput { longClick() }
        ui.waitUntil(5000) { button("선택 취소").isDisplayed() }
        button("선택 취소").performClick()
        button("검색 닫기").performClick()
        ui.waitUntil(5000) { text("디자인 검토 일정").isDisplayed() }
    }

    @Test fun drawerPrivacyRequiresExplicitConfirmation() {
        button("탐색 메뉴").performClick()
        button("계정 전환").performClick()
        text("외부 이미지 차단").performScrollTo().performClick()
        val warning = text("모든 발신자의 이미지를 표시할까요?")
        warning.assertIsDisplayed()
        ui.onNode(hasText("취소") and hasAnyAncestor(isDialog())).performClick()
        text("외부 이미지 차단").performScrollTo().performClick()
        warning.assertIsDisplayed()
        ui.onNode(hasText("취소") and hasAnyAncestor(isDialog())).performClick()
    }
}
