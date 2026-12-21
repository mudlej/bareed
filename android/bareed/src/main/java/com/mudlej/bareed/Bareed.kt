package com.mudlej.bareed

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Process
import com.mudlej.bareed.internal.AndroidCrashPresenter
import com.mudlej.bareed.internal.AndroidDeviceFacts
import com.mudlej.bareed.internal.ActivityTracker
import com.mudlej.bareed.internal.BareedInstaller
import com.mudlej.bareed.internal.CrashHandler
import com.mudlej.bareed.internal.LogcatReader
import com.mudlej.bareed.internal.LoopGuard
import com.mudlej.bareed.internal.ReportStore
import com.mudlej.bareed.internal.SendScheduler
import com.mudlej.bareed.internal.StartupRecovery
import java.io.File
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

object Bareed {
    @Volatile
    internal var config: BareedConfig? = null

    private class Installed(
        val store: ReportStore,
        val tracker: ActivityTracker,
        val facts: AndroidDeviceFacts,
        val presenter: AndroidCrashPresenter,
    )

    fun install(app: Application, config: BareedConfig) {
        this.config = config
        try {
            var installed: Installed? = null
            BareedInstaller(
                processName = { currentProcessName() },
                mainProcessName = { app.applicationInfo.processName },
                getDefaultHandler = { Thread.getDefaultUncaughtExceptionHandler() },
                setDefaultHandler = { Thread.setDefaultUncaughtExceptionHandler(it) },
                createHandler = { previous ->
                    val root = reportRoot(app)
                    val store = createStore(app, config)
                    val tracker = ActivityTracker()
                    val facts = AndroidDeviceFacts(app)
                    val presenter = AndroidCrashPresenter(app, tracker)
                    installed = Installed(store, tracker, facts, presenter)
                    CrashHandler(
                        store = store,
                        facts = facts,
                        logcat = { LogcatReader().read(config.logcatLines, 1500) },
                        loopGuard = LoopGuard(File(root, "last-crash"), 10000L, System::currentTimeMillis),
                        presenter = presenter,
                        previous = previous,
                        now = System::currentTimeMillis,
                        zone = TimeZone::getDefault,
                        terminate = {
                            Process.killProcess(Process.myPid())
                            exitProcess(10)
                        },
                        debuggerAttached = { Debug.isDebuggerConnected() },
                    )
                },
                onInstalled = {
                    val current = installed
                    if (current != null) {
                        try {
                            app.registerActivityLifecycleCallbacks(current.tracker)
                        } catch (_: Throwable) {
                        }
                    }
                },
                startRecovery = {
                    val current = installed
                    if (current != null) {
                        Thread({
                            try {
                                current.facts.packageName
                                current.facts.versionCode
                                current.facts.versionName
                            } catch (_: Throwable) {
                            }
                            StartupRecovery.run(
                                store = current.store,
                                now = System::currentTimeMillis,
                                schedule = { SendScheduler.schedule(app, config) },
                                showWhenForeground = { id ->
                                    current.tracker.runWhenForeground { current.presenter.show(id) }
                                },
                            )
                        }, "bareed-startup").apply { isDaemon = true }.start()
                    }
                },
            ).install()
        } catch (_: Throwable) {
        }
    }

    fun isReporterProcess(context: Context): Boolean {
        return isReporterProcessName(currentProcessName())
    }

    internal fun reportRoot(context: Context): File = File(context.noBackupFilesDir, "bareed")

    internal fun createStore(context: Context, config: BareedConfig): ReportStore {
        return ReportStore(
            root = reportRoot(context),
            maxStored = config.maxStoredReports,
            maxAgeMillis = TimeUnit.DAYS.toMillis(config.maxReportAgeDays.toLong()),
            now = System::currentTimeMillis,
        )
    }
}

internal fun isReporterProcessName(processName: String?): Boolean = processName?.endsWith(":bareed") == true

internal fun currentProcessName(): String? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        return try {
            Application.getProcessName()
        } catch (_: Throwable) {
            null
        }
    }
    return try {
        val bytes = File("/proc/self/cmdline").readBytes()
        var end = bytes.indexOf(0.toByte())
        if (end < 0) end = bytes.size
        if (end <= 0) null else String(bytes, 0, end, Charsets.UTF_8)
    } catch (_: Throwable) {
        null
    }
}
