package com.limcore.vpn.data

import com.limcore.vpn.parser.decodeBase64OrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URLDecoder
import java.util.Base64
import java.util.UUID

/**
 * A routing profile in the spirit of Happ's (docs/happ-spec/routing.md): domains/IPs that go
 * through the proxy, direct or are blocked (Xray syntax: domain:, full:, regexp:, geosite:,
 * geoip:, CIDRs) in the order [routeOrder] names, whether everything else uses the proxy, the
 * remote and domestic DNS servers and the profile's own geo files. A profile belongs to one
 * owner (the server list or a subscription), where its name is its identity.
 *
 * The defaults are those of the older stored format; [create] makes a new profile with Happ's.
 */
@Serializable
data class RoutingProfile(
    /** Stable id: names the profile's geo folder. */
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val directDomains: List<String> = emptyList(),
    val directIps: List<String> = emptyList(),
    val proxyDomains: List<String> = emptyList(),
    val proxyIps: List<String> = emptyList(),
    val blockDomains: List<String> = emptyList(),
    val blockIps: List<String> = emptyList(),
    /** Xray routing.domainStrategy: AsIs, IPIfNonMatch or IPOnDemand. */
    val domainStrategy: String = "IPIfNonMatch",
    /** Off: only what the rules send through the proxy uses it, everything else goes direct. */
    val globalProxy: Boolean = true,
    /** Which outbound's lists come first: one of [ROUTE_ORDERS]. */
    val routeOrder: String = DEFAULT_ROUTE_ORDER,
    /** DNS through the proxy: DoH (URL) or DoU (plain IP). */
    val remoteDnsType: String = DNS_DOH,
    val remoteDnsDomain: String = "",
    val remoteDnsIp: String = "",
    /** DNS for direct domains, queried outside the tunnel. */
    val domesticDnsType: String = DNS_DOU,
    val domesticDnsDomain: String = "",
    val domesticDnsIp: String = "",
    /** Static host → IP entries. */
    val dnsHosts: Map<String, String> = emptyMap(),
    /** Empty: a copy of the bundled file (profiles from before per-profile geo URLs). */
    val geoipUrl: String = "",
    val geositeUrl: String = "",
    val fakeDns: Boolean = false,
    /** The payload's LastUpdated (unix seconds), import time if it had none. */
    val lastUpdated: Long = 0,
) {
    val isEmpty: Boolean
        get() = listOf(directDomains, directIps, proxyDomains, proxyIps, blockDomains, blockIps).all { it.isEmpty() } &&
            globalProxy && !hasDns && !fakeDns

    val hasDns: Boolean
        get() = remoteDnsDomain.isNotBlank() || remoteDnsIp.isNotBlank() ||
            domesticDnsDomain.isNotBlank() || domesticDnsIp.isNotBlank() || dnsHosts.isNotEmpty()

    val hasGeoFiles: Boolean get() = geoipUrl.isNotBlank() || geositeUrl.isNotBlank()

    /** The site rules of one outbound ("proxy", "direct", "block"). */
    fun sites(outbound: String): List<String> = when (outbound) {
        PROXY -> proxyDomains
        DIRECT -> directDomains
        BLOCK -> blockDomains
        else -> emptyList()
    }

    /** The IP rules of one outbound. */
    fun ips(outbound: String): List<String> = when (outbound) {
        PROXY -> proxyIps
        DIRECT -> directIps
        BLOCK -> blockIps
        else -> emptyList()
    }

    fun withRules(outbound: String, sites: List<String>, ips: List<String>): RoutingProfile = when (outbound) {
        PROXY -> copy(proxyDomains = sites, proxyIps = ips)
        DIRECT -> copy(directDomains = sites, directIps = ips)
        BLOCK -> copy(blockDomains = sites, blockIps = ips)
        else -> this
    }

    /** Same rules, DNS and URLs (ignores id, name and lastUpdated). */
    fun sameContent(other: RoutingProfile): Boolean =
        copy(id = "", name = "", lastUpdated = 0) == other.copy(id = "", name = "", lastUpdated = 0)

    /** Happ's payload object (5.4), its keys in Happ's order. */
    fun happJson(): JsonObject = buildJsonObject {
        fun array(key: String, values: List<String>) = putJsonArray(key) { values.forEach { add(JsonPrimitive(it)) } }
        array("BlockIp", blockIps)
        array("BlockSites", blockDomains)
        array("DirectIp", directIps)
        array("DirectSites", directDomains)
        putJsonObject("DnsHosts") { dnsHosts.toSortedMap().forEach { (host, ip) -> put(host, ip) } }
        put("DomainStrategy", domainStrategy)
        put("DomesticDNSDomain", domesticDnsDomain)
        put("DomesticDNSIP", domesticDnsIp)
        put("DomesticDNSType", domesticDnsType)
        put("FakeDNS", fakeDns.toString())
        put("Geoipurl", geoipUrl)
        put("Geositeurl", geositeUrl)
        put("GlobalProxy", globalProxy.toString())
        put("LastUpdated", if (lastUpdated > 0) lastUpdated else System.currentTimeMillis() / 1000)
        put("Name", name)
        array("ProxyIp", proxyIps)
        array("ProxySites", proxyDomains)
        put("RemoteDNSDomain", remoteDnsDomain)
        put("RemoteDNSIP", remoteDnsIp)
        put("RemoteDNSType", remoteDnsType)
        put("RouteOrder", routeOrder)
    }

    companion object {
        const val DNS_DOH = "DoH"
        const val DNS_DOU = "DoU"
        val DNS_TYPES = listOf(DNS_DOH, DNS_DOU)

        const val PROXY = "proxy"
        const val DIRECT = "direct"
        const val BLOCK = "block"
        val OUTBOUNDS = listOf(PROXY, DIRECT, BLOCK)

        const val DEFAULT_ROUTE_ORDER = "block-direct-proxy"
        val ROUTE_ORDERS = listOf(
            "block-proxy-direct", "block-direct-proxy", "proxy-direct-block",
            "proxy-block-direct", "direct-proxy-block", "direct-block-proxy",
        )
        val DOMAIN_STRATEGIES = listOf("AsIs", "IPIfNonMatch", "IPOnDemand")

        /** The LAN networks Happ puts into Direct IP (also the list editor's "Add LAN addresses"). */
        val LAN_NETWORKS = listOf(
            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "224.0.0.0/4", "255.255.255.255",
        )
        /** Preserve the draft (including comments and commas) and append only missing addresses. */
        fun addLocalNetworks(text: String): String {
            val present = text.splitToSequence('\n', ',').map { it.trim() }.toHashSet()
            val missing = LAN_NETWORKS.filterNot { it in present }
            if (missing.isEmpty()) return text
            val separator = if (text.isEmpty() || text.endsWith('\n')) "" else "\n"
            return text + separator + missing.joinToString("\n")
        }

        const val DEFAULT_GEOIP_URL = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat"
        const val DEFAULT_GEOSITE_URL = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat"
        const val MAX_NAME_LENGTH = 127

        /** A new profile with Happ's defaults: LAN direct, Cloudflare/Google DoH, Loyalsoldier geo files. */
        fun create(name: String) = RoutingProfile(
            name = name,
            directIps = LAN_NETWORKS,
            domesticDnsType = DNS_DOH,
            remoteDnsDomain = "https://cloudflare-dns.com/dns-query",
            remoteDnsIp = "1.1.1.1",
            domesticDnsDomain = "https://dns.google/dns-query",
            domesticDnsIp = "8.8.8.8",
            dnsHosts = mapOf("cloudflare-dns.com" to "1.1.1.1", "dns.google" to "8.8.8.8"),
            geoipUrl = DEFAULT_GEOIP_URL,
            geositeUrl = DEFAULT_GEOSITE_URL,
            lastUpdated = System.currentTimeMillis() / 1000,
        )

        private val pretty = Json { prettyPrint = true }

        /** The payload as pretty-printed JSON (LimCore's "Export as JSON"). */
        fun exportJson(profile: RoutingProfile): String = pretty.encodeToString(JsonObject.serializer(), profile.happJson())

        /** The older name of [exportJson]. */
        fun export(profile: RoutingProfile): String = exportJson(profile)

        /** happ://routing/add/ + base64 of the pretty-printed payload; Happ, INCY and LimCore read it. */
        fun exportLink(profile: RoutingProfile): String =
            "happ://routing/add/" + Base64.getEncoder().encodeToString(exportJson(profile).toByteArray())

        /** Any payload [RoutingImport.parse] reads; null if it holds no profile. */
        fun import(text: String): RoutingProfile? = RoutingImport.parse(text).profile

        private val IPV4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(/(\d{1,2}))?$""")
        private val IPV6 = Regex("""^[0-9a-fA-F:]*:[0-9a-fA-F:]*(/\d{1,3})?$""")
        private val SITE_PREFIXES = listOf("geosite:", "domain:", "regexp:", "full:")

        fun isIpRule(rule: String): Boolean {
            if (rule.startsWith("geoip:", ignoreCase = true)) return true
            IPV4.matchEntire(rule)?.let { m ->
                if ((1..4).any { m.groupValues[it].toInt() > 255 }) return false
                return m.groupValues[6].isEmpty() || m.groupValues[6].toInt() <= 32
            }
            return IPV6.matches(rule)
        }

        /**
         * The list editor's text (2.4): one piece per line or comma; geoip:, IPv4/IPv6 addresses and
         * networks are IPs, everything else (geosite:, domain:, regexp:, full:, plain names) is sites.
         */
        fun classify(text: String): Pair<List<String>, List<String>> {
            val sites = mutableListOf<String>()
            val ips = mutableListOf<String>()
            // Split by lines and commas, never by spaces: regexps may contain them.
            text.split('\n').forEach { line ->
                line.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { rule ->
                    val site = SITE_PREFIXES.any { rule.startsWith(it, ignoreCase = true) }
                    if (!site && isIpRule(rule)) ips += rule else sites += rule
                }
            }
            return sites to ips
        }
    }
}

/** Why a routing action failed; the apps show their own texts for these. */
enum class RoutingError {
    /** «Неверные данные для импорта профиля маршрутизации». */
    INVALID_DATA,
    /** «Недопустимое имя профиля». */
    INVALID_NAME,
    /** «Имя профиля уже используется. Выберите другое». */
    NAME_TAKEN,
    /** «Ссылка на geo ip неверная». */
    INVALID_GEOIP_URL,
    /** «Ссылка на geosite неверная». */
    INVALID_GEOSITE_URL,
}

/** What a routing link or payload asks for (5.1). */
data class RoutingImport(
    val action: Action = Action.ADD,
    val profile: RoutingProfile? = null,
    /** Why there's no profile; null when there is one (or for [Action.OFF]). */
    val error: RoutingError? = null,
    /** v2RayTun: rules that couldn't be expressed (port/network-only, unknown outbound). */
    val skippedRules: Int = 0,
    /** Converted from v2RayTun's routing object. */
    val v2rayTun: Boolean = false,
    /** The payload had LastUpdated (v2RayTun's never does). */
    val hasLastUpdated: Boolean = false,
) {
    enum class Action { ADD, ONADD, OFF }

    val ok: Boolean get() = action == Action.OFF || profile != null

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val SCHEME = Regex("^[a-z][a-z0-9+.-]*://")

        /** Whether [text] is one of the routing links (subscription body lines). */
        fun isLink(text: String): Boolean {
            val t = text.trim().lowercase()
            return listOf("happ://routing/", "limcore://routing/", "incy://routing/").any { t.startsWith(it) } ||
                t.startsWith("v2raytun://import_route/")
        }

        /**
         * happ://, limcore://, incy:// routing/add|onadd/<base64>, routing/off,
         * v2raytun://import_route/<base64>, a bare base64 payload (Happ's or v2RayTun's routing
         * object) or the JSON itself. Keys are case-insensitive.
         */
        fun parse(text: String): RoutingImport {
            val trimmed = text.trim()
            val lower = trimmed.lowercase()
            var payload = trimmed
            var action = Action.ADD
            var v2rayTun = false
            if (SCHEME.containsMatchIn(lower)) {
                val scheme = lower.substringBefore("://")
                val rest = trimmed.substringAfter("://")
                when (scheme) {
                    "v2raytun" -> {
                        if (!rest.startsWith("import_route/", ignoreCase = true)) return RoutingImport(error = RoutingError.INVALID_DATA)
                        payload = rest.substring("import_route/".length)
                        v2rayTun = true
                    }
                    "happ", "limcore", "incy" -> {
                        if (!rest.startsWith("routing/", ignoreCase = true)) return RoutingImport(error = RoutingError.INVALID_DATA)
                        val path = rest.substring("routing/".length)
                        when (path.substringBefore('/').lowercase()) {
                            "off" -> return RoutingImport(Action.OFF)
                            "onadd" -> action = Action.ONADD
                            "add" -> Unit
                            else -> return RoutingImport(error = RoutingError.INVALID_DATA)
                        }
                        payload = path.substringAfter('/', "")
                    }
                    else -> return RoutingImport(error = RoutingError.INVALID_DATA)
                }
            }
            val obj = payloadObject(payload) ?: return RoutingImport(action, error = RoutingError.INVALID_DATA)
            // v2RayTun sends an Xray routing object (with rules); Happ and INCY their own keys.
            val result = if (v2rayTun || lowerKeys(obj)["rules"] is JsonArray) fromV2RayTun(obj) else fromHapp(obj)
            return result.copy(action = action)
        }

        /** "https%3A%2F%2F…" in a link is decoded; base64 stays as it is. */
        private fun decodeIfEncoded(value: String) =
            if ('%' in value) runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value) else value

        /** A JSON object written as is or in base64; null if it's neither (or empty). */
        private fun payloadObject(text: String): JsonObject? {
            var body = text.trim()
            if (!body.startsWith("{")) body = decodeBase64OrNull(decodeIfEncoded(body))?.trim() ?: return null
            val obj = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
            return obj.takeIf { it.isNotEmpty() }
        }

        /** The object's keys lower-cased (Happ matches DomesticDNSDomain = DomesticDnsDomain). */
        private fun lowerKeys(o: JsonObject): Map<String, JsonElement> = o.entries.associate { (k, v) -> k.lowercase() to v }

        private fun scalar(v: JsonElement?): String? {
            val p = v as? JsonPrimitive ?: return null
            if (p is JsonNull) return null
            if (p.isString) return p.content
            p.booleanOrNull?.let { return it.toString() }
            p.longOrNull?.let { return it.toString() }
            p.doubleOrNull?.let { return String.format(java.util.Locale.ROOT, "%.0f", it) }
            return p.contentOrNull
        }

        /** Happ/INCY payload JSON (5.2). */
        fun fromHapp(payload: JsonObject): RoutingImport {
            if (payload.isEmpty()) return RoutingImport(error = RoutingError.INVALID_DATA)
            val keys = lowerKeys(payload)
            fun value(vararg names: String) = names.firstNotNullOfOrNull { n -> keys[n]?.takeUnless { it is JsonNull } }
            fun text(vararg names: String) = scalar(value(*names))?.trim().orEmpty()
            fun boolean(name: String, absent: Boolean): Boolean {
                val p = value(name) as? JsonPrimitive ?: return absent
                if (!p.isString) {
                    p.booleanOrNull?.let { return it }
                    p.doubleOrNull?.let { return it != 0.0 }
                    return absent
                }
                return p.content.trim().lowercase().let { it == "true" || it == "1" }
            }
            fun list(vararg names: String) = (value(*names) as? JsonArray).orEmpty().mapNotNull { scalar(it)?.trim() }.filter { it.isNotEmpty() }
            fun dnsType(v: String, fallback: String) = RoutingProfile.DNS_TYPES.firstOrNull { it.equals(v, ignoreCase = true) } ?: fallback

            val name = text("name").ifEmpty { "Default" }
            if (name.length > RoutingProfile.MAX_NAME_LENGTH) return RoutingImport(error = RoutingError.INVALID_NAME)
            var p = RoutingProfile.create(name)
            val order = text("routeorder").lowercase()
            val hosts = (value("dnshosts") as? JsonObject).orEmpty().mapNotNull { (host, ip) ->
                val address = scalar(ip)?.trim().orEmpty()
                if (host.isBlank() || address.isEmpty()) null else host.trim() to address
            }.toMap()
            val strategy = text("domainstrategy")
            val updated = text("lastupdated").toLongOrNull()?.takeIf { it > 0 }
            // Our own stored keys are read too (profiles exported by older LimCore versions).
            p = p.copy(
                globalProxy = boolean("globalproxy", true),
                routeOrder = order.takeIf { it in RoutingProfile.ROUTE_ORDERS } ?: RoutingProfile.DEFAULT_ROUTE_ORDER,
                blockIps = list("blockip", "blockips"),
                blockDomains = list("blocksites", "blockdomains"),
                directDomains = list("directsites", "directdomains"),
                proxyIps = list("proxyip", "proxyips"),
                proxyDomains = list("proxysites", "proxydomains"),
                directIps = list("directip", "directips").ifEmpty { p.directIps },
                dnsHosts = hosts.ifEmpty { p.dnsHosts },
                domainStrategy = RoutingProfile.DOMAIN_STRATEGIES.firstOrNull { it.equals(strategy, ignoreCase = true) } ?: p.domainStrategy,
                remoteDnsType = dnsType(text("remotednstype"), p.remoteDnsType),
                remoteDnsDomain = text("remotednsdomain").ifEmpty { p.remoteDnsDomain },
                remoteDnsIp = text("remotednsip").ifEmpty { p.remoteDnsIp },
                domesticDnsType = dnsType(text("domesticdnstype"), p.domesticDnsType),
                domesticDnsDomain = text("domesticdnsdomain").ifEmpty { p.domesticDnsDomain },
                domesticDnsIp = text("domesticdnsip").ifEmpty { p.domesticDnsIp },
                fakeDns = boolean("fakedns", false),
                geoipUrl = text("geoipurl").ifEmpty { p.geoipUrl },
                geositeUrl = text("geositeurl").ifEmpty { p.geositeUrl },
                lastUpdated = updated ?: p.lastUpdated,
            )
            return RoutingImport(profile = p, hasLastUpdated = updated != null)
        }

        /** v2RayTun's Xray routing object (6.2). */
        fun fromV2RayTun(routing: JsonObject): RoutingImport {
            val keys = lowerKeys(routing)
            val name = scalar(keys["name"])?.trim().orEmpty().ifEmpty { "v2RayTun" }
            if (name.length > RoutingProfile.MAX_NAME_LENGTH) return RoutingImport(v2rayTun = true, error = RoutingError.INVALID_NAME)
            var p = RoutingProfile.create(name)
            val strategy = scalar(keys["domainstrategy"])?.trim().orEmpty()
            RoutingProfile.DOMAIN_STRATEGIES.firstOrNull { it.equals(strategy, ignoreCase = true) }?.let { p = p.copy(domainStrategy = it) }

            fun outboundOf(tag: String): String? {
                val t = tag.trim().lowercase()
                return when {
                    t == "proxy" || t.startsWith("proxy-") -> RoutingProfile.PROXY
                    t == "direct" || t == "freedom" || t == "bypass" -> RoutingProfile.DIRECT
                    t == "block" || t == "blackhole" || t == "reject" -> RoutingProfile.BLOCK
                    else -> null
                }
            }
            val sites = mutableMapOf<String, MutableList<String>>()
            val ips = mutableMapOf<String, MutableList<String>>()
            val order = mutableListOf<String>()
            var skipped = 0
            (keys["rules"] as? JsonArray).orEmpty().forEach { v ->
                val rule = (v as? JsonObject)?.let(::lowerKeys).orEmpty()
                val outbound = outboundOf(scalar(rule["outboundtag"]).orEmpty())
                val domains = (rule["domain"] as? JsonArray).orEmpty()
                val addresses = (rule["ip"] as? JsonArray).orEmpty()
                // Port-, network- or protocol-only rules (BitTorrent → direct) and unknown outbounds can't be expressed.
                if (outbound == null || (domains.isEmpty() && addresses.isEmpty())) {
                    skipped++
                    return@forEach
                }
                if (outbound !in order) order += outbound
                fun MutableList<String>.addUnique(value: String) {
                    if (value.isNotEmpty() && value !in this) add(value)
                }
                domains.forEach { d -> sites.getOrPut(outbound) { mutableListOf() }.addUnique(scalar(d)?.trim().orEmpty()) }
                addresses.forEach { a -> ips.getOrPut(outbound) { mutableListOf() }.addUnique(scalar(a)?.trim().orEmpty()) }
            }
            RoutingProfile.DEFAULT_ROUTE_ORDER.split('-').forEach { if (it !in order) order += it }
            p = p.copy(routeOrder = order.joinToString("-"))
            for (outbound in RoutingProfile.OUTBOUNDS) {
                var outboundIps: List<String> = ips[outbound].orEmpty()
                // As with Happ's DirectIp, the LAN networks stay unless the rules name direct IPs.
                if (outbound == RoutingProfile.DIRECT && outboundIps.isEmpty()) outboundIps = p.directIps
                p = p.withRules(outbound, sites[outbound].orEmpty(), outboundIps)
            }
            return RoutingImport(profile = p, skippedRules = skipped, v2rayTun = true)
        }
    }
}

/** Download state of one geo file (kept per profile, not exported). */
@Serializable
data class GeoFileState(
    /** Unix seconds of the last good download; 0 = never. */
    val time: Long = 0,
    val size: Long = 0,
)

/** A profile with what LimCore keeps beside it: geo state, the provider's default and a pending update. */
@Serializable
data class RoutingEntry(
    val profile: RoutingProfile,
    val geoip: GeoFileState = GeoFileState(),
    val geosite: GeoFileState = GeoFileState(),
    /** The geo files are missing or damaged (red icon, the editor's strip). */
    val geoError: Boolean = false,
    /** A new profile whose geo files haven't been downloaded yet: not selectable. */
    val notAvailable: Boolean = false,
    /** The profile as last imported ("Set default rules", provider updates). */
    val snapshot: RoutingProfile? = null,
    /** An update waiting for its geo files; replaces the profile once they are in (5.3). */
    val pending: RoutingProfile? = null,
    /** When a provider update last refreshed the geo files (at most weekly). */
    val providerGeoAt: Long = 0,
    /** The active pair lives in the alternate folder. Old routing.json files use the original folder. */
    val geoAlternate: Boolean = false,
)

/** One owner's routing: the server list ([RoutingStore.SERVER_LIST]) or a subscription by id. */
@Serializable
data class RoutingOwner(
    val id: String,
    /** «Включить маршрутизацию». */
    val enabled: Boolean = false,
    /** The selected profile's name. */
    val selected: String = "",
    /** «Игнорировать импорт роутинга»: the provider's routing payloads are skipped. */
    val ignoreProfile: Boolean = false,
    /** The provider turned routing off (routing-enable: 0 or routing/off). */
    @SerialName("providerRoutingDisabled")
    val providerDisabled: Boolean = false,
    val profiles: List<RoutingEntry> = emptyList(),
) {
    fun find(name: String): RoutingEntry? = profiles.firstOrNull { it.profile.name == name }

    val selectedEntry: RoutingEntry? get() = find(selected)
}

/** Every owner's routing, kept in routing.json (the same format as the Windows/Linux app's). */
@Serializable
data class RoutingStore(
    val version: Int = 1,
    val owners: List<RoutingOwner> = emptyList(),
) {
    fun owner(id: String): RoutingOwner? = owners.firstOrNull { it.id == id }

    /** The entry with this profile id in any owner, with its owner. */
    fun byId(profileId: String): Pair<RoutingOwner, RoutingEntry>? {
        for (o in owners) o.profiles.firstOrNull { it.profile.id == profileId }?.let { return o to it }
        return null
    }

    /** [change] applied to the owner [id], added if it isn't there yet. */
    fun update(id: String, change: (RoutingOwner) -> RoutingOwner): RoutingStore =
        if (owners.any { it.id == id }) copy(owners = owners.map { if (it.id == id) change(it) else it })
        else copy(owners = owners + change(RoutingOwner(id)))

    companion object {
        /** The owner id of the server list (Happ's subscription id 0). */
        const val SERVER_LIST = "0"

        private val json = Json { ignoreUnknownKeys = true }

        fun decode(text: String): RoutingStore? = runCatching { json.decodeFromString(serializer(), text) }.getOrNull()

        fun encode(store: RoutingStore): String = json.encodeToString(serializer(), store)

        /**
         * The older global profiles moved to the owners (spec 7): all to the server list, the active one
         * selected there; profiles a subscription was tied to move to it; subscriptions that used the
         * active one get a copy of it. [newId] makes the ids of copies (their geo folders differ);
         * [copies] gets copy id → original id, so their files can be copied.
         */
        fun migrate(
            old: RoutingState,
            data: StoredData,
            newId: () -> String,
            copies: MutableMap<String, String>? = null,
        ): RoutingStore {
            val owners = linkedMapOf<String, RoutingOwner>()
            fun ensure(id: String) = owners.getOrPut(id) { RoutingOwner(id) }
            // Profiles a subscription used as its own.
            val tied = data.subscriptions.mapNotNull { s -> s.routingProfileId?.takeIf { id -> old.profiles.any { it.id == id } } }.toSet()
            val placed = mutableSetOf<String>()
            /** Adds [p] to [ownerId] (a copy with an id of its own in a second place); returns its unique name. */
            fun place(ownerId: String, p: RoutingProfile): String {
                var profile = p.copy(name = p.name.ifBlank { "Default" }.take(RoutingProfile.MAX_NAME_LENGTH))
                if (p.id in placed) {
                    profile = profile.copy(id = newId())
                    copies?.put(profile.id, p.id)
                }
                placed += p.id
                val owner = ensure(ownerId)
                // Names are unique per owner; the old list didn't always keep them so.
                val base = profile.name
                var n = 2
                while (owner.find(profile.name) != null) {
                    profile = profile.copy(name = "${base.take(RoutingProfile.MAX_NAME_LENGTH - 6)} ($n)")
                    n++
                }
                owners[ownerId] = owner.copy(profiles = owner.profiles + RoutingEntry(profile))
                return profile.name
            }

            val active = old.active
            if (old.profiles.isNotEmpty()) {
                var selected = ""
                for (p in old.profiles) {
                    if (p.id in tied && active?.id != p.id) continue
                    val name = place(RoutingStore.SERVER_LIST, p)
                    if (active?.id == p.id) selected = name
                }
                owners[RoutingStore.SERVER_LIST]?.let { list ->
                    owners[RoutingStore.SERVER_LIST] = list.copy(
                        enabled = active != null,
                        selected = selected.ifEmpty { list.profiles.firstOrNull()?.profile?.name.orEmpty() },
                    )
                }
            }
            for (s in data.subscriptions) {
                val servers = data.profiles.filter { it.subscriptionId == s.id }
                val json = servers.isNotEmpty() && servers.all { it.xrayJson != null }
                val own = s.routingProfileId?.let { id -> old.profiles.firstOrNull { it.id == id } }
                val use = own ?: active.takeUnless { json } ?: continue
                val name = place(s.id, use)
                val owner = owners.getValue(s.id)
                val entries = if (own != null) {
                    owner.profiles.dropLast(1) + owner.profiles.last().let { it.copy(snapshot = it.profile) }
                } else {
                    owner.profiles
                }
                // JSON subscriptions' routing isn't the user's switch: only the provider turns it off.
                owners[s.id] = owner.copy(
                    selected = name,
                    profiles = entries,
                    enabled = json || s.routingEnabled,
                    providerDisabled = json && !s.routingEnabled,
                )
            }
            return RoutingStore(owners = owners.values.toList())
        }
    }
}

/** Routing profiles before per-owner profiles: one global list and the active one (settings "routing"). */
@Serializable
data class RoutingState(val profiles: List<RoutingProfile> = emptyList(), val activeId: String? = null) {
    val all: List<RoutingProfile> get() = profiles
    val active: RoutingProfile? get() = all.firstOrNull { it.id == activeId }
}
