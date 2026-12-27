package com.limcore.vpn.vpn

/** An IPv4 network, e.g. 192.168.0.0/16. */
data class Cidr(val address: Long, val prefix: Int) {
    val size: Long get() = 1L shl (32 - prefix)
    val end: Long get() = address + size - 1

    fun overlaps(other: Cidr) = address <= other.end && other.address <= end
    fun within(other: Cidr) = address >= other.address && end <= other.end

    override fun toString() = "${formatIp(address)}/$prefix"

    companion object {
        /** "10.0.0.0/8" or a single address "1.2.3.4"; null if invalid. */
        fun parse(text: String): Cidr? {
            val parts = text.trim().split('/')
            if (parts.size > 2) return null
            val ip = parseIp(parts[0]) ?: return null
            if (parts.size == 2 && parts[1].any { it !in '0'..'9' }) return null
            val prefix = if (parts.size == 2) parts[1].toIntOrNull() ?: return null else 32
            if (prefix !in 0..32) return null
            val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
            return Cidr(ip and mask, prefix)
        }

        private fun parseIp(text: String): Long? {
            val octets = text.split('.')
            if (octets.size != 4) return null
            return octets.fold(0L) { acc, octet ->
                if (octet.length !in 1..3 || octet.any { it !in '0'..'9' }) return null
                val value = octet.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
                (acc shl 8) or value.toLong()
            }
        }

        private fun formatIp(value: Long) = (3 downTo 0).joinToString(".") { ((value shr (it * 8)) and 0xFF).toString() }
    }
}

object Ipv4Routes {
    /** Private and link-local networks, bypassed with "Bypass LAN". */
    val LAN = listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16").mapNotNull(Cidr::parse)

    /** Specific DNS routes go last so even a matching /32 exclusion cannot hide the resolver. */
    data class Plan(val included: List<Cidr>, val excluded: List<Cidr>, val dnsHost: Cidr?)

    fun plan(excluded: List<Cidr>, dns: String, nativeExclusions: Boolean): Plan {
        val networks = disjoint(excluded)
        val host = Cidr.parse(dns)?.takeIf { it.prefix == 32 }
        val override = host?.takeIf { ip -> networks.any { ip.within(it) } }
        return if (nativeExclusions) Plan(listOf(Cidr(0, 0)), networks, override)
        else Plan(coverGaps(networks), emptyList(), override)
    }

    /** Larger prefixes at the same address precede their subnets. No repeated or nested routes. */
    private fun disjoint(networks: List<Cidr>): List<Cidr> {
        val sorted = networks.sortedWith(compareBy<Cidr> { it.address }.thenBy { it.prefix })
        return buildList {
            for (net in sorted) if (lastOrNull()?.let(net::within) != true) add(net)
        }
    }

    /** On older Android versions the builder accepts positive routes only. */
    fun complement(excluded: List<Cidr>): List<Cidr> = coverGaps(disjoint(excluded))

    private fun coverGaps(networks: List<Cidr>): List<Cidr> = buildList {
        // Traverse in address order. Once a prefix has been consumed it cannot overlap a later branch.
        var next = 0
        fun cover(net: Cidr) {
            val skip = networks.getOrNull(next)
            when {
                skip == null || !net.overlaps(skip) -> add(net)
                net.within(skip) -> next++
                else -> {
                    val half = net.prefix + 1
                    cover(Cidr(net.address, half))
                    cover(Cidr(net.address + (1L shl (32 - half)), half))
                }
            }
        }
        cover(Cidr(0, 0))
    }
}
