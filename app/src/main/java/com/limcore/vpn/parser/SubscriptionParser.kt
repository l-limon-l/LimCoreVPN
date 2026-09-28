package com.limcore.vpn.parser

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

/** Metadata a subscription server reports through HTTP headers (Happ/Remnawave conventions). */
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
    /** Provider asks to measure delays when the app is opened; null = header absent. */
    val pingOnOpen: Boolean? = null,
)

object SubscriptionParser {

    private const val BOM = "\uFEFF"

    private val json = Json { ignoreUnknownKeys = true }
    private val PROXY_PROTOCOLS = setOf("vless", "vmess", "trojan", "shadowsocks", "hysteria", "wireguard", "socks", "http")

    /**
     * Parses a subscription body or pasted text: a JSON array/object of Xray configs,
     * base64 of share links, or share links one per line.
     */
    fun parse(body: String): List<ImportedServer> {
        val text = body.trim().removePrefix(BOM)
        if (text.startsWith("[") || text.startsWith("{")) {
            parseXrayJson(text)?.let { return it }
        }
        val lines = if (text.lines().any(ShareLinkParser::isShareLink)) text else decodeBase64OrNull(text) ?: text
        return lines.lines()
            .map { it.trim() }
            .filter(ShareLinkParser::isShareLink)
            .mapNotNull { ShareLinkParser.parse(it) }
            .map(ImportedServer::Link)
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
        return listOfNotNull(
            outbound.string("protocol")?.uppercase(),
            (stream?.string("network") ?: "tcp").uppercase().takeIf { outbound.string("protocol") != "shadowsocks" },
            stream?.string("security")?.takeIf { it != "none" && it.isNotEmpty() }?.uppercase(),
        ).joinToString(" / ")
    }

    /** Address of the first proxy outbound, used for latency tests. */
    private fun firstServer(config: JsonObject): Pair<String, Int> {
        for (outbound in config["outbounds"]?.jsonArray.orEmpty()) {
            val settings = (outbound as? JsonObject)?.get("settings") as? JsonObject ?: continue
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
            pingOnOpen = h["subscription-ping-onopen-enabled"]?.let(::flag),
        )
    }

    /** Happ's boolean headers: "1"/"true" or "0"/"false". */
    private fun flag(value: String): Boolean? = when (value.trim().lowercase()) {
        "1", "true" -> true
        "0", "false" -> false
        else -> null
    }

    /** Titles may be sent as "base64:<data>" to carry non-ASCII text in a header. */
    private fun decodeTitle(value: String): String =
        if (value.startsWith("base64:")) decodeBase64OrNull(value.removePrefix("base64:")) ?: value else value
}

