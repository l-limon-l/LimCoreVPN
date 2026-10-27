package com.limcore.vpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceIdentityTest {
    private val real = DeviceIdentity("00000000deadbeef", "Android", "16", "Pixel 9")

    @Test
    fun blankValuesKeepTheRealOnes() {
        assertEquals(real, real.overriddenBy(DeviceIdentity.NONE))
        assertEquals(real, real.overriddenBy(DeviceIdentity("  ", "", "", "")))
    }

    @Test
    fun ownValuesReplaceTheRealOnes() {
        val sent = real.overriddenBy(DeviceIdentity(" 0123456789abcdef ", "AndroidOS", "", "SM-S928B"))
        assertEquals(DeviceIdentity("0123456789abcdef", "AndroidOS", "16", "SM-S928B"), sent)
    }

    @Test
    fun subscriptionValuesComeBeforeTheAppWideOnes() {
        val appWide = DeviceIdentity("1111111111111111", "AndroidOS", "", "")
        val subscription = Subscription(id = "s", url = "https://example.com", name = "s", deviceHwid = "2222222222222222", deviceModel = "SM-S928B")
        val sent = real.overriddenBy(appWide).overriddenBy(subscription.customDevice)
        assertEquals(DeviceIdentity("2222222222222222", "AndroidOS", "16", "SM-S928B"), sent)
    }

    @Test
    fun advancedSettingsOpenForUsersWhoHadReplacedDeviceData() {
        fun migrated(store: MemoryStore) = AppSettings(store).apply { migrateAdvancedSettings() }.advancedSettings.value
        assertFalse(migrated(MemoryStore()))
        assertTrue(migrated(MemoryStore().apply { values["device_model"] = "SM-S928B" }))
        // Once only: a user who turned it off later keeps it off.
        val store = MemoryStore().apply { values["device_hwid"] = "2222222222222222" }
        AppSettings(store).apply { migrateAdvancedSettings(); advancedSettings.set(false) }
        assertFalse(migrated(store))
    }

    @Test
    fun randomHwidLooksLikeOurs() {
        val hwid = DeviceIdentity.randomHwid()
        assertTrue(hwid.matches(Regex("[0-9a-f]{16}")))
        assertNotEquals(hwid, DeviceIdentity.randomHwid())
    }

    @Test
    fun headerValuesMustBePrintableAscii() {
        assertTrue(DeviceIdentity.isValidValue("Galaxy S24 Ultra (SM-S928B)"))
        assertFalse(DeviceIdentity.isValidValue("Пиксель"))
        assertFalse(DeviceIdentity.isValidValue("a\nb"))
    }
}
