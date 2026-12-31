package dev.mailflow.m3

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ContactSearchStabilityTest {
    @get:Rule val ui = createComposeRule()

    private fun page(vararg names: String): JSONObject {
        val contacts = names.map { name ->
            json("id" to name, "display_name" to name, "primary_email" to "$name@example.org")
        }
        return json("contacts" to JSONArray(contacts), "total" to contacts.size)
    }

    private fun open(search: suspend (String) -> JSONObject) {
        val api = object : MailApi by SampleMailbox() {
            override val demo = false
            override suspend fun request(
                method: String, path: String, body: JSONObject?, idempotencyKey: String?
            ): Any {
                check(method == "GET")
                if (path == "/auth/preferences") return JSONObject()
                check(path.startsWith("/contacts?limit=100&offset=0&q="))
                return if (path.endsWith("q=")) page("Robin", "Lee") else search(path)
            }
        }
        ui.setContent { MaterialTheme { ContactsScreen(api, {}, { error("Unexpected compose") }) } }
        ui.waitUntil(5000) { ui.onNodeWithText("Robin").isDisplayed() }
    }

    private fun checkPreviousRows(top: Float) {
        ui.onNodeWithContentDescription(tr("검색 중…"), useUnmergedTree = true).assertIsDisplayed()
        val row = ui.onNodeWithText("Robin")
        row.assertIsDisplayed().assertIsNotEnabled()
        assertEquals(top, row.fetchSemanticsNode().boundsInRoot.top)
        ui.onNodeWithContentDescription(tr("{1} 메일 쓰기", "Robin")).assertIsNotEnabled()
        ui.onNodeWithText(tr("{1} 연락처", 2)).assertExists()
    }

    @Test fun lateResponseCannotReplaceANewerSearchOrClearPendingRows() {
        val started = CompletableDeferred<Unit>()
        val late = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val newer = CompletableDeferred<Unit>()
        open { path ->
            when {
                path.endsWith("q=old") -> withContext(NonCancellable) {
                    started.complete(Unit)
                    late.await()
                    returned.complete(Unit)
                    page("Older")
                }
                path.endsWith("q=new") -> {
                    newer.await()
                    page("Newer")
                }
                else -> error("Unexpected query")
            }
        }
        try {
            val top = ui.onNodeWithText("Robin").fetchSemanticsNode().boundsInRoot.top
            val input = ui.onNode(hasSetTextAction())
            input.performTextReplacement("old")
            ui.waitUntil(5000) { started.isCompleted }
            checkPreviousRows(top)
            input.performTextReplacement("new")
            checkPreviousRows(top)
            newer.complete(Unit)
            ui.waitUntil(5000) { ui.onNodeWithText("Newer").isDisplayed() }
            late.complete(Unit)
            ui.waitUntil(5000) { returned.isCompleted }
            ui.waitForIdle()
            ui.onNodeWithText("Newer").assertIsDisplayed().assertIsEnabled()
            ui.onNodeWithText(tr("{1} 연락처", 1)).assertExists()
            ui.onNodeWithText("Older").assertDoesNotExist()
            ui.onNodeWithText("Robin").assertDoesNotExist()
        } finally {
            late.complete(Unit)
            newer.complete(Unit)
        }
    }

    @Test fun changingFilterKeepsRowsUntilAnEmptyPageArrives() {
        val result = CompletableDeferred<JSONObject>()
        open { path ->
            check(path.endsWith("&is_auto=true"))
            result.await()
        }
        val top = ui.onNodeWithText("Robin").fetchSemanticsNode().boundsInRoot.top
        ui.onNodeWithText(tr("자동 저장")).performClick()
        checkPreviousRows(top)
        result.complete(page())
        ui.waitUntil(5000) { ui.onNodeWithText(tr("등록된 연락처가 없습니다.")).isDisplayed() }
        ui.onNodeWithText("Robin").assertDoesNotExist()
        ui.onNodeWithText(tr("{1} 연락처", 2)).assertDoesNotExist()
    }

    @Test fun failedReplacementRemovesPreviousRowsAndRetryUsesTheSameQuery() {
        var requests = 0
        open { path ->
            check(path.endsWith("q=missing"))
            if (++requests == 1) throw ApiError(403, json("error" to "Forbidden"))
            page()
        }
        ui.onNode(hasSetTextAction()).performTextReplacement("missing")
        ui.waitUntil(5000) { ui.onNodeWithText("Forbidden").isDisplayed() }
        ui.onNodeWithText("Robin").assertDoesNotExist()
        ui.onNodeWithText(tr("다시 시도")).performClick()
        ui.waitUntil(5000) { ui.onNodeWithText(tr("검색 결과가 없습니다.")).isDisplayed() }
        ui.runOnIdle { assertEquals(2, requests) }
    }
}
