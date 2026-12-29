package dev.mailflow.m3

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDateTime

class ComposerTextTest {
    @Test fun highlightAndImageWidthSurviveEditsAndCellPasteIsBounded() {
        val highlighted = MailDocument("Text").toggle(Format.HIGHLIGHT, 0, 4, "#fff59d")
        val image = MailDocument.fromHtml("""<img src="https://example.org/mail.png" width="320">""")
        val html = highlighted.replace(4, 4, image).toHtml()
        assertTrue(html.contains("background-color:#fff59d"))
        assertTrue(html.contains("""width="320""""))
        val parsed = MailDocument.fromHtml(html)
        assertEquals(320, parsed.marks.single { it.kind == Format.IMAGE }.imageWidth)
        assertEquals("#fff59d", parsed.marks.single { it.kind == Format.HIGHLIGHT }.value)
        assertEquals(listOf(listOf("a", "b"), listOf("c", "")), clipboardTable("a\tb\r\nc\t\n"))
        assertNull(clipboardTable("many\t".repeat(12)))
        assertNull(clipboardTable("one\n".repeat(12)))
    }

    private val choices = senders(listOf(json("id" to "a", "email_address" to "owner@example.org")))
    private val original = json("id" to "m", "folder" to "INBOX", "account_id" to "a",
        "subject" to "계획", "from_email" to "other@example.org", "message_id" to "<m@example.org>")

    @Test fun undoAfterEditingScheduleUsesCommittedVersionToken() = runBlocking {
        val session = ComposerSession(ComposeSeed().initialForm(choices, JSONArray()))
        var token = ""
        val api = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                assertEquals("POST /mail/scheduled/m/send-now/undo", "$method $path")
                token = checkNotNull(body).getString("undoToken")
                return json("status" to "paused")
            }
            override suspend fun download(path: String, output: OutputStream) = error("unused")
        }
        val result = json("status" to "scheduled", "undoUntil" to Instant.now().plusSeconds(10).toString(),
            "undoToken" to "committed")
        val send = async { session.finishScheduledEdit(api, original, result) }
        yield()
        assertTrue(session.undoRemaining > 0)
        session.undo()
        send.await()
        assertEquals("committed", token)
        assertTrue("취소" in session.completed)
        assertEquals(0, session.undoRemaining)
    }

    @Test fun typingAdjacentBoldWordsKeepsFormattingAndEscapesUserText() {
        var body = MailDocument("문자").toggle(Format.BOLD, 0, 2)
        body = body.typed("문자 ", 2, null).typed("문자 & <사진>", 3, null)
        assertEquals(1, body.marks.size)
        assertEquals("<strong>문자 &amp; &lt;사진&gt;</strong>", body.toHtml())
        body = body.toggle(Format.BOLD, 3, 4)
        assertTrue(body.toHtml().contains("</strong>&amp;<strong>"))
        assertTrue(body.typed("문자", 2, null).marks.all { it.end <= 2 })
    }

    @Test fun mixedStylesAndListsSurviveRoundTrip() {
        val base = MailDocument("alpha\nbeta").toggle(Format.ITALIC, 0, 5).toggle(Format.UNDERLINE, 6, 10)
        val ordered = base.list(0, 10, ordered = true)
        assertEquals("1. alpha\n2. beta", ordered.text)
        assertEquals("<ol><li><em>alpha</em></li><li><u>beta</u></li></ol>", ordered.toHtml())
        val reopened = MailDocument.fromHtml(ordered.toHtml())
        assertEquals(ordered.text, reopened.text)
        assertTrue(reopened.marks.any { it.kind == Format.ITALIC })
        assertEquals(base.text, reopened.list(0, reopened.text.length, ordered = true).text)
        assertTrue(base.list(0, base.text.length, ordered = false).toHtml().startsWith("<ul>"))
    }

    @Test fun quotedReplyKeepsThreadAndHtmlSeparateFromNewAnswer() {
        val seed = ComposeSeed("reply", original, json("text" to "Initial", "html" to "<b>Initial</b>"),
            text = "답장입니다.")
        val form = seed.initialForm(choices, JSONArray())
        val data = form.payload(seed, save = true)
        assertEquals("답장입니다.", data.str("body"))
        assertTrue(data.str("quotedBody").contains("> Initial"))
        assertTrue(data.str("quotedBodyHtml").contains("<b>Initial</b>"))
        assertEquals("<m@example.org>", data.str("inReplyTo"))
        val sent = form.payload(seed, save = false, savedCopy = json("uid" to 45, "folder" to "Drafts", "account_id" to "a"))
        assertEquals(45L, sent.getJSONObject("draft").getLong("uid"))
        assertEquals("<m@example.org>", sent.str("inReplyTo"))
    }

