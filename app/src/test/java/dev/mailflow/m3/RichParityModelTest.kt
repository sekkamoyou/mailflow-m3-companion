package dev.mailflow.m3

import androidx.compose.ui.text.font.FontFamily
import org.junit.Assert.*
import org.junit.Test

class RichParityModelTest {
    @Test fun linkNormalizationAcceptsSchemeLessHostsAndRejectsUnsafeSchemes() {
        assertEquals("https://example.com/a", normalizeMailLink("example.com/a"))
        assertEquals("https://example.com", normalizeMailLink("  https://example.com  "))
        assertEquals("mailto:user@example.com", normalizeMailLink("mailto:user@example.com"))
        assertNull(normalizeMailLink("javascript:alert(1)"))
        assertNull(normalizeMailLink("https://example.com/a b"))
        assertNull(normalizeMailLink(""))
        assertFalse(safeMailLink("https://user@example.com"))
        assertFalse(safeMailLink("mailto:user@example.com?bcc=evil@example.com"))
    }

    @Test fun typingAfterALinkDoesNotExtendItAndTypedUrlsLinkifyOnWhitespace() {
        var doc = MailDocument().typed("see https://example.com ", 0, null)
        val link = doc.marks.single { it.kind == Format.LINK }
        assertEquals("https://example.com", link.value)
        assertEquals("see ".length, link.start)
        assertEquals("see https://example.com".length, link.end)
        val next = doc.typed("see https://example.com and more", 24, null)
        val unchanged = next.marks.single { it.kind == Format.LINK }
        assertEquals(link, unchanged)
        assertTrue(next.toHtml().contains("</a> and more"))
        assertFalse(next.toHtml().contains(">and more</a>"))
    }

    @Test fun headingCodeCodeBlockQuoteAndRuleSerializeAndReparse() {
        val headingShortcut = editorShortcut("1", ctrl = true, meta = false, shift = false, alt = true)
        assertEquals(EditorShortcut(EditorCommand.HEADING, "1"), headingShortcut)
        val heading = applyEditorShortcut(MailDocument("제목\n본문"), 0, 0, headingShortcut!!)!!
        assertTrue(heading.document.toHtml().startsWith("<h1>제목</h1>"))
        val reparsed = MailDocument.fromHtml(heading.document.toHtml())
        assertEquals("제목\n본문", reparsed.text)
        assertTrue(reparsed.marks.any { it.kind == Format.HEADING && it.value == "1" })
        val cleared = applyEditorShortcut(heading.document, 0, 0, EditorShortcut(EditorCommand.HEADING, "1"))!!
        assertTrue(cleared.document.marks.none { it.kind == Format.HEADING })

        val inlineCode = MailDocument("코드").toggle(Format.CODE, 0, 2)
        assertEquals("<code>코드</code>", inlineCode.toHtml())
        assertTrue(MailDocument.fromHtml(inlineCode.toHtml()).marks.any { it.kind == Format.CODE })

        val codeBlock = MailDocument("val x = 1").block(Format.CODEBLOCK, 0, 0)
        assertEquals("<pre><code>val x = 1</code></pre>", codeBlock.toHtml())
        val codeRoundTrip = MailDocument.fromHtml(codeBlock.toHtml())
        assertEquals("val x = 1", codeRoundTrip.text)
        assertTrue(codeRoundTrip.marks.any { it.kind == Format.CODEBLOCK })
        assertTrue(codeBlock.block(Format.CODEBLOCK, 0, 0).marks.none { it.kind == Format.CODEBLOCK })

        val quote = MailDocument("인용").quote(0, 0)
        assertEquals("> 인용", quote.text)
        assertEquals("<blockquote>인용</blockquote>", quote.toHtml())
        val richQuote = MailDocument.fromHtml("<blockquote><strong>인용</strong> 본문</blockquote>")
        assertTrue(richQuote.text.startsWith("> "))
        assertTrue(richQuote.marks.any { it.kind == Format.BOLD && richQuote.text.substring(it.start, it.end) == "인용" })
        assertEquals("<blockquote><strong>인용</strong> 본문</blockquote>", richQuote.toHtml())

        val rule = MailDocument("--").typed("---", 2, null)
        assertEquals("───", rule.text)
        assertTrue(rule.marks.any { it.kind == Format.RULE })
        assertTrue(rule.toHtml().contains("<hr>"))
        assertEquals("───", MailDocument.fromHtml(rule.toHtml()).text)
    }

    @Test fun inlineCodeAndJustifyShortcutsMatchTheWebBindings() {
        assertEquals(EditorCommand.INLINE_CODE, editorShortcut("e", ctrl = false, meta = true, shift = false, alt = false)?.command)
        val justified = applyEditorShortcut(MailDocument("가운데"), 0, 3,
            editorShortcut("j", ctrl = true, meta = false, shift = true, alt = false)!!)!!
        assertEquals("justify", justified.document.marks.single { it.kind == Format.ALIGN }.value)
        assertTrue(justified.document.toHtml().contains("text-align:justify"))
        assertEquals(EditorCommand.CODE_BLOCK, editorShortcut("c", ctrl = true, meta = false, shift = false, alt = true)?.command)
        assertEquals(EditorCommand.STRIKE, editorShortcut("s", ctrl = true, meta = false, shift = true, alt = false)?.command)
        assertNull(editorShortcut("b", ctrl = false, meta = false, shift = false, alt = false))
    }

