package com.mudlej.bareed.internal

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.TimeZone

class CrashTimeTest {
    @Test
    fun negativeOffset() {
        val zone = TimeZone.getTimeZone("America/Los_Angeles")
        assertEquals(
            "2026-12-20T10:22:39.201-08:00",
            CrashTime.format(1797790959201L, zone),
        )
    }

    @Test
    fun positiveHalfHourOffset() {
        val zone = TimeZone.getTimeZone("Asia/Kolkata")
        assertEquals(
            "2026-06-01T05:30:00.000+05:30",
            CrashTime.format(1780272000000L, zone),
        )
    }

    @Test
    fun utcUsesPlusZeroOffset() {
        val zone = TimeZone.getTimeZone("UTC")
        assertEquals(
            "2026-06-01T00:00:00.000+00:00",
            CrashTime.format(1780272000000L, zone),
        )
    }

    @Test
    fun daylightSavingDateUsesCurrentOffset() {
        val zone = TimeZone.getTimeZone("America/Los_Angeles")
        assertEquals(
            "2026-07-15T11:22:39.201-07:00",
            CrashTime.format(1784139759201L, zone),
        )
        assertEquals(
            "2026-01-15T10:22:39.201-08:00",
            CrashTime.format(1768501359201L, zone),
        )
    }
}
