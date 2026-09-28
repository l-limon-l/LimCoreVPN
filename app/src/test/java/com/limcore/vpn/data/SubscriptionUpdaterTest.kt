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
}
