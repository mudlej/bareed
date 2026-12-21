package com.mudlej.bareed.internal

import org.json.JSONObject

internal object ReportText {
    private val KNOWN_FIELDS = listOf(
        "REPORT_ID",
        "KIND",
        "PACKAGE_NAME",
        "APP_VERSION_CODE",
        "APP_VERSION_NAME",
        "ANDROID_VERSION",
        "PHONE_MODEL",
        "USER_CRASH_DATE",
        "AVAILABLE_MEM_SIZE",
        "THREAD_NAME",
        "PROCESS_NAME",
        "STACK_TRACE",
        "LOGCAT",
        "IS_SILENT",
    )

    fun readable(raw: String): String {
        return try {
            val report = JSONObject(raw)
            val present = report.keys().asSequence().toSet()
            val ordered = KNOWN_FIELDS.filter { it in present } + (present - KNOWN_FIELDS.toSet()).sorted()
            ordered.joinToString("\n\n") { field -> field + "\n" + report.get(field).toString().trimEnd() }
        } catch (_: Throwable) {
            raw
        }
    }
}
