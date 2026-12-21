package com.mudlej.bareed.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StartupRecoveryTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val now = 10_000_000L

    private fun store(root: File, maxAgeMillis: Long = 1_000_000L): ReportStore =
        ReportStore(root, 10, maxAgeMillis, { now })

    private fun addPending(root: File, store: ReportStore, body: String, modified: Long): String {
        val id = store.newId()
        assertTrue(store.savePending(id, body))
        val file = File(root, "pending/$id.json")
        assertTrue(file.setLastModified(modified))
        return id
    }

    private fun addApproved(root: File, store: ReportStore, body: String, modified: Long): String {
        val id = addPending(root, store, body, modified)
        assertTrue(store.approve(id))
        val file = File(root, "approved/$id.json")
        assertTrue(file.setLastModified(modified))
        return id
    }

    private fun runRecovery(
        store: ReportStore,
        onSchedule: () -> Unit,
        onShow: (String) -> Unit,
    ) {
        StartupRecovery.run(
            store = store,
            now = { now },
            schedule = onSchedule,
            showWhenForeground = onShow,
        )
    }

    @Test
    fun pendingOnlyAsksNewestAndDiscardsOlder() {
        val root = temp.newFolder()
        val store = store(root)
        val older = addPending(root, store, "older", now - 200_000L)
        val newer = addPending(root, store, "newer", now - 70_000L)
        val shown = mutableListOf<String>()
        var scheduled = 0
        runRecovery(store, { scheduled++ }, { shown.add(it) })
        assertEquals(listOf(newer), shown)
        assertEquals(0, scheduled)
        assertEquals(listOf(newer), store.pending().map { it.id })
        assertTrue(File(root, "pending/$older.json").let { !it.exists() })
    }

    @Test
    fun approvedOnlySchedulesAndShowsNothing() {
        val root = temp.newFolder()
        val store = store(root)
        val approved = addApproved(root, store, "approved", now - 1_000L)
        val shown = mutableListOf<String>()
        var scheduled = 0
        runRecovery(store, { scheduled++ }, { shown.add(it) })
        assertEquals(1, scheduled)
        assertTrue(shown.isEmpty())
        assertEquals(listOf(approved), store.approved().map { it.id })
    }

    @Test
    fun mixedPendingAndApprovedShowsAndSchedules() {
        val root = temp.newFolder()
        val store = store(root)
        val pending = addPending(root, store, "pending", now - 70_000L)
        addApproved(root, store, "approved", now - 200_000L)
        val shown = mutableListOf<String>()
        var scheduled = 0
        runRecovery(store, { scheduled++ }, { shown.add(it) })
        assertEquals(listOf(pending), shown)
        assertEquals(1, scheduled)
    }

    @Test
    fun freshPendingUnderSixtySecondsIsIgnored() {
        val root = temp.newFolder()
        val store = store(root)
        val fresh = addPending(root, store, "fresh", now - 30_000L)
        val shown = mutableListOf<String>()
        var scheduled = 0
        runRecovery(store, { scheduled++ }, { shown.add(it) })
        assertTrue(shown.isEmpty())
        assertEquals(0, scheduled)
        assertEquals(listOf(fresh), store.pending().map { it.id })
    }

    @Test
    fun sweepRunsBeforeTriage() {
        val root = temp.newFolder()
        val store = store(root, maxAgeMillis = 1_000L)
        addPending(root, store, "stale pending", now - 5_000L)
        addApproved(root, store, "stale approved", now - 5_000L)
        val shown = mutableListOf<String>()
        var scheduled = 0
        runRecovery(store, { scheduled++ }, { shown.add(it) })
        assertTrue(store.pending().isEmpty())
        assertTrue(store.approved().isEmpty())
        assertTrue(shown.isEmpty())
        assertEquals(0, scheduled)
    }
}
