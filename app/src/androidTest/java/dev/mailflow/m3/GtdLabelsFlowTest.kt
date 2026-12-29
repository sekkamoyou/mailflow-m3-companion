package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class GtdLabelsFlowTest {
    @get:Rule val ui = createComposeRule()

    @Test fun classifiedInboxMailLosesItsLabelWhenAccountOptsOut() {
        val api = SampleMailbox()
        lateinit var mail: Mailbox
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, api.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) {
                api.request("PATCH", "/plugins/gtd", json("activated" to true))
                api.request("PUT", "/accounts/studio", json("gtd_enabled" to true))
                api.request("POST", "/gtd/classify", json("messageId" to "1", "state" to "todo"))
                mail.load()
            }
            MaterialExpressiveTheme {
                mail.messages.firstOrNull { it.id == "1" }?.let { GtdLabels(mail, it) }
            }
        }
        ui.waitUntil(10000) { ui.onNodeWithText("할 일").isDisplayed() }
        ui.runOnIdle {
            assertEquals(mapOf("1" to listOf("todo")), mail.gtdIndex.labels)
            mail.scope.launch {
                api.request("PUT", "/accounts/studio", json("gtd_enabled" to false))
                mail.load()
            }
        }
        ui.waitUntil(10000) { mail.gtdIndex.labels.isEmpty() }
        ui.onNodeWithText("할 일").assertDoesNotExist()
    }
}
