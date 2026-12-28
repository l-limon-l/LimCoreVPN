package com.limcore.vpn.parser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.zip.DeflaterOutputStream

class AmneziaLinkTest {
    private fun key(value: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { value.toByte() })

    private fun link(json: String, prefix: Int? = json.toByteArray().size): String {
        val out = ByteArrayOutputStream()
        if (prefix != null) DataOutputStream(out).writeInt(prefix)
        DeflaterOutputStream(out).use { it.write(json.toByteArray()) }
        return "vpn://" + Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
    }

    private fun doc(last: String) = """
        {"description":"Сервер","hostName":"vpn.test","dns1":"10.12.0.1",
         "defaultContainer":"amnezia-awg2","containers":[
          {"container":"amnezia-awg","awg":{}},
          {"container":"amnezia-awg2","awg":{"Jc":2,"Jmax":80,"S1":35,"port":51820,"last_config":$last}}]}
    """.trimIndent()

    private val structured = """
        {"client_priv_key":"${key(1)}","server_pub_key":"${key(2)}","psk_key":"${key(3)}",
         "hostName":"2001:db8::1","client_ip":["10.12.0.2","fd00::2/128"],
         "allowed_ips":["0.0.0.0/0","::/0"],"persistent_keep_alive":"25-35","mtu":1280,
         "jc":4,"H1":"3000000000-3000000010","RandomTrailers":true}
    """.trimIndent()

    private fun settings(json: String): JsonObject =
        Json.parseToJsonElement(json).jsonObject.getValue("outbounds").jsonArray[0].jsonObject.getValue("settings").jsonObject

    @Test
    fun structuredExportAsObjectOrJsonString() {
        val a = link(doc(structured))
        val b = link(doc(JsonPrimitive(structured).toString()), prefix = null)
        val raw = "\uFEFF  " + doc(structured)
        val c = "vpn://" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray())
        val profiles = SubscriptionParser.parse("$a\nvpn://bad\n$b\n$c").map { it as ImportedServer.XrayJson }
        assertEquals(3, profiles.size)
        assertEquals(1, profiles.distinct().size)
        val server = profiles.first()
        assertEquals("Сервер", server.name)
        assertEquals("2001:db8::1", server.address)
        assertEquals(51820, server.port)
        assertEquals("AMNEZIAWG / UDP", server.transport)
        val cfg = settings(server.json)
        assertEquals("[\"10.12.0.2/32\",\"fd00::2/128\"]", cfg["address"].toString())
        assertEquals("1280", cfg["mtu"].toString())
        val options = cfg.getValue("amnezia").jsonObject
        assertEquals("4", options["jc"].toString())
        assertEquals("35", options["s1"].toString())
        assertEquals("3000000000-3000000010", options.getValue("h1").jsonPrimitive.content)
        assertEquals("true", options["random_trailers"].toString())
        val peer = cfg.getValue("peers").jsonArray[0].jsonObject
        assertEquals(key(3), peer.getValue("preSharedKey").jsonPrimitive.content)
        assertEquals("25", peer["keepAlive"].toString())
        assertEquals("[\"0.0.0.0/0\",\"::/0\"]", peer["allowedIPs"].toString())
    }

    @Test
    fun embeddedConfigWithPlaceholdersAndAdditionalAwgFields() {
        val conf = "[Interface]\r\nPrivateKey = ${key(1)}\r\nAddress = 10.12.0.2/32\r\nJc = 5\r\n" +
            "DNS = \$DNS1, \$DNS2\r\n[Peer]\r\nPublicKey = ${key(2)}\r\nEndpoint = other.test:123\r\nAllowedIPs = 10.0.0.0/8"
        val last = buildJsonObject { put("config", conf) }
        val cfg = settings(AmneziaLink.parse(link(doc(last.toString())))!!)
        val raw = doc(JsonPrimitive(conf).toString()).replace("\"awg\":", "\"awg2\":")
        assertEquals(cfg, settings(AmneziaLink.parse(link(raw))!!))
        val options = cfg.getValue("amnezia").jsonObject
        assertEquals("5", options["jc"].toString())
        assertEquals("35", options["s1"].toString())
        assertEquals("[\"10.12.0.1\"]", cfg["remoteDNS"].toString())
        val peer = cfg.getValue("peers").jsonArray[0].jsonObject
        assertEquals("other.test:123", peer.getValue("endpoint").jsonPrimitive.content)
        assertEquals("[\"10.0.0.0/8\"]", peer["allowedIPs"].toString())
    }

    @Test
    fun rejectsMalformedUnsupportedAndOversizedLinks() {
        val json = doc(structured)
        assertNull(AmneziaLink.parse(link(json, prefix = 0)))
        assertNull(AmneziaLink.parse(link(json, prefix = json.toByteArray().size - 1)))
        assertNull(AmneziaLink.parse(link(json, prefix = json.toByteArray().size + 1)))
        assertNull(AmneziaLink.parse(link(json).dropLast(4)))
        assertNull(AmneziaLink.parse(link(json + " ".repeat(262144), prefix = null)))
        assertNull(AmneziaLink.parse(link(json.replace("amnezia-awg", "amnezia-xray"))))
        assertNull(AmneziaLink.parse(link(doc("[]"))))
        assertNull(AmneziaLink.parse(link(json.replace("2001:db8::1", "h:123\\nEndpoint = other.test"))))
        assertNull(AmneziaLink.parse(link(json.replace("25-35", "25#35"))))
    }
}
