package com.mudlej.bareed.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SendRunTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun newStore(): Pair<File, ReportStore> {
        val root = temp.newFolder()
        return root to ReportStore(root, 100, 10_000_000L, { 0L })
    }

    private fun addApproved(root: File, store: ReportStore, body: String, modified: Long): String {
        val id = store.newId()
        assertTrue(store.savePending(id, body))
        assertTrue(store.approve(id))
        val file = File(root, "approved/$id.json")
        assertTrue(file.setLastModified(modified))
        return id
    }

    @Test
    fun sendsOldestFirstAndDiscardsDeliveredAndDropped() {
        val (root, store) = newStore()
        val first = addApproved(root, store, "first", 1000)
        val second = addApproved(root, store, "second", 2000)
        val third = addApproved(root, store, "third", 3000)
        val sent = mutableListOf<String>()
        val run = SendRun(
            store = store,
            send = { json ->
                sent.add(json)
                if (json == "second") {
                    SendResult(SendOutcome.DROP)
                } else {
                    SendResult(SendOutcome.DELIVERED)
                }
            },
            cancelled = { false },
        )
        assertEquals(RunResult.Done, run.run())
        assertEquals(listOf("first", "second", "third"), sent)
        assertTrue(store.approved().isEmpty())
        assertFalse(File(root, "approved/$first.json").exists())
        assertFalse(File(root, "approved/$second.json").exists())
        assertFalse(File(root, "approved/$third.json").exists())
    }

    @Test
    fun aReportApprovedDuringTheRunIsSentInTheSameRun() {
        val (root, store) = newStore()
        addApproved(root, store, "first", 1000)
        val sent = mutableListOf<String>()
        val run = SendRun(
            store = store,
            send = { json ->
                sent.add(json)
                if (json == "first") addApproved(root, store, "late", 2000)
                SendResult(SendOutcome.DELIVERED)
            },
            cancelled = { false },
        )
        assertEquals(RunResult.Done, run.run())
        assertEquals(listOf("first", "late"), sent)
        assertTrue(store.approved().isEmpty())
    }

    @Test
    fun stopsAtAttemptCapWithApprovedReportsLeft() {
        val (root, store) = newStore()
        val ids = (1..7).map { addApproved(root, store, "r$it", 1000L * it) }
        val sent = mutableListOf<String>()
        val run = SendRun(
            store = store,
            send = { json ->
                sent.add(json)
                SendResult(SendOutcome.DELIVERED)
            },
            cancelled = { false },
        )
        assertEquals(RunResult.More, run.run())
        assertEquals((1..5).map { "r$it" }, sent)
        val remaining = store.approved().map { it.id }.toSet()
        assertEquals(setOf(ids[5], ids[6]), remaining)
    }

    @Test
    fun retryStopsAtOnceAndLeavesRemainingFilesUntouched() {
        val (root, store) = newStore()
        val first = addApproved(root, store, "first", 1000)
        val second = addApproved(root, store, "second", 2000)
        val third = addApproved(root, store, "third", 3000)
        val sent = mutableListOf<String>()
        val run = SendRun(
            store = store,
            send = { json ->
                sent.add(json)
                if (json == "second") {
                    SendResult(SendOutcome.RETRY, 7000)
                } else {
                    SendResult(SendOutcome.DELIVERED)
                }
            },
            cancelled = { false },
        )
        assertEquals(RunResult.Retry(7000L), run.run())
        assertEquals(listOf("first", "second"), sent)
        assertFalse(File(root, "approved/$first.json").exists())
        assertEquals("second", File(root, "approved/$second.json").readText())
        assertEquals("third", File(root, "approved/$third.json").readText())
        assertEquals(setOf(second, third), store.approved().map { it.id }.toSet())
    }

    @Test
    fun retryWithoutDelayKeepsFileAndRemainingReports() {
        val (root, store) = newStore()
        val first = addApproved(root, store, "first", 1000)
        val sent = mutableListOf<String>()
        val run = SendRun(
            store = store,
            send = { json ->
                sent.add(json)
                SendResult(SendOutcome.RETRY)
            },
            cancelled = { false },
        )
        assertEquals(RunResult.Retry(null), run.run())
        assertEquals(listOf("first"), sent)
        assertEquals("first", File(root, "approved/$first.json").readText())
    }

    @Test
    fun misconfiguredStopsAndKeepsFiles() {
        val (root, store) = newStore()
        val first = addApproved(root, store, "first", 1000)
        val second = addApproved(root, store, "second", 2000)
        val sent = mutableListOf<String>()
        val run = SendRun(
            store = store,
            send = { json ->
                sent.add(json)
                SendResult(SendOutcome.MISCONFIGURED)
            },
            cancelled = { false },
        )
        assertEquals(RunResult.Stop, run.run())
        assertEquals(listOf("first"), sent)
        assertEquals("first", File(root, "approved/$first.json").readText())
        assertEquals("second", File(root, "approved/$second.json").readText())
        assertEquals(setOf(first, second), store.approved().map { it.id }.toSet())
    }

    @Test
    fun cancellationIsCheckedBeforeEachReport() {
        val (root, store) = newStore()
        val first = addApproved(root, store, "first", 1000)
        val second = addApproved(root, store, "second", 2000)
        var checks = 0
        val sent = mutableListOf<String>()
        val run = SendRun(
            store = store,
            send = { json ->
                sent.add(json)
                SendResult(SendOutcome.DELIVERED)
            },
            cancelled = {
                checks++
                checks > 1
            },
        )
        assertEquals(RunResult.Stop, run.run())
        assertEquals(listOf("first"), sent)
        assertEquals(2, checks)
        assertFalse(File(root, "approved/$first.json").exists())
        assertEquals("second", File(root, "approved/$second.json").readText())
        assertEquals(listOf(second), store.approved().map { it.id })
    }

    @Test
    fun cancelledBeforeStartSendsNothing() {
        val (root, store) = newStore()
        val first = addApproved(root, store, "first", 1000)
        val sent = mutableListOf<String>()
        val run = SendRun(
            store = store,
            send = { json ->
                sent.add(json)
                SendResult(SendOutcome.DELIVERED)
            },
            cancelled = { true },
        )
        assertEquals(RunResult.Stop, run.run())
        assertTrue(sent.isEmpty())
        assertEquals("first", File(root, "approved/$first.json").readText())
    }

    @Test
    fun readFailureKeepsDirectoryAndReturnsRetryWithoutCountingAttempt() {
        val root = temp.newFolder()
        val unreadable = "00000000-0000-0000-0000-0000000000aa"
        val directory = File(root, "approved/$unreadable.json")
        assertTrue(directory.mkdirs())
        val store = object : ReportStore(root, 100, 10_000_000L, { 0L }) {
            override fun approved(): List<StoredReport> = listOf(StoredReport(unreadable, 500))
        }
        val sent = mutableListOf<String>()
        val run = SendRun(
            store = store,
            send = { json ->
                sent.add(json)
                SendResult(SendOutcome.DELIVERED)
            },
            cancelled = { false },
        )
        assertEquals(RunResult.Retry(null), run.run())
        assertTrue(sent.isEmpty())
        assertTrue(directory.isDirectory)
    }

    @Test
    fun missingReportIsSkippedWithoutStopping() {
        val (root, baseStore) = newStore()
        val first = addApproved(root, baseStore, "first", 1000)
        val second = addApproved(root, baseStore, "second", 2000)
        val store = object : ReportStore(root, 100, 10_000_000L, { 0L }) {
            override fun readApproved(id: String): ReportRead {
                if (id == first) {
                    File(root, "approved/$first.json").delete()
                    return ReportRead.Missing
                }
                return super.readApproved(id)
            }
        }
        val sent = mutableListOf<String>()
        val run = SendRun(
            store = store,
            send = { json ->
                sent.add(json)
                SendResult(SendOutcome.DELIVERED)
            },
            cancelled = { false },
        )
        assertEquals(RunResult.Done, run.run())
        assertEquals(listOf("second"), sent)
        assertTrue(baseStore.approved().isEmpty())
        assertFalse(File(root, "approved/$second.json").exists())
    }
}
