package com.mudlej.bareed.internal

internal interface CrashPresenter {
    fun canShow(): Boolean
    fun closeActivities(crashedThread: Thread)
    fun show(reportId: String)
}
