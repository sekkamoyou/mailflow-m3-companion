package dev.mailflow.m3

import android.content.Intent
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class BrowserLoginTest {
    @Test fun loginRedirectIsBoundToTheInitiatingRequest() {
        val login = BrowserLogin("https://mail.example.org")
        val args = Uri.parse("https://localhost/?" + login.url.substringAfter('?'))
        val state = args.getQueryParameter("state")
        val expected = Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(login.verifier.toByteArray(Charsets.US_ASCII)))
        assertEquals(expected, args.getQueryParameter("challenge"))
        assertFalse(login.url.contains(login.verifier))
        val code = "z".repeat(43)
        val callback = "dev.mailflow.m3:/signin#state=$state&code=$code"
        assertEquals(code, login.codeFromCallback(Uri.parse(callback)))
        assertNull(BrowserLogin(login.origin).codeFromCallback(Uri.parse(callback)))
        assertNull(login.codeFromCallback(Uri.parse(callback.replace(":/signin", "://elsewhere/signin"))))
        assertNull(login.codeFromCallback(Uri.parse(callback.dropLast(1))))
        assertNull(login.codeFromCallback(Uri.parse(callback.replace('#', '?'))))
        assertNull(login.codeFromCallback(Uri.parse("$callback&code=$code")))
        assertNull(login.codeFromCallback(Uri.parse("$callback&state=$state")))
        val named = BrowserLogin("https://mail.example.org", "office-sso")
        assertTrue(named.url.endsWith("&provider=office-sso"))
        assertThrows(IllegalArgumentException::class.java) { BrowserLogin(login.origin, "../../other") }
    }

    @Test fun sharedDraftKeepsCcBccAndPlusSignsWithoutExtraHeaders() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val target = "mailto:alice+tag@example.org,bob@example.org?cc=c@example.org&BCC=hidden@example.org" +
            "&subject=Mail%20test&body=Body%20%26%20test&from=ignored@example.org"
        val draft = requireNotNull(sharedMail(context, Intent(Intent.ACTION_SENDTO, Uri.parse(target))))
        assertTrue(draft.externallyShared)
        assertEquals("alice+tag@example.org, bob@example.org", draft.to)
        assertEquals("c@example.org", draft.cc)
        assertEquals("hidden@example.org", draft.bcc)
        assertEquals("Mail test", draft.subject)
        assertEquals("Body & test", draft.text)

        val share = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_EMAIL, arrayOf("a@example.org", "b@example.org"))
            .putExtra(Intent.EXTRA_CC, arrayOf("cc@example.org"))
            .putExtra(Intent.EXTRA_BCC, arrayOf("bcc@example.org"))
        val fromApp = requireNotNull(sharedMail(context, share))
        assertEquals("a@example.org, b@example.org", fromApp.to)
        assertEquals("cc@example.org", fromApp.cc)
        assertEquals("bcc@example.org", fromApp.bcc)
        assertTrue(fromApp.externallyShared)
    }
}
