package dev.mailflow.m3

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream

class AuthPolicyTest {
    private val origin = "https://mail.example.org"
    private val token = "abcdef01".repeat(8)
    private val policy = AuthPolicy(origin, "MailFlow", registrationOpen = true, ssoOnly = false)

    @Test fun invitationAndResetLinksUseOnlyTheSelectedOrigin() {
        assertEquals(token, authToken(origin, "  $token ", AuthLink.INVITE))
        assertEquals(token, authToken(origin, "$origin/register?invite=$token", AuthLink.INVITE))
        assertEquals(token, authToken(origin, "$origin/?reset_token=$token", AuthLink.RESET))
        assertEquals(token, authToken(origin, "$origin/login?reset_token=$token", AuthLink.RESET))
        for (invalid in listOf(
            "https://other.example.org/register?invite=$token", "http://mail.example.org/?invite=$token",
            "https://mail.example.org:444/register?invite=$token", "https://a@mail.example.org/?invite=$token",
            "$origin/login?invite=$token", "$origin/?invite=$token&invite=$token", "$origin/?invite=$token#other",
            "$origin/?reset_token=$token", "$origin/?invite=abc", "", "$token/../../me"
        )) assertThrows(IllegalArgumentException::class.java) { authToken(origin, invalid, AuthLink.INVITE) }
    }

    @Test fun registrationRequiresCurrentPolicyAndTheVerifiedInvitation() {
        val invited = VerifiedInvite(origin, token, "member@example.org")
        val closed = policy.copy(registrationOpen = false)
        assertEquals("member", policy.registrationBody("  member ", "password", "", null).str("username"))
        assertEquals(token, closed.registrationBody("member", "password", "$origin/register?invite=$token", invited).str("inviteToken"))
        for ((value, verified) in listOf("" to null, token to null, token to VerifiedInvite("https://other.org", token, ""),
            "f".repeat(64) to invited)) {
            assertThrows(IllegalArgumentException::class.java) { closed.registrationBody("member", "password", value, verified) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            policy.copy(ssoOnly = true).registrationBody("member", "password", token, invited)
        }
    }

    @Test fun passwordChecksIncludeByteLengthAndConfirmation() {
        newPasswordCheck("correct1", "correct1")
        newPasswordCheck("암".repeat(24))
        assertThrows(IllegalArgumentException::class.java) { newPasswordCheck("암".repeat(25)) }
        assertThrows(IllegalArgumentException::class.java) { newPasswordCheck("short") }
        assertThrows(IllegalArgumentException::class.java) { newPasswordCheck("correct1", "correct2") }
        assertThrows(IllegalArgumentException::class.java) { policy.registrationBody("a\nb", "password", "", null) }
    }

    @Test fun providerPolicyAndInviteChecksUsePublicRoutes() = runBlocking {
        val api = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                assertEquals("GET", method)
                assertNull(body)
                return when (path) {
                    "/auth/registration-status" -> json("open" to true, "internalAuthDisabled" to true, "displayName" to "Public Mail")
                    "/auth/oidc/providers" -> json("providers" to JSONArray().put(json("slug" to "../bad", "name" to "bad"))
                        .put(json("slug" to "office", "name" to "Work"))
                        .put(json("slug" to "office", "name" to "Duplicate")))
                    "/auth/invite/$token" -> json("valid" to true, "email" to "member@example.org")
                    else -> error(path)
                }
            }
            override suspend fun download(path: String, output: OutputStream) = error(path)
        }
        val status = api.authPolicy(origin)
        assertTrue(status.ssoOnly)
        assertFalse(status.registrationOpen)
        assertEquals("Public Mail", status.displayName)
        assertEquals(listOf(AuthProvider("office", "Work")), api.authProviders())
        assertEquals("member@example.org", api.validateInvite(origin, "$origin/register?invite=$token").email)
    }

    @Test fun externalRecipientListsAreBoundedAndRejectInjectedAddresses() {
        assertEquals(listOf("a@example.org", "b+work@example.org", "c@example.org"),
            sharedAddresses(listOf("a@example.org, b+work@example.org", "c@example.org", "A@example.org")))
        for (invalid in listOf("a@example.org\nCC: b@example.org", "b@example.org\u202E", "missing", "<a@example.org>")) {
            assertThrows(IllegalArgumentException::class.java) { sharedAddresses(listOf(invalid)) }
        }
        assertThrows(IllegalArgumentException::class.java) { sharedAddresses(List(101) { "u$it@example.org" }) }
    }
}
