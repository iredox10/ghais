package com.ghais.data.repository

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Records survive retries and long offline sessions without eviction. */
class PlayEventLogTest {

    @BeforeTest
    fun setUp() {
        PlayEventLog.configureStorageForTest(PlayLogTestSettings())
    }

    @AfterTest
    fun tearDown() {
        PlayEventLog.configureStorageForTest(null)
    }

    @Test
    fun offlineEventsSurviveRestartWithOriginalIdsTimesAndAcknowledgements() {
        repeat(250) { PlayEventLog.record("alafasy", it % 114 + 1, 30_000, "alice") }
        val before = PlayEventLog.pendingFor("alice")
        PlayEventLog.reloadForTest()
        assertEquals(before, PlayEventLog.pendingFor("alice"))
        PlayEventLog.acknowledge(before.first().eventId)
        PlayEventLog.reloadForTest()
        assertEquals(before.drop(1), PlayEventLog.pendingFor("alice"))
        assertTrue(PlayEventLog.pendingFor("bob").isEmpty())
    }

    @Test
    fun testRecordThenDrainRoundtripsTheEvent() {
        PlayEventLog.record(reciterSlug = "alafasy", surahId = 1, ms = 1000L, ownerId = "user-1")

        val events = PlayEventLog.drain()

        assertEquals(1, events.size)
        val event = events.single()
        assertEquals("alafasy", event.reciterSlug)
        assertEquals(1, event.surahId)
        assertEquals(1000L, event.ms)
        assertEquals("user-1", event.ownerId)
        assertTrue(event.playedAtMs > 0L)
    }

    @Test
    fun testRecordTrimsTheSlug() {
        PlayEventLog.record(reciterSlug = "  alafasy  ", surahId = 1, ms = 10L)

        assertEquals("alafasy", PlayEventLog.drain().single().reciterSlug)
    }

    @Test
    fun testBlankSlugIsDropped() {
        PlayEventLog.record(reciterSlug = "", surahId = 1, ms = 10L)
        PlayEventLog.record(reciterSlug = "   ", surahId = 1, ms = 10L)

        assertTrue(PlayEventLog.drain().isEmpty())
    }

    @Test
    fun testSurahIdOutsideOneToOneHundredFourteenIsDropped() {
        PlayEventLog.record("alafasy", surahId = 0, ms = 10L)
        PlayEventLog.record("alafasy", surahId = -1, ms = 10L)
        PlayEventLog.record("alafasy", surahId = 115, ms = 10L)

        assertTrue(PlayEventLog.drain().isEmpty())
    }

    @Test
    fun testSurahIdBoundariesAreKept() {
        PlayEventLog.record("alafasy", surahId = 1, ms = 10L)
        PlayEventLog.record("alafasy", surahId = 114, ms = 10L)

        assertEquals(listOf(1, 114), PlayEventLog.drain().map { it.surahId })
    }

    @Test
    fun testNegativeMsIsDroppedButZeroIsKept() {
        PlayEventLog.record("alafasy", surahId = 1, ms = -1L)
        PlayEventLog.record("alafasy", surahId = 1, ms = 0L)

        // `ms` is a position stamp, not a duration: 0 is a real value.
        assertEquals(listOf(0L), PlayEventLog.drain().map { it.ms })
    }

    @Test
    fun testBlankOwnerIdBecomesNull() {
        PlayEventLog.record("alafasy", surahId = 1, ms = 10L, ownerId = "")
        PlayEventLog.record("alafasy", surahId = 1, ms = 10L, ownerId = "   ")
        PlayEventLog.record("alafasy", surahId = 1, ms = 10L)

        val events = PlayEventLog.drain()
        assertEquals(3, events.size)
        assertTrue(events.all { it.ownerId == null })
    }

    @Test
    fun testNullOwnerIdIsPreserved() {
        PlayEventLog.record("alafasy", surahId = 1, ms = 10L, ownerId = "user-1")

        assertEquals("user-1", PlayEventLog.drain().single().ownerId)
    }

    @Test
    fun testDrainEmptiesTheBuffer() {
        PlayEventLog.record("alafasy", surahId = 1, ms = 10L)

        assertEquals(1, PlayEventLog.drain().size)
        assertTrue(
            PlayEventLog.drain().isEmpty(),
            "A second drain must be empty — drains never duplicate",
        )
    }

