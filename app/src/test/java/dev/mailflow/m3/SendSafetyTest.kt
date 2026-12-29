package dev.mailflow.m3

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream
import kotlinx.coroutines.CancellationException

class SendSafetyTest {
    private fun strings(vararg values: String) = JSONArray().apply { values.forEach { put(it) } }
    private fun addresses(vararg emails: String) = JSONArray().apply { emails.forEach { put(json("email" to it)) } }
    private fun named(name: String, email: String) = json("name" to name, "email" to email)

    private fun account(
        id: String,
        email: String,
        aliases: List<JSONObject> = emptyList(),
        autoCc: List<String> = emptyList(),
        autoBcc: List<String> = emptyList(),
        mapping: JSONObject? = null
    ) = json(
        "id" to id, "email_address" to email,
        "aliases" to JSONArray().apply { aliases.forEach { put(it) } },
        "auto_cc_addresses" to strings(*autoCc.toTypedArray()),
        "auto_bcc_addresses" to strings(*autoBcc.toTypedArray()),
        "folder_mappings" to mapping
    )

    private val a = account("a", "me@a.test")
    private val b = account("b", "second@b.test", aliases = listOf(json("id" to "al-b", "email" to "alias@b.test")))
    private val c = account("c", "third@c.test")
    private val options = senders(listOf(a, b, c))

    @Test fun newComposeDefaultSenderPrecedenceKeepsExplicitReplyForwardContext() {
        // Regression: default "Second" must win over the open Review account, while replies keep their account.
        assertEquals("second@b.test", ComposeSeed(accountId = "a", defaultSender = "account:b")
            .initialForm(options, JSONArray()).sender?.address)
        assertEquals("alias@b.test", ComposeSeed(accountId = "a", defaultSender = "alias:al-b:b")
            .initialForm(options, JSONArray()).sender?.address)
        assertEquals("second@b.test", ComposeSeed(accountId = "a", defaultSender = "account:b", lastUsedAccountId = "c")
            .initialForm(options, JSONArray()).sender?.address)
        // A stale configured default falls through to the open account, not the last-used one.
        assertEquals("me@a.test", ComposeSeed(accountId = "a", defaultSender = "account:deleted", lastUsedAccountId = "c")
            .initialForm(options, JSONArray()).sender?.address)
        assertEquals("me@a.test", ComposeSeed(accountId = "a", lastUsedAccountId = "c")
            .initialForm(options, JSONArray()).sender?.address)
        assertEquals("third@c.test", ComposeSeed(lastUsedAccountId = "c")
            .initialForm(options, JSONArray()).sender?.address)
        assertEquals("me@a.test", ComposeSeed(lastUsedAccountId = "deleted")
            .initialForm(options, JSONArray()).sender?.address)
        assertEquals("second@b.test", ComposeSeed(defaultSender = "account:deleted", lastUsedAccountId = "b")
            .initialForm(options, JSONArray()).sender?.address)

        val message = json("account_id" to "a", "from_email" to "friend@x.test", "subject" to "Hi",
            "folder" to "INBOX", "message_id" to "<m@x.test>")
        assertEquals("me@a.test", ComposeSeed("reply", message, defaultSender = "account:b", accountId = "a")
            .initialForm(options, JSONArray()).sender?.address)
        val forwardBody = json("text" to "Hi", "html" to "<p>Hi</p>", "attachments" to JSONArray())
        assertEquals("me@a.test", ComposeSeed("forward", message, forwardBody,
            defaultSender = "account:b", accountId = "a").initialForm(options, JSONArray()).sender?.address)
    }

