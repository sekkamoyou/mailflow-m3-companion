package dev.mailflow.m3

import androidx.compose.ui.text.LinkAnnotation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream

class A5AIParityTest {
    @Test fun pinnedRegenerationBuildsWebEquivalentRequests() {
        val prefs = json("aiActions" to JSONArray()
            .put(AssistantAction("seed-translate-en", "영어로 번역", "영문 지시").jsonValue())
            .put(AssistantAction("c1", "질문", "인용문까지 읽고 답하세요").jsonValue()))
        val body = json(
            "html" to "<p>See <a href=\"https://example.com/agenda\">the agenda</a>.</p>" +
                "<blockquote type=\"cite\"><p>Old quoted turn https://example.com/old</p></blockquote>"
        )

        val summary = storedAiActionRequest(prefs, "summarize", "제목", body)!!
        assertEquals("summarize", summary.actionId)
        assertEquals("summarize", summary.purpose)
        assertEquals(summarizePromptForLocale(AppLanguage.code), summary.prompt)
        assertEquals("See the agenda.", summary.original)
        assertTrue(summary.title.startsWith(tr("요약")))

        val frenchName = translationLanguages.getValue("fr")
        val translated = storedAiActionRequest(prefs, "translate-fr", "제목", body)!!
        assertEquals("translate-fr", translated.actionId)
        assertEquals("translate", translated.purpose)
        assertEquals("See the agenda.", translated.original)
        assertEquals(tr("메일을 {1}로 번역하고 번역문만 출력하세요.", frenchName), translated.prompt)

        val seeded = storedAiActionRequest(prefs, "custom-seed-translate-en", "제목", body)!!
        assertEquals("See the agenda.", seeded.original)

        val custom = storedAiActionRequest(prefs, "custom-c1", "제목", body)!!
        assertEquals("action", custom.purpose)
        assertEquals("인용문까지 읽고 답하세요", custom.prompt)
        assertTrue(custom.original.contains("Old quoted turn"))
        assertTrue(custom.original.contains("the agenda (https://example.com/agenda)"))

        val direct = storedAiActionRequest(prefs, "action", "제목", body, "  핵심만  ")!!
        assertEquals("action", direct.actionId)
        assertEquals("핵심만", direct.prompt)
        assertEquals(body.let { aiMessageText(it, full = true, subject = "제목") }, direct.original)
        assertNull(storedAiActionRequest(prefs, "action", "제목", body, "  "))

        assertTrue(aiPinnedActionAvailable(prefs, "summarize"))
        assertTrue(aiPinnedActionAvailable(prefs, "translate-ja"))
        assertTrue(aiPinnedActionAvailable(prefs, "action"))
        assertTrue(aiPinnedActionAvailable(prefs, "custom-c1"))
        assertFalse(aiPinnedActionAvailable(prefs, "custom-deleted"))
        assertFalse(aiPinnedActionAvailable(prefs, "classify"))
    }

    @Test fun historyPersistsInstructionsAndRejectsBlankResponses() {
        val encoded = encodeAiRecords(listOf(
            AiRecord("m", "action", "T", "R", true, 5, 10, 42, "direct prompt")
        ))
        assertEquals("direct prompt", decodeAiRecords(encoded).single().instruction)

        val blank = AiHistory()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        blank.startRun(scope, "m1", "summarize", "요약") { "" }
        assertTrue(blank.records.isEmpty())
        val failed = blank.runStates[keyOf("m1", "summarize")]!!
        assertTrue(failed.failed)
        assertEquals(tr("빈 응답을 받았습니다."), failed.error)

        val ok = AiHistory()
        ok.startRun(scope, "m1", "action", "직접 입력", instruction = "지시 유지") { "답변" }
        val record = ok.records.single()
        assertEquals("답변", record.result)
        assertEquals("지시 유지", record.instruction)
        assertTrue(ok.runStates.isEmpty())
    }

