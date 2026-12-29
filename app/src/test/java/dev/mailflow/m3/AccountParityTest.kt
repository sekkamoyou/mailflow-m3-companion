package dev.mailflow.m3

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream

class AccountParityTest {
    @Test fun detectsProvidersByDomainLikeWeb() {
        val cases = mapOf(
            "maria.lopez@outlook.com" to MailProvider.MICROSOFT_PERSONAL,
            "Maria@Hotmail.co.uk" to MailProvider.MICROSOFT_PERSONAL,
            "me@live.fr" to MailProvider.MICROSOFT_PERSONAL,
            "me@msn.com" to MailProvider.MICROSOFT_PERSONAL,
            "me@windowslive.com" to MailProvider.MICROSOFT_PERSONAL,
            "me@outlook.com.br" to MailProvider.MICROSOFT_PERSONAL,
            "  me@outlook.de  " to MailProvider.MICROSOFT_PERSONAL,
            "me@gmail.com" to MailProvider.GMAIL,
            "me@googlemail.com" to MailProvider.GMAIL,
            "me@yahoo.com" to MailProvider.YAHOO,
            "me@yahoo.co.uk" to MailProvider.YAHOO,
            "me@yahoo.co.jp" to MailProvider.OTHER,
            "me@ymail.com" to MailProvider.YAHOO,
            "me@icloud.com" to MailProvider.ICLOUD,
            "me@me.com" to MailProvider.ICLOUD,
            "me@mac.com" to MailProvider.ICLOUD,
            "me@contoso.com" to MailProvider.OTHER,
            "me@outlookfan.com" to MailProvider.OTHER,
            "me@live.example.org" to MailProvider.OTHER,
            "me@mail.gmail.com" to MailProvider.OTHER,
            "me@company.onmicrosoft.com" to MailProvider.OTHER
        )
        for ((email, expected) in cases) assertEquals(email, expected, detectProvider(email))
        for (bad in listOf("", "maria", "maria@", "@outlook.com", "maria@outlook", "a b@outlook.com"))
            assertNull(bad, detectProvider(bad))
        assertEquals("outlook.com", emailDomain(" Me@Outlook.COM "))
    }

    @Test fun prefillCarriesEmailLoginAndProviderHosts() {
        val gmail = prefilledAccount("me@gmail.com", MailProvider.GMAIL)
        assertEquals("me@gmail.com", gmail.str("email_address"))
        assertEquals("me@gmail.com", gmail.str("auth_user"))
        assertEquals("imap.gmail.com", gmail.str("imap_host"))
        assertEquals("smtp.gmail.com", gmail.str("smtp_host"))
        assertEquals("993", gmail.str("imap_port"))
        assertEquals("587", gmail.str("smtp_port"))
        val other = prefilledAccount(" me@example.org ", MailProvider.OTHER)
        assertEquals("me@example.org", other.str("email_address"))
        assertFalse(other.has("imap_host"))
    }

    @Test fun smtpHostIsOptionalForCreationAndClearing() {
        val form = AccountFields(JSONObject()).copy(
            name = "Receive only", email = "me@example.org", imapHost = "imap.example.org", smtpHost = ""
        )
        val create = form.payload(JSONObject(), "pass", "")
        assertEquals(JSONObject.NULL, create.opt("smtp_host"))
        assertEquals("me@example.org", create.str("auth_user"))
        assertThrows(IllegalArgumentException::class.java) {
            form.copy(smtpHost = "bad host").payload(JSONObject(), "pass", "")
        }
        val existing = json("id" to "1", "name" to "Me", "email_address" to "me@example.org",
            "imap_host" to "imap.example.org", "smtp_host" to "smtp.example.org")
        val clear = AccountFields(existing).copy(smtpHost = "").payload(existing, "", "")
        assertEquals(JSONObject.NULL, clear.get("smtp_host"))
    }

    @Test fun autoRecipientsSplitOnWhitespaceAndSemicolons() {
        val row = json("id" to "one", "name" to "Me", "email_address" to "me@example.org")
        val form = AccountFields(row).copy(cc = "a@example.org b@example.org;\nc@example.org, A@example.org")
        val patch = form.payload(row, "", "")
        val cc = patch.getJSONArray("auto_cc_addresses")
        assertEquals(listOf("a@example.org", "b@example.org", "c@example.org"),
            (0 until cc.length()).map { cc.getString(it) })
    }

