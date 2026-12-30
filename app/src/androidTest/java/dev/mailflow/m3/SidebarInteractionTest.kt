package dev.mailflow.m3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SidebarInteractionTest {
    @get:Rule val ui = createComposeRule()
    private lateinit var mail: Mailbox
    private val inner = UnifiedInboxApi(global = false)

    private fun mount(rail: Boolean = false, repair: Boolean = false) {
        val api = object : MailApi by inner {
            override val demo: Boolean = !repair
            override suspend fun request(
                method: String, path: String, body: JSONObject?, idempotencyKey: String?
            ): Any {
                val result = inner.request(method, path, body, idempotencyKey)
                if (path == "/accounts" && method == "GET") {
                    val accounts = result as JSONArray
                    if (repair) accounts.getJSONObject(1).put("oauth_provider", "google")
                        .put("sync_error_code", "oauth_reauth").put("sync_error", "Sign in")
                    accounts.put(json("id" to "disabled", "enabled" to false, "name" to "Disabled"))
                }
                return result
            }
        }
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, inner.sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) {
                inner.prepare()
                inner.sample.request("PATCH", "/auth/preferences", json(
                    "expandedAccounts" to json("studio" to false, "other" to false),
                    "favoriteFolders" to JSONArray()
                        .put(json("accountId" to "studio", "path" to "Sent", "label" to "Alpha"))
                        .put(json("accountId" to "disabled", "path" to "Sent", "label" to "Hidden"))
                        .put(json("accountId" to "studio", "path" to "Gone", "label" to "Lost"))
                ))
                mail.load()
            }
            MaterialExpressiveTheme(colorScheme = mailFlowPurple(false)) {
                Box(Modifier.width(360.dp).fillMaxHeight()) {
                    if (rail) ShellMatchCollapsedSidebar(mail, mail.page, {}, {}, {}, {}, {}, {}, {})
                    else InboxDrawerBody(mail, true, {}, {}, {}, {})
                }
            }
        }
        ui.waitUntil(10000) { mail.accounts.size == 3 && !mail.loading && (rail || "studio" in mail.folders) }
    }

    @Test fun mobileProfileExpandsInPlaceWithoutAnotherSearchSwitch() {
        mount()
        ui.onNodeWithText(tr("모든 폴더 검색")).assertDoesNotExist()
        val profile = ui.onNodeWithContentDescription(tr("계정 전환"))
        profile.performClick()
        ui.onNodeWithText(tr("모든 폴더 검색")).performScrollTo().assertIsDisplayed()
        ui.onNode(isPopup()).assertDoesNotExist()
        ui.onNodeWithText(tr("폴더 관리")).assertDoesNotExist()
        ui.onNodeWithText(tr("더보기")).performScrollTo().performClick()
        ui.onNodeWithText(tr("폴더 관리")).performScrollTo().assertIsDisplayed()
        assertEquals(Page.MAIL, mail.page)
        profile.performClick()
        ui.onNodeWithText(tr("모든 폴더 검색")).assertDoesNotExist()
    }

    @Test fun favoritesKeepDisabledAccountOnLabelAndRemovalAndLimitMissingActions() {
        mount()
        ui.onNodeWithText("Hidden").assertDoesNotExist()
        ui.onNodeWithText("Alpha").performScrollTo().performTouchInput { longClick() }
        fun popup(text: String) = ui.onNode(hasText(text) and hasAnyAncestor(isPopup()))
        popup(tr("즐겨찾기 이름 변경")).performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("Changed")
        ui.runOnIdle { assertTrue(mail.searchFieldFocused) }
        ui.onNodeWithContentDescription(tr("저장")).performScrollTo().performClick()
        ui.waitUntil(5000) { mail.prefs.getJSONArray("favoriteFolders").getJSONObject(0).str("label") == "Changed" }
        ui.runOnIdle { assertFalse(mail.searchFieldFocused) }
        val renamed = mail.prefs.getJSONArray("favoriteFolders")
        assertEquals(3, renamed.length())
        assertEquals("Hidden", renamed.getJSONObject(1).str("label"))
        ui.onNodeWithText("Lost").performScrollTo().performMouseInput { rightClick() }
        popup(tr("폴더 삭제")).assertDoesNotExist()
        popup(tr("즐겨찾기 해제")).performClick()
        ui.waitUntil(5000) { mail.prefs.getJSONArray("favoriteFolders").length() == 2 }
        assertEquals("Hidden", mail.prefs.getJSONArray("favoriteFolders").getJSONObject(1).str("label"))
    }

    @Test fun reauthenticationMenuTargetsTheRightClickedAccount() {
        mount(repair = true)
        ui.onNodeWithText("보조").performScrollTo().performMouseInput { rightClick() }
        ui.onNode(hasText(tr("다시 연결")) and hasAnyAncestor(isPopup())).assertDoesNotExist()
        ui.onNode(hasText(tr("다시 로그인")) and hasAnyAncestor(isPopup())).performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals("other" to true, mail.sidebarAccountTarget)
            assertEquals(Page.ACCOUNTS, mail.page)
            assertTrue(mail.query.account.isEmpty())
        }
    }

    @Test fun collapsedRailSelectsAccountAndReturnsToUnifiedView() {
        mount(rail = true)
        ui.onNodeWithContentDescription("demo@example.invalid").performScrollTo().performClick()
        ui.waitUntil(5000) { mail.query.account == "other" && !mail.loading }
        ui.onNodeWithContentDescription(unifiedInboxTitle("INBOX")).performScrollTo().performClick()
        ui.waitUntil(5000) { mail.query.account.isEmpty() && !mail.loading }
        assertEquals("INBOX", mail.query.folder)
        ui.onNodeWithContentDescription(tr("계정 전환")).performClick()
        ui.onNode(hasText(tr("설정")) and hasAnyAncestor(isPopup())).assertExists()
    }
}
