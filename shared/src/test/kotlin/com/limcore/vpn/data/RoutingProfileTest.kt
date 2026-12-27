package com.limcore.vpn.data

import com.limcore.vpn.parser.ShareLinkParser
import com.limcore.vpn.parser.SubscriptionParser
import com.limcore.vpn.xray.ConfigTweaks
import com.limcore.vpn.xray.XrayConfigBuilder
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Routing profiles per owner (docs/happ-spec/routing.md), the same cases as the Qt client's
 * tst_routing: payloads and links of Happ, INCY and v2RayTun, the export format, the list
 * editor's classification, the Xray config a profile turns into, the move of the older global
 * profiles, and the geo files' protobuf lists.
 */
class RoutingProfileTest {
    private fun parse(json: String) = Json.parseToJsonElement(json).jsonObject
    private fun rulesOf(config: JsonObject) = config["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
    private fun strings(v: Any?) = (v as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
    private fun base64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())
    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.content

    /** What a rule sends where: "domain>limcore-block", "ip>proxy". */
    private fun describe(rule: JsonObject): String {
        val field = if ("domain" in rule) "domain" else if ("ip" in rule) "ip" else "other"
        return field + ">" + (rule.text("balancerTag") ?: rule.text("outboundTag"))
    }

    /** The payload hydraponique/roscomvpn-routing's HAPP DEEPLINK generator sends (with its extra keys). */
    private val roscomPayload = """{
        "Name": "RoscomVPN", "GlobalProxy": "true", "UseChunkFiles": "true",
        "RemoteDns": "1.1.1.1", "DomesticDns": "77.88.8.8",
        "RemoteDNSType": "DoH", "RemoteDNSDomain": "https://cloudflare-dns.com/dns-query", "RemoteDNSIP": "1.1.1.1",
        "DomesticDNSType": "DoU", "DomesticDnsDomain": "", "DomesticDNSIP": "77.88.8.8",
        "Geoipurl": "https://github.com/hydraponique/roscomvpn-geoip/releases/latest/download/geoip.dat",
        "GeoSiteUrl": "https://github.com/hydraponique/roscomvpn-geosite/releases/latest/download/geosite.dat",
        "LastUpdated": "1761000000", "DnsHosts": {},
        "DirectSites": ["geosite:private", "geosite:category-ru", "domain:ya.ru"],
        "DirectIp": ["geoip:private", "geoip:ru"],
        "ProxySites": ["geosite:youtube"], "ProxyIp": [],
        "BlockSites": ["geosite:category-ads-all"], "BlockIp": [],
        "DomainStrategy": "IPIfNonMatch", "FakeDNS": "false", "RouteOrder": "block-proxy-direct"
    }"""

    /** A share-link config with a profile applied. */
    private fun applied(profile: RoutingProfile, more: (ConfigTweaks) -> ConfigTweaks = { it }): JsonObject {
        val config = XrayConfigBuilder.fromOutbound(ShareLinkParser.parse("trojan://p@t.example.com:443#T")!!.outbound)
        return parse(XrayConfigBuilder.applyTweaks(config, more(ConfigTweaks(routing = profile))))
    }

    /** Rules the profile added: after the DNS rules, before the config's own private-networks rule. */
    private fun profileRules(config: JsonObject): List<String> {
        val r = mutableListOf<String>()
        for (rule in rulesOf(config)) {
            if ("ruleTag" in rule || rule.text("outboundTag") == "dns-out") continue
            if (rule.text("outboundTag") == "direct") break // the config's own
            r += describe(rule)
        }
        return r
    }

    @Test
    fun `imports the roscomvpn payload from every scheme`() {
        for (prefix in listOf("happ://routing/onadd/", "limcore://routing/onadd/", "INCY://routing/onadd/")) {
            val imp = RoutingImport.parse(prefix + base64(roscomPayload))
            val p = imp.profile ?: error("$prefix: ${imp.error}")
            assertEquals(RoutingImport.Action.ONADD, imp.action)
            assertEquals("RoscomVPN", p.name)
            assertTrue(p.globalProxy)
            assertEquals("block-proxy-direct", p.routeOrder)
            assertEquals("DoU", p.domesticDnsType)
            assertEquals("77.88.8.8", p.domesticDnsIp)
            // An empty value keeps the default; GeoSiteUrl matches Geositeurl.
            assertEquals("https://dns.google/dns-query", p.domesticDnsDomain)
            assertTrue("roscomvpn-geosite" in p.geositeUrl)
            assertEquals(listOf("geosite:private", "geosite:category-ru", "domain:ya.ru"), p.directDomains)
            assertEquals(listOf("geoip:private", "geoip:ru"), p.directIps)
            // An empty DnsHosts keeps the default hosts.
            assertEquals("8.8.8.8", p.dnsHosts["dns.google"])
            assertEquals(1761000000L, p.lastUpdated)
            assertTrue(imp.hasLastUpdated)
        }
        // URL-safe base64 without padding, and the JSON as it is.
        val urlSafe = base64(roscomPayload).replace('+', '-').replace('/', '_').trimEnd('=')
        assertNotNull(RoutingImport.parse("happ://routing/add/$urlSafe").profile)
        val plain = RoutingImport.parse(roscomPayload)
        assertTrue(plain.profile != null && plain.action == RoutingImport.Action.ADD)
    }

    @Test
    fun `payload defaults and validation`() {
        val minimal = RoutingImport.parse("""{"name": "", "globalproxy": "TRUE", "routeorder": "up-down", "fakedns": true, "directip": []}""")
        val p = minimal.profile!!
        assertEquals("Default", p.name)
        assertTrue(p.globalProxy)
        assertTrue(p.fakeDns)
        assertEquals(RoutingProfile.DEFAULT_ROUTE_ORDER, p.routeOrder)
        assertEquals(RoutingProfile.LAN_NETWORKS, p.directIps)
        assertEquals(RoutingProfile.DEFAULT_GEOIP_URL, p.geoipUrl)
        assertFalse(minimal.hasLastUpdated)
        assertTrue(p.lastUpdated > 0)
        val off = RoutingImport.parse("""{"Name": "x", "GlobalProxy": false, "LastUpdated": 1700000000}""").profile!!
        assertTrue(!off.globalProxy && off.lastUpdated == 1700000000L)

        assertNull(RoutingImport.parse("{}").profile)
        assertNotNull(RoutingImport.parse("happ://routing/add/@@@not-base64").error)
        assertNull(RoutingImport.parse("happ://routing/add/" + base64("[1,2]")).profile)
        val longName = RoutingImport.parse("""{"Name": "${"n".repeat(128)}"}""")
        assertTrue(longName.profile == null && longName.error == RoutingError.INVALID_NAME)

        assertEquals(RoutingImport.Action.OFF, RoutingImport.parse("happ://routing/off").action)
        assertTrue(RoutingImport.parse("incy://routing/off").ok)
        assertTrue(RoutingImport.isLink("v2rayTun://import_route/abc"))
        assertFalse(RoutingImport.isLink("happ://add/https://x"))
    }

    @Test
    fun `export keeps happs key order and round trips`() {
        val p = RoutingImport.parse(roscomPayload).profile!!
        val json = RoutingProfile.exportJson(p)
        val keys = Regex("""^\s*"([A-Za-z]+)":""", RegexOption.MULTILINE).findAll(json).map { it.groupValues[1] }.distinct().toList()
        val expected = listOf(
            "BlockIp", "BlockSites", "DirectIp", "DirectSites", "DnsHosts", "DomainStrategy", "DomesticDNSDomain", "DomesticDNSIP",
            "DomesticDNSType", "FakeDNS", "Geoipurl", "Geositeurl", "GlobalProxy", "LastUpdated", "Name", "ProxyIp", "ProxySites",
            "RemoteDNSDomain", "RemoteDNSIP", "RemoteDNSType", "RouteOrder",
        )
        assertEquals(expected, keys.filter { it in expected })
        val o = parse(json)
        assertEquals("true", o.text("GlobalProxy"))
        assertEquals("false", o.text("FakeDNS"))
        assertFalse(o["LastUpdated"]!!.jsonPrimitive.isString)
        assertTrue("\n" in json) // pretty-printed

        val link = RoutingProfile.exportLink(p)
        assertTrue(link.startsWith("happ://routing/add/"))
        val back = RoutingImport.parse(link).profile!!
        assertTrue(back.sameContent(p) && back.name == p.name && back.lastUpdated == p.lastUpdated)
    }

    @Test
    fun `converts v2RayTun routing and counts skipped rules`() {
        val routing = """{"name": "RU bypass", "domainStrategy": "IPOnDemand", "domainMatcher": "hybrid", "id": "x", "balancers": [],
            "rules": [
              {"type": "field", "__name__": "ads", "domain": ["geosite:category-ads-all"], "outboundTag": "block"},
              {"type": "field", "domain": ["geosite:category-ru", "geosite:category-ru"], "ip": ["geoip:ru"], "outboundTag": "direct"},
              {"type": "field", "protocol": ["bittorrent"], "outboundTag": "direct"},
              {"type": "field", "domain": ["geosite:youtube"], "outboundTag": "proxy-1"},
              {"type": "field", "domain": ["example.com"], "outboundTag": "somewhere"},
              {"type": "field", "ip": ["1.1.1.1"], "port": "53", "outboundTag": "Freedom"}
            ]}"""
        val imp = RoutingImport.parse("v2rayTun://import_route/" + base64(routing))
        val p = imp.profile!!
        assertTrue(imp.v2rayTun)
        assertEquals(2, imp.skippedRules)
        assertEquals("RU bypass", p.name)
        assertEquals("IPOnDemand", p.domainStrategy)
        assertEquals("block-direct-proxy", p.routeOrder)
        assertEquals(listOf("geosite:category-ru"), p.directDomains)
        assertEquals(listOf("geoip:ru", "1.1.1.1"), p.directIps)
        assertEquals(listOf("geosite:youtube"), p.proxyDomains)
        assertEquals("https://cloudflare-dns.com/dns-query", p.remoteDnsDomain)
        assertFalse(imp.hasLastUpdated)
        // Proxy first in the rules: the order follows; a bare base64 header value works too.
        val proxyFirst = """{"rules": [{"domain": ["a.com"], "outboundTag": "proxy"}, {"ip": ["geoip:ru"], "outboundTag": "bypass"}]}"""
        val header = RoutingImport.parse(base64(proxyFirst))
        assertTrue(header.v2rayTun)
        assertEquals("v2RayTun", header.profile!!.name)
        assertEquals("proxy-direct-block", header.profile!!.routeOrder)
    }

    @Test
    fun `classifies the list editor text`() {
        val (sites, ips) = RoutingProfile.classify(
            "geosite:ru, geoip:ru\n\n  domain:ya.ru  \nregexp:^a b$\n10.0.0.0/8,1.2.3.4\nGEOIP:CN\nfd00::/8\n::1\nexample.com\n300.1.1.1\nfull:x.org",
        )
        assertEquals(listOf("geosite:ru", "domain:ya.ru", "regexp:^a b$", "example.com", "300.1.1.1", "full:x.org"), sites)
        assertEquals(listOf("geoip:ru", "10.0.0.0/8", "1.2.3.4", "GEOIP:CN", "fd00::/8", "::1"), ips)
    }

    @Test
    fun `rule order follows each route order`() {
        val p = "proxy"
        val d = XrayConfigBuilder.ROUTING_DIRECT_TAG
        val b = XrayConfigBuilder.ROUTING_BLOCK_TAG
        fun rules(vararg outbounds: String) = listOf("domain", "ip").flatMap { field -> outbounds.map { "$field>$it" } }
        val cases = mapOf(
            "block-proxy-direct" to rules(b, p, d), "block-direct-proxy" to rules(b, d, p), "proxy-direct-block" to rules(p, d, b),
            "proxy-block-direct" to rules(p, b, d), "direct-proxy-block" to rules(d, p, b), "direct-block-proxy" to rules(d, b, p),
        )
        for ((order, expected) in cases) {
            val profile = RoutingProfile.create("t").copy(
                routeOrder = order,
                proxyDomains = listOf("domain:p.com"), proxyIps = listOf("8.8.4.4"),
                directDomains = listOf("domain:d.ru"), directIps = listOf("geoip:ru"),
                blockDomains = listOf("domain:ads.com"), blockIps = listOf("10.66.0.0/16"),
            )
            val config = applied(profile)
            assertEquals(order, expected, profileRules(config))
            // The DNS servers' addresses come first: the remote (DoH) through the proxy, the domestic one direct.
            val rules = rulesOf(config)
            assertEquals(listOf("1.1.1.1"), strings(rules[0]["ip"]))
            assertEquals("443", rules[0].text("port"))
            assertEquals("proxy", rules[0].text("outboundTag"))
            assertEquals(listOf("8.8.8.8"), strings(rules[1]["ip"]))
            assertEquals(d, rules[1].text("outboundTag"))
            assertEquals("dns-out", rules[2].text("outboundTag"))
            assertEquals("IPIfNonMatch", config["routing"]!!.jsonObject.text("domainStrategy"))
        }
    }

    @Test
    fun `proxy follows the configs balancer and outbounds are added`() {
        val config = """{"outbounds": [{"tag": "proxy", "protocol": "vless"}, {"tag": "dns-out", "protocol": "dns"}],
             "routing": {"balancers": [{"tag": "auto", "selector": ["proxy"]}],
               "rules": [{"port": 53, "outboundTag": "dns-out"}, {"network": "tcp,udp", "balancerTag": "auto"}]}}"""
        val profile = RoutingProfile.create("t").copy(proxyDomains = listOf("domain:x.com"))
        val result = parse(XrayConfigBuilder.applyTweaks(config, ConfigTweaks(routing = profile)))
        val rules = rulesOf(result)
        assertEquals("auto", rules[0].text("balancerTag")) // remote DNS
        assertEquals("dns-out", rules[2].text("outboundTag"))
        assertEquals("domain>auto", describe(rules[3]))
        assertEquals("ip>" + XrayConfigBuilder.ROUTING_DIRECT_TAG, describe(rules[4])) // the LAN networks
        assertEquals("auto", rules.last().text("balancerTag"))
        val outbounds = result["outbounds"]!!.jsonArray.map { it.jsonObject }
        val direct = outbounds.first { it.text("tag") == XrayConfigBuilder.ROUTING_DIRECT_TAG }
        val block = outbounds.first { it.text("tag") == XrayConfigBuilder.ROUTING_BLOCK_TAG }
        assertEquals("UseIP", direct["settings"]!!.jsonObject.text("domainStrategy"))
        assertEquals("http", block["settings"]!!.jsonObject["response"]!!.jsonObject.text("type"))
    }

    @Test
    fun `drops geo tags the profiles files lack`() {
        val profile = RoutingProfile.create("t").copy(
            directDomains = listOf("geosite:category-ru", "geosite:typo", "domain:ya.ru", "geosite:CATEGORY-ADS-ALL@ads"),
            directIps = listOf("geoip:ru", "geoip:!cn", "geoip:xx", "10.0.0.0/8"),
            proxyDomains = listOf("geosite:nothing"),
        )
        val config = applied(profile) { it.copy(geoipTags = setOf("ru", "cn"), geositeTags = setOf("category-ru", "category-ads-all")) }
        val domains = mutableListOf<String>()
        val ips = mutableListOf<String>()
        for (r in rulesOf(config)) {
            if (r.text("outboundTag") != XrayConfigBuilder.ROUTING_DIRECT_TAG || "ruleTag" in r) continue
            domains += strings(r["domain"])
            ips += strings(r["ip"])
        }
        assertEquals(listOf("geosite:category-ru", "domain:ya.ru", "geosite:CATEGORY-ADS-ALL@ads"), domains)
        assertEquals(listOf("geoip:ru", "geoip:!cn", "10.0.0.0/8"), ips)
        // A list left empty adds no rule, and no DNS server for it either.
        assertTrue(rulesOf(config).none { "geosite:nothing" in strings(it["domain"]) })
        val servers = config["dns"]!!.jsonObject["servers"]!!.jsonArray
        assertEquals(2, servers.size)
        assertEquals(domains, strings(servers[1].jsonObject["domains"]))
        // Without the files' tags nothing is dropped.
        assertTrue(rulesOf(applied(profile)).any { "geosite:typo" in strings(it["domain"]) })
    }

    @Test
    fun `dns section follows the profile`() {
        var profile = RoutingProfile.create("t").copy(proxyDomains = listOf("geosite:youtube"), directDomains = listOf("domain:ya.ru"))
        profile = profile.copy(dnsHosts = profile.dnsHosts + ("router.lan" to "192.168.1.1"))
        val doh = applied(profile) { it.copy(dnsQueryStrategy = "UseIPv4") }["dns"]!!.jsonObject
        val servers = doh["servers"]!!.jsonArray
        assertEquals(3, servers.size)
        assertEquals("https://cloudflare-dns.com/dns-query", servers[0].jsonPrimitive.content)
        assertEquals("https://cloudflare-dns.com/dns-query", servers[1].jsonObject.text("address"))
        assertEquals(listOf("geosite:youtube"), strings(servers[1].jsonObject["domains"]))
        assertEquals("https://dns.google/dns-query", servers[2].jsonObject.text("address"))
        assertEquals(listOf("domain:ya.ru"), strings(servers[2].jsonObject["domains"]))
        val hosts = doh["hosts"]!!.jsonObject
        assertEquals("1.1.1.1", hosts.text("cloudflare-dns.com"))
        assertEquals("8.8.8.8", hosts.text("dns.google"))
        assertEquals("192.168.1.1", hosts.text("router.lan"))
        assertEquals("UseIPv4", doh.text("queryStrategy"))
        assertEquals(XrayConfigBuilder.PROFILE_DNS_TAG, doh.text("tag"))

        // DoU: the IP on port 53, and the DNS rules on port 53.
        profile = profile.copy(
            remoteDnsType = RoutingProfile.DNS_DOU, domesticDnsType = RoutingProfile.DNS_DOU, domesticDnsIp = "77.88.8.8", dnsHosts = emptyMap(),
        )
        val config = applied(profile)
        val dou = config["dns"]!!.jsonObject["servers"]!!.jsonArray
        assertEquals("1.1.1.1", dou[0].jsonObject.text("address"))
        assertEquals(53, dou[0].jsonObject["port"]!!.jsonPrimitive.int)
        assertEquals("77.88.8.8", dou[2].jsonObject.text("address"))
        assertEquals(53, dou[2].jsonObject["port"]!!.jsonPrimitive.int)
        assertFalse("cloudflare-dns.com" in config["dns"]!!.jsonObject["hosts"]!!.jsonObject)
        val rules = rulesOf(config)
        assertEquals("53", rules[0].text("port"))
        assertEquals(listOf("77.88.8.8"), strings(rules[1]["ip"]))
    }

    @Test
    fun `global proxy off sends the rest direct`() {
        val profile = RoutingProfile.create("t").copy(globalProxy = false, proxyDomains = listOf("domain:x.com"))
        val rules = rulesOf(applied(profile))
        assertEquals("tcp,udp", rules.last().text("network"))
        assertEquals(XrayConfigBuilder.ROUTING_DIRECT_TAG, rules.last().text("outboundTag"))
        // The profile's own proxy rule still wins: it comes first.
        val proxyRule = rules.indexOfFirst { "domain:x.com" in strings(it["domain"]) }
        assertTrue(proxyRule >= 0 && proxyRule < rules.size - 1)
    }

    @Test
    fun `fake dns adds the pool and sniffing`() {
        var profile = RoutingProfile.create("t")
        assertFalse("fakedns" in applied(profile))
        profile = profile.copy(fakeDns = true)
        val config = applied(profile)
        val pool = config["fakedns"]!!.jsonArray.first().jsonObject
        assertEquals("198.18.0.0/15", pool.text("ipPool"))
        assertEquals(10000, pool["poolSize"]!!.jsonPrimitive.int)
        val inbound = config["inbounds"]!!.jsonArray.first().jsonObject
        assertEquals(listOf("http", "tls", "quic", "fakedns"), strings(inbound["sniffing"]!!.jsonObject["destOverride"]))
    }

    private fun server(id: String, subscriptionId: String?, json: Boolean) = Profile(
        id = id,
        name = id,
        subscriptionId = subscriptionId,
        outbound = if (json) null else ShareLinkParser.parse("trojan://p@t.example.com:443#T")!!.outbound,
        xrayJson = if (json) """{"outbounds": [{"protocol": "freedom"}]}""" else null,
    )

    @Test
    fun `moves the global profiles to owners`() {
        val a = RoutingProfile.create("Home")
        val b = RoutingProfile.create("Provider")
        val c = RoutingProfile.create("Spare")
        val old = RoutingState(listOf(a, b, c), a.id)
        val subscriptions = mutableListOf<Subscription>()
        val servers = mutableListOf<Profile>()
        fun subscription(id: String, json: Boolean, tied: String? = null, enabled: Boolean = true) {
            subscriptions += Subscription(id = id, url = "https://$id.example.com", name = id, routingProfileId = tied, routingEnabled = enabled)
            servers += server("$id-server", id, json)
        }
        subscription("tied", false, b.id)
        subscription("plain", false)
        subscription("off", false, null, false)
        subscription("json", true)
        val data = StoredData(subscriptions, servers)
        var n = 0
        val copies = mutableMapOf<String, String>()
        val store = RoutingStore.migrate(old, data, { "copy-${++n}" }, copies)

        val list = store.owner(RoutingStore.SERVER_LIST)!!
        assertEquals(2, list.profiles.size) // Home and Spare; Provider moved to its subscription
        assertEquals("Home", list.selected)
        assertTrue(list.enabled)
        assertEquals(a.id, list.find("Home")!!.profile.id)

        val tied = store.owner("tied")!!
        assertTrue(tied.selected == "Provider" && tied.enabled)
        assertEquals(b.id, tied.profiles.first().profile.id)
        assertNotNull(tied.profiles.first().snapshot)

        // A subscription that used the active profile gets a copy with a folder of its own.
        val plain = store.owner("plain")!!
        assertTrue(plain.selected == "Home" && plain.enabled)
        assertNotEquals(a.id, plain.profiles.first().profile.id)
        assertEquals(a.id, copies[plain.profiles.first().profile.id])
        assertFalse(store.owner("off")!!.enabled)
        assertNull(store.owner("json"))

        // Stored and read back, in the Qt client's keys.
        val text = RoutingStore.encode(store)
        assertEquals(store, RoutingStore.decode(text))
        assertTrue("\"providerRoutingDisabled\"" in text || store.owners.none { it.providerDisabled })
        assertTrue(RoutingStore.migrate(RoutingState(), data, { "" }).owners.isEmpty())
    }

    @Test
    fun `reads the qt clients routing json`() {
        val text = """{"version":1,"owners":[{"id":"0","enabled":true,"selected":"Home","ignoreProfile":false,
            "providerRoutingDisabled":true,"profiles":[{"profile":{"id":"x","name":"Home","directIps":["10.0.0.0/8"],
            "routeOrder":"proxy-block-direct","lastUpdated":1700000000},"geoip":{"time":5,"size":6},"geosite":{"time":7,"size":8},
            "notAvailable":true}]}]}"""
        val store = RoutingStore.decode(text)!!
        val owner = store.owner(RoutingStore.SERVER_LIST)!!
        assertTrue(owner.providerDisabled && owner.enabled)
        val e = owner.selectedEntry!!
        assertEquals("proxy-block-direct", e.profile.routeOrder)
        assertEquals(GeoFileState(7, 8), e.geosite)
        assertTrue(e.notAvailable)
    }

    private class Env {
        val dir: File = Files.createTempDirectory("routing").toFile()
        val settings = AppSettings(MemoryStore())

        fun repository(data: StoredData): ProfileRepository {
            File(dir, "profiles.json").writeText(Json.encodeToString(StoredData.serializer(), data))
            return ProfileRepository(File(dir, "profiles.json"), SubscriptionFetcher { DeviceIdentity.NONE })
        }

        fun manager(repository: ProfileRepository, scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)) =
            RoutingManager(File(dir, "routing.json"), repository, scope) { File(dir, "geo/$it") }.apply {
                // Small files with the usual tags, as the Qt self-test writes.
                downloader = { _, target, _ ->
                    File(target, RoutingManager.GEOIP).writeBytes(GeoData.make(listOf("RU", "PRIVATE")))
                    File(target, RoutingManager.GEOSITE).writeBytes(GeoData.make(listOf("CATEGORY-RU", "YOUTUBE")))
                }
                load(RoutingState())
            }
    }

