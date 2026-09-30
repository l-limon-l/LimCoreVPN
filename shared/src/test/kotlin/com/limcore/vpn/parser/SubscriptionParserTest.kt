package com.limcore.vpn.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class SubscriptionParserTest {

    private val links = listOf(
        "vless://uuid@a.example.com:443?security=tls&type=tcp#A",
        "trojan://pw@b.example.com:443#B",
        "hysteria2://pw@c.example.com:443#Unsupported",
    ).joinToString("\n")

    @Test
    fun `parses base64 subscription`() {
        val body = Base64.getEncoder().encodeToString(links.toByteArray())
        assertEquals(listOf("A", "B"), SubscriptionParser.parse(body).map { it.name })
    }

    @Test
    fun `parses plain link list`() {
        assertEquals(listOf("A", "B"), SubscriptionParser.parse(links).map { it.name })
    }

    @Test
    fun `parses xray json array`() {
        val body = """
            [{"remarks": "JSON server", "outbounds": [
              {"protocol": "vless", "settings": {"vnext": [{"address": "j.example.com", "port": 8443, "users": []}]}},
              {"protocol": "freedom", "tag": "direct"}
            ]}]
        """.trimIndent()
        val server = SubscriptionParser.parse(body).single() as ImportedServer.XrayJson
        assertEquals("JSON server", server.name)
        assertEquals("j.example.com", server.address)
        assertEquals(8443, server.port)
        assertTrue(server.json.contains("\"outbounds\""))
    }

    @Test
    fun `reads provider description and transport of json configs`() {
        val body = """
            [{"remarks": "🇪🇺 Автовыбор", "meta": {"serverDescription": "Wi-Fi / LTE"},
              "outbounds": [{"tag": "proxy", "protocol": "vless",
                "settings": {"vnext": [{"address": "a.example.com", "port": 443, "users": []}]},
                "streamSettings": {"network": "xhttp", "security": "tls"}}]}]
        """.trimIndent()
        val server = SubscriptionParser.parse(body).single() as ImportedServer.XrayJson
        assertEquals("Wi-Fi / LTE", server.description)
        assertEquals("VLESS / XHTTP / TLS", server.transport)
    }

    @Test
    fun `reads subscription headers`() {
        val meta = SubscriptionParser.parseMeta(
            mapOf(
                "Subscription-Userinfo" to "upload=100; download=200; total=1000; expire=1861920000",
                "profile-title" to "base64:" + Base64.getEncoder().encodeToString("Мой VPN".toByteArray()),
                "profile-update-interval" to "2",
                "support-url" to "https://t.me/support",
                "announce" to "base64:" + Base64.getEncoder().encodeToString("id: 4711".toByteArray()),
                "subscription-ping-onopen-enabled" to "1",
            ),
        )
        assertEquals("id: 4711", meta.announce)
        assertEquals(true, meta.pingOnOpen)
        assertEquals("Мой VPN", meta.title)
        assertEquals(100L, meta.upload)
        assertEquals(200L, meta.download)
        assertEquals(1000L, meta.total)
        assertEquals(1861920000L, meta.expire)
        assertEquals(2, meta.updateIntervalHours)
        assertEquals("https://t.me/support", meta.supportUrl)
    }
}
