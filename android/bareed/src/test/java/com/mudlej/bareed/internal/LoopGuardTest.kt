package com.mudlej.bareed.internal

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LoopGuardTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun missingMarkerIsNotRecent() {
        val marker = temp.newFile("marker").apply { delete() }
        val guard = LoopGuard(marker, 60_000, { 1_000_000 })
        assertFalse(guard.crashedRecently())
    }

    @Test
    fun markCreatesMarkerAndReportsRecentWithinWindow() {
        val marker = temp.newFile("marker").apply { delete() }
        var now = 2_000_000L
        val guard = LoopGuard(marker, 60_000, { now })
        guard.mark()
        assertTrue(marker.exists())
        assertTrue(guard.crashedRecently())
        now += 60_000
        assertTrue(guard.crashedRecently())
        now += 1
        assertFalse(guard.crashedRecently())
    }

    @Test
    fun markUpdatesExistingMarkerTime() {
        val marker = temp.newFile("marker")
        var now = 5_000_000L
        val guard = LoopGuard(marker, 10_000, { now })
        guard.mark()
        assertTrue(guard.crashedRecently())
        now += 20_000
        assertFalse(guard.crashedRecently())
        guard.mark()
        assertTrue(guard.crashedRecently())
    }

    @Test
    fun markerInFutureIsNotRecent() {
        val marker = temp.newFile("marker")
        val now = 3_000_000L
        marker.setLastModified(now + 10_000)
        val guard = LoopGuard(marker, 60_000, { now })
        assertFalse(guard.crashedRecently())
    }
}
