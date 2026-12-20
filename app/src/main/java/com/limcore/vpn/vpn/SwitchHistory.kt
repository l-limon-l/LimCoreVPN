package com.limcore.vpn.vpn

import com.limcore.vpn.data.Profile

/** Times use elapsedRealtime so clock corrections cannot reset the limits. */
internal class SwitchHistory {
    private val switches = ArrayDeque<Pair<String, Long>>()

    @Synchronized
    fun allowed(now: Long): Boolean {
        while (switches.isNotEmpty() && now - switches.first().second >= 3_600_000) switches.removeFirst()
        return switches.size < 5 && (switches.isEmpty() || now - switches.last().second >= 120_000)
    }

    @Synchronized
    fun record(id: String, now: Long) {
        switches.addLast(id to now)
    }

    @Synchronized
    fun candidates(current: Profile, profiles: List<Profile>, now: Long): List<Profile> {
        val excluded = switches.filter { now - it.second < 600_000 }.map { it.first }.toSet()
        return profiles.filter {
            it.id != current.id && it.id !in excluded && !it.isBalancer &&
                (it.outbound != null || !it.xrayJson.isNullOrBlank()) &&
                it.subscriptionId == current.subscriptionId &&
                (current.subscriptionId != null || it.groupId == current.groupId)
        }.shuffled().take(8)
    }
}
