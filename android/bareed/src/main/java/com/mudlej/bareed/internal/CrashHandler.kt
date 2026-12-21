package com.mudlej.bareed.internal

import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class CrashHandler(
    private val store: ReportStore,
    private val facts: DeviceFacts,
    private val logcat: () -> String?,
    private val loopGuard: LoopGuard,
    private val presenter: CrashPresenter,
    private val previous: Thread.UncaughtExceptionHandler?,
    private val now: () -> Long,
    private val zone: () -> TimeZone,
    private val terminate: () -> Unit,
    private val debuggerAttached: () -> Boolean = { false },
    private val awaitSave: (CountDownLatch, CountDownLatch, Long) -> Boolean = ::awaitSaveDefault,
) : Thread.UncaughtExceptionHandler {
    private val stateLock = Any()
    private var handling = false
    private var inFlight: CountDownLatch? = null

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            var ownLatch: CountDownLatch? = null
            var waitLatch: CountDownLatch? = null
            var owner = false
            val created: CountDownLatch? = try {
                CountDownLatch(1)
            } catch (_: Throwable) {
                null
            }
            try {
                synchronized(stateLock) {
                    if (handling) {
                        waitLatch = inFlight
                    } else {
                        handling = true
                        inFlight = created
                        ownLatch = created
                        owner = true
                    }
                }
            } catch (_: Throwable) {
                if (owner) {
                    owner = false
                    try {
                        synchronized(stateLock) {
                            handling = false
                            if (inFlight === ownLatch) inFlight = null
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
            val own = ownLatch
            if (owner) {
                try {
                    try {
                        handle(thread, throwable)
                    } catch (_: Throwable) {
                    }
                } finally {
                    try {
                        synchronized(stateLock) {
                            handling = false
                            if (own != null && inFlight === own) inFlight = null
                        }
                    } catch (_: Throwable) {
                    }
                    if (own != null) {
                        try {
                            own.countDown()
                        } catch (_: Throwable) {
                        }
                    }
                }
            } else {
                val latch = waitLatch
                if (latch != null) {
                    try {
                        awaitLatch(latch, CRASH_BUDGET_NANOS)
                    } catch (_: Throwable) {
                    }
                }
            }
        } finally {
            deliver(thread, throwable)
        }
    }

    private fun handle(thread: Thread, throwable: Throwable) {
        val id = store.newId()
        val crashMillis = now()
        val timeZone = zone()
        val firstSaved = AtomicBoolean(false)
        val done = CountDownLatch(1)
        val firstAttemptDone = CountDownLatch(1)

        fun save() {
            try {
                val first = ReportJson.build(id, thread, throwable, crashMillis, timeZone, facts, null)
                if (first != null && store.savePending(id, first)) {
                    firstSaved.set(true)
                    try {
                        firstAttemptDone.countDown()
                    } catch (_: Throwable) {
                    }
                    if (throwable !is OutOfMemoryError) {
                        try {
                            val text = logcat()
                            val second = text?.let {
                                ReportJson.build(id, thread, throwable, crashMillis, timeZone, facts, it)
                            }
                            if (second != null) store.savePending(id, second)
                        } catch (_: Throwable) {
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try {
                    firstAttemptDone.countDown()
                } catch (_: Throwable) {
                }
                try {
                    done.countDown()
                } catch (_: Throwable) {
                }
            }
        }

        val helper = Thread({ save() }, "bareed-crash")
        helper.isDaemon = true
        val started = try {
            helper.start()
            true
        } catch (_: Throwable) {
            false
        }
        if (started) {
            try {
                awaitSave(done, firstAttemptDone, CRASH_BUDGET_NANOS)
            } catch (_: Throwable) {
            }
        } else {
            save()
        }
        if (!firstSaved.get()) return
        val repeated = loopGuard.crashedRecently()
        loopGuard.mark()
        if (!repeated && presenter.canShow()) {
            presenter.closeActivities(thread)
            presenter.show(id)
        }
    }

    private fun deliver(thread: Thread, throwable: Throwable) {
        val attached = try {
            debuggerAttached()
        } catch (_: Throwable) {
            false
        }
        if (attached) return
        val handler = previous
        if (handler != null) {
            handler.uncaughtException(thread, throwable)
        } else {
            terminate()
        }
    }

    private companion object {
        val CRASH_BUDGET_NANOS = TimeUnit.SECONDS.toNanos(3)
    }
}

private fun awaitSaveDefault(
    done: CountDownLatch,
    firstAttemptDone: CountDownLatch,
    timeoutNanos: Long,
): Boolean = awaitLatch(done, timeoutNanos)

private fun awaitLatch(latch: CountDownLatch, timeoutNanos: Long): Boolean {
    if (timeoutNanos <= 0L) return latch.count == 0L
    val deadline = System.nanoTime() + timeoutNanos
    var interrupted = false
    try {
        while (true) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0L) return latch.count == 0L
            try {
                return latch.await(remaining, TimeUnit.NANOSECONDS)
            } catch (_: InterruptedException) {
                interrupted = true
            } catch (_: Throwable) {
                return latch.count == 0L
            }
        }
    } finally {
        if (interrupted) {
            try {
                Thread.currentThread().interrupt()
            } catch (_: Throwable) {
            }
        }
    }
}
