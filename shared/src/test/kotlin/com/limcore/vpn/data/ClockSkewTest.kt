package com.limcore.vpn.data

import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClockSkewTest {
    private val server = ZonedDateTime.of(2026, 10, 16, 15, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

    @Test
    fun readsTheDateHeader() {
        assertEquals(0L, SubscriptionFetcher.clockSkewSeconds("Fri, 16 Oct 2026 15:00:00 GMT", server))
        assertEquals(600L, SubscriptionFetcher.clockSkewSeconds("Fri, 16 Oct 2026 14:50:00 GMT", server))
        assertEquals(-330L, SubscriptionFetcher.clockSkewSeconds("Fri, 16 Oct 2026 15:05:30 GMT", server))
        assertEquals(0L, SubscriptionFetcher.clockSkewSeconds("Fri, 16 Oct 2026 18:00:00 +0300", server))
    }

    @Test
    fun ignoresWhatIsntADate() {
        assertNull(SubscriptionFetcher.clockSkewSeconds("", server))
        assertNull(SubscriptionFetcher.clockSkewSeconds("yesterday", server))
    }
}
