package dev.mailflow.m3

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class MailFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun text(value: String) = ui.onNodeWithText(value)
    private fun action(label: String) = ui.onNodeWithContentDescription(label).performClick()

    private fun category(label: String) = ui.onNode(hasText(label) and
        SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab))

    @Before fun demo() {
        ui.waitUntil(10000) { ui.onAllNodesWithText("샘플 편지함 둘러보기").fetchSemanticsNodes().isNotEmpty() }
        // The previous test's keyboard may still be sliding off screen during Activity startup.
        text("샘플 편지함 둘러보기").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(10000) { text("디자인 검토 일정").isDisplayed() }
        text("디자인 검토 일정").assertIsDisplayed()
    }

    @Test fun openReplyAndReturnToFilteredInbox() {
        action("보기 옵션")
        text("안 읽음").performScrollTo().performClick()
        text("닫기").performClick()
        text("스튜디오 레터").assertDoesNotExist()
        text("디자인 검토 일정").performClick()
        action("답장")
        ui.waitUntil(5000) { ui.onAllNodesWithText("Re: 디자인 검토 일정").fetchSemanticsNodes().isNotEmpty() }
        text("design@example.invalid").assertExists()
        action("닫기")
        action("목록으로")
        text("디자인 검토 일정").assertDoesNotExist()
        text("촬영 장소와 준비물").assertIsDisplayed()
    }

    @Test fun swipeArchiveCanBeUndoneBeforeImapCommit() {
        text("디자인 검토 일정").performTouchInput { swipeLeft() }
        ui.waitUntil(5000) { text("실행 취소").isDisplayed() }
        val undo = text("실행 취소").fetchSemanticsNode().boundsInRoot
        val compose = ui.onNodeWithContentDescription("메일 쓰기").fetchSemanticsNode().boundsInRoot
        check(undo.bottom <= compose.top) { "Undo covers the compose button" }
        text("디자인 검토 일정").assertDoesNotExist()
        text("실행 취소").performClick()
        ui.waitUntil(5000) { text("디자인 검토 일정").isDisplayed() }
        text("디자인 검토 일정").assertIsDisplayed()
        text("디자인 검토 일정").performClick()
        action("보관")
        ui.waitUntil(5000) { text("실행 취소").isDisplayed() }
        ui.waitUntil(8000) { !text("실행 취소").isDisplayed() }
        action("탐색 메뉴")
        text("보관함").performScrollTo().performClick()
        text("디자인 검토 일정").assertIsDisplayed()
    }

    @Test fun searchAndAttachmentSaveRequireExplicitChoice() {
        action("메일 검색")
        ui.onNode(hasSetTextAction() and hasContentDescription("메일 검색")).performTextInput("촬영")
        ui.onNode(hasSetTextAction() and hasContentDescription("메일 검색")).performImeAction()
        ui.waitUntil(5000) { text("촬영 장소와 준비물").isDisplayed() }
        text("촬영 장소와 준비물").performClick()
        text("준비물.txt").performScrollTo().performClick()
        text("저장 위치 선택").assertIsDisplayed()
        text("취소").performClick()
        action("목록으로")
        action("검색 닫기")
        text("디자인 검토 일정").assertIsDisplayed()
    }

    @Test fun hardwareKeyboardOpensCommandPaletteAndTypingStaysInSearch() {
        fun key(code: Int, meta: Int = 0) {
            ui.waitUntil(5000) { ui.activity.hasWindowFocus() }
            val now = android.os.SystemClock.uptimeMillis()
            val event = android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, code, 0, meta)
            ui.runOnUiThread { ui.activity.dispatchKeyEvent(event) }
        }
        key(android.view.KeyEvent.KEYCODE_K, android.view.KeyEvent.META_CTRL_ON)
        ui.onNode(hasText("명령 검색") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        text("닫기").performClick()
        ui.waitForIdle()
        key(android.view.KeyEvent.KEYCODE_SLASH)
        ui.waitUntil(5000) {
            ui.onAllNodes(hasSetTextAction() and hasContentDescription("메일 검색")).fetchSemanticsNodes().size == 1
        }
        ui.onNode(hasSetTextAction() and hasContentDescription("메일 검색")).performTextInput("compose")
        ui.onNode(hasSetTextAction() and hasContentDescription("메일 검색")).assertTextContains("compose")
        action("검색 닫기")
        ui.waitForIdle()
        key(android.view.KeyEvent.KEYCODE_C)
        text("새 메일").assertIsDisplayed()
    }

    @Test fun conversationCanExpandInListAndInReader() {
        fun setMode(label: String) {
            action("보기 옵션")
            ui.onNode(hasText("설정") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
            ui.onNode(hasText("화면 및 모양") and hasClickAction()).performScrollTo().performClick()
            ui.onNode(hasText("레이아웃") and hasClickAction()).performScrollTo().performClick()
            text("대화형 보기").performScrollTo().performClick()
            ui.onNode(hasText(label) and hasAnyAncestor(isDialog())).performClick()
            action("뒤로")
        }
        setMode("목록에서 펼치기")
        // RD-039: the row opens the reader; the count/chevron affordance expands the thread.
        action("대화 펼치기")
        ui.waitUntil(5000) { ui.onAllNodesWithText("시안 검토 요청").fetchSemanticsNodes().isNotEmpty() }
        val childCard = ui.onNode(
            hasClickAction() and
                hasAnyDescendant(hasText("시안 검토 요청")) and
                hasAnyDescendant(hasContentDescription("메일 메뉴")) and
                hasAnyDescendant(hasContentDescription("별표 추가")),
            useUnmergedTree = true
        )
        childCard.assertIsDisplayed()
        text("시안 검토 요청").assertIsDisplayed().performClick()
        text("다음 주에 시안을 함께 검토할 수 있을까요?").assertExists()
        action("목록으로")
        text("시안 검토 요청").assertIsDisplayed()
        setMode("본문에서 펼치기")
        // Opening the row in the reader is separate from expanding the conversation cards.
        text("디자인 검토 일정").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("대화 2개").fetchSemanticsNodes().isNotEmpty() }
        text("대화 2개").performScrollTo().performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("다음 주에 시안을 함께 검토할 수 있을까요?").fetchSemanticsNodes().isNotEmpty()
        }
        text("다음 주에 시안을 함께 검토할 수 있을까요?").performScrollTo().assertIsDisplayed()
    }

    @Test fun draftSurvivesRecreationAndCanBeReopened() {
        action("메일 쓰기")
        ui.waitUntil(5000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 3 }
        val fields = ui.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("team@example.invalid")
        fields[1].performTextInput("Draft from Android")
        fields[2].performTextInput("Retained text")
        ui.activityRule.scenario.recreate()
        text("Retained text").assertExists()
        // The + toolbar expands the actions without discarding the draft.
        action("추가 서식 도구")
        text("임시 저장").performScrollTo().performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("데모 임시보관함에 저장됨").fetchSemanticsNodes().isNotEmpty() ||
                ui.onAllNodesWithText("임시 저장됨").fetchSemanticsNodes().isNotEmpty()
        }
        text("Retained text").assertExists()
        text("Draft from Android").assertExists()
        text("임시 저장").assertExists()
        // Explicitly leave through the toolbar after the save settled; the close dialog must not appear.
        action("닫기")
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("탐색 메뉴").fetchSemanticsNodes().isNotEmpty() }
        action("탐색 메뉴")
        text("임시보관함").performScrollTo().performClick()
        // CO-121: tapping a draft in Drafts opens its composer directly, with no reader edit step.
        text("Draft from Android").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 3 &&
                ui.onAllNodes(hasSetTextAction() and hasText("Retained text", substring = true))
                    .fetchSemanticsNodes().isNotEmpty()
        }
        text("Retained text").assertExists()
        text("Draft from Android").assertExists()
        text("team@example.invalid").assertExists()
        ui.onNodeWithContentDescription("임시 메일 편집").assertDoesNotExist()
    }

    @Test fun closeConfirmationSavesUnsentDraftWithoutRecipient() {
        action("메일 쓰기")
        ui.waitUntil(5000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 3 }
        val fields = ui.onAllNodes(hasSetTextAction())
        fields[1].performTextInput("Close confirm draft")
        fields[2].performTextInput("Close confirm body")
        // CO-109: closing a dirty composer asks first; choosing 임시 저장 saves without a recipient and closes.
        action("닫기")
        ui.onNode(hasText("임시 저장") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("탐색 메뉴").fetchSemanticsNodes().isNotEmpty() }
        action("탐색 메뉴")
        text("임시보관함").performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Close confirm draft").fetchSemanticsNodes().isNotEmpty() }
        // CO-121: direct composer on tap; no extra reader edit tap.
        text("Close confirm draft").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 3 &&
                ui.onAllNodes(hasSetTextAction() and hasText("Close confirm body", substring = true))
                    .fetchSemanticsNodes().isNotEmpty()
        }
        text("Close confirm draft").assertExists()
        text("Close confirm body").assertExists()
        ui.onNodeWithContentDescription("임시 메일 편집").assertDoesNotExist()
    }

    @Test fun pastedMailLinkKeepsBccPrivateAndRequiresReviewAfterMinimize() {
        action("메일 쓰기")
        val fields = ui.onAllNodes(hasSetTextAction())
        ui.waitUntil(5000) { fields.fetchSemanticsNodes().size == 3 }
        fields[1].performTextInput("Recipient review")
        fields[0].performTextInput("mailto:ann+test@example.org?cc=copy@example.org&bcc=hidden@example.org&subject=Ignored")
        ui.waitUntil(5000) { fields.fetchSemanticsNodes().size == 5 }
        action("추가 서식 도구")
        ui.onNodeWithContentDescription("최소화").performScrollTo().performClick()
        text("Recipient review").performClick()
        val send = hasText("데모 보내기") or hasContentDescription("데모 보내기")
        ui.waitUntil(5000) { ui.onAllNodes(send).fetchSemanticsNodes().size == 1 }
        ui.onNode(send).assertIsEnabled().performClick()
        val review = ui.onNode(hasAnyAncestor(isDialog()) and hasText("숨은참조  hidden@example.org", substring = true))
        review.assertExists()
            .assertTextContains("받는 사람  ann+test@example.org", substring = true)
            .assertTextContains("참조  copy@example.org", substring = true)
        ui.onNode(hasAnyAncestor(isDialog()) and hasText("취소")).performClick()
        text("Recipient review").assertExists()
    }

    @Test fun minimizedEditorPreservesTheActualSessionAcrossOtherMessages() {
        action("메일 쓰기")
        val fields = ui.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("team@example.invalid")
        fields[1].performTextInput("Keep editing")
        fields[2].performTextInput("Preserved body")
        action("추가 서식 도구")
        ui.onNodeWithContentDescription("최소화").performScrollTo().performClick()
        text("촬영 장소와 준비물").performClick()
        action("목록으로")
        text("Keep editing").performClick()
        text("team@example.invalid").assertExists()
        text("Preserved body").assertExists()
    }

    @Test fun readingWindowIsIndependentAndRestoresTheRightReply() {
        text("디자인 검토 일정").performClick()
        action("더보기")
        text("새 창에서 열기").performScrollTo().performClick()
        action("최소화")
        text("촬영 장소와 준비물").performClick()
        ui.onNode(hasText("디자인 검토 일정") and hasClickAction()).performClick()
        ui.onAllNodesWithContentDescription("답장").onLast().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Re: 디자인 검토 일정").fetchSemanticsNodes().isNotEmpty() }
        text("design@example.invalid").assertExists()
    }

    @Test fun scheduledMailCanBeCancelled() {
        action("메일 쓰기")
        ui.waitUntil(5000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 3 }
        ui.onAllNodes(hasSetTextAction())[0].performTextInput("team@example.invalid")
        ui.onAllNodes(hasSetTextAction())[1].performTextInput("Team notes")
        action("전송 예약")
        text("내일 오전").performScrollTo().performClick()
        ui.onNode(hasText("예약 전송") or hasContentDescription("예약 전송")).performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("탐색 메뉴").fetchSemanticsNodes().isNotEmpty() }
        action("탐색 메뉴")
        text("예약 메일함").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("Team notes").fetchSemanticsNodes().isNotEmpty() }
        text("Team notes").assertIsDisplayed()
        text("Team notes").performTouchInput { longClick() }
        val inMenu = hasAnyAncestor(isDialog()) or hasAnyAncestor(isPopup())
        ui.onNode(hasText("삭제") and inMenu).performScrollTo().assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        ui.waitUntil(5000) { ui.onAllNodes(hasText("삭제") and inMenu).fetchSemanticsNodes().isEmpty() }
        action("추가 작업")
        ui.onNode(hasText("삭제") and inMenu).performScrollTo().performClick()
        ui.onNodeWithText("예약 메시지를 삭제할까요?").assertIsDisplayed()
        ui.onNode(hasText("삭제") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("Team notes").fetchSemanticsNodes().isEmpty() }
        val undo = text("실행 취소")
        ui.waitUntil(5000) { undo.isDisplayed() }
        undo.performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("Team notes").fetchSemanticsNodes().isNotEmpty() }
        text("Team notes").assertIsDisplayed()
    }

    @Test fun tagsAreVisibleAfterReturningFromReader() {
        text("디자인 검토 일정").performClick()
        action("더보기")
        text("태그 관리").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Project")
        action("태그 만들고 적용")
        text("완료").performClick()
        action("목록으로")
        text("Project").assertIsDisplayed()
    }

    @Test fun tagChangesPropagateAndDeletingNeedsConfirmation() {
        text("디자인 검토 일정").performClick()
        action("더보기")
        text("태그 관리").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Draft")
        action("태그 만들고 적용")
        action("Draft 태그 수정")
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("Project")
        action("초록")
        text("저장").performClick()
        text("완료").performClick()
        text("Project").assertIsDisplayed()
        action("더보기")
        text("태그 관리").performClick()
        action("Project 태그 수정")
        text("태그 삭제").performScrollTo().performClick()
        text("취소").performClick()
        text("태그 삭제").performScrollTo().performClick()
        ui.onNode(hasText("삭제") and hasAnyAncestor(isDialog())).performClick()
        text("완료").performClick()
        text("Project").assertDoesNotExist()
        action("목록으로")
        text("디자인 검토 일정").assertExists()
    }

    @Test fun deleteCanBeDismissedAndMoveTargetsTheRightFolder() {
        text("디자인 검토 일정").performClick()
        fun readerAction(label: String) {
            if (ui.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()) {
                ui.onNodeWithContentDescription(label).assertIsDisplayed().performClick()
            } else {
                action("더보기")
                ui.onNode(hasText(label) and hasAnyAncestor(isPopup()))
                    .performScrollTo().assertIsDisplayed().performClick()
            }
        }
        readerAction("삭제")
        text("취소").assertIsDisplayed().performClick()
        readerAction("이동")
        text("프로젝트").performClick()
        text("디자인 검토 일정").assertDoesNotExist()
        action("탐색 메뉴")
        text("프로젝트").assertExists()
        ui.onNodeWithContentDescription("폴더 접기").performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("프로젝트").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithContentDescription("폴더 펼치기").performClick()
        text("프로젝트").performScrollTo().performClick()
        text("디자인 검토 일정").assertIsDisplayed()
    }

    @Test fun contactOpensAddressedEditorAndDemoSendStaysLocal() {
        action("탐색 메뉴")
        text("연락처").performScrollTo().performClick()
        action("디자인팀 메일 쓰기")
        ui.waitUntil(5000) { ui.onAllNodesWithText("design@example.invalid").fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(hasSetTextAction())[1].performTextInput("Sample delivery")
        ui.onAllNodes(hasSetTextAction())[2].performTextInput("New text")
        ui.onNode(hasText("데모 보내기") or hasContentDescription("데모 보내기")).assertIsDisplayed().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("탐색 메뉴").fetchSemanticsNodes().isNotEmpty() }
        action("탐색 메뉴")
        text("보낸편지함").performScrollTo().performClick()
        text("Sample delivery").assertIsDisplayed()
        text("New text").assertIsDisplayed()
    }

    @Test fun systemBackReturnsToCategorizedInbox() {
        action("보기 옵션")
        ui.onNode(hasText("설정") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        text("카테고리").performScrollTo().performClick()
        text("받은편지함 자동 분류").performScrollTo().performClick()
        androidx.test.espresso.Espresso.pressBack()
        ui.waitUntil(5000) { category("뉴스레터").isDisplayed() }
        category("기본").assertIsSelected()
        category("뉴스레터").performClick()
        text("이번 주의 전시 소식").assertIsDisplayed()
        text("디자인 검토 일정").assertDoesNotExist()
    }

    @Test fun appearanceAndCategoriesUseTheMobileProfile() {
        action("보기 옵션")
        ui.onNode(hasText("설정") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        text("모바일 화면 설정 분리").assertDoesNotExist()
        ui.onNode(hasText("화면 및 모양") and hasClickAction()).performScrollTo().performClick()
        text("모바일 화면 설정 분리").performScrollTo().performClick()
        text("다크").performScrollTo().performClick()
        ui.onNodeWithContentDescription("청록").performScrollTo().performClick()
        ui.onNodeWithContentDescription("청록 선택됨").assertExists()
        text("카테고리").performScrollTo().performClick()
        text("모바일 화면 설정 분리").assertDoesNotExist()
        text("받은편지함 자동 분류").performScrollTo().performClick()
        action("뒤로")
        category("뉴스레터").performClick()
        text("이번 주의 전시 소식").assertIsDisplayed()
        text("디자인 검토 일정").assertDoesNotExist()
    }
}
