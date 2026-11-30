package com.limcore.vpn.parser

import com.limcore.vpn.xray.ManualServer
import java.net.URLDecoder

/**
 * Share links of protocols [com.limcore.vpn.data.Outbound] doesn't model: hysteria2:// / hy2://
 * ([Hysteria2Link]), socks:// / socks5:// and wireguard:// / wg://. Each becomes a [ManualServer]
 * and is stored as its Xray JSON, like a server typed in by hand.
 */
object ManualLinks {

    private val SOCKS = setOf("socks", "socks5")
    private val WIREGUARD = setOf("wireguard", "wg")

    fun isLink(line: String): Boolean {
        val scheme = line.trim().substringBefore("://", "").lowercase()
        return Hysteria2Link.isLink(line.trim()) || scheme in SOCKS || scheme in WIREGUARD
    }

    /** The server, or null for an unsupported or malformed link. */
    fun parse(link: String): ManualServer? {
        val text = link.trim()
        val scheme = text.substringBefore("://", "").lowercase()
        return try {
            when {
                Hysteria2Link.isLink(text) -> Hysteria2Link.parse(text)
                scheme in SOCKS -> socks(text)
                scheme in WIREGUARD -> wireGuard(text)
                else -> null
            }
        } catch (_: RuntimeException) {
            null
        }
    }

    /** The parts of scheme://[userinfo@]host:port[/][?query][#name]. */
    private class Parts(val userInfo: String?, val host: String, val port: String, val query: Map<String, String>, val name: String)

    private fun split(link: String): Parts? {
        var rest = link.substringAfter("://")
        val name = decode(rest.substringAfter('#', ""))
        rest = rest.substringBefore('#')
        val query = rest.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate {
            decode(it.substringBefore('=')).lowercase() to decode(it.substringAfter('=', ""))
        }
        rest = rest.substringBefore('?').trimEnd('/')
        val userInfo = if ('@' in rest) rest.substringBeforeLast('@') else null
        val hostPort = rest.substringAfterLast('@')
        val (host, port) = when {
            hostPort.startsWith("[") -> hostPort.substringAfter('[').substringBefore(']') to hostPort.substringAfter("]", "").removePrefix(":")
            hostPort.count { it == ':' } == 1 -> hostPort.substringBefore(':') to hostPort.substringAfter(':')
            else -> hostPort to ""
        }
        if (host.isBlank() || port.toIntOrNull()?.takeIf { it in 1..65535 } == null) return null
        return Parts(userInfo, host, port, query, name)
    }

    /**
     * socks://user:pass@host:port#name, with the user info plain, percent-encoded or base64 (v2rayN),
     * and v2rayN's older socks://base64(user:pass@host:port)#name.
     */
    private fun socks(link: String): ManualServer? {
        val body = link.substringAfter("://")
        val normalized = if ('@' !in body.substringBefore('#') && ':' !in body.substringBefore('#').substringBefore('?')) {
            val decoded = decodeBase64OrNull(body.substringBefore('#')) ?: return null
            "socks://$decoded" + body.substringAfter('#', "").let { if (it.isEmpty()) "" else "#$it" }
        } else {
            link
        }
        val parts = split(normalized) ?: return null
        val credentials = parts.userInfo?.let { raw ->
            val plain = decode(raw)
            if (':' in plain) plain else decodeBase64OrNull(raw)?.takeIf { ':' in it } ?: plain
        }.orEmpty()
        return ManualServer(
            protocol = ManualServer.SOCKS,
            name = parts.name,
            address = parts.host,
            port = parts.port,
            user = credentials.substringBefore(':'),
            secret = credentials.substringAfter(':', ""),
        )
    }

    /**
     * wireguard://privateKey@host:port?publickey=…&address=10.0.0.2/32,fd00::2/128&reserved=1,2,3&mtu=1280
     * &presharedkey=…&allowedips=…#name (the v2rayN / sing-box form; a few spellings of each key).
     */
    private fun wireGuard(link: String): ManualServer? {
        val parts = split(link) ?: return null
        fun param(vararg names: String) = names.firstNotNullOfOrNull { parts.query[it]?.takeIf(String::isNotBlank) }.orEmpty()
        val secretKey = decode(parts.userInfo.orEmpty()).ifEmpty { param("privatekey", "private_key", "secretkey") }
        val publicKey = param("publickey", "public_key", "peer_public_key", "peerpublickey", "pbk")
        if (secretKey.isBlank() || publicKey.isBlank()) return null
        val defaults = ManualServer()
        return ManualServer(
            protocol = ManualServer.WIREGUARD,
            name = parts.name,
            address = parts.host,
            port = parts.port,
            secretKey = secretKey,
            peerPublicKey = publicKey,
            preSharedKey = param("presharedkey", "pre_shared_key", "psk"),
            localAddress = param("address", "ip", "local_address", "localaddress").ifEmpty { defaults.localAddress },
            reserved = reserved(param("reserved")),
            wgMtu = param("mtu").ifEmpty { defaults.wgMtu },
            allowedIps = param("allowedips", "allowed_ips").ifEmpty { defaults.allowedIps },
        )
    }

    /** "1,2,3", or the three bytes as base64 (Cloudflare WARP's client_id). */
    private fun reserved(value: String): String {
        if (value.isBlank() || value.split(',').all { it.trim().toIntOrNull() != null }) return value
        val bytes = runCatching { java.util.Base64.getDecoder().decode(value.trim()) }.getOrNull() ?: return ""
        return bytes.joinToString(",") { (it.toInt() and 0xFF).toString() }
    }

    /** Percent-decoding that keeps '+' (base64 keys carry it). */
    private fun decode(text: String): String =
        runCatching { URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") }.getOrDefault(text)
}
