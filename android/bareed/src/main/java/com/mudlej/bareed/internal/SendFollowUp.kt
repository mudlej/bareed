package com.mudlej.bareed.internal

internal data class SendFollowUpDecision(
    val retry: Boolean,
    val scheduleLatencyMillis: Long?,
)

internal object SendFollowUp {
    fun decide(result: RunResult, cancelled: Boolean): SendFollowUpDecision {
        if (cancelled) return SendFollowUpDecision(retry = false, scheduleLatencyMillis = null)
        return when (result) {
            RunResult.Done, RunResult.Stop -> SendFollowUpDecision(retry = false, scheduleLatencyMillis = null)
            RunResult.More -> SendFollowUpDecision(retry = false, scheduleLatencyMillis = 1000L)
            is RunResult.Retry -> if (result.afterMillis == null) {
                SendFollowUpDecision(retry = true, scheduleLatencyMillis = null)
            } else {
                SendFollowUpDecision(retry = false, scheduleLatencyMillis = result.afterMillis)
            }
        }
    }
}
