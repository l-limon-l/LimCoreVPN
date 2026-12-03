package com.limcore.vpn.xray

import com.limcore.vpn.data.FragmentSettings
import com.limcore.vpn.data.MuxSettings
import com.limcore.vpn.data.Outbound
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.Protocol
import com.limcore.vpn.data.RoutingProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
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

    /** Proxy-only mode: no VPN, apps use this SOCKS inbound directly (empty [username] = no auth). */
    data class Proxy(val port: Int, val allowLan: Boolean, val username: String = "", val password: String = "") : LocalInbound
}

/** A local inbound for other apps or LAN devices; an empty [username] means no authorization. */
data class ProxyInbound(val port: Int, val username: String = "", val password: String = "")

/** SOCKS5 and/or HTTP inbounds for other apps or LAN devices. */
data class LocalProxy(
    val socks: ProxyInbound?,
    val http: ProxyInbound?,
    val allowLan: Boolean,
)

/** User options applied on top of any server config. */
data class ConfigTweaks(
    val fragment: FragmentSettings = FragmentSettings(),
    val mux: MuxSettings = MuxSettings(),
    val localProxy: LocalProxy? = null,
    val routing: RoutingProfile? = null,
    /** Tags (lower-cased) of the routing profile's own geoip/geosite files; rules naming others are dropped. Null: not read. */
    val geoipTags: Set<String>? = null,
    val geositeTags: Set<String>? = null,
    /** The routing profile's DNS queryStrategy (UseIPv4 / UseIP); null keeps the config's. */
    val dnsQueryStrategy: String? = null,
    /** Off: the tunnel inbound doesn't sniff domains. */
    val sniffing: Boolean = true,
    /** Local DNS: tunnel DNS queries go to Xray's DNS, which also listens on this port. */
    val localDnsPort: Int? = null,
    /** Enforce DNS routing in the native core, including full JSON subscriptions. */
    val dnsThroughVpn: Boolean = false,
    /** BitTorrent goes direct, past the server (providers flag torrents seen on their servers). */
    val torrentBypass: Boolean = false,
    /** With [torrentBypass], these processes (torrent clients) go direct too; desktop only. */
    val torrentProcesses: List<String> = emptyList(),
)

