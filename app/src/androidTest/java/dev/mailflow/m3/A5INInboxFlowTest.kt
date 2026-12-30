package dev.mailflow.m3

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class A5INInboxFlowTest {
    @get:Rule val ui = createComposeRule()
    private lateinit var mail: Mailbox

    private class RecordingInboxApi(val inner: UnifiedInboxApi) : MailApi by inner {
        data class Call(val method: String, val path: String, val body: JSONObject?)
        val calls = CopyOnWriteArrayList<Call>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add(Call(method, path, body?.let { JSONObject(it.toString()) }))
            return inner.request(method, path, body, idempotencyKey)
        }
    }

    private fun mount(api: MailApi, user: JSONObject, prepare: suspend () -> Unit) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { prepare(); mail.load() }
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1f)) {
                MaterialExpressiveTheme(colorScheme = mailFlowPurple(false)) {
                    Box(Modifier.fillMaxSize()) { MailWorkspace(mail, {}, {}) }
                }
            }
        }
        ui.waitUntil(10000) { mail.accounts.size == 2 && !mail.loading }
    }

    private fun pill(text: String) = ui.onNode(
        hasText(text) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    )

    @Test fun accountRowOpensInboxWhileChevronOnlyExpands() {
        val inner = UnifiedInboxApi(global = false)
        val api = RecordingInboxApi(inner)
        mount(api, inner.sample.user) { inner.prepare() }

        ui.onNodeWithContentDescription("탐색 메뉴").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("보조").fetchSemanticsNodes().isNotEmpty() }
        val expanders = ui.onAllNodesWithContentDescription(tr("폴더 펼치기"))
        assertEquals(2, expanders.fetchSemanticsNodes().size)
        expanders[1].performClick()
        ui.waitUntil(5000) { mail.prefs.optJSONObject("expandedAccounts")?.optBoolean("other") == true }
        assertTrue(mail.query.account.isEmpty())
        assertTrue(api.calls.any { it.path == "/accounts/other/folders" })

        ui.onNodeWithText("보조").performClick()
        ui.waitUntil(5000) { mail.query.account == "other" && mail.query.folder == "INBOX" && !mail.loading }
        assertTrue(api.calls.any { it.path.startsWith("/mail/messages?") && "accountId=other" in it.path })
    }

    @Test fun accountMenuInlineCreateWaitsForNameAndMarksOnlyInboxRead() {
        val inner = UnifiedInboxApi(global = false)
        val api = RecordingInboxApi(inner)
        mount(api, inner.sample.user) { inner.prepare() }

        ui.onNodeWithContentDescription("탐색 메뉴").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("보조").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(tr("{1} 계정 메뉴", "보조")).performClick()
        ui.onNode(hasText(tr("새 폴더")) and hasAnyAncestor(isPopup())).performClick()
        ui.waitUntil(5000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.onNodeWithText(tr("새 폴더")).performScrollTo().assertIsDisplayed()
        val confirm = ui.onNodeWithText(tr("확인"))
        confirm.assertIsNotEnabled()
        ui.onNode(hasSetTextAction()).performTextReplacement("Work")
        confirm.assertIsEnabled()
        assertFalse(api.calls.any { it.path == "/mail/folders" })
        ui.onNodeWithText(tr("취소")).performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        assertFalse(api.calls.any { it.path == "/mail/folders" })

        ui.onNodeWithContentDescription(tr("{1} 계정 메뉴", "보조")).performClick()
        ui.onNode(hasText(tr("모두 읽음으로 표시")) and hasAnyAncestor(isPopup())).performClick()
        ui.waitUntil(5000) { api.calls.any { it.path == "/mail/mark-all-read" } }
        val markRead = api.calls.first { it.path == "/mail/mark-all-read" }
        assertEquals("other", markRead.body?.str("accountId"))
        assertEquals("INBOX", markRead.body?.str("folder"))
        assertEquals("POST", markRead.method)
    }

    private class OrderableApi(val inner: UnifiedInboxApi) : MailApi by inner {
        val order = mutableListOf("studio", "other")
        val writes = CopyOnWriteArrayList<JSONObject>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            if (path == "/accounts/order" && method == "PATCH" && body != null) {
                val ids = body.optJSONArray("ids") ?: JSONArray()
                order.clear()
                for (i in 0 until ids.length()) order.add(ids.getString(i))
                writes.add(JSONObject(body.toString()))
                return json("ok" to true)
            }
            if (path == "/accounts" && method == "GET") {
                val original = inner.request(method, path, body, idempotencyKey) as JSONArray
                val byId = original.objects().associateBy { it.str("id") }
                return JSONArray(order.mapNotNull { byId[it] })
            }
            return inner.request(method, path, body, idempotencyKey)
        }
    }

    @Test fun sidebarAccountMenuMovesAccountAndSavesWholeOrder() {
        val inner = UnifiedInboxApi(global = false)
        val api = OrderableApi(inner)
        mount(api, inner.sample.user) { inner.prepare() }
        ui.onNodeWithContentDescription("탐색 메뉴").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("스튜디오").fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(5000) {
            runCatching {
                ui.onNodeWithContentDescription(tr("{1} 계정 메뉴", "스튜디오")).assertIsEnabled()
            }.isSuccess
        }
        ui.onNodeWithContentDescription(tr("{1} 계정 메뉴", "스튜디오")).performClick()
        ui.onNode(hasText(tr("아래로 이동")) and hasAnyAncestor(isPopup())).performScrollTo().performClick()
        ui.waitUntil(5000) { api.writes.isNotEmpty() && mail.accounts.firstOrNull()?.id == "other" }
        val ids = api.writes.single().getJSONArray("ids")
        assertEquals(listOf("other", "studio"), (0 until ids.length()).map { ids.getString(it) })
        assertEquals(listOf("other", "studio"), mail.accounts.map { it.id })
    }

    @Test fun sidebarFavoritesDragReorderAndInlineRename() {
        val inner = UnifiedInboxApi(global = false)
        val api = RecordingInboxApi(inner)
        val favorites = JSONArray()
            .put(json("accountId" to "studio", "path" to "Projects", "label" to "Alpha"))
            .put(json("accountId" to "studio", "path" to "Sent", "label" to "Beta"))
        mount(api, inner.sample.user) {
            inner.prepare()
            inner.sample.request("PATCH", "/auth/preferences", json("favoriteFolders" to favorites))
        }
        ui.onNodeWithContentDescription("탐색 메뉴").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("Alpha").fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodesWithText("Beta").fetchSemanticsNodes().isNotEmpty()
        }
        val handle = ui.onNodeWithContentDescription(tr("{1} 즐겨찾기 순서 변경", "Alpha"), useUnmergedTree = true)
        handle.performScrollTo()
        handle.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        ui.waitForIdle()
        val alphaY = ui.onNodeWithText("Alpha").fetchSemanticsNode().boundsInRoot.center.y
        val betaY = ui.onNodeWithText("Beta").fetchSemanticsNode().boundsInRoot.center.y
        assertTrue(alphaY < betaY)
        val delta = betaY - alphaY + 48f
        handle.performTouchInput {
            down(center)
            moveBy(Offset(0f, 12f))
            moveBy(Offset(0f, delta / 2f))
            moveBy(Offset(0f, delta))
            up()
        }
        ui.waitUntil(5000) {
            val list = mail.prefs.optJSONArray("favoriteFolders") ?: return@waitUntil false
            list.length() == 2 && list.getJSONObject(0).str("path") == "Sent" &&
                list.getJSONObject(1).str("path") == "Projects"
        }
        ui.waitUntil(5000) {
            val alpha = ui.onAllNodesWithText("Alpha").fetchSemanticsNodes().firstOrNull()
            val beta = ui.onAllNodesWithText("Beta").fetchSemanticsNodes().firstOrNull()
            alpha != null && beta != null && beta.boundsInRoot.center.y < alpha.boundsInRoot.center.y
        }
        ui.onNodeWithContentDescription(tr("{1} 즐겨찾기 이름 변경", "Beta")).performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasSetTextAction()).performTextReplacement("Gamma")
        ui.onAllNodesWithContentDescription(tr("저장"))[0].performClick()
        ui.waitUntil(5000) {
            val list = mail.prefs.optJSONArray("favoriteFolders") ?: return@waitUntil false
            list.getJSONObject(0).str("label") == "Gamma"
        }
        ui.onNodeWithText("Gamma").assertIsDisplayed()
        val alphaHandle = ui.onNodeWithContentDescription(tr("{1} 즐겨찾기 순서 변경", "Alpha"), useUnmergedTree = true)
        val actions = alphaHandle.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        ui.runOnIdle { assertTrue(actions.first { it.label == tr("위로 이동") }.action()) }
        ui.waitUntil(5000) {
            val list = mail.prefs.optJSONArray("favoriteFolders") ?: return@waitUntil false
            list.getJSONObject(0).str("path") == "Projects" &&
                list.getJSONObject(0).str("label") == "Alpha" &&
                list.getJSONObject(1).str("label") == "Gamma"
        }
    }

    @Test fun sidebarFolderContextMenuKeepsTargetAccountAndConfirmsDestructiveActions() {
        val inner = UnifiedInboxApi(global = false)
        val api = RecordingInboxApi(inner)
        mount(api, inner.sample.user) {
            inner.prepare()
            inner.sample.request("PATCH", "/auth/preferences", json(
                "expandedAccounts" to json("studio" to false, "other" to true),
                "favoriteFolders" to JSONArray().put(
                    json("accountId" to "other", "path" to "Sent", "label" to "Old")
                )
            ))
        }
        ui.waitUntil(10000) { mail.folders["other"]?.isNotEmpty() == true }
        ui.onNodeWithContentDescription("탐색 메뉴").performClick()
        fun popupItem(label: String) = ui.onNode(hasText(label) and hasAnyAncestor(isPopup())).performScrollTo()
        fun openMenu(path: String) {
            val row = ui.onNodeWithContentDescription(tr("{1} 폴더 옵션", path))
            row.performScrollTo()
            row.performTouchInput { longClick() }
            ui.waitUntil(5000) {
                ui.onAllNodes(hasText(tr("폴더 삭제")) and hasAnyAncestor(isPopup()))
                    .fetchSemanticsNodes().isNotEmpty()
            }
        }

        openMenu("프로젝트")
        popupItem(tr("모두 읽음으로 표시")).performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(hasText(tr("이 폴더의 모든 메일을 읽음으로 표시할까요?")) and hasAnyAncestor(isDialog()))
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse(api.calls.any { it.path == "/mail/mark-all-read" })
        ui.onNode(hasText(tr("확인")) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(5000) { api.calls.any { it.path == "/mail/mark-all-read" } }
        val markRead = api.calls.first { it.path == "/mail/mark-all-read" }
        assertEquals("other", markRead.body?.str("accountId"))
        assertEquals("프로젝트", markRead.body?.str("folder"))
        ui.waitUntil(5000) {
            ui.onAllNodes(hasText(tr("모두 읽음으로 표시")) and hasAnyAncestor(isDialog()))
                .fetchSemanticsNodes().isEmpty()
        }

        openMenu("프로젝트")
        popupItem(tr("즐겨찾기 추가")).performClick()
        ui.waitUntil(5000) {
            mail.prefs.optJSONArray("favoriteFolders")?.let { list ->
                (0 until list.length()).any {
                    list.getJSONObject(it).str("accountId") == "other" &&
                        list.getJSONObject(it).str("path") == "프로젝트"
                }
            } == true
        }
        openMenu("프로젝트")
        popupItem(tr("즐겨찾기 이름 변경")).performClick()
        ui.waitUntil(5000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextReplacement("작업")
        ui.waitUntil(5000) {
            runCatching { ui.onNodeWithText(tr("확인")).assertIsEnabled() }.isSuccess
        }
        ui.onNodeWithText(tr("확인")).performScrollTo().performClick()
        ui.waitUntil(5000) {
            mail.prefs.optJSONArray("favoriteFolders")?.let { list ->
                (0 until list.length()).any {
                    list.getJSONObject(it).str("accountId") == "other" &&
                        list.getJSONObject(it).str("path") == "프로젝트" &&
                        list.getJSONObject(it).str("label") == "작업"
                }
            } == true
        }
        val favorites = mail.prefs.optJSONArray("favoriteFolders")!!
        assertTrue((0 until favorites.length()).any {
            favorites.getJSONObject(it).str("path") == "Sent" &&
                favorites.getJSONObject(it).str("label") == "Old"
        })

        val sentRow = ui.onNodeWithContentDescription(tr("{1} 폴더 옵션", "Sent"))
        sentRow.performScrollTo()
        sentRow.performMouseInput { rightClick() }
        ui.waitUntil(5000) {
            ui.onAllNodes(hasText(tr("폴더 숨기기")) and hasAnyAncestor(isPopup()))
                .fetchSemanticsNodes().isNotEmpty()
        }
        popupItem(tr("폴더 숨기기")).performClick()
        ui.waitUntil(5000) { "Sent" in inboxPrefPaths(mail.prefs, "hiddenFolders", "other") }

        openMenu("프로젝트")
        popupItem(tr("폴더 비우기")).performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(hasText(tr("영구 삭제")) and hasAnyAncestor(isDialog()))
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse(api.calls.any { it.path == "/mail/folders/empty" })
        ui.onNode(hasText(tr("영구 삭제")) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(5000) { api.calls.any { it.path == "/mail/folders/empty" } }
        val empty = api.calls.first { it.path == "/mail/folders/empty" }
        assertEquals("other", empty.body?.str("accountId"))
        assertEquals("프로젝트", empty.body?.str("path"))

        openMenu("프로젝트")
        popupItem(tr("폴더 삭제")).performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(hasText(tr("영구 삭제")) and hasAnyAncestor(isDialog()))
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse(api.calls.any { it.path == "/mail/folders/delete" })
        ui.onNode(hasText(tr("영구 삭제")) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(5000) { api.calls.any { it.path == "/mail/folders/delete" } }
        val delete = api.calls.first { it.path == "/mail/folders/delete" }
        assertEquals("other", delete.body?.str("accountId"))
        assertEquals("프로젝트", delete.body?.str("path"))
    }

    @Test fun plainSearchShowsFoldersWithFavoriteToggleAndOperatorHidesThem() {
        val inner = UnifiedInboxApi(global = false)
        val api = RecordingInboxApi(inner)
        mount(api, inner.sample.user) { inner.prepare() }
        ui.runOnIdle {
            mail.getFolders("studio")
            mail.getFolders("other")
        }
        ui.waitUntil(5000) {
            mail.folders["studio"]?.isNotEmpty() == true && mail.folders["other"]?.isNotEmpty() == true
        }
        ui.runOnIdle { mail.search("프로젝트") }
        ui.waitUntil(5000) { mail.query.search == "프로젝트" && !mail.loading }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("프로젝트").fetchSemanticsNodes().size >= 2
        }
        ui.onNodeWithText(tr("폴더")).assertIsDisplayed()
        ui.onAllNodesWithContentDescription(tr("{1} 즐겨찾기 추가", "프로젝트"))[0].performClick()
        ui.waitUntil(5000) {
            mail.prefs.optJSONArray("favoriteFolders")?.length() == 1
        }
        ui.onAllNodesWithContentDescription(tr("{1} 폴더 열기", "프로젝트"))[0]
            .performScrollTo().performClick()
        ui.waitUntil(5000) {
            mail.query.search.isEmpty() && mail.query.folder == "프로젝트" && !mail.loading
        }
        ui.runOnIdle { mail.search("from:스튜디오") }
        ui.waitUntil(5000) { mail.query.search == "from:스튜디오" && !mail.loading }
        assertTrue(ui.onAllNodesWithText(tr("폴더")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun emptySearchClearsBackToTheSelectedAccountCategory() {
        val inner = UnifiedInboxApi(global = false)
        val api = RecordingInboxApi(inner)
        mount(api, inner.sample.user) { inner.prepare() }
        ui.runOnIdle { mail.navigate(MailQuery(account = "studio")) }
        ui.waitUntil(5000) {
            mail.query.account == "studio" && mail.query.category == "primary" && !mail.loading
        }
        pill("기본").assertIsSelected()
        ui.runOnIdle { mail.search("찾을수없는검색어zzz") }
        ui.waitUntil(5000) { mail.query.search == "찾을수없는검색어zzz" && !mail.loading }
        ui.onNodeWithText(tr("검색 결과가 없습니다.")).assertIsDisplayed()
        ui.onNodeWithText(tr("검색어 지우기")).performClick()
        ui.waitUntil(5000) {
            mail.query.search.isEmpty() && mail.query.category == "primary" && !mail.loading
        }
        pill("기본").assertIsSelected()
        assertTrue(api.calls.any { it.path.startsWith("/mail/category-counts?accountId=studio") })
    }
}
