package com.limcore.vpn.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class SubscriptionParserTest {
    @Test
    fun `skip a broken outbounds entry without losing the rest of the feed`() {
        val mixed = """[{"outbounds":null},{"outbounds":{}},{"remarks":"ok","outbounds":[{"protocol":"freedom"}]}]"""
        assertEquals(listOf("ok"), SubscriptionParser.parse(mixed).map { it.name })
        assertTrue(SubscriptionParser.parse("""{"outbounds":"broken"}""").isEmpty())
    }


    private val links = listOf(
        "vless://uuid@a.example.com:443?security=tls&type=tcp#A",
        "trojan://pw@b.example.com:443#B",
        "tuic://pw@c.example.com:443#Unsupported",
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

    @Test fun base64CarriesSettingsRoutesAndServersTogether() {
        val route = "happ://routing/add/YWJj"
        val body = "\uFEFF #Profile-Title: First\n#profile-title: Second\n$route\n$links"
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(body.toByteArray()).chunked(43).joinToString("\r\n")
        for (input in listOf(body, encoded)) {
            val parsed = SubscriptionParser.parseBody(input)
            assertEquals(listOf("A", "B"), parsed.servers.map { it.name })
            assertEquals(mapOf("profile-title" to "Second"), parsed.parameters)
            assertEquals(listOf(route), parsed.routingLinks)
        }
    }

    @Test fun base64JsonWithBomIsAConfigurationToo() {
        val body = "\uFEFF  " + """[{"remarks":"Node","outbounds":[{"protocol":"freedom"}]}]"""
        val encoded = Base64.getEncoder().encodeToString(body.toByteArray())
        assertEquals("Node", SubscriptionParser.parse(encoded).single().name)
    }
}
