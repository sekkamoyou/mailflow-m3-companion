package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class WebhookSettingsTest {
    private val config = json("enabled" to true, "format" to "ntfy", "urlConfigured" to true, "tokenConfigured" to true)

    @Test fun optionalSecretsAreOmittedUntilExplicitlyCleared() {
        val form = WebhookForm(config)
        val payload = form.copy(sender = true).payload(config)
        assertFalse(payload.has("url"))
        assertFalse(payload.has("token"))
        assertFalse(payload.has("includeLink"))
        assertTrue(payload.optBoolean("includeSender"))
        val removed = form.copy(includeToken = false).payload(config)
        assertEquals("", removed.getString("token"))
        assertFalse(form.copy(format = "generic").payload(config).has("token"))
        assertEquals("abc123", form.copy(token = "abc123").payload(config).str("token"))
    }

    @Test fun rejectMalformedDestinationsAndControlCharacters() {
        val form = WebhookForm(config)
        for (url in listOf("file:///tmp", "https://admin:test@example.com", "https://example.com/path#x", "ftp://example.com", "http://x:99999")) {
            assertThrows(IllegalArgumentException::class.java) { form.copy(url = url).payload(config) }
        }
        assertThrows(IllegalArgumentException::class.java) { form.copy(token = "x\r\nFaked: header").payload(config) }
        assertThrows(IllegalArgumentException::class.java) { form.payload(json("urlConfigured" to false)) }
    }

    @Test fun privateOriginExceptionsAllowOnlyOrigins() {
        val url = "https://notify.example.com:8181"
        assertEquals(1, webhookOrigins("$url\n\n$url").length())
        assertThrows(IllegalArgumentException::class.java) { webhookOrigins("$url/api") }
        assertThrows(IllegalArgumentException::class.java) { webhookOrigins("$url/?key=abc") }
        assertThrows(IllegalArgumentException::class.java) { webhookOrigins("http://host:81\n".repeat(2) +
            (0..100).joinToString("\n") { "http://host$it" }) }
    }

    @Test fun sampleNeverReturnsCredentials() {
        val result = RuleSample().request("PUT", "/webhooks", json("url" to "https://example.com/sensitive",
            "token" to "secret", "format" to "ntfy", "enabled" to true)).toString()
        assertFalse(result.contains("sensitive"))
        assertFalse(result.contains("secret"))
    }
}
