package dev.mailflow.m3

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class ScheduledParityTimeTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val la = ZoneId.of("America/Los_Angeles")
    private fun at(value: String) = Instant.parse(value)
    private fun iso(instant: Instant) = instant.toString()

    @Test fun presetsFollowTheLocalWallClockAcrossDstAndSunday() {
        val winter = schedulePresets(at("2026-10-24T18:00:00Z"), berlin)
        assertEquals(listOf("tomorrowMorning", "tomorrowAfternoon", "mondayMorning"), winter.map { it.id })
        assertEquals("2026-10-25T07:00:00Z", iso(winter[0].at))
        assertEquals("2026-10-25T12:00:00Z", iso(winter[1].at))
        assertEquals("2026-10-26T07:00:00Z", iso(winter[2].at))

        assertEquals(listOf("tomorrowMorning", "tomorrowAfternoon"),
            schedulePresets(at("2026-10-25T17:00:00Z"), berlin).map { it.id })

        val before = schedulePresets(at("2026-10-27T14:59:00Z"), berlin)
        assertEquals(listOf("laterToday", "tomorrowMorning", "tomorrowAfternoon", "mondayMorning"), before.map { it.id })
        assertEquals("2026-10-27T17:00:00Z", iso(before[0].at))
        assertEquals(listOf("tomorrowMorning", "tomorrowAfternoon", "mondayMorning"),
            schedulePresets(at("2026-10-27T15:00:00Z"), berlin).map { it.id })
        assertEquals("2026-10-27T17:00:00Z",
            iso(schedulePresets(at("2026-10-27T05:30:00Z"), berlin)[0].at))

        val monday = schedulePresets(at("2026-10-26T09:00:00Z"), berlin)
        assertEquals("2026-11-02T07:00:00Z", iso(monday.first { it.id == "mondayMorning" }.at))

        // 21:30 on Oct 24 in Los Angeles is already Oct 25 in UTC; tomorrow is local tomorrow.
        val localNext = schedulePresets(at("2026-10-25T04:30:00Z"), la)
        assertEquals("2026-10-25T15:00:00Z", iso(localNext[0].at))
        assertEquals("2026-10-24", scheduleDateBounds(at("2026-10-25T04:30:00Z"), la).first.toString())
    }

    @Test fun customTimeValidationMatchesTheServerLimits() {
        assertEquals("2026-03-29T01:30:00Z",
            iso(resolveScheduleCustom("2026-03-29", "02:30", berlin)!!)) // spring-forward gap lands on 03:30
        assertEquals("2026-10-28T15:00:00Z", iso(resolveScheduleCustom("2026-10-28", "08:00", la)!!))
        assertEquals("2026-10-28T15:00:00Z", iso(resolveScheduleLocalDateTime("2026-10-28T08:00", la)!!))
        assertEquals("2026-10-28T15:00:00Z", iso(resolveScheduleCustom("2026-10-28", "08:00:00", la)!!))
        assertNull(resolveScheduleCustom("", "08:00", berlin))
        assertNull(resolveScheduleCustom("2026-10-28", "", berlin))
        assertNull(resolveScheduleCustom("2026-02-30", "08:00", berlin))
        assertNull(resolveScheduleCustom("2026-10-28", "24:00", berlin))
        assertNull(resolveScheduleCustom("28.10.2026", "08:00", berlin))
        assertNull(resolveScheduleLocalDateTime("", berlin))

        val default = defaultCustomSchedule(at("2026-10-24T18:00:00Z"), berlin)
        assertEquals("2026-10-25T08:00", localDateTimeValue(default.atZone(berlin)))
        assertEquals(default, resolveScheduleLocalDateTime(localDateTimeValue(default.atZone(berlin)), berlin))
        val bounds = scheduleDateBounds(at("2026-10-24T10:00:00Z"), berlin)
        assertEquals("2026-10-24", bounds.first.toString())
        assertEquals("2027-10-25", bounds.second.toString())
    }

    @Test fun timeProblemsUseTheServersExactOneMinuteAnd366DayEdges() {
        val now = at("2026-10-24T10:00:00Z")
        fun ahead(ms: Long) = now.plusMillis(ms)
        assertEquals(SendTimeProblem.PAST, scheduleTimeProblem(ahead(-1000), now))
        assertEquals(SendTimeProblem.PAST, scheduleTimeProblem(ahead(0), now))
        assertEquals(SendTimeProblem.TOO_SOON, scheduleTimeProblem(ahead(30_000), now))
        assertNull(scheduleTimeProblem(ahead(60_000), now))
        assertNull(scheduleTimeProblem(ahead(SCHEDULE_MAX_AHEAD_MS), now))
        assertEquals(SendTimeProblem.TOO_FAR, scheduleTimeProblem(ahead(SCHEDULE_MAX_AHEAD_MS + 1), now))
        assertEquals(SendTimeProblem.INVALID, scheduleTimeProblem(null, now))
    }

    @Test fun formattingUsesTheRequestedZoneLocaleAndClock() {
        val now = at("2026-10-24T18:00:00Z")
        assertEquals("Sun, Oct 25, 8:00 AM", formatSendAt(at("2026-10-25T07:00:00Z"), berlin, Locale.US, now))
        assertEquals("Wed, Oct 28, 1:00 PM", formatSendAt(at("2026-10-28T12:00:00Z"), berlin, Locale.US, now))
        assertEquals("Mon, Jan 4, 2027, 8:00 AM", formatSendAt(at("2027-01-04T07:00:00Z"), berlin, Locale.US, now))
        assertEquals("", formatSendAt(null as Instant?, berlin, Locale.US, now))

        val laNow = at("2026-10-25T04:00:00Z")
        assertEquals(tr("오늘 {1}", "10:30 PM"), formatScheduledTime(at("2026-10-25T05:30:00Z"), la, Locale.US, laNow))
        assertEquals(tr("내일 {1}", "8:00 AM"), formatScheduledTime(at("2026-10-25T15:00:00Z"), la, Locale.US, laNow))
        assertEquals(tr("어제 {1}", "8:00 PM"), formatScheduledTime(at("2026-10-24T03:00:00Z"), la, Locale.US, laNow))
        assertEquals("Wed, Oct 28, 8:00 AM", formatScheduledTime(at("2026-10-28T15:00:00Z"), la, Locale.US, laNow))
        assertEquals("", formatScheduledTime(null as Instant?, la, Locale.US, laNow))
    }

    @Test fun storedZoneOnlyShowsWhenItDiffersFromThisDevice() {
        val value = at("2026-10-26T07:00:00Z")
        assertNull(storedZoneTime(value, "Europe/Berlin", Locale.US, ZoneId.of("Europe/Berlin")))
        assertNull(storedZoneTime(value, "Europe/Berlin", Locale.US, ZoneId.of("Europe/Paris")))
        val there = storedZoneTime(value, "Europe/Berlin", Locale.US, ZoneId.of("America/New_York"))!!
        assertEquals("Mon 8:00 AM", there.time)
        assertEquals("Europe/Berlin", there.zone)
        assertNull(storedZoneTime(value, null, Locale.US, ZoneId.of("UTC")))
        assertNull(storedZoneTime(value, "Not/AZone", Locale.US, ZoneId.of("UTC")))
    }

    @Test fun clockSkewAndSendNowWindow() {
        val now = at("2026-10-24T10:00:00Z")
        assertEquals(300_000L, clockSkewMs("2026-10-24T10:05:00Z", now))
        assertEquals(-180_000L, clockSkewMs("2026-10-24T09:57:00Z", now))
        assertNull(clockSkewMs("2026-10-24T10:00:30Z", now))
        assertNull(clockSkewMs(null, now))
        assertNull(clockSkewMs("nope", now))

        val started = 1_000_000L
        assertEquals(10_000L, sendNowUndoMs(started, started))
        assertEquals(4_000L, sendNowUndoMs(started, started + 6_000))
        assertEquals(0L, sendNowUndoMs(started, started + 20_000))
    }

    @Test fun heldMessageIsDueOnlyWhenItWasScheduledAndIsWithinAMinute() {
        val now = at("2026-10-24T10:00:00Z")
        val row = JSONObject().put("statusBefore", "scheduled").put("sendAt", "2026-10-24T10:01:00Z")
        assertTrue(scheduledHoldDue(row, now))
        row.put("sendAt", "2026-10-24T10:02:00Z")
        assertFalse(scheduledHoldDue(row, now))
        row.put("sendAt", "2026-10-24T09:00:00Z").put("statusBefore", "paused")
        assertFalse(scheduledHoldDue(row, now))
    }
}
