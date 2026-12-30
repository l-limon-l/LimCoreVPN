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
    @Test fun delayedPingOnOpenRespectsStoppedSubscriptionsAndManualGroups() {
        val data = StoredData(
            subscriptions = listOf(Subscription("a", "", "A", pingOnOpen = true),
                Subscription("b", "", "B", pingOnOpen = true), Subscription("c", "", "C")),
            profiles = listOf(Profile("1", "A", "a"), Profile("2", "B", "b"), Profile("3", "C", "c"),
                Profile("4", "Orphan", groupId = "gone"), Profile("5", "Local", groupId = "g")),
            groups = listOf(ConfigGroup("g", "Group")),
        )
        val stopped = setOf("a", HomeViewModel.MANUAL_GROUP)
        assertEquals(listOf("2"), data.pingsOnOpen(false, stopped).map { it.id })
        assertEquals(listOf("2", "3", "5"), data.pingsOnOpen(true, stopped).map { it.id })
    }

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

    @Test fun autoConnectAndPingUseExactlyTheVisibleGroup() {
        val data = StoredData(
            subscriptions = listOf(Subscription("s", "", "Sub")),
            profiles = listOf(
                Profile("1", "Grouped", groupId = "g"), Profile("2", "Loose"),
                Profile("3", "Orphan", groupId = "gone"), Profile("4", "Provider", "s"),
            ),
            selectedProfileId = "1", groups = listOf(ConfigGroup("g", "Manual")),
        )
        assertEquals("g", data.autoConnectGroup())
        assertEquals(listOf("1"), data.groupProfiles("g").map { it.id })
        assertEquals("manual", data.copy(selectedProfileId = "3").autoConnectGroup())
        assertEquals(listOf("2", "3"), data.groupProfiles("manual").map { it.id })
        assertEquals("s", data.copy(subscriptions = listOf(data.subscriptions.single().copy(autoConnect = true))).autoConnectGroup())
        for (group in data.serverGroups(ServerSort.NONE)) assertEquals(group.profiles, data.groupProfiles(group.id))
    }

    @Test fun filteringKeepsMatchingIdsAcrossLiveReorders() {
        val rows = listOf(
            Profile("1", "🇩🇪 Node"), Profile("2", "Test", address = "de.invalid"),
            Profile("3", "Node", description = "Germany"), Profile("4", "Other"),
        )
        assertEquals(setOf("1", "3"), rows.matchingServerIds("Germany"))
        assertEquals(setOf("1", "3"), rows.reversed().matchingServerIds("germany"))
        assertEquals(setOf("2"), rows.matchingServerIds("DE.invalid"))
        assertEquals(setOf("1"), rows.matchingServerIds("Герм"))
    }

    @Test fun ringStaysReachableAndYieldsRoomForServersAtLargeTextSizes() {
        assertEquals(80f, phonePowerSize(510f, 1.6f), 0.1f)
        assertEquals(216f, phonePowerSize(980f, 1f), 0.1f)
        org.junit.Assert.assertTrue(phonePowerSize(780f, 1.5f) < phonePowerSize(780f, 1f))
    }
}