    @Test fun delegatedOAuthMailboxCanResetToOwnAddress() {
        val row = json("id" to "one", "name" to "Me", "email_address" to "me@example.org",
            "auth_user" to "shared@example.org", "oauth_provider" to "microsoft")
        val reset = AccountFields(row).copy(user = "").payload(row, "", "")
        assertEquals("me@example.org", reset.str("auth_user"))
        assertEquals(1, reset.length())
        val unchanged = runCatching { AccountFields(row).copy(user = "").payload(row.with("auth_user", ""), "", "") }
        assertTrue(unchanged.isFailure) // no changes -> error, never overwrites server fields
    }

    @Test fun trustedAuthservIdMatchesServerShapeAndNormalization() {
        assertNull(trustedAuthservId("  "))
        assertEquals("mx.example.com", trustedAuthservId(" MX.Example.COM "))
        assertEquals("mx.example.com", trustedAuthservId("mx.example.com/tenant"))
        assertEquals("a.b-c_d:e", trustedAuthservId("a.b-c_d:e/f"))
        for (bad in listOf("mx[example].com", "mx.example.com/]", "a b", "x".repeat(256)))
            assertThrows(IllegalArgumentException::class.java) { trustedAuthservId(bad) }
        val account = json("id" to "1", "name" to "Me", "email_address" to "me@example.org",
            "imap_host" to "imap.example.org", "antispam_enabled" to false, "trusted_authserv_id" to "")
        val patch = trustedAuthservUpdate(account, true, "MX.Example.com/path")
        assertTrue(patch.getBoolean("antispam_enabled"))
        assertEquals("mx.example.com", patch.getString("trusted_authserv_id"))
        val form = AccountFields(account).copy(antispam = true, trustedAuthserv = "mx[bad].com")
        assertThrows(IllegalArgumentException::class.java) { form.payload(account, "", "") }
        val ok = AccountFields(account).copy(antispam = true, trustedAuthserv = "mx.example.com/path")
            .payload(account, "", "")
        assertEquals("mx.example.com", ok.getString("trusted_authserv_id"))
    }

    @Test fun accountErrorsMapCodesToCopyAndActions() {
        val personal = json("oauth_provider" to "microsoft", "email_address" to "me@outlook.com",
            "sync_error" to "User is authenticated but not connected.", "sync_error_code" to "ms_imap_disabled_personal")
        val p = describeAccountError(personal)!!
        assertEquals(AccountErrorKind.IMAP_OFF_PERSONAL, p.kind)
        assertEquals(listOf(AccountErrorAction.OPEN_OUTLOOK, AccountErrorAction.RETRY), p.actions)
        assertEquals(3, p.steps.size)
        assertEquals(personal.str("sync_error"), p.detail)
        assertEquals("IMAP 켜기", p.label)
        val work = describeAccountError(json("sync_error" to "x", "sync_error_code" to "ms_imap_disabled_work",
            "email_address" to "me@contoso.com"))!!
        assertEquals(listOf(AccountErrorAction.RETRY), work.actions)
        assertTrue(work.body.contains("me@contoso.com"))
        val google = describeAccountError(json("oauth_provider" to "google", "sync_error" to "x",
            "sync_error_code" to "oauth_reauth"))!!
        assertTrue(google.title.contains("Google"))
        assertEquals(listOf(AccountErrorAction.SIGN_IN), google.actions)
        val password = describeAccountError(json("oauth_provider" to "", "sync_error" to "x",
            "sync_error_code" to "oauth_reauth"))!!
        assertEquals(listOf(AccountErrorAction.RETRY), password.actions)
        val appUser = describeAccountError(json("sync_error" to "x", "sync_error_code" to "oauth_app_config"))!!
        assertTrue(appUser.body.contains("관리자"))
        assertTrue(describeAccountError(json("sync_error" to "x", "sync_error_code" to "oauth_app_config"), isAdmin = true)!!
            .body.contains("이메일 제공업체"))
        assertEquals(listOf(AccountErrorAction.EDIT, AccountErrorAction.RETRY),
            describeAccountError(json("sync_error" to "x", "sync_error_code" to "auth_failed"))!!.actions)
        val unknown = describeAccountError(json("sync_error" to "timeout", "sync_error_code" to "new"))!!
        assertEquals(AccountErrorKind.CONNECTION, unknown.kind)
        assertEquals(listOf(AccountErrorAction.RETRY), unknown.actions)
        assertTrue(accountNeedsSignIn(json("oauth_provider" to "microsoft", "sync_error" to "x",
            "sync_error_code" to "oauth_reauth")))
        assertFalse(accountNeedsSignIn(json("oauth_provider" to "microsoft", "sync_error" to "x",
            "sync_error_code" to "ms_imap_disabled_personal")))
        assertNull(describeAccountError(json("sync_error" to "")))
    }

