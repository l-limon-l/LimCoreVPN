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