    @Test fun linksAndImagesCannotImportScriptsOrInvisibleText() {
        val doc = MailDocument.fromHtml("""<style>.hidden</style><p hidden>secret</p><div style="display: none">tracker</div>
            <script>bad()</script><a href="file:///etc/passwd">내용</a>
            <a href="https://example.org">안녕하세요</a><img src="javascript:open()" onerror="bad()">""")
        val html = doc.toHtml()
        listOf("bad()", "script", "file:", "javascript:", "onerror", ".hidden", "secret", "tracker").forEach {
            assertFalse(it, html.contains(it))
            assertFalse(it, doc.text.contains(it))
        }
        assertTrue(html.contains("https://example.org"))
        assertTrue(doc.text.contains("안녕하세요"))
        assertFalse(safeMailLink("https://a@example.org"))
        assertFalse(safeMailLink("mailto:user@example.com?bcc=evil@example.com"))
    }

    @Test fun richDraftRoundTripsOriginalStructureAndInlineImageOnlyOnce() {
        val url = "/api/mail/messages/00000000-0000-0000-0000-000000000000/image?u=https%3A%2F%2Fexample.org%2Fp.png&amp;w=50"
        val html = """<table><tr><td>일정</td></tr></table><img src="$url"><img src="data:image/png;base64,YWJj">"""
        val seed = ComposeSeed("draft", original.put("uid", 7).put("folder", "Drafts")
            .put("from_email", "owner@example.org").put("has_attachments", true),
            json("text" to "plain fallback", "html" to html,
                "attachments" to JSONArray().put(json("part" to "2.1", "shownInline" to true))))
        val form = seed.initialForm(choices, JSONArray())
        assertTrue(form.files.isEmpty())
        val data = form.payload(seed, save = true)
        assertTrue(data.getBoolean("bodyIsHtml"))
        assertTrue(data.str("body").contains("<table>"))
        assertTrue(data.str("body").contains("https://example.org/p.png"))
        assertTrue(data.str("body").contains("data:image/png;base64,YWJj"))
        assertFalse(data.str("body").contains("/api/mail"))
        val edited = form.document.replace(0, 0, MailDocument("Hello "))
        assertTrue(edited.simplified)
        assertTrue(edited.toHtml().contains("data:image/png;base64,YWJj"))
    }

    @Test fun templateContactSubstitutionOnlyTouchesTextNodes() {
        val item = json("name" to "sample", "subject" to "{{contact.givenName}} · {{date.month}}",
            "body" to """<p>{{contact.fullName}}</p><a href="https://example.org/">링크</a>""")
        val contact = json("first_name" to "Jin\nLee", "display_name" to "민 <img src=x> & 진")
        val snippet = fillSnippet(item, contact, LocalDateTime.of(2026, 2, 3, 4, 5))
        assertEquals("Jin Lee · 2월", snippet.subject)
        assertFalse(snippet.content.toHtml().contains("<img"))
        assertTrue(snippet.content.text.contains("민 <img src=x> & 진"))
        assertTrue(snippet.content.toHtml().contains("https://example.org/"))
    }

    @Test fun draftSignatureIsLiftedOnceAndQuoteSignaturesAreNeverExtracted() {
        val raw = """<p>Hello</p><div data-mailflow-signature="1"><div>서명</div></div><blockquote>원문</blockquote>"""
        val seed = ComposeSeed("draft", original.put("uid", 17).put("folder", "Drafts").put("from_email", "owner@example.org"),
            json("html" to raw))
        val form = seed.initialForm(choices, JSONArray())
        assertTrue(form.signature)
        val data = form.payload(seed, true)
        assertFalse(data.str("body").contains("서명"))
        assertTrue(data.str("body").contains("원문"))
        assertTrue(data.str("editedSignature").contains("서명"))
        assertNull(separateSignature("<blockquote>$raw</blockquote>").second)
        assertNull(separateSignature(raw + raw).second)
    }

