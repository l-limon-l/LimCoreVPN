package com.limcore.vpn.data

import com.limcore.vpn.xray.ConfigTweaks
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class RoutingProfileTest {

    @Test
    fun `imports happ style profile plain and base64`() {
        val json = """{"Name": "RU direct", "DirectSites": ["geosite:category-ru"], "DirectIp": ["geoip:ru"],
            "BlockSites": ["geosite:category-ads-all"], "DomainStrategy": "IPIfNonMatch", "GlobalProxy": "true"}"""
        val plain = RoutingProfile.import(json)!!
        assertEquals("RU direct", plain.name)
        assertEquals(listOf("geosite:category-ru"), plain.directDomains)
        assertEquals(listOf("geoip:ru"), plain.directIps)
        assertEquals(listOf("geosite:category-ads-all"), plain.blockDomains)
        val encoded = RoutingProfile.import(Base64.getEncoder().encodeToString(json.toByteArray()))!!
        assertEquals(plain.copy(id = ""), encoded.copy(id = ""))
        assertNull(RoutingProfile.import("not a profile"))
        // Round trip through our own export.
        assertEquals(plain.copy(id = ""), RoutingProfile.import(RoutingProfile.export(plain))!!.copy(id = ""))
    }

    @Test
    fun `profile rules go after dns rules and proxy follows the balancer`() {
        val config = """
            {"outbounds": [{"tag": "proxy", "protocol": "vless"}, {"tag": "dns-out", "protocol": "dns"}],
             "routing": {"balancers": [{"tag": "auto", "selector": ["proxy"]}],
               "rules": [{"port": 53, "outboundTag": "dns-out"}, {"network": "tcp,udp", "balancerTag": "auto"}]}}
        """.trimIndent()
        val profile = RoutingProfile(name = "t", directIps = listOf("geoip:ru"), proxyDomains = listOf("domain:x.com"),
            blockDomains = listOf("domain:ads.com"))
        val result = Json.parseToJsonElement(XrayConfigBuilder.applyTweaks(config, ConfigTweaks(routing = profile))).jsonObject
        val rules = result["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertEquals("dns-out", rules[0]["outboundTag"]!!.jsonPrimitive.content)
        assertEquals("limcore-block", rules[1]["outboundTag"]!!.jsonPrimitive.content)
        assertEquals("limcore-direct", rules[2]["outboundTag"]!!.jsonPrimitive.content)
        assertEquals("auto", rules[3]["balancerTag"]!!.jsonPrimitive.content)
        assertEquals("auto", rules[4]["balancerTag"]!!.jsonPrimitive.content)
        val tags = result["outbounds"]!!.jsonArray.map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertEquals(listOf("proxy", "dns-out", "limcore-direct", "limcore-block"), tags)
    }
}

class RoutingProfileHappTest {
    private fun parse(json: String) = Json.parseToJsonElement(json).jsonObject

    private val happProfile = """{"Name":"Happ RU","GlobalProxy":"false","RemoteDNSType":"DoH",
        "RemoteDNSDomain":"https://cloudflare-dns.com/dns-query","RemoteDNSIP":"1.1.1.1","DomesticDNSType":"DoU",
        "DomesticDNSDomain":"","DomesticDNSIP":"77.88.8.8","Geoipurl":"https://example.com/geoip.dat",
        "Geositeurl":"","LastUpdated":"1700000000","DnsHosts":{"router.lan":"192.168.1.1"},
        "DirectSites":["geosite:category-ru"],"DirectIp":["geoip:ru"],"ProxySites":["domain:youtube.com"],"ProxyIp":[],
        "BlockSites":[],"BlockIp":[],"DomainStrategy":"IPIfNonMatch","FakeDNS":"false"}"""

    @Test
    fun `happ profile keeps dns, hosts, geo files and global proxy through export`() {
        val profile = RoutingProfile.import(happProfile)!!
        assertEquals(false, profile.globalProxy)
        assertEquals("https://cloudflare-dns.com/dns-query", profile.remoteDnsDomain)
        assertEquals("77.88.8.8", profile.domesticDnsIp)
        assertEquals(mapOf("router.lan" to "192.168.1.1"), profile.dnsHosts)
        assertEquals("https://example.com/geoip.dat", profile.geoipUrl)
        val link = RoutingProfile.exportLink(profile)
        assertEquals(true, link.startsWith("happ://routing/add/"))
        assertEquals(profile.copy(id = ""), RoutingProfile.import(link)!!.copy(id = ""))
    }

    @Test
    fun `global proxy off sends the rest direct and dns follows the profile`() {
        val link = com.limcore.vpn.parser.ShareLinkParser.parse("trojan://p@t.example.com:443#T")!!.outbound
        val config = XrayConfigBuilder.fromOutbound(link)
        val profile = RoutingProfile.import(happProfile)!!
        val result = parse(XrayConfigBuilder.applyTweaks(config, ConfigTweaks(routing = profile)))
        val rules = result["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        // Domestic DNS direct, remote DNS through the proxy, then the config's DNS rule.
        assertEquals("77.88.8.8", rules[0]["ip"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals("limcore-direct", rules[0]["outboundTag"]!!.jsonPrimitive.content)
        assertEquals("proxy", rules[1]["outboundTag"]!!.jsonPrimitive.content)
        assertEquals("dns-out", rules[2]["outboundTag"]!!.jsonPrimitive.content)
        val last = rules.last()
        assertEquals("tcp,udp", last["network"]!!.jsonPrimitive.content)
        assertEquals("limcore-direct", last["outboundTag"]!!.jsonPrimitive.content)

        val dns = result["dns"]!!.jsonObject
        assertEquals("limcore-dns", dns["tag"]!!.jsonPrimitive.content)
        val servers = dns["servers"]!!.jsonArray
        val domestic = servers[0].jsonObject
        assertEquals("77.88.8.8", domestic["address"]!!.jsonPrimitive.content)
        assertEquals(listOf("geosite:category-ru"), domestic["domains"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("https://cloudflare-dns.com/dns-query", servers[1].jsonPrimitive.content)
        val hosts = dns["hosts"]!!.jsonObject
        assertEquals("1.1.1.1", hosts["cloudflare-dns.com"]!!.jsonPrimitive.content)
        assertEquals("192.168.1.1", hosts["router.lan"]!!.jsonPrimitive.content)
    }
}