    @Test fun runRegistryStreamsPartialAndDismissCancelsWithoutSaving() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val history = AiHistory()
        val gate = CompletableDeferred<String>()
        history.startRun(scope, "m1", "summarize", "요약") { update ->
            update("partial")
            gate.await()
        }
        val key = keyOf("m1", "summarize")
        assertEquals("partial", history.runStates[key]?.text)
        assertTrue(history.runStates[key]?.loading == true)
        assertTrue(history.records.isEmpty())
        history.dismissResult("m1", "summarize")
        assertNull(history.runStates[key])
        gate.complete("late")
        assertTrue(history.records.isEmpty())

        val completed = AiHistory()
        val gate2 = CompletableDeferred<String>()
        completed.startRun(scope, "m2", "summarize", "요약") { update ->
            update("first")
            gate2.await()
        }
        assertEquals("first", completed.runStates[keyOf("m2", "summarize")]?.text)
        gate2.complete("final")
        assertEquals("final", completed.records.single().result)
        assertTrue(completed.runStates.isEmpty())
        completed.dismissResult("m2", "summarize")
        assertNull(completed.find("m2", "summarize"))
    }

    @Test fun replySenderInfoSelectsDeliveredAliasAndVisibleSignature() {
        val account = json(
            "id" to "acc", "email_address" to "main@example.org", "sender_name" to "Main Sender",
            "signature" to "<p>Main signature</p>", "signature_enabled" to true,
            "aliases" to JSONArray()
                .put(json("id" to "a1", "email" to "team@example.org", "name" to "Team",
                    "signature" to "<p>Team signature</p>"))
                .put(json("id" to "a2", "email" to "other@example.org", "name" to "Other"))
        )
        val message = json(
            "account_id" to "acc", "from_email" to "client@example.org",
            "to_addresses" to JSONArray().put(json("email" to "main@example.org")),
            "delivery_addresses" to JSONArray().put("Team <team@example.org>")
        )
        val byDelivery = replySenderInfo(listOf(account), message)
        assertEquals("Team", byDelivery.name)
        assertEquals("<p>Team signature</p>", byDelivery.signatureHtml)
        assertTrue(replyHasSignature(byDelivery.signatureHtml, byDelivery.signatureEnabled))

        val byFrom = replySenderInfo(listOf(account), json(
            "account_id" to "acc", "from_email" to "Other <other@example.org>",
            "to_addresses" to JSONArray().put(json("email" to "client@example.org"))
        ))
        assertEquals("Other", byFrom.name)
        assertEquals("<p>Main signature</p>", byFrom.signatureHtml)

        val fallback = replySenderInfo(listOf(account), json(
            "account_id" to "acc", "from_email" to "client@example.org",
            "to_addresses" to JSONArray().put(json("email" to "team@example.org"))
        ))
        assertEquals("Team", fallback.name)

        assertFalse(replyHasSignature("<p><img src=\"logo.png\"></p>", true))
        assertFalse(replyHasSignature("<p>Signature</p>", false))
    }

    @Test fun replyDraftSeedAppliesAnswerAndFollowsReplyDefault() {
        val row = json("id" to "m1", "account_id" to "acc", "subject" to "Re: Hi")
        val body = json("text" to "Original")
        val seed = aiReplyComposeSeed(json("replyDefault" to "replyAll"), row, body, "Draft body")
        assertEquals("replyAll", seed.mode)
        assertEquals("Draft body", seed.text)
        assertEquals("m1", seed.message?.id)
        assertEquals("acc", seed.accountId)
        assertSame(body, seed.body)
        assertEquals("reply", aiReplyComposeSeed(json(), row, body, "Draft").mode)
    }

    @Test fun builtInActionsSeedOnceAndKeepExplicitEmptyList() {
        val bodies = mutableListOf<JSONObject>()
        val api = object : MailApi {
            override val demo = false
            override suspend fun request(
                method: String, path: String, body: JSONObject?, idempotencyKey: String?
            ): Any {
                if (method == "PATCH" && path == "/auth/preferences") {
                    bodies += JSONObject(body?.toString() ?: "{}")
                    return body ?: JSONObject()
                }
                error("Unexpected request $method $path")
            }
            override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val mail = Mailbox(api, json("id" to "u"), scope)
        mail.prefs.put("language", "ko")
        ensureAssistantActions(mail)
        assertEquals(1, bodies.size)
        val seeded = mail.prefs.getJSONArray("aiActions").objects()
        assertEquals(DEFAULT_AI_ACTION_IDS, seeded.map { it.str("id") })
        ensureAssistantActions(mail)
        assertEquals(1, bodies.size)

        val explicitEmpty = Mailbox(api, json("id" to "u2"), scope)
        explicitEmpty.prefs.put("aiActions", JSONArray())
        ensureAssistantActions(explicitEmpty)
        assertEquals(1, bodies.size)
        assertEquals(0, explicitEmpty.prefs.getJSONArray("aiActions").length())
        mail.close()
        explicitEmpty.close()

        val demo = Mailbox(object : MailApi {
            override val demo = true
            override suspend fun request(
                method: String, path: String, body: JSONObject?, idempotencyKey: String?
            ): Any = error("Unexpected request")
            override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
        }, json("id" to "demo"), scope)
        demo.prefs.put("language", "ko")
        ensureAssistantActions(demo)
        assertEquals(1, bodies.size)
        demo.close()
    }

    @Test fun composePromptsAndSummaryLocaleMatchWeb() {
        val draft = composeActionPrompt("draft", "", "Invoice", "ana@example.test")!!
        assertEquals(
            "You are a professional email writing assistant. Write a complete, well-structured email based on the provided subject and recipient context. Return only the email body text. Use plain text with no markdown or HTML. Use double newlines between paragraphs.",
            draft.system
        )
        assertEquals("Subject: Invoice\nTo: ana@example.test\n\nWrite a complete professional email.", draft.user)
        assertTrue(composeActionPrompt("improve", "Hi", "", "")!!.system.contains("clarity, tone, and professionalism"))
        assertTrue(composeActionPrompt("shorten", "Hi", "", "")!!.system.contains("preserving all key information"))
        assertTrue(composeActionPrompt("grammar", "Hi", "", "")!!.system.contains("Fix the grammar, spelling, and punctuation"))
        assertNull(composeActionPrompt("unknown", "Hi", "", ""))

        assertTrue(summarizePromptForLocale("ko").endsWith("Respond in Korean."))
        assertTrue(summarizePromptForLocale("zhCN").endsWith("Respond in Simplified Chinese."))
        assertTrue(summarizePromptForLocale("ptBR").endsWith("Respond in Brazilian Portuguese."))
        assertFalse(summarizePromptForLocale("en").contains("Respond in"))
        assertFalse(summarizePromptForLocale("unknown").contains("Respond in"))
    }

    @Test fun aiRefusalCodesMapToLocalizedReasons() {
        assertEquals(
            tr("관리자가 이 계정에서 AI를 사용할 수 없도록 설정했습니다."),
            aiErrorMessage(ApiError(403, json("code" to "ai_user_disabled")))
        )
        assertEquals(
            tr("관리자가 메일 요약 및 AI 액션을 껐습니다."),
            aiErrorMessage(ApiError(403, json("code" to "ai_feature_disabled", "feature" to "summarize")))
        )
        assertEquals(
            tr("관리자가 AI 작성 도우미를 껐습니다."),
            aiErrorMessage(ApiError(403, json("code" to "ai_feature_disabled", "feature" to "compose")))
        )
        assertEquals(
            tr("서버와의 연결이 끊어졌습니다. 작업 결과를 확인하세요."),
            aiErrorMessage(java.io.IOException("boom"))
        )
    }

    @Test fun markdownBareLinksAreSafeClickableAndTrimPunctuation() {
        val source = "Visit https://example.com/a. Or [site](https://example.com/b)."
        val html = markdownHtml(source)
        assertTrue(html.contains("<a href=\"https://example.com/a\""))
        assertTrue(html.contains("<a href=\"https://example.com/b\""))
        assertFalse(html.contains("https://example.com/a.</a>"))
        assertFalse(markdownHtml("[x](javascript:alert(1))").contains("javascript:"))

        val annotated = markdownAnnotated(source)
        val links = annotated.getLinkAnnotations(0, annotated.length)
        assertEquals(2, links.size)
        assertTrue(links.all { it.item is LinkAnnotation.Url })
    }

    @Test fun markdownHandlesPracticalGfmEscapesEmailsAndTaskLists() {
        val combined = markdownHtml("***both*** and ~~gone~~ and `code`")
        assertTrue(combined.contains("<strong>both</strong>") || combined.contains("<em><strong>both</strong></em>"))
        assertTrue(combined.contains("<del>gone</del>"))
        assertTrue(combined.contains("<code>code</code>"))

        val escaped = markdownHtml("\\*literal\\* and \\_no\\_")
        assertFalse(escaped.contains("<em>"))
        assertTrue(escaped.contains("*literal*"))
        assertTrue(escaped.contains("_no_"))

        val emailHtml = markdownHtml("Mail <ana@example.org> or bob@example.org")
        assertTrue(emailHtml.contains("<a href=\"mailto:ana@example.org\""))
        assertTrue(emailHtml.contains("<a href=\"mailto:bob@example.org\""))
        val annotatedEmail = markdownAnnotated("Mail <ana@example.org>")
        assertEquals(1, annotatedEmail.getLinkAnnotations(0, annotatedEmail.length).size)

        val tasks = markdownHtml("- [x] done\n- [ ] todo\n- plain")
        assertTrue(tasks.contains("<li>☑ done</li>"))
        assertTrue(tasks.contains("<li>☐ todo</li>"))
        assertTrue(tasks.contains("<li>plain</li>"))
        val taskText = markdownAnnotated("- [x] done\n- [ ] todo").text
        assertTrue(taskText.contains("☑ done"))
        assertTrue(taskText.contains("☐ todo"))
    }

    @Test fun defaultActionsUseWebStableIdsAndMessageManagerOpensAiPage() {
        val defaults = defaultAssistantActions()
        assertEquals(DEFAULT_AI_ACTION_IDS, defaults.map { it.id })
        assertEquals(listOf("seed-translate-en", "seed-action-items", "seed-reformat"), defaults.map { it.id })
        assertTrue(defaults.all { it.label.isNotBlank() && it.prompt.isNotBlank() })
        assertEquals(3, assistantActions(json("aiActions" to JSONArray(defaults.map { it.jsonValue() }))).size)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val api = object : MailApi {
            override val demo = false
            override suspend fun request(
                method: String, path: String, body: JSONObject?, idempotencyKey: String?
            ): Any = error("Unexpected request")
            override suspend fun download(path: String, output: OutputStream) = error("Unexpected download")
        }
        val mail = Mailbox(api, json("id" to "u"), scope)
        assertEquals(Page.MAIL, mail.page)
        requestAiActions(mail)
        assertEquals(Page.AI, mail.page)
        mail.close()
    }

    @Test fun messageSheetChoicesFollowClassificationAndReplyGates() {
        val custom = listOf(AssistantAction("a1", "작업", "지시"))
        assertEquals(
            listOf("summarize", "translate", "action", "custom-a1"),
            aiMessageSheetChoiceIds(canClassify = false, replyAllowed = false, custom = custom)
        )
        assertEquals(
            listOf("summarize", "translate", "reply", "classify", "action", "custom-a1"),
            aiMessageSheetChoiceIds(canClassify = true, replyAllowed = true, custom = custom)
        )
    }
}