    @Test
    fun `connection uses the owners selected profile`() {
        val env = Env()
        val repository = env.repository(StoredData(listOf(Subscription(id = "sub", url = "https://s.example.com", name = "S")), listOf(server("j", "sub", true))))
        val manager = env.manager(repository)
        val options = ConnectionOptions(env.settings, repository)
        options.routing = manager
        val link = server("s", null, false)
        assertNull(manager.create(RoutingStore.SERVER_LIST, "Home"))
        // The first profile is selected and turns routing on; its geo files came in (the downloader ran).
        assertNotNull(options.routingFor(link))
        assertNotNull(options.configTweaks(link).routing)
        assertNotNull(options.configTweaks(link).geositeTags)
        assertNull(options.configTweaks(link, forDelayTest = true).routing)
        assertTrue(manager.setEnabled(RoutingStore.SERVER_LIST, false))
        assertNull(options.routingFor(link))
        manager.setEnabled(RoutingStore.SERVER_LIST, true)
        options.withoutRouting = true
        assertNull(options.routingFor(link))
        options.withoutRouting = false
        assertEquals(RoutingError.NAME_TAKEN, manager.create(RoutingStore.SERVER_LIST, "Home"))

        // A JSON subscription is on by itself and keeps its own routing: only geo files and Tunnel DNS.
        val json = repository.data.value.profiles.first()
        assertNull(options.routingFor(json))
        assertFalse(manager.setEnabled("sub", true)) // locked for JSON subscriptions
        manager.applyProvider("sub", listOf("happ://routing/add/" + base64("""{"Name": "P"}""")), null)
        assertTrue(options.routingFor(json)!!.restricted)
        assertNull(options.configTweaks(json).routing)
        manager.applyProvider("sub", emptyList(), false)
        assertNull(options.routingFor(json))
        // «Игнорировать импорт роутинга» skips routing-enable too.
        manager.setIgnore("sub", true)
        manager.applyProvider("sub", emptyList(), true)
        assertTrue(manager.store.value.owner("sub")!!.providerDisabled)
    }

