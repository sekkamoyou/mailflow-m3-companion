package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class OAuthAccountsTest {
    private val accountId = "2947ae1d-d743-4233-8557-d991dfdf101f"

    @Test fun redirectCanOnlyOpenTheConfiguredHostAndKnownProvider() {
        val url = providerLoginUrl("https://mail.example.org", "user-1", "google", accountId)
        assertEquals("https://mail.example.org/oauth/android/google?owner=WMRDrOVTlKsiAdtJgS5FfITI6w1B_xxk2OSS5VEZRFE&accountId=$accountId", url)
        assertEquals("https://mail.example.org/oauth/android/microsoft?owner=gzlgWpsm3HFv5mHY802ijLKgVilInT2BEQHNODSRrvU",
            providerLoginUrl("https://mail.example.org/", "user-1", "microsoft", null))
        assertNotEquals(url, providerLoginUrl("https://mail.example.org", "user-2", "google", accountId))
        assertThrows(IllegalArgumentException::class.java) {
            providerLoginUrl("https://mail.example.org", "", "google", null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            providerLoginUrl("https://mail.example.org", "user-1", "google/../../other", null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            providerLoginUrl("https://mail.example.org", "user-1", "google", "$accountId&code=secret")
        }
    }

    @Test fun repairNeverFallsBackToAddingAnUnrelatedAddress() {
        val repair = microsoftLoginBody(null, accountId)
        assertEquals(accountId, repair.str("accountId"))
        assertFalse(repair.has("kind"))
        val personal = microsoftLoginBody("personal", null)
        assertEquals("personal", personal.str("kind"))
        assertFalse(personal.has("accountId"))
        assertThrows(IllegalArgumentException::class.java) { microsoftLoginBody("personal", "") }
        assertThrows(IllegalArgumentException::class.java) { microsoftLoginBody(null, null) }
        assertThrows(IllegalArgumentException::class.java) { microsoftLoginBody("unavailable", null) }
    }

    @Test fun arbitraryServersCannotChooseWhereToEnterTheDeviceCode() {
        val fallback = "https://microsoft.com/devicelogin"
        val real = "https://www.microsoft.com/link"
        assertEquals(real, microsoftVerificationPage(real))
        for (url in listOf("http://www.microsoft.com/link", "https://www.microsoft.com.evil.invalid/link",
            "https://user@www.microsoft.com/link", "https://www.microsoft.com/link?next=example.org",
            "https://www.microsoft.com:9000/link", "javascript:alert(1)", "bad url")) {
            assertEquals(fallback, microsoftVerificationPage(url))
        }
    }

    @Test fun providerSuccessCannotConcealMailboxFailureOrWrongAccount() {
        val result = json("status" to "success", "connection" to "failed", "accountId" to accountId,
            "code" to "ms_imap_disabled_personal", "email" to "me@example.org")
        assertTrue(microsoftOutcome(result, accountId).contains("IMAP"))
        assertTrue(microsoftOutcome(result, "different").contains("다릅니다"))
        assertTrue(microsoftOutcome(result.with("connection", "connected"), accountId).contains("me@example.org"))
        assertTrue(microsoftOutcome(json("status" to "wrong_account"), accountId).contains("다른 주소"))
        assertTrue(microsoftOutcome(json("status" to "lost"), accountId).contains("확인"))
    }
}
