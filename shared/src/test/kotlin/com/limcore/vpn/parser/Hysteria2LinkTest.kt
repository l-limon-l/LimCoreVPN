package com.limcore.vpn.parser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Hysteria2LinkTest {

    @Test
    fun `parses auth, obfuscation and port hopping`() {
        val server = Hysteria2Link.parse(
            "hysteria2://p%40ss@h.example.com:443,20000-30000/?sni=s.example.com&insecure=1&obfs=salamander&obfs-password=ob&pinSHA256=AB:CD#My%20HY2",
        )!!
        assertEquals("My HY2", server.name)
        assertEquals("h.example.com", server.address)
        assertEquals("443", server.port)
        assertEquals("p@ss", server.secret)
        assertEquals("s.example.com", server.sni)
        assertTrue(server.allowInsecure)
        assertEquals("ob", server.obfsPassword)
        assertEquals("443,20000-30000", server.hopPorts)
        assertEquals("abcd", server.pinnedPeerCertSha256)
    }

    @Test
    fun `defaults, mport and unknown obfuscation`() {
        val server = Hysteria2Link.parse("hy2://secret@[2001:db8::1]?mport=1000-2000")!!
        assertEquals("2001:db8::1", server.address)
        assertEquals("443", server.port)
        assertEquals("1000-2000", server.hopPorts)
        assertNull(Hysteria2Link.parse("hysteria2://x@h:443?obfs=other"))
        assertNull(Hysteria2Link.parse("hysteria2://x@h:99999"))
    }

    @Test
    fun `subscriptions turn hysteria2 links into Xray JSON next to other links`() {
        val servers = SubscriptionParser.parse(
            "vless://uuid@v.example.com:443?security=tls#V\nhysteria2://pw@h.example.com:8443?obfs=salamander&obfs-password=ob#H",
        )
        assertEquals(2, servers.size)
        val hy = servers[1] as ImportedServer.XrayJson
        assertEquals("H", hy.name)
        assertEquals("h.example.com", hy.address)
        assertEquals(8443, hy.port)
        assertEquals("HYSTERIA2 / TLS", hy.transport)
        val outbound = Json.parseToJsonElement(hy.json).jsonObject["outbounds"]!!.jsonArray[0].jsonObject
        assertEquals("hysteria", outbound["protocol"]!!.jsonPrimitive.content)
        val mask = outbound["streamSettings"]!!.jsonObject["finalmask"]!!.jsonObject["udp"]!!.jsonArray[0].jsonObject
        assertEquals("salamander", mask["type"]!!.jsonPrimitive.content)
    }
}