    @Test
    fun `imports ask before replacing and provider updates wait for their files`() {
        val env = Env()
        val repository = env.repository(StoredData())
        val manager = env.manager(repository)
        val payload = RoutingImport.parse("""{"Name": "A", "ProxySites": ["domain:a.com"], "LastUpdated": 100}""")
        assertTrue(manager.import(payload, RoutingStore.SERVER_LIST, RoutingManager.Source.USER, false).added)
        val owner = manager.store.value.owner(RoutingStore.SERVER_LIST)!!
        assertTrue(owner.enabled && owner.selected == "A")
        assertFalse(owner.find("A")!!.notAvailable)
        assertTrue(manager.import(payload, RoutingStore.SERVER_LIST, RoutingManager.Source.USER, false).needsConfirm)
        val changed = RoutingImport.parse("""{"Name": "A", "ProxySites": ["domain:b.com"], "LastUpdated": 100}""")
        assertTrue(manager.import(changed, RoutingStore.SERVER_LIST, RoutingManager.Source.USER, true).updated)
        assertEquals(listOf("domain:b.com"), manager.entry(RoutingStore.SERVER_LIST, "A")!!.profile.proxyDomains)
        assertEquals(listOf("domain:b.com"), manager.defaultRulesText(RoutingStore.SERVER_LIST, "A", RoutingProfile.PROXY)?.lines())

        // The list editor's text and the tag picker.
        manager.setRulesText(RoutingStore.SERVER_LIST, "A", RoutingProfile.DIRECT, "geosite:ru, 1.2.3.4\ndomain:x.ru")
        val entry = manager.entry(RoutingStore.SERVER_LIST, "A")!!.profile
        assertEquals(listOf("geosite:ru", "domain:x.ru"), entry.directDomains)
        assertEquals(listOf("1.2.3.4"), entry.directIps)
        assertEquals("1.2.3.4\ndomain:x.ru", RoutingManager.toggleTag("geosite:ru, 1.2.3.4\ndomain:x.ru", "GEOSITE:RU"))
        assertEquals("a\ngeosite:youtube", RoutingManager.toggleTag("a", "geosite:youtube"))
        assertTrue(RoutingManager.hasTag("a, GEOSITE:YouTube", "geosite:youtube"))

        // Copy into a subscription; the geo URL must be http(s).
        assertTrue(manager.copy(RoutingStore.SERVER_LIST, "A", "s2", false).added)
        assertEquals(RoutingError.INVALID_GEOIP_URL, manager.update("s2", "A") { it.copy(geoipUrl = "ftp://x") })
        manager.remove("s2", "A")
        assertFalse(manager.store.value.owner("s2")!!.enabled)
        assertFalse(manager.setEnabled("s2", true))

        // The default snapshot keeps rules after a delete and re-import; routing/off from the user.
        manager.routingOff(RoutingStore.SERVER_LIST, RoutingManager.Source.USER)
        assertFalse(manager.store.value.owner(RoutingStore.SERVER_LIST)!!.enabled)
        // Stored in routing.json and read back.
        val reloaded = RoutingManager(File(env.dir, "routing.json"), repository, CoroutineScope(Dispatchers.Unconfined)) { File(env.dir, "geo/$it") }
        reloaded.load(RoutingState())
        assertEquals(manager.store.value, reloaded.store.value)
        runBlocking { assertTrue(manager.ensureFiles(manager.entry(RoutingStore.SERVER_LIST, "A")!!.profile.id)) }
    }

