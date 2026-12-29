package dev.mailflow.m3

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

class A5RDReaderSemanticsTest {
    private val id = "281c9ffd-e37b-4ceb-91a0-8451e04b6eee"
    private val proxy = "/api/mail/messages/$id/image?u=https%3A%2F%2Fexample.com%2Fa.png&w=200"

    private fun document(
        html: String,
        dark: Boolean = false,
        darkCss: String = "",
        lightOnly: Boolean = false,
        background: String = "#101820",
        ink: String = "#e0e6ee",
        link: String = "#7c6af7"
    ) = mailHtmlDocument(html, id, true, dark, darkCss, lightOnly, background, ink, link)

    private fun colorProperty(style: String, name: String): Color? {
        val value = Regex("""(?:^|;)\s*${Regex.escape(name)}\s*:\s*(#[0-9a-fA-F]{6})""")
            .find(style)?.groupValues?.get(1) ?: return null
        return parseReaderColor(value)
    }

    @Test fun darkHtmlTurnsInlineBlackTextLightAndLightBackgroundsDark() {
        val out = document(
            """<table bgcolor="#ffffff"><tr><td style="background-color:#ffffff; color:#111111">
               <p style="color:#000">Dark ink</p><a href="https://example.org/x" style="color:#0000ff">Link</a>
               </td></tr></table>""",
            dark = true
        )
        val doc = Jsoup.parse(out)
        val cell = doc.selectFirst("td")!!
        val cellStyle = cell.attr("style")
        val cellBg = colorProperty(cellStyle, "background-color")!!
        val cellInk = colorProperty(cellStyle, "color")!!
        assertTrue(cellBg.luminance() < 0.35f)
        assertTrue(contrastRatio(cellInk, cellBg) >= 4.5f)
        val tableBg = parseReaderColor(doc.selectFirst("table")!!.attr("bgcolor"))!!
        assertEquals(cellBg, tableBg.copy(alpha = 1f))

        val paragraph = doc.selectFirst("p")!!
        val ink = colorProperty(paragraph.attr("style"), "color")!!
        assertTrue(contrastRatio(ink, cellBg) >= 4.5f)

        val anchorStyle = doc.selectFirst("a")!!.attr("style")
        val linkInk = colorProperty(anchorStyle, "color")!!
        assertTrue(contrastRatio(linkInk, cellBg) >= 4.5f)
    }

    @Test fun darkHtmlPreservesSenderHiddenTextAndLeavesLightModeUntouched() {
        val hidden = """<p style="color:#ffffff; background-color:#ffffff">Preview</p>"""
        val dark = Jsoup.parse(document(hidden, dark = true))
        val style = dark.selectFirst("p")!!.attr("style")
        val bg = colorProperty(style, "background-color")!!
        val fg = colorProperty(style, "color")!!
        assertTrue("sender-hidden text must stay hidden", contrastRatio(fg, bg) < 1.5f)

        val light = document("""<p style="color:#111111; background-color:#ffffff">As sent</p>""", dark = false)
        val lightDoc = Jsoup.parse(light)
        val lightStyle = lightDoc.selectFirst("p")!!.attr("style")
        assertTrue(lightStyle.contains("color:#111111"))
        assertTrue(lightStyle.contains("background-color:#ffffff"))
    }

    @Test fun darkHtmlRecolorsSimpleStyleSheetsAndKeepsSenderDarkDesignUntouched() {
        val html = """<style>.card { background-color: #fff; color: #111; }</style>
            <p class="card">Styled</p>"""
        val out = document(html, dark = true)
        val css = Jsoup.parse(out).selectFirst("style")!!.data()
        assertTrue(css.contains("background-color:"))
        assertFalse(css.contains("#fff"))
        assertFalse(css.contains("#111"))

        val senderDark = document(html, dark = true, darkCss = ".card{color:#eee;background-color:#222}")
        val sheet = Jsoup.parse(senderDark).select("style").first { it.data().contains(".card") }!!
        assertTrue(sheet.data().contains("background-color: #fff"))
        assertTrue(sheet.data().contains("color: #111"))
    }

