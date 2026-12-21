package com.mudlej.bareed.internal

import java.io.File

internal class LoopGuard(
    private val marker: File,
    private val windowMillis: Long,
    private val now: () -> Long,
) {
    fun crashedRecently(): Boolean {
        return try {
            if (!marker.exists()) {
                false
            } else {
                val age = now() - marker.lastModified()
                age in 0..windowMillis
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun mark() {
        try {
            val parent = marker.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            if (!marker.exists()) {
                marker.createNewFile()
            }
            marker.setLastModified(now())
        } catch (_: Throwable) {
        }
    }
}