    private val group = RoutingStore.SERVER_LIST

    private fun revision(tag: String) = RoutingImport(
        profile = RoutingProfile(name = "A", geoipUrl = "https://geo.invalid/$tag", proxyDomains = listOf("domain:$tag.invalid")),
    )

    private fun File.writePair(tag: String) {
        File(this, RoutingManager.GEOIP).writeBytes(GeoData.make(listOf("IP-$tag")))
        File(this, RoutingManager.GEOSITE).writeBytes(GeoData.make(listOf("SITE-$tag")))
    }

    private fun RoutingManager.assertPair(tag: String) {
        val current = entry(group, "A")!!
        assertEquals(revision(tag).profile!!.proxyDomains, current.profile.proxyDomains)
        val dir = geoDir(current.profile.id)
        assertEquals(listOf("IP-$tag"), GeoData.readFile(File(dir, RoutingManager.GEOIP)))
        assertEquals(listOf("SITE-$tag"), GeoData.readFile(File(dir, RoutingManager.GEOSITE)))
    }

    @Test
    fun `failed second geo file preserves old pair through restart and retry`() {
        val env = Env()
        val repo = env.repository(StoredData())
        val manager = env.manager(repo)
        manager.downloader = { _, dir, _ -> dir.writePair("A") }
        manager.import(revision("A"), group, RoutingManager.Source.USER, false)
        val id = manager.entry(group, "A")!!.profile.id
        manager.downloader = { _, dir, _ ->
            dir.writePair("B")
            File(dir, RoutingManager.GEOSITE).writeText("broken")
        }
        manager.import(revision("B"), group, RoutingManager.Source.PROVIDER, true)
        assertTrue(manager.entry(group, "A")!!.geoError)
        manager.assertPair("A")
        val reloaded = env.manager(repo)
        reloaded.assertPair("A")
        reloaded.downloader = { _, dir, _ -> dir.writePair("B") }
        reloaded.download(group, "A")
        assertFalse(reloaded.entry(group, "A")!!.geoError)
        assertNull(reloaded.entry(group, "A")!!.pending)
        assertEquals(id, reloaded.entry(group, "A")!!.profile.id)
        env.manager(repo).assertPair("B")
        reloaded.remove(group, "A")
        assertFalse(File(env.dir, "geo").walk().any { it.isFile })
    }

