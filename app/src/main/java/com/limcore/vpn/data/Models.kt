package com.limcore.vpn.data

import kotlinx.serialization.Serializable

enum class Protocol(val label: String) {
    VLESS("VLESS"),
    VMESS("VMess"),
    TROJAN("Trojan"),
    SHADOWSOCKS("Shadowsocks"),
}

/** A proxy server parsed from a share link; everything needed to build an Xray outbound. */
@Serializable
data class Outbound(
    val protocol: Protocol,
    val address: String,
    val port: Int,
    /** UUID for VLESS/VMess, password for Trojan/Shadowsocks. */
    val credential: String,
    /** VLESS encryption, VMess security or Shadowsocks method. */
    val encryption: String = "",
    val flow: String = "",
    /** tcp, ws, grpc, xhttp, httpupgrade, kcp. */
    val network: String = "tcp",
    /** none, tls, reality. */
    val security: String = "none",
    val sni: String = "",
    val fingerprint: String = "",
    val alpn: List<String> = emptyList(),
    val allowInsecure: Boolean = false,
    val publicKey: String = "",
    val shortId: String = "",
    val spiderX: String = "",
    val headerType: String = "",
    val host: String = "",
    val path: String = "",
    val serviceName: String = "",
    val mode: String = "",
    val authority: String = "",
    /** Raw JSON of xhttp "extra" settings. */
    val xhttpExtra: String = "",
)

/**
 * One server the user can connect to. It is either a complete Xray JSON config delivered
 * by a subscription ([xrayJson]; the usual case, may contain balancers) or a parsed share
 * link ([outbound]).
 */
@Serializable
data class Profile(
    val id: String,
    val name: String,
    val subscriptionId: String? = null,
    val outbound: Outbound? = null,
    val xrayJson: String? = null,
    /** Server used for latency tests; empty if unknown. */
    val address: String = outbound?.address.orEmpty(),
    val port: Int = outbound?.port ?: 0,
    /** Provider's note shown under the name, e.g. "Wi-Fi / LTE". */
    val description: String = "",
    /** Protocol summary of a JSON config's first proxy outbound. */
    val transport: String = "",
) {
    val isBalancer: Boolean
        get() = xrayJson != null && "\"balancers\"" in xrayJson

    /** "VLESS / TCP / REALITY | JSON", as Happ shows it under the server name. */
    val summary: String
        get() {
            val transport = outbound?.let { o ->
                listOfNotNull(
                    o.protocol.label.uppercase(),
                    o.network.uppercase().takeIf { o.protocol != Protocol.SHADOWSOCKS },
                    o.security.takeIf { it != "none" && it.isNotEmpty() }?.uppercase(),
                ).joinToString(" / ")
            } ?: transport.replace(" · ", " / ")
            return if (xrayJson != null) listOf(transport, "JSON").filter { it.isNotEmpty() }.joinToString(" | ") else transport
        }
}

@Serializable
data class Subscription(
    val id: String,
    val url: String,
    val name: String,
    val updatedAt: Long = 0,
    /** Bytes; 0 means unknown. */
    val upload: Long = 0,
    val download: Long = 0,
    /** Bytes; 0 means unlimited. */
    val total: Long = 0,
    /** Unix seconds; 0 means never. */
    val expire: Long = 0,
    val updateIntervalHours: Int = 0,
    val supportUrl: String = "",
    val webPageUrl: String = "",
    val announce: String = "",
    val pingOnOpen: Boolean = false,
    /** Name given by the user; overrides the provider's profile-title. */
    val customName: String = "",
    /** Shown above the other subscriptions. */
    val pinned: Boolean = false,
    /** Servers can't be viewed or edited (the user's option or the provider's hide-settings). */
    val hideSettings: Boolean = false,
    /** The URL is never shown in the app. */
    val encrypted: Boolean = false,
    /** Accept any TLS certificate when downloading. */
    val allowInsecure: Boolean = false,
    /** Also send the HWID as a cookie, for panels behind proxies that strip custom headers. */
    val hwidInCookie: Boolean = false,
    val sendHwid: Boolean = true,
    val autoUpdate: Boolean = true,
    /** Hours between background updates; 0 = the provider's interval or the global setting. */
    val autoUpdateHours: Int = 0,
    val updateOnOpen: Boolean = false,
    val sort: ServerSort = ServerSort.NONE,
    val requestTimeoutSeconds: Int = DEFAULT_REQUEST_TIMEOUT,
    /** Off: only the server config's own routing applies. */
    val routingEnabled: Boolean = true,
    /** Routing profile for this subscription; null = the one active in Settings. */
    val routingProfileId: String? = null,
) {
    val title: String get() = customName.ifBlank { name }

    companion object {
        const val DEFAULT_REQUEST_TIMEOUT = 15
        const val MAX_TITLE = 25
        const val MAX_URL = 2048
    }
}

/** Order of servers inside a subscription. */
enum class ServerSort { NONE, PING, NAME }

/** Servers in the order [sort] asks for; by ping, unmeasured and failed ones (< 0) go last. */
fun List<Profile>.sortedFor(sort: ServerSort, pings: Map<String, Long?>): List<Profile> = when (sort) {
    ServerSort.NONE -> this
    ServerSort.NAME -> sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    ServerSort.PING -> sortedBy { p -> pings[p.id]?.takeIf { it >= 0 } ?: Long.MAX_VALUE }
}

/** Everything the app persists. */
@Serializable
data class StoredData(
    val subscriptions: List<Subscription> = emptyList(),
    val profiles: List<Profile> = emptyList(),
    val selectedProfileId: String? = null,
)
