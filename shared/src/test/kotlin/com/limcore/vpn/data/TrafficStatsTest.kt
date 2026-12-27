package com.limcore.vpn.data

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate

class TrafficStatsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun failedFlushIsRetriedWithoutAnotherTrafficTick() {
        val file = File(tmp.root, "stats/traffic.json")
        val stats = TrafficStats(file)
        stats.add(10, 20)
        org.junit.Assert.assertTrue(runCatching { stats.flush() }.isFailure)
        file.parentFile!!.mkdirs()
        stats.flush()
        assertEquals(stats.days.value, TrafficStats(file).days.value)
    }

    @Test
    fun `accumulates per day, summarizes and persists`() {
        val file = File(tmp.root, "traffic.json")
        val stats = TrafficStats(file)
        stats.add(10, 100, LocalDate.of(2026, 8, 31))
        stats.add(1, 2, LocalDate.of(2026, 9, 1))
        stats.add(3, 4, LocalDate.of(2026, 9, 1))
        stats.add(-5, 0, LocalDate.of(2026, 9, 1)) // counters restarted: ignored
        val summary = TrafficStats.summarize(stats.days.value, LocalDate.of(2026, 9, 1))
        assertEquals(TrafficAmount(4, 6), summary.today)
        assertEquals(TrafficAmount(4, 6), summary.month)
        assertEquals(TrafficAmount(14, 106), summary.total)
        assertEquals("2026-08-31", summary.since)

        stats.flush()
        assertEquals(stats.days.value, TrafficStats(file).days.value)
    }
}