    @Test
    fun `new geo sources arriving mid download wait for their own files`() = runBlocking {
        val env = Env()
        val manager = env.manager(env.repository(StoredData()))
        val delayed = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        manager.downloader = { profile, dir, _ ->
            val tag = profile.geoipUrl.substringAfterLast('/')
            calls.add(tag)
            if (tag == "B") delayed.await()
            dir.writePair(tag)
        }
        manager.import(revision("A"), group, RoutingManager.Source.PROVIDER, false)
        manager.import(revision("B"), group, RoutingManager.Source.PROVIDER, true)
        manager.import(revision("C"), group, RoutingManager.Source.PROVIDER, true)
        manager.assertPair("A")
        delayed.complete(Unit)
        assertEquals(listOf("A", "B", "C"), calls)
        manager.assertPair("C")
        assertTrue(manager.downloads.value.isEmpty())
    }

    @Test
    fun `cancelled geo work releases a shared waiter and permits another attempt`() = runBlocking {
        val env = Env()
        val manager = env.manager(env.repository(StoredData()))
        val delayed = CompletableDeferred<Unit>()
        manager.downloader = { _, _, _ -> delayed.await(); throw CancellationException("stopped") }
        manager.import(revision("A"), group, RoutingManager.Source.USER, false)
        val id = manager.entry(group, "A")!!.profile.id
        val waiters = List(3) { async { manager.ensureFiles(id) } }
        yield()
        delayed.complete(Unit)
        assertTrue(manager.downloads.value.isEmpty())
        withTimeout(2000L) { waiters.forEach { assertFalse(it.await()) } }
        manager.downloader = { _, dir, _ -> dir.writePair("A") }
        assertTrue(manager.ensureFiles(id))
        manager.assertPair("A")
    }

