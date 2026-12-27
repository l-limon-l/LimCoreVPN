package com.limcore.vpn.vpn

import com.limcore.vpn.data.Profile
import org.junit.Assert.*
import org.junit.Test

class SwitchHistoryTest {
    private val history = SwitchHistory()
    private val current = Profile("a", "A", groupId = "g", xrayJson = "{}")
    private val next = current.copy(id = "b")

    @Test fun cooldownAndRollingHour() {
        assertTrue(history.allowed(0))
        repeat(5) {
            val now = it * 120_000L
            assertTrue(history.allowed(now))
            history.record("$it", now)
            assertFalse(history.allowed(now + 119_999))
        }
        assertFalse(history.allowed(3_599_999))
        assertTrue(history.allowed(3_600_000))
    }

    @Test fun scopeAndFailedServerExpiry() {
        val profiles = listOf(current, next, next.copy(id = "c", groupId = null),
            next.copy(id = "d", subscriptionId = "another"),
            next.copy(id = "e", xrayJson = """{"routing":{"balancers":[{"selector":["proxy"]}]}}"""))
        history.record(next.id, 0)
        assertTrue(history.candidates(current, profiles, 599_999).isEmpty())
        assertEquals(listOf(next), history.candidates(current, profiles, 600_000))
    }

    @Test fun ordinaryServerWithEmptyBalancerListIsEligible() {
        val active = current.copy(subscriptionId = "sub")
        val ordinary = next.copy(subscriptionId = "sub", xrayJson = """{"routing":{"balancers":[]}}""")
        val pool = ordinary.copy(id = "pool", xrayJson = """{"routing":{"balancers":[{"selector":["proxy"]}]}}""")
        assertEquals(listOf(ordinary), history.candidates(active, listOf(active, ordinary, pool), 0))
    }

    @Test fun boundedSubscriptionBatch() {
        val profiles = (1..30).map { next.copy(id = "$it", subscriptionId = "sub") }
        val batch = history.candidates(current.copy(subscriptionId = "sub"), profiles + next, 0)
        assertEquals(8, batch.distinct().size)
        assertTrue(batch.all { it.subscriptionId == "sub" })
    }
}
