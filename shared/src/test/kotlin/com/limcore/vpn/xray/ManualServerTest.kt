package com.limcore.vpn.xray

import com.limcore.vpn.parser.ImportedServer
import com.limcore.vpn.parser.SubscriptionParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class ManualServerTest {

    private fun proxy(server: ManualServer): JsonObject =
        Json.parseToJsonElement(server.toConfig()).jsonObject["outbounds"]!!.jsonArray[0].jsonObject

    private fun JsonObject.obj(key: String) = this[key]!!.jsonObject
    private fun JsonObject.str(key: String) = this[key]!!.jsonPrimitive.content

    @Test
    fun vlessRealityVision() {
        val outbound = proxy(SAMPLES.getValue("vless-reality"))
        assertEquals("vless", outbound.str("protocol"))
        val user = outbound.obj("settings")["vnext"]!!.jsonArray[0].jsonObject["users"]!!.jsonArray[0].jsonObject
        assertEquals("xtls-rprx-vision", user.str("flow"))
        assertEquals("none", user.str("encryption"))
        val reality = outbound.obj("streamSettings").obj("realitySettings")
        assertEquals("www.microsoft.com", reality.str("serverName"))
        assertEquals("chrome", reality.str("fingerprint"))
    }

    @Test
    fun blankFieldsAreLeftOut() {
        val stream = proxy(ManualServer(address = "example.com", secret = "id", security = "tls")).obj("streamSettings")
        assertEquals(emptyMap<String, Any>(), stream.obj("tlsSettings"))
        assertFalse("tcpSettings" in stream)
        assertFalse("finalmask" in stream)
    }

    @Test
    fun kcpHeaderBecomesALegacyMaskBeforeTheTypedOnes() {
        val udp = proxy(SAMPLES.getValue("vless-kcp-finalmask")).obj("streamSettings").obj("finalmask")["udp"]!!.jsonArray
        assertEquals(listOf("mkcp-legacy", "noise"), udp.map { it.jsonObject.str("type") })
        assertEquals("wechat", udp[0].jsonObject.obj("settings").str("header"))
    }

    @Test
    fun hysteriaObfsAndPortHoppingAreUdpMasks() {
        val stream = proxy(
            ManualServer(
                protocol = ManualServer.HYSTERIA, address = "203.0.113.17", secret = "secret", sni = "example.com",
                obfsPassword = "obfs", hopPorts = "20000-50000, 443", hopInterval = "25-35", udpIdleTimeout = "60",
            ),
        ).obj("streamSettings")
        assertEquals("60", stream.obj("hysteriaSettings").str("udpIdleTimeout"))
        val udp = stream.obj("finalmask")["udp"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("salamander", "udphop"), udp.map { it.str("type") })
        assertEquals("obfs", udp[0].obj("settings").str("password"))
        val hop = udp[1].obj("settings")
        assertEquals("20000-50000,443", hop.str("remotePorts"))
        assertEquals("25-35", hop.str("interval"))
        assertEquals("intervalRemote", hop.str("mode"))
        try {
            proxy(ManualServer(protocol = ManualServer.HYSTERIA, address = "a.example", secret = "s", udpIdleTimeout = "1"))
            fail("an idle timeout under 2 s passed")
        } catch (e: ManualServer.InvalidException) {
            assertEquals(ManualServer.Problem.NUMBER, e.problem)
        }
    }

    @Test
    fun hysteriaIsQuicWithTls() {
        val outbound = proxy(SAMPLES.getValue("hysteria"))
        val stream = outbound.obj("streamSettings")
        assertEquals("hysteria", stream.str("network"))
        assertEquals("tls", stream.str("security"))
        assertEquals("secret", stream.obj("hysteriaSettings").str("auth"))
        assertEquals("[\"h3\"]", stream.obj("tlsSettings")["alpn"].toString())
    }

    @Test
    fun wireGuardEndpointAndReserved() {
        val settings = proxy(SAMPLES.getValue("wireguard").copy(address = "2001:db8::1")).obj("settings")
        val peer = settings["peers"]!!.jsonArray[0].jsonObject
        assertEquals("[2001:db8::1]:51820", peer.str("endpoint"))
        assertEquals("[1,2,3]", settings["reserved"].toString())
    }

    @Test
    fun customOutboundGetsTheProxyTag() {
        val server = ManualServer(protocol = ManualServer.CUSTOM, customJson = """{"protocol":"freedom"}""")
        assertEquals("proxy", proxy(server).str("tag"))
    }

    @Test
    fun problemsAreReported() {
        fun problem(server: ManualServer) = try {
            server.toConfig()
            null
        } catch (e: ManualServer.InvalidException) {
            e.problem
        }
        assertEquals(ManualServer.Problem.ADDRESS, problem(ManualServer()))
        assertEquals(ManualServer.Problem.PORT, problem(ManualServer(address = "a.b", port = "70000")))
        assertEquals(ManualServer.Problem.SECRET, problem(ManualServer(address = "a.b")))
        assertEquals(ManualServer.Problem.NUMBER, problem(ManualServer(address = "a.b", secret = "x", network = "kcp", kcpMtu = "big")))
        assertEquals(ManualServer.Problem.JSON, problem(ManualServer(address = "a.b", secret = "x", finalMask = "{")))
        assertEquals(ManualServer.Problem.KEYS, problem(ManualServer(protocol = ManualServer.WIREGUARD, address = "a.b")))
    }

    @Test
    fun storedAsAJsonProfile() {
        val server = SubscriptionParser.parse(SAMPLES.getValue("vless-reality").toConfig()).single() as ImportedServer.XrayJson
        assertEquals("Manual REALITY", server.name)
        assertEquals("203.0.113.10", server.address)
        assertEquals(443, server.port)
        assertEquals("VLESS / TCP / REALITY", server.transport)
    }

    /**
     * Writes the samples, as the tunnel would run them, to native/libcore/testdata so the
     * Go tests load them in real Xray. Run with LIMCORE_WRITE_FIXTURES=true in the environment.
     */
    @Test
    fun writeFixtures() {
        if (System.getenv("LIMCORE_WRITE_FIXTURES") != "true") return
        val dir = File("../native/libcore/testdata")
        assertTrue(dir.isDirectory)
        SAMPLES.forEach { (name, server) ->
            val adapted = XrayConfigBuilder.adaptJson(server.toConfig())
            File(dir, "manual-$name.json").writeText(adapted)
        }
    }

    companion object {
        private const val UUID = "d3c5e4a1-7b2f-4c1e-9a8d-6f0b2e3c4d5a"
        private const val REALITY_KEY = "HvsJhfQhf8vzj6KzGfXA93IzU979KlyBBoZqBvLqk_c"

        val SAMPLES = mapOf(
            "vless-reality" to ManualServer(
                name = "Manual REALITY", address = "203.0.113.10", secret = UUID, flow = "xtls-rprx-vision",
                security = "reality", sni = "www.microsoft.com", publicKey = REALITY_KEY, shortId = "6ba85179e30d4fc2",
            ),
            "vless-kcp-finalmask" to ManualServer(
                address = "203.0.113.11", port = "8443", secret = UUID, network = "kcp", kcpMtu = "1350", kcpTti = "20",
                kcpCwndMultiplier = "2", kcpMaxSendingWindow = "2700", security = "tls", sni = "example.com",
                headerType = "wechat", finalMask = """{"udp":[{"type":"noise","settings":{"noise":[{"rand":"10-20","delay":"10-16"}]}}]}""",
            ),
            "vmess-ws-tls" to ManualServer(
                protocol = ManualServer.VMESS, address = "203.0.113.12", secret = UUID, encryption = "aes-128-gcm",
                network = "ws", host = "cdn.example.com", path = "/ws", security = "tls", sni = "cdn.example.com",
                fingerprint = "firefox", alpn = "h2,http/1.1", pinnedPeerCertSha256 = "",
            ),
            "trojan-grpc" to ManualServer(
                protocol = ManualServer.TROJAN, address = "203.0.113.13", secret = "pass", network = "grpc",
                serviceName = "grpc", multiMode = true, security = "tls", sni = "example.com",
            ),
            "shadowsocks-tcp-http" to ManualServer(
                protocol = ManualServer.SHADOWSOCKS, address = "203.0.113.14", port = "8388",
                encryption = "chacha20-ietf-poly1305", secret = "pass", headerType = "http", host = "example.com", path = "/",
            ),
            "socks-xhttp" to ManualServer(
                protocol = ManualServer.SOCKS, address = "203.0.113.15", port = "1080", user = "u", secret = "p",
                network = "xhttp", path = "/x", xhttpMode = "packet-up", security = "tls", sni = "example.com",
            ),
            "wireguard" to ManualServer(
                protocol = ManualServer.WIREGUARD, address = "203.0.113.16", port = "51820",
                secretKey = "QOEsZdEJw2h+Y2u5Qc/poYf+xGlbhg3rrgcdP9IZS9g=",
                peerPublicKey = "ZCYnyTNzkylF3ToREpTbzV3OJYrN8oYzRuVs9GOXDtw=", reserved = "1, 2, 3",
            ),
            "amneziawg" to ManualServer(
                protocol = ManualServer.AMNEZIAWG, address = "203.0.113.16", port = "51820",
                secretKey = "QOEsZdEJw2h+Y2u5Qc/poYf+xGlbhg3rrgcdP9IZS9g=",
                peerPublicKey = "ZCYnyTNzkylF3ToREpTbzV3OJYrN8oYzRuVs9GOXDtw=",
                wgMtu = "1280", wgKeepAlive = "25",
                wgAmnezia = "Jc = 4\nJmin = 15\nJmax = 80\nS1 = 24\nS2 = 30\nS3 = 40\nS4 = 50\n" +
                    "H1 = 3000000000-3000000010\nH2 = 125\nH3 = 675\nH4 = 900\nI1 = <b 0x1234><r 20>",
            ),
            "hysteria" to ManualServer(
                protocol = ManualServer.HYSTERIA, address = "203.0.113.17", secret = "secret", sni = "example.com",
            ),
        )
    }

    @Test
    fun samplesBuild() {
        SAMPLES.forEach { (name, server) ->
            try {
                server.toConfig()
            } catch (e: Exception) {
                fail("$name: $e")
            }
        }
    }

    @Test
    fun shadowsocksUdpOverTcp() {
        val base = ManualServer(protocol = ManualServer.SHADOWSOCKS, address = "1.2.3.4", port = "8388", secret = "pw")
        assertFalse(base.toConfig().contains("\"uot\""))
        assertTrue(base.copy(uot = true).toConfig().contains("\"uot\":true"))
    }
}
