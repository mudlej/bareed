package com.mudlej.bareed.internal

internal sealed class RunResult {
    object Done : RunResult()
    object More : RunResult()
    data class Retry(val afterMillis: Long?) : RunResult()
    object Stop : RunResult()
}

internal class SendRun(
    private val store: ReportStore,
    private val send: (String) -> SendResult,
    private val cancelled: () -> Boolean,
) {
    fun run(): RunResult {
        var attempts = 0
        while (true) {
            if (cancelled()) return RunResult.Stop
            val report = store.approved().firstOrNull() ?: return RunResult.Done
            val json = when (val read = store.readApproved(report.id)) {
                is ReportRead.Text -> read.text
                ReportRead.Missing -> continue
                ReportRead.Failed -> return RunResult.Retry(null)
            }
            if (attempts >= SendPolicy.MAX_ATTEMPTS_PER_RUN) return RunResult.More
            attempts++
            val result = send(json)
            when (result.outcome) {
                SendOutcome.DELIVERED, SendOutcome.DROP -> if (!store.discardApproved(report.id)) return RunResult.Stop
                SendOutcome.RETRY -> return RunResult.Retry(result.retryAfterMillis)
                SendOutcome.MISCONFIGURED -> return RunResult.Stop
            }
        }
    }
}