    @Test fun automaticCopiesSkipExistingRecipientsAndFollowAccountSwitches() {
        val first = account("a", "me@a.test",
            autoCc = listOf("boss@a.test", "shared@a.test"),
            autoBcc = listOf("shared@a.test", "hidden@a.test"))
        val second = account("b", "bob@b.test",
            aliases = listOf(json("id" to "al-b", "email" to "alias@b.test")),
            autoCc = listOf("team@b.test"), autoBcc = listOf("archive@b.test"))
        val choices = senders(listOf(first, second))
        val seed = ComposeSeed(to = "Boss <BOSS@a.test>")
        val form = seed.initialForm(choices, JSONArray())
        assertEquals("Boss <BOSS@a.test>", form.to)
        assertEquals("shared@a.test", form.cc)
        // The shared address exists in both automatic lists but only goes to Cc.
        assertEquals("hidden@a.test", form.bcc)

        val edited = form.copy(cc = form.cc + ", manual@x.test")
        val primaryB = choices.first { it.selector == "account:b" }
        val switched = edited.from(primaryB)
        assertEquals("me@a.test", form.sender?.address)
        assertEquals("bob@b.test", switched.sender?.address)
        assertEquals("manual@x.test, team@b.test", switched.cc)
        assertEquals("archive@b.test", switched.bcc)
        // Switching to an alias on the same account changes nothing about the automatic lists.
        val alias = switched.from(choices.first { it.selector == "alias:al-b:b" })
        assertEquals(switched.cc, alias.cc)
        assertEquals(switched.bcc, alias.bcc)
    }

    @Test fun removedAutomaticCopiesStayRemovedAcrossSwitchesAndPerMessage() {
        val first = account("a", "me@a.test",
            autoCc = listOf("crm@a.test", "archive@a.test"),
            autoBcc = listOf("hidden@a.test"))
        val second = account("b", "bob@b.test",
            autoCc = listOf("crm@a.test"), autoBcc = listOf("hidden@a.test", "bhidden@b.test"))
        val choices = senders(listOf(first, second))
        val form = ComposeSeed().initialForm(choices, JSONArray())
        val trimmed = form.copy(cc = "archive@a.test", bcc = "")
        val toB = trimmed.from(choices.last())
        assertFalse(toB.cc.contains("crm@a.test"))
        assertFalse(toB.bcc.contains("hidden@a.test"))
        assertTrue(toB.bcc.contains("bhidden@b.test"))
        val backA = toB.from(choices.first())
        assertFalse(backA.cc.contains("crm@a.test"))
        assertFalse(backA.bcc.contains("hidden@a.test"))
        assertTrue(backA.cc.contains("archive@a.test"))

        // A named chip the user typed for the same address is not an automatic chip.
        val namedChip = form.copy(cc = form.cc + ", CRM Person <crm@a.test>")
        val swapped = namedChip.from(choices.last())
        assertTrue(swapped.cc.contains("CRM Person <crm@a.test>"))
        val namedBcc = form.copy(bcc = form.bcc + ", Hidden Person <hidden@a.test>")
        val swappedBcc = namedBcc.from(choices.last())
        assertTrue(swappedBcc.bcc.contains("Hidden Person <hidden@a.test>"))
        assertEquals(0, swappedBcc.bcc.split(", ").count { it == "hidden@a.test" })

        // Another open composer has its own suppression state.
        val other = ComposeSeed().initialForm(choices, JSONArray())
        val otherBack = other.from(choices.last()).from(choices.first())
        assertTrue(otherBack.cc.contains("crm@a.test"))
        assertTrue(otherBack.bcc.contains("hidden@a.test"))
    }

