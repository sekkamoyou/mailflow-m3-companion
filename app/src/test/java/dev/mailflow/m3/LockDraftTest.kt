package dev.mailflow.m3

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.util.Base64

class LockDraftTest {
    private fun b64(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun account(): JSONObject = json(
        "id" to "acc-1",
        "email_address" to "team@example.net",
        "sender_name" to "Team",
        "name" to "Team Name",
        "signature" to "<p>Team signature</p>",
        "signature_enabled" to true
    ).put("aliases", JSONArray().put(json(
        "id" to "alias-1",
        "name" to "Alias Name",
        "email" to "alias@example.net",
        "signature" to "<p>Alias signature</p>"
    )))

    private fun sender() = Sender(account(), "alias@example.net", "alias-1")

    private fun simpleForm(files: List<MailFile> = emptyList()): MailForm = MailForm(
        sender = sender(),
        to = "alice@example.com",
        cc = "",
        bcc = "",
        subject = "Hello",
        document = MailDocument("Hello world"),
        files = files,
        signature = true
    )

    private fun simpleSeed(mode: String = "new"): ComposeSeed = ComposeSeed(
        mode = mode,
        message = json("id" to "msg-1", "uid" to 7L, "folder" to "INBOX", "account_id" to "acc-1"),
        body = json("text" to "original text", "html" to "<p>original</p>"),
        accountId = "acc-1",
        defaultSender = "alias:alias-1:acc-1"
    )

    @Test fun linkBccConfirmationSurvivesScheduleUndoAndLockedDraftRestore() {
        val seed = ComposeSeed()
        val form = MailForm(sender = sender(), to = "a@example.org", cc = "", bcc = "hidden@example.org",
            subject = "Review", document = MailDocument("Example"), files = emptyList(), signature = false)
        val session = ComposerSession(form)
        seed.session = session
        assertFalse(captureComposeRestore(seed, form).mailtoLink)
        session.mailtoBccConfirm = true
        assertTrue(captureComposeRestore(seed, form).restoredSeed(emptyList()).mailtoLink)
        val snapshot = encodeLockDraft(seed, form, null, true, false, false, emptyMap())
        val restored = requireNotNull(decodeLockDraft(snapshot))
        assertTrue(restored.mailtoLink)
        assertEquals(form.bcc, restored.session!!.form.bcc)
    }

    @Test fun snapshotRoundTripKeepsComposerFormattingAttachmentsAndThreadState(): Unit {
        val files = listOf(
            MailFile("photo.png", "image/png", size = 3L, data = b64("abc")),
            MailFile("forwarded.pdf", "application/pdf", part = "2", originalId = "msg-remote", size = 128L)
        )
        val auto = AutoRecipientState(
            enabled = true,
            accountId = "acc-1",
            lists = AutoLists(listOf("auto@example.net"), listOf("auto-bcc@example.net")),
            placedCc = setOf("auto@example.net"),
            placedBcc = setOf("auto-bcc@example.net"),
            present = setOf("auto@example.net"),
            suppressed = setOf("muted@example.net")
        )
        val form = MailForm(
            sender = sender(),
            to = "Alice <alice@example.com>, bob@example.net",
            cc = "carol@example.net",
            bcc = "hidden@example.net",
            subject = "Quarterly review",
            document = MailDocument(
                text = "Hello world\nLine two",
                marks = listOf(
                    Mark(0, 5, Format.BOLD),
                    Mark(6, 11, Format.LINK, "https://example.net"),
                    Mark(11, 11, Format.IMAGE, "data:image/png;base64,AAAA", 120, "그래프")
                ),
                source = "<p>Hello <b>world</b></p>",
                simplified = true,
                removedContent = true
            ),
            files = files,
            signature = true,
            autoCc = listOf("auto@example.net"),
            autoBcc = listOf("auto-bcc@example.net"),
            priority = "high",
            quote = MailQuote("\n\nquoted text", "<blockquote><p>quoted</p></blockquote>"),
            editedSignature = "<p>Edited signature</p>",
            auto = auto,
            reply = ReplyContext("alice@example.com", "bob@example.net, carol@example.net", true)
        )
        val seed = ComposeSeed(
            mode = "replyAll",
            message = json(
                "id" to "msg-1", "uid" to 7L, "folder" to "INBOX", "account_id" to "acc-1",
                "message_id" to "<msg@example>", "thread_references" to "<root@example>",
                "subject" to "Original subject", "from_name" to "Alice",
                "from_email" to "alice@example.com"
            ),
            body = json("text" to "original body", "html" to "<p>original body</p>"),
            to = form.to,
            accountId = "acc-1",
            defaultSender = "alias:alias-1:acc-1",
            subject = form.subject,
            text = form.text,
            files = files,
            cc = form.cc,
            bcc = form.bcc,
            externallyShared = true,
            lastUsedAccountId = "acc-2",
            mailtoLink = true
        )
        val savedCopy = json("uid" to 42L, "folder" to "Drafts", "account_id" to "acc-1")
        val draftParts = mapOf("2" to b64("remote part bytes"))

        val data = encodeLockDraft(
            seed, form, savedCopy,
            dirty = true, uncertainSave = true, deferredNames = true, draftParts = draftParts
        )
        val decoded = decodeLockDraft(data)
        assertNotNull(decoded)
        decoded!!

        assertEquals("replyAll", decoded.mode)
        assertEquals("msg-1", decoded.message!!.str("id"))
        assertEquals(7L, decoded.message!!.optLong("uid"))
        assertEquals("INBOX", decoded.message!!.str("folder"))
        assertEquals("acc-1", decoded.message!!.str("account_id"))
        assertEquals("original body", decoded.body!!.str("text"))
        assertEquals("<p>original body</p>", decoded.body!!.str("html"))
        assertTrue(decoded.externallyShared)
        assertTrue(decoded.mailtoLink)
        assertEquals("acc-2", decoded.lastUsedAccountId)

        val restore = decoded.restore
        assertNotNull(restore)
        assertEquals("<msg@example>", restore!!.inReplyTo)
        assertEquals("<root@example> <msg@example>", restore.references)
        assertEquals("replyAll", restore.logicalMode)
        assertEquals(restore.form, decoded.session!!.form)

        val session = decoded.session!!
        val restored = session.form
        assertEquals(form.to, restored.to)
        assertEquals(form.cc, restored.cc)
        assertEquals(form.bcc, restored.bcc)
        assertEquals(form.subject, restored.subject)
        assertEquals(form.document, restored.document)
        assertNull(restored.document.marks[0].imageWidth)
        assertNull(restored.document.marks[1].imageWidth)
        assertEquals(120, restored.document.marks[2].imageWidth)
        assertEquals(files, restored.files)
        assertNull(restored.files[1].scheduledIndex)
        assertEquals(form.files, decoded.files)
        assertEquals(form.text, decoded.text)
        assertEquals(form.autoCc, restored.autoCc)
        assertEquals(form.autoBcc, restored.autoBcc)
        assertEquals("high", restored.priority)
        assertEquals(form.quote, restored.quote)
        assertEquals(form.editedSignature, restored.editedSignature)
        assertEquals(form.auto, restored.auto)
        assertEquals(form.reply, restored.reply)
        assertTrue(restored.signature)
        val restoredSender = restored.sender!!
        assertEquals("acc-1", restoredSender.id)
        assertEquals("alias-1", restoredSender.aliasId)
        assertEquals("alias@example.net", restoredSender.address)
        assertEquals("<p>Alias signature</p>", restoredSender.signatureHtml)

        assertTrue(session.dirty)
        assertTrue(session.uncertainSave)
        assertTrue(session.deferredNames)
        assertEquals(draftParts, session.draftParts)
        assertEquals(42L, session.savedCopy!!.optLong("uid"))
        assertEquals("Drafts", session.savedCopy!!.str("folder"))
        assertEquals("acc-1", session.savedCopy!!.str("account_id"))
    }

    @Test fun draftSnapshotKeepsExistingDraftPointerAndThreadHeaders(): Unit {
        val form = simpleForm()
        val seed = ComposeSeed(
            mode = "draft",
            message = json(
                "id" to "draft-1", "uid" to 12L, "folder" to "Drafts", "account_id" to "acc-1",
                "in_reply_to" to "<parent@example>", "thread_references" to "<root@example> <parent@example>"
            ),
            accountId = "acc-1"
        )
        val savedCopy = json("uid" to 12L, "folder" to "Drafts", "account_id" to "acc-1")
        val decoded = decodeLockDraft(encodeLockDraft(seed, form, savedCopy, false, false, false, emptyMap()))!!
        assertEquals("draft", decoded.mode)
        assertEquals("draft-1", decoded.message!!.str("id"))
        assertEquals(12L, decoded.message!!.optLong("uid"))
        assertEquals("Drafts", decoded.message!!.str("folder"))
        assertEquals("acc-1", decoded.message!!.str("account_id"))
        assertEquals("<parent@example>", decoded.restore!!.inReplyTo)
        assertEquals("<root@example> <parent@example>", decoded.restore!!.references)
        val session = decoded.session!!
        assertFalse(session.dirty)
        assertEquals("Drafts", session.savedCopy!!.str("folder"))

        val payload = session.form.payload(decoded, save = true, savedCopy = session.savedCopy)
        assertEquals(12L, payload.optLong("existingUid"))
        assertEquals("Drafts", payload.str("existingFolder"))
        assertEquals("acc-1", payload.str("existingAccountId"))
        assertEquals("<parent@example>", payload.str("inReplyTo"))
        assertEquals("<root@example> <parent@example>", payload.str("references"))
    }

    @Test fun eligibilitySkipsScheduledSendingSentAndQueuedComposerStates(): Unit {
        val form = simpleForm()
        for (mode in listOf("new", "reply", "replyAll", "forward", "draft")) {
            val seed = ComposeSeed(mode = mode)
            assertTrue(mode, lockDraftEligible(seed, ComposerSession(form)))
        }
        assertFalse(lockDraftEligible(ComposeSeed(mode = "scheduled"), ComposerSession(form)))
        assertFalse(lockDraftEligible(ComposeSeed(mode = "unknown"), ComposerSession(form)))
        assertFalse(lockDraftEligible(null, ComposerSession(form)))
        assertFalse(lockDraftEligible(ComposeSeed(), null))

        fun blocked(configure: ComposerSession.() -> Unit) {
            val session = ComposerSession(form).apply(configure)
            assertFalse(lockDraftEligible(ComposeSeed(), session))
        }
        blocked { busy = true }
        blocked { autosaving = true }
        blocked { completed = "sent" }
        blocked { deliveryWarning = "partial delivery" }
        blocked { schedule(Instant.now().plusSeconds(120)) }
        blocked { sendPhase = SendPhase.PENDING }
        blocked { sendPhase = SendPhase.DELIVERING }
        blocked { sendPhase = SendPhase.SENT }
        blocked { sendPhase = SendPhase.FAILED }
        blocked { sendPhase = SendPhase.UNKNOWN }
        blocked { pendingSubmit = PendingComposerSend(save = false) }
        blocked { pendingDeliveryId = "pending-1" }
    }

    @Test fun decodeRejectsMalformedOrTamperedStashesInsteadOfRestoringBadState(): Unit {
        val valid = encodeLockDraft(simpleSeed("reply"), simpleForm(), null, true, false, false, emptyMap())
        assertNotNull(decodeLockDraft(JSONObject(valid.toString())))

        fun mutated(change: (JSONObject) -> Unit): ComposeSeed? {
            val copy = JSONObject(valid.toString())
            change(copy)
            return decodeLockDraft(copy)
        }
        assertNull(mutated { it.put("version", 2) })
        assertNull(mutated { it.put("version", "1") })
        assertNull(mutated { it.put("mode", "scheduled") })
        assertNull(mutated { it.remove("restore") })
        assertNull(mutated { it.getJSONObject("form").put("priority", "urgent") })
        assertNull(mutated { it.getJSONObject("form").getJSONObject("document").put("marks", "not-an-array") })
        assertNull(mutated {
            val document = it.getJSONObject("form").getJSONObject("document")
            document.put("text", "short")
            document.put("marks", JSONArray().put(json(
                "start" to 0, "end" to 10, "kind" to "BOLD", "value" to ""
            )))
        })
        assertNull(mutated {
            it.getJSONObject("form").getJSONArray("files").put(json("name" to "missing-source", "mime" to "text/plain"))
        })
        assertNull(mutated {
            it.getJSONObject("form").getJSONArray("files").put(json(
                "name" to "bad.bin", "mime" to "application/octet-stream", "part" to "1", "data" to "not-base64!"
            ))
        })
        val draftWithoutPointer = JSONObject(valid.toString())
        draftWithoutPointer.put("mode", "draft")
        draftWithoutPointer.remove("message")
        assertNull(decodeLockDraft(draftWithoutPointer))
    }

    @Test fun captureFailsSafelyWithoutThrowingForUnreadableOrInvalidAttachments(): Unit = runBlocking {
        val token = newLockDraftToken()
        val validFile = MailFile("note.txt", "text/plain", size = 3L, data = b64("abc"))
        val captured = captureLockDraftPayload(
            token, simpleSeed(), simpleForm(listOf(validFile)), null, true, false, false, emptyMap()
        ) { _, _ -> error("cached attachment data must not be re-read") }
        assertNotNull(captured)
        assertNotNull(decodeLockDraft(captured!!))

        assertNull(captureLockDraftPayload(
            "too-short", simpleSeed(), simpleForm(), null, false, false, false, emptyMap()
        ) { _, _ -> null })
        assertNull(captureLockDraftPayload(
            token, simpleSeed(), simpleForm(listOf(MailFile("ghost.bin", "application/octet-stream"))),
            null, false, false, false, emptyMap()
        ) { _, _ -> null })
        assertNull(captureLockDraftPayload(
            token, simpleSeed(), simpleForm(), null, false, false, false, mapOf("1" to "not-base64!")
        ) { _, _ -> null })
        assertNull(captureLockDraftPayload(
            token, simpleSeed("scheduled"), simpleForm(), null, false, false, false, emptyMap()
        ) { _, _ -> null })
        assertThrows(LockDraftRefused::class.java) {
            encodeLockDraft(
                simpleSeed(), simpleForm(listOf(MailFile("ghost.bin", "application/octet-stream"))),
                null, false, false, false, emptyMap()
            )
        }
        Unit
    }

    @Test fun tokenAndOwnerScopeStayOpaqueAndBoundToSession(): Unit {
        val token = newLockDraftToken()
        assertTrue(LOCK_DRAFT_TOKEN_RE.matches(token))
        assertEquals(32, token.length)
        assertNotEquals(token, newLockDraftToken())

        val owner = lockDraftOwner("https://mail.example.org", "user-1", "secret-session-cookie")!!
        assertEquals(owner, lockDraftOwner("https://mail.example.org", "user-1", "secret-session-cookie"))
        assertNotEquals(owner, lockDraftOwner("https://mail.example.org", "user-1", "other-cookie"))
        assertNotEquals(owner, lockDraftOwner("https://mail.example.org", "user-2", "secret-session-cookie"))
        assertNotEquals(owner, lockDraftOwner("https://other.example.org", "user-1", "secret-session-cookie"))
        assertFalse(owner.contains("secret-session-cookie"))
        assertFalse(owner.contains(token))
        assertNull(lockDraftOwner("https://mail.example.org", "", "cookie"))
        assertNull(lockDraftOwner("https://mail.example.org", "user-1", null))
        assertNull(lockDraftOwner("", "user-1", "cookie"))

        assertEquals(3L, base64DecodedSize(b64("abc")))
        assertNull(base64DecodedSize(""))
        assertNull(base64DecodedSize("not-base64!"))
    }

    @Test fun memoryFallbackDropsPlaintextOnceStoredOrRestored(): Unit {
        val seed = simpleSeed()
        val form = simpleForm()
        val savedCopy = json("uid" to 9L, "folder" to "Drafts", "account_id" to "acc-1")
        val owner = lockDraftOwner("https://mail.example.org", "user-1", "cookie")!!

        val stored = LockDraftPending(
            "token-1234567890abcdef", owner, "https://mail.example.org", "user-1",
            seed, form, savedCopy, true, false, false, mapOf("1" to b64("x"))
        ).apply { data = json("version" to 1) }
        stored.markStored()
        assertNull(stored.seed)
        assertNull(stored.form)
        assertNull(stored.savedCopy)
        assertNull(stored.data)
        assertTrue(stored.draftParts.isEmpty())
        assertNull(stored.takeMemorySeed())

        val refused = LockDraftPending(
            "token-1234567890abcdef", owner, "https://mail.example.org", "user-1",
            seed, form, savedCopy, true, false, false, mapOf("1" to b64("x"))
        ).apply { data = json("version" to 1) }
        refused.markRefused()
        assertSame(seed, refused.seed)
        assertNull(refused.form)
        assertNull(refused.savedCopy)
        assertNull(refused.data)
        assertTrue(refused.draftParts.isEmpty())
        assertTrue(refused.refused)
        assertSame(seed, refused.takeMemorySeed())
        assertNull(refused.seed)

        val memory = LockDraftPending(
            "token-1234567890abcdef", owner, "https://mail.example.org", "user-1",
            seed, form, savedCopy, false, false, false, emptyMap()
        )
        assertSame(seed, memory.takeMemorySeed())
        assertNull(memory.seed)
        assertNull(memory.form)
    }

    @Test fun uploadClassifiesStoredRefusedAndRetryResponses(): Unit = runBlocking {
        class FakeApi : MailApi {
            override val demo = false
            var response: () -> Any = { json("ok" to true) }
            val calls = mutableListOf<String>()
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                calls += "$method $path"
                return response()
            }
            override suspend fun download(path: String, output: OutputStream) { error("unused") }
        }
        val api = FakeApi()
        val token = newLockDraftToken()
        val data = json("version" to 1)

        assertSame(LockDraftUploadResult.Stored, uploadLockDraftStash(api, token, data))
        assertEquals("PUT /auth/compose-stash", api.calls.last())

        api.response = { json("ok" to false) }
        assertSame(LockDraftUploadResult.Refused, uploadLockDraftStash(api, token, data))
        api.response = { throw ApiError(413, json("error" to "Request too large")) }
        assertSame(LockDraftUploadResult.Refused, uploadLockDraftStash(api, token, data))
        api.response = { throw ApiError(400, json("error" to "Invalid token")) }
        assertSame(LockDraftUploadResult.Refused, uploadLockDraftStash(api, token, data))
        api.response = { throw ApiError(401, json("error" to "Not authenticated")) }
        assertSame(LockDraftUploadResult.Refused, uploadLockDraftStash(api, token, data))
        api.response = { throw ApiError(503, json("error" to "unavailable")) }
        assertSame(LockDraftUploadResult.Retry, uploadLockDraftStash(api, token, data))
        api.response = { throw ApiError(429, json("error" to "slow down")) }
        assertSame(LockDraftUploadResult.Retry, uploadLockDraftStash(api, token, data))
        api.response = { throw ApiError(408, json("error" to "timeout")) }
        assertSame(LockDraftUploadResult.Retry, uploadLockDraftStash(api, token, data))
        api.response = { throw IOException("offline") }
        assertSame(LockDraftUploadResult.Retry, uploadLockDraftStash(api, token, data))
        assertSame(LockDraftUploadResult.Refused, uploadLockDraftStash(api, "bad token", data))
        Unit
    }

