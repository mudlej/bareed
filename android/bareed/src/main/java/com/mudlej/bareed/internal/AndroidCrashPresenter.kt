package com.mudlej.bareed.internal

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Looper
import com.mudlej.bareed.ReportActivity

internal class AndroidCrashPresenter(
    private val context: Context,
    private val tracker: ActivityTracker,
) : CrashPresenter {
    override fun canShow(): Boolean = tracker.isForeground()

    override fun closeActivities(crashedThread: Thread) {
        val activities = tracker.activities()
        if (crashedThread === Looper.getMainLooper().thread) {
            for (activity in activities) {
                finish(activity)
            }
        } else {
            for (activity in activities) {
                try {
                    activity.runOnUiThread { finish(activity) }
                } catch (_: Throwable) {
                }
            }
            tracker.awaitAllDestroyed(100)
        }
    }

    override fun show(reportId: String) {
        val intent = Intent(context, ReportActivity::class.java)
            .putExtra(ReportActivity.EXTRA_REPORT_ID, reportId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun finish(activity: Activity) {
        try {
            activity.finish()
        } catch (_: Throwable) {
        }
    }
}
