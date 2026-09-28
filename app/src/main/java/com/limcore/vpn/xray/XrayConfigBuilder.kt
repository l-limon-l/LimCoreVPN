package com.limcore.vpn.xray

import com.limcore.vpn.data.FragmentSettings
import com.limcore.vpn.data.Outbound
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.Protocol
import com.limcore.vpn.data.RoutingProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Where traffic enters Xray. Both variants use the [XrayConfigBuilder.TUN_TAG] tag. */
sealed interface LocalInbound {
    /** Xray's own tun inbound reads the VPN interface. */
    data object Tun : LocalInbound

    /** hev-socks5-tunnel feeds a loopback SOCKS inbound that only accepts these credentials. */
    data class Socks(val port: Int, val username: String, val password: String) : LocalInbound
}

/** SOCKS5 and HTTP inbounds for other apps or LAN devices. */
data class LocalProxy(
    val socksPort: Int,
    val httpPort: Int,
    val allowLan: Boolean,
    val username: String = "",
    val password: String = "",
)

/** User options applied on top of any server config. */
data class ConfigTweaks(
    val fragment: FragmentSettings = FragmentSettings(),
    val mux: Boolean = false,
    val localProxy: LocalProxy? = null,
    val routing: RoutingProfile? = null,
)

/** Builds the Xray JSON config the VPN service runs. */
object XrayConfigBuilder {

    /** Must match libcore.TunInboundTag: traffic stats are read from this inbound. */
    const val TUN_TAG = "tun-in"
    const val PROXY_TAG = "proxy"

    /** MTU of the VPN interface with Xray's tun (gVisor). */
    const val TUN_MTU = 1500

    /** MTU with hev-socks5-tunnel; larger packets mean fewer syscalls. */
    const val HEV_MTU = 8500

    private val PRIVATE_NETWORKS = listOf(
        "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16",
        "172.16.0.0/12", "192.168.0.0/16", "fc00::/7", "fe80::/10",
    )

    fun build(profile: Profile, inbound: LocalInbound = LocalInbound.Tun): String = when {
        profile.xrayJson != null -> adaptJson(profile.xrayJson, inbound)
        profile.outbound != null -> fromOutbound(profile.outbound, inbound)
        else -> error("profile ${profile.id} has no config")
    }

    /** Outbound protocols that talk to a proxy server (as opposed to freedom, dns, …). */
    private val PROXY_PROTOCOLS = setOf("vless", "vmess", "trojan", "shadowsocks", "hysteria", "socks", "http")

    const val FRAGMENT_TAG = "fragment"

    /**
     * Applies [tweaks]: fragmentation routes every proxy outbound's connection through a
     * "fragment" freedom outbound (sockopt.dialerProxy); mux is enabled where compatible.
     */
    fun applyTweaks(configJson: String, tweaks: ConfigTweaks): String {
        if (!tweaks.fragment.enabled && !tweaks.mux && tweaks.localProxy == null && tweaks.routing == null) return configJson
        val config = Json.parseToJsonElement(configJson).jsonObject
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().map { it as? JsonObject ?: return configJson }
        val tweaked = outbounds.map { outbound ->
            if (outbound.string("protocol") !in PROXY_PROTOCOLS) return@map outbound
            var result = outbound
            if (tweaks.fragment.enabled) result = withDialerProxy(result, FRAGMENT_TAG)
            if (tweaks.mux && muxCompatible(result)) {
                result = JsonObject(
                    result + ("mux" to buildJsonObject {
                        put("enabled", true)
                        put("concurrency", 8)
                        put("xudpConcurrency", 16)
                        put("xudpProxyUDP443", "reject")
                    }),
                )
            }
            result
        }
        val extra = if (tweaks.fragment.enabled && outbounds.none { it.string("tag") == FRAGMENT_TAG }) {
            listOf(fragmentOutbound(tweaks.fragment))
        } else {
            emptyList()
        }
        var result = JsonObject(config + ("outbounds" to JsonArray(tweaked + extra)))
        tweaks.routing?.takeUnless { it.isEmpty }?.let { result = withRouting(result, it) }
        tweaks.localProxy?.let { result = withLocalProxy(result, it) }
        return result.toString()
    }

