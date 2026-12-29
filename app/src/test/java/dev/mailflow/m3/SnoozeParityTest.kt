package dev.mailflow.m3

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class SnoozeParityTest {
    private class DummyApi : MailApi {
        override val demo = true
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any =
            error("unused")
        override suspend fun download(path: String, output: OutputStream) = error("unused")
    }

    private val utc = ZoneId.of("UTC")

    @Test fun snoozePresetsMatchWebThreeHoursTomorrowNineNextWeekNine() {
        val now = Instant.parse("2026-12-28T10:15:30Z")
        val presets = snoozePresets(now, utc, Locale.UK)
        assertEquals(listOf("threeHours", "tomorrowMorning", "nextWeek"), presets.map { it.id })
        assertEquals(Instant.parse("2026-12-28T13:15:30Z"), presets[0].at)
        assertEquals(Instant.parse("2026-12-29T09:00:00Z"), presets[1].at)
        assertEquals(Instant.parse("2027-01-04T09:00:00Z"), presets[2].at)
        assertTrue(presets.all { it.label.isNotBlank() })
    }

    @Test fun snoozePresetsUseLocalWallTimeAcrossDst() {
        val zone = ZoneId.of("America/New_York")
        // 2026-03-08 02:00 local is the US spring-forward transition.
        val now = Instant.parse("2026-03-07T15:00:00Z")
        val presets = snoozePresets(now, zone, Locale.US)
        assertEquals(Instant.parse("2026-03-08T13:00:00Z"), presets[1].at) // 09:00 EDT
        assertEquals(Instant.parse("2026-03-08T13:00:00Z"), presets[2].at) // 09:00 EDT, Sunday
    }

    @Test fun nextWeekUsesTheRegionAndAlwaysMovesForward() {
        val sunday = Instant.parse("2026-12-27T05:00:00Z")
        fun next(locale: Locale) = snoozePresets(sunday, utc, locale).last().at
        assertEquals(Instant.parse("2027-01-03T09:00:00Z"), next(Locale.US))
        assertEquals(Instant.parse("2026-12-28T09:00:00Z"), next(Locale.UK))
        assertEquals(Instant.parse("2027-01-02T09:00:00Z"), next(Locale.forLanguageTag("ar-EG")))
    }

    @Test fun snoozeDateBoundsAndDefaultMatchWeb() {
        val now = Instant.parse("2026-12-28T23:30:00Z")
        assertEquals("09:00", SNOOZE_DEFAULT_TIME)
        assertEquals(LocalDate.of(2026, 12, 28), snoozeMinDate(now, utc))
        assertEquals(LocalDate.of(2026, 12, 29), snoozeDefaultDate(now, utc))
        // MAX_AHEAD_MS is 366 days; the max selectable date is one day inside it.
        assertEquals(LocalDate.of(2027, 12, 28), snoozeMaxDate(now, utc))
    }

    @Test fun customSnoozeParsesAndValidatesLikeSnoozeTimes() {
        assertEquals(Instant.parse("2026-12-29T09:00:00Z"), snoozeCustomUntil("2026-12-29", "09:00", utc))
        assertEquals(Instant.parse("2026-12-29T09:00:00Z"), snoozeCustomUntil("2026-12-29", "09:00:00", utc))
        assertNull(snoozeCustomUntil("2026-02-30", "09:00", utc))
        assertNull(snoozeCustomUntil("2026-12-29", "24:00", utc))
        assertNull(snoozeCustomUntil("2026-12-29", "9:00", utc))
        assertNull(snoozeCustomUntil("2026-12-29", "09:60", utc))
        assertNull(snoozeCustomUntil(LocalDate.of(2026, 12, 29), -1, 0, utc))
        assertNull(snoozeCustomUntil(LocalDate.of(2026, 12, 29), 9, 60, utc))

        val now = Instant.parse("2026-12-28T10:00:00Z")
        val max = now.plusMillis(SNOOZE_MAX_AHEAD_MS)
        assertFalse(snoozeTooFar(max, now))
        assertTrue(snoozeTooFar(max.plusMillis(1), now))
        assertFalse(snoozeCustomAllowed(null, now))
        assertTrue(snoozeCustomAllowed(Instant.parse("2026-12-29T09:00:00Z"), now))
        assertFalse(snoozeCustomAllowed(max.plusMillis(1), now))
    }

    @Test fun singlePaneStateIsPerMailboxAndClears() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val a = Mailbox(DummyApi(), json("id" to "a"), scope)
            val b = Mailbox(DummyApi(), json("id" to "b"), scope)
            assertFalse(a.isSinglePaneNow())
            a.markSinglePane(true)
            assertTrue(a.isSinglePaneNow())
            assertFalse(b.isSinglePaneNow())
            b.markSinglePane(true)
            a.markSinglePane(false)
            assertFalse(a.isSinglePaneNow())
            assertTrue(b.isSinglePaneNow())
            b.markSinglePane(false)
            assertFalse(b.isSinglePaneNow())
        } finally {
            scope.cancel()
        }
    }
}
