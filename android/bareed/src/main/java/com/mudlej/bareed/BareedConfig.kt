package com.mudlej.bareed

data class BareedConfig(
    val endpoint: String,
    val themeResId: Int = 0,
    val jobId: Int = 0x42415245,
    val logcatLines: Int = 100,
    val maxStoredReports: Int = 10,
    val maxReportAgeDays: Int = 30,
    val allowCleartext: Boolean = false,
)
