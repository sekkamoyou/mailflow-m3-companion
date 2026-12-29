package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class RichParityPasteTest {
    @Test fun pageColorsAreDroppedWhileSenderColorsAndFontsStay() {
        val page = """<span style="color: rgb(26, 26, 26); font-family: Arial; orphans: 2; widows: 2; -webkit-text-stroke-width: 0px; background-color: rgb(255, 255, 255);">hello</span>"""
        val cleaned = withoutPageColors(page)
        assertFalse(cleaned.contains("rgb(26, 26, 26)"))
        assertFalse(cleaned.contains("rgb(255, 255, 255)"))
        assertTrue(cleaned.contains("font-family"))
        val parsed = MailDocument.fromHtml(cleaned)
        assertTrue(parsed.text.contains("hello"))
        assertTrue(parsed.marks.none { it.kind == Format.COLOR || it.kind == Format.HIGHLIGHT })

        val noMarkers = """<span style="color: rgb(192, 0, 0);">red</span>"""
        assertEquals(noMarkers, withoutPageColors(noMarkers))

        val recolored = """<p style="orphans: 2; widows: 2; -webkit-text-stroke-width: 0px; color: rgb(228, 228, 232) !important; background-color: rgb(15, 15, 17); -webkit-text-fill-color: currentcolor !important;">Text <span style="color: rgb(255, 98, 80) !important; -webkit-text-fill-color: currentcolor !important;">red</span> <span style="color: rgb(192, 0, 0) !important;">keep</span></p>"""
        val recoloredClean = withoutPageColors(recolored)
        assertFalse(recoloredClean.contains("228, 228, 232"))
        assertFalse(recoloredClean.contains("255, 98, 80"))
        assertTrue(recoloredClean.contains("192, 0, 0"))
        val recoloredDoc = MailDocument.fromHtml(recoloredClean)
        assertTrue(recoloredDoc.text.contains("keep"))
        val colors = recoloredDoc.marks.filter { it.kind == Format.COLOR }.map { it.value }
        assertEquals(listOf("#c00000"), colors)
    }

    @Test fun htmlTablePasteWinsOverSpreadsheetTextAndSanitizesScripts() {
        val html = """<table><tr><th>A</th><th>B</th></tr><tr><td>1</td><td>2</td></tr></table>"""
        val pasted = pastedFragment(html, "A\tB\n1\t2")
        assertEquals(1, pasted.embeds.size)
        assertEquals(Format.TABLE, pasted.embeds.single().kind)
        assertTrue(pasted.toHtml().contains("<table>"))

        val dirty = pastedFragment("""<p onclick="x()">Hi<script>bad()</script> <a href="javascript:alert(1)">link</a></p>""", null)
        assertFalse(dirty.toHtml().contains("script"))
        assertFalse(dirty.toHtml().contains("javascript"))
        assertTrue(dirty.text.contains("Hi"))
        assertTrue(dirty.text.contains("link"))

        val plain = pastedFragment(null, "line1\r\nline2\rline3")
        assertEquals("line1\nline2\nline3", plain.text)
        val linked = pastedFragment(null, "see https://example.com now")
        val link = linked.marks.single { it.kind == Format.LINK }
        assertEquals("https://example.com", link.value)
        assertEquals("see ".length, link.start)
        assertEquals("see https://example.com".length, link.end)
    }

    @Test fun pasteIntoReplacesOnlyTheSelectionAndKeepsSurroundingMarks() {
        val base = MailDocument("Before after").toggle(Format.BOLD, 0, 6)
        val pasted = pasteInto(base, 7, 12, "<b>bold</b>", "bold")
        assertEquals("Before bold", pasted.text)
        assertTrue(pasted.marks.any { it.kind == Format.BOLD && it.start == 0 && it.end == 6 })
        assertTrue(pasted.marks.any { it.kind == Format.BOLD && it.start == 7 && it.end == 11 })

        val plain = pasteInto(MailDocument("abc"), 1, 2, null, "XY")
        assertEquals("aXYc", plain.text)
        assertNull(pasteInto(MailDocument(""), 0, 0, null, null).source)
    }

    @Test fun plainTextFromHtmlKeepsLineBreaksAndDropsMarkup() {
        assertEquals("A\nB\nC\nD", plainTextFromHtml("<p>A</p><p>B<br>C</p><ul><li>D</li></ul>"))
        assertEquals("", plainTextFromHtml(""))
        val html = "<p><strong>Hello</strong> <em>world</em></p><p>Second</p>"
        val snippet = snippetForInsertion(Snippet(subject = "s", content = MailDocument.fromHtml(html)), plainText = true)
        assertEquals("Hello world\nSecond", snippet.content.text)
        assertTrue(snippet.content.marks.isEmpty())
        assertNull(snippet.content.source)
    }
}
