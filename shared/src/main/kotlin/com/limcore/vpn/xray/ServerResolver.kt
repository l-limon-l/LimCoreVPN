package com.limcore.vpn.xray

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

/**
 * Happ's "Resolve server": server domains are resolved over DoH before connecting and
 * replaced by their IPs, so a poisoned or blocked system resolver can't stop the
 * connection. The TLS server name and the transport's Host stay the original domain.
 */
object ServerResolver {

    private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    /** Domains of the servers in a config's proxy outbounds. */
    fun serverDomains(configJson: String): Set<String> {
        val config = Json.parseToJsonElement(configJson).jsonObject
        return (config["outbounds"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .flatMap { outbound ->
                if (isWireGuard(outbound)) {
                    val peers = (outbound["settings"] as? JsonObject)?.get("peers") as? JsonArray
                    peers.orEmpty().filterIsInstance<JsonObject>().mapNotNull { peerEndpoint(it)?.first }
                } else {
                    serverObjects(outbound).mapNotNull { (it["address"] as? JsonPrimitive)?.contentOrNull }
                }
            }
            .filter { isDomain(it) }
            .toSet()
    }

    /** Replaces server domains found in [ips] and pins SNI/Host to the original names. */
    fun apply(configJson: String, ips: Map<String, String>): String {
        if (ips.isEmpty()) return configJson
        val config = Json.parseToJsonElement(configJson).jsonObject
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().map { element ->
            val outbound = element as? JsonObject ?: return@map element
            val settings = outbound["settings"] as? JsonObject ?: return@map outbound
            // WG/AWG stores the interface IPs in "address". Only peer endpoints are remote.
            if (isWireGuard(outbound)) {
                val peers = settings["peers"] as? JsonArray ?: return@map outbound
                val resolved = mapObjects(peers) { peer ->
                    val (domain, port) = peerEndpoint(peer) ?: return@mapObjects peer
                    val ip = ips[domain]?.takeIf(WireGuard::ipLiteral) ?: return@mapObjects peer
                    val host = if (':' in ip) "[$ip]" else ip
                    JsonObject(peer + ("endpoint" to JsonPrimitive("$host:$port")))
                }
                return@map JsonObject(outbound + ("settings" to JsonObject(settings + ("peers" to resolved))))
            }
            var domain: String? = null
            fun replaceIn(server: JsonObject): JsonObject {
                val address = (server["address"] as? JsonPrimitive)?.contentOrNull ?: return server
                val ip = ips[address] ?: return server
                domain = domain ?: address
                return JsonObject(server + ("address" to JsonPrimitive(ip)))
            }
            val newSettings = when {
                settings["vnext"] is JsonArray -> JsonObject(settings + ("vnext" to mapObjects(settings["vnext"]!!, ::replaceIn)))
                settings["servers"] is JsonArray -> JsonObject(settings + ("servers" to mapObjects(settings["servers"]!!, ::replaceIn)))
                "address" in settings -> replaceIn(settings)
                else -> settings
            }
            val name = domain ?: return@map outbound
            JsonObject(outbound + mapOf("settings" to newSettings, "streamSettings" to pinnedStream(outbound["streamSettings"] as? JsonObject, name)))
        }
        return JsonObject(config + ("outbounds" to JsonArray(outbounds))).toString()
    }

    /** Sets serverName/Host to [domain] wherever they were left to default to the address. */
    private fun pinnedStream(stream: JsonObject?, domain: String): JsonObject {
        val result = (stream ?: JsonObject(emptyMap())).toMutableMap()
        val security = (result["security"] as? JsonPrimitive)?.contentOrNull
        fun serverName(key: String) = ((result[key] as? JsonObject)?.get("serverName") as? JsonPrimitive)?.contentOrNull.orEmpty()
        // Xray takes an empty Host from a TLS or REALITY server name: one the config set stays in charge.
        val namedByConfig = (security == "tls" && serverName("tlsSettings").isNotEmpty()) ||
            (security == "reality" && serverName("realitySettings").isNotEmpty())
        if (security == "tls") {
            val tls = (result["tlsSettings"] as? JsonObject).orEmpty()
            if ((tls["serverName"] as? JsonPrimitive)?.contentOrNull.isNullOrEmpty()) {
                result["tlsSettings"] = JsonObject(tls + ("serverName" to JsonPrimitive(domain)))
            }
        }
        if (namedByConfig) return JsonObject(result)
        for (key in listOf("wsSettings", "httpupgradeSettings", "xhttpSettings", "splithttpSettings")) {
            val transport = result[key] as? JsonObject ?: continue
            if ((transport["host"] as? JsonPrimitive)?.contentOrNull.isNullOrEmpty()) {
                result[key] = JsonObject(transport + ("host" to JsonPrimitive(domain)))
            }
        }
        return JsonObject(result)
    }

    private fun mapObjects(array: JsonElement, change: (JsonObject) -> JsonObject) =
        JsonArray(array.jsonArray.map { if (it is JsonObject) change(it) else it })

    private fun isWireGuard(outbound: JsonObject) = (outbound["protocol"] as? JsonPrimitive)?.contentOrNull == "wireguard"

    private fun peerEndpoint(peer: JsonObject): Pair<String, String>? {
        val endpoint = (peer["endpoint"] as? JsonPrimitive)?.contentOrNull ?: return null
        if (!WireGuard.validEndpoint(endpoint)) return null
        val domain = endpoint.substringBeforeLast(':').takeIf(::isDomain) ?: return null
        return domain to endpoint.substringAfterLast(':')
    }

    private fun serverObjects(outbound: JsonObject): List<JsonObject> {
        val settings = outbound["settings"] as? JsonObject ?: return emptyList()
        return listOfNotNull(settings["vnext"], settings["servers"]).flatMap { (it as? JsonArray).orEmpty() }
            .filterIsInstance<JsonObject>() + listOfNotNull(settings.takeIf { "address" in it && "port" in it })
    }

    private fun isDomain(address: String) = !IPV4.matches(address) && ':' !in address && '.' in address

    /**
     * An A record over DoH (the JSON API of Cloudflare/Google-style servers). [dohUrl] is
     * tried first, then the same path on [dohIp] in case the name itself is blocked.
     */
    fun resolve(domain: String, dohUrl: String, dohIp: String, timeoutMs: Int = 5000): String? {
        val urls = buildList {
            if (dohUrl.startsWith("https://")) add(dohUrl)
            if (dohIp.isNotBlank()) add("https://$dohIp/dns-query")
        }
        for (url in urls) {
            val answer = runCatching { query(url, domain, timeoutMs) }.getOrNull()
            if (answer != null) return answer
        }
        return null
    }

    private fun query(url: String, domain: String, timeoutMs: Int): String? {
        val separator = if ('?' in url) '&' else '?'
        val connection = URI("$url${separator}name=${URLEncoder.encode(domain, "UTF-8")}&type=A").toURL()
            .openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.setRequestProperty("Accept", "application/dns-json")
            if (connection.responseCode !in 200..299) return null
            val body = connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            return parseAnswer(body)
        } finally {
            connection.disconnect()
        }
    }

    /** First A record in a DoH JSON answer. */
    fun parseAnswer(body: String): String? {
        val answers = (Json.parseToJsonElement(body).jsonObject["Answer"] as? JsonArray).orEmpty()
        return answers.mapNotNull { it as? JsonObject }
            .firstOrNull { (it["type"] as? JsonPrimitive)?.intOrNull == 1 }
            ?.let { (it["data"] as? JsonPrimitive)?.contentOrNull }
            ?.takeIf { IPV4.matches(it) }
    }
}
