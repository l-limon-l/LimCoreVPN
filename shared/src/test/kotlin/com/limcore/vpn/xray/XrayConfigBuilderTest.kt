package com.limcore.vpn.xray

import com.limcore.vpn.parser.ShareLinkParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class XrayConfigBuilderTest {

    @Test
    fun `IPv4 policy marks a runtime copy without changing the subscription`() {
        val original = """{"dns":{"queryStrategy":"UseIP"},"outbounds":[]}"""
        val runtime = parse(XrayConfigBuilder.ipv4Only(original))
        assertEquals("true", runtime["limcoreIPv4Only"]!!.jsonPrimitive.content)
        assertEquals(parse(original)["dns"], runtime["dns"])
        assertTrue("limcoreIPv4Only" !in parse(original))
    }

    private fun parse(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test
    fun `pinned certificate goes into tls settings and replaces allowInsecure`() {
        val link = "vless://uuid@199.232.78.160:443?security=tls&type=ws&sni=firefox.com&allowInsecure=1" +
            "&pcs=CD6E838B9BFE31CAB8B3D5C858B0D6223FE84ECE236C1FDB281BE93C302E1E6E&vcn=edge.example.com#P"
        val config = parse(XrayConfigBuilder.fromOutbound(ShareLinkParser.parse(link)!!.outbound))
        val tls = config["outbounds"]!!.jsonArray.first().jsonObject["streamSettings"]!!.jsonObject["tlsSettings"]!!.jsonObject
        assertEquals("CD6E838B9BFE31CAB8B3D5C858B0D6223FE84ECE236C1FDB281BE93C302E1E6E", tls["pinnedPeerCertSha256"]!!.jsonPrimitive.content)
        assertEquals("edge.example.com", tls["verifyPeerCertByName"]!!.jsonPrimitive.content)
        assertEquals("firefox.com", tls["serverName"]!!.jsonPrimitive.content)
        // This Xray rejects the whole config when allowInsecure is set.
        assertTrue("allowInsecure" !in tls)
    }

    @Test
    fun `builds reality outbound behind tun inbound`() {
        val link = "vless://uuid@r.example.com:443?security=reality&sni=www.microsoft.com&fp=chrome" +
            "&pbk=KEY&sid=abcd&flow=xtls-rprx-vision&type=tcp#R"
        val config = parse(XrayConfigBuilder.fromOutbound(ShareLinkParser.parse(link)!!.outbound))

        val inbound = config["inbounds"]!!.jsonArray.single().jsonObject
        assertEquals("tun", inbound["protocol"]!!.jsonPrimitive.content)
        assertEquals(XrayConfigBuilder.TUN_TAG, inbound["tag"]!!.jsonPrimitive.content)

        val proxy = config["outbounds"]!!.jsonArray.first().jsonObject
        assertEquals("proxy", proxy["tag"]!!.jsonPrimitive.content)
        val user = proxy["settings"]!!.jsonObject["vnext"]!!.jsonArray[0].jsonObject["users"]!!.jsonArray[0].jsonObject
        assertEquals("xtls-rprx-vision", user["flow"]!!.jsonPrimitive.content)
        val reality = proxy["streamSettings"]!!.jsonObject["realitySettings"]!!.jsonObject
        assertEquals("KEY", reality["publicKey"]!!.jsonPrimitive.content)
        assertEquals("www.microsoft.com", reality["serverName"]!!.jsonPrimitive.content)
    }

    @Test
    fun `adapts subscription json config`() {
        val original = """
            {"remarks": "⚡ Автовыбор",
             "inbounds": [
               {"tag": "socks", "protocol": "socks", "port": 10808, "settings": {"userLevel": 8},
                "sniffing": {"enabled": true, "destOverride": ["http", "tls"], "routeOnly": false}},
               {"tag": "http", "protocol": "http", "port": 10809}],
             "outbounds": [{"tag": "proxy-1", "protocol": "freedom"}, {"tag": "proxy-2", "protocol": "freedom"}],
             "observatory": {"subjectSelector": ["proxy-"]},
             "policy": {"levels": {"8": {"handshake": 4}}, "system": {"statsOutboundUplink": true}},
             "routing": {
               "balancers": [{"tag": "auto", "selector": ["proxy-"], "strategy": {"type": "leastPing"}}],
               "rules": [
                 {"inboundTag": ["socks", "http"], "balancerTag": "auto"},
                 {"inboundTag": ["api"], "outboundTag": "api"},
                 {"ip": ["geoip:private"], "outboundTag": "direct"}]}}
        """.trimIndent()
        val config = parse(XrayConfigBuilder.adaptJson(original))

        val inbound = config["inbounds"]!!.jsonArray.single().jsonObject
        assertEquals("tun", inbound["protocol"]!!.jsonPrimitive.content)
        assertEquals("false", inbound["sniffing"]!!.jsonObject["routeOnly"]!!.jsonPrimitive.content)
        assertEquals("8", inbound["settings"]!!.jsonObject["userLevel"]!!.jsonPrimitive.content)
        assertTrue("remarks" !in config)
        assertTrue("observatory" in config)

        val rules = config["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("tun-in"), rules[0]["inboundTag"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("api"), rules[1]["inboundTag"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(1, config["routing"]!!.jsonObject["balancers"]!!.jsonArray.size)

        val policy = config["policy"]!!.jsonObject
        assertTrue("levels" in policy)
        assertEquals("true", policy["system"]!!.jsonObject["statsInboundUplink"]!!.jsonPrimitive.content)
        assertEquals("true", policy["system"]!!.jsonObject["statsOutboundUplink"]!!.jsonPrimitive.content)
    }

    @Test
    fun `delay test config has no inbounds`() {
        val profile = com.limcore.vpn.data.Profile(
            "id", "n",
            xrayJson = """{"inbounds": [{"protocol": "socks"}], "outbounds": [], "burstObservatory": {}}""",
        )
        val config = parse(XrayConfigBuilder.buildForDelayTest(profile))
        assertEquals(0, config["inbounds"]!!.jsonArray.size)
    }

    @Test
    fun `socks inbound for hev requires the generated credentials`() {
        val original = """{"inbounds": [{"tag": "socks", "protocol": "socks", "port": 10808, "settings": {"userLevel": 8}}],
            "outbounds": [{"protocol": "freedom"}], "routing": {"rules": [{"inboundTag": ["socks"], "outboundTag": "direct"}]}}"""
        val config = parse(XrayConfigBuilder.adaptJson(original, LocalInbound.Socks(40123, "user", "secret")))
        val inbound = config["inbounds"]!!.jsonArray.single().jsonObject
        assertEquals("socks", inbound["protocol"]!!.jsonPrimitive.content)
        assertEquals("tun-in", inbound["tag"]!!.jsonPrimitive.content)
        assertEquals("127.0.0.1", inbound["listen"]!!.jsonPrimitive.content)
        assertEquals("40123", inbound["port"]!!.jsonPrimitive.content)
        val settings = inbound["settings"]!!.jsonObject
        assertEquals("password", settings["auth"]!!.jsonPrimitive.content)
        assertEquals("secret", settings["accounts"]!!.jsonArray[0].jsonObject["pass"]!!.jsonPrimitive.content)
        assertEquals("8", settings["userLevel"]!!.jsonPrimitive.content)
        val rule = config["routing"]!!.jsonObject["rules"]!!.jsonArray[0].jsonObject
        assertEquals(listOf("tun-in"), rule["inboundTag"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `fragmentation routes proxy outbounds through the fragment outbound`() {
        val link = "vless://uuid@r.example.com:443?security=reality&sni=a.com&pbk=K&sid=1&flow=xtls-rprx-vision&type=tcp#R"
        val base = XrayConfigBuilder.fromOutbound(ShareLinkParser.parse(link)!!.outbound)
        val tweaked = parse(
            XrayConfigBuilder.applyTweaks(
                base,
                ConfigTweaks(fragment = com.limcore.vpn.data.FragmentSettings(enabled = true, noises = true), mux = com.limcore.vpn.data.MuxSettings(enabled = true)),
            ),
        )
        val outbounds = tweaked["outbounds"]!!.jsonArray.map { it.jsonObject }
        val proxy = outbounds.first { it["tag"]!!.jsonPrimitive.content == "proxy" }
        assertEquals(
            "fragment",
            proxy["streamSettings"]!!.jsonObject["sockopt"]!!.jsonObject["dialerProxy"]!!.jsonPrimitive.content,
        )
        // Vision can't be multiplexed.
        assertTrue("mux" !in proxy)
        val fragment = outbounds.single { it["tag"]!!.jsonPrimitive.content == "fragment" }
        assertEquals("tlshello", fragment["settings"]!!.jsonObject["fragment"]!!.jsonObject["packets"]!!.jsonPrimitive.content)
        assertEquals(1, fragment["settings"]!!.jsonObject["noises"]!!.jsonArray.size)
        // direct/freedom outbounds are left alone.
        assertTrue(outbounds.first { it["tag"]!!.jsonPrimitive.content == "direct" }["streamSettings"] == null)
    }

    @Test
    fun `mux is added where compatible and tweaks off change nothing`() {
        val link = "vless://uuid@g.example.com:443?security=tls&type=grpc&serviceName=s#G"
        val base = XrayConfigBuilder.fromOutbound(ShareLinkParser.parse(link)!!.outbound)
        assertEquals(base, XrayConfigBuilder.applyTweaks(base, ConfigTweaks()))
        val proxy = parse(XrayConfigBuilder.applyTweaks(base, ConfigTweaks(mux = com.limcore.vpn.data.MuxSettings(enabled = true))))["outbounds"]!!.jsonArray[0].jsonObject
        assertEquals("true", proxy["mux"]!!.jsonObject["enabled"]!!.jsonPrimitive.content)
    }

    @Test
    fun `balancer delay tests target each member directly`() {
        val json = """
            {"outbounds": [{"tag": "proxy", "protocol": "vless"}, {"tag": "proxy-2", "protocol": "vless"},
                           {"tag": "wl", "protocol": "vless"}, {"tag": "direct", "protocol": "freedom"}],
             "burstObservatory": {"subjectSelector": ["proxy", "wl"]},
             "routing": {"balancers": [{"tag": "auto", "selector": ["proxy", "wl"], "strategy": {"type": "leastLoad"}}],
               "rules": [{"ip": ["10.0.0.0/8"], "outboundTag": "direct"}, {"network": "tcp,udp", "balancerTag": "auto"}]}}
        """.trimIndent()
        val profile = com.limcore.vpn.data.Profile("id", "Auto", xrayJson = json)
        assertEquals(listOf("proxy", "proxy-2", "wl"), XrayConfigBuilder.balancerMembers(profile))

        val config = parse(XrayConfigBuilder.buildForDelayTest(profile, "proxy-2"))
        assertTrue("burstObservatory" !in config)
        assertTrue("dns" !in config)
        val routing = config["routing"]!!.jsonObject
        assertTrue("balancers" !in routing)
        val rules = routing["rules"]!!.jsonArray.map { it.jsonObject }
        // Everything goes straight to the member under test.
        assertEquals(1, rules.size)
        assertEquals("proxy-2", rules[0]["outboundTag"]!!.jsonPrimitive.content)
        assertEquals(4, config["outbounds"]!!.jsonArray.size)
    }

    @Test
    fun `delay tests keep where loopback traffic goes`() {
        val json = """
            {"inbounds": [{"tag": "socks", "protocol": "socks"}],
             "outbounds": [{"tag": "fragment20", "protocol": "vless"},
                           {"tag": "fragment20-legacy-chain", "protocol": "loopback", "settings": {"inboundTag": "legacy-in"}},
                           {"tag": "wl", "protocol": "vless"}],
             "routing": {"balancers": [{"tag": "auto", "selector": ["fragment20"]}, {"tag": "legacy", "selector": ["wl"]}],
               "rules": [{"inboundTag": ["legacy-in"], "domain": ["geosite:x"], "outboundTag": "fragment20"},
                         {"inboundTag": ["legacy-in"], "balancerTag": "legacy"}, {"inboundTag": ["socks"], "balancerTag": "auto"},
                         {"network": "tcp,udp", "outboundTag": "fragment20-legacy-chain"}]}}
        """.trimIndent()
        val profile = com.limcore.vpn.data.Profile("id", "Auto", xrayJson = json)
        val rules = parse(XrayConfigBuilder.buildForDelayTest(profile, "fragment20-legacy-chain"))["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("wl", "fragment20", "fragment20-legacy-chain"), rules.map { it["outboundTag"]!!.jsonPrimitive.content })
        assertTrue(rules.none { "balancerTag" in it })
        for (rule in rules.take(2)) assertEquals(listOf("legacy-in"), rule["inboundTag"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertTrue("inboundTag" !in rules[2])
    }

    @Test
    fun `rules keep a loopback tag that an inbound had too`() {
        val config = parse(
            XrayConfigBuilder.adaptJson(
                """{"inbounds": [{"tag": "chain", "protocol": "socks"}],
                "outbounds": [{"tag": "loop", "protocol": "loopback", "settings": {"inboundTag": "chain"}}, {"tag": "proxy", "protocol": "vless"}],
                "routing": {"rules": [{"inboundTag": ["chain"], "outboundTag": "proxy"}, {"network": "tcp", "outboundTag": "loop"}]}}""",
            ),
        )
        val rule = config["routing"]!!.jsonObject["rules"]!!.jsonArray[0].jsonObject
        assertEquals(listOf("chain", "tun-in"), rule["inboundTag"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `local proxy adds socks and http inbounds that follow tun rules`() {
        val original = """{"inbounds": [{"tag": "socks", "protocol": "socks", "port": 10808}],
            "outbounds": [{"tag": "proxy", "protocol": "freedom"}],
            "routing": {"rules": [{"inboundTag": ["socks"], "outboundTag": "proxy"}]}}"""
        val adapted = XrayConfigBuilder.adaptJson(original)
        val config = parse(
            XrayConfigBuilder.applyTweaks(
                adapted,
                ConfigTweaks(
                    localProxy = LocalProxy(ProxyInbound(10808, "u", "p"), ProxyInbound(10809, "u", "p"), allowLan = true),
                ),
            ),
        )
        val inbounds = config["inbounds"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("tun-in", "local-socks", "local-http"), inbounds.map { it["tag"]!!.jsonPrimitive.content })
        val socks = inbounds[1]
        assertEquals("0.0.0.0", socks["listen"]!!.jsonPrimitive.content)
        assertEquals("password", socks["settings"]!!.jsonObject["auth"]!!.jsonPrimitive.content)
        val rule = config["routing"]!!.jsonObject["rules"]!!.jsonArray[0].jsonObject
        assertEquals(
            listOf("tun-in", "local-socks", "local-http"),
            rule["inboundTag"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun `editor shows a link server as a standalone config that adapts back to the tunnel`() {
        val link = "vless://uuid@r.example.com:443?security=reality&sni=www.microsoft.com&fp=chrome" +
            "&pbk=KEY&sid=abcd&flow=xtls-rprx-vision&type=tcp#R"
        val profile = com.limcore.vpn.data.Profile(id = "p", name = "Edited", outbound = ShareLinkParser.parse(link)!!.outbound)
        val editable = XrayConfigBuilder.editableJson(profile)
        assertTrue(editable.contains("\n  \"remarks\": \"Edited\""))
        val config = parse(editable)
        val inbounds = config["inbounds"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("socks", "http"), inbounds.map { it["tag"]!!.jsonPrimitive.content })
        assertEquals(XrayConfigBuilder.EDITOR_SOCKS_PORT, inbounds[0]["port"]!!.jsonPrimitive.content.toInt())

        // Saved as JSON, the server runs through the tunnel like any subscription config.
        val server = com.limcore.vpn.parser.SubscriptionParser.parse(editable).single()
            as com.limcore.vpn.parser.ImportedServer.XrayJson
        assertEquals("r.example.com", server.address)
        val adapted = parse(XrayConfigBuilder.adaptJson(server.json))
        assertEquals(XrayConfigBuilder.TUN_TAG, adapted["inbounds"]!!.jsonArray.single().jsonObject["tag"]!!.jsonPrimitive.content)
        val dnsRule = adapted["routing"]!!.jsonObject["rules"]!!.jsonArray.first().jsonObject
        assertEquals(listOf(XrayConfigBuilder.TUN_TAG), dnsRule["inboundTag"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `editor keeps a json profile as it is, pretty-printed`() {
        val json = """{"remarks":"A","outbounds":[{"protocol":"freedom","tag":"direct"}]}"""
        val profile = com.limcore.vpn.data.Profile(id = "p", name = "A", xrayJson = json)
        val editable = XrayConfigBuilder.editableJson(profile)
        assertEquals(parse(json), parse(editable))
        assertTrue(editable.lines().size > 3)
    }

    @Test
    fun `renaming a JSON profile survives copy and QR reimport without changing the source`() {
        val original = """{"remarks":"A","outbounds":[{"protocol":"freedom","tag":"direct"}],"unknown":42}"""
        val name = "Стокгольм №2 🇸🇪"
        val profile = com.limcore.vpn.data.Profile(id = "p", name = name, xrayJson = original)
        val compact = XrayConfigBuilder.shareJson(profile)
        assertFalse(compact.contains('\n'))
        assertEquals(parse(compact), parse(XrayConfigBuilder.editableJson(profile)))
        assertEquals("42", parse(compact)["unknown"]!!.jsonPrimitive.content)
        assertEquals(name, com.limcore.vpn.parser.SubscriptionParser.parse(compact).single().name)
        assertEquals(original, profile.xrayJson)
    }

    @Test
    fun `http inbound alone gets its own authorization`() {
        val adapted = XrayConfigBuilder.fromOutbound(ShareLinkParser.parse("trojan://p@t.example.com:443#T")!!.outbound)
        val config = parse(
            XrayConfigBuilder.applyTweaks(adapted, ConfigTweaks(localProxy = LocalProxy(null, ProxyInbound(8080), allowLan = false))),
        )
        val inbounds = config["inbounds"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("tun-in", "local-http"), inbounds.map { it["tag"]!!.jsonPrimitive.content })
        assertEquals("127.0.0.1", inbounds[1]["listen"]!!.jsonPrimitive.content)
        assertTrue("accounts" !in inbounds[1]["settings"]!!.jsonObject)
    }

    @Test
    fun `credentials are taken from the json config's own inbound`() {
        val json = """{"inbounds":[{"protocol":"http","port":1},{"protocol":"socks","settings":{"auth":"password",
            "accounts":[{"user":"a","pass":"b"}]}}],"outbounds":[]}"""
        assertEquals("a" to "b", XrayConfigBuilder.jsonInboundAccount(json, "socks"))
        assertEquals(null, XrayConfigBuilder.jsonInboundAccount(json, "http"))
    }

    @Test
    fun `proxy-only mode listens on the socks port with optional auth`() {
        val outbound = ShareLinkParser.parse("trojan://p@t.example.com:443#T")!!.outbound
        val open = parse(XrayConfigBuilder.fromOutbound(outbound, LocalInbound.Proxy(10808, allowLan = false)))
            .getValue("inbounds").jsonArray.single().jsonObject
        assertEquals(XrayConfigBuilder.TUN_TAG, open["tag"]!!.jsonPrimitive.content)
        assertEquals("127.0.0.1", open["listen"]!!.jsonPrimitive.content)
        assertEquals("noauth", open["settings"]!!.jsonObject["auth"]!!.jsonPrimitive.content)
        val locked = parse(XrayConfigBuilder.fromOutbound(outbound, LocalInbound.Proxy(1080, allowLan = true, "u", "p")))
            .getValue("inbounds").jsonArray.single().jsonObject
        assertEquals("0.0.0.0", locked["listen"]!!.jsonPrimitive.content)
        assertEquals("u", locked["settings"]!!.jsonObject["accounts"]!!.jsonArray[0].jsonObject["user"]!!.jsonPrimitive.content)
    }
}

class OwnDnsOutboundTest {
    private fun parse(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test
    fun `dns-out answers A and AAAA and sends other queries through the proxy`() {
        val link = "vless://uuid@199.232.78.160:443?security=tls&type=ws&sni=a.com#P"
        val config = parse(XrayConfigBuilder.fromOutbound(ShareLinkParser.parse(link)!!.outbound))
        val dns = config["outbounds"]!!.jsonArray.map { it.jsonObject }.first { it["tag"]!!.jsonPrimitive.content == "dns-out" }
        val rules = dns["settings"]!!.jsonObject["rules"]!!.jsonArray
        assertEquals("hijack", rules[0].jsonObject["action"]!!.jsonPrimitive.content)
        assertEquals("1,28", rules[0].jsonObject["qType"]!!.jsonPrimitive.content)
        assertEquals("direct", rules[1].jsonObject["action"]!!.jsonPrimitive.content)
        assertEquals("proxy", dns["streamSettings"]!!.jsonObject["sockopt"]!!.jsonObject["dialerProxy"]!!.jsonPrimitive.content)
    }

    @Test
    fun `without a proxy the dns outbound keeps Xray's default`() {
        val dns = XrayConfigBuilder.ownDnsOutbound("dns-out", null)
        assertEquals(setOf("tag", "protocol"), dns.keys)
    }
}
