package com.mudlej.bareed.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SendPolicyTest {
    @Test
    fun statusCodesMapToOutcomes() {
        val expected = mapOf(
            199 to SendOutcome.DROP,
            200 to SendOutcome.DELIVERED,
            299 to SendOutcome.DELIVERED,
            300 to SendOutcome.DROP,
            399 to SendOutcome.DROP,
            400 to SendOutcome.DROP,
            404 to SendOutcome.DROP,
            407 to SendOutcome.DROP,
            408 to SendOutcome.RETRY,
            409 to SendOutcome.DROP,
            428 to SendOutcome.DROP,
            429 to SendOutcome.RETRY,
            430 to SendOutcome.DROP,
            499 to SendOutcome.DROP,
            500 to SendOutcome.RETRY,
            599 to SendOutcome.RETRY,
            600 to SendOutcome.DROP,
        )
        expected.forEach { (code, outcome) ->
            assertEquals("status $code", outcome, SendPolicy.forStatus(code))
        }
    }

    @Test
    fun retryAfterParsesWholeSeconds() {
        assertEquals(0L, SendPolicy.retryAfterMillis("0"))
        assertEquals(5000L, SendPolicy.retryAfterMillis("5"))
        assertEquals(12000L, SendPolicy.retryAfterMillis(" 12 "))
        assertEquals(5000L, SendPolicy.retryAfterMillis("10", max = 5000L))
        assertEquals(86400000L, SendPolicy.retryAfterMillis("86401"))
        assertEquals(86400000L, SendPolicy.retryAfterMillis("99999999999999999999"))
    }

    @Test
    fun retryAfterRejectsOtherValues() {
        assertNull(SendPolicy.retryAfterMillis(null))
        assertNull(SendPolicy.retryAfterMillis(""))
        assertNull(SendPolicy.retryAfterMillis("   "))
        assertNull(SendPolicy.retryAfterMillis("-1"))
        assertNull(SendPolicy.retryAfterMillis("+5"))
        assertNull(SendPolicy.retryAfterMillis("5.5"))
        assertNull(SendPolicy.retryAfterMillis("5s"))
        assertNull(SendPolicy.retryAfterMillis("Wed, 21 Oct 2015 07:28:00 GMT"))
    }

    @Test
    fun attemptsPerRunConstant() {
        assertEquals(5, SendPolicy.MAX_ATTEMPTS_PER_RUN)
    }
}
