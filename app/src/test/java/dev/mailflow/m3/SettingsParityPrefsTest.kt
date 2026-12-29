package dev.mailflow.m3

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream

class SettingsParityPrefsTest {
    @Test fun searchFindsSettingsControlsAndNestedPages() {
        val entries = settingsIndex(isAdmin = false, isDemo = false)
        val theme = matchingSettings(entries, "테마", false).first { it.id == "appearance-theme" }
        assertEquals(SettingsDestination.Anchor("theme"), theme.destination)
        assertTrue(matchingSettings(entries, "dark mode", false).any { it.id == "appearance-theme" })
        assertTrue(matchingSettings(entries, "200", false).any {
            it.id == "page-size" && it.destination == SettingsDestination.Anchor("page-size")
        })
        assertTrue(matchingSettings(entries, "page size", false).any { it.id == "page-size" })
        assertTrue(matchingSettings(entries, "15s", false).any { it.id == "sync-interval" })
        assertTrue(matchingSettings(entries, "태그", false).any {
            it.destination == SettingsDestination.Anchor("settings-tags")
        })
        assertEquals(SettingsDestination.Page(Page.RULES),
            matchingSettings(entries, "sieve", false).first { it.id == "rules-sieve" }.destination)
        assertEquals(SettingsDestination.Page(Page.PROFILE),
            matchingSettings(entries, "2fa", false).first { it.id == "profile-2fa" }.destination)
        assertEquals(SettingsDestination.Page(Page.WEBHOOKS),
            matchingSettings(entries, "webhook", false).first { it.id == "webhooks" }.destination)
        assertTrue(matchingSettings(entries, "관리자", false).none { it.adminOnly })
        assertTrue(matchingSettings(settingsIndex(isAdmin = true, isDemo = false), "사용자 관리", true)
            .any { it.id == "admin-users" })
        assertTrue(matchingSettings(settingsIndex(isAdmin = false, isDemo = true), "프로필 수정", false).isEmpty())
        assertTrue(matchingSettings(entries, "   ", false).isEmpty())
    }

    @Test fun optionsMatchWebAndServerDefaults() {
        assertEquals(listOf("15", "30", "60", "120"), syncIntervalOptions().keys.toList())
        assertEquals(setOf("25", "50", "100", "200"), pageSizeOptions().keys)
        assertEquals("1800", folderSyncIntervalValue(JSONObject()))
        assertEquals("1800", folderSyncIntervalValue(json("folderSyncInterval" to "")))
        assertEquals("0", folderSyncIntervalValue(json("folderSyncInterval" to "0")))
        assertEquals("900", folderSyncIntervalValue(json("folderSyncInterval" to "900")))
        assertEquals(setOf("0", "900", "1800", "3600"), folderSyncIntervalOptions().keys)
        assertEquals((80..130 step 5).toList(), uiScaleValues)
        assertEquals(80, uiScalePercent(60))
        assertEquals(130, uiScalePercent(150))
        assertEquals(100, uiScalePercent(100))
        assertEquals(95, uiScalePercent(95))
    }

    @Test fun sessionDaysUseServerDefaultFromAuthParity() {
        val prefs = json("sessionDaysDefault" to 14, "sessionDays" to 30)
        assertEquals("30", settingsSessionDaysValue(prefs))
        val options = settingsSessionDayOptions(prefs)
        assertEquals("기본값 (14일)", options["0"])
        assertEquals(listOf("0", "7", "14", "30", "60", "90"), options.keys.toList())
        assertEquals("0", settingsSessionDaysValue(JSONObject()))
        assertEquals("서버 기본값", sessionDayOptions(0)["0"])
    }

    @Test fun appearanceSaveShowsErrorAndRetriesSameChange() {
        val calls = mutableListOf<Triple<String, String, JSONObject>>()
        var fail = true
        var saved = 0
        val api = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                calls += Triple(method, path, JSONObject(body.toString()))
                if (method == "PATCH" && fail) throw ApiError(503, json("error" to "offline"))
                return json("ok" to true, "materialAppearance" to json("mode" to "separate", "revision" to 1))
            }
            override suspend fun download(path: String, output: OutputStream) = error("unused")
        }
        val controller = M3AppearanceController(
            M3AppearanceIdentity("https://mail.example", "u1"), api, CoroutineScope(Dispatchers.Unconfined),
            M3AppearanceMemoryStore(), onSaved = { saved++ }
        )
        assertTrue(controller.setSeparate(true))
        assertEquals(M3AppearanceSaveStatus.ERROR, controller.status)
        assertTrue(controller.hasPending)
        assertEquals(0, saved)
        fail = false
        controller.retry()
        assertEquals(M3AppearanceSaveStatus.SAVED, controller.status)
        assertFalse(controller.hasPending)
        assertEquals(1, saved)
        assertEquals(listOf("PATCH", "PATCH"), calls.map { it.first })
        assertEquals(listOf("/auth/preferences", "/auth/preferences"), calls.map { it.second })
        assertEquals("separate", calls[0].third.getJSONObject("materialAppearance").getString("mode"))
        assertEquals(calls[0].third.toString(), calls[1].third.toString())
        assertTrue(calls[1].third.has("materialAppearance"))
    }
}
