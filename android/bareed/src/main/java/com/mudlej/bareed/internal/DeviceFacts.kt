package com.mudlej.bareed.internal

internal interface DeviceFacts {
    val packageName: String
    val versionCode: Long
    val versionName: String
    val androidVersion: String
    val phoneModel: String
    val availableBytes: Long?
    val processName: String?
}
