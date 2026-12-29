package dev.mailflow.m3

import android.content.ClipboardManager
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream

class A5AIFlowsTest {
    @get:Rule val ui = createComposeRule()

    private class StatusApi(
        var enabled: Boolean = true,
        var compose: Boolean = true,
        var summarize: Boolean = true
    ) : MailApi {
        override val demo = false
        val calls = mutableListOf<String>()
        override suspend fun request(
            method: String, path: String, body: JSONObject?, idempotencyKey: String?
        ): Any {
            calls += "$method $path"
            return when {
                method == "GET" && path == "/ai/status" -> json(
                    "enabled" to enabled,
                    "features" to json("compose" to compose, "summarize" to summarize)
                )
                method == "PATCH" && path == "/auth/preferences" -> body ?: JSONObject()
                else -> error("Unexpected AI request: $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    private fun mountAi(
        entry: String,
        records: List<AiRecord> = emptyList(),
        api: MailApi = StatusApi(),
        setup: (Mailbox) -> Unit = {}
    ) {
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember {
                Mailbox(api, json("id" to "u1"), scope).also { box ->
                    box.prefs.put("aiActions", JSONArray())
                    records.forEach(box.aiHistory::rememberResult)
                    setup(box)
                }
            }
            DisposableEffect(mail) { onDispose { mail.close() } }
            CompositionLocalProvider(LocalSettingsEntry provides entry) {
                MaterialExpressiveTheme { AiScreen(mail, {}) }
            }
        }
    }

    @Test fun aiActionsSearchEntryOpensCustomActionsDirectly() {
        mountAi("ai-actions") { box ->
            box.prefs.put("aiActions", JSONArray().put(
                AssistantAction("saved", "저장된 작업", "지시문").jsonValue()
            ))
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("저장된 작업").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("저장된 작업").assertIsDisplayed()
        ui.onNodeWithText("작업 추가").assertIsDisplayed()
        ui.onNodeWithText("보낸 질문과 대화 내용은 서버의 AI 제공업체에 전달됩니다. 이 화면을 닫으면 대화가 사라집니다.")
            .assertDoesNotExist()
    }

    @Test fun aiActionsRemainEditableWhenAiIsDisabled() {
        mountAi("ai-actions", api = StatusApi(enabled = false))
        val notice = "관리자가 AI를 활성화하지 않았으므로 활성화될 때까지 이러한 작업은 실행되지 않습니다."
        ui.waitUntil(10000) { ui.onAllNodesWithText(notice).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(notice).assertIsDisplayed()
        ui.onNodeWithText("작업 추가").assertIsDisplayed()
        ui.onNodeWithText(tr("0 / 30 작업")).assertIsDisplayed()
    }

    @Test fun aiChatSearchEntryOpensConversationDirectly() {
        mountAi("ai-chat")
        ui.waitUntil(10000) { ui.onAllNodesWithText("AI에 물어보기").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("AI에 물어보기").assertIsDisplayed()
        ui.onNodeWithText("작업 추가").assertDoesNotExist()
    }

    @Test fun aiHistorySearchEntryOpensHistoryWithoutClickingTheTopBarButton() {
        mountAi("ai-history", records = listOf(AiRecord("m1", "summarize", "저장된 요약", "결과 본문")))
        ui.waitUntil(10000) { ui.onAllNodesWithText("저장된 요약").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("저장된 요약").assertIsDisplayed()
        ui.onNodeWithText("닫기").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("저장된 요약").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun emptyAiHistorySearchEntryShowsCloseNotDeleteAll() {
        mountAi("ai-history")
        val info = "이 기기에 이 계정의 AI 작업 결과를 암호화해 보관합니다. 전체 삭제로 지울 수 있습니다."
        ui.waitUntil(10000) { ui.onAllNodesWithText(info).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(info).assertIsDisplayed()
        ui.onNodeWithText("전체 삭제").assertDoesNotExist()
        ui.onNodeWithText("닫기").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText(info).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun savedReaderResultCanRegenerateFromItsPinnedBox() {
        val sample = SampleMailbox()
        val api = object : MailApi by sample {
            override val demo = false
            override suspend fun request(
                method: String, path: String, body: JSONObject?, idempotencyKey: String?
            ): Any = when {
                path == "/ai/status" -> json(
                    "enabled" to true, "features" to json("compose" to true, "summarize" to true)
                )
                path.contains("/translation?") -> json()
                else -> sample.request(method, path, body, idempotencyKey)
            }
            override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
        }
        lateinit var mail: Mailbox
        ui.setContent {
            val scope = rememberCoroutineScope()
            mail = remember { Mailbox(api, sample.user, scope) }
            DisposableEffect(mail) { onDispose { mail.close() } }
            LaunchedEffect(mail) { mail.load() }
            MaterialExpressiveTheme {
                AssistParityPinnedResults(mail, mail.current?.id.orEmpty())
            }
        }
        ui.waitUntil(10000) { mail.messages.isNotEmpty() }
        val id = mail.messages.first().id
        ui.runOnIdle {
            mail.open(mail.messages.first())
            mail.aiHistory.rememberResult(AiRecord(id, "summarize", "요약 · 기존", "기존 요약"))
        }
        ui.waitUntil(10000) { mail.body != null && ui.onAllNodesWithText("기존 요약").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("재생성").assertIsDisplayed().performClick()
        ui.waitUntil(10000) {
            mail.aiHistory.runStates.values.any { it.failed } ||
                ui.onAllNodesWithText("AI 오류:", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.runOnIdle {
            assertTrue(mail.aiHistory.runStates.values.any { it.failed && it.messageId == id })
        }
    }

    private class TranslationApi(
        var translationFailures: Int = 0,
        var translation: JSONObject? = null,
        var toggleFailures: Int = 0,
        var enabled: Boolean = true
    ) : MailApi {
        override val demo = false
        val calls = mutableListOf<String>()
        val patchBodies = mutableListOf<JSONObject>()
        override suspend fun request(
            method: String, path: String, body: JSONObject?, idempotencyKey: String?
        ): Any {
            calls += "$method $path"
            return when {
                method == "GET" && path == "/ai/status" -> json(
                    "enabled" to enabled,
                    "features" to json("compose" to true, "summarize" to true)
                )
                path.contains("/translation?") -> {
                    if (method == "GET" && translationFailures > 0) {
                        translationFailures--
                        throw ApiError(503, json("error" to "translation unavailable"))
                    }
                    if (method == "PATCH") {
                        patchBodies += JSONObject(body?.toString() ?: "{}")
                        if (toggleFailures > 0) {
                            toggleFailures--
                            throw ApiError(503, json("error" to "sync unavailable"))
                        }
                        val translated = body?.optBoolean("translated") ?: true
                        json("translation" to json(
                            "translated" to translated,
                            "segments" to (translation?.optJSONArray("segments") ?: JSONArray())
                        ))
                    } else json("translation" to translation)
                }
                else -> error("Unexpected translation request: $method $path")
            }
        }
        override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
    }

    @Test fun messageWithoutTranslatableSegmentsHasNoDeadTranslateButton() {
        val api = TranslationApi()
        lateinit var state: AiTranslationState
        ui.setContent {
            val task = rememberToolTask()
            state = remember {
                AiTranslationState(
                    api, json("id" to "one", "subject" to "(no subject)"),
                    json("text" to "https://example.org/a"), false, task
                )
            }
            LaunchedEffect(state) { state.lookup() }
            MaterialExpressiveTheme { AiTranslationControls(state) }
        }
        ui.waitUntil(10000) { state.permissionsKnown }
        ui.waitForIdle()
        ui.runOnIdle {
            assertFalse(state.requestable)
            assertTrue(state.available)
        }
        ui.onNodeWithText(tr("한국어로 번역")).assertDoesNotExist()
    }

    @Test fun translationLookupFailureRetriesAndRestoresSavedResult() {
        val api = TranslationApi(
            translationFailures = 1,
            translation = json("translated" to true, "segments" to JSONArray().put("안녕"))
        )
        lateinit var state: AiTranslationState
        ui.setContent {
            val task = rememberToolTask()
            state = remember {
                AiTranslationState(
                    api, json("id" to "one", "subject" to "(no subject)"),
                    json("text" to "Hello"), false, task
                )
            }
            LaunchedEffect(state) { state.lookup() }
            MaterialExpressiveTheme { AiTranslationControls(state) }
        }
        ui.waitUntil(10000) { state.loadFailed }
        ui.onNodeWithText(tr("번역을 서버와 동기화하지 못했습니다.")).assertIsDisplayed()
        ui.onNodeWithText(tr("번역 상태 다시 확인")).performClick()
        ui.waitUntil(10000) { state.saved && state.requestable }
        ui.onNodeWithText(tr("원문 보기")).assertIsDisplayed()
        ui.runOnIdle {
            assertTrue(api.calls.count { it.startsWith("GET /mail/messages/one/translation") } >= 2)
            assertEquals("안녕", state.body.str("text"))
        }
    }

    @Test fun savedTranslationStaysViewableWhenAiPermissionIsOff() {
        val api = TranslationApi(
            translation = json("translated" to true, "segments" to JSONArray().put("안녕")),
            enabled = false
        )
        lateinit var state: AiTranslationState
        ui.setContent {
            val task = rememberToolTask()
            state = remember {
                AiTranslationState(
                    api, json("id" to "one", "subject" to "(no subject)"),
                    json("text" to "Hello"), false, task
                )
            }
            LaunchedEffect(state) { state.lookup() }
            MaterialExpressiveTheme { AiTranslationControls(state) }
        }
        ui.waitUntil(10000) { state.saved && state.permissionsKnown }
        ui.onNodeWithText(tr("원문 보기")).assertIsDisplayed()
        ui.onNodeWithText(tr("새 번역을 요청하려면 AI 연결과 사용 권한을 확인하세요.")).assertIsDisplayed()
        ui.onNodeWithText(tr("한국어로 번역")).assertDoesNotExist()
        ui.onNodeWithText(tr("다시 번역")).assertDoesNotExist()
    }

    @Test fun savedTranslationViewToggleRetriesSameChangeAfterSyncFailure() {
        val api = TranslationApi(
            translation = json("translated" to true, "segments" to JSONArray().put("안녕")),
            toggleFailures = 1
        )
        lateinit var state: AiTranslationState
        ui.setContent {
            val task = rememberToolTask()
            state = remember {
                AiTranslationState(
                    api, json("id" to "one", "subject" to "(no subject)"),
                    json("text" to "Hello"), false, task
                )
            }
            LaunchedEffect(state) { state.lookup() }
            MaterialExpressiveTheme { AiTranslationControls(state) }
        }
        ui.waitUntil(10000) { state.saved && state.translated }
        ui.onNodeWithText(tr("원문 보기")).performClick()
        ui.waitUntil(10000) { state.syncFailed }
        ui.onNodeWithText(tr("다시 시도")).assertIsDisplayed().performClick()
        ui.waitUntil(10000) { state.saved && !state.translated && !state.syncFailed }
        ui.onNodeWithText(tr("번역문 보기")).assertIsDisplayed()
        ui.runOnIdle {
            assertEquals(2, api.patchBodies.size)
            assertTrue(api.patchBodies.all { it.optBoolean("translated") == false })
            assertEquals("Hello", state.body.str("text"))
        }
    }

    @Test fun aiSheetMarksCompletedActionWithDot() {
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember {
                Mailbox(StatusApi(), json("id" to "u7"), scope).also {
                    it.prefs.put("aiActions", JSONArray())
                    it.aiHistory.rememberResult(AiRecord("m1", "summarize", "요약", "저장된 결과"))
                }
            }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme {
                AiMessageSheet(
                    mail,
                    json("id" to "m1", "account_id" to "acc", "subject" to "제목"),
                    json("text" to "본문")
                ) {}
            }
        }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("실행 시 메일 본문과 지시문이 AI 제공업체에 전달됩니다. 결과를 확인한 후 사용하세요."))
                .fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("메일 작업")).performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("${tr("요약")} ●").fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText("${tr("요약")} ●")[0].assertIsDisplayed()
    }

    @Test fun messageManagerRequestOpensActionsTabInAiScreen() {
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember {
                Mailbox(StatusApi(), json("id" to "u4"), scope).also { box ->
                    box.prefs.put("aiActions", JSONArray())
                    requestAiActions(box)
                }
            }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { AiScreen(mail, {}) }
        }
        ui.waitUntil(10000) { ui.onAllNodesWithText("작업 추가").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("작업 추가").assertIsDisplayed()
        ui.onNodeWithText("AI에 물어보기").assertDoesNotExist()
    }

    @Test fun pinnedResultsKeepMultipleActionsVisible() {
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember {
                Mailbox(StatusApi(), json("id" to "u5"), scope).also {
                    it.aiHistory.rememberResult(AiRecord("m1", "summarize", "요약", "첫 번째 요약"))
                    it.aiHistory.rememberResult(AiRecord("m1", "translate-ko", "한국어 번역", "번역된 본문"))
                }
            }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme { AssistParityPinnedResults(mail, "m1") }
        }
        ui.waitUntil(5000) { ui.onAllNodesWithText("첫 번째 요약").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("첫 번째 요약").assertIsDisplayed()
        ui.onNodeWithText("번역된 본문").assertIsDisplayed()
    }

    @Test fun resultBoxTogglesExpandedAndCopiesRichHtmlWithSourceText() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ui.setContent {
            MaterialExpressiveTheme {
                AiResultBox(title = "요약", status = "done", text = "**굵게**", onDismiss = {})
            }
        }
        ui.onNodeWithContentDescription("펼치기").performClick()
        ui.onNodeWithContentDescription("접기").assertIsDisplayed()
        ui.onNodeWithContentDescription("복사").performClick()
        ui.waitForIdle()
        val clip = ui.runOnIdle { context.getSystemService(ClipboardManager::class.java).primaryClip }
        assertNotNull(clip)
        assertEquals("**굵게**", clip!!.getItemAt(0).text.toString())
        assertTrue(clip.getItemAt(0).htmlText.orEmpty().contains("<strong>굵게</strong>"))
    }

    @Test fun writingAssistReplyModeStartsWithInstructionAndReplyChip() {
        val message = json(
            "id" to "m1", "account_id" to "acc", "message_id" to "<m@example.org>",
            "thread_id" to "<t@example.org>", "subject" to "Re: Hi",
            "from_name" to "Ana", "from_email" to "ana@example.org"
        )
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember {
                Mailbox(StatusApi(), json("id" to "u6"), scope).also {
                    it.prefs.put("aiActions", JSONArray())
                    it.composing = ComposeSeed(
                        mode = "reply", message = message, body = json("text" to "Hi"),
                        accountId = "acc"
                    )
                }
            }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme {
                WritingAssist(
                    mail = mail, original = "Original", close = {},
                    context = WritingAssistContext(
                        subject = "Re: Hi", senderName = "Me",
                        signatureHtml = "<p>Me</p>", signatureEnabled = true,
                        plaintextEmail = false, replyMessage = message,
                        replyBody = json("text" to "Hi"), replyBodyText = "Hi",
                        startInReply = true
                    )
                ) {}
            }
        }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("답장에 담을 내용 (선택)")).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("답장에 담을 내용 (선택)")).assertIsDisplayed()
        ui.onNodeWithText(tr("AI로 답장")).assertIsDisplayed()
        ui.onNodeWithText(tr("본문에 적용")).assertDoesNotExist()
    }

    @Test fun classifyChoiceIsShownOnlyWhenCategorizationWouldOfferTheBanner() {
        // Use the AI sheet directly with a message the banner cannot classify.
        // A sibling test covers the enabled side.
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember {
                Mailbox(StatusApi(), json("id" to "u2"), scope).also {
                    it.prefs.put("aiActions", JSONArray())
                    it.prefs.put("categorizationEnabled", false)
                }
            }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme {
                AiMessageSheet(
                    mail,
                    json("id" to "m1", "account_id" to "acc", "subject" to "제목"),
                    json("text" to "본문")
                ) {}
            }
        }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("실행 시 메일 본문과 지시문이 AI 제공업체에 전달됩니다. 결과를 확인한 후 사용하세요."))
                .fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("메일 작업")).performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("직접 입력")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("자동 분류")).assertDoesNotExist()
    }

    @Test fun classifyChoiceOpensClassificationPanelWhenAllowed() {
        ui.setContent {
            val scope = rememberCoroutineScope()
            val mail = remember {
                Mailbox(StatusApi(), json("id" to "u3"), scope).also {
                    it.prefs.put("aiActions", JSONArray())
                    it.prefs.put("categorizationEnabled", true)
                }
            }
            DisposableEffect(mail) { onDispose { mail.close() } }
            MaterialExpressiveTheme {
                AiMessageSheet(
                    mail,
                    json("id" to "m1", "account_id" to "acc", "subject" to "제목"),
                    json("text" to "본문")
                ) {}
            }
        }
        ui.waitUntil(10000) {
            ui.onAllNodesWithText(tr("실행 시 메일 본문과 지시문이 AI 제공업체에 전달됩니다. 결과를 확인한 후 사용하세요."))
                .fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(tr("메일 작업")).performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("자동 분류")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("자동 분류")).performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText(tr("AI 분류 적용")).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(tr("AI 분류 적용")).assertIsDisplayed()
    }
}
