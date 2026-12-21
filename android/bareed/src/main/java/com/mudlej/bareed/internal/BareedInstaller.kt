package com.mudlej.bareed.internal

import com.mudlej.bareed.isReporterProcessName

internal class BareedInstaller(
    private val processName: () -> String?,
    private val mainProcessName: () -> String?,
    private val getDefaultHandler: () -> Thread.UncaughtExceptionHandler?,
    private val setDefaultHandler: (Thread.UncaughtExceptionHandler) -> Unit,
    private val createHandler: (Thread.UncaughtExceptionHandler?) -> Thread.UncaughtExceptionHandler,
    private val onInstalled: () -> Unit = {},
    private val startRecovery: () -> Unit = {},
) {
    fun install() {
        val process = processName()
        if (isReporterProcessName(process)) return
        val previous = getDefaultHandler()
        if (previous is CrashHandler) return
        val handler = createHandler(previous)
        setDefaultHandler(handler)
        onInstalled()
        if (process != null && process == mainProcessName()) {
            startRecovery()
        }
    }
}
