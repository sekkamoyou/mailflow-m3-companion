package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class RecipientInputTest {
    private fun JSONArray.recipients() = (0 until length()).map { getString(it) }
    private fun strings(vararg values: String) = JSONArray().apply { values.forEach { put(it) } }
    private fun account(
        id: String = "a",
        email: String = "me@a.test",
        autoCc: List<String> = emptyList(),
        autoBcc: List<String> = emptyList()
    ) = json(
        "id" to id, "email_address" to email,
        "auto_cc_addresses" to strings(*autoCc.toTypedArray()),
        "auto_bcc_addresses" to strings(*autoBcc.toTypedArray())
    )
    private val options = senders(listOf(account()))
    private val seed = ComposeSeed()

    @Test fun parsesMailtoPrefixesQueryFieldsAndEncodedNames() {
        assertEquals(listOf("support@example.com"), parseRecipientList("mailto:support@example.com").parts)
        assertEquals(listOf("support@example.com"), parseRecipientList("  MAILTO:support@example.com  ").parts)
        assertEquals(listOf("support@example.com"), parseRecipientList("MailTo: support@example.com").parts)
        assertEquals(listOf("support@example.com"), parseRecipientList("mailto://support@example.com").parts)
        assertEquals(listOf("support@example.com"), parseRecipientList("mailto:mailto:support@example.com").parts)
        assertEquals(listOf("support@example.com"), parseRecipientList("mailto:support@example.com?subject=Billing%20help&body=Hi").parts)
        assertEquals(listOf("support@example.com"), parseRecipientList("mailto:support@example.com?subject=Hello, world").parts)
        assertEquals(listOf("support@example.com"), parseRecipientList("mailto:?to=support@example.com&subject=Help").parts)
        assertEquals(
            listOf("alice@example.com", "bob+tag@example.com", "carol@example.com"),
            parseRecipientList("mailto:alice@example.com?to=bob+tag@example.com,carol@example.com&subject=Hello, world").parts
        )
        assertEquals(listOf("support@example.com"), parseRecipientList("mailto:support@example.com#section").parts)
        assertEquals(listOf("alice+tag@example.com"), parseRecipientList("mailto:alice%2Btag%40example.com").parts)
        assertEquals(listOf("Alice Smith <alice@example.com>"), parseRecipientList("mailto:Alice%20Smith%20%3Calice%40example.com%3E").parts)
        assertEquals(
            listOf("\"Smith, John\" <john@example.com>"),
            parseRecipientList("mailto:%22Smith%2C%20John%22%20%3Cjohn%40example.com%3E").parts
        )
        // Malformed percent encoding falls back to the raw text, like the web parser.
        assertEquals(listOf("bad%ZZ@example.com"), parseRecipientList("mailto:bad%ZZ@example.com").parts)
    }

    @Test fun parsesListsNamedAndAngleBracketedMailtoAndCopies() {
        val parsed = parseRecipientList(
            "mailto:a@example.com?cc=b@example.com,Carol%20%3Cc@example.com%3E&bcc=d+tag@example.com&subject=Hi"
        )
        assertEquals(listOf("a@example.com"), parsed.parts)
        assertEquals(listOf("b@example.com", "Carol <c@example.com>"), parsed.cc)
        assertEquals(listOf("d+tag@example.com"), parsed.bcc)
        assertTrue(parsed.strippedMailto)

        val repeated = parseRecipientList("mailto:a@example.com?CC=b@example.com&cc=&Bcc=c@example.com&bcc=d@example.com")
        assertEquals(listOf("b@example.com"), repeated.cc)
        assertEquals(listOf("c@example.com", "d@example.com"), repeated.bcc)

        val mixed = parseRecipientList(
            "mailto:a@example.com?cc=x@example.com, Bob <mailto:b@example.com?bcc=y@example.com>, <mailto:c@example.com?cc=z@example.com>"
        )
        assertEquals(listOf("a@example.com", "Bob <b@example.com>", "c@example.com"), mixed.parts)
        assertEquals(listOf("x@example.com", "z@example.com"), mixed.cc)
        assertEquals(listOf("y@example.com"), mixed.bcc)

        assertEquals(listOf("alice@example.com", "bob@example.com"),
            parseRecipientList("mailto:alice@example.com, mailto:bob@example.com").parts)
        assertEquals(listOf("alice@example.com", "bob@example.com"),
            parseRecipientList("mailto:alice@example.com?subject=Hi, mailto:bob@example.com?subject=Bye").parts)
        assertEquals(listOf("alice@example.com", "bob@example.com"),
            parseRecipientList("mailto:alice@example.com?subject=Hi\nbob@example.com").parts)
        assertEquals(listOf("support@example.com"), parseRecipientList("<mailto:support@example.com>").parts)
        assertEquals(listOf("Support <support@example.com>"),
            parseRecipientList("Support <mailto:support@example.com?subject=Hi>").parts)
        assertEquals(listOf("\"Smith, Jane\" <jane@example.com>"),
            parseRecipientList("\"Smith, Jane\" <mailto:jane@example.com>").parts)
        assertEquals(listOf("alice@example.com", "bob@example.com"),
            parseRecipientList("alice@example.com, mailto:bob@example.com").parts)

        assertEquals(emptyList<String>(), parseRecipientList("mailto:").parts)
        assertEquals(emptyList<String>(), parseRecipientList("mailto:?subject=Hello").parts)
        assertEquals(listOf("mailto@example.com"), parseRecipientList("mailto@example.com").parts)
        assertEquals(listOf("\"mailto: info\" <info@example.com>"),
            parseRecipientList("\"mailto: info\" <info@example.com>").parts)
        assertTrue(parseRecipientList("\"Smith").open)
        assertTrue(parseRecipientList("Jane <jane@example.com").open)
    }

    @Test fun keepsRecipientsAfterMailtoAndNeverLeaksBccIntoVisibleParts() {
        assertEquals(
            listOf("a@example.com", "Bob <b@example.com>"),
            parseRecipientList("mailto:a@example.com?subject=Hi, Bob <b@example.com>").parts
        )
        assertEquals(listOf("a@example.com", "b@example.com"),
            parseRecipientList("mailto:a@example.com?subject=Hi, b@example.com").parts)
        assertEquals(listOf("a@example.com", "\"Lee, Ann\" <ann@example.com>"),
            parseRecipientList("mailto:a@example.com, \"Lee, Ann\" <ann@example.com>").parts)
        assertEquals(listOf("a@example.com"),
            parseRecipientList("mailto:a@example.com?subject=Hello, world").parts)
        assertEquals(listOf("a@example.com"),
            parseRecipientList("mailto:a@example.com?subject=Re, bob@example.com said hi").parts)
        assertEquals(listOf("a@example.com", "b@example.com"),
            parseRecipientList("mailto:a@example.com, b@example.com?subject=Hi").parts)
        assertEquals(listOf("a@example.com", "b@example.com"),
            parseRecipientList("mailto:a@example.com, b%40example.com").parts)
        assertEquals(listOf("a@example.com", "b@example.com", "c@example.com"),
            parseRecipientList("mailto:a@example.com?to=b@example.com,c@example.com&subject=Hi").parts)
        assertEquals(listOf("a@example.com"),
            parseRecipientList("mailto:a@example.com?subject=x,b@example.com").parts)

        val list = "mailto:x@example.com, mailto:y@example.com?cc=b@example.com,z@example.com&bcc=h1@example.com,h2@example.com"
        val parsed = parseRecipientList(list)
        assertEquals(listOf("x@example.com", "y@example.com"), parsed.parts)
        assertEquals(listOf("b@example.com", "z@example.com"), parsed.cc)
        assertEquals(listOf("h1@example.com", "h2@example.com"), parsed.bcc)

        for (text in listOf(
            "mailto:a@example.com?bcc=h1@example.com,h2@example.com, b@example.com",
            "mailto:a@example.com?bcc=h1@example.com,h2@example.com,mailto:b@example.com",
            "Ann <a@example.com>, mailto:c@example.com?bcc=h1@example.com,h2@example.com",
            "mailto:c@example.com?bcc=h1@example.com,h2@example.com\nb@example.com"
        )) {
            val result = parseRecipientList(text)
            assertTrue(text, result.parts.none { it.contains("h1@") || it.contains("h2@") })
            assertEquals(text, listOf("h1@example.com", "h2@example.com"), result.bcc)
        }

        assertEquals(listOf("a@example.com", "b@example.com", "c@example.com", "d@example.com"),
            parseRecipientList("mailto:a@example.com?to=b@example.com,c@example.com,mailto:d@example.com").parts)
        val nestedCc = parseRecipientList("mailto:a@example.com?cc=mailto%3Ab%40example.com")
        assertEquals(listOf("a@example.com"), nestedCc.parts)
        assertEquals(emptyList<String>(), nestedCc.cc)
        assertEquals(emptyList<String>(), parseRecipientList("mailto:a@example.com?cc=mailto%3Ab%40example.com").bcc)
    }

    @Test fun nestedToIsBoundedAndLiteralPlusIsPreserved() {
        val nested = "mailto:?to=".repeat(2000) + "a@example.com"
        assertTrue(parseRecipientList(nested).parts.isEmpty())
        assertEquals(listOf("b@example.com"),
            parseRecipientList("mailto:?to=mailto%3A%3Fto%3Db%40example.com").parts)
        val deep = parseRecipientList("mailto:?to=mailto%3Aa%40example.com%3Fcc%3Db%40example.com")
        assertEquals(listOf("a@example.com"), deep.parts)
        assertEquals(listOf("b@example.com"), deep.cc)
        assertEquals(listOf("alice+tag@example.com"),
            parseRecipientList("mailto:?bcc=alice+tag@example.com").bcc)
    }

    @Test fun finishUnfinishedAndHostileInputsAreHandledInLinearTime() {
        for (s in listOf("mailto:", " MAILTO: ", "mailto://", "mailto:?subject=Hi")) {
            assertTrue(s, isUnfinishedMailto(s))
        }
        for (s in listOf("", "   ", "a@example.com", "mailto:a@example.com", "mail", ",", "mailto:?cc=b@example.com")) {
            assertFalse(s, isUnfinishedMailto(s))
        }
        assertEquals("mailto:", unfinishedMailtoToken("a@example.com, mailto:"))
        assertNull(unfinishedMailtoToken("a@example.com, mailto:b@example.com"))
        assertNull(unfinishedMailtoToken("a@example.com"))

        val spaces = " ".repeat(5000)
        for (input in listOf(
            "a${spaces}b", "n${spaces}<mailto:x", "mailto:a@x.com,${spaces}x", "Name${spaces}<mailto:a@x.com>",
            "mailto:a?subject=x," + " ".repeat(5000) + "b@c",
            "mailto:a?subject=x," + "<".repeat(5000) + "b@c>",
            "mailto:a?subject=x," + "a@".repeat(5000),
            "mailto:a@example.com, mailto:b?" + "?,x".repeat(5000)
        )) {
            parseRecipientList(input)
        }
    }

    @Test fun pastedRecipientTextIsPlannedWithCopies() {
        assertEquals("mailto:a@example.com", readPastedRecipientText("mailto:a@example.com", null))
        assertEquals("mailto:a@example.com, mailto:b@example.com",
            readPastedRecipientText("", "# comment\r\nmailto:a@example.com\r\nmailto:b@example.com\r\n"))

        assertEquals(
            RecipientPasteResult.Value("support@example.com", "support@example.com".length),
            applyRecipientPaste("", 0, 0, "mailto:support@example.com")
        )
        assertEquals(
            RecipientPasteResult.Value("support@example.com", "support@example.com".length),
            applyRecipientPaste("", 0, 0, "MAILTO:support@example.com?subject=Help")
        )
        assertEquals(
            RecipientPasteResult.Value("Support <support@example.com>", 9 + "support@example.com".length),
            applyRecipientPaste("Support <>", 9, 9, "mailto:support@example.com")
        )
        assertEquals(
            RecipientPasteResult.Value("support@example.com", "support@example.com".length),
            applyRecipientPaste("mailto:", 7, 7, "support@example.com")
        )
        assertEquals(
            RecipientPasteResult.Chips(listOf("alice@example.com", "bob@example.com")),
            applyRecipientPaste("", 0, 0, "mailto:alice@example.com,bob@example.com")
        )
        assertEquals(
            RecipientPasteResult.Chips(listOf("alice@example.com", "bob@example.com")),
            applyRecipientPaste("alice@example.com, ", 19, 19, "mailto:bob@example.com")
        )
        assertEquals(
            RecipientPasteResult.Chips(listOf("Ann <ann@example.com>", "Bob <bob@example.com>")),
            applyRecipientPaste("", 0, 0, "Ann <ann@example.com>, Bob <bob@example.com>")
        )
        assertNull(applyRecipientPaste("", 0, 0, "support@example.com"))
        assertEquals(
            RecipientPasteResult.Value("a@example.com", "a@example.com".length, listOf("b@example.com"), listOf("c@example.com")),
            applyRecipientPaste("", 0, 0, "mailto:a@example.com?cc=b@example.com&bcc=c@example.com")
        )
        assertEquals(
            RecipientPasteResult.Chips(listOf("x@example.com", "a@example.com"), listOf("b@example.com")),
            applyRecipientPaste("x@example.com, ", 15, 15, "mailto:a@example.com?cc=b@example.com")
        )
        assertEquals(
            RecipientPasteResult.Value("a@example.com", "a@example.com".length, emptyList(), listOf("c@example.com")),
            applyRecipientPaste("mailto:", 7, 7, "a@example.com?bcc=c@example.com")
        )
    }

    @Test fun commaAtTheTypingCaretMustNotExposeTheNextBlindCopy() {
        val link = "mailto:team@example.org?bcc=first@example.org,second@example.org"
        for (end in 1..link.length) {
            val prefix = link.take(end)
            val draft = splitRecipientDraft(prefix)
            assertTrue(draft.parts.isEmpty())
            assertEquals(prefix, draft.pending)
        }
        val routed = finalRecipients(link, "", "")
        assertEquals(listOf("team@example.org"), routed.to)
        assertTrue(routed.cc.isEmpty())
        assertEquals(listOf("first@example.org", "second@example.org"), routed.bcc)
    }

    @Test fun chipsDraftSplittingAndCopyDedup() {
        assertEquals(listOf("A <a@example.com>", "b@example.com"),
            withNewChips(listOf("A <a@example.com>"), listOf("a@EXAMPLE.com", "b@example.com")))
        assertEquals(listOf("a@example.com")
            , withNewChips(listOf("a@example.com"), listOf("A <a@example.com>", " ")))

        val quoted = splitRecipientDraft("\"Smith, John\" <john@example.com>,")
        assertEquals(listOf("\"Smith, John\" <john@example.com>"), quoted.parts)
        assertEquals("", quoted.pending)
        assertEquals(RecipientDraft(emptyList(), "\"Smith, John"), splitRecipientDraft("\"Smith, John"))
        val mailtoQuery = splitRecipientDraft("mailto:a@example.com?bcc=h1@example.com,h2@example.com")
        assertTrue(mailtoQuery.parts.isEmpty())
        assertEquals("mailto:a@example.com?bcc=h1@example.com,h2@example.com", mailtoQuery.pending)
        val afterMailto = splitRecipientDraft("mailto:a@example.com?cc=b@example.com, c@example.com")
        assertEquals(listOf("mailto:a@example.com?cc=b@example.com"), afterMailto.parts)
        assertEquals("c@example.com", afterMailto.pending)

        assertEquals("boss@a.test, extra@x.test", appendNewChips("boss@a.test", listOf("BOSS@a.test", "extra@x.test")))
        val incomplete = appendNewChips("mailto:", listOf("extra@x.test"))
        assertEquals("mailto:, extra@x.test", incomplete)
        assertEquals("mailto:", unfinishedMailtoToken(incomplete))
    }

    @Test fun sendDraftAndScheduledPayloadsRoutePendingMailtoCopies() {
        val form = seed.initialForm(options, JSONArray())
        val typed = form.copy(
            to = "mailto:ann@example.org?cc=bob@example.org,Carol%20%3Ccarol%40example.org%3E&bcc=dave+tag@example.org&subject=Evil&body=Injected",
            subject = "Hello",
            document = MailDocument("Body")
        )
        val sent = typed.payload(seed, save = false)
        assertEquals(listOf("ann@example.org"), sent.getJSONArray("to").recipients())
        assertEquals(listOf("bob@example.org", "Carol <carol@example.org>"),
            sent.getJSONArray("cc").recipients())
        assertEquals(listOf("dave+tag@example.org"), sent.getJSONArray("bcc").recipients())
        assertEquals("Hello", sent.str("subject"))
        assertEquals("Body", sent.str("body"))

        val draft = typed.payload(seed, save = true)
        assertEquals(listOf("ann@example.org"), draft.getJSONArray("to").recipients())
        assertEquals(listOf("bob@example.org", "Carol <carol@example.org>"),
            draft.getJSONArray("cc").recipients())
        assertEquals(listOf("dave+tag@example.org"), draft.getJSONArray("bcc").recipients())

        val session = ComposerSession(typed)
        session.schedule(Instant.now().plusSeconds(3600))
        val scheduled = session.scheduledPayload(typed.payload(seed, false))
        assertEquals(listOf("ann@example.org"), scheduled.getJSONArray("to").recipients())
        assertEquals(listOf("bob@example.org", "Carol <carol@example.org>"),
            scheduled.getJSONArray("cc").recipients())
        assertEquals(listOf("dave+tag@example.org"), scheduled.getJSONArray("bcc").recipients())
    }

    @Test fun copiesFromOtherRecipientFieldsGoToTheirOwnFieldsWithoutLeaks() {
        val form = seed.initialForm(options, JSONArray())
        val inCc = form.copy(
            to = "user@example.org",
            cc = "mailto:ann@example.org?bcc=hidden@example.org,cc@example.org",
            bcc = ""
        )
        val ccPayload = inCc.payload(seed, save = false)
        assertEquals(listOf("user@example.org"), ccPayload.getJSONArray("to").recipients())
        // Both comma-separated recipients of the bcc query remain hidden, including the
        // address whose local part happens to be "cc".
        assertEquals(listOf("ann@example.org"), ccPayload.getJSONArray("cc").recipients())
        assertEquals(listOf("hidden@example.org", "cc@example.org"), ccPayload.getJSONArray("bcc").recipients())

        val inBcc = form.copy(
            to = "user@example.org",
            cc = "visible@example.org",
            bcc = "mailto:secret@example.org?cc=copy@example.org&bcc=hidden@example.org"
        )
        val bccPayload = inBcc.payload(seed, save = false)
        assertEquals(listOf("user@example.org"), bccPayload.getJSONArray("to").recipients())
        assertEquals(listOf("visible@example.org", "copy@example.org"), bccPayload.getJSONArray("cc").recipients())
        assertEquals(listOf("secret@example.org", "hidden@example.org"), bccPayload.getJSONArray("bcc").recipients())
    }

    @Test fun pendingCopiesDedupWithExistingAndAutomaticRecipients() {
        val choices = senders(listOf(account(autoCc = listOf("boss@a.test"), autoBcc = listOf("hidden@a.test"))))
        val form = ComposeSeed(to = "target@example.org").initialForm(choices, JSONArray())
        assertEquals("boss@a.test", form.cc)
        assertEquals("hidden@a.test", form.bcc)
        val withMailto = form.copy(
            to = "target@example.org, mailto:ann@example.org?cc=BOSS@a.test,Boss%20%3Cboss%40a.test%3E,extra@example.org&bcc=HIDDEN@a.test,new@example.org"
        )
        val payload = withMailto.payload(ComposeSeed(), false)
        assertEquals(listOf("target@example.org", "ann@example.org"), payload.getJSONArray("to").recipients())
        assertEquals(listOf("boss@a.test", "extra@example.org"), payload.getJSONArray("cc").recipients())
        assertEquals(listOf("hidden@a.test", "new@example.org"), payload.getJSONArray("bcc").recipients())

        val routed = routeRecipientValues(
            "mailto:ann@example.org?cc=boss@a.test,extra@example.org&bcc=hidden@a.test",
            "boss@a.test", "hidden@a.test"
        )
        assertEquals("ann@example.org", routed.first)
        assertEquals("boss@a.test, extra@example.org", routed.second)
        assertEquals("hidden@a.test", routed.third)

        val routedForm = form.routePendingMailto()
        assertEquals("boss@a.test, extra@example.org", routedForm.copy(to = "mailto:ann@example.org?cc=extra@example.org").routePendingMailto().cc)
        assertEquals("ann@example.org", routedForm.copy(to = "mailto:ann@example.org?cc=extra@example.org").routePendingMailto().to)
        assertEquals("hidden@a.test, new@example.org",
            form.copy(to = "mailto:ann@example.org?bcc=new@example.org").routePendingMailto().bcc)
    }

    @Test fun invalidAndUnfinishedRecipientsAreRejectedNotDropped() {
        val form = seed.initialForm(options, JSONArray())
        for (bad in listOf(
            form.copy(to = "a@example.org, not-an-address"),
            form.copy(to = "mailto:a@example.org?cc=not-an-address"),
            form.copy(to = "mailto:a@example.org?bcc=not-an-address"),
            form.copy(to = "a@example.org, mailto:"),
            form.copy(to = "mailto:"),
            form.copy(to = "mailto:?subject=Hi"),
            form.copy(to = "a@example.org\nBcc: hidden@example.org"),
            form.copy(to = "a@example.org\r\nBcc: hidden@example.org"),
            form.copy(cc = "mailto:a@example.org?bcc=bad%0ABcc:hidden@example.org"),
            form.copy(to = "a@example.org", cc = "mailto:b@example.org?bcc=evil%0Dbcc:hidden@example.org")
        )) {
            assertThrows(IllegalArgumentException::class.java) { bad.payload(seed, save = false) }
            assertThrows(IllegalArgumentException::class.java) { bad.payload(seed, save = true) }
        }
        // A draft can have no To, but an invalid or unfinished address is never silently removed.
        val emptyDraft = form.payload(seed, save = true)
        assertEquals(0, emptyDraft.getJSONArray("to").length())
        assertThrows(IllegalArgumentException::class.java) { form.copy(to = "mailto:").payload(seed, save = true) }

        val unfinishedOnlyCc = form.copy(to = "a@example.org", cc = "mailto:?subject=Hi")
        assertThrows(IllegalArgumentException::class.java) { unfinishedOnlyCc.payload(seed, save = true) }
    }

    @Test fun externalMailtoRemainsStrictAndKeepsForcedConfirmationForBcc() {
        val target = "mailto:ann@example.org?bcc=hidden@example.org,cc@example.org&subject=Hi"
        val seed = requireNotNull(mailtoComposeSeed(target))
        assertTrue(seed.mailtoLink)
        val form = seed.initialForm(options, JSONArray())
        assertEquals("ann@example.org", form.to)
        assertEquals("hidden@example.org, cc@example.org", form.bcc)
        val sent = form.payload(seed, save = false)
        assertEquals(listOf("hidden@example.org", "cc@example.org"),
            sent.getJSONArray("bcc").recipients())
        assertFalse(sent.getJSONArray("to").toString().contains("hidden@example.org"))

        // The lenient recipient-field parser must not be used to validate clicked/external links.
        assertNull(parseMailtoDraft("mailto:a@example.org?to=%ZZ"))
        assertNull(parseMailtoDraft("mailto:a@example.org?bcc=bad%0Abcc:hidden@example.org"))
        assertNull(parseMailtoDraft("mailto:a@example.org#frag"))
        assertNull(readerLink("mailto:a@example.org?body=%ZZ"))
        assertNull(readerLink("javascript:alert(1)"))
        assertEquals("mailto:ann@example.org?cc=copy%40example.org&subject=Hello%20World",
            readerLink("mailto:ann@example.org?cc=copy%40example.org&subject=Hello%20World"))
    }
}