/** Builds the Xray JSON config the VPN service runs. */
object XrayConfigBuilder {
    /** Runtime IP policy, interpreted by the native core without modifying subscriptions. */
    fun ipv4Only(configJson: String): String {
        val config = Json.parseToJsonElement(configJson).jsonObject
        return JsonObject(config + ("limcoreIPv4Only" to JsonPrimitive(true))).toString()
    }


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
        if (!tweaks.fragment.active && !tweaks.mux.enabled && tweaks.localProxy == null && tweaks.routing == null &&
            tweaks.sniffing && tweaks.localDnsPort == null && !tweaks.dnsThroughVpn && !tweaks.torrentBypass
        ) {
            return configJson
        }
        val config = Json.parseToJsonElement(configJson).jsonObject
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().map { it as? JsonObject ?: return configJson }
        val tweaked = outbounds.map { outbound ->
            if (outbound.string("protocol") !in PROXY_PROTOCOLS) return@map outbound
            var result = outbound
            if (tweaks.fragment.active) {
                result = withDialerProxy(result, FRAGMENT_TAG)
            }
            if (tweaks.mux.enabled && muxCompatible(result)) {
                result = JsonObject(
                    result + ("mux" to buildJsonObject {
                        put("enabled", true)
                        put("concurrency", tweaks.mux.concurrency)
                        put("xudpConcurrency", tweaks.mux.xudpConcurrency)
                        put("xudpProxyUDP443", tweaks.mux.xudpProxyUDP443)
                    }),
                )
            }
            result
        }
        val extra = when {
            tweaks.fragment.active && outbounds.none { it.string("tag") == FRAGMENT_TAG } -> listOf(fragmentOutbound(tweaks.fragment))
            else -> emptyList()
        }
        var result = JsonObject(config + ("outbounds" to JsonArray(tweaked + extra)))
        if (tweaks.routing != null) result = withRouting(result, tweaks)
        if (tweaks.torrentBypass) result = withTorrentBypass(result, tweaks.torrentProcesses)
        tweaks.localDnsPort?.let { result = withLocalDns(result, it) }
        tweaks.localProxy?.let { result = withLocalProxy(result, it) }
        if (!tweaks.sniffing) result = withoutSniffing(result)
        if (tweaks.dnsThroughVpn) result = JsonObject(result + ("limcoreDnsThroughVpn" to JsonPrimitive(true)))
        return result.toString()
    }

    const val LOCAL_DNS_TAG = "dns-in"
    private const val DNS_OUT_TAG = "limcore-dns-out"

    /**
     * Part D (Happ 4.5.6): with no rules Xray's dns outbound answers only A/AAAA and gives every
     * other query (MX, SRV, TXT, HTTPS…) an empty "success". LimCore's own dns outbound answers A/AAAA
     * itself and passes the rest on to the DNS server they were for, through [proxyTag] (as the core's
     * "DNS through VPN" policy does). No proxy: Xray's default, nothing leaves around the VPN.
     */
    internal fun ownDnsOutbound(tag: String, proxyTag: String?): JsonObject = buildJsonObject {
        put("tag", tag)
        put("protocol", "dns")
        if (proxyTag.isNullOrEmpty()) return@buildJsonObject
        putJsonObject("settings") {
            putJsonArray("rules") {
                addJsonObject {
                    put("action", "hijack")
                    put("qType", "1,28")
                }
                addJsonObject { put("action", "direct") }
            }
        }
        putJsonObject("streamSettings") { putJsonObject("sockopt") { put("dialerProxy", proxyTag) } }
    }

    /** The config's first proxy outbound (not freedom, blackhole, dns or loopback). */
    private fun firstProxyTag(outbounds: List<JsonObject>): String? = outbounds.firstOrNull {
        it.string("protocol") !in setOf("freedom", "blackhole", "dns", "loopback") && !it.string("tag").isNullOrEmpty()
    }?.string("tag")

    /**
     * Local DNS (Happ's "Use local DNS"): DNS queries from the tunnel go to Xray's DNS
     * module, which also answers on 127.0.0.1:[port] for apps that ask it directly.
     */
    private fun withLocalDns(config: JsonObject, port: Int): JsonObject {
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val dnsOut = outbounds.firstOrNull { it.string("protocol") == "dns" }?.string("tag")
        val extraOutbound = if (dnsOut == null) {
            listOf(ownDnsOutbound(DNS_OUT_TAG, firstProxyTag(outbounds)))
        } else {
            emptyList()
        }
        val inbound = buildJsonObject {
            put("tag", LOCAL_DNS_TAG)
            put("listen", "127.0.0.1")
            put("port", port)
            put("protocol", "dokodemo-door")
            putJsonObject("settings") {
                put("address", "1.1.1.1")
                put("port", 53)
                put("network", "tcp,udp")
            }
        }
        val routing = config["routing"] as? JsonObject ?: JsonObject(emptyMap())
        val rules = (routing["rules"] as? JsonArray).orEmpty()
        val rule = buildJsonObject {
            putJsonArray("inboundTag") {
                add(LOCAL_DNS_TAG)
                add(TUN_TAG)
            }
            put("port", "53")
            put("outboundTag", dnsOut ?: DNS_OUT_TAG)
        }
        val fixedRule = buildJsonObject {
            putJsonArray("inboundTag") { add(LOCAL_DNS_TAG) }
            put("outboundTag", dnsOut ?: DNS_OUT_TAG)
        }
        return JsonObject(
            config + mapOf(
                "inbounds" to JsonArray((config["inbounds"] as? JsonArray).orEmpty() + inbound),
                "outbounds" to JsonArray(outbounds + extraOutbound),
                "routing" to JsonObject(routing + ("rules" to JsonArray(listOf(rule, fixedRule) + rules))),
            ),
        )
    }

    /** Happ's "Packet analysis" off: the tunnel inbound doesn't sniff. */
    private fun withoutSniffing(config: JsonObject): JsonObject {
        val inbounds = (config["inbounds"] as? JsonArray).orEmpty().map { inbound ->
            val obj = inbound as? JsonObject ?: return@map inbound
            if (obj.string("tag") != TUN_TAG) return@map obj
            JsonObject(obj + ("sniffing" to buildJsonObject { put("enabled", false) }))
        }
        return JsonObject(config + ("inbounds" to JsonArray(inbounds)))
    }

    /**
     * First DNS server of a JSON config that the VPN interface can announce (a plain IP,
     * possibly with a scheme such as tcp:// or https://), or null.
     */
    fun jsonDnsServer(configJson: String): String? {
        val config = runCatching { Json.parseToJsonElement(configJson).jsonObject }.getOrNull() ?: return null
        val servers = ((config["dns"] as? JsonObject)?.get("servers") as? JsonArray).orEmpty()
        return servers.firstNotNullOfOrNull { server ->
            val address = (server as? JsonPrimitive)?.contentOrNull ?: (server as? JsonObject)?.string("address")
            address?.substringAfter("://")?.substringBefore('/')?.substringBefore(':')
                ?.takeIf { IPV4.matches(it) }
        }
    }

    private val IPV4 = Regex("""^(25[0-5]|2[0-4]\d|1?\d?\d)(\.(25[0-5]|2[0-4]\d|1?\d?\d)){3}$""")

    const val ROUTING_DIRECT_TAG = "limcore-direct"
    const val ROUTING_BLOCK_TAG = "limcore-block"
    /** The rule tags' prefix of the DNS servers' own rules, which stay ahead of everything the builder adds (Xray wants each tag once). */
    const val DNS_SERVER_RULE_TAG = "limcore-dns-server"

    /**
     * A routing profile on top of a server config (spec 3.2): rules for the DNS servers' addresses,
     * the config's own DNS rules, then every site list in the profile's route order and every IP
     * list in that order, then the config's other rules. "Proxy" goes where the config sends
     * everything else: its catch-all balancer if it has one, otherwise the first proxy outbound.
     */
    private fun withRouting(config: JsonObject, tweaks: ConfigTweaks): JsonObject {
        val profile = tweaks.routing ?: return config
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val routing = config["routing"] as? JsonObject ?: JsonObject(emptyMap())
        val rules = (routing["rules"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val catchAll = rules.lastOrNull { rule ->
            "balancerTag" in rule && rule.keys.all { it in setOf("balancerTag", "network", "type", "ruleTag") }
        }
        val proxyTarget: Pair<String, String>? = if (catchAll != null) {
            catchAll.string("balancerTag")?.let { "balancerTag" to it }
        } else {
            outbounds.firstOrNull { it.string("protocol") in PROXY_PROTOCOLS }?.string("tag")?.let { "outboundTag" to it }
        }
        val direct = "outboundTag" to ROUTING_DIRECT_TAG
        val block = "outboundTag" to ROUTING_BLOCK_TAG
        fun targetOf(outbound: String) = when (outbound) {
            RoutingProfile.PROXY -> proxyTarget
            RoutingProfile.DIRECT -> direct
            RoutingProfile.BLOCK -> block
            else -> null
        }
        fun known(list: List<String>) = withKnownTags(list, tweaks.geoipTags, tweaks.geositeTags)

        // All site lists in the route order, then all IP lists in it.
        val order = profile.routeOrder.takeIf { it in RoutingProfile.ROUTE_ORDERS } ?: RoutingProfile.DEFAULT_ROUTE_ORDER
        val added = buildList {
            for (ipLists in listOf(false, true)) {
                for (outbound in order.split('-')) {
                    val target = targetOf(outbound) ?: continue
                    val values = known(if (ipLists) profile.ips(outbound) else profile.sites(outbound))
                    if (values.isEmpty()) continue
                    add(
                        buildJsonObject {
                            putJsonArray(if (ipLists) "ip" else "domain") { values.forEach { add(it) } }
                            put(target.first, target.second)
                        },
                    )
                }
            }
        }

        // The DNS servers' addresses: the remote one through the proxy, the domestic one direct.
        fun dnsRule(ip: String, type: String, target: Pair<String, String>, which: String) = buildJsonObject {
            put("ruleTag", "$DNS_SERVER_RULE_TAG-$which")
            putJsonArray("ip") { add(ip) }
            put("port", if (type == RoutingProfile.DNS_DOH) "443" else "53")
            put(target.first, target.second)
        }
        val dnsRules = buildList {
            if (profile.remoteDnsIp.isNotBlank() && proxyTarget != null) add(dnsRule(profile.remoteDnsIp.trim(), profile.remoteDnsType, proxyTarget, "remote"))
            if (profile.domesticDnsIp.isNotBlank()) add(dnsRule(profile.domesticDnsIp.trim(), profile.domesticDnsType, direct, "domestic"))
        }

        // The config's DNS handling rules (port 53 / dns outbounds) stay ahead of the profile's.
        val dnsTags = outbounds.filter { it.string("protocol") == "dns" }.mapNotNull { it.string("tag") }.toSet()
        val leading = rules.takeWhile { it.string("outboundTag") in dnsTags }
        // Happ's "Global proxy" off: whatever no rule matched goes direct.
        val tail = if (profile.globalProxy) {
            emptyList()
        } else {
            listOf(
                buildJsonObject {
                    put("network", "tcp,udp")
                    put("outboundTag", ROUTING_DIRECT_TAG)
                },
            )
        }
        val newRules = dnsRules + leading + added + rules.drop(leading.size) + tail

        val extraOutbounds = buildList {
            if (outbounds.none { it.string("tag") == ROUTING_DIRECT_TAG }) {
                add(
                    buildJsonObject {
                        put("tag", ROUTING_DIRECT_TAG)
                        put("protocol", "freedom")
                        putJsonObject("settings") { put("domainStrategy", "UseIP") }
                    },
                )
            }
            if (outbounds.none { it.string("tag") == ROUTING_BLOCK_TAG }) {
                add(
                    buildJsonObject {
                        put("tag", ROUTING_BLOCK_TAG)
                        put("protocol", "blackhole")
                        putJsonObject("settings") { putJsonObject("response") { put("type", "http") } }
                    },
                )
            }
        }
        val newRouting = JsonObject(
            routing + mapOf(
                "rules" to JsonArray(newRules),
                "domainStrategy" to JsonPrimitive(profile.domainStrategy.ifEmpty { "AsIs" }),
            ),
        )
        var result = JsonObject(
            config + mapOf(
                "routing" to newRouting,
                "outbounds" to JsonArray(outbounds + extraOutbounds),
                "dns" to profileDns(
                    config["dns"] as? JsonObject,
                    profile,
                    known(profile.proxyDomains),
                    known(profile.directDomains),
                    tweaks.dnsQueryStrategy,
                ),
            ),
        )
        if (profile.fakeDns) result = withFakeDns(result)
        return result
    }

    /**
     * geoip:/geosite: rules whose tag the profile's own file lacks are dropped; plain domains, IPs
     * and ext: files pass untouched. Null tag sets (files not read) drop nothing.
     */
    fun withKnownTags(rules: List<String>, geoip: Set<String>?, geosite: Set<String>?): List<String> = rules.filter { rule ->
        val lower = rule.trim().lowercase()
        val ip = lower.startsWith("geoip:")
        val site = lower.startsWith("geosite:")
        val tags = if (ip) geoip else geosite
        if (!(ip || site) || tags == null) return@filter true
        // geoip:!cn negates, geosite:category-ads-all@ads picks an attribute.
        val tag = lower.substring(if (ip) 6 else 8).substringBefore('@').removePrefix("!")
        tag in tags
    }

    /** Fake DNS (spec 3.5): the pool, and the tunnel inbound's sniffing overriding fake addresses. */
    private fun withFakeDns(config: JsonObject): JsonObject {
        val pool = buildJsonObject {
            put("ipPool", "198.18.0.0/15")
            put("poolSize", 10000)
        }
        val inbounds = (config["inbounds"] as? JsonArray).orEmpty().map { inbound ->
            val obj = inbound as? JsonObject ?: return@map inbound
            val sniffing = obj["sniffing"] as? JsonObject
            if (obj.string("tag") != TUN_TAG || sniffing == null) return@map obj
            val overrides = (sniffing["destOverride"] as? JsonArray).orEmpty()
            val withFake = if (overrides.any { (it as? JsonPrimitive)?.contentOrNull == "fakedns" }) overrides else overrides + JsonPrimitive("fakedns")
            JsonObject(obj + ("sniffing" to JsonObject(sniffing + ("destOverride" to JsonArray(withFake)))))
        }
        return JsonObject(config + mapOf("fakedns" to JsonArray(listOf(pool)), "inbounds" to JsonArray(inbounds)))
    }

    /** Common BitTorrent ports (as in the OpenWrt app): DHT and peers that sniffing doesn't recognize. */
    const val TORRENT_PORTS = "6881-6889,51413"

    /**
     * Torrents go direct: sniffed BitTorrent (TCP and uTP), its usual ports and the given
     * client processes. The rules come right after the config's DNS rules, ahead of its own
     * (a provider's "bittorrent → proxy/block") and of a routing profile's.
     */
    private fun withTorrentBypass(config: JsonObject, processes: List<String>): JsonObject {
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val routing = config["routing"] as? JsonObject ?: JsonObject(emptyMap())
        val rules = (routing["rules"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val dnsTags = outbounds.filter { it.string("protocol") == "dns" }.mapNotNull { it.string("tag") }.toSet()
        val leading = rules.takeWhile {
            it.string("outboundTag") in dnsTags || PROFILE_DNS_TAG in it.inboundTags() || it.string("ruleTag")?.startsWith(DNS_SERVER_RULE_TAG) == true
        }
        val added = buildList {
            if (processes.isNotEmpty()) {
                add(
                    buildJsonObject {
                        putJsonArray("process") { processes.forEach { add(it) } }
                        put("outboundTag", ROUTING_DIRECT_TAG)
                    },
                )
            }
            add(
                buildJsonObject {
                    putJsonArray("protocol") { add("bittorrent") }
                    put("outboundTag", ROUTING_DIRECT_TAG)
                },
            )
            add(
                buildJsonObject {
                    put("port", TORRENT_PORTS)
                    put("outboundTag", ROUTING_DIRECT_TAG)
                },
            )
        }
        val direct = if (outbounds.any { it.string("tag") == ROUTING_DIRECT_TAG }) {
            emptyList()
        } else {
            listOf(
                buildJsonObject {
                    put("tag", ROUTING_DIRECT_TAG)
                    put("protocol", "freedom")
                },
            )
        }
        return JsonObject(
            config + mapOf(
                "routing" to JsonObject(routing + ("rules" to JsonArray(leading + added + rules.drop(leading.size)))),
                "outbounds" to JsonArray(outbounds + direct),
            ),
        )
    }

    private fun JsonObject.inboundTags(): List<String> =
        (this["inboundTag"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    const val PROFILE_DNS_TAG = "limcore-dns"

    /** A DNS server as Xray takes it: a DoH URL, or a plain IP on port 53; null if the profile has neither. */
    private fun dnsServer(type: String, url: String, ip: String): JsonElement? = when {
        type == RoutingProfile.DNS_DOH && url.isNotBlank() -> JsonPrimitive(url.trim())
        ip.isNotBlank() -> buildJsonObject {
            put("address", ip.trim())
            put("port", 53)
        }
        else -> null
    }

    private fun withDomains(server: JsonElement, domains: List<String>): JsonObject {
        val base = server as? JsonObject ?: buildJsonObject { put("address", (server as JsonPrimitive).content) }
        return JsonObject(base + ("domains" to JsonArray(domains.map(::JsonPrimitive))))
    }

    private fun hostOfUrl(url: String) = url.substringAfter("://").substringBefore('/').substringBefore(':')

    /**
     * DNS of a routing profile (spec 3.3): the remote server for everything, again for the proxied
     * sites, the domestic one for the direct sites; the profile's hosts plus the DoH servers' own
     * names, so they're reached without resolving them first. Other DNS options of the config stay.
     */
    private fun profileDns(
        current: JsonObject?,
        profile: RoutingProfile,
        proxySites: List<String>,
        directSites: List<String>,
        queryStrategy: String?,
    ): JsonObject {
        val remote = dnsServer(profile.remoteDnsType, profile.remoteDnsDomain, profile.remoteDnsIp)
        val domestic = dnsServer(profile.domesticDnsType, profile.domesticDnsDomain, profile.domesticDnsIp)
        val hosts = buildMap {
            (current?.get("hosts") as? JsonObject)?.let { putAll(it) }
            profile.dnsHosts.forEach { (host, ip) -> put(host, JsonPrimitive(ip)) }
            if (remote is JsonPrimitive && profile.remoteDnsIp.isNotBlank()) put(hostOfUrl(remote.content), JsonPrimitive(profile.remoteDnsIp.trim()))
            if (domestic is JsonPrimitive && profile.domesticDnsIp.isNotBlank()) {
                put(hostOfUrl(domestic.content), JsonPrimitive(profile.domesticDnsIp.trim()))
            }
        }
        var servers: List<JsonElement> = buildList {
            if (remote != null) {
                add(remote)
                if (proxySites.isNotEmpty()) add(withDomains(remote, proxySites))
            }
            if (domestic != null && directSites.isNotEmpty()) add(withDomains(domestic, directSites))
        }
        if (servers.isEmpty()) servers = (current?.get("servers") as? JsonArray).orEmpty()
        val changes = mutableMapOf<String, JsonElement>(
            "servers" to JsonArray(servers),
            "hosts" to JsonObject(hosts),
            "tag" to JsonPrimitive(PROFILE_DNS_TAG),
        )
        if (!queryStrategy.isNullOrEmpty()) changes["queryStrategy"] = JsonPrimitive(queryStrategy)
        return JsonObject(current.orEmpty() + changes)
    }

    const val LOCAL_SOCKS_TAG = "local-socks"
    const val LOCAL_HTTP_TAG = "local-http"

    /** Adds the local proxy inbounds; rules written for the tun apply to them as well. */
    private fun withLocalProxy(config: JsonObject, proxy: LocalProxy): JsonObject {
        val inbounds = (config["inbounds"] as? JsonArray).orEmpty()
        val sniffing = inbounds.firstNotNullOfOrNull { (it as? JsonObject)?.get("sniffing") }
        val listen = if (proxy.allowLan) "0.0.0.0" else "127.0.0.1"
        fun inbound(tag: String, protocol: String, settings: ProxyInbound) = buildJsonObject {
            val auth = settings.username.isNotEmpty()
            put("tag", tag)
            put("listen", listen)
            put("port", settings.port)
            put("protocol", protocol)
            putJsonObject("settings") {
                if (protocol == "socks") {
                    put("auth", if (auth) "password" else "noauth")
                    put("udp", true)
                }
                if (auth) {
                    putJsonArray("accounts") {
                        addJsonObject {
                            put("user", settings.username)
                            put("pass", settings.password)
                        }
                    }
                }
            }
            if (sniffing != null) put("sniffing", sniffing)
        }
        val added = listOfNotNull(
            proxy.socks?.let { inbound(LOCAL_SOCKS_TAG, "socks", it) },
            proxy.http?.let { inbound(LOCAL_HTTP_TAG, "http", it) },
        )
        if (added.isEmpty()) return config
        val routing = (config["routing"] as? JsonObject)?.let { routing ->
            val rules = (routing["rules"] as? JsonArray).orEmpty().map { rule ->
                val obj = rule as? JsonObject ?: return@map rule
                val tags = (obj["inboundTag"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                if (tags == null || TUN_TAG !in tags) return@map obj
                val local = added.map { it.string("tag")!! }
                JsonObject(obj + ("inboundTag" to JsonArray((tags + local).map(::JsonPrimitive))))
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

    /**
     * Mux can't carry XTLS Vision, XHTTP multiplexes on its own and Hysteria is QUIC; keep
     * existing mux as is.
     */
    private fun muxCompatible(outbound: JsonObject): Boolean {
        if ("mux" in outbound || outbound.string("protocol") == "hysteria") return false
        val settings = outbound["settings"] as? JsonObject
        val flow = (settings?.get("vnext") as? JsonArray)
            ?.firstOrNull()?.let { (it as? JsonObject)?.get("users") as? JsonArray }
            ?.firstOrNull()?.let { (it as? JsonObject)?.string("flow") }
            ?: settings?.string("flow")
        val network = (outbound["streamSettings"] as? JsonObject)?.string("network")
        return flow.isNullOrEmpty() && network != "xhttp"
    }

    private fun fragmentOutbound(fragment: FragmentSettings) = buildJsonObject {
        put("tag", FRAGMENT_TAG)
        put("protocol", "freedom")
        putJsonObject("settings") {
            if (fragment.enabled) {
                putJsonObject("fragment") {
                    put("packets", fragment.packets)
                    put("length", fragment.length)
                    put("interval", fragment.interval)
                    put("maxSplit", fragment.maxSplit)
                }
            }
            if (fragment.noises) {
                putJsonArray("noises") {
                    addJsonObject {
                        put("type", fragment.noiseType)
                        put("packet", fragment.noisePacket)
                        put("delay", fragment.noiseDelay)
                    }
                }
            }
        }
    }

    /**
     * Points Xray's error and access logs at files the Logs screen can show. "info" also
     * records why individual connections failed, which is what diagnosing needs.
     */
    /**
     * Preferred IP type "IPv6": direct connections try a host's IPv6 address first. Freedom
     * outbounds that already choose a strategy keep it; proxied traffic is resolved by the server.
     */
    fun preferIpv6(configJson: String): String {
        val config = Json.parseToJsonElement(configJson).jsonObject
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().map { element ->
            val outbound = element as? JsonObject ?: return@map element
            if ((outbound["protocol"] as? JsonPrimitive)?.contentOrNull != "freedom") return@map outbound
            val settings = outbound["settings"] as? JsonObject ?: JsonObject(emptyMap())
            if ("domainStrategy" in settings) return@map outbound
            JsonObject(outbound + ("settings" to JsonObject(settings + ("domainStrategy" to JsonPrimitive("UseIPv6v4")))))
        }
        return JsonObject(config + ("outbounds" to JsonArray(outbounds))).toString()
    }

    fun withLogs(configJson: String, errorLog: String, accessLog: String, level: String = "info"): String {
        val config = Json.parseToJsonElement(configJson).jsonObject
        return JsonObject(
            config + ("log" to buildJsonObject {
                put("loglevel", level)
                put("error", errorLog)
                put("access", accessLog)
            }),
        ).toString()
    }

    /**
     * A light config for measuring delay "via proxy" through a temporary core: the
     * profile's outbounds only, with every request sent to one proxy outbound — [target]
     * (a balancer member) or the first proxy outbound. The provider's routing, DNS and
     * observatory are left out: they would make each test core load thousands of rules,
     * open DoH sessions and depend on DNS servers, while the test is about the server.
     */
    fun buildForDelayTest(profile: Profile, target: String? = null): String {
        val config = Json.parseToJsonElement(build(profile)).jsonObject
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val targetTag = target
            ?: outbounds.firstOrNull { it.string("protocol") in PROXY_PROTOCOLS }?.string("tag")
        val result = buildJsonObject {
            putJsonObject("log") { put("loglevel", "none") }
            config["policy"]?.let { put("policy", it) }
            putJsonArray("inbounds") {}
            put("outbounds", JsonArray(outbounds))
            putJsonObject("routing") {
                put("domainStrategy", "AsIs")
                putJsonArray("rules") {
                    loopbackRules(config, outbounds).forEach { add(it) }
                    if (targetTag != null) {
                        addJsonObject {
                            put("network", "tcp,udp")
                            put("outboundTag", targetTag)
                        }
                    }
                }
            }
        }
        return result.toString()
    }

    /** The inbound tags under which the config's loopback outbounds send their traffic through the rules again. */
    private fun loopbackTags(config: JsonObject): List<String> = (config["outbounds"] as? JsonArray).orEmpty()
        .mapNotNull { it as? JsonObject }
        .filter { it.string("protocol") == "loopback" }
        .mapNotNull { (it["settings"] as? JsonObject)?.string("inboundTag") }
        .filter { it.isNotEmpty() }
        .distinct()

    private val LOOPBACK_RULE_KEYS = setOf("inboundTag", "network", "port", "type", "ruleTag", "outboundTag", "balancerTag")

    /**
     * What a delay test keeps of the config's routing when it has loopback outbounds: where their
     * traffic goes. Without those rules it would match the test's own catch-all and come back to the
     * loopback (or to the proxy dialing through it) endlessly. Rules with other conditions (sites, IPs)
     * are left out, they may need geo files; a balancer is replaced by its first member, as a test core
     * has no observatory; what no rule takes goes to the first outbound, as in Xray.
     */
    private fun loopbackRules(config: JsonObject, outbounds: List<JsonObject>): List<JsonObject> {
        val loopTags = loopbackTags(config)
        if (loopTags.isEmpty()) return emptyList()
        val routing = config["routing"] as? JsonObject
        val loopbacks = outbounds.filter { it.string("protocol") == "loopback" }.mapNotNull { it.string("tag") }.toSet()
        fun memberOf(balancerTag: String?): String? {
            val balancer = (routing?.get("balancers") as? JsonArray).orEmpty()
                .mapNotNull { it as? JsonObject }.firstOrNull { it.string("tag") == balancerTag } ?: return null
            val prefixes = (balancer["selector"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            return outbounds.mapNotNull { it.string("tag") }
                .firstOrNull { tag -> tag.isNotEmpty() && tag !in loopbacks && prefixes.any { tag.startsWith(it) } }
        }
        return buildList {
            for (rule in (routing?.get("rules") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }) {
                if (rule.isEmpty() || rule.keys.any { it !in LOOPBACK_RULE_KEYS }) continue
                val any = "inboundTag" !in rule
                val named = when (val value = rule["inboundTag"]) {
                    null -> loopTags
                    is JsonPrimitive -> value.contentOrNull.orEmpty().split(',')
                    else -> rule.inboundTags()
                }
                val tags = named.filter { it in loopTags }
                if (tags.isEmpty()) continue
                val target = if ("balancerTag" in rule) memberOf(rule.string("balancerTag")) else rule.string("outboundTag")
                if (target.isNullOrEmpty() || any && target in loopbacks) continue
                add(JsonObject(rule - "balancerTag" + ("inboundTag" to JsonArray(tags.map(::JsonPrimitive))) + ("outboundTag" to JsonPrimitive(target))))
            }
            outbounds.firstOrNull()?.string("tag")?.takeIf { it.isNotEmpty() }?.let { first ->
                add(buildJsonObject {
                    putJsonArray("inboundTag") { loopTags.forEach { add(it) } }
                    put("network", "tcp,udp")
                    put("outboundTag", first)
                })
            }
        }
    }

    /** Address of the server behind [tag] (or the first proxy outbound), for TCP/ICMP pings. */
    fun serverOf(profile: Profile, tag: String? = null): Pair<String, Int>? {
        if (profile.outbound != null) return profile.outbound.address to profile.outbound.port
        val config = Json.parseToJsonElement(profile.xrayJson ?: return null).jsonObject
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val outbound = outbounds.firstOrNull { tag == null && it.string("protocol") in PROXY_PROTOCOLS || it.string("tag") == tag }
            // A WireGuard-only config (wireguard:// links, manual entry).
            ?: outbounds.firstOrNull { tag == null && it.string("protocol") == "wireguard" }
            ?: return null
        val settings = outbound["settings"] as? JsonObject ?: return null
        wireGuardEndpoint(settings)?.let { return it }
        val server = listOf("vnext", "servers").firstNotNullOfOrNull { (settings[it] as? JsonArray)?.firstOrNull() as? JsonObject }
            ?: settings
        val address = server.string("address") ?: return null
        val port = (server["port"] as? JsonPrimitive)?.intOrNull ?: return null
        return address to port
    }

    /**
     * Whether the server answers only over UDP (Hysteria2, WireGuard): a TCP ping can't reach it,
     * so delay tests ping it by ICMP instead.
     */
    fun isUdpServer(profile: Profile, tag: String? = null): Boolean {
        if (profile.outbound != null) return false
        val config = runCatching { Json.parseToJsonElement(profile.xrayJson ?: return false).jsonObject }.getOrNull() ?: return false
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val outbound = outbounds.firstOrNull { tag == null && it.string("protocol") in PROXY_PROTOCOLS || it.string("tag") == tag }
            ?: outbounds.firstOrNull { tag == null && it.string("protocol") == "wireguard" }
            ?: return false
        return outbound.string("protocol") in UDP_PROTOCOLS
    }

    private val UDP_PROTOCOLS = setOf("hysteria", "wireguard")

    /** A WireGuard peer's endpoint ("host:port", "[v6]:port") as address and port. */
    fun wireGuardEndpoint(settings: JsonObject): Pair<String, Int>? {
        val peer = (settings["peers"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        val endpoint = (peer["endpoint"] as? JsonPrimitive)?.contentOrNull ?: return null
        val port = endpoint.substringAfterLast(':').toIntOrNull() ?: return null
        val host = endpoint.substringBeforeLast(':').removePrefix("[").removeSuffix("]")
        return host.takeIf { it.isNotEmpty() }?.let { it to port }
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
            add(ownDnsOutbound("dns-out", PROXY_TAG))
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

    private val prettyJson = Json {
        prettyPrint = true
        @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
        prettyPrintIndent = "  "
    }

    /** Local ports of the standalone configs shown in the editor, as usual for Xray clients. */
    const val EDITOR_SOCKS_PORT = 10808
    const val EDITOR_HTTP_PORT = 10809

    /**
     * The config shown in the server editor, pretty-printed: a JSON profile as it is, a
     * share link as a standalone Xray config with local SOCKS/HTTP inbounds. Either way
     * its inbounds are swapped for the tunnel when the server is used.
     */
    fun editableJson(profile: Profile): String {
        val raw = profile.xrayJson ?: standaloneConfig(profile.name, requireNotNull(profile.outbound))
        return prettyJson.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(raw))
    }

    private fun standaloneConfig(name: String, outbound: Outbound): String {
        val base = Json.parseToJsonElement(fromOutbound(outbound)).jsonObject
        val localTags = listOf("socks", "http")
        return buildJsonObject {
            put("remarks", name)
            base["log"]?.let { put("log", it) }
            base["dns"]?.let { put("dns", it) }
            putJsonArray("inbounds") {
                addJsonObject {
                    put("tag", "socks")
                    put("listen", "127.0.0.1")
                    put("port", EDITOR_SOCKS_PORT)
                    put("protocol", "socks")
                    putJsonObject("settings") { put("udp", true) }
                    base["inbounds"]?.jsonArray?.firstOrNull()?.jsonObject?.get("sniffing")?.let { put("sniffing", it) }
                }
                addJsonObject {
                    put("tag", "http")
                    put("listen", "127.0.0.1")
                    put("port", EDITOR_HTTP_PORT)
                    put("protocol", "http")
                }
            }
            base["outbounds"]?.let { put("outbounds", it) }
            (base["routing"] as? JsonObject)?.let { routing ->
                val rules = (routing["rules"] as? JsonArray).orEmpty().map { rule ->
                    val obj = rule.jsonObject
                    if ("inboundTag" in obj) JsonObject(obj + ("inboundTag" to JsonArray(localTags.map(::JsonPrimitive)))) else obj
                }
                put("routing", JsonObject(routing + ("rules" to JsonArray(rules))))
            }
        }.toString()
    }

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
        (config["routing"] as? JsonObject)?.let { adapted["routing"] = retargetRules(it, replacedTags, loopbackTags(config)) }
        return JsonObject(adapted).toString()
    }

    /** [loopTags]: tags loopback outbounds use too, their traffic must keep matching the rules. */
    private fun retargetRules(routing: JsonObject, replacedTags: Set<String>, loopTags: List<String>): JsonObject {
        val rules = routing["rules"] as? JsonArray ?: return routing
        val retargeted = rules.map { rule ->
            val obj = rule as? JsonObject ?: return@map rule
            val tags = obj["inboundTag"] as? JsonArray ?: return@map rule
            val names = tags.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            if (names.none { it in replacedTags }) return@map rule
            val updated = (names.filterNot { it in replacedTags && it !in loopTags } + TUN_TAG).distinct()
            JsonObject(obj + ("inboundTag" to JsonArray(updated.map(::JsonPrimitive))))
        }
        return JsonObject(routing + ("rules" to JsonArray(retargeted)))
    }

    private fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

    /**
     * Credentials of the first inbound of [protocol] ("socks" or "http") in a server JSON
     * config, for the "from JSON" authorization mode; null if it has none.
     */
    fun jsonInboundAccount(configJson: String, protocol: String): Pair<String, String>? {
        val config = runCatching { Json.parseToJsonElement(configJson).jsonObject }.getOrNull() ?: return null
        return (config["inbounds"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .filter { it.string("protocol") == protocol }
            .firstNotNullOfOrNull { inbound ->
                val account = ((inbound["settings"] as? JsonObject)?.get("accounts") as? JsonArray)?.firstOrNull() as? JsonObject
                val user = account?.string("user")
                if (user.isNullOrEmpty()) null else user to account.string("pass").orEmpty()
            }
    }

    private fun JsonObjectBuilder.putStats() {
        putJsonObject("stats") {}
        putJsonObject("policy") { put("system", statsPolicy()) }
    }

    private fun statsPolicy() = buildJsonObject {
        put("statsInboundUplink", true)
        put("statsInboundDownlink", true)
        // Per-outbound counters split the statistics into proxy and direct traffic.
        put("statsOutboundUplink", true)
        put("statsOutboundDownlink", true)
    }

    /** Tags of outbounds that send traffic straight to the internet (freedom), not the fragment helper. */
    fun directOutboundTags(configJson: String): List<String> {
        val config = runCatching { Json.parseToJsonElement(configJson).jsonObject }.getOrNull() ?: return emptyList()
        return (config["outbounds"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .filter { it.string("protocol") == "freedom" && it.string("tag") != FRAGMENT_TAG }
            .mapNotNull { it.string("tag") }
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
            is LocalInbound.Proxy -> {
                put("listen", if (inbound.allowLan) "0.0.0.0" else "127.0.0.1")
                put("port", inbound.port)
                put("protocol", "socks")
                putJsonObject("settings") {
                    put("auth", if (inbound.username.isEmpty()) "noauth" else "password")
                    if (inbound.username.isNotEmpty()) {
                        putJsonArray("accounts") {
                            addJsonObject {
                                put("user", inbound.username)
                                put("pass", inbound.password)
                            }
                        }
                    }
                    put("udp", true)
                    if (userLevel != 0) put("userLevel", userLevel)
                }
            }
        }
        // Part D (Happ 4.8.3): behind the tunnel traffic comes by IP address, so a JSON config's domain
        // rules match only with sniffing; its inbound was written for apps that send names. Behind the
        // tun (and hev's SOCKS) http/tls/quic are always sniffed; a config that sniffed nothing gets
        // routeOnly. «Анализ пакетов» off still turns it off (withoutSniffing).
        val tunnel = inbound !is LocalInbound.Proxy
        val sniffs = (sniffing?.get("enabled") as? JsonPrimitive)?.booleanOrNull == true
        if (sniffing != null && tunnel && sniffs) {
            val overrides = (sniffing["destOverride"] as? JsonArray).orEmpty().toMutableList()
            for (p in listOf("http", "tls", "quic")) if (overrides.none { (it as? JsonPrimitive)?.contentOrNull == p }) overrides += JsonPrimitive(p)
            put("sniffing", JsonObject(sniffing + ("destOverride" to JsonArray(overrides))))
        } else if (sniffing != null && !tunnel) {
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
                if (o.pinnedPeerCertSha256.isNotEmpty()) put("pinnedPeerCertSha256", o.pinnedPeerCertSha256)
                if (o.verifyPeerCertByName.isNotEmpty()) put("verifyPeerCertByName", o.verifyPeerCertByName)
                // Xray refuses allowInsecure, which pinning replaces; links often carry both.
                if (o.allowInsecure && o.pinnedPeerCertSha256.isEmpty()) put("allowInsecure", true)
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
