package dev.mailflow.m3

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream
import java.time.Instant

class A5SCScheduledComposerTest {
    @get:Rule val ui = createComposeRule()

    @Test fun closingEditedScheduleAndSavingDoesNotAskForASecondConfirmation() {
        val sendAt = Instant.now().plusSeconds(3600).toString()
        var savedBody: JSONObject? = null
        var completed = ""
        val api = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                return when {
                    method == "POST" && path == "/mail/scheduled/m1/hold" ->
                        json("editToken" to "tok", "version" to 1, "statusBefore" to "scheduled",
                            "editLeaseUntil" to "2099-01-01T00:00:00Z")
                    method == "PUT" && path == "/mail/scheduled/m1" -> {
                        savedBody = body
                        json("id" to "m1", "version" to 2, "status" to "scheduled",
                            "sendAt" to (body?.str("sendAt").orEmpty().ifBlank { sendAt }))
                    }
                    method == "POST" && path == "/mail/scheduled/m1/release" -> json("status" to "scheduled")
                    else -> error("unexpected $method $path")
                }
            }
            override suspend fun download(path: String, output: OutputStream) = error("unexpected download $path")
        }
        val account = json("id" to "acct", "name" to "Me", "email_address" to "me@example.org", "enabled" to true)
        val message = json(
            "id" to "m1", "accountId" to "acct", "status" to "scheduled", "version" to 1,
            "editToken" to "tok", "sendAt" to sendAt, "timeZone" to "UTC",
            "summary" to json("attachmentCount" to 0, "subject" to "Old subject"),
            "attachments" to JSONArray(),
            "spec" to json(
                "to" to JSONArray().put("recipient@example.org"), "cc" to JSONArray(), "bcc" to JSONArray(),
                "subject" to "Old subject", "body" to "Body", "bodyIsHtml" to false,
                "quotedBody" to "", "quotedBodyHtml" to "", "signature" to "", "priority" to "normal",
                "plaintextEmail" to false
            )
        )
        val seed = ComposeSeed(mode = "scheduled", message = message, accountId = "acct")
        ui.setContent {
            MaterialExpressiveTheme {
                Column(Modifier.width(360.dp)) {
                    ComposerScreen(api, listOf(account), seed, {}, { completed = it })
                }
            }
        }
        ui.waitUntil(5000) {
            ui.onAllNodes(hasSetTextAction() and hasText("Old subject")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasSetTextAction() and hasText("Old subject")).performTextReplacement("New subject")
        ui.onNodeWithContentDescription("닫기").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("예약 변경 사항을 저장할까요?").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasText("예약 저장") and hasAnyAncestor(isDialog())).performClick()
        ui.waitForIdle()
        assertTrue("closing save must not open a second send/schedule confirmation",
            ui.onAllNodesWithText("메일 전송을 예약할까요?").fetchSemanticsNodes().isEmpty())
        ui.waitUntil(5000) { completed.isNotBlank() }
        assertNotNull(savedBody)
        assertEquals(1, savedBody!!.getInt("version"))
        assertEquals("tok", savedBody!!.str("editToken"))
        assertEquals("New subject", savedBody!!.str("subject"))
    }
}
