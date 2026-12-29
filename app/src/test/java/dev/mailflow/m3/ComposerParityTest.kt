package dev.mailflow.m3

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ComposerParityTest {
    private val sender = json("id" to "a", "email_address" to "me@studio.example",
        "signature" to "<b>Default</b>", "auto_cc_addresses" to JSONArray().put("copy@studio.example"))
    private val options = senders(listOf(sender))
    private val draft = json("id" to "m", "account_id" to "a", "uid" to 42, "folder" to "Drafts",
        "from_email" to "me@studio.example")

    @Test fun editingATableKeepsOriginalHeadersStylingAndTheOtherBlocks() {
        val html = """<blockquote>First</blockquote><table><thead><tr><th>Qty</th><th>Price</th></tr></thead>
            <tbody><tr><td><b>One</b></td><td>100</td></tr></tbody></table><p>Last</p>"""
        val source = MailDocument.fromHtml(html)
        val mark = source.embeds.single()
        val grid = ComposerTable.parse(mark.value)
        assertTrue(grid.canResize)
        assertEquals("100", grid.cells[1][1])
        val updated = grid.render(3, 2, mapOf(1 to 1 to "120", 2 to 1 to "<b>literal</b>"))
        val edited = source.editEmbed(mark, mark.copy(value = updated))
        assertFalse(edited.needsReview)
        val table = composeDom(edited.toHtml())
        assertEquals("First", table.selectFirst("blockquote")?.text())
        assertEquals("Last", table.selectFirst("p")?.text())
        assertEquals(3, table.select("tr").size)
        assertEquals("One", table.selectFirst("td b")?.text())
        assertEquals("120", table.select("td")[1].text())
        assertEquals("<b>literal</b>", table.select("td")[3].text())
        assertEquals(1, table.select("b").size)
        assertEquals(2, table.select("thead th").size)
    }

    @Test fun mergedAndNestedTablesAreNeverFlattened() {
        val merged = ComposerTable.parse("""<table><tr><th colspan="2">Label</th></tr><tr><td>A</td><td>B</td></tr></table>""")
        assertTrue(merged.canEdit)
        assertFalse(merged.canResize)
        val replaced = merged.render(2, 2, mapOf(1 to 1 to "C"))
        assertEquals("2", composeDom(replaced).selectFirst("th")?.attr("colspan"))
        assertThrows(IllegalArgumentException::class.java) { merged.render(1, 1, emptyMap()) }
        val nested = ComposerTable.parse("<table><tr><td><table><tr><td>X</td></tr></table></td></tr></table>")
        assertFalse(nested.canEdit)
        assertThrows(IllegalArgumentException::class.java) { nested.render(1, 1, emptyMap()) }
    }

    @Test fun imageEditKeepsTheLinkedImageAndDeletesOnlyTheChosenObject() {
        val src = "data:image/png;base64,YWJj"
        val doc = MailDocument.fromHtml("""<p>Intro<a href="https://example.org"><img src="$src" alt="Old" width="800" height="400"></a></p><p>End</p>""")
        val mark = doc.embeds.single()
        val updated = doc.editEmbed(mark, mark.copy(imageWidth = 320, imageAlt = "Photo & light"))
        val image = requireNotNull(composeDom(updated.toHtml()).selectFirst("a img"))
        assertEquals("320", image.attr("width"))
        assertFalse(image.hasAttr("height"))
        assertEquals("Photo & light", image.attr("alt"))
        assertEquals(src, image.attr("src"))
        val body = updated.typed("Start " + updated.text, 0, null)
        assertEquals("Photo & light", composeDom(body.toHtml()).selectFirst("a img")?.attr("alt"))
        val deleted = body.editEmbed(body.embeds.single(), null)
        assertFalse(deleted.toHtml().contains("<img"))
        assertTrue(deleted.text.contains("Start Intro"))
        assertTrue(deleted.text.contains("End"))
    }

    @Test fun typingOnBothSidesOfAnImageMaintainsRangesAndKoreanCharacters() {
        val document = MailDocument("첫끝").toggle(Format.BOLD, 0, 2)
            .replace(1, 1, MailDocument.image("data:image/png;base64,YWJj"))
        val changed = document.typed("첫째▣끝", 1, null).typed("첫째▣마지막", 3, null)
        val mark = changed.embeds.single()
        assertEquals(2, mark.start)
        assertEquals("첫째", changed.portion(0, mark.start).text)
        assertEquals("마지막", changed.portion(mark.end, changed.text.length).text)
        assertFalse(changed.portion(0, mark.start).embeds.isNotEmpty())
        assertEquals(1, composeDom(changed.toHtml()).select("img").size)
        assertTrue(changed.marks.all { it.start >= 0 && it.end <= changed.text.length })
    }

    @Test fun recognizedDraftQuoteRetainsItsPositionAfterTheSignatureOnEverySave() {
        val html = """<p>Response</p><div data-mailflow-signature="1"><b>Custom</b></div><br><br><div>Original</div><blockquote><p>Earlier</p></blockquote>"""
        val seed = ComposeSeed("draft", draft, json("html" to html))
        val form = seed.initialForm(options, JSONArray())
        assertTrue(form.signature)
        assertFalse(form.document.text.contains("Earlier"))
        val saved = form.payload(seed, true)
        assertTrue(saved.str("quotedBodyHtml").contains("Earlier"))
        assertTrue(saved.str("editedSignature").contains("Custom"))
        assertFalse(saved.str("body").contains("Custom"))
        assertFalse(saved.str("body").contains("Earlier"))
        val reopened = draftContent(saved.str("body") + """<div data-mailflow-signature="1">""" +
            saved.str("editedSignature") + "</div>" + saved.str("quotedBodyHtml"))
        assertEquals(form.quote?.html, reopened.quote?.html)
        assertEquals(form.editedSignature, reopened.signature)
    }

    @Test fun missingInlineDataRemainsAnAttachmentAndPreventsLossyAutosave() {
        val seed = ComposeSeed("draft", draft.put("has_attachments", true),
            json("html" to """<img src="cid:missing">""", "attachments" to
                JSONArray().put(json("part" to "2", "filename" to "photo.png", "shownInline" to true))))
        val form = seed.initialForm(options, JSONArray())
        assertEquals("2", form.files.single().part)
        assertTrue(form.document.needsReview)
        val session = ComposerSession(form)
        session.edit(form.copy(subject = "Changed"))
        assertFalse(session.autosaveDue(session.lastEditAt + 31_000_000_000L))
    }

    @Test fun recipientTokensRespectQuotesAndNeverSplitAnIncomingAddress() {
        val form = ComposeSeed().initialForm(options, JSONArray())
        val name = "\"Last, First\" <one@studio.example>"
        val list = "$name; Two <two@studio.example>"
        assertEquals("one@studio.example", recipientEmail(recipientParts(list).first()))
        val data = form.copy(to = list, bcc = "Hidden <h@studio.example>").payload(ComposeSeed(), false)
        assertEquals(2, data.getJSONArray("to").length())
        assertEquals(name, data.getJSONArray("to").getString(0))
        assertEquals("Hidden <h@studio.example>", data.getJSONArray("bcc").getString(0))
        for (bad in listOf("\"Last, First <a@studio.example>", "A <one@studio.example, hidden@studio.example>",
            "Visible <a@studio.example>\nBcc: b@studio.example", "a@studio.example <other@studio.example>")) {
            assertThrows(IllegalArgumentException::class.java) { form.copy(to = bad).payload(ComposeSeed(), false) }
        }
        val seed = ComposeSeed("draft", draft, json("text" to "Content"))
        assertThrows(IllegalArgumentException::class.java) {
            seed.initialForm(options, JSONArray().put("a@studio.example, b@studio.example"))
        }
    }

    @Test fun externalShareKeepsCopiesAndDoesNotDuplicateAutomaticCc() {
        val seed = ComposeSeed(to = "one@example.org, two@example.org", cc = "copy@studio.example",
            bcc = "first@example.org, hidden@example.org", externallyShared = true)
        val form = seed.initialForm(options, JSONArray())
        val data = form.payload(seed, false)
        assertEquals(2, data.getJSONArray("to").length())
        assertEquals(1, data.getJSONArray("cc").length())
        assertEquals(2, data.getJSONArray("bcc").length())
        assertFalse(ComposerSession(form).dirty)
    }
}
