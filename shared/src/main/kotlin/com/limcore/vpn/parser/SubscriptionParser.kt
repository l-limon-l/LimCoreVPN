package com.limcore.vpn.parser

import com.limcore.vpn.data.AutoConnectType
import com.limcore.vpn.data.PingColor
import com.limcore.vpn.data.PingResult
import com.limcore.vpn.data.ServerSort
import com.limcore.vpn.data.SubscriptionInfo
import com.limcore.vpn.data.SubscriptionLinks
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

    internal data class Body(
        val servers: List<ImportedServer>,
        val parameters: Map<String, String> = emptyMap(),
        val routingLinks: List<String> = emptyList(),
    )

    private val BODY_PARAM = Regex("#\\s*([A-Za-z][A-Za-z0-9-]{1,63})\\s*:\\s*(.*)")

    /** Decode and walk a download once, even when it also carries settings and routes. */
    internal fun parseBody(body: String): Body {
        val text = unpack(body)
        if (WireGuardConf.looksLike(text)) {
            return Body(WireGuardConf.parse(text)?.let(::parseXrayJson).orEmpty())
        }
        if (text.startsWith("[") || text.startsWith("{")) {
            parseXrayJson(text)?.let { return Body(it) }
        }
        val servers = mutableListOf<ImportedServer>()
        val parameters = mutableMapOf<String, String>()
        val routes = mutableListOf<String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> continue
                line.startsWith('#') -> BODY_PARAM.matchEntire(line)?.let {
                    parameters[it.groupValues[1].lowercase()] = it.groupValues[2].trim()
                }
                line.startsWith("vpn://", ignoreCase = true) -> {
                    AmneziaLink.parse(line)?.let(::parseXrayJson)?.let { servers.addAll(it) }
                }
                isLink(line) -> {
                    val server = if (ManualLinks.isLink(line)) manualLink(line)
                        else ShareLinkParser.parse(line)?.let(ImportedServer::Link)
                    if (server != null) servers.add(server)
                }
                com.limcore.vpn.data.RoutingImport.isLink(line) -> routes.add(line)
            }
        }
        return Body(servers, parameters, routes)
    }

    private fun unpack(body: String): String {
        val text = body.trim().removePrefix(BOM).trimStart()
        // Neither base64 alphabet contains a colon. Avoid copying big plain link lists.
        if (text.startsWith("[") || text.startsWith("{") || ':' in text) return text
        return decodeBase64OrNull(text)?.trim()?.removePrefix(BOM)?.trimStart() ?: text
    }

    /** Happ's "#name: value" parameters. HTTP headers take precedence on refresh. */
    fun bodyParams(body: String): Map<String, String> = parseBody(body).parameters

    fun routingLinks(body: String): List<String> = parseBody(body).routingLinks

    /** A JSON config or array, a wg-quick file, a list of share links, or its base64 representation. */
    fun parse(body: String): List<ImportedServer> = parseBody(body).servers

    private fun isLink(line: String) = ShareLinkParser.isShareLink(line) || ManualLinks.isLink(line)

    /** hysteria2://, socks:// and wireguard:// links are kept as the Xray JSON of the server they describe. */
    private fun manualLink(link: String): ImportedServer? {
        val server = ManualLinks.parse(link) ?: return null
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
        return configs.filter { it["outbounds"] is JsonArray }.mapIndexed { index, config ->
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
        if (protocol == "wireguard") {
            val settings = outbound["settings"] as? JsonObject
            return if (settings?.get("amnezia") is JsonObject) "AMNEZIAWG / UDP" else "WIREGUARD / UDP"
        }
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
            newUrl = text("new-url")?.takeIf(SubscriptionLinks::validAddress),
            newDomain = text("new-domain")?.takeIf(SubscriptionLinks::validDomain),
            fallbackUrl = text("fallback-url")?.takeIf(SubscriptionLinks::validAddress),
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

