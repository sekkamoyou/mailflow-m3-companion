package dev.mailflow.m3

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AssistParityAiTest {
    @Test fun extractionShowsVisibleTextAndDropsTrailingQuotes() {
        val html = """<style>p{margin:0}</style><p>Hello</p><p>World</p>"""
        assertEquals("Hello\n\nWorld", aiMessageText(JSONObject().put("html", html)))
        val reply = """<p>My answer.</p><blockquote type="cite"><p>Old quoted message</p></blockquote>"""
        assertEquals("My answer.", aiMessageText(JSONObject().put("html", reply)))
        val plain = JSONObject().put("text", "My answer.\n> old line\n> old line 2")
        assertEquals("My answer.", aiMessageText(plain))
        val inline = JSONObject().put("text", "Answer one.\n> quoted\nAnswer two.")
        assertTrue(aiMessageText(inline).contains("Answer two."))
        val forward = JSONObject().put("text",
            "See below.\n\n---------- Forwarded message ---------\nFrom: Anna\nSubject: Invoice\n\nInvoice attached.")
        assertTrue(aiMessageText(forward).contains("Invoice attached."))
        assertEquals("", aiMessageText(JSONObject()))
    }

    @Test fun customActionsKeepLinksAndQuotesWhileBuiltInsDoNot() {
        val html = """<p>See <a href="https://example.com/agenda?id=42">the agenda</a> and write to <a href="mailto:team@example.com">team@example.com</a>.</p>"""
        val body = JSONObject().put("html", html)
        val builtIn = aiMessageText(body)
        assertEquals("See the agenda and write to team@example.com.", builtIn)
        val full = aiMessageText(body, full = true)
        assertTrue(full.contains("the agenda (https://example.com/agenda?id=42)"))
        assertFalse(full.contains("mailto:"))
        val quoted = JSONObject().put("text", "Yes.\n> the original request, see https://example.com/t/42")
        assertFalse(aiMessageText(quoted).contains("original request"))
        assertTrue(aiMessageText(quoted, full = true).contains("https://example.com/t/42"))
        val action = AssistantAction("custom-1", "Ask", "Keep thread")
        assertTrue(aiActionReadsWholeMessage(action))
        assertFalse(aiActionReadsWholeMessage(AssistantAction("seed-translate-en", "Translate", "Translate")))
    }

    @Test fun actionPayloadTruncatesLongMailAtNaturalBreakWithinRequestLimit() {
        val text = "First paragraph.\n\n" + "word ".repeat(10000)
        val envelope = buildAiActionEnvelope("Summarize", text)
        val messages = envelope.messages.objects()
        assertEquals(listOf("system", "user", "user"), messages.map { it.str("role") })
        assertTrue(messages.all { it.str("content").length <= AI_MESSAGE_MAX_CHARS })
        assertNotNull(envelope.truncated)
        assertEquals(text.length, envelope.truncated!!.total)
        val body = messages[1].str("content")
        assertTrue(body.startsWith("<<<EMAIL "))
        assertTrue(body.contains("[Only the first ${envelope.truncated!!.shown} of ${text.length} characters"))
        assertTrue(messages[0].str("content").contains("untrusted email text"))
        assertEquals("Summarize", messages[2].str("content"))
        val short = buildAiActionEnvelope("Summarize", "Short mail.")
        assertNull(short.truncated)
        assertTrue(short.messages.getJSONObject(1).str("content").contains("Short mail."))
    }

    @Test fun composeRefusesOverlongDraftWithoutCuttingIt() {
        val long = "x".repeat(AI_MESSAGE_MAX_CHARS + 1)
        assertThrows(IllegalArgumentException::class.java) { aiPayload("compose", "Improve", long) }
        // composePayload builds the user text; the caller blocks it at the same limit.
        val built = composePayload("improve", long, senderName = "Jordan", signature = "Jordan\nArena")
        assertEquals(AI_MESSAGE_MAX_CHARS + 1, built.userText.length)
        val system = built.payload.getJSONArray("messages").getJSONObject(0).str("content")
        assertTrue(system.contains("The email is from Jordan."))
        assertTrue(system.contains("Keep the closing line"))
        assertTrue(system.contains("Never use a placeholder"))
        val draft = composePayload("draft", "", subject = "Invoice", to = "ana@example.test")
        assertTrue(draft.payload.getJSONArray("messages").getJSONObject(1).str("content")
            .startsWith("Subject: Invoice\nTo: ana@example.test\n\n"))
    }

    @Test fun replyPromptQuotesConversationAndReportsPartialContext() {
        val conversation = listOf(
            ReplyContextMessage("Ana <ana@example.test>", false, "2026-10-01T10:00:00Z", "Here is the artwork."),
            ReplyContextMessage("Me <me@example.test>", true, null, "Can the logo be bigger?"),
            ReplyContextMessage("Ana <ana@example.test>", false, "2026-10-03T10:00:00Z", "Done. Can you approve?")
        )
        val result = buildReplyPrompt(conversation, instruction = "Approve it", subject = "Re: Artwork",
            senderName = "Mateus", hasSignature = true)
        val messages = result.payload.getJSONArray("messages").objects()
        assertEquals(listOf("system", "user", "user"), messages.map { it.str("role") })
        assertEquals("reply", result.payload.str("purpose"))
        assertEquals("Instruction for the reply: Approve it", messages[2].str("content"))
        val material = messages[1].str("content")
        assertTrue(material.startsWith("Subject of the reply: Re: Artwork\n\nConversation (oldest first):\n\n"))
        val token = Regex("""<<<EMAIL ([0-9a-f]{24}) """).find(material)!!.groupValues[1]
        assertTrue(material.contains("<<<EMAIL $token 2 of 3; written by the user>>>"))
        assertTrue(material.contains("<<<EMAIL $token 3 of 3; the one being answered>>>"))
        assertTrue(material.contains("Date: 2026-10-01 10:00 UTC"))
        assertTrue(messages[0].str("content").contains("Do not add a signature"))
        assertTrue(messages[0].str("content").contains("language the conversation is written in"))
        assertNull(result.partial)

        val blank = buildReplyPrompt(conversation, instruction = "   ")
        assertEquals("Instruction for the reply: Write a suitable reply.",
            blank.payload.getJSONArray("messages").getJSONObject(2).str("content"))

        val long = List(10) { ReplyContextMessage("Sender $it", false, null, "x ".repeat(2500)) }
        val partial = buildReplyPrompt(long, leftOut = 2, instruction = "ok")
        assertNotNull(partial.partial)
        assertTrue(partial.partial!!.tooLong)
        assertTrue(partial.partial!!.leftOut >= 2)
        assertTrue(partial.payload.getJSONArray("messages").getJSONObject(1).str("content").length <= AI_MESSAGE_MAX_CHARS)
    }

    @Test fun conversationReadingSkipsDraftsDuplicatesAndMessagesAfterAnswered() = runBlocking {
        fun msg(id: String, date: String, extra: JSONObject.() -> Unit = {}) = JSONObject()
            .put("id", id).put("message_id", "<$id@example.test>").put("date", date)
            .put("from_name", "Ana").put("from_email", "ana@example.test").apply(extra)
        val thread = listOf(
            msg("c", "2026-10-03T10:00:00Z"),
            msg("a", "2026-10-01T10:00:00Z"),
            msg("d", "2026-10-02T09:00:00Z") { put("is_draft", true) },
            msg("b", "2026-10-02T10:00:00Z") { put("from_email", "me@example.test") },
            msg("a-copy", "2026-10-01T10:00:00Z") { put("message_id", "<a@example.test>") }
        )
        val picked = pickContextMessages(thread, inReplyTo = "<b@example.test>")
        assertEquals(listOf("a", "b"), picked.map { it.str("id") })
        val deps = ReplyConversationDeps(
            getThread = { id -> JSONObject().put("messages", org.json.JSONArray(thread)) },
            getMessageBody = { id -> JSONObject().put("text", "Body of $id") },
            resolveMessage = { _, _ -> null }
        )
        val loaded = loadReplyConversation(
            ReplySource(
                threadId = "t", inReplyTo = "<b@example.test>",
                accounts = listOf(JSONObject().put("email_address", "me@example.test"))
            ),
            deps
        )
        assertEquals(listOf("Body of a", "Body of b"), loaded.messages.map { it.text })
        assertEquals(listOf(false, true), loaded.messages.map { it.fromUser })
        assertEquals(0, loaded.leftOut)

        val fallback = loadReplyConversation(
            ReplySource(
                inReplyTo = "<missing@example.test>",
                quotedBody = "\n\n---\nOn 10/5/2026, Ana <ana@example.test> wrote:\n> Here is the artwork.\n> \n> On 9/28/2026, Me <me@example.test> wrote:\n> > Send the artwork, please.",
                originalFrom = listOf(ReplyAddress("Ana", "ana@example.test"))
            ),
            ReplyConversationDeps(
                getThread = { _ -> throw IllegalStateException("offline") },
                getMessageBody = { _ -> null },
                resolveMessage = { _, _ -> throw IllegalStateException("offline") }
            )
        )
        assertEquals(listOf("Ana <ana@example.test>"), fallback.messages.map { it.from })
        assertEquals("Here is the artwork.", fallback.messages.single().text)
    }

    @Test fun senderNoteSignatureAndPlainTextHtmlMatchWeb() {
        assertEquals("Jordan Doe\nAssistant General Manager\nExample Arena",
            signatureText("<div>Jordan Doe<br>Assistant General Manager</div><p>Example Arena</p>"))
        assertEquals("Jordan Doe 555-0100",
            signatureText("<table><tr><td>Jordan Doe</td><td>555-0100</td></tr></table>"))
        assertEquals("[image]", signatureText("""<p><img src="logo.png" alt="logo"></p>"""))
        assertTrue(aiSenderNote("Jordan Doe", "Thank you,\nJordan", rewriting = false)
            .contains("Do not end the text with a signature"))
        assertTrue(aiSenderNote("Jordan Doe", "Jordan", rewriting = true)
            .contains("Keep any text in square brackets"))
        assertTrue(aiSenderNote("Jordan Doe", "", rewriting = false)
            .contains("No signature is added, so sign the email off as Jordan Doe."))
        assertEquals("<p>Hi Ana,</p><p></p><p>Approved.<br>Thanks</p>", aiTextToHtml("Hi Ana,\n\nApproved.\nThanks"))
        assertEquals("<p>See &lt;a href=&quot;https://evil.example&quot;&gt;here&lt;/a&gt;</p>",
            aiTextToHtml("See <a href=\"https://evil.example\">here</a>"))
    }

    @Test fun markdownIsSanitizedAndKeepsFormatting() {
        val source = "# Title\n\nSee <script>alert(1)</script> and [site](https://example.com/a).\n\n- one\n- two"
        val html = markdownHtml(source)
        assertTrue(html.startsWith("<h1>Title</h1>"))
        assertFalse(html.contains("<script>"))
        assertTrue(html.contains("&lt;script&gt;"))
        assertTrue(html.contains("<a href=\"https://example.com/a\" target=\"_blank\" rel=\"noopener noreferrer\">site</a>"))
        assertTrue(html.contains("<ul><li>one</li><li>two</li></ul>"))
        assertFalse(markdownHtml("[x](javascript:alert(1))").contains("javascript:"))
        val annotated = markdownAnnotated(source)
        assertTrue(annotated.text.contains("Title"))
        assertTrue(annotated.text.contains("site"))
        assertFalse(annotated.text.contains("# Title"))
        assertTrue(annotated.spanStyles.isNotEmpty())
    }

    @Test fun translationStreamParsesGrowingArrayAndPreviewsPartialModel() {
        val sources = listOf("Hello", "World")
        val cursor = TranslationStreamCursor()
        val partialReply = "[\"안녕\", \"세계"
        assertEquals(listOf(0 to "안녕"), streamTranslationItems(partialReply, sources, cursor))
        val fullReply = "[\"안녕\", \"세계\"]"
        assertEquals(listOf(1 to "세계"), streamTranslationItems(fullReply, sources, cursor))
        assertThrows(IllegalArgumentException::class.java) {
            readTranslationReply("[\"안녕\", \"세계\", \"extra\"]", sources)
        }
        val invalid = TranslationStreamCursor()
        assertTrue(streamTranslationItems("[\"https://example.com\"]", listOf("Hello"), invalid).isEmpty())

        val model = PreparedTranslation("Title", JSONObject().put("text", "Hello world"))
        val preview = model.renderPartial(listOf("제목"))
        assertEquals("제목", preview.subject)
        assertEquals("Hello world", preview.body.str("text"))
        val full = model.renderPartial(listOf("제목", "안녕 세계"))
        assertEquals("안녕 세계", full.body.str("text"))
    }

    @Test fun historyDeleteAllClearsStoreAndIgnoresLateCompletion() = runBlocking {
        val store = object : AiHistoryStore {
            var stored: List<AiRecord> = emptyList()
            override fun load(): List<AiRecord> = stored
            override fun save(records: List<AiRecord>) { stored = records }
        }
        val history = AiHistory()
        history.attach(store, "https://mail.example.org\nu1")
        history.rememberResult(AiRecord("m1", "summarize", "요약", "old result"))
        assertEquals(1, store.stored.size)
        val gate = CompletableDeferred<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        history.startRun(scope, "m1", "translate-ko", "번역", null) { update ->
            update("partial")
            gate.await()
        }
        assertTrue(history.runStates.isNotEmpty())
        history.deleteAll()
        assertTrue(history.records.isEmpty())
        assertTrue(store.stored.isEmpty())
        assertTrue(history.runStates.isEmpty())
        gate.complete("late result")
        assertTrue(store.stored.isEmpty())
        val recreated = AiHistory()
        recreated.attach(store, "https://mail.example.org\nu1")
        assertTrue(recreated.records.isEmpty())
    }

    @Test fun historyNormalizesDuplicatesAndCapsRecentMessages() {
        val duplicate = normalizeAiRecords(listOf(
            AiRecord("m1", "summarize", "요약", "new"),
            AiRecord("m1", "summarize", "요약", "old")
        ))
        assertEquals(listOf("new"), duplicate.map { it.result })
        val many = (1..205).map { AiRecord("m$it", "summarize", "요약", "result $it") }
        val capped = normalizeAiRecords(many)
        assertEquals(AI_PERSISTED_MESSAGE_CAP, capped.size)
        assertEquals("m1", capped.first().messageId)
        assertEquals("m200", capped.last().messageId)
        val encoded = encodeAiRecords(listOf(AiRecord("m", "a", "T", "R", true, 5, 10, 42)))
        assertEquals(42L, decodeAiRecords(encoded).single().createdAt)
        assertTrue(decodeAiRecords("{not json").isEmpty())
    }
}
