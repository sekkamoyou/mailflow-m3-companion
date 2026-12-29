package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class M3NoticePriorityFlowTest {
    @get:Rule val ui = createComposeRule()

    private class TestNoticeApi : MailApi {
        override val demo = false
        var failLoad = false
        var failSave = false
        val requests = mutableListOf<Triple<String, String, JSONObject?>>()

        override suspend fun request(
            method: String,
            path: String,
            body: JSONObject?,
            idempotencyKey: String?
        ): Any {
            requests += Triple(method, path, body?.let { JSONObject(it.toString()) })
            return when {
                method == "GET" && path == "/auth/preferences" -> {
                    if (failLoad) throw ApiError(503, json("error" to "offline"))
                    json(
                        "pushPriorities" to json("newsletter" to "low"),
                        "categorizationEnabled" to false
                    )
                }
                method == "PATCH" && path == "/auth/preferences" -> {
                    if (failSave) throw ApiError(503, json("error" to "offline"))
                    json("ok" to true)
                }
                else -> error("Unexpected API request: $method $path")
            }
        }

        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun prioritySectionLoadsShowsErrorRetriesAndOffersCategorizationShortcut() {
        val api = TestNoticeApi().apply { failLoad = true }
        var categoryClicks = 0
        ui.setContent {
            val scope = rememberCoroutineScope()
            val controller = remember { M3NoticePriorityController(api, scope) }
            MaterialExpressiveTheme {
                M3NoticePrioritySection(
                    controller = controller,
                    onEnableCategorization = { categoryClicks++ }
                )
            }
        }
        val loadError = tr("푸시 우선순위를 불러오지 못했습니다. 다시 시도하세요.")
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(loadError).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(loadError).assertIsDisplayed()
        api.failLoad = false
        ui.onNodeWithText(tr("다시 시도")).performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(tr("기본")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("자동 분류 켜기")).assertIsDisplayed().performClick()
        ui.runOnIdle {
            assertEquals(1, categoryClicks)
            assertEquals(2, api.requests.count { it.first == "GET" })
        }
    }

    @Test fun prioritySectionKeepsEditsOnSaveFailureAndRetriesOnlyDirtyChanges() {
        val api = TestNoticeApi().apply { failSave = true }
        var controllerRef: M3NoticePriorityController? = null
        ui.setContent {
            val scope = rememberCoroutineScope()
            val controller = remember { M3NoticePriorityController(api, scope) }
            controllerRef = controller
            MaterialExpressiveTheme {
                M3NoticePrioritySection(controller = controller)
            }
        }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(tr("기본")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodesWithText(tr("높음"))[0].performClick()
        ui.onNodeWithText(tr("보통")).performClick()
        ui.onNodeWithText(tr("저장")).assertIsEnabled().performClick()
        val saveError = tr("저장하지 못했습니다. 변경 내용은 유지됩니다. 다시 시도하세요.")
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(saveError).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(saveError).assertIsDisplayed()
        ui.onNodeWithText(tr("다시 시도")).assertIsEnabled()
        ui.runOnIdle {
            assertTrue(controllerRef?.hasChanges == true)
            assertEquals("normal", controllerRef?.draft?.get("primary"))
        }
        api.failSave = false
        ui.onNodeWithText(tr("다시 시도")).performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(tr("계정에 저장했습니다.")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("계정에 저장했습니다.")).assertIsDisplayed()
        ui.runOnIdle {
            assertEquals(false, controllerRef?.hasChanges)
            val patches = api.requests.filter { it.first == "PATCH" }
            assertEquals(2, patches.size)
            val payload = patches.last().third!!.getJSONObject("pushPriorities")
            assertEquals(1, payload.length())
            assertEquals("normal", payload.getString("primary"))
            assertFalse(payload.has("newsletter"))
        }
    }
}
