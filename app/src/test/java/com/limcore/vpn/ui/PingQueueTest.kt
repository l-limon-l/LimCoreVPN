package com.limcore.vpn.ui

import com.limcore.vpn.data.Profile
import org.junit.Assert.*
import org.junit.Test

class PingQueueTest {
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
}
