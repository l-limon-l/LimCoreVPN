package com.limcore.vpn.ui

import com.limcore.vpn.data.Profile

/** Confined to the serial dispatcher in [PingScheduler]. Completed probes stay reserved until their batch reaches the UI. */
internal class PingQueue {
    private val waiting = linkedMapOf<String, Profile>()
    private val results = mutableMapOf<String, Long>()
    private val previous = mutableMapOf<String, Long>()
    private val targets = mutableMapOf<String, Profile>()
    val isEmpty get() = waiting.isEmpty()

    fun subscriptionOf(id: String) = targets[id]?.subscriptionId

    fun add(profiles: List<Profile>, running: Set<String>): List<String> = buildList {
        for (profile in profiles) {
            val id = profile.id
            if (id in running || id in waiting || id in results) continue
            targets[id] = profile
            waiting[id] = profile
            add(id)
        }
    }

    fun next(): Profile? {
        val first = waiting.keys.firstOrNull() ?: return null
        return waiting.remove(first)
    }

    fun replaceWithSwipe(profile: Profile) {
        remove(profile.id)
        targets[profile.id] = profile
    }

    /** Updates may reuse ids by name even though the endpoint or credentials changed. */
    fun discardObsolete(profiles: List<Profile>): Set<String> {
        if (targets.isEmpty()) return emptySet()
        val stale = targets.keys.toMutableSet()
        for (profile in profiles) {
            val old = targets[profile.id] ?: continue
            if (old.subscriptionId == profile.subscriptionId &&
                old.outbound == profile.outbound && old.xrayJson == profile.xrayJson &&
                old.address == profile.address && old.port == profile.port) {
                stale.remove(profile.id)
                targets[profile.id] = profile
            }
        }
        for (id in stale) {
            remove(id)
            targets.remove(id)
            previous.remove(id)
        }
        return stale
    }

    fun remove(id: String) {
        waiting.remove(id)
        results.remove(id)
    }

    fun markPending(ids: List<String>, current: Map<String, Long?>): Map<String, Long?> =
        current.toMutableMap().apply {
            for (id in ids) {
                current[id]?.let { previous[id] = it }
                put(id, null)
            }
        }

    fun cancel(ids: List<String>, current: Map<String, Long?>): Map<String, Long?> {
        // Publish completed probes first, including those waiting for the UI batch.
        val next = mergeInto(current).toMutableMap()
        for (id in ids) {
            waiting.remove(id)
            if (next[id] != null) continue
            val old = previous.remove(id)
            if (old == null) {
                next.remove(id)
                targets.remove(id)
            } else next[id] = old
        }
        return next
    }

    fun complete(id: String, ms: Long) {
        results[id] = ms
    }

    fun mergeInto(current: Map<String, Long?>): Map<String, Long?> {
        if (results.isEmpty()) return current
        val updated = current + results
        results.keys.forEach { previous.remove(it) }
        results.clear()
        return updated
    }
}
