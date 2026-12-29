package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class Stage1BackupDiagnosticsTest {
    @Test fun backupMaps413ToProxySizeMessageAndDetectsOnlyUnknownOutcomes() {
        assertEquals(tr("파일이 MailFlow 앞의 프록시가 허용하는 크기보다 큽니다."),
            backupErrorMessage(ApiError(413, JSONObject())))
        assertFalse(isUnknownRestoreOutcome(ApiError(400, JSONObject())))
        assertFalse(isUnknownRestoreOutcome(ApiError(413, JSONObject())))
        assertFalse(isUnknownRestoreOutcome(IllegalStateException("Restore was rolled back")))
        assertTrue(isUnknownRestoreOutcome(IOException("connection reset")))
        assertTrue(isUnknownRestoreOutcome(IllegalStateException(tr("복원 결과를 확인할 수 없습니다. 서버 상태를 확인하세요."))))
    }

    @Test fun diagnosticsEnvironmentIncludesLocaleThemeScaleTimezoneAndViewport() {
        val env = diagnosticsEnvironment(
            android = 35, locale = "ko", theme = "dark", uiScale = 1.15, tzOffsetMinutes = -540,
            widthDp = 411, heightDp = 891, dpr = 2.625f, osRelease = "15"
        )
        assertEquals("android", env.str("platform"))
        assertEquals("Android 15", env.str("os"))
        assertEquals(35, env.getInt("sdk"))
        assertEquals("ko", env.str("locale"))
        assertEquals("dark", env.str("theme"))
        assertEquals(1.15, env.getDouble("uiScale"), 0.0001)
        assertEquals(-540, env.getInt("tzOffsetMinutes"))
        val viewport = env.getJSONObject("viewport")
        assertEquals(411, viewport.getInt("w"))
        assertEquals(891, viewport.getInt("h"))
        assertEquals(2.625, viewport.getDouble("dpr"), 0.0001)
        assertEquals("Android", diagnosticsEnvironment(
            android = 35, locale = "ko", theme = "system", uiScale = 1.0, tzOffsetMinutes = 0,
            widthDp = 320, heightDp = 640, dpr = 2f, osRelease = ""
        ).str("os"))
    }

    @Test fun diagnosticEventsAreBoundedHashedAndNeverCarryRawAccountId() {
        DiagnosticEvents.clear()
        try {
            repeat(205) { index ->
                recordDiagnosticEvent(json("category" to "event", "type" to "new_messages",
                    "accountId" to "acc-$index", "count" to index))
            }
            val snapshot = DiagnosticEvents.snapshot()
            assertEquals(DIAGNOSTIC_EVENT_CAP, snapshot.size)
            assertTrue(snapshot.first().str("accountId").isNotBlank())
            assertTrue(snapshot.first().str("t").isNotBlank())

            val salt = "0123456789abcdef0123456789abcdef"
            val events = diagnosticsEvents(salt)
            assertEquals(200, events.length())
            val item = events.getJSONObject(0)
            assertFalse(item.has("accountId"))
            assertTrue(item.has("accountRef"))
            val rawId = item.str("accountRef")
            assertEquals(8, rawId.length)
            assertTrue(rawId.matches(Regex("[0-9a-f]{8}")))
            DiagnosticEvents.clear()
            recordDiagnosticEvent(json("category" to "ws", "type" to "reconnect"))
            val ws = diagnosticsEvents(salt).getJSONObject(0)
            assertEquals("reconnect", ws.str("type"))
            assertFalse(ws.has("accountRef"))
        } finally {
            DiagnosticEvents.clear()
        }
    }

    @Test fun diagnosticsReportCombinesEnvironmentAndEventsAndKeepsScrubCount() {
        DiagnosticEvents.clear()
        try {
            recordDiagnosticEvent(json("category" to "event", "type" to "new_messages", "accountId" to "account-1", "count" to 2))
            val salt = "0123456789abcdef"
            val events = diagnosticsEvents(salt)
            val env = diagnosticsEnvironment(34, "ko", "light", 1.0, -540, 400, 800, 2.0f, "14")
            val server = json(
                "unsafe" to "private",
                "versions" to json("backend" to "0.9.1", "gitSha" to "abcdef1234567"),
                "accounts" to JSONArray().put(json("ref" to "4df612ab", "host" to "127.0.0.1")),
                "warnings" to JSONArray().put("name@example.org").put("mfat_secret").put("Bearer token"),
                "scrub" to json("hitsRedacted" to 2, "fieldsDropped" to 1)
            )
            val report = diagnosticsReport(server, "0.3.0", 34, env, events)
            assertFalse(report.has("unsafe"))
            assertEquals("ko", report.getJSONObject("environment").str("locale"))
            assertEquals(400, report.getJSONObject("environment").getJSONObject("viewport").getInt("w"))
            assertEquals("0.3.0", report.getJSONObject("versions").str("app"))
            assertEquals("0.9.1", report.getJSONObject("versions").str("backend"))
            val reportEvents = report.getJSONArray("events")
            assertEquals(1, reportEvents.length())
            assertFalse(reportEvents.getJSONObject(0).has("accountId"))
            assertTrue(reportEvents.getJSONObject(0).has("accountRef"))
            assertEquals("4df612ab", report.getJSONArray("accounts").getJSONObject(0).str("ref"))
            assertFalse(report.toString().contains("name@example.org"))
            assertEquals(6, report.getJSONObject("scrub").getInt("hitsRedacted"))
            assertEquals(1, report.getJSONObject("scrub").getInt("fieldsDropped"))

            // Without an explicit environment the legacy three-argument call still produces a report.
            val legacy = diagnosticsReport(json("scrub" to json("hitsRedacted" to 0)), "0.3.0", 34)
            assertEquals("android", legacy.getJSONObject("environment").str("platform"))
            assertEquals(0, legacy.getJSONArray("events").length())
        } finally {
            DiagnosticEvents.clear()
        }
    }
}
