package dev.mailflow.m3

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class A5INFolderEntryTest {
    @get:Rule val ui = createComposeRule()
    private lateinit var mail: Mailbox
    private lateinit var api: RecordingApi
    private lateinit var sample: SampleMailbox

    private class RecordingApi(val inner: SampleMailbox) : MailApi by inner {
        data class Call(val method: String, val path: String, val body: JSONObject?)
        val calls = CopyOnWriteArrayList<Call>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            calls.add(Call(method, path, body?.let { JSONObject(it.toString()) }))
            return inner.request(method, path, body, idempotencyKey)
        }
    }

    private fun mount(entry: String, prepare: suspend (SampleMailbox) -> Unit = {}) {
        sample = SampleMailbox()
        api = RecordingApi(sample)
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { prepare(sample); mail.load() }
            MaterialExpressiveTheme(colorScheme = mailFlowPurple(false)) {
                CompositionLocalProvider(LocalSettingsEntry provides entry) {
                    FolderScreen(mail) {}
                }
            }
        }
        ui.waitUntil(10000) {
            mail.accounts.isNotEmpty() && mail.folders["studio"]?.isNotEmpty() == true
        }
    }

    private fun dialogNode(matcher: SemanticsMatcher) = ui.onNode(matcher and hasAnyAncestor(isDialog()))

    @Test fun foldersCreateEntryOpensEmptyDialogAndCreatesOnlyOnConfirm() {
        mount("folders-create")
        ui.waitUntil(5000) {
            ui.onAllNodes(dialogNodeMatcher(hasText(tr("폴더 만들기")))).fetchSemanticsNodes().isNotEmpty()
        }
        val confirm = dialogNode(hasText(tr("확인")))
        confirm.assertIsNotEnabled()
        assertFalse(api.calls.any { it.path == "/mail/folders" })
        dialogNode(hasSetTextAction()).performTextInput("새폴더")
        ui.waitUntil(5000) {
            runCatching { dialogNode(hasText(tr("확인"))).assertIsEnabled() }.isSuccess
        }
        assertFalse(api.calls.any { it.path == "/mail/folders" })
        dialogNode(hasText(tr("확인"))).performClick()
        ui.waitUntil(5000) {
            api.calls.any { it.path == "/mail/folders" } &&
                mail.folders["studio"].orEmpty().any { it.str("path") == "새폴더" }
        }
        val request = api.calls.first { it.path == "/mail/folders" }
        assertEquals("POST", request.method)
        assertEquals("studio", request.body?.str("accountId"))
        assertEquals("새폴더", request.body?.str("name"))
        ui.waitUntil(5000) {
            ui.onAllNodes(dialogNodeMatcher(hasText(tr("폴더 만들기")))).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test fun foldersRenameEntryRequiresChoosingAFolderAndDoesNotRenameAutomatically() {
        mount("folders-rename")
        ui.waitUntil(5000) {
            ui.onAllNodes(dialogNodeMatcher(hasText(tr("폴더를 선택하세요…")))).fetchSemanticsNodes().isNotEmpty()
        }
        dialogNode(hasText(tr("폴더 이름 변경"))).assertIsDisplayed()
        assertFalse(api.calls.any { it.path == "/mail/folders/rename" })
        dialogNode(hasText("프로젝트")).performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(dialogNodeMatcher(hasSetTextAction())).fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse(api.calls.any { it.path == "/mail/folders/rename" })
        dialogNode(hasSetTextAction()).performTextReplacement("새이름")
        ui.waitUntil(5000) {
            runCatching { dialogNode(hasText(tr("확인"))).assertIsEnabled() }.isSuccess
        }
        dialogNode(hasText(tr("확인"))).performClick()
        ui.waitUntil(5000) { api.calls.any { it.path == "/mail/folders/rename" } }
        val rename = api.calls.first { it.path == "/mail/folders/rename" }
        assertEquals("studio", rename.body?.str("accountId"))
        assertEquals("프로젝트", rename.body?.str("oldPath"))
        assertEquals("새이름", rename.body?.str("newName"))
        ui.waitUntil(5000) {
            mail.folders["studio"].orEmpty().any { it.str("path") == "새이름" }
        }
    }

    @Test fun foldersDeleteChooserExcludesProtectedFoldersAndWaitsForConfirmation() {
        mount("folders-delete")
        ui.waitUntil(5000) {
            ui.onAllNodes(dialogNodeMatcher(hasText(tr("폴더를 선택하세요…")))).fetchSemanticsNodes().isNotEmpty()
        }
        dialogNode(hasText(tr("폴더 삭제"))).assertIsDisplayed()
        dialogNode(hasText(tr("받은편지함"))).assertDoesNotExist()
        dialogNode(hasText("프로젝트")).performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(dialogNodeMatcher(hasText(tr("영구 삭제")))).fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse(api.calls.any { it.path == "/mail/folders/delete" })
        dialogNode(hasText(tr("취소"))).performClick()
        ui.waitForIdle()
        assertFalse(api.calls.any { it.path == "/mail/folders/delete" })
    }

    @Test fun foldersUsageEntryOpensReadOnlyUsage() {
        mount("folders-usage")
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("받은편지함 정리")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.waitUntil(5000) {
            api.calls.any { it.path.startsWith("/mail/mailbox-usage?accountId=studio") }
        }
        assertFalse(api.calls.any { it.path.startsWith("/mail/cleanup-preview") })
        assertFalse(api.calls.any { it.path.contains("bulk-") })
    }

    @Test fun foldersHiddenEntryListsHiddenFoldersAndUnhidesOnButton() {
        mount("folders-hidden") { s ->
            s.request("PATCH", "/auth/preferences",
                json("hiddenFolders" to json("studio" to JSONArray().put("프로젝트"))))
        }
        ui.waitUntil(5000) {
            ui.onAllNodes(dialogNodeMatcher(hasText(tr("숨긴 폴더")))).fetchSemanticsNodes().isNotEmpty()
        }
        dialogNode(hasText(tr("폴더 표시"))).assertIsDisplayed()
        ui.waitUntil(5000) {
            runCatching { dialogNode(hasText(tr("폴더 표시"))).assertIsEnabled() }.isSuccess
        }
        dialogNode(hasText(tr("폴더 표시"))).performClick()
        ui.waitUntil(5000) {
            inboxPrefPaths(mail.prefs, "hiddenFolders", "studio").isEmpty()
        }
        ui.waitUntil(5000) {
            ui.onAllNodes(dialogNodeMatcher(hasText(tr("숨긴 폴더가 없습니다.")))).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun foldersOrderEntryMovesSiblingFoldersAndPersistsOrder() {
        mount("folders-order")
        ui.waitUntil(5000) {
            ui.onAllNodes(dialogNodeMatcher(hasText(tr("폴더 순서")))).fetchSemanticsNodes().isNotEmpty()
        }
        val sentName = folderName("role:sent")
        val moveDown = dialogNode(hasContentDescription(tr("{1} 아래로 이동", sentName)))
        ui.waitUntil(5000) { runCatching { moveDown.assertIsEnabled() }.isSuccess }
        moveDown.performClick()
        ui.waitUntil(5000) {
            val order = inboxPrefPaths(mail.prefs, "folderOrder", "studio")
            order.indexOf("Drafts") >= 0 && order.indexOf("Sent") >= 0 &&
                order.indexOf("Drafts") < order.indexOf("Sent")
        }
        val order = inboxPrefPaths(mail.prefs, "folderOrder", "studio")
        assertTrue(order.indexOf("Drafts") < order.indexOf("Sent"))
    }

    @Test fun foldersFavoritesEntryOpensFavoriteManagementWithGuidance() {
        mount("folders-favorites")
        ui.waitUntil(5000) {
            ui.onAllNodes(dialogNodeMatcher(hasText(tr("즐겨찾기 관리")))).fetchSemanticsNodes().isNotEmpty()
        }
        dialogNode(hasText(tr("즐겨찾기가 없습니다."))).assertIsDisplayed()
        dialogNode(hasText(tr("폴더 옵션에서 즐겨찾기에 추가할 수 있습니다."))).assertIsDisplayed()
    }

    private fun dialogNodeMatcher(matcher: SemanticsMatcher) = matcher and hasAnyAncestor(isDialog())
}
