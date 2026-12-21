package com.mudlej.bareed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class BareedConfigTest {
    @Test
    fun defaultsAndCustomValues() {
        val defaults = BareedConfig("https://reports.example.com/report")
        assertEquals("https://reports.example.com/report", defaults.endpoint)
        assertEquals(0, defaults.themeResId)
        assertEquals(0x42415245, defaults.jobId)
        assertEquals(100, defaults.logcatLines)
        assertEquals(10, defaults.maxStoredReports)
        assertEquals(30, defaults.maxReportAgeDays)
        assertFalse(defaults.allowCleartext)
        val custom = BareedConfig(
            endpoint = "https://example.invalid",
            themeResId = 7,
            jobId = 9,
            logcatLines = 20,
            maxStoredReports = 3,
            maxReportAgeDays = 4,
            allowCleartext = true,
        )
        assertEquals(7, custom.themeResId)
        assertEquals(9, custom.jobId)
        assertEquals(20, custom.logcatLines)
        assertEquals(3, custom.maxStoredReports)
        assertEquals(4, custom.maxReportAgeDays)
        assertEquals(true, custom.allowCleartext)
    }
}
