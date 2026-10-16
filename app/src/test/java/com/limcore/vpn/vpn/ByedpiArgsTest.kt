package com.limcore.vpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Test

class ByedpiArgsTest {
    @Test
    fun `splits on spaces and keeps quoted parts together`() {
        assertEquals(listOf("--disorder", "1", "--auto=torst", "--tlsrec", "1+s"), Byedpi.splitArgs("  --disorder 1  --auto=torst --tlsrec 1+s "))
        assertEquals(listOf("--fake-data", ":GET / HTTP/1.1", ""), Byedpi.splitArgs("--fake-data ':GET / HTTP/1.1' \"\""))
    }
}
