package com.mudlej.bareed.sample

import android.app.Application
import android.content.Context
import com.mudlej.bareed.Bareed
import com.mudlej.bareed.BareedConfig
import java.io.File

class SampleApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Bareed.install(
            this,
            BareedConfig(
                endpoint = BuildConfig.BAREED_ENDPOINT,
                allowCleartext = true,
            ),
        )
    }

    override fun onCreate() {
        super.onCreate()
        val marker = File(filesDir, "crash-at-startup")
        if (!Bareed.isReporterProcess(this) && marker.exists()) {
            marker.delete()
            throw IllegalStateException("Crash at startup")
        }
    }
}