    @Test fun automaticCopiesFollowReplyAllToggleAndDraftsNeverAddThem() {
        val owner = account("a", "me@a.test",
            autoCc = listOf("archive@x.test"), autoBcc = listOf("copy@x.test"))
        val choices = senders(listOf(owner))
        val thread = addresses("archive@x.test", "copy@x.test")
        val message = json("account_id" to "a", "folder" to "INBOX", "message_id" to "<m@x.test>",
            "from_email" to "sender@x.test", "from_name" to "Sender", "subject" to "Topic",
            "to_addresses" to addresses("me@a.test", "sender@x.test"),
            "cc_addresses" to JSONArray().apply { put(json("name" to "Friend", "email" to "friend@x.test")); put(named("Copy", "copy@x.test")) },
            "reply_to" to addresses("sender@x.test"))
        val reply = ComposeSeed("reply", message.put("cc_addresses", JSONArray().apply {
            put(thread.getJSONObject(0)); put(thread.getJSONObject(1)); put(named("Friend", "friend@x.test"))
        })).initialForm(choices, JSONArray())
        assertEquals("sender@x.test", reply.to)
        assertEquals("archive@x.test", reply.cc)
        assertEquals("copy@x.test", reply.bcc)

        val all = reply.toggleReplyType(true)
        assertEquals("sender@x.test", all.to)
        assertEquals(1, all.cc.split(", ").count { it == "archive@x.test" })
        assertEquals(1, all.cc.split(", ").count { it == "copy@x.test" })
        assertTrue(all.cc.contains("friend@x.test"))
        assertFalse(all.bcc.contains("copy@x.test"))
        val back = all.toggleReplyType(false)
        assertEquals("archive@x.test", back.cc)
        assertEquals("copy@x.test", back.bcc)

        val removed = reply.copy(bcc = "")
        val removedAll = removed.toggleReplyType(true)
        assertFalse(removedAll.bcc.contains("copy@x.test"))
        val removedBack = removedAll.toggleReplyType(false)
        assertFalse(removedBack.bcc.contains("copy@x.test"))

        val typed = reply.copy(bcc = reply.bcc + ", user@x.test")
        val typedAll = typed.toggleReplyType(true)
        assertTrue(typedAll.bcc.contains("user@x.test"))

        val draftSeed = ComposeSeed("draft",
            json("id" to "d", "account_id" to "a", "uid" to 7, "folder" to "Drafts", "from_email" to "me@a.test"),
            json("text" to "Hello"))
        val draft = draftSeed.initialForm(choices, JSONArray())
        assertEquals("", draft.cc)
        assertEquals("", draft.bcc)
        val switched = draft.from(senders(listOf(owner, account("b", "bob@b.test"))).last())
        assertEquals("", switched.cc)
        assertEquals("", switched.bcc)
    }

    @Test fun sentFolderNamesAliasesAndReplyFallbacksMatchWeb() {
        val own = account("a", "me@a.test", aliases = listOf(json("id" to "al", "email" to "alias@a.test")))
        val choices = senders(listOf(own))
        for (folder in listOf("Sent", "Sent Items", "Sent Messages", "Sent Mail", "[Gmail]/Sent Mail")) {
            val message = json("account_id" to "a", "folder" to folder, "from_email" to "sent-as@else.test",
                "subject" to "Hi", "to_addresses" to addresses("friend@x.test"),
                "cc_addresses" to addresses("me@a.test"), "reply_to" to addresses("reply@x.test"))
            assertEquals(folder, "friend@x.test", ComposeSeed("reply", message).initialForm(choices, JSONArray()).to)
        }
        val mapped = account("a", "me@a.test", mapping = json("sent" to "Outgoing"))
        val mappedMessage = json("account_id" to "a", "folder" to "Outgoing", "from_email" to "sent-as@else.test",
            "to_addresses" to addresses("friend@x.test"), "reply_to" to addresses("reply@x.test"))
        assertEquals("friend@x.test",
            ComposeSeed("reply", mappedMessage).initialForm(senders(listOf(mapped)), JSONArray()).to)
        val specialFolders = mapOf("a" to listOf(json("path" to "Outbox", "special_use" to "\\Sent")))
        val specialMessage = json("account_id" to "a", "folder" to "Outbox", "from_email" to "sent-as@else.test",
            "to_addresses" to addresses("friend@x.test"), "reply_to" to addresses("reply@x.test"))
        assertTrue(isSentCopyFolder(specialMessage, own, specialFolders))
        assertEquals("friend@x.test",
            ComposeSeed("reply", specialMessage).initialForm(choices, JSONArray(), null, specialFolders).to)

        val notSent = json("account_id" to "a", "folder" to "Sentimental", "from_email" to "them@x.test",
            "to_addresses" to addresses("friend@x.test"), "reply_to" to addresses("reply@x.test"))
        assertEquals("reply@x.test", ComposeSeed("reply", notSent).initialForm(choices, JSONArray()).to)

        val ccFallback = json("account_id" to "a", "folder" to "Sent Items", "from_email" to "me@a.test",
            "to_addresses" to addresses("me@a.test"), "cc_addresses" to addresses("cc@x.test", "alias@a.test"),
            "reply_to" to addresses("reply@x.test"))
        assertEquals("cc@x.test", ComposeSeed("reply", ccFallback).initialForm(choices, JSONArray()).to)

        val replyToFallback = json("account_id" to "a", "folder" to "Sent Items", "from_email" to "me@a.test",
            "to_addresses" to addresses("me@a.test"), "cc_addresses" to addresses("alias@a.test"),
            "reply_to" to addresses("reply@x.test"))
        assertEquals("reply@x.test", ComposeSeed("reply", replyToFallback).initialForm(choices, JSONArray()).to)

        val allOwn = json("account_id" to "a", "folder" to "Sent Items", "from_email" to "me@a.test",
            "to_addresses" to addresses("me@a.test", "alias@a.test"), "cc_addresses" to JSONArray())
        assertEquals("me@a.test, alias@a.test", ComposeSeed("reply", allOwn).initialForm(choices, JSONArray()).to)
    }

