package com.limcore.vpn.data

import com.limcore.vpn.parser.decodeBase64OrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.UUID

/**
 * User routing applied on top of any server config: domains/IPs that go direct, through
 * the proxy or are blocked. Entries use Xray syntax (domain:, full:, regexp:, geosite:,
 * geoip:, CIDRs).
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
) {
    val isEmpty: Boolean
        get() = listOf(directDomains, directIps, proxyDomains, proxyIps, blockDomains, blockIps).all { it.isEmpty() }

    companion object {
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
         * Parses an exported profile: our own JSON, or Happ-style keys used by providers
         * (Name, DirectSites, DirectIp, ProxySites, ProxyIp, BlockSites, BlockIp,
         * DomainStrategy). Plain or base64. Null if nothing usable is found.
         */
        fun import(text: String): RoutingProfile? {
            val trimmed = text.trim().substringAfter("routing/add/", text.trim())
            val body = if (trimmed.startsWith("{")) trimmed else decodeBase64OrNull(trimmed) ?: return null
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
            fun list(vararg keys: String) = keys.firstNotNullOfOrNull { key ->
                (obj[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }?.filter { it.isNotEmpty() }
            }.orEmpty()
            fun string(vararg keys: String) = keys.firstNotNullOfOrNull { (obj[it] as? JsonPrimitive)?.contentOrNull }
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
            )
            return profile.takeUnless { it.isEmpty }
        }

        fun export(profile: RoutingProfile): String = json.encodeToString(serializer(), profile.copy(id = ""))

        val DOMAIN_STRATEGIES = listOf("AsIs", "IPIfNonMatch", "IPOnDemand")
    }
}

@Serializable
data class RoutingState(val profiles: List<RoutingProfile> = emptyList(), val activeId: String? = null) {
    val all: List<RoutingProfile> get() = RoutingProfile.PRESETS + profiles
    val active: RoutingProfile? get() = all.firstOrNull { it.id == activeId }
}
