package com.mudlej.bareed.internal

import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

internal object CrashTime {
    fun format(epochMillis: Long, zone: TimeZone): String {
        val calendar = GregorianCalendar(zone, Locale.US)
        calendar.timeInMillis = epochMillis
        val offsetMinutes = zone.getOffset(epochMillis) / 60000
        val sign = if (offsetMinutes < 0) '-' else '+'
        val absolute = abs(offsetMinutes)
        val offsetHours = absolute / 60
        val offsetMinutesPart = absolute % 60
        return String.format(
            Locale.US,
            "%04d-%02d-%02dT%02d:%02d:%02d.%03d%c%02d:%02d",
            calendar.get(GregorianCalendar.YEAR),
            calendar.get(GregorianCalendar.MONTH) + 1,
            calendar.get(GregorianCalendar.DAY_OF_MONTH),
            calendar.get(GregorianCalendar.HOUR_OF_DAY),
            calendar.get(GregorianCalendar.MINUTE),
            calendar.get(GregorianCalendar.SECOND),
            calendar.get(GregorianCalendar.MILLISECOND),
            sign,
            offsetHours,
            offsetMinutesPart,
        )
    }
}