    @Test
    fun `removing a profile wakes pending connection and never reactivates deleted files`() = runBlocking {
        val env = Env()
        val manager = env.manager(env.repository(StoredData()))
        val delayed = CompletableDeferred<Unit>()
        manager.downloader = { _, dir, _ -> delayed.await(); dir.mkdirs(); dir.writePair("A") }
        manager.import(revision("A"), group, RoutingManager.Source.USER, false)
        val id = manager.entry(group, "A")!!.profile.id
        val waiter = async { manager.ensureFiles(id) }
        yield()
        manager.remove(group, "A")
        delayed.complete(Unit)
        assertFalse(withTimeout(2000L) { waiter.await() })
        assertNull(manager.entry(group, "A"))
        assertTrue(manager.downloads.value.isEmpty())
        assertFalse(File(env.dir, "geo").walk().any { it.isFile })
    }

    @Test
    fun `failed metadata write and provider rollback never switch files`() {
        val env = Env()
        val repo = env.repository(StoredData())
        val manager = env.manager(repo)
        val delayed = CompletableDeferred<Unit>()
        manager.downloader = { profile, dir, _ ->
            val tag = profile.geoipUrl.substringAfterLast('/')
            if (tag == "B") delayed.await()
            dir.writePair(tag)
        }
        manager.import(revision("A"), group, RoutingManager.Source.PROVIDER, false)
        manager.import(revision("B"), group, RoutingManager.Source.PROVIDER, true)
        manager.import(revision("A"), group, RoutingManager.Source.PROVIDER, true)
        delayed.complete(Unit)
        manager.assertPair("A")
        assertNull(manager.entry(group, "A")!!.pending)
        val tmp = File(env.dir, "routing.json.tmp")
        assertTrue(tmp.mkdir())
        manager.import(revision("C"), group, RoutingManager.Source.PROVIDER, true)
        manager.assertPair("A")
        assertTrue(manager.entry(group, "A")!!.geoError)
        assertTrue(tmp.delete())
        env.manager(repo).assertPair("A")
        manager.download(group, "A")
        env.manager(repo).assertPair("C")
    }