    @Test fun linkTitleAlwaysShowsValidatedDestinationNotSenderClaim() {
        val out = document(
            """<a href="https://example.org/real" title="https://bank.example/login">
               <span title="https://bank.example/login">Safe</span></a>
            <a href="javascript:alert(1)" title="https://bank.example/login">Bad</a>"""
        )
        val doc = Jsoup.parse(out)
        val links = doc.select("a")
        assertEquals("https://example.org/real", links[0].attr("title"))
        assertFalse(links[0].selectFirst("span")!!.hasAttr("title"))
        assertFalse(links[1].hasAttr("href"))
        assertFalse(links[1].hasAttr("title"))
    }

    @Test fun frameCssConstrainsNestedTablesAndFixedWidthContainers() {
        val out = document(
            """<div style="width:900px"><table width="700"><tr><td><table width="600"><tr><td>Wide</td></tr></table></td></tr></table></div>"""
        )
        assertTrue(out.contains("#mf-scale-wrapper table, #mf-scale-wrapper div"))
        assertTrue(out.contains("max-width: 100% !important;"))
        assertTrue(out.contains("video { max-width: 100% !important; height: auto !important; }"))
    }

    private class RetryApi(private val failures: List<Throwable>) : MailApi {
        override val demo = false
        var calls = 0
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
            val failure = failures.getOrNull(calls)
            calls++
            if (failure != null) throw failure
            return json("html" to "<p>ok</p>")
        }
        override suspend fun download(path: String, output: OutputStream) = error("unexpected download")
    }

    @Test fun bodyRetryRetriesTransientAndStopsOnClientError() = runBlocking {
        val transient = RetryApi(listOf(
            ApiError(500, json("error" to "failed")),
            ApiError(404, json("error" to "not found"))
        ))
        val body = fetchMessageBodyWithRetry(transient, id, attempts = 2, delayMs = 1L)
        assertEquals("<p>ok</p>", body.str("html"))
        assertEquals(3, transient.calls)

        val client = RetryApi(listOf(ApiError(400, json("error" to "bad request"))))
        assertTrue(runCatching { fetchMessageBodyWithRetry(client, id, attempts = 2, delayMs = 1L) }.isFailure)
        assertEquals(1, client.calls)

        val exhausted = RetryApi(listOf(
            ApiError(503, json("error" to "busy")),
            ApiError(503, json("error" to "busy")),
            ApiError(503, json("error" to "busy"))
        ))
        assertTrue(runCatching { fetchMessageBodyWithRetry(exhausted, id, attempts = 2, delayMs = 1L) }.isFailure)
        assertEquals(3, exhausted.calls)
    }

    @Test fun darkRecolorHelpersKeepContrastAndHue() {
        val darkSurface = Color(0xFF0F0F11)
        val dark = darkBackgroundOf(Color.White, darkSurface)
        assertEquals(0f, dark.luminance() - darkSurface.luminance(), 0.02f)
        val red = Color(0xFFFF0000)
        val darkRed = darkBackgroundOf(red, darkSurface)
        assertTrue(darkRed.red > darkRed.green && darkRed.red > darkRed.blue)
        val text = darkTextFor(Color.Black, Color.White, dark)
        assertTrue(contrastRatio(text, dark) >= 4.5f)
        val css = recolorCssForDark(".x{background:url($proxy) no-repeat;color:#000}", darkSurface, darkSurface)
        assertTrue(css.contains("background:url($proxy) no-repeat"))
        val ink = parseReaderColor(Regex("""color:(#[0-9a-fA-F]{6})""").find(css)!!.groupValues[1])!!
        assertTrue(contrastRatio(ink, darkSurface) >= 4.5f)
        assertNotNull(darkBackgroundOf(Color.Black, darkSurface))
    }
}
