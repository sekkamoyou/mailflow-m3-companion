package dev.mailflow.m3

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MailHtmlDocumentTest {
    private val id = "281c9ffd-e37b-4ceb-91a0-8451e04b6eee"
    private val proxy = "/api/mail/messages/$id/image?u=https%3A%2F%2Fexample.com%2Fa.png&w=200"
    private val dataPng = "data:image/png;base64,QUI="

    private fun document(
        html: String,
        allowProxy: Boolean = true,
        dark: Boolean = false,
        darkCss: String = "",
        lightOnly: Boolean = false,
        background: String = "#101820",
        ink: String = "#e0e6ee",
        link: String = "#7c6af7"
    ) = mailHtmlDocument(html, id, allowProxy, dark, darkCss, lightOnly, background, ink, link)

    private fun styleBlock(doc: String, styleId: String): MatchResult =
        Regex("""<style id="$styleId"([^>]*)>([\s\S]*?)</style>""").find(doc)
            ?: error("missing style $styleId")

    @Test fun documentHasStrongCspAndMobileFrameRules() {
        val out = document("<p>Hello</p>")
        assertTrue(out.startsWith("<!DOCTYPE html>"))
        assertTrue(out.contains("https://mail.invalid"))
        assertTrue(out.contains("default-src 'none'"))
        assertTrue(out.contains("script-src 'none'"))
        assertTrue(out.contains("object-src 'none'"))
        assertTrue(out.contains("frame-src 'none'"))
        assertTrue(out.contains("form-action 'none'"))
        assertTrue(out.contains("base-uri 'none'"))
        assertTrue(out.contains("style-src 'unsafe-inline'"))
        assertTrue(out.contains("img-src 'self' https://mail.invalid data:"))
        assertFalse(out.contains("img-src https:"))
        assertFalse(out.contains("script-src 'unsafe-inline'"))
        assertTrue(out.contains("id=\"mf-scale-wrapper\""))
        assertTrue(out.contains("img { max-width: 100% !important; height: auto !important; }"))
        assertTrue(out.contains("overflow-x: auto"))
        assertFalse(out.contains("overflow: hidden"))
        assertFalse(out.contains("data-mf-wide"))
        assertTrue(out.contains("max-width: 100% !important;"))
        assertTrue(out.contains("td, th { min-width: 0 !important; }"))
    }

    @Test fun stripsActiveAndFramingMarkupAndEventHandlers() {
        val out = document(
            """<base href="https://evil.invalid/"><meta http-equiv="refresh" content="0;url=https://evil.invalid">
            <script>alert(1)</script><style>p{color:#123}</style>
            <form action="https://evil.invalid"><p>Form body</p><input name="x"><button>Send</button></form>
            <iframe src="https://evil.invalid">frame text</iframe>
            <object data="https://evil.invalid/x"></object><embed src="https://evil.invalid/y">
            <p onclick="alert(2)" onmouseover="alert(3)" style="color:#111">Safe text</p>"""
        )
        assertFalse(out.contains("<script"))
        assertFalse(out.contains("alert(1)"))
        assertFalse(out.contains("<form"))
        assertFalse(out.contains("<input"))
        assertFalse(out.contains("<iframe"))
        assertFalse(out.contains("<object"))
        assertFalse(out.contains("<embed"))
        assertFalse(out.contains("onclick"))
        assertFalse(out.contains("onmouseover"))
        assertFalse(out.contains("evil.invalid"))
        assertFalse(Regex("""<base\b""", RegexOption.IGNORE_CASE).containsMatchIn(out))
        assertFalse(Regex("""<meta(?! charset| name="viewport"| name="color-scheme"| http-equiv="Content-Security-Policy")""").containsMatchIn(out))
        assertTrue(out.contains("Safe text"))
        assertTrue(out.contains("Form body"))
        assertFalse(out.contains("<button"))
        assertFalse(out.contains("<input"))
        assertTrue(out.contains("<style>p{color:#123}</style>"))
    }

    @Test fun preservesHiddenRoleAndInlineStylesAlongsideMediaCss() {
        val out = document(
            """<div role="note" hidden style="color:#123; background-image:url('$proxy')" aria-label="Note">x</div>
            <style>@media (max-width: 480px){ .x { display: block !important; } }</style>"""
        )
        val element = Jsoup.parse(out).selectFirst("div[role=note]")!!
        assertTrue(element.hasAttr("hidden"))
        assertEquals("note", element.attr("role"))
        assertEquals("Note", element.attr("aria-label"))
        assertTrue(element.attr("style").contains("color:#123"))
        assertTrue(element.attr("style").contains(proxy))
        assertTrue(out.contains("@media (max-width: 480px)"))
    }

    @Test fun mediaRestrictionsOnSeparateSheetsStayIntact() {
        val out = document("""<style media="print">.content{display:none}</style>
            <style media="(max-width:480px)">.content{color:green}</style><p class="content">Receipt</p>""")
        val doc = Jsoup.parse(out)
        assertEquals(".content{display:none}", doc.selectFirst("style[media=print]")?.data()?.trim())
        assertTrue(doc.select("style").any { it.attr("media") == "(max-width:480px)" && it.data().contains("green") })
    }

    @Test fun keepsXhtmlStyleCdataAndMediaQueries() {
        val out = document(
            """<!DOCTYPE html><html xmlns="http://www.w3.org/1999/xhtml"><head>
            <title>Hidden title</title>
            <style type="text/css"><![CDATA[
              @media (max-width: 500px) { .wide { width: 100% !important; } }
              .pic { background-image: url("$proxy"); }
            ]]></style></head><body><p class="wide pic">Hi</p></body></html>"""
        )
        val css = Regex("""<style>([\s\S]*?)</style>""").find(out)!!.groupValues[1]
        assertTrue(css.contains("@media (max-width: 500px)"))
        assertTrue(css.contains("width: 100% !important"))
        assertTrue(css.contains(proxy))
        assertFalse(css.contains("CDATA"))
        assertFalse(out.contains("Hidden title"))
    }

    @Test fun linksReuseReaderLinkAndOpenSafely() {
        val out = document(
            """<a href="//example.org/a?q=1" title="ok">good</a>
            <a href="javascript:alert(1)">bad</a>
            <a href="mailto:amy@example.org?subject=Hi">mail</a>"""
        )
        val doc = Jsoup.parse(out)
        val links = doc.select("a")
        assertEquals(3, links.size)
        assertEquals("https://example.org/a?q=1", links[0].attr("href"))
        assertEquals("noopener noreferrer", links[0].attr("rel"))
        assertEquals("_blank", links[0].attr("target"))
        assertFalse(links[1].hasAttr("href"))
        assertEquals("mailto:amy@example.org?subject=Hi", links[2].attr("href"))
        assertFalse(out.contains("javascript:"))
    }

    @Test fun imagesAndBackgroundsAllowOnlyCurrentProxyOrRasterData() {
        val html = """<img src="$proxy" alt="proxied" width="200">
            <img src="$dataPng" alt="inline">
            <img src="https://evil.invalid/x.png" alt="remote">
            <img src="/api/mail/messages/${id.reversed()}/image?u=x" alt="other">
            <img src="data:image/svg+xml;base64,PD4=" alt="vector">
            <img src="$proxy" srcset="https://evil.invalid/a 1x, $proxy 2x" alt="responsive">
            <table background="$proxy"><tr><td background="$dataPng">Cell</td>
            <td background="https://evil.invalid/bg.png">Bad bg</td></tr></table>"""
        val doc = Jsoup.parse(document(html))
        val images = doc.select("img")
        assertEquals(proxy, images[0].attr("src"))
        assertEquals(dataPng, images[1].attr("src"))
        assertFalse(images[2].hasAttr("src"))
        assertEquals("remote", images[2].attr("alt"))
        assertFalse(images[3].hasAttr("src"))
        assertFalse(images[4].hasAttr("src"))
        assertFalse(images[5].attr("srcset").contains("evil"))
        assertTrue(images[5].attr("srcset").contains(proxy))
        assertEquals(proxy, doc.selectFirst("table")!!.attr("background"))
        assertEquals(dataPng, doc.select("td")[0].attr("background"))
        assertFalse(doc.select("td")[1].hasAttr("background"))

        val blocked = Jsoup.parse(document(html, allowProxy = false))
        assertFalse(blocked.select("img").any { it.attr("src").startsWith("/api/") })
        assertEquals(dataPng, blocked.select("img")[1].attr("src"))
        assertFalse(blocked.selectFirst("table")!!.hasAttr("background"))
    }

    @Test fun cssUrlsPreserveSafeBackgroundImagesAndBlockRemoteLoads() {
        val css = """
            @import url("https://evil.invalid/site.css");
            .a { background: url("https://evil.invalid/track.png") no-repeat; color: #123; }
            .b { background-image: url("$proxy"); }
            .c { background: url('$dataPng'); }
            .d { background: url("data:image/svg+xml;base64,PD4="); }
            .e { background: url(//evil.invalid/x); }
        """
        val out = document(
            """<style>$css</style><p style="background-image:url('$proxy'); color:#222">x</p>"""
        )
        assertFalse(out.contains("@import"))
        assertFalse(out.contains("evil.invalid"))
        assertTrue(out.contains("background-image: url(\"$proxy\")") ||
            Jsoup.parse(out).select("p").attr("style").contains(proxy))
        assertFalse(out.contains("image/svg+xml"))
        val p = Jsoup.parse(out).selectFirst("p")!!
        assertTrue(p.attr("style").contains(proxy))
        assertTrue(p.attr("style").contains("color:#222"))
    }

    @Test fun darkAndLightStylesFollowWebFrameSemantics() {
        val light = document("<p>Hi</p>", dark = false)
        val lightOn = styleBlock(light, "mf-frame-light")
        val darkOff = styleBlock(light, "mf-frame-dark")
        val senderOff = styleBlock(light, "mf-sender-dark")
        assertEquals("", lightOn.groupValues[1])
        assertTrue(lightOn.groupValues[2].contains("background-color: #ffffff !important"))
        assertTrue(lightOn.groupValues[2].contains("color: #1a1a1a"))
        assertTrue(lightOn.groupValues[2].contains("a { color: #6366f1; }"))
        assertTrue(darkOff.groupValues[1].contains("media=\"not all\""))
        assertTrue(senderOff.groupValues[1].contains("media=\"not all\""))
        assertTrue(light.contains("<meta name=\"color-scheme\" content=\"only light\">"))

        val dark = document(
            "<p>Hi</p>", dark = true,
            darkCss = "@media (min-width: 0px){.a{color:#eee}}",
            background = "#101820", ink = "#e0e6ee", link = "#7c6af7"
        )
        assertTrue(styleBlock(dark, "mf-frame-light").groupValues[1].contains("media=\"not all\""))
        val darkOn = styleBlock(dark, "mf-frame-dark")
        assertEquals("", darkOn.groupValues[1])
        assertTrue(darkOn.groupValues[2].contains("background-color: #101820; color-scheme: dark;"))
        assertTrue(darkOn.groupValues[2].contains("color: #e0e6ee;"))
        assertTrue(darkOn.groupValues[2].contains("a { color: #7c6af7; }"))
        assertFalse(darkOn.groupValues[2].contains("background-color: #101820; color-scheme: dark; color: #e0e6ee !important"))
        val sender = styleBlock(dark, "mf-sender-dark")
        assertEquals("", sender.groupValues[1])
        assertTrue(sender.groupValues[2].contains("@media (min-width: 0px){.a{color:#eee}}"))
        assertTrue(dark.contains("<meta name=\"color-scheme\" content=\"dark\">"))
        val content = dark.indexOf("<p>Hi</p>")
        val base = dark.indexOf("/* Injected AFTER email HTML")
        val lightIdx = dark.indexOf("<style id=\"mf-frame-light\"")
        val darkIdx = dark.indexOf("<style id=\"mf-frame-dark\"")
        val senderIdx = dark.indexOf("<style id=\"mf-sender-dark\"")
        assertTrue(content in 0 until base && base < lightIdx && lightIdx < darkIdx && darkIdx < senderIdx)
    }

    @Test fun lightOnlyForcesLightAndInvalidPaletteFallsBack() {
        val out = document(
            "<p>Hi</p>", dark = true, darkCss = "p{color:#eee}", lightOnly = true,
            background = "red;}</style><p>injected", ink = "#xyz", link = "#"
        )
        assertTrue(styleBlock(out, "mf-frame-light").groupValues[1].isEmpty())
        assertTrue(styleBlock(out, "mf-frame-dark").groupValues[1].contains("media=\"not all\""))
        assertEquals("", styleBlock(out, "mf-sender-dark").groupValues[2])
        assertFalse(out.contains("injected"))
        assertTrue(out.contains("<meta name=\"color-scheme\" content=\"only light\">"))

        val fallback = document(
            "<p>Hi</p>", dark = true, background = "bad", ink = "bad", link = "bad"
        )
        val darkCss = styleBlock(fallback, "mf-frame-dark").groupValues[2]
        assertTrue(darkCss.contains("background-color: #0f0f11;"))
        assertTrue(darkCss.contains("color: #e8e8f0;"))
        assertTrue(darkCss.contains("a { color: #8b7cf8; }"))
    }

    @Test fun senderDarkCssCannotCloseItsStyleOrLoadExternalResources() {
        val closed = document("<p>x</p>", dark = true, darkCss = "p{color:#eee}</style><p>injected")
        assertEquals("", styleBlock(closed, "mf-sender-dark").groupValues[2])
        assertFalse(closed.contains("injected"))

        val external = document(
            "<p>x</p>", dark = true,
            darkCss = "@import url(https://evil.invalid/a.css); @media (max-width:500px){p{color:url(https://evil.invalid/x)}}"
        )
        val sender = styleBlock(external, "mf-sender-dark").groupValues[2]
        assertFalse(sender.contains("evil.invalid"))
        assertFalse(sender.contains("@import"))
        assertTrue(sender.contains("@media (max-width:500px)"))
    }

    @Test fun svgIsReplacedBySafeTextAlternative() {
        val out = document(
            """<p>Before</p><svg aria-label="Chart"><title>Hidden</title><script>alert(1)</script>
            <text>12%</text></svg><svg><text>Only text</text></svg><p>After</p>"""
        )
        assertFalse(out.contains("<svg"))
        assertFalse(out.contains("alert(1)"))
        assertFalse(out.contains("<text"))
        assertTrue(out.contains("Chart"))
        assertTrue(out.contains("Only text"))
    }

    @Test fun malformedOrOversizedInputsFailSafely() {
        assertTrue(runCatching { mailHtmlDocument("x".repeat(8_000_001), id, true, false, "", false, "#fff", "#fff", "#fff") }.isFailure)
        val out = document("<p>before<script>bad()</script><img src=\"https://evil.invalid/x\" onerror=\"bad2()\">after")
        assertFalse(out.contains("bad()"))
        assertFalse(out.contains("bad2"))
        assertFalse(out.contains("evil.invalid"))
        assertTrue(out.contains("before"))
        assertTrue(out.contains("after"))
    }

    @Test fun blockedRemoteImagesReserveTheirSlotWithoutAcceptingArbitrarySvg() {
        // The server uses encodeURIComponent on a fixed blank rectangle in blockRemoteImages.
        fun rect(w: Int, h: Int, extra: String = "") = "data:image/svg+xml," + encode(
            """<svg xmlns="http://www.w3.org/2000/svg" width="$w" height="$h"><rect width="100%" height="100%" fill="#e8e8e8"/>$extra</svg>""")
        val html = """<img src="${rect(600, 200)}" alt="Banner" onload="oops()">
            <img src="${rect(300, 150)}" style="width:100%;display:block">
            <img src="${rect(600, 200, "<image href='https://example.invalid'/>")}">
            <img src="${rect(600, 0)}"><img src="${rect(1, 99999)}">"""
        val doc = Jsoup.parse(document(html, allowProxy = false))
        val slots = doc.select("[data-mf-placeholder]")
        assertEquals(2, slots.size)
        assertEquals("Banner", slots[0].attr("aria-label"))
        assertTrue(slots[0].attr("style").contains("width:600px"))
        assertTrue(slots[1].attr("style").contains("width:100%"))
        assertFalse(doc.outerHtml().contains("oops"))
        assertTrue(doc.select("svg, [src], [srcset]").isEmpty())
    }
}
