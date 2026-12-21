package com.mudlej.bareed.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class SendFollowUpTest {
    private fun assertDecision(
        result: RunResult,
        cancelled: Boolean,
        retry: Boolean,
        latency: Long?,
    ) {
        val decision = SendFollowUp.decide(result, cancelled)
        assertEquals(retry, decision.retry)
        assertEquals(latency, decision.scheduleLatencyMillis)
    }

    @Test
    fun doneDoesNotFollowUp() {
        assertDecision(RunResult.Done, false, false, null)
    }

    @Test
    fun stopDoesNotFollowUp() {
        assertDecision(RunResult.Stop, false, false, null)
    }

    @Test
    fun moreSchedulesAfterOneSecond() {
        assertDecision(RunResult.More, false, false, 1000L)
    }

    @Test
    fun retryWithoutDelayAsksTheSystemToRetry() {
        assertDecision(RunResult.Retry(null), false, true, null)
    }

    @Test
    fun retryWithDelaySchedulesAfterTheDelay() {
        assertDecision(RunResult.Retry(7000L), false, false, 7000L)
    }

    @Test
    fun cancelledRunNeverFollowsUp() {
        val results = listOf(
            RunResult.Done,
            RunResult.Stop,
            RunResult.More,
            RunResult.Retry(null),
            RunResult.Retry(7000L),
        )
        for (result in results) {
            val decision = SendFollowUp.decide(result, true)
            assertFalse("retry for $result", decision.retry)
            assertNull("latency for $result", decision.scheduleLatencyMillis)
        }
    }
}
