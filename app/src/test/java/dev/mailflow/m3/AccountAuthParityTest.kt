package dev.mailflow.m3

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class AccountAuthParityTest {
    @Test fun tokenScopesDefaultToReadAndKeepReadWithDependentScopes() {
        assertEquals(setOf("read"), defaultTokenScopes())
        assertEquals(setOf("read", "organize"), toggleTokenScope(emptySet(), "organize", true))
        assertEquals(setOf("read"), toggleTokenScope(setOf("read", "organize"), "organize", false))
        // Read cannot be turned off while organize, draft or attachments is selected.
        assertEquals(setOf("read", "organize"), toggleTokenScope(setOf("read", "organize"), "read", false))
        assertEquals(setOf("read", "draft", "attachments"),
            toggleTokenScope(setOf("read", "draft"), "attachments", true))
        assertEquals(emptySet<String>(), toggleTokenScope(setOf("read"), "read", false))
        assertEquals(setOf("read", "draft"), toggleTokenScope(emptySet(), "draft", true))
        assertEquals(setOf("read"), toggleTokenScope(setOf("read"), "unknown", true))
    }

    @Test fun tokenExpiryPrefersNinetyThenThirtyThenFirstOfferedChoice() {
        assertEquals(90, defaultTokenExpiry(listOf(7, 30, 90, 365)))
        assertEquals(30, defaultTokenExpiry(listOf(7, 30)))
        assertEquals(7, defaultTokenExpiry(listOf(7)))
        assertNull(defaultTokenExpiry(emptyList()))
    }

    @Test fun tokenRequestRequiresReadForDependentScopes() {
        val policy = json("enabled" to true, "reauth" to "password", "expiryChoices" to JSONArray(listOf(7, 30, 90)))
        assertThrows(IllegalArgumentException::class.java) {
            tokenRequest(policy, "Script", setOf("organize"), 90, "secret")
        }
        val body = tokenRequest(policy, "Script", setOf("read", "attachments"), 90, "secret")
        assertEquals(90, body.getInt("expiresInDays"))
        assertEquals("secret", body.str("password"))
    }

    @Test fun sessionDayDefaultLabelIncludesServerDays() {
        val options = sessionDayOptions(14)
        assertEquals("기본값 (14일)", options["0"])
        assertEquals(listOf("0", "7", "14", "30", "60", "90"), options.keys.toList())
        assertEquals("서버 기본값", sessionDayOptions(0)["0"])
    }

    @Test fun providerLogoutOnlyOpensHttpsWithoutCredentials() {
        val url = "https://id.example.org/logout?client_id=mailflow&id_token_hint=abc.def"
        assertEquals(url, oidcLogoutUrl("  $url  "))
        for (rejected in listOf(
            null, "", "   ", "http://id.example.org/logout", "javascript:alert(1)",
            "https://user:pass@id.example.org/logout", "https:///logout",
            "https://id.example.org/logout\nX-Injected: 1", "https://id.example.org/" + "a".repeat(32_800)
        )) assertNull(oidcLogoutUrl(rejected))
    }

    @Test fun avatarResizeKeepsAspectRatioAndNeverUpscales() {
        assertEquals(256 to 128, avatarSize(1000, 500))
        assertEquals(128 to 256, avatarSize(500, 1000))
        assertEquals(256 to 256, avatarSize(400, 400))
        assertEquals(100 to 50, avatarSize(100, 50))
        assertEquals(1 to 256, avatarSize(1, 1000))
    }
}
