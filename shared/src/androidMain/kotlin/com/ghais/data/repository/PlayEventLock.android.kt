package com.ghais.data.repository

internal actual class PlayEventLock actual constructor() {
    private val lock = java.util.concurrent.locks.ReentrantLock()
    actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        return try { block() } finally { lock.unlock() }
    }
}
