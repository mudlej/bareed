package com.mudlej.bareed.internal

import org.json.JSONObject
import java.util.TimeZone

internal object ReportJson {
    fun build(
        id: String,
        thread: Thread?,
        throwable: Throwable,
        crashMillis: Long,
        zone: TimeZone,
        facts: DeviceFacts,
        logcat: String?,
        maxBytes: Int = 60000,
    ): String? {
        return try {
            val stackLimit = 30000
            val fullStack = StackTraceText.of(throwable, stackLimit)
            val date = CrashTime.format(crashMillis, zone)
            val packageName = safeString("N/A") { facts.packageName }
            val versionCode = safeLong { facts.versionCode }
            val versionName = capText(safeString("N/A") { facts.versionName })
            val androidVersion = capText(safeString("N/A") { facts.androidVersion })
            val phoneModel = capText(safeString("N/A") { facts.phoneModel })
            val availableBytes = safeOptionalLong { facts.availableBytes }
            val processName = safeOptionalString { facts.processName }?.let(::capText)
            val threadName = if (thread != null) safeOptionalString { thread.name }?.let(::capText) else null

            fun render(logcatValue: String?, stackValue: String): String {
                val obj = JSONObject()
                obj.put("REPORT_ID", id)
                obj.put("KIND", "crash")
                obj.put("PACKAGE_NAME", packageName)
                obj.put("APP_VERSION_CODE", versionCode)
                obj.put("APP_VERSION_NAME", versionName)
                obj.put("ANDROID_VERSION", androidVersion)
                obj.put("PHONE_MODEL", phoneModel)
                obj.put("USER_CRASH_DATE", date)
                obj.put("STACK_TRACE", stackValue)
                if (logcatValue != null) obj.put("LOGCAT", logcatValue)
                if (availableBytes != null) obj.put("AVAILABLE_MEM_SIZE", availableBytes)
                if (threadName != null) obj.put("THREAD_NAME", threadName)
                if (processName != null) obj.put("PROCESS_NAME", processName)
                obj.put("IS_SILENT", false)
                return obj.toString()
            }

            fun sizeOf(text: String): Int = text.toByteArray(Charsets.UTF_8).size

            if (logcat != null) {
                val withFullLogcat = render(logcat, fullStack)
                if (sizeOf(withFullLogcat) <= maxBytes) return withFullLogcat
                val fittedLogcat = fitLogcat(logcat, maxBytes) { candidate ->
                    sizeOf(render(candidate, fullStack)) <= maxBytes
                }
                if (fittedLogcat != null) return render(fittedLogcat, fullStack)
            }
            val withoutLogcat = render(null, fullStack)
            if (sizeOf(withoutLogcat) <= maxBytes) return withoutLogcat
            val emptyStack = render(null, "")
            if (sizeOf(emptyStack) > maxBytes) return null
            var low = 0
            var high = fullStack.length
            while (low < high) {
                val mid = (low + high + 1) / 2
                if (sizeOf(render(null, fullStack.substring(0, mid))) <= maxBytes) {
                    low = mid
                } else {
                    high = mid - 1
                }
            }
            var length = low
            if (length > 0 && length < fullStack.length && fullStack[length - 1].isHighSurrogate()) {
                length -= 1
            }
            render(null, fullStack.substring(0, length))
        } catch (_: Throwable) {
            null
        }
    }

    private fun fitLogcat(logcat: String, maxBytes: Int, fits: (String) -> Boolean): String? {
        fun fitDrop(drop: Int): Boolean = fits(logcat.substring(drop))
        if (!fitDrop(logcat.length)) return null
        var low = 0
        var high = logcat.length
        while (high - low > 1) {
            val mid = (low + high) / 2
            if (fitDrop(mid)) {
                high = mid
            } else {
                low = mid
            }
        }
        var drop = high
        if (drop < logcat.length && logcat[drop].isLowSurrogate()) {
            drop += 1
        }
        if (drop > 0 && drop < logcat.length && logcat[drop - 1] != '\n') {
            val newline = logcat.indexOf('\n', drop)
            if (newline >= 0) {
                drop = newline + 1
            }
        }
        return logcat.substring(drop)
    }

    private fun capText(value: String): String {
        if (value.length <= MAX_FIELD_CHARS) return value
        var end = MAX_FIELD_CHARS
        if (value[end - 1].isHighSurrogate()) end -= 1
        return value.substring(0, end)
    }

    private const val MAX_FIELD_CHARS = 200

    private fun safeString(defaultValue: String, block: () -> String?): String {
        return try {
            block() ?: defaultValue
        } catch (_: Throwable) {
            defaultValue
        }
    }

    private fun safeLong(block: () -> Long): Long {
        return try {
            block()
        } catch (_: Throwable) {
            0L
        }
    }

    private fun safeOptionalLong(block: () -> Long?): Long? {
        return try {
            block()
        } catch (_: Throwable) {
            null
        }
    }

    private fun safeOptionalString(block: () -> String?): String? {
        return try {
            block()
        } catch (_: Throwable) {
            null
        }
    }
}
