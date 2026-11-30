package com.ghais.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.ghais.data.repository.FavoritesStore
import com.ghais.domain.model.RepeatMode
import com.ghais.domain.model.isFullSurah
import com.ghais.player.AmbientVideoArt
import com.ghais.player.AudioEngine
import com.ghais.player.PlaybackResumeStore
import com.ghais.player.PlayerBridge
import com.ghais.player.SleepTimer
import com.ghais.ui.screens.reciters.resolveReciterPhoto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground playback service for background Quran audio (task_0002).
 *
 * Single-ExoPlayer rule: reuse PlayerBridge.playerOrNull() when present,
 * else create + PlayerBridge.attachPlayer(). AudioEngine stays the single
 * source of truth for queue/track state; the service mirrors metadata into
 * the MediaSession for lockscreen / notification / BT controls.
 *
 * Media3 posts the MediaStyle notification automatically (channel
 * `quran_playback`, play/pause/next/prev/seek). Explicit ACTION_* intents
 * are handled in onStartCommand for compat direct starts.
 */
@OptIn(UnstableApi::class)
class QuranPlaybackService : MediaSessionService() {

    companion object {
        const val CHANNEL_ID = "quran_playback"
        private const val PLACEHOLDER_NOTIFICATION_ID = 1001

        const val ACTION_TOGGLE = "com.ghais.android.action.TOGGLE"
        const val ACTION_PLAY = "com.ghais.android.action.PLAY"
        const val ACTION_PAUSE = "com.ghais.android.action.PAUSE"
        const val ACTION_NEXT = "com.ghais.android.action.NEXT"
        const val ACTION_PREV = "com.ghais.android.action.PREV"
        const val ACTION_SEEK_FORWARD = "com.ghais.android.action.SEEK_FORWARD"
        const val ACTION_SEEK_BACK = "com.ghais.android.action.SEEK_BACK"
        const val ACTION_PLAY_SCHEDULE = "com.ghais.android.action.PLAY_SCHEDULE"
        const val ACTION_QUIT = "com.ghais.android.action.QUIT"
        const val EXTRA_SCHEDULE_ID = "schedule_id"
        const val EXTRA_FORCE_PLAY = "force_play"

        /** Custom session commands rendered as notification custom-layout buttons. */
        const val CUSTOM_FAVORITE_TOGGLE = "FAVORITE_TOGGLE"
        const val CUSTOM_REPEAT_CYCLE = "REPEAT_CYCLE"
        const val CUSTOM_QUIT = "QUIT_PLAYBACK"

        private const val SEEK_STEP_MS = 10_000L

        fun start(context: android.content.Context) {
            val intent = Intent(context, QuranPlaybackService::class.java)
            try {
                androidx.core.content.ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
                try { context.startService(intent) } catch (_: Exception) { }
            }
        }

        /**
         * Scheduled-playback entry point: same FGS start path as [start],
         * carrying the schedule id so onStartCommand can dispatch it after
         * the placeholder promotion. Never throws.
         */
        fun startWithSchedule(context: android.content.Context, scheduleId: String) {
            val intent = Intent(context, QuranPlaybackService::class.java)
                .setAction(ACTION_PLAY_SCHEDULE)
                .putExtra(EXTRA_SCHEDULE_ID, scheduleId)
            try {
                androidx.core.content.ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
                try { context.startService(intent) } catch (_: Exception) { }
            }
        }

        fun displayTitle(surahNameEn: String, ayahNo: Int = 0, isFullSurah: Boolean = true): String {
            val name = surahNameEn.trim()
            if (name.isBlank()) return "Ghaith"
            // Must match AudioEngine.trackDisplayTitle exactly: updateMetadata()
            // early-returns on equal titles, and any replaceMediaItem call made
            // while buffering resets the timeline (wipes resume seeks).
            return if (ayahNo <= 0 || isFullSurah) {
                name
            } else {
                "$name - Ayah $ayahNo"
            }
        }

        /**
         * Repeat cycle used by the shade REPEAT_CYCLE button.
         * Inlined here (OFF->SURAH->QUEUE->OFF) because shared has no
         * AudioEngine.nextRepeatMode — the only sibling (UI PlayerControls)
         * intentionally skips AYAH with the same mapping.
         */
        fun nextShadeRepeatMode(current: RepeatMode, isAyahMode: Boolean = false): RepeatMode = when {
            current == RepeatMode.OFF && isAyahMode -> RepeatMode.AYAH
            current == RepeatMode.OFF -> RepeatMode.SURAH
            current == RepeatMode.SURAH || current == RepeatMode.AYAH -> RepeatMode.QUEUE
            else -> RepeatMode.OFF
        }

        /**
         * Live shade subtitle suffix, e.g. "Sleeps in 12:00 • 1.25×".
         * Pure read of StateFlow values — safe from any thread, never throws.
         */
        fun liveSubtitleSuffix(): String {
            return try {
                val parts = mutableListOf<String>()
                try {
                    val sleep = SleepTimer.state.value
                    if (sleep.isActive && sleep.remainingSeconds > 0) {
                        val total = sleep.remainingSeconds
                        parts.add("Sleeps in ${total / 60}:${(total % 60).toString().padStart(2, '0')}")
                    }
                } catch (_: Exception) { }
                try {
                    val speed = AudioEngine.playbackSpeed.value
                    if (speed > 0f && kotlin.math.abs(speed - 1f) > 0.001f) {
                        val label = if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()
                        parts.add("${label}×")
                    }
                } catch (_: Exception) { }
                parts.joinToString(" • ")
            } catch (_: Exception) {
                ""
            }
        }
    }

