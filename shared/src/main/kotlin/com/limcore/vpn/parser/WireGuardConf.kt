package com.limcore.vpn.parser

import com.limcore.vpn.xray.ManualServer
import com.limcore.vpn.xray.WireGuard
import com.limcore.vpn.xray.WireGuardPeer

/** Import the data in a wg-quick file. Hooks, scripts and system routes are never executed. */
object WireGuardConf {
    private const val LIMIT = 64 * 1024
    private val repeatable = setOf("address", "dns", "allowedips")

    private fun lines(text: String) = text.removePrefix("\uFEFF").lineSequence()
        .map(WireGuard::uncomment).filter(String::isNotEmpty)

    private class Section {
        private val fields = mutableMapOf<String, StringBuilder>()

        operator fun get(key: String) = fields[key]?.toString()

        fun put(key: String, value: String) {
            val previous = fields[key]
            if (previous != null && key in repeatable) previous.append(',').append(value)
            else fields[key] = StringBuilder(value)
        }
    }

    internal fun looksLike(text: String): Boolean =
        text.firstOrNull() in setOf('[', '#', ';') && lines(text).firstOrNull().equals("[interface]", ignoreCase = true)

    /** Returns the Xray profile, or null if any required field or peer is invalid. */
    fun parse(text: String, name: String = "", forceAmnezia: Boolean = false): String? {
        if (text.length > LIMIT || text.toByteArray().size > LIMIT ||
            text.any { it.isISOControl() && it !in "\r\n\t" }) return null
        val iface = Section()
        val peers = mutableListOf<Section>()
        var section: Section? = null
        val options = mutableListOf<String>()
        for (line in lines(text)) {
            when {
                line.equals("[interface]", ignoreCase = true) -> {
                    if (section != null) return null
                    section = iface
                }
                line.equals("[peer]", ignoreCase = true) -> {
                    if (section == null) return null
                    section = Section()
                    peers.add(section)
                }
                else -> {
                    if (section == null || '=' !in line || line.startsWith('[')) return null
                    val key = line.substringBefore('=').trim().lowercase().replace("_", "").replace("-", "")
                    if (key.isEmpty()) return null
                    val value = line.substringAfter('=').trim()
                    val option = WireGuard.optionName(key)
                    if (option != null) {
                        if (section !== iface) return null
                        if (value.isNotEmpty()) options.add("$option=$value")
                    } else {
                        section.put(key, value)
                    }
                }
            }
        }
        val secretKey = iface["privatekey"]?.takeIf(WireGuard::validKey) ?: return null
        val addresses = iface["address"] ?: return null
        val defaults = ManualServer()
        val parsed = peers.map { peer ->
            val endpoint = peer["endpoint"]?.takeIf(WireGuard::validEndpoint) ?: return null
            val publicKey = peer["publickey"]?.takeIf(WireGuard::validKey) ?: return null
            val psk = peer["presharedkey"].orEmpty()
            if (psk.isNotEmpty() && !WireGuard.validKey(psk)) return null
            WireGuardPeer(endpoint, publicKey, psk, peer["allowedips"] ?: defaults.allowedIps, peer["persistentkeepalive"].orEmpty())
        }
        val first = parsed.firstOrNull() ?: return null
        val awg = forceAmnezia || options.isNotEmpty()
        val server = ManualServer(
            protocol = if (awg) ManualServer.AMNEZIAWG else ManualServer.WIREGUARD,
            name = name,
            address = first.endpoint.substringBeforeLast(':').removeSurrounding("[", "]"),
            port = first.endpoint.substringAfterLast(':'),
            secretKey = secretKey,
            localAddress = addresses,
            peerPublicKey = first.publicKey,
            preSharedKey = first.preSharedKey,
            reserved = iface["reserved"].orEmpty(),
            wgMtu = iface["mtu"] ?: defaults.wgMtu,
            allowedIps = first.allowedIps,
            wgKeepAlive = first.keepAlive,
            wgDns = iface["dns"].orEmpty(),
            wgAmnezia = options.joinToString("\n"),
            wgExtraPeers = parsed.drop(1),
        )
        return try {
            server.toConfig()
        } catch (_: ManualServer.InvalidException) {
            null
        }
    }
}
