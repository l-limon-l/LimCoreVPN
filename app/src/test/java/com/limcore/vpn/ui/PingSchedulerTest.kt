package com.limcore.vpn.ui

import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.ServerSort
import com.limcore.vpn.data.StoredData
import com.limcore.vpn.data.Subscription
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
    fun openingRefreshKeepsCompletedDelaysAndOnlyTestsNewTargets() = runBlocking {
        val rows = List(4, ::profile)
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<Profile>()
        val scheduler = PingScheduler(this, 1) { row, _ ->
            calls.add(row)
            if (row.id == "2") release.await()
            if (row.port == 8443) 42L else 10L + 30L * row.id.toLong()
        }
        withTimeout(5_000) {
            scheduler.discardObsolete(rows, setOf("s")).join()
            scheduler.enqueue(rows).join()
            scheduler.pings.first { it["0"] == 10L && it["1"] == 40L }
            val fresh = listOf(profile(3).copy(name = "USA"), profile(1).copy(port = 8443),
                profile(2), profile(0), profile(4))
            scheduler.discardObsolete(fresh).join()
            scheduler.enqueue(fresh, onlyMissing = true).join()
            assertEquals(10L, scheduler.pings.value["0"])
            assertTrue("1" in scheduler.pings.value && scheduler.pings.value["1"] == null)
            release.complete(Unit)
            val done = scheduler.pings.first { it.size == 5 && null !in it.values }
            assertEquals(6, calls.size)
            assertEquals(1, calls.count { it.id == "0" })
            assertEquals(1, calls.count { it.id == "2" })
            assertEquals(42L, done["1"])
            val data = StoredData(listOf(Subscription("s", "", "S", sort = ServerSort.PING)), fresh)
            val sorted = data.serverGroups(ServerSort.NONE).sortedByLatency(ServerSort.NONE, done)
            assertEquals(listOf(10L, 42L, 70L, 100L, 130L), sorted.single().profiles.map { done[it.id] })
        }
    }

    @Test
    fun slowRefreshOutlivesSweepButDoesNotTurnSwipeIntoGroupTest() = runBlocking {
        val single = profile(9).copy(subscriptionId = "other")
        val before = listOf(profile(0), single)
        val calls = mutableListOf<String>()
        val scheduler = PingScheduler(this, 2) { row, _ ->
            calls.add(row.id)
            if (row.id == "0") -1L else 40L
        }
        withTimeout(5_000) {
            scheduler.discardObsolete(before, setOf("s", "other")).join()
            scheduler.enqueue(listOf(profile(0))).join()
            scheduler.swipe(single).join()
            scheduler.pings.first { it.size == 2 && null !in it.values }
            val fresh = before + profile(1) + profile(8).copy(subscriptionId = "other")
            scheduler.discardObsolete(fresh).join()
            scheduler.pings.first { it["1"] == 40L }
            scheduler.enqueue(fresh.filter { it.subscriptionId == "s" }, onlyMissing = true).join()
            scheduler.discardObsolete(fresh + profile(2)).join()
            assertEquals(mapOf("0" to -1L, "1" to 40L, "9" to 40L), scheduler.pings.value)
            assertEquals(3, calls.size)
            // A subsequent explicit press still requests a fresh measurement.
            scheduler.enqueue(listOf(profile(0))).join()
            scheduler.pings.first { it["0"] == -1L }
            assertEquals(2, calls.count { it == "0" })
        }
    }

    @Test
    fun lateResultFromReplacedServerCannotOverwriteItsNewMeasurement() = runBlocking {
        val old = profile(0)
        val fresh = old.copy(address = "new.invalid")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val scheduler = PingScheduler(this, 1) { row, _ ->
            if (row == old) withContext(NonCancellable) {
                entered.complete(Unit)
                release.await()
                finished.complete(Unit)
                900L
            } else 20L
        }
        withTimeout(5_000) {
            scheduler.enqueue(listOf(old, profile(1))).join()
            entered.await()
            try {
                scheduler.discardObsolete(listOf(fresh)).join()
                scheduler.pings.first { it == mapOf("0" to 20L) }
            } finally {
                release.complete(Unit)
            }
            finished.await()
            scheduler.discardObsolete(listOf(fresh)).join()
            assertEquals(mapOf("0" to 20L), scheduler.pings.value)
        }
    }

    @Test
    fun stoppedSweepStaysStoppedWhenRefreshArrives() = runBlocking {
        val rows = List(2, ::profile)
        val scheduler = PingScheduler(this, 1) { row, _ ->
            if (row.id == "0") 11L else awaitCancellation()
        }
        withTimeout(5_000) {
            scheduler.discardObsolete(rows, setOf("s")).join()
            scheduler.enqueue(rows).join()
            scheduler.pings.first { it["0"] == 11L }
            scheduler.cancel("s", rows.map { it.id }).join()
            scheduler.discardObsolete(rows + profile(2)).join()
            assertEquals(mapOf("0" to 11L), scheduler.pings.value)
        }
    }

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
            scheduler.cancel("s", rows.map { it.id }).join()
            assertEquals(rows.drop(1).associate { it.id to 150L }, scheduler.pings.value)
        }
    }
}
