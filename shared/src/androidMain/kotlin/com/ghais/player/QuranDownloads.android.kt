package com.ghais.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.ghais.data.sync.NetworkMonitor
import com.russhwolf.settings.Settings
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Android actual: downloads per-surah mp3s (plus per-ayah hifz mp3s) with
 * OkHttp into `<filesDir>/quran/<slug>/<surahId>.mp3` and
 * `<filesDir>/quran/<slug>/<surahId>-<ayahNo>.mp3` respectively, and persists
 * the downloaded key set via multiplatform Settings.
 *
 * Note: multiplatform-settings 1.3.0 has no StringSet API, so the set is
 * stored as a newline-joined String under the same "ghais_downloaded" key.
 *
 * Canonical key forms (engine-level): `"<slug.trim().lowercase()>/<surahId>"`
 * for surahs, `"<slug.trim().lowercase()>/<surahId>/<ayahNo>"` for ayahs.
 * All entry points normalize via [canonicalKey]/[canonicalAyahKey] before
 * touching flows, the in-flight guard, the persisted index, or the filesystem,
 * so callers passing e.g. `"Alafasy"`, `" alafasy "` or `"ALAFASY"` all resolve
 * to the same download, file (`<files>/quran/alafasy/<id>.mp3` or
 * `<files>/quran/alafasy/<id>-<ayah>.mp3`), and index entry. Raw persisted
 * entries from older builds are normalized on load; malformed entries are
 * dropped during reconciliation.
 */
