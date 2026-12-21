package com.mudlej.bareed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportActivityTest {
    @Test
    fun finishesOnlyForSameReportId() {
        assertTrue(shouldFinishForReport("report-one", "report-one"))
        assertFalse(shouldFinishForReport("report-two", "report-one"))
        assertFalse(shouldFinishForReport(null, "report-one"))
    }
}