    @Test fun signInResultsAndWrongAccountAreGuarded() {
        val connected = signInResultNotice(json("connection" to "connected", "email" to "a@example.org"), "google")!!
        assertFalse(connected.failed)
        assertTrue(connected.message.contains("a@example.org"))
        val connecting = signInResultNotice(json("connection" to "connecting", "email" to "a@example.org"), "google")!!
        assertFalse(connecting.failed)
        val failed = signInResultNotice(json("connection" to "failed", "email" to "a@contoso.com",
            "code" to "ms_imap_disabled_work", "error" to "x"), "microsoft")!!
        assertTrue(failed.failed)
        assertTrue(failed.message.contains("IMAP"))
        assertNull(signInResultNotice(null, "microsoft"))
        val wrong = json("error" to "wrong_account", "signedInAs" to "other@hotmail.com", "expected" to "me@outlook.com")
        assertEquals("other@hotmail.com" to "me@outlook.com", trustedWrongAccount(wrong, true))
        assertNull(trustedWrongAccount(wrong, false))
        assertNull(trustedWrongAccount(wrong.with("signedInAs", "call 555-0100"), true))
        assertTrue(wrongAccountText("other@hotmail.com", "me@outlook.com").contains("me@outlook.com"))
    }

    @Test fun integrationCapsMirrorAddAccountAvailability() {
        val caps = IntegrationCaps.parse(json(
            "google" to json("signIn" to true),
            "microsoft" to json("personalAccounts" to true, "workAccounts" to true,
                "personalVia" to "shared", "personalRedirect" to false, "workRedirect" to true)
        ))
        assertTrue(caps.googleSignIn)
        assertTrue(caps.microsoftPersonal && caps.microsoftWork)
        assertTrue(caps.microsoftRedirect("work"))
        assertFalse(caps.microsoftRedirect("personal"))
        assertTrue(caps.microsoftSharedApp("personal"))
        assertFalse(caps.microsoftSharedApp("work"))
        assertEquals("work", caps.microsoftKind("me@contoso.com"))
        assertEquals("personal", caps.microsoftKind("me@outlook.com"))
        assertTrue(caps.microsoftOffered("personal"))
        val empty = IntegrationCaps.parse(null)
        assertFalse(empty.googleSignIn || empty.microsoftPersonal || empty.microsoftOffered("work"))
        assertTrue(isMicrosoftImapHost("imap-mail.outlook.com"))
        assertTrue(isMicrosoftImapHost("outlook.office365.com"))
        assertFalse(isMicrosoftImapHost("imap.gmail.com"))
    }

    @Test fun signatureImageLimitIs300Kb() {
        assertTrue(signatureImageAllowed(SIGNATURE_IMAGE_MAX_BYTES, "image/png"))
        assertFalse(signatureImageAllowed(SIGNATURE_IMAGE_MAX_BYTES + 1, "image/png"))
        assertFalse(signatureImageAllowed(0, "image/png"))
        assertFalse(signatureImageAllowed(100, "image/svg+xml"))
        assertFalse(signatureImageAllowed(100, null))
    }

    private class FakeApi(private val handler: (String, String, JSONObject?) -> Any) : MailApi {
        override val demo = false
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any =
            handler(method, path, body)
        override suspend fun download(path: String, output: OutputStream) = error("unexpected download")
    }

