package com.mudlej.bareed.internal

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class CrashHandlerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class FakeFacts : DeviceFacts {
        override val packageName: String = "com.example.app"
        override val versionCode: Long = 7
        override val versionName: String = "1.0"
        override val androidVersion: String = "14"
        override val phoneModel: String = "Test Phone"
        override val availableBytes: Long? = 1000L
        override val processName: String? = "com.example.app"
    }

    private class RecordingPresenter(
        private val events: MutableList<String>,
        var canShowValue: Boolean = true,
        var throwOnCanShow: Boolean = false,
        var throwOnClose: Boolean = false,
        var throwOnShow: Boolean = false,
    ) : CrashPresenter {
        override fun canShow(): Boolean {
            events.add("canShow")
            if (throwOnCanShow) throw IllegalStateException("canShow failed")
            return canShowValue
        }

        override fun closeActivities(crashedThread: Thread) {
            events.add("close")
            if (throwOnClose) throw IllegalStateException("close failed")
        }

        override fun show(reportId: String) {
            events.add("show:$reportId")
            if (throwOnShow) throw IllegalStateException("show failed")
        }
    }

    private class RecordingPrevious(private val events: MutableList<String>) : Thread.UncaughtExceptionHandler {
        val calls = mutableListOf<Pair<Thread, Throwable>>()
        override fun uncaughtException(thread: Thread, throwable: Throwable) {
            calls.add(thread to throwable)
            events.add("previous")
        }
    }

    private class Env(
        val root: File,
        val store: ReportStore,
        val loopGuard: LoopGuard,
        val events: MutableList<String>,
        val presenter: RecordingPresenter,
        val previous: RecordingPrevious?,
        var logcatCalls: Int = 0,
        var logcat: () -> String? = { null },
        var terminateCalls: Int = 0,
        var clock: Long = 1_000_000L,
        var handler: CrashHandler? = null,
        var debuggerAttached: Boolean = false,
        var awaitSave: (CountDownLatch, CountDownLatch, Long) -> Boolean = { done, _, timeout ->
            try {
                done.await(timeout, TimeUnit.NANOSECONDS)
            } catch (_: Throwable) {
                false
            }
        },
    )

    private fun env(
        root: File = temp.newFolder(),
        canShow: Boolean = true,
        throwOnCanShow: Boolean = false,
        throwOnClose: Boolean = false,
        throwOnShow: Boolean = false,
        withPrevious: Boolean = true,
        configure: (Env) -> Unit = {},
    ): Env {
        val events = mutableListOf<String>()
        val previous = if (withPrevious) RecordingPrevious(events) else null
        val presenter = RecordingPresenter(events, canShow, throwOnCanShow, throwOnClose, throwOnShow)
        val env = Env(
            root = root,
            store = ReportStore(root, 10, 1000000L, { 1_000_000L }),
            loopGuard = LoopGuard(File(root, "loop.marker"), 60000L, { 1_000_000L }),
            events = events,
            presenter = presenter,
            previous = previous,
        )
        configure(env)
        env.handler = CrashHandler(
            store = env.store,
            facts = FakeFacts(),
            logcat = { env.logcatCalls++; env.logcat() },
            loopGuard = env.loopGuard,
            presenter = env.presenter,
            previous = env.previous,
            now = { env.clock },
            zone = { TimeZone.getTimeZone("UTC") },
            terminate = { env.terminateCalls++ },
            debuggerAttached = { env.debuggerAttached },
            awaitSave = { done, firstSaved, timeout -> env.awaitSave(done, firstSaved, timeout) },
        )
        return env
    }

    private fun parsedReport(store: ReportStore, id: String): JSONObject = JSONObject(store.readPending(id)!!)

    @Test
    fun savesReportShowsPopupAndCallsPreviousLast() {
        val env = env()
        val crashThread = Thread({}, "worker-thread")
        val throwable = IllegalStateException("crash message")
        env.handler!!.uncaughtException(crashThread, throwable)
        val pending = env.store.pending()
        assertEquals(1, pending.size)
        val id = pending.single().id
        val report = parsedReport(env.store, id)
        assertEquals(id, report.getString("REPORT_ID"))
        assertTrue(report.getString("STACK_TRACE").contains("crash message"))
        assertEquals("worker-thread", report.getString("THREAD_NAME"))
        assertEquals(listOf("canShow", "close", "show:$id", "previous"), env.events)
        assertEquals(1, env.previous!!.calls.size)
        assertTrue(env.previous!!.calls.single().first === crashThread)
        assertTrue(env.previous!!.calls.single().second === throwable)
    }

    @Test
    fun includesLogcatInSavedReport() {
        var helperThreadName: String? = null
        val env = env {
            it.logcat = {
                helperThreadName = Thread.currentThread().name
                "line one\nline two"
            }
        }
        env.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("x"))
        val id = env.store.pending().single().id
        assertEquals("line one\nline two", parsedReport(env.store, id).getString("LOGCAT"))
        assertEquals(1, env.logcatCalls)
        assertEquals("bareed-crash", helperThreadName)
    }

    @Test
    fun logcatThrowingStillLeavesTraceSavedAndShows() {
        val env = env { it.logcat = { throw IllegalStateException("logcat failed") } }
        env.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("x"))
        val id = env.store.pending().single().id
        val report = parsedReport(env.store, id)
        assertTrue(report.getString("STACK_TRACE").contains("RuntimeException"))
        assertFalse(report.has("LOGCAT"))
        assertTrue(env.events.contains("show:$id"))
        assertEquals(1, env.previous!!.calls.size)
    }

    @Test
    fun nullLogcatLeavesTraceSavedWithoutField() {
        val env = env { it.logcat = { null } }
        env.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("x"))
        val id = env.store.pending().single().id
        assertFalse(parsedReport(env.store, id).has("LOGCAT"))
        assertEquals(1, env.previous!!.calls.size)
    }

    @Test
    fun outOfMemoryErrorSkipsLogcat() {
        val env = env { it.logcat = { "should not run" } }
        val oom = OutOfMemoryError("memory")
        env.handler!!.uncaughtException(Thread({}, "t"), oom)
        assertEquals(0, env.logcatCalls)
        val id = env.store.pending().single().id
        val report = parsedReport(env.store, id)
        assertTrue(report.getString("STACK_TRACE").contains("OutOfMemoryError"))
        assertFalse(report.has("LOGCAT"))
        assertTrue(env.previous!!.calls.single().second === oom)
    }

    @Test
    fun presenterThrowingStillReachesPreviousHandler() {
        val env = env(throwOnShow = true)
        env.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("x"))
        assertEquals(1, env.store.pending().size)
        assertEquals(1, env.previous!!.calls.size)
        assertEquals("previous", env.events.last())
        val envClose = env(throwOnClose = true)
        envClose.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("y"))
        assertEquals(1, envClose.previous!!.calls.size)
        assertEquals("previous", envClose.events.last())
        val envCanShow = env(throwOnCanShow = true)
        envCanShow.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("z"))
        assertEquals(1, envCanShow.previous!!.calls.size)
    }

    @Test
    fun canShowFalseLeavesReportPendingWithoutPopup() {
        val env = env(canShow = false)
        env.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("x"))
        assertEquals(1, env.store.pending().size)
        assertTrue(env.events.stream().noneMatch { it.startsWith("show:") || it == "close" })
        assertEquals(1, env.previous!!.calls.size)
    }

    @Test
    fun recentCrashSkipsPopupButStillSaves() {
        val env = env()
        env.loopGuard.mark()
        env.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("x"))
        assertEquals(1, env.store.pending().size)
        assertTrue(env.events.stream().noneMatch { it.startsWith("show:") || it == "close" })
        assertEquals(1, env.previous!!.calls.size)
    }

    @Test
    fun unwritableStoreStillReachesPreviousHandlerAndSkipsLaterSteps() {
        val blocking = temp.newFile()
        val env = env(root = blocking)
        env.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("x"))
        assertEquals(0, env.logcatCalls)
        assertEquals(listOf("previous"), env.events)
        assertEquals(1, env.previous!!.calls.size)
        assertEquals(0, env.terminateCalls)
        assertFalse(env.loopGuard.crashedRecently())
    }

    @Test
    fun nullPreviousCallsTerminate() {
        val env = env(withPrevious = false)
        env.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("x"))
        assertEquals(1, env.terminateCalls)
        assertEquals(1, env.store.pending().size)
    }

    @Test
    fun sequentialCrashesSaveBothReportsShowOnceAndDeliverBoth() {
        val env = env()
        val firstThread = Thread({}, "first-thread")
        val secondThread = Thread({}, "second-thread")
        val firstError = RuntimeException("first crash")
        val secondError = RuntimeException("second crash")
        env.handler!!.uncaughtException(firstThread, firstError)
        env.handler!!.uncaughtException(secondThread, secondError)
        val pending = env.store.pending()
        assertEquals(2, pending.size)
        val traces = pending.map { parsedReport(env.store, it.id).getString("STACK_TRACE") }
        assertTrue(traces.any { it.contains("first crash") })
        assertTrue(traces.any { it.contains("second crash") })
        assertEquals(1, env.events.count { it.startsWith("show:") })
        assertEquals(2, env.previous!!.calls.size)
        assertTrue(env.previous!!.calls.any { it.first === firstThread && it.second === firstError })
        assertTrue(env.previous!!.calls.any { it.first === secondThread && it.second === secondError })
    }

    @Test
    fun hangingLogcatStillShowsPopupDeliversAndSavesReportWithoutLogcat() {
        val releaseLogcat = CountDownLatch(1)
        val logcatEntered = CountDownLatch(1)
        var timeoutNanos = -1L
        val env = env { e ->
            e.logcat = {
                logcatEntered.countDown()
                try {
                    releaseLogcat.await(5, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                }
                null
            }
            e.awaitSave = { _, firstSaved, timeout ->
                timeoutNanos = timeout
                try {
                    firstSaved.await(5, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                }
                false
            }
        }
        try {
            env.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("logcat hang"))
            assertTrue(logcatEntered.await(5, TimeUnit.SECONDS))
            assertEquals(TimeUnit.SECONDS.toNanos(3), timeoutNanos)
            val id = env.store.pending().single().id
            assertFalse(parsedReport(env.store, id).has("LOGCAT"))
            assertTrue(env.events.contains("show:$id"))
            assertEquals(1, env.previous!!.calls.size)
        } finally {
            releaseLogcat.countDown()
        }
    }

    @Test
    fun hangingStoreDeliversWithoutPopup() {
        val releaseStore = CountDownLatch(1)
        val enteredStore = CountDownLatch(1)
        val env = env { it.awaitSave = { _, _, _ -> false } }
        val hangingStore = object : ReportStore(temp.newFolder(), 10, 1_000_000L, { 1_000_000L }) {
            override fun savePending(id: String, json: String): Boolean {
                enteredStore.countDown()
                try {
                    releaseStore.await(5, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                }
                return false
            }
        }
        val handler = CrashHandler(
            store = hangingStore,
            facts = FakeFacts(),
            logcat = { null },
            loopGuard = env.loopGuard,
            presenter = env.presenter,
            previous = env.previous,
            now = { env.clock },
            zone = { TimeZone.getTimeZone("UTC") },
            terminate = { env.terminateCalls++ },
            awaitSave = { _, _, _ -> false },
        )
        val crashing = Thread({
            handler.uncaughtException(Thread({}, "t"), RuntimeException("store hang"))
        }, "crashing")
        try {
            crashing.start()
            assertTrue(enteredStore.await(5, TimeUnit.SECONDS))
            crashing.join(5000)
            assertFalse(crashing.isAlive)
            assertEquals(listOf("previous"), env.events)
            assertEquals(1, env.previous!!.calls.size)
            assertTrue(hangingStore.pending().isEmpty())
        } finally {
            releaseStore.countDown()
        }
    }

    @Test
    fun debuggerAttachedSkipsPreviousAndTerminate() {
        val withPrevious = env { it.debuggerAttached = true }
        withPrevious.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("debug"))
        assertEquals(1, withPrevious.store.pending().size)
        assertTrue(withPrevious.events.any { it.startsWith("show:") })
        assertEquals(0, withPrevious.previous!!.calls.size)
        val withoutPrevious = env(withPrevious = false) { it.debuggerAttached = true }
        withoutPrevious.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("debug"))
        assertEquals(1, withoutPrevious.store.pending().size)
        assertTrue(withoutPrevious.events.any { it.startsWith("show:") })
        assertEquals(0, withoutPrevious.terminateCalls)
    }

    @Test
    fun debuggerNotAttachedCallsPreviousAndTerminate() {
        val withPrevious = env { it.debuggerAttached = false }
        withPrevious.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("debug"))
        assertEquals(1, withPrevious.previous!!.calls.size)
        val withoutPrevious = env(withPrevious = false) { it.debuggerAttached = false }
        withoutPrevious.handler!!.uncaughtException(Thread({}, "t"), RuntimeException("debug"))
        assertEquals(1, withoutPrevious.terminateCalls)
    }

    @Test
    fun interruptedCrashingThreadWaitsForSaveAndKeepsInterruptFlag() {
        val root = temp.newFolder()
        val events = mutableListOf<String>()
        val previous = RecordingPrevious(events)
        val presenter = RecordingPresenter(events)
        val slowStore = object : ReportStore(root, 10, 1_000_000L, { 1_000_000L }) {
            override fun savePending(id: String, json: String): Boolean {
                try {
                    Thread.sleep(200)
                } catch (_: InterruptedException) {
                }
                return super.savePending(id, json)
            }
        }
        val handler = CrashHandler(
            store = slowStore,
            facts = FakeFacts(),
            logcat = { null },
            loopGuard = LoopGuard(File(root, "loop.marker"), 60000L, { 1_000_000L }),
            presenter = presenter,
            previous = previous,
            now = { 1_000_000L },
            zone = { TimeZone.getTimeZone("UTC") },
            terminate = {},
        )
        var interruptedAfter = false
        var savedBeforeReturn = false
        val worker = Thread({
            Thread.currentThread().interrupt()
            handler.uncaughtException(Thread({}, "interrupted-crash"), RuntimeException("boom"))
            interruptedAfter = Thread.currentThread().isInterrupted
            savedBeforeReturn = slowStore.pending().size == 1
        }, "interrupted-worker")
        worker.start()
        worker.join(5000)
        assertFalse(worker.isAlive)
        assertTrue(savedBeforeReturn)
        assertEquals(1, slowStore.pending().size)
        val id = slowStore.pending().single().id
        assertTrue(events.contains("show:$id"))
        assertTrue(interruptedAfter)
        assertEquals(1, previous.calls.size)
    }

    @Test
    fun twoThreadsProduceOneReportAndBothReachPrevious() {
        val enteredLogcat = CountDownLatch(1)
        val releaseLogcat = CountDownLatch(1)
        val logcatInvocations = AtomicInteger(0)
        val env = env { e ->
            e.logcat = {
                logcatInvocations.incrementAndGet()
                enteredLogcat.countDown()
                try {
                    releaseLogcat.await(5, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                }
                null
            }
        }
        val threadOne = Thread({}, "crash-one")
        val threadTwo = Thread({}, "crash-two")
        val errorOne = RuntimeException("first crash")
        val errorTwo = RuntimeException("second crash")
        val workerOne = Thread({ env.handler!!.uncaughtException(threadOne, errorOne) }, "worker-one")
        val workerTwo = Thread({ env.handler!!.uncaughtException(threadTwo, errorTwo) }, "worker-two")
        workerOne.start()
        assertTrue(enteredLogcat.await(2, TimeUnit.SECONDS))
        workerTwo.start()
        Thread.sleep(200)
        assertEquals(0, env.previous!!.calls.size)
        releaseLogcat.countDown()
        workerOne.join(3000)
        workerTwo.join(3000)
        assertFalse(workerOne.isAlive)
        assertFalse(workerTwo.isAlive)
        assertEquals(1, env.store.pending().size)
        val id = env.store.pending().single().id
        val report = parsedReport(env.store, id)
        assertTrue(report.getString("STACK_TRACE").contains("first crash"))
        assertFalse(report.getString("STACK_TRACE").contains("second crash"))
        assertEquals(1, logcatInvocations.get())
        assertEquals(2, env.previous!!.calls.size)
        assertTrue(env.previous!!.calls.any { it.first === threadOne && it.second === errorOne })
        assertTrue(env.previous!!.calls.any { it.first === threadTwo && it.second === errorTwo })
    }
}
