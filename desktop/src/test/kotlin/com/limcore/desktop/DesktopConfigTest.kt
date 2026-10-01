package com.limcore.desktop

import com.limcore.desktop.core.ConnectionManager
import com.limcore.desktop.data.DesktopSettings
import com.limcore.desktop.data.JsonFileStore
import com.limcore.desktop.data.TunnelMode
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.ConnectionOptions
import com.limcore.vpn.data.DeviceIdentity
import com.limcore.vpn.data.IpMode
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.ProfileRepository
import com.limcore.vpn.data.SubscriptionFetcher
import com.limcore.vpn.data.TrafficStats
import com.limcore.vpn.parser.ShareLinkParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The configs the Windows app hands to the core in each connection mode. */
class DesktopConfigTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val link = "vless://11111111-2222-3333-4444-555555555555@srv.example.com:443" +
        "?type=tcp&security=reality&sni=www.example.com&fp=chrome&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=ab#%F0%9F%87%AB%F0%9F%87%AE%20Finland"

    private class Setup(val settings: AppSettings, val desktop: DesktopSettings, val manager: ConnectionManager)

    private fun setup(): Setup {
        val store = JsonFileStore(temp.newFile("settings.json").apply { delete() })
        val settings = AppSettings(store)
        val desktop = DesktopSettings(store)
        val repository = ProfileRepository(temp.newFile("profiles.json").apply { delete() }, SubscriptionFetcher { DeviceIdentity("h", "Windows", "11", "PC") })
        val options = ConnectionOptions(settings, repository)
        val manager = ConnectionManager(
            CoroutineScope(Dispatchers.Unconfined), settings, desktop, repository, options,
            TrafficStats(File(temp.root, "traffic.json")),
        )
        return Setup(settings, desktop, manager)
    }

    private val profile: Profile by lazy {
        Profile("p1", "🇫🇮 Finland", outbound = ShareLinkParser.parse(link)!!.outbound)
    }

    private fun build(s: Setup, mode: TunnelMode): JsonObject {
        if (mode == TunnelMode.TUN) s.settings.connectionMode.set(com.limcore.vpn.data.ConnectionMode.VPN)
        else s.settings.connectionMode.set(com.limcore.vpn.data.ConnectionMode.PROXY)
        val json = s.manager.buildConfig(profile, mode)
        fixture("desktop-${mode.name.lowercase().replace('_', '-')}", json)
        return Json.parseToJsonElement(json).jsonObject
    }

    private fun JsonObject.inbounds() = this["inbounds"]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.string(key: String) = this[key]?.jsonPrimitive?.content

    @Test
    fun `tun mode runs xray's windows tun with routes, dns and outbound binding`() {
        val s = setup()
        val config = build(s, TunnelMode.TUN)
        val tun = config.inbounds().single { it.string("protocol") == "tun" }
        assertEquals("tun-in", tun.string("tag"))
        val settings = tun["settings"]!!.jsonObject
        assertEquals(ConnectionManager.TUN_NAME, settings.string("name"))
        assertEquals("auto", settings.string("autoOutboundsInterface"))
        assertEquals(listOf("1.1.1.1"), settings["dns"]!!.jsonArray.map { it.jsonPrimitive.content })
        val routes = settings["autoSystemRoutingTable"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("0.0.0.0/0", "::/0"), routes)
        assertEquals(2, settings["gateway"]!!.jsonArray.size)
        // IPv4 only: IPv6 is routed into the tunnel and dropped, so it can't leak around it.
        val first = config["routing"]!!.jsonObject["rules"]!!.jsonArray[0].jsonObject
        assertEquals("limcore-block6", first.string("outboundTag"))
        assertTrue(config["outbounds"]!!.jsonArray.any { it.jsonObject.string("tag") == "limcore-block6" })
    }

    @Test
    fun `ipv6 mode prefers ipv6 for direct connections`() {
        val s = setup()
        s.settings.ipMode.set(IpMode.IPV6)
        val config = build(s, TunnelMode.TUN)
        val freedom = config["outbounds"]!!.jsonArray.map { it.jsonObject }.filter { it.string("protocol") == "freedom" }
        assertTrue(freedom.isNotEmpty())
        freedom.forEach { assertEquals("UseIPv6v4", it["settings"]!!.jsonObject.string("domainStrategy")) }
        // IPv6 goes into the tunnel instead of being dropped.
        assertTrue(config["routing"]!!.jsonObject["rules"]!!.jsonArray.none { it.jsonObject.string("outboundTag") == "limcore-block6" })
        java.io.File(System.getProperty("java.io.tmpdir"), "limcore-ipv6-check.json").writeText(config.toString())
    }

    @Test
    fun `tun dns can be turned off`() {
        val s = setup()
        s.desktop.tunDns.set(false)
        val settings = build(s, TunnelMode.TUN).inbounds().single { it.string("protocol") == "tun" }["settings"]!!.jsonObject
        assertNull(settings["dns"])
    }

    @Test
    fun `excluded routes and ipv6 change the tun routes`() {
        val s = setup()
        s.settings.excludedRoutes.set("192.168.0.0/16\n10.0.0.0/8")
        s.settings.ipMode.set(IpMode.IPV4_IPV6)
        val config = build(s, TunnelMode.TUN)
        val settings = config.inbounds().single { it.string("protocol") == "tun" }["settings"]!!.jsonObject
        val routes = settings["autoSystemRoutingTable"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertFalse(routes.contains("0.0.0.0/0"))
        assertFalse(routes.any { it.startsWith("192.168.") || it.startsWith("10.") })
        val rules = config["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(rules.none { it.string("outboundTag") == "limcore-block6" })
    }

    @Test
    fun `system proxy mode serves socks and an http inbound without authorization`() {
        val s = setup()
        s.settings.localHttp.set(false)
        s.settings.httpAuth.set(com.limcore.vpn.data.InboundAuth.MANUAL)
        s.settings.httpUser.set("u")
        s.settings.httpPassword.set("p")
        val config = build(s, TunnelMode.SYSTEM_PROXY)
        val inbounds = config.inbounds()
        val socks = inbounds.single { it.string("tag") == "tun-in" }
        assertEquals("socks", socks.string("protocol"))
        assertEquals(10808, socks["port"]!!.jsonPrimitive.content.toInt())
        val http = inbounds.single { it.string("protocol") == "http" }
        assertEquals(10809, http["port"]!!.jsonPrimitive.content.toInt())
        // WinINet can't authenticate to the proxy it is pointed at.
        assertNull(http["settings"]?.jsonObject?.get("accounts"))
        assertTrue(inbounds.none { it.string("protocol") == "tun" })
    }

    @Test
    fun `local proxy only mode has no http inbound unless enabled`() {
        val s = setup()
        s.settings.localHttp.set(false)
        val config = build(s, TunnelMode.PROXY_ONLY)
        assertEquals(listOf("socks"), config.inbounds().map { it.string("protocol") })
        assertEquals("127.0.0.1", config.inbounds().single().string("listen"))
    }

    @Test
    fun `mixed mode runs the tun and the http inbound for the system proxy`() {
        val s = setup()
        val config = build(s, TunnelMode.MIXED)
        assertTrue(config.inbounds().any { it.string("protocol") == "tun" })
        val http = config.inbounds().single { it.string("protocol") == "http" }
        assertNull(http["settings"]?.jsonObject?.get("accounts"))
    }

    @Test
    fun `per-app bypass sends the chosen programs direct before the config's rules`() {
        val s = setup()
        s.settings.perAppMode.set(com.limcore.vpn.data.PerAppMode.BYPASS)
        s.settings.perAppPackages.set(setOf("chrome.exe"))
        val rules = build(s, TunnelMode.TUN)["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val rule = rules.first { "process" in it }
        assertEquals(listOf("chrome.exe"), rule["process"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("limcore-app-direct", rule.string("outboundTag"))
    }

    @Test
    fun `per-app only proxies the chosen programs and sends the rest direct`() {
        val s = setup()
        s.settings.perAppMode.set(com.limcore.vpn.data.PerAppMode.ON)
        s.settings.perAppPackages.set(setOf("telegram.exe"))
        val config = build(s, TunnelMode.TUN)
        val rules = config["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val rule = rules.first { "process" in it }
        assertEquals("proxy", rule.string("outboundTag"))
        assertEquals("limcore-app-direct", rules.last().string("outboundTag"))
        assertTrue(config["outbounds"]!!.jsonArray.any { it.jsonObject.string("tag") == "limcore-app-direct" })
    }

    @Test
    fun `logs go to files the logs screen reads`() {
        val config = build(setup(), TunnelMode.PROXY_ONLY)
        val log = config["log"]!!.jsonObject
        assertTrue(log.string("error")!!.endsWith("xray-error.log"))
        assertTrue(log.string("access")!!.endsWith("xray-access.log"))
    }

    @Test
    fun `settings survive a restart and reset`() {
        val file = File(temp.root, "store.json")
        DesktopSettings(JsonFileStore(file)).apply {
            tunnelMode.set(TunnelMode.TUN)
            proxyExceptions.set("*.example.com")
        }
        AppSettings(JsonFileStore(file)).apply { excludedRoutes.set("10.0.0.0/8") }
        val reloaded = DesktopSettings(JsonFileStore(file))
        assertEquals(TunnelMode.TUN, reloaded.tunnelMode.value)
        assertEquals("*.example.com", reloaded.proxyExceptions.value)
        assertEquals("10.0.0.0/8", AppSettings(JsonFileStore(file)).excludedRoutes.value)
        // Saving twice must replace the file (File.renameTo can't overwrite on Windows).
        reloaded.tunnelMode.set(TunnelMode.SYSTEM_PROXY)
        assertEquals(TunnelMode.SYSTEM_PROXY, DesktopSettings(JsonFileStore(file)).tunnelMode.value)
    }

    /** With LIMCORE_WRITE_FIXTURES=true the configs go to native/libcore/testdata for the Go tests. */
    private fun fixture(name: String, json: String) {
        if (System.getenv("LIMCORE_WRITE_FIXTURES") != "true") return
        val dir = File("../native/libcore/testdata")
        if (!dir.isDirectory) return
        // Machine-specific log paths don't belong in the repository.
        val config = Json.parseToJsonElement(json).jsonObject
        val portable = JsonObject(config - "log")
        File(dir, "$name.json").writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), portable) + "\n")
    }
}
