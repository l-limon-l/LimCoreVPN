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
    /** Off: the tunnel inbound doesn't sniff domains. */
    val sniffing: Boolean = true,
    /** Local DNS: tunnel DNS queries go to Xray's DNS, which also listens on this port. */
    val localDnsPort: Int? = null,
    /** Enforce DNS routing in the native core, including full JSON subscriptions. */
    val dnsThroughVpn: Boolean = false,
    /** byedpi ("AntiFilter") listening on this loopback port: proxy outbounds dial through it instead of the fragment helper. */
    val byedpiPort: Int? = null,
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
    const val BYEDPI_TAG = "limcore-byedpi"

    /**
     * Applies [tweaks]: fragmentation routes every proxy outbound's connection through a
     * "fragment" freedom outbound (sockopt.dialerProxy); mux is enabled where compatible.
     */
    fun applyTweaks(configJson: String, tweaks: ConfigTweaks): String {
        if (!tweaks.fragment.active && !tweaks.mux.enabled && tweaks.localProxy == null && tweaks.routing == null &&
            tweaks.sniffing && tweaks.localDnsPort == null && !tweaks.dnsThroughVpn && tweaks.byedpiPort == null && !tweaks.torrentBypass
        ) {
            return configJson
        }
        val config = Json.parseToJsonElement(configJson).jsonObject
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().map { it as? JsonObject ?: return configJson }
        val tweaked = outbounds.map { outbound ->
            if (outbound.string("protocol") !in PROXY_PROTOCOLS) return@map outbound
            var result = outbound
            if (tweaks.byedpiPort != null) {
                result = withDialerProxy(result, BYEDPI_TAG)
            } else if (tweaks.fragment.active) {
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
            tweaks.byedpiPort != null -> listOf(byedpiOutbound(tweaks.byedpiPort))
            tweaks.fragment.active && outbounds.none { it.string("tag") == FRAGMENT_TAG } -> listOf(fragmentOutbound(tweaks.fragment))
            else -> emptyList()
        }
        var result = JsonObject(config + ("outbounds" to JsonArray(tweaked + extra)))
        tweaks.routing?.takeUnless { it.isEmpty }?.let { result = withRouting(result, it) }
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
     * Local DNS (Happ's "Use local DNS"): DNS queries from the tunnel go to Xray's DNS
     * module, which also answers on 127.0.0.1:[port] for apps that ask it directly.
     */
    private fun withLocalDns(config: JsonObject, port: Int): JsonObject {
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val dnsOut = outbounds.firstOrNull { it.string("protocol") == "dns" }?.string("tag")
        val extraOutbound = if (dnsOut == null) {
            listOf(
                buildJsonObject {
                    put("tag", DNS_OUT_TAG)
                    put("protocol", "dns")
                },
            )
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
        val dns = profileDns(config["dns"] as? JsonObject, profile)
        // Queries of the profile's DNS: plain-UDP domestic ones leave outside the tunnel,
        // the rest (the remote server) always goes through the proxy.
        val dnsRules = if (dns == null) {
            emptyList()
        } else {
            buildList {
                if (profile.domesticDnsType == RoutingProfile.DNS_DOU && profile.domesticDnsIp.isNotBlank()) {
                    add(
                        buildJsonObject {
                            putJsonArray("inboundTag") { add(PROFILE_DNS_TAG) }
                            putJsonArray("ip") { add(profile.domesticDnsIp.trim()) }
                            put("outboundTag", ROUTING_DIRECT_TAG)
                        },
                    )
                }
                if (proxyTarget != null) {
                    add(
                        buildJsonObject {
                            putJsonArray("inboundTag") { add(PROFILE_DNS_TAG) }
                            put(proxyTarget.first, proxyTarget.second)
                        },
                    )
                }
            }
        }
        val newRules = dnsRules + leading + added + rules.drop(leading.size) + tail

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
        val changes = mutableMapOf<String, kotlinx.serialization.json.JsonElement>(
            "routing" to newRouting,
            "outbounds" to JsonArray(outbounds + extraOutbounds),
        )
        if (dns != null) changes["dns"] = dns
        return JsonObject(config + changes)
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
        val leading = rules.takeWhile { it.string("outboundTag") in dnsTags || PROFILE_DNS_TAG in it.inboundTags() }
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

    /**
     * DNS of a routing profile: the domestic server answers for direct domains (outside
     * the tunnel), the remote one for everything else (through the proxy). Null when the
     * profile sets no DNS. Other DNS options of the config are kept.
     */
    private fun profileDns(current: JsonObject?, profile: RoutingProfile): JsonObject? {
        if (!profile.hasDns) return null
        fun doh(domainOrUrl: String) = domainOrUrl.trim().let { if (it.startsWith("https://")) it else "https://$it/dns-query" }
        fun hostOf(url: String) = url.substringAfter("://").substringBefore('/').substringBefore(':')
        val remote = when {
            profile.remoteDnsType == RoutingProfile.DNS_DOH && profile.remoteDnsDomain.isNotBlank() -> doh(profile.remoteDnsDomain)
            profile.remoteDnsIp.isNotBlank() -> profile.remoteDnsIp.trim()
            else -> null
        }
        val domestic = when {
            profile.domesticDnsType == RoutingProfile.DNS_DOH && profile.domesticDnsDomain.isNotBlank() ->
                doh(profile.domesticDnsDomain).replaceFirst("https://", "https+local://")
            profile.domesticDnsIp.isNotBlank() -> profile.domesticDnsIp.trim()
            else -> null
        }
        val directDomains = profile.directDomains.filterNot { it.startsWith("geoip:") }
        val hosts = buildMap {
            (current?.get("hosts") as? JsonObject)?.let { putAll(it) }
            profile.dnsHosts.forEach { (host, ip) -> put(host, JsonPrimitive(ip)) }
            // Let DoH servers be reached without resolving their own names first.
            if (remote != null && remote.startsWith("https") && profile.remoteDnsIp.isNotBlank()) {
                put(hostOf(remote), JsonPrimitive(profile.remoteDnsIp.trim()))
            }
            if (domestic != null && domestic.startsWith("https") && profile.domesticDnsIp.isNotBlank()) {
                put(hostOf(domestic), JsonPrimitive(profile.domesticDnsIp.trim()))
            }
        }
        val servers = buildList {
            if (domestic != null) {
                add(
                    buildJsonObject {
                        put("address", domestic)
                        if (directDomains.isNotEmpty()) putJsonArray("domains") { directDomains.forEach { add(it) } }
                        put("skipFallback", directDomains.isNotEmpty())
                    },
                )
            }
            if (remote != null) {
                add(JsonPrimitive(remote))
            } else {
                (current?.get("servers") as? JsonArray)?.let { addAll(it) }
            }
        }
        return JsonObject(
            current.orEmpty() + mapOf(
                "servers" to JsonArray(servers),
                "hosts" to JsonObject(hosts),
                "tag" to JsonPrimitive(PROFILE_DNS_TAG),
            ),
        )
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

    private fun byedpiOutbound(port: Int) = buildJsonObject {
        put("tag", BYEDPI_TAG)
        put("protocol", "socks")
        putJsonObject("settings") {
            putJsonArray("servers") {
                addJsonObject {
                    put("address", "127.0.0.1")
                    put("port", port)
                }
            }
        }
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

    /** Address of the server behind [tag] (or the first proxy outbound), for TCP/ICMP pings. */
    fun serverOf(profile: Profile, tag: String? = null): Pair<String, Int>? {
        if (profile.outbound != null) return profile.outbound.address to profile.outbound.port
        val config = Json.parseToJsonElement(profile.xrayJson ?: return null).jsonObject
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val outbound = outbounds.firstOrNull { tag == null && it.string("protocol") in PROXY_PROTOCOLS || it.string("tag") == tag }
            ?: return null
        val settings = outbound["settings"] as? JsonObject ?: return null
        wireGuardEndpoint(settings)?.let { return it }
        val server = listOf("vnext", "servers").firstNotNullOfOrNull { (settings[it] as? JsonArray)?.firstOrNull() as? JsonObject }
            ?: settings
        val address = server.string("address") ?: return null
        val port = (server["port"] as? JsonPrimitive)?.intOrNull ?: return null
        return address to port
    }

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
