package com.limcore.vpn.parser

import com.limcore.vpn.data.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class ShareLinkParserTest {

    @Test
    fun `parses vless reality link`() {
        val link = "vless://0b1e7c1a-2f3d-4e5f-8a9b-1c2d3e4f5a6b@fi.example.com:443" +
            "?encryption=none&flow=xtls-rprx-vision&security=reality&sni=www.microsoft.com" +
            "&fp=chrome&pbk=SbVKOEMjK0sIlbwg4akyBg5mL5KZwwB-ed4eEE7YnRc&sid=6ba85179e30d4fc2" +
            "&type=tcp&headerType=none#%F0%9F%87%AB%F0%9F%87%AE%20%D0%A4%D0%B8%D0%BD%D0%BB%D1%8F%D0%BD%D0%B4%D0%B8%D1%8F"
        val parsed = ShareLinkParser.parse(link)!!
        val o = parsed.outbound
        assertEquals("🇫🇮 Финляндия", parsed.name)
        assertEquals(Protocol.VLESS, o.protocol)
        assertEquals("fi.example.com", o.address)
        assertEquals(443, o.port)
        assertEquals("0b1e7c1a-2f3d-4e5f-8a9b-1c2d3e4f5a6b", o.credential)
        assertEquals("xtls-rprx-vision", o.flow)
        assertEquals("reality", o.security)
        assertEquals("www.microsoft.com", o.sni)
        assertEquals("SbVKOEMjK0sIlbwg4akyBg5mL5KZwwB-ed4eEE7YnRc", o.publicKey)
        assertEquals("6ba85179e30d4fc2", o.shortId)
        assertEquals("tcp", o.network)
    }

    @Test
    fun `parses vless ws tls link with ipv6 host`() {
        val link = "vless://uuid@[2001:db8::1]:8443?security=tls&type=ws&path=%2Fws%3Fed%3D2048&host=cdn.example.com&sni=cdn.example.com#ws"
        val o = ShareLinkParser.parse(link)!!.outbound
        assertEquals("2001:db8::1", o.address)
        assertEquals(8443, o.port)
        assertEquals("ws", o.network)
        assertEquals("/ws?ed=2048", o.path)
        assertEquals("cdn.example.com", o.host)
    }

    @Test
    fun `parses trojan link with default tls`() {
        val o = ShareLinkParser.parse("trojan://p%40ss@t.example.com:443?sni=t.example.com#Trojan")!!.outbound
        assertEquals(Protocol.TROJAN, o.protocol)
        assertEquals("p@ss", o.credential)
        assertEquals("tls", o.security)
    }

    @Test
    fun `parses vmess link`() {
        val json = """{"v":"2","ps":"VMess WS","add":"v.example.com","port":"443","id":"uuid-1","aid":"0",""" +
            """"scy":"auto","net":"ws","type":"none","host":"v.example.com","path":"/vm","tls":"tls","sni":"v.example.com"}"""
        val link = "vmess://" + Base64.getEncoder().encodeToString(json.toByteArray())
        val parsed = ShareLinkParser.parse(link)!!
        assertEquals("VMess WS", parsed.name)
        assertEquals(Protocol.VMESS, parsed.outbound.protocol)
        assertEquals(443, parsed.outbound.port)
        assertEquals("ws", parsed.outbound.network)
        assertEquals("tls", parsed.outbound.security)
        assertEquals("/vm", parsed.outbound.path)
    }

    @Test
    fun `parses shadowsocks sip002 and legacy links`() {
        val userInfo = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("2022-blake3-aes-128-gcm:secret".toByteArray())
        val sip002 = ShareLinkParser.parse("ss://$userInfo@ss.example.com:8388#SS")!!.outbound
        assertEquals("2022-blake3-aes-128-gcm", sip002.encryption)
        assertEquals("secret", sip002.credential)
        assertEquals(8388, sip002.port)

        val legacyBody = Base64.getEncoder().encodeToString("aes-256-gcm:pw@1.2.3.4:8389".toByteArray())
        val legacy = ShareLinkParser.parse("ss://$legacyBody#Legacy")!!
        assertEquals("Legacy", legacy.name)
        assertEquals("1.2.3.4", legacy.outbound.address)
        assertEquals("aes-256-gcm", legacy.outbound.encryption)
    }

    @Test
    fun `rejects unsupported and malformed links`() {
        assertNull(ShareLinkParser.parse("hysteria2://pw@h.example.com:443"))
        assertNull(ShareLinkParser.parse("vless://uuid@host-without-port"))
        assertNull(ShareLinkParser.parse("not a link"))
    }
}