    @Test fun nestedListsIndentOutdentAndSerializeWithTheirMixedKinds() {
        val list = MailDocument("one\ntwo").list(0, 6, ordered = false)
        assertEquals("• one\n• two", list.text)
        val nested = list.indent(6, list.text.length, 1)
        assertEquals("• one\n  • two", nested.text)
        assertTrue(nested.hasListAt(6, 11))
        assertEquals("<ul><li>one<ul><li>two</li></ul></li></ul>", nested.toHtml())
        val parsed = MailDocument.fromHtml(nested.toHtml())
        assertEquals(nested.text, parsed.text)
        assertEquals("• one\n• two", nested.indent(6, nested.text.length, -1).text)
        val ordered = MailDocument("a\nb").list(0, 3, ordered = true)
        assertEquals("1. a\n2. b", ordered.text)
        assertEquals("<ol><li>a</li><li>b</li></ol>", ordered.toHtml())
        assertFalse(MailDocument("plain").hasListAt(0, 5))
    }

    @Test fun highlightCanBeClearedAloneAndStylesKeepOtherMarks() {
        val doc = MailDocument("Text").toggle(Format.BOLD, 0, 4).toggle(Format.HIGHLIGHT, 0, 4, "#fff59d")
        val cleared = doc.clearMark(Format.HIGHLIGHT, 0, 4)
        assertTrue(cleared.marks.none { it.kind == Format.HIGHLIGHT })
        assertTrue(cleared.marks.any { it.kind == Format.BOLD })
        val split = doc.clearMark(Format.HIGHLIGHT, 1, 3)
        assertTrue(split.toHtml().contains("background-color:#fff59d"))
        val remaining = split.marks.filter { it.kind == Format.HIGHLIGHT }
        assertEquals(2, remaining.size)
        assertTrue(remaining.any { it.start == 0 && it.end == 1 })
        assertTrue(remaining.any { it.start == 3 && it.end == 4 })
        assertTrue(remaining.none { it.start < 2 && it.end > 2 })
        val colored = MailDocument("x").setBlock(Format.HEADING, 0, 0, "2").setBlock(Format.ALIGN, 0, 0, "center")
        assertEquals("<h2 style=\"text-align:center\">x</h2>", colored.toHtml())
        assertTrue(colored.setBlock(Format.HEADING, 0, 0, "").marks.none { it.kind == Format.HEADING })
    }

    @Test fun imagePlanMatchesGifAndRedrawRules() {
        val gif = planEditorImage("image/gif", 320, 240, 1000)
        assertTrue(gif.preserveGif)
        assertEquals("image/gif", gif.mime)
        assertEquals(320, gif.width)
        val wideGif = planEditorImage("image/gif", 1600, 1200, 4 * 1024 * 1024)
        assertFalse(wideGif.preserveGif)
        assertEquals(800, wideGif.width)
        assertEquals(600, wideGif.height)
        assertEquals("image/jpeg", wideGif.mime)
        val templateGif = planEditorImage("image/gif", 1600, 1200, 600 * 1024, maxGifBytes = TEMPLATE_GIF_BYTES)
        assertFalse(templateGif.preserveGif)
        assertEquals(800, templateGif.width)
        assertEquals("image/png", planEditorImage("image/png", 1600, 900, 10).mime)
        assertEquals(800, planEditorImage("image/png", 1600, 900, 10).width)
        assertEquals(450, planEditorImage("image/png", 1600, 900, 10).height)
        assertEquals("image/jpeg", planEditorImage("image/webp", 400, 300, 10).mime)
        assertEquals(400, planEditorImage("image/webp", 400, 300, 10).width)
    }

    @Test fun fontSizeAndFontFamilyChoicesCoverAllWebOptions() {
        assertEquals(17, COMPOSE_FONT_CHOICES.size)
        assertEquals(11, COMPOSE_FONT_SIZES.size)
        assertTrue("10px" in COMPOSE_FONT_SIZES && "36px" in COMPOSE_FONT_SIZES)
        assertTrue(COMPOSE_FONT_CHOICES.any { it.second == "Georgia" && it.first == "Georgia, serif" })
        assertEquals(FontFamily.Monospace, composeFontFamily("Consolas, \"Courier New\", monospace"))
        assertEquals(FontFamily.Serif, composeFontFamily("Georgia, serif"))
        assertEquals("#c00000", normalizeCssColor("rgb(192, 0, 0) !important"))
        assertNull(normalizeCssColor("url(javascript:alert(1))"))
    }

    @Test fun tableClipboardPrefersHtmlTableOverPlainText() {
        val html = "<table><tr><th>Q1</th><th>Q2</th></tr><tr><td>10</td><td>20</td></tr></table>"
        assertEquals(listOf(listOf("Q1", "Q2"), listOf("10", "20")), ComposerTable.clipboardGrid(html, "wrong\tcells"))
        assertEquals(listOf(listOf("a", "b"), listOf("c", "")), ComposerTable.clipboardGrid("<p>no table</p>", "a\tb\nc\t"))
        val tooManyRows = "<table>" + "<tr><td>x</td></tr>".repeat(101) + "</table>"
        assertNull(ComposerTable.clipboardGrid(tooManyRows, null))
        assertEquals(3, ComposerTable.blank(3, 4).cells.size)
        assertEquals(4, ComposerTable.blank(3, 4).columns)
    }
}
