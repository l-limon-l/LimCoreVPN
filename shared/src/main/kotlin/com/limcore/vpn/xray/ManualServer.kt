package com.limcore.vpn.xray

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Happ's manual entry ("Ручной ввод"): a server typed in field by field. [toConfig] turns
 * it into an Xray config with one proxy outbound, stored like any JSON profile. Every
 * field is text as typed; blank ones are left out so Xray's defaults apply.
 */
@Serializable
data class ManualServer(
    val protocol: String = VLESS,
    val name: String = "",
    val address: String = "",
    val port: String = "443",
    /** UUID (VLESS, VMess), password (Trojan, Shadowsocks, Socks) or auth (Hysteria). */
    val secret: String = "",
    val flow: String = "",
    /** VLESS encryption, VMess security or Shadowsocks method. */
    val encryption: String = "",
    val user: String = "",
    /** Shadowsocks: UDP over TCP («UDP через TCP»). */
    val uot: Boolean = false,
    // WireGuard.
    val secretKey: String = "",
    val localAddress: String = "10.0.0.2/32",
    val peerPublicKey: String = "",
    val preSharedKey: String = "",
    val reserved: String = "",
    val wgMtu: String = "1420",
    val allowedIps: String = "0.0.0.0/0, ::/0",
    val wgKeepAlive: String = "",
    val wgDns: String = "",
    /** AmneziaWG [Interface] options, one key = value per line. */
    val wgAmnezia: String = "",
    /** Additional peers from a .conf file share the same interface and AWG options. */
    val wgExtraPeers: List<WireGuardPeer> = emptyList(),
    // Hysteria2: Salamander obfuscation, port hopping ("20000-50000", "443,8443") every [hopInterval]
    // seconds ("30" or "25-35"), how long an idle UDP session lives (2…600 s).
    val obfsPassword: String = "",
    val hopPorts: String = "",
    val hopInterval: String = "30",
    val udpIdleTimeout: String = "",
    // Transport.
    val network: String = "tcp",
    val headerType: String = "none",
    val host: String = "",
    val path: String = "",
    val xhttpMode: String = "auto",
    val xhttpExtra: String = "",
    val serviceName: String = "",
    val authority: String = "",
    val multiMode: Boolean = false,
    val kcpMtu: String = "",
    val kcpTti: String = "",
    val kcpCwndMultiplier: String = "",
    val kcpMaxSendingWindow: String = "",
    val finalMask: String = "",
    // TLS / REALITY.
    val security: String = "none",
    val sni: String = "",
    val fingerprint: String = "",
    val alpn: String = "",
    val allowInsecure: Boolean = false,
    val pinnedPeerCertSha256: String = "",
    val verifyPeerCertByName: String = "",
    val echConfigList: String = "",
    val publicKey: String = "",
    val shortId: String = "",
    val spiderX: String = "",
    val mldsa65Verify: String = "",
    /** Custom: an outbound object, or a whole config with "outbounds". */
    val customJson: String = "",
) {
    /** What's wrong with a field; the form shows a message for it. */
    enum class Problem { ADDRESS, PORT, SECRET, KEYS, NUMBER, JSON, AMNEZIA }

    class InvalidException(val problem: Problem) : IllegalArgumentException(problem.name)

    val hasTransport get() = protocol in TRANSPORT_PROTOCOLS
    val hasSecurity get() = protocol in TRANSPORT_PROTOCOLS || protocol == HYSTERIA

    /** The Xray config (as text) this server is stored as; throws [InvalidException]. */
    fun toConfig(): String {
        if (protocol == CUSTOM) return customConfig()
        if (address.isBlank()) fail(Problem.ADDRESS)
        val portNumber = port.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: fail(Problem.PORT)
        return buildJsonObject {
            put("remarks", name.trim().ifEmpty { "${address.trim()}:$portNumber" })
            putJsonArray("outbounds") {
                add(outbound(portNumber))
                addJsonObject {
                    put("tag", "direct")
                    put("protocol", "freedom")
                }
                addJsonObject {
                    put("tag", "block")
                    put("protocol", "blackhole")
                }
            }
        }.toString()
    }

    private fun outbound(port: Int): JsonObject = buildJsonObject {
        val address = address.trim()
        put("tag", "proxy")
        put("protocol", if (protocol == AMNEZIAWG) WIREGUARD else protocol)
        putJsonObject("settings") {
            when (protocol) {
                VLESS -> putJsonArray("vnext") {
                    addJsonObject {
                        put("address", address)
                        put("port", port)
                        putJsonArray("users") {
                            addJsonObject {
                                put("id", required(secret))
                                put("encryption", encryption.trim().ifEmpty { "none" })
                                if (flow.isNotBlank()) put("flow", flow.trim())
                            }
                        }
                    }
                }
                VMESS -> putJsonArray("vnext") {
                    addJsonObject {
                        put("address", address)
                        put("port", port)
                        putJsonArray("users") {
                            addJsonObject {
                                put("id", required(secret))
                                put("security", encryption.trim().ifEmpty { "auto" })
                            }
                        }
                    }
                }
                TROJAN -> putJsonArray("servers") {
                    addJsonObject {
                        put("address", address)
                        put("port", port)
                        put("password", required(secret))
                    }
                }
                SHADOWSOCKS -> putJsonArray("servers") {
                    addJsonObject {
                        put("address", address)
                        put("port", port)
                        put("method", encryption.trim().ifEmpty { SS_METHODS.first() })
                        put("password", required(secret))
                        if (uot) put("uot", true)
                    }
                }
                SOCKS -> putJsonArray("servers") {
                    addJsonObject {
                        put("address", address)
                        put("port", port)
                        if (user.isNotBlank()) {
                            putJsonArray("users") {
                                addJsonObject {
                                    put("user", user.trim())
                                    put("pass", secret.trim())
                                }
                            }
                        }
                    }
                }
                WIREGUARD, AMNEZIAWG -> wireGuard(address, port)
                HYSTERIA -> {
                    put("version", 2)
                    put("address", address)
                    put("port", port)
                }
            }
        }
        if (protocol != WIREGUARD && protocol != AMNEZIAWG) put("streamSettings", streamSettings())
    }

    private fun JsonObjectBuilder.wireGuard(address: String, port: Int) {
        val awg = protocol == AMNEZIAWG
        if (secretKey.isBlank() || awg && !WireGuard.validKey(secretKey.trim())) fail(Problem.KEYS)
        put("secretKey", secretKey.trim())
        val addresses = list(localAddress)
        if (addresses.isEmpty() || !addresses.all(WireGuard::validAddress)) fail(Problem.ADDRESS)
        putJsonArray("address") { addresses.forEach { add(it) } }
        val dns = list(wgDns).filter(WireGuard::ipLiteral)
        if (dns.isNotEmpty()) putJsonArray("remoteDNS") { dns.forEach { add(it) } }
        val endpoint = if (':' in address && !address.startsWith("[")) "[$address]:$port" else "$address:$port"
        putJsonArray("peers") {
            add(WireGuardPeer(endpoint, peerPublicKey.trim(), preSharedKey.trim(), allowedIps, wgKeepAlive).toJson(awg))
            wgExtraPeers.forEach { add(it.toJson(strict = true)) }
        }
        val mtu = number(wgMtu)
        mtu?.let {
            if (it !in 576..(if (awg) 1900 else 65535)) fail(Problem.NUMBER)
            put("mtu", it)
        }
        if (reserved.isNotBlank()) {
            val bytes = WireGuard.reserved(reserved.trim()) ?: fail(Problem.NUMBER)
            if (awg && bytes.any { it != 0 }) fail(Problem.AMNEZIA)
            if (!awg) putJsonArray("reserved") { bytes.forEach { add(it) } }
        }
        if (awg) {
            put("noKernelTun", true)
            put("amnezia", WireGuard.amnezia(wgAmnezia, mtu ?: 1420))
        }
    }

    private fun streamSettings(): JsonObject = buildJsonObject {
        val network = if (protocol == HYSTERIA) HYSTERIA else network
        val security = if (protocol == HYSTERIA) "tls" else security
        put("network", network)
        put("security", security)
        when (security) {
            "tls" -> putJsonObject("tlsSettings") {
                if (sni.isNotBlank()) put("serverName", sni.trim())
                if (fingerprint.isNotBlank()) put("fingerprint", fingerprint.trim())
                val alpnList = list(alpn).ifEmpty { if (protocol == HYSTERIA) listOf("h3") else emptyList() }
                if (alpnList.isNotEmpty()) putJsonArray("alpn") { alpnList.forEach { add(it) } }
                if (allowInsecure) put("allowInsecure", true)
                if (pinnedPeerCertSha256.isNotBlank()) put("pinnedPeerCertSha256", pinnedPeerCertSha256.trim())
                if (verifyPeerCertByName.isNotBlank()) put("verifyPeerCertByName", verifyPeerCertByName.trim())
                if (echConfigList.isNotBlank()) put("echConfigList", echConfigList.trim())
            }
            "reality" -> putJsonObject("realitySettings") {
                put("serverName", sni.trim())
                put("fingerprint", fingerprint.trim().ifEmpty { "chrome" })
                put("publicKey", required(publicKey))
                put("shortId", shortId.trim())
                if (spiderX.isNotBlank()) put("spiderX", spiderX.trim())
                if (mldsa65Verify.isNotBlank()) put("mldsa65Verify", mldsa65Verify.trim())
            }
        }
        when (network) {
            "tcp" -> if (headerType == "http") {
                putJsonObject("tcpSettings") {
                    putJsonObject("header") {
                        put("type", "http")
                        putJsonObject("request") {
                            putJsonArray("path") { add(path.trim().ifEmpty { "/" }) }
                            val hosts = list(host)
                            if (hosts.isNotEmpty()) putJsonObject("headers") { putJsonArray("Host") { hosts.forEach { add(it) } } }
                        }
                    }
                }
            }
            "kcp" -> putJsonObject("kcpSettings") {
                number(kcpMtu)?.let { put("mtu", it) }
                number(kcpTti)?.let { put("tti", it) }
                number(kcpCwndMultiplier)?.let { put("cwndMultiplier", it) }
                number(kcpMaxSendingWindow)?.let { put("maxSendingWindow", it) }
            }
            "ws", "httpupgrade" -> putJsonObject(if (network == "ws") "wsSettings" else "httpupgradeSettings") {
                put("path", path.trim().ifEmpty { "/" })
                if (host.isNotBlank()) put("host", host.trim())
            }
            "xhttp" -> putJsonObject("xhttpSettings") {
                put("path", path.trim().ifEmpty { "/" })
                if (host.isNotBlank()) put("host", host.trim())
                put("mode", xhttpMode.ifEmpty { "auto" })
                if (xhttpExtra.isNotBlank()) put("extra", jsonObject(xhttpExtra))
            }
            "grpc" -> putJsonObject("grpcSettings") {
                put("serviceName", serviceName.trim())
                if (authority.isNotBlank()) put("authority", authority.trim())
                if (multiMode) put("multiMode", true)
            }
            HYSTERIA -> putJsonObject("hysteriaSettings") {
                put("version", 2)
                put("auth", required(secret))
                number(udpIdleTimeout)?.let { if (it !in 2..600) fail(Problem.NUMBER) else put("udpIdleTimeout", it) }
            }
        }
        finalMask(network)?.let { put("finalmask", it) }
    }

    /**
     * The typed FinalMask, plus mKCP's header type: this Xray moved the legacy kcp headers
     * into an "mkcp-legacy" UDP mask.
     */
    private fun finalMask(network: String): JsonObject? {
        val typed = if (finalMask.isNotBlank()) jsonObject(finalMask) else null
        if (network == HYSTERIA) return hysteriaMasks(typed)
        if (network != "kcp" || headerType == "none") return typed
        val kcpHeader = buildJsonObject {
            put("type", "mkcp-legacy")
            putJsonObject("settings") {
                put("header", headerType)
                if (headerType == "dns" && host.isNotBlank()) put("value", host.trim())
            }
        }
        val udp = listOf(kcpHeader) + ((typed?.get("udp") as? JsonArray).orEmpty())
        return JsonObject((typed ?: JsonObject(emptyMap())) + ("udp" to JsonArray(udp)))
    }

    /** Hysteria2's obfuscation and port hopping are Xray UDP masks ("salamander", "udphop"), before any typed ones. */
    private fun hysteriaMasks(typed: JsonObject?): JsonObject? {
        val masks = buildList {
            if (obfsPassword.isNotBlank()) add(buildJsonObject {
                put("type", "salamander")
                putJsonObject("settings") { put("password", obfsPassword.trim()) }
            })
            if (hopPorts.isNotBlank()) add(buildJsonObject {
                put("type", "udphop")
                putJsonObject("settings") {
                    put("mode", "intervalRemote")
                    put("remotePorts", hopPorts.replace(" ", ""))
                    put("interval", hopInterval.trim().ifEmpty { "30" })
                }
            })
        }
        if (masks.isEmpty()) return typed
        val udp = masks + ((typed?.get("udp") as? JsonArray).orEmpty())
        return JsonObject((typed ?: JsonObject(emptyMap())) + ("udp" to JsonArray(udp)))
    }

    private fun customConfig(): String {
        val root = jsonObject(customJson)
        if ("outbounds" in root) return root.toString()
        val outbound = if ("tag" in root) root else JsonObject(root + ("tag" to JsonPrimitive("proxy")))
        return buildJsonObject {
            put("remarks", name.trim().ifEmpty { "Custom" })
            putJsonArray("outbounds") {
                add(outbound)
                addJsonObject {
                    put("tag", "direct")
                    put("protocol", "freedom")
                }
            }
        }.toString()
    }

    private fun required(value: String): String = value.trim().ifEmpty { fail(Problem.SECRET) }

    private fun number(value: String): Int? =
        value.trim().takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() ?: fail(Problem.NUMBER) }

    private fun jsonObject(text: String): JsonObject =
        runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrElse { fail(Problem.JSON) }

    private fun fail(problem: Problem): Nothing = throw InvalidException(problem)

    companion object {
        const val VLESS = "vless"
        const val VMESS = "vmess"
        const val TROJAN = "trojan"
        const val SHADOWSOCKS = "shadowsocks"
        const val SOCKS = "socks"
        const val WIREGUARD = "wireguard"
        const val AMNEZIAWG = "amneziawg"
        const val HYSTERIA = "hysteria"
        const val CUSTOM = "custom"

        /** In Happ's menu order. */
        val PROTOCOLS = listOf(VLESS, VMESS, TROJAN, SHADOWSOCKS, SOCKS, WIREGUARD, AMNEZIAWG, HYSTERIA, CUSTOM)
        private val TRANSPORT_PROTOCOLS = setOf(VLESS, VMESS, TROJAN, SHADOWSOCKS, SOCKS)

        val FLOWS = listOf("", "xtls-rprx-vision", "xtls-rprx-vision-udp443")
        val VMESS_SECURITY = listOf("auto", "aes-128-gcm", "chacha20-poly1305", "none", "zero")
        val SS_METHODS = listOf(
            "2022-blake3-aes-128-gcm", "2022-blake3-aes-256-gcm", "2022-blake3-chacha20-poly1305",
            "aes-128-gcm", "aes-256-gcm", "chacha20-ietf-poly1305", "xchacha20-ietf-poly1305", "none",
        )
        val NETWORKS = listOf("tcp", "kcp", "ws", "httpupgrade", "xhttp", "grpc")
        val HEADER_TYPES = listOf("none", "http")
        val KCP_HEADER_TYPES = listOf("none", "dns", "dtls", "srtp", "utp", "wechat", "wireguard")
        val XHTTP_MODES = listOf("auto", "packet-up", "stream-up", "stream-one")
        val SECURITIES = listOf("none", "tls", "reality")
        val FINGERPRINTS = listOf("", "chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq", "random", "randomized")
        val ALPNS = listOf("", "h3", "h2", "http/1.1", "h3,h2,http/1.1", "h3,h2", "h2,http/1.1")

        fun label(protocol: String) = when (protocol) {
            VLESS -> "VLESS"
            VMESS -> "VMess"
            TROJAN -> "Trojan"
            SHADOWSOCKS -> "Shadowsocks"
            SOCKS -> "Socks"
            WIREGUARD -> "WireGuard"
            AMNEZIAWG -> "AmneziaWG"
            HYSTERIA -> "Hysteria2"
            else -> "Custom"
        }

        private fun list(text: String) = text.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
    }
}
