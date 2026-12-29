package dev.mailflow.m3

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M3ScheduleUiTest {
    @Test fun schedulePickerUsesSheetBelowWebMobileWidth() {
        assertTrue(m3SchedulePickerUsesSheet(0f))
        assertTrue(m3SchedulePickerUsesSheet(360f))
        assertTrue(m3SchedulePickerUsesSheet(839f))
        assertFalse(m3SchedulePickerUsesSheet(840f))
        assertFalse(m3SchedulePickerUsesSheet(1024f))
    }

    @Test fun schedulePickerFallsBackToSheetWhenWidthIsUnknown() {
        assertTrue(m3SchedulePickerUsesSheet(Float.NaN))
        assertTrue(m3SchedulePickerUsesSheet(Float.POSITIVE_INFINITY))
    }
}
