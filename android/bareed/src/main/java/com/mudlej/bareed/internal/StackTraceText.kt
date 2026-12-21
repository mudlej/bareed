package com.mudlej.bareed.internal

import java.io.PrintWriter
import java.io.Writer

internal object StackTraceText {
    private const val TRUNCATED = "[truncated]"

    fun of(throwable: Throwable, maxChars: Int): String {
        val limit = if (maxChars < 0) 0 else maxChars
        val writer = LimitedWriter(limit)
        val printer = PrintWriter(writer, false)
        try {
            throwable.printStackTrace(printer)
            printer.flush()
        } catch (_: Throwable) {
        }
        val text = writer.text()
        if (text.isNotEmpty()) return text
        return try {
            throwable.javaClass.name
        } catch (_: Throwable) {
            ""
        }
    }

    private class LimitedWriter(private val maxChars: Int) : Writer() {
        private val builder = StringBuilder()
        private var truncated = false

        override fun write(cbuf: CharArray, off: Int, len: Int) {
            if (len <= 0 || truncated) return
            try {
                val remaining = maxChars - builder.length
                if (remaining <= 0) {
                    markTruncated()
                    return
                }
                if (len <= remaining) {
                    builder.append(cbuf, off, len)
                } else {
                    builder.append(cbuf, off, remaining)
                    markTruncated()
                }
            } catch (_: Throwable) {
                truncated = true
            }
        }

        override fun write(str: String, off: Int, len: Int) {
            if (len <= 0 || truncated) return
            try {
                val remaining = maxChars - builder.length
                if (remaining <= 0) {
                    markTruncated()
                    return
                }
                if (len <= remaining) {
                    builder.append(str, off, off + len)
                } else {
                    builder.append(str, off, off + remaining)
                    markTruncated()
                }
            } catch (_: Throwable) {
                truncated = true
            }
        }

        override fun flush() {
        }

        override fun close() {
        }

        private fun markTruncated() {
            if (truncated) return
            truncated = true
            if (builder.isNotEmpty() && builder[builder.length - 1] != '\n') {
                builder.append('\n')
            }
            builder.append(TRUNCATED)
        }

        fun text(): String {
            return try {
                builder.toString()
            } catch (_: Throwable) {
                ""
            }
        }
    }
}
