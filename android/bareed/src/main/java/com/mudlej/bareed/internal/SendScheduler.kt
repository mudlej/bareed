package com.mudlej.bareed.internal

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import com.mudlej.bareed.BareedConfig

internal object SendScheduler {
    fun schedule(context: Context, config: BareedConfig, minimumLatencyMillis: Long = 0) {
        try {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (minimumLatencyMillis == 0L && isPending(scheduler, config.jobId)) return
            val builder = JobInfo.Builder(config.jobId, ComponentName(context, SendJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(30000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            if (minimumLatencyMillis > 0L) {
                builder.setMinimumLatency(minimumLatencyMillis)
            }
            val result = scheduler.schedule(builder.build())
            if (result != JobScheduler.RESULT_SUCCESS) return
        } catch (_: Throwable) {
        }
    }

    @Suppress("DEPRECATION")
    private fun isPending(scheduler: JobScheduler, jobId: Int): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                scheduler.getPendingJob(jobId) != null
            } else {
                scheduler.allPendingJobs.any { it.id == jobId }
            }
        } catch (_: Throwable) {
            false
        }
    }
}
