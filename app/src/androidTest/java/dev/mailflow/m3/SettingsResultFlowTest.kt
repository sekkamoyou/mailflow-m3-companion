package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SettingsResultFlowTest {
    @get:Rule val ui = createComposeRule()

    private val paths = CopyOnWriteArrayList<String>()
    private val api = object : MailApi {
        override val demo = false
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            paths.add("$method $path")
            if (path.startsWith("/admin/users?")) return json("total" to 1,
                "users" to JSONArray().put(json("id" to "2", "username" to "Second user", "isAdmin" to false)))
            if (path == "/webhooks/admin") return json("enabled" to false, "allowedOrigins" to JSONArray())
            if (path == "/admin/business-notice") return json("show" to false)
            error("Unexpected settings request")
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    private lateinit var mail: Mailbox
    private fun mount(admin: Boolean) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, json("id" to "1", "isAdmin" to admin, "hasPassword" to false), scope)
                .apply { page = Page.SETTINGS } }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme {
                key(mail.page) {
                    WithSettingsEntry(mail, mail.page) {
                        when (mail.page) {
                            Page.SETTINGS -> SettingsScreen(mail, mail::previousPage, {})
                            Page.ADMIN -> AdminScreen(mail, back = mail::previousPage)
                            else -> Unit
                        }
                    }
                }
            }
        }
    }

    private fun search(text: String) = ui.onNodeWithContentDescription("설정 검색").performTextReplacement(text)

    @Test fun userSearchOpensTheActualAdminListAndBackDoesNotReopenIt() {
        mount(true)
        search("사용자 관리")
        ui.onNode(hasText("사용자 관리") and !hasSetTextAction()).performScrollTo().performClick()
        ui.waitUntil(7000) { ui.onAllNodesWithText("Second user").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Second user").performScrollTo().assertIsDisplayed()
        assertEquals(1, paths.count { it.startsWith("GET /admin/users?") })
        assertFalse(paths.any { it.startsWith("GET /admin/business-notice") })
        ui.runOnIdle { mail.previousPage() }
        ui.runOnIdle {
            assertEquals(Page.SETTINGS, mail.page)
            mail.settingsPage(Page.ADMIN)
            assertEquals("", mail.initialSettingsEntry(Page.ADMIN))
        }
        ui.waitUntil(5000) { ui.onAllNodesWithText("서버 관리").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, paths.count { it.startsWith("GET /admin/users?") })
    }

    @Test fun staleAdminSearchResultCannotNavigateOrReadAfterDemotion() {
        mount(false)
        search("사용자 관리")
        ui.onNode(hasText("사용자 관리") and !hasSetTextAction()).assertDoesNotExist()
        search("비밀번호 변경")
        ui.onNode(hasText("비밀번호 변경") and !hasSetTextAction()).assertDoesNotExist()
        ui.runOnIdle {
            val stale = settingsIndex(true, false).single { it.id == "admin-users" }
            mail.openSettingsResult(stale)
            assertEquals(Page.SETTINGS, mail.page)
            assertTrue(paths.isEmpty())
        }
    }

    @Test fun searchMovesToTheRightTabAndRestoresCategoryControls() {
        mount(false)
        search("200")
        ui.onNodeWithText("한 번에 불러올 메일").performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("한 번에 불러올 메일").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("한 번에 불러올 메일").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("카테고리").performScrollTo().performClick()
        ui.onNodeWithText("받은편지함 자동 분류").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("한 번에 불러올 메일").assertDoesNotExist()
    }

    @Test fun serverWebhookTabOpensOnlyTheAdminPolicyAndDoesNotSave() {
        mount(true)
        ui.onNodeWithText("서버 웹훅 정책").performScrollTo().performClick()
        ui.waitUntil(7000) { ui.onNodeWithText("웹훅 사용 허용").isDisplayed() }
        ui.onNodeWithText("저장").assertIsNotEnabled()
        assertEquals(listOf("GET /webhooks/admin"), paths.toList())
    }
}