    private var mediaSession: MediaSession? = null
    private var notificationPlayer: NotificationPlayer? = null
    private var player: ExoPlayer? = null
    private var ownsPlayer = false
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var lastLiveSubtitle: String? = null
    private var lastShadeButtonsKey: String? = null

    private val sessionListener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Buffering is not a pause. Only mirror an actual playback-intent
            // change (for example, unplugging headphones).
            if (!playWhenReady && !PlayerBridge.isFocusPausedByUs()) AudioEngine.pause()
        }
    }

    override fun onCreate() {
        super.onCreate()
        try { createNotificationChannel() } catch (_: Exception) { }
        // Musicolet-style shade: provider subclass that appends the live
        // subtitle (sleep countdown • speed) without touching the timeline.
        // Same channel/id as before (1001 replaces the placeholder FGS).
        // Artwork for artworkUri comes from the session BitmapLoader.
        val notificationProvider = try {
            QuranNotificationProvider(this, PLACEHOLDER_NOTIFICATION_ID, CHANNEL_ID)
                .apply { setSmallIcon(R.drawable.ghaith_mark) }
        } catch (_: Exception) {
            androidx.media3.session.DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(CHANNEL_ID)
                .setNotificationId(PLACEHOLDER_NOTIFICATION_ID)
                .build()
                .apply {
                    setSmallIcon(R.drawable.ghaith_mark)
                }
        }
        try { setMediaNotificationProvider(notificationProvider) } catch (_: Exception) { }
        val existing = PlayerBridge.playerOrNull()
        val exo: ExoPlayer = if (existing != null) {
            ownsPlayer = false
            existing
        } else {
            ownsPlayer = true
            ExoPlayer.Builder(applicationContext)
                .setMediaSourceFactory(
                    com.ghais.player.QuranPlayerFactory.mediaSourceFactory(applicationContext)
                )
                .setLoadControl(com.ghais.player.QuranPlayerFactory.loadControl())
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                        .setUsage(C.USAGE_MEDIA)
                        .build(),
                    // Single focus owner: PlayerBridge.audioFocusListener.
                    // ExoPlayer must not self-pause (see sessionListener).
                    false,
                )
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build()
                .also { PlayerBridge.attachPlayer(it) }
        }
        player = exo
        // A headset/system resume can create the service without MainActivity.
        PlayerBridge.init(applicationContext)
        com.ghais.player.AmbientPlayerBridge.init(applicationContext)
        try {
            com.ghais.data.auth.AuthRepository.init()
            val owner = com.ghais.data.auth.AuthRepository.currentSession?.userId ?: "local"
            FavoritesStore.setOwner(owner)
            com.ghais.data.repository.UserUsageRepository.setOwner(owner)
        } catch (_: Exception) { }
        val playbackContext = applicationContext
        PlayerBridge.onPlayRequested = { start(playbackContext) }
        PlaybackResumeStore.restore(applicationContext)
        if (!ownsPlayer) {
            PlayerBridge.attachPlayer(exo)
        }
        exo.removeListener(sessionListener)
        exo.addListener(sessionListener)

        val forwardingPlayer = NotificationPlayer(exo, EngineNotificationControls)
        notificationPlayer = forwardingPlayer

        val session = try {
            MediaSession.Builder(this, forwardingPlayer)
                .setCallback(QuranSessionCallback())
                .setSessionActivity(sessionActivityIntent())
                .setBitmapLoader(ShadeBitmapLoader(applicationContext))
                .build()
        } catch (_: Exception) {
            MediaSession.Builder(this, forwardingPlayer)
                .setCallback(QuranSessionCallback())
                .build()
        }
        mediaSession = session
        try { addSession(session) } catch (_: Exception) { }
        // Publish favorite/repeat custom-layout buttons for the shade.
        try { refreshShadeButtons() } catch (_: Exception) { }

        // Guarantee FGS promotion within the 10s rule even if the Media3
        // notification update is delayed (blank metadata, slow network).
        // Media3 replaces this placeholder with the real media notification.
        try {
            startForegroundWithPlaceholder()
            PlayerBridge.onPlaybackServiceReady()
        } catch (_: Exception) { }
        try { observeEngine() } catch (_: Exception) { }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    // Media3 retains the paused notification and its foreground grace period.
    // Forcing startInForegroundRequired=false here drops call protection early.

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        // Keep the playback service in the foreground as long as a track is
        // loaded (even while paused or when the screen locks / task is swiped)
        // so Android / OEM battery managers never kill audio until the user
        // explicitly quits.
        val keepForeground = startInForegroundRequired ||
            (try { AudioEngine.currentTrack.value } catch (_: Exception) { null } != null)
        try {
            super.onUpdateNotification(session, keepForeground)
        } catch (_: Exception) { }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep audio alive when swiped away from recents; only stop if no
        // track is active and playback is stopped.
        val hasTrack = try { AudioEngine.currentTrack.value != null } catch (_: Exception) { false }
        val isPlaying = try { player?.isPlaying == true || player?.playWhenReady == true } catch (_: Exception) { false }
        if (hasTrack || isPlaying) {
            try { startForegroundWithPlaceholder() } catch (_: Exception) { }
            try { refreshNotification() } catch (_: Exception) { }
            return
        }
        try { super.onTaskRemoved(rootIntent) } catch (_: Exception) { }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Forensic trail: which intents reach the service while paused.
        try {
            android.util.Log.d(
                "GhaithNotif",
                "onStartCommand action=" + (intent?.action ?: "null"),
            )
        } catch (_: Exception) { }
        // Idle explicit start (e.g. legacy warm-start): no media -> no notification
        // within 10s -> system kills the app. Stop immediately instead.
        // Guard fires ONLY on action == null, so explicit actions — including
        // ACTION_PLAY_SCHEDULE — always skip it and reach the promotion below.
        try {
            if (intent?.action == null && try { AudioEngine.currentTrack.value } catch (_: Exception) { null } == null) {
                val p = try { player ?: PlayerBridge.playerOrNull() } catch (_: Exception) { null }
                val playing = try { p?.isPlaying } catch (_: Exception) { false } ?: false
                if (p == null || !playing) {
                    try { stopSelf(startId) } catch (_: Exception) { }
                    return try {
                        super.onStartCommand(intent, flags, startId)
                    } catch (_: Exception) {
                        START_NOT_STICKY
                    }
                }
            }
        } catch (_: Exception) { }
        // Re-assert foreground on EVERY start (any action): every
        // startForegroundService() call restarts the 10s
        // ForegroundServiceDidNotStartInTime clock, and onStartCommand may
        // arrive with PAUSE/NEXT/SEEK too (media buttons, shade taps on a
        // detached service). Safe for all actions because an already-posted
        // rich notification is re-asserted as-is, never replaced.
        // If the service outlived its notification (playback stopped ->
        // Media3 dismissed it), this posts the placeholder synchronously;
        // Media3 replaces it with the real media notification once playing.
        try {
            startForegroundWithPlaceholder()
            PlayerBridge.onPlaybackServiceReady()
        } catch (_: Exception) { }
        try {
            when (intent?.action) {
                ACTION_TOGGLE -> AudioEngine.togglePlayPause()
                ACTION_PLAY -> AudioEngine.resume()
                ACTION_PAUSE -> AudioEngine.pause()
                ACTION_NEXT -> AudioEngine.next()
                ACTION_PREV -> AudioEngine.previous()
                ACTION_SEEK_FORWARD -> {
                    val pos = try { AudioEngine.currentPositionMs.value } catch (_: Exception) { 0L }
                    val dur = try { AudioEngine.durationMs.value } catch (_: Exception) { 0L }
                    val target = pos + SEEK_STEP_MS
                    AudioEngine.seekTo(if (dur > 0L) target.coerceAtMost(dur) else target)
                }
                ACTION_SEEK_BACK ->
                    AudioEngine.seekTo(
                        (
                            try { AudioEngine.currentPositionMs.value } catch (_: Exception) { 0L } -
                                SEEK_STEP_MS
                            ).coerceAtLeast(0L),
                    )
                ACTION_PLAY_SCHEDULE -> {
                    val sid = intent.getStringExtra(EXTRA_SCHEDULE_ID)
                    val forcePlay = intent.getBooleanExtra(EXTRA_FORCE_PLAY, false)
                    if (sid != null) com.ghais.android.SchedulePlayback.run(this@QuranPlaybackService, sid, forcePlay)
                }
                ACTION_QUIT -> {
                    quitPlaybackAndStopService()
                    return START_NOT_STICKY
                }
            }
        } catch (_: Exception) { }
        return try {
            super.onStartCommand(intent, flags, startId)
        } catch (_: Exception) {
            START_STICKY
        }
    }

    override fun onDestroy() {
        try { PlaybackResumeStore.save(applicationContext) } catch (_: Exception) { }
        try {
            android.util.Log.w(
                "GhaithNotif",
                "onDestroy state=" +
                    try { player?.playbackState } catch (_: Exception) { -1 } +
                    " playing=" +
                    try { player?.isPlaying } catch (_: Exception) { null } +
                    " items=" +
                    try { player?.mediaItemCount } catch (_: Exception) { -1 },
            )
        } catch (_: Exception) { }
        try { serviceScope.cancel() } catch (_: Exception) { }
        mediaSession?.let {
            try { removeSession(it) } catch (_: Exception) { }
            try { it.player.removeListener(sessionListener) } catch (_: Exception) { }
            try { it.release() } catch (_: Exception) { }
        }
        mediaSession = null
        if (ownsPlayer) {
            val released = player
            try { released?.release() } catch (_: Exception) { }
            try { PlayerBridge.onPlayerReleased(released) } catch (_: Exception) { }
        } else {
            try { player?.removeListener(sessionListener) } catch (_: Exception) { }
        }
        player = null
        try { super.onDestroy() } catch (_: Exception) { }
    }

    private inner class QuranSessionCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val sessionCommands = try {
                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                    .add(SessionCommand(CUSTOM_FAVORITE_TOGGLE, Bundle.EMPTY))
                    .add(SessionCommand(CUSTOM_REPEAT_CYCLE, Bundle.EMPTY))
                    .add(SessionCommand(CUSTOM_QUIT, Bundle.EMPTY))
                    .build()
            } catch (_: Exception) {
                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
            }
            val playerCommands = try {
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_BACK)
                    .add(Player.COMMAND_SEEK_FORWARD)
                    .build()
            } catch (_: Exception) {
                try {
                    MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                } catch (_: Exception) {
                    return MediaSession.ConnectionResult.accept(sessionCommands, Player.Commands.EMPTY)
                }
            }
            return MediaSession.ConnectionResult.accept(
                sessionCommands,
                playerCommands,
            )
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            PlaybackResumeStore.restore(applicationContext)
            val item = player?.currentMediaItem
                ?: return Futures.immediateFailedFuture(IllegalStateException("No saved playback"))
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(listOf(item), 0, player?.currentPosition ?: 0L)
            )
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            return try {
                when (customCommand.customAction) {
                    CUSTOM_FAVORITE_TOGGLE -> {
                        val track = AudioEngine.currentTrack.value
                            ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_INFO_SKIPPED))
                        FavoritesStore.toggle(track)
                        try { refreshShadeButtons() } catch (_: Exception) { }
                        try { refreshNotification() } catch (_: Exception) { }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }
                    CUSTOM_REPEAT_CYCLE -> {
                        val current = AudioEngine.playbackState.value.settings.repeatMode
                        AudioEngine.setRepeatMode(nextShadeRepeatMode(current, AudioEngine.isAyahMode.value))
                        try { refreshShadeButtons() } catch (_: Exception) { }
                        try { refreshNotification() } catch (_: Exception) { }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }
                    CUSTOM_QUIT -> {
                        quitPlaybackAndStopService()
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }
                    else -> Futures.immediateFuture(SessionResult(SessionResult.RESULT_INFO_SKIPPED))
                }
            } catch (_: Exception) {
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_UNKNOWN))
            }
        }

    }

    private fun observeEngine() {
        serviceScope.launch {
            AudioEngine.isPlaying.collect { playing ->
                if (!playing) PlaybackResumeStore.save(applicationContext)
            }
        }
        serviceScope.launch {
            while (true) {
                kotlinx.coroutines.delay(5_000L)
                if (AudioEngine.isPlaying.value && AudioEngine.currentTrack.value != null) {
                    PlaybackResumeStore.save(applicationContext)
                }
            }
        }

        serviceScope.launch {
            try {
                AudioEngine.currentTrack.collect { track ->
                    try {
                        PlaybackResumeStore.save(applicationContext)
                        if (track == null) {
                            if (player?.isPlaying != true) {
                                try {
                                    stopForeground(STOP_FOREGROUND_REMOVE)
                                } catch (_: Exception) { }
                                try {
                                    stopSelf()
                                } catch (_: Exception) { }
                            }
                            return@collect
                        }
                        val title = try {
                            displayTitle(track.surahNameEn, track.ayahNo, track.isFullSurah)
                        } catch (_: Exception) {
                            "Ghaith"
                        }
                        val artist = try { track.reciterName.ifBlank { "Ghaith" } } catch (_: Exception) { "Ghaith" }
                        try {
                            PlayerBridge.updateMetadata(
                                title,
                                artist,
                            )
                        } catch (_: Exception) { }
                        try {
                            applyArtworkToSession(resolveArtworkUri(track.reciterSlug))
                        } catch (_: Exception) { }
                        player?.let { p ->
                            try {
                                val resolvedArt = resolveArtworkUri(track.reciterSlug)
                                p.playlistMetadata = MediaMetadata.Builder()
                                    .setTitle(title)
                                    .setArtist(artist)
                                    .setArtworkUri(resolvedArt)
                                    .build()
                            } catch (_: Exception) { }
                        }
                        try { refreshShadeButtons() } catch (_: Exception) { }
                        mediaSession?.let { session ->
                            try { onUpdateNotification(session, false) } catch (_: Exception) { }
                        }
                        try { QuranPlayerWidget.requestRefresh(this@QuranPlaybackService) } catch (_: Exception) { }
                    } catch (_: Exception) { }
                }
            } catch (_: Exception) { }
        }
        // Widget play/pause state follows the engine even when the provider's
        // in-process collector is dead.
        serviceScope.launch {
            try {
                AudioEngine.isPlaying.collect {
                    PlaybackResumeStore.save(applicationContext)
                    try { QuranPlayerWidget.requestRefresh(this@QuranPlaybackService) } catch (_: Exception) { }
                }
            } catch (_: Exception) { }
        }
        // Live subtitle: speed changes refresh the shade text.
        serviceScope.launch {
            try {
                AudioEngine.playbackSpeed.collect {
                    try { refreshNotificationIfLiveChanged() } catch (_: Exception) { }
                }
            } catch (_: Exception) { }
        }
        // Live subtitle: sleep countdown ticks refresh the shade text.
        serviceScope.launch {
            try {
                SleepTimer.state.collect {
                    try { refreshNotificationIfLiveChanged() } catch (_: Exception) { }
                }
            } catch (_: Exception) { }
        }
        // Heart button follows in-app favorite changes.
        serviceScope.launch {
            try {
                FavoritesStore.favoriteTracks.collect {
                    try { refreshShadeButtons() } catch (_: Exception) { }
                    try { refreshNotification() } catch (_: Exception) { }
                }
            } catch (_: Exception) { }
        }
        // Repeat button follows in-app repeat changes.
        serviceScope.launch {
            try {
                AudioEngine.playbackState.collect {
                    notificationPlayer?.publishSettingsChanges()
                    try { refreshShadeButtons() } catch (_: Exception) { }
                }
            } catch (_: Exception) { }
        }
        // Ambient video frame art: apply when frames arrive (safe path only —
        // never replaces the item mid-playback) and refresh the shade.
        serviceScope.launch {
            try {
                AmbientVideoArt.artworkUri.collect { uri ->
                    val slug = try { AudioEngine.currentTrack.value?.reciterSlug } catch (_: Exception) { null }
                    try { applyArtworkToSession(resolveArtworkUri(slug, uri)) } catch (_: Exception) { }
                    try { refreshNotification() } catch (_: Exception) { }
                }
            } catch (_: Exception) { }
        }
    }

    /** Tap-to-open: shade tap launches MainActivity. */
    private fun sessionActivityIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun refreshNotification() {
        try {
            mediaSession?.let { session ->
                try { onUpdateNotification(session, false) } catch (_: Exception) { }
            }
        } catch (_: Exception) { }
    }

    /** Reposts the shade only when the live subtitle actually changed. */
    private fun refreshNotificationIfLiveChanged() {
        try {
            val suffix = liveSubtitleSuffix()
            if (suffix == lastLiveSubtitle) return
            lastLiveSubtitle = suffix
            refreshNotification()
        } catch (_: Exception) { }
    }

    /** Rebuilds the favorite/repeat shade buttons; no-op when unchanged. */
    private fun refreshShadeButtons() {
        try {
            val session = mediaSession ?: return
            val track = try { AudioEngine.currentTrack.value } catch (_: Exception) { null }
            val isFav = try {
                track != null && FavoritesStore.isFavorite(track)
            } catch (_: Exception) { false }
            val repeat = try {
                AudioEngine.playbackState.value.settings.repeatMode
            } catch (_: Exception) { RepeatMode.OFF }
            val key = "${track?.audioUrl}:$isFav:$repeat"
            if (key == lastShadeButtonsKey) return
            lastShadeButtonsKey = key
            session.setCustomLayout(buildShadeButtons(isFav, repeat, track != null))
        } catch (_: Exception) { }
    }

    private fun buildShadeButtons(isFav: Boolean, repeat: RepeatMode, hasTrack: Boolean): List<CommandButton> {
        val buttons = mutableListOf<CommandButton>()
        try {
            val favIcon = CommandButton.getIconResIdForIconConstant(
                if (isFav) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
            )
            buttons.add(
                CommandButton.Builder()
                    .setSessionCommand(SessionCommand(CUSTOM_FAVORITE_TOGGLE, Bundle.EMPTY))
                    .setDisplayName(if (isFav) "Remove favorite" else "Add favorite")
                    .setIconResId(favIcon)
                    .setEnabled(hasTrack)
                    .build(),
            )
        } catch (_: Exception) { }
        try {
            val repeatIconConstant = when (repeat) {
                RepeatMode.SURAH -> CommandButton.ICON_REPEAT_ONE
                RepeatMode.QUEUE -> CommandButton.ICON_REPEAT_ALL
                else -> CommandButton.ICON_REPEAT_OFF
            }
            buttons.add(
                CommandButton.Builder()
                    .setSessionCommand(SessionCommand(CUSTOM_REPEAT_CYCLE, Bundle.EMPTY))
                    .setDisplayName("Repeat: $repeat")
                    .setIconResId(CommandButton.getIconResIdForIconConstant(repeatIconConstant))
                    .setEnabled(true)
                    .build(),
            )
        } catch (_: Exception) { }
        try {
            buttons.add(
                CommandButton.Builder()
                    .setSessionCommand(SessionCommand(CUSTOM_QUIT, Bundle.EMPTY))
                    .setDisplayName("Quit")
                    .setIconResId(android.R.drawable.ic_menu_close_clear_cancel)
                    .setEnabled(true)
                    .build(),
            )
        } catch (_: Exception) { }
        return buttons
    }

    private fun quitPlaybackAndStopService() {
        try { AudioEngine.stop() } catch (_: Exception) { }
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) { }
        try { stopSelf() } catch (_: Exception) { }
    }

    private fun resolveArtworkUri(reciterSlug: String?, ambientUri: Uri? = null): Uri {
        val photoUrl = try { resolveReciterPhoto(reciterSlug) } catch (_: Exception) { null }
        if (!photoUrl.isNullOrBlank()) {
            return try { Uri.parse(photoUrl) } catch (_: Exception) { fallbackArtworkUri() }
        }
        val ambient = ambientUri ?: try { AmbientVideoArt.artworkUri.value } catch (_: Exception) { null }
        return ambient ?: fallbackArtworkUri()
    }

    /**
     * Points the current item artwork at the Qari portrait / ambient frame
     * (or ghaith_art fallback) via [NotificationPlayer.overrideArtworkUri]
     * without replacing the MediaItem mid-playback (preserving timeline/seeks).
     */
    private fun applyArtworkToSession(artUri: Uri?) {
        try {
            val target = artUri ?: fallbackArtworkUri()
            notificationPlayer?.overrideArtworkUri = target
            val p = player ?: return
            if (p.mediaItemCount == 0) return
            if (p.isPlaying || p.playWhenReady || p.playbackState == Player.STATE_BUFFERING) return
            val index = p.currentMediaItemIndex.coerceIn(0, p.mediaItemCount - 1)
            val current = p.getMediaItemAt(index)
            val currentArtwork = try { current.mediaMetadata.artworkUri?.toString() } catch (_: Exception) { null }
            if (currentArtwork == target.toString()) return
            val resumePos = try { p.currentPosition.coerceAtLeast(0L) } catch (_: Exception) { 0L }
            val meta = current.mediaMetadata.buildUpon()
                .setArtworkUri(target)
                .build()
            p.replaceMediaItem(index, current.buildUpon().setMediaMetadata(meta).build())
            if (resumePos > 0L) {
                try { p.seekTo(resumePos) } catch (_: Exception) { }
            }
        } catch (_: Exception) { }
    }

    private fun fallbackArtworkUri(): Uri {
        return try {
            Uri.parse("android.resource://$packageName/${R.drawable.ghaith_art}")
        } catch (_: Exception) {
            Uri.EMPTY
        }
    }

    private fun startForegroundWithPlaceholder() {
        try {
            // Never clobber Media3's rich media notification: on gapless
            // track transitions this runs again while the full player (same
            // id) is already up — reposting the bare placeholder here is
            // what left users with the text-only card while playing.
            // Instead re-assert foreground with the notification ALREADY on
            // screen: startForegroundService() restarts the 10s FGS clock on
            // every call, so we must call startForeground() again even when
            // nothing needs to change — skipping it here is what threw
            // ForegroundServiceDidNotStartInTimeException (app closed itself).
            val nm = getSystemService(NotificationManager::class.java)
            val existing = nm?.activeNotifications?.firstOrNull { it.id == PLACEHOLDER_NOTIFICATION_ID }
            if (existing != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        PLACEHOLDER_NOTIFICATION_ID,
                        existing.notification,
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                    )
                } else {
                    startForeground(PLACEHOLDER_NOTIFICATION_ID, existing.notification)
                }
                return
            }
            val track = AudioEngine.currentTrack.value
            val initialTitle = track?.let { displayTitle(it.surahNameEn, it.ayahNo, it.isFullSurah) } ?: "Ghaith"
            val initialSubtitle = track?.reciterName?.takeIf { it.isNotBlank() } ?: "Preparing recitation…"
            val placeholder = android.app.Notification.Builder(this, CHANNEL_ID)
                .setContentTitle(initialTitle)
                .setContentText(initialSubtitle)
                .setSmallIcon(R.drawable.ghaith_mark)
                .setLargeIcon(android.graphics.BitmapFactory.decodeResource(resources, R.drawable.ghaith_art))
                .setContentIntent(sessionActivityIntent())
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    PLACEHOLDER_NOTIFICATION_ID,
                    placeholder,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(PLACEHOLDER_NOTIFICATION_ID, placeholder)
            }
        } catch (_: Exception) { }
    }

    private fun createNotificationChannel() {        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        try {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            if (try { manager.getNotificationChannel(CHANNEL_ID) } catch (_: Exception) { null } != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Quran playback",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Background Quran recitation controls"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(channel)
        } catch (_: Exception) { }
    }
}

