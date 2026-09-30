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
            val prefix = if (parts.size == 2) parts[1].toIntOrNull() ?: return null else 32
            if (prefix !in 0..32) return null
            val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
            return Cidr(ip and mask, prefix)
        }

        private fun parseIp(text: String): Long? {
            val octets = text.split('.')
            if (octets.size != 4) return null
            return octets.fold(0L) { acc, octet ->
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

    /**
     * Routes covering all of IPv4 except [excluded], as few prefixes as possible.
     * VpnService.Builder.excludeRoute exists only from Android 13, so we route the rest.
     */
    fun complement(excluded: List<Cidr>): List<Cidr> {
        val result = mutableListOf<Cidr>()
        fun cover(net: Cidr) {
            when {
                excluded.any { net.within(it) } -> Unit
                excluded.none { it.overlaps(net) } -> result += net
                else -> {
                    val half = net.prefix + 1
                    cover(Cidr(net.address, half))
                    cover(Cidr(net.address + (1L shl (32 - half)), half))
                }
            }
        }
        cover(Cidr(0, 0))
        return result
    }
}
