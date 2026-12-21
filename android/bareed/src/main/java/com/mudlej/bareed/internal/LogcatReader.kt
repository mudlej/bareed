package com.mudlej.bareed.internal

import java.io.InputStreamReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class LogcatReader(private val start: (lines: Int) -> Process = ::defaultProcess) {
    fun read(lines: Int, timeoutMillis: Long): String? {
        val process = try {
            start(lines)
        } catch (_: Throwable) {
            return null
        }
        val buffer = StringBuilder()
        val lock = Any()
        val done = CountDownLatch(1)
        val readerThread = Thread {
            try {
                val reader = InputStreamReader(process.inputStream, Charsets.UTF_8)
                val chunk = CharArray(4096)
                while (true) {
                    val count = reader.read(chunk)
                    if (count < 0) break
                    if (count > 0) {
                        synchronized(lock) {
                            buffer.append(chunk, 0, count)
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try {
                    done.countDown()
                } catch (_: Throwable) {
                }
            }
        }
        readerThread.isDaemon = true
        try {
            readerThread.start()
        } catch (_: Throwable) {
            try {
                process.destroy()
            } catch (_: Throwable) {
            }
            return null
        }
        val timeoutNanos = if (timeoutMillis <= 0) 0L else TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        val started = System.nanoTime()
        try {
            while (done.count > 0L) {
                val remaining = timeoutNanos - (System.nanoTime() - started)
                if (remaining <= 0L) break
                if (done.await(remaining, TimeUnit.NANOSECONDS)) break
            }
        } catch (_: InterruptedException) {
            try {
                Thread.currentThread().interrupt()
            } catch (_: Throwable) {
            }
        } catch (_: Throwable) {
        }
        try {
            process.destroy()
        } catch (_: Throwable) {
        }
        val text = synchronized(lock) {
            try {
                buffer.toString()
            } catch (_: Throwable) {
                ""
            }
        }
        return if (text.isEmpty()) null else text
    }
}

private fun defaultProcess(lines: Int): Process =
    ProcessBuilder("logcat", "-t", lines.toString(), "-v", "time")
        .redirectErrorStream(true)
        .start()
