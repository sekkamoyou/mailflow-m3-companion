package dev.mailflow.m3

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.util.Base64
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AttachmentPreviewTest {
    @get:Rule val compose = createComposeRule()

    private val id = "281c9ffd-e37b-4ceb-91a0-8451e04b6eee"

    private class Fixture(val content: ByteArray, val remote: JSONObject? = null) : MailApi {
        override val demo = false
        val downloads = CopyOnWriteArrayList<String>()
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            check(path.endsWith("/body?remoteImages=1"))
            return checkNotNull(remote)
        }
        override suspend fun download(path: String, output: OutputStream) {
            downloads.add(path)
            output.write(content)
        }
    }

    @Test fun onlyStoredMessagesOfferAnArchiveDownload() {
        val api = Fixture(byteArrayOf())
        val messageId = mutableStateOf("")
        val files = listOf("a", "b").map {
            AttachmentFile("$it.txt", "/attachments/$it", "text/plain", 10L)
        }
        compose.setContent {
            MaterialTheme { AttachmentList(api, messageId.value, files, true) { _, _ -> error("Unexpected download") } }
        }
        compose.onNodeWithText("a.txt").assertIsDisplayed()
        compose.onNodeWithText("모두 저장 (.zip)").assertDoesNotExist()
        compose.runOnIdle { messageId.value = id }
        compose.onNodeWithText("모두 저장 (.zip)").assertIsDisplayed()
        assertTrue(api.downloads.isEmpty())
    }

    @Test fun dataTableDisplaysAndSearchRevealsTheMatchingCell() {
        val api = Fixture(byteArrayOf())
        val body = json("html" to """<table>
          <tr><th>Subject</th><th>Count</th><th>Region</th><th>Contact</th></tr>
          <tr><td>A</td><td>4</td><td>North</td><td>Rebecca</td></tr></table>""")
        val search = mutableStateOf("")
        val browser = MailFrameProbe { compose.waitForIdle() }
        compose.setContent {
            browser.root = LocalView.current
            MaterialTheme {
                MessageContent(api, json("id" to id, "subject" to "Schedule"), body, {}, search = search.value)
            }
        }
        browser.assertInDocument("Subject")
        browser.assertInDocument("Count")
        browser.assertInDocument("Rebecca")
        compose.runOnIdle { search.value = "rebecca" }
        compose.waitUntil(10000) { compose.onNodeWithText("1 / 1").isDisplayed() }
        browser.assertIsolated()
        compose.onNodeWithContentDescription("대소문자 구분").performClick()
        compose.waitUntil(10000) { compose.onNodeWithText("일치하는 내용이 없습니다.").isDisplayed() }
        compose.runOnIdle { search.value = "Rebecca" }
        compose.waitUntil(10000) { compose.onNodeWithText("Rebecca").isDisplayed() }
        compose.onNodeWithText("1 / 1").assertIsDisplayed()
        assertTrue(api.downloads.isEmpty())
    }

    @Test fun gallerySkipsUnsafeFilesAndSavesOnlyTheSelectedItem() {
        val api = Fixture("Sample text".toByteArray())
        val files = listOf("first.txt", "private.apk", "last.txt").map {
            AttachmentFile(it, "/attachments/$it", "text/plain", 11L)
        }
        val saved = mutableListOf<String>()
        compose.setContent { MaterialTheme { AttachmentList(api, id, files, true) { _, name -> saved.add(name) } } }
        compose.onNodeWithText("first.txt").performClick()
        compose.onNodeWithText("미리보기").performClick()
        compose.waitUntil(10000) { compose.onNodeWithText("Sample text").isDisplayed() }
        compose.onNodeWithContentDescription("다음 첨부 파일").performClick()
        compose.waitUntil(10000) { api.downloads.size == 2 }
        compose.onNodeWithText("첨부 파일 2 / 2").assertIsDisplayed()
        compose.onNodeWithContentDescription("저장 위치 선택").performClick()
        assertEquals(listOf("last.txt"), saved)
        assertEquals(listOf(files.first().path, files.last().path), api.downloads)
    }

    @Test fun animatedGifCanPauseAndZoomWithoutAnotherRequest() {
        // A two-frame 1x1 GIF alternating solid black and white. API 26/27 use the bounded
        // Movie-backed LegacyGifDrawable; API 28+ keeps ImageDecoder animation.
        val data = ByteArrayOutputStream()
        fun bytes(vararg values: Int) = values.forEach { data.write(it) }
        data.write("GIF89a".toByteArray())
        bytes(1, 0, 1, 0, 0x80, 0, 0, 0, 0, 0, 255, 255, 255)
        bytes(0x21, 0xff, 11)
        data.write("NETSCAPE2.0".toByteArray())
        bytes(3, 1, 0, 0, 0)
        for (color in listOf(0x44, 0x4c)) {
            bytes(0x21, 0xf9, 4, 0, 20, 0, 0, 0)
            bytes(0x2c, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, color, 1, 0)
        }
        bytes(0x3b)
        val api = Fixture(data.toByteArray())
        val file = AttachmentFile("sample.gif", "/attachments/one", "image/gif", data.size().toLong())
        compose.setContent { MaterialTheme { AttachmentPreview(file, api, {}, {}) } }
        compose.waitUntil(10000) { compose.onNodeWithContentDescription("애니메이션 일시 정지").isDisplayed() }
        compose.onNodeWithContentDescription("애니메이션 일시 정지").performClick()
        compose.onNodeWithContentDescription("애니메이션 재생").assertIsDisplayed()
        compose.onNodeWithContentDescription("확대").performClick()
        compose.onNodeWithText("125%").performClick()
        compose.onNodeWithText("100%").assertIsDisplayed()
        assertEquals(listOf(file.path), api.downloads)
    }

    @Test fun untrustedPdfIsRenderedOnePageAtATime() {
        val output = ByteArrayOutputStream()
        val doc = PdfDocument()
        try {
            for (i in 1..2) {
                val page = doc.startPage(PdfDocument.PageInfo.Builder(200, 240, i).create())
                page.canvas.drawColor(if (i == 1) Color.BLUE else Color.RED)
                doc.finishPage(page)
            }
            doc.writeTo(output)
        } finally { doc.close() }
        val api = Fixture(output.toByteArray())
        val file = AttachmentFile("test.pdf", "/mail/messages/$id/attachments/1", "application/pdf", output.size().toLong())
        compose.setContent { MaterialTheme { AttachmentPreview(file, api, {}, {}) } }
        compose.waitUntil(20000) { compose.onAllNodesWithText("1 / 2").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("다음 페이지").performClick()
        compose.waitUntil(20000) { compose.onNodeWithContentDescription("test.pdf").isDisplayed() }
        compose.onNodeWithText("2 / 2").assertExists()
        assertEquals(listOf(file.path), api.downloads)
    }

    @Test fun inlineImagesWorkWithoutNetworkAndLoadingProxiedImagesRequiresAnExplicitChoice() {
        val output = ByteArrayOutputStream()
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.RED)
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        bitmap.recycle()
        val bytes = output.toByteArray()
        val data = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val message = json("id" to id, "subject" to "Test", "from_email" to "author@example.invalid")
        val path = "/mail/messages/$id/image?u=https%3A%2F%2Fexample.invalid%2Freal.png"
        val initial = json("hasBlockedRemoteImages" to true, "remoteImagesBlocked" to true,
            "html" to """<img alt="Inline logo" width="40" src="data:image/png;base64,$data">""")
        val remote = json("remoteImagesBlocked" to false, "remoteImagesProxied" to true,
            "html" to """<img alt="Remote logo" width="40" src="/api$path"><img src="https://example.invalid/never">""")
        val api = Fixture(bytes, remote)
        val browser = MailFrameProbe { compose.waitForIdle() }
        compose.setContent {
            browser.root = LocalView.current
            MaterialTheme { MessageContent(api, message, initial, {}) }
        }
        browser.assertPixels("Inline logo") { bm, area -> bm.colorBounds(area, Color.RED).width() > 10 }
        assertTrue(api.downloads.isEmpty())
        compose.onNodeWithText("이미지 표시").performClick()
        compose.onNodeWithText("이 메일에만 표시").performClick()
        compose.waitUntil(10000) { api.downloads.isNotEmpty() }
        browser.assertPixels("Remote logo") { bm, area -> bm.colorBounds(area, Color.RED).width() > 10 }
        assertEquals(listOf(path), api.downloads)
    }
}
