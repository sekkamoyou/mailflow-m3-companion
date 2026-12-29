package dev.mailflow.m3

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageContentTest {
    @Test fun webLinksRequireAnUnambiguousHost() {
        assertEquals("https://example.org/mail?q=a+b", readerLink("https://example.org/mail?q=a+b"))
        assertEquals("https://example.org/path", readerLink("//example.org/path"))
        for (value in listOf(
            "javascript:alert(1)", "data:text/plain,foo", "file:///sdcard/photo",
            "intent://example.org", "//user:pass@example.org", "//", "https:example.org",
            "https://trusted.invalid@actual.invalid", "https://example.org/\u202egpj",
            "https://example.org\\@evil.invalid", "//example.org\u0000",
        )) assertNull(value, readerLink(value))
    }

    @Test fun rawHeaderParserReportsTruncationAndKeepsFullTextForSeparateAccess() {
        val small = parseRawHeadersResult("Subject: Hi\n folded value")
        assertEquals(1, small.fields.size)
        assertEquals("Hi folded value", small.fields.single().value)
        assertFalse(small.truncated)
        val longValue = "x".repeat(16_385)
        val parsed = parseRawHeadersResult("Subject: $longValue\n")
        assertEquals(16_384, parsed.fields.single().value.length)
        assertTrue(parsed.truncated)
        assertTrue(parseRawHeadersResult("X: y".repeat(400_000)).truncated)
    }

    @Test fun mailLinksPreserveValidatedQuery() {
        assertEquals("mailto:amy%2Btest@example.org?bcc=other@example.org",
            readerLink("mailto:amy%2Btest@example.org?bcc=other@example.org"))
        assertEquals("mailto:amy@example.org,bob@example.org", readerLink("mailto:amy@example.org,bob@example.org"))
        assertEquals("mailto:amy@example.org?subject=Hello%20World&body=Hi%0Athere",
            readerLink("mailto:amy@example.org?subject=Hello%20World&body=Hi%0Athere"))
        assertNull(readerLink("mailto:amy@example.org%0ABcc:other@example.org"))
        assertNull(readerLink("mailto:amy@example.org?subject=Hi%0ABcc:other@example.org"))
        assertNull(readerLink("mailto:amy@example.org?subject=one&subject=two"))
        assertNull(readerLink("mailto:https://amy@example.org"))
        assertNull(readerLink("mailto:not-an-address"))
    }

    @Test fun suggestedNamesKeepTheRealExtensionAndDiscardControlsAndPaths() {
        assertEquals("invoice.pdf.exe", readerFilename("../sub\\invoice.pdf\u202e.exe.  "))
        assertEquals("attachment", readerFilename("../.."))
        assertEquals(80, readerFilename("a".repeat(120) + ".pdf").length)
        assertEquals(".pdf", readerFilename("a".repeat(120) + ".pdf").takeLast(4))
    }

    @Test fun tablesFitTheFrameAndShrinkFontsWithinAManageableFloor() {
        assertEquals(80f, readerTableUnitWidth(320.dp, 4, originalWidth = false).value, 0.001f)
        assertEquals(120f, readerTableUnitWidth(320.dp, 4, originalWidth = true).value, 0.001f)
        assertEquals(160f, readerTableUnitWidth(320.dp, 2, originalWidth = true).value, 0.001f)
        assertEquals(80f, readerTableUnitWidth(160.dp, 2, originalWidth = false).value, 0.001f)
        assertEquals(0.7f, readerTableFontScale(20.dp), 0.0001f)
        assertEquals(0.75f, readerTableFontScale(90.dp), 0.0001f)
        assertEquals(1f, readerTableFontScale(200.dp), 0.0001f)
        assertTrue(readerTableHasOverflow(320.dp, 4))
        assertFalse(readerTableHasOverflow(600.dp, 2))
        assertFalse(readerTableHasOverflow(320.dp, 0))
    }
}
