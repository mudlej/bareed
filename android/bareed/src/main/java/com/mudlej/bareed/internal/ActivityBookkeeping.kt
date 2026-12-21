package com.mudlej.bareed.internal

import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal class ActivityBookkeeping<T : Any>(private val nanoTime: () -> Long = System::nanoTime) {
    private class Entry<T : Any>(activity: T) {
        val reference = WeakReference(activity)
        var resumed = false
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val entries = ArrayList<Entry<T>>()
    private val pending = ArrayList<() -> Unit>()
    private var startedCount = 0
    private var lastCreatedNanos: Long? = null

    fun created(activity: T) {
        lock.withLock {
            entries.add(Entry(activity))
            lastCreatedNanos = nanoTime()
        }
    }

    fun destroyed(activity: T) {
        lock.withLock {
            val index = indexOf(activity)
            if (index >= 0) {
                entries.removeAt(index)
            }
            changed.signalAll()
        }
    }

    fun started() {
        lock.withLock {
            lastCreatedNanos = null
            startedCount++
        }
    }

    fun stopped() {
        lock.withLock {
            lastCreatedNanos = null
            if (startedCount > 0) startedCount--
        }
    }

    fun isForeground(): Boolean = lock.withLock {
        startedCount > 0 || isLaunchingLocked()
    }

    fun activities(): List<T> {
        return lock.withLock {
            val result = ArrayList<T>(entries.size)
            val iterator = entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val activity = entry.reference.get()
                if (activity == null) {
                    iterator.remove()
                } else {
                    result.add(activity)
                }
            }
            result
        }
    }

    fun addWhenResumed(action: () -> Unit): Boolean {
        return lock.withLock {
            if (hasResumedLocked()) {
                true
            } else {
                pending.add(action)
                false
            }
        }
    }

    fun resumed(activity: T): List<() -> Unit> {
        return lock.withLock {
            val index = indexOf(activity)
            if (index >= 0) {
                entries[index].resumed = true
            } else {
                val entry = Entry(activity)
                entry.resumed = true
                entries.add(entry)
            }
            if (pending.isEmpty()) {
                emptyList()
            } else {
                val actions = ArrayList(pending)
                pending.clear()
                actions
            }
        }
    }

    fun paused(activity: T) {
        lock.withLock {
            val index = indexOf(activity)
            if (index >= 0) {
                entries[index].resumed = false
            }
        }
    }

    fun awaitAllDestroyed(timeoutMillis: Long) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxOf(0L, timeoutMillis))
        lock.withLock {
            while (hasLiveLocked()) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) break
                try {
                    changed.awaitNanos(remaining)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
    }

    private fun isLaunchingLocked(): Boolean {
        val created = lastCreatedNanos ?: return false
        return nanoTime() - created < LAUNCH_WINDOW_NANOS && hasLiveLocked()
    }

    private fun hasResumedLocked(): Boolean {
        var result = false
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.reference.get() == null) {
                iterator.remove()
            } else if (entry.resumed) {
                result = true
            }
        }
        return result
    }

    private fun hasLiveLocked(): Boolean {
        var result = false
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.reference.get() == null) {
                iterator.remove()
            } else {
                result = true
            }
        }
        return result
    }

    private fun indexOf(activity: T): Int {
        for (index in entries.indices) {
            if (entries[index].reference.get() === activity) return index
        }
        return -1
    }

    private companion object {
        val LAUNCH_WINDOW_NANOS = TimeUnit.SECONDS.toNanos(5)
    }
}
