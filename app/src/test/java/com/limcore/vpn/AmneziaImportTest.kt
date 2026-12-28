package com.limcore.vpn

import com.limcore.vpn.data.LanReceiver
import com.limcore.vpn.parser.ImportedServer
import com.limcore.vpn.parser.SubscriptionParser
import com.limcore.vpn.telemetry.Scrubber
import com.limcore.vpn.ui.QrCodec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder
import java.util.Base64

class AmneziaImportTest {
    private fun key(seed: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { (seed + it).toByte() })

    private val config = """
        [Interface]
        PrivateKey = ${key(230)}
        Address = 10.77.0.2/32
        Jc = 4
        Jmin = 15
        Jmax = 80
        [Peer]
        PublicKey = ${key(12)}
        Endpoint = wg.example.org:51820
        AllowedIPs = 0.0.0.0/0
    """.trimIndent()

    private fun assertProfile(profile: ImportedServer.XrayJson) {
        assertEquals("wg.example.org", profile.address)
        assertEquals(51820, profile.port)
        val outbound = Json.parseToJsonElement(profile.json).jsonObject.getValue("outbounds").jsonArray.first().jsonObject
        val settings = outbound.getValue("settings").jsonObject
        assertEquals(key(230), settings.getValue("secretKey").jsonPrimitive.content)
        assertEquals("4", settings.getValue("amnezia").jsonObject.getValue("jc").jsonPrimitive.content)
    }

    @Test fun directLinksAndConfUseLocalProfileParser() {
        val file = readImport(("\uFEFF" + config.replace("\n", "\r\n")).byteInputStream()) as ImportedFile.Text
        assertProfile(requireNotNull(externalWireGuard(file.value, fromFile = true)))
        for (scheme in listOf("awg", "amneziawg", "wg", "wireguard")) {
            val link = "$scheme://${URLEncoder.encode(key(230), "UTF-8")}@wg.example.org:51820" +
                "?publickey=${URLEncoder.encode(key(12), "UTF-8")}&address=10.77.0.2/32&jc=4&jmin=15&jmax=80"
            assertProfile(requireNotNull(externalWireGuard(link, fromFile = false)))
        }
    }

    @Test fun externalFilesAndLinksDoNotRunCommandsOrLoadSubscriptions() {
        assertTrue(isWireGuardLink("vpn://invalid"))
        for (text in listOf("limcore://connect", "https://example.org", "vpn://invalid", "awg://invalid\n$config")) {
            assertNull(externalWireGuard(text, fromFile = true))
            assertNull(externalWireGuard(text, fromFile = false))
        }
    }

    @Test fun localLogsHideKeysAndDirectLinks() {
        val json = requireNotNull(externalWireGuard(config, fromFile = true)).json
        val raw = "$config\n$json\nPresharedKey = ${key(230)}\nfailed awg://${key(230)}@wg.example.org:51820"
        val filtered = Scrubber.scrubCredentials(raw)
        assertTrue(key(230) !in filtered && key(12) !in filtered && "awg://" !in filtered)
        assertTrue("Endpoint" in filtered)
    }

    @Test fun qrAndTvFormPreserveMultilineProfileAndBase64Keys() {
        val matrix = QrCodec.encode(config)
        val side = 4 * matrix.width
        val pixels = IntArray(side * side) { i -> if (matrix[i % side / 4, i / side / 4]) 0xFF000000.toInt() else -1 }
        val scanned = requireNotNull(QrCodec.decodePixels(pixels, side, side))
        assertProfile(SubscriptionParser.parse(scanned).single() as ImportedServer.XrayJson)

        var received = ""
        val tv = LanReceiver { received = it }
        val response = tv.handle(LanReceiver.Request("POST", "/${tv.token}", "text=" + URLEncoder.encode(config, "UTF-8")))
        assertTrue(key(230) !in response.decodeToString())
        assertProfile(SubscriptionParser.parse(received).single() as ImportedServer.XrayJson)
    }
}