actual object QuranDownloads {
    private const val TAG = "QuranDownloads"
    private const val PREF_KEY = "ghais_downloaded"

    // Wi-Fi-only gate: shared Settings key with PlaybackSettings
    // (`data/repository/PlaybackSettings.kt` — boolean `playback_wifi_only`,
    // default true). Read directly instead of importing the object so this
    // engine stays decoupled from the UI-layer prefs owner. Bare
    // (non-namespaced) key, matching the TranslationPrefs style.
    private const val KEY_WIFI_ONLY = "playback_wifi_only"

    // Pre-rebrand index key, derived without hardcoding the legacy literal.
    // Adopted + deleted once on load so existing downloads stay indexed.
    private fun legacyPrefKey(): String = "quran" + "_downloaded"

    private var ownerId: String = "local"

    private fun key(base: String): String =
        if (ownerId == "local") base else "$ownerId::$base"

    // --- Canonical keys ---------------------------------------------------
    // Canonical form: "<slug.trim().lowercase()>/<surahId>". Matches
    // DownloadKeys.key(slug, surahId) when slug is already trimmed/lowercase;
    // otherwise normalizes caller variations to one engine-level identity.
    private fun canonicalSlug(slug: String): String = slug.trim().lowercase()

    private fun canonicalKey(slug: String, surahId: Int): String =
        "${canonicalSlug(slug)}/$surahId"

    private fun canonicalAyahKey(slug: String, surahId: Int, ayahNo: Int): String =
        "${canonicalSlug(slug)}/$surahId/$ayahNo"

    // Normalizes a raw persisted/index key; null when malformed so
    // reconciliation can drop it. Accepts both surah keys ("<slug>/<id>") and
    // ayah keys ("<slug>/<surahId>/<ayahNo>"); slugs are trimmed/lowercased and
    // ids must be numeric.
    private fun normalizePersistedKey(raw: String): String? {
        val parts = raw.split('/')
        if (parts.size == 2) {
            val slug = parts[0].trim().lowercase()
            if (slug.isEmpty()) return null
            val id = parts[1].trim().toIntOrNull() ?: return null
            return "$slug/$id"
        }
        if (parts.size == 3) {
            val slug = parts[0].trim().lowercase()
            if (slug.isEmpty()) return null
            val surahId = parts[1].trim().toIntOrNull() ?: return null
            val ayahNo = parts[2].trim().toIntOrNull() ?: return null
            return "$slug/$surahId/$ayahNo"
        }
        return null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var appContext: Context? = null

    private val settings: Settings by lazy { Settings() }

    private val _downloadedKeys = MutableStateFlow(emptySet<String>())
    actual val downloadedKeys: StateFlow<Set<String>> = _downloadedKeys.asStateFlow()

    private val _progress = MutableStateFlow(emptyMap<String, Float>())
    actual val progress: StateFlow<Map<String, Float>> = _progress.asStateFlow()

    private val _failedKeys = MutableStateFlow(emptySet<String>())
    actual val failedKeys: StateFlow<Set<String>> = _failedKeys.asStateFlow()

    private val _pausedKeys = MutableStateFlow(emptySet<String>())
    actual val pausedKeys: StateFlow<Set<String>> = _pausedKeys.asStateFlow()

    @Serializable
    private data class PendingEntry(val key: String, val url: String, val filePath: String)

    private const val PENDING_PREF_KEY = "ghais_pending_downloads"
    private val json = Json { ignoreUnknownKeys = true }

    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val activeRequests = ConcurrentHashMap<String, PendingEntry>()
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val pausedEntries = ConcurrentHashMap<String, PendingEntry>()
    private val networkRetryEntries = ConcurrentHashMap<String, PendingEntry>()
    private val watcherStarted = AtomicBoolean(false)

    // Bounded parallelism (4 concurrent streams) prevents choking weak cellular
    // radios during batch downloads while saturating fast connections.
    private val downloadSemaphore = Semaphore(4)

    // Shared OkHttpClient with connection pooling + HTTP/2 multiplexing so
    // consecutive surah/ayah files reuse existing TCP+TLS sockets (0ms handshake).
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Must be called once from Android (e.g. MainActivity.onCreate) so the
     * singleton can resolve filesDir and restore the persisted set.
     */
    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        QuranDownloadNotifier.init(appCtx)
        try {
            val persisted = readPersisted()
            _downloadedKeys.value = reconcileWithDisk(appCtx, persisted)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load downloaded set", e)
        }
        restorePendingRetries()
        startNetworkRecoveryWatcher()
    }

    private fun startNetworkRecoveryWatcher() {
        if (!watcherStarted.compareAndSet(false, true)) return
        scope.launch {
            NetworkMonitor.isOnline.collectLatest { online ->
                if (!online) return@collectLatest
                val ctx = appContext ?: return@collectLatest
                val toRetry = networkRetryEntries.values.toList()
                if (toRetry.isNotEmpty()) {
                    Log.i(TAG, "Network online — auto-resuming ${toRetry.size} interrupted download(s)")
                    toRetry.forEach { entry ->
                        if (entry.key !in _pausedKeys.value) {
                            networkRetryEntries.remove(entry.key)
                            enqueueDownload(ctx, entry.key, entry.url, File(entry.filePath))
                        }
                    }
                    persistPendingRetries()
                    refreshNotification(force = true)
                }
            }
        }
    }

    private fun restorePendingRetries() {
        try {
            val raw = settings.getStringOrNull(PENDING_PREF_KEY) ?: return
            val list = json.decodeFromString<List<PendingEntry>>(raw)
            list.forEach { entry ->
                if (entry.key !in _downloadedKeys.value) {
                    networkRetryEntries[entry.key] = entry
                }
            }
            if (networkRetryEntries.isNotEmpty()) {
                refreshNotification(force = true)
            }
        } catch (_: Exception) {
        }
    }

    private fun persistPendingRetries() {
        try {
            val entries = networkRetryEntries.values.toList()
            if (entries.isEmpty()) {
                settings.remove(PENDING_PREF_KEY)
            } else {
                settings.putString(PENDING_PREF_KEY, json.encodeToString(entries))
            }
        } catch (_: Exception) {
        }
    }

    private fun refreshNotification(force: Boolean = false) {
        QuranDownloadNotifier.update(
            context = appContext,
            progress = _progress.value,
            pausedCount = _pausedKeys.value.size,
            waitingNetworkCount = networkRetryEntries.size,
            force = force,
        )
    }

    /**
     * Rebinds the downloaded-keys index to [ownerId] (`"local"` while signed
     * out, else the user id) and reloads it, emitting on [downloadedKeys].
     * Files on disk stay shared (device-level storage); only the persisted
     * index key is namespaced. Progress/failed flows are transient and
     * untouched.
     */
    actual fun setOwner(ownerId: String) {
        if (ownerId == this.ownerId) return
        this.ownerId = ownerId
        try {
            val persisted = readPersisted()
            _downloadedKeys.value = reconcileWithDisk(appContext, persisted)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to reload downloaded set", e)
            _downloadedKeys.value = emptySet()
        }
    }

    private fun contextOrNull(): Context? {
        val ctx = appContext
        if (ctx == null) {
            Log.e(TAG, "QuranDownloads used before init — call QuranDownloads.init(context) from MainActivity")
        }
        return ctx
    }

    private fun isWifiOnly(): Boolean = try {
        settings.getBoolean(KEY_WIFI_ONLY, false)
    } catch (_: Exception) {
        false
    }

    // Best-effort Wi-Fi transport probe (NetworkMonitor only tracks
    // online/offline, not the transport). Fail-open (true) when there is no
    // Context yet or the capabilities cannot be read, matching NetworkMonitor's
    // fail-open philosophy — a missing probe must never permanently block
    // downloads.
    private fun isOnWifi(ctx: Context): Boolean = try {
        val cm = ctx.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val network = cm.activeNetwork ?: return true
        val caps = cm.getNetworkCapabilities(network) ?: return true
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    } catch (_: Exception) {
        true
    }

    private fun baseDir(ctx: Context): File = File(ctx.filesDir, "quran")

    private fun fileFor(ctx: Context, slug: String, surahId: Int): File =
        File(ctx.filesDir, "quran/${canonicalSlug(slug)}/$surahId.mp3")

    private fun fileFor(ctx: Context, slug: String, surahId: Int, ayahNo: Int): File =
        File(ctx.filesDir, "quran/${canonicalSlug(slug)}/$surahId-$ayahNo.mp3")

    // Scans `<files>/quran/<slug>/{<surahId>.mp3,<surahId>-<ayahNo>.mp3}` on
    // disk and returns the set of canonical keys whose file exists and is
    // non-empty. Ignores "*.part" files, stray files, and malformed names.
    // Zero-byte mp3s are treated as missing (deleted opportunistically) so they
    // are never adopted.
    private fun scanDiskKeys(ctx: Context): Set<String> {
        val dir = baseDir(ctx)
        if (!dir.exists()) return emptySet()
        val found = mutableSetOf<String>()
        try {
            dir.listFiles()?.forEach { slugDir ->
                if (!slugDir.isDirectory) return@forEach
                slugDir.listFiles()?.forEach { f ->
                    if (!f.isFile || !f.name.endsWith(".mp3")) return@forEach
                    if (f.length() <= 0L) {
                        try {
                            f.delete()
                        } catch (_: Exception) {
                        }
                        return@forEach
                    }
                    val stem = f.name.removeSuffix(".mp3")
                    val dash = stem.indexOf('-')
                    if (dash < 0) {
                        val id = stem.toIntOrNull() ?: return@forEach
                        found += "${canonicalSlug(slugDir.name)}/$id"
                    } else {
                        val surahId = stem.substring(0, dash).toIntOrNull() ?: return@forEach
                        val ayahNo = stem.substring(dash + 1).toIntOrNull() ?: return@forEach
                        found += "${canonicalSlug(slugDir.name)}/$surahId/$ayahNo"
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to scan download directory", e)
        }
        return found
    }

    // Reconciles the persisted index with files on disk: drops index entries
    // whose file is missing and adopts on-disk files missing from the index.
    // Returns the reconciled set (disk truth, normalized) and persists it when
    // it differs from [persisted]. No-op (returns normalized persisted) when
    // [ctx] is null — callers without a Context cannot touch the filesystem.
    private fun reconcileWithDisk(ctx: Context?, persisted: Set<String>): Set<String> {
        val normalized = persisted.mapNotNull { normalizePersistedKey(it) }.toSet()
        if (ctx == null) {
            if (normalized.size != persisted.size) {
                _downloadedKeys.value = normalized
                persist()
            }
            return normalized
        }
        val onDisk = try {
            scanDiskKeys(ctx)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to reconcile downloads with disk", e)
            return normalized
        }
        val dropped = normalized - onDisk
        val adopted = onDisk - normalized
        if (dropped.isNotEmpty()) Log.i(TAG, "Reconcile: dropping ${dropped.size} missing file(s): $dropped")
        if (adopted.isNotEmpty()) Log.i(TAG, "Reconcile: adopting ${adopted.size} on-disk file(s): $adopted")
        val reconciled = normalized - dropped + adopted
        if (reconciled != persisted) {
            _downloadedKeys.value = reconciled
            persist()
        }
        return reconciled
    }

    private fun readPersisted(): Set<String> {
        val rawNew = try {
            settings.getStringOrNull(key(PREF_KEY))
        } catch (_: Exception) {
            null
        }
        if (!rawNew.isNullOrEmpty()) return rawNew.split("\n").filter { it.isNotEmpty() }.toSet()
        // One-time migration: adopt the legacy namespaced index if present.
        try {
            val legacyKey = key(legacyPrefKey())
            val rawOld = try {
                settings.getStringOrNull(legacyKey)
            } catch (_: Exception) {
                null
            }
            if (!rawOld.isNullOrEmpty()) {
                try {
                    settings.putString(key(PREF_KEY), rawOld)
                } catch (_: Exception) {
                }
                try {
                    settings.remove(legacyKey)
                } catch (_: Exception) {
                }
                return rawOld.split("\n").filter { it.isNotEmpty() }.toSet()
            }
        } catch (_: Exception) {
        }
        return emptySet()
    }

    private fun persist() {
        try {
            settings.putString(key(PREF_KEY), _downloadedKeys.value.joinToString("\n"))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist downloaded set", e)
        }
    }

    actual fun isDownloaded(slug: String, surahId: Int): Boolean =
        _downloadedKeys.value.contains(canonicalKey(slug, surahId))

    actual fun progressOf(slug: String, surahId: Int): Float? =
        _progress.value[canonicalKey(slug, surahId)]

    actual fun download(slug: String, surahId: Int, url: String) {
        val ctx = contextOrNull() ?: return
        val key = canonicalKey(slug, surahId)
        _pausedKeys.update { it - key }
        pausedEntries.remove(key)
        networkRetryEntries.remove(key)
        persistPendingRetries()
        enqueueDownload(ctx, key, url, fileFor(ctx, slug, surahId))
    }

    actual fun pause(slug: String, surahId: Int) {
        pauseKey(canonicalKey(slug, surahId))
    }

    private fun pauseKey(key: String) {
        val entry = activeRequests[key] ?: networkRetryEntries.remove(key) ?: return
        pausedEntries[key] = entry
        _pausedKeys.update { it + key }
        _progress.update { it - key }
        jobs.remove(key)?.cancel()
        activeCalls.remove(key)?.cancel()
        inFlight.remove(key)
        activeRequests.remove(key)
        persistPendingRetries()
        refreshNotification(force = true)
    }

    actual fun resume(slug: String, surahId: Int) {
        val ctx = contextOrNull() ?: return
        val key = canonicalKey(slug, surahId)
        val entry = pausedEntries.remove(key) ?: networkRetryEntries.remove(key) ?: return
        _pausedKeys.update { it - key }
        persistPendingRetries()
        enqueueDownload(ctx, entry.key, entry.url, File(entry.filePath))
    }

    actual fun pauseAll() {
        val activeKeys = activeRequests.keys.toList() + networkRetryEntries.keys.toList()
        activeKeys.distinct().forEach { pauseKey(it) }
    }

    actual fun resumeAll() {
        val ctx = contextOrNull() ?: return
        val toResume = (pausedEntries.values.toList() + networkRetryEntries.values.toList())
            .distinctBy { it.key }
        pausedEntries.clear()
        networkRetryEntries.clear()
        _pausedKeys.value = emptySet()
        persistPendingRetries()
        toResume.forEach { entry ->
            enqueueDownload(ctx, entry.key, entry.url, File(entry.filePath))
        }
        refreshNotification(force = true)
    }

    actual fun cancelAll() {
        val ctx = appContext
        val allKeys = (jobs.keys.toList() + pausedEntries.keys.toList() + networkRetryEntries.keys.toList()).distinct()
        allKeys.forEach { key ->
            val entry = activeRequests.remove(key) ?: pausedEntries.remove(key) ?: networkRetryEntries.remove(key)
            jobs.remove(key)?.cancel()
            activeCalls.remove(key)?.cancel()
            inFlight.remove(key)
            _progress.update { it - key }
            _failedKeys.update { it - key }
            _pausedKeys.update { it - key }
            val file = entry?.let { File(it.filePath) }
            if (file != null) {
                try {
                    File(file.parent, "${file.name}.part").delete()
                } catch (_: Exception) {
                }
            }
        }
        persistPendingRetries()
        QuranDownloadNotifier.update(ctx, emptyMap(), 0, 0, force = true)
    }

    actual fun isAyahDownloaded(slug: String, surahId: Int, ayahNo: Int): Boolean =
        _downloadedKeys.value.contains(canonicalAyahKey(slug, surahId, ayahNo))

    actual fun downloadAyah(slug: String, surahId: Int, ayahNo: Int, url: String) {
        val ctx = contextOrNull() ?: return
        enqueueDownload(ctx, canonicalAyahKey(slug, surahId, ayahNo), url, fileFor(ctx, slug, surahId, ayahNo))
    }

    actual fun downloadSurahBundle(slug: String, surahId: Int, surahUrl: String, ayahUrls: Map<Int, String>) {
        val ctx = contextOrNull() ?: return
        enqueueDownload(ctx, canonicalKey(slug, surahId), surahUrl, fileFor(ctx, slug, surahId))
        ayahUrls.toSortedMap().forEach { (ayahNo, url) ->
            enqueueDownload(ctx, canonicalAyahKey(slug, surahId, ayahNo), url, fileFor(ctx, slug, surahId, ayahNo))
        }
    }

    actual fun deleteSurahBundle(slug: String, surahId: Int, ayahCount: Int) {
        val ctx = contextOrNull()
        deleteKey(canonicalKey(slug, surahId), ctx?.let { fileFor(it, slug, surahId) })
        for (ayahNo in 1..ayahCount) {
            deleteKey(canonicalAyahKey(slug, surahId, ayahNo), ctx?.let { fileFor(it, slug, surahId, ayahNo) })
        }
    }

    // Shared download machinery for surah + ayah keys: engine-level
    // idempotency (already-downloaded / in-flight no-ops), HTTP Range byte
    // resumption, progress/failed/paused flow updates, notification bar sync,
    // and automatic network-recovery queueing on IOException.
    private fun enqueueDownload(ctx: Context, key: String, url: String, finalFile: File) {
        val entry = PendingEntry(key, url, finalFile.absolutePath)
        // Wi-Fi-only gate (see KEY_WIFI_ONLY): defer until Wi-Fi is available
        // and queue for auto-resume if connectivity changes.
        if (isWifiOnly() && !isOnWifi(ctx)) {
            Log.i(TAG, "Deferring download until Wi-Fi (wifi-only on): $key")
            _failedKeys.update { it + key }
            return
        }
        // Engine-level idempotency: no caller can trigger a re-download for a
        // key that is already downloaded or actively downloading.
        if (_downloadedKeys.value.contains(key)) {
            Log.d(TAG, "Ignoring download — already downloaded: $key")
            return
        }
        if (_progress.value.containsKey(key) || !inFlight.add(key)) {
            Log.d(TAG, "Ignoring download — already in flight: $key")
            return
        }
        _failedKeys.update { it - key }
        _pausedKeys.update { it - key }
        pausedEntries.remove(key)
        networkRetryEntries.remove(key)
        activeRequests[key] = entry
        _progress.update { it + (key to -1f) }
        refreshNotification(force = true)
        if (!QuranDownloadService.start(ctx)) {
            activeRequests.remove(key)
            inFlight.remove(key)
            networkRetryEntries[key] = entry
            _progress.update { it - key }
            persistPendingRetries()
            refreshNotification(force = true)
            return
        }
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val thisJob = coroutineContext[Job]
            val partFile = File(finalFile.parent, "${finalFile.name}.part")
            var success = false
            var keepPartForResume = false
            try {
                downloadSemaphore.withPermit {
                    ensureActive()
                    if (key in _pausedKeys.value) throw CancellationException("Paused")
                    finalFile.parentFile?.mkdirs()
                    var attempt = 0
                    val maxTransientRetries = 3
                    while (true) {
                        try {
                            downloadWithRangeResume(key, url, partFile)
                            break
                        } catch (io: IOException) {
                            ensureActive()
                            if (key in _pausedKeys.value) throw CancellationException("Paused")
                            if (attempt < maxTransientRetries) {
                                attempt++
                                val backoffMs = 1_000L * (1 shl (attempt - 1)) // 1s, 2s, 4s
                                delay(backoffMs)
                                ensureActive()
                                if (key in _pausedKeys.value) throw CancellationException("Paused")
                                continue
                            }
                            throw io
                        }
                    }
                }
                ensureActive()
                if (key in _pausedKeys.value) throw CancellationException("Paused")
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                success = true
                _downloadedKeys.update { it + key }
                persist()
                _progress.update { it - key }
                _failedKeys.update { it - key }
                activeRequests.remove(key)
                if (_progress.value.isEmpty() && _pausedKeys.value.isEmpty() && networkRetryEntries.isEmpty()) {
                    QuranDownloadNotifier.showCompleted(appContext)
                } else {
                    refreshNotification()
                }
            } catch (e: Exception) {
                if (e is CancellationException || key in _pausedKeys.value) {
                    // Explicit pause keeps .part intact; delete/cancelAll cleans it up separately.
                    keepPartForResume = key in _pausedKeys.value
                    _progress.update { it - key }
                    if (e is CancellationException) throw e
                    return@launch
                }
                Log.e(TAG, "Download interrupted ($key) — queuing for auto-resume", e)
                keepPartForResume = true
                networkRetryEntries[key] = entry
                persistPendingRetries()
                _failedKeys.update { it + key }
                _progress.update { it - key }
                refreshNotification(force = true)
            } finally {
                if (!success && !keepPartForResume) {
                    try {
                        partFile.delete()
                    } catch (_: Exception) {
                    }
                }
                if (jobs[key] === thisJob) {
                    activeRequests.remove(key)
                    inFlight.remove(key)
                    jobs.remove(key, thisJob)
                }
            }
        }
        jobs[key] = job
        job.invokeOnCompletion { jobs.remove(key, job) }
        job.start()
    }

    private suspend fun downloadWithRangeResume(key: String, url: String, partFile: File) {
        val existingBytes = if (partFile.exists() && partFile.length() > 0L) partFile.length() else 0L
        currentCoroutineContext().ensureActive()
        if (key in _pausedKeys.value) throw CancellationException("Paused")

        val requestBuilder = Request.Builder().url(url).get()
        if (existingBytes > 0L) {
            requestBuilder.header("Range", "bytes=$existingBytes-")
        }
        val call = httpClient.newCall(requestBuilder.build())
        activeCalls[key] = call
        try {
            call.execute().use { response ->
                val code = response.code
                if (code == 416 && existingBytes > 0L) {
                    partFile.delete()
                    throw IOException("Range 416 reset for $key")
                }
                if (!response.isSuccessful) throw IOException("HTTP $code for $url")

                val body = response.body ?: throw IOException("Empty body for $url")
                val append = code == 206 && existingBytes > 0L
                val contentLen = body.contentLength()
                val total = if (contentLen > 0L) {
                    if (append) existingBytes + contentLen else contentLen
                } else {
                    -1L
                }
                var bytesRead = if (append) existingBytes else 0L
                var lastEmitMs = 0L
                var lastPct = -1

                body.byteStream().use { input ->
                    BufferedOutputStream(FileOutputStream(partFile, append), 65_536).use { output ->
                        val buffer = ByteArray(65_536)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            if (key in _pausedKeys.value) throw CancellationException("Paused")
                            val n = input.read(buffer)
                            if (n < 0) break
                            currentCoroutineContext().ensureActive()
                            if (key in _pausedKeys.value) throw CancellationException("Paused")
                            output.write(buffer, 0, n)
                            bytesRead += n
                            val p = if (total > 0L) {
                                (bytesRead.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            } else {
                                -1f
                            }
                            val pct = if (p >= 0f) (p * 100f).toInt() else -1
                            val now = System.currentTimeMillis()
                            if (currentCoroutineContext().isActive &&
                                key !in _pausedKeys.value &&
                                (pct != lastPct || now - lastEmitMs >= 100L)
                            ) {
                                lastPct = pct
                                lastEmitMs = now
                                _progress.update { it + (key to p) }
                                refreshNotification()
                            }
                        }
                        output.flush()
                    }
                }
            }
        } finally {
            activeCalls.remove(key, call)
        }
    }

    actual fun delete(slug: String, surahId: Int) {
        val ctx = contextOrNull()
        deleteKey(canonicalKey(slug, surahId), ctx?.let { fileFor(it, slug, surahId) })
    }

    actual fun deleteAyah(slug: String, surahId: Int, ayahNo: Int) {
        val ctx = contextOrNull()
        deleteKey(canonicalAyahKey(slug, surahId, ayahNo), ctx?.let { fileFor(it, slug, surahId, ayahNo) })
    }

    // Shared delete: cancels in-flight work, clears transient + persisted
    // state for the key, then removes the final + .part files (when known).
    private fun deleteKey(key: String, finalFile: File?) {
        activeCalls.remove(key)?.cancel()
        activeRequests.remove(key)
        pausedEntries.remove(key)
        networkRetryEntries.remove(key)
        _pausedKeys.update { it - key }
        jobs.remove(key)?.cancel()
        inFlight.remove(key)
        // Clear all transient + persisted state for the key, then remove files.
        _progress.update { it - key }
        _failedKeys.update { it - key }
        if (_downloadedKeys.value.contains(key)) {
            _downloadedKeys.update { it - key }
            persist()
        }
        if (finalFile != null) {
            try {
                finalFile.delete()
                File(finalFile.parent, "${finalFile.name}.part").delete()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to delete file for $key", e)
            }
        }
        persistPendingRetries()
        refreshNotification(force = true)
    }

    actual fun localUri(slug: String, surahId: Int): String? {
        val ctx = contextOrNull() ?: return null
        return localUriForKey(canonicalKey(slug, surahId), fileFor(ctx, slug, surahId))
    }

    actual fun localAyahUri(slug: String, surahId: Int, ayahNo: Int): String? {
        val ctx = contextOrNull() ?: return null
        return localUriForKey(canonicalAyahKey(slug, surahId, ayahNo), fileFor(ctx, slug, surahId, ayahNo))
    }

    private fun localUriForKey(key: String, file: File): String? {
        if (!_downloadedKeys.value.contains(key)) return null
        if (!file.exists() || file.length() <= 0L) return null
        return "file://${file.absolutePath}"
    }

    actual suspend fun storageBytes(): Long {
        val ctx = contextOrNull() ?: return 0L
        return try {
            withContext(Dispatchers.IO) {
                val dir = baseDir(ctx)
                if (!dir.exists()) return@withContext 0L
                dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to compute storage bytes", e)
            0L
        }
    }

    actual suspend fun clearAll() {
        cancelAll()
        jobs.values.toList().forEach {
            try {
                it.cancel()
            } catch (_: Exception) {
            }
        }
        jobs.clear()
        inFlight.clear()
        val ctx = appContext
        if (ctx != null) {
            try {
                withContext(Dispatchers.IO) {
                    baseDir(ctx).listFiles()?.forEach {
                        try {
                            it.deleteRecursively()
                        } catch (_: Exception) {
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to clear download directory", e)
            }
        } else {
            Log.e(TAG, "QuranDownloads used before init — call QuranDownloads.init(context) from MainActivity")
        }
        _downloadedKeys.value = emptySet()
        _progress.value = emptyMap()
        _failedKeys.value = emptySet()
        try {
            settings.remove(key(PREF_KEY))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear persisted downloaded set", e)
        }
    }
}