    @Test fun sourceAllowsTextStylesOnlyAndKeepsAnInsertedTableIntact() {
        val doc = MailDocument.fromHtml("""<span style="font-size:16px;color:#663399;background:url(https://sample.invalid/a)">한글</span>""")
        assertFalse(doc.toHtml().contains("url("))
        assertTrue(doc.marks.any { it.kind == Format.SIZE && it.value == "16px" })
        val table = MailDocument.fromHtml("<table><tr><td>항목</td><td>금액</td></tr></table>")
        val updated = doc.replace(2, 2, table).toggle(Format.ALIGN, 0, 2, "center")
        assertTrue(updated.toHtml().contains("text-align:center"))
        assertTrue(updated.toHtml().contains("<td>금액</td>"))
        assertTrue(updated.toHtml().contains("color:#663399"))
    }

    @Test fun autosaveBoundsAndConcurrentGuardsFollowTheWebPreferences() {
        val state = ComposerSession(ComposeSeed().initialForm(choices, JSONArray()))
        state.edit(state.form.copy(subject = "Scheduled"))
        val base = 1000L
        state.lastSaveAt = base
        state.lastEditAt = base + 11_000_000_000L
        assertFalse(state.autosaveDue(base + 14_000_000_000L))
        assertFalse(state.autosaveDue(base + 15_000_000_000L))
        assertTrue(state.autosaveDue(base + 16_000_000_000L))
        state.lastEditAt = base + 29_000_000_000L
        assertTrue(state.autosaveDue(base + 30_000_000_000L))
        state.busy = true
        assertFalse(state.autosaveDue(base + 30_000_000_000L))
        state.busy = false
        state.autosaving = true
        assertFalse(state.autosaveDue(base + 30_000_000_000L))
        state.autosaving = false
        state.uncertainSave = true
        assertFalse(state.autosaveDue(base + 30_000_000_000L))
    }

    @Test fun scheduledEditKeepsIdentityAttachmentsAndChecksConfirmation() {
        val row = json("accountId" to "a", "id" to "sched", "editToken" to "edit", "version" to 3,
            "statusBefore" to "uncertain", "summary" to json("attachmentCount" to 1),
            "attachments" to JSONArray().put(json("filename" to "logo.png", "index" to 1, "contentType" to "image/png")),
            "spec" to json("to" to JSONArray().put("recipient@example.org"), "bodyIsHtml" to true,
                "body" to "<p><b>안녕하세요</b></p>", "inReplyTo" to "<source>"))
        val form = scheduledForm(row, choices)
        assertEquals(1, form.files.single().scheduledIndex)
        assertEquals("안녕하세요", form.text)
        assertEquals("recipient@example.org", form.to)
        val payload = form.payload(ComposeSeed(mode = "scheduled", message = row), false)
        assertThrows(IllegalArgumentException::class.java) { editedSchedulePayload(row, payload, null, confirmed = false) }
        val data = editedSchedulePayload(row, payload, Instant.now().plusSeconds(3600), confirmed = true)
        assertEquals("edit", data.str("editToken"))
        assertEquals(3, data.getInt("version"))
        assertTrue(data.getBoolean("confirm"))
        assertEquals("<source>", data.str("inReplyTo"))
        assertFalse(data.has("sendNow"))
        assertThrows(IllegalArgumentException::class.java) { scheduledForm(row.put("attachments", JSONArray()), choices) }
    }

    @Test fun replyDraftLookupVerifiesCompleteAttachmentsAndAccountScope() = runBlocking {
        var requested = ""
        val draft = json("id" to "draft", "attachments_complete" to true, "account_id" to "a")
        val api = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                requested = "$method $path"
                return json("draft" to draft, "body" to json("text" to "saved"))
            }
            override suspend fun download(path: String, output: OutputStream) = error("unexpected")
        }
        val found = openReplyDraft(api, original)
        assertEquals("GET /mail/messages/m/reply-draft?open=true&threaded=false&accountId=a", requested)
        assertEquals("draft", found?.mode)
        assertEquals("saved", found?.body?.str("text"))
        draft.put("attachments_complete", false)
        assertTrue(runCatching { openReplyDraft(api, original) }.isFailure)
    }
}
