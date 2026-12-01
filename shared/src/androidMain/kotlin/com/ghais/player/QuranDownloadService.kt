package com.ghais.player

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Protects user-requested transfers while the screen is off; never keeps the screen on. */
class QuranDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        ServiceCompat.startForeground(
            this,
            QuranDownloadNotifier.NOTIFICATION_ID,
            QuranDownloadNotifier.foregroundNotification(this),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:QuranDownloads")
            .apply { acquire(MAX_RUN_MS) }
        scope.launch {
            QuranDownloads.progress.collect { progress ->
                if (progress.isEmpty()) {
                    // Leave the paused/completed notification under the notifier's control.
                    ServiceCompat.stopForeground(this@QuranDownloadService, ServiceCompat.STOP_FOREGROUND_DETACH)
                    stopSelf()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ caps background dataSync time. Keep partial files, then stop promptly.
        QuranDownloads.pauseAll()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val MAX_RUN_MS = 6 * 60 * 60 * 1000L

        internal fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, QuranDownloadService::class.java))
            true
        } catch (e: RuntimeException) {
            // A background retry may be disallowed by Android; retain it for the next foreground attempt.
            Log.w("QuranDownloads", "Download service start deferred", e)
            false
        }
    }
}
