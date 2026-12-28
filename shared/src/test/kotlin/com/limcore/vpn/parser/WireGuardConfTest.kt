package com.limcore.vpn.parser

import com.limcore.vpn.data.FragmentSettings
import com.limcore.vpn.data.MuxSettings
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.RoutingProfile
import com.limcore.vpn.xray.ConfigTweaks
import com.limcore.vpn.xray.ManualServer
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class WireGuardConfTest {
    private fun key(value: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { value.toByte() })
    private val secret = key(251)
    private val pub = key(2)
    private val psk = key(3)
    private val conf = """
        # Client config
        [Interface]
        PrivateKey = $secret
        Address = 10.1.1.2/32, fd00::2/128
        Address = 10.1.2.2/32
        DNS = 10.1.1.1, fd00::1, corp.lan, 999.0.0.1, 010.1.2.3
        MTU = 1280
        Jc = 4
        Jmin = 15
        Jmax = 150 # comment
        S1 = 24
        S2 = 30
        S3 = 40
        S4 = 50
        H1 = 4294967294-4294967295
        H2 = 2500000000
        H3 = 675
        H4 = 900
        I1 = <b 0x1234><r 20>
        I5 = <r 10>
        HeaderProtectionKey = $psk
        ContentPaddingAddition = 1-15
        RekeyAfterTime = 120
        RekeyTimeout = 5
        RejectAfterTime = 180
        KeepaliveTimeout = 10
        MaxHandshakeAttempts = 2-3
        RandomTrailers = on
        DisableCookies = false
        PostUp = ignored_command
        [Peer]
        PublicKey = $pub
        PresharedKey = $psk
        AllowedIPs = 10.0.0.0/8
        AllowedIPs = fd00::/8
        Endpoint = [2001:db8::1]:51820
        PersistentKeepalive = 25-35 ; comment
    """.trimIndent()

    private fun proxy(config: String) = Json.parseToJsonElement(config).jsonObject["outbounds"]!!.jsonArray.first().jsonObject
    private fun settings(config: String) = proxy(config)["settings"]!!.jsonObject
    private fun peers(config: String) = settings(config)["peers"]!!.jsonArray.map { it.jsonObject }
    private fun amnezia(config: String) = settings(config)["amnezia"]!!.jsonObject

    @Test
    fun fileAndBase64PreserveInterfacePeerAndOptions() {
        val content = "\uFEFF" + conf.replace("\n", "\r\n")
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(content.toByteArray())
        val profile = SubscriptionParser.parse(content).single() as ImportedServer.XrayJson
        assertEquals(profile, SubscriptionParser.parse(encoded).single())
        assertEquals("2001:db8::1", profile.address)
        assertEquals(51820, profile.port)
        assertEquals("AMNEZIAWG / UDP", profile.transport)
        assertFalse("ignored_command" in profile.json)
        assertEquals(JsonPrimitive("wireguard"), proxy(profile.json)["protocol"])
        assertFalse("streamSettings" in proxy(profile.json))
        val cfg = settings(profile.json)
        assertEquals(JsonPrimitive(secret), cfg["secretKey"])
        assertEquals(JsonPrimitive(true), cfg["noKernelTun"])
        assertEquals(JsonPrimitive(1280), cfg["mtu"])
        assertEquals("""["10.1.1.2/32","fd00::2/128","10.1.2.2/32"]""", cfg["address"].toString())
        assertEquals("""["10.1.1.1","fd00::1"]""", cfg["remoteDNS"].toString())
        val peer = peers(profile.json).single()
        assertEquals(JsonPrimitive("[2001:db8::1]:51820"), peer["endpoint"])
        assertEquals(JsonPrimitive(pub), peer["publicKey"])
        assertEquals(JsonPrimitive(psk), peer["preSharedKey"])
        assertEquals(JsonPrimitive(25), peer["keepAlive"])
        assertEquals("""["10.0.0.0/8","fd00::/8"]""", peer["allowedIPs"].toString())
        val expected = Json.parseToJsonElement("""
            {"jc":4,"jmin":15,"jmax":150,"s1":24,"s2":30,"s3":40,"s4":50,
             "h1":"4294967294-4294967295","h2":"2500000000","h3":"675","h4":"900",
             "i1":"<b 0x1234><r 20>","i5":"<r 10>","header_protection_key":"$psk",
             "content_padding_addition":"1-15","rekey_after_time":"120","rekey_timeout":"5",
             "reject_after_time":"180","keepalive_timeout":"10","max_handshake_attempts":"2-3",
             "random_trailers":true,"disable_cookies":false}
        """.trimIndent())
        assertEquals(expected, amnezia(profile.json))
    }

    @Test
    fun allPeersAreKeptAndValidated() {
        val next = key(4)
        val second = "\n[peer]\nPublicKey=$next\nEndpoint=second.test:53\nAllowedIPs=192.0.2.4\nPersistentKeepalive=off"
        val cfg = WireGuardConf.parse(conf + second)!!
        assertEquals(2, peers(cfg).size)
        val peer = peers(cfg)[1]
        assertEquals(JsonPrimitive("second.test:53"), peer["endpoint"])
        assertEquals(JsonPrimitive(0), peer["keepAlive"])
        assertEquals("""["192.0.2.4/32"]""", peer["allowedIPs"].toString())
        assertFalse("preSharedKey" in peer)
        assertNull(WireGuardConf.parse(conf + second.replace("second.test:53", "bad")))
        assertNull(WireGuardConf.parse(conf + "\n[Peer]"))
    }

    @Test
    fun plainWireGuardAndSmallAwgConfigsStayDistinct() {
        val wg = conf.substringBefore("Jc =") + "[Peer]" + conf.substringAfter("[Peer]")
        val simple = SubscriptionParser.parse(wg).single() as ImportedServer.XrayJson
        assertEquals("WIREGUARD / UDP", simple.transport)
        assertFalse("amnezia" in settings(simple.json))
        assertFalse("noKernelTun" in settings(simple.json))
        val awg = wg.replace("[Peer]", "S2 = 5\n[Peer]")
        assertEquals(JsonPrimitive(5), amnezia(WireGuardConf.parse(awg)!!)["s2"])
        assertNull(WireGuardConf.parse(wg, forceAmnezia = true))
    }

    @Test
    fun normalizedHeaderKeysAndReservedBytes() {
        val urlKey = secret.trimEnd('=').replace('+', '-').replace('/', '_')
        val file = conf.replace("HeaderProtectionKey = $psk", "header_protection_key = $urlKey")
        val cfg = WireGuardConf.parse(file.replace("MTU =", "Reserved = AAAA\nMTU ="))!!
        assertEquals(JsonPrimitive(secret), amnezia(cfg)["header_protection_key"])
        assertFalse("reserved" in settings(cfg))
        assertNull(WireGuardConf.parse(conf.replace("MTU =", "Reserved = 1,2,3\nMTU =")))
        assertNull(WireGuardConf.parse(conf.replace(psk, key(0))))
    }

    @Test
    fun aliasesAndMixedSubscription() {
        val link = "$secret@[2001:db8::1]:443?public_key=$pub&pre_shared_key=$psk&address=10.10.0.2%2F32" +
            "&jc=3&JMIN=30&jmax=60&H1=3170000000-3170000010&I2=%3Cr%2010%3E&random_trailers=yes" +
            "&persistent_keepalive=20&allowed_ips=10.0.0.0%2F8&reserved=0,0,0&dns=10.10.0.1#My%20AWG"
        val links = listOf("awg", "amneziawg", "WG", "WireGuard").map { "$it://$link" }
        val servers = SubscriptionParser.parse((links + "socks://s.test:1080#S").joinToString("\n"))
        assertEquals(5, servers.size)
        assertEquals("S", servers.last().name)
        val awg = servers.dropLast(1).distinct().single() as ImportedServer.XrayJson
        assertEquals("My AWG", awg.name)
        assertEquals("AMNEZIAWG / UDP", awg.transport)
        assertEquals(JsonPrimitive(secret), settings(awg.json)["secretKey"])
        assertEquals(JsonPrimitive(20), peers(awg.json).single()["keepAlive"])
        assertEquals(JsonPrimitive(psk), peers(awg.json).single()["preSharedKey"])
        assertEquals("""["10.0.0.0/8"]""", peers(awg.json).single()["allowedIPs"].toString())
        assertEquals(JsonPrimitive(true), amnezia(awg.json)["random_trailers"])
        assertEquals(JsonPrimitive("<r 10>"), amnezia(awg.json)["i2"])
        assertFalse("reserved" in settings(awg.json))
    }

    @Test
    fun invalidParametersDoNotFallBackToWireGuard() {
        for ((key, replacement) in mapOf(
            "Jc = 4" to "Jc = 129", "Jmin = 15" to "Jmin = 160", "Jmax = 150" to "Jmax = 1501",
            "S1 = 24" to "S1 = 1", "S2 = 30" to "S2 = -1", "S3 = 40" to "S3 = 1501",
            "S4 = 50" to "S4 = 681", "H1 = 4294967294-4294967295" to "H1 = 2500000000-2500000001",
            "ContentPaddingAddition = 1-15" to "ContentPaddingAddition = 1-1501",
            "H2 = 2500000000" to "H2 = 4294967296", "H3 = 675" to "H3 = 12-10", "H4 = 900" to "H4 = text",
            "I1 = " to "I1 = \u0000", "RandomTrailers = on" to "RandomTrailers = invalid",
            "HeaderProtectionKey = " to "HeaderProtectionKey = broken", "PersistentKeepalive = 25-35" to "PersistentKeepalive = 65536",
            "PrivateKey = " to "PrivateKey = bad", "PublicKey = " to "PublicKey = bad", "PresharedKey = " to "PresharedKey = bad",
            "MTU = 1280" to "MTU = 2000", "10.1.1.2/32" to "300.1.1.1/32", "10.0.0.0/8" to "10.0.0.0/33",
            "[2001:db8::1]:51820" to "host.test:0", "[Interface]" to "[Other]",
        )) assertNull(key.substringBefore('='), WireGuardConf.parse(conf.replace(key, replacement)))
        assertNull(WireGuardConf.parse(conf + "\n" + "#".repeat(65536)))
        val base = "awg://$secret@vpn.test:443?publickey=$pub"
        for (suffix in listOf("", "&Jc=oops", "&jc=2&reserved=1,2,3", "&i1=abc%0Ah1=12", "&H1=99-0")) {
            assertTrue(suffix, SubscriptionParser.parse(base + suffix).isEmpty())
        }
    }

    @Test
    fun manualAwgUsesUdpPingAndProxyRulesWithoutMuxOrFragmentation() {
        val server = ManualServer(
            protocol = ManualServer.AMNEZIAWG, address = "edge.test", port = "5000",
            secretKey = secret, peerPublicKey = pub, wgKeepAlive = "25", wgAmnezia = "Jc=2\nJmin=12\nJmax=80",
        )
        val profile = Profile("id", "AWG", xrayJson = server.toConfig())
        assertEquals(XrayConfigBuilder.PingTarget("edge.test", 5000, true), XrayConfigBuilder.pingTarget(profile))
        val tweaks = ConfigTweaks(
            routing = RoutingProfile(name = "split", globalProxy = false, proxyDomains = listOf("domain:example.org")),
            fragment = FragmentSettings(enabled = true), mux = MuxSettings(enabled = true),
        )
        val config = XrayConfigBuilder.applyTweaks(XrayConfigBuilder.build(profile), tweaks)
        assertEquals(proxy(server.toConfig()), proxy(config))
        fun rules(json: String) = Json.parseToJsonElement(json).jsonObject["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertEquals(JsonPrimitive("proxy"), rules(config).single { "domain" in it }["outboundTag"])
        assertEquals(JsonPrimitive("proxy"), rules(XrayConfigBuilder.buildForDelayTest(profile)).last()["outboundTag"])
        for (option in listOf("", "Bad = 1", "Jc = -1", "Jc = 1\nJc = 2")) {
            val error = assertThrows(ManualServer.InvalidException::class.java) { server.copy(wgAmnezia = option).toConfig() }
            assertEquals(ManualServer.Problem.AMNEZIA, error.problem)
        }
    }
}
