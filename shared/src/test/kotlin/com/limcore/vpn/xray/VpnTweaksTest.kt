package com.limcore.vpn.xray

import com.limcore.vpn.parser.ShareLinkParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.Assume.assumeTrue
import com.limcore.vpn.parser.ImportedServer
import com.limcore.vpn.parser.SubscriptionParser
import java.io.File

class VpnTweaksTest {
    private fun parse(json: String) = Json.parseToJsonElement(json).jsonObject

    private val ws = ShareLinkParser.parse("vless://id@srv.example.com:443?type=ws&security=tls&path=%2Fws#WS")!!.outbound

    /** Optional real subscription validation. Credentials stay outside the checkout. */
    @Test
    fun `real subscription produces protected runtime configurations`() {
        val input = System.getenv("LIMCORE_TEST_SUBSCRIPTION_FILE")
        val output = System.getenv("LIMCORE_TEST_CONFIG_DIR")
        assumeTrue(input != null && output != null)
        val servers = SubscriptionParser.parse(File(input!!).readText())
        org.junit.Assert.assertTrue("No servers parsed", servers.isNotEmpty())
        val directory = File(output!!).apply { mkdirs() }
        servers.forEachIndexed { index, server ->
            val base = when (server) {
                is ImportedServer.Link -> XrayConfigBuilder.fromOutbound(server.parsed.outbound, LocalInbound.Socks(10808, "test", "test"))
                is ImportedServer.XrayJson -> XrayConfigBuilder.adaptJson(server.json, LocalInbound.Socks(10808, "test", "test"))
            }
            for (ipv4 in listOf(false, true)) {
                var config = XrayConfigBuilder.applyTweaks(base, ConfigTweaks(dnsThroughVpn = true))
                if (ipv4) config = XrayConfigBuilder.ipv4Only(config)
                File(directory, "server-$index-${if (ipv4) "ipv4" else "dual"}.json").writeText(config)
            }
        }
    }

    @Test
    fun `protected dns is a runtime policy and opting out preserves provider dns`() {
        val original = """{"dns":{"servers":["localhost"]},"outbounds":[{"tag":"proxy","protocol":"vless"}]}"""
        val config = parse(XrayConfigBuilder.applyTweaks(original, ConfigTweaks(dnsThroughVpn = true)))
        assertEquals("true", config["limcoreDnsThroughVpn"]!!.jsonPrimitive.content)
        assertEquals(parse(original)["dns"], config["dns"])
        assertEquals(original, XrayConfigBuilder.applyTweaks(original, ConfigTweaks(dnsThroughVpn = false)))
    }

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
    fun `wireguard and awg resolve each peer without changing keys interface addresses ports or streams`() {
        val config = """
            {"outbounds":[
              {"protocol":"wireguard","settings":{
                "secretKey":"first.example.org","address":["10.1.1.2/32"],"amnezia":{"jc":3,"jmax":80},
                "peers":[{"publicKey":"key","endpoint":"first.example.org:00443","keepAlive":25},
                         {"publicKey":"second.example.org","endpoint":"second.example.org:51820","allowedIPs":["10.0.0.0/8"]},
                         {"endpoint":"[2001:db8::1]:443"},{"endpoint":"192.0.2.1:123"},
                         {"endpoint":"bad.example.org"},{"endpoint":"bad.example.org:65536"},{"endpoint":"single:80"}]}},
              {"protocol":"wireguard","settings":{"peers":[{"endpoint":"first.example.org:5000"},{"endpoint":"offline.example.org:80"}]}},
              {"protocol":"other","settings":{"peers":[{"endpoint":"unrelated.example.org:80"}]}}
            ]}
        """.trimIndent()
        assertEquals(setOf("first.example.org", "second.example.org", "offline.example.org"), ServerResolver.serverDomains(config))
        val resolved = ServerResolver.apply(config, mapOf(
            "first.example.org" to "192.0.2.8", "second.example.org" to "2001:db8::2",
            "192.0.2.1" to "192.0.2.10", "2001:db8::1" to "192.0.2.10", "bad.example.org" to "192.0.2.10",
        ))
        val expected = config.replace("first.example.org:", "192.0.2.8:").replace("second.example.org:", "[2001:db8::2]:")
        assertEquals(parse(expected), parse(resolved))
        assertEquals(setOf("offline.example.org"), ServerResolver.serverDomains(resolved))
    }

    @Test
    fun `a server name set by the config keeps an empty host empty`() {
        // Xray takes the Host from the SNI: pinning it to the address's name would change it.
        val config = XrayConfigBuilder.fromOutbound(ws.copy(sni = "front.example.net", host = ""))
        val resolved = parse(ServerResolver.apply(config, mapOf("srv.example.com" to "203.0.113.7")))
        val stream = resolved["outbounds"]!!.jsonArray[0].jsonObject["streamSettings"]!!.jsonObject
        assertEquals("front.example.net", stream["tlsSettings"]!!.jsonObject["serverName"]!!.jsonPrimitive.content)
        assertNull(stream["wsSettings"]?.jsonObject?.get("host"))
    }

    @Test
    fun `doh json answer gives the first a record`() {
        val body = """{"Status":0,"Answer":[{"name":"x.","type":5,"data":"y."},{"name":"y.","type":1,"data":"198.51.100.4"}]}"""
        assertEquals("198.51.100.4", ServerResolver.parseAnswer(body))
        assertNull(ServerResolver.parseAnswer("""{"Status":3}"""))
    }
}
