package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.URLEncoder

class DeviceParityStage2Test {
    @Test fun uiScaleSupportsEveryFivePercentPresetAndScalesDensityWithoutDoubleScalingFont() {
        assertEquals((80..130 step 5).toList(), uiScalePresets())
        assertEquals(11, uiScalePresets().size)
        assertEquals(100, uiScalePercentFromPrefs(null))
        assertEquals(85, uiScalePercentFromPrefs(JSONObject().put("fontSize", "85")))
        assertEquals(110, uiScalePercentFromPrefs(JSONObject().put("fontSize", 110)))
        assertEquals(130, uiScalePercentFromPrefs(JSONObject().put("fontSize", "150")))
        assertEquals(80, uiScalePercentFromPrefs(JSONObject().put("fontSize", "70")))
        assertEquals(85, uiScalePercentFromPrefs(JSONObject().put("fontSize", "87")))
        assertEquals(100, uiScalePercentFromPrefs(JSONObject().put("fontSize", "wrong")))
        assertEquals(2f to 1.3f, scaledDensityValues(2f, 1.3f, 100))
        assertEquals(2.2f to 1.3f, scaledDensityValues(2f, 1.3f, 110))
        assertEquals(1.6f to 1.3f, scaledDensityValues(2f, 1.3f, 80))
        assertEquals(2.6f to 1.3f, scaledDensityValues(2f, 1.3f, 150))
    }

    @Test fun wallpaperIsOptInOnlyOnAndroid12AndSavedPalettesUseTheirSeed() {
        assertFalse(deviceWallpaperActive(false, 33))
        assertTrue(deviceWallpaperActive(true, 31))
        assertTrue(deviceWallpaperActive(true, 33))
        assertFalse(deviceWallpaperActive(true, 30))
        assertEquals(0xff6750a4L, paletteSeedColor("#6750a4"))
        assertEquals(0xffabcdefL, paletteSeedColor(" #ABCDEF "))
        assertNull(paletteSeedColor("purple"))
        assertNull(paletteSeedColor("#12345"))
    }

    @Test fun settingsSearchFindsIntegratedDeviceControls() {
        val entries = settingsIndex(isAdmin = false, isDemo = false)
        assertTrue(matchingSettings(entries, "메일 링크", false).any {
            it.id == "device-mail-link" && it.destination == SettingsDestination.Anchor("device-mail-link")
        })
        assertTrue(matchingSettings(entries, "딥링크", false).any { it.id == "device-mail-link" })
        assertTrue(matchingSettings(entries, "빠른 작업", false).any {
            it.id == "row-list" && it.destination == SettingsDestination.Anchor("row-list")
        })
        assertTrue(matchingSettings(entries, "hover", false).any { it.id == "row-list" })
        assertTrue(matchingSettings(settingsIndex(isAdmin = false, isDemo = true), "메일 링크", false).isEmpty())
    }

    @Test fun customOpenUriOnlyAcceptsTheExplicitOpenPath() {
        val target = "https://mail.example.org/?m=abc"
        val encoded = URLEncoder.encode(target, "UTF-8")
        assertEquals(target, parseCustomOpenUri("dev.mailflow.m3:/open?url=$encoded"))
        assertEquals(target, parseCustomOpenUri("dev.mailflow.m3://open?url=$encoded"))
        assertNull(parseCustomOpenUri("dev.mailflow.m3:/signin?url=$encoded"))
        assertNull(parseCustomOpenUri("dev.mailflow.m3:/open?url=$encoded&url=$encoded"))
        assertNull(parseCustomOpenUri("dev.mailflow.m3:/open?url=$encoded&extra=1"))
        assertNull(parseCustomOpenUri("dev.mailflow.m3:/open"))
        assertNull(parseCustomOpenUri("https://mail.example.org/?m=abc"))
        assertNull(parseCustomOpenUri("javascript:alert(1)"))
        assertNull(parseCustomOpenUri("dev.mailflow.m3:/open?url=javascript%3Aalert%281%29"))
        assertNull(parseCustomOpenUri("dev.mailflow.m3:/open?url=http%3A%2F%2Fmail.example.org"))
        assertNull(parseCustomOpenUri("dev.mailflow.m3:/open?url=file%3A%2F%2F%2Fetc%2Fpasswd"))
        assertNull(parseCustomOpenUri("dev.mailflow.m3:/open?url="))
        assertEquals(target, incomingLinkUrl("dev.mailflow.m3:/open?url=$encoded"))
        assertEquals(target, incomingLinkUrl(target))
        assertNull(incomingLinkUrl("javascript:alert(1)"))
        assertNull(incomingLinkUrl("mailto:alice@example.org"))
    }

