package com.mudlej.bareed.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

class LogcatReaderTest {
    private open class FakeProcess(private val input: InputStream) : Process() {
        @Volatile
        var destroyed = false
        var destroyCount = 0

        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = input
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int = 0
        override fun exitValue(): Int = 0
        override fun destroy() {
            destroyed = true
            destroyCount++
        }
    }

    private class EndlessInputStream(private val owner: () -> FakeProcess, private val prefix: ByteArray) : InputStream() {
        private var position = 0
        private val lock = Object()

        fun wake() {
            synchronized(lock) {
                lock.notifyAll()
            }
        }

        override fun read(): Int {
            if (position < prefix.size) return prefix[position++].toInt() and 0xff
            synchronized(lock) {
                while (!owner().destroyed) {
                    try {
                        lock.wait(10)
                    } catch (_: InterruptedException) {
                    }
                }
            }
            return -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (position < prefix.size) {
                val count = minOf(len, prefix.size - position)
                System.arraycopy(prefix, position, b, off, count)
                position += count
                return count
            }
            val first = read()
            if (first == -1) return -1
            b[off] = first.toByte()
            return 1
        }
    }

    @Test
    fun readsNormalOutputAndPassesLineCount() {
        var requestedLines = -1
        val reader = LogcatReader { lines ->
            requestedLines = lines
            FakeProcess(ByteArrayInputStream("line one\nline two\n".toByteArray(Charsets.UTF_8)))
        }
        val text = reader.read(17, 2000)
        assertEquals(17, requestedLines)
        assertEquals("line one\nline two\n", text)
    }

    @Test
    fun timeoutReturnsPartialOutputAndDestroysProcess() {
        lateinit var process: FakeProcess
        val endless = EndlessInputStream({ process }, "partial line\n".toByteArray(Charsets.UTF_8))
        process = object : FakeProcess(endless) {
            override fun destroy() {
                super.destroy()
                endless.wake()
            }
        }
        val reader = LogcatReader { process }
        val started = System.nanoTime()
        val text = reader.read(100, 200)
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000
        assertNotNull(text)
        assertTrue(text!!.startsWith("partial line"))
        assertTrue(process.destroyed)
        assertTrue(elapsedMillis < 1500)
    }

    @Test
    fun timeoutWithoutOutputReturnsNull() {
        lateinit var process: FakeProcess
        val endless = EndlessInputStream({ process }, ByteArray(0))
        process = object : FakeProcess(endless) {
            override fun destroy() {
                super.destroy()
                endless.wake()
            }
        }
        val text = LogcatReader { process }.read(100, 100)
        assertNull(text)
        assertTrue(process.destroyed)
    }

    @Test
    fun startFailureReturnsNull() {
        val reader = LogcatReader { throw IllegalStateException("no logcat") }
        assertNull(reader.read(10, 1000))
    }

    @Test
    fun defaultConstructorCanBeCreated() {
        assertNotNull(LogcatReader())
    }
}
