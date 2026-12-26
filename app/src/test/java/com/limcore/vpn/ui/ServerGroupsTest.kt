package com.limcore.vpn.ui

import com.limcore.vpn.data.ConfigGroup
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.ServerSort
import com.limcore.vpn.data.StoredData
import com.limcore.vpn.data.Subscription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ServerGroupsTest {
    @Test fun resultsReorderRowsWhileOtherTestsArePending() {
        val data = StoredData(
            listOf(Subscription("s", "", "S", sort = ServerSort.PING)),
            listOf(Profile("1", "A", "s"), Profile("2", "B", "s"), Profile("3", "C", "s")),
        )
        val base = data.serverGroups(ServerSort.NONE)
        fun order(vararg results: Pair<String, Long?>) =
            base.sortedByLatency(ServerSort.NONE, mapOf(*results)).single().profiles.map { it.id }

        assertEquals(listOf("3", "1", "2"), order("1" to null, "2" to null, "3" to 90L))
        assertEquals(listOf("2", "3", "1"), order("1" to null, "2" to 20L, "3" to 90L))
        assertEquals(listOf("2", "3", "1"), order("1" to -1L, "2" to 20L, "3" to 90L))
        assertEquals(listOf("1", "2", "3"), order("1" to 10L, "2" to 20L, "3" to 90L))
    }

    @Test fun mixedGroupsKeepTheirOwnOrderDuringPing() {
        val data = StoredData(
            subscriptions = listOf(
                Subscription("a", "", "A", sort = ServerSort.NAME),
                Subscription("b", "", "B", pinned = true),
            ),
            groups = listOf(ConfigGroup("c", "C")),
            profiles = listOf(
                Profile("1", "Z", "a"), Profile("2", "A", "a"),
                Profile("3", "Z", "b"), Profile("4", "A", "b"),
                Profile("5", "manual"), Profile("6", "grouped", groupId = "c"),
                Profile("7", "orphan", groupId = "deleted"),
            ),
        )
        val base = data.serverGroups(ServerSort.PING)
        val result = base.sortedByLatency(ServerSort.PING, mapOf("4" to 10L, "3" to -1L, "1" to 5L))
        assertEquals(listOf("b", "a", "c", "manual"), result.map { it.id })
        assertEquals(listOf("4", "3", "2", "1", "6", "5", "7"), result.flatMap { it.profiles }.map { it.id })
        assertSame(base[1], result[1])
        assertSame(base[2], result[2])
    }

    @Test fun largeSubscriptionReusesRowsWhenPingDoesNotAffectOrder() {
        val profiles = List(2000) { Profile(it.toString(), "Server $it", "s") }
        val data = StoredData(listOf(Subscription("s", "", "S")), profiles)
        val base = data.serverGroups(ServerSort.NONE)
        val result = base.sortedByLatency(ServerSort.NONE, mapOf("1999" to 1L))
        assertSame(base.single(), result.single())
        assertEquals(profiles, result.single().profiles)
    }
}
