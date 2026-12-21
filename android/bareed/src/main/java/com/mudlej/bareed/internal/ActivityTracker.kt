package com.mudlej.bareed.internal

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper

internal class ActivityTracker : Application.ActivityLifecycleCallbacks {
    private val bookkeeping = ActivityBookkeeping<Activity>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun isForeground(): Boolean = bookkeeping.isForeground()

    fun activities(): List<Activity> = bookkeeping.activities()

    fun awaitAllDestroyed(timeoutMillis: Long) = bookkeeping.awaitAllDestroyed(timeoutMillis)

    fun runWhenForeground(action: () -> Unit) {
        if (bookkeeping.addWhenResumed(action)) {
            mainHandler.post { runSafely(action) }
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        bookkeeping.created(activity)
    }

    override fun onActivityStarted(activity: Activity) {
        bookkeeping.started()
    }

    override fun onActivityResumed(activity: Activity) {
        for (action in bookkeeping.resumed(activity)) {
            runSafely(action)
        }
    }

    override fun onActivityPaused(activity: Activity) {
        bookkeeping.paused(activity)
    }

    override fun onActivityStopped(activity: Activity) {
        bookkeeping.stopped()
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {
    }

    override fun onActivityDestroyed(activity: Activity) {
        bookkeeping.destroyed(activity)
    }

    private fun runSafely(action: () -> Unit) {
        try {
            action()
        } catch (_: Throwable) {
        }
    }
}
