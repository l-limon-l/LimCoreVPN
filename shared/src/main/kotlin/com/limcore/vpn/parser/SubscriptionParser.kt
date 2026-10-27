package com.limcore.vpn.parser

import com.limcore.vpn.data.AutoConnectType
import com.limcore.vpn.data.PingColor
import com.limcore.vpn.data.PingResult
import com.limcore.vpn.data.ServerSort
import com.limcore.vpn.data.SubscriptionInfo
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray

/** One entry of a subscription or import: either a share link or a full Xray config. */
sealed interface ImportedServer {
    val name: String

    data class Link(val parsed: ParsedLink) : ImportedServer {
        override val name get() = parsed.name
    }

    data class XrayJson(
        override val name: String,
        val json: String,
        val address: String,
        val port: Int,
        /** Short note from the provider, e.g. "Wi-Fi / LTE" (Happ's meta.serverDescription). */
        val description: String = "",
        /** "VLESS / TCP / REALITY" of the first proxy outbound. */
        val transport: String = "",
    ) : ImportedServer
}

/**
 * Metadata a subscription server reports through HTTP headers (Happ/Remnawave
 * conventions). Optional values are null when the header is absent, so the user's own
 * choice stays until the provider decides otherwise.
 */
data class SubscriptionMeta(
    val title: String? = null,
    val upload: Long = 0,
    val download: Long = 0,
    val total: Long = 0,
    val expire: Long = 0,
    val updateIntervalHours: Int = 0,
    val supportUrl: String = "",
    val webPageUrl: String = "",
    val announce: String = "",
    /** Provider asks to measure delays when the app is opened. */
    val pingOnOpen: Boolean? = null,
    /** ping-result: time or icon; the user's own choice still wins. */
    val pingResult: PingResult? = null,
    /** ping-color: latency or availability; the user's own choice still wins. */
    val pingColor: PingColor? = null,
    val hideSettings: Boolean? = null,
    val hideUrl: Boolean? = null,
    val pinned: Boolean? = null,
    val sort: ServerSort? = null,
    val updateOnOpen: Boolean? = null,
    val autoUpdate: Boolean? = null,
    val requestTimeoutSeconds: Int? = null,
    val routingEnabled: Boolean? = null,
    /** A routing profile to import (happ://routing/add/…, routing/off, or v2RayTun's base64). */
    val routing: String? = null,
    /** Routing links found as lines of the body ([SubscriptionParser.routingLinks]). */
    val routingLinks: List<String> = emptyList(),
    val expandNow: Boolean = false,
    /** subscriptions-collapse: false keeps the subscription open (it can't be collapsed). */
    val collapsible: Boolean? = null,
    val autoConnect: Boolean? = null,
    val autoConnectType: AutoConnectType? = null,
    val expireNotify: Boolean? = null,
    val expireBanner: Boolean? = null,
    val renewUrl: String? = null,
    val info: SubscriptionInfo? = null,
    val newUrl: String? = null,
    val newDomain: String? = null,
    val fallbackUrl: String? = null,
    val userAgent: String? = null,
    val hwidRequired: Boolean? = null,
    /** All headers, lower-cased, for app-wide settings a provider may set. */
    val headers: Map<String, String> = emptyMap(),
)

object SubscriptionParser {

    private const val BOM = "\uFEFF"

    private val json = Json { ignoreUnknownKeys = true }
    private val PROXY_PROTOCOLS = setOf("vless", "vmess", "trojan", "shadowsocks", "hysteria", "wireguard", "socks", "http")

    /**
     * Parses a subscription body or pasted text: a JSON array/object of Xray configs,
     * base64 of share links, or share links one per line.
     */
    /** Routing links (happ://routing/…, v2raytun://import_route/…) among the body's lines, plain or base64. */
    /**
     * Happ's parameters as "#name: value" lines of the body (plain or base64), for subscriptions
     * served without a panel. Response headers of the same name win over them.
     */
    fun bodyParams(body: String): Map<String, String> {
        fun scan(text: String) = text.lines().mapNotNull { line ->
            BODY_PARAM.matchEntire(line.trim())?.let { it.groupValues[1].lowercase() to it.groupValues[2].trim() }
        }.toMap()
        val text = body.trim().removePrefix(BOM)
        if (text.startsWith("{") || text.startsWith("[")) return emptyMap()
        val params = scan(text)
        if (params.isNotEmpty()) return params
        return decodeBase64OrNull(text)?.let(::scan).orEmpty()
    }

