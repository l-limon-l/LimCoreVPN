package com.limcore.vpn.ui

import com.limcore.vpn.data.Profile

/** Main-thread queue. Completed probes stay reserved until their batch reaches the UI. */
internal class PingQueue {
    private val waiting = linkedMapOf<String, Profile>()
    private val results = mutableMapOf<String, Long>()
    val isEmpty get() = waiting.isEmpty()

    fun add(profiles: List<Profile>, running: Set<String>): List<String> = buildList {
        for (profile in profiles) {
            val id = profile.id
            if (id in running || id in waiting || id in results) continue
            waiting[id] = profile
            add(id)
        }
    }

    fun next(): Profile? {
        val first = waiting.keys.firstOrNull() ?: return null
        return waiting.remove(first)
    }

    fun remove(id: String) {
        waiting.remove(id)
        results.remove(id)
    }

    fun complete(id: String, ms: Long) {
        results[id] = ms
    }

    fun mergeInto(current: Map<String, Long?>): Map<String, Long?> {
        if (results.isEmpty()) return current
        val updated = current + results
        results.clear()
        return updated
    }
}
