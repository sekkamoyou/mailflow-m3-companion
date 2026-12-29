package dev.mailflow.m3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

// Keep two enabled accounts and real list requests in the fixture. Single-account samples
// intentionally hide the unified switcher and cannot exercise the category scope boundary.
internal class UnifiedInboxApi(
    val sample: SampleMailbox = SampleMailbox(),
    private val global: Boolean = true,
    private val tasks: Boolean = false,
    private val emptyPromotion: Boolean = false
) : MailApi by sample {
    val paths = CopyOnWriteArrayList<String>()
    suspend fun prepare() {
        sample.request("PATCH", "/auth/preferences", json("categorizationEnabled" to global))
        if (tasks) {
            sample.request("PATCH", "/plugins/gtd", json("activated" to true))
            sample.request("PUT", "/accounts/studio", json("gtd_enabled" to true))
            sample.request("POST", "/gtd/classify", json("messageId" to "1", "state" to "todo"))
            sample.request("POST", "/gtd/classify", json("messageId" to "2", "state" to "watch"))
        }
    }

    override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
        paths.add(path)
        if (path == "/accounts") {
            val accounts = sample.request("GET", path) as JSONArray
            accounts.getJSONObject(0).put("categorization_enabled", true)
            return accounts.put(json("id" to "other", "name" to "보조", "email_address" to "demo@example.invalid",
                "enabled" to true, "categorization_enabled" to false))
        }
        if (path == "/accounts/other/folders") return sample.request("GET", "/accounts/studio/folders")
        if (path.startsWith("/mail/category-counts")) {
            val data = sample.request("GET", path) as JSONObject
            if (emptyPromotion) data.getJSONObject("totals").remove("promotion")
            return data
        }
        if (path.startsWith("/mail/messages?")) {
            val role = listOf("sent", "drafts", "archive").firstOrNull { "folder=role%3A$it" in path }
            if (role != null) {
                val row = json("id" to "role-$role", "subject" to "Result $role", "account_id" to "other",
                    "folder" to role, "from_name" to "보조", "is_read" to true, "snippet" to "Unified")
                val studio = row.with("account_id", "studio").put("id", "studio-$role")
                    .put("subject", "Studio $role").put("from_name", "스튜디오")
                return json("messages" to JSONArray().put(row).put(studio), "total" to 2,
                    "roleFolders" to JSONArray().put(json("accountId" to "other", "path" to role))
                        .put(json("accountId" to "studio", "path" to role)))
            }
            if (emptyPromotion && "category=promotion" in path) return json("messages" to JSONArray(), "total" to 0)
            val data = sample.request(method, path, body, idempotencyKey) as JSONObject
            val rows = data.getJSONArray("messages").objects()
            rows.filter { it.id == "2" }.forEach { it.put("account_id", "other") }
            val filtered = rows.filter { "accountId=" !in path || "accountId=" + it.str("account_id") in path }
            return data.put("messages", JSONArray(filtered)).put("total", filtered.size)
        }
        return sample.request(method, path, body, idempotencyKey)
    }
}

class UnifiedInboxFlowTest {
    @get:Rule val ui = createComposeRule()
    private lateinit var mail: Mailbox
    private val switcher get() = ui.onNodeWithContentDescription(tr(UNIFIED_INBOX_MENU_DESCRIPTION))
    private val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun pill(text: String) = ui.onNode(hasText(text) and tab)

