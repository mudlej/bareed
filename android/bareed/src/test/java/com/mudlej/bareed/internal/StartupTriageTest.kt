package com.mudlej.bareed.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupTriageTest {
    private val now = 10_000_000L

    @Test
    fun freshPendingIsIgnoredCompletely() {
        val report = StoredReport("a", now - 59_999)
        val decision = StartupTriage.decide(listOf(report), emptyList(), now)
        assertEquals(emptyList<String>(), decision.discard)
        assertNull(decision.ask)
        assertFalse(decision.send)
    }

    @Test
    fun futurePendingIsIgnored() {
        val report = StoredReport("a", now + 5000)
        val decision = StartupTriage.decide(listOf(report), emptyList(), now)
        assertEquals(emptyList<String>(), decision.discard)
        assertNull(decision.ask)
    }

    @Test
    fun boundaryAgeIsEligible() {
        val report = StoredReport("a", now - 60_000)
        val decision = StartupTriage.decide(listOf(report), emptyList(), now)
        assertEquals("a", decision.ask)
        assertEquals(emptyList<String>(), decision.discard)
    }

    @Test
    fun newestEligibleIsAskedAndOlderDiscarded() {
        val oldest = StoredReport("oldest", now - 500_000)
        val middle = StoredReport("middle", now - 400_000)
        val newest = StoredReport("newest", now - 300_000)
        val fresh = StoredReport("fresh", now - 10_000)
        val decision = StartupTriage.decide(listOf(oldest, fresh, middle, newest), emptyList(), now)
        assertEquals("newest", decision.ask)
        assertEquals(listOf("oldest", "middle"), decision.discard)
        assertFalse(decision.send)
    }

    @Test
    fun approvedReportsRequestSend() {
        val pending = StoredReport("pending", now - 70_000)
        val approved = StoredReport("approved", now - 80_000)
        val decision = StartupTriage.decide(listOf(pending), listOf(approved), now)
        assertEquals("pending", decision.ask)
        assertTrue(decision.send)
        val onlyFresh = StartupTriage.decide(listOf(StoredReport("fresh", now)), listOf(approved), now)
        assertNull(onlyFresh.ask)
        assertTrue(onlyFresh.send)
    }
}