    @Test fun incomingLinkMustMatchTheLoggedInOriginAndExactPath() {
        val origin = "https://mail.example.org"
        val good = "$origin/?m=abc"
        assertEquals(good, incomingMailUrl(good))
        assertEquals(good, validateIncomingMailLink(origin, good))
        val custom = "dev.mailflow.m3:/open?url=" + URLEncoder.encode(good, "UTF-8")
        val mail = validateIncomingLink(origin, custom)
        assertTrue(mail is DeviceIncomingLink.Mail)
        assertEquals(good, (mail as DeviceIncomingLink.Mail).url)
        assertEquals("abc", mail.ref)
        assertNull(validateIncomingLink(origin, "http://mail.example.org/?m=abc"))
        assertNull(validateIncomingLink(origin, "https://mail.example.org.evil.test/?m=abc"))
        assertNull(validateIncomingLink(origin, "$origin/inbox?m=abc"))
        assertNull(validateIncomingLink(origin, "$origin/?m=abc&m=def"))
        assertNull(validateIncomingLink(origin, "$origin/?m=abc&x=1"))
        assertNull(validateIncomingLink(origin, "$origin/?m=abc#frag"))
        assertNull(validateIncomingLink(origin, "https://other.example.org/?m=abc"))

        val id = "22222222-2222-4222-8222-222222222222"
        val scheduledUrl = "$origin/?scheduled=$id"
        val scheduled = validateIncomingLink(origin, scheduledUrl)
        assertTrue(scheduled is DeviceIncomingLink.Scheduled)
        assertEquals(id, (scheduled as DeviceIncomingLink.Scheduled).id)
        assertEquals(id, validateIncomingScheduledLink(origin, "dev.mailflow.m3:/open?url=" + URLEncoder.encode(scheduledUrl, "UTF-8")))
        assertNull(validateIncomingScheduledLink(origin, "http://mail.example.org/?scheduled=$id"))
        assertNull(validateIncomingScheduledLink(origin, "https://other.example.org/?scheduled=$id"))
        assertNull(validateIncomingScheduledLink(origin, "$origin/?scheduled=$id&x=1"))
        assertNull(validateIncomingScheduledLink(origin, "$origin/?scheduled=$id&scheduled=$id"))
        assertNull(validateIncomingScheduledLink(origin, "$origin/inbox?scheduled=$id"))
        assertNull(validateIncomingScheduledLink(origin, "$origin/?scheduled=$id#frag"))
        assertNull(validateIncomingScheduledLink(origin, "$origin/?scheduled=../../etc"))
        assertNull(validateIncomingLink(origin, "$origin/?m=abc&scheduled=$id"))
    }

    @Test fun crashReportIsAllowlistedAndOmitsMessagesThreadsAndNestedCauseText() {
        val secret = "private body and alice@example.org"
        val nestedSecret = "nested cause secret token=top-secret"
        val error = IllegalStateException(secret, IllegalArgumentException(nestedSecret))
        val report = deviceErrorReport(error, "thread $secret", "0.4.0", 36)
        assertTrue(report.startsWith("MailFlow error: java.lang.IllegalStateException"))
        assertTrue(report.contains("App: MailFlow M3 0.4.0 (Android SDK 36)"))
        assertTrue(report.contains("Format: 2"))
        assertTrue(report.contains("Caused by: java.lang.IllegalArgumentException"))
        assertTrue(report.contains("  at dev.mailflow.m3.DeviceParityStage2Test."))
        assertTrue(report.contains("DeviceParityStage2Test.kt:"))
        assertFalse(report.contains(secret))
        assertFalse(report.contains("private body"))
        assertFalse(report.contains("alice@example.org"))
        assertFalse(report.contains(nestedSecret))
        assertFalse(report.contains("nested cause"))
        assertFalse(report.contains("top-secret"))
        assertFalse(report.contains("thread "))
        assertFalse(report.contains("https://"))
        assertFalse(report.contains("MailFlow error: java.lang.IllegalStateException: "))
    }

    @Test fun crashReportBoundsTheCauseChainAndFrames() {
        var deep: Throwable = IllegalStateException("deep secret")
        repeat(7) { deep = RuntimeException("layer secret $it", deep) }
        val report = deviceErrorReport(deep, "hidden thread name", "0.4.0", 36)
        assertFalse(report.contains("secret"))
        assertFalse(report.contains("hidden thread name"))
        assertTrue(report.contains("Caused by: ... (truncated)"))
        assertTrue(report.length <= 12_000)
        assertTrue(report.lines().count { it.startsWith("Caused by: java.lang.RuntimeException") } in 1..4)
        assertTrue(report.lines().count { it.startsWith("  at ") } <= 128)
    }

    @Test fun legacySanitizerStillRedactsSecretsForUntrustedText() {
        val secret = "alice@example.org"
        val raw = """
            Failed for $secret at 192.168.1.5
            Authorization: Bearer abcdefghijklmnop
            Proxy-Authorization: Basic dXNlcjpwYXNz
            token=super-secret-token
            visit https://mail.example.org/?m=secret-value
            eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.signature
            ${"a".repeat(64)}
        """.trimIndent()
        val sanitized = sanitizeDeviceError(raw)
        listOf(secret, "192.168.1.5", "abcdefghijklmnop", "dXNlcjpwYXNz", "super-secret-token",
            "https://mail.example.org/?m=secret-value", "eyJhbGciOiJIUzI1NiJ9",
            "a".repeat(64)).forEach { assertFalse(it, sanitized.contains(it)) }
        assertTrue(sanitized.contains("[redacted]"))
        assertEquals(12_000, sanitizeDeviceError("x".repeat(20_000)).length)
    }
}
