package com.mudlej.bareed.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ReportStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val idRegex = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    private fun store(
        root: File = temp.newFolder(),
        maxStored: Int = 10,
        maxAgeMillis: Long = 100000,
        now: () -> Long = { 0L },
    ) = ReportStore(root, maxStored, maxAgeMillis, now)

    private fun fileFor(root: File, folder: String, name: String): File {
        val dir = File(root, folder)
        dir.mkdirs()
        return File(dir, name)
    }

    @Test
    fun newIdIsLowercaseUuid() {
        val store = store()
        val ids = (1..20).map { store.newId() }
        ids.forEach { assertTrue(it, idRegex.matches(it)) }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun invalidIdsNeverTouchDisk() {
        val root = temp.newFolder()
        val store = store(root)
        val invalid = listOf(
            "",
            "../escape",
            "00000000-0000-0000-0000-00000000000A",
            "00000000-0000-0000-0000-000000000000/../x",
            "not-a-uuid",
            "00000000-0000-0000-0000-000000000000 ",
            "00000000000000000000000000000000",
        )
        invalid.forEach { id ->
            assertFalse(store.savePending(id, "{}"))
            assertNull(store.readPending(id))
            assertEquals(ReportRead.Missing, store.readApproved(id))
            assertFalse(store.approve(id))
            assertFalse(store.discardPending(id))
            assertFalse(store.discardApproved(id))
        }
        assertEquals(0, root.listFiles()?.size ?: 0)
    }

    @Test
    fun saveReadApproveAndDiscard() {
        val root = temp.newFolder()
        val store = store(root)
        val id = store.newId()
        assertTrue(store.savePending(id, "{\"a\":1}"))
        assertTrue(File(root, "pending/$id.json").isFile)
        assertEquals(1, File(root, "pending").listFiles()?.size)
        assertEquals("{\"a\":1}", store.readPending(id))
        assertEquals(ReportRead.Missing, store.readApproved(id))
        assertTrue(store.savePending(id, "{\"a\":2}"))
        assertEquals("{\"a\":2}", store.readPending(id))
        assertEquals(1, File(root, "pending").listFiles()?.size)
        assertTrue(store.approve(id))
        assertNull(store.readPending(id))
        assertEquals(ReportRead.Text("{\"a\":2}"), store.readApproved(id))
        assertFalse(store.approve(id))
        assertTrue(store.discardApproved(id))
        assertEquals(ReportRead.Missing, store.readApproved(id))
        assertTrue(store.savePending(id, "{\"b\":1}"))
        assertTrue(store.discardPending(id))
        assertNull(store.readPending(id))
    }

    @Test
    fun readingMissingOrUnreadableDistinguishesMissingAndFailed() {
        val root = temp.newFolder()
        val store = store(root)
        val missing = store.newId()
        assertNull(store.readPending(missing))
        assertEquals(ReportRead.Missing, store.readApproved(missing))
        val unreadable = store.newId()
        val dir = File(root, "pending/$unreadable.json")
        dir.mkdirs()
        assertNull(store.readPending(unreadable))
        val unreadableApproved = store.newId()
        File(root, "approved/$unreadableApproved.json").mkdirs()
        assertEquals(ReportRead.Failed, store.readApproved(unreadableApproved))
    }

    @Test
    fun listsReportsOldestFirstAndIgnoresOtherFiles() {
        val root = temp.newFolder()
        val store = store(root)
        val a = store.newId()
        val b = store.newId()
        val c = store.newId()
        store.savePending(a, "a")
        store.savePending(b, "b")
        store.savePending(c, "c")
        fileFor(root, "pending", "$a.json").setLastModified(3000)
        fileFor(root, "pending", "$b.json").setLastModified(1000)
        fileFor(root, "pending", "$c.json").setLastModified(2000)
        fileFor(root, "pending", "junk.json").setLastModified(500)
        fileFor(root, "pending", "not-a-uuid.json").setLastModified(500)
        fileFor(root, "pending", "$a.json.tmp").setLastModified(500)
        val listed = store.pending()
        assertEquals(listOf(StoredReport(b, 1000), StoredReport(c, 2000), StoredReport(a, 3000)), listed)
        assertEquals(emptyList<StoredReport>(), store.approved())
        store.approve(c)
        assertEquals(listOf(StoredReport(c, 2000)), store.approved())
    }

    @Test
    fun sweepRemovesOldTempsOldReportsAndExcessReports() {
        val root = temp.newFolder()
        val now = 10_000_000L
        val store = store(root, maxStored = 2, maxAgeMillis = 100_000, now = { now })
        val ids = (1..5).map { store.newId() }
        ids.forEach { store.savePending(it, it) }
        fileFor(root, "pending", "${ids[0]}.json").setLastModified(now - 1_000)
        fileFor(root, "pending", "${ids[1]}.json").setLastModified(now - 2_000)
        fileFor(root, "pending", "${ids[2]}.json").setLastModified(now - 3_000)
        fileFor(root, "pending", "${ids[3]}.json").setLastModified(now - 4_000)
        fileFor(root, "pending", "${ids[4]}.json").setLastModified(now - 200_000)
        val oldTemp = fileFor(root, "pending", "old.json.tmp").apply { createNewFile() }
        oldTemp.setLastModified(now - 61_000)
        val freshTemp = fileFor(root, "pending", "fresh.json.tmp").apply { createNewFile() }
        freshTemp.setLastModified(now - 59_000)
        val boundaryTemp = fileFor(root, "pending", "boundary.json.tmp").apply { createNewFile() }
        boundaryTemp.setLastModified(now - 60_000)
        val approvedIds = (1..3).map { store.newId() }
        approvedIds.forEach { store.savePending(it, it) }
        approvedIds.forEachIndexed { index, id ->
            store.approve(id)
            fileFor(root, "approved", "$id.json").setLastModified(now - 1000L * (index + 1))
        }
        store.sweep()
        assertFalse(oldTemp.exists())
        assertTrue(freshTemp.exists())
        assertTrue(boundaryTemp.exists())
        assertTrue(store.pending().isEmpty())
        val approved = store.approved()
        assertEquals(2, approved.size)
        assertEquals(setOf(approvedIds[0], approvedIds[1]), approved.map { it.id }.toSet())
    }

    @Test
    fun sweepDeletesOldestPendingBeforeOldestApproved() {
        val root = temp.newFolder()
        val now = 10_000_000L
        val store = store(root, maxStored = 2, maxAgeMillis = 100_000, now = { now })
        val pendingOldest = store.newId()
        val pendingNewer = store.newId()
        val approvedOldest = store.newId()
        val approvedMiddle = store.newId()
        val approvedNewest = store.newId()
        listOf(pendingOldest to -1_000L, pendingNewer to -500L).forEach { (id, age) ->
            store.savePending(id, id)
            fileFor(root, "pending", "$id.json").setLastModified(now + age)
        }
        listOf(approvedOldest to -5_000L, approvedMiddle to -4_000L, approvedNewest to -3_000L).forEach { (id, age) ->
            store.savePending(id, id)
            store.approve(id)
            fileFor(root, "approved", "$id.json").setLastModified(now + age)
        }
        store.sweep()
        assertTrue(store.pending().isEmpty())
        assertEquals(
            listOf(StoredReport(approvedMiddle, now - 4_000L), StoredReport(approvedNewest, now - 3_000L)),
            store.approved(),
        )
    }

    @Test
    fun sweepDropsOldReportsEvenUnderLimit() {
        val root = temp.newFolder()
        val now = 10_000_000L
        val store = store(root, maxStored = 5, maxAgeMillis = 50_000, now = { now })
        val old = store.newId()
        val fresh = store.newId()
        store.savePending(old, "old")
        store.savePending(fresh, "fresh")
        fileFor(root, "pending", "$old.json").setLastModified(now - 50_001)
        fileFor(root, "pending", "$fresh.json").setLastModified(now - 50_000)
        store.sweep()
        assertEquals(listOf(fresh), store.pending().map { it.id })
    }

    @Test
    fun unusableRootDoesNotThrow() {
        val blockingFile = temp.newFile()
        val store = store(blockingFile)
        val id = store.newId()
        assertFalse(store.savePending(id, "{}"))
        assertNull(store.readPending(id))
        assertEquals(ReportRead.Missing, store.readApproved(id))
        assertFalse(store.approve(id))
        assertFalse(store.discardPending(id))
        assertFalse(store.discardApproved(id))
        assertEquals(emptyList<StoredReport>(), store.pending())
        assertEquals(emptyList<StoredReport>(), store.approved())
        store.sweep()
    }
}
