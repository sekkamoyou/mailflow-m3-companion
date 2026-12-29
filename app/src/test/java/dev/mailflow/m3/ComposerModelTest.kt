package dev.mailflow.m3

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import java.io.OutputStream

class ComposerModelTest {
    @Test fun defaultSenderMatchesWebAliasAndFallsBackForOldPreferences() {
        val senders = senders(listOf(account))
        val seed = ComposeSeed(defaultSender = "alias:alias:a")
        assertEquals("team@example.net", seed.initialForm(senders, JSONArray()).sender?.address)
        assertEquals("me@example.net", seed.copy(defaultSender = "account:deleted").initialForm(senders, JSONArray()).sender?.address)
    }

    @Test fun undoWaitsForServerConfirmationBeforeAllowingAnotherSend() = runBlocking {
        var action = ""
        val fake = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                action = "$method $path"
                return json("cancelled" to true)
            }
            override suspend fun download(path: String, output: OutputStream) = error("unused")
        }
        val initial = ComposeSeed(to = "me@example.net").initialForm(senders(listOf(account)), JSONArray())
        val session = ComposerSession(initial)
        val key = session.key
        val result = async {
            session.awaitDelivery(fake, json("pending" to true, "pendingId" to "msg", "remainingMs" to 10000))
        }
        yield()
        assertEquals(10, session.undoRemaining)
        session.undo()
        assertNull(result.await())
        assertEquals("POST /mail/send/msg/cancel", action)
        assertNotEquals(key, session.key)
        assertEquals(initial, session.form)
        assertEquals(0, session.undoRemaining)
    }
    @Test fun schedulingUsesAStableKeyUntilTimeOrContentChanges() {
        val form = ComposeSeed(to = "receiver@example.net").initialForm(senders(listOf(account)), JSONArray())
        val session = ComposerSession(form)
        val now = java.time.Instant.now()
        session.schedule(now.plusSeconds(30))
        assertThrows(IllegalArgumentException::class.java) { session.scheduledPayload(json()) }
        session.schedule(now.plusSeconds(3600))
        val first = session.scheduledPayload(json())
        assertEquals(now.plusSeconds(3600).toString(), first.str("sendAt"))
        assertEquals(first.str("clientKey"), session.scheduledPayload(json()).str("clientKey"))
        session.schedule(now.plusSeconds(7200))
        assertNotEquals(first.str("clientKey"), session.key)
    }

    private val account = json(
        "id" to "a", "email_address" to "me@example.net",
        "aliases" to JSONArray().put(json("id" to "alias", "email" to "team@example.net"))
    )

    private fun addresses(vararg emails: String) = JSONArray().apply {
        for (email in emails) put(json("email" to email))
    }

    private val message = json(
        "account_id" to "a", "from_email" to "author@example.net",
        "subject" to "Hello", "message_id" to "<current@example.net>",
        "thread_references" to "<older@example.net>", "reply_to" to addresses("reply@example.net"),
        "to_addresses" to addresses("friend@example.net", "team@example.net"),
        "cc_addresses" to addresses("me@example.net", "Friend@example.net", "other@example.net")
    )
    private val body = json("text" to "Hello", "bccAddresses" to addresses("hidden@example.net"))

    @Test fun replyAllSelectsAliasRespectsReplyToAndOmitsOwnedOrDuplicateAddresses() {
        val seed = ComposeSeed("replyAll", message, body)
        val form = seed.initialForm(senders(listOf(account)), JSONArray())
        assertEquals("reply@example.net", form.to)
        assertEquals("friend@example.net, other@example.net", form.cc)
        assertEquals("", form.bcc)
        assertEquals("Re: Hello", form.subject)
        val data = form.payload(seed, save = false)
        assertEquals("alias", data.getString("aliasId"))
        assertEquals("<current@example.net>", data.getString("inReplyTo"))
        assertEquals("<older@example.net> <current@example.net>", data.getString("references"))
        assertEquals(0, data.getInt("undoSeconds"))
    }

    @Test fun replyingToMySentMailTargetsItsRecipients() {
        val seed = ComposeSeed("reply", message.put("from_email", "me@example.net"), body)
        val form = seed.initialForm(senders(listOf(account)), JSONArray())
        assertEquals("friend@example.net", form.to)
        assertEquals("", form.cc)
    }

    @Test fun originalDraftPointerAndBlindCopiesSurviveAccountChange() {
        val seed = ComposeSeed("draft", message.put("uid", 42).put("folder", "Drafts")
            .put("from_email", "team@example.net"), body)
        val options = senders(listOf(account, json("id" to "b", "email_address" to "bob@example.net")))
        val form = seed.initialForm(options, addresses("hidden@example.net")).from(options.last())
        val save = form.payload(seed, save = true)
        assertEquals("hidden@example.net", save.getJSONArray("bcc").getString(0))
        assertEquals(42L, save.getLong("existingUid"))
        assertEquals("a", save.getString("existingAccountId"))
        assertEquals("b", save.getString("accountId"))
        assertFalse(save.has("draft"))
        val send = form.payload(seed, save = false)
        assertEquals("Drafts", send.getJSONObject("draft").getString("folder"))
        assertFalse(send.has("existingUid"))
    }

    @Test fun draftWithoutRecipientsCanBeSavedButCannotBeSent() {
        val seed = ComposeSeed()
        val form = seed.initialForm(senders(listOf(account)), JSONArray())
        assertEquals(0, form.payload(seed, save = true).getJSONArray("to").length())
        assertThrows(IllegalArgumentException::class.java) { form.payload(seed, save = false) }
        assertThrows(IllegalArgumentException::class.java) {
            form.copy(to = "user@test.net\r\nBcc: bad@test.net").payload(seed, save = false)
        }
    }

    @Test fun incompleteForwardCannotSilentlyDropFiles() {
        val seed = ComposeSeed("forward", message.put("has_attachments", true), body)
        assertThrows(IllegalArgumentException::class.java) {
            seed.initialForm(senders(listOf(account)), JSONArray())
        }
    }

    @Test fun singleReplyTargetCannotInjectSeveralRecipients() {
        val seed = ComposeSeed("reply", message.put("reply_to", addresses("a@x.org,b@x.org")), body)
        assertThrows(IllegalArgumentException::class.java) {
            seed.initialForm(senders(listOf(account)), JSONArray())
        }
    }

    @Test fun switchingAccountsRemovesOldAutomaticCopiesButKeepsManualRecipients() {
        account.put("auto_cc_addresses", JSONArray().put("team@example.net"))
        val second = json("id" to "b", "email_address" to "bob@example.net",
            "auto_bcc_addresses" to JSONArray().put("archive@example.net"))
        val options = senders(listOf(account, second))
        val form = ComposeSeed().initialForm(options, JSONArray())
        assertEquals("team@example.net", form.cc)
        val updated = form.copy(cc = form.cc + ", first@example.net").from(options.last())
        assertEquals("first@example.net", updated.cc)
        assertEquals("archive@example.net", updated.bcc)
    }

    @Test fun partialDeliveryIsFinalAndExplainsBothFailures() {
        val state = ComposerSession(ComposeSeed().initialForm(senders(listOf(account)), JSONArray()))
        state.recordResult(json("ok" to true, "sentCopySaved" to false,
            "rejected" to JSONArray().put("refused@example.net")), save = false, demo = false)
        assertTrue(state.deliveryWarning.contains("refused@example.net"))
        assertTrue(state.deliveryWarning.contains("보낸편지함"))
        assertTrue(state.completed.isNotBlank())
        state.edit(state.form.copy(subject = "retry"))
        assertEquals(state.initial, state.form)
    }

    @Test fun retryUsesTheSameKeyUntilTheMessageChanges() {
        val state = ComposerSession(ComposeSeed().initialForm(senders(listOf(account)), JSONArray()))
        val key = state.key
        state.edit(state.initial)
        assertEquals(key, state.key)
        state.edit(state.initial.copy(subject = "New"))
        assertNotEquals(key, state.key)
    }
}
