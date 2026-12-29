package dev.mailflow.m3

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import org.junit.Assert.*
import org.junit.Test

class RichParityAdjustTest {
    @Test fun quoteLinesAreVisuallyStyledWithoutChangingTheBodyText() {
        val document = MailDocument.fromHtml("<blockquote><p>First</p><p>Second</p></blockquote><p>Plain</p>")
        assertTrue(document.text.contains("> First"))
        assertEquals(2, quoteLines(document.text).size)
        val first = quoteLines(document.text).first()
        assertEquals(0, first.start)
        assertEquals(1, first.markerEnd)
        assertEquals(2, first.contentStart)
        val visual = document.visual(Color.Black)
        assertEquals(document.text, visual.text)
        assertTrue(visual.spanStyles.any {
            it.item.fontStyle == FontStyle.Italic && it.start == first.contentStart && it.end == first.end
        })
        assertTrue(visual.spanStyles.any {
            it.item.background.alpha > 0f && it.start == first.start && it.end == first.end
        })
        assertTrue(visual.spanStyles.any { it.start == 0 && it.end == 1 && it.item.fontWeight != null })
        // Toggling quote keeps round-trip serialization and lines without "> " stay unstyled.
        val quoted = MailDocument("line").quote(0, 4)
        assertTrue(quoted.text.startsWith("> "))
        assertTrue(quoted.toHtml().contains("<blockquote>"))
        val plain = MailDocument("plain\n> quoted")
        assertEquals(listOf(6..14), quoteLines(plain.text).map { it.start..it.end })
    }

    @Test fun sourceHtmlValidationSanitizesBeforeApplyAndRejectsUnsafeOrInvalidInput() {
        val normal = validateMailHtmlSource("<p><b>Hello</b></p>")
        assertNotNull(normal.document)
        assertFalse(normal.sanitized)
        assertTrue(normal.warning.isBlank())

        val unsafe = validateMailHtmlSource(
            "<script>alert(1)</script><a href=\"file:///etc/passwd\">x</a>" +
                "<img src=\"javascript:bad()\"><p>Safe</p>"
        )
        val safe = requireNotNull(unsafe.document)
        assertTrue(unsafe.sanitized)
        assertTrue(unsafe.warning.isNotBlank())
        val html = safe.toHtml()
        listOf("script", "file:", "javascript:", "alert(1)").forEach { assertFalse(it, html.contains(it)) }
        assertTrue(html.contains("Safe"))

        val tooDeep = "<div>".repeat(300) + "x" + "</div>".repeat(300)
        val deep = validateMailHtmlSource(tooDeep)
        assertNull(deep.document)
        assertTrue(deep.error.isNotBlank())

        val tooLong = validateMailHtmlSource("x".repeat(MAX_SOURCE_HTML_LENGTH + 1))
        assertNull(tooLong.document)
        assertTrue(tooLong.error.isNotBlank())
    }

    @Test fun tableEditsPreserveUniformCellFormattingAndAllowDirectFormatToggles() {
        val table = ComposerTable.parse(
            "<table><thead><tr><th>Head</th><th>Head2</th></tr></thead><tbody><tr><td><b>Old</b></td><td>Plain</td></tr></tbody></table>"
        )
        assertTrue(table.canEdit)
        assertTrue(table.canResize)
        assertEquals(setOf(Format.BOLD), table.formats[1 to 0])

        val edited = table.render(2, 2, mapOf((1 to 0) to "New"))
        val editedCells = composeDom(edited).select("tbody td")
        assertEquals("New", editedCells[0].text())
        assertEquals(1, editedCells[0].select("b, strong").size)

        val toggled = table.render(
            2, 2, emptyMap(),
            mapOf((1 to 1) to setOf(Format.BOLD, Format.ITALIC))
        )
        val toggledCells = composeDom(toggled).select("tbody td")
        assertEquals("Plain", toggledCells[1].text())
        assertEquals(2, toggledCells[1].select("em, strong").size)
        // Unchanged header cells are not rewritten.
        assertEquals("Head", composeDom(toggled).selectFirst("th")?.text())
        assertEquals(0, composeDom(toggled).selectFirst("thead th")?.select("b, strong, em")?.size ?: 0)

        val cleared = table.render(2, 2, emptyMap(), mapOf((1 to 0) to emptySet()))
        val clearedCell = requireNotNull(composeDom(cleared).select("tbody td").first())
        assertEquals("Old", clearedCell.text())
        assertEquals(0, clearedCell.select("b, strong").size)

        // Growing rows/columns still creates empty cells.
        val grown = ComposerTable.parse("<table><tr><td>A</td></tr></table>").render(2, 2, emptyMap())
        assertEquals(4, composeDom(grown).select("td").size)
    }
}
