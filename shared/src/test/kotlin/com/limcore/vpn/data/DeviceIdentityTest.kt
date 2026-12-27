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
    fun pastedModelsKeepTheirWordsAndSaveAsPlainSpaces() {
        for (model in listOf("Pixel 7 Pro", "Pixel\u00a07\u202fPro", "\ufeffPixel\u20097 Pro\u200b", "Pixel 7 Pro\u2060")) {
            assertTrue(DeviceIdentity.isValidValue(model))
            assertEquals("Pixel 7 Pro", real.overriddenBy(DeviceIdentity.NONE.copy(model = model)).model)
        }
        assertEquals(real, real.overriddenBy(DeviceIdentity.NONE.copy(model = "\u00a0\u200b")))
        assertTrue(DeviceIdentity.isValidValue("  Pixel  7 Pro  "))
        assertEquals("Pixel  7 Pro", real.overriddenBy(DeviceIdentity.NONE.copy(model = "  Pixel  7 Pro  ")).model)
        for (invalid in listOf("Andrоid", "Pixel\t7", "a\rb", "a\u2028b", "Pixel 7\u0000")) {
            assertFalse(DeviceIdentity.isValidValue(invalid))
        }
    }

    @Test
    fun headerValuesMustBePrintableAscii() {
        assertEquals(5, DeviceIdentity.invalidPosition("Andr\u043eid"))
        assertEquals(0, DeviceIdentity.invalidPosition("Pixel 7 Pro"))
        assertEquals(8, DeviceIdentity.invalidPosition("Pixel 7\nPro"))
        assertTrue(DeviceIdentity.isValidValue("Galaxy S24 Ultra (SM-S928B)"))
        assertFalse(DeviceIdentity.isValidValue("Пиксель"))
        assertFalse(DeviceIdentity.isValidValue("a\nb"))
    }
}