    @Test fun threadRowsAndReplyAllExcludeOwnedAliasesAndDuplicates() {
        val own = account("a", "me@a.test", aliases = listOf(json("id" to "al", "email" to "alias@a.test")))
        val choices = senders(listOf(own))
        val row = json("id" to "m2", "account_id" to "a", "folder" to "INBOX", "subject" to "Old",
            "from_name" to "Old", "from_email" to "old@x.test", "reply_subject" to "Re: New",
            "reply_from_name" to "Latest", "reply_from_email" to "latest@x.test", "message_id" to "<m2@x.test>",
            "to_addresses" to JSONArray().apply { put(named("Me", "me@a.test")); put(named("Latest", "latest@x.test")); put(named("Copy", "latest@x.test")) },
            "cc_addresses" to JSONArray().apply { put(named("Alias", "alias@a.test")); put(named("Other", "other@x.test")) },
            "reply_to" to addresses("latest@x.test"))
        val reply = ComposeSeed("reply", row).initialForm(choices, JSONArray())
        assertEquals("latest@x.test", reply.to)
        assertEquals("Re: New", reply.subject)
        val replyAll = ComposeSeed("replyAll", row).initialForm(choices, JSONArray())
        assertEquals("latest@x.test", replyAll.to)
        assertEquals("Other <other@x.test>", replyAll.cc)
    }

    @Test fun replyAliasUsesDeliveryAddressBeforeHeaders() {
        val own = account("a", "me@a.test", aliases = listOf(
            json("id" to "al1", "email" to "alias1@a.test"),
            json("id" to "al2", "email" to "alias2@a.test")))
        val message = json("account_id" to "a", "folder" to "INBOX", "from_email" to "sender@x.test",
            "to_addresses" to addresses("alias1@a.test"), "delivery_addresses" to strings("alias2@a.test"))
        val form = ComposeSeed("reply", message).initialForm(senders(listOf(own)), JSONArray())
        assertEquals("al2", form.sender?.aliasId)
        assertEquals("alias2@a.test", form.sender?.address)
    }

    @Test fun forwardQuoteKeepsDisplayNameSubjectToCcAndEscapesHtml() {
        val message = json("account_id" to "a", "folder" to "INBOX", "message_id" to "<m@x.test>",
            "subject" to "Report\r\nLine", "from_name" to "Doe, Jane", "from_email" to "jane@x.test",
            "to_addresses" to JSONArray().put(named("Lee, Min", "lee@x.test")),
            "cc_addresses" to JSONArray().put(named("<b>Cc</b>", "cc@x.test")))
        val body = json("text" to "Body line", "html" to "<p>Body line</p>", "attachments" to JSONArray())
        val form = ComposeSeed("forward", message, body).initialForm(senders(listOf(a)), JSONArray())
        val quote = requireNotNull(form.quote)
        assertTrue(quote.text.contains("Doe, Jane <jane@x.test>"))
        assertTrue(quote.text.contains("Report Line"))
        assertTrue(quote.text.contains("Lee, Min <lee@x.test>"))
        assertTrue(quote.text.contains("cc@x.test"))
        assertFalse(quote.html.contains("<b>Cc</b>"))
        assertTrue(quote.html.contains("&lt;b&gt;Cc&lt;/b&gt;"))
        assertTrue(quote.text.contains("Body line"))
    }

