package com.mudlej.bareed.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PrintWriter
import java.io.StringWriter

class StackTraceTextTest {
    private fun fullText(throwable: Throwable): String {
        val writer = StringWriter()
        throwable.printStackTrace(PrintWriter(writer))
        return writer.toString()
    }

    @Test
    fun simpleExceptionMatchesPrintStackTrace() {
        val throwable = IllegalStateException("boom")
        assertEquals(fullText(throwable), StackTraceText.of(throwable, 1_000_000))
    }

    @Test
    fun causeChainMatchesPrintStackTrace() {
        val root = IllegalArgumentException("root")
        val top = RuntimeException("top", root)
        val text = StackTraceText.of(top, 1_000_000)
        assertEquals(fullText(top), text)
        assertTrue(text.contains("Caused by: java.lang.IllegalArgumentException: root"))
    }

    @Test
    fun circularCauseChainMatchesPrintStackTrace() {
        val first = IllegalStateException("first")
        val second = IllegalArgumentException("second")
        first.initCause(second)
        second.initCause(first)
        val text = StackTraceText.of(first, 1_000_000)
        assertEquals(fullText(first), text)
        assertTrue(text.contains("CIRCULAR REFERENCE"))
    }

    @Test
    fun suppressedExceptionMatchesPrintStackTrace() {
        val suppressed = IllegalStateException("suppressed")
        val top = RuntimeException("top")
        top.addSuppressed(suppressed)
        val text = StackTraceText.of(top, 1_000_000)
        assertEquals(fullText(top), text)
        assertTrue(text.contains("Suppressed: java.lang.IllegalStateException: suppressed"))
    }

    @Test
    fun truncationKeepsPrefixAndAddsMarkerOnce() {
        val throwable = IllegalStateException("truncate me")
        val full = fullText(throwable)
        val maxChars = 40
        val text = StackTraceText.of(throwable, maxChars)
        assertTrue(text.startsWith(full.take(maxChars)))
        assertEquals(1, Regex("\\[truncated\\]").findAll(text).count())
        assertTrue(text.lines().any { it == "[truncated]" })
        assertTrue(text.length < full.length)
    }

    @Test
    fun throwingPrintStackTraceWithoutOutputReturnsClassName() {
        val throwable = ExplodingThrowable(false)
        assertEquals(ExplodingThrowable::class.java.name, StackTraceText.of(throwable, 1000))
    }

    @Test
    fun throwingPrintStackTraceKeepsBestEffortText() {
        val throwable = ExplodingThrowable(true)
        assertEquals("partial text", StackTraceText.of(throwable, 1000))
    }

    private class ExplodingThrowable(private val writeFirst: Boolean) : RuntimeException("explode") {
        override fun printStackTrace(s: PrintWriter) {
            if (writeFirst) {
                s.print("partial text")
                s.flush()
            }
            throw IllegalStateException("print failed")
        }
    }
}