    private fun mount(api: UnifiedInboxApi, wide: Boolean = false) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, api.sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { api.prepare(); mail.load() }
            val density = if (wide) Density(.65f, 1f) else LocalDensity.current
            CompositionLocalProvider(LocalDensity provides density) {
                MaterialExpressiveTheme(colorScheme = mailFlowPurple(false)) {
                    Box(Modifier.fillMaxSize()) { MailWorkspace(mail, {}, {}) }
                }
            }
        }
        ui.waitUntil(10000) { mail.accounts.size == 2 && !mail.loading && mail.messages.isNotEmpty() }
    }

    private fun choose(name: String) {
        switcher.performScrollTo().performClick()
        val popup = hasAnyAncestor(isPopup())
        UNIFIED_INBOX_VIEWS.forEach { view ->
            ui.onNode(hasText(unifiedInboxTitle(view)) and popup).assertExists()
        }
        ui.onNode(hasText(name) and popup).performScrollTo().performClick()
        ui.waitForIdle()
    }

    @Test fun drawerSwitchesAllFourViewsAndOnlyInboxHasCategories() {
        val api = UnifiedInboxApi()
        mount(api)
        assertEquals(setOf("studio", "other"), mail.messages.map { it.str("account_id") }.toSet())
        listOf("role:sent", "role:drafts", "role:archive", "INBOX").forEach { view ->
            ui.onNodeWithContentDescription("탐색 메뉴").performClick()
            choose(unifiedInboxTitle(view))
            ui.waitUntil(5000) { mail.query.folder == view && !mail.loading }
            val request = api.paths.last { it.startsWith("/mail/messages?") }
            assertFalse("accountId=" in request)
            if (view == "INBOX") {
                pill("기본").assertIsSelected()
                assertTrue("category=primary" in request)
            } else {
                pill("기본").assertDoesNotExist()
                assertFalse("category=" in request)
                assertTrue("folder=role%3A" + view.substringAfter(':') in request)
                ui.onNodeWithText("Result " + view.substringAfter(':')).assertIsDisplayed()
                ui.onNodeWithText("Studio " + view.substringAfter(':')).assertIsDisplayed()
                assertEquals(setOf("studio", "other"), mail.messages.map { it.str("account_id") }.toSet())
            }
        }
    }

    @Test fun categoriesHaveCountsAndShareTheSameScrollableRowWithTasks() {
        val api = UnifiedInboxApi(tasks = true, emptyPromotion = true)
        mount(api)
        pill("기본").assertIsSelected()
        val y = pill("기본").fetchSemanticsNode().boundsInRoot.center.y
        pill("기본").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
            tr("전체 {1}개, 안 읽음 {2}개", 4, 3)))
        pill("뉴스레터").performClick()
        ui.onNodeWithText("이번 주의 전시 소식").assertIsDisplayed()
        pill("프로모션").performScrollTo().performClick()
        ui.onNodeWithText("프로모션에 메일이 없습니다").assertIsDisplayed()
        ui.onNodeWithText("다른 카테고리에는 메일이 있습니다.").assertIsDisplayed()
        pill("자동 알림").performScrollTo().performClick()
        ui.onNodeWithText("주문하신 상품이 출발했어요").assertIsDisplayed()
        pill("소셜").performScrollTo().performClick()
        ui.onNodeWithText("다음 모임 안내").assertIsDisplayed()
        val requests = api.paths.count { it.startsWith("/mail/messages?") }
        pill("할 일").performScrollTo().performClick()
        ui.onNodeWithText("디자인 검토 일정").assertIsDisplayed()
        assertEquals(y, pill("할 일").fetchSemanticsNode().boundsInRoot.center.y, 1f)
        pill("대기 중").performScrollTo().performClick()
        ui.onNodeWithText("촬영 장소와 준비물").assertIsDisplayed()
        pill("대기 중").performClick()
        assertEquals(requests, api.paths.count { it.startsWith("/mail/messages?") })
        pill("소셜").performScrollTo().assertIsSelected()
        pill("기본").performScrollTo().performClick()
        ui.onNodeWithText("이번 주의 전시 소식").assertDoesNotExist()
        assertEquals("primary", mail.query.category)
        for (key in categories.keys) {
            assertTrue(api.paths.any { it.startsWith("/mail/messages?") && "category=$key" in it })
        }
    }

    @Test fun firstRequestUsesDestinationAccountAndSearchRestoresPreviousCategory() {
        val api = UnifiedInboxApi(global = false)
        mount(api)
        pill("기본").assertDoesNotExist()
        api.paths.clear()
        ui.runOnIdle { mail.navigate(MailQuery(account = "studio")) }
        pill("기본").assertIsSelected()
        assertTrue(api.paths.first { it.startsWith("/mail/messages?") }.contains("category=primary"))
        assertTrue("/mail/category-counts?accountId=studio" in api.paths)
        pill("뉴스레터").performClick()
        ui.runOnIdle { mail.search("전시") }
        pill("뉴스레터").assertDoesNotExist()
        ui.runOnIdle { mail.closeSearch() }
        pill("뉴스레터").assertIsSelected()
        api.paths.clear()
        ui.runOnIdle { mail.navigate(mail.query.copy(account = "other")) }
        pill("기본").assertDoesNotExist()
        assertFalse(api.paths.any { it.contains("category=") || it.startsWith("/mail/category-counts") })
        ui.onNodeWithText("촬영 장소와 준비물").assertIsDisplayed()
    }

    @Test fun pinnedMenuAndScrollArrowsRemainAvailableOnDesktop() {
        mount(UnifiedInboxApi(tasks = true), wide = true)
        ui.onNodeWithContentDescription("이전 분류").assertDoesNotExist()
        ui.onNodeWithContentDescription("다음 분류").performClick()
        ui.waitUntil(5000) { ui.onNodeWithContentDescription("이전 분류").isDisplayed() }
        ui.onNodeWithContentDescription("이전 분류").assertIsDisplayed().performClick()
        ui.waitUntil(5000) { !ui.onNodeWithContentDescription("이전 분류").isDisplayed() }
        pill("대기 중").performScrollTo().performClick()
        pill("대기 중").assertIsSelected()
        pill("기본").performScrollTo().performClick()
        pill("기본").assertIsSelected()
        choose("모든 보낸편지함")
        ui.onNodeWithText("Result sent").assertIsDisplayed()
        switcher.assertIsDisplayed()
        ui.runOnIdle { mail.navigate(MailQuery("studio", "INBOX")) }
        ui.onNodeWithText("모든 받은편지함").assertIsDisplayed()
        pill("기본").assertIsSelected()
    }
}