    @Test fun browserSignInOutcomeUsesOAuthResultThenAccountList() = runBlocking {
        val repairId = "2947ae1d-d743-4233-8557-d991dfdf101f"
        val wrong = FakeApi { _, path, _ ->
            when (path) {
                "/oauth/result" -> json("result" to json("error" to "wrong_account",
                    "signedInAs" to "other@hotmail.com", "expected" to "me@outlook.com"))
                else -> error("unexpected $path")
            }
        }
        val wrongOutcome = settleBrowserSignIn(wrong, "microsoft", repairId, emptySet(), false)
        assertTrue(wrongOutcome.notice!!.failed)
        assertTrue(wrongOutcome.notice.message.contains("me@outlook.com"))
        assertTrue(wrongOutcome.notice.message.contains("other@hotmail.com"))

        val failedAfterRepair = FakeApi { _, path, _ ->
            when (path) {
                "/oauth/result" -> json("result" to null)
                "/accounts" -> JSONArray().put(json("id" to repairId, "email_address" to "me@outlook.com",
                    "oauth_provider" to "microsoft", "sync_error" to "IMAP off", "sync_error_code" to "ms_imap_disabled_personal"))
                else -> error("unexpected $path")
            }
        }
        val repaired = settleBrowserSignIn(failedAfterRepair, "microsoft", repairId, emptySet(), false)
        assertTrue(repaired.notice!!.failed)
        assertEquals(repairId, repaired.retryAccountId)
        assertTrue(repaired.notice.message.contains("IMAP"))

        val added = FakeApi { _, path, _ ->
            when (path) {
                "/oauth/result" -> json("result" to null)
                "/accounts" -> JSONArray().put(json("id" to "new-id", "email_address" to "me@gmail.com",
                    "oauth_provider" to "google"))
                else -> error("unexpected $path")
            }
        }
        val addedOutcome = settleBrowserSignIn(added, "google", null, setOf("old-id"), false)
        assertFalse(addedOutcome.notice!!.failed)
        assertTrue(addedOutcome.notice.message.contains("me@gmail.com"))

        val unresolved = FakeApi { _, path, _ ->
            when (path) {
                "/oauth/result" -> json("result" to null)
                "/accounts" -> JSONArray()
                else -> error("unexpected $path")
            }
        }
        val unresolvedOutcome = settleBrowserSignIn(unresolved, "google", repairId, emptySet(), false)
        assertTrue(unresolvedOutcome.notice!!.failed)
        assertTrue(unresolvedOutcome.notice.message.contains("확인"))
    }

    @Test fun oauthResultReferenceIsOpaqueAndOnlyAddedWhenValid() {
        val ref = "ref_0123456789abcdefghijklmnopqrstuvwxyzABCD"
        assertEquals(ref, oauthResultReference(json("reference" to ref, "expiresIn" to 600)))
        assertNull(oauthResultReference(json("reference" to "short")))
        assertNull(oauthResultReference(json("reference" to "has spaces 01234567890123456789")))
        assertNull(oauthResultReference(null))
        assertEquals(JSONObject().apply { put("provider", "google") }.toString(), oauthResultStartBody("google").toString())
        val repair = oauthResultStartBody("microsoft", "11111111-1111-4111-8111-111111111111")
        assertEquals("microsoft", repair.str("provider"))
        assertEquals("11111111-1111-4111-8111-111111111111", repair.str("accountId"))
        assertThrows(IllegalArgumentException::class.java) { oauthResultStartBody("yahoo") }
        assertThrows(IllegalArgumentException::class.java) {
            oauthResultConsumeBody("bad", "google")
        }
        val consume = oauthResultConsumeBody(ref, "google", null)
        assertEquals(ref, consume.str("reference"))
        assertEquals("google", consume.str("provider"))
        assertFalse(consume.has("accountId"))

        val repaired = providerLoginUrl("https://mail.example.org", "user-1", "google", null, ref)
        assertTrue(repaired.endsWith("&flow=$ref"))
        assertEquals("https://mail.example.org/oauth/android/google?owner=WMRDrOVTlKsiAdtJgS5FfITI6w1B_xxk2OSS5VEZRFE&accountId=2947ae1d-d743-4233-8557-d991dfdf101f",
            providerLoginUrl("https://mail.example.org", "user-1", "google", "2947ae1d-d743-4233-8557-d991dfdf101f"))
        assertThrows(IllegalArgumentException::class.java) {
            providerLoginUrl("https://mail.example.org", "user-1", "google", null, "short")
        }
    }

