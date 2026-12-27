package com.limcore.vpn.ui

import com.limcore.vpn.data.Profile
import org.junit.Assert.*
import org.junit.Test

class PingQueueTest {
    @Test fun cancelKeepsFinishedResultsRestoresOldValuesAndLeavesOtherGroupsRunning() {
        val queue = PingQueue()
        val profiles = listOf("done", "running", "queued", "other").map { Profile(it, it) }
        val ids = queue.add(profiles, emptySet())
        val pending = queue.markPending(ids, mapOf("done" to 100L, "running" to 75L))
        queue.complete(queue.next()!!.id, 12L)
        assertEquals("running", queue.next()!!.id)
        val after = queue.cancel(ids.take(3), pending)
        assertEquals(mapOf("done" to 12L, "running" to 75L, "other" to null), after)
        assertEquals("other", queue.next()!!.id)
        assertEquals(ids.take(3), queue.add(profiles.take(3), emptySet()))
    }

    @Test fun bulkChecksKeepOrderAndPublishOneImmutableBatch() {
        val queue = PingQueue()
        val profiles = List(10000) { Profile(it.toString(), "Test") }
        val ids = queue.add(profiles, setOf("0"))
        assertEquals(9999, ids.size)
        assertTrue(queue.add(profiles, setOf("0")).isEmpty())
        val pending: Map<String, Long?> = ids.associateWith { null }
        for (id in ids) {
            assertEquals(id, queue.next()?.id)
            queue.complete(id, id.toLong())
        }
        assertTrue(queue.isEmpty)
        assertTrue(queue.add(profiles, setOf("0")).isEmpty())
        val done = queue.mergeInto(pending)
        assertTrue(pending.values.all { it == null })
        assertTrue(ids.all { done[it] == it.toLong() })
        assertSame(done, queue.mergeInto(done))
    }

    @Test fun swipeReplacesQueuedOrUnpublishedResult() {
        val queue = PingQueue()
        queue.add(listOf(Profile("1", "A"), Profile("2", "B")), emptySet())
        queue.complete(queue.next()!!.id, 100)
        queue.remove("1")
        queue.remove("2")
        assertNull(queue.next())
        val current = mapOf<String, Long?>("1" to null, "2" to null)
        assertSame(current, queue.mergeInto(current))
        queue.complete("1", 42)
        assertEquals(42L, queue.mergeInto(current)["1"])
    }

    @Test fun refreshDropsRemovedAndRetargetedProbesButKeepsRenames() {
        val q = PingQueue()
        val rows = List(3) { Profile("$it", "server", address = "one.test", port = 443) }
        val pending = q.markPending(q.add(rows, emptySet()), emptyMap())
        q.complete(q.next()!!.id, 19L)
        q.complete(q.next()!!.id, 28L)
        val stale = q.discardObsolete(listOf(rows[0].copy(name = "new"), rows[1].copy(port = 8443)))
        assertEquals(setOf("1", "2"), stale)
        assertTrue(q.isEmpty)
        assertEquals(mapOf("0" to 19L), q.mergeInto(pending - stale))
        assertEquals(listOf("1", "2"), q.add(rows.drop(1), emptySet()))
    }
}
