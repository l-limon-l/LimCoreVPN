package com.limcore.vpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class SubscriptionUpdaterTest {
    private val hour = TimeUnit.HOURS.toMillis(1)
    private val sub = Subscription(id = "s", url = "https://x", name = "x", updatedAt = 0, updateIntervalHours = 2)

    @Test
    fun `interval prefers user setting then provider then default`() {
        assertEquals(6, SubscriptionUpdater.intervalHours(6, sub))
        assertEquals(2, SubscriptionUpdater.intervalHours(0, sub))
        assertEquals(SubscriptionUpdater.DEFAULT_INTERVAL_HOURS, SubscriptionUpdater.intervalHours(0, sub.copy(updateIntervalHours = 0)))
    }

    @Test
    fun `due once the interval has passed`() {
        assertFalse(SubscriptionUpdater.isDue(0, sub, now = 2 * hour - 1))
        assertTrue(SubscriptionUpdater.isDue(0, sub, now = 2 * hour))
    }

    @Test
    fun `subscription's own interval wins and auto update can be off`() {
        assertEquals(3, SubscriptionUpdater.intervalHours(6, sub.copy(autoUpdateHours = 3)))
        assertFalse(SubscriptionUpdater.isDue(0, sub.copy(autoUpdate = false), now = 100 * hour))
    }

    @Test
    fun `servers sort by name or ping with failed ones last`() {
        fun p(id: String, name: String) = Profile(id = id, name = name)
        val list = listOf(p("a", "b-server"), p("b", "A-server"), p("c", "c-server"))
        val pings = mapOf("a" to 120L, "b" to -1L, "c" to 40L)
        assertEquals(list, list.sortedFor(ServerSort.NONE, pings))
        assertEquals(listOf("b", "a", "c"), list.sortedFor(ServerSort.NAME, pings).map { it.id })
        assertEquals(listOf("c", "a", "b"), list.sortedFor(ServerSort.PING, pings).map { it.id })
    }
}