    @Test
    fun `adding local addresses twice leaves nonempty rules untouched`() {
        val draft = "domain:qa.invalid, 10.0.0.0/8\n 192.168.0.0/16  \n"
        val first = RoutingProfile.addLocalNetworks(draft)
        assertTrue(first.startsWith(draft))
        assertEquals(first, RoutingProfile.addLocalNetworks(first))
        assertEquals(RoutingProfile.LAN_NETWORKS.sorted(), RoutingProfile.classify(first).second.sorted())
    }

    @Test
    fun `geo address changes require a usable host`() {
        val env = Env()
        val manager = env.manager(env.repository(StoredData()))
        manager.import(revision("A"), group, RoutingManager.Source.USER, false)
        for (invalid in listOf("http://", "https:///data", "https://geo.invalid:70000", "http://space here/file")) {
            val invalidImport = RoutingImport(profile = RoutingProfile(name = "B", geoipUrl = invalid))
            assertEquals(RoutingError.INVALID_GEOIP_URL, manager.import(invalidImport, group, RoutingManager.Source.USER, false).error)
            assertNull(manager.entry(group, "B"))
            assertEquals(RoutingError.INVALID_GEOIP_URL, manager.update(group, "A") { it.copy(geoipUrl = invalid) })
            assertEquals(RoutingError.INVALID_GEOSITE_URL, manager.update(group, "A") { it.copy(geositeUrl = invalid) })
        }
    }