    private val BODY_PARAM = Regex("#\\s*([A-Za-z][A-Za-z0-9-]{1,63})\\s*:\\s*(.*)")

    fun routingLinks(body: String): List<String> {
        fun scan(text: String) = text.lines().filter { com.limcore.vpn.data.RoutingImport.isLink(it) }.map { it.trim() }
        val text = body.trim().removePrefix(BOM)
        val links = scan(text)
        // A base64 list of links carries them inside.
        if (links.isNotEmpty() || text.startsWith("{") || text.startsWith("[")) return links
        return decodeBase64OrNull(text)?.let(::scan).orEmpty()
    }

    fun parse(body: String): List<ImportedServer> {
        val text = body.trim().removePrefix(BOM)
        if (text.startsWith("[") || text.startsWith("{")) {
            parseXrayJson(text)?.let { return it }
        }
        val lines = if (text.lines().any(::isLink)) text else decodeBase64OrNull(text) ?: text
        return lines.lines()
            .map { it.trim() }
            .filter(::isLink)
            .mapNotNull { line ->
                if (Hysteria2Link.isLink(line)) {
                    hysteria2(line)
                } else {
                    ShareLinkParser.parse(line)?.let(ImportedServer::Link)
                }
            }
    }

    private fun isLink(line: String) = ShareLinkParser.isShareLink(line) || Hysteria2Link.isLink(line)

    /** hysteria2:// links are kept as the Xray JSON of the server they describe. */
    private fun hysteria2(link: String): ImportedServer? {
        val server = Hysteria2Link.parse(link) ?: return null
        val config = runCatching { server.toConfig() }.getOrNull() ?: return null
        return parseXrayJson(config)?.firstOrNull()
    }

    private fun parseXrayJson(text: String): List<ImportedServer>? {
        val root = try {
            json.parseToJsonElement(text)
        } catch (_: RuntimeException) {
            return null
        }
        val configs = when (root) {
            is JsonArray -> root.filterIsInstance<JsonObject>()
            is JsonObject -> listOf(root)
            else -> return null
        }
        return configs.filter { "outbounds" in it }.mapIndexed { index, config ->
            val (address, port) = firstServer(config)
            val proxy = firstProxyOutbound(config)
            ImportedServer.XrayJson(
                name = config.string("remarks") ?: address.ifEmpty { "Config ${index + 1}" },
                json = config.toString(),
                address = address,
                port = port,
                description = ((config["meta"] as? JsonObject)?.string("serverDescription")).orEmpty(),
                transport = proxy?.let(::transportOf).orEmpty(),
            )
        }
    }

    private fun firstProxyOutbound(config: JsonObject): JsonObject? =
        config["outbounds"]?.jsonArray.orEmpty().filterIsInstance<JsonObject>().firstOrNull {
            it.string("protocol") in PROXY_PROTOCOLS
        }

    private fun transportOf(outbound: JsonObject): String {
        val stream = outbound["streamSettings"] as? JsonObject
        val protocol = outbound.string("protocol")
        return listOfNotNull(
            // Hysteria is its own transport: "HYSTERIA2 / TLS", not "HYSTERIA / HYSTERIA / TLS".
            if (protocol == "hysteria") "HYSTERIA2" else protocol?.uppercase(),
            (stream?.string("network") ?: "tcp").uppercase().takeIf { protocol != "shadowsocks" && protocol != "hysteria" },
            stream?.string("security")?.takeIf { it != "none" && it.isNotEmpty() }?.uppercase(),
        ).joinToString(" / ")
    }

    /** Address of the first proxy outbound, used for latency tests. */
    private fun firstServer(config: JsonObject): Pair<String, Int> {
        for (outbound in config["outbounds"]?.jsonArray.orEmpty()) {
            val settings = (outbound as? JsonObject)?.get("settings") as? JsonObject ?: continue
            XrayConfigBuilder.wireGuardEndpoint(settings)?.let { return it }
            val server = settings.firstOf("vnext", "servers")
                ?: settings.takeIf { "address" in it }
                ?: continue
            val address = server.string("address") ?: continue
            val port = (server["port"] as? JsonPrimitive)?.intOrNull ?: continue
            return address to port
        }
        return "" to 0
    }

    private fun JsonObject.firstOf(vararg keys: String): JsonObject? =
        keys.firstNotNullOfOrNull { (this[it] as? JsonArray)?.firstOrNull() as? JsonObject }

