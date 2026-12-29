package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class A5COComposeTest {
    private val account = json("id" to "a", "email_address" to "me@example.org", "signature" to "<p>Sign</p>")
    private val options = senders(listOf(account))

    @Test fun aiSuggestionConvertsToWebParagraphHtmlAndEscapesMarkup() {
        assertEquals("<p>Hi Ana,</p><p></p><p>Approved.<br>Thanks</p>",
            aiTextToHtml("Hi Ana,\n\nApproved.\nThanks"))
        assertEquals("<p>One.</p><p></p><p>Two.</p><p></p><p>Three.</p><p></p><p>Four.</p>",
            aiTextToHtml("One.\n  \nTwo.\r\n\r\nThree.\n\n\n\nFour."))
        assertEquals("<p></p>", aiTextToHtml(""))
        assertEquals("<p></p>", aiTextToHtml(null))
        assertEquals("<p>Pay at &lt;a href=&quot;https://evil.example&quot;&gt;the portal&lt;/a&gt;.</p>",
            aiTextToHtml("Pay at <a href=\"https://evil.example\">the portal</a>."))

        val rich = applyAiResult("Hi Ana,\n\nApproved.\nThanks", plaintext = false)
        assertEquals("Hi Ana,\nApproved.\nThanks", rich.text)
        assertEquals("<p>Hi Ana,</p><p></p><p>Approved.<br>Thanks</p>", rich.toHtml())
        assertTrue(rich.rich)
        val noLink = applyAiResult("Pay at <a href=\"https://evil.example\">the portal</a>.", plaintext = false)
        assertTrue(noLink.marks.none { it.kind == Format.LINK })
        assertEquals("Pay at <a href=\"https://evil.example\">the portal</a>.", noLink.text)

        // Plain-text compose keeps the existing plain document and its loss of paragraph markup.
        val plain = applyAiResult("Hi Ana,\n\nApproved.", plaintext = true)
        assertEquals("Hi Ana,\n\nApproved.", plain.text)
        assertNull(plain.source)
        assertFalse(plain.toHtml().contains("<p>"))
    }

    @Test fun plainTextDraftLoadsAsParagraphHtmlInRichModeAndStaysPlainInPlainMode() {
        val draft = json("id" to "d", "account_id" to "a", "uid" to 9, "folder" to "Drafts")
        val body = json("text" to "Hi Bob,\n\nFirst line\nSecond line")
        val rich = ComposeSeed("draft", draft, body).initialForm(options, JSONArray())
        assertEquals("Hi Bob,\nFirst line\nSecond line", rich.document.text)
        assertEquals("<p>Hi Bob,</p><p></p><p>First line<br>Second line</p>", rich.document.toHtml())
        assertTrue(rich.document.rich)
        val sentRich = rich.copy(to = "bob@example.org").payload(ComposeSeed("draft", draft, body), save = false)
        assertTrue(sentRich.getBoolean("bodyIsHtml"))
        assertTrue(sentRich.str("body").contains("<br>"))

        val plain = ComposeSeed("draft", draft, body).initialForm(options, JSONArray(), plaintext = true)
        assertEquals("Hi Bob,\n\nFirst line\nSecond line", plain.document.text)
        assertNull(plain.document.source)
        val sentPlain = plain.copy(to = "bob@example.org").payload(ComposeSeed("draft", draft, body), save = false, plaintext = true)
        assertFalse(sentPlain.getBoolean("bodyIsHtml"))
        assertEquals("Hi Bob,\n\nFirst line\nSecond line", sentPlain.str("body"))
    }

    @Test fun tablePresetsCreateHeaderTablesAndReplaceOnlyTheSelection() {
        for ((rows, columns) in COMPOSE_TABLE_PRESETS) {
            val html = newTableMarkup(rows, columns)
            val table = composeDom(html).selectFirst("table")
            assertNotNull(table)
            assertEquals(rows, table!!.select("tr").size)
            assertEquals((rows - 1) * columns, table.select("td").size)
            assertEquals(columns, table.select("tbody tr:first-child th").size)
            assertEquals(columns, table.select("tbody tr:nth-child(2) td").size)
        }
        val clamped = composeDom(newTableMarkup(1000, 1000)).selectFirst("table")
        assertEquals(ComposerTable.MAX_ROWS, clamped!!.select("tr").size)

        val cursor = ComposeCursor()
        val base = MailDocument("Before AFTER")
        cursor.selection = androidx.compose.ui.text.TextRange(7, 12)
        cursor.record(base)
        val inserted = cursor.insert(base, MailDocument("▦", listOf(Mark(0, 1, Format.TABLE, newTableMarkup(3, 3)))))
        assertEquals("Before ▦", inserted.text)
        assertEquals(8, cursor.selection.start)
        val html = inserted.toHtml()
        assertTrue(html.contains("Before"))
        assertTrue(html.contains("<table"))
        assertFalse(html.contains("AFTER"))
    }

    @Test fun plainTextSendDropsHtmlBodyQuotedHtmlAndSignatureMarkup() {
        val original = json("id" to "m", "folder" to "INBOX", "account_id" to "a",
            "subject" to "Hi", "from_email" to "other@example.org", "message_id" to "<m@example.org>")
        val seed = ComposeSeed("reply", original,
            json("text" to "Original", "html" to "<p><b>Original</b></p>"), text = "<b>Rich</b> reply")
        val form = seed.initialForm(options, JSONArray()).copy(
            subject = "Re: Hi",
            document = MailDocument.fromHtml("<p><strong>Rich</strong> reply</p>"),
            editedSignature = "<p><b>Sign</b></p>"
        )
        val rich = form.payload(seed, save = false)
        assertTrue(rich.getBoolean("bodyIsHtml"))
        assertTrue(rich.str("body").contains("<strong>Rich</strong>"))
        assertTrue(rich.has("quotedBodyHtml"))

        val plain = form.payload(seed, save = false, plaintext = true)
        assertFalse(plain.getBoolean("bodyIsHtml"))
        assertEquals("Rich reply", plain.str("body"))
        assertFalse(plain.str("body").contains("<strong>"))
        assertTrue(plain.str("quotedBody").isNotBlank())
        assertFalse(plain.has("quotedBodyHtml"))
        assertEquals("Sign", plain.str("editedSignature"))
        assertFalse(plain.str("editedSignature").contains("<"))
    }

    @Test fun failedAutosaveRemainsDueForRetryUntilSuccess() {
        val form = ComposeSeed().initialForm(options, JSONArray())
        val session = ComposerSession(form)
        session.edit(form.copy(subject = "Draft"))
        val base = 1_000_000_000L
        session.lastSaveAt = base
        session.lastEditAt = base
        val due = base + 16_000_000_000L
        assertTrue(session.autosaveDue(due))
        session.noteAutosaveFailure("자동 저장 실패 · offline")
        assertEquals("자동 저장 실패 · offline", session.autosaveError)
        assertEquals(base, session.lastSaveAt)
        assertTrue("a failed autosave must stay retryable", session.autosaveDue(due + 1_000_000_000L))
        session.noteAutosaveSuccess(due)
        assertEquals("", session.autosaveError)
        assertEquals(due, session.lastSaveAt)
        assertFalse(session.autosaveDue(due + 5_000_000_000L))
        session.discarding = true
        assertFalse(session.autosaveDue(due + 60_000_000_000L))
        assertFalse(session.canAutosaveNow(ComposeSeed(), dialogOpen = false, now = due + 60_000_000_000L))
    }

    @Test fun sentCopyFailureNeverOffersViewAndPartialDeliveryStaysVisible() {
        val session = ComposerSession(ComposeSeed().initialForm(options, JSONArray()))
        session.recordResult(json("ok" to true, "messageId" to "<m@x>", "sentFolder" to "Sent",
            "sentCopySaved" to false, "rejected" to JSONArray().put("no@example.org")), save = false, demo = false)
        assertTrue(session.deliveryWarning.contains("no@example.org"))
        assertTrue(session.deliveryWarning.contains("보낸편지함"))
        assertFalse(sentCopyOpenable(json("messageId" to "<m@x>", "sentFolder" to "Sent", "sentCopySaved" to false)))
        assertTrue(sentCopyOpenable(json("messageId" to "<m@x>", "sentFolder" to "Sent")))
        assertFalse(sentCopyOpenable(json("messageId" to "", "sentFolder" to "Sent")))
        assertFalse(sentCopyOpenable(null))
    }

    @Test fun quoteEditorKeepsItsHeadingAndBlankLineAcrossRepeatedSaves() {
        val quote = requireNotNull(MailQuote.from("2026-01-01 · sender@example.org", "Earlier", "<b>Earlier</b>", reply = true))
        assertEquals(quote.text, editedQuoteText(quote.text))
        val fromHtml = MailDocument.fromHtml(quote.html)
        assertEquals(quote.text, editedQuoteText(fromHtml.text))
        assertEquals("", editedQuoteText("\n\n"))
        assertEquals("\n\nOnly", editedQuoteText("Only"))
    }

    @Test fun undoAndRedoRestoreTypedAndInsertedDocuments() {
        val cursor = ComposeCursor()
        val base = MailDocument("Hello")
        cursor.record(base)
        val typed = base.typed("Hello!", 6, null)
        val undone = cursor.restore(typed, undo = true)
        assertEquals(base, undone)
        assertTrue(cursor.canRedo)
        val redone = cursor.restore(undone, undo = false)
        assertEquals(typed, redone)
        assertFalse(cursor.canRedo)
        assertTrue(cursor.canUndo)
    }

    @Test fun listShortcutsIndentAndOutdentOnlyInsideLists() {
        val list = MailDocument("one\ntwo").list(0, 7, ordered = false)
        val indent = editorShortcut("tab", ctrl = false, meta = false, shift = false, alt = false)!!
        val nested = applyEditorShortcut(list, 8, 8, indent)!!
        assertEquals("• one\n  • two", nested.document.text)
        val outdent = editorShortcut("tab", ctrl = false, meta = false, shift = true, alt = false)!!
        val back = applyEditorShortcut(nested.document, nested.selectionStart ?: 0, nested.selectionEnd ?: 0, outdent)!!
        assertEquals("• one\n• two", back.document.text)
        assertNull(applyEditorShortcut(MailDocument("plain"), 0, 0, indent))
    }
}
