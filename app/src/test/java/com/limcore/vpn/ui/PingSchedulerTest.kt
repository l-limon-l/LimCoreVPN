package com.limcore.vpn.ui

import com.limcore.vpn.data.Profile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PingSchedulerTest {
    private fun profile(i: Int) = Profile(i.toString(), "Test $i", "s", address = "node$i.invalid")

    @Test
    fun largeSweepUsesBoundedWorkersAndCompletesEveryProfileOnce() = runBlocking {
        var active = 0
        var peak = 0
        val rows = List(3_000, ::profile)
        val seen = hashSetOf<String>()
        val scheduler = PingScheduler(this, 10) { server, _ ->
            check(seen.add(server.id))
            peak = maxOf(peak, ++active)
            yield()
            active--
            server.id.toLong()
        }
        scheduler.enqueue(rows + rows).join()
        val results = withTimeout(10_000) { scheduler.pings.first { it.size == rows.size && null !in it.values } }
        assertEquals(10, peak)
        assertEquals(rows.size, seen.size)
        assertEquals(2999L, results["2999"])
    }

    @Test
    fun lateCancelledNativeProbeCannotOverwriteSwipeOrRestartItsBatch() = runBlocking {
        val first = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val scheduler = PingScheduler(this, 1) { row, swipe ->
            when {
                swipe -> 100L
                row.id == "0" -> withContext(NonCancellable) {
                    first.complete(Unit)
                    release.await()
                    999L
                }
                else -> 200L
            }
        }
        withTimeout(5_000) {
            scheduler.enqueue(List(2, ::profile)).join()
            first.await()
            scheduler.swipe(profile(0)).join()
            scheduler.pings.first { it["0"] == 100L && it["1"] == 200L }
            release.complete(Unit)
        }
        assertEquals(mapOf("0" to 100L, "1" to 200L), scheduler.pings.value)
    }

    @Test
    fun refreshAndCancellationRemoveStaleJobsAndRestoreEarlierResults() = runBlocking {
        val rows = List(5, ::profile)
        var calls = 0
        val scheduler = PingScheduler(this, 2) { _, _ ->
            if (++calls <= 5) 150L else awaitCancellation()
        }
        withTimeout(5_000) {
            scheduler.enqueue(rows).join()
            scheduler.pings.first { it.size == 5 && null !in it.values }
            scheduler.enqueue(rows).join()
            assertTrue(scheduler.pings.value.values.all { it == null })
            scheduler.discardObsolete(rows.drop(1) + rows[0].copy(port = 8080)).join()
            scheduler.cancel(rows.map { it.id }).join()
            assertEquals(rows.drop(1).associate { it.id to 150L }, scheduler.pings.value)
        }
    }
}
