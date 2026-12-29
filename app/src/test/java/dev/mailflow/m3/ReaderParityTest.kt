package dev.mailflow.m3

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import org.json.JSONArray
import org.junit.Assert.assertEquals

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderParityTest {
    private val id = "281c9ffd-e37b-4ceb-91a0-8451e04b6eee"

    @Test fun mailtoLinksPreserveValidatedQueryAndRejectHeaderInjection() {
        assertEquals(
            "mailto:amy%2Btest@example.org?cc=copy%40example.org&subject=Hello%20World&body=Line%0Atwo",
            readerLink("mailto:amy%2Btest@example.org?cc=copy%40example.org&subject=Hello%20World&body=Line%0Atwo")
        )
        assertEquals("mailto:amy@example.org,bob@example.org", readerLink("mailto:amy@example.org,bob@example.org"))
        for (bad in listOf(
            "mailto:amy@example.org%0ABcc:other@example.org",
            "mailto:amy@example.org?subject=Hello%0D%0ABcc:other@example.org",
            "mailto:amy@example.org?subject=one&subject=two",
            "mailto:amy@example.org?body=%ZZ",
            "mailto:amy@example.org#fragment",
            "mailto:not-an-address",
            "mailto:amy@example.org\nbcc=bob@example.org",
        )) assertNull(bad, readerLink(bad))
        assertEquals("https://example.org/mail?q=a+b", readerLink("https://example.org/mail?q=a+b"))
        assertNull(readerLink("javascript:alert(1)"))
    }

    @Test fun styleSheetSubsetAppliesSimpleRulesButNeverScriptsOrUrls() {
        val html = """<style>
            @import url(https://tracker.invalid/x.css);
            @media (max-width: 10px) { .note { color: green; } }
            .note { color: #111111; background-color: #ffffff; font-weight: bold; }
            .gone { display: none; }
            #special { text-align: right; }
            div .pick { font-style: italic; }
            p { color: expression(alert(1)); }
        </style>
        <p class="note">Styled</p><p class="gone">Gone</p>
        <div><p id="special" class="pick">Right</p></div>
        <script>alert(1)</script>"""
        val blocks = readerBlocks(html, "", "", id, false, Color.Blue) {}
        val texts = blocks.filterIsInstance<ReaderText>()
        assertTrue(texts.none { it.value.text.contains("Gone") })
        assertTrue(texts.none { it.value.text.contains("alert") })
        val styled = texts.first { it.value.text.contains("Styled") }
        assertTrue(styled.value.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        val right = texts.first { it.value.text.contains("Right") }
        assertEquals(TextAlign.Right, right.alignment)
        assertTrue(right.value.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
    }

    @Test fun rgbaAndLightSenderBackgroundsRemainReadableOnDarkPaper() {
        val html = """<p style="color: rgba(255,255,255,0.2); background-color: #ffffff">Faint</p>
            <p style="color: #222222; background-color: rgb(255, 255, 255)">Card</p>"""
        val darkSurface = Color(0xFF0F0F11)
        val darkInk = Color(0xFFE8E8F0)
        val blocks = readerBlocks(html, "", "", id, false, Color.Blue, darkSurface, darkInk) {}
        val styles = blocks.filterIsInstance<ReaderText>().flatMap { it.value.spanStyles }.map { it.item }
        assertTrue(styles.size >= 2)
        for (span in styles) {
            val background = if (span.background == Color.Unspecified) darkSurface else span.background
            val foreground = if (span.color == Color.Unspecified) darkInk else span.color
            assertTrue(contrastRatio(foreground, background) >= 4.5f)
            assertTrue(span.background == Color.Unspecified || span.background.luminance() < .35f)
        }
        assertFalse(readerContrastIssue(blocks, darkSurface, darkInk))
        assertEquals(0f, parseReaderColor("transparent")!!.alpha, 0f)
        assertEquals(.5f, parseReaderColor("#11223380")!!.alpha, 0.01f)
        assertEquals(.5f, parseReaderColor("rgba(1, 2, 3, 0.5)")!!.alpha, 0.01f)
        assertNull(parseReaderColor("url(https://example.invalid/a.png)"))
    }

    @Test fun contrastAuditDetectsUnreadableExplicitSpan() {
        val bad = AnnotatedString.Builder("hidden").apply {
            addStyle(SpanStyle(color = Color(0xFF111111), background = Color(0xFF111111)), 0, 6)
        }.toAnnotatedString()
        val good = AnnotatedString.Builder("readable").apply {
            addStyle(SpanStyle(color = Color.White, background = Color.Black), 0, 8)
        }.toAnnotatedString()
        assertTrue(readerContrastIssue(listOf(ReaderText(bad)), Color.Black, Color.White))
        assertFalse(readerContrastIssue(listOf(ReaderText(good)), Color.Black, Color.White))
    }

    @Test fun findMatchesSupportsCaseSensitivityAndMatchCap() {
        assertEquals(3, findMatches("Mail mail MAIL", "mail").size)
        assertEquals(listOf(0 until 4), findMatches("Mail mail MAIL", "Mail", matchCase = true))
        assertTrue(findMatches("abc", "  ").isEmpty())
        val repeated = AnnotatedString("a ".repeat(3000))
        val blocks = listOf(ReaderText(repeated))
        assertEquals(2000, readerMatches(blocks, "a").size)
        assertEquals(2000, readerMatches(blocks, "a", limit = 2000).size)
        assertTrue(readerMatches(blocks, "a", limit = 5).size == 5)
    }

    @Test fun headersAreUnfoldedIntoFieldsAndMetaLinesIncludeRecipients() {
        val raw = "From: Alice <alice@example.org>\r\nTo: Bob <bob@example.org>,\r\n\tCara <cara@example.org>\r\n" +
            "Subject: Re: Report: final\r\nMalformed line\r\nX-Test: one\r\n two\r\n"
        val fields = parseRawHeaders(raw)
        assertEquals(listOf("From", "To", "Subject", "X-Test"), fields.map { it.key })
        assertEquals("Bob <bob@example.org>, Cara <cara@example.org>", fields[1].value)
        assertEquals("Re: Report: final", fields[2].value)
        assertEquals("one two", fields[3].value)

        val row = json(
            "subject" to "Quarterly report",
            "from_name" to "Alice",
            "from_email" to "alice@example.org",
            "to_addresses" to JSONArray().put(json("name" to "Bob", "email" to "bob@example.org")),
            "cc_addresses" to JSONArray().put(json("email" to "cara@example.org")),
            "date" to "2026-01-02T03:04:05Z",
            "account_email" to "me@example.org"
        )
        val lines = mailPrintHeaderLines(row)
        assertEquals("From: Alice <alice@example.org>", lines[0])
        assertEquals("To: Bob <bob@example.org>", lines[1])
        assertEquals("Cc: cara@example.org", lines[2])
        assertTrue(lines[3].startsWith("Date: "))
    }

    @Test fun folderCategoryLabelsReflectMessageMetadata() {
        val message = json(
            "folder" to "INBOX",
            "folder_paths" to JSONArray().put("INBOX").put("News/Recruit"),
            "category" to "newsletter"
        )
        assertEquals(listOf("받은편지함", "News / Recruit"), readerFolderLabels(message))
        assertEquals(categories["newsletter"], readerCategoryLabel(message))
        assertNull(readerCategoryLabel(json("category" to "unknown")))
        assertEquals(listOf("받은편지함"), readerFolderLabels(json("folder" to "INBOX")))
    }

    @Test fun attachmentRiskCoversDoubleExtensionsArchivesAndSpoofedMime() {
        val double = classifyAttachmentRisk("invoice.pdf.exe")
        assertEquals(AttachmentRiskLevel.BLOCK, double.level)
        assertEquals("pdf.exe", double.doubleExt)
        assertTrue(attachmentWarning("invoice.pdf.exe", "application/pdf").contains("pdf.exe"))
        assertEquals(AttachmentRiskLevel.BLOCK, classifyAttachmentRisk("setup.EXE.  ").level)

        val oldRtf = classifyAttachmentRisk("Letter.doc.rtf")
        assertEquals(AttachmentRiskLevel.WARN, oldRtf.level)
        assertNull(oldRtf.doubleExt)
        val dotted = classifyAttachmentRisk("Statement 09.15.2026.html")
        assertEquals(AttachmentRiskLevel.WARN, dotted.level)
        assertNull(dotted.doubleExt)

        assertEquals(AttachmentRiskLevel.NOTICE, classifyAttachmentRisk("archive.zip").level)
        assertEquals(AttachmentRiskLevel.WARN, classifyAttachmentRisk("notes.txt", "text/html").level)
        assertEquals(AttachmentRiskLevel.BLOCK, classifyAttachmentRisk("photo.png", "application/x-msdownload").level)
        assertEquals(AttachmentRiskLevel.OK, classifyAttachmentRisk("photo.png", "image/png").level)
        assertNull(attachmentPreviewKind("invoice.pdf.exe", "application/pdf", 10))
        assertNull(attachmentPreviewKind("archive.zip", "application/zip", 10))
        assertNull(attachmentPreviewKind("photo.svg", "image/svg+xml", 10))
    }

    @Test fun attachmentSniffingAndPreviewLimitsFollowBytes() {
        assertTrue(containsPdfHeader("%PDF-1.7".toByteArray()))
        assertTrue(containsPdfHeader(ByteArray(1024) + "%PDF-1.7".toByteArray()))
        assertFalse(containsPdfHeader(ByteArray(1030) + "%PDF-1.7".toByteArray()))
        assertFalse(containsPdfHeader("%PDF".toByteArray()))
        assertEquals(AttachmentKind.PDF, sniffAttachmentPreview("junk".toByteArray() + "%PDF-1.4".toByteArray()))
        assertEquals(AttachmentKind.IMAGE, sniffAttachmentPreview(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)))
        assertEquals(AttachmentKind.IMAGE, sniffAttachmentPreview(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())))
        assertEquals(AttachmentKind.IMAGE, sniffAttachmentPreview("GIF89a".toByteArray()))
        assertEquals(AttachmentKind.IMAGE, sniffAttachmentPreview("RIFF1234WEBP".toByteArray()))
        assertEquals(AttachmentKind.IMAGE, sniffAttachmentPreview("BM12345".toByteArray()))
        assertEquals(AttachmentKind.IMAGE, sniffAttachmentPreview(ByteArray(4) + "ftypavif".toByteArray()))
        assertNull(sniffAttachmentPreview("<html>not an image</html>".toByteArray()))

        assertEquals(AttachmentKind.IMAGE, attachmentPreviewKind("photo.png", "image/png", 30L * MB))
        assertNull(attachmentPreviewKind("photo.png", "image/png", 30L * MB + 1))
        assertEquals(AttachmentKind.IMAGE, attachmentPreviewKind("photo.avif", "image/avif", 100))
        assertEquals(AttachmentKind.PDF, attachmentPreviewKind("doc.pdf", "application/pdf", 30L * MB))
        assertNull(attachmentPreviewKind("doc.pdf", "application/pdf", 30L * MB + 1))
        assertEquals(AttachmentKind.IMAGE, attachmentPreviewKind("no-extension", "image/gif", 1))
        assertNull(attachmentPreviewKind("no-extension", "text/html", 1))
    }

    @Test fun longAttachmentListsCollapseToFourPlusRiskyFiles() {
        val files = listOf(
            "one.txt", "two.txt", "three.txt", "four.txt", "five.txt",
            "invoice.pdf.exe", "notes.txt", "archive.zip"
        ).map { AttachmentFile(it, "/attachments/$it", "text/plain", 10L) }
        assertEquals(files.take(6), attachmentVisible(files.take(6), expanded = false))
        val collapsed = attachmentVisible(files, expanded = false)
        assertEquals(listOf("one.txt", "two.txt", "three.txt", "four.txt", "invoice.pdf.exe"), collapsed.map { it.name })
        assertTrue(attachmentIsRisky(files[5]))
        assertFalse(attachmentIsRisky(files[7]))
        assertEquals(files, attachmentVisible(files, expanded = true))
    }
}
