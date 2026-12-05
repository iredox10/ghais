package com.ghais.data.repository

import com.russhwolf.settings.Settings
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.random.Random

/**
 * PlayEventLog: buffer of qualifying surah plays for the Appwrite
 * `play_events` collection.
 *
 * [UserUsageRepository.maybeCountSurahPlay] records here at the exact site
 * where `surahPlays` increments on the completion-or-30s rule, so every
 * buffered event is a play the local chart already counted — the buffer never
 * invents one. [com.ghais.data.sync.SyncEngine.uploadPlayEvents] removes each
 * event only after its create is confirmed.
 *
 * A platform lock serializes record/acknowledge without dropping plays on
 * contention. Unconfirmed events are never evicted when listening offline.
 *
 * The buffer is persisted to Settings on every mutation and restored on first
 * access, so events recorded offline survive a process kill and still upload
 * on the next launch's reconnect pass.
 */
object PlayEventLog {
    @Serializable
    data class PlayEvent(
        val reciterSlug: String,
        val surahId: Int,
        val ms: Long,
        /** Signing-in account at record time, null while signed out. */
        val ownerId: String? = null,
        val playedAtMs: Long = Clock.System.now().toEpochMilliseconds(),
        /** Stable document ID makes retries after a lost response idempotent. */
        val eventId: String = newEventId()
    )

    private fun newEventId(): String = Random.nextBytes(10).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    private const val STORE_KEY = "ghais_play_events_v1"
    // Persist timestamps/IDs even when their dynamic defaults happen to match.
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val defaultSettings: Settings by lazy { Settings() }
    private var injectedSettings: Settings? = null
    private val settings: Settings get() = injectedSettings ?: defaultSettings

    internal fun configureStorageForTest(storage: Settings?) {
        lock.withLock {
            injectedSettings = storage
            buffer = emptyList()
            restored = false
        }
    }

    internal fun reloadForTest() {
        lock.withLock { buffer = emptyList(); restored = false }
    }

    private val lock = PlayEventLock()
    private var buffer: List<PlayEvent> = emptyList()
    private var restored = false

    /** Restores the persisted buffer once, on first use. Never throws. */
    private fun ensureRestored() {
        if (restored) return
        restored = true
        try {
            val raw = settings.getString(STORE_KEY, "")
            if (raw.isBlank()) return
            buffer = json.decodeFromString<List<PlayEvent>>(raw)
        } catch (_: Exception) {
        }
    }

    private fun persistLocked() {
        try {
            settings.putString(STORE_KEY, json.encodeToString(buffer))
        } catch (_: Exception) {
        }
    }

    fun record(reciterSlug: String, surahId: Int, ms: Long, ownerId: String? = null) {
        try {
            val slug = reciterSlug.trim()
            if (slug.isEmpty() || surahId !in 1..114 || ms < 0L) return
            val event = PlayEvent(
                reciterSlug = slug,
                surahId = surahId,
                ms = ms,
                ownerId = ownerId?.takeIf { it.isNotBlank() }
            )
            lock.withLock {
                ensureRestored()
                buffer = (buffer + event)
                persistLocked()
            }
        } catch (_: Exception) {
        }
    }

    fun drain(): List<PlayEvent> = try {
        lock.withLock {
            ensureRestored()
            val out = buffer
            buffer = emptyList()
            persistLocked()
            out
        }
    } catch (_: Exception) {
        emptyList()
    }

    /** Snapshot eligible events without removing them; bind anonymous plays once. */
    fun pendingFor(ownerId: String): List<PlayEvent> = try {
        if (ownerId.isBlank()) return emptyList()
        lock.withLock {
            ensureRestored()
            buffer = buffer.map { if (it.ownerId == null) it.copy(ownerId = ownerId) else it }
            // Also persists IDs generated while restoring pre-ID events.
            persistLocked()
            buffer.filter { it.ownerId == ownerId }
        }
    } catch (_: Exception) { emptyList() }

    /** Remove an event only after the server has confirmed it. */
    fun acknowledge(eventId: String) {
        lock.withLock {
            ensureRestored()
            buffer = buffer.filterNot { it.eventId == eventId }
            persistLocked()
        }
    }

    /** Buffered event count (restores first). For tests/diagnostics. Never throws. */
    fun pendingCount(): Int = try {
        lock.withLock {
            ensureRestored()
            buffer.size
        }
    } catch (_: Exception) {
        -1
    }
}
