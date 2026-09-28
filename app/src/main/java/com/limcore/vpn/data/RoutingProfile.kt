package com.limcore.vpn.data

import com.limcore.vpn.parser.decodeBase64OrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Base64
import java.util.UUID

/**
 * User routing applied on top of any server config, in the spirit of Happ's routing
 * profiles: domains/IPs that go direct, through the proxy or are blocked (Xray syntax:
 * domain:, full:, regexp:, geosite:, geoip:, CIDRs), whether everything else goes through
 * the proxy, DNS servers and optional geo files of its own.
 */
@Serializable
data class RoutingProfile(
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
    /** Off: only [proxyDomains]/[proxyIps] use the proxy, everything else goes direct. */
    val globalProxy: Boolean = true,
    /** DNS through the proxy: DoH (https URL or host) or DoU (plain IP). */
    val remoteDnsType: String = DNS_DOH,
    val remoteDnsDomain: String = "",
    val remoteDnsIp: String = "",
    /** DNS for direct domains, queried outside the tunnel. */
    val domesticDnsType: String = DNS_DOU,
    val domesticDnsDomain: String = "",
    val domesticDnsIp: String = "",
    /** Static host → IP entries. */
    val dnsHosts: Map<String, String> = emptyMap(),
    /** Geo files of the profile (downloaded when it's saved or imported); empty = bundled ones. */
    val geoipUrl: String = "",
    val geositeUrl: String = "",
    val fakeDns: Boolean = false,
) {
    val isEmpty: Boolean
        get() = listOf(directDomains, directIps, proxyDomains, proxyIps, blockDomains, blockIps).all { it.isEmpty() } &&
            globalProxy && !hasDns

    val hasDns: Boolean
        get() = remoteDnsDomain.isNotBlank() || remoteDnsIp.isNotBlank() ||
            domesticDnsDomain.isNotBlank() || domesticDnsIp.isNotBlank() || dnsHosts.isNotEmpty()

    val hasGeoFiles: Boolean get() = geoipUrl.isNotBlank() || geositeUrl.isNotBlank()

    companion object {
        const val DNS_DOH = "DoH"
        const val DNS_DOU = "DoU"
        val DNS_TYPES = listOf(DNS_DOH, DNS_DOU)

        val PRESETS = listOf(
            RoutingProfile(
                id = "preset-russia-direct",
                name = "Россия напрямую",
                directDomains = listOf("geosite:category-ru", "domain:ru", "domain:su", "domain:xn--p1ai"),
                directIps = listOf("geoip:ru", "geoip:private"),
            ),
            RoutingProfile(
                id = "preset-block-ads",
                name = "Блокировка рекламы",
                blockDomains = listOf("geosite:category-ads-all"),
            ),
        )

        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Parses a profile in Happ's format (Name, GlobalProxy, DirectSites, DirectIp,
         * ProxySites, ProxyIp, BlockSites, BlockIp, DomainStrategy, Remote/Domestic DNS,
         * DnsHosts, Geoipurl, Geositeurl, FakeDNS) or our older JSON; plain, base64 or a
         * happ://routing/add|onadd link. Null if nothing usable is found.
         */
        fun import(text: String): RoutingProfile? {
            val trimmed = text.trim().let { t ->
                listOf("routing/onadd/", "routing/add/").firstNotNullOfOrNull { marker ->
                    t.substringAfter(marker, "").takeIf { it.isNotEmpty() }
                } ?: t
            }
            val body = if (trimmed.startsWith("{")) trimmed else decodeBase64OrNull(trimmed) ?: return null
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
            fun list(vararg keys: String) = keys.firstNotNullOfOrNull { key ->
                (obj[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }?.filter { it.isNotEmpty() }
            }.orEmpty()
            fun string(vararg keys: String) = keys.firstNotNullOfOrNull { (obj[it] as? JsonPrimitive)?.contentOrNull }
            fun bool(vararg keys: String) = string(*keys)?.trim()?.lowercase()?.let { it == "true" || it == "1" }
            val hosts = ((obj["dnsHosts"] ?: obj["DnsHosts"]) as? JsonObject)?.mapNotNull { (host, ip) ->
                (ip as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { host to it }
            }?.toMap().orEmpty()
            val profile = RoutingProfile(
                name = string("name", "Name")?.takeIf { it.isNotBlank() } ?: "Imported",
                directDomains = list("directDomains", "DirectSites"),
                directIps = list("directIps", "DirectIp"),
                proxyDomains = list("proxyDomains", "ProxySites"),
                proxyIps = list("proxyIps", "ProxyIp"),
                blockDomains = list("blockDomains", "BlockSites"),
                blockIps = list("blockIps", "BlockIp"),
                domainStrategy = string("domainStrategy", "DomainStrategy")
                    ?.takeIf { it in DOMAIN_STRATEGIES } ?: "IPIfNonMatch",
                globalProxy = bool("globalProxy", "GlobalProxy") ?: true,
                remoteDnsType = dnsType(string("remoteDnsType", "RemoteDNSType"), DNS_DOH),
                remoteDnsDomain = string("remoteDnsDomain", "RemoteDNSDomain").orEmpty(),
                remoteDnsIp = string("remoteDnsIp", "RemoteDNSIP").orEmpty(),
                domesticDnsType = dnsType(string("domesticDnsType", "DomesticDNSType"), DNS_DOU),
                domesticDnsDomain = string("domesticDnsDomain", "DomesticDNSDomain").orEmpty(),
                domesticDnsIp = string("domesticDnsIp", "DomesticDNSIP").orEmpty(),
                dnsHosts = hosts,
                geoipUrl = string("geoipUrl", "Geoipurl").orEmpty(),
                geositeUrl = string("geositeUrl", "Geositeurl").orEmpty(),
                fakeDns = bool("fakeDns", "FakeDNS") ?: false,
            )
            // A named profile counts even with no rules (Happ allows those); anything else must say something.
            return profile.takeIf { !it.isEmpty || "Name" in obj || "name" in obj }
        }

        private fun dnsType(value: String?, default: String) =
            DNS_TYPES.firstOrNull { it.equals(value?.trim(), ignoreCase = true) } ?: default

        /** Happ's JSON format, so profiles move between LimCore and Happ. */
        fun export(profile: RoutingProfile): String = buildJsonObject {
            put("Name", profile.name)
            put("GlobalProxy", profile.globalProxy.toString())
            put("RemoteDNSType", profile.remoteDnsType)
            put("RemoteDNSDomain", profile.remoteDnsDomain)
            put("RemoteDNSIP", profile.remoteDnsIp)
            put("DomesticDNSType", profile.domesticDnsType)
            put("DomesticDNSDomain", profile.domesticDnsDomain)
            put("DomesticDNSIP", profile.domesticDnsIp)
            put("Geoipurl", profile.geoipUrl)
            put("Geositeurl", profile.geositeUrl)
            put("LastUpdated", (System.currentTimeMillis() / 1000).toString())
            putJsonObject("DnsHosts") { profile.dnsHosts.forEach { (host, ip) -> put(host, ip) } }
            fun array(key: String, values: List<String>) = putJsonArray(key) { values.forEach { add(JsonPrimitive(it)) } }
            array("DirectSites", profile.directDomains)
            array("DirectIp", profile.directIps)
            array("ProxySites", profile.proxyDomains)
            array("ProxyIp", profile.proxyIps)
            array("BlockSites", profile.blockDomains)
            array("BlockIp", profile.blockIps)
            put("DomainStrategy", profile.domainStrategy)
            put("FakeDNS", profile.fakeDns.toString())
        }.toString()

        /** A happ://routing/add link with the profile, openable by LimCore and Happ. */
        fun exportLink(profile: RoutingProfile): String =
            "happ://routing/add/" + Base64.getEncoder().encodeToString(export(profile).toByteArray())

        val DOMAIN_STRATEGIES = listOf("AsIs", "IPIfNonMatch", "IPOnDemand")
    }
}

@Serializable
data class RoutingState(val profiles: List<RoutingProfile> = emptyList(), val activeId: String? = null) {
    val all: List<RoutingProfile> get() = RoutingProfile.PRESETS + profiles
    val active: RoutingProfile? get() = all.firstOrNull { it.id == activeId }
}