    @Test
    fun pendingEventsAreBoundToTheirFirstAccountAndAcknowledgedIndividually() {
        PlayEventLog.record("alafasy", 1, 30000, "alice")
        PlayEventLog.record("husary", 2, 30000, "bob")
        PlayEventLog.record("minshawi", 3, 30000)
        val alice = PlayEventLog.pendingFor("alice")
        assertEquals(listOf("alafasy", "minshawi"), alice.map { it.reciterSlug })
        assertEquals(2, alice.map { it.eventId }.distinct().size)
        assertEquals(alice, PlayEventLog.pendingFor("alice"))
        PlayEventLog.acknowledge(alice.first().eventId)
        assertEquals(listOf("minshawi"), PlayEventLog.pendingFor("alice").map { it.reciterSlug })
        assertEquals(listOf("husary"), PlayEventLog.pendingFor("bob").map { it.reciterSlug })
        assertEquals(2, PlayEventLog.pendingCount())
    }

    @Test
    fun testDrainOnAnEmptyBufferReturnsEmpty() {
        assertTrue(PlayEventLog.drain().isEmpty())
    }

    @Test
    fun testDrainPreservesRecordOrder() {
        PlayEventLog.record("alafasy", surahId = 1, ms = 10L)
        PlayEventLog.record("husary", surahId = 2, ms = 20L)
        PlayEventLog.record("minshawi", surahId = 3, ms = 30L)

        assertEquals(
            listOf("alafasy", "husary", "minshawi"),
            PlayEventLog.drain().map { it.reciterSlug },
        )
    }

    @Test
    fun offlineQueueRetainsMoreThanTwoHundredUnconfirmedPlays() {
        for (i in 0 until 250) {
            PlayEventLog.record("alafasy", surahId = (i % 114) + 1, ms = i.toLong())
        }

        val events = PlayEventLog.drain()
        assertEquals(250, events.size)
        assertEquals(
            0L,
            events.first().ms,
            "Offline plays must remain queued until acknowledged",
        )
        assertEquals(249L, events.last().ms)
        assertEquals(250, events.map { it.eventId }.distinct().size)
    }
}

private class PlayLogTestSettings : com.russhwolf.settings.Settings {
    private val values = mutableMapOf<String, Any?>()

    override val keys: Set<String> get() = values.keys
    override val size: Int get() = values.size

    override fun clear() {
        values.clear()
    }

    override fun remove(key: String) {
        values.remove(key)
    }

    override fun hasKey(key: String): Boolean = values.containsKey(key)

    override fun putInt(key: String, value: Int) {
        values[key] = value
    }

    override fun getInt(key: String, defaultValue: Int): Int = values[key] as? Int ?: defaultValue
    override fun getIntOrNull(key: String): Int? = values[key] as? Int

    override fun putLong(key: String, value: Long) {
        values[key] = value
    }

    override fun getLong(key: String, defaultValue: Long): Long = values[key] as? Long ?: defaultValue
    override fun getLongOrNull(key: String): Long? = values[key] as? Long

    override fun putString(key: String, value: String) {
        values[key] = value
    }

    override fun getString(key: String, defaultValue: String): String =
        values[key] as? String ?: defaultValue

    override fun getStringOrNull(key: String): String? = values[key] as? String

    override fun putFloat(key: String, value: Float) {
        values[key] = value
    }

    override fun getFloat(key: String, defaultValue: Float): Float = values[key] as? Float ?: defaultValue
    override fun getFloatOrNull(key: String): Float? = values[key] as? Float

    override fun putDouble(key: String, value: Double) {
        values[key] = value
    }

    override fun getDouble(key: String, defaultValue: Double): Double =
        values[key] as? Double ?: defaultValue

    override fun getDoubleOrNull(key: String): Double? = values[key] as? Double

    override fun putBoolean(key: String, value: Boolean) {
        values[key] = value
    }

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        values[key] as? Boolean ?: defaultValue

    override fun getBooleanOrNull(key: String): Boolean? = values[key] as? Boolean
}
