package com.limcore.vpn.vpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

object Pinger {
    const val FAILED = -1L

    /** TCP handshake time to host:port in ms (DNS lookup excluded), or [FAILED]. */
    suspend fun tcpPing(host: String, port: Int, timeoutMs: Int = 3000): Long = withContext(Dispatchers.IO) {
        if (host.isEmpty() || port !in 1..65535) return@withContext FAILED
        try {
            val address = InetAddress.getByName(host)
            Socket().use { socket ->
                val start = System.nanoTime()
                socket.connect(InetSocketAddress(address, port), timeoutMs)
                (System.nanoTime() - start) / 1_000_000
            }
        } catch (_: Exception) {
            FAILED
        }
    }
}
