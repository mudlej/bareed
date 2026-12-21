package com.mudlej.bareed.internal

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class ReportJsonTest {
    private class FakeFacts(
        override val packageName: String = "com.example.app",
        override val versionCode: Long = 42,
        override val versionName: String = "1.2.3",
        override val androidVersion: String = "14",
        override val phoneModel: String = "Pixel 9",
        override val availableBytes: Long? = 123456L,
        override val processName: String? = "com.example.app",
    ) : DeviceFacts

    private val zone = TimeZone.getTimeZone("America/Los_Angeles")
    private val crashMillis = 1797790959201L

    private fun utf8Size(text: String) = text.toByteArray(Charsets.UTF_8).size

    @Test
    fun buildsAllFields() {
        val throwable = IllegalStateException("boom")
        val thread = Thread({}, "worker-1")
        val json = ReportJson.build(
            id = "00000000-0000-0000-0000-000000000001",
            thread = thread,
            throwable = throwable,
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = "line one\nline two",
        )!!
        val obj = JSONObject(json)
        assertEquals("00000000-0000-0000-0000-000000000001", obj.getString("REPORT_ID"))
        assertEquals("crash", obj.getString("KIND"))
        assertEquals("com.example.app", obj.getString("PACKAGE_NAME"))
        assertEquals(42L, obj.getLong("APP_VERSION_CODE"))
        assertEquals("1.2.3", obj.getString("APP_VERSION_NAME"))
        assertEquals("14", obj.getString("ANDROID_VERSION"))
        assertEquals("Pixel 9", obj.getString("PHONE_MODEL"))
        assertEquals("2026-12-20T10:22:39.201-08:00", obj.getString("USER_CRASH_DATE"))
        assertTrue(obj.getString("STACK_TRACE").contains("java.lang.IllegalStateException: boom"))
        assertEquals("line one\nline two", obj.getString("LOGCAT"))
        assertEquals(123456L, obj.getLong("AVAILABLE_MEM_SIZE"))
        assertEquals("worker-1", obj.getString("THREAD_NAME"))
        assertEquals("com.example.app", obj.getString("PROCESS_NAME"))
        assertFalse(obj.getBoolean("IS_SILENT"))
    }

    @Test
    fun omitsOptionalFieldsWhenAbsent() {
        val json = ReportJson.build(
            id = "00000000-0000-0000-0000-000000000002",
            thread = null,
            throwable = RuntimeException("x"),
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(availableBytes = null, processName = null),
            logcat = null,
        )!!
        val obj = JSONObject(json)
        assertFalse(obj.has("LOGCAT"))
        assertFalse(obj.has("AVAILABLE_MEM_SIZE"))
        assertFalse(obj.has("THREAD_NAME"))
        assertFalse(obj.has("PROCESS_NAME"))
    }

    @Test
    fun throwingFactsPropertiesBecomeDefaults() {
        val facts = object : DeviceFacts {
            override val packageName: String get() = throw IllegalStateException("a")
            override val versionCode: Long get() = throw IllegalStateException("b")
            override val versionName: String get() = throw IllegalStateException("c")
            override val androidVersion: String get() = throw IllegalStateException("d")
            override val phoneModel: String get() = throw IllegalStateException("e")
            override val availableBytes: Long? get() = throw IllegalStateException("f")
            override val processName: String? get() = throw IllegalStateException("g")
        }
        val json = ReportJson.build(
            id = "00000000-0000-0000-0000-000000000003",
            thread = null,
            throwable = RuntimeException("x"),
            crashMillis = crashMillis,
            zone = zone,
            facts = facts,
            logcat = null,
        )!!
        val obj = JSONObject(json)
        assertEquals("N/A", obj.getString("PACKAGE_NAME"))
        assertEquals(0L, obj.getLong("APP_VERSION_CODE"))
        assertEquals("N/A", obj.getString("APP_VERSION_NAME"))
        assertEquals("N/A", obj.getString("ANDROID_VERSION"))
        assertEquals("N/A", obj.getString("PHONE_MODEL"))
        assertFalse(obj.has("AVAILABLE_MEM_SIZE"))
        assertFalse(obj.has("PROCESS_NAME"))
    }

    @Test
    fun trimsLogcatFromStartKeepingNewestText() {
        val logcat = (1..2000).joinToString("\n") { "line-$it-" + "x".repeat(20) }
        val throwable = RuntimeException("x")
        val base = ReportJson.build(
            id = "00000000-0000-0000-0000-000000000004",
            thread = null,
            throwable = throwable,
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = null,
        )!!
        val limit = utf8Size(base) + 1000
        val json = ReportJson.build(
            id = "00000000-0000-0000-0000-000000000004",
            thread = null,
            throwable = throwable,
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = logcat,
            maxBytes = limit,
        )!!
        assertTrue(utf8Size(json) <= limit)
        val obj = JSONObject(json)
        val kept = obj.getString("LOGCAT")
        assertTrue(kept.isNotEmpty())
        assertTrue(logcat.endsWith(kept))
        assertTrue(kept.endsWith("line-2000-" + "x".repeat(20)))
    }

    @Test
    fun trimsMultiByteLogcatWithinByteLimit() {
        val logcat = "oldest\n" + "é".repeat(3000) + "\nnewest-😀-tail"
        val throwable = RuntimeException("x")
        val base = ReportJson.build(
            id = "00000000-0000-0000-0000-000000000005",
            thread = null,
            throwable = throwable,
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = null,
        )!!
        val limit = utf8Size(base) + 1000
        val json = ReportJson.build(
            id = "00000000-0000-0000-0000-000000000005",
            thread = null,
            throwable = throwable,
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = logcat,
            maxBytes = limit,
        )!!
        assertTrue(utf8Size(json) <= limit)
        val obj = JSONObject(json)
        val kept = obj.getString("LOGCAT")
        assertTrue(kept.endsWith("newest-😀-tail"))
        assertTrue(logcat.endsWith(kept))
        assertFalse(kept.startsWith("oldest"))
    }

    @Test
    fun dropsLogcatFieldWhenEvenEmptyValueDoesNotFit() {
        val throwable = RuntimeException("x")
        val base = ReportJson.build(
            id = "00000000-0000-0000-0000-000000000006",
            thread = null,
            throwable = throwable,
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = null,
        )!!
        val limit = utf8Size(base)
        val json = ReportJson.build(
            id = "00000000-0000-0000-0000-000000000006",
            thread = null,
            throwable = throwable,
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = "y".repeat(5000),
            maxBytes = limit,
        )!!
        assertTrue(utf8Size(json) <= limit)
        val obj = JSONObject(json)
        assertFalse(obj.has("LOGCAT"))
        assertEquals(JSONObject(base).getString("STACK_TRACE"), obj.getString("STACK_TRACE"))
    }

    @Test
    fun trimsStackTraceFromEndWhenStillTooBig() {
        val throwable = IllegalStateException("stack trim")
        val full = ReportJson.build(
            id = "00000000-0000-0000-0000-000000000007",
            thread = null,
            throwable = throwable,
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = null,
        )!!
        val fullStack = JSONObject(full).getString("STACK_TRACE")
        val limit = utf8Size(full) - 60
        val json = ReportJson.build(
            id = "00000000-0000-0000-0000-000000000007",
            thread = null,
            throwable = throwable,
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = null,
            maxBytes = limit,
        )!!
        assertTrue(utf8Size(json) <= limit)
        val obj = JSONObject(json)
        val kept = obj.getString("STACK_TRACE")
        assertTrue(kept.length < fullStack.length)
        assertTrue(fullStack.startsWith(kept))
    }

    @Test
    fun capsHugeThreadNameAndKeepsNonEmptyStackWithinLimit() {
        val thread = Thread({}, "x".repeat(100_000))
        val json = ReportJson.build(
            id = "00000000-0000-0000-0000-000000000008",
            thread = thread,
            throwable = IllegalStateException("boom"),
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = null,
        )!!
        assertTrue(utf8Size(json) <= 60000)
        val obj = JSONObject(json)
        assertEquals(200, obj.getString("THREAD_NAME").length)
        assertTrue(obj.getString("STACK_TRACE").isNotEmpty())
    }

    @Test
    fun capsOptionalTextFieldsWithoutSplittingSurrogatePairs() {
        val longValue = "a".repeat(199) + "😀" + "b".repeat(1000)
        val facts = FakeFacts(
            versionName = longValue,
            androidVersion = longValue,
            phoneModel = longValue,
            processName = longValue,
        )
        val thread = Thread({}, longValue)
        val json = ReportJson.build(
            id = "00000000-0000-0000-0000-000000000009",
            thread = thread,
            throwable = RuntimeException("x"),
            crashMillis = crashMillis,
            zone = zone,
            facts = facts,
            logcat = null,
        )!!
        val obj = JSONObject(json)
        for (field in listOf("THREAD_NAME", "PROCESS_NAME", "APP_VERSION_NAME", "ANDROID_VERSION", "PHONE_MODEL")) {
            val value = obj.getString(field)
            assertEquals(199, value.length)
            assertNoLoneSurrogates(value)
        }
    }

    @Test
    fun returnsNullWhenEmptyStackReportExceedsMaxBytes() {
        val json = ReportJson.build(
            id = "00000000-0000-0000-0000-00000000000a",
            thread = Thread({}, "t"),
            throwable = RuntimeException("x"),
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = "some logcat",
            maxBytes = 10,
        )
        assertNull(json)
    }

    @Test
    fun truncationAtManyBoundariesKeepsValidJsonWithinLimit() {
        val message = "é😀漢".repeat(120)
        val throwable = IllegalStateException(message)
        val logcat = "古代😀é\n".repeat(120)
        val thread = Thread({}, "thread-é😀")
        fun build(limit: Int): String? = ReportJson.build(
            id = "00000000-0000-0000-0000-00000000000b",
            thread = thread,
            throwable = throwable,
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = logcat,
            maxBytes = limit,
        )
        val noLogcat = ReportJson.build(
            id = "00000000-0000-0000-0000-00000000000b",
            thread = thread,
            throwable = throwable,
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = null,
        )!!
        val noLogcatSize = utf8Size(noLogcat)
        val withLogcat = ReportJson.build(
            id = "00000000-0000-0000-0000-00000000000b",
            thread = thread,
            throwable = throwable,
            crashMillis = crashMillis,
            zone = zone,
            facts = FakeFacts(),
            logcat = logcat,
        )!!
        val withLogcatSize = utf8Size(withLogcat)
        val limits = (500..(noLogcatSize + 40)) + ((noLogcatSize + 41)..withLogcatSize)
        for (limit in limits) {
            val json = build(limit)
            assertTrue("null at $limit", json != null)
            assertTrue("size at $limit", utf8Size(json!!) <= limit)
            val obj = JSONObject(json)
            assertNoLoneSurrogates(obj.getString("STACK_TRACE"))
            if (obj.has("LOGCAT")) assertNoLoneSurrogates(obj.getString("LOGCAT"))
        }
    }

    private fun assertNoLoneSurrogates(text: String) {
        var index = 0
        while (index < text.length) {
            val character = text[index]
            if (character.isHighSurrogate()) {
                assertTrue("high surrogate at $index", index + 1 < text.length && text[index + 1].isLowSurrogate())
                index += 2
            } else {
                assertFalse("lone low surrogate at $index", character.isLowSurrogate())
                index++
            }
        }
    }
}
