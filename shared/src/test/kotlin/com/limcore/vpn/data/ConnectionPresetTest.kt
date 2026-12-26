package com.limcore.vpn.data

import org.junit.Assert.*
import org.junit.Test

class ConnectionPresetTest {
    @Test fun roundTripAndScope() {
        val store = MemoryStore()
        val settings = AppSettings(store)
        settings.vpnDns.set("9.9.9.9")
        settings.perAppPackages.set(setOf("example.app"))
        settings.autoSwitch.set(true)
        settings.socksPassword.set("private-value")
        val saved = ConnectionPreset.capture("Home", "id", null, settings)
        val text = saved.export()
        assertFalse(text.contains("private-value"))
        settings.presets.set(listOf(saved))
        assertEquals(listOf(saved), AppSettings(store).presets.value)
        settings.vpnDns.set("1.1.1.1")
        settings.autoSwitch.set(false)
        settings.collapsedGroups.set(setOf("other"))
        ConnectionPreset.parse(text).restore(settings)
        assertEquals("9.9.9.9", settings.vpnDns.value)
        assertTrue(settings.autoSwitch.value)
        assertEquals(setOf("other"), settings.collapsedGroups.value)
    }

    @Test fun exactWifiOverridesFallbackAndTracksRenames() {
        val wifi = NetworkChoice(NetworkAction.CONNECT)
        val home = NetworkChoice(NetworkAction.APPLY, "Home")
        val rules = NetworkRules(mapOf(NetworkRules.WIFI to wifi, "ssid:My WiFi" to home))
        assertEquals(wifi, rules.resolve("wifi", null))
        assertEquals(wifi, rules.resolve("wifi", "My"))
        assertEquals(home, rules.resolve("wifi", "My WiFi"))
        assertEquals(NetworkChoice(), rules.resolve("mobile", "My WiFi"))
        assertEquals("New", rules.renamed("Home", "New").resolve("wifi", "My WiFi").profile)
        assertEquals(NetworkChoice(), rules.renamed("Home", null).resolve("wifi", "My WiFi"))
    }

    @Test fun rejectInvalidImport() {
        val saved = ConnectionPreset.capture("Office", "id", null, AppSettings(MemoryStore()))
        assertTrue(runCatching { saved.copy(localPort = 0) }.isFailure)
        assertTrue(runCatching { saved.copy(version = 2) }.isFailure)
        assertTrue(runCatching { saved.copy(dns = "bad") }.isFailure)
        assertTrue(runCatching { ConnectionPreset.parse("{}") }.isFailure)
    }
}
