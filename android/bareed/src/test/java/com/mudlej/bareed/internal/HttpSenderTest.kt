package com.mudlej.bareed.internal

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class HttpSenderTest {
    private class TestServer(private val handler: (HttpExchange) -> Unit) {
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        private val executor = Executors.newCachedThreadPool()
        private val hits = AtomicInteger(0)

        init {
            server.createContext("/") { exchange ->
                hits.incrementAndGet()
                try {
                    handler(exchange)
                } catch (_: Throwable) {
                } finally {
                    try {
                        exchange.close()
                    } catch (_: Throwable) {
                    }
                }
            }
            server.executor = executor
            server.start()
        }

        val port: Int get() = server.address.port

        fun url(path: String = "/report"): String = "http://127.0.0.1:$port$path"

        fun requestCount(): Int = hits.get()

        fun stop() {
            try {
                server.stop(0)
            } catch (_: Throwable) {
            }
            executor.shutdownNow()
        }
    }

    private fun respond(
        exchange: HttpExchange,
        code: Int,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
    ) {
        for ((name, value) in headers) {
            exchange.responseHeaders.set(name, value)
        }
        val bytes = body.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) {
            exchange.sendResponseHeaders(code, -1L)
        } else {
            exchange.sendResponseHeaders(code, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
    }

    @Test
    fun deliversAndSendsExactBodyAndHeaders() {
        val method = AtomicReference<String>()
        val contentType = AtomicReference<String>()
        val userAgent = AtomicReference<String>()
        val contentLength = AtomicReference<String>()
        val body = AtomicReference<String>()
        val server = TestServer { exchange ->
            method.set(exchange.requestMethod)
            contentType.set(exchange.requestHeaders.getFirst("Content-Type"))
            userAgent.set(exchange.requestHeaders.getFirst("User-Agent"))
            contentLength.set(exchange.requestHeaders.getFirst("Content-Length"))
            body.set(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
            respond(exchange, 200, "ok\n")
        }
        try {
            var tags = 0
            val sender = HttpSender(
                endpoint = server.url(),
                allowCleartext = true,
                userAgent = "Bareed/0.4.0 (com.example.app)",
                tagSocket = { tags++ },
            )
            val json = "{\"STACK_TRACE\":\"boom \u00e9 \ud83d\ude00\"}"
            val result = sender.send(json)
            assertEquals(SendOutcome.DELIVERED, result.outcome)
            assertNull(result.retryAfterMillis)
            assertEquals(1, tags)
            assertEquals("POST", method.get())
            assertEquals("application/json", contentType.get())
            assertEquals("Bareed/0.4.0 (com.example.app)", userAgent.get())
            assertEquals(json, body.get())
            assertEquals(json.toByteArray(Charsets.UTF_8).size.toString(), contentLength.get())
        } finally {
            server.stop()
        }
    }

    @Test
    fun badRequestIsDropped() {
        val server = TestServer { exchange -> respond(exchange, 400, "bad request\n") }
        try {
            val result = HttpSender(server.url(), true, "ua").send("{}")
            assertEquals(SendOutcome.DROP, result.outcome)
            assertNull(result.retryAfterMillis)
        } finally {
            server.stop()
        }
    }

    @Test
    fun redirectIsDroppedAndTargetIsNeverRequested() {
        val target = TestServer { exchange -> respond(exchange, 200, "ok\n") }
        val source = TestServer { exchange ->
            respond(exchange, 302, headers = mapOf("Location" to target.url("/redirected")))
        }
        try {
            val result = HttpSender(source.url(), true, "ua").send("{}")
            assertEquals(SendOutcome.DROP, result.outcome)
            assertNull(result.retryAfterMillis)
            assertEquals(0, target.requestCount())
        } finally {
            source.stop()
            target.stop()
        }
    }

    @Test
    fun rateLimitRetryAfterBecomesMillis() {
        val server = TestServer { exchange ->
            respond(exchange, 429, "rate limited\n", mapOf("Retry-After" to "7"))
        }
        try {
            val result = HttpSender(server.url(), true, "ua").send("{}")
            assertEquals(SendOutcome.RETRY, result.outcome)
            assertEquals(7000L, result.retryAfterMillis)
        } finally {
            server.stop()
        }
    }

    @Test
    fun serviceUnavailableRetriesWithoutDelay() {
        val server = TestServer { exchange -> respond(exchange, 503, "service unavailable\n") }
        try {
            val result = HttpSender(server.url(), true, "ua").send("{}")
            assertEquals(SendOutcome.RETRY, result.outcome)
            assertNull(result.retryAfterMillis)
        } finally {
            server.stop()
        }
    }

    @Test
    fun connectionRefusedRetries() {
        val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = socket.localPort
        socket.close()
        val sender = HttpSender(
            endpoint = "http://127.0.0.1:$port/report",
            allowCleartext = true,
            userAgent = "ua",
            connectTimeoutMillis = 1000,
            readTimeoutMillis = 1000,
        )
        val result = sender.send("{}")
        assertEquals(SendOutcome.RETRY, result.outcome)
        assertNull(result.retryAfterMillis)
    }

    @Test
    fun silentServerHitsReadTimeout() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = TestServer { exchange ->
            entered.countDown()
            try {
                release.await(5, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
            }
            try {
                respond(exchange, 200, "late\n")
            } catch (_: Throwable) {
            }
        }
        try {
            val sender = HttpSender(
                endpoint = server.url(),
                allowCleartext = true,
                userAgent = "ua",
                connectTimeoutMillis = 1000,
                readTimeoutMillis = 200,
            )
            val started = System.nanoTime()
            val result = sender.send("{}")
            val elapsedMillis = (System.nanoTime() - started) / 1_000_000
            assertEquals(SendOutcome.RETRY, result.outcome)
            assertNull(result.retryAfterMillis)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(elapsedMillis < 10_000)
        } finally {
            release.countDown()
            server.stop()
        }
    }

    @Test
    fun cleartextRefusedWhenNotAllowed() {
        val server = TestServer { exchange -> respond(exchange, 200, "ok\n") }
        try {
            var tags = 0
            val sender = HttpSender(server.url(), false, "ua", tagSocket = { tags++ })
            val result = sender.send("{}")
            assertEquals(SendOutcome.MISCONFIGURED, result.outcome)
            assertNull(result.retryAfterMillis)
            assertEquals(0, tags)
            assertEquals(0, server.requestCount())
        } finally {
            server.stop()
        }
    }

    @Test
    fun httpsToPlainHttpPortRetries() {
        val server = TestServer { exchange -> respond(exchange, 200, "ok\n") }
        try {
            val sender = HttpSender(
                endpoint = "https://127.0.0.1:${server.port}/report",
                allowCleartext = false,
                userAgent = "ua",
                connectTimeoutMillis = 1000,
                readTimeoutMillis = 1000,
            )
            val result = sender.send("{}")
            assertEquals(SendOutcome.RETRY, result.outcome)
            assertNull(result.retryAfterMillis)
        } finally {
            server.stop()
        }
    }

    private fun sendAgainstTruncatedResponse(
        statusLine: String,
        headers: List<String>,
        partialBody: String,
        responseLength: Int = 100,
    ): SendResult {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val worker = Thread({
            try {
                server.accept().use { socket ->
                    val input = socket.getInputStream()
                    val request = StringBuilder()
                    while (!request.endsWith("\r\n\r\n")) {
                        val byte = input.read()
                        if (byte < 0) break
                        request.append(byte.toChar())
                    }
                    val contentLength = Regex("(?i)Content-Length:\\s*(\\d+)").find(request)
                        ?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    var remaining = contentLength
                    val buffer = ByteArray(1024)
                    while (remaining > 0) {
                        val count = input.read(buffer, 0, minOf(buffer.size, remaining))
                        if (count < 0) break
                        remaining -= count
                    }
                    val response = StringBuilder()
                    response.append(statusLine).append("\r\n")
                    for (header in headers) response.append(header).append("\r\n")
                    response.append("Content-Length: ").append(responseLength).append("\r\n")
                    response.append("Connection: close\r\n\r\n")
                    response.append(partialBody)
                    socket.getOutputStream().write(response.toString().toByteArray(Charsets.ISO_8859_1))
                    socket.getOutputStream().flush()
                    socket.setSoLinger(true, 0)
                }
            } catch (_: Throwable) {
            }
        }, "truncated-response")
        worker.isDaemon = true
        worker.start()
        try {
            val sender = HttpSender(
                endpoint = "http://127.0.0.1:${server.localPort}/report",
                allowCleartext = true,
                userAgent = "ua",
                connectTimeoutMillis = 1000,
                readTimeoutMillis = 1000,
            )
            return sender.send("{}")
        } finally {
            try {
                server.close()
            } catch (_: Throwable) {
            }
            try {
                worker.join(5000)
            } catch (_: InterruptedException) {
            }
        }
    }

    @Test
    fun bodyDrainFailureKeepsStatusOutcome() {
        val delivered = sendAgainstTruncatedResponse("HTTP/1.1 200 OK", emptyList(), "ok")
        assertEquals(SendOutcome.DELIVERED, delivered.outcome)
        assertNull(delivered.retryAfterMillis)
        val dropped = sendAgainstTruncatedResponse("HTTP/1.1 400 Bad Request", emptyList(), "bad")
        assertEquals(SendOutcome.DROP, dropped.outcome)
        assertNull(dropped.retryAfterMillis)
        val limited = sendAgainstTruncatedResponse(
            "HTTP/1.1 429 Too Many Requests",
            listOf("Retry-After: 7"),
            "slow",
        )
        assertEquals(SendOutcome.RETRY, limited.outcome)
        assertEquals(7000L, limited.retryAfterMillis)
    }

    @Test
    fun malformedEndpointsAreMisconfigured() {
        val endpoints = listOf(
            "",
            "not a url",
            "ftp://127.0.0.1/report",
            "http://",
            "https:///report",
        )
        for (endpoint in endpoints) {
            var tags = 0
            val sender = HttpSender(endpoint, true, "ua", tagSocket = { tags++ })
            val result = sender.send("{}")
            assertEquals(endpoint, SendOutcome.MISCONFIGURED, result.outcome)
            assertNull(result.retryAfterMillis)
            assertEquals(endpoint, 0, tags)
        }
    }
}