/**
 * Notification provider that appends the live subtitle
 * ("Sleeps in 12:00 • 1.25×") to the shade content text.
 * Timeline-safe: only overrides the rendered text, never the MediaItem.
 * Same channel/id as the previous Builder setup so the placeholder FGS
 * notification (id 1001) is replaced, not duplicated. The channel is
 * pre-created by the service, so [channelNameResourceId] (0) is never read
 * (DefaultMediaNotificationProvider.ensureNotificationChannel returns early
 * when the channel already exists — verified against media3 1.5.1 bytecode).
 */
private class QuranNotificationProvider(
    appContext: android.content.Context,
    notificationId: Int,
    channelId: String,
) : androidx.media3.session.DefaultMediaNotificationProvider(
    appContext,
    NotificationIdProvider { notificationId },
    channelId,
    0,
) {
    override fun getNotificationContentText(metadata: MediaMetadata): CharSequence {
        return try {
            val base = try {
                super.getNotificationContentText(metadata)?.toString().orEmpty()
            } catch (_: Exception) {
                ""
            }
            val suffix = try {
                QuranPlaybackService.liveSubtitleSuffix()
            } catch (_: Exception) {
                ""
            }
            when {
                suffix.isBlank() && base.isBlank() -> "Ghaith"
                suffix.isBlank() -> base
                base.isBlank() -> suffix
                else -> "$base • $suffix"
            }
        } catch (_: Exception) {
            try {
                super.getNotificationContentText(metadata) ?: "Ghaith"
            } catch (_: Exception) {
                "Ghaith"
            }
        }
    }
}