    @Test fun fetchClassifiesLockedMissingRetryAndUnexpectedPayloads(): Unit = runBlocking {
        class FakeApi : MailApi {
            override val demo = false
            var response: () -> Any = { json("data" to json("version" to 1)) }
            var lastPath = ""
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                lastPath = "$method $path"
                return response()
            }
            override suspend fun download(path: String, output: OutputStream) { error("unused") }
        }
        val api = FakeApi()
        val token = newLockDraftToken()
        val found = fetchLockDraftStash(api, token)
        assertTrue(found is LockDraftFetchResult.Found)
        assertEquals("GET /auth/compose-stash/$token", api.lastPath)

        api.response = { throw ApiError(423, json("error" to "Locked", "locked" to true)) }
        assertSame(LockDraftFetchResult.Locked, fetchLockDraftStash(api, token))
        api.response = { throw ApiError(404, json("error" to "Not found")) }
        assertSame(LockDraftFetchResult.NotFound, fetchLockDraftStash(api, token))
        api.response = { throw ApiError(503, json("error" to "unavailable")) }
        assertSame(LockDraftFetchResult.Retry, fetchLockDraftStash(api, token))
        api.response = { throw ApiError(429, json("error" to "slow down")) }
        assertSame(LockDraftFetchResult.Retry, fetchLockDraftStash(api, token))
        api.response = { throw IOException("offline") }
        assertSame(LockDraftFetchResult.Retry, fetchLockDraftStash(api, token))
        api.response = { throw ApiError(400, json("error" to "Invalid token")) }
        assertSame(LockDraftFetchResult.Invalid, fetchLockDraftStash(api, token))
        api.response = { json("data" to JSONArray()) }
        assertSame(LockDraftFetchResult.Invalid, fetchLockDraftStash(api, token))
        api.response = { "not json" }
        assertSame(LockDraftFetchResult.Invalid, fetchLockDraftStash(api, token))
        assertSame(LockDraftFetchResult.Invalid, fetchLockDraftStash(api, "invalid-token"))
        Unit
    }
}