    private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

    /** Reads metadata from response headers; header names are matched case-insensitively. */
    fun parseMeta(headers: Map<String, String>): SubscriptionMeta {
        val h = headers.mapKeys { it.key.lowercase() }
        val userInfo = h["subscription-userinfo"].orEmpty().split(';').associate { part ->
            part.substringBefore('=').trim() to part.substringAfter('=', "").trim()
        }
        fun text(name: String) = h[name]?.trim()?.takeIf { it.isNotEmpty() }
        fun bool(name: String) = h[name]?.let(::flag)
        return SubscriptionMeta(
            title = h["profile-title"]?.let(::decodeTitle),
            upload = userInfo["upload"]?.toLongOrNull() ?: 0,
            download = userInfo["download"]?.toLongOrNull() ?: 0,
            total = userInfo["total"]?.toLongOrNull() ?: 0,
            expire = userInfo["expire"]?.toLongOrNull() ?: 0,
            updateIntervalHours = h["profile-update-interval"]?.trim()?.toIntOrNull() ?: 0,
            supportUrl = h["support-url"].orEmpty(),
            webPageUrl = h["profile-web-page-url"].orEmpty(),
            announce = h["announce"]?.let(::decodeTitle).orEmpty(),
            pingOnOpen = bool("subscription-ping-onopen-enabled"),
            pingResult = when (text("ping-result")?.lowercase()) {
                "time" -> PingResult.TIME
                "icon" -> PingResult.ICON
                else -> null
            },
            pingColor = when (text("ping-color")?.lowercase()) {
                "latency" -> PingColor.LATENCY
                "availability" -> PingColor.AVAILABILITY
                else -> null
            },
            hideSettings = bool("hide-settings"),
            hideUrl = bool("hide-url"),
            pinned = bool("subscription-pin"),
            sort = when (text("subscriptions-sort-type") ?: text("subscription-sort-type")) {
                "without" -> ServerSort.NONE
                "ping" -> ServerSort.PING
                "alphabet" -> ServerSort.NAME
                else -> null
            },
            updateOnOpen = bool("subscription-auto-update-open-enable"),
            autoUpdate = bool("subscription-auto-update-enable"),
            requestTimeoutSeconds = text("subscription-request-timeout")?.toIntOrNull()?.coerceIn(5, 15),
            routingEnabled = bool("routing-enable"),
            routing = text("routing"),
            expandNow = bool("subscriptions-expand-now") == true,
            collapsible = bool("subscriptions-collapse"),
            autoConnect = bool("subscription-autoconnect"),
            autoConnectType = when (text("subscription-autoconnect-type")?.lowercase()) {
                "lastused" -> AutoConnectType.LAST_USED
                "lowestdelay" -> AutoConnectType.LOWEST_DELAY
                "random" -> AutoConnectType.RANDOM
                else -> null
            },
            expireNotify = bool("notification-subs-expire"),
            expireBanner = bool("sub-expire"),
            renewUrl = text("sub-expire-button-link"),
            info = text("sub-info-text")?.let { infoText ->
                SubscriptionInfo(
                    text = decodeTitle(infoText),
                    color = text("sub-info-color")?.lowercase() ?: "blue",
                    buttonText = text("sub-info-button-text")?.let(::decodeTitle).orEmpty(),
                    buttonUrl = text("sub-info-button-link").orEmpty(),
                )
            },
            newUrl = text("new-url")?.takeIf { it.startsWith("http://") || it.startsWith("https://") },
            newDomain = text("new-domain")?.takeIf { '/' !in it && ' ' !in it },
            fallbackUrl = text("fallback-url")?.takeIf { it.startsWith("http://") || it.startsWith("https://") },
            userAgent = text("change-user-agent"),
            hwidRequired = bool("subscription-always-hwid-enable"),
            headers = h,
        )
    }

    /** Happ's boolean headers: "1"/"true" or "0"/"false". */
    fun flag(value: String): Boolean? = when (value.trim().lowercase()) {
        "1", "true" -> true
        "0", "false" -> false
        else -> null
    }

    /** Titles may be sent as "base64:<data>" to carry non-ASCII text in a header. */
    private fun decodeTitle(value: String): String =
        if (value.startsWith("base64:")) decodeBase64OrNull(value.removePrefix("base64:")) ?: value else value
}

