package dev.mailflow.m3

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.em
import java.io.ByteArrayOutputStream
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class MessageContentTextTest {
    private val id = "281c9ffd-e37b-4ceb-91a0-8451e04b6eee"
    private val proxy = "/api/mail/messages/$id/image?u=https%3A%2F%2Fexample.com%2Fa.png&w=200"

    @Test fun dataTablesRetainColumnSpansLinksAndSearchOffsets() {
        val html = """<table><thead><tr><th colspan="3">Heading</th></tr></thead>
            <tbody><tr><td rowspan="2">Owner</td><td>First</td><td align="right">40</td></tr>
            <tr><td><a href="https://example.org">Second</a></td><td>50</td></tr>
            <tr hidden><td>Invisible</td></tr></tbody></table>"""
        val rows = readerBlocks(html, "", "", id, false, Color.Blue) {}.filterIsInstance<ReaderText>()
        assertEquals(3, rows.size)
        assertTrue(rows.all { it.table?.columns == 3 })
        val header = rows.first().table!!.cells.single()
        assertTrue(header.header)
        assertEquals(3, header.span)
        assertEquals(TextAlign.Right, rows[1].table!!.cells.last().alignment)
        val cell = rows.last().table!!.cells.first()
        assertEquals(1, cell.column)
        assertEquals("Second\t50", rows.last().value.text)
        assertEquals("Second", rows.last().value.text.substring(cell.start, cell.end))
        assertEquals(1, rows.last().value.getLinkAnnotations(cell.start, cell.end).size)
        assertEquals(cell.start until cell.end, findMatches(rows.last().value.text, "second").single())
    }

    @Test fun layoutAndOversizeTablesFallBackWithoutLoadingNestedUrls() {
        val html = """<table role="presentation"><tr><td>Visible</td>
            <td><img src="https://example.org/logo" alt="Logo" onload="unsafe"></td></tr></table>
            <table><tr><th colspan="2147483647">Large</th></tr></table>
            <table><tr><td>Header</td><td>Text</td></tr><tr><td>1</td><td>${"a".repeat(4800)}</td></tr></table>"""
        val blocks = readerBlocks(html, "", "", id, true, Color.Blue) { fail() }
        assertTrue(blocks.all { it is ReaderText && it.value.length <= 4096 })
        assertTrue(blocks.filterIsInstance<ReaderText>().joinToString { it.value.text }.let {
            it.contains("Visible") && it.contains("Logo") && it.contains("Large") && !it.contains("unsafe")
        })
    }

    @Test fun richInlineStylesRespectDarkAdaptationAndTextContrast() {
        val html = """<p style="text-align:center; font-family:monospace; color:#111; background-color:#111;
            font-size:999px; font-weight:600">Readable</p>
            <ol start="4"><li>Four</li><li>Five</li></ol>
            <span style="visibility:hidden!important">Invisible</span>"""
        val lines = readerBlocks(html, "", "", id, false, Color.Cyan, Color.Black, Color.White) {}
            .filterIsInstance<ReaderText>()
        val first = lines.first()
        assertEquals(TextAlign.Center, first.alignment)
        val span = first.value.spanStyles.first().item
        assertEquals(FontFamily.Monospace, span.fontFamily)
        assertEquals(FontWeight.SemiBold, span.fontWeight)
        assertEquals(1.9.em, span.fontSize)
        assertTrue((span.color.luminance() + .05f) / (span.background.luminance() + .05f) >= 4.5f)
        val full = lines.joinToString { it.value.text }
        assertTrue(full.contains("4. Four"))
        assertTrue(full.contains("5. Five"))
        assertFalse(full.contains("Invisible"))
    }

    @Test fun attachmentPreviewAcceptsExtensionlessSafeTypesAndPreservesUnicodeAcrossChunks() {
        assertEquals(AttachmentKind.IMAGE, attachmentPreviewKind("photo", "image/jpeg; charset=binary", 0))
        assertEquals(AttachmentKind.IMAGE, attachmentPreviewKind("photo.jfif", "", 0))
        assertEquals(AttachmentKind.PDF, attachmentPreviewKind("attachment", "application/pdf", 1024))
        assertNull(attachmentPreviewKind("photo.bin", "image/jpeg", 0))
        assertNull(attachmentPreviewKind("photo", "image/svg+xml", 0))
        assertEquals(1.25f, zoomStep(1f, true))
        assertEquals(.75f, zoomStep(1f, false))
        assertEquals(5f, zoomStep(5f, true))
        val full = "z".repeat(4095) + "💌" + "hello".repeat(1000)
        val chunks = attachmentTextChunks(full)
        assertEquals(full, chunks.joinToString(""))
        assertTrue(chunks.all { !it.last().isHighSurrogate() })
    }

    @Test fun imagesRequireCurrentMessageProxyPathAndPositivePermission() {
        assertNull(readerImageSource(proxy, id, false))
        assertEquals(proxy.removePrefix("/api"), readerImageSource(proxy, id, true))
        for (unsafe in listOf(
            "https://example.com/image.png", "file:///system/build.prop", "//example.invalid", "/api/accounts",
            "https://example.com$proxy", proxy.replace(id, id.reversed()), "$proxy&next=link",
            "$proxy#fragment", "$proxy\n", "data:image/svg+xml;base64,PD4=", "data:text/html;base64,PD4="
        )) assertNull(unsafe, readerImageSource(unsafe, id, true))
        assertEquals("data:image/png;base64,QUI=", readerImageSource("data:image/png;base64,QUI=", id, false))
    }

    @Test fun htmlIsRenderedAsOfflineBlocksWithSafeLinksAndFormatting() {
        val html = """<style>HIDDEN</style><p><b>Before</b> <a href="https://example.org">link</a></p>
            <img src="$proxy" alt="envelope" width="200">
            <script>HIDDEN()</script><iframe src="https://invalid.example">HIDDEN</iframe>
            <p>After <a href="intent://unsafe">bad</a></p>"""
        val blocks = readerBlocks(html, "", "", id, true, Color.Blue) { fail() }
        val text = blocks.filterIsInstance<ReaderText>()
        assertEquals(2, text.size)
        assertTrue(text.first().value.text.contains("Before link"))
        assertTrue(text.first().value.spanStyles.isNotEmpty())
        assertEquals(1, text.first().value.getLinkAnnotations(0, text.first().value.length).size)
        assertTrue(text.none { it.value.text.contains("HIDDEN") })
        assertEquals(0, text.last().value.getLinkAnnotations(0, text.last().value.length).size)
        assertEquals("envelope", (blocks[1] as ReaderImage).alt)
        assertEquals(200, (blocks[1] as ReaderImage).width)
        val blocked = readerBlocks(html, "", "", id, false, Color.Blue) {}
        assertTrue(blocked.none { it is ReaderImage })
    }

    @Test fun readerPlainTextIsBoundedAndSearchMatchesIgnoreCase() {
        val plain = "MailFlow body 한국어\nmailflow subject"
        val text = readerBlocks("", plain, "", id, false, Color.Blue) {}.single() as ReaderText
        assertEquals(plain, text.value.text)
        assertEquals(2, findMatches(text.value.text, "mailFLOW").size)
        assertEquals(1, findMatches(text.value.text, "한국어").size)
        assertTrue(findMatches(plain, " ").isEmpty())
        val long = readerBlocks("", "x".repeat(500001), "", id, false, Color.Blue) {}
        assertTrue(long.filterIsInstance<ReaderText>().all { it.value.length <= 4096 })
        assertTrue((long.last() as ReaderText).value.text.contains("긴 메일의 일부만"))
    }

    @Test fun readerSearchSpansBlocksAndReportsItsLimit() {
        val blocks = listOf(
            ReaderText(androidx.compose.ui.text.AnnotatedString("Hel")),
            ReaderText(androidx.compose.ui.text.AnnotatedString("lo lo")),
        )
        val result = readerSearch(blocks, "Hello")
        assertEquals(1, result.matches.size)
        assertEquals(
            listOf(0 to (0 until 3), 1 to (0 until 2)),
            result.matches.single().parts,
        )
        assertFalse(result.truncated)
        val limited = readerSearch(blocks, "lo", limit = 1)
        assertEquals(1, limited.matches.size)
        assertTrue(limited.truncated)
    }

    @Test fun readerTextChunksPreserveSurrogatePairsAndFullText() {
        val text = "a".repeat(19_999) + "💌" + "b".repeat(25_002)
        val chunks = readerTextChunks(text, 20_000)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { it.isNotEmpty() && !it.last().isHighSurrogate() })
    }

    @Test fun imageLimitAndUnsupportedVisualsProduceVisibleNotices() {
        val images = (1..60).joinToString("") { """<img src="$proxy" alt="pic$it">""" } +
            """<img src="$proxy">"""
        val html = images + """<div style="background-image:url(https://example.org/bg.png)">Bg</div>
            <svg><title>Logo</title></svg>"""
        val blocks = readerBlocks(html, "", "", id, true, Color.Blue) {}
        assertEquals(60, blocks.count { it is ReaderImage })
        val text = blocks.filterIsInstance<ReaderText>().joinToString("\n") { it.value.text }
        assertTrue(text.contains("이미지가 많아 처음 60개까지만 표시됩니다."))
        assertTrue(text.contains("일부 배경 이미지와 CSS 효과는 보안상 원본 그대로 표시되지 않습니다."))
        assertTrue(text.contains("Logo"))
        assertTrue(text.contains("[이미지]"))
    }

    @Test fun blockedLinksExposeDestinationOnlyForSafeTargets() {
        val html = """<p><a href="//example.org/x">safe</a> <a href="javascript:alert(1)">bad</a></p>"""
        val block = readerBlocks(html, "", "", id, false, Color.Blue) {}.first() as ReaderText
        val annotations = block.value.getLinkAnnotations(0, block.value.length)
        assertEquals(1, annotations.size)
        assertEquals("https://example.org/x", readerLinkAt(block.value, annotations.single().start + 1))
        assertNull(readerLinkAt(block.value, block.value.length - 2))
    }

    @Test fun mailPreferencesAllowOnlyExactAddressOrDomainBoundary() {
        val prefs = json("imageWhitelist" to json("addresses" to JSONArray(listOf("test@elsewhere.org")),
            "domains" to JSONArray(listOf("example.org"))))
        assertFalse(readerAllowed(json(), "nobody@example.org"))
        assertFalse(readerAllowed(prefs, "someone@notexample.org"))
        assertFalse(readerAllowed(prefs, "someone@example.org.invalid"))
        assertTrue(readerAllowed(prefs, "somebody@a.EXAMPLE.org"))
        assertTrue(readerAllowed(prefs, "Test@Elsewhere.org"))
        assertTrue(readerAllowed(json("blockRemoteImages" to false), "a@b.org"))
    }

    @Test fun titleAndMimeCannotCauseUnsafePreview() {
        for (name in listOf("a.apk", "invoice.pdf\u202e.exe.", "image.png.svg", "card.html", "data.zip", "x.js")) {
            assertNull(attachmentPreviewKind(name, "image/png", 0))
            assertTrue(attachmentWarning(name, "image/png").isNotBlank())
        }
        assertNull(attachmentPreviewKind("named.txt", "text/html", 18))
        assertNull(attachmentPreviewKind("file.pdf", "application/pdf", 33L * MB))
        assertEquals(AttachmentKind.PDF, attachmentPreviewKind("file.pdf", "application/pdf", 1))
        assertEquals(AttachmentKind.IMAGE, attachmentPreviewKind("file.png", "image/png", 1))
        assertEquals(AttachmentKind.TEXT, attachmentPreviewKind("file.csv", "text/csv", 1))
    }

    @Test fun unknownSizeDownloadsCannotOverrunPreviewLimit() {
        val output = ByteArrayOutputStream()
        val limited = LimitedAttachmentStream(output, 3)
        limited.write(byteArrayOf(1, 2))
        assertThrows(IllegalArgumentException::class.java) { limited.write(byteArrayOf(3, 4)) }
        limited.write(3)
        assertThrows(IllegalArgumentException::class.java) { limited.write(4) }
        assertArrayEquals(byteArrayOf(1, 2, 3), output.toByteArray())
    }
}
