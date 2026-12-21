package com.mudlej.bareed.internal

import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

internal data class SendResult(
    val outcome: SendOutcome,
    val retryAfterMillis: Long? = null,
)

internal class HttpSender(
    private val endpoint: String,
    private val allowCleartext: Boolean,
    private val userAgent: String,
    private val tagSocket: () -> Unit = {},
    private val connectTimeoutMillis: Int = 10000,
    private val readTimeoutMillis: Int = 20000,
) {
    fun send(json: String): SendResult {
        val url = resolveUrl() ?: return SendResult(SendOutcome.MISCONFIGURED)
        var connection: HttpURLConnection? = null
        var drained = false
        var outcome: SendOutcome? = null
        var retryAfter: Long? = null
        try {
            val bytes = json.toByteArray(Charsets.UTF_8)
            val conn = url.openConnection() as HttpURLConnection
            connection = conn
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = connectTimeoutMillis
            conn.readTimeout = readTimeoutMillis
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", userAgent)
            conn.setFixedLengthStreamingMode(bytes.size)
            tagSocket()
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val resolved = SendPolicy.forStatus(code)
            outcome = resolved
            retryAfter = if (resolved == SendOutcome.RETRY) {
                SendPolicy.retryAfterMillis(conn.getHeaderField("Retry-After"))
            } else {
                null
            }
            try {
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                if (stream != null) {
                    stream.use { input ->
                        val buffer = ByteArray(4096)
                        while (input.read(buffer) >= 0) {
                        }
                    }
                }
                drained = true
            } catch (_: Throwable) {
            }
        } catch (_: Throwable) {
            if (outcome == null) return SendResult(SendOutcome.RETRY)
        } finally {
            if (!drained) {
                try {
                    connection?.disconnect()
                } catch (_: Throwable) {
                }
            }
        }
        return SendResult(outcome, retryAfter)
    }

    private fun resolveUrl(): URL? {
        return try {
            val url = URL(endpoint)
            val protocol = url.protocol?.lowercase(Locale.ROOT)
            if (protocol != "http" && protocol != "https") return null
            if (url.host.isNullOrBlank()) return null
            if (protocol == "http" && !allowCleartext) return null
            url
        } catch (_: Throwable) {
            null
        }
    }
}