    @Test fun forwardOriginalBodyIsRefetchedOnlyWhenReadingFittedImages() = runBlocking {
        var requested = ""
        val original = json("html" to "<p><img src=\"data:image/png;base64,ORIGINAL\"></p>", "text" to "Body")
        val api = object : MailApi {
            override val demo = false
            var fail = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                requested = "$method $path"
                if (fail) throw IllegalStateException("offline")
                return original
            }
            override suspend fun download(path: String, output: OutputStream) = error("unused")
        }
        val fitted = json("inlineImagesFitted" to true, "html" to "<p>small</p>", "text" to "Body")
        val seed = ComposeSeed("forward", json("id" to "m1", "account_id" to "a"), fitted)
        val loaded = seed.forwardBodyForCompose(api)
        assertEquals("GET /mail/messages/m1/body?original=1", requested)
        assertEquals("<p><img src=\"data:image/png;base64,ORIGINAL\"></p>", loaded?.str("html"))
        // The fetched original body drives the actual forwarded quote.
        val form = seed.initialForm(senders(listOf(a)), JSONArray(), loaded)
        assertTrue(form.quote!!.html.contains("data:image/png;base64,ORIGINAL"))

        requested = ""
        val notFitted = ComposeSeed("forward", json("id" to "m2"), json("inlineImagesFitted" to false, "html" to "<p>x</p>"))
        assertEquals("<p>x</p>", notFitted.forwardBodyForCompose(api)?.str("html"))
        assertEquals("", requested)