    const val ROUTING_DIRECT_TAG = "limcore-direct"
    const val ROUTING_BLOCK_TAG = "limcore-block"

    /**
     * Puts the profile's rules in front of the server config's own (after its DNS rules),
     * in the order block, direct, proxy. "Proxy" goes where the config sends everything
     * else: its catch-all balancer if it has one, otherwise the first proxy outbound.
     */
    private fun withRouting(config: JsonObject, profile: RoutingProfile): JsonObject {
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val routing = config["routing"] as? JsonObject ?: JsonObject(emptyMap())
        val rules = (routing["rules"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val catchAll = rules.lastOrNull { rule ->
            "balancerTag" in rule && rule.keys.all { it in setOf("balancerTag", "network", "type", "ruleTag") }
        }
        val proxyTarget: Pair<String, String>? = catchAll?.string("balancerTag")?.let { "balancerTag" to it }
            ?: outbounds.firstOrNull { it.string("protocol") in PROXY_PROTOCOLS }?.string("tag")?.let { "outboundTag" to it }

        fun rule(field: String, values: List<String>, target: Pair<String, String>) = buildJsonObject {
            putJsonArray(field) { values.forEach { add(it) } }
            put(target.first, target.second)
        }
        val direct = "outboundTag" to ROUTING_DIRECT_TAG
        val block = "outboundTag" to ROUTING_BLOCK_TAG
        val added = buildList {
            if (profile.blockDomains.isNotEmpty()) add(rule("domain", profile.blockDomains, block))
            if (profile.blockIps.isNotEmpty()) add(rule("ip", profile.blockIps, block))
            if (profile.directDomains.isNotEmpty()) add(rule("domain", profile.directDomains, direct))
            if (profile.directIps.isNotEmpty()) add(rule("ip", profile.directIps, direct))
            if (proxyTarget != null) {
                if (profile.proxyDomains.isNotEmpty()) add(rule("domain", profile.proxyDomains, proxyTarget))
                if (profile.proxyIps.isNotEmpty()) add(rule("ip", profile.proxyIps, proxyTarget))
            }
        }
        // DNS handling rules (port 53 / dns outbounds) must stay first.
        val dnsTags = outbounds.filter { it.string("protocol") == "dns" }.mapNotNull { it.string("tag") }.toSet()
        val leading = rules.takeWhile { it.string("outboundTag") in dnsTags }
        val newRules = leading + added + rules.drop(leading.size)

        val extraOutbounds = listOf(
            buildJsonObject {
                put("tag", ROUTING_DIRECT_TAG)
                put("protocol", "freedom")
            },
            buildJsonObject {
                put("tag", ROUTING_BLOCK_TAG)
                put("protocol", "blackhole")
            },
        ).filter { extra -> outbounds.none { it.string("tag") == extra.string("tag") } }

        val newRouting = JsonObject(
            routing + mapOf(
                "rules" to JsonArray(newRules),
                "domainStrategy" to JsonPrimitive(profile.domainStrategy),
            ),
        )
        return JsonObject(config + mapOf("routing" to newRouting, "outbounds" to JsonArray(outbounds + extraOutbounds)))
    }

    const val LOCAL_SOCKS_TAG = "local-socks"
    const val LOCAL_HTTP_TAG = "local-http"

    /** Adds the local proxy inbounds; rules written for the tun apply to them as well. */
    private fun withLocalProxy(config: JsonObject, proxy: LocalProxy): JsonObject {
        val inbounds = (config["inbounds"] as? JsonArray).orEmpty()
        val sniffing = inbounds.firstNotNullOfOrNull { (it as? JsonObject)?.get("sniffing") }
        val listen = if (proxy.allowLan) "0.0.0.0" else "127.0.0.1"
        val auth = proxy.username.isNotEmpty()
        fun inbound(tag: String, protocol: String, port: Int) = buildJsonObject {
            put("tag", tag)
            put("listen", listen)
            put("port", port)
            put("protocol", protocol)
            putJsonObject("settings") {
                if (protocol == "socks") {
                    put("auth", if (auth) "password" else "noauth")
                    put("udp", true)
                }
                if (auth) {
                    putJsonArray("accounts") {
                        addJsonObject {
                            put("user", proxy.username)
                            put("pass", proxy.password)
                        }
                    }
                }
            }
            if (sniffing != null) put("sniffing", sniffing)
        }
        val added = listOf(
            inbound(LOCAL_SOCKS_TAG, "socks", proxy.socksPort),
            inbound(LOCAL_HTTP_TAG, "http", proxy.httpPort),
        )
        val routing = (config["routing"] as? JsonObject)?.let { routing ->
            val rules = (routing["rules"] as? JsonArray).orEmpty().map { rule ->
                val obj = rule as? JsonObject ?: return@map rule
                val tags = (obj["inboundTag"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                if (tags == null || TUN_TAG !in tags) return@map obj
                JsonObject(obj + ("inboundTag" to JsonArray((tags + LOCAL_SOCKS_TAG + LOCAL_HTTP_TAG).map(::JsonPrimitive))))
            }
            JsonObject(routing + ("rules" to JsonArray(rules)))
        }
        val withInbounds = config + ("inbounds" to JsonArray(inbounds + added))
        return JsonObject(if (routing != null) withInbounds + ("routing" to routing) else withInbounds)
    }

    private fun withDialerProxy(outbound: JsonObject, tag: String): JsonObject {
        val stream = outbound["streamSettings"] as? JsonObject ?: JsonObject(emptyMap())
        val sockopt = stream["sockopt"] as? JsonObject ?: JsonObject(emptyMap())
        if (sockopt.string("dialerProxy") != null) return outbound
        return JsonObject(
            outbound + ("streamSettings" to JsonObject(stream + ("sockopt" to JsonObject(sockopt + ("dialerProxy" to JsonPrimitive(tag)))))),
        )
    }

    /** Mux can't carry XTLS Vision, and XHTTP multiplexes on its own; keep existing mux as is. */
    private fun muxCompatible(outbound: JsonObject): Boolean {
        if ("mux" in outbound) return false
        val flow = ((outbound["settings"] as? JsonObject)?.get("vnext") as? JsonArray)
            ?.firstOrNull()?.let { (it as? JsonObject)?.get("users") as? JsonArray }
            ?.firstOrNull()?.let { (it as? JsonObject)?.string("flow") }
        val network = (outbound["streamSettings"] as? JsonObject)?.string("network")
        return flow.isNullOrEmpty() && network != "xhttp"
    }

    private fun fragmentOutbound(fragment: FragmentSettings) = buildJsonObject {
        put("tag", FRAGMENT_TAG)
        put("protocol", "freedom")
        putJsonObject("settings") {
            putJsonObject("fragment") {
                put("packets", fragment.packets)
                put("length", fragment.length)
                put("interval", fragment.interval)
                put("maxSplit", fragment.maxSplit)
            }
            if (fragment.noises) {
                putJsonArray("noises") {
                    addJsonObject {
                        put("type", "rand")
                        put("packet", "10-20")
                        put("delay", "10-16")
                    }
                }
            }
        }
    }

    /**
     * Points Xray's error and access logs at files the Logs screen can show. "info" also
     * records why individual connections failed, which is what diagnosing needs.
     */
    fun withLogs(configJson: String, errorLog: String, accessLog: String): String {
        val config = Json.parseToJsonElement(configJson).jsonObject
        val level = ((config["log"] as? JsonObject)?.get("loglevel") as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it == "debug" } ?: "info"
        return JsonObject(
            config + ("log" to buildJsonObject {
                put("loglevel", level)
                put("error", errorLog)
                put("access", accessLog)
            }),
        ).toString()
    }

    /**
     * The same config without the tun inbound, for measuring delay through a temporary
     * core (libcore.measureDelay routes test requests as if they came from the tun).
     *
     * Balancers need observatory data to pick an outbound, which a short-lived test core
     * doesn't have (and leastLoad without an observatory won't even start). So for a
     * balancer config pass [balancerMember]: its balancer rules then lead straight to that
     * outbound, while the rest of the routing and DNS stays as configured.
     */
    fun buildForDelayTest(profile: Profile, balancerMember: String? = null): String {
        val config = Json.parseToJsonElement(build(profile)).jsonObject
        val routing = (config["routing"] as? JsonObject)?.let { routing ->
            if (balancerMember == null) return@let routing
            val rules = (routing["rules"] as? JsonArray).orEmpty().map { rule ->
                val obj = rule as? JsonObject ?: return@map rule
                if ("balancerTag" !in obj) return@map obj
                JsonObject(obj - "balancerTag" + ("outboundTag" to JsonPrimitive(balancerMember)))
            }
            JsonObject(routing - "balancers" + ("rules" to JsonArray(rules)))
        }
        // The observatory only feeds balancers; without them (or without it) it's dead weight.
        val dropped = if (balancerMember != null) setOf("observatory", "burstObservatory", "routing") else setOf("routing")
        val adjusted = config - dropped + mapOf(
            "inbounds" to JsonArray(emptyList()),
            "log" to buildJsonObject { put("loglevel", "none") },
        )
        return JsonObject(if (routing != null) adjusted + ("routing" to routing) else adjusted).toString()
    }

    /** Address of the server behind [tag] (or the first proxy outbound), for TCP/ICMP pings. */
    fun serverOf(profile: Profile, tag: String? = null): Pair<String, Int>? {
        if (profile.outbound != null) return profile.outbound.address to profile.outbound.port
        val config = Json.parseToJsonElement(profile.xrayJson ?: return null).jsonObject
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val outbound = outbounds.firstOrNull { tag == null && it.string("protocol") in PROXY_PROTOCOLS || it.string("tag") == tag }
            ?: return null
        val settings = outbound["settings"] as? JsonObject ?: return null
        val server = listOf("vnext", "servers").firstNotNullOfOrNull { (settings[it] as? JsonArray)?.firstOrNull() as? JsonObject }
            ?: settings
        val address = server.string("address") ?: return null
        val port = (server["port"] as? JsonPrimitive)?.intOrNull ?: return null
        return address to port
    }

    /** Outbound tags the config's balancers can choose from (selectors are tag prefixes). */
    fun balancerMembers(profile: Profile): List<String> {
        val json = profile.xrayJson ?: return emptyList()
        val config = Json.parseToJsonElement(json).jsonObject
        val balancers = ((config["routing"] as? JsonObject)?.get("balancers") as? JsonArray).orEmpty()
        val prefixes = balancers.flatMap { balancer ->
            ((balancer as? JsonObject)?.get("selector") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        }
        if (prefixes.isEmpty()) return emptyList()
        return (config["outbounds"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.string("tag") }
            .filter { tag -> prefixes.any { tag.startsWith(it) } }
    }

    /** A complete config around a single parsed server. */
    fun fromOutbound(outbound: Outbound, inbound: LocalInbound = LocalInbound.Tun): String = buildJsonObject {
        putJsonObject("log") { put("loglevel", "warning") }
        putStats()
        putJsonObject("dns") {
            putJsonArray("servers") {
                add("1.1.1.1")
                add("8.8.8.8")
            }
        }
        putJsonArray("inbounds") { add(localInbound(inbound)) }
        putJsonArray("outbounds") {
            add(outboundJson(outbound))
            addJsonObject {
                put("tag", "direct")
                put("protocol", "freedom")
            }
            addJsonObject {
                put("tag", "block")
                put("protocol", "blackhole")
            }
            addJsonObject {
                put("tag", "dns-out")
                put("protocol", "dns")
            }
        }
        putJsonObject("routing") {
            put("domainStrategy", "AsIs")
            putJsonArray("rules") {
                // Hand DNS queries caught by the tun to Xray's DNS, which resolves through the proxy.
                addJsonObject {
                    putJsonArray("inboundTag") { add(TUN_TAG) }
                    put("port", "53")
                    put("outboundTag", "dns-out")
                }
                addJsonObject {
                    putJsonArray("ip") { PRIVATE_NETWORKS.forEach { add(it) } }
                    put("outboundTag", "direct")
                }
            }
        }
    }.toString()

    /**
     * A full Xray config from a subscription (balancers, observatory, routing and DNS stay
     * as they are). Its local inbounds are replaced by the VPN tun: routing rules that
     * referenced them now match the tun, and the tun takes over their sniffing settings.
     */
    fun adaptJson(configJson: String, inbound: LocalInbound = LocalInbound.Tun): String {
        val config = Json.parseToJsonElement(configJson).jsonObject
        val inbounds = config["inbounds"] as? JsonArray ?: JsonArray(emptyList())
        val replacedTags = inbounds.mapNotNull { (it as? JsonObject)?.string("tag") }.toSet()
        val sniffing = inbounds.firstNotNullOfOrNull { (it as? JsonObject)?.get("sniffing") as? JsonObject }
        // Policy levels (timeouts etc.) are chosen by the inbound's user level.
        val userLevel = inbounds.firstNotNullOfOrNull {
            ((it as? JsonObject)?.get("settings") as? JsonObject)?.get("userLevel") as? JsonPrimitive
        }?.intOrNull ?: 0

        val adapted = config.toMutableMap()
        adapted.remove("remarks")
        adapted["inbounds"] = JsonArray(listOf(localInbound(inbound, sniffing, userLevel)))
        adapted["stats"] = JsonObject(emptyMap())
        adapted["policy"] = buildJsonObject {
            val policy = config["policy"] as? JsonObject
            policy?.forEach { (k, v) -> if (k != "system") put(k, v) }
            put("system", JsonObject((policy?.get("system") as? JsonObject).orEmpty() + statsPolicy()))
        }
        (config["routing"] as? JsonObject)?.let { adapted["routing"] = retargetRules(it, replacedTags) }
        return JsonObject(adapted).toString()
    }

    private fun retargetRules(routing: JsonObject, replacedTags: Set<String>): JsonObject {
        val rules = routing["rules"] as? JsonArray ?: return routing
        val retargeted = rules.map { rule ->
            val obj = rule as? JsonObject ?: return@map rule
            val tags = obj["inboundTag"] as? JsonArray ?: return@map rule
            val names = tags.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            if (names.none { it in replacedTags }) return@map rule
            val updated = (names.filterNot { it in replacedTags } + TUN_TAG).distinct()
            JsonObject(obj + ("inboundTag" to JsonArray(updated.map(::JsonPrimitive))))
        }
        return JsonObject(routing + ("rules" to JsonArray(retargeted)))
    }

    private fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

    private fun JsonObjectBuilder.putStats() {
        putJsonObject("stats") {}
        putJsonObject("policy") { put("system", statsPolicy()) }
    }

    private fun statsPolicy() = buildJsonObject {
        put("statsInboundUplink", true)
        put("statsInboundDownlink", true)
    }

    private fun localInbound(inbound: LocalInbound, sniffing: JsonObject? = null, userLevel: Int = 0) = buildJsonObject {
        put("tag", TUN_TAG)
        when (inbound) {
            LocalInbound.Tun -> {
                put("port", 0)
                put("protocol", "tun")
                putJsonObject("settings") {
                    put("name", "xray0")
                    put("mtu", TUN_MTU)
                    if (userLevel != 0) put("userLevel", userLevel)
                }
            }
            is LocalInbound.Socks -> {
                put("listen", "127.0.0.1")
                put("port", inbound.port)
                put("protocol", "socks")
                putJsonObject("settings") {
                    put("auth", "password")
                    putJsonArray("accounts") {
                        addJsonObject {
                            put("user", inbound.username)
                            put("pass", inbound.password)
                        }
                    }
                    put("udp", true)
                    put("ip", "127.0.0.1")
                    if (userLevel != 0) put("userLevel", userLevel)
                }
            }
        }
        if (sniffing != null) {
            put("sniffing", sniffing)
        } else putJsonObject("sniffing") {
            put("enabled", true)
            putJsonArray("destOverride") {
                add("http")
                add("tls")
                add("quic")
            }
            put("routeOnly", true)
        }
    }

    fun outboundJson(o: Outbound): JsonObject = buildJsonObject {
        put("tag", PROXY_TAG)
        put("protocol", o.protocol.xrayName)
        putJsonObject("settings") {
            when (o.protocol) {
                Protocol.VLESS -> putJsonArray("vnext") {
                    addJsonObject {
                        put("address", o.address)
                        put("port", o.port)
                        putJsonArray("users") {
                            addJsonObject {
                                put("id", o.credential)
                                put("encryption", o.encryption.ifEmpty { "none" })
                                if (o.flow.isNotEmpty()) put("flow", o.flow)
                            }
                        }
                    }
                }
                Protocol.VMESS -> putJsonArray("vnext") {
                    addJsonObject {
                        put("address", o.address)
                        put("port", o.port)
                        putJsonArray("users") {
                            addJsonObject {
                                put("id", o.credential)
                                put("security", o.encryption.ifEmpty { "auto" })
                            }
                        }
                    }
                }
                Protocol.TROJAN -> putJsonArray("servers") {
                    addJsonObject {
                        put("address", o.address)
                        put("port", o.port)
                        put("password", o.credential)
                    }
                }
                Protocol.SHADOWSOCKS -> putJsonArray("servers") {
                    addJsonObject {
                        put("address", o.address)
                        put("port", o.port)
                        put("method", o.encryption)
                        put("password", o.credential)
                    }
                }
            }
        }
        put("streamSettings", streamSettings(o))
    }

    private fun streamSettings(o: Outbound) = buildJsonObject {
        put("network", o.network)
        put("security", o.security)
        when (o.security) {
            "tls" -> putJsonObject("tlsSettings") {
                if (o.sni.isNotEmpty()) put("serverName", o.sni)
                if (o.fingerprint.isNotEmpty()) put("fingerprint", o.fingerprint)
                if (o.alpn.isNotEmpty()) putJsonArray("alpn") { o.alpn.forEach { add(it) } }
                if (o.allowInsecure) put("allowInsecure", true)
            }
            "reality" -> putJsonObject("realitySettings") {
                put("serverName", o.sni)
                put("fingerprint", o.fingerprint.ifEmpty { "chrome" })
                put("publicKey", o.publicKey)
                put("shortId", o.shortId)
                if (o.spiderX.isNotEmpty()) put("spiderX", o.spiderX)
            }
        }
        when (o.network) {
            "tcp", "raw" -> if (o.headerType == "http") {
                putJsonObject("tcpSettings") {
                    putJsonObject("header") {
                        put("type", "http")
                        putJsonObject("request") {
                            putJsonArray("path") { add(o.path.ifEmpty { "/" }) }
                            if (o.host.isNotEmpty()) {
                                putJsonObject("headers") {
                                    putJsonArray("Host") { o.host.split(',').forEach { add(it.trim()) } }
                                }
                            }
                        }
                    }
                }
            }
            "ws" -> putJsonObject("wsSettings") {
                put("path", o.path.ifEmpty { "/" })
                if (o.host.isNotEmpty()) put("host", o.host)
            }
            "httpupgrade" -> putJsonObject("httpupgradeSettings") {
                put("path", o.path.ifEmpty { "/" })
                if (o.host.isNotEmpty()) put("host", o.host)
            }
            "xhttp" -> putJsonObject("xhttpSettings") {
                put("path", o.path.ifEmpty { "/" })
                if (o.host.isNotEmpty()) put("host", o.host)
                if (o.mode.isNotEmpty()) put("mode", o.mode)
                if (o.xhttpExtra.isNotEmpty()) {
                    runCatching { Json.parseToJsonElement(o.xhttpExtra) }.getOrNull()?.let { put("extra", it) }
                }
            }
            "grpc" -> putJsonObject("grpcSettings") {
                put("serviceName", o.serviceName)
                if (o.authority.isNotEmpty()) put("authority", o.authority)
                if (o.mode == "multi") put("multiMode", true)
            }
            "kcp" -> putJsonObject("kcpSettings") {
                if (o.headerType.isNotEmpty()) putJsonObject("header") { put("type", o.headerType) }
                if (o.path.isNotEmpty()) put("seed", o.path)
            }
        }
    }

    private val Protocol.xrayName
        get() = when (this) {
            Protocol.VLESS -> "vless"
            Protocol.VMESS -> "vmess"
            Protocol.TROJAN -> "trojan"
            Protocol.SHADOWSOCKS -> "shadowsocks"
        }
}
