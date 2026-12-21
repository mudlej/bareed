package com.mudlej.bareed.internal

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import com.mudlej.bareed.currentProcessName

internal class AndroidDeviceFacts(private val context: Context) : DeviceFacts {
    private data class AppVersion(val code: Long, val name: String)

    private val version: AppVersion by lazy { readVersion() }

    override val packageName: String get() = context.packageName

    override val versionCode: Long get() = version.code

    override val versionName: String get() = version.name

    override val androidVersion: String get() = Build.VERSION.RELEASE

    override val phoneModel: String get() = Build.MODEL

    override val availableBytes: Long?
        get() = try {
            StatFs(Environment.getDataDirectory().path).availableBytes
        } catch (_: Throwable) {
            null
        }

    override val processName: String? get() = currentProcessName()

    private fun readVersion(): AppVersion {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            AppVersion(code, info.versionName ?: "N/A")
        } catch (_: Throwable) {
            AppVersion(0L, "N/A")
        }
    }
}
