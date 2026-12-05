package com.ghais.data.repository

/** Short synchronous sections: recording a play must not be dropped on contention. */
internal expect class PlayEventLock() {
    fun <T> withLock(block: () -> T): T
}