    @Test
    fun `reads geo lists and refuses damaged ones`() {
        val data = GeoData.make(listOf("RU", "CATEGORY-ADS-ALL", "cn"))
        assertEquals(listOf("RU", "CATEGORY-ADS-ALL", "cn"), GeoData.codes(data))
        fun refused(bytes: ByteArray) = try {
            GeoData.codes(bytes)
            fail("accepted")
        } catch (_: GeoData.InvalidGeoFile) {
        }
        refused(data.copyOf(data.size - 3))
        refused(ByteArray(0))
        refused("<html>blocked</html>".toByteArray())
        // An entry with other fields first (a GeoIP's reverse_match varint) still reads.
        val entry = byteArrayOf(0x18, 0x01, 0x0a, 0x02) + "RU".toByteArray()
        assertEquals(listOf("RU"), GeoData.codes(byteArrayOf(0x0a, entry.size.toByte()) + entry))

        val dir = Files.createTempDirectory("geo").toFile()
        val file = File(dir, "geosite.dat").apply { writeBytes(data) }
        val tags = GeoData.tagSet(file)!!
        assertTrue("category-ads-all" in tags && "ru" in tags)
        assertNull(GeoData.tagSet(File(dir, "missing.dat")))
    }

    @Test
    fun `recognises geo errors at connect`() {
        assertNotNull(RoutingManager.geoError("infra/conf: failed to load geosite: category-xyz > code not found in geosite.dat: CATEGORY-XYZ"))
        assertTrue(RoutingManager.geoError("failed to open file: geoip.dat")!!.message.contains("geoip.dat"))
        assertNotNull(RoutingManager.geoError("proto: cannot parse invalid wire-format data"))
        assertEquals("TYPO", RoutingManager.geoError("failed to check code TYPO from geosite.dat")!!.missingCode)
        assertNull(RoutingManager.geoError("dial tcp: connection refused"))
    }

    @Test
    fun `finds routing links in subscription bodies`() {
        val link = "happ://routing/add/" + base64("""{"Name":"A"}""")
        val body = "vless://u@h:443#one\n$link\nhapp://routing/off\n"
        assertEquals(listOf(link, "happ://routing/off"), SubscriptionParser.routingLinks(body))
        assertEquals(listOf(link, "happ://routing/off"), SubscriptionParser.routingLinks(base64(body)))
        assertTrue(SubscriptionParser.routingLinks("""[{"outbounds": []}]""").isEmpty())
    }
}
