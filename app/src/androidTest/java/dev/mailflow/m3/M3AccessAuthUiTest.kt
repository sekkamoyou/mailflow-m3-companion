package dev.mailflow.m3

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class M3AccessAuthUiTest {
    @get:Rule val ui = createComposeRule()

    private fun freshViewModel(): MailViewModel {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        app.getSharedPreferences("mailflow", Context.MODE_PRIVATE).edit().clear().commit()
        return MailViewModel(app).also { it.reset() }
    }

    @Test fun loginScreenUsesBrandCardToggleAndKeepsDemoEntry() {
        val vm = freshViewModel()
        ui.setContent { MaterialExpressiveTheme { SignInScreen(vm) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("계정이 없나요?").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("MailFlow M3").assertIsDisplayed()
        ui.onNodeWithText("서버 주소").assertExists()
        ui.onNodeWithText("사용자 이름").assertExists()
        ui.onNodeWithText("비밀번호").assertExists()
        ui.onNodeWithText("비밀번호 찾기").assertExists()
        ui.onNodeWithText("샘플 편지함 둘러보기").assertExists()
        ui.onNodeWithTag("m3-auth-primary").assertIsNotEnabled()

        ui.onNodeWithText("회원가입").performScrollTo().performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("이미 계정이 있나요?").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("가입하기") and hasClickAction()).assertIsNotEnabled()
        ui.onNode(hasText("로그인") and hasClickAction()).performScrollTo().performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("계정이 없나요?").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun forgotAndResetStayInsideTheCardWithPasswordReveal() {
        val vm = freshViewModel()
        ui.setContent { MaterialExpressiveTheme { SignInScreen(vm) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("비밀번호 찾기").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("비밀번호 찾기").performClick()
        ui.waitUntil(10000) {
            ui.onAllNodesWithText("복구 이메일 주소를 입력하시면 재설정 링크를 보내드립니다.").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("복구 이메일").assertExists()
        ui.onNodeWithTag("m3-auth-primary").assertIsNotEnabled()

        ui.onNodeWithText("재설정 링크 또는 코드 입력").performScrollTo().performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("새 비밀번호 설정").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("재설정 링크 또는 코드").assertExists()
        assertEquals(2, ui.onAllNodesWithContentDescription("입력 내용 표시").fetchSemanticsNodes().size)
        ui.onAllNodesWithContentDescription("입력 내용 표시")[0].performScrollTo().performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription("입력 내용 숨기기").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("← 로그인으로 돌아가기").performScrollTo().performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("계정이 없나요?").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun otpTakesSixDigitsAndLockPinNeedsFour() {
        val vm = freshViewModel()
        vm.stage = SignIn.TOTP
        ui.setContent { MaterialExpressiveTheme { SignInScreen(vm) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("2단계 인증").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("m3-auth-primary").assertIsNotEnabled()
        val codeField = ui.onNode(hasSetTextAction())
        codeField.performTextInput("12a345678")
        ui.waitForIdle()
        assertEquals("123456",
            codeField.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        ui.onNodeWithTag("m3-auth-primary").assertIsEnabled()

        ui.runOnIdle { vm.stage = SignIn.LOCKED }
        ui.waitUntil(10000) { ui.onAllNodesWithText("화면 잠금").fetchSemanticsNodes().isNotEmpty() }
        val pin = ui.onNode(hasSetTextAction())
        ui.onNodeWithTag("m3-auth-primary").assertIsNotEnabled()
        pin.performTextInput("123")
        ui.waitForIdle()
        ui.onNodeWithTag("m3-auth-primary").assertIsNotEnabled()
        pin.performTextInput("4")
        ui.waitForIdle()
        ui.onNodeWithTag("m3-auth-primary").assertIsEnabled()
    }

    @Test fun codeFieldFiltersInputAndErrorUsesM3Container() {
        val code = androidx.compose.runtime.mutableStateOf("")
        ui.setContent {
            MaterialExpressiveTheme {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.safeDrawingPadding()) {
                    M3AuthCodeField(code.value, true, { code.value = it })
                    M3AuthError("오류 메시지")
                }
            }
        }
        ui.onNode(hasSetTextAction()).performTextInput("00a19287")
        ui.waitForIdle()
        assertEquals("001928", code.value)
        ui.waitUntil(5000) { ui.onNodeWithText("오류 메시지").isDisplayed() }
        ui.onNodeWithText("오류 메시지").assertIsDisplayed()
    }
}
