package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant

class M3SchedulePickerComposeTest {
    @get:Rule val ui = createComposeRule()

    private fun setPicker(widthDp: Int, title: String? = null, close: () -> Unit = {}, choose: (Instant) -> Unit = {}) {
        ui.setContent {
            MaterialExpressiveTheme {
                val density = LocalDensity.current
                val window = object : WindowInfo by LocalWindowInfo.current {
                    override val containerSize = with(density) {
                        IntSize(widthDp.dp.roundToPx(), 800.dp.roundToPx())
                    }
                }
                CompositionLocalProvider(LocalWindowInfo provides window) {
                    SchedulePicker(close = close, title = title, choose = choose)
                }
            }
        }
    }

    @Test fun phonePickerIsAModalSheetWithBackAndCancel() {
        var chosen: Instant? = null
        setPicker(360) { chosen = it }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("나중에 보내기").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("날짜 및 시간 선택").assertIsDisplayed()
        ui.onNodeWithText("날짜 및 시간 선택").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("뒤로").fetchSemanticsNodes().isNotEmpty()
        }
        // The phone sheet keeps its header while picking, as the web SendLaterSheet does.
        ui.onNodeWithText("나중에 보내기").assertIsDisplayed()
        ui.onNodeWithText("뒤로").assertIsDisplayed()
        ui.onNodeWithText("예약 전송").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("취소").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("날짜").performScrollTo().assertIsDisplayed()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("시간", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(ui.onAllNodesWithText("시간대:", substring = true).fetchSemanticsNodes().isNotEmpty())

        ui.onNodeWithText("뒤로").performScrollTo().performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("날짜 및 시간 선택").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("예약 전송").assertDoesNotExist()
        ui.onNodeWithText("내일 오후").performScrollTo().performClick()
        ui.runOnIdle { assertNotNull(chosen) }
    }

    @Test fun phonePickerCancelClosesTheSheet() {
        var closed = 0
        setPicker(360, close = { closed++ })
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("취소").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("취소").performClick()
        ui.runOnIdle { assertEquals(1, closed) }
    }

    @Test fun largeScreenPickerKeepsDialogFlow() {
        var closed = 0
        setPicker(1024, title = "다시 예약", close = { closed++ })
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("다시 예약").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasText("다시 예약") and !hasClickAction()).assertIsDisplayed()
        ui.onNode(hasText("다시 예약") and hasClickAction()).assertDoesNotExist()
        ui.onNodeWithText("날짜 및 시간 선택").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("뒤로").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasText("다시 예약") and !hasClickAction()).assertDoesNotExist()
        ui.onNode(hasText("다시 예약") and hasClickAction()).assertIsDisplayed()
        ui.onNodeWithText("예약 전송").assertDoesNotExist()
        ui.onNodeWithText("취소").assertDoesNotExist()
        ui.onNodeWithText("뒤로").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("다시 예약").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("취소").performClick()
        ui.runOnIdle { assertEquals(1, closed) }
    }

    @Test fun rescheduleSheetKeepsItsOwnTitleWhilePicking() {
        setPicker(360, title = "다시 예약")
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("다시 예약").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("날짜 및 시간 선택").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("뒤로").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasText("다시 예약") and !hasClickAction()).assertIsDisplayed()
        ui.onNode(hasText("다시 예약") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }
}
