package dev.mailflow.m3

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SettingsPaneSizeTest {
    @get:Rule val ui = createComposeRule()

    @Test fun expandedSettingsRespectBoundsAndShowOnlyTheActiveTab() {
        val density = 0.5f
        ui.setContent {
            val scope = rememberCoroutineScope()
            val sample = remember { SampleMailbox() }
            val mail = remember { Mailbox(sample, sample.user, scope) }
            CompositionLocalProvider(LocalDensity provides Density(density, 1f)) {
                MaterialTheme { SettingsScreen(mail, {}, {}) }
            }
        }
        val pane = ui.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, tr("설정")))
        val bounds = pane.fetchSemanticsNode().boundsInRoot
        assertEquals(740f * density, bounds.width, 1f)
        assertEquals(700f * density, bounds.height, 1f)
        ui.onNodeWithText(tr("모바일 화면 설정 분리")).assertDoesNotExist()
        ui.onNodeWithText(tr("화면 및 모양")).performScrollTo().performClick()
        ui.onNodeWithText(tr("모바일 화면 설정 분리")).assertIsDisplayed()
    }
}
