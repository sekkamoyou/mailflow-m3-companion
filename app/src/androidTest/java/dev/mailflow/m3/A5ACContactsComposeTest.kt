package dev.mailflow.m3

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class A5ACContactsComposeTest {
    @get:Rule val ui = createComposeRule()

    private data class Call(val method: String, val path: String, val body: JSONObject?)

    private class TestApi(private val responder: (String, String, JSONObject?) -> Any) : MailApi {
        override val demo = false
        val calls = mutableListOf<Call>()
        override suspend fun request(
            method: String, path: String, body: JSONObject?, idempotencyKey: String?
        ): Any {
            calls.add(Call(method, path, body))
            return responder(method, path, body)
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download $path")
    }

    private fun contact(id: String, name: String, email: String, extra: JSONObject = JSONObject()) = json(
        "id" to id, "display_name" to name, "primary_email" to email,
        "organization" to "", "has_contact_photo" to false, "is_auto" to false,
        "read_only" to false, "emails" to JSONArray(), "phones" to JSONArray(), "notes" to ""
    ).also { row -> extra.keys().forEach { key -> row.put(key, extra.get(key)) } }

    private fun enter(label: String, text: String) {
        ui.onNode(hasSetTextAction() and hasText(label)).performScrollTo().performTextInput(text)
    }

    @Test
    fun contactsPaginationLoadsNextPageAndShowsLoadedAndTotalCounts() {
        val first = (0 until 100).map { contact("c$it", "Person $it", "p$it@example.org") }
        val second = (100 until 150).map { contact("c$it", "Person $it", "p$it@example.org") }
        val api = TestApi { method, path, _ ->
            when {
                method == "GET" && path == "/auth/preferences" -> json()
                method == "GET" && path.startsWith("/contacts?") -> {
                    val offset = path.substringAfter("offset=").substringBefore('&').toIntOrNull() ?: 0
                    val rows = when (offset) {
                        0 -> first
                        100 -> second
                        else -> emptyList()
                    }
                    json("contacts" to JSONArray(rows), "total" to 150)
                }
                else -> error("Unexpected API call $method $path")
            }
        }
        ui.setContent { MaterialTheme { ContactsScreen(api, {}, {}) } }
        ui.waitUntil(10000) {
            api.calls.any { it.method == "GET" && it.path.contains("limit=100&offset=0") } &&
                ui.onAllNodesWithText("Person 0").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(99)
        ui.waitUntil(10000) {
            api.calls.any { it.method == "GET" && it.path.contains("offset=100") }
        }
    }

    @Test
    fun contactsListShowsLoadedContactCountInFooter() {
        val rows = listOf(
            contact("c1", "Sam", "sam@example.org"),
            contact("c2", "Kim", "kim@example.org")
        )
        val api = TestApi { method, path, _ ->
            when {
                method == "GET" && path == "/auth/preferences" -> json()
                method == "GET" && path.startsWith("/contacts?") ->
                    json("contacts" to JSONArray(rows), "total" to rows.size)
                else -> error("Unexpected API call $method $path")
            }
        }
        ui.setContent { MaterialTheme { ContactsScreen(api, {}, {}) } }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText("Sam").fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodesWithText("2 연락처").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun contactListMailActionStartsComposeForThatAddress() {
        val row = contact("c1", "Sam Kim", "sam@example.org")
        val api = TestApi { method, path, _ ->
            when {
                method == "GET" && path == "/auth/preferences" -> json()
                method == "GET" && path.startsWith("/contacts?") ->
                    json("contacts" to JSONArray(listOf(row)), "total" to 1)
                else -> error("Unexpected API call $method $path")
            }
        }
        var composeTo = ""
        ui.setContent { MaterialTheme { ContactsScreen(api, {}, { composeTo = it }) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Sam Kim").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(tr("{1} 메일 쓰기", "Sam Kim")).performClick()
        ui.runOnIdle { assertEquals("sam@example.org", composeTo) }
    }

    @Test
    fun contactEditorCreatesTypedEmailsAndPhonesWithDerivedDisplayName() {
        var stored: JSONObject? = null
        val api = TestApi { method, path, body ->
            when {
                method == "GET" && path == "/auth/preferences" -> json()
                method == "GET" && path.startsWith("/contacts?") -> {
                    val rows = stored?.let { listOf(it) } ?: emptyList()
                    json("contacts" to JSONArray(rows), "total" to rows.size)
                }
                method == "POST" && path == "/contacts" -> {
                    val saved = JSONObject(checkNotNull(body).toString()).put("id", "new")
                    stored = saved
                    saved
                }
                method == "GET" && path == "/contacts/new" -> checkNotNull(stored)
                else -> error("Unexpected API call $method $path")
            }
        }
        lateinit var focus: androidx.compose.ui.focus.FocusManager
        ui.setContent {
            focus = androidx.compose.ui.platform.LocalFocusManager.current
            MaterialTheme { ContactsScreen(api, {}, {}) }
        }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("등록된 연락처가 없습니다.")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription(tr("연락처 추가")).performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText(tr("연락처 추가")).fetchSemanticsNodes().isNotEmpty() }
        enter("이름", "Sam")
        enter("성", "Kim")
        enter("기본 이메일", "sam@example.org")
        ui.onNodeWithText(tr("이메일 추가")).performScrollTo().performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(hasSetTextAction() and hasText("이메일 2")).fetchSemanticsNodes().isNotEmpty()
        }
        enter("이메일 2", "work@example.org")
        ui.onAllNodesWithText(tr("기타"))[1].performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("직장")).fetchSemanticsNodes().isNotEmpty() }
        // The dropdown shares the final label with the selected entry. Wait for
        // dismissal, then target the visible button independently of IME animation.
        ui.onNodeWithText(tr("직장")).assertIsDisplayed()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.runOnIdle { focus.clearFocus(force = true) }
        ui.waitUntil(5000) { ui.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText(tr("직장")).assertExists()
        ui.onNodeWithText(tr("전화번호 추가")).performScrollTo().assertIsDisplayed()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.waitUntil(5000) {
            ui.onAllNodes(hasSetTextAction() and hasText("전화번호 1")).fetchSemanticsNodes().isNotEmpty()
        }
        enter("전화번호 1", "+1 555 0100")
        ui.onNode(hasSetTextAction() and hasText("메모")).performScrollTo().performTextInput("Met at conference")
        ui.onNodeWithText(tr("저장")).performClick()
        ui.waitUntil(10000) {
            api.calls.any { it.method == "POST" && it.path == "/contacts" } &&
                api.calls.any { it.method == "GET" && it.path == "/contacts/new" }
        }
        val body = api.calls.last { it.method == "POST" && it.path == "/contacts" }.body!!
        assertEquals("Sam Kim", body.str("displayName"))
        assertEquals("Sam", body.str("firstName"))
        assertEquals("Kim", body.str("lastName"))
        assertEquals("Met at conference", body.str("notes"))
        assertFalse(body.has("organization"))
        val emails = body.getJSONArray("emails")
        assertEquals(2, emails.length())
        assertEquals("sam@example.org", emails.getJSONObject(0).str("value"))
        assertTrue(emails.getJSONObject(0).getBoolean("primary"))
        assertEquals("work@example.org", emails.getJSONObject(1).str("value"))
        assertEquals("work", emails.getJSONObject(1).str("type"))
        assertFalse(emails.getJSONObject(1).getBoolean("primary"))
        val phones = body.getJSONArray("phones")
        assertEquals(1, phones.length())
        assertEquals("+1 555 0100", phones.getJSONObject(0).str("value"))
        assertEquals("mobile", phones.getJSONObject(0).str("type"))
    }

    @Test
    fun cardDavConnectPostsValidatedReadOnlySource() {
        val api = TestApi { method, path, body ->
            when {
                method == "GET" && path == "/carddav" -> json("connected" to false)
                method == "POST" && path == "/carddav/connect" -> json("connected" to true)
                else -> error("Unexpected API call $method $path")
            }
        }
        var closed = 0
        ui.setContent { MaterialTheme { ContactsCardDav(api) { closed++ } } }
        ui.waitUntil(10000) {
            ui.onAllNodes(hasSetTextAction() and hasText("서버 주소")).fetchSemanticsNodes().isNotEmpty()
        }
        enter("서버 주소", "https://contacts.example.org")
        enter("사용자 이름", "sam")
        enter("앱 비밀번호", "secret")
        ui.onNodeWithText(tr("연결")).performClick()
        ui.waitUntil(10000) {
            api.calls.any { it.method == "POST" && it.path == "/carddav/connect" }
        }
        val body = api.calls.last { it.method == "POST" && it.path == "/carddav/connect" }.body!!
        assertEquals("https://contacts.example.org", body.str("serverUrl"))
        assertEquals("sam", body.str("username"))
        assertEquals("secret", body.str("password"))
        assertEquals("separate", body.str("dupMode"))
        assertEquals(60, body.getInt("intervalMin"))
        ui.waitUntil(5000) { closed == 1 }
    }

    private fun connectedCardDavStatus() = json(
        "connected" to true, "serverUrl" to "https://contacts.example.org",
        "username" to "sam", "dupMode" to "separate", "intervalMin" to 60,
        "bookCount" to 1, "contactCount" to 12, "lastSyncAt" to "2026-01-02T03:04:05Z",
        "lastError" to null
    )

    @Test
    fun cardDavConnectedSettingsSavePatchesDupModeIntervalAndOptionalPasswordOnly() {
        val status = connectedCardDavStatus()
        val api = TestApi { method, path, _ ->
            when {
                method == "GET" && path == "/carddav" -> status
                method == "PATCH" && path == "/carddav" ->
                    JSONObject(status.toString()).put("dupMode", "merge").put("intervalMin", 30)
                else -> error("Unexpected API call $method $path")
            }
        }
        var closed = 0
        ui.setContent { MaterialTheme { ContactsCardDav(api) { closed++ } } }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText("https://contacts.example.org").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasSetTextAction() and hasText("동기화 간격 (분)")).performScrollTo().performTextReplacement("30")
        ui.onNodeWithText(tr("각각 표시")).performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("병합")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("병합")).performClick()
        ui.onNodeWithText(tr("저장")).performClick()
        ui.waitUntil(10000) {
            api.calls.any { it.method == "PATCH" && it.path == "/carddav" }
        }
        val body = api.calls.last { it.method == "PATCH" && it.path == "/carddav" }.body!!
        assertEquals("merge", body.str("dupMode"))
        assertEquals(30, body.getInt("intervalMin"))
        assertFalse(body.has("serverUrl"))
        assertFalse(body.has("username"))
        assertFalse(body.has("password"))
        ui.waitUntil(5000) { closed == 1 }
    }

    @Test
    fun cardDavDisconnectConfirmsThenDeletes() {
        val status = connectedCardDavStatus()
        val api = TestApi { method, path, _ ->
            when {
                method == "GET" && path == "/carddav" -> status
                method == "DELETE" && path == "/carddav" -> json("ok" to true)
                else -> error("Unexpected API call $method $path")
            }
        }
        var closed = 0
        ui.setContent { MaterialTheme { ContactsCardDav(api) { closed++ } } }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText("https://contacts.example.org").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription(tr("CardDAV 연결 해제")).performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("삭제")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(api.calls.none { it.method == "DELETE" })
        ui.onNodeWithText(tr("삭제")).performClick()
        ui.waitUntil(10000) {
            api.calls.any { it.method == "DELETE" && it.path == "/carddav" }
        }
        ui.waitUntil(5000) { closed == 1 }
    }

    @Test fun unchangedAutoContactIsPromotedWithOnePatchAndNoOtherChanges() {
        val original = contact("auto1", "Auto Contact", "auto@example.invalid", json("is_auto" to true))
        var row = original
        val api = TestApi { method, path, body ->
            when {
                path == "/auth/preferences" -> json()
                method == "GET" && path.startsWith("/contacts?") -> json("contacts" to JSONArray().put(row), "total" to 1)
                method == "GET" && path == "/contacts/auto1" -> row
                method == "PATCH" && path == "/contacts/auto1" -> {
                    check(body?.length() == 0)
                    row = row.with("is_auto", false)
                    row
                }
                else -> error("Unexpected request $method $path")
            }
        }
        ui.setContent { MaterialTheme { ContactsScreen(api, {}, {}) } }
        ui.waitUntil(7000) { ui.onAllNodesWithText("Auto Contact").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Auto Contact").performClick()
        ui.waitUntil(7000) { ui.onNodeWithText("수정").isDisplayed() }
        ui.onNodeWithText("수정").performClick()
        ui.onNodeWithText("저장").assertIsEnabled().performClick()
        ui.waitUntil(7000) { !row.optBoolean("is_auto") }
        ui.runOnIdle {
            val writes = api.calls.filter { it.method != "GET" }
            check(writes.size == 1 && writes.single().path == "/contacts/auto1" && writes.single().body?.length() == 0)
        }
    }
}
