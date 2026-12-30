package dev.mailflow.m3

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SettingsPanelFlowTest {
    @get:Rule val ui = createComposeRule()

    private lateinit var mail: Mailbox
    private var wide by mutableStateOf(false)
    private var mounts = 0
    private var backgroundTaps = 0

    private fun mount(dirty: Boolean = false) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember {
                val api = object : MailApi by SampleMailbox() { override val demo = false }
                Mailbox(api, json("isAdmin" to true), scope).apply { page = Page.SETTINGS }
            }
            DisposableEffect(mail) { onDispose { mail.close() } }
            CompositionLocalProvider(LocalDensity provides Density(0.5f, 1f)) {
                MaterialTheme {
                    Box(Modifier.widthIn(max = if (wide) 1200.dp else 390.dp).fillMaxSize()) {
                        Box(Modifier.fillMaxSize().clickable { backgroundTaps++ })
                        if (mail.page != Page.MAIL) {
                            val child = mail.page.takeUnless { it == Page.SETTINGS }
                            SettingsScreen(mail, mail::previousPage, {}, child) {
                                if (child != null) WithSettingsEntry(mail, child) {
                                    DisposableEffect(Unit) {
                                        mounts++
                                        onDispose { }
                                    }
                                    val id = LocalSettingsEntry.current
                                    if (dirty) {
                                        AdminFrame("Editing", mail::previousPage, dirty = true) { Text(id) }
                                    } else {
                                        // Editors without a nested BackHandler rely on the panel fallback.
                                        Text(id)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun tab(label: String) = ui.onNode(hasText(tr(label)) and hasClickAction())
    private fun search() = ui.onNodeWithContentDescription(tr("설정 검색"))

    @Test fun compactSearchOpensEditorInPlaceAndSwitchesBetweenTwoAdminDestinations() {
        mount()
        search().performTextReplacement("oidc")
        ui.onNode(hasText(tr("통합 로그인")) and hasText(tr("설정") + " › " + tr("통합 로그인")) and
            hasClickAction()).performScrollTo().performClick()
        ui.onNodeWithText("admin-oidc").assertIsDisplayed()
        tab("통합 로그인").assertIsSelected().assertIsDisplayed()
        tab("백업 및 복원").performScrollTo().performClick()
        ui.onNodeWithText("admin-backup").assertIsDisplayed()
        ui.onNodeWithText("admin-oidc").assertDoesNotExist()
        tab("백업 및 복원").assertIsSelected()
        search().assertIsDisplayed()
    }

    @Test fun foldSearchAndEscapeRetainEditorAndTabChangeHonorsDiscardConfirmation() {
        mount(dirty = true)
        tab("AI 액션").performScrollTo().performClick()
        ui.onNodeWithText("ai-actions").assertIsDisplayed()
        ui.runOnIdle { wide = true }
        tab("AI 액션").assertIsSelected().assertIsDisplayed()
        search().performClick().performTextReplacement("todoist")
        search().performKeyInput { keyDown(Key.Escape); keyUp(Key.Escape) }
        // The IME can still cover the embedded editor during the closing animation.
        ui.waitUntil(5000) { ui.onNodeWithText("ai-actions").isDisplayed() }
        search().assertIsNotFocused()
        ui.onNodeWithText("ai-actions").assertIsDisplayed()
        tab("통합").performScrollTo().performClick()
        ui.onNodeWithText(tr("계속 편집")).assertIsDisplayed().performClick()
        ui.onNodeWithText("ai-actions").assertIsDisplayed()
        ui.runOnIdle {
            assertEquals(1, mounts)
            assertEquals(Page.AI, mail.page)
        }
    }

    @Test fun searchingLayoutAndSwitchingSubTabsShowsOnlyOneSetOfControls() {
        mount()
        search().performTextReplacement("200")
        ui.onNodeWithText(tr("한 번에 불러올 메일")).performScrollTo().performClick()
        tab("레이아웃").assertIsSelected().performScrollTo()
        ui.onNodeWithText(tr("모바일 화면 설정 분리")).assertDoesNotExist()
        tab("언어 및 글꼴").performScrollTo().performClick()
        ui.onNodeWithText(tr("시간 형식")).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(tr("한 번에 불러올 메일")).assertDoesNotExist()
    }

    @Test fun wideShortcutEditorIsInlineAndDismissDoesNotActivateMailbox() {
        wide = true
        mount()
        tab("키보드 단축키").performScrollTo().performClick()
        ui.onNodeWithText(tr("모두 기본값으로 재설정")).performScrollTo().assertIsDisplayed()
        ui.onAllNodes(isDialog()).assertCountEquals(1)
        ui.onRoot().performTouchInput { click(Offset(5f, center.y)) }
        ui.runOnIdle {
            assertEquals(Page.MAIL, mail.page)
            assertEquals(0, backgroundTaps)
        }
    }
}
