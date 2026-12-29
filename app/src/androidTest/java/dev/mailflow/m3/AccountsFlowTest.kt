package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class AccountsFlowTest {
    @get:Rule val ui = createComposeRule()

    private val account = json("id" to "test", "name" to "Office", "email_address" to "test@example.invalid")

    @Test fun secureFieldForwardsLeadingZeroesAndAcceptsParentClearingIt() {
        val code = mutableStateOf("")
        ui.setContent {
            MaterialExpressiveTheme {
                DirectoryField("인증 코드", code.value, true, keyboard = KeyboardType.NumberPassword) { code.value = it }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        field.performTextInput("001928")
        ui.waitUntil(5000) { code.value == "001928" }
        field.performTextInput("7")
        ui.runOnIdle {
            assertEquals("001928", code.value)
            code.value = ""
        }
        ui.waitForIdle()
        field.performTextInput("234567")
        ui.waitUntil(5000) { code.value == "234567" }
    }

    private inner class TestApi : MailApi {
        override val demo = false
        var deleted = false
        var pending = 1
        val writes = mutableListOf<JSONObject>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            return when {
                path == "/mail/scheduled/count?accountId=test" && method == "GET" -> json("count" to pending)
                path == "/accounts/test" && method == "DELETE" -> {
                    deleted = true
                    json("ok" to true)
                }
                path == "/auth/preferences" && method == "PATCH" -> {
                    writes.add(checkNotNull(body))
                    json("ok" to true)
                }
                path == "/auth/preferences" -> json(
                    "hiddenFolders" to json("other" to JSONArray(listOf("Private"))),
                    "aiActions" to JSONArray(),
                )
                path == "/accounts" -> JSONArray().put(account)
                path == "/accounts/test/folders" -> JSONArray().put(json("path" to "INBOX")).put(json("path" to "Projects"))
                path.startsWith("/mail/messages?") -> json("messages" to JSONArray())
                path == "/mail/unread-counts" -> JSONObject()
                else -> error("Unexpected API call $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun newScheduledMessagesRequireASecondConfirmationBeforeAccountRemoval() {
        val api = TestApi()
        ui.setContent { MaterialExpressiveTheme { AccountRemoval(api, account, {}, {}) } }
        ui.waitUntil(10000) { ui.onNodeWithText("예약 메일 1개", substring = true).isDisplayed() }
        ui.runOnIdle { api.pending = 2 }
        ui.onNodeWithText("계정 삭제").performClick()
        ui.waitUntil(10000) { ui.onNodeWithText("예약 메일 2개", substring = true).isDisplayed() }
        ui.runOnIdle { assertFalse(api.deleted) }
        ui.onNodeWithText("계정 삭제").performClick()
        ui.runOnIdle { assertTrue(api.deleted) }
    }

    @Test fun folderMenuProtectsInboxAndRetainsOtherAccountPreferences() {
        val api = TestApi()
        lateinit var mailbox: Mailbox
        ui.setContent {
            val scope = rememberCoroutineScope()
            mailbox = remember { Mailbox(api, json("id" to "user"), scope) }
            DisposableEffect(mailbox) { onDispose { mailbox.close() } }
            LaunchedEffect(mailbox) { mailbox.load() }
            MaterialExpressiveTheme { FolderScreen(mailbox) {} }
        }
        fun options(label: String) {
            val node = ui.onNodeWithContentDescription("$label 폴더 옵션")
            ui.waitUntil(10000) { node.isDisplayed() }
            node.performClick()
        }
        options("INBOX")
        ui.onNodeWithText("폴더 삭제").assertDoesNotExist()
        ui.onNodeWithText("즐겨찾기 추가").performClick()
        ui.runOnIdle { assertEquals("INBOX", favoriteFolders(mailbox).single().getString("path")) }
        options("Projects")
        ui.onNodeWithText("폴더 숨기기").performClick()
        ui.runOnIdle {
            assertEquals(2, api.writes.size)
            val favoritesWrite = api.writes[0]
            assertEquals(setOf("favoriteFolders"), favoritesWrite.keys().asSequence().toSet())
            val favoriteList = favoritesWrite.getJSONArray("favoriteFolders")
            assertEquals(1, favoriteList.length())
            val favorite = favoriteList.getJSONObject(0)
            assertEquals("test", favorite.getString("accountId"))
            assertEquals("INBOX", favorite.getString("path"))

            val hiddenWrite = api.writes[1]
            assertEquals(setOf("hiddenFolders"), hiddenWrite.keys().asSequence().toSet())
            val hidden = hiddenWrite.getJSONObject("hiddenFolders")
            assertEquals(setOf("test", "other"), hidden.keys().asSequence().toSet())
            assertEquals("Projects", hidden.getJSONArray("test").getString(0))
            assertEquals("Private", hidden.getJSONArray("other").getString(0))
            assertEquals("INBOX", visibleFolders(mailbox, "test").single().str("path"))
            assertEquals("INBOX", favoriteFolders(mailbox).single().getString("path"))
        }
    }
}
