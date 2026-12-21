package com.mudlej.bareed.internal

import android.app.job.JobParameters
import android.app.job.JobService
import android.net.TrafficStats
import com.mudlej.bareed.Bareed
import java.util.concurrent.atomic.AtomicBoolean

internal class SendJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val config = Bareed.config ?: return false
        val appContext = applicationContext
        val token = AtomicBoolean(false)
        currentToken = token
        val worker = Thread({
            var reported = false
            fun finish(again: Boolean) {
                if (reported) return
                jobFinished(params, again)
                reported = true
            }
            var result: RunResult = RunResult.Stop
            try {
                synchronized(runLock) {
                    if (token.get()) {
                        result = RunResult.Stop
                    } else {
                        val store = Bareed.createStore(appContext, config)
                        store.sweep()
                        val sender = HttpSender(
                            endpoint = config.endpoint,
                            allowCleartext = config.allowCleartext,
                            userAgent = "Bareed/$LIBRARY_VERSION (${appContext.packageName})",
                            tagSocket = { TrafficStats.setThreadStatsTag(TRAFFIC_TAG) },
                        )
                        val run = SendRun(store, sender::send, token::get)
                        result = run.run()
                    }
                }
            } catch (_: Throwable) {
                try {
                    finish(false)
                } catch (_: Throwable) {
                }
                return@Thread
            }
            val decision = SendFollowUp.decide(result, token.get())
            if (decision.retry) {
                finish(true)
            } else {
                finish(false)
                val latency = decision.scheduleLatencyMillis
                if (latency != null) {
                    SendScheduler.schedule(appContext, config, minimumLatencyMillis = latency)
                }
            }
        }, "bareed-send")
        return try {
            worker.start()
            true
        } catch (_: Throwable) {
            false
        }
    }

    override fun onStopJob(params: JobParameters): Boolean {
        currentToken?.set(true)
        return true
    }

    private companion object {
        val runLock = Any()
        @Volatile
        var currentToken: AtomicBoolean? = null
        const val LIBRARY_VERSION = "0.1.0"
        const val TRAFFIC_TAG = 0x42415245
    }
}
