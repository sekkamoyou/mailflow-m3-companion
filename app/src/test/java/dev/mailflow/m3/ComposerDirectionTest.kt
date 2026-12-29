package dev.mailflow.m3

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextDirection
import org.junit.Assert.*
import org.junit.Test

class ComposerDirectionTest {
    @Test fun directionIsIndependentFromAlignmentAndDefaultsOff() {
        val plain = MailDocument("One\nTwo")
        assertEquals("One<br>Two", plain.toHtml())
        assertFalse(plain.toHtml().contains("dir="))
        assertEquals("", plain.directionAt(0))

        val centered = MailDocument("One\nTwo").block(Format.ALIGN, 0, 0, "center")
        val rtl = centered.setDirection(0, 0, "rtl")
        assertEquals("<p style=\"text-align:center\" dir=\"rtl\">One</p>Two", rtl.toHtml())
        assertEquals("rtl", rtl.directionAt(0))
        assertEquals("", rtl.directionAt(4))
        assertTrue(rtl.marks.any { it.kind == Format.ALIGN && it.value == "center" })
        assertTrue(rtl.marks.any { it.kind == Format.DIRECTION && it.value == "rtl" })

        val parsed = MailDocument.fromHtml(rtl.toHtml())
        assertEquals("rtl", parsed.directionAt(0))
        assertTrue(parsed.marks.any { it.kind == Format.ALIGN && it.value == "center" })

        assertEquals("<p style=\"text-align:center\" dir=\"ltr\">One</p>Two", rtl.setDirection(0, 0, "ltr").toHtml())
        assertEquals("<p style=\"text-align:center\" dir=\"auto\">One</p>Two", rtl.setDirection(0, 0, "auto").toHtml())
        assertSame(rtl, rtl.setDirection(0, 0, "sideways"))
        assertEquals("<div style=\"text-align:center\">One</div>Two", rtl.setDirection(0, 0, "").toHtml())

        val viaBlock = plain.block(Format.DIRECTION, 0, 0, "rtl")
        assertEquals("<p dir=\"rtl\">One</p>Two", viaBlock.toHtml())
        assertSame(viaBlock, viaBlock.block(Format.DIRECTION, 0, 0, "rtl"))
        assertEquals("One<br>Two", viaBlock.clearMark(Format.DIRECTION, 0, 3).toHtml())

        val multi = MailDocument("One\nTwo\nThree").setDirection(0, 6, "rtl")
        assertEquals("<p dir=\"rtl\">One</p><p dir=\"rtl\">Two</p>Three", multi.toHtml())
        assertEquals("", multi.directionAt(8))
    }

    @Test fun longListSelectionStopsAtTheNextParagraph() {
        val items = (1..2000).joinToString("\n") { "• item $it" }
        val document = MailDocument("Heading\n$items\nAfter")
        val directed = document.setDirection(15, items.length - 8, "rtl")
        assertEquals(2000, directed.marks.count { it.kind == Format.DIRECTION })
        assertEquals("", directed.directionAt(0))
        assertEquals("rtl", directed.directionAt(8))
        assertEquals("", directed.directionAt(document.text.length))
        assertSame(directed, directed.setDirection(15, 15, "rtl"))
        assertTrue(directed.setDirection(15, 15, "").marks.isEmpty())
    }

    @Test fun headingsTakeDirectionWithoutLosingTheirLevelOrAlignment() {
        val heading = MailDocument("Title\nBody")
            .setDirection(0, 0, "rtl")
            .block(Format.HEADING, 0, 0, "2")
            .block(Format.ALIGN, 0, 0, "center")
        assertEquals("<h2 style=\"text-align:center\" dir=\"rtl\">Title</h2>Body", heading.toHtml())
        val parsed = MailDocument.fromHtml(heading.toHtml())
        assertEquals("Title\nBody", parsed.text)
        assertEquals("rtl", parsed.directionAt(0))
        assertTrue(parsed.marks.any { it.kind == Format.HEADING && it.value == "2" })
        assertTrue(parsed.marks.any { it.kind == Format.ALIGN && it.value == "center" })
    }

    @Test fun listsKeepTheirOwnDirectionAndNestedListsTakeTheirs() {
        val made = MailDocument("One").setDirection(0, 0, "rtl").list(0, 0, ordered = false)
        assertEquals("<ul dir=\"rtl\"><li>One</li></ul>", made.toHtml())
        val ordered = MailDocument("Step").setDirection(0, 0, "auto").list(0, 0, ordered = true)
        assertEquals("<ol dir=\"auto\"><li>Step</li></ol>", ordered.toHtml())

        val plainList = MailDocument("• One\n• Two")
        assertEquals("<ul><li>One</li><li>Two</li></ul>", plainList.toHtml())
        val picked = plainList.setDirection(8, 8, "rtl")
        assertEquals("<ul dir=\"rtl\"><li>One</li><li>Two</li></ul>", picked.toHtml())
        assertEquals("rtl", picked.directionAt(0))
        assertEquals("rtl", picked.directionAt(8))

        val nested = MailDocument("• One\n  • Two").setDirection(10, 10, "rtl")
        assertEquals("<ul><li>One<ul dir=\"rtl\"><li>Two</li></ul></li></ul>", nested.toHtml())
        assertEquals("", nested.directionAt(0))
        assertEquals("rtl", nested.directionAt(10))

        val mixed = MailDocument(
            "• One\n• Two",
            listOf(
                Mark(0, 5, Format.DIRECTION, "ltr"),
                Mark(6, 11, Format.DIRECTION, "rtl")
            )
        )
        assertEquals("<ul dir=\"ltr\"><li>One</li><li>Two</li></ul>", mixed.toHtml())
    }

