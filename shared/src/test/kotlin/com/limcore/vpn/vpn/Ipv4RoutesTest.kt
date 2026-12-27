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
        assertNull(Cidr.parse("+1.2.3.4"))
        assertNull(Cidr.parse("1.2.0000.4/16"))
        assertNull(Cidr.parse("1.2.3.4/+8"))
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

    @Test fun onlyTheDnsHostIsPutBackInsideAnExcludedNetwork() {
        val subnet = Cidr.parse("1.1.1.0/24")!!
        val dns = Cidr.parse("1.1.1.1")!!
        val excluded = listOf(dns, Cidr.parse("1.1.1.0/25")!!, subnet, subnet)
        val modern = Ipv4Routes.plan(excluded, "1.1.1.1", true)
        val legacy = Ipv4Routes.plan(excluded, "1.1.1.1", false)
        assertEquals(listOf(subnet), modern.excluded)
        assertEquals(listOf(Cidr(0, 0)), modern.included)
        assertEquals(dns, modern.dnsHost)
        assertEquals(dns, legacy.dnsHost)
        assertTrue(legacy.excluded.isEmpty())
        assertTrue(legacy.included.none { it.overlaps(subnet) })
        assertEquals((1L shl 32) - 256, legacy.included.sumOf { it.size })
        assertNull(Ipv4Routes.plan(excluded, "2.2.2.2", false).dnsHost)
        assertNull(Ipv4Routes.plan(excluded, "2.2.2.2", true).dnsHost)
        assertEquals(dns, Ipv4Routes.plan(listOf(dns), "1.1.1.1", true).dnsHost)
    }

    @Test fun duplicateNestedAndBoundaryExclusionsDoNotChangeTheResult() {
        val edges = listOf(Cidr(0, 32), Cidr(0xffffffffL, 32))
        val routes = Ipv4Routes.complement(edges.asReversed() + edges)
        assertEquals((1L shl 32) - 2, routes.sumOf { it.size })
        assertTrue(routes.all { it.address > 0 && it.end < 0xffffffffL })
        assertTrue(Ipv4Routes.complement(edges + Cidr(0, 0)).isEmpty())
    }

    @Test fun sortedTraversalMatchesFullSearchForMixedNetworks() {
        val random = kotlin.random.Random(1729)
        repeat(30) {
            val excluded = List(48) {
                val bits = random.nextInt(2, 33)
                val addr = random.nextLong(1L shl bits) shl (32 - bits)
                Cidr(addr, bits)
            }
            val expected = mutableListOf<Cidr>()
            fun visit(net: Cidr) {
                if (excluded.any(net::within)) return
                if (excluded.none(net::overlaps)) {
                    expected.add(net)
                    return
                }
                visit(Cidr(net.address, net.prefix + 1))
                visit(Cidr(net.address + net.size / 2, net.prefix + 1))
            }
            visit(Cidr(0, 0))
            assertEquals(expected, Ipv4Routes.complement(excluded.shuffled(random)))
        }
    }
}
