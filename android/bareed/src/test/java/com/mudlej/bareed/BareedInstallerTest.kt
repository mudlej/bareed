package com.mudlej.bareed

import com.mudlej.bareed.internal.BareedInstaller
import com.mudlej.bareed.internal.CrashHandler
import com.mudlej.bareed.internal.CrashPresenter
import com.mudlej.bareed.internal.DeviceFacts
import com.mudlej.bareed.internal.LoopGuard
import com.mudlej.bareed.internal.ReportStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone

class BareedInstallerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val facts = object : DeviceFacts {
        override val packageName: String = "com.example.app"
        override val versionCode: Long = 1L
        override val versionName: String = "1.0"
        override val androidVersion: String = "14"
        override val phoneModel: String = "Test"
        override val availableBytes: Long? = null
        override val processName: String? = "com.example.app"
    }

    private val presenter = object : CrashPresenter {
        override fun canShow(): Boolean = false
        override fun closeActivities(crashedThread: Thread) {
        }
        override fun show(reportId: String) {
        }
    }

    private fun crashHandler(root: File): CrashHandler = CrashHandler(
        store = ReportStore(root, 10, 1_000_000L, { 0L }),
        facts = facts,
        logcat = { null },
        loopGuard = LoopGuard(File(root, "marker"), 10_000L, { 0L }),
        presenter = presenter,
        previous = null,
        now = { 0L },
        zone = { TimeZone.getTimeZone("UTC") },
        terminate = {},
    )

    @Test
    fun installingTwiceInstallsOneHandler() {
        var stored: Thread.UncaughtExceptionHandler? = null
        var createCalls = 0
        var setCalls = 0
        var recoveryCalls = 0
        val installer = BareedInstaller(
            processName = { "com.example.app" },
            mainProcessName = { "com.example.app" },
            getDefaultHandler = { stored },
            setDefaultHandler = {
                setCalls++
                stored = it
            },
            createHandler = { previous ->
                createCalls++
                assertNull(previous)
                crashHandler(temp.newFolder())
            },
            startRecovery = { recoveryCalls++ },
        )
        installer.install()
        installer.install()
        assertEquals(1, createCalls)
        assertEquals(1, setCalls)
        assertTrue(stored is CrashHandler)
        assertEquals(1, recoveryCalls)
    }

    @Test
    fun reporterProcessInstallsNothing() {
        var stored: Thread.UncaughtExceptionHandler? = null
        var createCalls = 0
        var setCalls = 0
        var recoveryCalls = 0
        val installer = BareedInstaller(
            processName = { "com.example.app:bareed" },
            mainProcessName = { "com.example.app" },
            getDefaultHandler = { stored },
            setDefaultHandler = {
                setCalls++
                stored = it
            },
            createHandler = { previous ->
                createCalls++
                crashHandler(temp.newFolder())
            },
            startRecovery = { recoveryCalls++ },
        )
        installer.install()
        assertEquals(0, createCalls)
        assertEquals(0, setCalls)
        assertNull(stored)
        assertEquals(0, recoveryCalls)
    }

    @Test
    fun secondaryProcessInstallsHandlerWithoutStartupRecovery() {
        var stored: Thread.UncaughtExceptionHandler? = null
        var setCalls = 0
        var recoveryCalls = 0
        val installer = BareedInstaller(
            processName = { "com.example.app:remote" },
            mainProcessName = { "com.example.app" },
            getDefaultHandler = { stored },
            setDefaultHandler = {
                setCalls++
                stored = it
            },
            createHandler = { crashHandler(temp.newFolder()) },
            startRecovery = { recoveryCalls++ },
        )
        installer.install()
        assertEquals(1, setCalls)
        assertTrue(stored is CrashHandler)
        assertEquals(0, recoveryCalls)
    }

    @Test
    fun mainProcessInstallsHandlerAndStartsRecovery() {
        var stored: Thread.UncaughtExceptionHandler? = null
        var recoveryCalls = 0
        val installer = BareedInstaller(
            processName = { "com.example.app" },
            mainProcessName = { "com.example.app" },
            getDefaultHandler = { stored },
            setDefaultHandler = { stored = it },
            createHandler = { crashHandler(temp.newFolder()) },
            startRecovery = { recoveryCalls++ },
        )
        installer.install()
        assertTrue(stored is CrashHandler)
        assertEquals(1, recoveryCalls)
    }

    @Test
    fun reporterProcessNameUsesSuffixRule() {
        assertTrue(isReporterProcessName("com.example.app:bareed"))
        assertTrue(isReporterProcessName("anything:bareed"))
        assertFalse(isReporterProcessName("com.example.app"))
        assertFalse(isReporterProcessName("com.example.app:bareed2"))
        assertFalse(isReporterProcessName("com.example.app:bareed-extra"))
        assertFalse(isReporterProcessName("com.example.app:remote"))
        assertFalse(isReporterProcessName(null))
    }
}
