package dev.epubflux.concurrent

import platform.Foundation.NSRecursiveLock

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
internal actual class ReaderLock {
    private val monitor = NSRecursiveLock()

    actual fun <T> withLock(block: () -> T): T {
        monitor.lock()
        return try { block() } finally { monitor.unlock() }
    }
}
