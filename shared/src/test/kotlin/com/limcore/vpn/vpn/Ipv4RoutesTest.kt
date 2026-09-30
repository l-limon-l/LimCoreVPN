package com.limcore.vpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ipv4RoutesTest {
    @Test
    fun `parses networks and normalizes host bits`() {
        assertEquals("10.0.0.0/8", Cidr.parse("10.1.2.3/8").toString())
        assertEquals("1.2.3.4/32", Cidr.parse(" 1.2.3.4 ").toString())
        assertNull(Cidr.parse("300.1.1.1/8"))
        assertNull(Cidr.parse("10.0.0.0/33"))
        assertNull(Cidr.parse("example.com"))
    }

    @Test
    fun `nothing excluded routes everything`() {
        assertEquals(listOf("0.0.0.0/0"), Ipv4Routes.complement(emptyList()).map { it.toString() })
    }

    @Test
    fun `complement covers exactly everything outside the exclusions`() {
        val excluded = Ipv4Routes.LAN + listOfNotNull(Cidr.parse("8.8.8.8"))
        val routes = Ipv4Routes.complement(excluded)
        // Disjoint from the exclusions and from each other, and together with them the whole space.
        routes.forEach { r -> assertTrue("$r overlaps an exclusion", excluded.none { it.overlaps(r) }) }
        val sorted = routes.sortedBy { it.address }
        sorted.zipWithNext().forEach { (a, b) -> assertTrue("$a overlaps $b", a.end < b.address) }
        assertEquals(1L shl 32, routes.sumOf { it.size } + excluded.sumOf { it.size })
        assertTrue(routes.any { it.toString() == "11.0.0.0/8" })
        assertTrue(routes.size < 100)
    }
}
