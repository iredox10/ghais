package com.ghais.data.repository

import platform.Foundation.NSRecursiveLock

internal actual class PlayEventLock actual constructor() {
    private val lock = NSRecursiveLock()
    actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        return try { block() } finally { lock.unlock() }
    }
}
