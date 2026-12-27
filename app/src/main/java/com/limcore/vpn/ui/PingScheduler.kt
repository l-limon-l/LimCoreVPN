package com.limcore.vpn.ui

import com.limcore.vpn.data.Profile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * One serial dispatcher owns all mutable queue state. Probes suspend while the
 * native pool works. Only snapshots (at most once per 120 ms for a sweep) cross
 * into Compose, so the next ten probes never wait for the UI to render a frame.
 */
internal class PingScheduler(
    parent: CoroutineScope,
    private val parallelism: Int,
    private val measure: suspend (profile: Profile, interactive: Boolean) -> Long,
) {
    private val scope = CoroutineScope(parent.coroutineContext + Dispatchers.Default.limitedParallelism(1))
    private val values = MutableStateFlow<Map<String, Long?>>(emptyMap())
    val pings = values.asStateFlow()
    private val jobs = mutableMapOf<String, Job>()
    private val interactiveIds = mutableSetOf<String>()
    private val queue = PingQueue()
    private var flushJob: Job? = null

    /** Completion means every id is registered, including ones already being measured. */
    fun enqueue(profiles: List<Profile>) = scope.launch {
        val added = queue.add(profiles, jobs.keys)
        if (added.isEmpty()) return@launch
        values.value = queue.markPending(added, values.value)
        pump()
    }

    fun swipe(profile: Profile) = scope.launch {
        if (!interactiveIds.add(profile.id)) return@launch
        queue.replaceWithSwipe(profile)
        jobs.remove(profile.id)?.cancel()
        values.value = queue.markPending(listOf(profile.id), values.value)
        start(profile, interactive = true)
        pump()
    }

    fun cancel(ids: List<String>) = scope.launch {
        ids.forEach(::detach)
        values.value = queue.cancel(ids, values.value)
        pump()
    }

    fun discardObsolete(profiles: List<Profile>) = scope.launch {
        val stale = queue.discardObsolete(profiles)
        if (stale.isEmpty()) return@launch
        stale.forEach(::detach)
        values.value = values.value - stale
        pump()
    }

    private fun detach(id: String) {
        interactiveIds.remove(id)
        // A late native result cannot overwrite a retry, even for the same profile.
        jobs.remove(id)?.cancel()
    }

    private fun pump() {
        while (scope.isActive && jobs.size - interactiveIds.size < parallelism) {
            start(queue.next() ?: break, interactive = false)
        }
    }

    private fun publish() {
        flushJob = null
        values.value = queue.mergeInto(values.value)
    }

    private fun start(profile: Profile, interactive: Boolean) {
        val id = profile.id
        lateinit var task: Job
        task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = measure(profile, interactive)
                if (jobs[id] !== task) return@launch
                queue.complete(id, result)
                if (interactive || (jobs.size == 1 && queue.isEmpty)) {
                    flushJob?.cancel()
                    publish()
                } else if (flushJob == null) {
                    flushJob = scope.launch {
                        delay(120)
                        publish()
                    }
                }
            } finally {
                if (jobs[id] === task) {
                    jobs.remove(id)
                    interactiveIds.remove(id)
                    pump()
                }
            }
        }
        jobs[id] = task
        task.start()
    }
}
