package com.limcore.vpn.vpn

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The native core is process-wide. A blocking start may return after its job was
 * cancelled, or after Android has already created the next service instance.
 * Preparation stays outside the lock so a pending download never blocks Stop.
 */
internal class TunnelGate(private val io: CoroutineDispatcher = Dispatchers.IO) {
    private val lock = Mutex()

    suspend fun start(block: suspend () -> Unit) = lock.withLock {
        currentCoroutineContext().ensureActive()
        block()
    }

    /** Join the queue before returning to the main looper. Cleanup survives service destruction. */
    fun stop(scope: CoroutineScope, block: suspend () -> Unit): Job =
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            lock.withLock { withContext(io) { block() } }
        }
}
