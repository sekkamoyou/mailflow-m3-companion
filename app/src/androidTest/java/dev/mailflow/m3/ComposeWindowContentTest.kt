package dev.mailflow.m3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ComposeWindowContentTest {
    @get:Rule val ui = createComposeRule()

    @Test fun windowedComposeShowsContentAndKeepsResizeHandleSeparateFromBottomAction() {
        ui.setContent {
            // Smaller density makes the same test device report an expanded viewport in dp.
            CompositionLocalProvider(LocalDensity provides Density(0.5f, 1f)) {
                MaterialExpressiveTheme {
                    ComposeWindowHost(windowed = true, onWindowedChange = {}) { _, _, _ ->
                        val reserveResize = LocalComposeWindowResizeClearance.current
                        Box(Modifier.fillMaxSize().testTag("compose-body")) {
                            Text("COMPOSER_CONTENT", Modifier.align(Alignment.TopCenter).testTag("compose-content"))
                            TextButton(
                                onClick = {},
                                modifier = Modifier.align(Alignment.BottomEnd)
                                    .padding(end = if (reserveResize) 56.dp else 8.dp)
                                    .testTag("save-draft")
                            ) { Text("SAVE_DRAFT") }
                        }
                    }
                }
            }
        }
        ui.waitUntil(8000) {
            ui.onAllNodesWithTag("compose-content").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithTag("compose-content").assertIsDisplayed()
        ui.onNodeWithTag("save-draft").assertIsDisplayed()
        val handle = ui.onNodeWithContentDescription("작성창 크기 조절")
        handle.assertIsDisplayed()

        val body = ui.onNodeWithTag("compose-body").getUnclippedBoundsInRoot()
        val content = ui.onNodeWithTag("compose-content").getUnclippedBoundsInRoot()
        val save = ui.onNodeWithTag("save-draft").getUnclippedBoundsInRoot()
        val resize = handle.getUnclippedBoundsInRoot()
        assertTrue("composer body must keep real height below the fixed title bar", body.bottom > body.top)
        assertTrue("composer content must be displayed", content.bottom > content.top)
        assertTrue("save action must not overlap the resize hit target", save.right <= resize.left)
    }
}