    @Test fun importedDirectionsAreNormalizedAllowlistedAndKeptOnRoundTrip() {
        val html = "<h1 dir=\"auto\">Title</h1><p dir=\"rtl\">One</p>" +
            "<ol dir=\"rtl\"><li><p>Step</p></li></ol><p dir=\"ltr\">Two</p>"
        val doc = MailDocument.fromHtml(html)
        assertEquals(html, doc.toHtml())
        assertEquals("auto", doc.directionAt(0))
        assertEquals("rtl", doc.directionAt(doc.text.indexOf("One")))
        assertEquals("ltr", doc.directionAt(doc.text.indexOf("Two")))

        val list = MailDocument.fromHtml("<ul dir=\"auto\"><li>Item</li></ul>")
        assertEquals("<ul dir=\"auto\"><li>Item</li></ul>", list.toHtml())
        assertEquals("<ul dir=\"auto\"><li>Item</li></ul>", list.copy(source = null).toHtml())

        assertEquals("<p dir=\"rtl\">One</p>", MailDocument.fromHtml("<p dir=\" RTL \">One</p>").toHtml())
        assertEquals(
            "<p>One</p><p>Two</p>",
            MailDocument.fromHtml("<p dir=\"sideways\">One</p><p dir=\"\">Two</p>").toHtml()
        )
        val validated = validateMailHtmlSource("<p dir=\"rtl\">Safe</p>")
        assertEquals("<p dir=\"rtl\">Safe</p>", validated.document!!.toHtml())

        val unsafeMark = MailDocument("One", listOf(Mark(0, 3, Format.DIRECTION, "rtl\" onclick=\"bad")))
        assertFalse(unsafeMark.toHtml().contains("onclick"))
        assertFalse(unsafeMark.toHtml().contains("dir="))
    }

    @Test fun directionRendersInComposeAndCarriesIntoTheNextParagraphWhenTyping() {
        fun visualDirection(value: String): TextDirection? =
            MailDocument("One").setDirection(0, 0, value).visual(Color.Black)
                .paragraphStyles.firstOrNull()?.item?.textDirection

        assertEquals(TextDirection.Rtl, visualDirection("rtl"))
        assertEquals(TextDirection.Ltr, visualDirection("ltr"))
        assertEquals(TextDirection.Content, visualDirection("auto"))
        assertNull(MailDocument("One").visual(Color.Black).paragraphStyles.firstOrNull())

        val base = MailDocument("One").setDirection(0, 0, "rtl")
        val next = base.typed("One\nTwo", 7, null)
        assertEquals("<p dir=\"rtl\">One</p><p dir=\"rtl\">Two</p>", next.toHtml())
        val split = base.typed("On\ne", 3, null)
        assertEquals("<p dir=\"rtl\">On</p><p dir=\"rtl\">e</p>", split.toHtml())
        val plain = MailDocument("One").typed("One\nTwo", 7, null)
        assertFalse(plain.toHtml().contains("dir="))
    }

    @Test fun clipboardTemplatesAndLockDraftKeepDirection() {
        val pasted = pastedFragment("<p dir=\"rtl\">مرحبا <b>بكم</b></p>", null)
        assertEquals("rtl", pasted.directionAt(0))
        assertTrue(pasted.toHtml().contains("dir=\"rtl\""))

        val linked = pastedFragment("<p dir=\"rtl\">https://example.org</p>", null)
        assertEquals("rtl", linked.directionAt(0))
        assertTrue(linked.marks.any { it.kind == Format.LINK })
        assertTrue(linked.marks.any { it.kind == Format.DIRECTION && it.value == "rtl" })

        val inserted = pasteInto(MailDocument("Above\nBelow"), 6, 11, "<p dir=\"auto\">جديد</p>", "جديد")
        assertEquals("auto", inserted.directionAt(6))
        assertTrue(inserted.toHtml().contains("dir=\"auto\""))

        val form = MailForm(
            sender = null, to = "", cc = "", bcc = "", subject = "Dir",
            document = MailDocument("One\nTwo").setDirection(0, 0, "rtl").setDirection(4, 4, "auto"),
            files = emptyList(), signature = false
        )
        val whole = templateFromForm(form, null)
        assertEquals("rtl", whole.content.directionAt(0))
        assertEquals("auto", whole.content.directionAt(4))
        val sliced = templateFromForm(form, androidx.compose.ui.text.TextRange(0, 3))
        assertEquals("<p dir=\"rtl\">One</p>", sliced.content.toHtml())

        val template = fillSnippet(json(
            "body" to "<p dir=\"rtl\">{{contact.givenName}}</p><p dir=\"auto\">Two</p>"
        ), json("first_name" to "Jin"))
        assertEquals("rtl", template.content.directionAt(0))
        assertEquals("auto", template.content.directionAt(template.content.text.indexOf("Two")))
        assertTrue(template.content.toHtml().contains("<p dir=\"rtl\">Jin</p>"))

        val document = MailDocument(
            "One\nTwo",
            listOf(
                Mark(0, 3, Format.DIRECTION, "rtl"),
                Mark(4, 7, Format.DIRECTION, "auto")
            )
        )
        val lockedForm = form.copy(document = document)
        val data = encodeLockDraft(
            ComposeSeed(mode = "new"), lockedForm, null,
            dirty = false, uncertainSave = false, deferredNames = false, draftParts = emptyMap()
        )
        val decoded = decodeLockDraft(data)
        assertNotNull(decoded)
        assertEquals(document, decoded!!.session!!.form.document)
        assertEquals("<p dir=\"rtl\">One</p><p dir=\"auto\">Two</p>", decoded.session!!.form.document.toHtml())
    }
}
