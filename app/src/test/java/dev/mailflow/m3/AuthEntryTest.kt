package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test
import java.net.URLEncoder

class AuthEntryTest {
    private val origin = "https://mail.example.org"
    private val inviteToken = "abcdef01".repeat(8)
    private val resetToken = "01234567".repeat(8)
    private val inviteLink = "$origin/register?invite=$inviteToken"
    private val resetLink = "$origin/?reset_token=$resetToken"

    private fun deepLink(inner: String, prefix: String = "dev.mailflow.m3:/auth?url="): String =
        prefix + URLEncoder.encode(inner, "UTF-8")

    @Test fun deepLinkAcceptsOneEncodedExactHttpsInvitationOrResetUrl() {
        val invite = parseAuthEntryDeepLink(deepLink(inviteLink))
        assertTrue(invite is AuthDeepLinkResult.Entry)
        val inviteEntry = (invite as AuthDeepLinkResult.Entry).entry
        assertEquals(AuthLink.INVITE, inviteEntry.type)
        assertEquals(origin, inviteEntry.origin)
        assertEquals(inviteLink, inviteEntry.link)

        val reset = parseAuthEntryDeepLink(deepLink(resetLink))
        assertTrue(reset is AuthDeepLinkResult.Entry)
        val resetEntry = (reset as AuthDeepLinkResult.Entry).entry
        assertEquals(AuthLink.RESET, resetEntry.type)
        assertEquals(origin, resetEntry.origin)
        assertEquals(resetLink, resetEntry.link)

        // Not a bearer token in toString/debug output.
        assertFalse(inviteEntry.toString().contains(inviteToken))
        assertFalse(resetEntry.toString().contains(resetToken))

        val hostForm = parseAuthEntryDeepLink(deepLink(inviteLink, "dev.mailflow.m3://auth?url="))
        assertTrue(hostForm is AuthDeepLinkResult.Entry)
    }

    @Test fun deepLinkRejectsMalformedDuplicateParamsWrongPathsAndNonAuthLinks() {
        val encoded = URLEncoder.encode(inviteLink, "UTF-8")
        val malformed = listOf(
            "dev.mailflow.m3:/auth",
            "dev.mailflow.m3:/auth?",
            "dev.mailflow.m3:/auth?url=",
            "dev.mailflow.m3:/auth?url",
            "dev.mailflow.m3:/auth?URL=$encoded",
            "dev.mailflow.m3:/auth?url=$encoded&url=$encoded",
            "dev.mailflow.m3:/auth?url=$encoded&extra=1",
            "dev.mailflow.m3:/auth?url=$encoded&",
            "dev.mailflow.m3:/auth?url=%ZZ",
            "dev.mailflow.m3:/auth?url=$encoded#fragment",
            "dev.mailflow.m3://auth/?url=$encoded",
            "dev.mailflow.m3://auth:443?url=$encoded",
            "dev.mailflow.m3:/auth?url=" + URLEncoder.encode("http://mail.example.org/register?invite=$inviteToken", "UTF-8"),
            "dev.mailflow.m3:/auth?url=" + URLEncoder.encode("$origin/register?invite=$inviteToken#x", "UTF-8"),
            "dev.mailflow.m3:/auth?url=" + URLEncoder.encode("$origin/register?invite=$inviteToken&invite=$inviteToken", "UTF-8"),
            "dev.mailflow.m3:/auth?url=" + URLEncoder.encode("$origin/login?invite=$inviteToken", "UTF-8"),
            "dev.mailflow.m3:/auth?url=" + URLEncoder.encode("$origin/?invite=$inviteToken&reset_token=$resetToken", "UTF-8"),
            "dev.mailflow.m3:/auth?url=" + URLEncoder.encode("$origin/register?invite=abc", "UTF-8"),
            "dev.mailflow.m3:/auth?url=" + URLEncoder.encode("https://a@mail.example.org/register?invite=$inviteToken", "UTF-8"),
            "dev.mailflow.m3:/auth?url=$encoded extra",
            "dev.mailflow.m3:/auth?url=$encoded\n"
        )
        for (raw in malformed) {
            assertEquals("$raw", AuthDeepLinkResult.Malformed, parseAuthEntryDeepLink(raw))
        }
        // Existing browser-login and device-link schemes and broad https filters stay untouched.
        for (raw in listOf(
            "dev.mailflow.m3:/signin#state=x&code=y",
            "dev.mailflow.m3:/open?url=" + URLEncoder.encode("https://mail.example.org/#m=abc", "UTF-8"),
            "https://mail.example.org/register?invite=$inviteToken",
            "https://example.org/elsewhere?url=$encoded",
            null,
            ""
        )) assertEquals("$raw", AuthDeepLinkResult.NotAuth, parseAuthEntryDeepLink(raw))
    }