        requested = ""
        val failing = ComposeSeed("forward", json("id" to "m3"), fitted)
        api.fail = true
        assertEquals("<p>small</p>", failing.forwardBodyForCompose(api)?.str("html"))
        api.fail = false
        assertEquals("<p>small</p>", failing.copy(mode = "reply").forwardBodyForCompose(api)?.str("html"))
        assertNull(ComposeSeed("forward", json("id" to "m4"), null).forwardBodyForCompose(api))
    }

    @Test fun mailtoParsesAllFieldsAndNeverHidesBcc() {
        val target = "mailto:alice%2Btag%40example.org?cc=carol%40example.org&bcc=hidden%40example.org" +
            "&subject=Hello%20World&body=Line1%0ALine2+plus"
        val draft = requireNotNull(parseMailtoDraft(target))
        assertEquals(listOf("alice+tag@example.org"), draft.to)
        assertEquals(listOf("carol@example.org"), draft.cc)
        assertEquals(listOf("hidden@example.org"), draft.bcc)
        assertEquals("Hello World", draft.subject)
        assertEquals("Line1\nLine2+plus", draft.body)
        assertEquals(listOf("alice+tag@example.org"), requireNotNull(parseMailtoDraft("mailto:alice+tag@example.org")).to)

        val seed = requireNotNull(mailtoComposeSeed(target))
        assertTrue(seed.mailtoLink)
        val form = seed.initialForm(senders(listOf(a)), JSONArray())
        assertEquals("alice+tag@example.org", form.to)
        assertEquals("carol@example.org", form.cc)
        assertEquals("hidden@example.org", form.bcc)
        val payload = form.payload(seed, save = false)
        assertEquals(1, payload.getJSONArray("bcc").length())
        assertEquals("hidden@example.org", payload.getJSONArray("bcc").getString(0))

        val unknown = requireNotNull(parseMailtoDraft("mailto:a@x.test?attach=file:///etc/passwd"))
        assertEquals(listOf("a@x.test"), unknown.to)
        assertEquals(emptyList<String>(), unknown.cc)
        assertEquals(emptyList<String>(), unknown.bcc)

        for (bad in listOf(
            "http://example.org", "mailto:bad address@example.org", "mailto:a@x?bcc=bad%0Abcc:x@x",
            "mailto:a@x?subject=a&subject=b", "mailto:a@x?body=a%00b", "mailto:a@x?to=%ZZ",
            "mailto:a@x?cc=not-an-address", "mailto:a@x#frag", "mailto:" + "a@x.test,".repeat(101)
        )) assertNull(bad, parseMailtoDraft(bad))
    }

    @Test fun forwardAsAttachmentSeedSanitizesNameAndSubject() {
        val row = json("id" to "m1", "account_id" to "a", "folder" to "INBOX",
            "subject" to "Line1\r\nLine2 / path\\x", "from_email" to "f@x.test")
        val seed = forwardAsAttachmentSeed(row, "account:a")
        assertEquals("Fwd: Line1 Line2 / path\\x", seed.subject)
        val file = seed.files.single()
        assertEquals("Line1 Line2 _ path_x.eml", file.name)
        assertEquals("message/rfc822", file.mime)
        assertEquals("m1", file.originalId)
        assertEquals("a", seed.accountId)
        assertEquals("account:a", seed.defaultSender)
        val noPrefix = forwardAsAttachmentSeed(json("id" to "m2", "account_id" to "a", "subject" to "Fwd: Sent"))
        assertEquals("Fwd: Sent", noPrefix.subject)
        val empty = forwardAsAttachmentSeed(json("id" to "m3", "account_id" to "a"))
        assertEquals("message.eml", empty.files.single().name)
        assertThrows(IllegalArgumentException::class.java) {
            forwardAsAttachmentSeed(json("account_id" to "a", "subject" to "x"))
        }
    }

    @Test fun listReplySeedNeedsNoBodyAndKeepsThreadHeaders() {
        val row = json("id" to "m1", "account_id" to "a", "folder" to "INBOX", "subject" to "Old",
            "from_email" to "old@x.test", "reply_subject" to "Re: New",
            "reply_from_email" to "new@x.test", "reply_from_name" to "New",
            "message_id" to "<m1@x.test>", "to_addresses" to addresses("me@a.test"),
            "reply_to" to addresses("new@x.test"))
        val seed = replySeedWithoutBody(row, replyAll = false, defaultSender = "account:c")
        assertNull(seed.body)
        assertTrue(seed.checkedReplyDraft)
        val form = seed.initialForm(senders(listOf(a)), JSONArray())
        assertEquals("new@x.test", form.to)
        assertEquals("Re: New", form.subject)
        assertNull(form.quote)
        val payload = form.payload(seed, save = false)
        assertEquals("<m1@x.test>", payload.str("inReplyTo"))
        assertEquals("a", payload.str("accountId"))
    }

    @Test fun chipHelpersRespectQuotedCommasAndAddressCopyUsesBareEmail() {
        val value = "\"Last, First\" <one@x.test>; Two <two@x.test>, three@x.test"
        val parts = recipientParts(value).map { it.trim() }
        assertEquals(listOf("\"Last, First\" <one@x.test>", "Two <two@x.test>", "three@x.test"), parts)
        assertEquals("one@x.test", chipEmail(parts[0]))
        assertEquals("\"Last, First\" <one@x.test>", formatRecipient("Last, First", "one@x.test"))
        assertEquals("one@x.test, two@x.test", chipList("one@x.test, two@x.test").joinToString(", "))
        val field = recipientField("a@x.test, b@y.test, ")
        assertEquals(listOf("a@x.test", "b@y.test"), field.chips)
        assertEquals("", field.pending)
        val editing = recipientField("a@x.test, half")
        assertEquals(listOf("a@x.test"), editing.chips)
        assertEquals("half", editing.pending)
        val contact = json("name" to "Kim, Min", "email" to "min@x.test")
        assertEquals("\"Kim, Min\" <min@x.test>", contactRecipient(contact))
    }

    @Test fun initialFocusChoosesEditorForRepliesAndRecipientsOtherwise() {
        assertEquals(ComposeFocus.EDITOR, initialComposeFocus(ComposeSeed("reply")))
        assertEquals(ComposeFocus.EDITOR, initialComposeFocus(ComposeSeed("replyAll")))
        assertEquals(ComposeFocus.TO, initialComposeFocus(ComposeSeed("forward")))
        assertEquals(ComposeFocus.TO, initialComposeFocus(ComposeSeed("new")))
        assertEquals(ComposeFocus.EDITOR, initialComposeFocus(
            ComposeSeed("draft", json("in_reply_to" to "<m@x.test>"))))
        assertEquals(ComposeFocus.TO, initialComposeFocus(ComposeSeed("draft")))
    }

    @Test fun forwardBodyCancellationPropagates() = runBlocking {
        val api = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any =
                throw CancellationException("cancelled")
            override suspend fun download(path: String, output: OutputStream) = error("unused")
        }
        val seed = ComposeSeed("forward", json("id" to "m1"),
            json("inlineImagesFitted" to true, "html" to "<p>x</p>"))
        var cancelled = false
        try {
            seed.forwardBodyForCompose(api)
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }
}
