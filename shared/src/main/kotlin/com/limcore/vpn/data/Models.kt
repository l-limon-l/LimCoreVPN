package com.limcore.vpn.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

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
    /** SHA-256 of the server's certificate (or a CA of its chain), comma-separated; link key `pcs`. */
    val pinnedPeerCertSha256: String = "",
    /** Names the certificate is checked against instead of the SNI, comma-separated; link key `vcn`. */
    val verifyPeerCertByName: String = "",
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
    /** The user's config group ([ConfigGroup]) of a server added by hand; null: "My servers". */
    val groupId: String? = null,
) {
    // Derived once when loading/importing, never serialized into profiles.json.
    @kotlinx.serialization.Transient
    val isBalancer: Boolean = hasRoutingBalancer(xrayJson)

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

/** Providers also emit an empty balancers array for ordinary servers eligible for failover. */
private fun hasRoutingBalancer(config: String?): Boolean {
    if (config == null || ("\"balancers\"" !in config && "\\u" !in config)) return false
    val root = try {
        Json.parseToJsonElement(config) as? JsonObject
    } catch (_: IllegalArgumentException) {
        return false
    }
    val routing = root?.get("routing") as? JsonObject ?: return false
    return (routing["balancers"] as? JsonArray)?.any { it is JsonObject } == true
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
    /** Servers' configs can't be viewed or edited: the user's option or the provider's hide-settings. */
    val hideSettings: Boolean = false,
    /** The URL is never shown in the app. */
    val encrypted: Boolean = false,
    /** The user's own choice in «Edit» for [hideSettings] / [encrypted]; null = none, the provider's headers apply. */
    val hideSettingsByUser: Boolean? = null,
    val encryptedByUser: Boolean? = null,
    /** Accept any TLS certificate when downloading. */
    val allowInsecure: Boolean = false,
    /** Also send the HWID as a cookie, for panels behind proxies that strip custom headers. */
    val hwidInCookie: Boolean = false,
    /** Null = as in Settings → Subscriptions. */
    val sendHwid: Boolean? = null,
    val autoUpdate: Boolean = true,
    /** Hours between background updates; 0 = the provider's interval or the global setting. */
    val autoUpdateHours: Int = 0,
    val updateOnOpen: Boolean = false,
    /** Null = as in Settings → Subscriptions. */
    val sort: ServerSort? = null,
    /** Explicit choices include null (follow the global setting). */
    val sortByUser: Boolean = false,
    /** Seconds; null = as in Settings → Subscriptions. */
    val requestTimeoutSeconds: Int? = null,
    /** Off: only the server config's own routing applies. */
    val routingEnabled: Boolean = true,
    /** Routing profile for this subscription; null = the one active in Settings. */
    val routingProfileId: String? = null,
    // What the provider decides through response headers (Happ's app-management headers).
    /** subscription-always-hwid-enable: the user can't turn off sending the HWID. */
    val hwidRequired: Boolean = false,
    /** subscription-autoconnect: connect to one of its servers when the app is opened. */
    val autoConnect: Boolean = false,
    val autoConnectType: AutoConnectType = AutoConnectType.LAST_USED,
    /** notification-subs-expire: remind before the subscription expires. */
    val expireNotify: Boolean = false,
    /** sub-expire: show the expiry banner on the card; [renewUrl] for its button. */
    val expireBanner: Boolean = false,
    val renewUrl: String = "",
    /** sub-info-*: the provider's info block. */
    val info: SubscriptionInfo? = null,
    /** fallback-url: used when the main URL can't be downloaded. */
    val fallbackUrl: String = "",
    /** change-user-agent: sent instead of the default User-Agent. */
    val userAgent: String = "",
    /** ping-result: how the provider wants delays shown; the user's choice in Settings → Ping wins. */
    val pingResult: PingResult? = null,
    /** ping-color: what the provider wants delay colors to say; the user's choice wins. */
    val pingColor: PingColor? = null,
    // Device data sent for this subscription only (advanced settings); empty = the app-wide value.
    val deviceHwid: String = "",
    val deviceOs: String = "",
    val deviceOsVersion: String = "",
    val deviceModel: String = "",
    val autoSwitch: Boolean? = null,
) {
    /** What this subscription's delay colors say: the user's choice, else the provider's, else latency. */
    fun pingColorFor(choice: PingColorChoice): PingColor = when (choice) {
        PingColorChoice.LATENCY -> PingColor.LATENCY
        PingColorChoice.AVAILABILITY -> PingColor.AVAILABILITY
        PingColorChoice.PROVIDER -> pingColor ?: PingColor.LATENCY
    }

    /** This subscription's own device data (blank fields fall back to the app-wide ones). */
    val customDevice: DeviceIdentity get() = DeviceIdentity(deviceHwid, deviceOs, deviceOsVersion, deviceModel)

    val title: String get() = customName.ifBlank { name }

    /** How this subscription's delays show: the user's choice, else the provider's, else time. */
    fun pingResultFor(choice: PingResultChoice): PingResult = when (choice) {
        PingResultChoice.TIME -> PingResult.TIME
        PingResultChoice.ICON -> PingResult.ICON
        PingResultChoice.PROVIDER -> pingResult ?: PingResult.TIME
    }

    val settingsHidden: Boolean get() = hideSettings

    val urlHidden: Boolean get() = encrypted

    /** Days left until expiry when it's close enough to warn about (< 4 days), else null. */
    fun expiryWarningDays(nowMillis: Long = System.currentTimeMillis()): Long? {
        if (expire <= 0 || !(expireNotify || expireBanner)) return null
        val left = expire * 1000 - nowMillis
        return if (left < EXPIRY_WARNING_MS) (left / DAY_MS).coerceAtLeast(0) else null
    }

    companion object {
        const val DEFAULT_REQUEST_TIMEOUT = 15
        const val MAX_TITLE = 25
        const val MAX_URL = 2048
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        private const val EXPIRY_WARNING_MS = 4 * DAY_MS
    }
}

/** Settings → Subscriptions: what applies to every subscription that doesn't set its own. */
data class SubscriptionDefaults(
    val sendHwid: Boolean = true,
    /** Device data the user put in instead of the real ones (blank = real). */
    val device: DeviceIdentity = DeviceIdentity.NONE,
    val timeoutSeconds: Int = Subscription.DEFAULT_REQUEST_TIMEOUT,
    val sort: ServerSort = ServerSort.NONE,
    val rejectDuplicates: Boolean = true,
)

/** Which server subscription-autoconnect picks. */
enum class AutoConnectType { LAST_USED, LOWEST_DELAY, RANDOM }

/** The provider's info block (sub-info-color/text/button-text/button-link). */
@Serializable
data class SubscriptionInfo(
    val text: String,
    /** red, blue or green. */
    val color: String = "blue",
    val buttonText: String = "",
    val buttonUrl: String = "",
)

/** Order of servers inside a subscription. */
enum class ServerSort { NONE, PING, NAME }

/** Servers in the order [sort] asks for; by ping, unmeasured and failed ones (< 0) go last. */
fun List<Profile>.sortedFor(sort: ServerSort, pings: Map<String, Long?>): List<Profile> = when (sort) {
    ServerSort.NONE -> this
    ServerSort.NAME -> sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    ServerSort.PING -> sortedByDelay(pings)
}

/** Look up each result once. The original position breaks ties, including pending and failed rows. */
private fun List<Profile>.sortedByDelay(pings: Map<String, Long?>): List<Profile> {
    if (size < 2 || pings.isEmpty()) return this
    if (this !is RandomAccess) return ArrayList(this).sortedByDelay(pings)
    val keys = LongArray(size)
    var ordered = true
    for (i in indices) {
        val ms = pings[this[i].id]
        if (ms != null && ms >= Int.MAX_VALUE) {
            // Unusually large simulated times must still sort before missing results.
            return sortedBy { p -> pings[p.id]?.takeIf { it >= 0 } ?: Long.MAX_VALUE }
        }
        val delay = ms?.takeIf { it >= 0 } ?: Int.MAX_VALUE.toLong()
        keys[i] = (delay shl 32) or i.toLong()
        if (i > 0 && keys[i] < keys[i - 1]) ordered = false
    }
    if (ordered) return this
    keys.sort()
    return keys.map { this[it.toInt()] }
}

/** A named group the user keeps hand-added servers in (Happ's "config group"). */
@Serializable
data class ConfigGroup(val id: String, val name: String)

/** Everything the app persists. */
@Serializable
data class StoredData(
    val subscriptions: List<Subscription> = emptyList(),
    val profiles: List<Profile> = emptyList(),
    val selectedProfileId: String? = null,
    val groups: List<ConfigGroup> = emptyList(),
)
