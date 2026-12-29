package dev.mailflow.m3

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.sp
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderDirectionTest {
    private val id = "281c9ffd-e37b-4ceb-91a0-8451e04b6eee"

    private fun blocks(html: String) =
        readerBlocks(html, "", "", id, false, Color.Blue) {}.filterIsInstance<ReaderText>()

    private fun blockContaining(html: String, needle: String): ReaderText =
        blocks(html).single { it.value.text.contains(needle) }

    private fun directionOf(html: String): TextDirection? = blocks(html).single().direction

    @Test fun explicitDirectionsInheritPerBlockAndLaterOverridesWin() {
        val html = """<div dir="rtl"><p>مرحبا</p><p dir="ltr">Hello</p><p>تابع</p></div>
            <p dir="LTR">Upper</p><p dir="sideways">Ignored</p>"""
        assertEquals(TextDirection.Rtl, blockContaining(html, "مرحبا").direction)
        assertEquals(TextDirection.Ltr, blockContaining(html, "Hello").direction)
        assertEquals(TextDirection.Rtl, blockContaining(html, "تابع").direction)
        assertEquals(TextDirection.Ltr, blockContaining(html, "Upper").direction)
        assertNull(blockContaining(html, "Ignored").direction)
    }

    @Test fun cssDirectionOverridesAttributeAndInvalidValuesAreIgnored() {
        assertEquals(TextDirection.Ltr, directionOf("""<p dir="rtl" style="direction:ltr">CssWins</p>"""))
        assertEquals(TextDirection.Ltr, directionOf("""<p dir="ltr" style="direction:bogus">AttrWins</p>"""))
        assertEquals(TextDirection.Rtl, directionOf("""<p style="direction:rtl">CssOnly</p>"""))
        assertEquals(TextDirection.Rtl,
            directionOf("""<style>.rtl { direction: rtl; }</style><p class="rtl">Rule</p>"""))
        assertEquals(TextDirection.Ltr,
            directionOf("""<style>.rtl { direction: rtl; }</style><p class="rtl" dir="ltr" style="direction:ltr">RuleOverridden</p>"""))
        assertEquals(TextDirection.Rtl,
            directionOf("""<style>.bad { direction: sideways; }</style><p class="bad" dir="rtl">InvalidRule</p>"""))
        assertNull(directionOf("""<p style="direction:sideways">InvalidLoose</p>"""))
        val document = Jsoup.parseBodyFragment("""<p dir=" RTL ">x</p><p dir="nope">y</p>""")
        assertEquals("rtl", directionAttribute(document.select("p")[0]))
        assertNull(directionAttribute(document.select("p")[1]))
    }

    @Test fun dirAutoUsesFirstStrongCharacterAndInheritsWhenAmbiguous() {
        assertEquals(TextDirection.Ltr, directionOf("""<p dir="auto">123 Hello</p>"""))
        assertEquals(TextDirection.Rtl, directionOf("""<p dir="auto">123 مرحبا</p>"""))
        val ambiguous = blocks("""<p dir="auto">123 !!</p>""").single()
        assertEquals("123 !!", ambiguous.value.text)
        assertNull(ambiguous.direction)
        assertEquals(TextDirection.Rtl,
            directionOf("""<div dir="rtl"><p dir="auto">123 !!</p></div>"""))
        val mixed = blocks("""<div dir="auto"><span dir="ltr">Hello</span> <span>مرحبا</span></div>""")
        assertTrue(mixed.joinToString(" ") { it.value.text }.let { it.contains("Hello") && it.contains("مرحبا") })
        assertEquals(TextDirection.Ltr, mixed.single { it.value.text.contains("Hello") }.direction)
        assertEquals(TextDirection.Rtl, mixed.single { it.value.text.contains("مرحبا") }.direction)
    }

    @Test fun listMarkersAndItemsShareTheListDirection() {
        val rtlList = blocks("""<ul dir="rtl"><li>One</li><li>Two</li></ul>""").single()
        assertEquals(TextDirection.Rtl, rtlList.direction)
        assertEquals("• One\n• Two", rtlList.value.text)

        val mixedList = blocks("""<ol dir="rtl"><li>One</li><li dir="ltr">Two</li></ol>""")
        val one = mixedList.single { it.value.text.contains("One") }
        val two = mixedList.single { it.value.text.contains("Two") }
        assertEquals("1. One", one.value.text)
        assertEquals(TextDirection.Rtl, one.direction)
        assertEquals("2. Two", two.value.text)
        assertEquals(TextDirection.Ltr, two.direction)

        val itemOverride = blocks("""<ul dir="rtl"><li dir="ltr">Only</li></ul>""").single()
        assertEquals("• Only", itemOverride.value.text)
        assertEquals(TextDirection.Ltr, itemOverride.direction)
    }

    @Test fun tableCellsKeepTheirOwnInheritedDirection() {
        val html = """<table dir="rtl"><tr><th>Head</th><td dir="ltr">Left</td></tr>
            <tr><td>Inherited</td><td dir="auto">123 مرحبا</td></tr></table>"""
        val rows = blocks(html).filter { it.table != null }
        assertEquals(2, rows.size)
        assertEquals(TextDirection.Rtl, rows[0].direction)
        assertEquals(listOf(TextDirection.Rtl, TextDirection.Ltr), rows[0].table!!.cells.map { it.direction })
        assertEquals(listOf(TextDirection.Rtl, TextDirection.Rtl), rows[1].table!!.cells.map { it.direction })
    }

    @Test fun directionSupportDoesNotWeakenLinkOrStyleFilters() {
        val html = """<style>
            .x { direction: rtl; background-image: url(https://tracker.invalid/pixel.png); }
        </style>
        <p class="x" dir="rtl"><a href="javascript:alert(1)">bad</a>
            <a href="https://example.org/ok">safe</a></p>
        <p dir="rtl;background:url(https://tracker.invalid/x.png)">BadDir</p>"""
        val text = blocks(html).joinToString("\n") { it.value.text }
        assertTrue(text.contains("일부 배경 이미지와 CSS 효과는 보안상 원본 그대로 표시되지 않습니다."))
        assertTrue(text.contains("bad") && text.contains("safe"))
        val safe = blockContaining(html, "bad")
        assertEquals(TextDirection.Rtl, safe.direction)
        val annotations = safe.value.getLinkAnnotations(0, safe.value.length)
        assertEquals(1, annotations.size)
        assertEquals("https://example.org/ok", readerLinkAt(safe.value, annotations.single().start + 1))
        assertNull(blockContaining(html, "BadDir").direction)
    }

    @Test fun displayDirectionLeavesUnspecifiedStyleUntouched() {
        val base = TextStyle(fontSize = 14.sp)
        assertEquals(base, base.withReaderDirection(null))
        assertEquals(TextDirection.Rtl, base.withReaderDirection(TextDirection.Rtl).textDirection)
        assertEquals(TextDirection.Ltr, base.withReaderDirection(TextDirection.Ltr).textDirection)
        assertEquals(base.textDirection, base.withReaderDirection(null).textDirection)
    }
}
