package dev.mailflow.m3

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class M3AppearanceComposeTest {
    @get:Rule val ui = createComposeRule()

    @Test fun customDialogRestoresSavedCustomColorAfterPresetSwitchAndValidatesHex() {
        var saved = 0
        var savedColor: String? = null
        var savedName: String? = null
        ui.setContent {
            MaterialTheme {
                AppearanceColorDialog(
                    Appearance(theme = "dark", palette = "teal", name = "My Mail", customColor = "#123456"),
                    close = {},
                    save = { color, name ->
                        saved++
                        savedColor = color
                        savedName = name
                    }
                )
            }
        }
        ui.onNodeWithText("맞춤 화면").assertIsDisplayed()
        val hexField = ui.onNode(hasSetTextAction() and hasText("HEX"))
        hexField.assertTextContains("#123456")
        hexField.assertIsDisplayed()
        hexField.performTextReplacement("#12")
        ui.onNodeWithText("#RRGGBB 형식의 6자리 HEX 색상값을 입력하세요.").assertIsDisplayed()
        ui.onNodeWithText("적용").assertIsNotEnabled()
        hexField.performTextReplacement("#ABCDEF")
        ui.onNodeWithText("적용").assertIsEnabled().performClick()
        ui.runOnIdle {
            assertEquals(1, saved)
            assertEquals("#abcdef", savedColor)
            assertEquals("My Mail", savedName)
        }
    }

    @Test fun customDialogRejectsInvalidDisplayName() {
        ui.setContent {
            MaterialTheme {
                AppearanceColorDialog(
                    Appearance(palette = "purple", name = "My Mail"),
                    close = {},
                    save = { _, _ -> }
                )
            }
        }
        val nameField = ui.onNode(hasSetTextAction() and hasText("앱 이름"))
        nameField.assertTextContains("My Mail")
        nameField.performTextReplacement("bad\u0007name")
        ui.onNodeWithText("제어 문자 없이 60자 이내의 이름을 입력하세요.").assertIsDisplayed()
        ui.onNodeWithText("적용").assertIsNotEnabled()
        nameField.performTextReplacement("Good Name")
        ui.onNodeWithText("제어 문자 없이 60자 이내의 이름을 입력하세요.").assertDoesNotExist()
        ui.onNodeWithText("적용").assertIsEnabled()
    }

    @Test fun customSwatchAppearanceUsesSavedCustomColor() {
        val profile = Appearance(palette = "teal", customColor = "#abcdef")
        assertEquals("#abcdef", appearanceDialogInitialHex(profile))
        assertEquals("#123456", appearanceDialogInitialHex(Appearance(palette = "#123456", customColor = "#abcdef")))
    }
}