    @Test fun browserSignInConsumesOneTimeOutcomeBeforeFallback() = runBlocking {
        val ref = "ref_0123456789abcdefghijklmnopqrstuvwxyzABCD"
        val repairId = "2947ae1d-d743-4233-8557-d991dfdf101f"
        val calls = mutableListOf<String>()
        val wrong = FakeApi { method, path, body ->
            calls.add("$method $path")
            when (path) {
                "/oauth/android/result/consume" -> {
                    assertEquals("POST", method)
                    assertEquals(ref, body?.str("reference"))
                    assertEquals("microsoft", body?.str("provider"))
                    assertEquals(repairId, body?.str("accountId"))
                    json("status" to "done", "result" to json("error" to "wrong_account",
                        "signedInAs" to "other@hotmail.com", "expected" to "me@outlook.com"))
                }
                else -> error("unexpected $method $path")
            }
        }
        val wrongOutcome = settleBrowserSignIn(wrong, "microsoft", repairId, emptySet(), false, reference = ref, pollDelayMs = 0)
        assertTrue(wrongOutcome.notice!!.failed)
        assertTrue(wrongOutcome.notice.message.contains("other@hotmail.com"))
        assertTrue(wrongOutcome.notice.message.contains("me@outlook.com"))
        assertEquals("", wrongOutcome.retryAccountId)
        assertEquals(listOf("POST /oauth/android/result/consume"), calls)

        var polls = 0
        val pendingThenDone = FakeApi { _, path, _ ->
            when (path) {
                "/oauth/android/result/consume" -> {
                    polls++
                    if (polls < 3) json("status" to "pending")
                    else json("status" to "done", "result" to json("provider" to "google",
                        "accountId" to "acc-1", "email" to "me@gmail.com", "connection" to "connected"))
                }
                else -> error("unexpected $path")
            }
        }
        val connected = settleBrowserSignIn(pendingThenDone, "google", null, emptySet(), false,
            reference = ref, pollDelayMs = 0)
        assertFalse(connected.notice!!.failed)
        assertTrue(connected.notice.message.contains("me@gmail.com"))
        assertEquals(3, polls)

        var bounded = 0
        val foreverPending = FakeApi { _, path, _ ->
            when (path) {
                "/oauth/android/result/consume" -> { bounded++; json("status" to "pending") }
                else -> error("unexpected $path")
            }
        }
        val waiting = settleBrowserSignIn(foreverPending, "google", null, emptySet(), false,
            reference = ref, pollDelayMs = 0, pollAttempts = 2)
        assertFalse(waiting.notice!!.failed)
        assertTrue(waiting.notice.message.contains("확인"))
        assertEquals(2, bounded)

        val unavailable = FakeApi { _, path, _ ->
            when (path) {
                "/oauth/android/result/consume" -> error("HTTP 404")
                "/oauth/result" -> json("result" to null)
                "/accounts" -> JSONArray().put(json("id" to "new-id", "email_address" to "me@gmail.com",
                    "oauth_provider" to "google"))
                else -> error("unexpected $path")
            }
        }
        val fallback = settleBrowserSignIn(unavailable, "google", null, setOf("old-id"), false,
            reference = ref, pollDelayMs = 0)
        assertFalse(fallback.notice!!.failed)
        assertTrue(fallback.notice.message.contains("me@gmail.com"))

        // A consumed outcome is never replayed: the next consume gets "missing" and the
        // account-list fallback reports only what is still observable.
        val replayed = FakeApi { _, path, _ ->
            when (path) {
                "/oauth/android/result/consume" -> json("status" to "missing")
                "/oauth/result" -> json("result" to null)
                "/accounts" -> JSONArray()
                else -> error("unexpected $path")
            }
        }
        val replayOutcome = settleBrowserSignIn(replayed, "google", repairId, emptySet(), false,
            reference = ref, pollDelayMs = 0)
        assertTrue(replayOutcome.notice!!.failed)
        assertTrue(replayOutcome.notice.message.contains("확인"))
    }

    @Test fun contactAvatarCandidatesFollowSettingsAndRejectBadDomains() {
        assertEquals("example.com", senderDomainFromEmail("me@Example.com"))
        assertEquals("mail.example.co.uk", senderDomainFromEmail("me@mail.example.co.uk"))
        assertNull(senderDomainFromEmail("ops@intranet"))
        assertNull(senderDomainFromEmail("a@192.168.1.5"))
        assertNull(senderDomainFromEmail("a@example.com:8080"))
        assertNull(senderDomainFromEmail("a@example.com/path"))
        assertNull(senderDomainFromEmail("a@@example.com"))
        val prefs = json("gravatarAvatars" to true, "senderFavicons" to true)
        assertEquals(
            listOf("/contacts/photo?email=me%40example.com", "/contacts/gravatar?email=me%40example.com",
                "/sender-favicons/example.com"),
            avatarPaths("me@example.com", true, prefs)
        )
        assertEquals(listOf("/contacts/photo?email=me%40example.com"), avatarPaths("me@example.com", true, json()))
        assertEquals(listOf("/sender-favicons/example.com"),
            avatarPaths("me@example.com", false, json("senderFavicons" to true)))
        assertTrue(avatarPaths("", true, prefs).isEmpty())
        assertEquals("직장", contactEmailType("work"))
        assertEquals("휴대전화", contactPhoneType("cell"))
        assertEquals("팩스", contactPhoneType("fax"))
    }
}
