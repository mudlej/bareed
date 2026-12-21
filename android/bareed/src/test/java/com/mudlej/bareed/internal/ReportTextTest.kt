package com.mudlej.bareed.internal

import org.junit.Assert.assertEquals
import org.junit.Test

class ReportTextTest {
    @Test
    fun listsKnownFieldsInAFixedOrderWithRealLineBreaks() {
        val raw = """{"LOGCAT":"a\nb","STACK_TRACE":"java.lang.Error: x\n\tat A.b(A.kt:1)","APP_VERSION_CODE":7,"REPORT_ID":"id-1","IS_SILENT":false}"""
        val expected = listOf(
            "REPORT_ID",
            "id-1",
            "",
            "APP_VERSION_CODE",
            "7",
            "",
            "STACK_TRACE",
            "java.lang.Error: x",
            "\tat A.b(A.kt:1)",
            "",
            "LOGCAT",
            "a",
            "b",
            "",
            "IS_SILENT",
            "false",
        ).joinToString("\n")
        assertEquals(expected, ReportText.readable(raw))
    }

    @Test
    fun unknownFieldsFollowInAlphabeticalOrder() {
        val raw = """{"ZETA":"z","REPORT_ID":"id-1","ALPHA":"a"}"""
        assertEquals("REPORT_ID\nid-1\n\nALPHA\na\n\nZETA\nz", ReportText.readable(raw))
    }

    @Test
    fun textThatIsNotAJsonObjectIsShownAsIs() {
        assertEquals("not json", ReportText.readable("not json"))
    }
}
