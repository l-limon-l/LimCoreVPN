package com.limcore.vpn.vpn

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TunnelGateTest {
    @Test
    fun stopWhileInsideNativeStartFinishesBeforeNextService() = runBlocking {
        val gate = TunnelGate()
        val entered = CompletableDeferred<Unit>()
        val leave = CountDownLatch(1)
        val events = mutableListOf<String>()
        val first = launch(Dispatchers.IO) {
            gate.start {
                events.add("enter")
                entered.complete(Unit)
                assertTrue(leave.await(5, TimeUnit.SECONDS))
                events.add("return")
                ensureActive()
                events.add("connected")
            }
        }
        withTimeout(5_000) { entered.await() }
        first.cancel()
        val close = gate.stop(this) { events.add("close") }
        val next = launch(start = CoroutineStart.UNDISPATCHED) { gate.start { events.add("replace") } }
        assertFalse(close.isCompleted)
        assertFalse(next.isCompleted)
        leave.countDown()
        withTimeout(5_000) { joinAll(first, close, next) }
        assertEquals(listOf("enter", "return", "close", "replace"), events)
    }

    @Test
    fun cancelledWaiterNeverEntersTheCore() = runBlocking {
        val gate = TunnelGate()
        val release = CompletableDeferred<Unit>()
        val stop = gate.stop(this) { release.await() }
        var started = false
        val stale = launch(start = CoroutineStart.UNDISPATCHED) { gate.start { started = true } }
        stale.cancel()
        release.complete(Unit)
        withTimeout(5_000) { joinAll(stop, stale) }
        assertFalse(started)
    }

    @Test
    fun failingStartAlwaysReleasesGate() = runBlocking {
        val gate = TunnelGate()
        val result = runCatching { gate.start { error("failed") } }
        assertTrue(result.isFailure)
        var closed = false
        withTimeout(5_000) { gate.stop(this) { closed = true }.join() }
        assertTrue(closed)
    }
}
