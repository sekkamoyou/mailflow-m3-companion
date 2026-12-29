package dev.mailflow.m3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class M3DirectoryComposeTest {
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

    private val sam = json(
        "id" to "c1", "display_name" to "Sam Kim", "primary_email" to "sam@example.org",
        "organization" to "Acme", "has_contact_photo" to false, "is_auto" to false,
        "read_only" to false, "emails" to JSONArray(),
        "phones" to JSONArray(), "notes" to ""
    )
    private val card = json(
        "id" to "c2", "display_name" to "Card", "primary_email" to "card@example.org",
        "has_contact_photo" to false, "is_auto" to false, "read_only" to true
    )
    private val samDetail = json(
        "id" to "c1", "display_name" to "Sam Kim", "primary_email" to "sam@example.org",
        "organization" to "Acme", "has_contact_photo" to false, "is_auto" to false,
        "read_only" to false, "send_count" to 2, "last_sent" to "2026-01-02T03:04:05Z",
        "emails" to JSONArray().put(json("value" to "sam@example.org", "type" to "work")),
        "phones" to JSONArray().put(json("value" to "+1 555 0100", "type" to "mobile")),
        "notes" to "Met at the conference"
    )
    private val cardDetail = json(
        "id" to "c2", "display_name" to "Card", "primary_email" to "card@example.org",
        "has_contact_photo" to false, "is_auto" to false, "read_only" to true,
        "emails" to JSONArray().put(json("value" to "card@example.org", "type" to "other")),
        "phones" to JSONArray(), "notes" to ""
    )

    private fun contactsApi() = TestApi { method, path, _ ->
        when {
            method == "GET" && path == "/auth/preferences" -> json("gravatarAvatars" to false)
            method == "GET" && path.startsWith("/contacts?") -> {
                val query = path.substringAfter("q=", "").substringBefore('&')
                val rows = if (query.contains("Bob", true)) listOf()
                else if (query.contains("only-card", true)) listOf(card)
                else listOf(sam, card)
                json("contacts" to JSONArray(rows), "total" to rows.size)
            }
            method == "GET" && path == "/contacts/c1" -> samDetail
            method == "GET" && path == "/contacts/c2" -> cardDetail
            method == "DELETE" && path == "/contacts/c1" -> json("ok" to true)
            method == "PATCH" && path == "/contacts/c1" -> samDetail
            method == "POST" && path == "/contacts" -> samDetail
            method == "GET" && path == "/contacts" -> json("contacts" to JSONArray(listOf(sam, card)), "total" to 2)
            else -> error("Unexpected API call $method $path")
        }
    }

    @Test fun contactListOpensFetchedDetailAndDeletesAfterConfirmation() {
        val api = contactsApi()
        ui.setContent { MaterialTheme { ContactsScreen(api, {}, {}) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Sam Kim").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(api.calls.any { it.method == "GET" && it.path.startsWith("/contacts?limit=100&offset=0") })
        ui.onNodeWithText("Sam Kim").performClick()
        ui.waitUntil(10000) {
            api.calls.any { it.method == "GET" && it.path == "/contacts/c1" } &&
                ui.onAllNodesWithText("Met at the conference").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("+1 555 0100").assertExists()
        ui.onNodeWithText(tr("수정")).assertExists()
        ui.onNodeWithContentDescription(tr("삭제")).performClick()
        ui.onNodeWithText(tr("연락처를 삭제할까요?")).assertExists()
        ui.onNodeWithText(tr("삭제")).performClick()
        ui.waitUntil(10000) { api.calls.any { it.method == "DELETE" && it.path == "/contacts/c1" } }
    }

    @Test fun contactReadOnlyHidesEditAndDelete() {
        val api = contactsApi()
        ui.setContent { MaterialTheme { ContactsScreen(api, {}, {}) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Card").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Card").performClick()
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("CardDAV에서 동기화됨")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("수정")).assertDoesNotExist()
        ui.onNodeWithContentDescription(tr("삭제")).assertDoesNotExist()
        ui.onNodeWithText("card@example.org").assertExists()
    }

    @Test fun contactSearchDebouncesAndRequestsServerQuery() {
        val api = contactsApi()
        ui.setContent { MaterialTheme { ContactsScreen(api, {}, {}) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Sam Kim").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextInput("Bob")
        ui.waitUntil(10000) {
            api.calls.any { it.method == "GET" && it.path.contains("q=Bob") }
        }
        val search = api.calls.last { it.path.contains("q=Bob") }
        assertEquals("/contacts?limit=100&offset=0&q=Bob", search.path)
        ui.waitUntil(5000) {
            ui.onAllNodesWithText(tr("검색 결과가 없습니다.")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun wideContactsShowsListAndDetailPaneTogether() {
        val api = contactsApi()
        ui.setContent {
            MaterialTheme {
                Box(Modifier.requiredWidth(1000.dp).requiredHeight(700.dp)) {
                    ContactsScreen(api, {}, {})
                }
            }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Sam Kim").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("세부정보를 보려면 연락처를 선택하세요.")).assertExists()
        ui.onNodeWithText("Sam Kim").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText("Met at the conference").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).assertExists()
        ui.onNodeWithText(tr("수정")).assertExists()
    }

    private fun account() = json(
        "id" to "a1", "name" to "Office", "email_address" to "office@example.org",
        "imap_host" to "imap.example.org", "imap_port" to 993, "smtp_host" to "smtp.example.org",
        "smtp_port" to 587, "smtp_tls" to "STARTTLS", "enabled" to true,
        "categorization_enabled" to false, "antispam_enabled" to false, "signature_enabled" to true,
        "include_in_unified_inbox" to true, "notifications_enabled" to true
    )

    private fun accountsApi(globalCategorization: Boolean = false, admin: Boolean = false) = TestApi { method, path, body ->
        when {
            method == "GET" && path == "/integrations/status" -> json(
                "google" to json("signIn" to false),
                "microsoft" to json("personalAccounts" to false, "workAccounts" to false)
            )
            method == "GET" && path == "/auth/me" -> json("user" to json("isAdmin" to admin))
            method == "GET" && path == "/auth/preferences" -> json("categorizationEnabled" to globalCategorization)
            method == "GET" && path == "/admin/settings" -> json("settings" to json("allow_insecure_tls" to "false"))
            method == "PUT" && path == "/accounts/a1" -> account().apply {
                if (body?.has("categorization_enabled") == true) put("categorization_enabled", body.getBoolean("categorization_enabled"))
            }
            else -> error("Unexpected API call $method $path")
        }
    }

    @Test fun accountCategorizationOnlyChangeSendsPutPatch() {
        val api = accountsApi()
        ui.setContent { MaterialTheme { AccountsScreen(api, listOf(account()), {}, {}) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Office").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Office").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText(tr("이메일 분류")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("받은 편지함 분류 활성화")).performScrollTo().performClick()
        ui.onNodeWithText(tr("저장")).assertIsEnabled().performClick()
        ui.waitUntil(10000) { api.calls.any { it.method == "PUT" && it.path == "/accounts/a1" } }
        val body = api.calls.last { it.method == "PUT" }.body!!
        assertEquals(1, body.length())
        assertTrue(body.getBoolean("categorization_enabled"))
    }

    @Test fun globalCategorizationDisablesAccountSwitch() {
        val api = accountsApi(globalCategorization = true)
        ui.setContent { MaterialTheme { AccountsScreen(api, listOf(account()), {}, {}) } }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Office").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Office").performClick()
        ui.waitUntil(10000) { ui.onAllNodesWithText(tr("전체에서 활성화됨")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("받은 편지함 분류 활성화")).assertIsNotEnabled()
    }

    @Test fun addAccountChooserShowsAdminProviderSettingsLink() {
        val api = accountsApi(admin = true)
        var opened = 0
        ui.setContent {
            MaterialTheme { AccountsScreen(api, listOf(account()), {}, {}, onOpenIntegrations = { opened++ }) }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("Office").fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription(tr("계정 추가")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(tr("계정 추가")).assertIsDisplayed().performClick()
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("이메일 제공자 설정 열기")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("이메일 제공자 설정 열기")).performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun cardDavConnectedSyncShowsResultError() {
        val status = json(
            "connected" to true, "serverUrl" to "https://contacts.example.org",
            "username" to "sam", "dupMode" to "merge", "intervalMin" to 60,
            "bookCount" to 1, "contactCount" to 12, "lastSyncAt" to "2026-01-02T03:04:05Z",
            "lastError" to null
        )
        val api = TestApi { method, path, _ ->
            when {
                method == "GET" && path == "/carddav" -> status
                method == "POST" && path == "/carddav/sync" -> json(
                    "ok" to false, "error" to "sync failed", "status" to status
                )
                else -> error("Unexpected API call $method $path")
            }
        }
        ui.setContent { MaterialTheme { ContactsCardDav(api) {} } }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText("https://contacts.example.org").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("지금 동기화")).performClick()
        ui.waitUntil(10000) {
            api.calls.any { it.method == "POST" && it.path == "/carddav/sync" } &&
                ui.onAllNodesWithText("sync failed").fetchSemanticsNodes().isNotEmpty()
        }
    }
}