/**
 * Session BitmapLoader for shade artwork.
 * androidApp has no Coil dependency (coil3 lives in shared androidMain and is
 * not transitively visible), so artwork is decoded via
 * ContentResolver.openInputStream — handles file://, content:// and the
 * android.resource:// ghaith_logo fallback alike. Never throws: every failure
 * falls back to the ghaith_logo bitmap, then a 1×1 placeholder.
 */
private class ShadeBitmapLoader(
    appContext: android.content.Context,
) : androidx.media3.common.util.BitmapLoader {
    private val networkLoader = androidx.media3.datasource.DataSourceBitmapLoader(appContext)
    private val resolver = appContext.contentResolver
    private val resources = appContext.resources
    private val packageName = appContext.packageName

    override fun supportsMimeType(mimeType: String): Boolean {
        return try {
            mimeType.startsWith("image/")
        } catch (_: Exception) {
            false
        }
    }

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        return try {
            Futures.immediateFuture(decodeOrFallback(data))
        } catch (_: Exception) {
            Futures.immediateFuture(fallbackBitmap())
        }
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        if (uri.scheme == "https" || uri.scheme == "http") return networkLoader.loadBitmap(uri)
        return try {
            var bitmap: Bitmap? = null
            try {
                resolver.openInputStream(uri)?.use { stream ->
                    bitmap = BitmapFactory.decodeStream(stream)
                }
            } catch (_: Exception) {
                bitmap = null
            }
            Futures.immediateFuture(bitmap ?: fallbackBitmap())
        } catch (_: Exception) {
            Futures.immediateFuture(fallbackBitmap())
        }
    }

    private fun decodeOrFallback(data: ByteArray?): Bitmap {
        try {
            if (data != null) {
                val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size)
                if (bitmap != null) return bitmap
            }
        } catch (_: Exception) { }
        return fallbackBitmap()
    }

    private fun fallbackBitmap(): Bitmap {
        try {
            val bitmap = BitmapFactory.decodeResource(resources, com.ghais.android.R.drawable.ghaith_art)
            if (bitmap != null) return bitmap
        } catch (_: Exception) { }
        try {
            return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        } catch (_: Exception) { }
        return try {
            BitmapFactory.decodeResource(resources, android.R.drawable.sym_def_app_icon)
                ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        } catch (_: Exception) {
            Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
    }
}
