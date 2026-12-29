package dev.mailflow.m3

import android.app.Application
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class A5AUSignInFlowTest {
    @get:Rule val ui = createComposeRule()

    private fun freshViewModel(): MailViewModel {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = ui.runOnIdle { MailViewModel(app) }
        ui.waitUntil(5000) { !model.busy && model.stage == SignIn.LOGIN }
        return model
    }

    @Test fun loginPasswordRevealTogglesTheSecureField() {
        val vm = freshViewModel()
        ui.setContent { MaterialExpressiveTheme { SignInScreen(vm) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("서버 주소").fetchSemanticsNodes().isNotEmpty() }
        val password = ui.onAllNodes(hasSetTextAction())[2]
        password.performScrollTo().performTextInput("secret")
        ui.onNodeWithContentDescription("입력 내용 표시").performScrollTo().performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithContentDescription("입력 내용 숨기기").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun totpErrorClearsTheSubmittedCode() {
        val vm = freshViewModel()
        ui.runOnIdle { vm.stage = SignIn.TOTP }
        ui.setContent { MaterialExpressiveTheme { SignInScreen(vm) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("2단계 인증").fetchSemanticsNodes().isNotEmpty() }
        val field = ui.onNode(hasSetTextAction())
        field.performTextInput("123456")
        ui.waitForIdle()
        assertEquals("123456",
            field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        ui.runOnIdle { vm.authError = "Invalid code" }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("Invalid code").fetchSemanticsNodes().isNotEmpty() &&
                field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text.isEmpty()
        }
    }

    @Test fun backFromAdditionalAuthenticationReturnsToLogin() {
        val vm = freshViewModel()
        ui.runOnIdle { vm.stage = SignIn.TOTP }
        ui.setContent { MaterialExpressiveTheme { SignInScreen(vm) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("2단계 인증").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("← 로그인으로 돌아가기").performScrollTo().performClick()
        ui.waitUntil(10000) {
            vm.stage == SignIn.LOGIN &&
                ui.onAllNodesWithText("계정이 없나요?").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun failedEmailCodeSendDoesNotClaimTheCodeWasSent() {
        val vm = freshViewModel()
        val failure = tr("인증 코드 전송에 실패했습니다. 다시 전송하세요.")
        ui.runOnIdle {
            vm.stage = SignIn.EMAIL
            vm.hint = "m***@example.org"
            vm.authError = failure
        }
        ui.setContent { MaterialExpressiveTheme { SignInScreen(vm) } }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(failure).fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodesWithText(tr("인증 코드가 {1}(으)로 전송되었습니다.", "m***@example.org"))
                    .fetchSemanticsNodes().isEmpty()
        }
        assertTrue(ui.onAllNodesWithText("인증 코드 다시 보내기").fetchSemanticsNodes().isNotEmpty())
    }
}
