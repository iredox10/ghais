package com.ghais.data.repository

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlayEventConcurrencyTest {
    @Test fun concurrentRecordingAndAcknowledgingNeverDropsAnotherPlay() {
        PlayEventLog.drain()
        val threads = Executors.newFixedThreadPool(4)
        try {
            repeat(4) { worker -> threads.submit {
                repeat(100) { PlayEventLog.record("alafasy", 1, 30_000, "worker-$worker") }
            } }
            threads.shutdown()
            assertTrue(threads.awaitTermination(20, TimeUnit.SECONDS))
            assertEquals(400, PlayEventLog.pendingCount())
            val first = PlayEventLog.pendingFor("worker-0")
            assertEquals(100, first.size)
            first.forEach { PlayEventLog.acknowledge(it.eventId) }
            assertEquals(300, PlayEventLog.pendingCount())
        } finally { threads.shutdownNow(); PlayEventLog.drain() }
    }
}
