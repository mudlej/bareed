package com.mudlej.bareed.internal

internal enum class SendOutcome {
    DELIVERED,
    RETRY,
    DROP,
    MISCONFIGURED,
}

internal object SendPolicy {
    const val MAX_ATTEMPTS_PER_RUN = 5

    fun forStatus(code: Int): SendOutcome {
        return when {
            code in 200..299 -> SendOutcome.DELIVERED
            code == 408 || code == 429 || code in 500..599 -> SendOutcome.RETRY
            else -> SendOutcome.DROP
        }
    }

    fun retryAfterMillis(header: String?, max: Long = 86400000): Long? {
        if (header == null) return null
        val trimmed = header.trim()
        if (trimmed.isEmpty()) return null
        for (character in trimmed) {
            if (character < '0' || character > '9') return null
        }
        val seconds = trimmed.toLongOrNull() ?: return max
        val millis = if (seconds > Long.MAX_VALUE / 1000L) Long.MAX_VALUE else seconds * 1000L
        return minOf(millis, max)
    }
}