    @Test fun authEntryLinksKeepExactPathQueryOriginRules() {
        assertEquals(AuthEntryLink(AuthLink.INVITE, origin, inviteLink), parseAuthEntryLink(inviteLink))
        assertEquals(AuthEntryLink(AuthLink.RESET, origin, "$origin/login?reset_token=$resetToken"),
            parseAuthEntryLink("$origin/login?reset_token=$resetToken"))
        assertEquals(AuthEntryLink(AuthLink.RESET, origin, resetLink), parseAuthEntryLink("  $resetLink  "))
        assertEquals("https://mail.example.org:8443", parseAuthEntryLink(
            "https://mail.example.org:8443/register?invite=$inviteToken")?.origin)
        assertEquals(AuthEntryLink(AuthLink.INVITE, origin, inviteLink), parseAuthEntryLink(inviteLink, origin))

        val otherOriginLink = "https://other.example.org/register?invite=$inviteToken"
        // Discovery remembers the link's origin for the confirmation dialog, but validation
        // with an expected origin (and authToken) stays strictly same-origin.
        assertEquals(AuthEntryLink(AuthLink.INVITE, "https://other.example.org", otherOriginLink),
            parseAuthEntryLink(otherOriginLink))
        assertNull(parseAuthEntryLink(otherOriginLink, origin))
        assertNull(parseAuthEntryLink(inviteLink, "https://other.example.org"))
        assertFalse(AuthEntryLink(AuthLink.INVITE, origin, inviteLink).toString().contains(inviteToken))

        for (invalid in listOf(
            "http://mail.example.org/register?invite=$inviteToken",
            "https://mail.example.org/register?invite=$inviteToken#x",
            "https://mail.example.org/register?invite=$inviteToken&x=1",
            "https://mail.example.org/register?invite=$inviteToken&invite=$inviteToken",
            "https://mail.example.org/register?reset_token=$resetToken",
            "https://mail.example.org/?reset_token=$resetToken&extra=1",
            "https://user:pass@mail.example.org/register?invite=$inviteToken",
            "https://mail.example.org/register?invite=$inviteToken%20",
            "https://mail.example.org/register?invite=",
            "https://mail.example.org/register?invite=abc",
            inviteToken,
            ""
        )) {
            assertNull(invalid, parseAuthEntryLink(invalid, origin))
        }
        // The origin comparison still belongs to authToken and is checked on confirmation.
        assertThrows(IllegalArgumentException::class.java) {
            authToken("https://other.example.org", inviteLink, AuthLink.INVITE)
        }
        assertEquals(inviteToken, authToken(origin, inviteLink, AuthLink.INVITE))
        assertEquals(resetToken, authToken(origin, resetLink, AuthLink.RESET))
        for (invalid in listOf(
            "$origin/register?invite=$inviteToken&",
            "$origin/register?invite=$inviteToken&invite=$inviteToken",
            "$origin/register?x=1&invite=$inviteToken",
            "$origin/register?invite=$inviteToken#fragment"
        )) assertThrows(IllegalArgumentException::class.java) { authToken(origin, invalid, AuthLink.INVITE) }
    }

    @Test fun sharedTextFindsOneValidLinkAndNeverFallsBackToDraft() {
        val invite = classifyAuthShareText(inviteLink)
        assertTrue(invite is AuthShareResult.Entry)
        assertEquals(AuthLink.INVITE, (invite as AuthShareResult.Entry).entry.type)
        assertEquals(origin, invite.entry.origin)

        val prose = classifyAuthShareText("Reset your password here: $resetLink\nThis link expires in 1 hour.")
        assertTrue(prose is AuthShareResult.Entry)
        assertEquals(AuthLink.RESET, (prose as AuthShareResult.Entry).entry.type)

        val sharedDeep = classifyAuthShareText(deepLink(inviteLink))
        assertTrue(sharedDeep is AuthShareResult.Entry)
        assertEquals(AuthLink.INVITE, (sharedDeep as AuthShareResult.Entry).entry.type)

        for (ordinary in listOf(
            "hello world",
            "https://mail.example.org/",
            "https://example.org/article?next=https://mail.example.org/",
            "Mailto: someone@example.org"
        )) assertEquals(ordinary, AuthShareResult.Ordinary, classifyAuthShareText(ordinary))

        assertEquals(AuthShareResult.Rejected(AuthShareProblem.MULTIPLE),
            classifyAuthShareText("$inviteLink and $resetLink"))
        assertEquals(AuthShareResult.Rejected(AuthShareProblem.MULTIPLE),
            classifyAuthShareText("$inviteLink and https://example.org/other"))
        for (malformed in listOf(
            "$origin/register?invite=abc",
            "$origin/register?invite=$inviteToken&invite=$inviteToken",
            "http://mail.example.org/register?invite=$inviteToken",
            "https://mail.example.org/register?invite=$inviteToken#fragment",
            "invite=$inviteToken",
            deepLink(inviteLink) + "&extra=1"
        )) assertEquals(malformed, AuthShareResult.Rejected(AuthShareProblem.MALFORMED), classifyAuthShareText(malformed))
        for (tokenOnly in listOf(inviteToken, "Invite code: $resetToken", resetToken)) {
            assertEquals(tokenOnly, AuthShareResult.Rejected(AuthShareProblem.TOKEN), classifyAuthShareText(tokenOnly))
        }
    }
}
