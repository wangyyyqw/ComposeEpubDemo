package dev.composeepub.demo.ui

import dev.composeepub.demo.concurrent.ReaderLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/** 串行使用排版测量器，并在稳定页边界让更高优先级任务取得执行机会。 */
internal class PaginationScheduler {
    private class Waiter(val owner: Any, val priority: () -> Int, val order: Long) {
        val granted = CompletableDeferred<Unit>()
    }

    private val monitor = ReaderLock()
    private val waiters = mutableListOf<Waiter>()
    private var active: Any? = null
    private var nextOrder = 0L

    suspend fun acquire(owner: Any, priority: () -> Int) {
        val waiter = monitor.withLock {
            if (active == null) {
                active = owner
                null
            } else Waiter(owner, priority, nextOrder++).also(waiters::add)
        }
        if (waiter != null) awaitGranted(waiter)
    }

    fun shouldYield(owner: Any, priority: () -> Int): Boolean = monitor.withLock {
        if (active !== owner) false else {
            val level = priority()
            waiters.any { it.priority() >= level }
        }
    }

    suspend fun checkpoint(owner: Any, priority: () -> Int) {
        var waiter: Waiter? = null
        monitor.withLock {
            if (active !== owner) return@withLock
            val level = priority()
            if (waiters.none { it.priority() >= level }) return@withLock
            waiter = Waiter(owner, priority, nextOrder++).also(waiters::add)
            active = null
            grantNext()
        }
        waiter?.let { awaitGranted(it) }
    }

    fun release(owner: Any) {
        monitor.withLock {
            if (active !== owner) return@withLock
            active = null
            grantNext()
        }
    }

    private fun grantNext() {
        while (active == null && waiters.isNotEmpty()) {
            val best = waiters.maxWithOrNull(compareBy<Waiter>({ it.priority() }, { -it.order }))!!
            waiters.remove(best)
            active = best.owner
            best.granted.complete(Unit)
        }
    }

    private suspend fun awaitGranted(waiter: Waiter) {
        try {
            waiter.granted.await()
        } catch (error: CancellationException) {
            monitor.withLock {
                if (!waiters.remove(waiter) && active === waiter.owner) {
                    active = null
                    grantNext()
                }
            }
            throw error
        }
    }
}
