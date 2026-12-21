package com.mudlej.bareed.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class ActivityBookkeepingTest {
    @Test
    fun foregroundFollowsStartedAndStoppedCount() {
        val bookkeeping = ActivityBookkeeping<Any>()
        assertFalse(bookkeeping.isForeground())
        bookkeeping.started()
        assertTrue(bookkeeping.isForeground())
        bookkeeping.started()
        bookkeeping.stopped()
        assertTrue(bookkeeping.isForeground())
        bookkeeping.stopped()
        assertFalse(bookkeeping.isForeground())
        bookkeeping.stopped()
        assertFalse(bookkeeping.isForeground())
    }

    @Test
    fun anActivityCreatedMomentsAgoCountsAsForegroundUntilTheLaunchWindowEnds() {
        var nanos = 0L
        val bookkeeping = ActivityBookkeeping<Any>({ nanos })
        val activity = Any()
        bookkeeping.created(activity)
        assertTrue(bookkeeping.isForeground())
        nanos = 4_999_000_000L
        assertTrue(bookkeeping.isForeground())
        nanos = 5_000_000_000L
        assertFalse(bookkeeping.isForeground())
    }

    @Test
    fun aDestroyedActivityDoesNotCountAsLaunching() {
        val bookkeeping = ActivityBookkeeping<Any>({ 0L })
        val activity = Any()
        bookkeeping.created(activity)
        bookkeeping.destroyed(activity)
        assertFalse(bookkeeping.isForeground())
    }

    @Test
    fun activitiesReturnsLiveEntriesAndRemovesDestroyedOnes() {
        val bookkeeping = ActivityBookkeeping<Any>()
        val first = Any()
        val second = Any()
        bookkeeping.created(first)
        bookkeeping.created(second)
        val listed = bookkeeping.activities()
        assertEquals(listOf(first, second), listed)
        @Suppress("UNCHECKED_CAST")
        val mutable = listed as MutableList<Any>
        mutable.clear()
        assertEquals(listOf(first, second), bookkeeping.activities())
        bookkeeping.destroyed(first)
        assertEquals(listOf(second), bookkeeping.activities())
        bookkeeping.destroyed(first)
        assertEquals(listOf(second), bookkeeping.activities())
    }

    @Test
    fun actionsWaitForResumeAndRunOnce() {
        val bookkeeping = ActivityBookkeeping<Any>()
        val activity = Any()
        val events = mutableListOf<String>()
        bookkeeping.created(activity)
        assertFalse(bookkeeping.addWhenResumed { events.add("first") })
        assertFalse(bookkeeping.addWhenResumed { events.add("second") })
        assertTrue(events.isEmpty())
        val actions = bookkeeping.resumed(activity)
        assertEquals(2, actions.size)
        actions.forEach { it() }
        assertEquals(listOf("first", "second"), events)
        assertTrue(bookkeeping.resumed(activity).isEmpty())
        assertTrue(bookkeeping.addWhenResumed { events.add("third") })
        assertEquals(listOf("first", "second"), events)
    }

    @Test
    fun pausedAndDestroyedActivitiesAreNoLongerResumed() {
        val bookkeeping = ActivityBookkeeping<Any>()
        val activity = Any()
        bookkeeping.created(activity)
        bookkeeping.resumed(activity)
        bookkeeping.paused(activity)
        assertFalse(bookkeeping.addWhenResumed { })
        val actions = bookkeeping.resumed(activity)
        assertEquals(1, actions.size)
        bookkeeping.destroyed(activity)
        assertFalse(bookkeeping.addWhenResumed { })
    }

    @Test
    fun awaitAllDestroyedReturnsWhenDestroyedElsewhere() {
        val bookkeeping = ActivityBookkeeping<Any>()
        val activity = Any()
        bookkeeping.created(activity)
        val destroyed = AtomicBoolean(false)
        val worker = Thread {
            Thread.sleep(40)
            destroyed.set(true)
            bookkeeping.destroyed(activity)
        }
        worker.start()
        bookkeeping.awaitAllDestroyed(5000)
        worker.join(10_000)
        assertTrue(destroyed.get())
        assertFalse(worker.isAlive)
    }

    @Test
    fun awaitAllDestroyedTimesOutWhileActivityRemains() {
        val bookkeeping = ActivityBookkeeping<Any>()
        val activity = Any()
        bookkeeping.created(activity)
        val started = System.nanoTime()
        bookkeeping.awaitAllDestroyed(50)
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMillis >= 10)
        assertTrue(elapsedMillis < 10_000)
        assertEquals(listOf(activity), bookkeeping.activities())
    }

    @Test
    fun awaitAllDestroyedReturnsImmediatelyWhenEmpty() {
        val bookkeeping = ActivityBookkeeping<Any>()
        val started = System.nanoTime()
        bookkeeping.awaitAllDestroyed(5000)
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMillis < 10_000)
    }

    @Test
    fun startingAndStoppingAnActivityEndsTheLaunchAllowance() {
        var nanos = 0L
        val bookkeeping = ActivityBookkeeping<Any>({ nanos })
        val activity = Any()
        bookkeeping.created(activity)
        bookkeeping.started()
        bookkeeping.stopped()
        nanos = 2_000_000_000L
        assertFalse(bookkeeping.isForeground())
    }
}
