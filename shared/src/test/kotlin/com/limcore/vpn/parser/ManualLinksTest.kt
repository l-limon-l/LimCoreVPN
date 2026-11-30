package com.limcore.vpn.parser

import com.limcore.vpn.xray.ManualServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualLinksTest {

    @Test
    fun `socks links with plain, base64 and no credentials`() {
        val plain = ManualLinks.parse("socks5://bob:p%40ss@s.example.com:1080#My%20Socks")!!
        assertEquals(ManualServer.SOCKS, plain.protocol)
        assertEquals("bob", plain.user)
        assertEquals("p@ss", plain.secret)
        assertEquals("s.example.com", plain.address)
        assertEquals("1080", plain.port)
        assertEquals("My Socks", plain.name)

        // v2rayN: socks://base64(user:pass)@host:port
        val v2rayN = ManualLinks.parse("socks://Ym9iOnNlY3JldA==@1.2.3.4:1080#S")!!
        assertEquals("bob", v2rayN.user)
        assertEquals("secret", v2rayN.secret)

        // Older v2rayN: everything in base64.
        val legacy = ManualLinks.parse("socks://Ym9iOnNlY3JldEBoLmV4YW1wbGUuY29tOjEwODA#L")!!
        assertEquals("h.example.com", legacy.address)
        assertEquals("secret", legacy.secret)

        val open = ManualLinks.parse("socks://[2001:db8::1]:1080")!!
        assertEquals("2001:db8::1", open.address)
        assertEquals("", open.user)

        assertNull(ManualLinks.parse("socks://h.example.com"))
        assertNull(ManualLinks.parse("socks://h.example.com:70000"))
    }

    @Test
    fun `wireguard links`() {
        val server = ManualLinks.parse(
            "wireguard://cHJpdmF0ZStrZXk%3D@162.159.192.1:2408/?publickey=bmc%2Bkey%3D&address=172.16.0.2%2F32%2C2606%3A4700%3A%3A2%2F128" +
                "&reserved=AQID&mtu=1280&presharedkey=psk#WARP",
        )!!
        assertEquals(ManualServer.WIREGUARD, server.protocol)
        assertEquals("cHJpdmF0ZStrZXk=", server.secretKey)
        assertEquals("bmc+key=", server.peerPublicKey)
        assertEquals("172.16.0.2/32,2606:4700::2/128", server.localAddress)
        assertEquals("1,2,3", server.reserved)
        assertEquals("1280", server.wgMtu)
        assertEquals("psk", server.preSharedKey)
        assertEquals("WARP", server.name)

        val config = Json.parseToJsonElement(server.toConfig()).jsonObject
        val settings = config["outbounds"]!!.jsonArray[0].jsonObject["settings"]!!.jsonObject
        assertEquals("162.159.192.1:2408", settings["peers"]!!.jsonArray[0].jsonObject["endpoint"]!!.jsonPrimitive.content)
        assertEquals(1280, settings["mtu"]!!.jsonPrimitive.int)

        assertNull(ManualLinks.parse("wireguard://key@h.example.com:51820"))  // no public key
    }

    @Test
    fun `subscriptions keep socks and wireguard links as Xray JSON`() {
        val servers = SubscriptionParser.parse(
            "vless://uuid@v.example.com:443?security=tls#V\n" +
                "socks://bob:pw@s.example.com:1080#S\n" +
                "wg://a2V5@w.example.com:51820?publickey=cHVi#W\n" +
                "hy2://pw@h.example.com:443#H",
        )
        assertEquals(listOf("V", "S", "W", "H"), servers.map { it.name })
        val json = servers.drop(1).map { it as ImportedServer.XrayJson }
        assertEquals("s.example.com", json[0].address)
        assertEquals(1080, json[0].port)
        assertEquals("w.example.com", json[1].address)
        assertEquals(51820, json[1].port)
        assertTrue(json[2].transport.startsWith("HYSTERIA2"))
    }
}
