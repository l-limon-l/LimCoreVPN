package com.limcore.vpn.parser

import com.limcore.vpn.xray.ManualServer
import java.net.URLDecoder

/**
 * hysteria2:// (or hy2://) share links, the format of the Hysteria 2 project:
 * hysteria2://auth@host:port[,ports]/?sni=…&insecure=1&obfs=salamander&obfs-password=…&pinSHA256=…&mport=…#name.
 * Xray has no plain outbound for them in [com.limcore.vpn.data.Outbound], so a link becomes a
 * [ManualServer] and is stored as its Xray JSON (obfuscation and port hopping are UDP masks).
 */
object Hysteria2Link {

    private val SCHEMES = setOf("hysteria2", "hy2")

    fun isLink(line: String): Boolean = line.substringBefore("://", "").lowercase() in SCHEMES

    /** The server, or null for a malformed link. */
    fun parse(link: String): ManualServer? {
        val text = link.trim()
        if (!isLink(text)) return null
        var rest = text.substringAfter("://")
        val name = rest.substringAfter('#', "").let(::decode)
        rest = rest.substringBefore('#')
        val query = rest.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate {
            decode(it.substringBefore('=')) to decode(it.substringAfter('=', ""))
        }
        rest = rest.substringBefore('?').trimEnd('/')
        val auth = if ('@' in rest) decode(rest.substringBeforeLast('@')) else ""
        val hostPort = rest.substringAfterLast('@')
        val (host, ports) = if (hostPort.startsWith("[")) {
            hostPort.substringAfter('[').substringBefore(']') to hostPort.substringAfter("]", "").removePrefix(":")
        } else if (hostPort.count { it == ':' } == 1) {
            hostPort.substringBefore(':') to hostPort.substringAfter(':')
        } else {
            hostPort to ""
        }
        if (host.isBlank()) return null
        // "443,20000-30000": several ports (or ranges) are Hysteria's port hopping; the first one is dialled.
        val firstPort = ports.split(',', '-').firstOrNull()?.trim().orEmpty().ifEmpty { "443" }
        if (firstPort.toIntOrNull()?.takeIf { it in 1..65535 } == null) return null
        val hop = query["mport"]?.takeIf { it.isNotBlank() } ?: ports.takeIf { ',' in it || '-' in it }.orEmpty()
        val obfs = query["obfs"].orEmpty()
        if (obfs.isNotEmpty() && obfs != "salamander") return null
        return ManualServer(
            protocol = ManualServer.HYSTERIA,
            name = name,
            address = host,
            port = firstPort,
            secret = auth,
            sni = query["sni"].orEmpty().ifEmpty { query["peer"].orEmpty() },
            allowInsecure = query["insecure"] == "1" || query["allowInsecure"] == "1",
            alpn = query["alpn"].orEmpty(),
            fingerprint = query["fp"].orEmpty(),
            pinnedPeerCertSha256 = query["pinSHA256"].orEmpty().replace(":", "").lowercase(),
            obfsPassword = if (obfs == "salamander") query["obfs-password"].orEmpty() else "",
            hopPorts = hop,
            hopInterval = query["hop-interval"]?.removeSuffix("s")?.takeIf { it.isNotBlank() } ?: "30",
        )
    }

    private fun decode(text: String): String = runCatching { URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") }.getOrDefault(text)
}
