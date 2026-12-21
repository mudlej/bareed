package com.mudlej.bareed.internal

internal data class Decision(val discard: List<String>, val ask: String?, val send: Boolean)

internal object StartupTriage {
    private const val MIN_AGE_MILLIS = 60000L

    fun decide(pending: List<StoredReport>, approved: List<StoredReport>, now: Long): Decision {
        val eligible = pending
            .filter { report -> report.lastModified <= now && now - report.lastModified >= MIN_AGE_MILLIS }
            .sortedBy { report -> report.lastModified }
        val ask = eligible.lastOrNull()?.id
        val discard = if (eligible.isEmpty()) {
            emptyList()
        } else {
            eligible.dropLast(1).map { report -> report.id }
        }
        return Decision(discard, ask, approved.isNotEmpty())
    }
}
