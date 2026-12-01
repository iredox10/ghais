package com.ghais.android

import android.os.Looper
import com.ghais.player.QuranDownloads
import com.ghais.player.QuranDownloadService
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class QuranDownloadServiceTest {
    @Suppress("UNCHECKED_CAST")
    private fun progress(): MutableStateFlow<Map<String, Float>> =
        QuranDownloads::class.java.getDeclaredField("_progress").apply { isAccessible = true }
            .get(QuranDownloads) as MutableStateFlow<Map<String, Float>>

    @Before fun activeDownload() { progress().value = mapOf("alafasy/2" to 0.2f) }
    @After fun reset() { progress().value = emptyMap() }

    @Test fun activeTransferHasForegroundNotificationAndCpuLock() {
        val controller = Robolectric.buildService(QuranDownloadService::class.java).create()
        val service = controller.get()
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(shadowOf(service).lastForegroundNotification)
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        assertFalse(shadowOf(service).isStoppedBySelf)
        controller.destroy()
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    @Test fun lastTransferStoppingStopsServiceAndReleasesCpuLock() {
        val controller = Robolectric.buildService(QuranDownloadService::class.java).create()
        progress().value = emptyMap() // completion, pause, cancel or waiting for network
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
        controller.destroy()
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    @Test fun anotherActiveTransferKeepsServiceAlive() {
        val controller = Robolectric.buildService(QuranDownloadService::class.java).create()
        progress().value = mapOf("alafasy/3" to 0.5f)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(controller.get()).isStoppedBySelf)
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        controller.destroy()
    }

    @Test fun systemTimeoutStopsServiceAndReleasesCpuLock() {
        val controller = Robolectric.buildService(QuranDownloadService::class.java).create()
        controller.get().onTimeout(1, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
        controller.destroy()
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
    }
}
