package com.limcore.vpn.xray

import com.limcore.vpn.parser.ShareLinkParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VpnTweaksTest {
    private fun parse(json: String) = Json.parseToJsonElement(json).jsonObject

    private val ws = ShareLinkParser.parse("vless://id@srv.example.com:443?type=ws&security=tls&path=%2Fws#WS")!!.outbound

    @Test
    fun `local dns listens on its port and takes the tunnel's dns queries`() {
        val config = parse(XrayConfigBuilder.applyTweaks(XrayConfigBuilder.fromOutbound(ws), ConfigTweaks(localDnsPort = 10853)))
        val inbound = config["inbounds"]!!.jsonArray.map { it.jsonObject }.single { it["tag"]!!.jsonPrimitive.content == "dns-in" }
        assertEquals(10853, inbound["port"]!!.jsonPrimitive.content.toInt())
        val first = config["routing"]!!.jsonObject["rules"]!!.jsonArray[0].jsonObject
        assertEquals(listOf("dns-in", "tun-in"), first["inboundTag"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("dns-out", first["outboundTag"]!!.jsonPrimitive.content)
    }

    @Test
    fun `sniffing off disables it on the tunnel inbound only`() {
        val config = parse(XrayConfigBuilder.applyTweaks(XrayConfigBuilder.fromOutbound(ws), ConfigTweaks(sniffing = false)))
        val tun = config["inbounds"]!!.jsonArray.single().jsonObject
        assertEquals("false", tun["sniffing"]!!.jsonObject["enabled"]!!.jsonPrimitive.content)
    }

    @Test
    fun `torrent bypass goes direct ahead of the config's own rules but after its dns ones`() {
        val json = """{"outbounds":[{"tag":"proxy","protocol":"vless"},{"tag":"dns-out","protocol":"dns"},{"tag":"block","protocol":"blackhole"}],
            "routing":{"rules":[{"port":"53","outboundTag":"dns-out"},{"protocol":["bittorrent"],"outboundTag":"block"},{"network":"tcp,udp","outboundTag":"proxy"}]}}"""
        val config = parse(XrayConfigBuilder.applyTweaks(json, ConfigTweaks(torrentBypass = true, torrentProcesses = listOf("qbittorrent.exe"))))
        val rules = config["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("dns-out", "limcore-direct", "limcore-direct", "limcore-direct", "block", "proxy"), rules.map { it["outboundTag"]!!.jsonPrimitive.content })
        assertEquals("qbittorrent.exe", rules[1]["process"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals("bittorrent", rules[2]["protocol"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals(XrayConfigBuilder.TORRENT_PORTS, rules[3]["port"]!!.jsonPrimitive.content)
        val direct = config["outbounds"]!!.jsonArray.map { it.jsonObject }.single { it["tag"]!!.jsonPrimitive.content == "limcore-direct" }
        assertEquals("freedom", direct["protocol"]!!.jsonPrimitive.content)
        assertEquals(json, XrayConfigBuilder.applyTweaks(json, ConfigTweaks()))
    }

    @Test
    fun `dns from json takes the first ip server`() {
        assertEquals("8.8.8.8", XrayConfigBuilder.jsonDnsServer("""{"dns":{"servers":["https://dns.google/dns-query","tcp://8.8.8.8:53"]}}"""))
        assertEquals("1.1.1.1", XrayConfigBuilder.jsonDnsServer("""{"dns":{"servers":[{"address":"1.1.1.1","domains":["x"]}]}}"""))
        assertNull(XrayConfigBuilder.jsonDnsServer("""{"dns":{"servers":["localhost"]}}"""))
    }

    @Test
    fun `resolved servers keep their tls name and host`() {
        val config = XrayConfigBuilder.fromOutbound(ws.copy(sni = "", host = ""))
        assertEquals(setOf("srv.example.com"), ServerResolver.serverDomains(config))
        val resolved = parse(ServerResolver.apply(config, mapOf("srv.example.com" to "203.0.113.7")))
        val proxy = resolved["outbounds"]!!.jsonArray[0].jsonObject
        val server = proxy["settings"]!!.jsonObject["vnext"]!!.jsonArray[0].jsonObject
        assertEquals("203.0.113.7", server["address"]!!.jsonPrimitive.content)
        val stream = proxy["streamSettings"]!!.jsonObject
        assertEquals("srv.example.com", stream["tlsSettings"]!!.jsonObject["serverName"]!!.jsonPrimitive.content)
        assertEquals("srv.example.com", stream["wsSettings"]!!.jsonObject["host"]!!.jsonPrimitive.content)
    }

    @Test
    fun `doh json answer gives the first a record`() {
        val body = """{"Status":0,"Answer":[{"name":"x.","type":5,"data":"y."},{"name":"y.","type":1,"data":"198.51.100.4"}]}"""
        assertEquals("198.51.100.4", ServerResolver.parseAnswer(body))
        assertNull(ServerResolver.parseAnswer("""{"Status":3}"""))
    }
}
